(* Unmarshalling keeps the negative ids of predefined exception slots (intern.c), as js_of_ocaml
   relies on when it reads a bytecode file's DATA section; other objects get fresh ids, from 0 up. *)
let () =
  let fake_predef = Obj.repr (Obj.magic (Obj.new_block Obj.object_tag 2)) in
  Obj.set_field fake_predef 0 (Obj.repr "Not_found");
  Obj.set_field fake_predef 1 (Obj.repr (-7));
  let other = Obj.new_block Obj.object_tag 2 in
  Obj.set_field other 0 (Obj.repr "Mine");
  Obj.set_field other 1 (Obj.repr 5);
  let s = Marshal.to_string (fake_predef, other) [] in
  let (a, b) : Obj.t * Obj.t = Marshal.from_string s 0 in
  Printf.printf "predef id kept: %d\n" (Obj.obj (Obj.field a 1) : int);
  Printf.printf "other id %d\n" (Obj.obj (Obj.field b 1) : int); let o = object end in Printf.printf "next Oo.id %d\n" (Oo.id o); let (c : < >) = Marshal.from_string (Marshal.to_string o [Marshal.Closures]) 0 in Printf.printf "unmarshalled object id %d\n" (Oo.id c)
