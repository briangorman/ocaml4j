(* ocamlc-flags: -I +unix -I +threads unix.cma threads.cma *)
(* Loops with no calls that wait for another thread to set a flag: a self-recursive function and
   a for loop. The waiting thread must yield at its poll points (the master lock's tick), so
   compiled code must keep polling in both (the JIT can hoist a plain flag read out of them). *)
let flag = ref false

let rec wait n = if !flag then n else wait (n + 1)

let setter () =
  Thread.delay 0.2;
  flag := true

let () =
  let t = Thread.create setter () in
  let n = wait 0 in
  Thread.join t;
  Printf.printf "self-recursive loop: woken %b\n" (n > 0);
  flag := false;
  let t = Thread.create setter () in
  let seen = ref (-1) in
  (try
     for i = 0 to max_int do
       if !flag then begin seen := i; raise Exit end
     done
   with Exit -> ());
  Thread.join t;
  Printf.printf "for loop: woken %b\n" (!seen > 0)
