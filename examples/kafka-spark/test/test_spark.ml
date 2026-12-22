(* The Spark job without a broker: the generated events become a DataFrame directly, and the
   report computed by Spark (OCaml UDFs on executor threads, Spark SQL aggregations) must equal
   the OCaml reference computed over the same list. *)
open Kafkaspark

module SparkSession = Org.Apache.Spark.Sql.SparkSession

(* SPARK_TEST_MASTER runs it on another master, e.g. local-cluster[2,1,1536] (separate executor
   JVMs, which start this program with --spark-executor; then it only registers its functions). *)
let () =
  if not (Array.mem "--spark-executor" Sys.argv) then
  let raw = Events.generate ~seed:3 1500 in
  let master = Option.value ~default:"local[4]" (Sys.getenv_opt "SPARK_TEST_MASTER") in
  let spark : SparkSession.t = Spark_job.session ~master () in
  Fun.protect ~finally:(fun () -> spark#!stop ()) (fun () ->
    let got, _ = Spark_job.analyze (Spark_job.of_strings spark raw) in
    let expected = Report.reference raw in
    if got <> expected then begin
      prerr_endline "spark:"; List.iter prerr_endline (Report.lines got);
      prerr_endline "reference:"; List.iter prerr_endline (Report.lines expected);
      failwith "test_spark: Spark's report differs from the reference"
    end;
    Printf.printf "test_spark: ok (%d events, %d valid, %d windows)\n" got.total got.valid (List.length got.per_window))
