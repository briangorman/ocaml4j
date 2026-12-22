(* Arrays held by a typed record's field without their ArrayBlock (core's TRec): a growable
   buffer's storage is then one object instead of two.

   A bare array is not an OCaml value, so it may only be where this pass put it: in a field, from
   Array.make directly or through a local, and in the array primitives that take one (Rt.raw...).
   Any other read of the field gives the array's wrapper, which the record keeps from then on. So
   nothing has to be known about the code that shares the record: there is no state in which
   another reader could see the bare array, or two wrappers of it.

   Bare arrays are only put in fields declared ['a array]. The gain is one object for each of many small
   buffers. A hash table's bucket array is one long-lived object, whose wrapper costs nothing, and
   reading fields that hold either form is slower: Hashtbl's lookups lost 8 to 20%.

   [marker] wraps the expressions that yield one: a field read and an Array.make. Every primitive
   that takes a bare array takes an ordinary one too. *)
open Clambda
module V = Backend_var
module VP = Backend_var.With_provenance

let marker = "%ocamljc_raw"
let mark u = Uprim (Pccall (Primitive.simple ~name:marker ~arity:1 ~alloc:true), [ u ], Debuginfo.none)

(* Locals bound to a bare array *)
let locals : (V.t, unit) Hashtbl.t = Hashtbl.create 16

let rec is_raw = function
  | Uprim (Pccall { prim_name; _ }, _, _) -> prim_name = marker
  | Uvar v -> Hashtbl.mem locals v
  | Uifthenelse (_, a, b) -> is_raw a || is_raw b
  | _ -> false

let is_blit label = String.starts_with ~prefix:"camlStdlib__Array.blit_" label

(* [field dbg ~set n]: a primitive reads (writes, if set) field n of a typed record, which may be an array.
   [buffer dbg n]: it writes a field declared ['a array].
   [block dbg mut shape n k]: the same for field k of a record of n fields being built.
   [maker dbg]: an Array.make whose elements are usually references. *)
let run ~map_children ~field ~buffer ~block ~maker body =
  Hashtbl.reset locals;
  let is_make = function
    | Uprim (Pccall { prim_name = "caml_make_vect" | "caml_array_make"; _ }, [ _; _ ], dbg) -> maker dbg
    | _ -> false
  in
  let is_read = function Uprim (Pfield (n, _, _), [ _ ], dbg) -> field dbg ~set:false n | _ -> false in
  (* every one of these takes a bare array, the ones typed for other elements out of line *)
  let is_access : Clambda_primitives.primitive -> bool = function
    | Parraylength k | Parrayrefu k | Parrayrefs k | Parraysetu k | Parraysets k -> k <> Lambda.Pfloatarray
    | _ -> false
  in
  (* a local's uses: only where a bare array may be, stored in a record at most once. A second
     store, or one in a loop, would put the array in two records. *)
  let confined ~stores v body =
    let is_v = function Uvar x -> V.same x v | _ -> false in
    let left = ref stores in
    let rec receiver ~loop u =
      match u with
      | Uvar _ when is_v u -> ()
      | Uifthenelse (c, a, b) -> go ~loop c; receiver ~loop a; receiver ~loop b
      | _ -> go ~loop u
    and go ~loop u =
      match u with
      | Uvar x | Uassign (x, _) when V.same x v -> raise Exit
      | Uprim (p, a :: rest, _) when is_access p ->
          receiver ~loop a;
          List.iter (go ~loop) rest
      | Udirect_apply (l, [ a; i; b; j; n ], _) when is_blit l ->
          receiver ~loop a; receiver ~loop b;
          List.iter (go ~loop) [ i; j; n ]
      | Uprim (Psetfield (n, _, _), [ r; x ], dbg) when is_v x && buffer dbg n ->
          if loop || !left = 0 then raise Exit;
          decr left;
          go ~loop r
      | Uclosure (fs, captures) ->
          List.iter (fun (f : ufunction) -> go ~loop:true f.body) fs;
          List.iter (go ~loop) captures
      | Uwhile (c, b) -> go ~loop:true c; go ~loop:true b
      | Ufor (_, a, b, _, c) -> go ~loop a; go ~loop b; go ~loop:true c
      | _ -> ignore (map_children (fun x -> go ~loop x; x) u)
    in
    match go ~loop:false body with () -> true | exception Exit -> false
  in
  let rec receiver u =
    match u with
    | Uifthenelse (c, a, b) -> Uifthenelse (go c, receiver a, receiver b)
    | _ when is_read u || is_make u -> mark (map_children go u)
    | _ -> go u
  and go u =
    match u with
    | Uprim (p, a :: rest, dbg) when is_access p ->
        Uprim (p, receiver a :: List.map go rest, dbg)
    | Udirect_apply (l, [ a; i; b; j; n ], dbg) when is_blit l ->
        Udirect_apply (l, [ receiver a; go i; receiver b; go j; go n ], dbg)
    | Uprim ((Psetfield (n, _, _) as p), [ r; x ], dbg) when is_make x && buffer dbg n ->
        Uprim (p, [ go r; receiver x ], dbg)
    (* a let rec's record is filled in by its own code (dummy_records) *)
    | Uprim ((Pccall { prim_name = "caml_update_dummy"; _ } as p), [ r; Uprim (b, args, d) ], dbg) ->
        Uprim (p, [ go r; Uprim (b, List.map go args, d) ], dbg)
    | Uprim ((Pmakeblock (_, mut, shape) as p), args, dbg) ->
        let n = List.length args in
        Uprim (p, List.mapi (fun k x -> if is_make x && block dbg mut shape n k then receiver x else go x) args, dbg)
    | Ulet (Immutable, k, vp, def, body)
      when (is_read def && confined ~stores:0 (VP.var vp) body)
           || (is_make def && confined ~stores:1 (VP.var vp) body) ->
        Hashtbl.replace locals (VP.var vp) ();
        Ulet (Immutable, k, vp, receiver def, go body)
    (* the functions of a closure are compiled, and rewritten, by themselves *)
    | Uclosure (fs, captures) -> Uclosure (fs, List.map go captures)
    | _ -> map_children go u
  in
  go body
