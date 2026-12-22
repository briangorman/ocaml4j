(* ppxlib as a library: parse OCaml source, rewrite the AST with a traversal, build code with
   metaquot-free Ast_builder, and print it back. (ppx_deriving's output runs here too.) *)
open Ppxlib

type shape = Circle of float | Rect of { w : float; h : float } [@@deriving show, eq, ord]

let source = {|
let area = function
  | Circle r -> 3.14 *. r *. r
  | Rect { w; h } -> w *. h
let total shapes = List.fold_left (fun acc s -> acc +. area s) 0. shapes
let () = print_endline (string_of_float (total [Circle 1.; Rect {w = 2.; h = 3.}]))
|}

(* Rename every identifier [area] to [surface] and double every float literal. *)
let rewrite =
  object
    inherit Ast_traverse.map as super
    method! expression e =
      match e.pexp_desc with
      | Pexp_constant (Pconst_float (f, None)) ->
          Ast_builder.Default.efloat ~loc:e.pexp_loc (string_of_float (2. *. float_of_string f))
      | Pexp_ident ({ txt = Lident "area"; _ } as id) -> { e with pexp_desc = Pexp_ident { id with txt = Lident "surface" } }
      | _ -> super#expression e
    method! pattern p =
      match p.ppat_desc with
      | Ppat_var ({ txt = "area"; _ } as v) -> { p with ppat_desc = Ppat_var { v with txt = "surface" } }
      | _ -> super#pattern p
  end

let () =
  let ast = Parse.implementation (Lexing.from_string source) in
  Printf.printf "%d structure items\n" (List.length ast);
  let ast = rewrite#structure ast in
  let loc = Location.none in
  let extra = Ast_builder.Default.(pstr_value ~loc Nonrecursive
      [ value_binding ~loc ~pat:(pvar ~loc "answer") ~expr:(eint ~loc 42) ]) in
  Format.printf "%a@." Pprintast.structure (ast @ [ extra ]);
  let names = object
      inherit [string list] Ast_traverse.fold
      method! pattern p acc = match p.ppat_desc with Ppat_var v -> v.txt :: acc | _ -> acc
    end in
  print_endline (String.concat "," (List.rev (names#structure ast [])));
  print_endline (show_shape (Rect { w = 1.; h = 2. }));
  Printf.printf "equal: %b, compare: %d\n" (equal_shape (Circle 1.) (Circle 1.)) (compare_shape (Circle 1.) (Rect { w = 0.; h = 0. }))
