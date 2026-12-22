exception Error of string

type artifact = { coords : string; file : string; sha256 : string }
type repo = { id : string; url : string }

let central = { id = "central"; url = "https://repo.maven.apache.org/maven2/" }
let s = Jvm.of_string
let call = Jvm.call
let list_of objs = Jvm.call_static "java.util.List" "of" [| Jvm.array_of_list "java.lang.Object" objs |]

let path p = Jvm.call_static "java.nio.file.Path" "of" [| s p; Jvm.array_of_list "java.lang.String" [] |]
let local_repo () = Filename.concat (Host.user_home ()) ".m2/repository"

(* The root cause's message: Resolver wraps failures several levels deep. *)
let rec root_message e =
  let cause = call e "getCause" [||] in
  if Jvm.is_null cause || Jvm.equals cause e then Jvm.exception_message e else root_message cause

let guard what f =
  try f () with Jvm.Java_exception e -> raise (Error (Printf.sprintf "%s: %s" what (root_message e)))

let with_session f =
  let system = call (Jvm.new_ "org.eclipse.aether.supplier.RepositorySystemSupplier" [||]) "get" [||] in
  Fun.protect ~finally:(fun () -> ignore (call system "shutdown" [||])) @@ fun () ->
  (* SessionBuilderSupplier applies Maven 3's defaults: scopes, optional dependencies left
     out, nearest-wins conflict resolution, dependency management *)
  let builder = call (Jvm.new_ "org.eclipse.aether.supplier.SessionBuilderSupplier" [| system |]) "get" [||] in
  let builder = call builder "withLocalRepositoryBaseDirectories" [| Jvm.array_of_list "java.nio.file.Path" [ path (local_repo ()) ] |] in
  let builder = call builder "setSystemProperties" [| Jvm.call_static "java.lang.System" "getProperties" [||] |] in
  let session = call builder "build" [||] in
  Jvm.with_resource session (fun session -> f system session)

let remote r =
  call (Jvm.new_ "org.eclipse.aether.repository.RemoteRepository$Builder" [| s r.id; s "default"; s r.url |]) "build" [||]

let repositories repos = list_of (List.map remote (repos @ [ central ]))

let of_artifact a =
  let g k = Jvm.to_java_string (call a k [||]) in
  let classifier = g "getClassifier" in
  let coords =
    String.concat ":"
      ([ g "getGroupId"; g "getArtifactId"; g "getExtension" ] @ (if classifier = "" then [] else [ classifier ]) @ [ g "getVersion" ])
  in
  let file = Jvm.to_java_string (call a "getPath" [||]) in
  { coords; file; sha256 = Host.sha256_file file }

let resolve ~repos deps =
  if deps = [] then []
  else
    guard "resolving Maven dependencies" @@ fun () ->
    with_session @@ fun system session ->
    let collect = Jvm.new_ "org.eclipse.aether.collection.CollectRequest" [||] in
    ignore (call collect "setRepositories" [| repositories repos |]);
    List.iter
      (fun (g, a, v) ->
        let art = Jvm.new_ "org.eclipse.aether.artifact.DefaultArtifact" [| s (Printf.sprintf "%s:%s:%s" g a v) |] in
        ignore (call collect "addDependency" [| Jvm.new_ "org.eclipse.aether.graph.Dependency" [| art; s "runtime" |] |]))
      deps;
    let filter =
      Jvm.call_static "org.eclipse.aether.util.filter.DependencyFilterUtils" "classpathFilter"
        [| Jvm.array_of_list "java.lang.String" [ s "runtime" ] |]
    in
    let req = Jvm.new_ "org.eclipse.aether.resolution.DependencyRequest" [| collect; filter |] in
    let result = call system "resolveDependencies" [| session; req |] in
    List.map (fun r -> of_artifact (call r "getArtifact" [||])) (Jvm.to_list (call result "getArtifactResults" [||]))

let resolve_locked ~repos entries =
  if entries = [] then []
  else
    guard "resolving locked Maven dependencies" @@ fun () ->
    with_session @@ fun system session ->
    let repos = repositories repos in
    let reqs =
      List.map
        (fun (coords, _) ->
          Jvm.new_ "org.eclipse.aether.resolution.ArtifactRequest"
            [| Jvm.new_ "org.eclipse.aether.artifact.DefaultArtifact" [| s coords |]; repos; Jvm.null |])
        entries
    in
    let results = Jvm.to_list (call system "resolveArtifacts" [| session; list_of reqs |]) in
    List.map2
      (fun (coords, expected) r ->
        let a = of_artifact (call r "getArtifact" [||]) in
        if a.sha256 <> expected then
          raise (Error (Printf.sprintf "checksum mismatch for %s: the lockfile has %s, the downloaded file %s" coords expected a.sha256));
        a)
      entries results

let artifacts coords jar pom =
  let art c = Jvm.new_ "org.eclipse.aether.artifact.DefaultArtifact" [| s c |] in
  let with_path a p = call a "setPath" [| path p |] in
  match String.split_on_char ':' coords with
  | [ g; a; v ] -> [ with_path (art coords) jar; with_path (art (String.concat ":" [ g; a; "pom"; v ])) pom ]
  | _ -> raise (Error ("expected group:artifact:version, not " ^ coords))

let install ~coords ~jar ~pom =
  guard ("installing " ^ coords) @@ fun () ->
  with_session @@ fun system session ->
  let req = Jvm.new_ "org.eclipse.aether.installation.InstallRequest" [||] in
  List.iter (fun a -> ignore (call req "addArtifact" [| a |])) (artifacts coords jar pom);
  ignore (call system "install" [| session; req |])

let deploy ~coords ~jar ~pom ~url =
  guard (Printf.sprintf "deploying %s to %s" coords url) @@ fun () ->
  with_session @@ fun system session ->
  let b = Jvm.new_ "org.eclipse.aether.repository.RemoteRepository$Builder" [| s "deploy"; s "default"; s url |] in
  (match Host.getenv "OCAML4J_REPOSITORY_USER" with
   | Some user ->
       let auth = Jvm.new_ "org.eclipse.aether.util.repository.AuthenticationBuilder" [||] in
       let auth = call auth "addUsername" [| s user |] in
       let auth = call auth "addPassword" [| s (Option.value ~default:"" (Host.getenv "OCAML4J_REPOSITORY_PASSWORD")) |] in
       ignore (call b "setAuthentication" [| call auth "build" [||] |])
   | None -> ());
  let req = Jvm.new_ "org.eclipse.aether.deployment.DeployRequest" [||] in
  ignore (call req "setRepository" [| call b "build" [||] |]);
  List.iter (fun a -> ignore (call req "addArtifact" [| a |])) (artifacts coords jar pom);
  ignore (call system "deploy" [| session; req |])
