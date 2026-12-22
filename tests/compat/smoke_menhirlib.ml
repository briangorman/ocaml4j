(* MenhirLib is used by generated parsers; check that it links and its runtime loads. *)
let () = print_endline (if MenhirLib.StaticVersion.require_20260209 = () then "menhirLib ok" else "?")
