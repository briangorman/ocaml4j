(* Unbounded tail calls run in bounded stack, as OCaml guarantees: mutual recursion, CPS, tail
   calls through closures and over-application, and effect handlers resuming in tail position
   (ocamljc: bounded trampolining). *)
let rec even n = if n = 0 then true else odd (n - 1)
and odd n = if n = 0 then false else even (n - 1)

let rec sum_cps n k = if n = 0 then k 0 else sum_cps (n - 1) (fun s -> k (s + n))

let rec loop (f : int -> int -> int) n acc = if n = 0 then acc else (f n) acc |> fun a -> step f n a
and step f n a = loop f (n - 1) a

let apply_twice f x = f (f x)
let rec down n = if n = 0 then 0 else apply_twice (fun x -> x) (down_tail (n - 1))
and down_tail n = if n = 0 then 0 else down_tail (n - 1)

open Effect
open Effect.Deep
type _ Effect.t += Yield : int -> unit Effect.t

let count n =
  let total = ref 0 in
  match_with (fun () -> for i = 1 to n do perform (Yield i) done) ()
    { retc = (fun () -> !total);
      exnc = raise;
      effc = (fun (type a) (e : a Effect.t) -> match e with
        | Yield i -> Some (fun (k : (a, _) continuation) -> total := !total + i; continue k ())
        | _ -> None) }

let () =
  Printf.printf "even: %b\n" (even 10_000_000);
  Printf.printf "cps: %d\n" (sum_cps 3_000_000 (fun s -> s));
  Printf.printf "closures: %d\n" (loop (fun n acc -> acc + n) 3_000_000 0);
  Printf.printf "down: %d\n" (down 5_000_000);
  Printf.printf "effects: %d\n" (count 3_000_000)
