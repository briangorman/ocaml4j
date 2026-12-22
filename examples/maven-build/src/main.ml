(* Entry point of maven_build. Java classes are modules named after their package:
   ocamlj generates typed bindings for every class mentioned in the sources. *)
let () =
  let version = [%jvm Java.Lang.System.getProperty "java.version"] in
  Printf.printf "Hello from OCaml on Java %s\n" version
