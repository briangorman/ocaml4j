let iterations = 1_000_000
let step x bias = (x * 33 + bias) land 0xFFFFFF
let first x = step x 17
let second x = step x 29

let known () =
  let state = ref 1 in
  for _ = 1 to iterations do state := first !state done;
  !state

let dynamic () =
  let state = ref 1 in
  for _ = 1 to iterations do
    let call = if !state land 128 = 0 then first else second in
    state := call !state
  done;
  !state

let escaping () =
  let calls = Array.init 256 (fun i ->
    let bias = 2 * i + 17 in
    fun x -> step x bias) in
  let state = ref 1 in
  for _ = 1 to iterations do
    let call = calls.((!state lsr 8) land 255) in
    state := call !state
  done;
  !state

let () =
  let mode = Option.value (Sys.getenv_opt "BENCH_CALL_MODE") ~default:"known" in
  let work = match mode with
    | "known" -> known
    | "dynamic" -> dynamic
    | "escaping" -> escaping
    | _ -> invalid_arg "BENCH_CALL_MODE" in
  Bench.run (fun () -> Printf.sprintf "%s %d\n" mode (work ()))
