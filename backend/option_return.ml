(* Options that are matched as soon as they are made, across calls. A function whose results are all
   [None] or [Some x] built at its end (find_opt and the like) has a second version, for the callers
   that only match the result: it returns x itself, and null for None. No OCaml value is null, so
   the two cannot be confused, whatever x is: another option, an int, an exception.

   The same for the options a caller makes itself, in the branches of a binding that it then matches.

   Any variant with one constant constructor and whose first other constructor has one argument is the
   same to this code as an option. *)
open Clambda
module P = Clambda_primitives
module V = Backend_var
module VP = Backend_var.With_provenance

let max_size = 300

let prim name arity = P.Pccall (Primitive.simple ~name ~arity ~alloc:true)
let none_marker = "%ocamljc_none"
let is_none_marker = "%ocamljc_is_none"
let none = Uprim (prim none_marker 0, [], Debuginfo.none)
let is_none u = Uprim (prim is_none_marker 1, [ u ], Debuginfo.none)

(* x as the value of [Some x]. Its evaluation is not a tail call there, and must not become one: the
   callers rely on the function's facts (a call it defers would escape them). *)
let payload_marker = "%ocamljc_payload"
let payload = function
  | (Uvar _ | Uconst _) as x -> x
  | x -> Uprim (prim payload_marker 1, [ x ], Debuginfo.none)

(* The label of the second version *)
let variant label = label ^ "_o"

(* [results ~producer u]: u with null or x for its option; Exit if its value can be another one's.
   [made]: it makes one, or calls a function that does. *)
let results ~producer ~made u =
  let rec go u =
    match u with
    | Uconst (Uconst_int 0) -> none
    | Uconst (Uconst_ref (_, Some (Uconst_block (0, [ c ])))) -> Uconst c
    | Uprim (P.Pmakeblock (0, Immutable, _), [ x ], _) -> made := true; payload x
    | Udirect_apply (l, args, d) when producer l -> made := true; Udirect_apply (variant l, args, d)
    | Ulet (m, k, v, d, b) -> Ulet (m, k, v, d, go b)
    | Uphantom_let (v, d, b) -> Uphantom_let (v, d, go b)
    | Usequence (a, b) -> Usequence (a, go b)
    | Uifthenelse (c, a, b) -> let a = go a in Uifthenelse (c, a, go b)
    | Uswitch (e, sw, d) ->
        Uswitch (e, { sw with us_actions_consts = Array.map go sw.us_actions_consts;
                              us_actions_blocks = Array.map go sw.us_actions_blocks }, d)
    | Ustringswitch (e, cases, d) -> Ustringswitch (e, List.map (fun (s, a) -> (s, go a)) cases, Option.map go d)
    | Ucatch (n, ids, b, h) -> let b = go b in Ucatch (n, ids, b, go h)
    | Utrywith (b, v, h) -> let b = go b in Utrywith (b, v, go h)
    | Ustaticfail _ | Uunreachable | Uprim (P.Praise _, _, _) -> u
    | _ -> raise Exit
  in
  go u

(* The functions among [funs] that have the second version. [imported label]: another unit's does. *)
let producers ~iter_children ~imported (funs : ufunction list) =
  let set = Hashtbl.create 16 in
  let small u =
    let n = ref 0 in
    let rec go u =
      incr n;
      if !n > max_size then raise Exit;
      (match u with Uclosure _ -> raise Exit | _ -> ());
      iter_children go u
    in
    match go u with () -> true | exception Exit -> false
  in
  let holds producer (f : ufunction) =
    let made = ref false in
    match results ~producer ~made f.body with _ -> !made | exception Exit -> false
  in
  List.iter
    (fun (f : ufunction) ->
      if f.return <> Lambda.Pintval && List.length f.params = abs f.arity && holds (fun _ -> true) f && small f.body then
        Hashtbl.replace set f.label f)
    funs;
  let producer l = Hashtbl.mem set l || imported l in
  let changed = ref true in
  while !changed do
    changed := false;
    Hashtbl.filter_map_inplace
      (fun _ f -> if holds producer f then Some f else begin changed := true; None end)
      set
  done;
  set

let second_version ~producer (f : ufunction) =
  { f with label = variant f.label; body = results ~producer ~made:(ref false) f.body }

(* [body], where v is only matched, with v the payload or null *)
let matched ~map_children v body =
  let rec go u =
    match u with
    | Uprim (P.Pisint, [ Uvar x ], _) when V.same x v -> is_none (Uvar v)
    | Uprim (P.Pfield (0, _, _), [ Uvar x ], _) when V.same x v -> Uvar v
    | Uifthenelse (Uvar x, a, b) when V.same x v -> let a = go a in Uifthenelse (is_none (Uvar v), go b, a)
    | Uvar x | Uassign (x, _) when V.same x v -> raise Exit
    | Uclosure (fs, captures) -> Uclosure (fs, List.map go captures)
    | _ -> map_children go u
  in
  go body

let run ~map_children ~producer body =
  let convert def use =
    let made = ref false in
    match results ~producer ~made def with
    | def when !made -> (try Some (use def) with Exit -> None)
    | _ | (exception Exit) -> None
  in
  let rec go u =
    match u with
    | Uclosure (fs, captures) -> Uclosure (fs, List.map go captures)
    | _ -> (
        let u = map_children go u in
        let converted =
          match u with
          | Ulet (Immutable, _, vp, def, body) ->
              convert def (fun def ->
                  Ulet (Immutable, Lambda.Pgenval, vp, def, matched ~map_children (VP.var vp) body))
          | Uprim (P.Pisint, [ (Udirect_apply _ as def) ], _) -> convert def is_none
          | _ -> None
        in
        Option.value converted ~default:u)
  in
  go body
