(* Building opam packages the way opam does, reusing opam's code: the
   package's own build and install commands (opam-format's OpamFilter expands them), its
   patches (OpamFilename.patch) and the .install file its build writes (OpamFile.Dot_install).
   The commands run the real build tools (dune, topkg, make) with a native OCaml toolchain; the
   bytecode they produce runs unchanged on ocaml4j, and C stubs load through the runtime's
   native C API bridge. This first pass needs that toolchain; JVM-only builds come later.

   Each package is installed into its own prefix in the global cache,
   ~/.ocaml4j/pkgs/NAME.VERSION-KEY, where KEY covers the opam file, the source checksums, the
   toolchain and the keys of the packages it depends on. *)

exception Error of string

let failf fmt = Printf.ksprintf (fun m -> raise (Error m)) fmt
let log fmt = Printf.ksprintf (fun m -> prerr_endline ("ocaml4j: " ^ m)) fmt
let cache sub = Filename.concat (Opamdeps.cache_dir ()) sub

(* {1 The native toolchain} *)

type toolchain = { bin : string; ocaml_version : string; stdlib : string }

let toolchain =
  lazy
    (let on_path =
       match Host.getenv "PATH" with Some p -> String.split_on_char ':' p | None -> []
     in
     let candidates =
       List.filter_map Fun.id [ Host.property "ocaml4j.toolchain"; Host.getenv "OCAML4J_TOOLCHAIN" ] @ on_path
     in
     let check dir =
       let ocamlc = Filename.concat dir "ocamlc" in
       if not (Host.Fs.is_file ocamlc) then None
       else
         match Host.process_output [ ocamlc; "-vnum" ] with
         | 0, v when String.trim v = Compiler.version -> (
             match Host.process_output [ ocamlc; "-where" ] with
             | 0, w -> Some { bin = dir; ocaml_version = String.trim v; stdlib = String.trim w }
             | _ -> None)
         | _ -> None
     in
     match List.find_map check candidates with
     | Some t -> t
     | None ->
         failf
           "building opam packages needs a native OCaml %s compiler (this version of ocaml4j runs the packages' own \
            builds). Set OCAML4J_TOOLCHAIN to its bin directory, for instance after\n\
           \  opam switch create ocaml4j-toolchain ocaml-base-compiler.%s --no-switch\n\
            with OCAML4J_TOOLCHAIN=$(opam var --switch=ocaml4j-toolchain bin)"
           Compiler.version Compiler.version)

(* {1 Sources} *)

let opam_file_of_sha sha = cache ("opam/" ^ sha ^ ".opam")

