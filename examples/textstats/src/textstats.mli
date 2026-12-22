(** Small text statistics, used from OCaml (as a library from Maven) and from Java. *)

val words : string -> string list
(** Words: maximal runs of letters and digits. *)

val word_count : string -> int
val longest_word : string -> string
(** The first longest word, or [""]. *)

val mean_length : string -> float
(** Mean word length, 0. for no words. *)

val is_palindrome : string -> bool
(** Ignoring case and anything that is not a letter or digit. *)
