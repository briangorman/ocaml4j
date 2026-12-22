(* ocaml4j: the command-line interface. *)

let usage =
  {|usage: ocaml4j <command> [options]

commands:
  new <name>            create a project in directory <name>
  resolve               resolve the dependencies and write project.lock.edn
  deps                  list the locked dependencies (resolving if needed)
  build [target]        compile a target (default: every target)
  run [target] [-- args]  build and run an executable target (default: the first)
  test                  build and run the test targets
  clean                 remove _build

options:
  -C <dir>              run in project directory <dir> (default: .)
  -v, --verbose         print each compile step
  --locked              fail instead of resolving when project.lock.edn is out of date|}

exception Usage of string

let die fmt = Printf.ksprintf (fun m -> prerr_endline ("ocaml4j: " ^ m); exit 1) fmt

type opts = {
  mutable dir : string;
  mutable verbose : bool;
  mutable locked : bool;
  mutable rest : string list;
  mutable passthrough : string list;
}

let parse args =
  let o = { dir = "."; verbose = false; locked = false; rest = []; passthrough = [] } in
  let rec go = function
    | [] -> ()
    | "--" :: rest -> o.passthrough <- rest
    | "-C" :: d :: rest -> o.dir <- d; go rest
    | ("-v" | "--verbose") :: rest -> o.verbose <- true; go rest
    | "--locked" :: rest -> o.locked <- true; go rest
    | x :: _ when String.length x > 1 && x.[0] = '-' -> raise (Usage ("unknown option " ^ x))
    | x :: rest -> o.rest <- o.rest @ [ x ]; go rest
  in
  go args;
  o

let load o = try Project.load o.dir with Project.Invalid m -> die "%s" m

let targets_named (p : Project.t) = function
  | [] -> p.targets
  | names ->
      List.map
        (fun n ->
          let n = if String.length n > 0 && n.[0] = ':' then String.sub n 1 (String.length n - 1) else n in
          match Project.find_target p n with
          | Some t -> t
          | None -> die "no target :%s (targets: %s)" n (String.concat " " (List.map (fun (t : Project.target) -> ":" ^ t.target_name) p.targets)))
        names

let guard f =
  try f () with
  | Build.Failed m | Host.Error m | Mvn.Error m | Failure m | Project.Invalid m | Fetch.Error m | Opamdeps.Error m | Pkgs.Error m -> die "%s" m

let deps o p = guard (fun () -> Deps.load ~locked:o.locked p)

let build_targets o p ts =
  let d = deps o p in
  (d, guard (fun () -> List.map (fun t -> (t, Build.build ~verbose:o.verbose ~libs:d.libs p t)) ts))

let summary () =
  let ran, skipped = Build.stats () in
  Printf.eprintf "ocaml4j: %d compiled, %d up to date\n%!" ran skipped

