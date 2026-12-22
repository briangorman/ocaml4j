(* The heap functor in this unit, applied to Int. *)
module type ORDERED = sig type t val compare : t -> t -> int end

(* A binary min-heap over a growable array, as a user would write it. *)
module Make (O : ORDERED) = struct
  type t = { mutable data : O.t array; mutable size : int }
  let create () = { data = [||]; size = 0 }
  let is_empty h = h.size = 0
  let add h x =
    if h.size = Array.length h.data then begin
      let d = Array.make (max 16 (2 * h.size)) x in
      Array.blit h.data 0 d 0 h.size;
      h.data <- d
    end;
    let i = ref h.size in
    h.size <- h.size + 1;
    while !i > 0 && O.compare x h.data.((!i - 1) / 2) < 0 do
      h.data.(!i) <- h.data.((!i - 1) / 2);
      i := (!i - 1) / 2
    done;
    h.data.(!i) <- x
  let pop_min h =
    if h.size = 0 then raise Not_found;
    let top = h.data.(0) in
    h.size <- h.size - 1;
    let x = h.data.(h.size) in
    let n = h.size in
    let i = ref 0 and continue = ref true in
    while !continue do
      let l = 2 * !i + 1 in
      if l >= n then continue := false
      else begin
        let c = if l + 1 < n && O.compare h.data.(l + 1) h.data.(l) < 0 then l + 1 else l in
        if O.compare h.data.(c) x < 0 then begin h.data.(!i) <- h.data.(c); i := c end
        else continue := false
      end
    done;
    if n > 0 then h.data.(!i) <- x;
    top
end

module Q = Make (Int)

(* Dijkstra on a deterministic, connected graph, as ../shortest.ml. *)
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
