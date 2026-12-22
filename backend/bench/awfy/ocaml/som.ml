(* Port of the Are We Fast Yet benchmarks' collection library (benchmarks/Java/src/som),
   which is based on the SOM class library. Copyright (c) 2001-2016 see AUTHORS.md of
   https://github.com/smarr/are-we-fast-yet; MIT License, see ../LICENSE.

   As in the other ports, the benchmarks use these collections and not the language's own:
   a growable [Vector] (fixed-size arrays, copied to grow), a [Set] and an [IdentitySet] on top
   of it, and a hash [Dictionary] with chained buckets, keyed by a custom hash. *)

let initial_size = 10

exception Not_implemented

module Random = struct
  type t = { mutable seed : int }

  let create () = { seed = 74755 }

  let next r =
    r.seed <- ((r.seed * 1309) + 13849) land 65535;
    r.seed
end

(* The Java version's storage is an Object[] created on the first insertion; here the array is
   created then too, filled with the first element (an OCaml array needs an element), and
   slots past [last_idx] are never read. *)
module Vector = struct
  type 'a t = {
    mutable storage : 'a array;
    mutable first_idx : int;
    mutable last_idx : int;
    capacity_hint : int;
  }

  let make size = { storage = [||]; first_idx = 0; last_idx = 0; capacity_hint = size }
  let create () = make 0

  let with_ elem =
    let v = make 1 in
    v.storage <- Array.make 1 elem;
    v.last_idx <- 1;
    v

  (* the element at [idx]; Java's version returns null past the end *)
  let at v idx = v.storage.(idx)

  let grow v needed elem =
    if Array.length v.storage = 0 then
      v.storage <- Array.make (max needed (if v.capacity_hint > 0 then v.capacity_hint else initial_size)) elem
    else if needed > Array.length v.storage then begin
      let n = ref (Array.length v.storage) in
      while !n < needed do
        n := !n * 2
      done;
      let s = Array.make !n elem in
      Array.blit v.storage 0 s 0 (Array.length v.storage);
      v.storage <- s
    end

  let at_put v idx value =
    grow v (idx + 1) value;
    v.storage.(idx) <- value;
    if v.last_idx < idx + 1 then v.last_idx <- idx + 1

  let append v elem =
    if Array.length v.storage = 0 then
      v.storage <- Array.make (if v.capacity_hint > 0 then v.capacity_hint else initial_size) elem
    else if v.last_idx >= Array.length v.storage then begin
      let s = Array.make (2 * Array.length v.storage) elem in
      Array.blit v.storage 0 s 0 v.last_idx;
      v.storage <- s
    end;
    v.storage.(v.last_idx) <- elem;
    v.last_idx <- v.last_idx + 1

  let is_empty v = v.last_idx = v.first_idx

  let for_each v fn =
    for i = v.first_idx to v.last_idx - 1 do
      fn v.storage.(i)
    done

  let has_some v fn =
    let rec go i = i < v.last_idx && (fn v.storage.(i) || go (i + 1)) in
    go v.first_idx

  let get_one v fn =
    let rec go i =
      if i >= v.last_idx then None
      else
        let e = v.storage.(i) in
        if fn e then Some e else go (i + 1)
    in
    go v.first_idx

  let first v = if is_empty v then None else Some v.storage.(v.first_idx)

  let remove_first v =
    if is_empty v then None
    else begin
      v.first_idx <- v.first_idx + 1;
      Some v.storage.(v.first_idx - 1)
    end

  let remove v obj =
    if Array.length v.storage = 0 || is_empty v then false
    else begin
      let new_array = Array.make (Array.length v.storage) v.storage.(v.first_idx) in
      let new_last = ref 0 and found = ref false in
      for_each v (fun it ->
          if it == obj then found := true
          else begin
            new_array.(!new_last) <- it;
            incr new_last
          end);
      v.storage <- new_array;
      v.last_idx <- !new_last;
      v.first_idx <- 0;
      !found
    end

  (* Java's version allocates a new array of the same capacity; here the old one is kept,
     its slots unreachable through the vector *)
  let remove_all v =
    v.first_idx <- 0;
    v.last_idx <- 0

  let size v = v.last_idx - v.first_idx
  let capacity v = Array.length v.storage

  let swap s i j =
    let t = s.(i) in
    s.(i) <- s.(j);
    s.(j) <- t

  let rec sort_range v i j (c : 'a -> 'a -> int) =
    let n = j + 1 - i in
    if n > 1 then begin
      let s = v.storage in
      let di = ref s.(i) and dj = ref s.(j) in
      if c !di !dj > 0 then begin
        swap s i j;
        let tt = !di in
        di := !dj;
        dj := tt
      end;
      if n > 2 then begin
        let ij = (i + j) / 2 in
        let dij = ref s.(ij) in
        if c !di !dij <= 0 then begin
          if c !dij !dj > 0 then begin
            swap s j ij;
            dij := !dj
          end
        end
        else begin
          swap s i ij;
          dij := !di
        end;
        if n > 3 then begin
          let k = ref i and l = ref (j - 1) in
          let continue = ref true in
          while !continue do
            while !k <= !l && c !dij s.(!l) <= 0 do
              decr l
            done;
            incr k;
            while !k <= !l && c s.(!k) !dij <= 0 do
              incr k
            done;
            if !k > !l then continue := false else swap s !k !l
          done;
          sort_range v i !l c;
          sort_range v !k j c
        end
      end
    end

  let sort v c = if size v > 0 then sort_range v v.first_idx (v.last_idx - 1) c
end

(* [Set] compares with an equality ([equal]); [IdentitySet] is a set with [( == )] *)
module Set = struct
  type 'a t = { items : 'a Vector.t; equal : 'a -> 'a -> bool }

  let create ?(size = initial_size) equal = { items = Vector.make size; equal }
  let identity ?size () = create ?size ( == )
  let size s = Vector.size s.items
  let for_each s fn = Vector.for_each s.items fn
  let has_some s fn = Vector.has_some s.items fn
  let get_one s fn = Vector.get_one s.items fn
  let contains s obj = has_some s (fun e -> s.equal e obj)
  let add s obj = if not (contains s obj) then Vector.append s.items obj

  let collect s fn =
    let coll = Vector.create () in
    for_each s (fun e -> Vector.append coll (fn e));
    coll

  let remove_all s = Vector.remove_all s.items
