(* Marshal.Closures: closures with free variables, a set of mutually recursive closures (infix
   pointers), sharing, partial applications and objects, read back in the same program. *)
let roundtrip v = Marshal.from_string (Marshal.to_string v [ Marshal.Closures ]) 0

let () =
  let k = Sys.opaque_identity 10 in
  let add x = x + k in
  let f : int -> int = roundtrip add in
  Printf.printf "add: %d\n" (f 5);
  let rec even n = n = 0 || odd (n - 1) and odd n = n <> 0 && even (n - 1) in
  let e, o = roundtrip (even, odd) in
  Printf.printf "even 10: %b, odd 7: %b, odd 8: %b\n" (e 10) (o 7) (o 8);
  let o' : int -> bool = roundtrip odd in
  Printf.printf "odd alone: %b\n" (o' 9);
  let g = add in
  let a, b = roundtrip (g, g) in
  Printf.printf "shared: %b %d\n" (a == b) (a 1 + b 2);
  let p : int -> int -> int = roundtrip (fun x y z -> (x * 100) + (y * 10) + z) 1 in
  Printf.printf "partial: %d\n" (p 2 3);
  let obj = object val x = 33 method m y = x + y end in
  let obj' : < m : int -> int > = roundtrip obj in
  Printf.printf "object: %d\n" (obj'#m 9);
  match Marshal.to_string add [] with
  | _ -> print_endline "no error"
  | exception Invalid_argument m -> print_endline m
