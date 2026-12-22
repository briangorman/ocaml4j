(* Kafka helpers over kafka-clients (as in examples/kafka): topic creation, producer, consumer. *)
module Admin = Org.Apache.Kafka.Clients.Admin.Admin
module CreateTopicsResult = Org.Apache.Kafka.Clients.Admin.CreateTopicsResult
module NewTopic = Org.Apache.Kafka.Clients.Admin.NewTopic
module KafkaProducer = Org.Apache.Kafka.Clients.Producer.KafkaProducer
module ProducerRecord = Org.Apache.Kafka.Clients.Producer.ProducerRecord
module KafkaConsumer = Org.Apache.Kafka.Clients.Consumer.KafkaConsumer
module ConsumerRecord = Org.Apache.Kafka.Clients.Consumer.ConsumerRecord
module JString = Java.Lang.String

let bootstrap () =
  match Sys.getenv_opt "KAFKA_BOOTSTRAP" with Some b when b <> "" -> b | _ -> "localhost:9092"

let props kvs =
  let p = [%jvm Java.Util.Properties.create ()] in
  List.iter (fun (k, v) -> ignore (p#!setProperty k v)) kvs;
  p

let string_ser = "org.apache.kafka.common.serialization.StringSerializer"
let string_deser = "org.apache.kafka.common.serialization.StringDeserializer"

let using r f = Fun.protect ~finally:(fun () -> r#!Java.Lang.AutoCloseable.close ()) (fun () -> f r)

let create_topic name partitions =
  using (Admin.create_Properties (props [ "bootstrap.servers", bootstrap () ]))
    (fun (admin : Admin.t) ->
      let topic = [%jvm NewTopic.create name partitions 1] in
      let result : CreateTopicsResult.t = admin#!createTopics [%jvm Java.Util.List.of_Object topic] in
      let completion : _ Org.Apache.Kafka.Common.KafkaFuture.t = result#!all () in
      ignore (completion#!get ()))

(* Creates the topic unless it exists: Kafka reports that as a TopicExistsException, the cause
   of the ExecutionException the future's get throws. *)
let ensure_topic name partitions =
  try create_topic name partitions with
  | e ->
    match Java.Util.Concurrent.ExecutionException.of_exn e with
    | Some x when Org.Apache.Kafka.Common.Errors.TopicExistsException.is_instance (Java.Lang.Throwable.getCause x) -> ()
    | _ -> raise e

(* Sends all events; each send's completion callback is an OCaml closure run on the producer's I/O thread. *)
let produce topic events =
  let producer = [%jvm KafkaProducer.create
      (props [ "bootstrap.servers", bootstrap (); "key.serializer", string_ser;
               "value.serializer", string_ser; "acks", "all"; "linger.ms", "5" ] : Java.Util.Properties.t)] in
  let acked = Atomic.make 0 and errors = Atomic.make 0 in
  using producer (fun (producer : (_, _) KafkaProducer.t) ->
    List.iter (fun (key, value) ->
      let record = [%jvm ProducerRecord.create topic (JString.of_string key) (JString.of_string value)] in
      (* Callback.onCompletion is listed as nullable in ocamlj.toml: the error is None on success *)
      ignore (producer#!send record (fun _metadata error ->
        match error with None -> Atomic.incr acked | Some _ -> Atomic.incr errors))) events;
    producer#!flush ());
  (Atomic.get acked, Atomic.get errors)

let iter_java f (iterable : _ Java.Lang.Iterable.t) =
  let it : _ Java.Util.Iterator.t = iterable#!iterator () in
  while it#!hasNext () do f (it#!next ()) done

(* Polls until [expected] records arrived or [timeout_s] passed; returns (key, value, partition) list. *)
let consume ?(timeout_s = 30.) topic group expected =
  let consumer = [%jvm KafkaConsumer.create
      (props [ "bootstrap.servers", bootstrap (); "group.id", group; "key.deserializer", string_deser;
               "value.deserializer", string_deser; "auto.offset.reset", "earliest" ] : Java.Util.Properties.t)] in
  using consumer (fun (consumer : (_, _) KafkaConsumer.t) ->
    consumer#!subscribe_Collection [%jvm Java.Util.List.of_Object [%jvm JString.create (topic : string)]];
    let got = ref [] and n = ref 0 in
    let deadline = Unix.gettimeofday () +. timeout_s in
    let timeout = [%jvm Java.Time.Duration.ofMillis 200L] in
    while !n < expected && Unix.gettimeofday () < deadline do
      iter_java (fun (r : (JString.t, JString.t) ConsumerRecord.t) ->
        incr n;
        got := ((r#!key () : JString.t)#!toString (), (r#!value () : JString.t)#!toString (),
                r#!partition ()) :: !got)
        (consumer#!poll timeout :> _ Java.Lang.Iterable.t)
    done;
    List.rev !got)
