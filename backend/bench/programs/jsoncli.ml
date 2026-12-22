(* The peer fixture is newline-delimited JSON with a fixed three-field schema. *)
let read_lines path =
  let input = open_in path in
  Fun.protect ~finally:(fun () -> close_in input) (fun () ->
    let rec loop acc =
      match input_line input with
      | line -> loop (line :: acc)
      | exception End_of_file -> List.rev acc
    in
    loop [])

let () =
  let lines = read_lines (Sys.getenv "BENCH_JSON_INPUT") in
  Bench.run (fun () ->
    let totals = Array.make 32 0 in
    List.iter (fun line ->
      Scanf.sscanf line "{\"group\":%d,\"score\":%d,\"active\":%B}%!"
        (fun group score active ->
          if active && score >= 50 then totals.(group) <- totals.(group) + score))
      lines;
    Array.to_list totals |> List.map string_of_int |> String.concat "," |> fun s -> s ^ "\n")
