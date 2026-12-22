(* Arrays held by records: ocamljc keeps some of them without a wrapper (backend/raw_storage.ml).
   Whatever reads the field must see one ordinary array. *)
type 'a buf = { mutable data : 'a array; mutable len : int }
type 'a opaque = { mutable any : 'a; mutable count : int }

let[@inline never] create n x = { data = Array.make n x; len = 0 }

let[@inline never] push b x =
  if Array.length b.data = 0 then b.data <- Array.make 4 x
  else if b.len >= Array.length b.data then begin
    let s = Array.make (2 * Array.length b.data) x in
    Array.blit b.data 0 s 0 b.len;
    b.data <- s
  end;
  b.data.(b.len) <- x;
  b.len <- b.len + 1

let[@inline never] data b = b.data
let empty () = { data = [||]; len = 0 }
let of_list l = let b = empty () in List.iter (push b) l; b
let show f b = String.concat " " (List.init b.len (fun i -> f b.data.(i)))
let raises f = match f () with _ -> "no exception" | exception Invalid_argument m -> m

let () =
  (* one identity, before and after other reads *)
  let b = of_list [ "a"; "b"; "c" ] in
  let d = data b in
  Printf.printf "same %b %b\n" (d == data b) (b.data == d);
  d.(1) <- "B";
  b.data.(2) <- "C";
  Printf.printf "%s | %s\n" (show Fun.id b) (String.concat " " (Array.to_list d));
  (* the slots past the end hold what Array.make put there *)
  Printf.printf "spare %s\n" d.(3);
  (* growing leaves the old array alone *)
  List.iter (push b) [ "d"; "e" ];
  push b "f";
  Printf.printf "old %d new %d same %b\n" (Array.length d) (Array.length b.data) (d == data b);
  d.(0) <- "z";
  print_endline (show Fun.id b)

let () =
  (* a copied record shares the array, as does one built from its fields *)
  let b = of_list [ Some 1; None; Some 3 ] in
  let c = { b with len = 2 } in
  let e = { data = b.data; len = 3 } in
  c.data.(0) <- Some 10;
  let s = function None -> "-" | Some n -> string_of_int n in
  Printf.printf "%s / %s / %s %b %b\n" (show s b) (show s c) (show s e) (b.data == c.data) (b.data == e.data)

let () =
  (* the generic operations *)
  let b = of_list [ "x"; "y" ] and c = of_list [ "x"; "y" ] in
  Printf.printf "equal %b compare %d hash %b\n" (b = c) (compare b c) (Hashtbl.hash b = Hashtbl.hash c);
  push c "z";
  Printf.printf "equal %b compare %d\n" (b = c) (compare b c);
  let m : string buf = Marshal.from_string (Marshal.to_string c []) 0 in
  push m "w";
  Printf.printf "%s / %s\n" (show Fun.id m) (show Fun.id c);
  let o = Obj.repr (of_list [ "p"; "q" ]) in
  Printf.printf "obj %d %d %d %b\n" (Obj.size o) (Obj.tag (Obj.field o 0)) (Obj.size (Obj.field o 0))
    (Obj.field o 0 == Obj.field o 0);
  let dup : string buf = Obj.obj (Obj.dup o) in
  (Obj.obj o : string buf).data.(0) <- "P";
  print_endline (show Fun.id dup)

let () =
  (* every kind of element: floats are flat, ints may be unboxed *)
  let f = of_list [ 1.5; 2.5; 3.5; 4.5; 5.5 ] in
  Printf.printf "%s tag %b\n" (show string_of_float f) (Obj.tag (Obj.repr f.data) = Obj.double_array_tag);
  let i = empty () in
  for k = 1 to 100 do push i (k * max_int / 100) done;
  Printf.printf "%d %d\n" (Array.fold_left ( + ) 0 (Array.sub i.data 0 i.len)) i.data.(99);
  let c = create 3 'c' and n = create 40 None in
  push c 'd'; push n (Some 2);
  Printf.printf "%c%c %d %b\n" c.data.(0) c.data.(1) (Array.length n.data) (n.data.(0) = Some 2 && n.data.(39) = None);
  let z = create 0 "no" in
  Printf.printf "%b\n" (z.data = [||])

