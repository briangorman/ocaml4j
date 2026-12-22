(* All-float records (ocamljc's FRec classes, double fields) seen through every view: typed reads
   and writes, float arrays of the same size, constant and unmarshalled records, Obj, compare,
   hash, Marshal, copies, Complex and Bigarray, the C-like Obj.double_field. *)

type v3 = { mutable x : float; mutable y : float; mutable z : float }
type p7 = { mutable a : float; mutable b : float; mutable c : float; mutable d : float;
            mutable e : float; mutable f : float; m : float }
type big = { b0 : float; b1 : float; b2 : float; b3 : float; b4 : float; b5 : float; b6 : float;
             b7 : float; mutable b8 : float; b9 : float }
type one = { mutable only : float }
type iv = { ix : float; iy : float }

let v3 x y z = { x; y; z }
let add u v = { x = u.x +. v.x; y = u.y +. v.y; z = u.z +. v.z }
let show v = Printf.printf "(%g, %g, %g)\n" v.x v.y v.z
let constant = { x = 1.; y = 2.; z = 3. }
let iconst = { ix = 1.; iy = 2. }  (* a structured constant: a FloatBlock *)
let ipair a b = { ix = a; iy = b }

let () =
  let u = v3 1.5 (-2.) 1e10 and w = v3 0.25 0.5 0.75 in
  let s = add u w in
  show s;
  s.x <- s.x *. 2.;
  s.z <- s.z -. 1.;
  show s;
  (* a float array literal of the same size stays an array *)
  let arr = [| 1.; 2.; 3. |] in
  arr.(1) <- 20.;
  Printf.printf "%g %d %g\n" (Array.fold_left ( +. ) 0. arr) (Array.length arr) arr.(1);
  (* Obj views *)
  let o = Obj.repr s in
  Printf.printf "tag %d size %d dbl %g\n" (Obj.tag o) (Obj.size o) (Obj.double_field o 1);
  Obj.set_double_field o 1 42.;
  Printf.printf "after set_double_field %g\n" s.y;
  Printf.printf "field boxed %g\n" (Obj.obj (Obj.field o 2) : float);
  let d = (Obj.obj (Obj.dup o) : v3) in
  d.x <- 0.;
  show s; show d;
  (* compare, hash: against the constant, a float array, an unmarshalled copy *)
  let c = v3 1. 2. 3. in
  Printf.printf "equal %b %b compare %d %d\n" (c = constant) (c = (Obj.magic [| 1.; 2.; 3. |] : v3))
    (compare c s) (compare s c);
  Printf.printf "hash %b %b\n" (Hashtbl.hash c = Hashtbl.hash constant)
    (Hashtbl.hash c = Hashtbl.hash [| 1.; 2.; 3. |]);
  let m = Marshal.to_string (c, [ c; c ]) [] in
  let (c2, l) : v3 * v3 list = Marshal.from_string m 0 in
  Printf.printf "marshal %b %b %d\n" (c2 = c) (List.hd l == c2) (String.length m);
  Printf.printf "same marshal %b\n" (Marshal.to_string constant [] = Marshal.to_string c []);
  (* typed accessors on the constant and the unmarshalled copy (FloatBlocks) *)
  constant.x <- constant.x +. 0.5; c2.z <- c2.z *. 3.;
  show constant; show c2;
  (* functional update, polymorphic containers *)
  let c3 = { c with y = 9. } in
  show c3;
  let h = Hashtbl.create 4 in
  Hashtbl.replace h c 1; Hashtbl.replace h constant 2;
  Printf.printf "find %d %d\n" (Hashtbl.find h (v3 1. 2. 3.)) (Hashtbl.find h { x = 1.5; y = 2.; z = 3. });
  let sorted = List.sort compare [ v3 3. 0. 0.; v3 1. 5. 0.; v3 2. 0. 0.; constant ] in
  List.iter show sorted;
  Printf.printf "%s\n" (String.concat "," (List.map (fun v -> string_of_float v.x) (Array.to_list [| s; d; c |])))

let () =
  (* seven fields, the nbody shape *)
  let p = { a = 1.; b = 2.; c = 3.; d = 4.; e = 5.; f = 6.; m = 7. } in
  for _ = 1 to 10 do
    p.a <- p.a +. p.d *. 0.1; p.b <- p.b +. p.e *. 0.1; p.c <- p.c +. p.f *. 0.1;
    p.d <- p.d -. p.m *. 0.01
  done;
  Printf.printf "%.6f %.6f %.6f %.6f %g\n" p.a p.b p.c p.d (Obj.double_field (Obj.repr p) 6);
  (* more than 8 fields: a FloatBlock *)
  let g = { b0 = 0.; b1 = 1.; b2 = 2.; b3 = 3.; b4 = 4.; b5 = 5.; b6 = 6.; b7 = 7.; b8 = 8.; b9 = 9. } in
  g.b8 <- g.b8 +. g.b9 +. g.b7;
  Printf.printf "%g %d\n" g.b8 (Obj.size (Obj.repr g));
  let o = { only = 1. } in
  o.only <- o.only /. 3.;
  Printf.printf "%.17g %b\n" o.only ({ only = 1. /. 3. } = o)

let () =
  (* Complex.t is a float record *)
  let z = Complex.mul { Complex.re = 1.; im = 2. } { Complex.re = 3.; im = -1. } in
  Printf.printf "%g %g %g\n" z.re z.im (Complex.norm z);
  let ba = Bigarray.Array1.create Bigarray.complex64 Bigarray.c_layout 2 in
  ba.{0} <- z;
  ba.{1} <- Complex.conj ba.{0};
  Printf.printf "%g %g\n" ba.{1}.re ba.{1}.im;
  (* nan and negative zero in compare/equality *)
  let n1 = v3 nan 0. (-0.) and n2 = v3 nan 0. 0. in
  Printf.printf "%b %d %b\n" (n1 = n2) (compare n1 n2) (n1.z = n2.z);
  (* immutable records: the constant (a FloatBlock) and built ones (FRec) *)
  let i2 = ipair 1. 2. in
  Printf.printf "%b %d %b %g\n" (i2 = iconst) (compare i2 iconst) (Hashtbl.hash i2 = Hashtbl.hash iconst)
    (iconst.ix +. i2.iy);
  (* a record held by a weak table, kept alive *)
  let keep = v3 4. 5. 6. in
  let wk = Weak.create 1 in
  Weak.set wk 0 (Some keep);
  (match Weak.get_copy wk 0 with Some v -> show v | None -> print_endline "collected");
  show keep
