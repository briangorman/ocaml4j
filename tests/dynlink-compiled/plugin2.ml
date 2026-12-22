(* a typed record of a layout only this plugin has *)
type local = { mutable a : int; mutable b : int; mutable c : string; mutable d : int; mutable e : string }
let r = { a = 1; b = 2; c = "c"; d = 3; e = "e" }
let () =
  App.register "quadruple" (fun x -> r.a <- r.a + 1; Plugin.double (Plugin.double x) + r.a - 2);
  print_endline "plugin2 loaded"
