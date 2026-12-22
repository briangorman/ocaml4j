(* Small higher-order functions (Array.iter, Array.init, a for_each of the program's own) are
   inlined where they are called, and their calls of a closure made at the call site become
   direct calls. The stdlib's semantics must hold: evaluation order, exceptions out of the
   closure, the length read once, elements read as the loop reaches them. *)
exception Stop of int

module Vec = struct
  type 'a t = { mutable items : 'a array; mutable len : int }

  let for_each v fn =
    for i = 0 to v.len - 1 do
      fn v.items.(i)
    done

  type 'a set = { vec : 'a t }

  (* a wrapper: inlined too *)
  let set_for_each s fn = for_each s.vec fn
end

let log = Buffer.create 64
let note fmt = Printf.bprintf log fmt

let () =
  (* a closure per outer iteration, capturing a ref *)
  let total = ref 0 in
  let a = Array.init 5 (fun i -> note "i%d " i; i * i) in
  for k = 1 to 3 do
    Array.iter (fun x -> total := !total + (k * x)) a
  done;
  Printf.printf "init order: %s\ntotal %d\n" (Buffer.contents log) !total;
  (* Array.init's f 0 is not called for empty or negative lengths *)
  Buffer.clear log;
  let e = Array.init 0 (fun i -> note "never %d" i; i) in
  Printf.printf "empty %d %S\n" (Array.length e) (Buffer.contents log);
  (try ignore (Array.init (-1) (fun i -> note "never %d" i; i)) with Invalid_argument m -> print_endline m);
  (* an exception out of the closure stops the loop *)
  (try Array.iteri (fun i x -> if x > 4 then raise (Stop i) else note "<%d>" x) a
   with Stop i -> Printf.printf "stopped at %d after %s\n" i (Buffer.contents log));
  (* elements are read as the loop reaches them; the length once, at the start *)
  let b = [| 1; 2; 3 |] in
  Array.iter (fun x -> b.(2) <- 30; print_int x; print_char ' ') b;
  print_newline ();
  let c = ref [| 1; 2; 3 |] in
  Array.iter (fun x -> c := [||]; print_int x; print_char ' ') !c;
  print_newline ();
  (* fold order, map, a closure of arity 2 and a toplevel function *)
  print_endline (Array.fold_left (fun acc x -> acc ^ string_of_int x) "" a);
  print_endline (Array.fold_right (fun x acc -> acc ^ string_of_int x) a "");
  Array.iter print_int (Array.map (fun x -> x + 1) a);
  print_newline ();
  Array.iter2 (fun x y -> Printf.printf "%d:%d " x y) a (Array.mapi (fun i x -> i + x) a);
  print_newline ();
  (* floats *)
  let fs = Array.init 4 (fun i -> float_of_int i /. 2.) in
  Printf.printf "%.2f\n" (Array.fold_left ( +. ) 0. fs);
  (* the program's own iterator and a wrapper of it *)
  let v = { Vec.items = [| "a"; "b"; "c"; "d" |]; len = 3 } in
  let acc = Buffer.create 8 in
  for _ = 1 to 2 do
    Vec.for_each v (fun s -> Buffer.add_string acc s)
  done;
  Vec.set_for_each { Vec.vec = v } (fun s -> Buffer.add_string acc (String.uppercase_ascii s));
  print_endline (Buffer.contents acc);
  (* a closure that raises out of the program's iterator *)
  match Vec.for_each v (fun s -> if s = "b" then raise Not_found) with
  | () -> print_endline "no exception"
  | exception Not_found -> print_endline "Not_found from for_each"
