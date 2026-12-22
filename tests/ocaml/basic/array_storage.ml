(* Arrays whose elements start as ints and stop being ints (an array made from an int is stored
   as a long[] until something else is stored in it): option and list arrays
   made from None/[], blits and concatenations between int and other arrays, Obj stores, and the
   polymorphic primitives (compare, hash, marshal) on both kinds. *)
let show_opt a = String.concat ";" (Array.to_list (Array.map (function None -> "-" | Some x -> string_of_int x) a))
let show_int a = String.concat ";" (Array.to_list (Array.map string_of_int a))

let () =
  let a = Array.make 4 None in
  a.(1) <- Some 10;
  a.(3) <- Some (-5);
  print_endline (show_opt a);
  let l = Array.make 3 [] in
  l.(0) <- [ 1; 2 ];
  Printf.printf "lists: %d %d %d\n" (List.length l.(0)) (List.length l.(1)) (List.length l.(2));
  let ints = Array.init 6 (fun i -> i * i) in
  let big = Array.make 3 max_int in
  big.(1) <- min_int;
  print_endline (show_int ints ^ " | " ^ show_int big);
  (* blit an int array into an option array and back: same-shaped values *)
  let o = Array.make 6 (Obj.magic 0 : int option) in
  Array.blit (Array.map (fun x -> Some x) ints) 0 o 0 6;
  print_endline (show_opt o);
  let c = Array.append [| None; Some 1 |] (Array.make 2 None) in
  print_endline (show_opt c);
  let cc = Array.concat [ ints; [| 100 |]; Array.sub ints 2 2 ] in
  print_endline (show_int cc);
  (* Obj stores into an int array *)
  let m = Array.make 3 0 in
  Obj.set_field (Obj.repr m) 1 (Obj.repr "str");
  let f i = Obj.obj (Obj.field (Obj.repr m) i) in
  Printf.printf "obj: %d %s %d\n" (f 0) (f 1 : string) (f 2);
  (* polymorphic primitives on both representations of the same values *)
  let x = Array.make 3 7 and y = Array.of_list [ 7; 7; 7 ] in
  let z = Array.make 3 (Obj.magic 7 : int) in
  Obj.set_field (Obj.repr z) 0 (Obj.repr 7);
  Printf.printf "compare %d %d equal %b hash %b\n" (compare x y) (compare x [| 7; 7; 8 |]) (x = z)
    (Hashtbl.hash x = Hashtbl.hash y);
  let s = Marshal.to_string (ints, a) [] in
  let (ints', a') : int array * int option array = Marshal.from_string s 0 in
  print_endline (show_int ints' ^ " | " ^ show_opt a');
  ints'.(0) <- 42;
  let srt = Array.copy cc in
  Array.sort compare srt;
  print_endline (show_int srt ^ " | " ^ show_int ints');
  Array.fill a 0 2 (Some 9);
  Array.fill ints 1 2 (-1);
  print_endline (show_opt a ^ " | " ^ show_int ints)
