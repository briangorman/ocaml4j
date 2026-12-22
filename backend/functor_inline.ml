(* Functor applications, expanded where they are made. Closure never inlines a function that defines
   functions, so every function of [Map.Make (K)] would reach [K.compare] through its environment,
   and the program would call the instance's functions as unknown closures. Expanded in Lambda,
   before Closure, the argument is a known block and the instance's functions are toplevel ones:
   all of these calls are direct, and Closure can inline the small ones.

   Only at toplevel (code that runs once), when the functor is closed (or only uses such functors), its body only defines things
   (it cannot raise, so a backtrace cannot miss the functor's frame) and the copies are of bounded
   size. Other applications stay calls.

   A functor is found by the label Closure gives it: for another unit's, from the approximation in
   its .cmx, which follows coercions and aliases. The bodies travel in the .cmx's facts. *)
open Lambda

let max_size = 6_000         (* one application, with those in it *)
let max_unit_size = 30_000   (* all of a unit's *)

let size lam =
  let n = ref 0 in
  let rec go l = incr n; iter_head_constructor go l in
  go lam;
  !n

(* A functor, and the labels of the unit's other functors that it applies: one seen through a
   signature is a wrapper that applies the original and selects the fields. *)
type def = { lf : lfunction; uses : (Ident.t * string) list }

(* The functors of the unit being compiled, for its .cmx, by label *)
let exported : (string * def) list ref = ref []

let line_prefix = "#L "

let escape s =
  let b = Buffer.create (String.length s + 64) in
  String.iter
    (function '\n' -> Buffer.add_string b "\\n" | '\\' -> Buffer.add_string b "\\\\" | c -> Buffer.add_char b c)
    s;
  Buffer.contents b

let unescape s =
  let b = Buffer.create (String.length s) in
  let rec go i =
    if i < String.length s then
      if s.[i] = '\\' then begin
        Buffer.add_char b (if s.[i + 1] = 'n' then '\n' else '\\');
        go (i + 2)
      end
      else begin Buffer.add_char b s.[i]; go (i + 1) end
  in
  go 0;
  Buffer.contents b

let export () =
  List.filter_map
    (fun (label, def) ->
      match Marshal.to_string def [] with
      | s -> Some (line_prefix ^ label ^ " " ^ escape s)
      | exception _ -> None)
    !exported

let import_line line =
  let p = String.length line_prefix in
  if not (String.starts_with ~prefix:line_prefix line) then None
  else
    let sp = String.index_from line p ' ' in
    let label = String.sub line p (sp - p) in
    Some (label, lazy (Marshal.from_string (unescape (String.sub line (sp + 1) (String.length line - sp - 1))) 0 : def))

(* A copy with its own identifiers and static exits: those of another unit, or of another copy,
   can be the same as this unit's. *)
let copy (lf : lfunction) =
  let lf = duplicate_function lf in
  let exits = Hashtbl.create 16 in
  let exit i =
    match Hashtbl.find_opt exits i with
    | Some j -> j
    | None -> let j = next_raise_count () in Hashtbl.replace exits i j; j
  in
  let body =
    map
      (function
        | Lstaticraise (i, args) -> Lstaticraise (exit i, args)
        | Lstaticcatch (b, (i, vars), h) -> Lstaticcatch (b, (exit i, vars), h)
        | l -> l)
      lf.body
  in
  (lf.params, body)

(* Evaluating it can neither raise nor have an effect that the functor's frame is needed for *)
let rec defines = function
  | Lvar _ | Lmutvar _ | Lconst _ | Lfunction _ -> true
  | Llet (_, _, _, d, b) | Lmutlet (_, _, d, b) | Lsequence (d, b) -> defines d && defines b
  | Lletrec (_, b) -> defines b
  | Lprim ((Pgetglobal _ | Pfield _ | Pmakeblock _ | Pnot | Pnegint | Paddint | Psubint | Pmulint | Pandint
           | Porint | Pxorint | Plslint | Plsrint | Pasrint | Pintcomp _ | Pisint), args, _) ->
      List.for_all defines args
  | Lprim (Pccall { prim_name = "caml_fresh_oo_id"; _ }, args, _) -> List.for_all defines args
  | _ -> false

(* Expansions whose argument's types are known. Every location of such a copy is moved by its tag
   times 2^40 characters, start and end, line beginnings too, so that lines and columns stay the
   same: the code generator finds a site's own location again (untag) and the facts of the copy it
   is in. A fact is a parameter's type that the argument defines as an int, ["Ord/123.t"]: the
   parameter's name and the position of its functor in its file, then the type's name. The record
   sites of the functor's unit name the fields of such types (see ocamljc.ml's record_sites).
   Copies of the same code made for other arguments, and the functor itself, have other tags or
   none: a fact holds for all the code that has its tag. *)
let tag_bits = 40

let facts : (int, string list) Hashtbl.t = Hashtbl.create 8

let untag cnum = (cnum lsr tag_bits, cnum land ((1 lsl tag_bits) - 1))

let retag tag lam =
  let shift = tag lsl tag_bits in
  let pos (p : Lexing.position) = { p with pos_cnum = p.pos_cnum + shift; pos_bol = p.pos_bol + shift } in
  let loc : scoped_location -> scoped_location = function
    | Loc_unknown -> Loc_unknown
    | Loc_known { loc; scopes } ->
        Loc_known { loc = { loc with loc_start = pos loc.loc_start; loc_end = pos loc.loc_end }; scopes }
  in
  map
    (function
      | Lapply ap -> Lapply { ap with ap_loc = loc ap.ap_loc }
      | Lfunction lf ->
          lfunction ~kind:lf.kind ~params:lf.params ~return:lf.return ~body:lf.body ~attr:lf.attr ~loc:(loc lf.loc)
      | Lprim (p, args, l) -> Lprim (p, args, loc l)
      | Lswitch (e, sw, l) -> Lswitch (e, sw, loc l)
      | Lstringswitch (e, cases, d, l) -> Lstringswitch (e, cases, d, loc l)
      | Lsend (k, m, o, args, l) -> Lsend (k, m, o, args, loc l)
      | l -> l)
    lam

(* What is known of a toplevel value *)
type approx =
  | Functor of def Lazy.t
  | Block of approx array
  | Extern of Clambda.value_approximation
  | Unknown

(* [import label]: the definition of another unit's functor. [int_types loc]: the names of the types
   that the argument of the application at loc, from the typed tree, defines as ints. *)
let run ?(int_types = fun _ -> None) ~import ~module_ident code =
  exported := [];
  Hashtbl.reset facts;
  (* the types known to be ints of a copy's parameters, which can be another functor's argument *)
  let param_types : (Ident.t, string list) Hashtbl.t = Hashtbl.create 8 in
  let globals : (int, approx) Hashtbl.t = Hashtbl.create 64 in
  let functors = Hashtbl.create 16 in
  let budget = ref max_unit_size in
  let is_functor (lf : lfunction) = lf.attr.is_a_functor && lf.kind = Curried && lf.attr.inline <> Never_inline in
  let define id (lf : lfunction) =
    let label = Compilenv.make_symbol (Some (Ident.unique_name id)) in
    let free = Ident.Set.elements (free_variables (Lfunction lf)) in
    if is_functor lf && List.for_all (Hashtbl.mem functors) free && size lf.body <= max_size then begin
      let def = { lf; uses = List.map (fun id -> (id, fst (Hashtbl.find functors id))) free } in
      exported := (label, def) :: !exported;
      Hashtbl.replace functors id (label, lazy def)
    end
  in
  let rec approx env = function
    | Lvar id -> (
        match Hashtbl.find_opt functors id with
        | Some (_, def) -> Functor def
        | None -> Option.value ~default:Unknown (Ident.Map.find_opt id env))
    | Lprim (Pgetglobal id, [], _) when Ident.same id module_ident -> Unknown
    | Lprim (Pgetglobal id, [], _) -> Extern (Compilenv.global_approx id)
    | Lprim (Pfield (n, _, _), [ Lprim (Pgetglobal id, [], _) ], _) when Ident.same id module_ident ->
        Option.value ~default:Unknown (Hashtbl.find_opt globals n)
    | Lprim (Pfield (n, _, _), [ b ], _) -> (
        match approx env b with
        | Block a when n < Array.length a -> a.(n)
        | Extern (Value_tuple a) when n < Array.length a -> Extern a.(n)
        | _ -> Unknown)
    | Lprim (Pmakeblock (0, _, _), args, _) -> Block (Array.of_list (List.map (approx env) args))
    | Llet (_, _, id, d, b) -> approx (Ident.Map.add id (approx env d) env) b
    | Lsequence (_, b) -> approx env b
    | _ -> Unknown
  in
  (* The functors it uses get identifiers of this unit, and have to be expanded too. They can use
     others: each is renamed when the expansion reaches it, so that the size limits bound this. *)
  let rec imported def =
    let use (id, label) =
      let id' = Ident.rename id in
      Option.iter (fun d -> Hashtbl.replace functors id' (label, lazy (imported d))) (import label);
      (id, id')
    in
    match List.map use def.uses with
    | [] -> def
    | ids -> (
        let renaming = List.fold_left (fun m (id, id') -> Ident.Map.add id id' m) Ident.Map.empty ids in
        match rename renaming (Lfunction def.lf) with
        | Lfunction lf -> { lf; uses = List.map2 (fun (_, id) (_, label) -> (id, label)) ids def.uses }
        | _ -> assert false)
  in
  let callee env f =
    match approx env f with
    | Functor def -> Some (Lazy.force def)
    | Extern (Value_closure (fd, _)) -> Option.map imported (import fd.fun_label)
    | _ -> None
  in
  (* An application's expansion, its arguments' done; Exit if one in it has to stay a call *)
  let rec expand env room (ap : lambda_apply) args =
    match (if ap.ap_inlined = Never_inline then None else callee env ap.ap_func) with
    | Some { lf; uses } when List.length lf.params = List.length ap.ap_args && is_functor lf ->
        let n = size lf.body in
        if n > !room then raise Exit;
        room := !room - n;
        let params, body = copy lf in
        let known =
          List.mapi
            (fun i a ->
              match a, ap.ap_args with
              | _, [ _ ] when i = 0 && int_types ap.ap_loc <> None -> Option.get (int_types ap.ap_loc)
              | Lvar id, _ -> Option.value ~default:[] (Hashtbl.find_opt param_types id)
              | _ -> [])
            ap.ap_args
        in
        let at = match lf.loc with Loc_known { loc; _ } -> snd (untag loc.loc_start.pos_cnum) | Loc_unknown -> -1 in
        let named =
          List.concat
            (List.map2 (fun (p, _) ts -> List.map (fun t -> Printf.sprintf "%s/%d.%s" (Ident.name p) at t) ts) params known)
        in
        List.iter2 (fun (p, _) ts -> if ts <> [] then Hashtbl.replace param_types p ts) params known;
        let body =
          if named = [] || at < 0 then body
          else begin
            let tag = Hashtbl.length facts + 1 in
            Hashtbl.replace facts tag named;
            retag tag body
          end
        in
        (* arguments are evaluated right to left *)
        let env' = List.fold_left2 (fun e (p, _) a -> Ident.Map.add p (approx env a) e) env params args in
        let body = applications env' room body in
        let free = free_variables body in
        if not (defines body) || List.exists (fun (id, _) -> Ident.Set.mem id free) uses then raise Exit;
        List.fold_left2 (fun body (p, k) a -> Llet (Strict, k, p, a, body)) body params args
    | _ -> raise Exit
  (* the ones that a definition makes at once *)
  and applications env room = function
    | Lapply ap -> expand env room ap (List.map (applications env room) ap.ap_args)
    | Llet (str, k, id, d, b) ->
        let d = applications env room d in
        Llet (str, k, id, d, applications (Ident.Map.add id (approx env d) env) room b)
    | Lsequence (a, b) ->
        let a = applications env room a in
        Lsequence (a, applications env room b)
    | Lprim (p, args, loc) -> Lprim (p, List.map (applications env room) args, loc)
    | Lletrec (bs, b) -> Lletrec (bs, applications env room b)
    | l -> l
  in
  let rec top env = function
    | Lapply ap -> (
        let args = List.map (top env) ap.ap_args in
        let room = ref (min max_size !budget) in
        let before = !room in
        match expand env room ap args with
        | l -> budget := !budget - (before - !room); l
        | exception Exit -> Lapply { ap with ap_args = args })
    | Llet (str, k, id, (Lfunction lf as d), b) -> define id lf; Llet (str, k, id, d, top env b)
    | Llet (str, k, id, d, b) ->
        let d = top env d in
        Llet (str, k, id, d, top (Ident.Map.add id (approx env d) env) b)
    | Lfunction lf as l when is_functor lf ->
        (* named, so that its label is known: a functor seen through a signature *)
        let id = Ident.create_local "functor" in
        define id lf;
        Llet (Strict, Pgenval, id, l, Lvar id)
    | Lsequence (a, b) ->
        let a = top env a in
        Lsequence (a, top env b)
    | Lprim (Psetfield (n, _, _), [ (Lprim (Pgetglobal id, [], _) as g); d ], loc) as l when Ident.same id module_ident ->
        let p = match l with Lprim (p, _, _) -> p | _ -> assert false in
        let d = top env d in
        Hashtbl.replace globals n (approx env d);
        Lprim (p, [ g; d ], loc)
    | Lprim (p, args, loc) -> Lprim (p, List.map (top env) args, loc)
    | l -> l
  in
  top Ident.Map.empty code
