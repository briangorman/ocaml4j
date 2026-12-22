(* Each domain counts one contiguous slice in a private table. Mutable counters
   let repeated words update their existing entry after one lookup. *)
let add_count counts word amount =
  match Hashtbl.find_opt counts word with
  | Some count -> count := !count + amount
  | None -> Hashtbl.add counts word (ref amount)

let count_slice corpus lo hi =
  let counts = Hashtbl.create 512 in
  for i = lo to hi - 1 do
    add_count counts corpus.(i) 1
  done;
  counts

let () =
  let workers = Sys.getenv_opt "BENCH_WORKERS" |> Option.value ~default:"1" |> int_of_string in
  if workers <> 1 && workers <> 2 && workers <> 4 then invalid_arg "BENCH_WORKERS";
  let words = Array.init 512 (fun i -> "word" ^ string_of_int i) in
  let state = ref 1 in
  let corpus = Array.init 524_288 (fun _ ->
    state := (!state * 1_664_525 + 1_013_904_223) land 0xFFFFFF;
    let index = !state lsr 15 in
    words.(if index < 256 then index land 15 else index - 256 + 16)) in
  let slice = Array.length corpus / workers in
  Bench.run (fun () ->
    let domains = Array.init workers (fun i ->
      Domain.spawn (fun () -> count_slice corpus (i * slice) ((i + 1) * slice))) in
    let totals = Hashtbl.create 512 in
    Array.iter (fun domain ->
      let counts = Domain.join domain in
      Hashtbl.iter (fun word count -> add_count totals word !count) counts) domains;
    let count = ref 0 and checksum = ref 0 in
    Array.iteri (fun i word ->
      match Hashtbl.find_opt totals word with
      | None -> ()
      | Some n -> count := !count + !n; checksum := !checksum + (i + 1) * !n) words;
    Printf.sprintf "%d %d %d\n" (Hashtbl.length totals) !count !checksum)
