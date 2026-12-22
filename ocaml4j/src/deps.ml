(* A project's dependencies: the lockfile, kept current, and what builds and runs need from it
  . *)

type t = {
  lock : Lock.t;
  class_path : string list;  (* Maven jars, for running programs *)
  libs : Build.lib list;  (* OCaml libraries, in dependency order *)
}

let home () =
  match Host.property "ocaml4j.home" with
  | Some h -> h
  | None -> failwith "ocaml4j.home is not set (run ocaml4j through its launcher script)"

(* The Jvm library: in the distribution, or built in a checkout (ocaml-lib/). *)
let jvm_lib () =
  let h = home () in
  let dir =
    List.find_opt
      (fun d -> Host.Fs.is_file (Filename.concat d "jvm.cma"))
      [ Filename.concat h "lib/ocaml/jvm"; Filename.concat h "ocaml-lib/_build" ]
  in
  match dir with
  | Some d -> { Build.lib_name = "jvm"; include_dir = d; archives = [ Filename.concat d "jvm.cma" ]; dll_dirs = [] }
  | None -> failwith ("the Jvm library is missing from " ^ h)

let all_deps (p : Project.t) = p.deps @ List.concat_map (fun (t : Project.target) -> t.target_deps) p.targets

let mvn_repos (p : Project.t) = List.map (fun (r : Project.repo) -> { Mvn.id = r.repo_name; url = r.url }) p.mvn_repos

let log fmt = Printf.ksprintf (fun m -> prerr_endline ("ocaml4j: " ^ m)) fmt

(* Resolves every dependency from project.edn and writes the lockfile. *)
let resolve ?(refresh = true) (p : Project.t) =
  let deps = all_deps p in
  List.iter
    (fun (d : Project.dep) ->
      match d.source with
      | Project.Local _ -> failwith (Printf.sprintf "local dependency %s: local dependencies are not supported yet" d.dep_name)
      | Project.Maven _ | Project.Opam _ -> ())
    deps;
  let mvn = Mvn.resolve ~repos:(mvn_repos p) (List.sort_uniq compare (Project.maven_deps deps)) in
  let opam_requests = List.sort_uniq compare (Project.opam_deps deps) in
  let opam =
    if opam_requests = [] then []
    else
      let repos = List.map (Opamdeps.repo ~refresh) p.opam_repos in
      Opamdeps.solve repos opam_requests
  in
  let lock =
    {
      Lock.deps_key = Lock.deps_key p;
      mvn = List.map (fun (a : Mvn.artifact) -> (a.coords, a.sha256)) mvn;
      opam =
        List.map
          (fun (s : Opamdeps.selection) ->
            { Lock.name = s.name; version = s.version; opam_sha256 = Pkgs.store_opam_file s.opam_file; url = s.url; checksum = s.checksum; deps = s.deps })
          opam;
    }
  in
  Lock.write p lock;
  log "resolved %d Maven artifacts and %d opam packages into %s" (List.length mvn) (List.length opam) (Filename.basename (Lock.file p));
  (lock, mvn)

(* The lockfile's dependencies, resolving first if project.edn changed them (or failing
   when [locked]). *)
let load ?(locked = false) (p : Project.t) =
  let lock, mvn =
    match Lock.read p with
    | Some l when Lock.is_current p l -> (l, Mvn.resolve_locked ~repos:(mvn_repos p) l.mvn)
    | Some _ when locked -> failwith "project.lock.edn does not match the dependencies in project.edn (run ocaml4j resolve)"
    | None when locked && all_deps p <> [] -> failwith "project.lock.edn is missing (run ocaml4j resolve)"
    | Some _ -> log "dependencies changed; resolving"; resolve ~refresh:false p
    | None -> if all_deps p = [] then ({ Lock.deps_key = Lock.deps_key p; mvn = []; opam = [] }, []) else resolve ~refresh:false p
  in
  (* opam packages: built (or found in the cache), then the findlib libraries they install
     for the project's direct dependencies, with everything those require *)
  let installed = Pkgs.install_all lock.opam in
  let direct = List.map fst (Project.opam_deps (all_deps p)) in
  let wanted = List.concat_map Pkgs.findlib_names (List.filter (fun (i : Pkgs.installed) -> List.mem i.entry.name direct) installed) in
  let libs = Pkgs.libraries installed ~stdlib:(Build.stdlib_dir ()) wanted in
  { lock; class_path = List.map (fun (a : Mvn.artifact) -> a.file) mvn; libs = jvm_lib () :: libs }

let dll_dirs d = List.sort_uniq compare (List.concat_map (fun (l : Build.lib) -> l.dll_dirs) d.libs)
