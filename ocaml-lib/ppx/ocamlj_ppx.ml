(* Method-call syntax for the typed Java bindings, a dune action
   preprocessor: ocamlj_ppx -index ocamlj-gen/bindings/methods.idx FILE prints FILE's AST.

     obj#!meth a b     the instance method meth of obj's class
     obj#!.field       an instance field
     obj#!Map.get k    meth of a given class (a module path, or its last components)
     [%jvm M.f a b]    the static method or constructor (create) f of class M, overload by arguments

   Each form becomes a call of the generated module function (Java_util_ArrayList.add_int ...), so
   the compiler type-checks it as usual. The ppx only chooses the function:

   - The receiver's class comes from what the ppx can see: a type annotation [(x : Java.Util.Map.t)],
     a constructor, or the result of a call it resolved ([let rs = st#!executeQuery q]). Otherwise
     the method name must denote a single Java method among the bound classes (overrides count as
     one), called through the most general class that declares it.
   - Overloads are chosen by the number of arguments and, where that is not enough, by literal
     and annotated argument types and the classes of known variables. A label of the generated
     module (append_String) also selects one directly.
   Failures become [%ocaml.error] nodes at the call, so editors keep working on the rest. *)

open Parsetree
open Ast_helper

(* ------------------------------------------------------------------ index *)

type member = {
  label : string;
  jname : string;
  kind : char; (* c constructor, s static, v instance, I instance field, S static field *)
  params : string list;
  result : string option; (* binary class name *)
}

type cls = { modname : string; binary : string; sups : string list; mutable members : member list }

let classes : (string, cls) Hashtbl.t = Hashtbl.create 64 (* by binary name *)
let by_path : (string, cls) Hashtbl.t = Hashtbl.create 64 (* Java.Util.ArrayList and Java_util_ArrayList *)

let ocaml_path binary =
  String.split_on_char '.' binary
  |> List.concat_map (String.split_on_char '$')
  |> List.map String.capitalize_ascii |> String.concat "."

let load_index file =
  let ic = open_in file in
  let current = ref None in
  (try
     while true do
       let line = input_line ic in
       match String.split_on_char ' ' line with
       | [ "class"; m; b; sups ] ->
           let c = { modname = m; binary = b; sups = String.split_on_char ',' sups; members = [] } in
           Hashtbl.replace classes b c;
           Hashtbl.replace by_path (ocaml_path b) c;
           Hashtbl.replace by_path m c;
           current := Some c
       | [ "m"; label; jname; kind; params; result ] -> (
           match !current with
           | Some c ->
               let params = if params = "-" then [] else String.split_on_char ',' params in
               let result = if result = "-" then None else Some result in
               c.members <- { label; jname; kind = kind.[0]; params; result } :: c.members
           | None -> ())
       | [ "f"; label; jname; st; writable; kind; result ] -> (
           match !current with
           | Some c ->
               let result = if result = "-" then None else Some result in
               let k = if st = "S" then 'S' else 'I' in
               c.members <- { label; jname; kind = k; params = []; result; } :: c.members;
               if writable = "w" then
                 c.members <-
                   { label = "set_" ^ jname; jname = "set_" ^ jname; kind = (if k = 'S' then 's' else 'v');
                     params = [ kind ]; result = None }
                   :: c.members
           | None -> ())
       | _ -> ()
     done
   with End_of_file -> ());
  close_in ic;
  Hashtbl.iter (fun _ c -> c.members <- List.rev c.members) classes

let is_subclass sub sup = match Hashtbl.find_opt classes sub with Some c -> List.mem sup c.sups | None -> false

(* ------------------------------------------------------------------ scopes *)

type binding =
  | Class of cls
  | Unbound of string (* a class without bindings *)
  | Scalar of string (* a value of a parameter kind: I, D, T, ... *)
  | Unknown
  | Module of cls

(* innermost first *)
let scope : (string * binding) list ref = ref []

let with_bindings bs f =
  let saved = !scope in
  scope := bs @ !scope;
  Fun.protect ~finally:(fun () -> scope := saved) f

let lookup name = List.assoc_opt name !scope

let rec lid_parts = function
  | Longident.Lident s -> [ s ]
  | Longident.Ldot (l, s) -> lid_parts l.txt @ [ s.txt ]
  | Longident.Lapply _ -> []

(* A module path given as written: a module alias in scope, a bound class module (flat or by
   package), or (for qualification) the last components of one. *)
let class_of_module_path ?(suffix = false) parts =
  match parts with
  | [] -> None
  | first :: rest -> (
      let via_alias =
        match lookup ("module " ^ first) with
        | Some (Module c) when rest = [] -> Some c
        | _ -> None
      in
      match via_alias with
      | Some c -> Some c
      | None -> (
          let path = String.concat "." parts in
          match Hashtbl.find_opt by_path path with
          | Some c -> Some c
          | None when suffix ->
              let found =
                Hashtbl.fold
                  (fun p c acc ->
                    let n = String.length p and k = String.length path in
                    if n > k && String.sub p (n - k - 1) (k + 1) = "." ^ path && not (List.memq c acc) then c :: acc
                    else acc)
                  by_path []
              in
              (match found with [ c ] -> Some c | _ -> None)
          | None -> None))

(* The class of a type: M.t, 'a M.t, Jtypes.java_lang_String. *)
let class_of_type (t : core_type) =
  match t.ptyp_desc with
  | Ptyp_constr ({ txt; _ }, _) -> (
      match List.rev (lid_parts txt) with
      | "t" :: rev_mod -> class_of_module_path (List.rev rev_mod)
      | [ ty; "Jtypes" ] -> Hashtbl.find_opt by_path (String.capitalize_ascii ty)
      | _ -> None)
  | _ -> None

let rec pattern_vars (p : pattern) acc =
  match p.ppat_desc with
  | Ppat_var { txt; _ } -> (txt, Unknown) :: acc
  | Ppat_alias (p, { txt; _ }) -> pattern_vars p ((txt, Unknown) :: acc)
  | Ppat_constraint ({ ppat_desc = Ppat_var { txt; _ }; _ }, t) ->
      (txt, match class_of_type t with Some c -> Class c | None -> Unknown) :: acc
  | Ppat_constraint (p, _) | Ppat_lazy p | Ppat_exception p | Ppat_open (_, p) -> pattern_vars p acc
  | Ppat_tuple (ps, _) -> List.fold_left (fun a (_, p) -> pattern_vars p a) acc ps
  | Ppat_array ps -> List.fold_left (fun a p -> pattern_vars p a) acc ps
  | Ppat_construct (_, Some (_, p)) | Ppat_variant (_, Some p) -> pattern_vars p acc
  | Ppat_record (fs, _) -> List.fold_left (fun a (_, p) -> pattern_vars p a) acc fs
  | Ppat_or (a, b) -> pattern_vars a (pattern_vars b acc)
  | _ -> acc

(* ------------------------------------------------------------------ inference *)

let class_of_binary b = Hashtbl.find_opt classes b

(* The Java class (binary name) of an (already rewritten) expression, when the ppx can see it;
   the class may have no bindings yet. *)
let rec class_name_of_expr (e : expression) =
  match e.pexp_desc with
  | Pexp_ident { txt = Lident x; _ } -> (
      match lookup x with Some (Class c) -> Some c.binary | Some (Unbound b) -> Some b | _ -> None)
  | Pexp_constraint (_, t) | Pexp_coerce (_, _, t) -> Option.map (fun c -> c.binary) (class_of_type t)
  | Pexp_let (_, _, b) | Pexp_sequence (_, b) | Pexp_struct_item (_, b) -> class_name_of_expr b
  | Pexp_apply ({ pexp_desc = Pexp_ident { txt; _ }; _ }, _) | Pexp_ident { txt; _ } -> (
      match List.rev (lid_parts txt) with
      | label :: rev_mod -> (
          match class_of_module_path (List.rev rev_mod) with
          | Some c -> (
              match List.find_opt (fun m -> m.label = label) c.members with
              | Some { kind = 'c'; _ } -> Some c.binary
              | Some { result = Some r; _ } when not (String.length r > 1 && r.[0] = ':') -> Some r
              | _ -> None)
          | None -> None)
      | [] -> None)
  | _ -> None

let is_scalar r = String.length r > 1 && r.[0] = ':'

(* What the ppx knows about an expression's value: a class (binary name) or a scalar kind ":K". *)
let rec info_of_expr (e : expression) =
  match e.pexp_desc with
  | Pexp_ident { txt = Lident x; _ } -> (
      match lookup x with
      | Some (Class c) -> Some c.binary
      | Some (Unbound b) -> Some b
      | Some (Scalar k) -> Some (":" ^ k)
      | _ -> None)
  | Pexp_let (_, _, b) | Pexp_sequence (_, b) | Pexp_struct_item (_, b) -> info_of_expr b
  | Pexp_apply ({ pexp_desc = Pexp_ident { txt; _ }; _ }, _) -> (
      match List.rev (lid_parts txt) with
      | label :: rev_mod -> (
          match class_of_module_path (List.rev rev_mod) with
          | Some c -> (
              match List.find_opt (fun m -> m.label = label) c.members with
              | Some { kind = 'c'; _ } -> Some c.binary
              | Some { result = Some r; _ } -> Some r
              | _ -> None)
          | None -> None)
      | [] -> None)
  | _ -> class_name_of_expr e

let class_name_of_expr e = match info_of_expr e with Some r when is_scalar r -> None | r -> r
let class_of_expr e = Option.bind (class_name_of_expr e) class_of_binary

(* A Java result's kind as an OCaml argument kind: byte/short/int are ints, float/double floats. *)
let widen_arg = function "B" | "S" -> "I" | "F" -> "D" | k -> k

(* The kind of an argument, for overload selection: as in the index, or "*" when unknown. *)
let rec arg_kind (e : expression) =
  match e.pexp_desc with
  | Pexp_constant { pconst_desc = Pconst_integer (_, None); _ } -> "I"
  | Pexp_constant { pconst_desc = Pconst_integer (_, Some 'L'); _ } -> "J"
  | Pexp_constant { pconst_desc = Pconst_float _; _ } -> "D"
  | Pexp_constant { pconst_desc = Pconst_string _; _ } -> "T"
  | Pexp_constant { pconst_desc = Pconst_char _; _ } -> "C"
  | Pexp_construct ({ txt = Lident ("true" | "false"); _ }, None) -> "Z"
  | Pexp_function _ -> "F" (* becomes a functional interface *)
  | Pexp_constraint (e', t) -> (
      match t.ptyp_desc with
      | Ptyp_constr ({ txt = Lident "int"; _ }, []) -> "I"
      | Ptyp_constr ({ txt = Lident "int64"; _ }, []) -> "J"
      | Ptyp_constr ({ txt = Lident "float"; _ }, []) -> "D"
      | Ptyp_constr ({ txt = Lident "string"; _ }, []) -> "T"
      | Ptyp_constr ({ txt = Lident "bool"; _ }, []) -> "Z"
      | Ptyp_constr ({ txt = Lident "char"; _ }, []) -> "C"
      | _ -> ( match class_of_type t with Some c -> "L" ^ c.binary | None -> arg_kind e'))
  | _ -> (
      match info_of_expr e with
      | Some r when is_scalar r -> widen_arg (String.sub r 1 (String.length r - 1))
      | Some b -> "L" ^ b
      | None -> "*")

(* An OCaml int fits Java byte, short and int (and is exactly an int); an OCaml float fits float
   and double (exactly a double). *)
let widen = function "B" | "S" -> "I" | "F" -> "D" | k -> k

(* An interface the bindings can make from an OCaml function (its module has of_fun). *)
let functional binary =
  match Hashtbl.find_opt classes binary with
  | Some c -> List.exists (fun m -> m.label = "of_fun") c.members
  | None -> false

let compatible param arg =
  (arg = "F" && String.length param > 1 && param.[0] = 'L'
   && (let p = String.sub param 1 (String.length param - 1) in functional p || not (Hashtbl.mem classes p)))
  || (arg <> "F" && (arg = "*" || param = "?" || widen param = arg))
  || (String.length param > 1 && param.[0] = 'L'
     && String.length arg > 1 && arg.[0] = 'L'
     &&
     let p = String.sub param 1 (String.length param - 1) and a = String.sub arg 1 (String.length arg - 1) in
     p = a || is_subclass a p || not (Hashtbl.mem classes a))
  || param = arg

(* ------------------------------------------------------------------ resolution *)

exception Resolve of string

let describe m = Printf.sprintf "%s (%s)" m.label (if m.params = [] then "no arguments" else String.concat ", " m.params)

(* Chooses among members of the same Java name by argument count and kinds. *)
let choose what (cands : member list) (args : expression list) =
  let n = List.length args in
  let by_arity = List.filter (fun m -> List.length m.params = n) cands in
  if by_arity = [] then
    raise
      (Resolve
         (Printf.sprintf "%s takes %s, not %d argument%s" what
            (String.concat " or " (List.sort_uniq compare (List.map (fun m -> string_of_int (List.length m.params)) cands)))
            n (if n = 1 then "" else "s")));
  let kinds = List.map arg_kind args in
  match List.filter (fun m -> List.for_all2 compatible m.params kinds) by_arity with
  | [ m ] -> m
  | [] -> raise (Resolve (Printf.sprintf "no overload of %s fits these arguments; candidates: %s" what
                            (String.concat "; " (List.map describe by_arity))))
  | ms ->
      (* exact kinds first *)
      (match List.filter (fun m -> List.for_all2 ( = ) m.params kinds) ms with
       | [ m ] -> m
       | _ ->
           raise (Resolve (Printf.sprintf "%s is overloaded; annotate the arguments or use one of: %s" what
                              (String.concat "; " (List.map describe ms)))))

let members_named c name kinds = List.filter (fun m -> List.mem m.kind kinds && (m.jname = name || m.label = name)) c.members

(* A member of a known class: by label first, then by Java name and arguments. *)
let resolve_in c name kinds args =
  match List.find_opt (fun m -> m.label = name && List.mem m.kind kinds) c.members with
  | Some m -> (c, m)
  | None -> (
      match members_named c name kinds with
      | [] -> raise (Resolve (Printf.sprintf "%s has no member %s" c.binary name))
      | cands -> (c, choose (c.binary ^ "." ^ name) cands args))

(* A method of an unknown receiver: one Java method family among all bound classes, called
   through a class that every other declaring class extends. *)
let resolve_anywhere name kinds args =
  let found =
    Hashtbl.fold (fun _ c acc -> List.map (fun m -> (c, m)) (members_named c name kinds) @ acc) classes []
  in
  if found = [] then raise (Resolve (Printf.sprintf "no bound Java class has a member %s" name));
  let n = List.length args in
  let found = match List.filter (fun (_, m) -> List.length m.params = n) found with [] -> found | f -> f in
  let signatures = List.sort_uniq compare (List.map (fun (_, m) -> m.params) found) in
  let owners = List.sort_uniq compare (List.map (fun (c, _) -> c.binary) found) in
  let root =
    List.find_opt (fun (c, _) -> List.for_all (fun o -> o = c.binary || is_subclass o c.binary) owners) found
  in
  match (signatures, root) with
  | [ _ ], Some (c, _) -> resolve_in c name kinds args
  | _ ->
      raise
        (Resolve
           (Printf.sprintf
              "the receiver's class is not known here and %s is a member of %s; annotate the receiver \
               ((x : Java.Util.Map.t)) or qualify the method (x#!Map.%s)"
              name (String.concat ", " owners) name))

(* A function literal passed for a functional interface becomes M.of_fun (fun ...). *)
let wrap_functions loc (m : member) args =
  if List.length m.params <> List.length args then args
  else
    List.map2
      (fun p (a : expression) ->
        match a.pexp_desc with
        | Pexp_function _ when String.length p > 1 && p.[0] = 'L' -> (
            match Hashtbl.find_opt classes (String.sub p 1 (String.length p - 1)) with
            | Some c when functional c.binary ->
                Exp.apply ~loc (Exp.ident ~loc { txt = Longident.Ldot ({ txt = Lident c.modname; loc }, { txt = "of_fun"; loc }); loc }) [ (Nolabel, a) ]
            | _ -> a)
        | _ -> a)
      m.params args

let call loc (c : cls) (m : member) args =
  let args = wrap_functions loc m args in
  let fn = Exp.ident ~loc { txt = Longident.Ldot ({ txt = Lident c.modname; loc }, { txt = m.label; loc }); loc } in
  match args with [] -> Exp.apply ~loc fn [ (Nolabel, Exp.construct ~loc { txt = Lident "()"; loc } None) ] | _ -> Exp.apply ~loc fn (List.map (fun a -> (Asttypes.Nolabel, a)) args)

let error loc msg =
  Exp.extension ~loc
    ({ txt = "ocaml.error"; loc }, PStr [ Str.eval (Exp.constant (Const.string ("ocamlj: " ^ msg))) ])

let is_unit (e : expression) = match e.pexp_desc with Pexp_construct ({ txt = Lident "()"; _ }, None) -> true | _ -> false

(* recv#!meth args / recv#!.field *)
let method_call loc ~field recv (meth : expression) args =
  try
    let name, qualifier =
      match meth.pexp_desc with
      | Pexp_ident { txt; _ } -> (
          match List.rev (lid_parts txt) with n :: rev_q -> (n, List.rev rev_q) | [] -> raise (Resolve "bad method name"))
      | Pexp_construct ({ txt; _ }, None) -> (
          (* x#!Map.get parses the qualifier into the method expression only with a lower-case name *)
          match List.rev (lid_parts txt) with n :: rev_q -> (n, List.rev rev_q) | [] -> raise (Resolve "bad method name"))
      | _ -> raise (Resolve "expected a method name after #!")
    in
    let kinds = if field then [ 'I' ] else [ 'v' ] in
    (* a method without parameters is called with () *)
    let args' = match args with [ u ] when is_unit u -> [] | _ -> args in
    let c, m =
      match qualifier with
      | _ :: _ -> (
          match class_of_module_path ~suffix:true qualifier with
          | Some c -> resolve_in c name kinds args'
          | None -> raise (Resolve ("unknown or ambiguous class " ^ String.concat "." qualifier)))
      | [] -> (
          match class_of_expr recv with
          | Some c -> (
              try resolve_in c name kinds args'
              with Resolve _ as e -> (
                (* the receiver's class may be a subclass the ppx does not know: try supertypes *)
                match
                  List.find_map
                    (fun s ->
                      match class_of_binary s with
                      | Some sc when sc != c -> (
                          try Some (resolve_in sc name kinds args') with Resolve _ -> None)
                      | _ -> None)
                    c.sups
                with
                | Some r -> r
                | None -> raise e))
          | None -> (
              match class_name_of_expr recv with
              | Some b ->
                  raise
                    (Resolve
                       (Printf.sprintf
                          "the receiver is a %s, which has no bindings yet: mention %s.t in this file (for \
                           example (x : %s.t)) so that ocamlj generates them"
                          b (ocaml_path b) (ocaml_path b)))
              | None -> resolve_anywhere name kinds args'))
    in
    let args = if m.params = [] then [] else wrap_functions loc m args' in
    if field && args <> [] then raise (Resolve "a field takes no arguments");
    Exp.apply ~loc (Exp.ident ~loc { txt = Longident.Ldot ({ txt = Lident c.modname; loc }, { txt = m.label; loc }); loc })
      ((Asttypes.Nolabel, recv) :: List.map (fun a -> (Asttypes.Nolabel, a)) args)
  with Resolve msg ->
    (* keep the receiver and arguments, so that editors still type them (hover, completion) *)
    let g = { loc with loc_ghost = true } in
    let keep e = Vb.mk ~loc:g (Pat.any ~loc:g ()) e in
    (* the error marks the method name, which is what needs changing, and leaves the receiver's
       range alone (editors show the expansion instead of the type inside an error's range) *)
    Exp.let_ ~loc:g Nonrecursive (List.map keep (recv :: args)) (error meth.pexp_loc msg)

(* [%jvm M.f args] *)
let static_call loc (e : expression) =
  try
    let fn, args =
      match e.pexp_desc with
      | Pexp_apply (fn, args) -> (fn, List.map snd args)
      | _ -> (e, [])
    in
    match fn.pexp_desc with
    | Pexp_ident { txt; _ } -> (
        match List.rev (lid_parts txt) with
        | name :: rev_mod -> (
            match class_of_module_path (List.rev rev_mod) with
            | None -> raise (Resolve ("not a bound Java class: " ^ String.concat "." (List.rev rev_mod)))
            | Some c ->
                let args = match args with [ u ] when is_unit u -> [] | _ -> args in
                let c, m =
                  if name = "create" || name = "make" then
                    match List.filter (fun m -> m.kind = 'c') c.members with
                    | [] -> raise (Resolve (c.binary ^ " has no public constructor"))
                    | cands -> (c, choose ("new " ^ c.binary) cands args)
                  else resolve_in c name [ 's' ] args
                in
                call loc c m args)
        | [] -> raise (Resolve "expected [%jvm Module.member args]"))
    | _ -> raise (Resolve "expected [%jvm Module.member args]")
  with Resolve msg -> error loc msg

(* ------------------------------------------------------------------ mapper *)

let is_op name (e : expression) = match e.pexp_desc with Pexp_ident { txt = Lident n; _ } -> n = name | _ -> false

let mapper =
  let open Ast_mapper in
  let super = default_mapper in
  let rec expr self (e : expression) =
    let loc = e.pexp_loc in
    match e.pexp_desc with
    (* recv#!meth args: (recv #! meth) args *)
    | Pexp_apply ({ pexp_desc = Pexp_apply (op, [ (Nolabel, recv); (Nolabel, meth) ]); _ }, args)
      when is_op "#!" op || is_op "#!." op ->
        method_call loc ~field:(is_op "#!." op) (self.expr self recv) meth
          (List.map (fun (_, a) -> self.expr self a) args)
    | Pexp_apply (op, [ (Nolabel, recv); (Nolabel, meth) ]) when is_op "#!" op || is_op "#!." op ->
        method_call loc ~field:(is_op "#!." op) (self.expr self recv) meth []
    | Pexp_extension ({ txt = "jvm"; _ }, PStr [ { pstr_desc = Pstr_eval (inner, _); _ } ]) ->
        let inner = self.expr self inner in
        static_call loc inner
    | Pexp_let (rf, vbs, body) ->
        let vbs' = List.map (fun vb -> self.value_binding self vb) vbs in
        let bound = bindings_of vbs' in
        let vbs' = if rf = Asttypes.Recursive then with_bindings bound (fun () -> List.map (fun vb -> self.value_binding self vb) vbs) else vbs' in
        { e with pexp_desc = Pexp_let (rf, vbs', with_bindings bound (fun () -> self.expr self body)) }
    | Pexp_function (params, _, _) ->
        let bound =
          List.fold_left
            (fun acc p -> match p.pparam_desc with Pparam_val (_, _, pat) -> pattern_vars pat acc | _ -> acc)
            [] params
        in
        with_bindings bound (fun () -> super.expr self e)
    (* let module Name = Path in body (OCaml 5.5: a structure item scoping over the body) *)
    | Pexp_struct_item
        (({ pstr_desc = Pstr_module { pmb_name = { txt = Some name; _ }; pmb_expr = { pmod_desc = Pmod_ident { txt; _ }; _ }; _ }; _ } as item),
         body) ->
        let b = match class_of_module_path (lid_parts txt) with Some c -> Module c | None -> Unknown in
        { e with pexp_desc = Pexp_struct_item (item, with_bindings [ ("module " ^ name, b) ] (fun () -> self.expr self body)) }
    | _ -> super.expr self e
  and bindings_of vbs =
    List.concat_map
      (fun vb ->
        match vb.pvb_pat.ppat_desc with
        | Ppat_var { txt; _ } ->
            let annotated =
              match vb.pvb_constraint with
              | Some (Pvc_constraint { typ; _ }) -> class_of_type typ
              | Some (Pvc_coercion { coercion; _ }) -> class_of_type coercion
              | None -> None
            in
            let b =
              match annotated with
              | Some c -> Class c
              | None -> (
                  match info_of_expr vb.pvb_expr with
                  | Some r when is_scalar r -> Scalar (widen_arg (String.sub r 1 (String.length r - 1)))
                  | Some n -> ( match class_of_binary n with Some c -> Class c | None -> Unbound n)
                  | None -> Unknown)
            in
            [ (txt, b) ]
        | _ -> pattern_vars vb.pvb_pat [])
      vbs
  in
  let case self (c : case) = with_bindings (pattern_vars c.pc_lhs []) (fun () -> super.case self c) in
  let structure self items =
    let saved = !scope in
    let out =
      List.map
        (fun (item : structure_item) ->
          let item' = super.structure_item self item in
          (match item'.pstr_desc with
           | Pstr_value (_, vbs) -> scope := bindings_of vbs @ !scope
           | Pstr_module { pmb_name = { txt = Some name; _ }; pmb_expr = { pmod_desc = Pmod_ident { txt; _ }; _ }; _ } ->
               let b = match class_of_module_path (lid_parts txt) with Some c -> Module c | None -> Unknown in
               scope := ("module " ^ name, b) :: !scope
           | _ -> ());
          item')
        items
    in
    scope := saved;
    out
  in
  { super with expr; case; structure }

let () =
  let index = ref "" and file = ref "" in
  Arg.parse [ ("-index", Arg.Set_string index, "FILE the bindings' methods.idx") ] (fun f -> file := f)
    "ocamlj_ppx -index methods.idx FILE";
  (* The index beside the ppx in _build (ocamlj-gen/ppx/ocamlj_ppx.bc → ocamlj-gen/bindings/),
     when the path given is relative to another directory (editors run -pp from elsewhere). *)
  let beside = Filename.concat (Filename.dirname (Filename.dirname Sys.executable_name)) "bindings/methods.idx" in
  if !index <> "" && Sys.file_exists !index then load_index !index
  else if Sys.file_exists beside then load_index beside;
  let source = In_channel.with_open_bin !file In_channel.input_all in
  let lexbuf = Lexing.from_string source in
  Location.init lexbuf !file;
  Location.input_name := !file;
  set_binary_mode_out stdout true;
  match
    if Filename.check_suffix !file ".mli" then `Intf (Parse.interface lexbuf)
    else `Impl (mapper.structure mapper (Parse.implementation lexbuf))
  with
  | `Intf ast ->
      output_string stdout Config.ast_intf_magic_number;
      output_value stdout !file;
      output_value stdout ast
  | `Impl ast ->
      output_string stdout Config.ast_impl_magic_number;
      output_value stdout !file;
      output_value stdout ast
  | exception (Syntaxerr.Error _ | Lexer.Error _) ->
      (* Incomplete code (being typed in an editor): pass the text through, so that merlin parses
         it with its own error recovery, and the compiler reports the syntax error itself. *)
      print_string source