(* Stores an opam file under its digest, so builds don't need the repository. *)
let store_opam_file file =
  let contents = Host.Fs.read file in
  let sha = Host.sha256 contents in
  ignore (Host.Fs.write_if_changed (opam_file_of_sha sha) contents);
  sha

let read_opam (e : Lock.opam_entry) =
  let f = opam_file_of_sha e.opam_sha256 in
  if not (Host.Fs.is_file f) then failf "%s.%s: its opam file is not in the cache (run ocaml4j resolve)" e.name e.version;
  OpamFile.OPAM.read_from_string ~filename:(OpamFile.make (OpamFilename.raw f)) (Host.Fs.read f)

let url_basename url =
  let u = match String.index_opt url '?' with Some i -> String.sub url 0 i | None -> url in
  let u = match String.index_opt u '#' with Some i -> String.sub u 0 i | None -> u in
  Filename.basename u

(* Downloads, by first checksum: identical archives are shared. *)
let archive_path ~url ~checksum =
  let id = match checksum with c :: _ -> Host.sha256 c | [] -> Host.sha256 url in
  cache (Printf.sprintf "archives/%s/%s" (String.sub id 0 16) (url_basename url))

let opam_url u = OpamUrl.to_string (OpamFile.URL.url u)
let opam_checksums u = List.map OpamHash.to_string (OpamFile.URL.checksum u)

(* Everything a set of packages downloads: their archives and extra sources. *)
let downloads entries =
  List.concat_map
    (fun (e : Lock.opam_entry) ->
      let main = if e.url = "" then [] else [ (e.url, e.checksum) ] in
      let extra = List.map (fun (_, u) -> (opam_url u, opam_checksums u)) (OpamFile.OPAM.extra_sources (read_opam e)) in
      main @ extra)
    entries

let fetch_all entries =
  let missing =
    List.filter (fun (url, checksum) -> not (Host.Fs.is_file (archive_path ~url ~checksum))) (downloads entries)
    |> List.sort_uniq compare
  in
  if missing <> [] then (
    log "downloading %d source archive%s" (List.length missing) (if List.length missing = 1 then "" else "s");
    let pairs = List.map (fun (url, checksum) -> (url, archive_path ~url ~checksum ^ ".unchecked")) missing in
    (try Fetch.download_all pairs with Fetch.Error m -> failf "%s" m);
    List.iter
      (fun (url, checksum) ->
        let dest = archive_path ~url ~checksum in
        let tmp = dest ^ ".unchecked" in
        (try Fetch.check ~file:tmp checksum
         with Fetch.Error m -> (try Sys.remove tmp with Sys_error _ -> ()); failf "%s: %s" url m);
        Sys.rename tmp dest)
      missing)

(* {1 Builds} *)

type installed = { entry : Lock.opam_entry; prefix : string }

let lib_dir p = Filename.concat p "lib"
let stublibs_dir p = Filename.concat p "lib/stublibs"
let done_marker p = Filename.concat p ".ocaml4j-installed"

let key (t : toolchain) (e : Lock.opam_entry) dep_prefixes =
  Host.sha256
    (String.concat "\n"
       ([ "v1"; t.ocaml_version; t.bin; e.name; e.version; e.opam_sha256; e.url ] @ e.checksum
       @ List.sort compare (List.map Filename.basename dep_prefixes)))

(* opam's variables for the package being built (see opam's manual, "Variables"). *)
let variables (t : toolchain) (e : Lock.opam_entry) ~prefix ~build_dir ~(deps : installed list) v =
  let open OpamTypes in
  let s x = Some (S x) and b x = Some (B x) in
  let var = OpamVariable.to_string (OpamVariable.Full.variable v) in
  let global = function
    | "prefix" | "switch" | "root" -> s prefix
    | "lib" -> s (lib_dir prefix)
    | "stublibs" -> s (stublibs_dir prefix)
    | "toplevel" -> s (Filename.concat prefix "lib/toplevel")
    | "bin" -> s (Filename.concat prefix "bin")
    | "sbin" -> s (Filename.concat prefix "sbin")
    | "share" -> s (Filename.concat prefix "share")
    | "etc" -> s (Filename.concat prefix "etc")
    | "doc" -> s (Filename.concat prefix "doc")
    | "man" -> s (Filename.concat prefix "man")
    | "libexec" -> s (lib_dir prefix)
    | "jobs" -> s (string_of_int (Host.processors ()))
    | "make" -> s "make"
    | "user" -> s (Option.value ~default:"user" (Host.property "user.name"))
    | "group" -> s "users"
    | "with-test" | "with-doc" | "with-dev-setup" | "dev" | "pinned" -> b false
    | "post" -> b false
    | "build" -> s build_dir
    | x -> Option.map (fun v -> S v) (Opamdeps.platform_var x)
  in
  let package name var =
    let self = name = e.name in
    let dep = List.find_opt (fun d -> d.entry.name = name) deps in
    match (name, var) with
    | "ocaml", "version" | "ocaml", "compiler" -> s t.ocaml_version
    | "ocaml", ("native" | "native-dynlink" | "native-tools") -> b true
    | "ocaml", "preinstalled" -> b false
    | "ocaml", "lib" -> s t.stdlib
    | "ocaml", "installed" -> b true
    | _, "installed" -> b (self || dep <> None || List.mem name Opamdeps.provided)
    | _, "name" when self || dep <> None -> s name
    | _, "version" when self -> s e.version
    | _, "version" -> Option.map (fun d -> S d.entry.version) dep
    | _, ("pinned" | "dev") -> b false
    | _, "build" when self -> s build_dir
    | _, ("depends" | "hash" | "build-id") when self -> s ""
    | _, _ -> (
        let p = if self then Some prefix else Option.map (fun d -> d.prefix) dep in
        match p with
        | None -> None
        | Some p -> (
            match var with
            | "lib" | "libexec" -> s (Filename.concat (lib_dir p) name)
            | "share" -> s (Filename.concat p ("share/" ^ name))
            | "doc" -> s (Filename.concat p ("doc/" ^ name))
            | "etc" -> s (Filename.concat p ("etc/" ^ name))
            | "bin" -> s (Filename.concat p "bin")
            | "sbin" -> s (Filename.concat p "sbin")
            | "toplevel" -> s (Filename.concat p "lib/toplevel")
            | "stublibs" -> s (stublibs_dir p)
            | "man" -> s (Filename.concat p "man")
            | _ -> None))
  in
  match OpamVariable.Full.scope v with
  | OpamVariable.Full.Global -> (
      match var with "name" -> s e.name | "version" -> s e.version | _ -> global var)
  | OpamVariable.Full.Self -> package e.name var
  | OpamVariable.Full.Package n -> package (OpamPackage.Name.to_string n) var

