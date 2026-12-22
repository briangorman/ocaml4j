(** The OCaml compiler, linked into the tool (compiler-libs) and called in-process. Every call starts from the same state, so calls for different packages don't
    affect each other. Not thread-safe: compiler-libs is global state. *)

type config = {
  stdlib : string;  (** directory of stdlib.cma and the stdlib .cmi files *)
  include_dirs : string list;
  flags : string list;  (** see {!supported_flags} *)
  prims : string option;  (** file listing the runtime's primitives, checked at link time *)
}

type result = { ok : bool; diagnostics : string  (** warnings and errors, as ocamlc prints them *) }

val supported_flags : string list

val check_flags : string list -> (unit, string) Stdlib.result
(** [Error msg] naming the first unsupported flag. *)

val interface : config -> source:string -> output_prefix:string -> result
(** [.mli] to [output_prefix.cmi] (and [.cmti] with [-bin-annot]). *)

val implementation : config -> source:string -> output_prefix:string -> result
(** [.ml] to [output_prefix.cmo] and, without an [.mli], [output_prefix.cmi]. *)

val library : config -> objects:string list -> output:string -> result
(** [.cmo] files into a [.cma]. *)

val link : config -> ?linkall:bool -> objects:string list -> output:string -> unit -> result
(** A bytecode program: stdlib.cma, [objects] ([.cma] and [.cmo], found on the include path or
    given as paths), std_exit.cmo. *)

val dependencies : config -> source:string -> (string list, string) Stdlib.result
(** Module names that the [.ml] or [.mli] file refers to (as ocamldep -modules), sorted. *)

val version : string
