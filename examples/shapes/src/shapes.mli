(** Geometry, used from Java through a typed facade. *)

type point = { x : float; y : float }

type shape =
  | Circle of point * float
  | Rect of { corner : point; width : float; height : float }
  | Polygon of point list
  | Empty

type 'a tree = Leaf | Node of 'a tree * 'a * 'a tree

type labelled = { label : string; shape : shape; tags : string list; weight : int option }

type counter
(** A mutable counter, opaque to Java. *)

val area : shape -> float
val perimeter : shape -> float
val bounding_box : shape -> (point * point) option
val largest : shape list -> shape option
val describe : labelled -> string
val label_all : string -> shape list -> labelled list
val scale : by:float -> shape -> shape
val make_counter : ?start:int -> unit -> counter
val next : counter -> int
val tree_of_list : int list -> int tree
val tree_map : ('a -> 'b) -> 'a tree -> 'b tree
val tree_to_list : 'a tree -> 'a list
val apply_twice : (int -> int) -> int -> int
val adder : int -> int -> int
val combine : (string -> int -> string) -> string list -> string
val char_code : char -> int
val sum_floats : float array -> float
val fail_with : string -> unit
val version : string
val java_string_length : Java.Lang.String.t -> int

exception Invalid_radius of string * float
exception No_shape
exception Bad_point of { index : int; point : point }
val check_radius : float -> unit
val check_point : int -> point -> unit

module type Transform = sig
  val offset : int
  val apply : int -> int
end
module Increment : Transform
module Twice (X : Transform) : Transform
