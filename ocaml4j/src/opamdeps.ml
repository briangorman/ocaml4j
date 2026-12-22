exception Error of string

let failf fmt = Printf.ksprintf (fun m -> raise (Error m)) fmt

let cache_dir () =
  match Host.getenv "OCAML4J_CACHE" with Some d -> d | None -> Filename.concat (Host.user_home ()) ".ocaml4j"

type repo = { repo_name : string; packages : string  (* the packages/ directory *) }

let repo ~refresh (r : Project.repo) =
  let is_http = String.starts_with ~prefix:"http://" r.url || String.starts_with ~prefix:"https://" r.url in
  if not is_http then (
    let dir = if String.starts_with ~prefix:"file://" r.url then String.sub r.url 7 (String.length r.url - 7) else r.url in
    let packages = Filename.concat dir "packages" in
    if not (Host.Fs.is_dir packages) then failf "opam repository %s: no packages/ directory in %s" r.repo_name dir;
    { repo_name = r.repo_name; packages })
  else
    let base = Filename.concat (cache_dir ()) ("repos/" ^ String.map (fun c -> if c = '/' || c = ':' then '_' else c) r.repo_name) in
    let tree = Filename.concat base "tree" in
    let packages = Filename.concat tree "packages" in
    if refresh || not (Host.Fs.is_dir packages) then (
      let url = (if String.ends_with ~suffix:"/" r.url then r.url else r.url ^ "/") ^ "index.tar.gz" in
      Printf.eprintf "ocaml4j: downloading %s\n%!" url;
      let archive = Filename.concat base "index.tar.gz" in
      (try Fetch.download ~url ~dest:archive with Fetch.Error m -> failf "%s" m);
      let fresh = Filename.concat base "tree.new" in
      ignore (Fetch.extract ~archive ~dest:fresh);
      Host.Fs.delete_tree tree;
      Sys.rename fresh tree);
    { repo_name = r.repo_name; packages }

(* The compiler and its base packages: the toolchain provides them. Build tools (dune,
   ocamlfind) are packages like any other. *)
let provided =
  [ "ocaml"; "ocaml-base-compiler"; "ocaml-variants"; "ocaml-system"; "ocaml-config"; "ocaml-options-vanilla";
    "ocaml-compiler"; "base-unix"; "base-threads"; "base-bigarray"; "base-domains"; "base-nnp"; "base-effects";
    "base-bytes"; "base-runtime_events"; "host-arch-x86_64"; "host-arch-arm64"; "host-system-other" ]

let ocaml_version = Compiler.version

(* Platform variables, as opam would report them for this JVM. *)
let platform_var = function
  | "arch" -> (
      match Host.property "os.arch" with
      | Some ("amd64" | "x86_64") -> Some "x86_64"
      | Some ("aarch64" | "arm64") -> Some "arm64"
      | Some a -> Some a
      | None -> None)
  | "os" -> (
      match Option.map String.lowercase_ascii (Host.property "os.name") with
      | Some n when String.starts_with ~prefix:"linux" n -> Some "linux"
      | Some n when String.starts_with ~prefix:"mac" n -> Some "macos"
      | Some n when String.starts_with ~prefix:"windows" n -> Some "win32"
      | Some n -> Some n
      | None -> None)
  | "os-family" | "os-distribution" -> (
      match Option.map String.lowercase_ascii (Host.property "os.name") with
      | Some n when String.starts_with ~prefix:"mac" n -> Some "homebrew"
      | Some n when String.starts_with ~prefix:"windows" n -> Some "windows"
      | _ -> Some "ocaml4j")
  | "os-version" -> Host.property "os.version"
  | "opam-version" -> Some "2.3.0"
  | "sys-ocaml-version" | "ocaml:version" -> Some ocaml_version
  | _ -> None

