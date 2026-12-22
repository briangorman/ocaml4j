(* Formatting: Printf/Format to buffers, string_of_float, String.concat, Buffer. *)
let () =
  Bench.run (fun () ->
    let b = Buffer.create 65536 in
    let total = ref 0 in
    for i = 1 to 60_000 do
      Buffer.clear b;
      Printf.bprintf b "%d %s %.3f %x %S|" i (string_of_int (i * 3)) (float i /. 7.) i "q\"s";
      Buffer.add_string b (Format.asprintf "%a@ %d" Format.pp_print_string "fmt" (i land 255));
      Buffer.add_string b (String.concat "," [string_of_float (float i); Int.to_string i]);
      total := !total + Buffer.length b
    done;
    Printf.sprintf "%d %s\n" !total (Buffer.contents b))
