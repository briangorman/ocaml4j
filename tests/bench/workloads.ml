let rec fib n = if n < 2 then n else fib (n - 1) + fib (n - 2)

let count n =
  let sum = ref 0 in
  for i = 1 to n do
    sum := !sum + (i land 255)
  done;
  !sum

let rec even n = if n = 0 then 1 else odd (n - 1)
and odd n = if n = 0 then 0 else even (n - 1)

let list n =
  let values = List.init n Fun.id in
  List.fold_left ( + ) 0 (List.map (fun i -> (i + 7) land 255) values)

let table n =
  let table = Hashtbl.create n in
  for i = 1 to n do Hashtbl.add table (string_of_int i) i done;
  Hashtbl.fold (fun _ i sum -> i + sum) table 0

type _ Effect.t += Yield : int Effect.t

let rec yield depth =
  if depth = 0 then Effect.perform Yield else 1 + yield (depth - 1)

let effects depth repeats =
  let open Effect.Deep in
  let handler = {
    effc = fun (type a) (eff : a Effect.t) ->
      match eff with
      | Yield -> Some (fun (k : (a, int) continuation) -> continue k 1)
      | _ -> None;
  } in
  try_with (fun () ->
    let sum = ref 0 in
    for _ = 1 to repeats do sum := !sum + yield depth done;
    !sum) () handler

let setup repeats =
  let handler = Effect.Deep.{ effc = fun _ -> None } in
  let result = ref 0 in
  for _ = 1 to repeats do
    result := !result + Effect.Deep.try_with succ 0 handler
  done;
  !result

let () =
  let workload, repetitions =
    match Sys.argv.(1) with
    | "fib" -> (fun () -> fib 32), 8
    | "loop" -> (fun () -> count 2_000_000), 2
    | "mutual" -> (fun () -> even 500_000), 4
    | "list" -> (fun () -> list 50_000), 6
    | "table" -> (fun () -> table 30_000), 6
    | "setup" -> (fun () -> setup 1_000), 2
    | "effects" -> (fun () -> effects (int_of_string Sys.argv.(3)) 500), 2
    | name -> failwith name
  in
  let samples = int_of_string Sys.argv.(2) in
  for _ = 1 to samples do
    let before = Unix.gettimeofday () in
    let checksum = ref 0 in
    for _ = 1 to repetitions do checksum := !checksum + workload () done;
    Printf.printf "%d %.9f\n%!" !checksum ((Unix.gettimeofday () -. before) /. float repetitions)
  done
