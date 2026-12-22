(** EDN (extensible data notation, https://github.com/edn-format/edn): the format of
    [project.edn] and [project.lock.edn]. *)

type t =
  | Nil
  | Bool of bool
  | Int of int
  | Float of float
  | String of string
  | Char of int  (** a Unicode code point *)
  | Keyword of string  (** [:a] is [Keyword "a"], [:mvn/version] is [Keyword "mvn/version"] *)
  | Symbol of string
  | List of t list
  | Vector of t list
  | Map of (t * t) list  (** in source order; keys are distinct *)
  | Set of t list
  | Tagged of string * t  (** [#inst "..."] is [Tagged ("inst", String "...")] *)

type pos = { line : int; col : int }

exception Parse_error of pos * string

val of_string : string -> t
(** Reads exactly one value (surrounded by whitespace and comments). Raises {!Parse_error}. *)

val of_string_many : string -> t list

val to_string : t -> string
(** Compact form, on one line. *)

val pretty : t -> string
(** Readable form: maps and vectors that don't fit on a line get one entry per line. Output is
    deterministic, so lockfiles diff well. *)

val equal : t -> t -> bool
(** Value equality: maps and sets compare regardless of order. *)

(** {1 Access, for reading configuration} *)

val find : t -> t -> t option
(** [find map key]. *)

val kw : string -> t
val sym : string -> t
val str : string -> t

val type_name : t -> string
(** ["string"], ["map"], ... for error messages. *)
