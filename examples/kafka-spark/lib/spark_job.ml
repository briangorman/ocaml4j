(* The Spark job: a local SparkSession driven from OCaml. Kafka records are parsed and validated by
   an OCaml UDF (Events.parse) on Spark's executor threads; the aggregations are Spark SQL, one of
   them grouped by another OCaml UDF (Events.price_band). Results come back to the driver as a
   Report.t, and the revenue per category is also written to a Kafka topic by Spark's Kafka sink.
   [stream] runs the revenue aggregation as a Structured Streaming query instead. *)
open Org.Apache.Spark.Sql
module F = Org.Apache.Spark.Sql.Functions
module DT = Org.Apache.Spark.Sql.Types.DataTypes
module SparkSession = Org.Apache.Spark.Sql.SparkSession
module Builder = Org.Apache.Spark.Sql.SparkSession.Builder
module DataFrameReader = Org.Apache.Spark.Sql.DataFrameReader
module DataFrameWriter = Org.Apache.Spark.Sql.DataFrameWriter
module DataStreamReader = Org.Apache.Spark.Sql.Streaming.DataStreamReader
module Dataset = Org.Apache.Spark.Sql.Dataset
module Row = Org.Apache.Spark.Sql.Row
module RelationalGroupedDataset = Org.Apache.Spark.Sql.RelationalGroupedDataset
module DataStreamWriter = Org.Apache.Spark.Sql.Streaming.DataStreamWriter
module S = Org.Apache.Spark.Sql.Streaming
module System = Java.Lang.System
module JObject = Java.Lang.Object
module JString = Java.Lang.String
module JLong = Java.Lang.Long
(* the project's own Java class (java/), bound like the Maven jars' *)
module Fns = Org.Ocaml4j.Examples.Kafkaspark.OCamlFunctions

(* Spark logs at INFO to stderr by default. Unless SPARK_VERBOSE is set, point log4j2 at a
   configuration with WARN (and quieter startup loggers) before anything initializes logging. *)
let log4j2_config = {|rootLogger.level = warn
rootLogger.appenderRef.stderr.ref = stderr
appender.stderr.type = Console
appender.stderr.name = stderr
appender.stderr.target = SYSTEM_ERR
appender.stderr.layout.type = PatternLayout
appender.stderr.layout.pattern = %d{HH:mm:ss} %p %c{1}: %m%n
logger.utils.name = org.apache.spark.util.Utils
logger.utils.level = error
logger.native.name = org.apache.hadoop.util.NativeCodeLoader
logger.native.level = error
logger.kafka.name = org.apache.kafka
logger.kafka.level = error
logger.aqe.name = org.apache.spark.sql.catalyst.analysis.ResolveWriteToStream
logger.aqe.level = error
|}

let quiet_logging () =
  let key = "log4j2.configurationFile" in
  if Sys.getenv_opt "SPARK_VERBOSE" = None && [%jvm System.getProperty (key : string)] = None then begin
    let file = Filename.temp_file "ocamlj-kafka-spark-log4j2" ".properties" in
    Out_channel.with_open_text file (fun oc -> output_string oc log4j2_config);
    at_exit (fun () -> try Sys.remove file with Sys_error _ -> ());
    ignore ([%jvm System.setProperty key file])
  end

(* The program file the driver shipped to executors (SparkContext.addFile), if any. *)
let shipped = ref None

