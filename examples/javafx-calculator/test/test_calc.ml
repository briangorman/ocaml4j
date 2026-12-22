(* Unit tests for the calculator engine (lexer, parser, evaluator, formatting) and for the
   keypad behaviour of Calc.Session. Pure OCaml: no JavaFX involved. *)
open Calc

let failures = ref 0
let checks = ref 0

let fail name msg =
  incr failures;
  Printf.printf "FAILED: %s: %s\n%!" name msg

let check name cond = incr checks; if not cond then fail name "condition is false"

let show = function
  | Ok v -> Printf.sprintf "Ok %s (%.17g)" (Numfmt.to_display v) v
  | Error e -> "Error " ^ Eval.error_to_string e

let run ?(angle = Eval.Rad) ?(ans = 0.0) s =
  match Eval.evaluate ~angle ~ans s with v -> Ok v | exception Eval.Error e -> Error e

(* expression = expected value (relative tolerance 1e-12) *)
let ( => ) ?angle s expected =
  incr checks;
  match run ?angle s with
  | Ok v when v = expected || Float.abs (v -. expected) <= 1e-12 *. Float.abs expected -> ()
  | r -> fail s (Printf.sprintf "expected %.17g, got %s" expected (show r))

let deg s expected = ( => ) ~angle:Eval.Deg s expected

(* expression displays as text *)
let shows ?angle s text =
  incr checks;
  match run ?angle s with
  | Ok v when Numfmt.to_display v = text -> ()
  | r -> fail s (Printf.sprintf "expected display %S, got %s" text (show r))

(* expression fails with this kind, message fragment and (for syntax errors) 1-based position *)
let fails ?angle ?pos kind fragment s =
  incr checks;
  match run ?angle s with
  | Error e ->
    let msg = Eval.error_to_string e in
    let contains =
      let n = String.length fragment and m = String.length msg in
      let rec go i = i + n <= m && (String.sub msg i n = fragment || go (i + 1)) in
      go 0
    in
    if e.kind <> kind then fail s ("wrong kind of error: " ^ msg)
    else if not contains then fail s (Printf.sprintf "expected %S in %S" fragment msg)
    else (match pos with
        | Some p when e.pos <> Some (p - 1) ->
          fail s (Printf.sprintf "expected position %d, got %s" p
                    (match e.pos with Some q -> string_of_int (q + 1) | None -> "none"))
        | _ -> ())
  | Ok v -> fail s (Printf.sprintf "expected an error, got %s" (Numfmt.to_display v))

let pi = Float.pi
let e = exp 1.0

let arithmetic () =
  "1+2" => 3.0;
  "1 + 2 * 3" => 7.0;
  "(1 + 2) * 3" => 9.0;
  "10 - 4 - 3" => 3.0;
  "100 / 10 / 5" => 2.0;
  "7 % 3" => 1.0;
  "-7 % 3" => -1.0;
  "7.5 % 2" => 1.5;
  "2 * 3 % 4" => 2.0;
  "2^10" => 1024.0;
  "2^3^2" => 512.0;
  "(2^3)^2" => 64.0;
  "2^-1" => 0.5;
  "2^0.5" => sqrt 2.0;
  "-2^2" => -4.0;
  "(-2)^2" => 4.0;
  "(-8)^3" => -512.0;
  "--3" => 3.0;
  "+3" => 3.0;
  "2*-3" => -6.0;
  "2 - -3" => 5.0;
  "-(1+2)" => -3.0;
  "1.5e3" => 1500.0;
  "2.5E-2" => 0.025;
  "1e+2" => 100.0;
  ".5 + 1." => 1.5;
  "  12   " => 12.0;
  "((((1))))" => 1.0;
  "0.1 + 0.2" => 0.30000000000000004;
  "3 \u{00D7} 4 \u{00F7} 2 \u{2212} 1" => 5.0

let implicit_multiplication () =
  "2pi" => 2.0 *. pi;
  "2(3+4)" => 14.0;
  "(1+2)(3+4)" => 21.0;
  "2e" => 2.0 *. e;
  "3sqrt(4)" => 6.0;
  "2(3)^2" => 18.0;
  "1/2pi" => 0.5 *. pi;   (* left to right, like 1/2*pi *)
  "pi e" => pi *. e;
  "\u{03C0}" => pi;
  "2\u{03C0}" => 2.0 *. pi

