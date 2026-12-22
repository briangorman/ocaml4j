(* Kafka event processing with Spark, driven from OCaml.

     main produce TOPIC [COUNT] [SEED]   publish COUNT clickstream events (JSON) to TOPIC and
                                         print the OCaml reference report of what was sent
     main process TOPIC [OUT_TOPIC]      run the Spark job over TOPIC and print its report;
                                         write the revenue per category to OUT_TOPIC
     main stream TOPIC                   the revenue per category with Structured Streaming
                                         (micro-batches, foreachBatch in OCaml)
     main results OUT_TOPIC              read the revenue messages back from OUT_TOPIC
     main follow TOPIC                   the same, continuously: a micro-batch every 2 s as events
                                         arrive, running totals after each, until SIGTERM/Ctrl-C
     main expect COUNT SEED [COUNT SEED]  the totals line follow should reach for those waves
     main check [COUNT]                  the job over generated events, no Kafka (try SPARK_MASTER)
     main bench [COUNT] [THREADS]        time the OCaml parse UDF with local[1] and local[THREADS]
     main [demo]                         all of the above on a fresh topic, then check that
                                         Spark's report equals the reference

   KAFKA_BOOTSTRAP names the broker (default localhost:9092), SPARK_MASTER the Spark master
   (default local[*]). Reports go to stdout, Spark's logging to stderr. *)
open Kafkaspark

module SparkSession = Org.Apache.Spark.Sql.SparkSession

let produce topic count seed =
  Kafka_io.ensure_topic topic 3;  (* a later wave: it exists *)
  let events = Events.generate ~seed count in
  let acked, errors = Kafka_io.produce topic (List.mapi (fun i v -> (Printf.sprintf "k%d" (i mod 50), v)) events) in
  if errors > 0 then failwith (Printf.sprintf "%d events were not acknowledged" errors);
  Printf.eprintf "produced %d events to %s (%d acknowledged)\n%!" count topic acked;
  Report.reference events

let process topic out =
  let spark : SparkSession.t = Spark_job.session ?master:(Sys.getenv_opt "SPARK_MASTER") () in
  Fun.protect ~finally:(fun () -> spark#!stop ()) (fun () ->
    let bootstrap = Kafka_io.bootstrap () in
    let t0 = Unix.gettimeofday () in
    let report, revenue = Spark_job.analyze (Spark_job.read_kafka spark ~bootstrap ~topic) in
    Printf.eprintf "spark job over %s: %.1fs\n%!" topic (Unix.gettimeofday () -. t0);
    Option.iter (fun out ->
      Kafka_io.ensure_topic out 1;
      Spark_job.write_kafka revenue ~bootstrap ~topic:out;
      Printf.eprintf "wrote %d revenue rows to %s\n%!" (List.length report.revenue_by_category) out) out;
    report)

(* Structured Streaming: micro-batches of at most 1000 records; each batch's revenue per category
   is computed by Spark and added to running totals kept in OCaml on the driver. *)
module Q = Org.Apache.Spark.Sql.Streaming.StreamingQuery

(* One line with every category's running total, the format [expect] prints too. *)
let totals_line rows =
  "totals " ^ String.concat " " (List.map (fun (c, cents, n) -> Printf.sprintf "%s=%d/%d" c cents n) rows)

let sorted_totals totals = Hashtbl.fold (fun c (cents, n) acc -> (c, cents, n) :: acc) totals [] |> List.sort compare

(* Runs a streaming query over [topic] whose micro-batches add to running totals kept in OCaml on
   the driver; [run] waits for the query. Returns the totals. *)
let with_stream topic ~trigger ~print_totals run =
  let spark : SparkSession.t = Spark_job.session ?master:(Sys.getenv_opt "SPARK_MASTER") () in
  Fun.protect ~finally:(fun () -> spark#!stop ()) (fun () ->
    let totals = Hashtbl.create 8 in
    let on_batch id batch =
      let rows = Spark_job.revenue_rows (Spark_job.revenue_by_category (Spark_job.purchases_of batch)) in
      List.iter (fun (c, cents, n) ->
        let c0, n0 = Option.value ~default:(0, 0) (Hashtbl.find_opt totals c) in
        Hashtbl.replace totals c (c0 + cents, n0 + n)) rows;
      Printf.printf "batch %d: %d purchases, %s\n%!" id (List.fold_left (fun a (_, _, n) -> a + n) 0 rows)
        (String.concat ", " (List.map (fun (c, cents, _) -> c ^ " +" ^ Report.money cents) rows));
      if print_totals then print_endline (totals_line (sorted_totals totals)) in
    let checkpoint = Filename.temp_dir "kafka-spark-checkpoint" "" in
    Fun.protect ~finally:(fun () -> ignore (Sys.command (Filename.quote_command "rm" [ "-rf"; checkpoint ]))) (fun () ->
      run (Spark_job.stream spark ~bootstrap:(Kafka_io.bootstrap ()) ~topic ~max_per_batch:1000 ~checkpoint ~trigger on_batch));
    sorted_totals totals)

(* The offsets present now, in micro-batches, then stop (Trigger.AvailableNow). *)
let stream topic = with_stream topic ~trigger:`Available_now ~print_totals:false (fun (q : Q.t) -> q#!awaitTermination ())

(* Deliver OCaml signals after a timed wait in Java. Compiled loops check for pending
   signals only periodically, and each iteration here can take a full second. *)
external process_pending_actions : unit -> unit = "caml_process_pending_actions_with_root"

(* Continuous: a micro-batch every 2 s while events arrive, until SIGTERM or SIGINT. The OCaml
   signal handler only sets a flag; the main loop waits for the query in 1 s steps, so it sees
   the flag between Java calls and stops the query and Spark cleanly. *)
let follow topic =
  let stop = Atomic.make false in
  let on_signal = Sys.Signal_handle (fun _ -> Atomic.set stop true) in
  Sys.set_signal Sys.sigterm on_signal;
  Sys.set_signal Sys.sigint on_signal;
  with_stream topic ~trigger:(`Every 2000) ~print_totals:true (fun (q : Q.t) ->
    Printf.eprintf "following %s (a micro-batch every 2 s; stop with SIGTERM or Ctrl-C)\n%!" topic;
    while not (Atomic.get stop) && not (q#!awaitTermination_long 1000L) do
      process_pending_actions ()
    done;
    if q#!isActive () then q#!stop ();
    Printf.eprintf "stopped following %s\n%!" topic)

(* How OCaml UDFs scale over Spark's task threads: the parse UDF over COUNT generated events in
   16 partitions, with local[1] and local[THREADS] (no broker). Each master gets a warm-up run
   first, so the times compare compiled code. *)
(* The Spark job over generated events, without Kafka, against the reference: for trying a
   master (SPARK_MASTER), e.g. a cluster whose executors start this program themselves. *)
let check count =
  let raw = Events.generate ~seed:3 count in
  let spark : SparkSession.t = Spark_job.session ?master:(Sys.getenv_opt "SPARK_MASTER") () in
  Fun.protect ~finally:(fun () -> spark#!stop ()) (fun () ->
    let got, _ = Spark_job.analyze (Spark_job.of_strings ~partitions:8 spark raw) in
    let ok = got = Report.reference raw in
    Printf.printf "check %s: %d events, %d valid: %s\n%!"
      ((spark#!sparkContext () : Org.Apache.Spark.SparkContext.t)#!master ())
      got.total got.valid (if ok then "equal to the reference" else "DIFFERENT from the reference");
    if not ok then exit 1)

let bench count threads =
  let values = Events.generate ~seed:3 count in
  let run master =
    let spark = Spark_job.session ~master () in
    Fun.protect ~finally:(fun () -> Org.Apache.Spark.Sql.SparkSession.stop spark) (fun () ->
      let once () =
        let t0 = Unix.gettimeofday () in
        let parsed = Spark_job.parse_events (Spark_job.of_strings ~partitions:16 spark values) in
        let valid = Org.Apache.Spark.Sql.Dataset.count
            (Org.Apache.Spark.Sql.Dataset.filter_Column parsed (Org.Apache.Spark.Sql.Column.isNull (Spark_job.col "error"))) in
        (Unix.gettimeofday () -. t0, valid) in
      ignore (once ()); ignore (once ());
      let t, valid = once () in
      Printf.printf "%-10s %6.2fs  (%Ld valid of %d)\n%!" master t valid count;
      t) in
  let t1 = run "local[1]" in
  let tn = run (Printf.sprintf "local[%d]" threads) in
  Printf.printf "speed-up with %d threads: %.1fx\n" threads (t1 /. tn)

let results topic n =
  Kafka_io.consume ~timeout_s:20. topic ("results-" ^ topic) n
  |> List.filter_map (fun (_, v, _) -> Report.revenue_of_json (Yojson.Safe.from_string v))
  |> List.sort compare

let main () =
  Spark_job.quiet_logging ();  (* before kafka-clients logs through Spark's log4j2 *)
  let int_arg i default = if Array.length Sys.argv > i then int_of_string Sys.argv.(i) else default in
  match Array.to_list Sys.argv |> List.tl with
  | "produce" :: topic :: _ -> Report.print (produce topic (int_arg 3 4000) (int_arg 4 42))
  | [ "process"; topic ] -> Report.print (process topic None)
  | [ "process"; topic; out ] -> Report.print (process topic (Some out))
  | [ "stream"; topic ] -> List.iter (fun r -> print_endline (Report.revenue_line r)) (stream topic)
  | "bench" :: _ -> bench (int_arg 2 200_000) (int_arg 3 8)
  | "check" :: _ -> check (int_arg 2 2000)
  | [ "follow"; topic ] -> List.iter (fun r -> print_endline (Report.revenue_line r)) (follow topic)
  | "expect" :: waves ->
    (* the totals line for waves of generated events: COUNT SEED [COUNT SEED ...] *)
    let rec events = function
      | n :: seed :: rest -> Events.generate ~seed:(int_of_string seed) (int_of_string n) @ events rest
      | [] -> []
      | _ -> failwith "expect COUNT SEED [COUNT SEED ...]" in
    print_endline (totals_line (Report.reference (events waves)).revenue_by_category)
  | [ "results"; topic ] -> List.iter (fun r -> print_endline (Report.revenue_line r)) (results topic 5)
  | [] | [ "demo" ] ->
    let topic = Printf.sprintf "clicks-%d-%d" (Unix.getpid ()) (int_of_float (Unix.time ())) in
    let expected = produce topic 4000 42 in
    let got = process topic (Some (topic ^ "-revenue")) in
    Report.print got;
    let back = results (topic ^ "-revenue") (List.length got.revenue_by_category) in
    Printf.printf "spark report matches the OCaml reference: %b\n" (got = expected);
    Printf.printf "revenue topic matches: %b\n" (back = got.revenue_by_category);
    if got <> expected || back <> got.revenue_by_category then exit 1
  | _ ->
    prerr_endline "usage: main [demo | produce TOPIC [COUNT] [SEED] | process TOPIC [OUT] | stream TOPIC | follow TOPIC\n\
                   \            | results OUT | expect COUNT SEED [COUNT SEED ...] | check [COUNT] | bench [COUNT] [THREADS]]";
    exit 2

(* Started by OCamlFunctions in an executor JVM (--spark-executor): Spark_job's initialisation
   has registered the OCaml functions, so there is nothing to run; returning (not exiting) keeps
   the runtime loaded for Spark's calls. *)
let () = if not (Array.mem "--spark-executor" Sys.argv) then main ()
