(* Bounds-checked array indices whose range ocamljc knows (for-loop indices over lengths,
   immutable lets) are cast to int without Rt.ai's check: out-of-bounds accesses must still
   raise, and indices outside the int range must not wrap into range. *)
let try_ f = try ignore (f ()); "ok" with Invalid_argument m -> m

let sum a =
  let s = ref 0 in
  for i = 0 to Array.length a - 1 do s := !s + a.(i) done;
  !s

let fsum a =
  let s = ref 0.0 in
  for i = Array.length a - 1 downto 0 do s := !s +. a.(i) done;
  !s

let () =
  let a = Array.init 10 (fun i -> i * i) and f = Array.make 5 1.5 and s = Array.make 3 "x" in
  Printf.printf "%d %.1f\n" (sum a) (fsum f);
  (* one past the end: the index's range fits an int *)
  print_endline (try_ (fun () -> for i = 0 to Array.length a do ignore a.(i) done));
  print_endline (try_ (fun () -> for i = Array.length f downto 0 do ignore f.(i) done));
  print_endline (try_ (fun () -> for i = -1 to 2 do s.(i) <- "y" done));
  print_endline (try_ (fun () -> let n = Array.length a in a.(n) <- 0));
  print_endline (try_ (fun () -> let n = Array.length a land 7 in a.(n + 3)));
  (* indices outside the int range: must raise, not wrap to 0 *)
  let big = 1 lsl 32 in
  print_endline (try_ (fun () -> a.(big)));
  print_endline (try_ (fun () -> f.(big)));
  print_endline (try_ (fun () -> a.(Sys.opaque_identity big) <- 1));
  print_endline (try_ (fun () -> let k = Array.length a + big in a.(k)));
  print_endline (try_ (fun () -> for i = big to big + 1 do ignore a.(i) done));
  print_endline (try_ (fun () -> for i = min_int to min_int + 1 do ignore s.(i) done));
  Printf.printf "%d %d\n" a.(0) a.(9);
  (* JVM int counters need room for the final increment or decrement. *)
  for i = 0x7fff_ffff to 0x7fff_ffff do Printf.printf "%d\n" i done;
  for i = -0x8000_0000 downto -0x8000_0000 do Printf.printf "%d\n" i done;
  for i = 0x7fff_fffe to 0x7fff_fffe do Printf.printf "%d\n" i done;
  for i = -0x7fff_ffff downto -0x7fff_ffff do Printf.printf "%d\n" i done

(* A runtime bound: the original 63-bit loop must handle bounds outside int range. *)
let rotate (a : int array) stop =
  for i = 0 to stop do a.(i) <- a.(i + 1) done

let () =
  let a = [| 1; 2; 3; 4 |] in
  rotate a (Sys.opaque_identity 2);
  Array.iter (Printf.printf "%d ") a;
  print_newline ();
  print_endline (try_ (fun () -> rotate a (Sys.opaque_identity (-0x1_0000_0000))));
  print_endline (try_ (fun () -> rotate a (Sys.opaque_identity 0x1_0000_0000)));
  Printf.printf "%d %d\n" a.(0) a.(3)
