type t =
  | Nil
  | Bool of bool
  | Int of int
  | Float of float
  | String of string
  | Char of int
  | Keyword of string
  | Symbol of string
  | List of t list
  | Vector of t list
  | Map of (t * t) list
  | Set of t list
  | Tagged of string * t

type pos = { line : int; col : int }

exception Parse_error of pos * string

(* {1 Reader} *)

type reader = { s : string; mutable i : int; mutable line : int; mutable bol : int }

let pos r = { line = r.line; col = r.i - r.bol + 1 }
let fail r fmt = Printf.ksprintf (fun m -> raise (Parse_error (pos r, m))) fmt
let eof r = r.i >= String.length r.s
let peek r = r.s.[r.i]

let advance r =
  if peek r = '\n' then (r.line <- r.line + 1; r.bol <- r.i + 1);
  r.i <- r.i + 1

let is_ws c = c = ' ' || c = '\t' || c = '\n' || c = '\r' || c = ','

(* Characters that end a symbol, keyword, number or character literal. *)
let is_delim c = is_ws c || String.contains "()[]{}\";" c

let rec skip_ws r =
  if not (eof r) then
    if is_ws (peek r) then (advance r; skip_ws r)
    else if peek r = ';' then (
      while not (eof r) && peek r <> '\n' do advance r done;
      skip_ws r)

let token r =
  let start = r.i in
  while not (eof r) && not (is_delim (peek r)) do advance r done;
  String.sub r.s start (r.i - start)

let add_utf8 b cp =
  let add i = Buffer.add_char b (Char.unsafe_chr i) in
  if cp < 0x80 then add cp
  else if cp < 0x800 then (add (0xC0 lor (cp lsr 6)); add (0x80 lor (cp land 0x3F)))
  else if cp < 0x10000 then (
    add (0xE0 lor (cp lsr 12)); add (0x80 lor ((cp lsr 6) land 0x3F)); add (0x80 lor (cp land 0x3F)))
  else (
    add (0xF0 lor (cp lsr 18)); add (0x80 lor ((cp lsr 12) land 0x3F));
    add (0x80 lor ((cp lsr 6) land 0x3F)); add (0x80 lor (cp land 0x3F)))

let hex4 r =
  if r.i + 4 > String.length r.s then fail r "truncated \\u escape";
  let h = String.sub r.s r.i 4 in
  match int_of_string_opt ("0x" ^ h) with
  | Some v when String.for_all (function '0' .. '9' | 'a' .. 'f' | 'A' .. 'F' -> true | _ -> false) h ->
      for _ = 1 to 4 do advance r done;
      v
  | _ -> fail r "invalid \\u escape %S" h

let read_string r =
  let start = pos r in
  advance r;
  let b = Buffer.create 16 in
  let rec go () =
    if eof r then raise (Parse_error (start, "unterminated string"));
    match peek r with
    | '"' -> advance r
    | '\\' ->
        advance r;
        if eof r then raise (Parse_error (start, "unterminated string"));
        let c = peek r in
        advance r;
        (match c with
         | 'n' -> Buffer.add_char b '\n'
         | 't' -> Buffer.add_char b '\t'
         | 'r' -> Buffer.add_char b '\r'
         | 'b' -> Buffer.add_char b '\b'
         | 'f' -> Buffer.add_char b '\012'
         | '"' | '\\' | '/' -> Buffer.add_char b c
         | 'u' -> add_utf8 b (hex4 r)
         | c -> fail r "invalid escape \\%c in string" c);
        go ()
    | c -> Buffer.add_char b c; advance r; go ()
  in
  go ();
  String (Buffer.contents b)

