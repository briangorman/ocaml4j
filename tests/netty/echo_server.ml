(* M3 done-when: a Netty echo server written in OCaml against the untyped Jvm module.
   The handlers are OCaml subclasses of Netty classes, called on Netty's event-loop threads. *)
let s = Jvm.of_string and i = Jvm.of_int

let messages = Atomic.make 0

(* A per-connection handler: a subclass of ChannelInboundHandlerAdapter. *)
let echo_handler () =
  Jvm.extend "io.netty.channel.ChannelInboundHandlerAdapter" [||]
    ~overrides:[ "channelRead"; "exceptionCaught" ]
    (fun _self name args ->
      match name with
      | "channelRead" ->
        let ctx = args.(0) and msg = Jvm.to_string args.(1) in
        Atomic.incr messages;
        ignore (Jvm.call ctx "writeAndFlush" [| s ("echo: " ^ String.uppercase_ascii msg ^ "\n") |]);
        Jvm.null
      | "exceptionCaught" ->
        Printf.eprintf "server error: %s\n%!" (Jvm.exception_message args.(1));
        ignore (Jvm.call args.(0) "close" [||]);
        Jvm.null
      | _ -> raise Not_found)

(* ChannelInitializer is abstract: initChannel is implemented in OCaml. *)
let initializer_ () =
  Jvm.extend "io.netty.channel.ChannelInitializer" [||] (fun _self name args ->
    match name with
    | "initChannel" ->
      let pipeline = Jvm.call args.(0) "pipeline" [||] in
      ignore (Jvm.call pipeline "addLast" [|
        Jvm.new_ "io.netty.handler.codec.LineBasedFrameDecoder" [| i 1024 |];
        Jvm.new_ "io.netty.handler.codec.string.StringDecoder" [||];
        Jvm.new_ "io.netty.handler.codec.string.StringEncoder" [||];
        echo_handler () |]);
      Jvm.null
    | _ -> raise Not_found)

let client port lines =
  Jvm.with_resource (Jvm.new_ "java.net.Socket" [| s "127.0.0.1"; i port |]) (fun sock ->
    let out = Jvm.new_ "java.io.PrintWriter" [| Jvm.call sock "getOutputStream" [||]; Jvm.of_bool true |] in
    let inp = Jvm.new_ "java.io.BufferedReader"
        [| Jvm.new_ "java.io.InputStreamReader" [| Jvm.call sock "getInputStream" [||] |] |] in
    List.map (fun l ->
      ignore (Jvm.call out "println" [| s l |]);
      Jvm.to_string (Jvm.call inp "readLine" [||])) lines)

let () =
  let boss = Jvm.new_ "io.netty.channel.nio.NioEventLoopGroup" [| i 1 |] in
  let workers = Jvm.new_ "io.netty.channel.nio.NioEventLoopGroup" [| i 4 |] in
  let bootstrap = Jvm.new_ "io.netty.bootstrap.ServerBootstrap" [||] in
  ignore (Jvm.call bootstrap "group" [| boss; workers |]);
  ignore (Jvm.call bootstrap "channel" [| Jvm.find_class "io.netty.channel.socket.nio.NioServerSocketChannel" |]);
  ignore (Jvm.call bootstrap "childHandler" [| initializer_ () |]);
  let server = Jvm.call (Jvm.call bootstrap "bind" [| i 0 |]) "sync" [||] in
  let channel = Jvm.call server "channel" [||] in
  let port = Jvm.to_int (Jvm.call (Jvm.call channel "localAddress" [||]) "getPort" [||]) in
  print_endline "server started";

  (* one client on the main thread *)
  List.iter print_endline (client port [ "hello"; "ocaml on the jvm" ]);

  (* eight concurrent clients on Java threads *)
  let pool = Jvm.call_static "java.util.concurrent.Executors" "newFixedThreadPool" [| i 8 |] in
  let futures = List.init 8 (fun k ->
    Jvm.call pool "submit" [| Jvm.callable (fun () ->
      let replies = client port (List.init 5 (fun n -> Printf.sprintf "client %d message %d" k n)) in
      s (String.concat "|" replies)) |]) in
  let replies = List.map (fun f -> Jvm.to_string (Jvm.call f "get" [||])) futures in
  ignore (Jvm.call pool "shutdown" [||]);
  List.iter print_endline replies;
  Printf.printf "messages handled by OCaml: %d\n" (Atomic.get messages);

  ignore (Jvm.call (Jvm.call channel "close" [||]) "sync" [||]);
  ignore (Jvm.call (Jvm.call boss "shutdownGracefully" [||]) "syncUninterruptibly" [||]);
  ignore (Jvm.call (Jvm.call workers "shutdownGracefully" [||]) "syncUninterruptibly" [||]);
  print_endline "server stopped"
