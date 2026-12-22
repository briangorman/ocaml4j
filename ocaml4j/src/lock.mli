(** [project.lock.edn]: the exact dependencies of a project.

    {v
{:version 1
 :ocaml "5.5.2"
 :deps-key "<sha256 of the dependency configuration in project.edn>"
 :mvn [{:coords "org.postgresql:postgresql:jar:42.7.4" :sha256 "..."} ...]
 :opam [{:name "yojson" :version "2.2.2" :opam-sha256 "..." :url "..." :checksum ["sha256=..."] :deps [...]} ...]}
    v} *)

type opam_entry = {
  name : string;
  version : string;
  opam_sha256 : string;  (** digest of its opam file, kept in the cache (~/.ocaml4j/opam) *)
  url : string;  (** source archive; empty for packages without one (conf-*, seq.base) *)
  checksum : string list;
  deps : string list;
}

type t = { deps_key : string; mvn : (string * string) list; opam : opam_entry list }

val deps_key : Project.t -> string
(** Changes when the dependencies, repositories or overrides in project.edn change. *)

val file : Project.t -> string
val read : Project.t -> t option
val write : Project.t -> t -> unit
val is_current : Project.t -> t -> bool
