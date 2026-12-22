(* Two domains read a record's array for the first time together: both get the same one, and
   neither undoes a store (see record_arrays.ml). *)
type 'a buf = { mutable data : 'a array; mutable len : int }

let[@inline never] fill b x = b.data <- Array.make 4 x
let[@inline never] data b = b.data

let () =
  let rounds = 20_000 in
  let bufs = Array.init rounds (fun _ -> { data = [||]; len = 0 }) in
  Array.iter (fun b -> fill b "old") bufs;
  let go = Atomic.make 0 in
  let start () = Atomic.incr go; while Atomic.get go < 2 do Domain.cpu_relax () done in
  let other = Domain.spawn (fun () -> start (); Array.map data bufs) in
  start ();
  let mine = Array.map data bufs in
  let theirs = Domain.join other in
  let same = ref true in
  Array.iteri (fun i a -> if not (a == theirs.(i) && a == bufs.(i).data) then same := false) mine;
  Printf.printf "same %b\n" !same;
  Array.iter (fun b -> fill b "old") bufs;
  Atomic.set go 0;
  let reader = Domain.spawn (fun () -> start (); Array.iter (fun b -> ignore (Sys.opaque_identity (data b))) bufs) in
  start ();
  Array.iter (fun b -> fill b "new") bufs;
  Domain.join reader;
  Printf.printf "kept %b\n" (Array.for_all (fun b -> b.data.(0) = "new") bufs)
