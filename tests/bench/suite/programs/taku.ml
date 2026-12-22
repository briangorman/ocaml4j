(* From the OCaml 5.2.1 distribution, testsuite/tests/misc/taku.ml (LGPL-2.1 with the
   OCaml linking exception); its driver is replaced by Bench.run. *)

let rec tak (x, y, z) =
  if x > y then tak(tak (x-1, y, z), tak (y-1, z, x), tak (z-1, x, y))
           else z

let rec repeat n =
  if n <= 0 then 0 else tak(18,12,6) + repeat(n-1)

let () = Bench.run (fun () -> string_of_int (repeat 300) ^ "\n")
