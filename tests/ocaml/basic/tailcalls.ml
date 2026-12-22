let rec loop i acc = if i = 0 then acc else loop (i - 1) (acc + i)
let rec is_even n = if n = 0 then true else is_odd (n - 1)
and is_odd n = if n = 0 then false else is_even (n - 1)
let rec cps_sum n k = if n = 0 then k 0 else cps_sum (n - 1) (fun s -> k (s + n))
let rec count_down n = if n > 0 then count_down (n - 1) else "done"
let () =
  Printf.printf "%d\n" (loop 10_000_000 0);
  Printf.printf "%b %b\n" (is_even 1_000_000) (is_odd 1_000_001);
  Printf.printf "%d\n" (cps_sum 1_000_000 (fun x -> x));
  print_endline (count_down 5_000_000)
