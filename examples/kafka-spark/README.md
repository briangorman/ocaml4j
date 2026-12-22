# Kafka event processing with Apache Spark, in OCaml

An OCaml producer publishes e-commerce clickstream events to Kafka as JSON (yojson). An OCaml
program then drives Apache Spark 4.3 over the topic, in local mode (`local[*]`) by default or on
a cluster whose executors start the OCaml program themselves:

- it builds the `SparkSession` and reads the topic with Spark's Kafka source;
- an **OCaml UDF** (`Events.parse`) parses and validates every record on Spark's executor
  threads, and returns a struct row, with an error reason for invalid events;
- Spark SQL aggregates the events: revenue and orders per category, the top 5 products by
  revenue, events per 1-minute window and kind, invalid events per reason, and purchases per
  price band (grouped by a second OCaml UDF, `Events.price_band`);
- the results come back to the driver as an OCaml record (`Report.t`) printed on stdout, and Spark's
  Kafka sink writes the revenue per category to a second topic as JSON;
- `stream` runs the revenue aggregation as a **Structured Streaming** query (micro-batches,
  AvailableNow trigger), with `foreachBatch` implemented by an OCaml closure that keeps running
  totals;
- `follow` runs the same query **continuously** (a micro-batch every 2 seconds while events
  arrive) until it gets SIGTERM or Ctrl-C, and then stops the query and Spark cleanly.

The same OCaml code computes a reference report over the generated events. The tests check that
Spark's results equal it.

```
lib/events.ml      event type, JSON codec and validation, business rules, deterministic generator
lib/report.ml      the report, its reference implementation over a list, text and JSON output
lib/kafka_io.ml    kafka-clients producer/consumer/admin (as in ../kafka)
lib/spark_job.ml   SparkSession, Kafka source and sink, OCaml UDFs, aggregations, streaming
src/main.ml        produce / process / stream / follow / results / demo / check / bench
java/.../OCamlFunctions.java    serializable UDF wrapper (see below)
test/test_events.ml  unit tests: codec, validation, rules, generator, reference report
test/test_spark.ml   the Spark job on a DataFrame built from a list, without a broker
run-e2e.sh         end-to-end test with a broker in podman
run-cluster.sh     the Spark job on separate executor JVMs (local-cluster), both backends, no broker
```

## Running

```sh
source ../../env.sh
ocamlj test                     # unit tests and the Spark job without Kafka (about 15 s)
./run-e2e.sh                    # broker in podman, producer, batch and streaming jobs, follow, results topic
./run-cluster.sh                # two executor JVMs that start the OCaml program, both backends (about 4 min)
```

With your own broker (`KAFKA_BOOTSTRAP`, default `localhost:9092`; see `run-e2e.sh` or
[../kafka](../kafka/README.md) for a podman command):

```sh
ocamlj run                                  # demo: produce 4000 events, run the job, compare
ocamlj run produce clicks 5000 7            # 5000 events, seed 7; prints the expected report
ocamlj run process clicks clicks-revenue    # the Spark job; writes revenue to clicks-revenue
ocamlj run stream clicks                    # the Structured Streaming version of the revenue
ocamlj run follow clicks                    # the same, continuously, until SIGTERM or Ctrl-C
ocamlj run results clicks-revenue           # reads the revenue messages back
ocamlj run check 3000                       # the job over generated events, without Kafka
ocamlj run bench 400000 8                   # the parse UDF on local[1] and local[8]
```

**Batch, snapshot and continuous.** `process` is a batch job: it reads the offsets present when it
starts (earliest to latest) and its report covers exactly those events. `stream` processes the
same snapshot in micro-batches of at most 1000 records (Trigger.AvailableNow) and stops when it has
caught up. `follow` uses a ProcessingTime trigger and keeps running. After every micro-batch it
prints the batch and a `totals` line with the running revenue and orders per category:

```
batch ID: N purchases, CATEGORY +AMOUNT, ...
totals CATEGORY=CENTS/ORDERS CATEGORY=CENTS/ORDERS ...
```

