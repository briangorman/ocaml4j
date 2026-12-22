(* let rec records, made once as their typed class (or through a dummy where that is not proven) *)
type node = { mutable parent : node; mutable bb : string option; mutable dfs : int; mutable up : bool }
type big = { mutable a : int; mutable b : big list; mutable c : char; mutable f : unit -> int; mutable s : string }
type shape = Dot | Ring of { mutable n : int; mutable next : shape } | Link of { mutable next : shape; mutable m : int }
type mixed = { mutable x : float; mutable k : int; mutable self : mixed option }

let constant () = let rec r = { parent = r; bb = None; dfs = 0; up = true } in r
let computed n = let rec r = { parent = r; bb = Some (string_of_int n); dfs = (n * 3) + 1; up = n > 2 } in r
let parameter n up = let rec r = { parent = r; bb = None; dfs = n; up } in r
let called f = let rec r = { parent = r; bb = None; dfs = f (); up = false } in r
let pair n =
  let rec r = { parent = s; bb = Some "r"; dfs = n; up = true }
  and s = { parent = r; bb = Some "s"; dfs = n + 1; up = false } in
  (r, s)
let closure n =
  let rec r = { a = n; b = [ r; r ]; c = 'q'; f = (fun () -> r.a <- r.a + 1; r.a * n); s = String.make 2 'z' } in
  r
let ring n = let rec r = Ring { n; next = Link { next = r; m = n * 2 } } in r
let link n = let rec l = Link { next = l; m = n } in l
let mixed x = let rec r = { x; k = 4; self = Some r } in r
let with_function n =
  let rec r = { a = n; b = []; c = 'w'; f = get; s = "" } and get () = r.a + 5 in
  r
(* a later definition is read by the record's: its value is not known when the record is made *)
let dynamic g = let rec r = { parent = r; bb = None; dfs = n; up = true } and n = g () in r

let show r =
  Printf.printf "%b %s %d %b" (r.parent.parent == r) (Option.value ~default:"-" r.bb) r.dfs r.up;
  r.dfs <- r.dfs + 1; r.up <- not r.up; r.bb <- Some "new";
  Printf.printf " -> %d %b %s\n" r.parent.parent.dfs r.up (Option.get r.parent.parent.bb)

exception Stop
let () =
  show (constant ()); show (computed 2); show (computed max_int); show (parameter (-7) true);
  show (called (fun () -> 9)); show (dynamic (fun () -> 12));
  (try ignore (called (fun () -> raise Stop)) with Stop -> print_endline "stopped");
  let r, s = pair 5 in
  show r; show s;
  let c = closure 3 in
  Printf.printf "%d %d %d %c %s\n" (c.f ()) ((List.hd c.b).f ()) c.a c.c c.s;
  (match ring 4 with
   | Ring ({ next = Link l; _ } as r) as v ->
       r.n <- r.n + 1; l.m <- l.m + r.n;
       Printf.printf "ring %d %d %b %d\n" r.n l.m (l.next == v) (Obj.tag (Obj.repr v))
   | _ -> print_endline "?");
  (match link 6 with Link l as v -> Printf.printf "link %d %b %d\n" l.m (l.next == v) (Obj.tag (Obj.repr v)) | _ -> print_endline "?");
  let m = mixed 1.5 in
  m.x <- m.x *. 2.; m.k <- m.k + 1;
  Printf.printf "%.1f %d %b\n" m.x m.k (match m.self with Some s -> s == m | None -> false);
  Printf.printf "%d\n" ((with_function 8).f ());
  let u : node = Marshal.from_string (Marshal.to_string (computed 4) []) 0 in
  show u;
  let copy = { (constant ()) with dfs = 77 } in
  Printf.printf "%d %d %d\n" copy.dfs copy.parent.dfs (Obj.size (Obj.repr copy))
