(** Downloads, checksums and archives, with Java's HttpClient, MessageDigest and Apache
    Commons Compress. *)

exception Error of string

val download : url:string -> dest:string -> unit
(** To [dest] (written atomically). [file://] URLs and plain paths are copied. *)

val download_all : (string * string) list -> unit
(** [(url, dest)] pairs, concurrently. *)

val check : file:string -> string list -> unit
(** Checks opam-style checksums (["sha256=..."], ["sha512=..."], ["md5=..."]); the strongest
    one present is verified. Raises {!Error} on a mismatch. *)

val digest : string -> file:string -> string
(** [digest "sha256" ~file] (also ["sha512"], ["md5"]), hex. *)

val extract : archive:string -> dest:string -> string
(** Unpacks a .tar.gz / .tgz / .tbz / .tar.bz2 / .tar.xz / .txz / .tar / .zip into [dest] and
    returns the source root: [dest]'s only directory if the archive has one top-level directory,
    else [dest]. Entries escaping [dest] are refused. *)
