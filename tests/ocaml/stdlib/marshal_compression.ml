(* Compressed Marshal (compiler-libs' Compression module): enabled by caml_zstd_initialize, when the
   runtime has zstd. The output is the same with or without it; with it, the data is compressed. *)
external zstd_initialize : unit -> bool = "caml_zstd_initialize"

let compression : Marshal.extern_flags = Obj.magic 3 (* Compression, the 4th constructor *)

type tree = Leaf | Node of tree * string * tree

let rec build n = if n = 0 then Leaf else let t = build (n - 1) in Node (t, String.make 20 (Char.chr (97 + n mod 26)), t)

let () =
  let zstd = zstd_initialize () in
  let shared = String.make 50 'x' in
  let v = (build 12, [ shared; shared; shared ], Array.init 2000 (fun i -> i mod 7), 3.25, Some (Int64.of_int 42)) in
  let plain = Marshal.to_string v [] in
  let packed = Marshal.to_string v [ compression ] in
  if zstd then begin
    assert (Char.code packed.[3] = 0xBD);
    assert (String.length packed * 10 < String.length plain)
  end;
  let ((t, l, a, f, o) as back) : tree * string list * int array * float * int64 option = Marshal.from_string packed 0 in
  Printf.printf "round trip: %b\n" (back = v);
  (match l with [ a1; a2; a3 ] -> Printf.printf "sharing kept: %b\n" (a1 == a2 && a2 == a3) | _ -> ());
  (match t with Node (l, _, r) -> Printf.printf "subtrees shared: %b\n" (l == r) | Leaf -> ());
  Printf.printf "values: %d %g %s\n" (Array.fold_left ( + ) 0 a) f (match o with Some n -> Int64.to_string n | None -> "-");
  Printf.printf "total_size = length: %b\n" (Marshal.total_size (Bytes.of_string packed) 0 = String.length packed);
  (* a caller-provided buffer is never compressed *)
  let buf = Bytes.create 100_000 in
  let n = Marshal.to_buffer buf 0 100_000 v [ compression ] in
  Printf.printf "to_buffer uncompressed: %b\n" (Bytes.get buf 3 = '\xBE' && n = String.length plain);
  (* through a channel, several values in a row *)
  let file = Filename.temp_file "ocamlj" ".marshal" in
  let oc = open_out_bin file in
  Marshal.to_channel oc v [ compression ];
  Marshal.to_channel oc "second" [ compression ];
  Marshal.to_channel oc 3 [ compression ];
  close_out oc;
  let ic = open_in_bin file in
  let v1 = Marshal.from_channel ic in
  let v2 : string = Marshal.from_channel ic in
  let v3 : int = Marshal.from_channel ic in
  close_in ic;
  Sys.remove file;
  Printf.printf "channel: %b %s %d\n" (v1 = v) v2 v3
