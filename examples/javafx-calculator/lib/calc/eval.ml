(* Evaluation of parsed expressions over floats. *)

open Parser

type angle = Deg | Rad

type error_kind = Syntax | Math

type error = { kind : error_kind; message : string; pos : int option (** 0-based character *) }

exception Error of error

let math ?pos message = raise (Error { kind = Math; message; pos })

let error_to_string e =
  match e.kind, e.pos with
  | Syntax, Some p -> Printf.sprintf "Syntax error at position %d: %s" (p + 1) e.message
  | Syntax, None -> "Syntax error: " ^ e.message
  | Math, _ -> "Math error: " ^ e.message

let pi = 4.0 *. atan 1.0

(* Trigonometry in degrees is exact at multiples of 30 and 45 degrees where the result is
   0, ±1/2 or ±1 (sin 180 = 0, cos 90 = 0, tan 45 = 1), and tan is undefined at 90 + 180k. *)
let deg_trig f x =
  let d = Float.rem x 360.0 in
  let d = if d < 0.0 then d +. 360.0 else d in
  let exact_sin = function
    | 0.0 | 180.0 -> Some 0.0 | 90.0 -> Some 1.0 | 270.0 -> Some (-1.0)
    | 30.0 | 150.0 -> Some 0.5 | 210.0 | 330.0 -> Some (-0.5)
    | _ -> None
  in
  let cos_of d = Float.rem (d +. 90.0) 360.0 in   (* cos d = sin (d + 90) *)
  let r = d *. pi /. 180.0 in
  match f with
  | `Sin -> (match exact_sin d with Some v -> v | None -> sin r)
  | `Cos -> (match exact_sin (cos_of d) with Some v -> v | None -> cos r)
  | `Tan ->
    (match d with
     | 90.0 | 270.0 -> math (Printf.sprintf "tan(%s) is undefined" (Numfmt.to_display x))
     | 0.0 | 180.0 -> 0.0
     | 45.0 | 225.0 -> 1.0
     | 135.0 | 315.0 -> -1.0
     | _ -> tan r)

(* Results of sin/cos/tan in radians that are zero up to rounding (sin pi = 1.2e-16) show as 0. *)
let snap v = if Float.abs v < 1e-15 then 0.0 else v

let factorial ~pos x =
  if x < 0.0 then math ~pos "factorial of a negative number"
  else if not (Float.is_integer x) then
    math ~pos "factorial needs a whole number"
  else if x > 170.0 then math ~pos "factorial is too large (the limit is 170!)"
  else
    let r = ref 1.0 in
    for k = 2 to Float.to_int x do r := !r *. Float.of_int k done;
    !r

let apply angle name ~pos x =
  let of_rad a = match angle with Rad -> a | Deg -> a *. 180.0 /. pi in
  let inverse f =
    if x < -1.0 || x > 1.0 then
      math ~pos (Printf.sprintf "%s(%s) is undefined: the argument must be between -1 and 1" name (Numfmt.to_display x))
    else of_rad (f x)
  in
  match name with
  | "sin" -> (match angle with Deg -> deg_trig `Sin x | Rad -> snap (sin x))
  | "cos" -> (match angle with Deg -> deg_trig `Cos x | Rad -> snap (cos x))
  | "tan" -> (match angle with Deg -> deg_trig `Tan x | Rad -> snap (tan x))
  | "asin" -> inverse asin
  | "acos" -> inverse acos
  | "atan" -> of_rad (atan x)
  | "sqrt" -> if x < 0.0 then math ~pos "square root of a negative number" else sqrt x
  | "ln" -> if x <= 0.0 then math ~pos "ln is only defined for positive numbers" else log x
  | "log" -> if x <= 0.0 then math ~pos "log is only defined for positive numbers" else log10 x
  | "exp" -> exp x
  | "abs" -> Float.abs x
  | "fact" | "factorial" -> factorial ~pos x
  | _ -> math ~pos ("unknown function " ^ name)

type env = { angle : angle; ans : float }

let rec eval env = function
  | Num f -> f
  | Var ("pi", _) -> pi
  | Var ("e", _) -> exp 1.0
  | Var ("ans", _) -> env.ans
  | Var (name, pos) -> math ~pos ("unknown name " ^ name)
  | Neg e -> -.eval env e
  | Fact (e, pos) -> factorial ~pos (eval env e)
  | Call (name, pos, e) -> apply env.angle name ~pos (eval env e)
  | Binop (op, a, pos, b) -> (
      let x = eval env a and y = eval env b in
      match op with
      | Add -> x +. y
      | Sub -> x -. y
      | Mul -> x *. y
      | Div -> if y = 0.0 then math ~pos "division by zero" else x /. y
      | Mod -> if y = 0.0 then math ~pos "modulo by zero" else Float.rem x y
      | Pow ->
        if x = 0.0 && y < 0.0 then math ~pos "division by zero (0 to a negative power)"
        else
          let r = Float.pow x y in
          if Float.is_nan r then math ~pos "a negative number to a fractional power is not a real number"
          else r)

let check_finite v =
  if Float.is_nan v then math "the result is not a number"
  else if Float.is_finite v then v
  else math "the result is too large"

(** Evaluates a whole expression. Raises {!Error}. *)
let evaluate ?(angle = Rad) ?(ans = 0.0) (s : string) : float =
  if String.trim s = "" then raise (Error { kind = Syntax; message = "nothing to evaluate"; pos = None });
  let e =
    try Parser.parse s
    with Parser.Error (message, pos) -> raise (Error { kind = Syntax; message; pos = Some pos })
  in
  check_finite (eval { angle; ans } e)
