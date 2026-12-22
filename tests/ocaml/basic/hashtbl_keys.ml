external compare : 'a -> 'a -> int = "%compare"

let same a b = compare a b = 0
let different a b = compare a b <> 0
let hash count limit seed x = Hashtbl.seeded_hash_param count limit seed x

let () =
  List.iter (fun len ->
      let bytes = Bytes.init len (fun i -> Char.chr ((i * 173 + 128) land 255)) in
      let s = Bytes.unsafe_to_string bytes in
      List.iter (fun seed ->
          Printf.printf "%d %d %d %d %d\n"
            (String.seeded_hash seed s)
            (hash 10 100 seed s)
            (hash 1 0 seed s)
            (hash 0 100 seed s)
            (hash 3 3 seed (s, 19, s)))
        [0; 123; -1; min_int; max_int];
      if len > 0 then begin
        let last = len - 1 in
        Bytes.set bytes last (Char.chr (Char.code (Bytes.get bytes last) lxor 255));
        Printf.printf "%d %d\n" (String.seeded_hash 123 s) (hash 10 100 123 s)
      end)
    [0; 1; 2; 3; 4; 5; 6; 7; 8; 9; 10; 11; 12; 17; 18; 127; 128; 129; 4099]

let () =
  List.iter (fun n ->
      Printf.printf "%d %d %d\n" (hash 10 100 123 n) (hash 0 0 (-1) n)
        (hash (-1) (-1) min_int n))
    [min_int; -129; -1; 0; 128; max_int];
  Printf.printf "%d %d\n" (hash 10 100 123 "hello") (hash 10 100 123 (1, [2; 3]));
  Printf.printf "%b %b %b %b %b\n" (same (Sys.opaque_identity min_int) max_int)
    (same (Sys.opaque_identity max_int) max_int)
    (different (Sys.opaque_identity nan) nan) (same [1; 2] [1; 2]) (different "a" "b");
  let h = Hashtbl.create ~random:true 1 in
  Hashtbl.add h max_int "old";
  Hashtbl.add h max_int "new";
  Hashtbl.replace h max_int "replacement";
  for i = -100 to 100 do Hashtbl.replace h i (string_of_int i) done;
  List.iter print_endline (Hashtbl.find_all h max_int);
  Hashtbl.remove h max_int;
  Printf.printf "%s %s %d\n" (Hashtbl.find h max_int) (Hashtbl.find h (-100)) (Hashtbl.length h)

(* Tables of Hashtbl.Make over int keys: their copy stores keys in long fields (record sites whose
   type at the site is the functor's H.t, through MakeSeeded's argument). Mixed payloads from one
   functor, None then Some, collisions, custom equality, resizing during traversal, replace,
   remove, copy, and the generic Hashtbl functions on the same tables. *)
module IH = Hashtbl.Make (Int)
module Mod7 = Hashtbl.Make (struct type t = int let equal a b = a mod 7 = b mod 7 let hash x = x mod 7 land max_int end)
module SH = Hashtbl.Make (String)

let () =
  let ints = IH.create 1 and opts = IH.create 1 and strs = IH.create 1 in
  for i = -50 to 50 do
    IH.replace ints (i * 1_000_003) (i * i);
    IH.add opts i (if i land 1 = 0 then None else Some (string_of_int i));
    IH.replace strs (max_int - i) (String.make (i land 3) 'x')
  done;
  IH.replace opts 0 (Some "zero");
  IH.add opts 1 None;
  Printf.printf "%d %d %d\n" (IH.length ints) (IH.length opts) (IH.length strs);
  Printf.printf "%d %s %s %d\n" (IH.find ints (-50_000_150)) (match IH.find opts 0 with Some s -> s | None -> "-")
    (match IH.find_all opts 1 with [ None; Some s ] -> s | _ -> "?") (String.length (IH.find strs (max_int - 3)));
  (* min_int and max_int collide in no particular way, but both must be found *)
  IH.replace ints min_int 1; IH.replace ints max_int 2;
  Printf.printf "%d %d %b\n" (IH.find ints min_int) (IH.find ints max_int) (IH.mem ints 0);
  (* resize during traversal is undefined; adding after it is not *)
  let c = IH.copy ints in
  IH.iter (fun k v -> if k > 0 then IH.remove c k else IH.replace c k (v + 1)) ints;
  IH.filter_map_inplace (fun k v -> if k mod 3 = 0 then None else Some (v * 2)) c;
  let sum t = IH.fold (fun k v acc -> acc + (k lxor v)) t 0 in
  Printf.printf "%d %d %d %d\n" (IH.length c) (sum c) (sum ints) (IH.stats ints).Hashtbl.num_bindings;
  (* custom equality: keys equal modulo 7 *)
  let m = Mod7.create 4 in
  List.iter (fun k -> Mod7.replace m k k) [ 1; 8; 15; 2; 9 ];
  Printf.printf "%d %d %d\n" (Mod7.length m) (Mod7.find m 22) (Mod7.find m 16);
  (* the same tables through the generic interface *)
  let g : (int, int) Hashtbl.t = Obj.magic ints in
  Printf.printf "%d %b\n" (Hashtbl.length g) (Hashtbl.fold (fun _ _ n -> n + 1) g 0 = IH.length ints);
  let r : (int, int) Hashtbl.t = Marshal.from_string (Marshal.to_string ints []) 0 in
  Printf.printf "%d %d\n" (Hashtbl.length r) (Hashtbl.fold (fun k v acc -> acc + (k lxor v)) r 0);
  IH.reset ints; IH.add ints 3 4;
  Printf.printf "%d %d\n" (IH.length ints) (IH.find ints 3);
  let s = SH.create 2 in
  SH.replace s "a" 1; SH.replace s "a" 2;
  Printf.printf "%d %d\n" (SH.find s "a") (SH.length s)
