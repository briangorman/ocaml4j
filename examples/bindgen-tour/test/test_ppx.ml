(* Method-call syntax (ocamlj ppx): obj#!meth, obj#!.field, [%jvm M.f args]; each becomes a call of
   the generated module function, chosen by the receiver's class and the arguments. *)
let check name ok = Printf.printf "%s %s\n" (if ok then "ok  " else "FAIL") name; if not ok then exit 1

module AL = Java.Util.ArrayList

let () =
  (* overloads by literal type *)
  let sb = [%jvm Java.Lang.StringBuilder.create "a"] in
  ignore (sb#!append "b");
  ignore (sb#!append 1);
  ignore (sb#!append 2.5);
  ignore (sb#!append true);
  ignore (sb#!append_char (Char.code 'c')); (* a label selects the overload directly *)
  check "append overloads" (sb#!toString () = "ab12.5truec");
  (* chaining through results the ppx knows: sb#!reverse () is a StringBuilder *)
  let rev = sb#!reverse () in
  check "chained result" (rev#!toString () = "ceurt5.21ba");
  check "nested call" ((sb#!reverse ())#!length () = 11);
  (* scalar results choose overloads too *)
  let n = sb#!length () in
  ignore (sb#!append n);
  check "int result as argument" (sb#!toString () = "ab12.5truec11");
  (* annotated receivers and parameters *)
  let size_of (l : _ AL.t) = l#!size () in
  let l = [%jvm AL.create ()] in
  ignore (l#!add [%jvm Java.Lang.Integer.valueOf 7]);
  ignore (l#!add [%jvm Java.Lang.Integer.valueOf 8]);
  check "annotated parameter" (size_of l = 2);
  check "constructor overload by arity" (size_of [%jvm AL.create 16] = 0);
  (* a method qualified by its class *)
  let m = [%jvm Java.Util.HashMap.create ()] in
  ignore (m#!put [%jvm Java.Lang.Integer.valueOf 1] [%jvm Java.Lang.Integer.valueOf 2]);
  check "qualified method" (m#!Map.size () = 1);
  (* Object's methods on any receiver *)
  check "toString on an element" ((l#!get 0)#!toString () = "7");
  (* static methods and fields *)
  check "static overload" ([%jvm Java.Lang.Integer.toString 255] = "255");
  check "static overload by arity" ([%jvm Java.Lang.Integer.toString 255 16] = "ff");
  let p = [%jvm Java.Awt.Point.create 3 4] in
  check "instance field" (p#!.x = 3 && p#!.y = 4);
  p#!set_x 10;
  check "field setter" (p#!.x = 10);
  (* an OCaml function where Java takes a functional interface (Consumer, Comparator, Predicate) *)
  let total = ref 0 in
  l#!forEach (fun (x : Java.Lang.Integer.t) -> total := !total + x#!intValue ());
  check "function as Consumer" (!total = 15);
  l#!sort (fun (a : Java.Lang.Integer.t) (b : Java.Lang.Integer.t) -> compare (b#!intValue ()) (a#!intValue ()));
  check "function as Comparator" ((l#!get 0)#!toString () = "8");
  ignore (l#!removeIf (fun (x : Java.Lang.Integer.t) -> x#!intValue () > 7));
  check "function as Predicate" (size_of l = 1);
  print_endline "test_ppx: ok"
