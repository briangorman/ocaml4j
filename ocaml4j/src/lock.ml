type opam_entry = { name : string; version : string; opam_sha256 : string; url : string; checksum : string list; deps : string list }
type t = { deps_key : string; mvn : (string * string) list; opam : opam_entry list }

let dep_edn (d : Project.dep) =
  let v =
    match d.source with
    | Opam { version } -> Edn.Map [ (Edn.kw "opam/version", match version with Some v -> Edn.String v | None -> Edn.Nil) ]
    | Maven { group; artifact; version } -> Edn.Map [ (Edn.kw "mvn/version", Edn.String (group ^ "/" ^ artifact ^ "@" ^ version)) ]
    | Local { root } -> Edn.Map [ (Edn.kw "local/root", Edn.String root) ]
  in
  Edn.Vector [ Edn.Symbol d.dep_name; v ]

let deps_key (p : Project.t) =
  let all = p.deps @ List.concat_map (fun (t : Project.target) -> t.target_deps) p.targets in
  let repos rs = Edn.Vector (List.map (fun (r : Project.repo) -> Edn.Vector [ Edn.String r.repo_name; Edn.String r.url ]) rs) in
  let canonical =
    Edn.Vector
      [ Edn.Vector (List.sort compare (List.map dep_edn all)); repos p.mvn_repos; repos p.opam_repos;
        Edn.Vector (List.map (fun s -> Edn.String s) p.overrides); Edn.String Compiler.version ]
  in
  Host.sha256 (Edn.to_string canonical)

let file (p : Project.t) = Filename.concat p.dir "project.lock.edn"

let to_edn l =
  let k = Edn.kw and s x = Edn.String x in
  Edn.Map
    [ (k "version", Edn.Int 1); (k "ocaml", s Compiler.version); (k "deps-key", s l.deps_key);
      (k "mvn", Edn.Vector (List.map (fun (c, h) -> Edn.Map [ (k "coords", s c); (k "sha256", s h) ]) l.mvn));
      ( k "opam",
        Edn.Vector
          (List.map
             (fun e ->
               Edn.Map
                 [ (k "name", s e.name); (k "version", s e.version); (k "opam-sha256", s e.opam_sha256); (k "url", s e.url);
                   (k "checksum", Edn.Vector (List.map s e.checksum)); (k "deps", Edn.Vector (List.map s e.deps)) ])
             l.opam) ) ]

let write p l = ignore (Host.Fs.write_if_changed (file p) (Edn.pretty (to_edn l) ^ "\n"))

let read p =
  let f = file p in
  if not (Host.Fs.is_file f) then None
  else
    let bad m = raise (Project.Invalid (Printf.sprintf "%s: %s (delete it and run ocaml4j resolve)" f m)) in
    let v = try Edn.of_string (Host.Fs.read f) with Edn.Parse_error (pos, m) -> bad (Printf.sprintf "%d:%d: %s" pos.line pos.col m) in
    let get m key = match Edn.find m (Edn.kw key) with Some x -> x | None -> bad ("missing :" ^ key) in
    let str = function Edn.String x -> x | _ -> bad "expected a string" in
    let vec = function Edn.Vector xs -> xs | _ -> bad "expected a vector" in
    Some
      {
        deps_key = str (get v "deps-key");
        mvn = List.map (fun m -> (str (get m "coords"), str (get m "sha256"))) (vec (get v "mvn"));
        opam =
          List.map
            (fun m ->
              { name = str (get m "name"); version = str (get m "version"); opam_sha256 = str (get m "opam-sha256"); url = str (get m "url");
                checksum = List.map str (vec (get m "checksum")); deps = List.map str (vec (get m "deps")) })
            (vec (get v "opam"));
      }

let is_current p l = l.deps_key = deps_key p
