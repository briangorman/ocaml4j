(** Compiling a set of modules incrementally, and building a project's targets
   . *)

exception Failed of string

type modul = {
  name : string;  (** module name, capitalised *)
  ml : string option;  (** absolute source paths *)
  mli : string option;
}

val discover : string list -> modul list
(** Modules in the given source directories (recursively). Raises {!Failed} on two files
    defining one module, or on files the first release does not build ([.mll], [.mly]). *)

(** Task keys and dependency lists kept between builds, in [_build/ocaml4j.state.edn]. *)
module State : sig
  type t

  val load : string -> t
  val save : t -> unit
end

type env = {
  state : State.t;
  stdlib : string;
  prims : string option;
  verbose : bool;
}

val compile_modules :
  env -> obj_dir:string -> include_dirs:string list -> flags:string list -> modul list -> modul list
(** Compiles the modules into [obj_dir] and returns them in link order. A task whose inputs
    (source, flags, compiler, and the digests of the .cmi files it reads) are unchanged since
    the last build is skipped. Raises {!Failed} with the compiler's diagnostics. *)

val stdlib_dir : unit -> string
(** [-Docaml4j.stdlib], [OCAML4J_STDLIB], or the compiler's own standard library. *)

type outputs = {
  library : string option;  (** the .cma *)
  executables : (string * string) list;  (** name, .byte path *)
}

type lib = {
  lib_name : string;
  include_dir : string;  (** its .cmi files *)
  archives : string list;  (** .cma files, in link order *)
  dll_dirs : string list;  (** where its C stub libraries are, for linking and running *)
}
(** A library the project uses: the [Jvm] library, or a built opam package. *)

val build : ?verbose:bool -> ?libs:lib list -> Project.t -> Project.target -> outputs
(** Builds the target in [dir/_build]. [libs] are in dependency order. *)

val stats : unit -> int * int
(** Compile tasks run and skipped since the program started. *)
