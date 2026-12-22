(** Untyped access to Java from OCaml programs running on ocaml4j.

    Every Java value is an {!obj}. Methods, constructors and fields are looked
    up by name at run time; overloads are chosen from the run-time types of the
    arguments. OCaml ints become [java.lang.Long] and are narrowed to [int],
    [short] or [byte] parameters when the value fits. Exceptions thrown by Java
    code are raised as {!Java_exception}. *)

type obj
(** A reference to a Java object, or [null]. *)

exception Java_exception of obj
(** A Java exception (a [java.lang.Throwable]) thrown by called Java code. *)

(** {1 Null} *)

val null : obj
val is_null : obj -> bool

(** {1 Classes, objects and members} *)

val find_class : string -> obj
(** [find_class "java.util.ArrayList"] is the [java.lang.Class] object. *)

val new_ : string -> obj array -> obj
(** [new_ cls args] calls the constructor of class [cls] matching [args]. *)

val call : obj -> string -> obj array -> obj
(** [call o m args] calls instance method [m] of [o]. [void] methods return {!null}. *)

val call_static : string -> string -> obj array -> obj
(** [call_static cls m args] calls static method [m] of class [cls]. *)

val get_field : obj -> string -> obj
val set_field : obj -> string -> obj -> unit
val get_static : string -> string -> obj
val set_static : string -> string -> obj -> unit

val instance_of : obj -> string -> bool
val class_name : obj -> string
val equals : obj -> obj -> bool
val hash_code : obj -> int

val to_java_string : obj -> string
(** The result of [String.valueOf(o)] ([o.toString()], or ["null"]). *)

(** {1 Conversions} *)

val of_string : string -> obj
(** A [java.lang.String], decoding the OCaml string as UTF-8. *)

val to_string : obj -> string
(** The UTF-8 encoding of a [java.lang.String] (or other [CharSequence]). *)

val of_int : int -> obj
(** A [java.lang.Long]. *)

val to_int : obj -> int
(** Any [java.lang.Number] or [Character]. *)

val of_int32 : int32 -> obj
(** A [java.lang.Integer]. *)

val to_int32 : obj -> int32
val of_int64 : int64 -> obj
val to_int64 : obj -> int64
val of_float : float -> obj
(** A [java.lang.Double]. *)

val to_float : obj -> float
val of_bool : bool -> obj
val to_bool : obj -> bool
val of_char : char -> obj
val of_bytes : bytes -> obj
(** A copy as a Java [byte[]]. *)

val to_bytes : obj -> bytes
(** A copy of a Java [byte[]]. *)

val to_string_opt : obj -> string option
(** [None] for [null]. *)

(** {1 Java arrays} *)

val array_length : obj -> int
val array_get : obj -> int -> obj
val array_of_list : string -> obj list -> obj
(** [array_of_list "java.lang.String" xs] creates a Java array with that component type. *)

(** {1 Helpers} *)

