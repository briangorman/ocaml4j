(* logs: sources, levels, tags, a Fmt-based reporter and error counting. *)
let src = Logs.Src.create "smoke.app" ~doc:"the smoke program"
module Log = (val Logs.src_log src : Logs.LOG)

let id_tag = Logs.Tag.def "id" ~doc:"request id" Format.pp_print_int

let reporter ppf =
  let report src level ~over k msgf =
    let k _ = over (); k () in
    msgf @@ fun ?header ?tags fmt ->
    let id = match tags with Some t -> Logs.Tag.find id_tag t | None -> None in
    Format.kfprintf k ppf ("[%s] %a%s %a: @[" ^^ fmt ^^ "@]@.")
      (Logs.Src.name src) Logs.pp_level level
      (match id with Some i -> Printf.sprintf " #%d" i | None -> "")
      Fmt.(option string) header
  in
  { Logs.report }

let () =
  Logs.set_reporter (reporter Format.std_formatter);
  Logs.set_level (Some Logs.Info);
  Log.info (fun m -> m "starting with %d workers" 4);
  Log.debug (fun m -> m "not shown at Info");
  Log.warn (fun m -> m ~tags:Logs.Tag.(empty |> add id_tag 7) "slow request %S" "/index");
  Log.err (fun m -> m ~header:"db" "connection lost after %.1fs" 2.5);
  Logs.Src.set_level src (Some Logs.Debug);
  Log.debug (fun m -> m "now shown: %a" Fmt.(list ~sep:comma int) [ 1; 2; 3 ]);
  let r : (int, string) result = Error "bad input" in
  ignore (Log.on_error ~use:(fun _ -> 0) r);
  Logs.app (fun m -> m "application message");
  Printf.printf "errors=%d warnings=%d sources=%b\n" (Logs.err_count ()) (Logs.warn_count ())
    (List.exists (fun s -> Logs.Src.name s = "smoke.app") (Logs.Src.list ()))
