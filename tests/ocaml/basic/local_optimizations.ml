(* Exercise both the specialized paths and the cases where values escape. *)
let bump r = r := !r +. 1.
let local_float x = let r = ref x in bump r; !r
let captured x =
  let r = ref x in
  (fun () -> bump r; !r), r

let pair x =
  let p = (x + 1, x + 2) in
  fst p + snd p

let order x =
  let log = ref 0 in
  let take n = log := !log * 10 + n; x + n in
  let p = take 1, take 2 in
  fst p + snd p + fst p, !log

let escaped x =
  let p = x, x + 1 in
  Sys.opaque_identity p == p

let masked x =
  let n = x land 15 in
  let stride = if n < 16 then 3 else 77 in
  n * stride

let product x y = (x land 0x3fffffff) * (y land 0x3fffffff)
let wide x y = (x land 0x1ffffffff) * (y land 0x1ffffffff)
let short a = for i = 10 downto 0 do a.(2 * i) <- i done
let threshold a = for i = 0 to 1023 do a.(0) <- i done

let mark a n =
  for i = 2 to n do
    let k = ref (i + i) in
    while !k <= n do
      a.(!k - 1) <- true;
      k := !k + i
    done
  done

let () =
  let f, r = captured 3. in
  let a = f () in r := 20.;
  Printf.printf "%.1f %.1f %.1f %b\n" (local_float 4.) a (f ()) (escaped 4);
  let sum, log = order 10 in
  Printf.printf "%d %d %d\n" (pair max_int) sum log;
  List.iter (fun x -> Printf.printf "%d %d %d\n" (masked x) (product x x) (wide x x))
    [0; -1; 123; max_int; min_int; 1 lsl 32];
  let a = Array.make 21 0 in
  short a; threshold a;
  Printf.printf "%d %d\n" a.(0) a.(20);
  let b = Array.make 32 false in
  mark b 32; mark b (-1);
  Array.iter (fun x -> print_char (if x then 'x' else '.')) b;
  print_newline ()

let signed x =
  let n = -((x land 63) - 32) asr 2 in
  let y = n * (n - 1) in
  (n, y, n <= 8, n > -9, y >= 0, y <> 0)

let () =
  for x = -32 to 31 do
    let n, y, a, b, c, d = signed x in
    Printf.printf "%d %d %b%b%b%b\n" n y a b c d
  done;
  (* Knowing a value is zero must not drop evaluation of its initializer. *)
  let called = ref 0 in
  let n = (incr called; Sys.opaque_identity 3) land 0 in
  Printf.printf "%d %d\n" n !called;
  (* The wide fallback must enter the loop even when truncation would give 0. *)
  (try mark [||] (Sys.opaque_identity (1 lsl 32))
   with Invalid_argument _ -> print_endline "bounds")
