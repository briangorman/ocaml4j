(* Checkpoint C: calling JDK classes through the untyped Jvm module. *)
let s = Jvm.of_string and i = Jvm.of_int

let () =
  (* static methods, overloads chosen by argument type *)
  Printf.printf "Math.max(3, 7) = %d\n" (Jvm.to_int (Jvm.call_static "java.lang.Math" "max" [| i 3; i 7 |]));
  Printf.printf "Math.sqrt(2.0) = %.6f\n" (Jvm.to_float (Jvm.call_static "java.lang.Math" "sqrt" [| Jvm.of_float 2.0 |]));
  Printf.printf "Integer.parseInt = %d\n" (Jvm.to_int (Jvm.call_static "java.lang.Integer" "parseInt" [| s "1234" |]));

  (* objects and instance methods *)
  let list = Jvm.new_ "java.util.ArrayList" [||] in
  List.iter (fun x -> ignore (Jvm.call list "add" [| s x |])) [ "alpha"; "beta"; "gamma" ];
  Printf.printf "size = %d, get(1) = %s\n"
    (Jvm.to_int (Jvm.call list "size" [||]))
    (Jvm.to_string (Jvm.call list "get" [| i 1 |]));
  Jvm.iter (fun x -> Printf.printf "item %s\n" (Jvm.to_string x)) list;

  (* StringBuilder: chained calls, overloads append(String)/append(long)/append(char) *)
  let sb = Jvm.new_ "java.lang.StringBuilder" [| s "x=" |] in
  ignore (Jvm.call sb "append" [| i 42 |]);
  ignore (Jvm.call sb "append" [| Jvm.of_char ';' |]);
  ignore (Jvm.call sb "append" [| s " ünïcödé" |]);
  print_endline (Jvm.to_java_string sb);

  (* HashMap with boxed values *)
  let m = Jvm.new_ "java.util.HashMap" [||] in
  ignore (Jvm.call m "put" [| s "k"; i 99 |]);
  Printf.printf "map k = %d, missing is null = %b\n"
    (Jvm.to_int (Jvm.call m "get" [| s "k" |]))
    (Jvm.is_null (Jvm.call m "get" [| s "nope" |]));

  (* static fields *)
  Printf.printf "Integer.MAX_VALUE = %d\n" (Jvm.to_int (Jvm.get_static "java.lang.Integer" "MAX_VALUE"));

  (* files via java.nio *)
  let path = Jvm.call_static "java.nio.file.Files" "createTempFile" [| s "ocamlj"; s ".txt"; Jvm.array_of_list "java.nio.file.attribute.FileAttribute" [] |] in
  ignore (Jvm.call_static "java.nio.file.Files" "writeString" [| path; s "line one\nline two\n"; Jvm.array_of_list "java.nio.file.OpenOption" [] |]);
  let lines = Jvm.call_static "java.nio.file.Files" "readAllLines" [| path |] in
  Jvm.iter (fun l -> Printf.printf "read: %s\n" (Jvm.to_string l)) lines;
  ignore (Jvm.call_static "java.nio.file.Files" "delete" [| path |]);

  (* Java exceptions become Jvm.Java_exception *)
  (try ignore (Jvm.call_static "java.lang.Integer" "parseInt" [| s "not a number" |])
   with Jvm.Java_exception e ->
     Printf.printf "caught %s: %s\n" (Jvm.class_name e) (Jvm.exception_message e));
  (try ignore (Jvm.call list "get" [| i 10 |])
   with Jvm.Java_exception e -> Printf.printf "caught %s\n" (Jvm.class_name e));
  (* calling a missing method is an OCaml Failure *)
  (try ignore (Jvm.call list "noSuchMethod" [||]) with Failure m -> print_endline m)
