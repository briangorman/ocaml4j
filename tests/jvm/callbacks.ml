(* M3: Java calling OCaml — interface proxies, Java threads, exception round trips. *)
let s = Jvm.of_string and i = Jvm.of_int

let () =
  (* Runnable on a Java thread *)
  let flag = Atomic.make false in
  let t = Jvm.new_ "java.lang.Thread" [| Jvm.runnable (fun () -> Atomic.set flag true) |] in
  ignore (Jvm.call t "start" [||]);
  ignore (Jvm.call t "join" [||]);
  Printf.printf "runnable ran on a Java thread: %b\n" (Atomic.get flag);

  (* Comparator: Java's sort calls back into OCaml *)
  let list = Jvm.new_ "java.util.ArrayList" [||] in
  List.iter (fun w -> ignore (Jvm.call list "add" [| s w |])) [ "pear"; "fig"; "banana"; "kiwi" ];
  let by_length =
    Jvm.implement [ "java.util.Comparator" ] (fun name args ->
      match name with
      | "compare" ->
        let a = Jvm.to_string args.(0) and b = Jvm.to_string args.(1) in
        i (compare (String.length a, a) (String.length b, b))
      | _ -> raise Not_found)
  in
  ignore (Jvm.call list "sort" [| by_length |]);
  print_endline (String.concat " " (List.map Jvm.to_string (Jvm.to_list list)));
  (* default method (Comparator.reversed) falls back to Java because the handler raises Not_found *)
  ignore (Jvm.call list "sort" [| Jvm.call by_length "reversed" [||] |]);
  print_endline (String.concat " " (List.map Jvm.to_string (Jvm.to_list list)));

  (* streams with OCaml lambdas *)
  let stream = Jvm.call list "stream" [||] in
  let upper = Jvm.call stream "map" [| Jvm.func (fun x -> s (String.uppercase_ascii (Jvm.to_string x))) |] in
  let joined = Jvm.call upper "collect" [| Jvm.call_static "java.util.stream.Collectors" "joining" [| s "," |] |] in
  print_endline (Jvm.to_string joined);

  (* 16 Java threads calling OCaml concurrently *)
  let pool = Jvm.call_static "java.util.concurrent.Executors" "newFixedThreadPool" [| i 16 |] in
  let counter = Atomic.make 0 in
  let futures =
    List.init 1000 (fun k ->
      Jvm.call pool "submit" [| Jvm.callable (fun () ->
        Atomic.incr counter;
        (* some real OCaml work on the Java thread *)
        let l = List.init 100 (fun x -> x * k) in
        i (List.fold_left ( + ) 0 l)) |])
  in
  let total = List.fold_left (fun acc f -> acc + Jvm.to_int (Jvm.call f "get" [||])) 0 futures in
  ignore (Jvm.call pool "shutdown" [||]);
  Printf.printf "1000 tasks on 16 threads: counter=%d total=%d\n" (Atomic.get counter) total;

  (* OCaml exception raised in a callback reaches Java as OCamlException ... *)
  let failing = Jvm.callable (fun () -> failwith "raised in OCaml") in
  let ft = Jvm.new_ "java.util.concurrent.FutureTask" [| failing |] in
  ignore (Jvm.call ft "run" [||]);
  (try ignore (Jvm.call ft "get" [||])
   with Jvm.Java_exception e ->
     let cause = Jvm.call e "getCause" [||] in
     Printf.printf "Java saw %s: %s\n" (Jvm.class_name e) (Jvm.class_name cause);
     Printf.printf "message: %s\n" (Jvm.exception_message cause));

  (* ... and a Java exception passing through an OCaml callback comes back as the original object *)
  let original = Jvm.new_ "java.lang.IllegalStateException" [| s "from Java" |] in
  let rethrower = Jvm.supplier (fun () -> raise (Jvm.Java_exception original)) in
  (try ignore (Jvm.call rethrower "get" [||])
   with Jvm.Java_exception e ->
     Printf.printf "round trip preserved identity: %b (%s)\n"
       (Jvm.equals e original) (Jvm.exception_message e))
