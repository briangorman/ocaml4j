(* Obj-level behaviour that the standard library and libraries rely on. *)
type r = { a : int; b : string }
type v = A | B of int | C of string * float
type f = { x : float; y : float }

let tag v = Obj.tag (Obj.repr v)
let size v = Obj.size (Obj.repr v)

let () =
  Printf.printf "int tag=%d\n" (tag 42);
  Printf.printf "string tag=%d (string_tag=%d)\n" (tag "s") Obj.string_tag;
  Printf.printf "float tag=%d (double_tag=%d)\n" (tag 1.5) Obj.double_tag;
  Printf.printf "float array tag=%d size=%d\n" (tag [| 1.0; 2.0 |]) (size [| 1.0; 2.0 |]);
  Printf.printf "float record tag=%d\n" (tag { x = 1.0; y = 2.0 });
  Printf.printf "record tag=%d size=%d\n" (tag { a = 1; b = "x" }) (size { a = 1; b = "x" });
  Printf.printf "variants: %d %d %d\n" (Obj.magic (Obj.repr A) : int) (tag (B 1)) (tag (C ("c", 2.)));
  Printf.printf "closure tag=%d (closure_tag=%d)\n" (tag (fun x -> x + 1)) Obj.closure_tag;
  Printf.printf "lazy tags: %d %d\n" (tag (lazy (print_string ""))) Obj.lazy_tag;
  Printf.printf "int64 tag=%d (custom_tag=%d)\n" (tag 5L) Obj.custom_tag;
  Printf.printf "is_block: %b %b %b\n" (Obj.is_block (Obj.repr 1)) (Obj.is_block (Obj.repr "x"))
    (Obj.is_block (Obj.repr [||]));
  (* Obj.field / set_field / dup / new_block *)
  let r = { a = 7; b = "seven" } in
  Printf.printf "field0=%d field1=%s\n" (Obj.obj (Obj.field (Obj.repr r) 0)) (Obj.obj (Obj.field (Obj.repr r) 1));
  let d : r = Obj.obj (Obj.dup (Obj.repr r)) in
  Obj.set_field (Obj.repr d) 0 (Obj.repr 8);
  Printf.printf "dup independent: %d %d\n" r.a d.a;
  let b = Obj.new_block 0 2 in
  Obj.set_field b 0 (Obj.repr 1);
  Obj.set_field b 1 (Obj.repr 2);
  let (p, q) : int * int = Obj.obj b in
  Printf.printf "new_block pair: %d %d\n" p q;
  (* lazy values change tag when forced *)
  let l = lazy (21 * 2) in
  Printf.printf "lazy before: tag=%d\n" (tag l);
  Printf.printf "forced: %d\n" (Lazy.force l);
  Printf.printf "lazy after: is_val=%b\n" (Lazy.is_val l);
  (* physical equality *)
  let f = 1.5 in
  Printf.printf "phys eq: %b %b %b\n" (f == f) ("a" == "a") (r == r);
  Printf.printf "with_tag: %d\n" (tag (Obj.with_tag 3 (Obj.repr (1, 2))))
