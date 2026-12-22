type obj

exception Java_exception of obj

external null_ : unit -> obj = "caml_jvm_null"
external is_null : obj -> bool = "caml_jvm_is_null"
external find_class : string -> obj = "caml_jvm_find_class"
external new_ : string -> obj array -> obj = "caml_jvm_new"
external call : obj -> string -> obj array -> obj = "caml_jvm_call"
external call_static : string -> string -> obj array -> obj = "caml_jvm_call_static"
external get_field : obj -> string -> obj = "caml_jvm_get_field"
external set_field : obj -> string -> obj -> unit = "caml_jvm_set_field"
external get_static : string -> string -> obj = "caml_jvm_get_static"
external set_static : string -> string -> obj -> unit = "caml_jvm_set_static"
external instance_of : obj -> string -> bool = "caml_jvm_instance_of"
external class_name : obj -> string = "caml_jvm_class_name"
external equals : obj -> obj -> bool = "caml_jvm_equals"
external hash_code : obj -> int = "caml_jvm_hash_code"
external to_java_string : obj -> string = "caml_jvm_to_java_string"
external of_string : string -> obj = "caml_jvm_of_string"
external to_string : obj -> string = "caml_jvm_to_string"
external of_int : int -> obj = "caml_jvm_of_int"
external to_int : obj -> int = "caml_jvm_to_int"
external of_int32 : int32 -> obj = "caml_jvm_of_int32"
external to_int32 : obj -> int32 = "caml_jvm_to_int32"
external of_int64 : int64 -> obj = "caml_jvm_of_int64"
external to_int64 : obj -> int64 = "caml_jvm_to_int64"
external of_float : float -> obj = "caml_jvm_of_float"
external to_float : obj -> float = "caml_jvm_to_float"
external of_bool : bool -> obj = "caml_jvm_of_bool"
external to_bool : obj -> bool = "caml_jvm_to_bool"
external of_char : char -> obj = "caml_jvm_of_char"
external of_bytes : bytes -> obj = "caml_jvm_of_bytes"
external to_bytes : obj -> bytes = "caml_jvm_to_bytes"
external array_length : obj -> int = "caml_jvm_array_length"
external array_get : obj -> int -> obj = "caml_jvm_array_get"
external array_of_list : string -> obj list -> obj = "caml_jvm_array_of_list"

external implement : string list -> (string -> obj array -> obj) -> obj = "caml_jvm_implement"
external extend_ :
  string -> string list -> string list -> obj array -> (obj -> string -> obj array -> obj) -> obj
  = "caml_jvm_extend"

let null = null_ ()

let () = Callback.register_exception "Jvm.Java_exception" (Java_exception null)

let to_string_opt o = if is_null o then None else Some (to_string o)

let with_resource r f =
  match f r with
  | v -> ignore (call r "close" [||]); v
  | exception e ->
    (try ignore (call r "close" [||]) with _ -> ());
    raise e

let iterator o =
  if instance_of o "java.util.Iterator" then o else call o "iterator" [||]

let iter f o =
  let it = iterator o in
  while to_bool (call it "hasNext" [||]) do
    f (call it "next" [||])
  done

let to_list o =
  let acc = ref [] in
  iter (fun x -> acc := x :: !acc) o;
  List.rev !acc

let exception_message e =
  let m = call e "getMessage" [||] in
  if is_null m then class_name e else to_string m

let () =
  Printexc.register_printer (function
    | Java_exception e ->
      Some (Printf.sprintf "Jvm.Java_exception(%s: %s)" (class_name e) (exception_message e))
    | _ -> None)

let runnable f =
  implement [ "java.lang.Runnable" ] (fun name _ ->
    match name with "run" -> f (); null | _ -> raise Not_found)

let callable f =
  implement [ "java.util.concurrent.Callable" ] (fun name _ ->
    match name with "call" -> f () | _ -> raise Not_found)

let func f =
  implement [ "java.util.function.Function" ] (fun name args ->
    match name with "apply" -> f args.(0) | _ -> raise Not_found)

let consumer f =
  implement [ "java.util.function.Consumer" ] (fun name args ->
    match name with "accept" -> f args.(0); null | _ -> raise Not_found)

let supplier f =
  implement [ "java.util.function.Supplier" ] (fun name _ ->
    match name with "get" -> f () | _ -> raise Not_found)

let extend ?(interfaces = []) ?(overrides = []) cls args handler =
  extend_ cls interfaces overrides args handler

let call_super this name args = call this ("super$" ^ name) args

type 'a typed = obj

let to_obj o = o
let unsafe_typed o = o
let is_null_typed o = is_null o
let null_typed = null

external same_ : obj -> obj -> bool = "caml_jvm_same"
let same a b = same_ a b

module Array = struct
  type 'e t = [ `Jvm_array of 'e -> 'e | `Java_lang_Object ] typed

  external length : obj -> int = "caml_jvm_array_length"
  external get_raw : obj -> int -> Obj.t = "caml_jvm_array_get_typed"
  external set_raw : obj -> int -> Obj.t -> unit = "caml_jvm_array_set_typed"
  external create : string -> int -> obj = "caml_jvm_array_create"
  external of_bytes : bytes -> obj = "caml_jvm_of_bytes"
  external to_bytes : obj -> bytes = "caml_jvm_to_bytes"
  external sub_bytes : obj -> int -> int -> bytes = "caml_jvm_sub_bytes"

  let get a i = Obj.obj (get_raw a i)
  let set a i v = set_raw a i (Obj.repr v)
  let to_list a = List.init (length a) (get a)
  let of_list component l =
    let a = create component (List.length l) in
    List.iteri (fun i v -> set_raw a i (Obj.repr v)) l;
    a

  let ints n = create "int" n
  let longs n = create "long" n
  let doubles n = create "double" n
  let booleans n = create "boolean" n

  let of_obj o = o
  let to_obj o = o
end

module Raw = struct
  type member = obj

  external member : string -> string -> string -> int -> string -> member = "caml_jvm_member"
  external invoke : member -> Obj.t list -> Obj.t = "caml_jvm_invoke"
  external conv_in : string -> obj -> Obj.t = "caml_jvm_conv_in"
  external conv_out : string -> Obj.t -> obj = "caml_jvm_conv_out"

  let implement = implement
  let extend cls overrides args handler = extend_ cls [] overrides args handler
end

type _ Effect.t += Await : obj -> obj Effect.t

let await future =
  if to_bool (call future "isDone" [||]) then call future "get" [||]
  else
    match Effect.perform (Await future) with
    | result -> result
    | exception Effect.Unhandled (Await pending) when pending == future ->
        call future "get" [||]