let functions () =
  "sqrt(16)" => 4.0;
  "sqrt 16 + 9" => 13.0;
  "\u{221A}9" => 3.0;
  "\u{221A}(16+9)" => 5.0;
  "sqrt(2)^2" => 2.0000000000000004;
  "\u{221A}2^2" => 2.0;                 (* √(2^2): the operand binds like unary minus *)
  "ln(e)" => 1.0;
  "ln(1)" => 0.0;
  "log(1000)" => 3.0;
  "log(0.01)" => -2.0;
  "exp(0)" => 1.0;
  "exp(1)" => e;
  "abs(-3.5)" => 3.5;
  "abs(3 - 10)" => 7.0;
  "fact(5)" => 120.0;
  "factorial(0)" => 1.0;
  "5!" => 120.0;
  "3!!" => 720.0;
  "-3!" => -6.0;
  "2^3!" => 64.0;
  "(1+2)!" => 6.0;
  "170!" => 7.257415615307994e306;
  "SIN(0)" => 0.0;
  "sin(pi/2)" => 1.0;
  "cos(0)" => 1.0;
  "tan(pi/4)" => 0.9999999999999999;
  "asin(1)" => pi /. 2.0;
  "acos(1)" => 0.0;
  "atan(1)" => pi /. 4.0;
  "sin(pi)" => 0.0;                      (* 1.2e-16 snapped to 0 *)
  "cos(pi/2)" => 0.0;
  "sin(cos(0))" => sin 1.0

let degrees () =
  deg "sin(30)" 0.5;
  deg "sin 90" 1.0;
  deg "sin(180)" 0.0;
  deg "sin(-90)" (-1.0);
  deg "sin(390)" 0.5;
  deg "cos(60)" (cos (60.0 *. pi /. 180.0));
  deg "cos(90)" 0.0;
  deg "cos(180)" (-1.0);
  deg "cos(-270)" 0.0;
  deg "tan(45)" 1.0;
  deg "tan(135)" (-1.0);
  deg "tan(180)" 0.0;
  deg "asin(0.5)" 30.000000000000004;
  deg "acos(0)" 90.0;
  deg "atan(1)" 45.0;
  deg "sin(45)^2 + cos(45)^2" 1.0;
  shows ~angle:Eval.Deg "asin(0.5)" "30";
  shows ~angle:Eval.Deg "cos(60)" "0.5";
  shows ~angle:Eval.Deg "sin(60)" "0.866025403784";
  (* the same expressions in radians differ *)
  "sin(30)" => sin 30.0;
  "asin(0.5)" => asin 0.5

let ans_and_constants () =
  check "ans" (run ~ans:42.0 "ans" = Ok 42.0);
  check "ans * 2" (run ~ans:21.0 "ans*2" = Ok 42.0);
  check "2ans" (run ~ans:21.0 "2ans" = Ok 42.0);
  "e" => e;
  "pi" => pi;
  "PI" => pi

let formatting () =
  let f v s = incr checks; let got = Numfmt.to_display v in if got <> s then fail ("display " ^ s) got in
  f 0.0 "0";
  f (-0.0) "0";
  f 42.0 "42";
  f (-42.0) "-42";
  f 0.5 "0.5";
  f (0.1 +. 0.2) "0.3";
  f (1.0 /. 3.0) "0.333333333333";
  f (2.0 /. 3.0) "0.666666666667";
  f 123456789012.0 "123456789012";
  f 999999999999999.0 "999999999999999";
  f 1e15 "1e15";
  f 1.5e20 "1.5e20";
  f (-2.5e-9) "-2.5e-9";
  f 1e-7 "1e-7";
  f 0.000123 "0.000123";
  f 7.257415615307994e306 "7.25741561531e306";
  f Float.pi "3.14159265359";
  let i v s = incr checks; let got = Numfmt.to_input v in if got <> s then fail ("input " ^ s) got in
  i 0.5 "0.5";
  i 3.0 "3";
  i (-2.0) "(-2)";
  i (0.1 +. 0.2) "0.30000000000000004";
  i 1e20 "1e20";
  i Float.pi "3.141592653589793";
  (* to_input reads back exactly *)
  List.iter (fun v -> check "round trip" (run (Numfmt.to_input v) = Ok v))
    [ 1.0 /. 3.0; -1e-300; 6.02214076e23; 123.456; Float.pi; 1e308 ];
  shows "2/3" "0.666666666667";
  shows "10^20" "1e20";
  shows "1/8" "0.125";
  shows "2^0.5" "1.41421356237"

