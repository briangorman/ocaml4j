type dep_source =
  | Opam of { version : string option }
  | Maven of { group : string; artifact : string; version : string }
  | Local of { root : string }

type dep = { dep_name : string; source : dep_source }
type target_kind = Executable | Library | Test

type target = {
  target_name : string;
  kind : target_kind;
  main : string option;
  paths : string list;
  target_deps : dep list;
}

type release_type = Bytecode | Library_release | Jar | Uberjar | Maven_release
type release = { release_type : release_type; release_target : string option }
type repo = { repo_name : string; url : string }

type t = {
  name : string;
  version : string;
  dir : string;
  paths : string list;
  deps : dep list;
  targets : target list;
  release : release option;
  flags : string list;
  mvn_repos : repo list;
  opam_repos : repo list;
  overrides : string list;
}

exception Invalid of string

let release_types =
  [ ("bytecode", Bytecode); ("library", Library_release); ("jar", Jar); ("uberjar", Uberjar); ("maven", Maven_release) ]

let release_type_of_string s = List.assoc_opt s release_types
let string_of_release_type t = fst (List.find (fun (_, t') -> t' = t) release_types)

(* Errors name the file and the path of keys leading to the value. *)
type ctx = { file : string; path : string list }

let fail c fmt =
  Printf.ksprintf
    (fun m ->
      let where = String.concat " " (List.rev c.path) in
      raise (Invalid (if where = "" then c.file ^ ": " ^ m else Printf.sprintf "%s: %s %s" c.file where m)))
    fmt

let sub c key = { c with path = key :: c.path }
let key_name = function Edn.Keyword k -> ":" ^ k | k -> Edn.to_string k

let map c = function
  | Edn.Map ps -> ps
  | v -> fail c "must be a map, not a %s" (Edn.type_name v)

let string c = function Edn.String s -> s | v -> fail c "must be a string, not a %s" (Edn.type_name v)

let keyword c = function
  | Edn.Keyword k -> k
  | v -> fail c "must be a keyword, not a %s" (Edn.type_name v)

let strings c = function
  | Edn.Vector xs | Edn.List xs -> List.mapi (fun i x -> string (sub c (Printf.sprintf "[%d]" i)) x) xs
  | v -> fail c "must be a vector of strings, not a %s" (Edn.type_name v)

let field c ps key = List.find_map (fun (k, v) -> if k = Edn.Keyword key then Some (sub c (":" ^ key), v) else None) ps

let check_keys c ps allowed =
  List.iter
    (fun (k, _) ->
      match k with
      | Edn.Keyword k when List.mem k allowed -> ()
      | k ->
          fail c "has unknown key %s (expected one of %s)" (key_name k)
            (String.concat ", " (List.map (fun k -> ":" ^ k) allowed)))
    ps

let opt c ps key f = Option.map (fun (c, v) -> f c v) (field c ps key)

(* Dependency names are symbols; Maven ones are group/artifact. *)
let valid_opam_name s =
  s <> "" && String.for_all (function 'a' .. 'z' | 'A' .. 'Z' | '0' .. '9' | '-' | '_' | '+' | '.' -> true | _ -> false) s

let dep c (k, v) =
  let name = match k with Edn.Symbol s -> s | k -> fail c "keys must be symbols, not %s" (key_name k) in
  let c = sub c name in
  let ps = map c v in
  let has key = field c ps key <> None in
  let kinds = List.filter has [ "opam/version"; "mvn/version"; "local/root" ] in
  let source =
    match kinds with
    | [ "mvn/version" ] -> (
        check_keys c ps [ "mvn/version"; "exclusions" ];
        match String.split_on_char '/' name with
        | [ group; artifact ] when group <> "" && artifact <> "" ->
            Maven { group; artifact; version = Option.get (opt c ps "mvn/version" string) }
        | _ -> fail c "names a Maven artifact, so it must be group/artifact")
    | [ "local/root" ] ->
        check_keys c ps [ "local/root" ];
        Local { root = Option.get (opt c ps "local/root" string) }
    | [] | [ "opam/version" ] ->
        check_keys c ps [ "opam/version" ];
        if not (valid_opam_name name) then fail c "is not a valid opam package name";
        Opam { version = opt c ps "opam/version" string }
    | _ -> fail c "must have exactly one of :opam/version, :mvn/version, :local/root"
  in
  { dep_name = name; source }

let deps c v = List.map (dep c) (map c v)

let target c ~project_paths (k, v) =
  let name = match k with Edn.Keyword k -> k | k -> fail c "keys must be keywords, not %s" (key_name k) in
  let c = sub c (":" ^ name) in
  let ps = map c v in
  check_keys c ps [ "type"; "main"; "paths"; "deps" ];
  let kind =
    match opt c ps "type" keyword with
    | Some "executable" -> Executable
    | Some "library" -> Library
    | Some "test" -> Test
    | Some _ -> fail (sub c ":type") "must be one of :executable, :library, :test"
    | None -> fail c "needs a :type (:executable, :library or :test)"
  in
  let main = opt c ps "main" string in
  Option.iter
    (fun m ->
      if m = "" || not (String.for_all (function 'a' .. 'z' | 'A' .. 'Z' | '0' .. '9' | '_' | '\'' -> true | _ -> false) m)
         || not (m.[0] >= 'A' && m.[0] <= 'Z' || m.[0] >= 'a' && m.[0] <= 'z')
      then fail (sub c ":main") "must be a module name, like \"Main\"")
    main;
  if kind = Executable && main = None then fail c "is an executable, so it needs :main";
  if kind = Library && main <> None then fail c "is a library, so it can't have :main";
  let own = Option.value ~default:[] (opt c ps "paths" strings) in
  let paths = match kind with Test -> project_paths @ own | _ -> if own = [] then project_paths else own in
  { target_name = name; kind; main = Option.map String.capitalize_ascii main; paths;
    target_deps = Option.value ~default:[] (opt c ps "deps" deps) }

let repos c v =
  List.map
    (fun (k, v) ->
      let name = match k with Edn.String s -> s | k -> fail c "keys must be strings, not %s" (key_name k) in
      let c = sub c (Printf.sprintf "%S" name) in
      let ps = map c v in
      check_keys c ps [ "url" ];
      match opt c ps "url" string with
      | Some url -> { repo_name = name; url }
      | None -> fail c "needs a :url")
    (map c v)

let default_opam_repo = { repo_name = "opam"; url = "https://opam.ocaml.org" }

let of_edn ~dir ~file v =
  let c = { file; path = [] } in
  let ps = map c v in
  check_keys c ps
    [ "name"; "version"; "paths"; "deps"; "targets"; "release"; "flags"; "mvn/repos"; "opam/repos"; "jvm/overrides" ];
  let name = match opt c ps "name" string with Some n -> n | None -> fail c "needs a :name" in
  if name = "" || String.contains name '/' || String.contains name ' ' then fail (sub c ":name") "must be a plain name";
  let paths = Option.value ~default:[ "src" ] (opt c ps "paths" strings) in
  let targets =
    match opt c ps "targets" (fun c v -> List.map (target c ~project_paths:paths) (map c v)) with
    | Some (_ :: _ as ts) -> ts
    | Some [] | None -> [ { target_name = "lib"; kind = Library; main = None; paths; target_deps = [] } ]
  in
  let release =
    opt c ps "release" (fun c v ->
        let rs = map c v in
        check_keys c rs [ "type"; "target" ];
        let release_type =
          match opt c rs "type" keyword with
          | Some t -> (
              match release_type_of_string t with
              | Some r -> r
              | None ->
                  fail (sub c ":type") "must be one of %s"
                    (String.concat ", " (List.map (fun (n, _) -> ":" ^ n) release_types)))
          | None -> fail c "needs a :type"
        in
        let release_target = opt c rs "target" keyword in
        Option.iter
          (fun t ->
            if not (List.exists (fun x -> x.target_name = t) targets) then
              fail (sub c ":target") "names :%s, which is not one of the :targets" t)
          release_target;
        { release_type; release_target })
  in
  {
    name;
    version = Option.value ~default:"0.1.0" (opt c ps "version" string);
    dir;
    paths;
    deps = Option.value ~default:[] (opt c ps "deps" deps);
    targets;
    release;
    flags = Option.value ~default:[] (opt c ps "flags" strings);
    mvn_repos = Option.value ~default:[] (opt c ps "mvn/repos" repos);
    opam_repos = (match opt c ps "opam/repos" repos with Some (_ :: _ as r) -> r | _ -> [ default_opam_repo ]);
    overrides = Option.value ~default:[] (opt c ps "jvm/overrides" strings);
  }

let load dir =
  let file = Filename.concat dir "project.edn" in
  let text =
    match In_channel.with_open_bin file In_channel.input_all with
    | s -> s
    | exception Sys_error m -> raise (Invalid m)
  in
  match Edn.of_string text with
  | v -> of_edn ~dir ~file v
  | exception Edn.Parse_error (p, m) -> raise (Invalid (Printf.sprintf "%s:%d:%d: %s" file p.line p.col m))

let find_target p name = List.find_opt (fun t -> t.target_name = name) p.targets
let opam_deps ds = List.filter_map (fun d -> match d.source with Opam { version } -> Some (d.dep_name, version) | _ -> None) ds

let maven_deps ds =
  List.filter_map (fun d -> match d.source with Maven { group; artifact; version } -> Some (group, artifact, version) | _ -> None) ds
