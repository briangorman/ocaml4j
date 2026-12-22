(* A small HTTP/1.1 server: Netty does the I/O, OCaml does the routing.
   Handlers run on Netty's event-loop threads. *)

type response = { status : int; content_type : string; body : string }

let json ?(status = 200) j = { status; content_type = "application/json"; body = Yojson.Safe.to_string j }
let text ?(status = 200) b = { status; content_type = "text/plain; charset=utf-8"; body = b }

(* Shared state, updated from several event-loop threads. *)
let hits = Atomic.make 0
let notes = Atomic.make ([] : string list)

let rec push_note n =
  let old = Atomic.get notes in
  if not (Atomic.compare_and_set notes old (n :: old)) then push_note n

let route meth path body =
  Atomic.incr hits;
  match meth, String.split_on_char '/' path with
  | "GET", [ ""; "" ] -> text "OCaml on Netty\n"
  | "GET", [ ""; "hello"; name ] -> json (`Assoc [ "greeting", `String ("hello " ^ name) ])
  | "GET", [ ""; "fib"; n ] -> (
      match int_of_string_opt n with
      | Some n when n >= 0 && n <= 40 ->
        let rec fib n = if n < 2 then n else fib (n - 1) + fib (n - 2) in
        json (`Assoc [ "n", `Int n; "fib", `Int (fib n) ])
      | _ -> json ~status:400 (`Assoc [ "error", `String "n must be an integer in 0..40" ]))
  | "POST", [ ""; "notes" ] -> (
      match Yojson.Safe.from_string body with
      | `Assoc l -> (
          match List.assoc_opt "text" l with
          | Some (`String t) -> push_note t; json ~status:201 (`Assoc [ "count", `Int (List.length (Atomic.get notes)) ])
          | _ -> json ~status:400 (`Assoc [ "error", `String "missing text" ]))
      | _ | exception Yojson.Json_error _ -> json ~status:400 (`Assoc [ "error", `String "invalid JSON" ]))
  | "GET", [ ""; "notes" ] -> json (`List (List.rev_map (fun n -> `String n) (Atomic.get notes)))
  | "GET", [ ""; "stats" ] -> json (`Assoc [ "hits", `Int (Atomic.get hits) ])
  | _ -> json ~status:404 (`Assoc [ "error", `String ("no route for " ^ meth ^ " " ^ path) ])

open Io.Netty

let utf8 () = Util.CharsetUtil.utf_8 ()
let jstring s = [%jvm Java.Lang.String.create (s : string)]

let respond (ctx : Io.Netty.Channel.ChannelHandlerContext.t) (req : Io.Netty.Handler.Codec.Http.FullHttpRequest.t) r =
  let content = [%jvm Io.Netty.Buffer.Unpooled.copiedBuffer_CharSequence_Charset (jstring r.body) (utf8 ())] in
  let resp =
    [%jvm Io.Netty.Handler.Codec.Http.DefaultFullHttpResponse.create (Io.Netty.Handler.Codec.Http.HttpVersion.http_1_1 ())
      [%jvm Io.Netty.Handler.Codec.Http.HttpResponseStatus.valueOf_int r.status] content] in
  let headers : Io.Netty.Handler.Codec.Http.HttpHeaders.t = resp#!headers () in
  ignore (headers#!set_String_Object "Content-Type" (jstring r.content_type));
  ignore (headers#!setInt (jstring "Content-Length") (String.length r.body));
  let future : Io.Netty.Channel.ChannelFuture.t = ctx#!writeAndFlush resp in
  if not ([%jvm Io.Netty.Handler.Codec.Http.HttpUtil.isKeepAlive req]) then
    ignore (future#!addListener (Channel.ChannelFutureListener.close ()))

(* A subclass of SimpleChannelInboundHandler<FullHttpRequest>; channelRead0 runs on Netty's event loops. *)
let handler () =
  Channel.SimpleChannelInboundHandler.extend_Class
    ([%jvm Java.Lang.Class.forName "io.netty.handler.codec.http.FullHttpRequest"])
    ~channelRead0:(fun _self ctx (req : Io.Netty.Handler.Codec.Http.FullHttpRequest.t) ->
      let meth = (req#!method_ () : Io.Netty.Handler.Codec.Http.HttpMethod.t)#!name () in
      let uri = req#!uri () in
      let path = match String.index_opt uri '?' with Some k -> String.sub uri 0 k | None -> uri in
      let body = (req#!content () : Io.Netty.Buffer.ByteBuf.t)#!toString_Charset (utf8 ()) in
      let r = try route meth path body with e -> text ~status:500 (Printexc.to_string e) in
      respond ctx req r)
    ~exceptionCaught:(fun _self (ctx : Io.Netty.Channel.ChannelHandlerContext.t) _exn ->
      ignore (ctx#!close ()))

let initializer_ () =
  Channel.ChannelInitializer.extend
    ~initChannel:(fun _self (ch : Io.Netty.Channel.Channel.t) ->
      let pipeline : Io.Netty.Channel.ChannelPipeline.t = ch#!pipeline () in
      ignore (pipeline#!addLast_ChannelHandler_array
        [ ([%jvm Io.Netty.Handler.Codec.Http.HttpServerCodec.create ()] :> Jtypes.io_netty_channel_ChannelHandler);
          ([%jvm Io.Netty.Handler.Codec.Http.HttpObjectAggregator.create (1 lsl 20)] :> Jtypes.io_netty_channel_ChannelHandler);
          (handler () :> Jtypes.io_netty_channel_ChannelHandler) ]))
    ()

type t = { port : int; channel : Io.Netty.Channel.Channel.t; groups : Io.Netty.Channel.Nio.NioEventLoopGroup.t list }

let start ?(port = 0) () =
  let boss = [%jvm Io.Netty.Channel.Nio.NioEventLoopGroup.create 1] in
  let workers = [%jvm Io.Netty.Channel.Nio.NioEventLoopGroup.create 4] in
  let b = [%jvm Io.Netty.Bootstrap.ServerBootstrap.create ()] in
  ignore (b#!group_EventLoopGroup_EventLoopGroup boss workers);
  ignore (b#!channel
    ([%jvm Java.Lang.Class.forName "io.netty.channel.socket.nio.NioServerSocketChannel"]));
  ignore (b#!childHandler (initializer_ ()));
  let bound : Io.Netty.Channel.ChannelFuture.t = b#!bind_int port in
  let channel = (bound#!sync ())#!channel () in
  let address : Java.Net.InetSocketAddress.t = Java.Net.InetSocketAddress.downcast (channel#!localAddress ()) in
  { port = address#!getPort (); channel; groups = [ boss; workers ] }

let wait t = ignore (((t.channel : Io.Netty.Channel.Channel.t)#!closeFuture ())#!sync ())

let stop t =
  ignore (((t.channel : Io.Netty.Channel.Channel.t)#!close ())#!sync ());
  List.iter (fun (g : Io.Netty.Channel.Nio.NioEventLoopGroup.t) -> ignore ((g#!shutdownGracefully () : _ Io.Netty.Util.Concurrent.Future.t)#!sync ())) t.groups
