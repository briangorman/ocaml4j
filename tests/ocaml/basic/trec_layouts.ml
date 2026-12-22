(* Typed record layouts, which ocamljc writes into the output of each compilation that uses them
   (backend/trec_layout.ml): small masks, large records with their int fields anywhere, bare options,
   int lists, aliases, abstract readers, and every generic consumer (Obj, Marshal, compare, hash).
   backend/compiler-test.sh also checks these classes from Java (TRecCheck.java). *)

(* one per layout of TRecCheck: R4_6, R4_2, R3_5, R2_2, R3_4 (an option), L7_3 and L8_1 *)
type r4_6 = { mutable a : string; mutable b : int; mutable c : int; mutable d : string }
type r4_2 = { mutable a2 : string; mutable b2 : int; mutable c2 : string; mutable d2 : string }
type r3_5 = { mutable x3 : int; mutable y3 : string; mutable z3 : int }
type r2_2 = { mutable s2 : string; mutable n2 : int }
type r3_4 = { mutable o0 : string; mutable opt : string option; mutable n3 : int }
type l7_3 = {
  mutable f0 : string; mutable f1 : int; mutable f2 : string; mutable f3 : string; mutable f4 : int;
  mutable f5 : string; mutable f6 : string; mutable f7 : string; mutable f8 : string; mutable f9 : int;
}
type l8_1 = {
  mutable g0 : string; mutable g1 : int; mutable g2 : string option; mutable g3 : string; mutable g4 : string;
  mutable g5 : string; mutable g6 : string; mutable g7 : string; mutable g8 : string;
}
(* the same shape with the ints elsewhere: the same large class, another mask *)
type l7_3b = {
  mutable h0 : int; mutable h1 : string; mutable h2 : int; mutable h3 : int; mutable h4 : string;
  mutable h5 : string; mutable h6 : string; mutable h7 : string; mutable h8 : string; mutable h9 : string;
}
(* twelve fields, the largest typed record, and thirteen, which stays an ordinary block *)
type twelve = {
  mutable t0 : int; t1 : string; mutable t2 : int; t3 : string; t4 : int; t5 : string;
  t6 : int; t7 : string; t8 : int; t9 : string; t10 : int; mutable t11 : string;
}
type thirteen = {
  mutable u0 : int; u1 : int; u2 : int; u3 : int; u4 : int; u5 : int; u6 : int;
  u7 : int; u8 : int; u9 : int; u10 : int; u11 : int; mutable u12 : int;
}
(* arrays without their block, in a field *)
type 'a buffer = { mutable data : 'a array; mutable size : int }

module Abstract : sig
  type t
  val make : int -> t
  val bump : t -> unit
  val get : t -> int
end = struct
  type t = { mutable count : int; mutable name : string }
  let make n = { count = n; name = "abstract" }
  let bump t = t.count <- t.count + 1
  let get t = t.count
end

let show_obj x =
  let r = Obj.repr x in
  if Obj.is_int r then Printf.sprintf "int %d" (Obj.obj r)
  else
    String.concat ","
      (List.init (Obj.size r) (fun i ->
           let f = Obj.field r i in
           if Obj.is_int f then string_of_int (Obj.obj f)
           else if Obj.tag f = Obj.string_tag then Obj.obj f
           else Printf.sprintf "<block %d/%d>" (Obj.tag f) (Obj.size f)))

let roundtrip x = Marshal.from_string (Marshal.to_string x []) 0

let check name x =
  let y = roundtrip x in
  Printf.printf "%s: %s | equal %b | compare %d | hash %b | dup %b\n" name (show_obj x) (x = y) (compare x y)
    (Hashtbl.hash x = Hashtbl.hash y) (Obj.dup (Obj.repr x) = Obj.repr x)

