(* Closures of one function with free variables (compiled: a class with typed fields): int, float and pointer captures, mutation through a captured ref, and closures
   that come back untyped from Marshal (Closures) and Obj.dup. *)
let make_counter start step =
  let r = ref start in
  fun () -> r := !r + step; !r

let scale (k : float) (b : int) = fun x -> (k *. x) +. float_of_int b

let rec find_from (a : int) (b : int) =
  let rec look l = match l with [] -> a + b | x :: rest -> if x = a then b else look rest in
  look

let compose f g = fun x -> f (g x)

let () =
  let c = make_counter 10 3 in
  ignore (c ()); Printf.printf "counter %d\n" (c ());
  let s = scale 1.5 2 in
  Printf.printf "scale %.2f\n" (s 4.0);
  Printf.printf "look %d %d\n" (find_from 3 4 [ 1; 2; 3 ]) (find_from 9 4 [ 1; 2 ]);
  let h = compose (fun x -> x * 2) (fun x -> x + 1) in
  Printf.printf "compose %d\n" (h 5);
  (* a closure marshalled with Closures and read back in the same program *)
  let m : float -> float = Marshal.from_string (Marshal.to_string s [ Marshal.Closures ]) 0 in
  Printf.printf "marshalled %.2f\n" (m 2.0);
  let l : int list -> int = Marshal.from_string (Marshal.to_string (find_from 3 4) [ Marshal.Closures ]) 0 in
  Printf.printf "marshalled look %d\n" (l [ 5; 3 ]);
  (* a copy: an ordinary closure block, called through the same code *)
  let d : int list -> int = Obj.obj (Obj.dup (Obj.repr (find_from 2 6))) in
  Printf.printf "dup %d %d\n" (d [ 2 ]) (d []);
  let cd : unit -> int = Obj.obj (Obj.dup (Obj.repr c)) in
  Printf.printf "dup counter %d %d\n" (cd ()) (c ());
  (* many closures, each capturing different values *)
  let fs = List.init 5 (fun i -> scale (float_of_int i) i) in
  List.iter (fun f -> Printf.printf "%.1f " (f 1.0)) fs;
  print_newline ()
