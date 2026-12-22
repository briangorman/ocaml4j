(* Tokens of calculator expressions. Positions are 0-based character (not byte) offsets,
   so that an error can point under the right character of a display that shows π or ×. *)

type token =
  | Num of float
  | Ident of string  (** function or constant name, lowercased; "π" becomes "pi", "√" "sqrt" *)
  | Plus | Minus | Star | Slash | Caret | Percent | Bang
  | Lparen | Rparen
  | Eof

type t = { tok : token; pos : int }

exception Error of string * int

let describe = function
  | Num f -> Printf.sprintf "number %g" f
  | Ident s -> Printf.sprintf "'%s'" s
  | Plus -> "'+'" | Minus -> "'-'" | Star -> "'*'" | Slash -> "'/'" | Caret -> "'^'"
  | Percent -> "'%'" | Bang -> "'!'" | Lparen -> "'('" | Rparen -> "')'"
  | Eof -> "end of input"

(* Multi-byte symbols the keypad shows, with the token they stand for. *)
let symbols =
  [ "\u{00D7}", Star;            (* × *)
    "\u{00F7}", Slash;           (* ÷ *)
    "\u{2212}", Minus;           (* − *)
    "\u{03C0}", Ident "pi";      (* π *)
    "\u{221A}", Ident "sqrt" ]   (* √ *)

let is_digit c = c >= '0' && c <= '9'
let is_alpha c = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c = '_'

let starts_with s i p =
  let n = String.length p in
  i + n <= String.length s && String.sub s i n = p

(* Number of characters (UTF-8 code points) in s before byte offset i. *)
let char_pos s i =
  let n = ref 0 in
  for k = 0 to i - 1 do if Char.code s.[k] land 0xC0 <> 0x80 then incr n done;
  !n

let tokenize (s : string) : t list =
  let len = String.length s in
  let toks = ref [] in
  let add tok i = toks := { tok; pos = char_pos s i } :: !toks in
  let rec go i =
    if i >= len then add Eof i
    else
      let c = s.[i] in
      match c with
      | ' ' | '\t' | '\n' | '\r' -> go (i + 1)
      | '+' -> add Plus i; go (i + 1)
      | '-' -> add Minus i; go (i + 1)
      | '*' -> add Star i; go (i + 1)
      | '/' -> add Slash i; go (i + 1)
      | '^' -> add Caret i; go (i + 1)
      | '%' -> add Percent i; go (i + 1)
      | '!' -> add Bang i; go (i + 1)
      | '(' -> add Lparen i; go (i + 1)
      | ')' -> add Rparen i; go (i + 1)
      | c when is_digit c || c = '.' -> number i
      | c when is_alpha c ->
        let j = ref i in
        while !j < len && (is_alpha s.[!j] || is_digit s.[!j]) do incr j done;
        add (Ident (String.lowercase_ascii (String.sub s i (!j - i)))) i;
        go !j
      | _ -> (
          match List.find_opt (fun (p, _) -> starts_with s i p) symbols with
          | Some (p, tok) -> add tok i; go (i + String.length p)
          | None ->
            let d = String.get_utf_8_uchar s i in
            let n = Uchar.utf_decode_length d in
            raise (Error (Printf.sprintf "unexpected character '%s'" (String.sub s i n), char_pos s i)))
  and number i =
    let j = ref i in
    let digits () = while !j < len && is_digit s.[!j] do incr j done in
    digits ();
    if !j < len && s.[!j] = '.' then (incr j; digits ());
    if !j - i = 1 && s.[i] = '.' then raise (Error ("a lone '.' is not a number", char_pos s i));
    if !j < len && s.[!j] = '.' then raise (Error ("a number has at most one '.'", char_pos s !j));
    (* Scientific notation: 1.5e3, 2e-4. A bare "2e" is 2 times e (implicit multiplication). *)
    (if !j < len && (s.[!j] = 'e' || s.[!j] = 'E') then
       let k = !j + 1 in
       let k' = if k < len && (s.[k] = '+' || s.[k] = '-') then k + 1 else k in
       if k' < len && is_digit s.[k'] then (j := k'; digits ()));
    (match float_of_string_opt (String.sub s i (!j - i)) with
     | Some f -> add (Num f) i
     | None -> raise (Error ("malformed number", char_pos s i)));
    go !j
  in
  go 0;
  List.rev !toks
