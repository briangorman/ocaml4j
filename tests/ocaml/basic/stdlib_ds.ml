module SMap = Map.Make (String)
module ISet = Set.Make (Int)
let () =
  let h = Hashtbl.create 16 in
  List.iter (fun (k, v) -> Hashtbl.replace h k v) [("one", 1); ("two", 2); ("three", 3); ("four", 4)];
  Printf.printf "%d %d %b\n" (Hashtbl.find h "two") (Hashtbl.length h) (Hashtbl.mem h "five");
  Hashtbl.iter (fun k v -> Printf.printf "%s=%d " k v) h;
  print_newline ();
  Printf.printf "%d %d %d\n" (Hashtbl.hash "hello") (Hashtbl.hash 42) (Hashtbl.hash (1, "a", 2.5));
  let m = List.fold_left (fun m (k, v) -> SMap.add k v m) SMap.empty [("z", 26); ("a", 1); ("m", 13)] in
  SMap.iter (fun k v -> Printf.printf "%s:%d " k v) m;
  print_newline ();
  let s = ISet.of_list [5; 1; 9; 1; 3] in
  print_endline (String.concat "," (List.map string_of_int (ISet.elements s)));
  let q = Queue.create () in
  List.iter (fun x -> Queue.push x q) [1; 2; 3];
  Printf.printf "%d %d\n" (Queue.pop q) (Queue.length q);
  let st = Stack.create () in
  Stack.push "a" st; Stack.push "b" st;
  print_endline (Stack.pop st);
  let lz = lazy (print_endline "forced"; 42) in
  Printf.printf "%d %d\n" (Lazy.force lz) (Lazy.force lz);
  let seq = Seq.take 5 (Seq.ints 10) in
  Seq.iter (Printf.printf "%d ") seq; print_newline ();
  let rec ones = 1 :: ones in
  Printf.printf "%d\n" (List.nth ones 3);
  Printf.printf "%Ld %ld\n" (Int64.mul 1000000007L 1000000009L) (Int32.add 2147483647l 1l)