let errors () =
  (* syntax errors, with 1-based positions *)
  fails Eval.Syntax "nothing to evaluate" "";
  fails Eval.Syntax "nothing to evaluate" "   ";
  fails ~pos:3 Eval.Syntax "expression is incomplete" "1+";
  fails ~pos:4 Eval.Syntax "expression is incomplete" "2*(";
  fails ~pos:1 Eval.Syntax "unexpected '*'" "*2";
  fails ~pos:3 Eval.Syntax "unexpected '*'" "2+*3";
  fails ~pos:2 Eval.Syntax "unmatched ')'" "2)";
  fails ~pos:1 Eval.Syntax "unmatched ')'" ")";
  fails ~pos:4 Eval.Syntax "empty parentheses" "2*()";
  fails ~pos:7 Eval.Syntax "missing ')' for the '(' at position 3" "2*(3+4";
  fails ~pos:5 Eval.Syntax "missing ')'" "((1)";
  fails ~pos:3 Eval.Syntax "unexpected number 3" "2 3";
  fails ~pos:1 Eval.Syntax "unknown name 'foo'" "foo(2)";
  fails ~pos:3 Eval.Syntax "unknown name 'x'" "2+x";
  fails ~pos:4 Eval.Syntax "sin needs an argument" "sin";
  fails ~pos:6 Eval.Syntax "expression is incomplete" "sqrt(";
  fails ~pos:3 Eval.Syntax "unexpected character '$'" "1+$";
  fails ~pos:3 Eval.Syntax "unexpected character '\u{20AC}'" "\u{03C0}+\u{20AC}";  (* positions count characters *)
  fails ~pos:4 Eval.Syntax "at most one '.'" "1.2.3";
  fails ~pos:1 Eval.Syntax "a lone '.'" ".";
  fails ~pos:3 Eval.Syntax "unexpected '!'" "1+!";
  fails ~pos:3 Eval.Syntax "unexpected '^'" "2^^3";
  (* math errors *)
  fails Eval.Math "division by zero" "1/0";
  fails Eval.Math "division by zero" "1/(2-2)";
  fails Eval.Math "division by zero" "0^-1";
  fails Eval.Math "modulo by zero" "5%0";
  fails Eval.Math "square root of a negative number" "sqrt(-1)";
  fails Eval.Math "ln is only defined for positive numbers" "ln(0)";
  fails Eval.Math "log is only defined for positive numbers" "log(-10)";
  fails Eval.Math "asin(2) is undefined" "asin(2)";
  fails Eval.Math "acos(-1.5) is undefined" "acos(-1.5)";
  fails ~angle:Eval.Deg Eval.Math "tan(90) is undefined" "tan(90)";
  fails ~angle:Eval.Deg Eval.Math "tan(-90) is undefined" "tan(-90)";
  fails Eval.Math "factorial of a negative number" "(-1)!";
  fails Eval.Math "factorial needs a whole number" "2.5!";
  fails Eval.Math "factorial is too large" "171!";
  fails Eval.Math "fractional power" "(-8)^(1/3)";
  fails Eval.Math "the result is too large" "10^400";
  fails Eval.Math "the result is too large" "exp(1000)";
  fails Eval.Math "the result is too large" "1e308*10";
  check "message format"
    (match run "1+" with Error e -> Eval.error_to_string e = "Syntax error at position 3: expression is incomplete" | _ -> false);
  check "math message format"
    (match run "1/0" with Error e -> Eval.error_to_string e = "Math error: division by zero" | _ -> false)

