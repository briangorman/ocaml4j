(* Leaner call sites (ocamljc's call facts, backend/ocamljc.ml): a direct call skips the check for
   a returned exception when its callee cannot return one, and the TailCall handler when its
   callee cannot defer a tail call. Each case below is one the analysis must get right: callees
   it proves clean that still throw (bounds checks, division, Stack_overflow, signal handlers,
   raises inside their own try), and callees that raise or defer tail calls only through other
   functions (tail calls out of their group, recursion, handlers, closures, other units). *)

let[@inline never] add x y = x + y
let[@inline never] fadd x y = x +. y
let[@inline never] pair x y = (x, y)

(* Clean callees that throw Java-side errors: thrown, not returned. *)
let[@inline never] get (a : int array) i = a.(i)
let[@inline never] div x y = x / y
let[@inline never] get_wrapped a i = 1 + get a i
let[@inline never] sget (s : string) i = Char.code s.[i]

(* Raises inside its own try: thrown to the handler, nothing returned. *)
let[@inline never] safe_find tbl k = try Hashtbl.find tbl k with Not_found -> -1
(* ... unless the handler raises again. *)
let[@inline never] reraise_find tbl k = try Hashtbl.find tbl k with Not_found -> raise Exit
let[@inline never] reraise_same tbl k = try Hashtbl.find tbl k with e -> raise e

(* Raises only through a tail call out of its group, or another unit. *)
let[@inline never] raiser n = if n > 2 then raise (Failure "raiser") else n
let[@inline never] via_tail n = raiser (n + 1)
let[@inline never] via_stdlib n = if n > 2 then failwith "via_stdlib" else n
let[@inline never] via_tail_float x = if x > 2.0 then raise Exit else x +. 1.0
let[@inline never] via_tail_float2 x = via_tail_float (x *. 2.0)

(* Recursion: only the base case raises, two frames away. *)
let rec ping n = if n <= 0 then raise Not_found else 1 + pong (n - 1)
and pong n = if n = 1 then 7 else 2 + ping (n - 1)

(* Deferred tail calls: in-group (even/odd), and through a plain tail call out of the group. *)
let rec even n = if n = 0 then true else odd (n - 1)
and odd n = if n = 0 then false else even (n - 1)
let[@inline never] even_out n = even n
let[@inline never] count_even n = if even_out n then 1 else 0
let rec countdown n acc = if n = 0 then acc else countdown (n - 1) (acc + 1)
let[@inline never] countdown_out n = countdown n 0

(* Through a closure: unknown. *)
let[@inline never] call_closure f x = 1 + f x
let[@inline never] tail_closure f x = f x

(* Known closures: an inlined higher-order function's parameter, called directly (known_callee). *)
let[@inline] app f x = f x + 1
let[@inline never] via_known n = app (fun x -> if x > 5 then raise Exit else x + n) n
let[@inline never] via_known_clean n = app (fun x -> x + n) n
let[@inline] app2 f x = if f x then 1 else 0
let[@inline never] via_known_deep n = app2 (fun x -> even (x + n)) n

(* Stack_overflow in a clean, non-tail recursive function. *)
let rec depth n = if n = 0 then 0 else 1 + depth (n - 1)
let rec forever n = 1 + forever (n + 1)

let report name f =
  match f () with
  | v -> Printf.printf "%s = %d\n" name v
  | exception Invalid_argument m -> Printf.printf "%s: Invalid_argument %s\n" name m
  | exception Division_by_zero -> Printf.printf "%s: Division_by_zero\n" name
  | exception Not_found -> Printf.printf "%s: Not_found\n" name
  | exception Exit -> Printf.printf "%s: Exit\n" name
  | exception Failure m -> Printf.printf "%s: Failure %s\n" name m

let () =
  let a = [| 1; 2; 3 |] in
  let s = 0.0 |> fun s -> ref s in
  let acc = ref 0 in
  for i = 1 to 1000 do
    acc := add !acc i;
    s := fadd !s (float i)
  done;
  Printf.printf "%d %.1f %d\n" !acc !s (fst (pair 3 4));
  report "get" (fun () -> get a 1);
  report "get out" (fun () -> get a 3);
  report "get_wrapped out" (fun () -> get_wrapped a (-1));
  report "sget out" (fun () -> sget "ab" 2);
  report "div" (fun () -> div 7 2);
  report "div zero" (fun () -> div 7 0);
  let tbl = Hashtbl.create 4 in
  Hashtbl.replace tbl 1 10;
  report "safe_find" (fun () -> safe_find tbl 1 + safe_find tbl 2);
  report "reraise_find" (fun () -> reraise_find tbl 1 + reraise_find tbl 2);
  report "reraise_same" (fun () -> reraise_same tbl 1 + reraise_same tbl 2);
  report "via_tail ok" (fun () -> 1 + via_tail 1);
  report "via_tail raises" (fun () -> 1 + via_tail 5);
  report "via_stdlib" (fun () -> 1 + via_stdlib 5);
  report "via_tail_float" (fun () -> int_of_float (via_tail_float2 0.5 +. 1.0));
  report "via_tail_float raises" (fun () -> int_of_float (via_tail_float2 3.0 +. 1.0));
  report "ping" (fun () -> 1 + ping 10);
  report "ping odd" (fun () -> 1 + ping 11);
  report "count_even" (fun () -> 1 + count_even 3_000_001 + count_even 3_000_000);
  report "countdown_out" (fun () -> 1 + countdown_out 3_000_000);
  report "via_known" (fun () -> 1 + via_known 2);
  report "via_known raises" (fun () -> 1 + via_known 7);
  report "via_known_clean" (fun () -> 1 + via_known_clean 7);
  report "via_known_deep" (fun () -> 1 + via_known_deep 2_000_001);
  report "call_closure" (fun () -> call_closure (fun x -> if x > 0 then raise Exit else x) 1);
  report "tail_closure" (fun () -> 1 + tail_closure (fun x -> if x > 0 then raise Exit else x) 1);
  report "tail_closure deep" (fun () -> 1 + tail_closure (fun n -> if even n then 1 else 0) 2_000_000);
  (match 1 + forever 0 with
   | _ -> print_endline "impossible"
   | exception Stack_overflow -> print_endline "forever: Stack_overflow");
  Printf.printf "depth small %d\n" (depth 1000)
