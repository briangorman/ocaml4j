(* Number formatting for the display. *)

(* "1.50000e+20" -> "1.5e20", "2.000" -> "2", "1e-07" -> "1e-7" *)
let tidy s =
  let mantissa, exponent =
    match String.index_opt s 'e' with
    | Some i -> String.sub s 0 i, String.sub s (i + 1) (String.length s - i - 1)
    | None -> s, ""
  in
  let mantissa =
    if String.contains mantissa '.' then begin
      let n = ref (String.length mantissa) in
      while mantissa.[!n - 1] = '0' do decr n done;
      if mantissa.[!n - 1] = '.' then decr n;
      String.sub mantissa 0 !n
    end else mantissa
  in
  if exponent = "" then mantissa
  else
    let sign, digits =
      match exponent.[0] with
      | '+' -> "", String.sub exponent 1 (String.length exponent - 1)
      | '-' -> "-", String.sub exponent 1 (String.length exponent - 1)
      | _ -> "", exponent
    in
    let k = ref 0 in
    while !k < String.length digits - 1 && digits.[!k] = '0' do incr k done;
    mantissa ^ "e" ^ sign ^ String.sub digits !k (String.length digits - !k)

(** 12 significant digits, which hides binary rounding (0.1 + 0.2 shows 0.3); integers up to
    10^15 in full, larger and tiny magnitudes in scientific notation (1.5e20, 2e-9). *)
let to_display (v : float) : string =
  if Float.is_nan v then "NaN"
  else if Float.is_integer v && Float.abs v < 1e15 then Printf.sprintf "%.0f" (if v = 0.0 then 0.0 else v)
  else if v = Float.infinity then "\u{221E}"
  else if v = Float.neg_infinity then "-\u{221E}"
  else
    let a = Float.abs v in
    if a >= 1e-6 && a < 1e15 then tidy (Printf.sprintf "%.12g" v)
    else tidy (Printf.sprintf "%.11e" v)

(** The shortest decimal form that reads back as exactly [v] (for inserting a stored value into
    an expression without losing precision); negative numbers are parenthesized. *)
let to_input (v : float) : string =
  let rec go p =
    let s = Printf.sprintf "%.*g" p v in
    if p >= 17 || float_of_string s = v then s else go (p + 1)
  in
  let s = tidy (go 1) in
  if v < 0.0 then "(" ^ s ^ ")" else s
