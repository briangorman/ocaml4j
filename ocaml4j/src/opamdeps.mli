(** opam dependencies without opam: repository indexes downloaded and
    unpacked by the tool, package files read with opam-format, versions chosen by
    opam-0install's solver for OCaml 5.5.2 on this platform. *)

exception Error of string

val cache_dir : unit -> string
(** [OCAML4J_CACHE], or [~/.ocaml4j]. *)

type repo

val repo : refresh:bool -> Project.repo -> repo
(** An http(s) repository's [index.tar.gz] is downloaded (when missing, or always with
    [refresh]) and unpacked under the cache; a directory (or [file://] URL) is read in place. *)

val provided : string list
(** The compiler and the [base-*] packages, which the toolchain provides. They resolve with
    their dependencies removed and are not built. *)

val platform_var : string -> string option
(** opam's platform variables ([os], [arch], ...) for this JVM. *)

type selection = {
  name : string;
  version : string;
  opam_file : string;  (** path of the package's opam file in the repository *)
  url : string;
  checksum : string list;
  deps : string list;  (** selected packages it needs, not counting provided ones *)
}

val solve : repo list -> (string * string option) list -> selection list
(** Chooses versions for the (package, version constraint) requests and everything they need,
    in dependency order. A constraint is an exact version or an opam formula such as [">= 2.0"].
    Raises {!Error} with the solver's explanation. *)