val with_resource : obj -> (obj -> 'a) -> 'a
(** [with_resource r f] applies [f] to [r] and then calls [r.close()], even if [f] raises. *)

val iter : (obj -> unit) -> obj -> unit
(** Iterates over a [java.lang.Iterable] or [java.util.Iterator]. *)

val to_list : obj -> obj list
(** The elements of a [java.lang.Iterable] or [java.util.Iterator]. *)

val exception_message : obj -> string
(** [getMessage()] of a throwable, or its class name if there is no message. *)

(** {1 Java calling OCaml}

    Handlers run on whichever Java thread calls them; OCaml values they share
    must be protected as with domains ({!Mutex}, {!Atomic}). A handler raises
    [Not_found] for methods it does not implement (interface default methods
    then run their Java default). An OCaml exception escaping a handler is
    thrown to Java as [org.ocaml4j.core.OCamlException]; [Java_exception e]
    rethrows the original Java exception [e]. *)

val implement : string list -> (string -> obj array -> obj) -> obj
(** [implement interfaces handler] creates a Java object implementing
    [interfaces]; each method call [m(args)] calls [handler "m" args]. *)

val runnable : (unit -> unit) -> obj
(** A [java.lang.Runnable]. *)

val callable : (unit -> obj) -> obj
(** A [java.util.concurrent.Callable]. *)

val func : (obj -> obj) -> obj
(** A [java.util.function.Function]. *)

val consumer : (obj -> unit) -> obj
(** A [java.util.function.Consumer]. *)

val supplier : (unit -> obj) -> obj
(** A [java.util.function.Supplier]. *)

val extend :
  ?interfaces:string list -> ?overrides:string list ->
  string -> obj array -> (obj -> string -> obj array -> obj) -> obj
(** [extend ~overrides cls args handler] creates an instance of a generated
    subclass of class [cls], calling the superclass constructor matching
    [args]. The methods named in [overrides], and all abstract methods, call
    [handler this "m" args]. Overridden methods can call the superclass
    version with {!call_super}. *)

val call_super : obj -> string -> obj array -> obj
(** [call_super this m args] calls the superclass version of an overridden method. *)

(** {1 Typed objects}

    Generated bindings (ocamlj [bindgen]) give Java objects the type
    ['a typed], where ['a] is a polymorphic variant listing the object's class
    and all its supertypes, e.g.
    [[`Java_util_ArrayList of 'e | `Java_util_List of 'e | ... | `Java_lang_Object] typed].
    A method of [List] accepts [[> `Java_util_List of 'e] typed], so any subtype
    is accepted, and an upcast is a coercion: [(l :> Java.Lang.Object.t)]. *)

type -'a typed

val to_obj : _ typed -> obj
(** The untyped view of a typed object. *)

val unsafe_typed : obj -> 'a typed
(** Asserts the type of an untyped object; generated [cast] functions check it. *)

val is_null_typed : _ typed -> bool

val null_typed : 'a typed
(** Java's [null] as a typed object, for a parameter that accepts null (an unannotated one is
    not an [option]). *)

val same : _ typed -> _ typed -> bool
(** Java reference identity ([==] in Java). OCaml's [==] compares the OCaml wrappers,
    which differ between two fetches of the same Java object. *)

(** Java arrays. Elements of primitive arrays are OCaml values ([int] for
    [int[]], [byte[]], [short[]] and [char[]]; [int64] for [long[]]; [float];
    [bool]); elements of reference arrays are Java objects. *)
module Array : sig
  type 'e t = [ `Jvm_array of 'e -> 'e | `Java_lang_Object ] typed
  (** A Java array: an object (passed where Java expects an Object), whose element type is
      invariant (a [String[]] is not an [Object[]] that can be written to), and a valid type
      argument of generic classes ([(Thread.t, StackTraceElement.t Jvm.Array.t) Map.t]). *)

  val length : _ t -> int
  val get : 'e t -> int -> 'e
  val set : 'e t -> int -> 'e -> unit
  val to_list : 'e t -> 'e list

  val create : string -> int -> 'e t
  (** [create component n] creates an array of a Java type by name
      (["byte"], ["int"], ["java.lang.String"], ...). The element type is the
      caller's assertion. *)

  val of_list : string -> 'e list -> 'e t
  (** [of_list component elements] creates an array of a Java type by name
      (["byte"], ["int"], ["io.netty.channel.ChannelHandler"], ...) from OCaml values. *)

  val ints : int -> int t
  (** [ints n]: a new [int[]] of [n] zeros. *)

  val longs : int -> int64 t
  (** A new [long[]]. *)

  val doubles : int -> float t
  (** A new [double[]]. *)

  val booleans : int -> bool t
  (** A new [boolean[]]. *)

  val of_bytes : bytes -> int t
  (** A new [byte[]] with a copy of the bytes. *)

  val to_bytes : int t -> bytes
  (** A copy of a [byte[]]'s contents. *)

  val sub_bytes : int t -> int -> int -> bytes
  (** [sub_bytes a pos len] copies part of a [byte[]]. *)

  val of_obj : obj -> 'e t
  val to_obj : _ t -> obj
end

(** Entry points for generated bindings. Not meant to be called by hand. *)
module Raw : sig
  type member

  val member : string -> string -> string -> int -> string -> member
  (** [member class name descriptor kind spec]: see [org.ocaml4j.core.JavaMember]. *)

  external invoke : member -> Obj.t list -> Obj.t = "caml_jvm_invoke"

  external conv_in : string -> obj -> Obj.t = "caml_jvm_conv_in"
  (** Converts a callback argument by spec code. *)

  external conv_out : string -> Obj.t -> obj = "caml_jvm_conv_out"
  (** Converts a callback result by spec code. *)

  val implement : string list -> (string -> obj array -> obj) -> 'a typed

  val extend :
    string -> string list -> obj array -> (obj -> string -> obj array -> obj) -> 'a typed
  (** [extend class overrides ctor_args handler]. *)
end

(** A scheduler can handle this effect by resuming with the future's result
    or discontinuing with its exception. *)
type _ Effect.t += Await : obj -> obj Effect.t

(** Wait for a Java [Future]. An enclosing effect handler may suspend this
    fiber while the future is pending. Otherwise [Future.get] waits on the
    current Java thread, including virtual threads. *)
val await : obj -> obj
