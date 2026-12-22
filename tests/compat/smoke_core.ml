(* Core and Core_unix: Time_ns, Date, bin_prot, Command, Bigstring, Hash_set, Unix *)
open! Core

type trade = { sym : string; qty : int; price : float; side : [ `Buy | `Sell ] }
[@@deriving sexp, bin_io, compare, fields ~getters]

let () =
  let trades = [ { sym = "ABC"; qty = 10; price = 101.5; side = `Buy }; { sym = "XYZ"; qty = 3; price = 9.75; side = `Sell } ] in
  (* bin_prot round trip *)
  let buf = Bin_prot.Utils.bin_dump [%bin_type_class: trade list].writer trades in
  let back = [%bin_read: trade list] buf ~pos_ref:(ref 0) in
  printf "bin_prot: %d bytes, round trip %b\n" (Bigstring.length buf) ([%compare.equal: trade list] trades back);
  printf "sexp: %s\n" (Sexp.to_string_mach ([%sexp_of: trade list] trades));
  printf "fields: %s\n" (String.concat ~sep:"," (List.map trades ~f:sym));
  (* dates and times, in UTC so the output does not depend on the machine *)
  let d = Date.of_string "2026-02-27" in
  printf "date: %s %s +3=%s week day %s\n" (Date.to_string d) (Month.to_string (Date.month d))
    (Date.to_string (Date.add_days d 3)) (Day_of_week.to_string (Date.day_of_week d));
  printf "business days in March: %d\n"
    (List.length (Date.weekdays_between ~min:(Date.of_string "2026-03-01") ~max:(Date.of_string "2026-03-31")));
  let t = Time_ns.of_string_with_utc_offset "2026-12-02 10:30:00.123456789Z" in
  printf "time_ns: %s +90min=%s\n" (Time_ns.to_string_utc t) (Time_ns.to_string_utc (Time_ns.add t (Time_ns.Span.of_min 90.)));
  printf "span: %s\n" (Time_ns.Span.to_string_hum (Time_ns.Span.of_sec 3725.5));
  printf "clock moves: %b\n" Time_ns.(Time_ns.now () > epoch);
  (* containers *)
  let hs = Hash_set.of_list (module String) [ "a"; "b"; "a"; "c" ] in
  printf "hash_set: %d\n" (Hash_set.length hs);
  let q = Queue.of_list [ 1; 2; 3 ] in
  Queue.enqueue q 4;
  printf "queue: %s\n" (Sexp.to_string ([%sexp_of: int Queue.t] q));
  let fq = Fqueue.of_list [ 1; 2 ] |> Fn.flip Fqueue.enqueue 3 in
  printf "fqueue: %s\n" (Sexp.to_string ([%sexp_of: int Fqueue.t] fq));
  let im = Int.Map.of_alist_multi [ 1, "x"; 2, "y"; 1, "z" ] in
  printf "multi map: %s\n" (Sexp.to_string ([%sexp_of: string list Int.Map.t] im));
  printf "percent: %s\n" (Percent.to_string (Percent.of_mult 0.125));
  (* Core_unix: files and a Command *)
  let file = Filename_unix.temp_file "ocamlj" ".txt" in
  Out_channel.write_lines file [ "line one"; "line two" ];
  printf "read back: %s\n" (String.concat ~sep:"|" (In_channel.read_lines file));
  printf "stat size: %Ld\n" (Core_unix.stat file).st_size;
  Core_unix.unlink file;
  let cmd =
    Command.basic ~summary:"greet"
      (let%map_open.Command name = flag "-name" (required string) ~doc:"NAME who" and times = anon ("N" %: int) in
       fun () -> for _ = 1 to times do printf "hello %s\n" name done)
  in
  Command_unix.run ~argv:[ "greet"; "-name"; "ocamlj"; "2" ] cmd
