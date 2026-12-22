(* The standard library's heap functor (Pqueue.MakeMin), applied to Int. *)
module Q = struct
  module P = Pqueue.MakeMin (Int)
  let create = P.create
  let is_empty = P.is_empty
  let add = P.add
  let pop_min q = match P.pop_min q with Some x -> x | None -> raise Not_found
end

(* Dijkstra on a deterministic, connected graph, as backend/bench/programs/shortest.ml. *)
let () =
  Bench.run (fun () ->
    let n = 65536 in
    let d = Array.make n max_int in
    let q = Q.create () in
    d.(0) <- 0;
    Q.add q 0;
    let popped = ref 0 and digest = ref 0 in
    while not (Q.is_empty q) do
      let x = Q.pop_min q in
      incr popped;
      digest := (!digest * 65599 + x) land 0x3fff_ffff;
      let u = x land 65535 and du = x lsr 16 in
      if du = d.(u) then
        for j = 0 to 5 do
          let z = (u * 1103515245 + j * 2654435761 + 12345) land 0x3fff_ffff in
          let v = if j = 0 then (u + 1) land 65535 else z land 65535 in
          let dv = du + 1 + ((z lsr 16) land 255) in
          if dv < d.(v) then begin
            d.(v) <- dv;
            Q.add q ((dv lsl 16) lor v)
          end
        done
    done;
    Printf.sprintf "%d %d %d\n" !popped !digest (Array.fold_left (+) 0 d))
