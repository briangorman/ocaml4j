(** Maven dependencies, resolved by Apache Maven Resolver (called through [Jvm]) into
    [~/.m2/repository]. *)

exception Error of string

type artifact = {
  coords : string;  (** group:artifact:extension[:classifier]:version *)
  file : string;
  sha256 : string;
}

type repo = { id : string; url : string }

val central : repo

val resolve : repos:repo list -> (string * string * string) list -> artifact list
(** Transitive resolution of (group, artifact, version) with Maven 3's rules (runtime scope,
    optional dependencies left out, nearest wins). [repos] come before Maven Central. *)

val resolve_locked : repos:repo list -> (string * string) list -> artifact list
(** Exactly the given (coords, sha256) artifacts, no transitive resolution; a checksum that
    differs raises {!Error}. *)

val install : coords:string -> jar:string -> pom:string -> unit
(** Into the local repository. *)

val deploy : coords:string -> jar:string -> pom:string -> url:string -> unit
(** Credentials from [OCAML4J_REPOSITORY_USER] / [OCAML4J_REPOSITORY_PASSWORD]. *)
