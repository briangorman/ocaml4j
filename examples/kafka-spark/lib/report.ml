(* The job's results, and a reference implementation over an OCaml list that the Spark results are
   checked against. Both render to the same text lines, so they can be compared with diff. *)

type t = {
  total : int;
  valid : int;
  invalid : (string * int) list;                     (* reason, count; by reason *)
  revenue_by_category : (string * int * int) list;   (* category, cents, orders; by category *)
  top_products : (string * int) list;                (* product, cents; top 5 by revenue, then name *)
  per_window : (int * string * int) list;            (* window start (ms), kind, events; sorted *)
  price_bands : (string * int) list;                 (* band, purchases; by band *)
}

let top_n = 5

(* Counts and sums per key, sorted by key. *)
let group key value xs =
  let h = Hashtbl.create 16 in
  List.iter (fun x ->
    let k = key x in
    Hashtbl.replace h k (value x + Option.value ~default:0 (Hashtbl.find_opt h k))) xs;
  List.sort compare (Hashtbl.fold (fun k v acc -> (k, v) :: acc) h [])

let rec take n = function x :: xs when n > 0 -> x :: take (n - 1) xs | _ -> []

let reference (raw : string list) : t =
  let parsed = List.map Events.parse raw in
  let events = List.filter_map Result.to_option parsed in
  let errors = List.filter_map (function Error e -> Some e | Ok _ -> None) parsed in
  let purchases = List.filter (fun (e : Events.event) -> e.kind = Purchase) events in
  let revenue = group (fun (e : Events.event) -> e.category) (fun e -> e.amount_cents) purchases in
  let orders = group (fun (e : Events.event) -> e.category) (fun _ -> 1) purchases in
  let by_product = group (fun (e : Events.event) -> e.product) (fun e -> e.amount_cents) purchases in
  { total = List.length raw;
    valid = List.length events;
    invalid = group Fun.id (fun _ -> 1) errors;
    revenue_by_category = List.map (fun (c, cents) -> (c, cents, List.assoc c orders)) revenue;
    top_products = take top_n (List.sort (fun (p1, c1) (p2, c2) -> compare (c2, p1) (c1, p2)) by_product);
    per_window = List.map (fun ((w, k), n) -> (w, k, n))
        (group (fun (e : Events.event) -> (Events.window_start e.ts, Events.string_of_kind e.kind)) (fun _ -> 1) events);
    price_bands = group (fun (e : Events.event) -> Events.price_band e.amount_cents) (fun _ -> 1) purchases }

let iso_of_ms ms =
  let t = Unix.gmtime (float_of_int (ms / 1000)) in
  Printf.sprintf "%04d-%02d-%02dT%02d:%02d:%02dZ" (t.tm_year + 1900) (t.tm_mon + 1) t.tm_mday t.tm_hour t.tm_min t.tm_sec

let money cents = Printf.sprintf "%d.%02d" (cents / 100) (cents mod 100)

let revenue_line (c, cents, orders) = Printf.sprintf "revenue %-12s %10s  orders %d" c (money cents) orders

let lines r =
  [ Printf.sprintf "events %d valid %d invalid %d" r.total r.valid (r.total - r.valid) ]
  @ List.map (fun (e, n) -> Printf.sprintf "invalid %-16s %d" e n) r.invalid
  @ List.map revenue_line r.revenue_by_category
  @ List.mapi (fun i (p, cents) -> Printf.sprintf "top %d %s %10s" (i + 1) p (money cents)) r.top_products
  @ List.map (fun (b, n) -> Printf.sprintf "band %-12s %d" b n) r.price_bands
  @ List.map (fun (w, k, n) -> Printf.sprintf "window %s %-8s %d" (iso_of_ms w) k n) r.per_window

let print r = List.iter print_endline (lines r)

(* JSON for the results topic: one message per category. *)
let revenue_json (c, cents, orders) : Yojson.Safe.t =
  `Assoc [ "category", `String c; "revenue_cents", `Int cents; "orders", `Int orders ]

let revenue_of_json (j : Yojson.Safe.t) =
  match j with
  | `Assoc f -> (
      match List.assoc_opt "category" f, List.assoc_opt "revenue_cents" f, List.assoc_opt "orders" f with
      | Some (`String c), Some (`Int cents), Some (`Int n) -> Some (c, cents, n)
      | _ -> None)
  | _ -> None
