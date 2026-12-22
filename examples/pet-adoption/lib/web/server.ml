(* Netty glue: HTTP decoding and encoding stay in Netty, every request goes to
   Petcore.Router.handle. The handler is added with its own executor group, so blocking JDBC
   calls run off Netty's I/O threads. *)
open Io.Netty

let utf8 () = Util.CharsetUtil.utf_8 ()
let jstring s = [%jvm Java.Lang.String.create (s : string)]

let respond (ctx : Io.Netty.Channel.ChannelHandlerContext.t) (req : Io.Netty.Handler.Codec.Http.FullHttpRequest.t) (r : Petcore.Router.response) =
  let content = [%jvm Io.Netty.Buffer.Unpooled.copiedBuffer_CharSequence_Charset (jstring r.body) (utf8 ())] in
  let resp =
    [%jvm Io.Netty.Handler.Codec.Http.DefaultFullHttpResponse.create (Io.Netty.Handler.Codec.Http.HttpVersion.http_1_1 ())
      [%jvm Io.Netty.Handler.Codec.Http.HttpResponseStatus.valueOf_int r.status] content] in
  let headers : Io.Netty.Handler.Codec.Http.HttpHeaders.t = resp#!headers () in
  ignore (headers#!set_String_Object "Content-Type" (jstring r.content_type));
  ignore (headers#!setInt (jstring "Content-Length") (content#!readableBytes ()));
  ignore (headers#!set_String_Object "Cache-Control" (jstring "no-store"));
  let keep_alive = [%jvm Io.Netty.Handler.Codec.Http.HttpUtil.isKeepAlive req] in
  if not keep_alive then ignore (headers#!set_String_Object "Connection" (jstring "close"));
  let future : Io.Netty.Channel.ChannelFuture.t = ctx#!writeAndFlush resp in
  if not keep_alive then
    ignore (future#!addListener (Channel.ChannelFutureListener.close ()))

(* Handlers run on several threads; one access-log line at a time (Mutex is a Java lock here). *)
let log_mutex = Mutex.create ()
let log_line meth uri status ms =
  let line = Printf.sprintf "%s %s -> %d (%.1f ms)\n" meth uri status ms in
  Mutex.protect log_mutex (fun () -> print_string line; flush stdout)

(* A subclass of SimpleChannelInboundHandler<FullHttpRequest>, written in OCaml. *)
let handler store =
  Channel.SimpleChannelInboundHandler.extend_Class
    ([%jvm Java.Lang.Class.forName "io.netty.handler.codec.http.FullHttpRequest"])
    ~channelRead0:(fun _self ctx (req : Io.Netty.Handler.Codec.Http.FullHttpRequest.t) ->
      let t0 = Unix.gettimeofday () in
      let meth = (req#!method_ () : Io.Netty.Handler.Codec.Http.HttpMethod.t)#!name () in
      let uri = req#!uri () in
      let body = (req#!content () : Io.Netty.Buffer.ByteBuf.t)#!toString_Charset (utf8 ()) in
      let r = Petcore.Router.handle store ~meth ~uri ~body in
      log_line meth uri r.status ((Unix.gettimeofday () -. t0) *. 1000.);
      respond ctx req r)
    ~exceptionCaught:(fun _self (ctx : Io.Netty.Channel.ChannelHandlerContext.t) _exn -> ignore (ctx#!close ()))

let initializer_ store blocking_group =
  Channel.ChannelInitializer.extend
    ~initChannel:(fun _self (ch : Io.Netty.Channel.Channel.t) ->
      let pipeline : Io.Netty.Channel.ChannelPipeline.t = ch#!pipeline () in
      ignore (pipeline#!addLast_ChannelHandler_array
        [ ([%jvm Io.Netty.Handler.Codec.Http.HttpServerCodec.create ()] :> Jtypes.io_netty_channel_ChannelHandler);
          ([%jvm Io.Netty.Handler.Codec.Http.HttpObjectAggregator.create (64 * 1024)] :> Jtypes.io_netty_channel_ChannelHandler) ]);
      ignore (pipeline#!addLast_EventExecutorGroup_ChannelHandler_array blocking_group
        [ (handler store :> Jtypes.io_netty_channel_ChannelHandler) ]))
    ()

type t = {
  port : int;
  channel : Io.Netty.Channel.Channel.t;
  groups : Io.Netty.Channel.Nio.NioEventLoopGroup.t list;
  blocking : Io.Netty.Util.Concurrent.DefaultEventExecutorGroup.t;
}

let start ?(port = 0) ?(handler_threads = 8) store =
  let boss = [%jvm Io.Netty.Channel.Nio.NioEventLoopGroup.create 1] in
  let workers = [%jvm Io.Netty.Channel.Nio.NioEventLoopGroup.create 2] in
  let blocking = [%jvm Io.Netty.Util.Concurrent.DefaultEventExecutorGroup.create (handler_threads : int)] in
  let b = [%jvm Io.Netty.Bootstrap.ServerBootstrap.create ()] in
  ignore (b#!group_EventLoopGroup_EventLoopGroup boss workers);
  ignore (b#!channel
    ([%jvm Java.Lang.Class.forName "io.netty.channel.socket.nio.NioServerSocketChannel"]));
  ignore (b#!childHandler (initializer_ store blocking));
  let bound : Io.Netty.Channel.ChannelFuture.t = b#!bind_int port in
  let channel = (bound#!sync ())#!channel () in
  let address : Java.Net.InetSocketAddress.t = Java.Net.InetSocketAddress.downcast (channel#!localAddress ()) in
  { port = address#!getPort (); channel; groups = [ boss; workers ]; blocking }

let wait t = ignore (((t.channel : Io.Netty.Channel.Channel.t)#!closeFuture ())#!sync ())

let stop t =
  ignore (((t.channel : Io.Netty.Channel.Channel.t)#!close ())#!sync ());
  List.iter (fun (g : Io.Netty.Channel.Nio.NioEventLoopGroup.t) -> ignore ((g#!shutdownGracefully () : _ Io.Netty.Util.Concurrent.Future.t)#!sync ())) t.groups;
  ignore (((t.blocking : Io.Netty.Util.Concurrent.DefaultEventExecutorGroup.t)#!shutdownGracefully () : _ Io.Netty.Util.Concurrent.Future.t)#!sync ())
