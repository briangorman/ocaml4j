exception Error of string

let jstr = Jvm.of_string
let strs l = Jvm.array_of_list "java.lang.String" (List.map jstr l)

let path p = Jvm.call_static "java.nio.file.Path" "of" [| jstr p; strs [] |]
let no_options cls = Jvm.array_of_list cls []
let link_options () = no_options "java.nio.file.LinkOption"

let message e =
  let m = Jvm.exception_message e in
  let cls = Jvm.class_name e in
  match cls with
  | "java.nio.file.NoSuchFileException" -> "no such file or directory: " ^ m
  | "java.nio.file.AccessDeniedException" -> "permission denied: " ^ m
  | "java.nio.file.FileAlreadyExistsException" -> "already exists: " ^ m
  | "java.nio.file.DirectoryNotEmptyException" -> "directory not empty: " ^ m
  | _ -> if m = "" then cls else m

let wrap what f =
  try f () with Jvm.Java_exception e -> raise (Error (Printf.sprintf "%s: %s" what (message e)))

let files m args = Jvm.call_static "java.nio.file.Files" m args

module Fs = struct
  let exists p = Jvm.to_bool (files "exists" [| path p; link_options () |])
  let is_dir p = Jvm.to_bool (files "isDirectory" [| path p; link_options () |])
  let is_file p = Jvm.to_bool (files "isRegularFile" [| path p; link_options () |])
  let mkdirs p = wrap p (fun () -> ignore (files "createDirectories" [| path p; no_options "java.nio.file.attribute.FileAttribute" |]))
  let read p = wrap p (fun () -> Bytes.unsafe_to_string (Jvm.to_bytes (files "readAllBytes" [| path p |])))

  let write p s =
    wrap p (fun () ->
        let target = path p in
        let dir = Jvm.call target "getParent" [||] in
        let dir = if Jvm.is_null dir then path "." else dir in
        ignore (files "createDirectories" [| dir; no_options "java.nio.file.attribute.FileAttribute" |]);
        let tmp = files "createTempFile" [| dir; jstr ".ocaml4j"; jstr ".tmp"; no_options "java.nio.file.attribute.FileAttribute" |] in
        ignore (files "write" [| tmp; Jvm.of_bytes (Bytes.unsafe_of_string s); no_options "java.nio.file.OpenOption" |]);
        let replace = Jvm.get_static "java.nio.file.StandardCopyOption" "REPLACE_EXISTING" in
        let atomic = Jvm.get_static "java.nio.file.StandardCopyOption" "ATOMIC_MOVE" in
        ignore (files "move" [| tmp; target; Jvm.array_of_list "java.nio.file.CopyOption" [ replace; atomic ] |]))

  let write_if_changed p s =
    if is_file p && read p = s then false else (write p s; true)

  let copy src dst =
    wrap src (fun () ->
        let d = path dst in
        let parent = Jvm.call d "getParent" [||] in
        if not (Jvm.is_null parent) then ignore (files "createDirectories" [| parent; no_options "java.nio.file.attribute.FileAttribute" |]);
        let replace = Jvm.get_static "java.nio.file.StandardCopyOption" "REPLACE_EXISTING" in
        ignore (files "copy" [| path src; d; Jvm.array_of_list "java.nio.file.CopyOption" [ replace ] |]))

  let stream_list s = Jvm.to_list (Jvm.call s "toList" [||])

  let list p =
    wrap p (fun () ->
        let s = files "list" [| path p |] in
        Jvm.with_resource s (fun s ->
            List.sort compare (List.map (fun x -> Jvm.to_java_string (Jvm.call x "getFileName" [||])) (stream_list s))))

  let walk p =
    wrap p (fun () ->
        let root = path p in
        let s = files "walk" [| root; no_options "java.nio.file.FileVisitOption" |] in
        Jvm.with_resource s (fun s ->
            stream_list s
            |> List.filter (fun x -> Jvm.to_bool (files "isRegularFile" [| x; link_options () |]))
            |> List.map (fun x ->
                   let rel = Jvm.to_java_string (Jvm.call root "relativize" [| x |]) in
                   String.map (fun c -> if c = '\\' then '/' else c) rel)
            |> List.sort compare))

  let delete_tree p =
    if exists p then
      wrap p (fun () ->
          let s = files "walk" [| path p; no_options "java.nio.file.FileVisitOption" |] in
          let all = Jvm.with_resource s stream_list in
          (* deepest first *)
          List.iter (fun x -> ignore (files "delete" [| x |])) (List.rev all))

  let absolute p = Jvm.to_java_string (Jvm.call (Jvm.call (path p) "toAbsolutePath" [||]) "normalize" [||])
  let relative base p = Jvm.to_java_string (Jvm.call (path (absolute base)) "relativize" [| path (absolute p) |])
  let concat = function [] -> "." | x :: xs -> List.fold_left Filename.concat x xs
