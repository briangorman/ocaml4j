(* Class files from the Java that ocamljc generates, without javac.

   ocamljc's code generator (ocamljc.ml) writes a small, regular subset of Java: a final class of
   static methods and fields, nested closure classes, anonymous Code objects, deferred tail calls
   as lambdas, labelled blocks and loops, and typed expressions over the runtime's static
   methods. This module is the rest of the way to the JVM: it reads that text, resolves names
   against the signatures in the primitive table (core's PrimitiveTable), and writes the classes.
   Anything outside the subset is an error, never a silent approximation.

   The instructions are those javac chooses, including its line numbers (which $debug() maps to
   OCaml locations), so -jvm-emitter java, which hands the same text to javac, is a reference to
   test against (backend/classdiff.py).

   Three passes over a unit:
   - [parse]: text to syntax trees;
   - attribution ([attr]): one expression at a time, just before its code is generated: names,
     overloads, and conversions made explicit;
   - generation ([gen_*]): instructions, with the verifier's types of the locals and the operand
     stack tracked along the way. Every jump records them at its label, so the StackMapTable
     frames need no separate dataflow analysis. *)

exception Error of string

let fail fmt = Printf.ksprintf (fun s -> raise (Error s)) fmt

(* ------------------------------------------------------------------ syntax *)

type ty =
  | Void | Bool | Byte | Short | Char | Int | Long | Float | Double
  | Null
  | Class of string (* internal name *)
  | Array of ty

(* A type as written: the dotted name, and the number of []. *)
type tname = string list * int

type lit = L_int of int | L_long of int64 | L_double of float | L_bool of bool | L_string of string | L_class of string | L_null

type expr = { e : expr_; line : int }

and expr_ =
  | E_lit of lit
  | E_name of string
  | E_field of expr * string
  | E_call of expr option * string * expr list
  | E_super of expr list (* super(...) *)
  | E_new of tname * expr list * member list option
  | E_new_array of tname * expr (* element type *)
  | E_array of tname * expr list
  | E_index of expr * expr
  | E_cast of tname * expr
  | E_instanceof of expr * tname * string option
  | E_neg of expr
  | E_not of expr
  | E_bnot of expr
  | E_binary of string * expr * expr
  | E_cond of expr * expr * expr
  | E_assign of expr * expr
  | E_incr of { target : expr; by : int; prefix : bool }
  | E_lambda of expr

and stmt = { s : stmt_; at : int }

and stmt_ =
  | S_local of { final : bool; t : tname; name : string; init : expr option }
  | S_expr of expr
  | S_if of expr * stmt * stmt option
  | S_while of expr * stmt
  | S_for of stmt option * expr option * expr option * stmt
  | S_switch of expr * (int option list * stmt list) list (* None: default *)
  | S_break of string option
  | S_continue of string option
  | S_return of expr option
  | S_throw of expr
  | S_try of stmt * (tname * string * stmt) list
  | S_block of stmt list
  | S_labelled of string * stmt

and member =
  | Field of int * tname * string * expr option * int
  | Method of { flags : int; ret : tname; name : string; params : (tname * string) list; body : stmt list; line : int; close : int }
  | Static_init of stmt list * int
  | Nested of { flags : int; name : string; super : tname option; members : member list; line : int }

(* ------------------------------------------------------------------ lexer *)

type token = Id of string | Lit of lit | Op of string | Eof

(* Operators of one character, shared: most tokens are *)
let single_chars = Array.init 256 (fun i -> String.make 1 (Char.chr i))

(* The tokens of a text and the line of each. *)
let tokenize text =
  let n = String.length text in
  let tokens = ref (Array.make 4096 Eof) and lines = ref (Array.make 4096 0) and count = ref 0 in
  let line = ref 1 and i = ref 0 in
  let add t =
    if !count = Array.length !tokens then begin
      tokens := Array.append !tokens (Array.make !count Eof);
      lines := Array.append !lines (Array.make !count 0)
    end;
    !tokens.(!count) <- t;
    !lines.(!count) <- !line;
    incr count
  in
  let ident c = match c with 'a' .. 'z' | 'A' .. 'Z' | '0' .. '9' | '_' | '$' -> true | _ -> false in
  let number () =
    let start = !i in
    let hex = !i + 1 < n && text.[!i] = '0' && (text.[!i + 1] = 'x' || text.[!i + 1] = 'X') in
    if hex then i := !i + 2;
    let floating = ref false in
    let rec go () =
      if !i < n then
        match text.[!i] with
        | '0' .. '9' -> incr i; go ()
        | 'a' .. 'f' | 'A' .. 'F' when hex && not !floating -> incr i; go ()
        | '.' -> if not hex then floating := true; incr i; go ()
        | ('p' | 'P') when hex -> exponent ()
        | ('e' | 'E') when not hex -> exponent ()
        | _ -> ()
    and exponent () =
      floating := true;
      incr i;
      if !i < n && (text.[!i] = '-' || text.[!i] = '+') then incr i;
      go ()
    in
    (* a hexadecimal fraction's digits, before its exponent *)
    go ();
    let s = String.sub text start (!i - start) in
    if !floating then add (Lit (L_double (float_of_string s)))
    else
      (* 0u: the magnitude of min_int, which only a minus sign can precede *)
      let v = Int64.of_string (if hex then s else "0u" ^ s) in
      if !i < n && text.[!i] = 'L' then begin incr i; add (Lit (L_long v)) end
      else add (Lit (L_int (Int64.to_int v)))
  in
  (* A string literal, in the class file's modified UTF-8. An octal escape is one Latin-1 character
     (a byte of an OCaml string); unit names outside ASCII are in UTF-8, as they are. *)
  let string () =
    let b = Buffer.create 32 in
    let utf16 n =
      if n > 0 && n < 0x80 then Buffer.add_char b (Char.chr n)
      else if n < 0x800 then begin
        Buffer.add_char b (Char.chr (0xc0 lor (n lsr 6)));
        Buffer.add_char b (Char.chr (0x80 lor (n land 63)))
      end
      else begin
        Buffer.add_char b (Char.chr (0xe0 lor (n lsr 12)));
        Buffer.add_char b (Char.chr (0x80 lor ((n lsr 6) land 63)));
        Buffer.add_char b (Char.chr (0x80 lor (n land 63)))
      end
    in
    let rec go () =
      match text.[!i] with
      | '"' -> incr i
      | '\\' -> (
          let c = text.[!i + 1] in
          match c with
          | '0' .. '7' ->
              incr i;
              let v = ref 0 and digits = ref 0 in
              let limit = if c <= '3' then 3 else 2 in
              while !digits < limit && text.[!i] >= '0' && text.[!i] <= '7' do
                v := (!v * 8) + Char.code text.[!i] - 48;
                incr digits;
                incr i
              done;
              utf16 !v;
              go ()
          | '"' | '\\' | '\'' -> Buffer.add_char b c; i := !i + 2; go ()
          | 'n' -> Buffer.add_char b '\n'; i := !i + 2; go ()
          | 't' -> Buffer.add_char b '\t'; i := !i + 2; go ()
          | 'r' -> Buffer.add_char b '\r'; i := !i + 2; go ()
          | c -> fail "line %d: escape \\%c" !line c)
      | ' ' .. '~' as c -> Buffer.add_char b c; incr i; go ()
      | '\128' .. '\255' ->
          let d = String.get_utf_8_uchar text !i in
          if not (Uchar.utf_decode_is_valid d) then fail "line %d: a string is not UTF-8" !line;
          let n = Uchar.to_int (Uchar.utf_decode_uchar d) in
          if n < 0x10000 then utf16 n
          else begin
            utf16 (0xd800 lor ((n - 0x10000) lsr 10));
            utf16 (0xdc00 lor ((n - 0x10000) land 0x3ff))
          end;
          i := !i + Uchar.utf_decode_length d;
          go ()
      | c -> fail "line %d: character %C in a string" !line c
    in
    incr i;
    go ();
    add (Lit (L_string (Buffer.contents b)))
  in
  while !i < n do
    match text.[!i] with
    | '\n' -> incr line; incr i
    | ' ' | '\t' | '\r' -> incr i
    | '/' when !i + 1 < n && text.[!i + 1] = '*' ->
        i := !i + 2;
        while not (text.[!i] = '*' && text.[!i + 1] = '/') do
          if text.[!i] = '\n' then incr line;
          incr i
        done;
        i := !i + 2
    | '/' when !i + 1 < n && text.[!i + 1] = '/' -> while !i < n && text.[!i] <> '\n' do incr i done
    | '"' -> string ()
    | '0' .. '9' -> number ()
    | 'a' .. 'z' | 'A' .. 'Z' | '_' | '$' ->
        let start = !i in
        while !i < n && ident text.[!i] do incr i done;
        (match String.sub text start (!i - start) with
         | "null" -> add (Lit L_null)
         | "true" -> add (Lit (L_bool true))
         | "false" -> add (Lit (L_bool false))
         | s -> add (Id s))
    | c ->
        let at k = if !i + k < n then text.[!i + k] else '\000' in
        let k =
          match c, at 1 with
          | '>', '>' -> if at 2 = '>' then 3 else 2
          | ('<', '<') | ('&', '&') | ('|', '|') | ('=', '=') | ('!', '=') | ('<', '=') | ('>', '=')
          | ('+', '+') | ('-', '-') | ('-', '>') -> 2
          | _ -> 1
        in
        add (Op (if k = 1 then single_chars.(Char.code c) else String.sub text !i k));
        i := !i + k
  done;
  add Eof;
  (!tokens, !lines)

(* ------------------------------------------------------------------ parser *)

let acc_public = 1
let acc_private = 2
let acc_static = 8
let acc_final = 16
let acc_super = 0x20
let acc_varargs = 0x80
let acc_interface = 0x200
let acc_abstract = 0x400
let acc_synthetic = 0x1000

let primitive = function
  | "void" -> Some Void | "boolean" -> Some Bool | "byte" -> Some Byte | "short" -> Some Short
  | "char" -> Some Char | "int" -> Some Int | "long" -> Some Long | "float" -> Some Float
  | "double" -> Some Double | _ -> None

let precedence = function
  | "||" -> 1 | "&&" -> 2 | "|" -> 3 | "^" -> 4 | "&" -> 5
  | "==" | "!=" -> 6
  | "<" | ">" | "<=" | ">=" -> 7
  | "<<" | ">>" | ">>>" -> 8
  | "+" | "-" -> 9
  | "*" | "/" | "%" -> 10
  | _ -> 0

let literal_type_name s = s <> "" && s.[0] >= 'A' && s.[0] <= 'Z'

(* A compilation unit: its imports are fixed (see resolve_simple), so only the classes. *)
let parse text =
  let tokens, lines = tokenize text in
  let p = ref 0 in
  let peek k = let i = !p + k in if i < Array.length tokens then tokens.(i) else Eof in
  let line () = lines.(!p) in
  let show = function
    | Id s | Op s -> s
    | Lit _ -> "literal"
    | Eof -> "end of input"
  in
  let unexpected what = fail "line %d: expected %s, found %s" (line ()) what (show (peek 0)) in
  let is_op s = match tokens.(!p) with Op o -> String.equal o s | _ -> false in
  let is_id s = match tokens.(!p) with Id o -> String.equal o s | _ -> false in
  let accept s = if is_op s then (incr p; true) else false in
  let expect s = if not (accept s) then unexpected s in
  let ident () = match tokens.(!p) with Id s -> incr p; s | _ -> unexpected "an identifier" in
  let rec comma_list close item =
    if accept close then []
    else
      let x = item () in
      if accept close then [ x ] else begin expect ","; x :: comma_list close item end
  in
  (* the index after the type starting at token i, if there is one *)
  let type_end i =
    let rec name i =
      match peek i with
      | Id _ -> ( match peek (i + 1) with Op "." -> name (i + 2) | _ -> Some (i + 1))
      | _ -> None
    in
    let rec dims i = match peek i, peek (i + 1) with Op "[", Op "]" -> dims (i + 2) | _ -> i in
    Option.map dims (name i)
  in
  let type_name () =
    let rec name () = let s = ident () in if accept "." then s :: name () else [ s ] in
    let n = name () in
    let rec dims k = if is_op "[" && peek 1 = Op "]" then (p := !p + 2; dims (k + 1)) else k in
    (n, dims 0)
  in
  let rec expr () : expr =
    let line = line () in
    if is_op "(" && peek 1 = Op ")" && peek 2 = Op "->" then begin
      p := !p + 3;
      { e = E_lambda (expr ()); line }
    end
    else
      let c = binary 1 in
      if accept "?" then begin
        let a = expr () in
        expect ":";
        let b = expr () in
        { e = E_cond (c, a, b); line = c.line }
      end
      else if is_op "=" then begin
        incr p;
        let v = expr () in
        { e = E_assign (c, v); line = c.line }
      end
      else c
  and binary min =
    let left = ref (unary ()) in
    let rec go () =
      match tokens.(!p) with
      | Op o when precedence o >= min ->
          let line = line () in
          incr p;
          let right = binary (precedence o + 1) in
          left := { e = E_binary (o, !left, right); line };
          go ()
      | Id "instanceof" when min <= 7 ->
          let line = line () in
          incr p;
          let t = type_name () in
          let b = match tokens.(!p) with Id _ -> Some (ident ()) | _ -> None in
          left := { e = E_instanceof (!left, t, b); line };
          go ()
      | _ -> ()
    in
    go ();
    !left
  and unary () =
    let line = line () in
    match tokens.(!p) with
    | Op "-" -> incr p; { e = E_neg (unary ()); line }
    | Op "!" -> incr p; { e = E_not (unary ()); line }
    | Op "~" -> incr p; { e = E_bnot (unary ()); line }
    | Op (("++" | "--") as o) ->
        incr p;
        { e = E_incr { target = unary (); by = (if o = "++" then 1 else -1); prefix = true }; line }
    | Op "(" when is_cast () ->
        incr p;
        let t = type_name () in
        expect ")";
        { e = E_cast (t, unary ()); line }
    | _ -> postfix (primary ())
  and is_cast () =
    match type_end 1 with
    | Some i when peek i = Op ")" -> (
        match peek 1 with
        | Id s when primitive s <> None -> true
        (* the generator's variables start in lower case, with _ or with $ *)
        | Id s when literal_type_name s || peek 2 = Op "." -> (
            match peek (i + 1) with
            | Id "instanceof" -> false
            | Id _ | Lit _ | Op ("(" | "!" | "~") -> true
            | _ -> false)
        | _ -> false)
    | _ -> false
  and args () = expect "("; comma_list ")" expr
  and primary () =
    let line = line () in
    match tokens.(!p) with
    | Lit l -> incr p; { e = E_lit l; line }
    | Op "(" ->
        incr p;
        let e = expr () in
        expect ")";
        e
    | Id "new" ->
        incr p;
        let rec name () = let s = ident () in if accept "." then s :: name () else [ s ] in
        let t = name () in
        if is_op "[" then begin
          incr p;
          if accept "]" then begin
            let rec dims k = if is_op "[" then (incr p; expect "]"; dims (k + 1)) else k in
            let k = dims 0 in
            expect "{";
            { e = E_array ((t, k), comma_list "}" expr); line }
          end
          else begin
            let n = expr () in
            expect "]";
            if is_op "[" then unexpected "a one-dimensional array";
            { e = E_new_array ((t, 0), n); line }
          end
        end
        else
          let a = args () in
          let body = if accept "{" then Some (members "") else None in
          { e = E_new ((t, 0), a, body); line }
    | Id "super" -> incr p; { e = E_super (args ()); line }
    | Id s when primitive s = None ->
        incr p;
        if is_op "(" then let line = lines.(!p) in { e = E_call (None, s, args ()); line } else { e = E_name s; line }
    | _ -> unexpected "an expression"
  and postfix e =
    match tokens.(!p) with
    | Op "." ->
        incr p;
        let s = ident () in
        if is_op "(" then
          let line = line () in
          postfix { e = E_call (Some e, s, args ()); line }
        else postfix { e = E_field (e, s); line = e.line }
    | Op "[" ->
        incr p;
        let i = expr () in
        expect "]";
        postfix { e = E_index (e, i); line = e.line }
    | Op (("++" | "--") as o) ->
        incr p;
        postfix { e = E_incr { target = e; by = (if o = "++" then 1 else -1); prefix = false }; line = e.line }
    | _ -> e
  and block () =
    expect "{";
    let rec go acc = if accept "}" then List.rev acc else go (stmt () :: acc) in
    go []
  and block_stmt () = let at = line () in { s = S_block (block ()); at }
  and local final =
    let t = type_name () in
    let at = line () in
    let n = ident () in
    let init = if accept "=" then Some (expr ()) else None in
    { s = S_local { final; t; name = n; init }; at }
  and condition () = expect "("; let c = expr () in expect ")"; c
  and simple () =
    (* a declaration or an expression statement, without its semicolon *)
    let at = line () in
    if is_id "final" then begin incr p; local true end
    else
      match type_end 0 with
      | Some i when (match peek i with Id s -> s <> "instanceof" | _ -> false) -> local false
      | _ -> { s = S_expr (expr ()); at }
  and stmt () : stmt =
    let at = line () in
    let end_ s = expect ";"; { s; at } in
    match tokens.(!p) with
    | Op "{" -> block_stmt ()
    | Op ";" -> incr p; { s = S_block []; at }
    | Id "if" ->
        incr p;
        let c = condition () in
        let a = stmt () in
        let b = if is_id "else" then (incr p; Some (stmt ())) else None in
        { s = S_if (c, a, b); at }
    | Id "while" ->
        incr p;
        let c = condition () in
        { s = S_while (c, stmt ()); at }
    | Id "for" ->
        incr p;
        expect "(";
        let init = if is_op ";" then None else Some (simple ()) in
        expect ";";
        let c = if is_op ";" then None else Some (expr ()) in
        expect ";";
        let u = if is_op ")" then None else Some (expr ()) in
        expect ")";
        { s = S_for (init, c, u, stmt ()); at }
    | Id "switch" ->
        incr p;
        let e = condition () in
        expect "{";
        let label () =
          if is_id "default" then begin incr p; expect ":"; Some None end
          else if is_id "case" then begin
            incr p;
            let minus = accept "-" in
            match tokens.(!p) with
            | Lit (L_int n) -> incr p; expect ":"; Some (Some (if minus then -n else n))
            | _ -> unexpected "an integer case"
          end
          else None
        in
        let rec labels () = match label () with Some l -> l :: labels () | None -> [] in
        let rec body acc =
          if is_op "}" || is_id "case" || is_id "default" then List.rev acc else body (stmt () :: acc)
        in
        let rec groups acc =
          if accept "}" then List.rev acc
          else
            let ls = labels () in
            if ls = [] then unexpected "case";
            let b = body [] in
            groups ((ls, b) :: acc)
        in
        { s = S_switch (e, groups []); at }
    | Id (("break" | "continue") as k) ->
        incr p;
        let l = match tokens.(!p) with Id _ -> Some (ident ()) | _ -> None in
        end_ (if k = "break" then S_break l else S_continue l)
    | Id "return" ->
        incr p;
        let e = if is_op ";" then None else Some (expr ()) in
        end_ (S_return e)
    | Id "throw" -> incr p; let e = expr () in end_ (S_throw e)
    | Id "try" ->
        incr p;
        let b = block_stmt () in
        let rec catches () =
          if is_id "catch" then begin
            incr p;
            expect "(";
            let t = type_name () in
            let n = ident () in
            expect ")";
            let h = block_stmt () in
            (t, n, h) :: catches ()
          end
          else []
        in
        let hs = catches () in
        if hs = [] then unexpected "catch";
        { s = S_try (b, hs); at }
    | Id l when peek 1 = Op ":" -> p := !p + 2; { s = S_labelled (l, stmt ()); at }
    | _ ->
        let s = simple () in
        expect ";";
        s
  and modifiers () =
    match tokens.(!p) with
    | Id "public" -> incr p; acc_public lor modifiers ()
    | Id "private" -> incr p; acc_private lor modifiers ()
    | Id "static" -> incr p; acc_static lor modifiers ()
    | Id "final" -> incr p; acc_final lor modifiers ()
    | Op "@" -> p := !p + 2; modifiers ()
    | _ -> 0
  and class_ flags =
    let line = line () in
    incr p;
    let name = ident () in
    let super = if is_id "extends" then (incr p; Some (type_name ())) else None in
    expect "{";
    Nested { flags; name; super; members = members name; line }
  and params () = expect "("; comma_list ")" (fun () -> let t = type_name () in (t, ident ()))
  and method_ flags ret name line =
    let params = params () in
    let body = block () in
    Method { flags; ret; name; params; body; line; close = lines.(!p - 1) }
  (* the members of class cls, up to the closing brace *)
  and members cls =
    let rec go acc =
      if accept "}" then List.rev acc
      else if accept ";" then go acc
      else
        let line = line () in
        let flags = modifiers () in
        if is_id "class" then go (class_ flags :: acc)
        else if is_op "{" && flags = acc_static then
          let b = block () in
          go (Static_init (b, lines.(!p - 1)) :: acc)
        else if is_id cls && peek 1 = Op "(" then begin
          incr p;
          go (method_ flags ([ "void" ], 0) "<init>" line :: acc)
        end
        else
          let t = type_name () in
          let line = lines.(!p) in
          let n = ident () in
          if is_op "(" then go (method_ flags t n line :: acc)
          else begin
            let init = if accept "=" then Some (expr ()) else None in
            expect ";";
            go (Field (flags, t, n, init, line) :: acc)
          end
    in
    go []
  in
  while is_id "import" do
    while not (is_op ";") do incr p done;
    incr p
  done;
  let rec classes acc =
    if tokens.(!p) = Eof then List.rev acc
    else
      let flags = modifiers () in
      if is_id "class" then classes (class_ flags :: acc) else unexpected "a class"
  in
  classes []

(* ------------------------------------------------------------------ signatures *)

type method_sig = { owner : string; mname : string; desc : string; params : ty list; ret : ty; mflags : int }

type class_sig = {
  cname : string;
  super : string; (* "" for Object *)
  interfaces : string list;
  cflags : int;
  fields : (string, ty * int) Hashtbl.t;
  constants : (string, lit) Hashtbl.t; (* of compile-time constant fields *)
  methods : (string, method_sig) Hashtbl.t; (* several bindings: overloads *)
}

let object_ = "java/lang/Object"
let code = "org/ocaml4j/core/compiled/Code"

let parse_descriptor s =
  let i = ref 0 in
  let rec ty () =
    let c = s.[!i] in
    incr i;
    match c with
    | 'V' -> Void | 'Z' -> Bool | 'B' -> Byte | 'S' -> Short | 'C' -> Char | 'I' -> Int
    | 'J' -> Long | 'F' -> Float | 'D' -> Double
    | '[' -> Array (ty ())
    | 'L' ->
        let j = String.index_from s !i ';' in
        let c = String.sub s !i (j - !i) in
        i := j + 1;
        Class c
    | _ -> fail "descriptor %s" s
  in
  if s.[0] = '(' then begin
    incr i;
    let rec params () = if s.[!i] = ')' then (incr i; []) else let t = ty () in t :: params () in
    let ps = params () in
    (ps, ty ())
  end
  else ([], ty ())

let rec descriptor = function
  | Void -> "V" | Bool -> "Z" | Byte -> "B" | Short -> "S" | Char -> "C" | Int -> "I"
  | Long -> "J" | Float -> "F" | Double -> "D"
  | Null -> "L" ^ object_ ^ ";"
  | Class c -> "L" ^ c ^ ";"
  | Array t -> "[" ^ descriptor t

let method_descriptor params ret = "(" ^ String.concat "" (List.map descriptor params) ^ ")" ^ descriptor ret

(* The rows of the primitive table that describe classes, parsed on first use: a unit names few. *)
let rows : (string, string) Hashtbl.t = Hashtbl.create 1024
let classes : (string, class_sig) Hashtbl.t = Hashtbl.create 128
let simple_names : (string, string option) Hashtbl.t = Hashtbl.create 256

(* Methods of other units' classes that do not just take and return references, by class and name:
   their parameters and result, as the generator declared them when it wrote a call. *)
let unit_methods : (string * string, ty list * ty) Hashtbl.t = Hashtbl.create 64

let add_row line =
  match String.split_on_char '\t' line with
  | "class" :: name :: _ -> Hashtbl.replace rows name line
  | _ -> ()

let have_signatures () = Hashtbl.length rows > 0

let find_class name =
  match Hashtbl.find_opt classes name with
  | Some c -> Some c
  | None -> (
      match Hashtbl.find_opt rows name with
      | None -> None
      | Some row -> (
          match String.split_on_char '\t' row with
          | [ _; cname; super; interfaces; flags; members ] ->
              let c =
                { cname; super; interfaces = List.filter (( <> ) "") (String.split_on_char ',' interfaces);
                  cflags = int_of_string flags; fields = Hashtbl.create 16; constants = Hashtbl.create 4;
                  methods = Hashtbl.create 16 }
              in
              List.iter
                (fun m ->
                  match String.split_on_char ' ' m with
                  | [ mname; desc; flags ] ->
                      let params, ret = parse_descriptor desc and mflags = int_of_string flags in
                      if desc.[0] = '(' then
                        Hashtbl.add c.methods mname { owner = cname; mname; desc; params; ret; mflags }
                      else Hashtbl.replace c.fields mname (ret, mflags)
                  | [ mname; "J"; flags; value ] ->
                      Hashtbl.replace c.fields mname (Long, int_of_string flags);
                      Hashtbl.replace c.constants mname (L_long (Int64.of_string value))
                  | [ mname; "I"; flags; value ] ->
                      Hashtbl.replace c.fields mname (Int, int_of_string flags);
                      Hashtbl.replace c.constants mname (L_int (int_of_string value))
                  | _ -> ())
                (String.split_on_char '|' members);
              Hashtbl.replace classes name c;
              Some c
          | _ -> fail "malformed signature of %s in the primitive table" name))

let rec supers name =
  match find_class name with
  | None -> [ name; object_ ]
  | Some c -> if c.super = "" then [ name ] else name :: supers c.super

let rec subclass a b =
  a = b || b = object_
  ||
  match find_class a with
  | None -> false
  | Some c -> (c.super <> "" && subclass c.super b) || List.exists (fun i -> subclass i b) c.interfaces

let is_primitive = function
  | Void | Bool | Byte | Short | Char | Int | Long | Float | Double -> true
  | Null | Class _ | Array _ -> false

let rec subtype a b =
  match a, b with
  | Null, t -> not (is_primitive t)
  | Class a, Class b -> subclass a b
  | Array _, Class c -> c = object_
  | Array a, Array b -> a = b || ((not (is_primitive a)) && (not (is_primitive b)) && subtype a b)
  | _ -> a = b

let box_class = function
  | Bool -> "java/lang/Boolean" | Byte -> "java/lang/Byte" | Short -> "java/lang/Short"
  | Char -> "java/lang/Character" | Int -> "java/lang/Integer" | Long -> "java/lang/Long"
  | Float -> "java/lang/Float" | Double -> "java/lang/Double"
  | _ -> fail "no box"

let unboxed = function
  | Class "java/lang/Boolean" -> Some Bool | Class "java/lang/Byte" -> Some Byte
  | Class "java/lang/Short" -> Some Short | Class "java/lang/Character" -> Some Char
  | Class "java/lang/Integer" -> Some Int | Class "java/lang/Long" -> Some Long
  | Class "java/lang/Float" -> Some Float | Class "java/lang/Double" -> Some Double
  | t when is_primitive t && t <> Void -> Some t
  | _ -> None

let java_type = function
  | Class c -> String.map (function '/' -> '.' | c -> c) c
  | t -> descriptor t

(* Widening primitive conversions. *)
let widens a b =
  let rank = function Byte -> 1 | Short -> 2 | Int -> 3 | Long -> 4 | Float -> 5 | Double -> 6 | _ -> 0 in
  a = b || (a = Char && rank b >= 3) || (rank a > 0 && rank b > rank a)

(* ------------------------------------------------------------------ class files *)

let u1 = Buffer.add_uint8
let u2 = Buffer.add_uint16_be
let u4 b n = Buffer.add_int32_be b (Int32.of_int n)

let buffer f =
  let b = Buffer.create 256 in
  f b;
  Buffer.contents b

type constant =
  | C_utf8 of string (* modified UTF-8 *)
  | C_int of int
  | C_long of int64
  | C_double of int64
  | C_class of string
  | C_string of string
  | C_name_type of string * string
  | C_field of string * string * string
  | C_method of string * string * string
  | C_interface_method of string * string * string
  | C_handle of int * constant
  | C_method_type of string
  | C_indy of int * string * string

type pool = { entries : (constant, int) Hashtbl.t; data : Buffer.t; mutable next : int }

let rec constant pool c =
  match Hashtbl.find_opt pool.entries c with
  | Some i -> i
  | None ->
      let utf s = constant pool (C_utf8 s) in
      let reference o n d = let c = constant pool (C_class o) in (c, constant pool (C_name_type (n, d))) in
      let entry =
        match c with
        | C_utf8 s ->
            if String.length s > 65535 then fail "a string constant of %d bytes" (String.length s);
            fun b -> u1 b 1; u2 b (String.length s); Buffer.add_string b s
        | C_int n -> fun b -> u1 b 3; u4 b n
        | C_long n -> fun b -> u1 b 5; Buffer.add_int64_be b n
        | C_double n -> fun b -> u1 b 6; Buffer.add_int64_be b n
        | C_class s -> let i = utf s in fun b -> u1 b 7; u2 b i
        | C_string s -> let i = utf s in fun b -> u1 b 8; u2 b i
        | C_name_type (n, d) -> let n = utf n in let d = utf d in fun b -> u1 b 12; u2 b n; u2 b d
        | C_field (o, n, d) -> let c, nt = reference o n d in fun b -> u1 b 9; u2 b c; u2 b nt
        | C_method (o, n, d) -> let c, nt = reference o n d in fun b -> u1 b 10; u2 b c; u2 b nt
        | C_interface_method (o, n, d) -> let c, nt = reference o n d in fun b -> u1 b 11; u2 b c; u2 b nt
        | C_handle (k, r) -> let r = constant pool r in fun b -> u1 b 15; u1 b k; u2 b r
        | C_method_type d -> let d = utf d in fun b -> u1 b 16; u2 b d
        | C_indy (k, n, d) -> let nt = constant pool (C_name_type (n, d)) in fun b -> u1 b 18; u2 b k; u2 b nt
      in
      let i = pool.next in
      entry pool.data;
      pool.next <- (i + match c with C_long _ | C_double _ -> 2 | _ -> 1);
      if pool.next > 65535 then fail "too many constants";
      Hashtbl.add pool.entries c i;
      i

let attribute pool b name data =
  u2 b (constant pool (C_utf8 name));
  u4 b (String.length data);
  Buffer.add_string b data

(* ------------------------------------------------------------------ code *)

(* Verification types. *)
type vt = Top | I | F | L | D | N | O of string | Uninit of int | Uninit_this

let vt_of = function
  | Bool | Byte | Short | Char | Int -> I
  | Long -> L
  | Float -> F
  | Double -> D
  | Null -> N
  | Class c -> O c
  | Array _ as t -> O (descriptor t)
  | Void -> fail "a void value"

let size = function L | D -> 2 | _ -> 1

type state = { locals : vt array; stack : vt list }

(* [pos] is -1 until the label is bound. Jumps to a label where nothing but a goto follows go to
   the goto's target instead: [forward]. *)
type label = { mutable pos : int; mutable state : state option; mutable uses : int; mutable forward : label option }

type var = { slot : int; vty : ty; value : lit option (* a constant variable's *) }

(* A class being generated. *)
type unit_class = {
  this : class_sig;
  outer : unit_class option;
  pool : pool;
  mutable out_fields : string list;
  mutable out_methods : string list;
  mutable bootstraps : string list; (* reversed *)
  lambdas : (string, int) Hashtbl.t; (* how many, by method *)
  top : unit_top;
}

(* Shared by the classes of one source file. *)
and unit_top = { top_name : string; mutable anonymous : int; mutable files : (string * string) list }

(* A method being generated. *)
type gen = {
  cls : unit_class;
  mname : string;
  ret : ty;
  instance : bool;
  fat : bool; (* branches that reach beyond 32 KB *)
  buf : Buffer.t;
  mutable alive : bool; (* whether the next instruction can be reached; nothing is emitted otherwise *)
  mutable falls : bool; (* whether it can be reached from the instruction before *)
  mutable pending : label list; (* labels marked here, bound when an instruction follows *)
  mutable locals : vt array;
  mutable stack : vt list;
  mutable depth : int;
  mutable max_stack : int;
  mutable max_locals : int;
  mutable next : int; (* next free local *)
  vars : (string, var) Hashtbl.t;
  mutable declared : string list; (* in the current scope *)
  mutable jumps : (int * int * label) list; (* where, relative to, to: 16 bits *)
  mutable wide_jumps : (int * int * label) list;
  mutable last_goto : (int * label) option;
  mutable bound : int; (* the last position something refers to *)
  frames : (int, state) Hashtbl.t;
  mutable handlers : (int * int * int * string) list;
  mutable line : int; (* pending, or 0 *)
  mutable lines : (int * int) list; (* pc, line *)
  mutable targets : target list;
}

(* What break and continue refer to. *)
and target = { name : string option; plain : bool; break : label; continue : label option }

exception Branch_too_far

let pos g = Buffer.length g.buf
let label () = { pos = -1; state = None; uses = 0; forward = None }
let stat_begin g line = g.line <- line

let push g t =
  g.stack <- t :: g.stack;
  g.depth <- g.depth + size t;
  if g.depth > g.max_stack then g.max_stack <- g.depth

let snapshot g : state = { locals = Array.sub g.locals 0 (min g.next (Array.length g.locals)); stack = g.stack }

let merge g (a : state) (b : state) : state =
  let n = min (Array.length a.locals) (Array.length b.locals) in
  let stack x y =
    match x, y with
    | x, y when x = y -> x
    | N, O c | O c, N -> O c
    | _ -> fail "operand stacks disagree in %s" g.mname
  in
  if List.length a.stack <> List.length b.stack then fail "operand stack heights disagree in %s" g.mname;
  { locals = Array.init n (fun i -> if a.locals.(i) = b.locals.(i) then a.locals.(i) else Top);
    stack = List.map2 stack a.stack b.stack }

let restore g (s : state) =
  Array.fill g.locals 0 (Array.length g.locals) Top;
  Array.blit s.locals 0 g.locals 0 (Array.length s.locals);
  (* what inner scopes declared is out of scope here *)
  Array.fill g.locals g.next (Array.length g.locals - g.next) Top;
  g.stack <- s.stack;
  g.depth <- List.fold_left (fun n t -> n + size t) 0 s.stack

let rec target l = match l.forward with Some l -> target l | None -> l

let dead g = g.alive <- false; g.falls <- false

(* Binds the pending labels to the current position. *)
let bind g =
  if g.pending <> [] then begin
    let labels = g.pending in
    g.pending <- [];
    (* a goto to the next instruction goes *)
    (match g.last_goto with
     | Some (at, l) when (not g.falls) && (not g.fat) && at + 3 = pos g && g.bound < pos g && List.memq (target l) labels ->
         let l = target l in
         Buffer.truncate g.buf at;
         g.jumps <- List.tl g.jumps;
         l.uses <- l.uses - 1
     | _ -> ());
    g.last_goto <- None;
    g.falls <- true;
    List.iter (fun l -> l.pos <- pos g) labels;
    if List.exists (fun l -> l.uses > 0) labels then begin
      let s = snapshot g in
      List.iter (fun l -> l.state <- Some s) labels;
      g.bound <- pos g;
      Hashtbl.replace g.frames (pos g) s
    end
  end

(* The labels first: their jumps come with the operand still on the stack. *)
let pop g =
  bind g;
  match g.stack with
  | t :: rest -> g.stack <- rest; g.depth <- g.depth - size t
  | [] -> fail "operand stack underflow in %s" g.mname

let rec drop g n = if n > 0 then begin pop g; drop g (n - 1) end

let op g o =
  if g.alive then begin
    bind g;
    if g.line > 0 then begin
      let pc = pos g in
      (* one line per position, and no entry that repeats the line before *)
      (match g.lines with (pc', _) :: rest when pc' = pc -> g.lines <- rest | _ -> ());
      (match g.lines with
       | (_, l) :: _ when l = g.line -> ()
       | _ -> if g.line <= 65535 then g.lines <- (pc, g.line) :: g.lines);
      g.line <- 0
    end;
    u1 g.buf o
  end

let arg1 g n = if g.alive then u1 g.buf (n land 255)
let arg2 g n = if g.alive then u2 g.buf (n land 65535)
let op_const g o c = if g.alive then begin let i = constant g.cls.pool c in op g o; u2 g.buf i end

(* Records the current state at a label that [uses] more jumps go to. *)
let reach g l uses =
  l.uses <- l.uses + uses;
  if l.pos >= 0 then (match l.state with Some s -> Hashtbl.replace g.frames l.pos s | None -> fail "jump to dead code")
  else
    let s = snapshot g in
    l.state <- Some (match l.state with None -> s | Some s' -> merge g s' s)

let goto g l =
  if g.alive then begin
    List.iter (fun p -> p.forward <- Some l; reach g l p.uses) g.pending;
    g.pending <- [];
    if g.falls then begin
      op g (if g.fat then 0xc8 else 0xa7);
      let at = pos g - 1 in
      if g.fat then begin g.wide_jumps <- (at + 1, at, l) :: g.wide_jumps; u4 g.buf 0 end
      else begin g.jumps <- (at + 1, at, l) :: g.jumps; u2 g.buf 0 end;
      reach g l 1;
      g.last_goto <- Some (at, l)
    end;
    dead g
  end

(* Jumps to l if the condition of opcode o, whose operands are popped, holds. *)
let jump g o l =
  if g.alive then begin
    if g.fat then begin
      op g (if o >= 0xc6 then o lxor 1 else ((o + 1) lxor 1) - 1);
      u2 g.buf 8;
      let at = pos g in
      u1 g.buf 0xc8;
      u4 g.buf 0;
      g.wide_jumps <- (at + 1, at, l) :: g.wide_jumps;
      reach g l 1;
      g.bound <- pos g;
      Hashtbl.replace g.frames (pos g) (snapshot g)
    end
    else begin
      op g o;
      let at = pos g - 1 in
      g.jumps <- (at + 1, at, l) :: g.jumps;
      u2 g.buf 0;
      reach g l 1
    end
  end

let mark g l =
  match l.state with
  | None -> ()
  | Some s ->
      restore g (if g.alive then merge g s (snapshot g) else s);
      g.alive <- true;
      g.pending <- l :: g.pending

(* A label that only later code jumps to. *)
let mark_loop g l =
  bind g;
  g.last_goto <- None;
  l.pos <- pos g;
  g.bound <- pos g;
  if g.alive then l.state <- Some (snapshot g)

let allocate ?value g t =
  let n = size (vt_of t) in
  let slot = g.next in
  g.next <- slot + n;
  if g.next > g.max_locals then g.max_locals <- g.next;
  if g.next > Array.length g.locals then g.locals <- Array.append g.locals (Array.make (g.next + 16) Top);
  if g.next > 65535 then fail "too many variables in %s" g.mname;
  { slot; vty = t; value }

let declare ?value g name t =
  if Hashtbl.mem g.vars name then fail "%s is declared twice in %s" name g.mname;
  let v = allocate ?value g t in
  Hashtbl.add g.vars name v;
  g.declared <- name :: g.declared;
  v

let scope g f =
  let next = g.next and declared = g.declared in
  g.declared <- [];
  f ();
  List.iter (Hashtbl.remove g.vars) g.declared;
  g.declared <- declared;
  Array.fill g.locals next (Array.length g.locals - next) Top;
  g.next <- next

(* ------------------------------------------------------------------ attribution *)

type call_kind = Static | Virtual | Special | Interface

type texp = { d : desc; t : ty; l : int }

and desc =
  | T_lit of lit
  | T_local of var
  | T_static of string * string
  | T_field of texp * string * string
  | T_length of texp
  | T_elem of texp * texp
  | T_call of call_kind * string * string * string * texp option * texp list
  | T_new of string * string * texp list
  | T_new_array of ty * texp
  | T_array of ty * texp list
  | T_convert of texp
  | T_check of texp
  | T_instanceof of texp * ty * (var * var option) option (* the binding, and a temporary for the value *)
  | T_neg of texp
  | T_not of texp
  | T_bnot of texp
  | T_binary of string * texp * texp
  | T_compare of string * texp * texp
  | T_and of texp * texp
  | T_or of texp * texp
  | T_cond of texp * texp * texp
  | T_assign of texp * texp
  | T_incr of var * int * bool
  | T_lambda of { iface : string; sam : string; sam_desc : string; impl : string; impl_desc : string; captures : var list }

let resolve_simple (c : unit_class) name =
  let rec nested (c : unit_class) =
    let n = c.this.cname ^ "$" ^ name in
    if c.this.cname = name then Some name
    else if Hashtbl.mem classes n then Some n
    else Option.bind c.outer nested
  in
  match nested c with
  | Some n -> Some n
  | None -> (
      match Hashtbl.find_opt simple_names name with
      | Some r -> r
      | None ->
          let r =
            List.find_map
              (fun pkg -> let n = pkg ^ name in if find_class n <> None then Some n else None)
              [ "org/ocaml4j/core/compiled/"; "org/ocaml4j/core/"; "java/lang/"; "" ]
          in
          (* another unit's class: its members follow from their names *)
          let r =
            match r with
            | None when String.length name > 2 && String.sub name 0 2 = "M_" -> Some name
            | r -> r
          in
          Hashtbl.replace simple_names name r;
          r)

(* The class a dotted name denotes. *)
let resolve_name c = function
  | [] -> None
  | first :: rest as all ->
      let rec nested cls = function
        | [] -> Some cls
        | n :: rest -> let n = cls ^ "$" ^ n in if find_class n <> None then nested n rest else None
      in
      let rec package prefix = function
        | [] -> None
        | n :: rest ->
            let q = prefix ^ n in
            if find_class q <> None then nested q rest else package (q ^ "/") rest
      in
      (match resolve_simple c first with
       | Some cls -> nested cls rest
       | None -> if rest = [] then None else package "" all)

let resolve_type c ((name, dims) : tname) =
  let base =
    match name with
    | [ n ] when primitive n <> None -> Option.get (primitive n)
    | _ -> (
        match resolve_name c name with
        | Some cls -> Class cls
        | None -> fail "unknown class %s" (String.concat "." name))
  in
  let rec arrays t n = if n = 0 then t else arrays (Array t) (n - 1) in
  arrays base dims

let rec find_field cls name =
  match find_class cls with
  | None -> None
  | Some c -> (
      match Hashtbl.find_opt c.fields name with
      | Some (t, flags) -> Some (cls, t, flags)
      | None -> if c.super = "" then None else find_field c.super name)

let find_methods cls name =
  let rec go cls acc =
    match find_class cls with
    | None -> acc
    | Some c ->
        let own =
          List.filter (fun m -> not (List.exists (fun m' -> m'.desc = m.desc) acc)) (Hashtbl.find_all c.methods name)
        in
        let acc = acc @ own in
        let acc = if c.super = "" || name = "<init>" then acc else go c.super acc in
        if name = "<init>" then acc else List.fold_left (fun acc i -> go i acc) acc c.interfaces
  in
  go cls []

let is_other_unit cls = find_class cls = None

let int_lit n = { d = T_lit (L_int n); t = Int; l = 0 }

let to_int32 n = Int32.to_int (Int32.of_int n)

(* A primitive conversion, folded on literals. *)
let convert e t =
  if e.t = t then e
  else
    let lit l = { e with d = T_lit l; t } in
    let of_int64 n =
      match t with
      | Int -> Some (L_int (Int32.to_int (Int64.to_int32 n)))
      | Long -> Some (L_long n)
      | Double -> Some (L_double (Int64.to_float n))
      | Byte -> Some (L_int (((Int64.to_int n land 0xff) lxor 0x80) - 0x80))
      | _ -> None
    in
    let folded =
      match e.d with
      | T_lit (L_int n) -> of_int64 (Int64.of_int n)
      | T_lit (L_long n) -> of_int64 n
      | _ -> None
    in
    match folded with Some l -> lit l | None -> { e with d = T_convert e; t }

let unbox e =
  match e.t, unboxed e.t with
  | Class c, Some p ->
      let name =
        match p with
        | Bool -> "booleanValue" | Byte -> "byteValue" | Short -> "shortValue" | Char -> "charValue"
        | Int -> "intValue" | Long -> "longValue" | Float -> "floatValue" | _ -> "doubleValue"
      in
      { e with d = T_call (Virtual, c, name, method_descriptor [] p, Some e, []); t = p }
  | _, Some _ -> e
  | t, None -> fail "line %d: %s is not a number" e.l (java_type t)

let box e =
  let c = box_class e.t in
  { e with d = T_call (Static, c, "valueOf", method_descriptor [ e.t ] (Class c), None, [ e ]); t = Class c }

(* Assignment conversion. *)
let rec coerce e t =
  if e.t = t then e
  else
    match is_primitive e.t, is_primitive t with
    | true, true ->
        if widens e.t t then convert e t
        else (
          match e.d, t with
          | T_lit (L_int _), (Byte | Short | Char) -> convert e t
          | _ -> fail "line %d: %s where %s is expected" e.l (java_type e.t) (java_type t))
    | true, false -> coerce (box e) t
    | false, true -> convert (unbox e) t
    | false, false ->
        if subtype e.t t then e else fail "line %d: %s where %s is expected" e.l (java_type e.t) (java_type t)

let cast e t =
  match is_primitive e.t, is_primitive t with
  | true, true -> convert e t
  | true, false -> { (coerce e t) with t }
  | false, true ->
      let b = match unboxed e.t with Some _ -> e | None -> { e with d = T_check e; t = Class (box_class t) } in
      convert (unbox b) t
  | false, false -> if subtype e.t t then { e with t } else { e with d = T_check e; t }

let promote a b =
  let a = unbox a and b = unbox b in
  let t =
    if a.t = Double || b.t = Double then Double
    else if a.t = Float || b.t = Float then Float
    else if a.t = Long || b.t = Long then Long
    else if a.t = Bool && b.t = Bool then Bool
    else Int
  in
  (convert a t, convert b t, t)

let lub a b =
  match a, b with
  | a, b when a = b -> a
  | Null, t | t, Null -> t
  | Class a, Class b ->
      if subclass a b then Class b
      else if subclass b a then Class a
      else let sb = supers b in Class (List.find (fun c -> List.mem c sb) (supers a))
  | _ -> Class object_

(* The applicable method most specific for the arguments, and the arguments converted to its
   parameters: without boxing if possible, then with, then with variable arity. *)
let select what methods (args : texp list) =
  let n = List.length args in
  let fits boxing a p =
    match is_primitive a.t, is_primitive p with
    | true, true -> widens a.t p
    | false, false -> subtype a.t p
    | true, false -> boxing && subtype (Class (box_class a.t)) p
    | false, true -> boxing && (match unboxed a.t with Some t -> widens t p | None -> false)
  in
  let applicable boxing = List.filter (fun m -> List.length m.params = n && List.for_all2 (fits boxing) args m.params) methods in
  let most_specific = function
    | [ m ] -> m
    | ms -> (
        let specific m m' = List.for_all2 (fun a b -> if is_primitive a && is_primitive b then widens a b else subtype a b) m.params m'.params in
        match List.filter (fun m -> List.for_all (specific m) ms) ms with
        | m :: _ -> m
        | [] -> fail "ambiguous call of %s" what)
  in
  let fixed ms = let m = most_specific ms in (m, List.map2 coerce args m.params) in
  match applicable false with
  | _ :: _ as ms -> fixed ms
  | [] -> (
      match applicable true with
      | _ :: _ as ms -> fixed ms
      | [] -> (
          let split m =
            match List.rev m.params with
            | Array t :: fixed when m.mflags land acc_varargs <> 0 && n >= List.length fixed -> Some (List.rev fixed, t)
            | _ -> None
          in
          let expand m =
            match split m with
            | None -> None
            | Some (first, t) ->
                let k = List.length first in
                if List.for_all2 (fits true) args (first @ List.init (n - k) (fun _ -> t)) then Some (m, first, t) else None
          in
          match List.filter_map expand methods with
          | [ (m, first, t) ] ->
              let k = List.length first in
              let rest = List.map (fun a -> coerce a t) (List.filteri (fun i _ -> i >= k) args) in
              let l = match args with a :: _ -> a.l | [] -> 0 in
              (m, List.map2 coerce (List.filteri (fun i _ -> i < k) args) first @ [ { d = T_array (t, rest); t = Array t; l } ])
          | [] ->
              fail "no method %s(%s)" what (String.concat ", " (List.map (fun a -> java_type a.t) args))
          | _ -> fail "ambiguous call of %s" what))

let fold_binary o a b =
  match a.d, b.d with
  | T_lit (L_long x), T_lit (L_long y) -> (
      let open Int64 in
      match o with
      | "+" -> Some (L_long (add x y)) | "-" -> Some (L_long (sub x y)) | "*" -> Some (L_long (mul x y))
      | "&" -> Some (L_long (logand x y)) | "|" -> Some (L_long (logor x y)) | "^" -> Some (L_long (logxor x y))
      | "/" when y <> 0L -> Some (L_long (if y = -1L then neg x else div x y))
      | "%" when y <> 0L -> Some (L_long (if y = -1L then 0L else rem x y))
      | _ -> None)
  | T_lit (L_int x), T_lit (L_int y) -> (
      let int n = Some (L_int (to_int32 n)) in
      match o with
      | "+" -> int (x + y) | "-" -> int (x - y) | "*" -> int (x * y)
      | "&" -> int (x land y) | "|" -> int (x lor y) | "^" -> int (x lxor y)
      | _ -> None)
  | _ -> None

let fold_shift o a n =
  match a.d, n.d with
  | T_lit (L_long x), T_lit (L_int n) ->
      let n = n land 63 in
      Some (L_long (match o with "<<" -> Int64.shift_left x n | ">>" -> Int64.shift_right x n | _ -> Int64.shift_right_logical x n))
  | T_lit (L_int x), T_lit (L_int n) ->
      let n = n land 31 in
      let x32 = Int32.of_int x in
      Some (L_int (Int32.to_int (match o with "<<" -> Int32.shift_left x32 n | ">>" -> Int32.shift_right x32 n | _ -> Int32.shift_right_logical x32 n)))
  | _ -> None

let fold_compare o a b =
  let holds c = match o with "==" -> c = 0 | "!=" -> c <> 0 | "<" -> c < 0 | "<=" -> c <= 0 | ">" -> c > 0 | _ -> c >= 0 in
  match a.d, b.d with
  | T_lit (L_long x), T_lit (L_long y) -> Some (L_bool (holds (Int64.compare x y)))
  | T_lit (L_int x), T_lit (L_int y) -> Some (L_bool (holds (Int.compare x y)))
  | _ -> None

(* The outer method's variables a lambda's body mentions, in order. *)
let captured g body =
  let found = ref [] in
  let rec go e =
    match e.e with
    | E_name n -> if (match Hashtbl.find_opt g.vars n with Some v -> v.value = None | None -> false) && not (List.mem n !found) then found := n :: !found
    | E_lit _ | E_lambda _ -> ()
    | E_field (a, _) | E_cast (_, a) | E_instanceof (a, _, _) | E_neg a | E_not a | E_bnot a | E_new_array (_, a) -> go a
    | E_call (r, _, xs) -> Option.iter go r; List.iter go xs
    | E_super xs | E_new (_, xs, _) | E_array (_, xs) -> List.iter go xs
    | E_index (a, b) | E_binary (_, a, b) -> go a; go b
    | E_cond (a, b, c) -> go a; go b; go c
    | E_assign _ | E_incr _ -> fail "an assignment in a lambda"
  in
  go body;
  List.rev !found

let this_exp (g : gen) line =
  if not g.instance then fail "this in the static method %s" g.mname;
  { d = T_local { slot = 0; vty = Class g.cls.this.cname; value = None }; t = Class g.cls.this.cname; l = line }

(* The generators attribution needs: a lambda's method, an anonymous class. *)
let gen_lambda : (gen -> expr -> ty -> string list -> string * string) ref = ref (fun _ _ _ _ -> assert false)
let gen_anonymous : (unit_class -> string -> member list -> int -> string) ref = ref (fun _ _ _ _ -> assert false)

let rec attr ?expected g (x : expr) : texp =
  let l = x.line in
  let mk d t = { d; t; l } in
  match x.e with
  | E_lit lit ->
      mk (T_lit lit)
        (match lit with
         | L_int _ -> Int | L_long _ -> Long | L_double _ -> Double | L_bool _ -> Bool
         | L_string _ -> Class "java/lang/String" | L_class _ -> Class "java/lang/Class" | L_null -> Null)
  | E_name "this" -> this_exp g l
  | E_name n -> (
      match attr_variable g l n with Some e -> e | None -> fail "line %d: unknown name %s" l n)
  | E_field (o, n) -> (
      match as_type g o with
      | Some cls when n = "class" -> mk (T_lit (L_class cls)) (Class "java/lang/Class")
      | Some cls -> (
          match find_field cls n with
          | Some (owner, t, _) -> (
              match Option.bind (find_class owner) (fun c -> Hashtbl.find_opt c.constants n) with
              | Some lit -> mk (T_lit lit) t
              | None -> mk (T_static (owner, n)) t)
          | None when is_other_unit cls ->
              mk (T_static (cls, n)) (Class (if String.length n > 2 && String.sub n 0 2 = "C_" then code else object_))
          | None -> fail "line %d: no field %s.%s" l cls n)
      | None -> (
          let o = attr g o in
          match o.t with
          | Array _ when n = "length" -> mk (T_length o) Int
          | Class c -> (
              match find_field c n with
              | Some (_, t, _) -> mk (T_field (o, c, n)) t
              | None -> fail "line %d: no field %s in %s" l n c)
          | t -> fail "line %d: field %s of %s" l n (java_type t)))
  | E_call (None, n, args) ->
      let rec lookup (c : unit_class) =
        match find_methods c.this.cname n with
        | [] -> ( match c.outer with Some o -> lookup o | None -> fail "line %d: unknown method %s" l n)
        | ms -> (c.this.cname, ms)
      in
      let owner, ms = lookup g.cls in
      let m, args = select_call g n ms args in
      if m.mflags land acc_static <> 0 then mk (T_call (Static, owner, n, m.desc, None, args)) m.ret
      else mk (T_call (Virtual, owner, n, m.desc, Some (this_exp g l), args)) m.ret
  | E_call (Some o, n, args) -> (
      match as_type g o with
      | Some cls when is_other_unit cls ->
          (* another unit's function: references in and out; its init() returns nothing *)
          let args = List.map (attr g) args in
          let params, ret =
            match Hashtbl.find_opt unit_methods (cls, n) with
            | Some (params, _) when List.length params <> List.length args -> fail "line %d: arguments of %s.%s" l cls n
            | Some types -> types
            | None -> (List.map (fun _ -> Class object_) args, if n = "init" && args = [] then Void else Class object_)
          in
          mk (T_call (Static, cls, n, method_descriptor params ret, None, List.map2 coerce args params)) ret
      | Some cls ->
          let ms = List.filter (fun m -> m.mflags land acc_static <> 0) (find_methods cls n) in
          let m, args = select_call g (cls ^ "." ^ n) ms args in
          mk (T_call (Static, cls, n, m.desc, None, args)) m.ret
      | None -> (
          let o = attr g o in
          match o.t with
          | Class "java/lang/invoke/MethodHandle" when n = "invokeExact" || n = "invoke" ->
              (* signature polymorphic; the generator only casts the result to Object *)
              let args = List.map (attr g) args in
              mk (T_call (Virtual, "java/lang/invoke/MethodHandle", n,
                          method_descriptor (List.map (fun a -> a.t) args) (Class object_), Some o, args))
                (Class object_)
          | Class c ->
              let m, args = select_call g (c ^ "." ^ n) (find_methods c n) args in
              let interface = match find_class c with Some s -> s.cflags land acc_interface <> 0 | None -> false in
              (* as javac: the receiver's class, but Object for Object's own methods *)
              let owner = if m.owner = object_ then object_ else c in
              mk (T_call ((if interface && owner = c then Interface else Virtual), owner, n, m.desc, Some o, args)) m.ret
          | t -> fail "line %d: method %s of %s" l n (java_type t)))
  | E_super args ->
      let super = g.cls.this.super in
      let m, args = select_call g (super ^ "()") (find_methods super "<init>") args in
      mk (T_call (Special, super, "<init>", m.desc, Some (this_exp g l), args)) Void
  | E_new (t, args, body) -> (
      match resolve_type g.cls t with
      | Class c ->
          let m, args = select_call g ("new " ^ c) (find_methods c "<init>") args in
          let cls = match body with None -> c | Some members -> !gen_anonymous g.cls c members l in
          mk (T_new (cls, m.desc, args)) (Class cls)
      | _ -> fail "line %d: new of a primitive type" l)
  | E_new_array (t, n) ->
      let t = resolve_type g.cls t in
      mk (T_new_array (t, coerce (attr g n) Int)) (Array t)
  | E_array (t, xs) ->
      let t = resolve_type g.cls t in
      mk (T_array (t, List.map (fun x -> coerce (attr g x) t) xs)) (Array t)
  | E_index (a, i) -> (
      let a = attr g a in
      let i = coerce (attr g i) Int in
      match a.t with Array t -> mk (T_elem (a, i)) t | t -> fail "line %d: indexing %s" l (java_type t))
  | E_cast (t, e) -> cast (attr g e) (resolve_type g.cls t)
  | E_instanceof (e, t, b) ->
      let variable = match e.e with E_name _ -> true | _ -> false in
      let e = attr g e in
      let t = resolve_type g.cls t in
      let b =
        Option.map
          (fun n ->
            let v = declare g n t in
            (v, match e.d with T_local _ when variable -> None | _ -> Some (allocate g e.t)))
          b
      in
      mk (T_instanceof (e, t, b)) Bool
  | E_neg e -> (
      let e = unbox (attr g e) in
      let e = if widens e.t Int then convert e Int else e in
      match e.d with
      | T_lit (L_int n) -> mk (T_lit (L_int (to_int32 (-n)))) Int
      | T_lit (L_long n) -> mk (T_lit (L_long (Int64.neg n))) Long
      | T_lit (L_double f) -> mk (T_lit (L_double (-.f))) Double
      | _ -> mk (T_neg e) e.t)
  | E_not e -> (
      let e = coerce (attr g e) Bool in
      match e.d with T_lit (L_bool b) -> mk (T_lit (L_bool (not b))) Bool | _ -> mk (T_not e) Bool)
  | E_bnot e ->
      let e = unbox (attr g e) in
      let e = if widens e.t Int then convert e Int else e in
      mk (T_bnot e) e.t
  | E_binary ("&&", a, b) ->
      let a = coerce (attr g a) Bool in
      mk (T_and (a, coerce (attr g b) Bool)) Bool
  | E_binary ("||", a, b) ->
      let a = coerce (attr g a) Bool in
      mk (T_or (a, coerce (attr g b) Bool)) Bool
  | E_binary ((("<<" | ">>" | ">>>") as o), a, b) -> (
      let a = unbox (attr g a) in
      let a = if widens a.t Int then convert a Int else a in
      let b = convert (unbox (attr g b)) Int in
      match fold_shift o a b with Some lit -> mk (T_lit lit) a.t | None -> mk (T_binary (o, a, b)) a.t)
  | E_binary ((("==" | "!=") as o), a, b) ->
      let a = attr g a in
      let b = attr g b in
      if is_primitive a.t || is_primitive b.t then compare l o a b else mk (T_compare (o, a, b)) Bool
  | E_binary ((("<" | "<=" | ">" | ">=") as o), a, b) ->
      let a = attr g a in
      compare l o a (attr g b)
  | E_binary (o, a, b) -> (
      let a = attr g a in
      let a, b, t = promote a (attr g b) in
      if t = Bool && not (List.mem o [ "&"; "|"; "^" ]) then fail "line %d: %s on booleans" l o;
      match fold_binary o a b with Some lit -> mk (T_lit lit) t | None -> mk (T_binary (o, a, b)) t)
  | E_cond (c, a, b) -> (
      let c = coerce (attr g c) Bool in
      let a = attr ?expected g a in
      let b = attr ?expected g b in
      let cond a b t =
        match c.d with T_lit (L_bool v) -> if v then a else b | _ -> mk (T_cond (c, a, b)) t
      in
      match is_primitive a.t, is_primitive b.t with
      | true, true -> let a, b, t = promote a b in cond a b t
      | (true, false | false, true) when unboxed a.t <> None && unboxed b.t <> None ->
          let a, b, t = promote a b in
          cond a b t
      | _ ->
          let boxed e = if is_primitive e.t then box e else e in
          let a = boxed a and b = boxed b in
          cond a b (lub a.t b.t))
  | E_assign (target, v) -> (
      let target = attr g target in
      match target.d with
      | T_local _ | T_static _ | T_field _ | T_elem _ ->
          mk (T_assign (target, coerce (attr ~expected:target.t g v) target.t)) target.t
      | _ -> fail "line %d: assignment to an expression" l)
  | E_incr { target; by; prefix } -> (
      let target = attr g target in
      match target.d, target.t with
      | T_local v, (Int | Long) -> mk (T_incr (v, by, prefix)) target.t
      | _ -> fail "line %d: ++ or -- on something else than an int or long variable" l)
  | E_lambda body -> (
      match expected with
      | Some (Class iface) -> attr_lambda g l iface body
      | _ -> fail "line %d: a lambda that is not an argument" l)

and compare l o a b =
  let a, b, _ = promote a b in
  match fold_compare o a b with
  | Some lit -> { d = T_lit lit; t = Bool; l }
  | None -> { d = T_compare (o, a, b); t = Bool; l }

(* [select] for arguments as written. A lambda fits any reference parameter, which types it. *)
and select_call g what methods (args : expr list) =
  let is_lambda (a : expr) = match a.e with E_lambda _ -> true | _ -> false in
  let typed = List.map (fun (a : expr) -> if is_lambda a then { d = T_lit L_null; t = Null; l = a.line } else attr g a) args in
  let m, converted = select what methods typed in
  if not (List.exists is_lambda args) then (m, converted)
  else if List.length m.params <> List.length args then fail "a lambda in a call with variable arity: %s" what
  else
    (m, List.map2 (fun (a, e) t -> if is_lambda a then attr ~expected:t g a else e) (List.combine args converted) m.params)

and attr_lambda g l iface body =
  let abstract =
    match find_class iface with
    | Some c when c.cflags land acc_interface <> 0 ->
        Hashtbl.fold (fun _ (m : method_sig) ms -> if m.mflags land acc_abstract <> 0 then m :: ms else ms) c.methods []
    | _ -> []
  in
  match abstract with
  | [ { params = []; mname = sam; desc = sam_desc; ret; _ } ] ->
      let names = captured g body in
      let impl, impl_desc = !gen_lambda g body ret names in
      let captures = List.map (Hashtbl.find g.vars) names in
      { d = T_lambda { iface; sam; sam_desc; impl; impl_desc; captures }; t = Class iface; l }
  | _ -> fail "line %d: %s is not an interface for a lambda without parameters" l iface

(* A local variable, or a field of the class or of one it is nested in. *)
and attr_variable g l n =
  match Hashtbl.find_opt g.vars n with
  | Some { value = Some lit; vty; _ } -> Some { d = T_lit lit; t = vty; l }
  | Some v -> Some { d = T_local v; t = v.vty; l }
  | None ->
      let rec lookup (c : unit_class) =
        match find_field c.this.cname n with
        | Some (_, t, flags) ->
            if flags land acc_static <> 0 then Some { d = T_static (c.this.cname, n); t; l }
            else Some { d = T_field (this_exp g l, c.this.cname, n); t; l }
        | None -> Option.bind c.outer lookup
      in
      lookup g.cls

(* The class an expression names, if it is not a value. *)
and as_type g (x : expr) =
  let rec path x acc =
    match x.e with
    | E_name n -> Some (n :: acc)
    | E_field (o, n) -> path o (n :: acc)
    | _ -> None
  in
  match path x [] with
  | Some (("this" | "super") :: _) | None -> None
  | Some [] -> None
  | Some (first :: _ as names) -> if attr_variable g x.line first <> None then None else resolve_name g.cls names

(* ------------------------------------------------------------------ instructions *)

let slot_op g wide_op short slot =
  if slot < 4 then op g (short + slot)
  else if slot < 256 then begin op g wide_op; arg1 g slot end
  else begin op g 0xc4; arg1 g wide_op; arg2 g slot end

(* 0 int, 1 long, 2 float, 3 double, 4 reference *)
let kind t = match vt_of t with I -> 0 | L -> 1 | F -> 2 | D -> 3 | _ -> 4

let load g (v : var) =
  let k = kind v.vty in
  slot_op g (0x15 + k) (0x1a + (4 * k)) v.slot;
  push g (vt_of v.vty)

let store g (v : var) =
  let k = kind v.vty in
  slot_op g (0x36 + k) (0x3b + (4 * k)) v.slot;
  pop g;
  if g.alive then g.locals.(v.slot) <- vt_of v.vty

let gen_int g n =
  if n >= -1 && n <= 5 then op g (3 + n)
  else if n >= -128 && n < 128 then begin op g 0x10; arg1 g n end
  else if n >= -32768 && n < 32768 then begin op g 0x11; arg2 g n end
  else if g.alive then begin
    let i = constant g.cls.pool (C_int n) in
    if i < 256 then begin op g 0x12; arg1 g i end else begin op g 0x13; arg2 g i end
  end;
  push g I

let gen_lit g t = function
  | L_int n -> gen_int g n
  | L_bool b -> gen_int g (Bool.to_int b)
  | L_long n ->
      if n = 0L then op g 9 else if n = 1L then op g 10 else op_const g 0x14 (C_long n);
      push g L
  | L_double f ->
      let bits = Int64.bits_of_float f in
      if bits = 0L then op g 14 else if f = 1. then op g 15 else op_const g 0x14 (C_double bits);
      push g D
  | L_string s ->
      if g.alive then begin
        let i = constant g.cls.pool (C_string s) in
        if i < 256 then begin op g 0x12; arg1 g i end else begin op g 0x13; arg2 g i end
      end;
      push g (O "java/lang/String")
  | L_class c -> op_const g 0x13 (C_class c); push g (O "java/lang/Class")
  | L_null ->
      op g 1;
      push g (match t with Class _ | Array _ -> vt_of t | _ -> N)

let elem_index = function
  | Int -> 0 | Long -> 1 | Float -> 2 | Double -> 3
  | Class _ | Array _ | Null -> 4
  | Byte | Bool -> 5 | Char -> 6 | Short -> 7
  | Void -> fail "an array of void"

(* The class operand for a reference type. *)
let class_operand = function Class c -> c | Array _ as t -> descriptor t | t -> fail "%s is not a class" (java_type t)

let field_ref g owner name t = ignore g; C_field (owner, name, descriptor t)

let gen_convert g from to_ =
  let wide t = match t with Bool | Byte | Short | Char -> Int | t -> t in
  let a = wide from and b = wide to_ in
  if a <> b then begin
    op g
      (match a, b with
       | Int, Long -> 0x85 | Int, Float -> 0x86 | Int, Double -> 0x87
       | Long, Int -> 0x88 | Long, Float -> 0x89 | Long, Double -> 0x8a
       | Float, Int -> 0x8b | Float, Long -> 0x8c | Float, Double -> 0x8d
       | Double, Int -> 0x8e | Double, Long -> 0x8f | Double, Float -> 0x90
       | _ -> fail "conversion of %s to %s" (java_type from) (java_type to_));
    pop g;
    push g (vt_of b)
  end;
  match to_ with
  | Byte -> op g 0x91
  | Char -> op g 0x92
  | Short -> if from <> Byte then op g 0x93
  | _ -> ()

let gen_invoke g kind owner name desc ~receiver ~args ret =
  (match kind with
   | Static -> op_const g 0xb8 (C_method (owner, name, desc))
   | Special -> op_const g 0xb7 (C_method (owner, name, desc))
   | Virtual -> op_const g 0xb6 (C_method (owner, name, desc))
   | Interface ->
       let slots = List.fold_left (fun n a -> n + size (vt_of a.t)) 1 args in
       op_const g 0xb9 (C_interface_method (owner, name, desc));
       arg1 g slots;
       arg1 g 0);
  drop g (List.length args);
  if receiver then pop g;
  if ret <> Void then push g (vt_of ret)

let rec gen_expr g (e : texp) =
  match e.d with
  | T_lit l -> gen_lit g e.t l
  | T_local v -> load g v
  | T_static (owner, n) -> op_const g 0xb2 (field_ref g owner n e.t); push g (vt_of e.t)
  | T_field (o, owner, n) ->
      gen_expr g o;
      op_const g 0xb4 (field_ref g owner n e.t);
      pop g;
      push g (vt_of e.t)
  | T_length a -> gen_expr g a; op g 0xbe; pop g; push g I
  | T_elem (a, i) ->
      gen_expr g a;
      gen_expr g i;
      op g (0x2e + elem_index e.t);
      drop g 2;
      push g (vt_of e.t)
  | T_call (kind, owner, n, desc, receiver, args) ->
      Option.iter (gen_expr g) receiver;
      List.iter (gen_expr g) args;
      stat_begin g e.l;
      gen_invoke g kind owner n desc ~receiver:(receiver <> None) ~args e.t;
      if kind = Special && g.alive then g.locals.(0) <- O g.cls.this.cname
  | T_new (cls, desc, args) ->
      bind g;
      let at = pos g in
      op_const g 0xbb (C_class cls);
      push g (Uninit at);
      op g 0x59;
      push g (Uninit at);
      List.iter (gen_expr g) args;
      op_const g 0xb7 (C_method (cls, "<init>", desc));
      drop g (List.length args + 2);
      push g (O cls)
  | T_new_array (t, n) ->
      gen_expr g n;
      gen_new_array g t
  | T_array (t, xs) ->
      gen_int g (List.length xs);
      gen_new_array g t;
      List.iteri
        (fun i x ->
          op g 0x59;
          push g (O (descriptor e.t));
          gen_int g i;
          gen_expr g x;
          op g (0x4f + elem_index t);
          drop g 3)
        xs
  | T_convert x -> gen_expr g x; gen_convert g x.t e.t
  | T_check x ->
      gen_expr g x;
      op_const g 0xc0 (C_class (class_operand e.t));
      pop g;
      push g (vt_of e.t)
  | T_instanceof (x, t, None) ->
      gen_expr g x;
      op_const g 0xc1 (C_class (class_operand t));
      pop g;
      push g I
  | T_neg x ->
      gen_expr g x;
      op g (0x74 + kind x.t)
  | T_bnot x ->
      gen_expr g x;
      if e.t = Long then begin op_const g 0x14 (C_long (-1L)); push g L; op g 0x83 end
      else begin gen_int g (-1); op g 0x82 end;
      pop g
  | T_binary (o, a, b) ->
      gen_expr g a;
      gen_expr g b;
      let k = kind a.t in
      op g
        (match o with
         | "+" -> 0x60 + k | "-" -> 0x64 + k | "*" -> 0x68 + k | "/" -> 0x6c + k | "%" -> 0x70 + k
         | "<<" -> 0x78 + k | ">>" -> 0x7a + k | ">>>" -> 0x7c + k
         | "&" -> 0x7e + k | "|" -> 0x80 + k | "^" -> 0x82 + k
         | _ -> fail "operator %s" o);
      drop g 2;
      push g (vt_of e.t)
  | T_not _ | T_and _ | T_or _ | T_compare _ | T_instanceof _ ->
      let other = label () and done_ = label () in
      gen_branch g e false other;
      op g 4;
      push g I;
      goto g done_;
      pop g;
      mark g other;
      op g 3;
      push g I;
      mark g done_
  | T_cond (c, a, b) ->
      let other = label () and done_ = label () in
      stat_begin g c.l;
      gen_branch g c false other;
      stat_begin g a.l;
      gen_as g a e.t;
      goto g done_;
      pop g;
      mark g other;
      stat_begin g b.l;
      gen_as g b e.t;
      mark g done_
  | T_assign (target, v) ->
      let v_type = vt_of target.t in
      let dup below =
        (* the value, kept under the operands below it *)
        op g ((if size v_type = 2 then 0x5c else 0x59) + below);
        push g v_type
      in
      gen_assign g target v ~keep:dup
  | T_incr (v, by, prefix) ->
      if not prefix then load g v;
      gen_incr g v by;
      if prefix then load g v
  | T_lambda { iface; sam; sam_desc; impl; impl_desc; captures } ->
      List.iter (load g) captures;
      if g.alive then begin
        let pool = g.cls.pool in
        let metafactory =
          C_method
            ( "java/lang/invoke/LambdaMetafactory", "metafactory",
              "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodHandle;Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/CallSite;" )
        in
        let row =
          let handle = constant pool (C_handle (6, metafactory)) in
          let t = constant pool (C_method_type sam_desc) in
          let body = constant pool (C_handle (6, C_method (g.cls.this.cname, impl, impl_desc))) in
          buffer (fun b -> u2 b handle; u2 b 3; u2 b t; u2 b body; u2 b t)
        in
        let index = List.length g.cls.bootstraps in
        g.cls.bootstraps <- row :: g.cls.bootstraps;
        op_const g 0xba (C_indy (index, sam, method_descriptor (List.map (fun v -> v.vty) captures) (Class iface)));
        arg2 g 0
      end;
      drop g (List.length captures);
      push g (O iface)

(* e, typed as t on the stack (a join's type) *)
and gen_as g e t =
  gen_expr g e;
  match vt_of t with O _ as v when g.stack <> [] -> pop g; push g v | _ -> ()

and gen_new_array g t =
  (match t with
   | Class _ | Array _ -> op_const g 0xbd (C_class (class_operand t))
   | _ ->
       op g 0xbc;
       arg1 g
         (match t with
          | Bool -> 4 | Char -> 5 | Float -> 6 | Double -> 7 | Byte -> 8 | Short -> 9 | Int -> 10 | Long -> 11
          | _ -> fail "an array of %s" (java_type t)));
  pop g;
  push g (O (descriptor (Array t)))

and gen_incr g (v : var) by =
  if v.vty = Int then begin
    if v.slot < 256 then begin op g 0x84; arg1 g v.slot; arg1 g by end
    else begin op g 0xc4; arg1 g 0x84; arg2 g v.slot; arg2 g by end
  end
  else begin
    load g v;
    op g 10;
    push g L;
    op g (if by > 0 then 0x61 else 0x65);
    pop g;
    store g v
  end

and gen_assign g target v ~keep =
  match target.d with
  | T_local var -> gen_expr g v; keep 0; store g var
  | T_static (owner, n) ->
      gen_expr g v;
      keep 0;
      op_const g 0xb3 (field_ref g owner n target.t);
      pop g
  | T_field (o, owner, n) ->
      gen_expr g o;
      gen_expr g v;
      keep 1;
      op_const g 0xb5 (field_ref g owner n target.t);
      drop g 2
  | T_elem (a, i) ->
      gen_expr g a;
      gen_expr g i;
      gen_expr g v;
      keep 2;
      op g (0x4f + elem_index target.t);
      drop g 3
  | _ -> fail "assignment to an expression"

(* Jumps to l if e is [sense]; goes on otherwise. *)
and gen_branch g (e : texp) sense l =
  match e.d with
  | T_lit (L_bool b) -> if b = sense then goto g l
  | T_not e -> gen_branch g e (not sense) l
  | T_and (a, b) ->
      if sense then begin
        let skip = label () in
        gen_branch g a false skip;
        gen_branch g b true l;
        mark g skip
      end
      else begin gen_branch g a false l; gen_branch g b false l end
  | T_or (a, b) ->
      if sense then begin gen_branch g a true l; gen_branch g b true l end
      else begin
        let skip = label () in
        gen_branch g a true skip;
        gen_branch g b false l;
        mark g skip
      end
  | T_cond (c, a, b) ->
      let other = label () and done_ = label () in
      stat_begin g c.l;
      gen_branch g c false other;
      stat_begin g a.l;
      gen_branch g a sense l;
      goto g done_;
      mark g other;
      stat_begin g b.l;
      gen_branch g b sense l;
      mark g done_
  | T_compare (o, a, b) -> (
      gen_expr g a;
      (* eq ne lt ge gt le, in the order of the opcodes *)
      let index = match o with "==" -> 0 | "!=" -> 1 | "<" -> 2 | ">=" -> 3 | ">" -> 4 | _ -> 5 in
      let index = if sense then index else index lxor 1 in
      match kind a.t, b.d with
      | 4, T_lit L_null -> pop g; jump g (0xc6 + index) l
      | 4, _ -> gen_expr g b; drop g 2; jump g (0xa5 + index) l
      | 0, T_lit (L_int 0 | L_bool false) -> pop g; jump g (0x99 + index) l
      | 0, _ -> gen_expr g b; drop g 2; jump g (0x9f + index) l
      | k, _ ->
          gen_expr g b;
          drop g 2;
          (* a NaN makes every comparison but != false *)
          let less = o = "<" || o = "<=" in
          op g (match k with 1 -> 0x94 | 2 -> if less then 0x96 else 0x95 | _ -> if less then 0x98 else 0x97);
          push g I;
          pop g;
          jump g (0x99 + index) l)
  | T_instanceof (x, t, Some (v, temporary)) ->
      gen_expr g x;
      let again =
        match temporary, x.d with
        | Some t, _ -> store g t; load g t; t
        | None, T_local x -> x
        | _ -> assert false
      in
      op_const g 0xc1 (C_class (class_operand t));
      pop g;
      push g I;
      pop g;
      let bind () =
        load g again;
        if not (subtype again.vty t) then op_const g 0xc0 (C_class (class_operand t));
        pop g;
        push g (vt_of t);
        store g v
      in
      if sense then begin
        let skip = label () in
        jump g 0x99 skip;
        bind ();
        goto g l;
        mark g skip
      end
      else begin jump g 0x99 l; bind () end
  | _ -> gen_expr g e; pop g; jump g (if sense then 0x9a else 0x99) l

let gen_effect g (e : texp) =
  match e.d with
  | T_assign (target, v) -> gen_assign g target v ~keep:ignore
  | T_incr (v, by, _) -> gen_incr g v by
  | _ ->
      gen_expr g e;
      if e.t <> Void then begin
        op g (if size (vt_of e.t) = 2 then 0x58 else 0x57);
        pop g
      end

(* ------------------------------------------------------------------ statements *)

(* Whether an initializer could be constant: attribution declares no pattern variables in it. *)
let rec constant_shape g (e : expr) =
  match e.e with
  | E_lit _ -> true
  | E_name n -> (match Hashtbl.find_opt g.vars n with Some v -> v.value <> None | None -> false)
  | E_neg a | E_not a | E_bnot a | E_cast (_, a) -> constant_shape g a
  | E_binary (_, a, b) -> constant_shape g a && constant_shape g b
  | E_cond (a, b, c) -> constant_shape g a && constant_shape g b && constant_shape g c
  | _ -> false

let rec gen_stmt ?name g (s : stmt) =
  stat_begin g s.at;
  match s.s with
  | S_local { final; t; name = n; init } -> (
      let t = resolve_type g.cls t in
      (* a final variable with a constant value is that value, and only keeps its slot *)
      let value =
        match t, init with
        | (Int | Long | Double | Bool | Class "java/lang/String"), Some e when final && constant_shape g e -> (
            match (coerce (attr g e) t).d with T_lit (L_null | L_class _) -> None | T_lit l -> Some l | _ -> None)
        | _ -> None
      in
      let v = declare ?value g n t in
      (* the slots of pattern variables are free again after their statement *)
      match init with
      | Some e when value = None -> scope g (fun () -> gen_expr g (coerce (attr ~expected:t g e) t); store g v)
      | _ -> ())
  | S_expr e -> scope g (fun () -> gen_effect g (attr g e))
  | S_if (c, a, b) -> scope g @@ fun () -> (
      let next = g.next in
      let c = coerce (attr g c) Bool in
      let other = label () in
      gen_branch g c false other;
      (* the condition's temporaries end here; its pattern variables do not *)
      g.next <-
        List.fold_left
          (fun n name -> let v = Hashtbl.find g.vars name in max n (v.slot + size (vt_of v.vty)))
          next g.declared;
      scope g (fun () -> gen_stmt g a);
      match b with
      | None -> mark g other
      | Some b ->
          let done_ = label () in
          goto g done_;
          mark g other;
          scope g (fun () -> gen_stmt g b);
          mark g done_)
  | S_while (c, body) -> gen_loop ?name g (Some c) None body
  | S_for (init, c, update, body) ->
      scope g (fun () ->
          Option.iter (gen_stmt g) init;
          gen_loop ?name g c update body)
  | S_switch (e, groups) -> gen_switch ?name g e groups
  | S_break n ->
      let t = find_target g "break" (fun t -> if n = None then t.plain else t.name = n) in
      goto g t.break
  | S_continue n -> (
      let t = find_target g "continue" (fun t -> t.continue <> None && (n = None || t.name = n)) in
      match t.continue with Some l -> goto g l | None -> assert false)
  | S_return None ->
      op g 0xb1;
      dead g
  | S_return (Some e) ->
      let e = coerce (attr ~expected:g.ret g e) g.ret in
      gen_expr g e;
      op g (0xac + kind g.ret);
      pop g;
      dead g
  | S_throw e ->
      let e = attr g e in
      gen_expr g e;
      op g 0xbf;
      pop g;
      dead g
  | S_try (body, handlers) ->
      bind g;
      let before = snapshot g and start = pos g in
      let reachable = g.alive in
      let done_ = label () in
      gen_stmt g body;
      bind g;
      let stop = pos g in
      goto g done_;
      if reachable && stop > start then
        List.iter
          (fun (t, n, h) ->
            let cls = class_operand (resolve_type g.cls t) in
            restore g before;
            g.stack <- [];
            g.depth <- 0;
            push g (O cls);
            g.alive <- true;
            g.falls <- true;
            g.last_goto <- None;
            g.bound <- pos g;
            Hashtbl.replace g.frames (pos g) (snapshot g);
            g.handlers <- (start, stop, pos g, cls) :: g.handlers;
            stat_begin g h.at;
            scope g (fun () ->
                store g (declare g n (Class cls));
                gen_stmt g h);
            goto g done_)
          handlers;
      mark g done_
  | S_block ss -> scope g (fun () -> List.iter (gen_stmt g) ss)
  | S_labelled (n, ({ s = S_while _ | S_for _ | S_switch _; _ } as s)) -> gen_stmt ~name:n g s
  | S_labelled (n, s) ->
      let break = label () in
      with_target g { name = Some n; plain = false; break; continue = None } (fun () -> gen_stmt g s);
      mark g break

and find_target g what p =
  match List.find_opt p g.targets with Some t -> t | None -> fail "%s outside a loop in %s" what g.mname

and with_target g t f =
  let saved = g.targets in
  g.targets <- t :: saved;
  f ();
  g.targets <- saved

and gen_loop ?name g c update body =
  let start = label () and exit = label () in
  mark_loop g start;
  (* continue goes to the update, if there is one *)
  let next = match update with None -> start | Some _ -> label () in
  scope g (fun () ->
      Option.iter
        (fun (c : expr) ->
          let c' = coerce (attr g c) Bool in
          stat_begin g c.line;
          gen_branch g c' false exit)
        c;
      with_target g { name; plain = true; break = exit; continue = Some next } (fun () ->
          scope g (fun () -> gen_stmt g body));
      Option.iter
        (fun (u : expr) ->
          mark g next;
          stat_begin g u.line;
          gen_effect g (attr g u))
        update;
      goto g start);
  mark g exit

and gen_switch ?name g e groups =
  let e = coerce (attr g e) Int in
  gen_expr g e;
  pop g;
  let exit = label () in
  let groups = List.map (fun (ls, body) -> (ls, label (), body)) groups in
  let cases =
    List.concat_map (fun (ls, l, _) -> List.filter_map (Option.map (fun n -> (n, l))) ls) groups
    |> List.sort (fun (a, _) (b, _) -> Int.compare a b)
  in
  let default =
    match List.find_opt (fun (ls, _, _) -> List.mem None ls) groups with Some (_, l, _) -> l | None -> exit
  in
  if g.alive then begin
    let count = List.length cases in
    let low = match cases with (n, _) :: _ -> n | [] -> 0 in
    let high = List.fold_left (fun _ (n, _) -> n) (low - 1) cases in
    let table = count > 0 && 4 + (high - low + 1) + (3 * 3) <= 3 + (2 * count) + (3 * count) in
    op g (if table then 0xaa else 0xab);
    let at = pos g - 1 in
    while pos g land 3 <> 0 do u1 g.buf 0 done;
    let offset l =
      g.wide_jumps <- (pos g, at, l) :: g.wide_jumps;
      u4 g.buf 0;
      reach g l 1
    in
    offset default;
    if table then begin
      u4 g.buf low;
      u4 g.buf high;
      let rec fill n cases =
        if n <= high then
          match cases with
          | (m, l) :: rest when m = n -> offset l; fill (n + 1) rest
          | _ -> offset default; fill (n + 1) cases
      in
      fill low cases
    end
    else begin
      u4 g.buf count;
      List.iter (fun (n, l) -> u4 g.buf n; offset l) cases
    end;
    dead g
  end;
  with_target g { name; plain = true; break = exit; continue = None } (fun () ->
      scope g (fun () ->
          List.iter
            (fun (_, l, body) ->
              mark g l;
              bind g;
              List.iter (gen_stmt g) body)
            groups));
  mark g exit

(* ------------------------------------------------------------------ methods and classes *)

let stack_map pool ~entry (g : gen) =
  let entry_of b = function
    | Top -> u1 b 0 | I -> u1 b 1 | F -> u1 b 2 | D -> u1 b 3 | L -> u1 b 4 | N -> u1 b 5
    | Uninit_this -> u1 b 6
    | O c -> u1 b 7; u2 b (constant pool (C_class c))
    | Uninit pc -> u1 b 8; u2 b pc
  in
  (* one entry per variable: the second slot of a long or double has none *)
  let locals (a : vt array) =
    let rec go i acc =
      if i >= Array.length a then acc else go (i + size a.(i)) (a.(i) :: acc)
    in
    let rec trim = function Top :: rest -> trim rest | l -> l in
    List.rev (trim (go 0 []))
  in
  let rec suffix a b = match a, b with [], rest -> Some rest | x :: a, y :: b when x = y -> suffix a b | _ -> None in
  let frames = List.sort (fun (a, _) (b, _) -> Int.compare a b) (Hashtbl.fold (fun pc s l -> (pc, s) :: l) g.frames []) in
  let limit = pos g in
  let frames = List.filter (fun (pc, _) -> pc < limit) frames in
  if frames = [] then None
  else
    Some
      (buffer (fun b ->
           u2 b (List.length frames);
           let previous = ref (locals entry) and at = ref (-1) in
           List.iter
             (fun (pc, (s : state)) ->
               let now = locals s.locals and delta = pc - !at - 1 in
               (match s.stack with
                | [] when now = !previous -> if delta < 64 then u1 b delta else begin u1 b 251; u2 b delta end
                | [ t ] when now = !previous ->
                    if delta < 64 then u1 b (64 + delta) else begin u1 b 247; u2 b delta end;
                    entry_of b t
                | stack -> (
                    match stack, suffix now !previous, suffix !previous now with
                    | [], Some removed, _ when List.length removed <= 3 -> u1 b (251 - List.length removed); u2 b delta
                    | [], _, Some added when List.length added <= 3 ->
                        u1 b (251 + List.length added);
                        u2 b delta;
                        List.iter (entry_of b) added
                    | _ ->
                        u1 b 255;
                        u2 b delta;
                        u2 b (List.length now);
                        List.iter (entry_of b) now;
                        u2 b (List.length stack);
                        List.iter (entry_of b) (List.rev stack)));
               previous := now;
               at := pc)
             frames))

(* Generates a method; [body] declares the parameters' names and gives the code. *)
let rec gen_method (cls : unit_class) ~flags ~name ~params ~ret ~close body =
  let instance = flags land acc_static = 0 in
  let attempt fat =
    let g =
      { cls; mname = name; ret; instance; fat; buf = Buffer.create 512; alive = true; falls = true; pending = [];
        locals = Array.make 32 Top;
        stack = []; depth = 0; max_stack = 0; max_locals = 0; next = 0; vars = Hashtbl.create 32; declared = [];
        jumps = []; wide_jumps = []; last_goto = None; bound = 0; frames = Hashtbl.create 32; handlers = []; line = 0;
        lines = []; targets = [] }
    in
    if instance then begin
      let v = allocate g (Class cls.this.cname) in
      g.locals.(v.slot) <- (if name = "<init>" then Uninit_this else O cls.this.cname)
    end;
    List.iter (fun (n, t) -> let v = declare g n t in g.locals.(v.slot) <- vt_of t) params;
    let entry = Array.sub g.locals 0 g.next in
    body g;
    if g.alive then begin
      if ret <> Void then fail "%s can end without returning a value" name;
      stat_begin g close;
      op g 0xb1
    end;
    let length = pos g in
    if length > 65535 then fail "%s is too large for a JVM method (%d bytes)" name length;
    let code = Buffer.to_bytes g.buf in
    List.iter
      (fun (where, base, l) ->
        let d = (target l).pos - base in
        if d < -32768 || d > 32767 then raise Branch_too_far;
        Bytes.set_int16_be code where d)
      g.jumps;
    List.iter (fun (where, base, l) -> Bytes.set_int32_be code where (Int32.of_int ((target l).pos - base))) g.wide_jumps;
    let pool = cls.pool in
    let frames = stack_map pool ~entry g in
    let data =
      buffer (fun b ->
          u2 b g.max_stack;
          u2 b g.max_locals;
          u4 b length;
          Buffer.add_bytes b code;
          u2 b (List.length g.handlers);
          List.iter
            (fun (start, stop, at, cls) -> u2 b start; u2 b stop; u2 b at; u2 b (constant pool (C_class cls)))
            (List.rev g.handlers);
          u2 b (Bool.to_int (g.lines <> []) + Bool.to_int (frames <> None));
          if g.lines <> [] then
            attribute pool b "LineNumberTable"
              (buffer (fun b ->
                   u2 b (List.length g.lines);
                   List.iter (fun (pc, line) -> u2 b pc; u2 b line) (List.rev g.lines)));
          Option.iter (attribute pool b "StackMapTable") frames)
    in
    buffer (fun b ->
        u2 b flags;
        u2 b (constant pool (C_utf8 name));
        u2 b (constant pool (C_utf8 (method_descriptor (List.map snd params) ret)));
        u2 b 1;
        attribute pool b "Code" data)
  in
  let lambdas = Hashtbl.find_opt cls.lambdas name in
  let saved = (cls.out_methods, cls.bootstraps, cls.top.anonymous, cls.top.files) in
  let m =
    try attempt false
    with Branch_too_far ->
      let methods, bootstraps, anonymous, files = saved in
      (match lambdas with Some n -> Hashtbl.replace cls.lambdas name n | None -> Hashtbl.remove cls.lambdas name);
      cls.out_methods <- methods;
      cls.bootstraps <- bootstraps;
      cls.top.anonymous <- anonymous;
      cls.top.files <- files;
      attempt true
  in
  cls.out_methods <- m :: cls.out_methods

and lambda_method g (body : expr) ret names =
  let outer = g in
  let cls = g.cls in
  let params = List.map (fun n -> (n, (Hashtbl.find g.vars n).vty)) names in
  let base = match g.mname with "<clinit>" -> "static" | "<init>" -> "new" | n -> n in
  let count = Option.value (Hashtbl.find_opt cls.lambdas g.mname) ~default:0 in
  let name = Printf.sprintf "lambda$%s$%d" base count in
  Hashtbl.replace cls.lambdas g.mname (count + 1);
  gen_method cls ~flags:(acc_private lor acc_static lor acc_synthetic) ~name ~params ~ret ~close:body.line (fun g ->
      Hashtbl.iter (fun n v -> if v.value <> None then Hashtbl.add g.vars n v) outer.vars;
      stat_begin g body.line;
      if ret = Void then gen_effect g (attr g body)
      else begin
        gen_expr g (coerce (attr g body) ret);
        op g (0xac + kind ret);
        pop g;
        dead g
      end);
  (name, method_descriptor (List.map snd params) ret)

let () = gen_lambda := lambda_method

let new_class top ?outer ~name ~super ~flags () =
  let this =
    { cname = name; super; interfaces = []; cflags = flags; fields = Hashtbl.create 64; constants = Hashtbl.create 1;
      methods = Hashtbl.create 64 }
  in
  Hashtbl.replace classes name this;
  { this; outer; pool = { entries = Hashtbl.create 256; data = Buffer.create 4096; next = 1 }; out_fields = [];
    out_methods = []; bootstraps = []; lambdas = Hashtbl.create 16; top }

(* The signatures of a class's own members, before any of its code. *)
let declare_members (c : unit_class) members =
  List.iter
    (function
      | Field (flags, t, n, _, _) -> Hashtbl.replace c.this.fields n (resolve_type c t, flags)
      | Method { flags; ret; name; params; _ } ->
          let params = List.map (fun (t, _) -> resolve_type c t) params and ret = resolve_type c ret in
          Hashtbl.add c.this.methods name
            { owner = c.this.cname; mname = name; desc = method_descriptor params ret; params; ret; mflags = flags }
      | Static_init _ | Nested _ -> ())
    members

let class_file (c : unit_class) ~members =
  let pool = c.pool in
  let top = c.top in
  let this = constant pool (C_class c.this.cname) in
  let super = constant pool (C_class c.this.super) in
  let attributes = ref [] in
  let add name data = attributes := buffer (fun b -> attribute pool b name data) :: !attributes in
  add "SourceFile" (buffer (fun b -> u2 b (constant pool (C_utf8 (top.top_name ^ ".java")))));
  (* closures' fingerprints include their nest host's bytes (CodeTable) *)
  if c.this.cname <> top.top_name then add "NestHost" (buffer (fun b -> u2 b (constant pool (C_class top.top_name))))
  else if members <> [] then
    add "NestMembers"
      (buffer (fun b -> u2 b (List.length members); List.iter (fun m -> u2 b (constant pool (C_class m))) members));
  if c.bootstraps <> [] then
    add "BootstrapMethods"
      (buffer (fun b -> u2 b (List.length c.bootstraps); List.iter (Buffer.add_string b) (List.rev c.bootstraps)));
  let fields = List.rev c.out_fields and methods = List.rev c.out_methods in
  if List.length methods > 65535 || List.length fields > 65535 then fail "class %s has too many members" c.this.cname;
  buffer (fun b ->
      Buffer.add_int32_be b 0xcafebabel;
      u2 b 0;
      u2 b 65; (* Java 21; the runtime needs a later one *)
      u2 b pool.next;
      Buffer.add_buffer b pool.data;
      u2 b (c.this.cflags land (acc_public lor acc_final) lor acc_super);
      u2 b this;
      u2 b super;
      u2 b 0;
      let table l = u2 b (List.length l); List.iter (Buffer.add_string b) l in
      table fields;
      table methods;
      table (List.rev !attributes))

let output (c : unit_class) ~members =
  c.top.files <- (c.this.cname, class_file c ~members) :: c.top.files

(* The code of a class whose members are declared. *)
let gen_members (c : unit_class) members =
  let pool = c.pool in
  let inits = ref [] in
  List.iter
    (function
      | Field (flags, t, n, init, line) ->
          let t = resolve_type c t in
          c.out_fields <-
            buffer (fun b ->
                u2 b flags;
                u2 b (constant pool (C_utf8 n));
                u2 b (constant pool (C_utf8 (descriptor t)));
                u2 b 0)
            :: c.out_fields;
          Option.iter
            (fun e ->
              if flags land acc_static = 0 then fail "an initialized instance field %s" n;
              let target = { e = E_name n; line } in
              inits := ({ s = S_expr { e = E_assign (target, e); line }; at = line }, line) :: !inits)
            init
      | Static_init (body, close) -> inits := ({ s = S_block body; at = close }, close) :: !inits
      | Method _ | Nested _ -> ())
    members;
  List.iter
    (function
      | Method { flags; ret; name; params; body; line; close } ->
          let params = List.map (fun (t, n) -> (n, resolve_type c t)) params in
          gen_method c ~flags ~name ~params ~ret:(resolve_type c ret) ~close (fun g ->
              if name = "<init>" then stat_begin g line;
              List.iter (gen_stmt g) body)
      | Field _ | Static_init _ | Nested _ -> ())
    members;
  match List.rev !inits with
  | [] -> ()
  | inits ->
      let close = List.fold_left (fun _ (_, l) -> l) 0 inits in
      gen_method c ~flags:acc_static ~name:"<clinit>" ~params:[] ~ret:Void ~close (fun g ->
          List.iter (fun (s, _) -> gen_stmt g s) inits)

(* new Super(...) { ... }: a class that passes the arguments on. *)
let anonymous_class (outer : unit_class) super members line =
  let top = outer.top in
  top.anonymous <- top.anonymous + 1;
  let name = Printf.sprintf "%s$%d" top.top_name top.anonymous in
  let c = new_class top ~outer ~name ~super ~flags:0 () in
  declare_members c members;
  (match Hashtbl.find_all (Option.get (find_class super)).methods "<init>" with
   | [ m ] ->
       let params = List.mapi (fun i t -> (Printf.sprintf "x%d" i, t)) m.params in
       gen_method c ~flags:0 ~name:"<init>" ~params ~ret:Void ~close:line (fun g ->
           stat_begin g line;
           let args = List.map (fun (n, _) -> { e = E_name n; line }) params in
           gen_effect g (attr g { e = E_super args; line }))
   | _ -> fail "an anonymous subclass of %s, which has several constructors" super);
  gen_members c members;
  output c ~members:[];
  name

let () = gen_anonymous := anonymous_class

(* Classes of the unnamed package whose signatures stay declared after their own compilation, for
   the units that name them (Trec_layout's). *)
let kept : (string, unit) Hashtbl.t = Hashtbl.create 16

(* The top-level class of a source, its nested classes and their members, declared *)
let declare_source top name flags super members line =
  let c = new_class top ~name ~super:object_ ~flags () in
  let super =
    match super with
    | None -> object_
    | Some t -> ( match resolve_type c t with Class s -> s | _ -> fail "a class extends a primitive type")
  in
  let c = { c with this = { c.this with super } } in
  Hashtbl.replace classes name c.this;
  (* every class's name, then every member's signature, then the code *)
  let nested =
    List.filter_map
      (function
        | Nested { flags; name = n; super; members; _ } ->
            Some (new_class top ~outer:c ~name:(name ^ "$" ^ n) ~super:"" ~flags (), super, members)
        | _ -> None)
      members
  in
  let nested =
    List.map
      (fun ((n : unit_class), super, members) ->
        let super =
          match super with
          | None -> object_
          | Some t -> ( match resolve_type c t with Class s -> s | _ -> fail "a class extends a primitive type")
        in
        let this = { n.this with super } in
        Hashtbl.replace classes this.cname this;
        ({ n with this }, members))
      nested
  in
  declare_members c members;
  List.iter (fun (n, members) -> declare_members n members) nested;
  ignore line;
  (c, nested)

(* Declares the class of a source, for the code compiled later that names it. *)
let declare text =
  if not (have_signatures ()) then
    fail "the primitive table (-prims) has no class signatures; regenerate it (backend/prims.sh)";
  match parse text with
  | [ Nested { flags; name; super; members; line } ] ->
      if not (Hashtbl.mem kept name) then begin
        ignore (declare_source { top_name = name; anonymous = 0; files = [] } name flags super members line);
        Hashtbl.replace kept name ()
      end
  | _ -> fail "expected one class"

(* The class files, by class name, of a generated Java source. *)
let compile text =
  if not (have_signatures ()) then
    fail "the primitive table (-prims) has no class signatures; regenerate it (backend/prims.sh)";
  match parse text with
  | [ Nested { flags; name; super; members; line } ] ->
      let top = { top_name = name; anonymous = 0; files = [] } in
      let c, nested = declare_source top name flags super members line in
      (* the default constructor, unless the class has its own *)
      if not (List.exists (function Method { name = "<init>"; _ } -> true | _ -> false) members) then
        gen_method c ~flags:(flags land acc_public) ~name:"<init>" ~params:[] ~ret:Void ~close:line (fun g ->
            stat_begin g line;
            gen_effect g (attr g { e = E_super []; line }));
      gen_members c members;
      List.iter
        (fun ((n : unit_class), members) ->
          if List.exists (function Nested _ -> true | _ -> false) members then fail "a class nested twice";
          gen_members n members;
          output n ~members:[])
        nested;
      output c ~members:(List.rev_map fst top.files);
      let files = List.rev top.files in
      List.iter (fun (n, _) -> if not (Hashtbl.mem kept n) then Hashtbl.remove classes n) files;
      files
  | _ -> fail "expected one class"
