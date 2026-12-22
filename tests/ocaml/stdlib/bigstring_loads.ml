(* Bigstring loads and stores (%caml_bigstring_get16 and friends), compiled to primitives. *)
open Bigarray
external get16 : (char, int8_unsigned_elt, c_layout) Array1.t -> int -> int = "%caml_bigstring_get16"
external get32 : (char, int8_unsigned_elt, c_layout) Array1.t -> int -> int32 = "%caml_bigstring_get32"
external get64 : (char, int8_unsigned_elt, c_layout) Array1.t -> int -> int64 = "%caml_bigstring_get64"
external set16 : (char, int8_unsigned_elt, c_layout) Array1.t -> int -> int -> unit = "%caml_bigstring_set16"
external set32 : (char, int8_unsigned_elt, c_layout) Array1.t -> int -> int32 -> unit = "%caml_bigstring_set32"
external set64 : (char, int8_unsigned_elt, c_layout) Array1.t -> int -> int64 -> unit = "%caml_bigstring_set64"
let () =
  let b = Array1.create char c_layout 16 in
  Array1.fill b '\000';
  set16 b 0 0xBEEF;
  set32 b 2 0x12345678l;
  set64 b 8 0x0102030405060708L;
  Printf.printf "%x %lx %Lx\n" (get16 b 0) (get32 b 2) (get64 b 8);
  Printf.printf "%d %d\n" (Char.code b.{0}) (Char.code b.{8});
  match get64 b 12 with
  | _ -> print_endline "no error"
  | exception Invalid_argument m -> print_endline m
