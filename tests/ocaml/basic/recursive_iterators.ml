(* Self-tail-recursive higher-order functions (List.iter, fold_left, exists, a program's own
   [let rec go]) become loops in ocamljc, so that they can be inlined where they are called. The
   semantics must stay: the order of the closure's calls and of a tail call's arguments,
   exceptions, results through && and ||, and no stack growth. *)
let log = Buffer.create 64
let note fmt = Printf.bprintf log fmt
let flush_log label = Printf.printf "%s: %s\n" label (Buffer.contents log); Buffer.clear log

let () =
  let l = List.init 10 (fun i -> i) in
  List.iter (fun x -> note "%d" x) l;
  flush_log "iter";
  let m = List.map (fun x -> note "%d" x; x * 3 + 1) l in
  flush_log "map order";
  print_endline (String.concat "," (List.map string_of_int m));
  print_endline (String.concat "," (List.map string_of_int (List.filter (fun x -> x land 1 = 0) m)));
  Printf.printf "fold %d\n" (List.fold_left (fun acc x -> note "<%d>" x; acc * 2 + x) 0 l);
  flush_log "fold order";
  Printf.printf "exists %b %b, for_all %b %b\n" (List.exists (fun x -> note "e%d" x; x = 3) l)
    (List.exists (fun x -> x > 100) l) (List.for_all (fun x -> x < 100) l) (List.for_all (fun x -> note "f%d" x; x < 2) l);
  flush_log "short-circuit";
  Printf.printf "Array.exists %b, for_all %b\n" (Array.exists (fun x -> x = 7) (Array.of_list l))
    (Array.for_all (fun x -> x >= 0) (Array.of_list l));
  (* exceptions out of the closure *)
  (match List.iter (fun x -> if x = 4 then raise Exit else note "%d" x) l with
   | () -> print_endline "no exception"
   | exception Exit -> flush_log "Exit after");
  (* a long list: no stack growth (map is TMC, iter and fold_left loops) *)
  let big = List.init 1_000_000 (fun i -> i) in
  let big2 = List.map (fun x -> x + 1) big in
  Printf.printf "big %d %d\n" (List.fold_left ( + ) 0 big2) (List.length (List.filter (fun x -> x mod 3 = 0) big2));
  (* a local loop whose tail call swaps its parameters and has arguments with effects *)
  let k = ref 0 in
  let next tag = incr k; note "%s%d " tag !k; !k in
  let rec go a b n = if n = 0 then (a, b) else go (b + next "x") (a + next "y") (n - 1) in
  let a, b = go 1 2 3 in
  Printf.printf "go %d %d\n" a b;
  flush_log "argument order";
  (* a loop calling a captured closure, with && and || in tail position *)
  let arr = [| 3; 1; 4; 1; 5; 9; 2; 6 |] in
  let has_some fn = let rec go i = i < Array.length arr && (fn arr.(i) || go (i + 1)) in go 0 in
  let all fn = let rec go i = i >= Array.length arr || (fn arr.(i) && go (i + 1)) in go 0 in
  Printf.printf "has_some %b %b all %b %b\n" (has_some (fun x -> x = 9)) (has_some (fun x -> x > 9))
    (all (fun x -> x > 0)) (all (fun x -> x < 9));
  (* a self call in a try handler (not a loop) and in a try body (not a tail call) *)
  let rec retry f n = try f n with Failure _ when n > 0 -> retry f (n - 1) in
  Printf.printf "retry %d\n" (retry (fun n -> if n > 2 then failwith "no" else n * 10) 5);
  let rec count_down f n acc = if n = 0 then acc else count_down f (n - 1) (f acc) in
  Printf.printf "count_down %d\n" (count_down (fun x -> x + 2) 100_000 0)
