(* The calculator: the expression being typed, the last answer, memory, history and angle mode,
   driven by key presses. Independent of JavaFX, so the whole keypad behaviour is unit tested;
   the UI only maps buttons and keys to [press] and renders [display], [status] and [history]. *)

type key =
  | Insert of string   (** text appended to the expression: "7", "+", "sin(", "π", ... *)
  | Equals
  | Clear              (** C: clears the expression and any error *)
  | Backspace
  | Toggle_angle       (** DEG <-> RAD *)
  | Mem_plus | Mem_minus | Mem_recall | Mem_clear
  | Ans                (** inserts "ans" *)

type entry = { expr : string; result : string }

type t = {
  mutable input : string;           (** expression being edited *)
  mutable shown_result : bool;      (** the display shows the result of the last [Equals] *)
  mutable error : Eval.error option;
  mutable angle : Eval.angle;
  mutable ans : float;
  mutable memory : float;
  mutable history : entry list;     (** newest first *)
}

let max_history = 100

let create () =
  { input = ""; shown_result = false; error = None; angle = Eval.Deg; ans = 0.0; memory = 0.0; history = [] }

(* Removes the last UTF-8 character (π, ×, √ are several bytes). *)
let drop_last_char s =
  let n = String.length s in
  if n = 0 then s
  else
    let i = ref (n - 1) in
    while !i > 0 && Char.code s.[!i] land 0xC0 = 0x80 do decr i done;
    String.sub s 0 !i

let is_operator_start text =
  text <> ""
  && (match text.[0] with '+' | '*' | '/' | '^' | '%' | '!' -> true | _ -> false)
  || List.exists (fun p -> String.starts_with ~prefix:p text) [ "\u{00D7}"; "\u{00F7}" ]

(* Evaluates the expression; on success records it. Returns the result. *)
let evaluate t expr =
  match Eval.evaluate ~angle:t.angle ~ans:t.ans expr with
  | v ->
    t.ans <- v;
    t.error <- None;
    let entry = { expr; result = Numfmt.to_display v } in
    t.history <- entry :: List.filteri (fun i _ -> i < max_history - 1) t.history;
    t.input <- entry.result;
    t.shown_result <- true;
    Some v
  | exception Eval.Error e ->
    t.error <- Some e;
    None

(* The expression a memory key or Equals works on: what is typed, or the last answer. *)
let current_expr t = if String.trim t.input = "" then None else Some t.input

let press t key =
  match key with
  | Insert text ->
    (* After a result: an operator continues from it (ans + ...), anything else starts afresh. *)
    if t.shown_result then begin
      t.input <- (if is_operator_start text || text = "-" || text = "\u{2212}" then "ans" else "");
      t.shown_result <- false
    end;
    t.error <- None;
    t.input <- t.input ^ text
  | Ans ->
    if t.shown_result then (t.input <- ""; t.shown_result <- false);
    t.error <- None;
    t.input <- t.input ^ "ans"
  | Equals ->
    (match current_expr t with
     | Some e when not t.shown_result -> ignore (evaluate t e)
     | _ -> ())
  | Clear ->
    t.input <- "";
    t.shown_result <- false;
    t.error <- None
  | Backspace ->
    if t.shown_result then t.input <- "" else t.input <- drop_last_char t.input;
    t.shown_result <- false;
    t.error <- None
  | Toggle_angle -> t.angle <- (match t.angle with Eval.Deg -> Eval.Rad | Rad -> Deg)
  | Mem_plus | Mem_minus -> (
      let value =
        if t.shown_result then Some t.ans
        else match current_expr t with Some e -> evaluate t e | None -> Some t.ans
      in
      match value with
      | Some v -> t.memory <- (if key = Mem_plus then t.memory +. v else t.memory -. v)
      | None -> ())
  | Mem_recall ->
    let text = Numfmt.to_input t.memory in
    if t.shown_result then (t.input <- ""; t.shown_result <- false);
    t.error <- None;
    t.input <- t.input ^ text
  | Mem_clear -> t.memory <- 0.0

(** The main display line. *)
let display t = if t.input = "" then "0" else t.input

(** The line under the display: an error message, or empty. *)
let status t = match t.error with Some e -> Eval.error_to_string e | None -> ""

(** Position of the error in the display (0-based character), for highlighting. *)
let error_pos t = match t.error with Some e -> e.pos | None -> None

let angle_label t = match t.angle with Eval.Deg -> "DEG" | Rad -> "RAD"

let memory_label t = if t.memory <> 0.0 then "M = " ^ Numfmt.to_display t.memory else ""

let history t = t.history

(** Puts a history entry's expression back into the display for editing. *)
let recall t (e : entry) =
  t.input <- e.expr;
  t.shown_result <- false;
  t.error <- None

(** Maps a typed character (keyboard) to a key, if it is one the calculator uses. *)
let key_of_typed (c : string) : key option =
  match c with
  | "\r" | "\n" | "=" -> Some Equals
  | "\b" -> Some Backspace
  | "\027" | "\127" -> Some Clear
  | _ when String.length c = 1 ->
    (match c.[0] with
     | '0' .. '9' | '.' | '+' | '-' | '*' | '/' | '^' | '%' | '!' | '(' | ')' | 'a' .. 'z' | 'A' .. 'Z' ->
       Some (Insert (String.lowercase_ascii c))
     | _ -> None)
  | _ -> None
