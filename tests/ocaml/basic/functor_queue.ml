(* Heaps over an array of their functor's element type. Where the argument makes the elements ints,
   ocamljc stores them in an int array (record_sites, param_arrays); every instance must behave as
   natively: duplicates, both orders, a string instance, empty access, copying, clearing, regrowth,
   invalid indices, the array seen through an alias, and generic access to it. *)

module type ORD = sig type t val compare : t -> t -> int end

module Heap (O : ORD) = struct
  type t = { mutable data : O.t array; mutable size : int }
  let create () = { data = [||]; size = 0 }
  let clear h = h.data <- [||]; h.size <- 0
  let copy h = { data = Array.copy h.data; size = h.size }
  let storage h = h.data
  let add h x =
    if h.size = Array.length h.data then begin
      let d = Array.make (max 4 (2 * h.size)) x in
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
  let pop h =
    if h.size = 0 then raise Not_found;
    let top = h.data.(0) in
    h.size <- h.size - 1;
    let x = h.data.(h.size) and n = h.size in
    let i = ref 0 and continue = ref true in
    while !continue do
      let l = 2 * !i + 1 in
      if l >= n then continue := false
      else begin
        let c = if l + 1 < n && O.compare h.data.(l + 1) h.data.(l) < 0 then l + 1 else l in
        if O.compare h.data.(c) x < 0 then begin h.data.(!i) <- h.data.(c); i := c end else continue := false
      end
    done;
    if n > 0 then h.data.(!i) <- x;
    top
  let peek h i = h.data.(i)
  let drain h = let r = ref [] in (try while true do r := pop h :: !r done with Not_found -> ()); List.rev !r
end

module Min = Heap (Int)
module Max = Heap (struct type t = int let compare a b = compare b a end)
module Str = Heap (String)
module PQ = Pqueue.MakeMin (Int)

let ints = [ 5; 3; max_int; 8; min_int; 3; 0; -1; 1 lsl 40; 8; 42; 3; -(1 lsl 40) ]
let show l = String.concat " " (List.map string_of_int l)

let () =
  let h = Min.create () in
  List.iter (Min.add h) ints;
  let c = Min.copy h in
  Min.add h 7;
  print_endline (show (Min.drain h));
  print_endline (show (Min.drain c));
  (try ignore (Min.pop h) with Not_found -> print_endline "empty");
  let m = Max.create () in
  List.iter (Max.add m) ints;
  print_endline (show (Max.drain m));
  (* regrowth across many sizes, then clear and reuse *)
  let g = Min.create () in
  for i = 1000 downto 1 do Min.add g (i * 7919 mod 1009) done;
  Printf.printf "%d %d %d\n" g.Min.size (Min.pop g) (Min.pop g);
  Min.clear g;
  Min.add g 2; Min.add g 1;
  Printf.printf "%d %d\n" (Min.pop g) g.Min.size;
  (* invalid index, through the functor's own access *)
  (try ignore (Min.peek g 1_000_000) with Invalid_argument s -> print_endline s);
  (* the storage seen through an alias, and generically *)
  let a = Min.create () in
  List.iter (Min.add a) [ 4; 1; 3 ];
  let s = Min.storage a in
  s.(0) <- -5;
  Printf.printf "%d %d %s\n" (Min.pop a) (Array.length s) (show (Array.to_list (Array.sub s 0 2)));
  let r : Min.t = Marshal.from_string (Marshal.to_string a []) 0 in
  Printf.printf "%s %b %d\n" (show (Min.drain r)) (Array.length (Obj.obj (Obj.field (Obj.repr a) 0)) = Array.length s)
    (Hashtbl.hash (Array.sub s 0 a.Min.size));
  let t = Str.create () in
  List.iter (fun k -> Str.add t (string_of_int k)) ints;
  print_endline (String.concat " " (Str.drain t));
  let q = PQ.create () in
  List.iter (PQ.add q) ints;
  print_endline (show (List.init (PQ.length q) (fun _ -> Option.get (PQ.pop_min q))))
