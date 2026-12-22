(* Array accesses through polymorphic code (Pgenarray: the kind is unknown where the access is
   compiled), which ocamljc inlines at each site with a fallback: arrays of ints (long[]
   storage), of pointers (Object[]), of floats (FloatBlock), empty arrays, Obj.magic arrays,
   float records and blocks read as arrays, out-of-bounds reads and writes (including indices
   outside the int range), and arrays whose storage turns from long[] into Object[] between
   accesses at the same site. *)
let try_ f = try ignore (f ()); "ok" with Invalid_argument m -> m

(* never inlined, so that each access below is compiled with an unknown kind *)
let[@inline never] get (a : 'a array) i = a.(i)
let[@inline never] set (a : 'a array) i (v : 'a) = a.(i) <- v
let[@inline never] uget (a : 'a array) i = Array.unsafe_get a i
let[@inline never] uset (a : 'a array) i (v : 'a) = Array.unsafe_set a i v
let[@inline never] len (a : 'a array) = Array.length a

let[@inline never] rev_copy (a : 'a array) =
  let n = len a in
  if n = 0 then [||]
  else begin
    let r = Array.make n (get a 0) in
    for i = 0 to n - 1 do set r (n - 1 - i) (uget a i) done;
    r
  end

let show f a = String.concat ";" (Array.to_list (Array.map f a))

type pt = { x : float; y : float }
type mixed = { name : string; mutable count : int; tag : int }

let () =
  (* ints, pointers, floats, through the same sites *)
  let ints = Array.init 5 (fun i -> i * 7) in
  let strs = [| "a"; "b"; "c" |] in
  let flts = [| 1.5; 2.5; -0.25 |] in
  print_endline (show string_of_int (rev_copy ints));
  print_endline (show Fun.id (rev_copy strs));
  print_endline (show string_of_float (rev_copy flts));
  Printf.printf "%d %s %.2f\n" (get ints 4) (get strs 1) (get flts 2);
  set ints 0 (-1);
  set strs 2 "z";
  set flts 0 9.75;
  uset ints 1 max_int;
  uset flts 1 min_float;
  Printf.printf "%d %d %s %.2f %g\n" (uget ints 0) (uget ints 1) (uget strs 2) (uget flts 0) (uget flts 1);
  Printf.printf "lengths %d %d %d %d\n" (len ints) (len strs) (len flts) (len [||]);
  (* empty arrays *)
  let e : int array = [||] in
  print_endline (try_ (fun () -> get e 0));
  print_endline (try_ (fun () -> set e 0 1));
  print_endline (show string_of_int (rev_copy e));
  (* out of bounds, safe reads and writes, each kind *)
  List.iter
    (fun i ->
      Printf.printf "%d: %s %s %s / %s %s %s\n" i
        (try_ (fun () -> get ints i)) (try_ (fun () -> get strs i)) (try_ (fun () -> get flts i))
        (try_ (fun () -> set ints i 0)) (try_ (fun () -> set strs i "")) (try_ (fun () -> set flts i 0.)))
    [ -1; 3; 5; 1 lsl 32; (1 lsl 32) + 1; min_int; max_int ];
  (* long[] storage turning into Object[] between accesses at the same sites *)
  let opts = Array.make 4 (Obj.magic 0 : int option) in
  set opts 0 None;
  Printf.printf "%b\n" (get opts 0 = None);
  set opts 1 (Some 3);
  set opts 2 (Some 4);
  print_endline (show (function None -> "-" | Some x -> string_of_int x) (rev_copy opts));
  print_endline (try_ (fun () -> set opts 4 None));
  let mixed = Array.make 3 0 in
  set (Obj.magic mixed : string array) 1 "s";
  Printf.printf "%d %s %d\n" (get mixed 0) (Obj.magic (get mixed 1) : string) (get mixed 2);
  set mixed 2 11;
  Printf.printf "%d %d\n" (get mixed 2) (len mixed);
  (* Obj.magic arrays: a float record, a record with ints, a tuple, a variant *)
  let p = { x = 1.25; y = -2.5 } in
  let pa = (Obj.magic p : float array) in
  Printf.printf "pt %.2f %.2f %d\n" (get pa 0) (get pa 1) (len pa);
  set pa 1 7.0;
  Printf.printf "pt' %.2f\n" p.y;
  print_endline (try_ (fun () -> get pa 2));
  let m = { name = "m"; count = 3; tag = 5 } in
  let ma = (Obj.magic m : Obj.t array) in
  Printf.printf "mixed %s %d %d %d\n" (Obj.obj (get ma 0) : string) (Obj.obj (get ma 1) : int) (Obj.obj (uget ma 2) : int) (len ma);
  set ma 1 (Obj.repr 42);
  uset ma 2 (Obj.repr 43);
  Printf.printf "mixed' %d %d\n" m.count m.tag;
  let t = (1, "two", 3.0) in
  let ta = (Obj.magic t : Obj.t array) in
  Printf.printf "tuple %d %s %.1f %d\n" (Obj.obj (get ta 0) : int) (Obj.obj (get ta 1) : string)
    (Obj.obj (get ta 2) : float) (len ta);
  let v = Some [ 1; 2 ] in
  Printf.printf "variant %d %d\n" (List.length (Obj.obj (get (Obj.magic v : Obj.t array) 0) : int list)) (len (Obj.magic v : Obj.t array));
  (* Obj.field / Obj.size on blocks of each shape *)
  let r = Obj.repr (ref 5) in
  Printf.printf "ref %d %d\n" (Obj.obj (Obj.field r 0) : int) (Obj.size r);
  Obj.set_field r 0 (Obj.repr 6);
  Printf.printf "ref' %d\n" (Obj.obj (Obj.field r 0) : int);
  (* polymorphic stdlib functions over each kind *)
  let a = Array.init 20 (fun i -> i) in
  let b = Array.append a (Array.make 5 100) in
  Array.blit b 0 b 3 10;
  print_endline (show string_of_int b);
  let sa = Array.map string_of_int a in
  Array.sort (fun x y -> compare y x) sa;
  print_endline (show Fun.id (Array.sub sa 0 5));
  let fa = Array.map float_of_int a in
  Printf.printf "%.1f %b\n" (Array.fold_left ( +. ) 0. fa) (Array.mem 3. fa);
  (* a growable vector over 'a array, as AWFY's Som.Vector *)
  let module V = struct
    type 'a t = { mutable s : 'a array; mutable n : int }
    let push v x =
      if Array.length v.s = 0 then v.s <- Array.make 2 x
      else if v.n >= Array.length v.s then begin
        let s = Array.make (2 * Array.length v.s) x in
        Array.blit v.s 0 s 0 v.n;
        v.s <- s
      end;
      v.s.(v.n) <- x;
      v.n <- v.n + 1
    let sum f v = let t = ref 0 in for i = 0 to v.n - 1 do t := !t + f v.s.(i) done; !t
  end in
  let vi = { V.s = [||]; n = 0 } and vs = { V.s = [||]; n = 0 } and vf = { V.s = [||]; n = 0 } in
  for i = 1 to 100 do V.push vi i; V.push vs (string_of_int i); V.push vf (float_of_int i) done;
  Printf.printf "vec %d %d %d %d\n" (V.sum Fun.id vi) (V.sum String.length vs) (V.sum int_of_float vf)
    (Array.length vi.s);
  print_endline (try_ (fun () -> vi.s.(vi.n * 10)))