let read_char r =
  advance r;
  if eof r then fail r "character literal at end of input";
  (* the first character is taken even if it is a delimiter: \( \space *)
  let start = r.i in
  advance r;
  while not (eof r) && not (is_delim (peek r)) do advance r done;
  let t = String.sub r.s start (r.i - start) in
  match t with
  | "newline" -> Char 10
  | "return" -> Char 13
  | "space" -> Char 32
  | "tab" -> Char 9
  | _ when String.length t = 1 -> Char (Char.code t.[0])
  | _ when t.[0] = 'u' && String.length t = 5 -> (
      match int_of_string_opt ("0x" ^ String.sub t 1 4) with Some v -> Char v | None -> fail r "invalid character \\%s" t)
  | _ ->
      (* one UTF-8 encoded character *)
      let d = String.get_utf_8_uchar t 0 in
      if Uchar.utf_decode_is_valid d && Uchar.utf_decode_length d = String.length t then
        Char (Uchar.to_int (Uchar.utf_decode_uchar d))
      else fail r "invalid character \\%s" t

let is_digit c = c >= '0' && c <= '9'

let number r t =
  let body = if t.[0] = '+' || t.[0] = '-' then String.sub t 1 (String.length t - 1) else t in
  let neg = t.[0] = '-' in
  let strip suffix s =
    if String.ends_with ~suffix s then String.sub s 0 (String.length s - String.length suffix) else s in
  if String.exists (fun c -> c = '.' || c = 'e' || c = 'E') body || String.ends_with ~suffix:"M" body then
    match float_of_string_opt (strip "M" body) with
    | Some f -> Float (if neg then -.f else f)
    | None -> fail r "invalid number %s" t
  else
    match int_of_string_opt (strip "N" body) with
    | Some n -> Int (if neg then -n else n)
    | None -> fail r "invalid or too large integer %s" t

(* Symbols: alphanumerics and . * + ! - _ ? $ % & = < > / ; a leading digit makes a number. *)
let valid_symbol t =
  t <> ""
  && String.for_all
       (fun c ->
         (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || is_digit c
         || String.contains ".*+!-_?$%&=<>/:#'" c || Char.code c >= 128)
       t
  && (t = "/" || not (String.starts_with ~prefix:"/" t || String.ends_with ~suffix:"/" t))

let rec read r =
  skip_ws r;
  if eof r then fail r "unexpected end of input";
  match peek r with
  | '(' -> advance r; List (read_seq r ')')
  | '[' -> advance r; Vector (read_seq r ']')
  | '{' ->
      let start = pos r in
      advance r;
      Map (pairs r start (read_seq r '}'))
  | ')' | ']' | '}' -> fail r "unexpected '%c'" (peek r)
  | '"' -> read_string r
  | '\\' -> read_char r
  | '#' -> (
      advance r;
      if eof r then fail r "unexpected end of input after #";
      match peek r with
      | '{' ->
          let start = pos r in
          advance r;
          let items = read_seq r '}' in
          check_distinct r start "set" items;
          Set items
      | '_' -> advance r; ignore (read r); read r
      | _ ->
          let tag = token r in
          if not (valid_symbol tag) || not (tag.[0] >= 'a' && tag.[0] <= 'z' || tag.[0] >= 'A' && tag.[0] <= 'Z') then
            fail r "invalid tag #%s" tag;
          Tagged (tag, read r))
  | ':' ->
      advance r;
      let t = token r in
      if not (valid_symbol t) || t.[0] = ':' then fail r "invalid keyword :%s" t;
      Keyword t
  | c ->
      let t = token r in
      if t = "" then fail r "unexpected character %C" c;
      if is_digit t.[0] || ((t.[0] = '+' || t.[0] = '-') && String.length t > 1 && is_digit t.[1]) then number r t
      else (
        match t with
        | "nil" -> Nil
        | "true" -> Bool true
        | "false" -> Bool false
        | _ -> if valid_symbol t then Symbol t else fail r "invalid symbol %s" t)

and read_seq r close =
  let rec go acc =
    skip_discards r;
    if eof r then fail r "missing '%c'" close
    else if peek r = close then (advance r; List.rev acc)
    else go (read r :: acc)
  in
  go []

(* #_ before a closing bracket discards the element, leaving nothing. *)
and skip_discards r =
  skip_ws r;
  if r.i + 1 < String.length r.s && peek r = '#' && r.s.[r.i + 1] = '_' then (
    advance r; advance r;
    ignore (read r);
    skip_discards r)

and pairs r start items =
  let rec go acc = function
    | [] -> List.rev acc
    | [ k ] -> raise (Parse_error (start, Printf.sprintf "map key %s has no value" (to_string k)))
    | k :: v :: rest -> go ((k, v) :: acc) rest
  in
  let ps = go [] items in
  check_distinct r start "map key" (List.map fst ps);
  ps

and check_distinct _r start what items =
  let rec go = function
    | [] -> ()
    | x :: rest ->
        if List.exists (equal x) rest then
          raise (Parse_error (start, Printf.sprintf "duplicate %s %s" what (to_string x)));
        go rest
  in
  go items

(* {1 Equality} *)

and equal a b =
  match (a, b) with
  | Map xs, Map ys ->
      List.length xs = List.length ys
      && List.for_all (fun (k, v) -> match List.find_opt (fun (k', _) -> equal k k') ys with
          | Some (_, v') -> equal v v' | None -> false) xs
  | Set xs, Set ys -> List.length xs = List.length ys && List.for_all (fun x -> List.exists (equal x) ys) xs
  | (List xs, List ys) | (Vector xs, Vector ys) ->
      List.length xs = List.length ys && List.for_all2 equal xs ys
  | Tagged (t, x), Tagged (t', y) -> t = t' && equal x y
  | Float x, Float y -> Float.equal x y
  | _ -> a = b

(* {1 Printer} *)

and to_string v =
  let b = Buffer.create 64 in
  write b v;
  Buffer.contents b

and write b v =
  let seq o c xs =
    Buffer.add_string b o;
    List.iteri (fun i x -> if i > 0 then Buffer.add_char b ' '; write b x) xs;
    Buffer.add_string b c
  in
  match v with
  | Nil -> Buffer.add_string b "nil"
  | Bool x -> Buffer.add_string b (string_of_bool x)
  | Int n -> Buffer.add_string b (string_of_int n)
  | Float f -> Buffer.add_string b (float_repr f)
  | String s -> write_string b s
  | Char c -> write_char b c
  | Keyword k -> Buffer.add_char b ':'; Buffer.add_string b k
  | Symbol s -> Buffer.add_string b s
  | List xs -> seq "(" ")" xs
  | Vector xs -> seq "[" "]" xs
  | Set xs -> seq "#{" "}" xs
  | Map ps ->
      Buffer.add_char b '{';
      List.iteri (fun i (k, v) -> if i > 0 then Buffer.add_string b ", "; write b k; Buffer.add_char b ' '; write b v) ps;
      Buffer.add_char b '}'
  | Tagged (t, x) -> Buffer.add_char b '#'; Buffer.add_string b t; Buffer.add_char b ' '; write b x

and float_repr f =
  if Float.is_integer f && Float.abs f < 1e16 then Printf.sprintf "%.1f" f
  else
    let s = Printf.sprintf "%.17g" f in
    let short = Printf.sprintf "%.15g" f in
    let s = if float_of_string short = f then short else s in
    if String.contains s '.' || String.contains s 'e' then s else s ^ ".0"

and write_string b s =
  Buffer.add_char b '"';
  String.iter
    (function
      | '"' -> Buffer.add_string b "\\\""
      | '\\' -> Buffer.add_string b "\\\\"
      | '\n' -> Buffer.add_string b "\\n"
      | '\t' -> Buffer.add_string b "\\t"
      | '\r' -> Buffer.add_string b "\\r"
      | c when Char.code c < 0x20 -> Buffer.add_string b (Printf.sprintf "\\u%04x" (Char.code c))
      | c -> Buffer.add_char b c)
    s;
  Buffer.add_char b '"'

and write_char b c =
  Buffer.add_char b '\\';
  match c with
  | 10 -> Buffer.add_string b "newline"
  | 13 -> Buffer.add_string b "return"
  | 32 -> Buffer.add_string b "space"
  | 9 -> Buffer.add_string b "tab"
  | c when c > 32 && c < 127 -> Buffer.add_char b (Char.chr c)
  | c when c < 0x10000 && (c < 0xD800 || c > 0xDFFF) && c >= 0x80 -> add_utf8 b c
  | c -> Buffer.add_string b (Printf.sprintf "u%04x" c)

let reader s = { s; i = 0; line = 1; bol = 0 }

let of_string s =
  let r = reader s in
  skip_discards r;
  let v = read r in
  skip_discards r;
  if not (eof r) then fail r "unexpected %C after the value" (peek r);
  v

let of_string_many s =
  let r = reader s in
  let rec go acc =
    skip_discards r;
    if eof r then List.rev acc else go (read r :: acc)
  in
  go []

let width = 100

let pretty v =
  let b = Buffer.create 256 in
  let rec go indent v =
    let flat = to_string v in
    if String.length flat + indent <= width then Buffer.add_string b flat
    else
      let pad n = Buffer.add_char b '\n'; Buffer.add_string b (String.make n ' ') in
      match v with
      | Map ps ->
          Buffer.add_char b '{';
          List.iteri
            (fun i (k, x) ->
              if i > 0 then pad (indent + 1);
              let ks = to_string k in
              Buffer.add_string b ks;
              let inner = indent + 1 + String.length ks + 1 in
              let xflat = to_string x in
              (match x with
               | (Map _ | Vector _ | List _ | Set _) when inner + String.length xflat > width && inner > indent + 30 ->
                   pad (indent + 2); go (indent + 2) x
               | _ -> Buffer.add_char b ' '; go inner x))
            ps;
          Buffer.add_char b '}'
      | Vector xs | List xs | Set xs ->
          let o, c = match v with Vector _ -> ("[", "]") | List _ -> ("(", ")") | _ -> ("#{", "}") in
          Buffer.add_string b o;
          let inner = indent + String.length o in
          List.iteri (fun i x -> if i > 0 then pad inner; go inner x) xs;
          Buffer.add_string b c
      | Tagged (t, x) -> Buffer.add_string b ("#" ^ t ^ " "); go (indent + String.length t + 2) x
      | _ -> Buffer.add_string b flat
  in
  go 0 v;
  Buffer.contents b

let find m k = match m with Map ps -> List.find_map (fun (k', v) -> if equal k k' then Some v else None) ps | _ -> None
let kw s = Keyword s
let sym s = Symbol s
let str s = String s

let type_name = function
  | Nil -> "nil"
  | Bool _ -> "boolean"
  | Int _ -> "integer"
  | Float _ -> "float"
  | String _ -> "string"
  | Char _ -> "character"
  | Keyword _ -> "keyword"
  | Symbol _ -> "symbol"
  | List _ -> "list"
  | Vector _ -> "vector"
  | Map _ -> "map"
  | Set _ -> "set"
  | Tagged _ -> "tagged value"