let () =
  let r = { a = "s"; b = Sys.opaque_identity 7; c = -2; d = "d" } in
  let alias = r in
  alias.b <- alias.b + 1;
  r.c <- min_int;
  check "r4_6" r;
  Printf.printf "alias %d %d\n" r.b alias.c;
  check "r4_2" { a2 = "a"; b2 = max_int; c2 = "c"; d2 = "d" };
  check "r3_5" { x3 = 1; y3 = "mid"; z3 = 3 };
  check "r2_2" { s2 = "a"; n2 = 1 };
  let o = { o0 = "a"; opt = None; n3 = 5 } in
  check "r3_4 none" o;
  o.opt <- Some "x";
  check "r3_4 some" o;
  (match o.opt with Some s -> print_endline s | None -> ());
  let keep = o.opt in
  o.opt <- Some "y";
  Printf.printf "kept %b %b\n" (keep == o.opt) (keep = Some "x");
  let l = { f0 = "0"; f1 = 1; f2 = "2"; f3 = "3"; f4 = 4; f5 = "5"; f6 = "6"; f7 = "7"; f8 = "8"; f9 = 9 } in
  l.f9 <- -1;
  l.f8 <- "z";
  check "l7_3" l;
  let m = { h0 = 0; h1 = "1"; h2 = 2; h3 = 3; h4 = "4"; h5 = "5"; h6 = "6"; h7 = "7"; h8 = "8"; h9 = "9" } in
  m.h3 <- m.h3 * 10;
  check "l7_3b" m;
  let g = { g0 = "0"; g1 = 1; g2 = None; g3 = "3"; g4 = "4"; g5 = "5"; g6 = "6"; g7 = "7"; g8 = "8" } in
  g.g2 <- Some "x";
  check "l8_1" g;
  (match g.g2 with Some s -> print_endline s | None -> ());
  let t = { t0 = 0; t1 = "1"; t2 = 2; t3 = "3"; t4 = 4; t5 = "5"; t6 = 6; t7 = "7"; t8 = 8; t9 = "9"; t10 = 10; t11 = "11" } in
  t.t0 <- t.t0 + t.t10;
  t.t11 <- t.t11 ^ "!";
  check "twelve" t;
  let u = { u0 = 0; u1 = 1; u2 = 2; u3 = 3; u4 = 4; u5 = 5; u6 = 6; u7 = 7; u8 = 8; u9 = 9; u10 = 10; u11 = 11; u12 = 12 } in
  u.u12 <- u.u0 + u.u11;
  check "thirteen" u;
  (* records built through Obj, which are ordinary blocks, read by the typed accessors *)
  let fake : r4_6 = Obj.obj (Obj.repr ("p", 3, 4, "q")) in
  fake.c <- fake.b + fake.c;
  Printf.printf "obj %s %d %d %s\n" fake.a fake.b fake.c fake.d;
  let large : l7_3 = Obj.obj (Obj.dup (Obj.repr l)) in
  large.f4 <- 40;
  Printf.printf "large dup %d %d %s\n" l.f4 large.f4 large.f8;
  (* bare arrays *)
  let buf = { data = Array.make 4 0; size = 0 } in
  for i = 1 to 10 do
    if buf.size = Array.length buf.data then begin
      let d = Array.make (2 * buf.size) 0 in
      Array.blit buf.data 0 d 0 buf.size;
      buf.data <- d
    end;
    buf.data.(buf.size) <- i * i;
    buf.size <- buf.size + 1
  done;
  check "buffer" buf;
  Printf.printf "same array %b\n" (buf.data == buf.data);
  (* int lists *)
  let ints = List.map (fun x -> x * 3) [ 1; 2; 3 ] in
  Printf.printf "list %d %b\n" (List.fold_left ( + ) 0 ints) (roundtrip ints = ints);
  (* abstract readers *)
  let a = Abstract.make 3 in
  Abstract.bump a;
  Printf.printf "abstract %d %s\n" (Abstract.get a) (show_obj a);
  let a' : Abstract.t = roundtrip a in
  Abstract.bump a';
  Printf.printf "abstract copy %d %d\n" (Abstract.get a) (Abstract.get a')