let () =
  (* bounds *)
  let b = of_list [ "a" ] in
  print_endline (raises (fun () -> b.data.(4)));
  print_endline (raises (fun () -> b.data.(-1) <- "x"; ""));
  print_endline (raises (fun () -> b.data.(max_int)));
  let[@inline never] grow b n = let s = Array.make 2 "" in Array.blit b.data 0 s 0 n; b.data <- s in
  print_endline (raises (fun () -> grow b 3; ""));
  print_endline (raises (fun () -> b.data <- Array.make (-1) ""; ""));
  print_endline (show Fun.id b);
  let overlap = of_list [ "1"; "2"; "3"; "4" ] in
  Array.blit overlap.data 0 overlap.data 1 3;
  print_endline (show Fun.id overlap)

let () =
  (* fields whose type does not say "array" *)
  let o = { any = Array.make 3 "k"; count = 1 } in
  let[@inline never] get o = o.any in
  (get o).(1) <- "l";
  Printf.printf "%s %b\n" (String.concat "" (Array.to_list o.any)) (get o == o.any);
  o.any <- Array.make 2 "m";
  let { any; count } = o in
  any.(0) <- "n";
  Printf.printf "%s%s %d\n" o.any.(0) o.any.(1) count

let () =
  (* one array stored in two records, or twice, stays one array *)
  let a = empty () and b = empty () in
  let s = Array.make 2 "s" in
  a.data <- s; b.data <- s;
  a.data.(0) <- "t";
  Printf.printf "%s %b\n" b.data.(0) (a.data == b.data);
  let l = List.init 3 (fun _ -> empty ()) in
  let t = Array.make 2 "t" in
  List.iter (fun r -> r.data <- t) l;
  let rs = Array.of_list l in
  let u = Array.make 2 "u" in
  for i = 0 to 2 do rs.(i).data <- u done;
  u.(1) <- "v";
  Printf.printf "%b %s\n" (List.for_all (fun r -> r.data == u) l) rs.(2).data.(1)

type node = { mutable next : node array; mutable id : int }

let () =
  let rec n = { next = [| m |]; id = 1 } and m = { next = [||]; id = 2 } in
  m.next <- Array.make 2 n;
  Printf.printf "%d %d %b\n" n.next.(0).id m.next.(1).id (m.next.(0).next.(0) == m)

(* The same record under a type that does not say the field is an array, and at types whose
   arrays have storage of their own. *)
module Hidden : sig
  type 'a store
  type 'a t = { mutable data : 'a store; mutable len : int }
  val make : int -> 'a -> 'a t
  val first : 'a store -> 'a
end = struct
  type 'a store = 'a array
  type 'a t = 'a buf = { mutable data : 'a array; mutable len : int }
  let make = create
  let first a = a.(0)
end

let () =
  let t : int buf = create 3 7 in
  t.data.(1) <- t.data.(0) + 1;
  push t max_int;
  let sum = ref 0 in
  for i = 0 to Array.length t.data - 1 do sum := !sum + t.data.(i) done;
  Printf.printf "%d %d %b\n" !sum t.data.(0) (t.data == t.data);
  print_endline (raises (fun () -> string_of_int t.data.(3)));
  Printf.printf "%d\n" (Array.fold_left ( + ) 0 (create 2 7).data);
  let f : bool buf = create 3 false in
  f.data.(2) <- true;
  Printf.printf "%b %b %d\n" f.data.(0) f.data.(2) (Array.length f.data);
  let c : char buf = create 3 'a' in
  c.data.(1) <- 'b';
  Printf.printf "%c%c\n" c.data.(0) c.data.(1);
  let l : int list buf = create 2 [] in
  l.data.(0) <- [ 1; 2 ];
  Printf.printf "%d %b\n" (List.length l.data.(0)) (l.data.(1) = []);
  let h = Hidden.make 2 "h" in
  let s = h.Hidden.data in
  h.Hidden.len <- 1;
  Printf.printf "%s %b\n" (Hidden.first s) (s == h.Hidden.data)
