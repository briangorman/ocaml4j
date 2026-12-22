(* Backtrace APIs in a program linked without -g: slots exist but have unknown locations. *)
external debug_info_status : unit -> int = "caml_ml_debug_info_status"
let f () = if Sys.opaque_identity true then failwith "x" else 1
let show name thunk = Printf.printf "%s: %s\n%!" name (try thunk () with Failure m -> "Failure " ^ m)
let () =
  show "status before" (fun () -> string_of_int (debug_info_status ()));
  let cs = Printexc.get_callstack 5 in
  show "callstack length" (fun () -> string_of_int (Printexc.raw_backtrace_length cs));
  show "callstack string" (fun () -> String.escaped (Printexc.raw_backtrace_to_string cs));
  show "slots" (fun () -> match Printexc.backtrace_slots cs with None -> "None" | Some a -> string_of_int (Array.length a));
  show "status after" (fun () -> string_of_int (debug_info_status ()));
  Printexc.record_backtrace true;
  (try ignore (f ()) with _ ->
     show "get_backtrace" (fun () -> String.escaped (Printexc.get_backtrace ()));
     let bt = Printexc.get_raw_backtrace () in
     show "raw length" (fun () -> string_of_int (Printexc.raw_backtrace_length bt));
     show "slot 0 location" (fun () ->
         if Printexc.raw_backtrace_length bt = 0 then "no slots" else
         match Printexc.Slot.location (Printexc.convert_raw_backtrace_slot (Printexc.get_raw_backtrace_slot bt 0)) with
         | None -> "None" | Some _ -> "Some"));
  show "status end" (fun () -> string_of_int (debug_info_status ()))