(* Programs run in a new JVM started like this one, so their exit and class path are their own. *)
let run_program ?(class_path = []) ?(dll_dirs = []) prog args =
  let java = Filename.concat (Host.java_home ()) "bin/java" in
  (* the runtime's own jars (not the tool's libraries), then the project's *)
  let tool_jar j =
    let d = Filename.dirname j in
    String.ends_with ~suffix:"/ocaml4j/target/lib" d || String.ends_with ~suffix:"/ocaml4j/target" d || String.ends_with ~suffix:"/lib/tool" d
  in
  let runtime = List.filter (fun j -> not (tool_jar j)) (Host.class_path ()) in
  let cp = String.concat (Option.value ~default:":" (Host.property "path.separator")) (runtime @ class_path) in
  (* the module and native-access flags ocamlj needs, properties and memory sizes; not the
     JDK's implicit -XX flags or the class-data archive, which is tied to this class path *)
  let keep o =
    (String.starts_with ~prefix:"--" o || String.starts_with ~prefix:"-Xmx" o || String.starts_with ~prefix:"-Xss" o
     || String.starts_with ~prefix:"-D" o)
    && not (String.starts_with ~prefix:"-Docaml4j." o || String.starts_with ~prefix:"-Docamlj.cLibs" o)
  in
  let opts = List.filter keep (Host.jvm_options ()) in
  (* C stub libraries of opam packages, loaded by the runtime's native C API bridge *)
  let env = if dll_dirs = [] then [] else [ ("CAML_LD_LIBRARY_PATH", String.concat ":" dll_dirs) ] in
  Host.run_process ~env ((java :: opts) @ [ "-cp"; cp; "org.ocaml4j.launcher.Main"; prog ] @ args)

let cmd_build o =
  let p = load o in
  ignore (build_targets o p (targets_named p o.rest));
  summary ()

let cmd_run o =
  let p = load o in
  let t =
    match o.rest with
    | [] -> (
        match List.find_opt (fun (t : Project.target) -> t.kind = Executable) p.targets with
        | Some t -> t
        | None -> die "no :executable target in %s/project.edn" o.dir)
    | _ -> List.hd (targets_named p o.rest)
  in
  if t.kind <> Executable then die "target :%s is not an executable" t.target_name;
  match build_targets o p [ t ] with
  | d, [ (_, { executables = [ (_, prog) ]; _ }) ] -> exit (run_program ~class_path:d.class_path ~dll_dirs:(Deps.dll_dirs d) prog o.passthrough)
  | _ -> die "target :%s produced no program" t.target_name

let cmd_test o =
  let p = load o in
  let tests = List.filter (fun (t : Project.target) -> t.kind = Test) (targets_named p o.rest) in
  if tests = [] then die "no :test target in %s/project.edn" o.dir;
  let d, built = build_targets o p tests in
  summary ();
  let failed = ref [] in
  List.iter
    (fun (_, (out : Build.outputs)) ->
      List.iter
        (fun (name, prog) ->
          Printf.eprintf "ocaml4j: running %s\n%!" name;
          let s = run_program ~class_path:d.class_path ~dll_dirs:(Deps.dll_dirs d) prog o.passthrough in
          if s <> 0 then failed := Printf.sprintf "%s (exit %d)" name s :: !failed)
        out.executables)
    built;
  match List.rev !failed with
  | [] -> prerr_endline "ocaml4j: tests passed"
  | f -> die "tests failed: %s" (String.concat ", " f)

let cmd_resolve o =
  let p = load o in
  ignore (guard (fun () -> Deps.resolve p))

let cmd_deps o =
  let p = load o in
  let d = deps o p in
  List.iter (fun (c, _) -> Printf.printf "mvn  %s\n" c) d.lock.mvn;
  List.iter (fun (e : Lock.opam_entry) -> Printf.printf "opam %s.%s\n" e.name e.version) d.lock.opam

let cmd_clean o = Host.Fs.delete_tree (Filename.concat o.dir "_build")

let cmd_new o =
  match o.rest with
  | [ name ] ->
      let dir = Filename.concat o.dir name in
      if Host.Fs.exists dir then die "%s already exists" dir;
      let w f s = Host.Fs.write (Filename.concat dir f) s in
      w "project.edn"
        (Printf.sprintf
           {|{:name %S
 :version "0.1.0"
 :paths ["src"]
 :deps {}
 :targets {:app {:type :executable :main "Main"}
           :test {:type :test :paths ["test"]}}
 :release {:type :uberjar :target :app}}
|}
           name);
      w "src/greeting.ml" "let message name = \"Hello, \" ^ name ^ \"!\"\n";
      w "src/greeting.mli" "val message : string -> string\n";
      w "src/main.ml" (Printf.sprintf "let () = print_endline (Greeting.message %S)\n" name);
      w "test/test_greeting.ml" "let () = assert (Greeting.message \"x\" = \"Hello, x!\")\n";
      w ".gitignore" "_build/\n";
      Printf.printf "created %s\n" dir
  | _ -> raise (Usage "new needs a project name")

let () =
  let args = List.tl (Array.to_list Sys.argv) in
  try
    match args with
    | [] | ("help" | "-h" | "--help") :: _ -> print_endline usage
    | cmd :: rest -> (
        let o = parse rest in
        match cmd with
        | "new" -> cmd_new o
        | "resolve" -> cmd_resolve o
        | "deps" -> cmd_deps o
        | "build" -> cmd_build o
        | "run" -> cmd_run o
        | "test" -> cmd_test o
        | "clean" -> cmd_clean o
        | c -> raise (Usage ("unknown command " ^ c)))
  with
  | Usage m -> prerr_endline ("ocaml4j: " ^ m); prerr_endline usage; exit 2
  | Host.Error m -> die "%s" m
