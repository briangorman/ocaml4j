(* Port of Are We Fast Yet's Richards (benchmarks/Java/src/Richards.java and richards/),
   derived from Mario Wolczko's Smalltalk version; see ../LICENSE.

   Java's nullable packets and task control blocks are variants ([No_work], [No_task] for
   null), with inline records for the objects. A task's function is a closure over its own
   data record, where Java's passes the record to the function to cast it. *)

let idler = 0
let worker = 1
let handler_a = 2
let handler_b = 3
let device_a = 4
let device_b = 5
let num_types = 6
let device_packet_kind = 0
let work_packet_kind = 1
let data_size = 4

type packet =
  | No_work
  | Packet of { mutable link : packet; mutable identity : int; kind : int; mutable datum : int; data : int array }

type tcb =
  | No_task
  | Task of {
      link : tcb;
      identity : int;
      priority : int;
      mutable input : packet;
      mutable packet_pending : bool;
      mutable task_waiting : bool;
      mutable task_holding : bool;
      fn : packet -> tcb;
    }

let link = function Packet p -> p.link | No_work -> invalid_arg "link"
let set_link packet l = match packet with Packet p -> p.link <- l | No_work -> invalid_arg "set_link"

(* [packet] at the end of the queue [queue_head] *)
let append packet queue_head =
  set_link packet No_work;
  match queue_head with
  | No_work -> packet
  | _ ->
      let rec last mouse = match link mouse with No_work -> mouse | l -> last l in
      set_link (last queue_head) packet;
      queue_head

let priority = function Task t -> t.priority | No_task -> invalid_arg "priority"
let set_task_holding task b = match task with Task t -> t.task_holding <- b | No_task -> ()

let add_input_and_check_priority task packet old_task =
  match task with
  | No_task -> old_task
  | Task t -> (
      match t.input with
      | No_work ->
          t.input <- packet;
          t.packet_pending <- true;
          if t.priority > priority old_task then task else old_task
      | input ->
          t.input <- append packet input;
          old_task)

let run_task = function
  | No_task -> No_task
  | Task t ->
      let message =
        if t.packet_pending && t.task_waiting && not t.task_holding then begin
          let message = t.input in
          t.input <- link message;
          if t.input == No_work then begin
            t.packet_pending <- false;
            t.task_waiting <- false;
            t.task_holding <- false
          end
          else begin
            t.packet_pending <- true;
            t.task_waiting <- false;
            t.task_holding <- false
          end;
          message
        end
        else No_work
      in
      t.fn message

type scheduler = {
  mutable task_list : tcb;
  mutable current_task : tcb;
  mutable current_task_identity : int;
  task_table : tcb array;
  mutable queue_packet_count : int;
  mutable hold_count : int;
}

(* the initial states: (packet pending, waiting, holding) *)
let running = (false, false, false)
let waiting = (false, true, false)
let waiting_with_packet = (true, true, false)

let create_task s identity priority work (packet_pending, task_waiting, task_holding) fn =
  let t =
    Task { link = s.task_list; identity; priority; input = work; packet_pending; task_waiting; task_holding; fn }
  in
  s.task_list <- t;
  s.task_table.(identity) <- t

let find_task s identity =
  match s.task_table.(identity) with No_task -> failwith "findTask failed" | t -> t

let hold_self s =
  s.hold_count <- s.hold_count + 1;
  match s.current_task with
  | Task t ->
      t.task_holding <- true;
      t.link
  | No_task -> No_task

let queue_packet s packet =
  match find_task s (match packet with Packet p -> p.identity | No_work -> invalid_arg "queue_packet") with
  | No_task -> No_task
  | t -> (
      s.queue_packet_count <- s.queue_packet_count + 1;
      match packet with
      | Packet p ->
          p.link <- No_work;
          p.identity <- s.current_task_identity;
          add_input_and_check_priority t packet s.current_task
      | No_work -> No_task)

