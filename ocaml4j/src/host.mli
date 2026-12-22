(** The host platform, through Java APIs: files, digests, processes and
    system properties. Paths are strings; [Fs] functions raise {!Error} with the path in the
    message. *)

exception Error of string

module Fs : sig
  val exists : string -> bool
  val is_dir : string -> bool
  val is_file : string -> bool
  val mkdirs : string -> unit
  val read : string -> string
  val write : string -> string -> unit
  (** Writes atomically (a temporary file in the same directory, then a move). *)

  val write_if_changed : string -> string -> bool
  (** Leaves the file untouched (and its time) when the contents are equal. Returns whether it wrote. *)

  val copy : string -> string -> unit
  val delete_tree : string -> unit
  val list : string -> string list
  (** Names in the directory, sorted. *)

  val walk : string -> string list
  (** Regular files below the directory, relative to it, sorted, with '/' separators. *)

  val absolute : string -> string
  val relative : string -> string -> string
  (** [relative base p]. *)

  val concat : string list -> string
end

val sha256 : string -> string
(** Hex digest of the bytes. *)

val sha256_file : string -> string

val run_process : ?cwd:string -> ?env:(string * string) list -> ?log:string -> string list -> int
(** Runs a command with inherited standard streams, or with its output appended to [log]; the
    exit status. [env] is added to this process's environment. *)

val process_output : string list -> int * string
(** Runs a command and returns its exit status and its output (standard output and error). *)

val java_home : unit -> string
val property : string -> string option
val getenv : string -> string option
val user_home : unit -> string
val class_path : unit -> string list
val jvm_options : unit -> string list
(** The options this JVM was started with ([-Xmx...], [--add-exports ...]), to start children alike. *)

val primitives : unit -> string list
(** The primitives this runtime implements (as [ocamlj -p]). *)

val processors : unit -> int
