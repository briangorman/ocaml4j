exception Error of string

let s = Jvm.of_string
let call = Jvm.call
let no_strings = Jvm.array_of_list "java.lang.String" []
let path p = Jvm.call_static "java.nio.file.Path" "of" [| s p; no_strings |]
let no cls = Jvm.array_of_list cls []

let guard what f = try f () with Jvm.Java_exception e -> raise (Error (Printf.sprintf "%s: %s" what (Jvm.exception_message e)))

let client =
  lazy
    (let b = Jvm.call_static "java.net.http.HttpClient" "newBuilder" [||] in
     let b = call b "followRedirects" [| Jvm.get_static "java.net.http.HttpClient$Redirect" "NORMAL" |] in
     let b = call b "connectTimeout" [| Jvm.call_static "java.time.Duration" "ofSeconds" [| Jvm.of_int 30 |] |] in
     call b "build" [||])

let is_remote url = String.starts_with ~prefix:"http://" url || String.starts_with ~prefix:"https://" url

let local_path url =
  if String.starts_with ~prefix:"file://" url then String.sub url 7 (String.length url - 7) else url

(* opam URLs may carry a VCS prefix (git+https://); only archives are fetched here. *)
let check_url url =
  if String.starts_with ~prefix:"git+" url || String.starts_with ~prefix:"git://" url then
    raise (Error (url ^ ": git sources are not supported yet; use an archive URL"))

let request url =
  let b = Jvm.call_static "java.net.http.HttpRequest" "newBuilder" [| Jvm.call_static "java.net.URI" "create" [| s url |] |] in
  let b = call b "header" [| s "User-Agent"; s "ocaml4j" |] in
  let b = call b "timeout" [| Jvm.call_static "java.time.Duration" "ofMinutes" [| Jvm.of_int 10 |] |] in
  call b "build" [||]

let tmp_for dest =
  Host.Fs.mkdirs (Filename.dirname dest);
  dest ^ ".part"

let finish url tmp dest status =
  if status <> 200 then (
    (try Sys.remove tmp with Sys_error _ -> ());
    raise (Error (Printf.sprintf "downloading %s: HTTP status %d" url status)));
  Sys.rename tmp dest

let start url dest =
  check_url url;
  let tmp = tmp_for dest in
  let handler = Jvm.call_static "java.net.http.HttpResponse$BodyHandlers" "ofFile" [| path tmp |] in
  (tmp, call (Lazy.force client) "sendAsync" [| request url; handler |])

let download ~url ~dest =
  if is_remote url then
    guard ("downloading " ^ url) (fun () ->
        let tmp, fut = start url dest in
        let resp = call fut "join" [||] in
        finish url tmp dest (Jvm.to_int (call resp "statusCode" [||])))
  else (
    check_url url;
    Host.Fs.copy (local_path url) dest)

let download_all pairs =
  let remote, local = List.partition (fun (u, _) -> is_remote u) pairs in
  List.iter (fun (url, dest) -> download ~url ~dest) local;
  let started = List.map (fun (url, dest) -> guard ("downloading " ^ url) (fun () -> (url, dest, start url dest))) remote in
  (* wait for all, then report the first failure *)
  let results =
    List.map
      (fun (url, dest, (tmp, fut)) ->
        match call fut "join" [||] with
        | resp -> Ok (url, dest, tmp, Jvm.to_int (call resp "statusCode" [||]))
        | exception Jvm.Java_exception e -> Error (Printf.sprintf "downloading %s: %s" url (Jvm.exception_message e)))
      started
  in
  List.iter (function Ok (url, dest, tmp, st) -> finish url tmp dest st | Error m -> raise (Error m)) results

let digest alg ~file =
  let name = match alg with "sha256" -> "SHA-256" | "sha512" -> "SHA-512" | "md5" -> "MD5" | a -> raise (Error ("unknown checksum " ^ a)) in
  let md = Jvm.call_static "java.security.MessageDigest" "getInstance" [| s name |] in
  let bytes = Jvm.call_static "java.nio.file.Files" "readAllBytes" [| path file |] in
  let d = Jvm.to_bytes (call md "digest" [| bytes |]) in
  String.concat "" (List.map (fun c -> Printf.sprintf "%02x" (Char.code c)) (List.of_seq (Bytes.to_seq d)))

let check ~file sums =
  let parsed = List.filter_map (fun c -> match String.index_opt c '=' with Some i -> Some (String.sub c 0 i, String.sub c (i + 1) (String.length c - i - 1)) | None -> None) sums in
  match List.find_map (fun alg -> Option.map (fun v -> (alg, v)) (List.assoc_opt alg parsed)) [ "sha512"; "sha256"; "md5" ] with
  | None -> raise (Error (file ^ ": no checksum to verify (sha256, sha512 or md5)"))
  | Some (alg, expected) ->
      let got = digest alg ~file in
      if got <> String.lowercase_ascii expected then
        raise (Error (Printf.sprintf "%s: %s checksum mismatch (expected %s, got %s)" file alg expected got))

let ends_with suffixes f = List.exists (fun x -> Filename.check_suffix f x) suffixes

let input_stream archive =
  let raw = Jvm.call_static "java.nio.file.Files" "newInputStream" [| path archive; no "java.nio.file.OpenOption" |] in
  Jvm.new_ "java.io.BufferedInputStream" [| raw |]

let safe_target dest name =
  let target = Host.Fs.absolute (Filename.concat dest name) in
  let root = Host.Fs.absolute dest in
  if not (target = root || String.starts_with ~prefix:(root ^ "/") target) then
    raise (Error (Printf.sprintf "archive entry %s escapes the destination" name));
  target

let extract_stream entries_in ~next ~is_dir ~name ~mode dest =
  let rec loop () =
    let e = next () in
    if not (Jvm.is_null e) then (
      let n = name e in
      let target = safe_target dest n in
      if is_dir e then Host.Fs.mkdirs target
      else if Jvm.to_bool (call e "isSymbolicLink" [||]) then () (* links are not needed to build sources *)
      else (
        Host.Fs.mkdirs (Filename.dirname target);
        let replace = Jvm.get_static "java.nio.file.StandardCopyOption" "REPLACE_EXISTING" in
        ignore (Jvm.call_static "java.nio.file.Files" "copy" [| entries_in; path target; Jvm.array_of_list "java.nio.file.CopyOption" [ replace ] |]);
        (* executable bits, for scripts in source trees *)
        if mode e land 0o100 <> 0 then ignore (call (Jvm.new_ "java.io.File" [| s target |]) "setExecutable" [| Jvm.of_bool true |]));
      loop ())
  in
  loop ()

let call_list zip = Jvm.call_static "java.util.Collections" "list" [| call zip "getEntries" [||] |]

let extract ~archive ~dest =
  guard ("extracting " ^ archive) (fun () ->
      Host.Fs.delete_tree dest;
      Host.Fs.mkdirs dest;
      if ends_with [ ".zip" ] archive then (
        let zip = Jvm.new_ "org.apache.commons.compress.archivers.zip.ZipFile" [| Jvm.new_ "java.io.File" [| s archive |] |] in
        Jvm.with_resource zip (fun zip ->
            List.iter
              (fun e ->
                let target = safe_target dest (Jvm.to_java_string (call e "getName" [||])) in
                if Jvm.to_bool (call e "isDirectory" [||]) then Host.Fs.mkdirs target
                else (
                  Host.Fs.mkdirs (Filename.dirname target);
                  let input = call zip "getInputStream" [| e |] in
                  Jvm.with_resource input (fun input ->
                      let replace = Jvm.get_static "java.nio.file.StandardCopyOption" "REPLACE_EXISTING" in
                      ignore (Jvm.call_static "java.nio.file.Files" "copy" [| input; path target; Jvm.array_of_list "java.nio.file.CopyOption" [ replace ] |]))))
              (Jvm.to_list (call_list zip))))
      else (
        let raw = input_stream archive in
        let decompressed =
          if ends_with [ ".tar" ] archive then raw
          else Jvm.new_ "org.apache.commons.compress.compressors.CompressorStreamFactory" [||] |> fun f -> call f "createCompressorInputStream" [| raw |]
        in
        let tar = Jvm.new_ "org.apache.commons.compress.archivers.tar.TarArchiveInputStream" [| decompressed |] in
        Jvm.with_resource tar (fun tar ->
            extract_stream tar dest
              ~next:(fun () -> call tar "getNextEntry" [||])
              ~is_dir:(fun e -> Jvm.to_bool (call e "isDirectory" [||]))
              ~name:(fun e -> Jvm.to_java_string (call e "getName" [||]))
              ~mode:(fun e -> Jvm.to_int (call e "getMode" [||]))));
      match Host.Fs.list dest with
      | [ one ] when Host.Fs.is_dir (Filename.concat dest one) -> Filename.concat dest one
      | _ -> dest)