`ocamlj run expect 5000 7 2000 8` prints the `totals` line that `follow` should reach once the
waves `produce clicks 5000 7` and `produce clicks 2000 8` are both in the topic; `run-e2e.sh`
checks this with a second wave produced while `follow` runs. Stopping works through an OCaml
signal handler: `Sys.set_signal Sys.sigterm` only sets a flag, and the main loop waits for the
query in one-second steps with `q#!awaitTermination_long 1000L`. It handles pending signals
after each wait and stops the query and session when the flag is set. The program exits with
status 0. The checkpoint is a temporary directory, so every `follow` and `stream` run starts
from the earliest offset.

Reports go to stdout and Spark's log (WARN and up) to stderr. Set `SPARK_VERBOSE=1` for Spark's
default INFO logging and `SPARK_MASTER` to use another master than `local[*]`. Run the
programs under `scripts/capped.sh` like all ocaml4j programs (`ocamlj.toml` sets a 3 GB heap
with `[run] jvm-options`; a 6 GB cap is enough). `ocamlj uberjar` builds a 300 MB standalone jar that runs with `java -jar`.

Output of `process` (5000 events, seed 7; the window lines are omitted here):

```
events 5000 valid 4865 invalid 135
invalid malformed json   28
invalid missing user     26
invalid negative amount  28
invalid not an object    21
invalid unknown kind     32
revenue books           9422.09  orders 81
revenue electronics    14149.60  orders 95
...
top 1 p-12    5365.21
...
band 100 and over 296
...
```

## How OCaml runs inside Spark

**Executors call OCaml.** In local mode the executors are threads of the driver's JVM, so the
OCaml program that built the query also runs its UDFs. ocaml4j lets Java threads call OCaml
closures (a functional interface's `of_fun`, an interface's `implement`).

**In parallel.** Spark's task threads run the OCaml UDFs at the same time. The runtime's master
lock only becomes active once the OCaml program calls `Thread.create`. Until then, Java threads
calling into OCaml are not serialised. `ocamlj run bench 400000 8` parses 400,000 events in 16
partitions with the OCaml UDF, after two warm-up runs:

```
local[1]     8.80s  (389280 valid of 400000)
local[8]     2.24s  (389280 valid of 400000)
speed-up with 8 threads: 3.9x
```

That was on a machine with 26 hardware threads. With `-Docamlj.masterLock=false` the times are the same
(8.72 s and 2.22 s), because the lock is not active either way. The speed-up stops at about 4x
because Spark's own per-row work (JSON strings in, struct rows out, then counting) is part of
each task. A program that does create OCaml threads activates the lock, and its UDFs then take
turns. Such a program can add `-Docamlj.masterLock=false` to `[run] jvm-options`, provided the
functions Spark calls share no mutable OCaml state.

**Serializable functions.** Spark serializes every function it ships in a task, even in local
mode. An OCaml closure passed as a `UDF1` (`UDF1.of_fun` or `implement`) is a Java object
that holds the closure. It cannot be serialized, and the job fails with
`SparkException: Task not serializable`. Over a small local `Dataset` this does not show,
because Spark's optimizer evaluates the UDF on the driver. Over Kafka, or after a repartition,
it does. The example uses a 50-line Java class,
[`OCamlFunctions`](java/org/ocaml4j/examples/kafkaspark/OCamlFunctions.java):
`OCamlFunctions.udf1(name)` is a serializable `UDF1` that holds only a name. On the executor it
calls the OCaml closure registered under that name. The functions are listed once, and the
module's initialisation registers them:

```ocaml
module Fns = Org.Ocaml4j.Examples.Kafkaspark.OCamlFunctions   (* java/, bound like a Maven jar *)

let functions = [
  "parse_event", parse_row;                 (* parse_row : Object.t -> Object.t (a Row) *)
  "price_band", (fun c -> str (Events.price_band (JLong.to_int (JLong.downcast c))));
]
let register_functions () =
  List.iter (fun (name, f) -> Fns.register name (Java.Util.Function.Function.of_fun f)) functions
...
let parse = udf "parse_event" event_type    (* a Spark UserDefinedFunction: Fns.udf1 *)
```

The class is in `java/`, the project's Java sources, which the project tool compiles, generates
typed bindings for, and puts on the class path of `run`, `test` and the jars. Code that runs on the driver
needs no wrapper. The streaming query passes an OCaml function to `writer#!foreachBatch_VoidFunction2`.
The method-call preprocessor adapts the function to Spark’s Java callback interface.

