(* A Pratt (top-down operator precedence) parser.

   Binding powers, loosest first:
     + -            10  left
     * / %          20  left   (also implicit multiplication: 2pi, 3(4+5), (1+2)(3+4), 2sin(30))
     unary - +      25  prefix (so -2^2 = -(2^2), and 2*-3 works)
     ^              30  right  (2^3^2 = 2^9; the right operand may be negated: 2^-1)
     !              40  postfix factorial
   A function name is followed by an argument in parentheses (sin(30)^2 = (sin 30)^2), or by
   an operand that binds like a unary minus: sin 30, √2, √2^2 = √(2^2), sqrt 16 + 9 = (sqrt 16) + 9. *)

open Lexer

type expr =
  | Num of float
  | Var of string * int                 (** constant or "ans", with its position *)
  | Neg of expr
  | Binop of binop * expr * int * expr  (** the int is the operator's position *)
  | Call of string * int * expr
  | Fact of expr * int

and binop = Add | Sub | Mul | Div | Mod | Pow

exception Error of string * int

let functions =
  [ "sin"; "cos"; "tan"; "asin"; "acos"; "atan"; "sqrt"; "ln"; "log"; "exp"; "abs"; "fact"; "factorial" ]

let constants = [ "pi"; "e"; "ans" ]

let unary_bp = 25

let parse (s : string) : expr =
  let toks = ref (try Lexer.tokenize s with Lexer.Error (m, p) -> raise (Error (m, p))) in
  let peek () = List.hd !toks in
  let advance () = match !toks with [ _ ] -> () | _ :: r -> toks := r | [] -> assert false in
  let unexpected (t : Lexer.t) =
    match t.tok with
    | Eof -> raise (Error ("expression is incomplete", t.pos))
    | Rparen -> raise (Error ("unmatched ')'", t.pos))
    | tok -> raise (Error ("unexpected " ^ describe tok, t.pos))
  in
  (* Tokens that start an operand: after a complete operand they mean multiplication.
     A number does not ("2 3" is more likely a typo than 6). *)
  let starts_operand = function
    | Lexer.Ident _ | Lparen -> true
    | _ -> false
  in
  let rec expr min_bp =
    let lhs = prefix () in
    infix lhs min_bp
  and prefix () =
    let t = peek () in
    advance ();
    match t.tok with
    | Lexer.Num f -> Num f
    | Minus -> Neg (expr unary_bp)
    | Plus -> expr unary_bp
    | Lparen ->
      if (peek ()).tok = Rparen then raise (Error ("empty parentheses", (peek ()).pos));
      let e = expr 0 in
      let close = peek () in
      (match close.tok with
       | Rparen -> advance ()
       | Eof -> raise (Error ("missing ')' for the '(' at position " ^ string_of_int (t.pos + 1), close.pos))
       | _ -> unexpected close);
      e
    | Ident name when List.mem name functions ->
      (match (peek ()).tok with
       | Eof -> raise (Error (Printf.sprintf "%s needs an argument" name, (peek ()).pos))
       | _ -> ());
      (* sin(30)^2 is (sin 30)^2: a parenthesized argument is the whole argument *)
      let arg = match (peek ()).tok with Lparen -> prefix () | _ -> expr unary_bp in
      Call (name, t.pos, arg)
    | Ident name when List.mem name constants -> Var (name, t.pos)
    | Ident name -> raise (Error (Printf.sprintf "unknown name '%s'" name, t.pos))
    | _ -> unexpected t
  and infix lhs min_bp =
    let t = peek () in
    let binary op lbp rbp =
      if lbp < min_bp then lhs
      else (advance (); infix (Binop (op, lhs, t.pos, expr rbp)) min_bp)
    in
    match t.tok with
    | Plus -> binary Add 10 11
    | Minus -> binary Sub 10 11
    | Star -> binary Mul 20 21
    | Slash -> binary Div 20 21
    | Percent -> binary Mod 20 21
    | Caret -> binary Pow 30 30
    | Bang -> if 40 < min_bp then lhs else (advance (); infix (Fact (lhs, t.pos)) min_bp)
    | tok when starts_operand tok ->
      (* implicit multiplication, as tight as '*' *)
      if 20 < min_bp then lhs else infix (Binop (Mul, lhs, t.pos, expr 21)) min_bp
    | _ -> lhs
  in
  let e = expr 0 in
  match peek () with
  | { tok = Eof; _ } -> e
  | t -> unexpected t
