exception Failed of string

let failf fmt = Printf.ksprintf (fun m -> raise (Failed m)) fmt

type modul = { name : string; ml : string option; mli : string option }

let module_name file =
  let base = Filename.remove_extension (Filename.basename file) in
  String.capitalize_ascii base

let valid_module_name n =
  n <> "" && String.for_all (function 'a' .. 'z' | 'A' .. 'Z' | '0' .. '9' | '_' | '\'' -> true | _ -> false) n
  && n.[0] >= 'A' && n.[0] <= 'Z'

let discover dirs =
  let tbl = Hashtbl.create 64 in
  let order = ref [] in
  List.iter
    (fun dir ->
      if Host.Fs.is_dir dir then
        List.iter
          (fun rel ->
            let file = Host.Fs.absolute (Filename.concat dir rel) in
            let ext = Filename.extension rel in
            match ext with
            | ".ml" | ".mli" ->
                let name = module_name rel in
                if not (valid_module_name name) then failf "%s: %S is not a valid module name" file name;
                let m = match Hashtbl.find_opt tbl name with Some m -> m | None -> order := name :: !order; { name; ml = None; mli = None } in
                let dup other = failf "module %s is defined twice: %s and %s" name other file in
                let m =
                  if ext = ".ml" then (Option.iter dup m.ml; { m with ml = Some file })
                  else (Option.iter dup m.mli; { m with mli = Some file })
                in
                Hashtbl.replace tbl name m
            | ".mll" | ".mly" ->
                failf "%s: %s files are not built by this version of ocaml4j (generate the .ml file and add it instead)" file ext
            | _ -> ())
          (Host.Fs.walk dir))
    dirs;
  List.rev_map (Hashtbl.find tbl) !order |> List.sort (fun a b -> compare a.name b.name)

(* {1 State} *)

module State = struct
  type t = { file : string; keys : (string, string) Hashtbl.t; deps : (string, string list) Hashtbl.t; mutable dirty : bool }

  let load file =
    let st = { file; keys = Hashtbl.create 64; deps = Hashtbl.create 64; dirty = false } in
    (if Host.Fs.is_file file then
       match Edn.of_string (Host.Fs.read file) with
       | Edn.Map _ as m ->
           (match Edn.find m (Edn.kw "keys") with
            | Some (Edn.Map ps) -> List.iter (function Edn.String k, Edn.String v -> Hashtbl.replace st.keys k v | _ -> ()) ps
            | _ -> ());
           (match Edn.find m (Edn.kw "deps") with
            | Some (Edn.Map ps) ->
                List.iter
                  (function
                    | Edn.String k, Edn.Vector vs ->
                        Hashtbl.replace st.deps k (List.filter_map (function Edn.String s -> Some s | _ -> None) vs)
                    | _ -> ())
                  ps
            | _ -> ())
       | _ | (exception Edn.Parse_error _) -> () (* a damaged state only costs a full rebuild *));
    st

  let sorted tbl f = Hashtbl.fold (fun k v acc -> (Edn.String k, f v) :: acc) tbl [] |> List.sort compare

  let save st =
    if st.dirty then (
      let v =
        Edn.Map
          [ (Edn.kw "version", Edn.Int 1);
            (Edn.kw "keys", Edn.Map (sorted st.keys (fun v -> Edn.String v)));
            (Edn.kw "deps", Edn.Map (sorted st.deps (fun l -> Edn.Vector (List.map (fun s -> Edn.String s) l)))) ]
      in
      Host.Fs.write st.file (Edn.pretty v ^ "\n");
      st.dirty <- false)
end

type env = { state : State.t; stdlib : string; prims : string option; verbose : bool }