(* The environment the commands run in: the dependencies' tools and libraries before the
   toolchain's, and a findlib configuration that sees only them and the compiler's libraries. *)
let command_env (t : toolchain) ~prefix ~build_dir ~(deps : installed list) =
  let sep = ":" in
  let dep_bins = List.map (fun d -> Filename.concat d.prefix "bin") deps in
  let dep_libs = List.map (fun d -> lib_dir d.prefix) deps in
  let path = String.concat sep (dep_bins @ [ t.bin ] @ Option.to_list (Host.getenv "PATH")) in
  let conf = Filename.concat build_dir ".ocaml4j-findlib.conf" in
  Host.Fs.write conf
    (Printf.sprintf "destdir=%S\npath=%S\nldconf=\"ignore\"\nocamlc=\"ocamlc.opt\"\nocamlopt=\"ocamlopt.opt\"\nocamldep=\"ocamldep.opt\"\n"
       (lib_dir prefix)
       (String.concat sep (dep_libs @ [ lib_dir prefix; t.stdlib ])));
  [ ("PATH", path); ("OCAMLPATH", String.concat sep (dep_libs @ [ lib_dir prefix ])); ("OCAMLFIND_CONF", conf);
    ("OCAMLFIND_DESTDIR", lib_dir prefix); ("OCAMLFIND_LDCONF", "ignore");
    ("CAML_LD_LIBRARY_PATH", String.concat sep (List.map (fun d -> stublibs_dir d.prefix) deps @ [ stublibs_dir prefix; Filename.concat t.stdlib "stublibs" ]));
    ("OPAM_SWITCH_PREFIX", prefix); ("OPAM_PACKAGE_NAME", ""); ("OPAM_PACKAGE_VERSION", "");
    ("OCAMLRUNPARAM", ""); ("DUNE_CACHE", "disabled"); ("INSIDE_DUNE", "") ]

let tail_of_file f n =
  let lines = try String.split_on_char '\n' (Host.Fs.read f) with Host.Error _ -> [] in
  let len = List.length lines in
  String.concat "\n" (List.filteri (fun i _ -> i >= len - n) lines)

(* Copies what a .install file lists into the prefix, as opam-installer does. *)
let install_dot_install (e : Lock.opam_entry) ~build_dir ~prefix file =
  let module I = OpamFile.Dot_install in
  let inst = I.read_from_string ~filename:(OpamFile.make (OpamFilename.raw file)) (Host.Fs.read file) in
  let copy ~exec dst_dir (src, dst) =
    let src_name = OpamFilename.Base.to_string src.OpamTypes.c in
    let src_path = Filename.concat build_dir src_name in
    if not (Sys.file_exists src_path) then (
      if not src.optional then failf "%s.%s: %s lists %s, which the build did not produce" e.name e.version (Filename.basename file) src_name)
    else
      let dst_name = match dst with Some d -> OpamFilename.Base.to_string d | None -> Filename.basename src_name in
      let target = Filename.concat dst_dir dst_name in
      Host.Fs.mkdirs (Filename.dirname target);
      Host.Fs.copy src_path target;
      if exec then Unix.chmod target 0o755
  in
  let p = Filename.concat prefix in
  let pkg d = Filename.concat (p d) e.name in
  List.iter (copy ~exec:false (pkg "lib")) (I.lib inst);
  List.iter (copy ~exec:true (pkg "lib")) (I.libexec inst);
  List.iter (copy ~exec:false (p "lib")) (I.lib_root inst);
  List.iter (copy ~exec:true (p "lib")) (I.libexec_root inst);
  List.iter (copy ~exec:false (p "lib/stublibs")) (I.stublibs inst);
  List.iter (copy ~exec:false (p "lib/toplevel")) (I.toplevel inst);
  List.iter (copy ~exec:true (p "bin")) (I.bin inst);
  List.iter (copy ~exec:true (p "sbin")) (I.sbin inst);
  List.iter (copy ~exec:false (pkg "share")) (I.share inst);
  List.iter (copy ~exec:false (p "share")) (I.share_root inst);
  List.iter (copy ~exec:false (pkg "etc")) (I.etc inst)

