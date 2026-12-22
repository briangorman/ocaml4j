(* Unit tests for the event codec, validation, business rules and the reference report. *)
open Kafkaspark

let check name cond = if not cond then failwith ("test_events: " ^ name)

let ev ?(kind = Events.Purchase) ?(cents = 1999) ?(ts = Events.base_ts) ?(product = "p-01") ?(category = "books") id =
  { Events.event_id = id; user = "u-1"; product; category; kind; amount_cents = cents; ts }

let () =
  (* codec round trip, including amounts that are not exact in binary *)
  List.iter (fun cents ->
    let e = ev ~cents "e-1" in
    check (Printf.sprintf "round trip %d" cents) (Events.parse (Events.encode e) = Ok e))
    [ 0; 1; 10; 299; 1999; 7919; 24298; 9_999_999 ];
  check "kinds" (List.for_all (fun k -> Events.kind_of_string (Events.string_of_kind k) = Some k)
                   [ Events.View; Cart; Purchase ]);
  (* an integer amount is accepted *)
  check "int amount" (Result.map (fun e -> e.Events.amount_cents)
                        (Events.parse {|{"event_id":"a","user":"u","product":"p","category":"c","kind":"view","amount":3,"ts":5}|}) = Ok 300);
  (* validation errors *)
  let err s = match Events.parse s with Error e -> e | Ok _ -> "ok" in
  check "malformed" (err {|{"event_id": |} = "malformed json");
  check "not object" (err "[1]" = "not an object");
  check "unknown kind" (err {|{"event_id":"a","user":"u","product":"p","category":"c","kind":"refund","amount":1,"ts":5}|} = "unknown kind");
  check "negative" (err {|{"event_id":"a","user":"u","product":"p","category":"c","kind":"cart","amount":-1.5,"ts":5}|} = "negative amount");
  check "missing user" (err {|{"event_id":"a","product":"p","category":"c","kind":"cart","amount":1.5,"ts":5}|} = "missing user");
  check "empty product" (err {|{"event_id":"a","user":"u","product":" ","category":"c","kind":"cart","amount":1.5,"ts":5}|} = "empty product");
  check "bad ts" (err {|{"event_id":"a","user":"u","product":"p","category":"c","kind":"cart","amount":1.5,"ts":"x"}|} = "bad ts");
  check "too large" (err {|{"event_id":"a","user":"u","product":"p","category":"c","kind":"cart","amount":1e9,"ts":5}|} = "amount too large");
  (* business rules *)
  check "window" (Events.window_start (Events.base_ts + 61_234) = Events.base_ts + 60_000);
  check "bands" (List.map Events.price_band [ 0; 1999; 2000; 9999; 10000 ]
                 = [ "under 20"; "under 20"; "20 to 99"; "20 to 99"; "100 and over" ]);
  (* the generator is deterministic and mixes in invalid events *)
  let a = Events.generate ~seed:7 2000 in
  check "deterministic" (a = Events.generate ~seed:7 2000);
  check "seeded" (a <> Events.generate ~seed:8 2000);
  let invalid = List.length (List.filter (fun s -> Result.is_error (Events.parse s)) a) in
  check "some invalid" (invalid > 10 && invalid < 120);
  (* the reference report on a small hand-made input *)
  let raw = List.map Events.encode
      [ ev ~cents:1000 ~product:"p-01" "1"; ev ~cents:1000 ~product:"p-01" "2";
        ev ~cents:5000 ~product:"p-02" ~category:"toys" ~ts:(Events.base_ts + 60_000) "3";
        ev ~kind:View ~cents:5000 ~product:"p-02" ~category:"toys" "4" ] @ [ "oops" ] in
  let r = Report.reference raw in
  check "totals" (r.total = 5 && r.valid = 4 && r.invalid = [ "malformed json", 1 ]);
  check "revenue" (r.revenue_by_category = [ "books", 2000, 2; "toys", 5000, 1 ]);
  check "top" (r.top_products = [ "p-02", 5000; "p-01", 2000 ]);
  check "windows" (r.per_window = [ Events.base_ts, "purchase", 2; Events.base_ts, "view", 1;
                                    Events.base_ts + 60_000, "purchase", 1 ]);
  check "bands report" (r.price_bands = [ "20 to 99", 1; "under 20", 2 ]);
  check "lines" (List.hd (Report.lines r) = "events 5 valid 4 invalid 1"
                 && List.mem "window 2026-01-01T10:01:00Z purchase 1" (Report.lines r));
  check "revenue json" (Report.revenue_of_json (Report.revenue_json ("books", 2000, 2)) = Some ("books", 2000, 2));
  print_endline "test_events: ok"
