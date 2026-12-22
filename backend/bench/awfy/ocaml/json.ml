(* Port of Are We Fast Yet's Json (benchmarks/Java/src/Json.java and json/; Copyright (c) 2015
   Stefan Marr and Copyright (c) 2013, 2015 EclipseSource (minimal-json), MIT License, see
   ../LICENSE): a JSON parser that reads its input one-character strings at a time, as Java's does with
   [substring]. Java's null for the end of the input is the empty string here. *)

open Som

exception Parse_exception of string

type value =
  | Object of { names : string Vector.t; values : value Vector.t; table : int array }
  | Array of value Vector.t
  | Number of string
  | String of string
  | Null
  | True
  | False

(* JsonObject's HashIndexTable *)
let hash_slot_for table element = String.length element * 1402589 land (Array.length table - 1)

let table_add table name index =
  let slot = hash_slot_for table name in
  table.(slot) <- (if index < 0xff then (index + 1) land 0xff else 0)

let table_get table name = (table.(hash_slot_for table name) land 0xff) - 1

let new_object () = Object { names = Vector.create (); values = Vector.create (); table = Array.make 32 0 }

let object_add obj name value =
  match obj with
  | Object o ->
      table_add o.table name (Vector.size o.names);
      Vector.append o.names name;
      Vector.append o.values value
  | _ -> invalid_arg "object_add"

let index_of names table name =
  let index = table_get table name in
  if index <> -1 && String.equal name (Vector.at names index) then index else raise Not_implemented

let get obj name =
  match obj with
  | Object o ->
      let index = index_of o.names o.table name in
      if index = -1 then None else Some (Vector.at o.values index)
  | _ -> raise (Invalid_argument "Not an object")

let is_object = function Object _ -> true | _ -> false
let is_array = function Array _ -> true | _ -> false
let array_size = function Array a -> Vector.size a | _ -> raise (Invalid_argument "Not an array")

type parser = {
  input : string;
  mutable index : int;
  mutable line : int;
  mutable column : int;
  mutable current : string;
  mutable capture_buffer : string;
  mutable capture_start : int;
}

let is_end_of_text p = String.length p.current = 0

let error p message =
  Parse_exception (Printf.sprintf "%s at %d:%d" message p.line (p.column - 1))

let expected p expected =
  if is_end_of_text p then error p "Unexpected end of input" else error p ("Expected " ^ expected)

let read p =
  if String.equal "\n" p.current then begin
    p.line <- p.line + 1;
    p.column <- 0
  end;
  p.index <- p.index + 1;
  p.current <- (if p.index < String.length p.input then String.sub p.input p.index 1 else "")

let read_char p ch =
  if not (String.equal p.current ch) then false
  else begin
    read p;
    true
  end

let is_digit p =
  String.equal "0" p.current || String.equal "1" p.current || String.equal "2" p.current
  || String.equal "3" p.current || String.equal "4" p.current || String.equal "5" p.current
  || String.equal "6" p.current || String.equal "7" p.current || String.equal "8" p.current
  || String.equal "9" p.current

let read_digit p =
  if not (is_digit p) then false
  else begin
    read p;
    true
  end

let is_white_space p =
  String.equal " " p.current || String.equal "\t" p.current || String.equal "\n" p.current
  || String.equal "\r" p.current

let skip_white_space p =
  while is_white_space p do
    read p
  done

let start_capture p = p.capture_start <- p.index

let pause_capture p =
  let end_ = if is_end_of_text p then p.index else p.index - 1 in
  p.capture_buffer <- p.capture_buffer ^ String.sub p.input p.capture_start (end_ + 1 - p.capture_start);
  p.capture_start <- -1

let end_capture p =
  let end_ = if is_end_of_text p then p.index else p.index - 1 in
  let captured =
    if String.equal "" p.capture_buffer then String.sub p.input p.capture_start (end_ + 1 - p.capture_start)
    else begin
      p.capture_buffer <- p.capture_buffer ^ String.sub p.input p.capture_start (end_ + 1 - p.capture_start);
      let captured = p.capture_buffer in
      p.capture_buffer <- "";
      captured
    end
  in
  p.capture_start <- -1;
  captured

let read_required_char p ch = if not (read_char p ch) then raise (expected p ("'" ^ ch ^ "'"))

let read_escape p =
  read p;
  (match p.current with
  | "\"" | "/" | "\\" -> p.capture_buffer <- p.capture_buffer ^ p.current
  | "b" -> p.capture_buffer <- p.capture_buffer ^ "\b"
  | "f" -> p.capture_buffer <- p.capture_buffer ^ "\012"
  | "n" -> p.capture_buffer <- p.capture_buffer ^ "\n"
  | "r" -> p.capture_buffer <- p.capture_buffer ^ "\r"
  | "t" -> p.capture_buffer <- p.capture_buffer ^ "\t"
  | _ -> raise (expected p "valid escape sequence"));
  read p

let read_string_internal p =
  read p;
  start_capture p;
  while not (String.equal p.current "\"") do
    if String.equal p.current "\\" then begin
      pause_capture p;
      read_escape p;
      start_capture p
    end
    else read p
  done;
  let string = end_capture p in
  read p;
  string

let read_fraction p =
  if not (read_char p ".") then false
  else begin
    if not (read_digit p) then raise (expected p "digit");
    while read_digit p do
      ()
    done;
    true
  end

let read_exponent p =
  if (not (read_char p "e")) && not (read_char p "E") then false
  else begin
    if not (read_char p "+") then ignore (read_char p "-");
    if not (read_digit p) then raise (expected p "digit");
    while read_digit p do
      ()
    done;
    true
  end

let read_number p =
  start_capture p;
  ignore (read_char p "-");
  let first_digit = p.current in
  if not (read_digit p) then raise (expected p "digit");
  if not (String.equal first_digit "0") then
    while read_digit p do
      ()
    done;
  ignore (read_fraction p);
  ignore (read_exponent p);
  Number (end_capture p)

let read_null p =
  read p;
  read_required_char p "u";
  read_required_char p "l";
  read_required_char p "l";
  Null

let read_true p =
  read p;
  read_required_char p "r";
  read_required_char p "u";
  read_required_char p "e";
  True

let read_false p =
  read p;
  read_required_char p "a";
  read_required_char p "l";
  read_required_char p "s";
  read_required_char p "e";
  False

let read_name p =
  if not (String.equal p.current "\"") then raise (expected p "name");
  read_string_internal p

let rec read_value p =
  match p.current with
  | "n" -> read_null p
  | "t" -> read_true p
  | "f" -> read_false p
  | "\"" -> String (read_string_internal p)
  | "[" -> read_array p
  | "{" -> read_object p
  | "-" | "0" | "1" | "2" | "3" | "4" | "5" | "6" | "7" | "8" | "9" -> read_number p
  | _ -> raise (expected p "value")

and read_array p =
  read p;
  let values = Vector.create () in
  skip_white_space p;
  if read_char p "]" then Array values
  else begin
    let rec elements () =
      skip_white_space p;
      Vector.append values (read_value p);
      skip_white_space p;
      if read_char p "," then elements ()
    in
    elements ();
    if not (read_char p "]") then raise (expected p "',' or ']'");
    Array values
  end

and read_object p =
  read p;
  let obj = new_object () in
  skip_white_space p;
  if read_char p "}" then obj
  else begin
    let rec members () =
      skip_white_space p;
      let name = read_name p in
      skip_white_space p;
      if not (read_char p ":") then raise (expected p "':'");
      skip_white_space p;
      object_add obj name (read_value p);
      skip_white_space p;
      if read_char p "," then members ()
    in
    members ();
    if not (read_char p "}") then raise (expected p "',' or '}'");
    obj
  end

let parse input =
  let p = { input; index = -1; line = 1; column = 0; current = ""; capture_buffer = ""; capture_start = -1 } in
  read p;
  skip_white_space p;
  let result = read_value p in
  skip_white_space p;
  if not (is_end_of_text p) then raise (error p "Unexpected character");
  result

let verify_result result =
  is_object result
  && (match get result "head" with Some v -> is_object v | None -> false)
  &&
  match get result "operations" with Some v -> is_array v && array_size v = 156 | None -> false

let make () = Benchmark.make ~benchmark:(fun () -> parse Json_data.rap_benchmark_minified) ~verify_result