module Context = struct
  type rejection = Unavailable | Not_this_compiler | User_constraint of string

  type t = {
    repos : repo list;
    constraints : (OpamPackage.Name.t * OpamFormula.version_formula) list;
    cache : (string, OpamFile.OPAM.t) Hashtbl.t;
  }

  let pp_rejection f = function
    | Unavailable -> Fmt.string f "not available on this platform"
    | Not_this_compiler -> Fmt.pf f "ocaml4j provides OCaml %s" ocaml_version
    | User_constraint c -> Fmt.pf f "excluded by project.edn (%s)" c

  let user_restrictions _ _ = None

  let env pkg v =
    if List.mem v OpamPackageVar.predefined_depends_variables then None
    else
      match OpamVariable.Full.to_string v with
      | "version" -> Some (OpamTypes.S (OpamPackage.Version.to_string (OpamPackage.version pkg)))
      (* packages are built with a native toolchain (Pkgs) *)
      | "ocaml:native" | "ocaml:native-dynlink" | "ocaml:native-tools" -> Some (OpamTypes.B true)
      | "ocaml:preinstalled" -> Some (OpamTypes.B true)
      | x -> Option.map (fun s -> OpamTypes.S s) (platform_var x)

  let filter_deps _ pkg f =
    f
    |> OpamFilter.partial_filter_formula (env pkg)
    |> OpamFilter.filter_deps ~build:true ~post:true ~test:false ~doc:false ~dev:false ~dev_setup:false ~default:false

  let load t file =
    match Hashtbl.find_opt t.cache file with
    | Some o -> o
    | None ->
        (* read through Host.Fs: opam's own reader takes a Unix.lockf lock the tool doesn't need *)
        let o = OpamFile.OPAM.read_from_string ~filename:(OpamFile.make (OpamFilename.raw file)) (Host.Fs.read file) in
        Hashtbl.replace t.cache file o;
        o

  (* Versions of name across repositories; the first repository wins for a version. *)
  let versions t name =
    let n = OpamPackage.Name.to_string name in
    List.fold_left
      (fun acc r ->
        let dir = Filename.concat r.packages n in
        if not (Host.Fs.is_dir dir) then acc
        else
          List.fold_left
            (fun acc d ->
              match OpamPackage.of_string_opt d with
              | Some p when OpamPackage.Name.equal (OpamPackage.name p) name && not (List.mem_assoc (OpamPackage.version p) acc) ->
                  let file = Filename.concat (Filename.concat dir d) "opam" in
                  if Sys.file_exists file then (OpamPackage.version p, file) :: acc else acc
              | _ -> acc)
            acc (Host.Fs.list dir))
      [] t.repos
    |> List.sort (fun (a, _) (b, _) -> OpamPackage.Version.compare b a)

  let strip o = OpamFile.OPAM.with_depends OpamFormula.Empty (OpamFile.OPAM.with_depopts OpamFormula.Empty (OpamFile.OPAM.with_conflicts OpamFormula.Empty o))

  let candidates t name =
    let n = OpamPackage.Name.to_string name in
    let provided = List.mem n provided in
    let user = List.assoc_opt name t.constraints in
    List.map
      (fun (v, file) ->
        let pkg = OpamPackage.create name v in
        let vs = OpamPackage.Version.to_string v in
        match user with
        | Some f when not (OpamFormula.check_version_formula f v) ->
            (v, Stdlib.Error (User_constraint (OpamFormula.string_of_formula (fun (op, v) -> OpamFormula.string_of_relop op ^ " " ^ OpamPackage.Version.to_string v) f)))
        | _ when (n = "ocaml" || n = "ocaml-base-compiler" || n = "ocaml-compiler") && vs <> ocaml_version -> (v, Stdlib.Error Not_this_compiler)
        | _ when provided -> (v, Ok (strip (load t file)))
        | _ -> (
            let opam = load t file in
            match OpamFilter.eval ~default:(OpamTypes.B false) (env pkg) (OpamFile.OPAM.available opam) with
            | OpamTypes.B true -> (v, Ok opam)
            | _ -> (v, Stdlib.Error Unavailable)))
      (versions t name)
    (* as opam: versions flagged avoid-version or deprecated are chosen only when no other fits *)
    |> List.stable_sort (fun (_, a) (_, b) ->
           let avoided = function
             | Ok o -> OpamFile.OPAM.has_flag OpamTypes.Pkgflag_AvoidVersion o || OpamFile.OPAM.has_flag OpamTypes.Pkgflag_Deprecated o
             | Stdlib.Error _ -> false
           in
           compare (avoided a) (avoided b))
end

module Solver = Opam_0install.Solver.Make (Context)

type selection = { name : string; version : string; opam_file : string; url : string; checksum : string list; deps : string list }

(* Version constraints in project.edn: "2.2.2" (exactly), or a formula of relations joined by
   & and |, such as ">= 2.0 & < 3.0" (& binds tighter). *)