(* Each output is counted once per run, though several targets check the library's tasks. *)
let counted = Hashtbl.create 64
let ran = ref 0
let skipped = ref 0
let count r output = if not (Hashtbl.mem counted output) then (Hashtbl.replace counted output (); incr r)
let stats () = (!ran, !skipped)

let stdlib_dir () =
  match Host.property "ocaml4j.stdlib" with
  | Some d -> d
  | None -> ( match Host.getenv "OCAML4J_STDLIB" with Some d -> d | None -> Config.standard_library)

let config env ~include_dirs ~flags = { Compiler.stdlib = env.stdlib; include_dirs; flags; prims = env.prims }

(* Module names a source refers to, cached by the source's digest. *)
let source_deps env cfg file =
  let digest = Host.sha256_file file in
  let key = Compiler.version ^ "|" ^ String.concat " " cfg.Compiler.flags ^ "|" ^ digest in
  match Hashtbl.find_opt env.state.deps key with
  | Some d -> d
  | None -> (
      match Compiler.dependencies cfg ~source:file with
      | Ok d ->
          Hashtbl.replace env.state.deps key d;
          env.state.dirty <- true;
          d
      | Error diag -> raise (Failed diag))

(* Depth-first topological order; a cycle is reported with its modules. *)
let topo_sort (mods : modul list) (deps : string -> string list) =
  let state = Hashtbl.create 64 in
  let out = ref [] in
  let rec visit path m =
    match Hashtbl.find_opt state m.name with
    | Some `Done -> ()
    | Some `Active ->
        let rec upto = function [] -> [] | x :: rest -> if x = m.name then [ x ] else x :: upto rest in
        failf "modules depend on each other in a cycle: %s" (String.concat " -> " (List.rev (m.name :: upto path)))
    | None ->
        Hashtbl.replace state m.name `Active;
        List.iter (fun d -> match List.find_opt (fun x -> x.name = d) mods with Some x -> visit (m.name :: path) x | None -> ()) (deps m.name);
        Hashtbl.replace state m.name `Done;
        out := m :: !out
  in
  List.iter (visit []) mods;
  List.rev !out

(* The .cmi a module name resolves to on the include path, for keys. *)
let find_cmi dirs name =
  let base = String.uncapitalize_ascii name ^ ".cmi" in
  List.find_map (fun d -> let f = Filename.concat d base in if Sys.file_exists f then Some f else None) dirs

(* Sources are named relative to the current directory when inside it, as in messages from
   ocamlc run by hand: "File "src/main.ml", line 3". *)
let display path =
  let cwd = Sys.getcwd () in
  let prefix = if String.ends_with ~suffix:"/" cwd then cwd else cwd ^ "/" in
  if String.starts_with ~prefix path then String.sub path (String.length prefix) (String.length path - String.length prefix)
  else path

let compile_modules env ~obj_dir ~include_dirs ~flags mods =
  Host.Fs.mkdirs obj_dir;
  let include_dirs = obj_dir :: include_dirs in
  let cfg = config env ~include_dirs ~flags in
  let deps_of = Hashtbl.create 64 in
  List.iter
    (fun m ->
      let files = List.filter_map Fun.id [ m.mli; m.ml ] in
      let d = List.concat_map (source_deps env cfg) files |> List.sort_uniq compare |> List.filter (( <> ) m.name) in
      Hashtbl.replace deps_of m.name d)
    mods;
  let ordered = topo_sort mods (Hashtbl.find deps_of) in
  let digest_of_cmi name =
    match find_cmi (include_dirs @ [ env.stdlib ]) name with Some f -> name ^ "=" ^ Host.sha256_file f | None -> name ^ "=absent"
  in
  let task ~kind ~source ~output ~extra f =
    let key =
      Host.sha256
        (String.concat "\n"
           ([ "v1"; kind; Compiler.version; String.concat " " flags; String.concat ":" include_dirs; Host.sha256_file source ]
           @ extra))
    in
    let st = env.state in
    if Hashtbl.find_opt st.keys output = Some key && Sys.file_exists output then count skipped output
    else (
      if env.verbose then Printf.eprintf "  %s %s\n%!" kind (display source);
      let r = f () in
      if r.Compiler.diagnostics <> "" then prerr_string r.diagnostics;
      if not r.ok then (
        Hashtbl.remove st.keys output;
        st.dirty <- true;
        raise (Failed (Printf.sprintf "compiling %s failed" (display source))));
      count ran output;
      Hashtbl.replace st.keys output key;
      st.dirty <- true)
  in
  List.iter
    (fun m ->
      let prefix = Filename.concat obj_dir (String.uncapitalize_ascii m.name) in
      let dep_digests = List.map digest_of_cmi (Hashtbl.find deps_of m.name) in
      Option.iter
        (fun mli ->
          task ~kind:"intf" ~source:mli ~output:(prefix ^ ".cmi") ~extra:dep_digests (fun () ->
              Compiler.interface cfg ~source:(display mli) ~output_prefix:prefix))
        m.mli;
      Option.iter
        (fun ml ->
          (* with an .mli, the implementation is checked against its .cmi *)
          let own = if m.mli <> None then [ digest_of_cmi m.name ] else [] in
          task ~kind:"impl" ~source:ml ~output:(prefix ^ ".cmo") ~extra:(own @ dep_digests) (fun () ->
              Compiler.implementation cfg ~source:(display ml) ~output_prefix:prefix))
        m.ml)
    ordered;
  ordered

type outputs = { library : string option; executables : (string * string) list }

let prims_file build_dir =
  let f = Filename.concat build_dir ".ocaml4j/primitives" in
  ignore (Host.Fs.write_if_changed f (String.concat "\n" (Host.primitives ()) ^ "\n"));
  f

(* An output whose key matches is not rebuilt. *)
let produce env ~output ~inputs f =
  let key = Host.sha256 (String.concat "\n" ("v1" :: Compiler.version :: List.map (fun i -> i ^ "=" ^ Host.sha256_file i) inputs)) in
  let st = env.state in
  if Hashtbl.find_opt st.keys output = Some key && Sys.file_exists output then count skipped output
  else (
    if env.verbose then Printf.eprintf "  link %s\n%!" output;
    let r = f () in
    if r.Compiler.diagnostics <> "" then prerr_string r.diagnostics;
    if not r.ok then raise (Failed (Printf.sprintf "building %s failed" output));
    count ran output;
    Hashtbl.replace st.keys output key;
    st.dirty <- true)

let cmo obj_dir m = Filename.concat obj_dir (String.uncapitalize_ascii m.name ^ ".cmo")

type lib = { lib_name : string; include_dir : string; archives : string list; dll_dirs : string list }

let build ?(verbose = false) ?(libs = []) (p : Project.t) (t : Project.target) =
  let build_dir = Filename.concat p.dir "_build" in
  Host.Fs.mkdirs build_dir;
  let env = { state = State.load (Filename.concat build_dir "ocaml4j.state.edn"); stdlib = stdlib_dir (); prims = Some (prims_file build_dir); verbose } in
  let abs = List.map (fun d -> Host.Fs.absolute (Filename.concat p.dir d)) in
  Fun.protect ~finally:(fun () -> State.save env.state) @@ fun () ->
  (* the project library: its paths, minus the executables' main modules *)
  let mains = List.filter_map (fun (t : Project.target) -> if t.kind = Executable then t.main else None) p.targets in
  let lib_dir = Filename.concat build_dir "obj/lib" in
  let lib_mods = discover (abs p.paths) in
  let lib_includes = List.map (fun l -> l.include_dir) libs in
  let lib_archives = List.concat_map (fun l -> l.archives) libs in
  let lib_order = compile_modules env ~obj_dir:lib_dir ~include_dirs:lib_includes ~flags:p.flags lib_mods in
  let lib_objs = List.filter (fun m -> m.ml <> None && not (List.mem m.name mains)) lib_order in
  let cma = Filename.concat build_dir (p.name ^ ".cma") in
  let lib_cfg = config env ~include_dirs:(lib_dir :: lib_includes) ~flags:p.flags in
  (* the linker checks primitives against the C stub libraries it finds on the include path *)
  let dll_dirs = List.sort_uniq compare (List.concat_map (fun l -> l.dll_dirs) libs) in
  let link_cfg = config env ~include_dirs:((lib_dir :: lib_includes) @ dll_dirs) ~flags:p.flags in
  produce env ~output:cma ~inputs:(List.map (cmo lib_dir) lib_objs) (fun () ->
      Compiler.library lib_cfg ~objects:(List.map (cmo lib_dir) lib_objs) ~output:cma);
  let exe name objs =
    let out = Filename.concat build_dir (name ^ ".byte") in
    Host.Fs.mkdirs (Filename.dirname out);
    let objects = lib_archives @ (cma :: objs) in
    produce env ~output:out ~inputs:objects (fun () -> Compiler.link link_cfg ~objects ~output:out ());
    (name, out)
  in
  let find_main mods name =
    match List.find_opt (fun m -> m.name = name) mods with
    | Some m when m.ml <> None -> m
    | _ -> failf "target :%s: no module %s in %s" t.target_name name (String.concat ", " t.paths)
  in
  match t.kind with
  | Library -> { library = Some cma; executables = [] }
  | Executable ->
      let main = find_main lib_order (Option.get t.main) in
      { library = Some cma; executables = [ exe t.target_name [ cmo lib_dir main ] ] }
  | Test ->
      let own_paths = List.filter (fun d -> not (List.mem d p.paths)) t.paths in
      let obj_dir = Filename.concat build_dir ("obj/" ^ t.target_name) in
      let own = discover (abs own_paths) in
      List.iter
        (fun m -> if List.exists (fun l -> l.name = m.name) lib_mods then failf "target :%s: module %s is also in the library" t.target_name m.name)
        own;
      let order = compile_modules env ~obj_dir ~include_dirs:(lib_dir :: lib_includes) ~flags:p.flags own in
      let impls = List.filter (fun m -> m.ml <> None) order in
      (* entry points: :main, or every module no other test module uses *)
      let used = Hashtbl.create 16 in
      List.iter
        (fun m ->
          List.iter
            (fun f -> List.iter (fun d -> Hashtbl.replace used d ()) (source_deps env (config env ~include_dirs:[] ~flags:p.flags) f))
            (List.filter_map Fun.id [ m.ml; m.mli ]))
        own;
      let entries =
        match t.main with
        | Some n -> [ find_main order n ]
        | None -> List.filter (fun m -> not (Hashtbl.mem used m.name)) impls
      in
      let exes =
        List.map
          (fun e ->
            (* the entry's own dependencies among the test modules, in order, then the entry *)
            let objs = List.filter (fun m -> m.name <> e.name && not (List.exists (fun x -> x.name = m.name) entries)) impls in
            exe (t.target_name ^ "/" ^ String.uncapitalize_ascii e.name) (List.map (cmo obj_dir) (objs @ [ e ])))
          entries
      in
      { library = Some cma; executables = exes }