(* The keypad, as the UI drives it. *)
let session () =
  let open Session in
  let t = create () in
  let keys l = List.iter (press t) l in
  let ins s = Insert s in
  let expect name ~display:d ?(status = "") () =
    incr checks;
    if Session.display t <> d || Session.status t <> status then
      fail name (Printf.sprintf "display %S status %S (expected %S %S)" (Session.display t) (Session.status t) d status)
  in
  expect "initial" ~display:"0" ();
  check "starts in degrees" (angle_label t = "DEG");
  keys [ ins "1"; ins "2"; ins "+"; ins "3" ];
  expect "typing" ~display:"12+3" ();
  press t Equals;
  expect "equals" ~display:"15" ();
  check "history" (history t = [ { expr = "12+3"; result = "15" } ]);
  (* an operator after a result continues from ans *)
  keys [ ins "\u{00D7}"; ins "2"; Equals ];
  expect "continue with ans" ~display:"30" ();
  check "history 2" (List.map (fun e -> e.expr) (history t) = [ "ans\u{00D7}2"; "12+3" ]);
  (* a digit after a result starts afresh *)
  keys [ ins "7"; Equals ];
  expect "fresh" ~display:"7" ();
  (* minus after a result also continues *)
  keys [ ins "\u{2212}"; ins "2"; Equals ];
  expect "minus continues" ~display:"5" ();
  (* functions in degrees, toggling to radians *)
  keys [ ins "sin("; ins "3"; ins "0"; ins ")"; Equals ];
  expect "sin 30 deg" ~display:"0.5" ();
  press t Toggle_angle;
  check "rad" (angle_label t = "RAD");
  keys [ ins "cos("; ins "\u{03C0}"; ins ")"; Equals ];
  expect "cos pi rad" ~display:"-1" ();
  press t Toggle_angle;
  (* errors keep the expression so it can be fixed *)
  keys [ ins "1"; ins "\u{00F7}"; ins "0"; Equals ];
  expect "div by zero" ~display:"1\u{00F7}0" ~status:"Math error: division by zero" ();
  press t Backspace;
  expect "backspace clears error" ~display:"1\u{00F7}" ();
  keys [ ins "4"; Equals ];
  expect "fixed" ~display:"0.25" ();
  keys [ ins "("; ins "2"; ins "+"; Equals ];
  expect "syntax error" ~display:"(2+" ~status:"Syntax error at position 4: expression is incomplete" ();
  check "error position" (error_pos t = Some 3);
  press t Clear;
  expect "clear" ~display:"0" ();
  (* backspace removes whole UTF-8 characters *)
  keys [ ins "2"; ins "\u{03C0}" ];
  press t Backspace;
  expect "utf8 backspace" ~display:"2" ();
  press t Backspace;
  press t Backspace;
  expect "backspace to empty" ~display:"0" ();
  (* Equals on an empty display does nothing *)
  let n = List.length (history t) in
  press t Equals;
  check "empty equals" (List.length (history t) = n);
  (* memory *)
  keys [ ins "1"; ins "0"; Mem_plus ];
  expect "M+ evaluates" ~display:"10" ();
  check "memory 10" (t.memory = 10.0 && memory_label t = "M = 10");
  keys [ ins "4"; Mem_minus ];
  check "memory 6" (t.memory = 6.0);
  keys [ ins "2"; ins "\u{00D7}"; Mem_recall; Equals ];
  expect "MR inserts" ~display:"12" ();
  press t Mem_plus;      (* on a shown result: adds it *)
  check "memory 18" (t.memory = 18.0);
  keys [ ins "1"; ins "\u{00F7}"; ins "0"; Mem_plus ];
  check "M+ with an error keeps memory" (t.memory = 18.0 && status t = "Math error: division by zero");
  press t Clear;
  press t Mem_clear;
  check "MC" (t.memory = 0.0 && memory_label t = "");
  (* MR of a negative or imprecise value keeps the expression's meaning and precision *)
  keys [ ins "1"; ins "\u{00F7}"; ins "3"; Equals; Mem_minus; ins "2"; ins "\u{2212}"; Mem_recall ];
  expect "MR negative" ~display:"2\u{2212}(-0.3333333333333333)" ();
  press t Equals;
  check "MR precise" (t.ans = 2.0 +. 1.0 /. 3.0);
  press t Mem_clear;
  (* Ans key *)
  keys [ ins "6"; Equals; Ans; ins "\u{00D7}"; Ans; Equals ];
  expect "ans key" ~display:"36" ();
  (* history recall *)
  let first = List.nth (history t) (List.length (history t) - 1) in
  recall t first;
  expect "recall" ~display:"12+3" ();
  press t Equals;
  expect "recalled result" ~display:"15" ();
  (* keyboard mapping *)
  check "key enter" (key_of_typed "\r" = Some Equals);
  check "key =" (key_of_typed "=" = Some Equals);
  check "key backspace" (key_of_typed "\b" = Some Backspace);
  check "key escape" (key_of_typed "\027" = Some Clear);
  check "key digit" (key_of_typed "7" = Some (Insert "7"));
  check "key letter" (key_of_typed "S" = Some (Insert "s"));
  check "key ignored" (key_of_typed "#" = None && key_of_typed "" = None);
  (* history is bounded *)
  for _ = 1 to 150 do keys [ ins "1"; Equals ] done;
  check "history bounded" (List.length (history t) = max_history)

let () =
  arithmetic ();
  implicit_multiplication ();
  functions ();
  degrees ();
  ans_and_constants ();
  formatting ();
  errors ();
  session ();
  Printf.printf "test_calc: %d checks, %d failed\n" !checks !failures;
  exit (if !failures = 0 then 0 else 1)