let parse_constraint name c =
  match Option.map String.trim c with
  | None | Some "" -> None
  | Some c ->
      let bad () = failf "%s: cannot read the version constraint %S (write a version, or relations like \">= 2.0 & < 3.0\")" name c in
      let tokens =
        let b = Buffer.create 8 and out = ref [] in
        let flush () = if Buffer.length b > 0 then (out := Buffer.contents b :: !out; Buffer.clear b) in
        String.iter (fun ch -> match ch with ' ' | '\t' -> flush () | '&' | '|' -> flush (); out := String.make 1 ch :: !out | _ -> Buffer.add_char b ch) c;
        flush ();
        List.rev !out
      in
      (* split operators glued to versions: ">=2.0" *)
      let tokens =
        List.concat_map
          (fun t ->
            let ops = [ ">="; "<="; "!="; ">"; "<"; "=" ] in
            let is_op_char c = String.contains "<>=!" c in
            match
              List.find_opt
                (fun o -> String.starts_with ~prefix:o t && String.length t > String.length o && not (is_op_char t.[String.length o]))
                ops
            with
            | Some o -> [ o; String.sub t (String.length o) (String.length t - String.length o) ]
            | None -> [ t ])
          tokens
      in
      let relop = function
        | ">=" -> Some `Geq | "<=" -> Some `Leq | ">" -> Some `Gt | "<" -> Some `Lt | "=" -> Some `Eq | "!=" -> Some `Neq | _ -> None in
      let rec atom = function
        | [ v ] when relop v = None && v <> "&" && v <> "|" -> (OpamFormula.Atom (`Eq, OpamPackage.Version.of_string v), [])
        | op :: v :: rest when relop op <> None && relop v = None && v <> "&" && v <> "|" ->
            (OpamFormula.Atom (Option.get (relop op), OpamPackage.Version.of_string v), rest)
        | v :: rest when relop v = None && v <> "&" && v <> "|" -> (OpamFormula.Atom (`Eq, OpamPackage.Version.of_string v), rest)
        | _ -> bad ()
      and conj toks =
        let a, rest = atom toks in
        match rest with "&" :: rest -> let b, rest = conj rest in (OpamFormula.And (a, b), rest) | _ -> (a, rest)
      and disj toks =
        let a, rest = conj toks in
        match rest with "|" :: rest -> let b, rest = disj rest in (OpamFormula.Or (a, b), rest) | _ -> (a, rest)
      in
      match disj tokens with f, [] -> Some f | _ -> bad ()

let solve repos requests =
  let constraints =
    List.filter_map (fun (n, c) -> Option.map (fun f -> (OpamPackage.Name.of_string n, f)) (parse_constraint n c)) requests
  in
  let ctx = { Context.repos; constraints; cache = Hashtbl.create 64 } in
  let names = List.map (fun (n, _) -> OpamPackage.Name.of_string n) requests in
  List.iter
    (fun n -> if Context.versions ctx n = [] then failf "opam package %s is not in the repositories (%s)" (OpamPackage.Name.to_string n) (String.concat ", " (List.map (fun r -> r.repo_name) repos)))
    names;
  match Solver.solve ctx names with
  | Error d -> failf "no compatible set of opam packages:\n%s" (Solver.diagnostics d)
  | Ok sel ->
      let pkgs = Solver.packages_of_result sel in
      let chosen = List.filter (fun p -> not (List.mem (OpamPackage.Name.to_string (OpamPackage.name p)) provided)) pkgs in
      let names_chosen = List.map (fun p -> OpamPackage.Name.to_string (OpamPackage.name p)) chosen in
      let info p =
        let name = OpamPackage.Name.to_string (OpamPackage.name p) and version = OpamPackage.Version.to_string (OpamPackage.version p) in
        let file = List.assoc (OpamPackage.version p) (Context.versions ctx (OpamPackage.name p)) in
        let opam = Context.load ctx file in
        (* no url: a check for a system package (conf-gmp, ...) or files from extra-source *)
        let url, checksum =
          match OpamFile.OPAM.url opam with
          | Some u -> (OpamUrl.to_string (OpamFile.URL.url u), List.map OpamHash.to_string (OpamFile.URL.checksum u))
          | None -> ("", [])
        in
        let formula = Context.filter_deps ctx p (OpamFile.OPAM.depends opam) in
        let deps =
          OpamFormula.atoms formula |> List.map (fun (n, _) -> OpamPackage.Name.to_string n)
          |> List.filter (fun n -> List.mem n names_chosen) |> List.sort_uniq compare
        in
        { name; version; opam_file = file; url; checksum; deps }
      in
      let infos = List.map info chosen in
      (* dependency order, then by name *)
      let rec order done_ acc = function
        | [] -> List.rev acc
        | pending ->
            let ready, rest = List.partition (fun i -> List.for_all (fun d -> List.mem d done_) i.deps) pending in
            if ready = [] then failf "opam packages depend on each other in a cycle: %s" (String.concat ", " (List.map (fun i -> i.name) rest));
            let ready = List.sort (fun a b -> compare a.name b.name) ready in
            order (done_ @ List.map (fun i -> i.name) ready) (List.rev_append ready acc) rest
      in
      order [] [] (List.sort (fun a b -> compare a.name b.name) infos)
