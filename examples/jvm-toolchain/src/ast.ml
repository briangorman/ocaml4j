open Sexplib0.Sexp_conv

type expr =
  | Num of int
  | Add of expr * expr
  | Mul of expr * expr
  | Neg of expr
[@@deriving sexp_of]
