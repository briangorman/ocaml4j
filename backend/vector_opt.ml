(* Delay allocation of an initially empty buffer until a conditional call
   actually needs its identity. The record may escape from that call, so all
   subsequent reads consult the same object. Only constants may be replayed. *)
open Clambda
module V = Backend_var
module VP = Backend_var.With_provenance

(* Expose tiny buffer constructors and their zero-argument factory wrappers
   to Closure, including factories in another unit. *)
let constructor (f : Lambda.lfunction) =
  let open Lambda in
  match f.body with
  | Lprim (Pmakeblock (0, Mutable, _),
           Lprim (Pmakearray _, [], _) :: rest, _) ->
      List.length rest <= 4 &&
      List.for_all (function Lconst _ | Lvar _ -> true | _ -> false) rest
  | Lapply { ap_func = Lprim (Pfield _, [Lprim (Pgetglobal _, [], _)], _);
             ap_args = [Lconst (Const_int 0)]; _ } ->
      List.length f.params = 1
  | _ -> false

let run map_children body =
  let children go = function
    | Uclosure (fs, captures) -> Uclosure (fs, List.map go captures)
    | tree -> map_children go tree
  in
  let delay vp init args body =
    let v = VP.var vp and fields = Array.of_list args in
    let budget = ref 256 and calls = ref 0 and reads = ref 0 in
    let absent = Uprim (Pisint, [Uvar v], Debuginfo.none) in
    let rec replace conditional u =
      decr budget;
      if !budget < 0 then raise Exit;
      match u with
      | Uprim (Pfield (i, _, _), [Uvar x], _) when V.same x v ->
          if i < 0 || i >= Array.length fields then raise Exit;
          incr reads;
          Uifthenelse (absent, fields.(i), u)
      | Udirect_apply (label, args, dbg) when conditional ->
          let arg = function
            | Uvar x when V.same x v ->
                incr calls;
                Uifthenelse (absent, Usequence (Uassign (v, init), Uvar v), Uvar v)
            | e -> replace conditional e
          in
          Udirect_apply (label, List.map arg args, dbg)
      | Uvar x | Uassign (x, _) when V.same x v -> raise Exit
      | Uifthenelse (c, t, e) ->
          Uifthenelse (replace conditional c, replace true t, replace true e)
      | Uwhile (c, b) -> Uwhile (replace conditional c, replace true b)
      | _ -> children (replace conditional) u
    in
    let b = replace false body in
    if !calls <> 1 || !reads = 0 then raise Exit;
    Ulet (Mutable, Pgenval, vp, Uconst (Uconst_int 0), b)
  in
  let rec go u =
    match children go u with
    | Ulet (Immutable, _, vp,
            (Uprim (Pmakeblock (0, Mutable, _),
                    (Uconst (Uconst_ref (_, Some (Uconst_block (0, [])))) :: rest as args), _) as init),
            body) as original
      when List.length rest <= 4 &&
           List.for_all (function Uconst (Uconst_int _) -> true | _ -> false) rest ->
        (try delay vp init args body with Exit -> original)
    | u -> u
  in
  go body