end

module type HASHED = sig
  type t

  val custom_hash : t -> int
  val equal : t -> t -> bool
end

(* Java's Dictionary<K extends CustomHash, V>; [Identity] is IdentityDictionary *)
module Dictionary = struct
  module Make (K : HASHED) = struct
    type key = K.t

    (* a bucket's chain: Java's Entry, null-terminated *)
    type 'v entry = Nil | Entry of { hash : int; key : key; mutable value : 'v; mutable next : 'v entry }

    type 'v t = { mutable buckets : 'v entry array; mutable size : int }

    let initial_capacity = 16
    let create ?(size = initial_capacity) () = { buckets = Array.make size Nil; size = 0 }

    let hash key =
      let h = K.custom_hash key land 0xFFFF_FFFF in
      h lxor (h lsr 16)

    let size d = d.size
    let is_empty d = d.size = 0
    let bucket_idx d hash = (Array.length d.buckets - 1) land hash

    let at d key =
      let hash = hash key in
      let rec go = function
        | Nil -> None
        | Entry e -> if e.hash = hash && K.equal key e.key then Some e.value else go e.next
      in
      go d.buckets.(bucket_idx d hash)

    let contains_key d key =
      let hash = hash key in
      let rec go = function Nil -> false | Entry e -> (e.hash = hash && K.equal key e.key) || go e.next in
      go d.buckets.(bucket_idx d hash)

    let new_entry key value hash = Entry { hash; key; value; next = Nil }
    let set_next tail next = match tail with Entry t -> t.next <- next | Nil -> ()

    let split_bucket d old_length i head =
      let lo_head = ref Nil and lo_tail = ref Nil and hi_head = ref Nil and hi_tail = ref Nil in
      let rec go current =
        match current with
        | Nil -> ()
        | Entry e ->
            let hd, tl = if e.hash land old_length = 0 then (lo_head, lo_tail) else (hi_head, hi_tail) in
            if !tl == Nil then hd := current else set_next !tl current;
            tl := current;
            go e.next
      in
      go head;
      if !lo_tail != Nil then begin
        set_next !lo_tail Nil;
        d.buckets.(i) <- !lo_head
      end;
      if !hi_tail != Nil then begin
        set_next !hi_tail Nil;
        d.buckets.(i + old_length) <- !hi_head
      end

    let resize d =
      let old_storage = d.buckets in
      let old_length = Array.length old_storage in
      d.buckets <- Array.make (old_length * 2) Nil;
      for i = 0 to old_length - 1 do
        match old_storage.(i) with
        | Nil -> ()
        | Entry e as current ->
            old_storage.(i) <- Nil;
            if e.next == Nil then d.buckets.(e.hash land (Array.length d.buckets - 1)) <- current
            else split_bucket d old_length i current
      done

    let insert_bucket_entry d key value hash head =
      let rec go = function
        | Nil -> ()
        | Entry e ->
            if e.hash = hash && K.equal key e.key then e.value <- value
            else if e.next == Nil then begin
              d.size <- d.size + 1;
              e.next <- new_entry key value hash
            end
            else go e.next
      in
      go head

    let at_put d key value =
      let hash = hash key in
      let i = bucket_idx d hash in
      (match d.buckets.(i) with
      | Nil ->
          d.buckets.(i) <- new_entry key value hash;
          d.size <- d.size + 1
      | current -> insert_bucket_entry d key value hash current);
      if d.size > Array.length d.buckets then resize d

    let remove_all d =
      d.buckets <- Array.make (Array.length d.buckets) Nil;
      d.size <- 0

    let collect d fn =
      let v = Vector.make d.size in
      Array.iter
        (fun b ->
          let rec go = function
            | Nil -> ()
            | Entry e ->
                Vector.append v (fn e.key e.value);
                go e.next
          in
          go b)
        d.buckets;
      v

    let get_keys d = collect d (fun k _ -> k)
    let get_values d = collect d (fun _ v -> v)
  end

  module Identity (K : sig
    type t

    val custom_hash : t -> int
  end) =
    Make (struct
      include K

      let equal = ( == )
    end)
end
