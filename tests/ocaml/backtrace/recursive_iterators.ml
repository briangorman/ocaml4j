(* ocamlc-flags: -g *)
(* Backtraces through List.iter and a program's own local loop, which ocamljc turns into loops
   and inlines where they are called. *)
exception Boom of int

let check x = if x = 3 then raise (Boom x)

let find_in arr fn =
  let rec go i = i < Array.length arr && (fn arr.(i) || go (i + 1)) in
  go 0

let count_in arr fn =
  let rec go i n = if i = Array.length arr then n else go (i + 1) (if fn arr.(i) then n + 1 else n) in
  let r = go 0 0 in
  r + 0

let show f =
  try f () with Boom n ->
    Printf.printf "Boom %d\n" n;
    print_string (Printexc.get_backtrace ())

let () =
  Printexc.record_backtrace true;
  show (fun () -> List.iter (fun x -> check x) [ 1; 2; 3; 4 ]);
  show (fun () -> ignore (find_in [| 1; 2; 3 |] (fun x -> check x; false)));
  show (fun () -> ignore (List.fold_left (fun acc x -> check x; acc + x) 0 [ 1; 2; 3 ]));
  show (fun () -> ignore (count_in [| 1; 2; 3 |] (fun x -> check x; true)));
  show (fun () -> Array.iter check [| 1; 2; 3 |])
