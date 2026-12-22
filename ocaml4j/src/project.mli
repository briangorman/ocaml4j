(** The project model, read from [project.edn].

    {v
{:name "example"
 :version "0.1.0"
 :paths ["src"]                                  ; library sources, default ["src"]
 :deps {yojson {:opam/version "2.2.2"}            ; opam package (version optional)
        org.apache.kafka/kafka-clients {:mvn/version "3.9.0"}
        mylib {:local/root "../mylib"}}           ; another ocaml4j project
 :targets {:app {:type :executable :main "Main"}
           :lib {:type :library}
           :test {:type :test :paths ["test"] :deps {...}}}
 :release {:type :uberjar :target :app}
 :flags ["-w" "+a-4-40-41-42-44-45-70"]           ; extra ocamlc flags
 :mvn/repos {"central" {:url "https://repo1.maven.org/maven2/"}}
 :opam/repos {"opam" {:url "https://opam.ocaml.org"}}
 :jvm/overrides ["overrides"]}                    ; extra JVM override directories
    v} *)

type dep_source =
  | Opam of { version : string option }
  | Maven of { group : string; artifact : string; version : string }
  | Local of { root : string }  (** relative to the project directory *)

type dep = { dep_name : string; source : dep_source }

type target_kind = Executable | Library | Test

type target = {
  target_name : string;  (** the keyword, without ':' *)
  kind : target_kind;
  main : string option;  (** module name of the entry point *)
  paths : string list;  (** source directories: the project's, plus a test target's own *)
  target_deps : dep list;  (** extra dependencies of this target *)
}

type release_type = Bytecode | Library_release | Jar | Uberjar | Maven_release

type release = { release_type : release_type; release_target : string option }

type repo = { repo_name : string; url : string }

type t = {
  name : string;
  version : string;
  dir : string;  (** directory containing project.edn *)
  paths : string list;
  deps : dep list;
  targets : target list;  (** in project.edn order; a default [:app] or [:lib] if none *)
  release : release option;
  flags : string list;
  mvn_repos : repo list;  (** user repositories, before Maven Central *)
  opam_repos : repo list;  (** default: opam.ocaml.org *)
  overrides : string list;
}

exception Invalid of string
(** A message naming the file and the offending key, e.g.
    ["project.edn: :targets :app :type must be one of :executable, :library, :test"]. *)

val of_edn : dir:string -> file:string -> Edn.t -> t
val load : string -> t
(** [load dir] reads [dir/project.edn]. *)

val release_type_of_string : string -> release_type option
val string_of_release_type : release_type -> string
val find_target : t -> string -> target option
val opam_deps : dep list -> (string * string option) list
val maven_deps : dep list -> (string * string * string) list
