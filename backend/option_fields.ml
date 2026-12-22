(* Options held by a typed record's field without their block (core's TRec.opts): [r.f <- Some x]
   stores x. The record knows which of its fields may hold one, so any other reader gets an option,
   made at the first such read and kept in the field (it is the same value each time).

   Here: [Some x] stored as it is made ([bare]), and reads whose value is only matched, which take
   what the field holds ([raw], then [some] for its x). *)
open Clambda
module P = Clambda_primitives
module V = Backend_var
module VP = Backend_var.With_provenance

let prim name = P.Pccall (Primitive.simple ~name ~arity:1 ~alloc:true)
let bare_marker = "%ocamljc_bare"
let some_marker = "%ocamljc_some"
let some u = Uprim (prim some_marker, [ u ], Debuginfo.none)

let bare_payload = function
  | Uprim (P.Pccall { prim_name; _ }, [ x ], _) when prim_name = bare_marker -> Some x
  | _ -> None

(* [field dbg ~set n]: a primitive reads (writes, if set) field n of a typed record, an option.
   [block dbg mut shape n k]: field k of a typed record of n fields being built is one. *)
let run ~map_children ~field ~block body =
  let is_read = function Uprim (P.Pfield (n, _, _), [ _ ], dbg) -> field dbg ~set:false n | _ -> false in
  let bare = function
    | Uprim (P.Pmakeblock (0, Immutable, _), [ x ], d) -> Uprim (prim bare_marker, [ x ], d)
    | u -> u
  in
  let matched v body =
    let rec go u =
      match u with
      | Uprim (P.Pisint, [ Uvar x ], _) when V.same x v -> u
      | Uprim (P.Pfield (0, _, _), [ Uvar x ], _) when V.same x v -> some (Uvar v)
      | Uifthenelse (Uvar x, a, b) when V.same x v -> let a = go a in Uifthenelse (Uvar v, a, go b)
      | Uvar x | Uassign (x, _) when V.same x v -> raise Exit
      | Uclosure (fs, captures) -> Uclosure (fs, List.map go captures)
      | _ -> map_children go u
    in
    match go body with b -> Some b | exception Exit -> None
  in
  let rec go u =
    let raw read = Raw_storage.mark (map_children go read) in
    match u with
    | Uprim (P.Pisint, [ r ], d) when is_read r -> Uprim (P.Pisint, [ raw r ], d)
    | Uprim (P.Pfield (0, _, _), [ r ], _) when is_read r -> some (raw r)
    | Ulet (Immutable, k, vp, r, body) when is_read r -> (
        match matched (VP.var vp) body with
        | Some b -> Ulet (Immutable, Lambda.Pgenval, vp, raw r, go b)
        | None -> Ulet (Immutable, k, vp, map_children go r, go body))
    | Uprim ((P.Psetfield (n, _, Assignment) as p), [ r; x ], dbg) when field dbg ~set:true n ->
        Uprim (p, [ go r; bare (go x) ], dbg)
    (* a let rec's record is filled in by its own code (dummy_records) *)
    | Uprim ((P.Pccall { prim_name = "caml_update_dummy"; _ } as p), [ r; Uprim (b, args, d) ], dbg) ->
        Uprim (p, [ go r; Uprim (b, List.map go args, d) ], dbg)
    | Uprim ((P.Pmakeblock (_, mut, shape) as p), args, dbg) ->
        let n = List.length args in
        Uprim (p, List.mapi (fun k x -> let x = go x in if block dbg mut shape n k then bare x else x) args, dbg)
    | Uclosure (fs, captures) -> Uclosure (fs, List.map go captures)
    | _ -> map_children go u
  in
  go body
