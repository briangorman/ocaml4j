(* log2 and log10 as the platform's libm computes them: exact last bits and NaN signs. *)
let bits f = Printf.sprintf "%016Lx" (Int64.bits_of_float f)

let () =
  List.iter
    (fun x ->
      Printf.printf "%h: log2 %s %.17g  log10 %s %.17g\n" x (bits (Float.log2 x)) (Float.log2 x)
        (bits (log10 x)) (log10 x))
    [ 10.; 3.14159; 1e-300; 0.5; 1024.; 7.; 1e300; -1.; 0.; Float.infinity; Float.nan ]
