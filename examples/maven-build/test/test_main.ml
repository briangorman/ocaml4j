(* Every test/*.bc executable is run by `ocamlj test`; a non-zero exit is a failure. *)
let () =
  let l = Java.Util.ArrayList.create () in
  ignore (Java.Util.ArrayList.add_Object l (Java.Lang.Integer.valueOf_int 1));
  assert (Java.Util.ArrayList.size l = 1);
  print_endline "test_main: ok"
