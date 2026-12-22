(* A float record made by ocamljc (FRec) seen as a float array through Obj.magic. *)
type v = { mutable x : float; mutable y : float; mutable z : float }
let mk a = { x = a; y = a +. 1.; z = a +. 2. }
let () =
  let r = mk (if Array.length Sys.argv > 5 then 0. else 1.5) in
  let a : float array = Obj.magic r in
  Printf.printf "%d %g %g\n" (Array.length a) a.(1) (Array.get a 2);
  a.(0) <- 9.; Printf.printf "%g\n" r.x;
  let c = Array.copy a in Printf.printf "%g %b\n" c.(2) (Obj.tag (Obj.repr r) = Obj.double_array_tag);
  Array.iter (Printf.printf "%g ") a; print_newline ();
  Printf.printf "%b %d\n" (compare r (mk 1.5) > 0) (Hashtbl.hash (mk 1.5) - Hashtbl.hash (mk 1.5))
let () =
  let r = mk 2.0 in
  let a : float array = Obj.magic r in
  Array.blit [| 7.; 8. |] 0 a 1 2; Printf.printf "%g %g\n" r.y r.z;
  Array.fill a 0 1 4.; Printf.printf "%g %s\n" r.x (String.concat "," (Array.to_list (Array.map string_of_float a)));
  Printf.printf "%g %g\n" (Array.fold_left (+.) 0. a) (Float.Array.get (Obj.magic r) 2);
  let s = Array.sub a 1 2 in Printf.printf "%g %d\n" s.(0) (Array.length (Array.append a a));
  (try ignore a.(3) with Invalid_argument m -> print_endline m);
  let r2 : v = Marshal.from_string (Marshal.to_string r []) 0 in Printf.printf "%g %b\n" r2.z (r2 = r)