end

let hex b =
  let h = Buffer.create (2 * Bytes.length b) in
  Bytes.iter (fun c -> Buffer.add_string h (Printf.sprintf "%02x" (Char.code c))) b;
  Buffer.contents h

let sha256 s =
  let md = Jvm.call_static "java.security.MessageDigest" "getInstance" [| jstr "SHA-256" |] in
  hex (Jvm.to_bytes (Jvm.call md "digest" [| Jvm.of_bytes (Bytes.unsafe_of_string s) |]))

let sha256_file p = sha256 (Fs.read p)
let property k = Jvm.to_string_opt (Jvm.call_static "java.lang.System" "getProperty" [| jstr k |])
let getenv k = Jvm.to_string_opt (Jvm.call_static "java.lang.System" "getenv" [| jstr k |])
let java_home () = Option.get (property "java.home")
let user_home () = Option.get (property "user.home")
let sep () = Option.value ~default:":" (property "path.separator")

let class_path () =
  match property "java.class.path" with
  | None | Some "" -> []
  | Some cp -> String.split_on_char (sep ()).[0] cp

let jvm_options () =
  let mx = Jvm.call_static "java.lang.management.ManagementFactory" "getRuntimeMXBean" [||] in
  List.map Jvm.to_java_string (Jvm.to_list (Jvm.call mx "getInputArguments" [||]))

let run_process ?cwd ?(env = []) ?log cmd =
  wrap (String.concat " " cmd) (fun () ->
      let pb = Jvm.new_ "java.lang.ProcessBuilder" [| Jvm.call_static "java.util.List" "of" [| strs cmd |] |] in
      Option.iter (fun d -> ignore (Jvm.call pb "directory" [| Jvm.new_ "java.io.File" [| jstr d |] |])) cwd;
      let e = Jvm.call pb "environment" [||] in
      List.iter (fun (k, v) -> ignore (Jvm.call e "put" [| jstr k; jstr v |])) env;
      (match log with
       | None -> ignore (Jvm.call pb "inheritIO" [||])
       | Some f ->
           (* standard output and error appended to the log; no input *)
           ignore (Jvm.call pb "redirectErrorStream" [| Jvm.of_bool true |]);
           let file = Jvm.new_ "java.io.File" [| jstr f |] in
           ignore (Jvm.call pb "redirectOutput" [| Jvm.call_static "java.lang.ProcessBuilder$Redirect" "appendTo" [| file |] |]);
           ignore (Jvm.call pb "redirectInput" [| Jvm.call_static "java.lang.ProcessBuilder$Redirect" "from" [| Jvm.new_ "java.io.File" [| jstr "/dev/null" |] |] |]));
      (* OCaml's buffered output must come before the child's *)
      flush stdout; flush stderr;
      Jvm.to_int (Jvm.call (Jvm.call pb "start" [||]) "waitFor" [||]))

let process_output cmd =
  wrap (String.concat " " cmd) (fun () ->
      let pb = Jvm.new_ "java.lang.ProcessBuilder" [| Jvm.call_static "java.util.List" "of" [| strs cmd |] |] in
      ignore (Jvm.call pb "redirectErrorStream" [| Jvm.of_bool true |]);
      let proc = Jvm.call pb "start" [||] in
      let bytes = Jvm.call (Jvm.call proc "getInputStream" [||]) "readAllBytes" [||] in
      let out = Jvm.to_java_string (Jvm.new_ "java.lang.String" [| bytes; Jvm.get_static "java.nio.charset.StandardCharsets" "UTF_8" |]) in
      (Jvm.to_int (Jvm.call proc "waitFor" [||]), out))

let primitives () =
  List.map Jvm.to_java_string (Jvm.to_list (Jvm.call_static "org.ocaml4j.core.Primitives" "advertisedNames" [||]))

let processors () = Jvm.to_int (Jvm.call (Jvm.call_static "java.lang.Runtime" "getRuntime" [||]) "availableProcessors" [||])
