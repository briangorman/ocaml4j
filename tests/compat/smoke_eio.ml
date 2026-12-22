(* eio (eio_main: io_uring or the POSIX backend through C stubs) built on OCaml 5 effects:
   fibers, switches, promises, streams, cancellation, files, TCP, timeouts and domains. *)
open Eio.Std

let fibers () =
  let log = ref [] in
  let note s = log := s :: !log in
  Fiber.both (fun () -> note "a1"; Fiber.yield (); note "a2") (fun () -> note "b1"; Fiber.yield (); note "b2");
  traceln "interleaving: %s" (String.concat " " (List.rev !log));
  let r = Fiber.first (fun () -> Fiber.yield (); Fiber.yield (); "slow") (fun () -> "fast") in
  traceln "first: %s" r;
  let sums = Fiber.List.map (fun n -> List.fold_left ( + ) 0 (List.init n Fun.id)) [ 10; 100; 1000 ] in
  traceln "Fiber.List.map: %s" (String.concat "," (List.map string_of_int sums))

let promises_and_streams () =
  Switch.run @@ fun sw ->
  let p, r = Promise.create () in
  let s = Eio.Stream.create 2 in
  Fiber.fork ~sw (fun () -> for i = 1 to 5 do Eio.Stream.add s i done; Eio.Stream.add s 0);
  Fiber.fork ~sw (fun () ->
      let rec loop acc = match Eio.Stream.take s with 0 -> Promise.resolve r acc | n -> loop (acc + n) in
      loop 0);
  traceln "stream sum via promise: %d" (Promise.await p);
  let m = Eio.Mutex.create () and counter = ref 0 in
  Fiber.all (List.init 10 (fun _ () -> Eio.Mutex.use_rw ~protect:false m (fun () -> let v = !counter in Fiber.yield (); counter := v + 1)));
  traceln "mutex counter: %d" !counter

let cancellation () =
  (try
     Switch.run (fun sw ->
         Fiber.fork ~sw (fun () -> Fiber.await_cancel ());
         Fiber.fork ~sw (fun () -> failwith "boom"))
   with Failure m -> traceln "switch failed with %s, sibling cancelled" m);
  match Fiber.first (fun () -> Fiber.await_cancel ()) (fun () -> 42) with
  | n -> traceln "await_cancel lost to %d" n

let files cwd =
  let dir = Eio.Path.(cwd / "ocamlj-eio-smoke") in
  Eio.Path.mkdirs ~exists_ok:true ~perm:0o755 dir;
  let f = Eio.Path.(dir / "data.txt") in
  Eio.Path.save ~create:(`Or_truncate 0o644) f "line one\nline two\n";
  Eio.Path.with_lines f (fun lines -> traceln "lines: %d" (Seq.length lines));
  traceln "size: %s" (Optint.Int63.to_string (Eio.Path.stat ~follow:true f).size);
  traceln "listing: %s" (String.concat "," (Eio.Path.read_dir dir));
  Eio.Path.unlink f;
  Eio.Path.rmdir dir

let tcp net =
  Switch.run @@ fun sw ->
  let server = Eio.Net.listen ~sw ~backlog:5 ~reuse_addr:true net (`Tcp (Eio.Net.Ipaddr.V4.loopback, 0)) in
  let addr = Eio.Net.listening_addr server in
  Fiber.both
    (fun () ->
      Eio.Net.accept_fork ~sw server ~on_error:raise (fun flow _ ->
          let line = Eio.Buf_read.(line (of_flow flow ~max_size:100)) in
          Eio.Flow.copy_string ("echo: " ^ String.uppercase_ascii line ^ "\n") flow))
    (fun () ->
      let flow = Eio.Net.connect ~sw net addr in
      Eio.Flow.copy_string "hello eio\n" flow;
      traceln "%s" (Eio.Buf_read.(line (of_flow flow ~max_size:100))))

let time clock =
  let t0 = Eio.Time.now clock in
  Eio.Time.sleep clock 0.05;
  traceln "slept at least 50ms: %b" (Eio.Time.now clock -. t0 >= 0.049);
  match Eio.Time.with_timeout clock 0.05 (fun () -> Eio.Time.sleep clock 10.; Ok "late") with
  | Ok s -> traceln "no timeout: %s" s
  | Error `Timeout -> traceln "timed out"

let domains dm =
  let results = Fiber.List.map (fun n ->
      Eio.Domain_manager.run dm (fun () -> let rec fib n = if n < 2 then n else fib (n - 1) + fib (n - 2) in fib n))
      [ 20; 22; 24 ] in
  traceln "fib in other domains: %s" (String.concat "," (List.map string_of_int results))

let () =
  Eio_main.run @@ fun env ->
  fibers ();
  promises_and_streams ();
  cancellation ();
  files (Eio.Stdenv.cwd env);
  tcp (Eio.Stdenv.net env);
  time (Eio.Stdenv.clock env);
  domains (Eio.Stdenv.domain_mgr env)
