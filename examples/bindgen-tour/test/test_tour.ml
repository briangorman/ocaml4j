(* Note: opening Java.Lang / Java.Util shadows Stdlib.String and Stdlib.List; Stdlib.X reaches the originals. *)
open Java.Lang
open Java.Util

let failures = ref 0
let check name cond =
  if cond then Printf.printf "ok   %s\n" name else (incr failures; Printf.printf "FAIL %s\n" name)

let () =
  (* generics: HashMap<String, Integer>; results keep their type parameters *)
  let m : (String.t, Integer.t) HashMap.t = HashMap.create () in
  ignore (HashMap.put m (String.create_String "a") (Integer.valueOf_int 1));
  ignore (HashMap.put m (String.create_String "b") (Integer.valueOf_int 2));
  check "generic get" (Integer.intValue (HashMap.get m (String.create_String "b")) = 2);
  check "generic size" (HashMap.size m = 2);
  let keys = ref [] in
  let it = Set.iterator (HashMap.keySet m) in
  while Iterator.hasNext it do keys := String.toString (Iterator.next it) :: !keys done;
  check "keySet iteration" (Stdlib.List.sort Stdlib.compare !keys = [ "a"; "b" ]);

  (* upcast by coercion *)
  let as_map = (m :> (String.t, Integer.t) Jtypes.java_util_Map) in
  check "upcast" (Map.containsKey as_map (String.create_String "a"));
  check "downcast" (HashMap.is_instance (AbstractMap.downcast as_map));

  (* varargs as a list; static overloads by suffix *)
  check "varargs" (String.format_String_Object_array "%s-%s" [ (Integer.valueOf_int 1 :> Object.t); (String.create_String "x" :> Object.t) ] = "1-x");
  check "static constant" (Integer.max_value = 2147483647);
  check "float constant" (Double.max_value = max_float);
  check "string constant" (Java.Io.File.separator () = "/");

  (* enums are values *)
  check "enum" (Concurrent.TimeUnit.toMillis Concurrent.TimeUnit.seconds 3L = 3000L);
  check "enum name" (Concurrent.TimeUnit.name Concurrent.TimeUnit.minutes = "MINUTES");

  (* long is int64, char is int *)
  check "long" (System.currentTimeMillis () > 1_700_000_000_000L);
  check "char" (Character.isDigit_char (Char.code '7') && not (Character.isDigit_char (Char.code 'x')));

  (* arrays: byte[] stays a Java array *)
  let bytes = String.getBytes_String (String.create_String "héllo") "UTF-8" in
  check "array length" (Jvm.Array.length bytes = 6);
  check "array to bytes" (Bytes.to_string (Jvm.Array.to_bytes bytes) = "h\xc3\xa9llo");
  let ints = Jvm.Array.of_list "int" [ 3; 1; 2 ] in
  Arrays.sort_int_array ints;
  check "int array" (Jvm.Array.to_list ints = [ 1; 2; 3 ]);

  (* nullable configured in ocamlj.toml *)
  check "nullable result" (System.getenv_String "OCAMLJ_SURELY_UNSET_VARIABLE" = None);

  (* a non-null String result that is null raises Java's NullPointerException *)
  let props = Properties.create () in
  (match Properties.getProperty_String props "missing" with
   | _ -> check "null string raises" false
   | exception e -> check "null string raises" (NullPointerException.of_exn e <> None));

  (* typed exceptions *)
  (match Integer.parseInt_String "nope" with
   | _ -> check "exception" false
   | exception e -> (
       match NumberFormatException.of_exn e with
       | Some ex -> check "exception" (Stdlib.String.length (Throwable.getMessage ex) > 0)
       | None -> check "exception" false));

  (* implement an interface: a Comparator ordering strings by length *)
  let by_length = Comparator.implement ~compare:(fun a b ->
      Stdlib.compare (String.length a) (String.length b)) () in
  let l : String.t ArrayList.t = ArrayList.create () in
  Stdlib.List.iter (fun s -> ignore (ArrayList.add_Object l (String.create_String s))) [ "ccc"; "a"; "bb" ];
  ArrayList.sort l by_length;
  check "implement" (Stdlib.List.init (ArrayList.size l) (fun i -> String.toString (ArrayList.get l i)) = [ "a"; "bb"; "ccc" ]);

  (* a functional interface from an OCaml function *)
  ArrayList.sort l (Comparator.of_fun (fun a b -> Stdlib.compare (String.toString b) (String.toString a)));
  check "of_fun" (String.toString (ArrayList.get l 0) = "ccc");

  (* extend a class: a Thread whose run is OCaml *)
  let hits = Atomic.make 0 in
  let t = Thread.extend ~run:(fun _self () -> Atomic.incr hits) () in
  Thread.start t;
  Thread.join t;
  check "extend" (Atomic.get hits = 1);

  (* public fields *)
  let sb = StringBuilder.create () in
  ignore (StringBuilder.append_int sb 42);
  ignore (StringBuilder.append_String sb "!");
  check "overloaded append" (StringBuilder.toString sb = "42!");

  (* a class named like a package: java.awt.Image and java.awt.image share Java.Awt.Image *)
  let bi = Java.Awt.Image.BufferedImage.create_int_int_int 2 3 Java.Awt.Image.BufferedImage.type_int_argb in
  check "package beside a class" (Java.Awt.Image.BufferedImage.getHeight bi = 3);
  check "class beside a package" (Java.Awt.Image.scale_default = 1);

  (* the project's own Java classes (java/) are bound like the Maven jars' *)
  check "project class" (Org.Ocaml4j.Tour.Greeter.greet "ocaml" = "hello ocaml");

  (* helpers in every class module *)
  let names = Java.Util.List.to_list (Org.Ocaml4j.Tour.Greeter.names ()) in
  check "to_list" (Stdlib.List.map String.to_string names = [ "ada"; "grace" ]);
  check "of_string" (String.length (String.of_string "h\xc3\xa9") = 2);
  check "box ints" (Long.to_int (Long.of_int 42) = 42 && Integer.to_int (Integer.of_int (-7)) = -7);
  check "box range" (match Integer.of_int (1 lsl 40) with _ -> false | exception Invalid_argument _ -> true);
  check "box float and bool" (Double.to_float (Double.of_float 1.5) = 1.5 && Boolean.to_bool (Boolean.of_bool true));
  (* upcast needs only the tag, so it works on a value of a not-yet-known subtype *)
  let as_object x = Object.upcast x in
  let mixed : Object.t Stdlib.List.t = [ as_object (String.of_string "a"); as_object (Long.of_int 1); Jvm.null_typed ] in
  check "upcast and typed null"
    (String.format_String_Object_array "%s %s %s" mixed = "a 1 null");
  let words = String.array_of_list [ String.of_string "b"; String.of_string "a" ] in
  check "array_of_list" (Jvm.Array.length words = 2
                         && Stdlib.List.map String.to_string (Jvm.Array.to_list words) = [ "b"; "a" ]);
  let zeros = Jvm.Array.ints 3 in
  Jvm.Array.set zeros 1 5;
  check "typed primitive array" (Jvm.Array.to_list zeros = [ 0; 5; 0 ]);

  if !failures > 0 then exit 1

let () =
  let a = Java.Lang.String.create_String "x" in
  let l : Java.Lang.String.t Java.Util.ArrayList.t = Java.Util.ArrayList.create () in
  ignore (Java.Util.ArrayList.add_Object l a);
  let back = Java.Util.ArrayList.get l 0 in
  check "same object" (Jvm.same a back && not (a == back));
  if !failures > 0 then exit 1