Trade-offs considered:

- **Driver-side processing.** Collecting the raw records and parsing them in the driver needs no
  wrapper, but Spark then only moves bytes. With the wrapper, parsing runs inside Spark's tasks
  and the aggregations run on Spark's typed columns.
- **A Java UDF per function.** Writing the UDFs in Java avoids the registry, but then the logic is
  not in OCaml.

## On a cluster

On a cluster each executor is another JVM, with no OCaml program loaded. The first time an
executor calls `OCamlFunctions` with a name its registry does not hold, it starts the OCaml program
in that JVM (`OCamlLibrary.instance`) with the argument `--spark-executor`. The program's module
initialisation registers its functions as it does on the driver. `main` sees the argument and
returns without running a command. The runtime stays loaded for the executor's lifetime, so
starting it is a one-time cost (about 0.4 s here).

Where the program comes from:

- **Compiled by ocamljc (the default backend):** the program is Java classes, which reach the
  executors with the driver's class path (`ocamlj run` and `ocamlj test`) or the application jar
  (the uberjar). `OCamlFunctions` finds ocamljc's `Main` there and starts the program with the
  compiled runtime's `Rt.library`, so nothing is shipped.
- **Interpreted (`backend = "interpreter"`), `ocamlj run` and `ocamlj test`:** the driver is a
  bytecode file, which `Spark_job.session` ships with `SparkContext.addFile` (only for a non-local
  master). Each UDF wrapper carries the file's name, and the executor finds its copy with
  `SparkFiles.get`.
- **Interpreted uberjar:** the program is the jar's resource `ocaml/program.byte`, so nothing is
  shipped.

For a non-local master, `Spark_job.session` also passes the executors the driver's class path
(`spark.executor.extraClassPath`) and the JVM options the OCaml runtime needs
(`spark.executor.extraJavaOptions`). It also turns off Spark's per-session artifact isolation,
which would hide files added with `SparkContext.addFile` from SQL tasks. Any program that runs on
executors must check for `--spark-executor` before doing its work, test programs included (see
`test/test_spark.ml`).

`run-cluster.sh` checks all of them on Spark's `local-cluster[2,1,1536]` master: a standalone
master and worker inside the driver's JVM, and two executors in separate JVMs. For each backend,
`ocamlj test` covers the driver run by ocamlj, and `java -jar ... check` covers the uberjar. Each
executor logs `ocaml-spark: started the OCaml program in executor JVM PID`, and the reports must
equal the reference. `local-cluster` needs a `SPARK_HOME` for the worker's launch command. The script uses
an empty one with `SPARK_SCALA_VERSION=2.13`. A real cluster (`spark://...`, YARN, Kubernetes)
would run the uberjar with `spark-submit` or `java -jar`, with `SPARK_MASTER` set. It has not been
tried with a real cluster here.

## Spark on Java 25

The JDK is GraalVM CE 25. Spark 4.3.0 (Scala 2.13, Hadoop 3.5) runs this job on it with the
JVM options that `ocamlj run` always passes. No `--add-opens` flags are needed. Spark's own
launcher adds a list of `--add-opens` flags, and only `SerializationDebugger` missed them here: it
logs a warning about `java.io` when a task cannot be serialized. Extra JVM options for
`ocamlj run`/`test` go in `ocamlj.toml` (`[run] jvm-options`, which sets the heap here); for the
uberjar, pass them to `java`.

Notes:

- `org.apache.spark.sql.functions` is a lower-case class; its module is `Functions`
  (`Functions.col`, `Functions.window_Column_String`), found by the binding scan like the rest.
- Spark brings kafka-clients 3.9.2; the broker image is apache/kafka 3.9.0.
- `follow` stops cleanly on SIGTERM because ocaml4j passes SIGTERM and SIGHUP to an
  installed OCaml handler instead of starting the JVM's shutdown.
- The broker in `run-e2e.sh` is the container `ocamlj-kafkaspark` on host port 59392
  (`KAFKASPARK_PORT`). It does not collide with `examples/run.sh --services`, which uses 59092.
