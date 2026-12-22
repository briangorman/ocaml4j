(* E-commerce clickstream events: JSON codec (yojson), validation, a deterministic generator and
   the business rules shared by the Spark job and its reference implementation. Pure OCaml: the
   same code runs in the producer, in Spark's executor threads and in the unit tests. *)

type kind = View | Cart | Purchase

type event = {
  event_id : string;
  user : string;
  product : string;
  category : string;
  kind : kind;
  amount_cents : int;  (* the product's price; revenue counts purchases only *)
  ts : int;            (* epoch milliseconds *)
}

let string_of_kind = function View -> "view" | Cart -> "cart" | Purchase -> "purchase"

let kind_of_string = function
  | "view" -> Some View | "cart" -> Some Cart | "purchase" -> Some Purchase | _ -> None

let to_json e : Yojson.Safe.t =
  `Assoc [ "event_id", `String e.event_id; "user", `String e.user; "product", `String e.product;
           "category", `String e.category; "kind", `String (string_of_kind e.kind);
           "amount", `Float (float_of_int e.amount_cents /. 100.); "ts", `Int e.ts ]

let encode e = Yojson.Safe.to_string (to_json e)

(* Parsing and validation. Errors are short, stable reasons that the job counts per reason. *)
let parse (s : string) : (event, string) result =
  match Yojson.Safe.from_string s with
  | exception Yojson.Json_error _ -> Error "malformed json"
  | `Assoc fields ->
    let ( let* ) = Result.bind in
    let str name =
      match List.assoc_opt name fields with
      | Some (`String v) when String.trim v <> "" -> Ok v
      | Some (`String _) -> Error ("empty " ^ name)
      | Some _ -> Error ("bad " ^ name)
      | None -> Error ("missing " ^ name) in
    let* event_id = str "event_id" in
    let* user = str "user" in
    let* product = str "product" in
    let* category = str "category" in
    let* kind_s = str "kind" in
    let* kind = Option.to_result ~none:"unknown kind" (kind_of_string kind_s) in
    let* amount =
      match List.assoc_opt "amount" fields with
      | Some (`Float f) -> Ok f
      | Some (`Int i) -> Ok (float_of_int i)
      | Some _ -> Error "bad amount"
      | None -> Error "missing amount" in
    let* () = if Float.is_finite amount && amount >= 0. then Ok () else Error "negative amount" in
    let* () = if amount <= 100_000. then Ok () else Error "amount too large" in
    let* ts = match List.assoc_opt "ts" fields with
      | Some (`Int t) when t > 0 -> Ok t
      | Some _ -> Error "bad ts"
      | None -> Error "missing ts" in
    Ok { event_id; user; product; category; kind; amount_cents = Float.to_int (Float.round (amount *. 100.)); ts }
  | _ -> Error "not an object"

(* Business rules used in aggregations. *)
let window_ms = 60_000
let window_start ts = ts - (ts mod window_ms)

let price_band cents =
  if cents < 2_000 then "under 20" else if cents < 10_000 then "20 to 99" else "100 and over"

(* The catalogue and the generator: deterministic for a seed, with some invalid events mixed in. *)
let categories = [| "books"; "electronics"; "garden"; "grocery"; "toys" |]
let product_count = 40
let product i = Printf.sprintf "p-%02d" i
let category_of i = categories.(i mod Array.length categories)
let price_of i = 299 + (i * 7919 mod 24_000)  (* 2.99 .. 242.98 *)
let base_ts = 1_767_261_600_000  (* 2026-01-01T10:00:00Z *)

let invalid_samples = [|
  {|{"event_id": "bad-1", "user": "u-1", |};
  {|{"event_id":"bad-2","user":"u-2","product":"p-01","category":"books","kind":"refund","amount":5.0,"ts":1767261600000}|};
  {|{"event_id":"bad-3","user":"u-3","product":"p-02","category":"electronics","kind":"purchase","amount":-12.5,"ts":1767261600000}|};
  {|{"event_id":"bad-4","product":"p-03","category":"garden","kind":"view","amount":1.0,"ts":1767261600000}|};
  {|[1, 2, 3]|};
|]

(* [generate ~seed n] is n JSON strings, about 1 in 40 of them invalid. *)
let generate ~seed n =
  let rng = Random.State.make [| seed |] in
  List.init n (fun k ->
    if Random.State.int rng 40 = 0 then invalid_samples.(Random.State.int rng (Array.length invalid_samples))
    else begin
      let p = Random.State.int rng product_count in
      let r = Random.State.int rng 100 in
      let kind = if r < 70 then View else if r < 90 then Cart else Purchase in
      encode { event_id = Printf.sprintf "e-%06d" k; user = Printf.sprintf "u-%02d" (Random.State.int rng 50);
               product = product p; category = category_of p; kind; amount_cents = price_of p;
               ts = base_ts + (k * 250) + Random.State.int rng 1000 }
    end)
