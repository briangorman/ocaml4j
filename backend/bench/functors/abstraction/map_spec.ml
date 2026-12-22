module IM = struct
  (* The standard library's Map algorithm (add, find_opt, fold, cardinal), written for int keys. *)
  type 'a t = Empty | Node of { l : 'a t; v : int; d : 'a; r : 'a t; h : int }
  let height = function Empty -> 0 | Node { h; _ } -> h
  let create l x d r =
    let hl = height l and hr = height r in
    Node { l; v = x; d; r; h = (if hl >= hr then hl + 1 else hr + 1) }
  let bal l x d r =
    let hl = match l with Empty -> 0 | Node { h; _ } -> h in
    let hr = match r with Empty -> 0 | Node { h; _ } -> h in
    if hl > hr + 2 then begin
      match l with
      | Empty -> invalid_arg "Map.bal"
      | Node { l = ll; v = lv; d = ld; r = lr; _ } ->
          if height ll >= height lr then create ll lv ld (create lr x d r)
          else begin
            match lr with
            | Empty -> invalid_arg "Map.bal"
            | Node { l = lrl; v = lrv; d = lrd; r = lrr; _ } ->
                create (create ll lv ld lrl) lrv lrd (create lrr x d r)
          end
    end
    else if hr > hl + 2 then begin
      match r with
      | Empty -> invalid_arg "Map.bal"
      | Node { l = rl; v = rv; d = rd; r = rr; _ } ->
          if height rr >= height rl then create (create l x d rl) rv rd rr
          else begin
            match rl with
            | Empty -> invalid_arg "Map.bal"
            | Node { l = rll; v = rlv; d = rld; r = rlr; _ } ->
                create (create l x d rll) rlv rld (create rlr rv rd rr)
          end
    end
    else Node { l; v = x; d; r; h = (if hl >= hr then hl + 1 else hr + 1) }
  let empty = Empty
  let rec add x data = function
    | Empty -> Node { l = Empty; v = x; d = data; r = Empty; h = 1 }
    | Node { l; v; d; r; h } as m ->
        let c = Int.compare x v in
        if c = 0 then if d == data then m else Node { l; v = x; d = data; r; h }
        else if c < 0 then
          let ll = add x data l in
          if l == ll then m else bal ll v d r
        else
          let rr = add x data r in
          if r == rr then m else bal l v d rr
  let rec find_opt x = function
    | Empty -> None
    | Node { l; v; d; r; _ } ->
        let c = Int.compare x v in
        if c = 0 then Some d else find_opt x (if c < 0 then l else r)
  let rec fold f m accu =
    match m with Empty -> accu | Node { l; v; d; r; _ } -> fold f r (f v d (fold f l accu))
  let rec cardinal = function Empty -> 0 | Node { l; r; _ } -> cardinal l + 1 + cardinal r
end

(* As ../../programs/mapfunctor.ml *)
let () =
  Bench.run (fun () ->
    let n = 200_000 in
    let key i = (i * 1_103_515_245 + 12345) land 0xFFFFFF in
    let m = ref IM.empty in
    for i = 0 to n - 1 do m := IM.add (key i) i !m done;
    let s = ref 0 in
    for i = 0 to n - 1 do match IM.find_opt (key i) !m with Some v -> s := !s + v | None -> () done;
    Printf.sprintf "%d %d %d\n" (IM.cardinal !m) !s (IM.fold (fun k _ acc -> (acc + k) land 0xFFFFFFF) !m 0))