let build_one (t : toolchain) (e : Lock.opam_entry) ~prefix ~(deps : installed list) =
  let opam = read_opam e in
  let work = cache ("tmp/" ^ Filename.basename prefix) in
  Host.Fs.delete_tree work;
  Host.Fs.delete_tree prefix;
  Host.Fs.mkdirs prefix;
  Host.Fs.mkdirs work;
  let build_log = Filename.concat prefix "build.log" in
  let build_dir =
    if e.url = "" then (Host.Fs.mkdirs (Filename.concat work "src"); Filename.concat work "src")
    else Fetch.extract ~archive:(archive_path ~url:e.url ~checksum:e.checksum) ~dest:(Filename.concat work "src")
  in
  List.iter
    (fun (name, u) ->
      Host.Fs.copy (archive_path ~url:(opam_url u) ~checksum:(opam_checksums u)) (Filename.concat build_dir (OpamFilename.Base.to_string name)))
    (OpamFile.OPAM.extra_sources opam);
  let env = variables t e ~prefix ~build_dir ~deps in
  List.iter
    (fun (patch, filter) ->
      if OpamFilter.opt_eval_to_bool env filter then
        let file = OpamFilename.Op.(OpamFilename.Dir.of_string build_dir // OpamFilename.Base.to_string patch) in
        match OpamFilename.patch ~allow_unclean:true (`Patch_file file) (OpamFilename.Dir.of_string build_dir) with
        | Ok _ -> ()
        | Error ex -> failf "%s.%s: patch %s failed: %s" e.name e.version (OpamFilename.Base.to_string patch) (Printexc.to_string ex))
    (OpamFile.OPAM.patches opam);
  List.iter
    (fun f -> OpamFilter.expand_interpolations_in_file env (OpamFilename.create (OpamFilename.Dir.of_string build_dir) f))
    (OpamFile.OPAM.substs opam);
  let process_env = command_env t ~prefix ~build_dir ~deps in
  (* the program is looked up on the build's PATH (ProcessBuilder would use the tool's own) *)
  let search_path = String.split_on_char ':' (List.assoc "PATH" process_env) in
  let resolve = function
    | prog :: args when not (String.contains prog '/') -> (
        match List.find_opt (fun d -> d <> "" && Host.Fs.is_file (Filename.concat d prog)) search_path with
        | Some d -> Filename.concat d prog :: args
        | None -> prog :: args)
    | cmd -> cmd
  in
  let run cmd =
    let cmd = resolve cmd in
    Host.Fs.write_if_changed build_log "" |> ignore;
    let oc = open_out_gen [ Open_append; Open_creat ] 0o644 build_log in
    output_string oc ("+ " ^ String.concat " " cmd ^ "\n");
    close_out oc;
    let status = try Host.run_process ~cwd:build_dir ~env:process_env ~log:build_log cmd with Host.Error m -> failf "%s" m in
    if status <> 0 then
      failf "%s.%s: %s exited with status %d. The end of %s:\n%s%s" e.name e.version (String.concat " " cmd) status build_log
        (tail_of_file build_log 25)
        (match OpamFile.OPAM.depexts opam with
         | [] -> ""
         | d ->
             "\nThe package needs these system packages: "
             ^ String.concat ", " (List.concat_map (fun (s, _) -> List.map OpamSysPkg.to_string (OpamSysPkg.Set.elements s)) d))
  in
  List.iter run (OpamFilter.commands env (OpamFile.OPAM.build opam));
  List.iter run (OpamFilter.commands env (OpamFile.OPAM.install opam));
  let dot_install = Filename.concat build_dir (e.name ^ ".install") in
  if Sys.file_exists dot_install then install_dot_install e ~build_dir ~prefix dot_install;
  Host.Fs.delete_tree work

(* Builds (or finds in the cache) every package of the lockfile, in dependency order. *)
let install_all (entries : Lock.opam_entry list) =
  if entries = [] then []
  else (
    let t = Lazy.force toolchain in
    fetch_all entries;
    let by_name = Hashtbl.create 32 in
    List.fold_left
      (fun acc (e : Lock.opam_entry) ->
        let deps =
          List.filter_map
            (fun n -> match Hashtbl.find_opt by_name n with Some d -> Some d | None -> failf "%s needs %s, which the lockfile does not list before it" e.name n)
            e.deps
        in
        (* the packages a build sees: its dependencies and theirs *)
        let rec closure seen = function
          | [] -> seen
          | d :: rest -> if List.memq d seen then closure seen rest else closure (d :: seen) (List.filter_map (fun n -> Hashtbl.find_opt by_name n) d.entry.deps @ rest)
        in
        let deps = List.rev (closure [] deps) in
        let k = key t e (List.map (fun d -> d.prefix) deps) in
        let prefix = cache (Printf.sprintf "pkgs/%s.%s-%s" e.name e.version (String.sub k 0 16)) in
        if not (Host.Fs.is_file (done_marker prefix)) then (
          log "building %s.%s" e.name e.version;
          build_one t e ~prefix ~deps;
          Host.Fs.write (done_marker prefix) (k ^ "\n"));
        let i = { entry = e; prefix } in
        Hashtbl.replace by_name e.name i;
        acc @ [ i ])
      [] entries)

(* {1 Libraries, through findlib's META files} *)

let findlib_init (pkgs : installed list) ~stdlib =
  let conf = cache "findlib.conf" in
  ignore (Host.Fs.write_if_changed conf "");
  Findlib.init ~config:conf ~env_ocamlpath:(String.concat ":" (List.map (fun p -> lib_dir p.prefix) pkgs @ [ stdlib ]))
    ~env_ocamlfind_destdir:"" ~env_ocamlfind_metadir:"" ~env_ocamlfind_commands:"" ~env_camllib:stdlib ~env_ldconf:"ignore" ()

(* Top-level findlib packages an opam package installed (directories of its prefix with a META). *)
let findlib_names (i : installed) =
  let l = lib_dir i.prefix in
  if not (Host.Fs.is_dir l) then []
  else List.filter (fun d -> Host.Fs.is_file (Filename.concat l (d ^ "/META"))) (Host.Fs.list l)

(* The libraries to link for [wanted] findlib packages: their archives and those of everything
   they require, in link order. *)
let libraries (pkgs : installed list) ~stdlib wanted : Build.lib list =
  if wanted = [] then []
  else (
    findlib_init pkgs ~stdlib;
    let ancestors preds =
      try Findlib.package_deep_ancestors preds wanted
      with Fl_package_base.No_such_package (p, why) -> failf "no OCaml library %s%s" p (if why = "" then "" else " (" ^ why ^ ")")
    in
    (* threads, as ocamlfind -thread: the mt predicates select its implementation *)
    let preds = if List.exists (fun p -> p = "threads" || p = "threads.posix") (ancestors [ "byte" ]) then [ "byte"; "mt"; "mt_posix" ] else [ "byte" ] in
    let deep = ancestors preds in
    let stublibs = List.map (fun p -> stublibs_dir p.prefix) pkgs @ [ Filename.concat stdlib "stublibs" ] in
    List.map
      (fun name ->
        let dir = Findlib.package_directory name in
        let archives =
          match Findlib.package_property preds name "archive" with
          | a -> List.filter (fun s -> s <> "") (String.split_on_char ' ' (String.trim a))
          | exception Not_found -> []
        in
        { Build.lib_name = name; include_dir = dir; archives = List.map (fun a -> Findlib.resolve_path ~base:dir a) archives; dll_dirs = stublibs })
      deep)