(* Makes the program available to executors in other JVMs: an uberjar carries it (the executors
   have the application jar); a bytecode file run by ocamlj is shipped with addFile. Not needed
   in local mode, where the executors share the driver's registry. *)
let ship_program (spark : SparkSession.t) =
  if not (Fns.programOnClassPath ()) && !shipped = None then begin
    let exe = Sys.executable_name in
    let exe = if Filename.is_relative exe then Filename.concat (Sys.getcwd ()) exe else exe in
    (spark#!sparkContext () : Org.Apache.Spark.SparkContext.t)#!addFile (exe : string);
    shipped := Some (Filename.basename exe)
  end

(* The options this JVM was started with that an OCaml runtime needs (module exports, native
   access), for executor JVMs. *)
let runtime_jvm_options () =
  let mx : Java.Lang.Management.RuntimeMXBean.t = [%jvm Java.Lang.Management.ManagementFactory.getRuntimeMXBean ()] in
  Java.Util.List.to_list (mx#!getInputArguments ())
  |> List.map JString.to_string
  |> List.filter (fun o ->
      List.exists (fun p -> String.starts_with ~prefix:p o)
        [ "--add-exports"; "--add-opens"; "--enable-native-access"; "--sun-misc-unsafe-memory-access"; "-Docamlj." ])

let is_local master = master = "local" || String.starts_with ~prefix:"local[" master

let session ?(master = "local[*]") () =
  quiet_logging ();
  let b = [%jvm SparkSession.builder ()] in
  (* executors in other JVMs (local-cluster[...], spark://...) get this JVM's class path (the
     runtime, the Maven jars and the project's Java classes; with an uberjar, the jar) and the
     JVM options the OCaml runtime needs; they start the OCaml program themselves *)
  let cluster =
    if is_local master then []
    else
      [ "spark.executor.extraClassPath", Option.get [%jvm System.getProperty "java.class.path"];
        "spark.executor.extraJavaOptions", String.concat " " (runtime_jvm_options ());
        (* SparkContext.addFile adds to the application's files; with session isolation (the
           default) SQL tasks would only see files added to the session *)
        "spark.sql.artifact.isolation.enabled", "false" ] in
  let b : Builder.t =
    List.fold_left (fun (b : Builder.t) (k, v) -> b#!config k (v : string)) b
      ([ "spark.ui.enabled", "false";              (* no web UI on port 4040 *)
         "spark.driver.host", "127.0.0.1"; "spark.driver.bindAddress", "127.0.0.1";
         "spark.sql.shuffle.partitions", "4";      (* small data: 200 shuffle partitions is overhead *)
         "spark.sql.session.timeZone", "UTC" ] @ cluster) in
  let spark = ((b#!master master)#!appName "ocaml-kafka-spark")#!getOrCreate () in
  (spark#!sparkContext ())#!setLogLevel "WARN";
  if not (is_local master) then ship_program spark;
  spark

(* A Spark UDF calling the OCaml function registered as [name]: a serializable wrapper
   (java/.../OCamlFunctions.java) around OCaml closures, see README.md. *)
let udf name data_type =
  let fn = match !shipped with
    | Some file -> [%jvm Fns.udf1 (name : string) (file : string)]
    | None -> [%jvm Fns.udf1 (name : string)] in
  F.udf_UDF1_DataType fn data_type

let field name t = DT.createStructField_String_DataType_boolean name t true

let event_type =
  DT.createStructType_StructField_array @@ Types.StructField.array_of_list
    [ field "error" (DT.stringType ()); field "event_id" (DT.stringType ()); field "user" (DT.stringType ());
      field "product" (DT.stringType ()); field "category" (DT.stringType ()); field "kind" (DT.stringType ());
      field "amount_cents" (DT.longType ()); field "ts" (DT.longType ()) ]

(* Values of the UDFs' Object-typed arguments and results. *)
let str s = JObject.upcast (JString.of_string s)
let long n = JObject.upcast (JLong.of_int n)

(* OCaml side of the parse UDF: a JSON string (or null) in, a Row of event_type out. *)
let parse_row (json : JObject.t) : JObject.t =
  let s = if Jvm.is_null_typed json then "" else JString.to_string (JString.downcast json) in
  let cells =
    match Events.parse s with
    | Error reason -> str reason :: List.init 7 (fun _ -> Jvm.null_typed)
    | Ok e ->
      [ Jvm.null_typed; str e.event_id; str e.user; str e.product; str e.category;
        str (Events.string_of_kind e.kind); long e.amount_cents; long e.ts ] in
  JObject.upcast (RowFactory.create cells)

(* The OCaml functions Spark calls on executors, by name. *)
let functions = [
  "parse_event", parse_row;
  "price_band", (fun c -> str (Events.price_band (JLong.to_int (JLong.downcast c))));
]

(* Fills OCamlFunctions' registry: on the driver before the job, and in an executor JVM where
   the program was started with --spark-executor. *)
let register_functions () =
  List.iter (fun (name, f) -> Fns.register name (Java.Util.Function.Function.of_fun f)) functions

let () = register_functions ()

let col = F.col
let cols l = List.map (fun c -> (c :> Jtypes.org_apache_spark_sql_Column)) l

(* Kafka records of a topic as a DataFrame with one string column, "value" (batch: the offsets
   present now). *)
let read_kafka (spark : SparkSession.t) ~bootstrap ~topic =
  let r = (spark#!read () : DataFrameReader.t)#!format "kafka" in
  let r : DataFrameReader.t =
    List.fold_left (fun (r : DataFrameReader.t) (k, v) -> r#!option k (v : string)) r
      [ "kafka.bootstrap.servers", bootstrap; "subscribe", topic;
        "startingOffsets", "earliest"; "endingOffsets", "latest" ] in
  (r#!load ())#!selectExpr_String_array [ "CAST(value AS STRING) AS value" ]

(* The same, from strings (the unit test runs the job without a broker). Repartitioned so that
   the UDFs run in tasks on executor threads, as with Kafka: over a local relation as such, the
   optimizer would evaluate them on the driver. *)
let of_strings ?(partitions = 4) (spark : SparkSession.t) (values : string list) =
  let list = Java.Util.List.of_Object_array (List.map JString.of_string values) in
  let ds = spark#!createDataset list [%jvm Org.Apache.Spark.Sql.Encoders.string ()] in
  (ds#!repartition (partitions : int))#!toDF_String_array [ "value" ]

let rows (ds : Row.t Dataset.t) : Row.t list = Java.Util.List.to_list (ds#!collectAsList ())
let str (r : Row.t) i = r#!getString i
let long (r : Row.t) i = Int64.to_int (r#!getLong i)

(* The events of a DataFrame of JSON strings ("value"), parsed and validated by OCaml on the
   executors: the columns of event_type; "error" is null for valid events. *)
let parse_events (values : _ Dataset.t) =
  let parse : Expressions.UserDefinedFunction.t = udf "parse_event" (event_type :> Jtypes.org_apache_spark_sql_types_DataType) in
  let parsed = values#!select_Column_array [ (parse#!apply_Column_array [ col "value" ])#!alias "e" ] in
  parsed#!select_String_String_array "e.*" []

let purchases_of (parsed : _ Dataset.t) =
  let valid = parsed#!filter ((col "error" : Column.t)#!isNull ()) in
  valid#!filter ((col "kind" : Column.t)#!equalTo [%jvm Java.Lang.String.create "purchase"])

let revenue_by_category (purchases : _ Dataset.t) =
  let grouped : RelationalGroupedDataset.t = purchases#!groupBy_String_String_array "category" [] in
  let revenue = (F.sum_Column (col "amount_cents"))#!alias "revenue_cents" in
  let orders = (F.count_Column (F.lit (JLong.of_int 1)))#!alias "orders" in
  (grouped#!agg_Column_Column_array revenue [ orders ])#!orderBy_String_String_array "category" []

let revenue_rows d = List.map (fun r -> (str r 0, long r 1, long r 2)) (rows d)

(* Runs the analysis on a DataFrame of JSON strings ("value"). Returns the report and the
   revenue per category as a DataFrame (category, revenue_cents, orders). *)
let analyze (values : _ Dataset.t) : Report.t * _ Dataset.t =
  let band : Expressions.UserDefinedFunction.t = udf "price_band" (DT.stringType ()) in
  let parsed = (parse_events values : _ Dataset.t)#!cache () in
  let valid = parsed#!filter ((col "error" : Column.t)#!isNull ()) in
  let purchases : _ Dataset.t = purchases_of parsed in
  let total = Int64.to_int (parsed#!count ()) and n_valid = Int64.to_int (valid#!count ()) in
  let invalid =
    let invalid = parsed#!filter ((col "error" : Column.t)#!isNotNull ()) in
    ((invalid#!groupBy_String_String_array "error" [])#!count ())#!orderBy_String_String_array "error" [] in
  let revenue = revenue_by_category purchases in
  let top =
    let grouped : RelationalGroupedDataset.t = purchases#!groupBy_String_String_array "product" [] in
    let revenue = grouped#!agg_Column_Column_array ((F.sum_Column (col "amount_cents"))#!alias "revenue_cents") [] in
    (revenue#!orderBy_Column_array (cols [ F.desc "revenue_cents"; F.asc "product" ]))#!limit Report.top_n in
  let windows =
    let grouped : RelationalGroupedDataset.t = valid#!groupBy_Column_array
        (cols [ F.window_Column_String (F.timestamp_millis (col "ts")) "1 minute"; col "kind" ]) in
    let selected = (grouped#!count ())#!select_Column_array
        (cols [ F.unix_millis (col "window.start"); col "kind"; col "count" ]) in
    selected#!orderBy_Column_array (cols [ F.unix_millis (col "window.start"); col "kind" ]) in
  let bands =
    let grouped : RelationalGroupedDataset.t = purchases#!groupBy_Column_array
        (cols [ (band#!apply_Column_array [ col "amount_cents" ])#!alias "band" ]) in
    (grouped#!count ())#!orderBy_String_String_array "band" [] in
  let report : Report.t =
    { total; valid = n_valid;
      invalid = List.map (fun r -> (str r 0, long r 1)) (rows invalid);
      revenue_by_category = revenue_rows revenue;
      top_products = List.map (fun r -> (str r 0, long r 1)) (rows top);
      per_window = List.map (fun r -> (long r 0, str r 1, long r 2)) (rows windows);
      price_bands = List.map (fun r -> (str r 0, long r 1)) (rows bands) } in
  (report, revenue)

(* Writes the revenue rows to a Kafka topic as JSON values keyed by category (Spark's Kafka sink). *)
let write_kafka (df : _ Dataset.t) ~bootstrap ~topic =
  let out = df#!selectExpr_String_array [ "category AS key"; "to_json(struct(*)) AS value" ] in
  let w = (out#!write () : _ DataFrameWriter.t)#!format "kafka" in
  let w = w#!option "kafka.bootstrap.servers" (bootstrap : string) in
  let w = w#!option "topic" (topic : string) in
  w#!save ()

(* Structured Streaming over the same topic. The query parses events with the OCaml UDF, and
   foreachBatch hands each micro-batch to [on_batch] (an OCaml closure: Spark calls it on the
   driver, so it needs no serializable wrapper). Micro-batches hold at most [max_per_batch]
   records. With [`Available_now] the query processes the offsets present at start, then stops;
   with [`Every ms] it runs until stopped, starting a micro-batch every [ms] milliseconds when
   new records have arrived. Returns the running query. *)
let stream (spark : SparkSession.t) ~bootstrap ~topic ~max_per_batch ~checkpoint ~trigger
    (on_batch : int -> Row.t Dataset.t -> unit) =
  let r = (spark#!readStream () : DataStreamReader.t)#!format "kafka" in
  let r : DataStreamReader.t =
    List.fold_left (fun (r : DataStreamReader.t) (k, v) -> r#!option k (v : string)) r
      [ "kafka.bootstrap.servers", bootstrap; "subscribe", topic; "startingOffsets", "earliest";
        "maxOffsetsPerTrigger", string_of_int max_per_batch ] in
  let values = (r#!load ())#!selectExpr_String_array [ "CAST(value AS STRING) AS value" ] in
  let writer : _ DataStreamWriter.t = (parse_events values : _ Dataset.t)#!writeStream () in
  let w = writer#!foreachBatch_VoidFunction2 (fun batch (id : Java.Lang.Long.t) ->
    on_batch (JLong.to_int id) batch) in
  let w = w#!option "checkpointLocation" (checkpoint : string) in
  let t = match trigger with
    | `Available_now -> S.Trigger.availableNow ()
    | `Every ms -> S.Trigger.processingTime_long (Int64.of_int ms) in
  (w#!trigger t)#!start ()
