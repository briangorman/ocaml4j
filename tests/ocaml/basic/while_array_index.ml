(* A checked index in a loop that narrows its two endpoints must still
   raise if it is outside the array or if narrowing to a JVM int would wrap. *)
let reverse (a : int array) lo hi =
  let i = ref lo and j = ref hi in
  try
    while !i < !j do
      let x = a.(!i) in
      a.(!i) <- a.(!j);
      a.(!j) <- x;
      incr i;
      decr j
    done;
    Printf.printf "done %d %d\n" !i !j
  with Invalid_argument _ ->
    Printf.printf "out %d %d\n" !i !j

let () =
  let a = [|1; 2; 3; 4|] in
  reverse a 0 3;
  Array.iter (Printf.printf "%d ") a;
  print_newline ();
  reverse a (-1) 3;
  reverse a 0 4;
  reverse a 0 0x1_0000_0003;
  reverse a (-0x1_0000_0000) 3;
  reverse a min_int max_int;
  reverse a max_int min_int
