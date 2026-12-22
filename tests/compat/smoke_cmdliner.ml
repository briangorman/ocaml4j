open Cmdliner
let greet name count = for _ = 1 to count do Printf.printf "hello %s\n" name done
let name = Arg.(value & opt string "world" & info ["name"])
let count = Arg.(value & opt int 2 & info ["count"])
let cmd = Cmd.v (Cmd.info "greet") Term.(const greet $ name $ count)
let () = exit (Cmd.eval ~argv:[| "greet"; "--name"; "jvm"; "--count"; "3" |] cmd)
