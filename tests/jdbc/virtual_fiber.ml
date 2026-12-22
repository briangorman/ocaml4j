open Jdbc_util

type _ Effect.t += Checkpoint : unit Effect.t

let probe = "org.ocaml4j.tests.JdbcParkProbe"

let query () =
  let thread = Jvm.call_static "java.lang.Thread" "currentThread" [||] in
  assert (Jvm.to_bool (Jvm.call thread "isVirtual" [||]));
  Effect.perform Checkpoint;
  Jvm.with_resource (connect "jdbc:h2:mem:virtual_fiber") (fun conn ->
    exec conn ("CREATE ALIAS wait_for_release FOR '" ^ probe ^ ".waitForRelease'");
    let value = ref 0 in
    query_rows conn "CALL wait_for_release()" (fun row ->
      value := Jvm.to_int (Jvm.call row "getInt" [| Jvm.of_int 1 |]));
    Jvm.of_int !value)

let task () =
  let open Effect.Deep in
  try_with query () {
    effc = fun (type a) (eff : a Effect.t) ->
      match eff with
      | Checkpoint -> Some (fun (k : (a, Jvm.obj) continuation) -> continue k ())
      | _ -> None;
  }

let () =
  let executor =
    Jvm.call_static "java.util.concurrent.Executors" "newVirtualThreadPerTaskExecutor" [||]
  in
  Jvm.with_resource executor (fun executor ->
    let future = Jvm.call executor "submit" [| Jvm.callable task |] in
    ignore (Jvm.call_static probe "awaitEntry" [||]);
    let release = Jvm.runnable (fun () -> ignore (Jvm.call_static probe "release" [||])) in
    ignore (Jvm.call executor "submit" [| release |]);
    Printf.printf "virtual JDBC result: %d\n" (Jvm.to_int (Jvm.await future)));
  let future = Jvm.new_ "java.util.concurrent.CompletableFuture" [||] in
  let open Effect.Deep in
  let value = try_with Jvm.await future {
    effc = fun (type a) (eff : a Effect.t) ->
      match eff with
      | Jvm.Await pending -> Some (fun (k : (a, Jvm.obj) continuation) ->
          ignore (Jvm.call pending "complete" [| Jvm.of_int 7 |]);
          continue k (Jvm.call pending "get" [||]))
      | _ -> None;
  } in
  Printf.printf "handled future: %d\n" (Jvm.to_int value)

let () =
  let open Effect.Deep in
  let call_java () =
    let callback = Jvm.runnable (fun () -> Effect.perform Checkpoint) in
    match Jvm.call callback "run" [||] with
    | exception Effect.Unhandled Checkpoint -> print_endline "Java callback boundary: unhandled"
    | _ -> failwith "effect crossed Java callback boundary"
  in
  try_with call_java () {
    effc = fun (type a) (eff : a Effect.t) ->
      match eff with
      | Checkpoint -> Some (fun (_ : (a, unit) continuation) ->
          failwith "outer handler caught an effect across a Java callback")
      | _ -> None;
  }