let release s identity =
  match find_task s identity with
  | No_task -> No_task
  | t ->
      set_task_holding t false;
      if priority t > priority s.current_task then t else s.current_task

let mark_waiting s =
  (match s.current_task with Task t -> t.task_waiting <- true | No_task -> ());
  s.current_task

let create_device s identity priority work state =
  let pending = ref No_work in
  create_task s identity priority work state (fun work ->
      match work with
      | No_work -> (
          match !pending with
          | No_work -> mark_waiting s
          | function_work ->
              pending := No_work;
              queue_packet s function_work)
      | _ ->
          pending := work;
          hold_self s)

let create_handler s identity priority work state =
  let work_in = ref No_work and device_in = ref No_work in
  create_task s identity priority work state (fun work ->
      (match work with
      | Packet p -> if p.kind = work_packet_kind then work_in := append work !work_in else device_in := append work !device_in
      | No_work -> ());
      match !work_in with
      | No_work -> mark_waiting s
      | Packet wp as work_packet -> (
          let count = wp.datum in
          if count >= data_size then begin
            work_in := wp.link;
            queue_packet s work_packet
          end
          else
            match !device_in with
            | No_work -> mark_waiting s
            | Packet dp as device_packet ->
                device_in := dp.link;
                dp.datum <- wp.data.(count);
                wp.datum <- count + 1;
                queue_packet s device_packet))

let create_idler s identity priority work state =
  let control = ref 1 and count = ref 10000 in
  create_task s identity priority work state (fun _ ->
      count := !count - 1;
      if 0 = !count then hold_self s
      else if 0 = !control land 1 then begin
        control := !control / 2;
        release s device_a
      end
      else begin
        control := (!control / 2) lxor 53256;
        release s device_b
      end)

let create_worker s identity priority work state =
  let destination = ref handler_a and count = ref 0 in
  create_task s identity priority work state (fun work ->
      match work with
      | No_work -> mark_waiting s
      | Packet p ->
          destination := if handler_a = !destination then handler_b else handler_a;
          p.identity <- !destination;
          p.datum <- 0;
          for i = 0 to data_size - 1 do
            incr count;
            if !count > 26 then count := 1;
            p.data.(i) <- 65 + !count - 1
          done;
          queue_packet s work)

let create_packet link identity kind = Packet { link; identity; kind; datum = 0; data = Array.make data_size 0 }

let schedule s =
  s.current_task <- s.task_list;
  let rec go () =
    match s.current_task with
    | No_task -> ()
    | Task t ->
        if t.task_holding || ((not t.packet_pending) && t.task_waiting) then s.current_task <- t.link
        else begin
          s.current_task_identity <- t.identity;
          s.current_task <- run_task s.current_task
        end;
        go ()
  in
  go ()

let start () =
  let s =
    { task_list = No_task; current_task = No_task; current_task_identity = 0;
      task_table = Array.make num_types No_task; queue_packet_count = 0; hold_count = 0 }
  in
  create_idler s idler 0 No_work running;
  let work_q = create_packet No_work worker work_packet_kind in
  let work_q = create_packet work_q worker work_packet_kind in
  create_worker s worker 1000 work_q waiting_with_packet;
  let work_q = create_packet No_work device_a device_packet_kind in
  let work_q = create_packet work_q device_a device_packet_kind in
  let work_q = create_packet work_q device_a device_packet_kind in
  create_handler s handler_a 2000 work_q waiting_with_packet;
  let work_q = create_packet No_work device_b device_packet_kind in
  let work_q = create_packet work_q device_b device_packet_kind in
  let work_q = create_packet work_q device_b device_packet_kind in
  create_handler s handler_b 3000 work_q waiting_with_packet;
  create_device s device_a 4000 No_work waiting;
  create_device s device_b 5000 No_work waiting;
  schedule s;
  s.queue_packet_count = 23246 && s.hold_count = 9297

let make () = Benchmark.make ~benchmark:start ~verify_result:(fun result -> result)
