type point = { mutable x : int; mutable y : int; name : string }
let () =
  let r = ref 0 in
  for i = 1 to 100 do r := !r + i done;
  Printf.printf "sum=%d\n" !r;
  let a = Array.make 10 0 in
  Array.iteri (fun i _ -> a.(i) <- i * 3) a;
  Printf.printf "%s\n" (String.concat ";" (Array.to_list (Array.map string_of_int a)));
  let m = Array.make_matrix 3 3 0 in
  m.(1).(2) <- 7;
  Printf.printf "m=%d len=%d\n" m.(1).(2) (Array.length m);
  let fa = Array.init 5 (fun i -> float_of_int i /. 2.0) in
  Array.iter (Printf.printf "%g ") fa; print_newline ();
  let p = { x = 1; y = 2; name = "p" } in
  p.x <- p.x + 10;
  Printf.printf "%s=(%d,%d)\n" p.name p.x p.y;
  let sorted = Array.copy [| 5; 2; 8; 1 |] in
  Array.sort compare sorted;
  Array.iter (Printf.printf "%d ") sorted; print_newline ();
  let s = Bytes.of_string "hello" in
  Bytes.set s 0 'J';
  print_endline (Bytes.to_string s);
  let v = [| 1.5; 2.5 |] in
  v.(0) <- v.(0) +. v.(1);
  Printf.printf "%.2f\n" v.(0)
