(* Describes an OCaml module's values and the types they use, for `ocamlj` to generate a typed
   Java facade. Usage: ocamlj_describe -I DIR... Module

   Output: one S-expression per line.
     (value NAME EXPORT DOC TYPE)   EXPORT: "" or the [@@jvm.export] payload ("" when bare is "*")
     (type NAME (PARAM...) KIND)
   TYPE:
     (int) (float) (bool) (string) (unit) (char) (bytes) (int32) (int64) (nativeint) (jobj)
     (jclass MANGLED)  a Jtypes.MANGLED typed Java object
     (option T) (list T) (array T) (tuple T...) (var NAME) (named NAME T...)
     (arrow LABEL T T)  LABEL: "" | "~x" | "?x"
     (unsupported TEXT)
   KIND:
     (record REPR (field NAME MUTABLE T)...)  REPR: regular | float | unboxed
     (variant REPR (ctor NAME (tuple T...)) | (ctor NAME (record (field ...)...))...)
     (abstract) *)

open Types

let q = Printf.sprintf "%S"

let decls : (string, string) Hashtbl.t = Hashtbl.create 16
let order = ref []

let attr_string name attrs =
  List.find_map
    (fun (a : Parsetree.attribute) ->
      if a.attr_name.txt <> name then None
      else
        match a.attr_payload with
        | PStr [ { pstr_desc = Pstr_eval ({ pexp_desc = Pexp_constant { pconst_desc = Pconst_string (s, _, _); _ }; _ }, _); _ } ] ->
            Some s
        | _ -> Some "*")
    attrs

let rec ty env vars t =
  match get_desc t with
  | Tvar _ | Tunivar _ ->
      let id = get_id t in
      let name =
        match List.assoc_opt id !vars with
        | Some n -> n
        | None ->
            let n = Printf.sprintf "%c" (Char.chr (Char.code 'a' + List.length !vars mod 26)) in
            vars := (id, n) :: !vars;
            n
      in
      Printf.sprintf "(var %s)" (q name)
  | Tarrow (lbl, a, r, _) ->
      let l = match lbl with Nolabel -> "" | Labelled s -> "~" ^ s | Optional s -> "?" ^ s in
      let a =
        match lbl with
        | Optional _ -> (
            (* the parameter's type is [T option]; describe T. Since OCaml 5.5 an argument's
               type is a [Tpoly] node, monomorphic here. *)
            let a = match get_desc a with Tpoly (t, []) -> t | _ -> a in
            match get_desc a with
            | Tconstr (p, [ x ], _) when Path.same p Predef.path_option -> ty env vars x
            | _ -> ty env vars a)
        | _ -> ty env vars a
      in
      Printf.sprintf "(arrow %s %s %s)" (q l) a (ty env vars r)
  (* labels of labeled tuples (OCaml 5.4) are not part of the Java view: a tuple is a tuple *)
  | Ttuple ts -> "(tuple " ^ String.concat " " (List.map (fun (_, t) -> ty env vars t) ts) ^ ")"
  | Tpoly (t, _) -> ty env vars t
  | Tconstr (p, args, _) -> constr env vars p args t
  | _ -> Printf.sprintf "(unsupported %s)" (q (Format.asprintf "%a" Printtyp.type_expr t))

and constr env vars p args t =
  let simple k = if args = [] then Printf.sprintf "(%s)" k else unsupported t in
  let one k = match args with [ a ] -> Printf.sprintf "(%s %s)" k (ty env vars a) | _ -> unsupported t in
  let is p' = Path.same p p' in
  let name = Path.name p in
  if is Predef.path_int then simple "int"
  else if is Predef.path_float then simple "float"
  else if is Predef.path_bool then simple "bool"
  else if is Predef.path_string then simple "string"
  else if is Predef.path_unit then simple "unit"
  else if is Predef.path_char then simple "char"
  else if is Predef.path_bytes then simple "bytes"
  else if is Predef.path_int32 then simple "int32"
  else if is Predef.path_int64 then simple "int64"
  else if is Predef.path_nativeint then simple "nativeint"
  else if is Predef.path_option then one "option"
  else if is Predef.path_list then one "list"
  else if is Predef.path_array then one "array"
  else if name = "Jvm.obj" || name = "Jvm.typed" then "(jobj)"
  else if String.length name > 7 && String.sub name 0 7 = "Jtypes." then
    Printf.sprintf "(jclass %s)" (q (String.sub name 7 (String.length name - 7)))
  else
    match Env.find_type p env with
    | exception Not_found -> unsupported t
    | d -> (
        match (d.type_kind, d.type_manifest) with
        | Type_abstract _, Some m -> (
            match Ctype.apply env d.type_params m args with
            | t' -> ty env vars t'
            | exception Ctype.Cannot_apply -> unsupported t)
        | _ ->
            declare env name d;
            "(named " ^ String.concat " " (q name :: List.map (ty env vars) args) ^ ")")

and unsupported t = Printf.sprintf "(unsupported %s)" (q (Format.asprintf "%a" Printtyp.type_expr t))

and declare env name d =
  if not (Hashtbl.mem decls name) then begin
    Hashtbl.add decls name "";
    let vars = ref [] in
    let params =
      List.mapi
        (fun i p ->
          let n = Printf.sprintf "%c" (Char.chr (Char.code 'a' + i)) in
          vars := (get_id p, n) :: !vars;
          q n)
        d.type_params
    in
    let field (l : label_declaration) =
      Printf.sprintf "(field %s %s %s)" (q (Ident.name l.ld_id))
        (if l.ld_mutable = Asttypes.Mutable then "true" else "false")
        (ty env vars l.ld_type)
    in
    let kind =
      match d.type_kind with
      | Type_record (ls, repr) ->
          let r = match repr with Record_float -> "float" | Record_unboxed _ -> "unboxed" | _ -> "regular" in
          "(record " ^ r ^ " " ^ String.concat " " (List.map field ls) ^ ")"
      | Type_variant (cs, repr) ->
          let r = match repr with Variant_unboxed -> "unboxed" | Variant_regular -> "regular" in
          let ctor (c : constructor_declaration) =
            let args =
              match c.cd_args with
              | Cstr_tuple ts -> "(tuple " ^ String.concat " " (List.map (ty env vars) ts) ^ ")"
              | Cstr_record ls -> "(record " ^ String.concat " " (List.map field ls) ^ ")"
            in
            Printf.sprintf "(ctor %s %s)" (q (Ident.name c.cd_id)) args
          in
          "(variant " ^ r ^ " " ^ String.concat " " (List.map ctor cs) ^ ")"
      | Type_abstract _ | Type_open | Type_external _ -> "(abstract)"
    in
    Hashtbl.replace decls name
      (Printf.sprintf "(type %s (%s) %s)" (q name) (String.concat " " params) kind);
    order := name :: !order
  end

let () =
  let dirs = ref [] and modname = ref "" in
  Arg.parse
    [ ("-I", Arg.String (fun d -> dirs := d :: !dirs), "DIR add DIR to the load path") ]
    (fun m -> modname := m)
    "ocamlj_describe -I DIR... Module";
  Clflags.include_dirs := List.rev !dirs;
  Compmisc.init_path ();
  let env = Compmisc.initial_env () in
  let lid =
    match String.split_on_char '.' !modname with
    | [] -> failwith "no module"
    | m :: rest -> List.fold_left (fun l s -> Longident.Ldot (Location.mknoloc l, Location.mknoloc s)) (Longident.Lident m) rest
  in
  let _, md = Env.lookup_module ~loc:Location.none lid env in
  let sg =
    match Mtype.scrape env (Env.scrape_alias env md.md_type) with
    | Mty_signature sg -> sg
    | _ -> failwith (!modname ^ " is not a structure")
  in
  let env = Env.add_signature sg env in
  let values = ref [] in
  List.iter
    (function
      | Sig_value (id, vd, _) ->
          let export = match attr_string "jvm.export" vd.val_attributes with Some s -> s | None -> "" in
          let doc = match attr_string "ocaml.doc" vd.val_attributes with Some s -> String.trim s | None -> "" in
          let t = ty env (ref []) vd.val_type in
          values := Printf.sprintf "(value %s %s %s %s)" (q (Ident.name id)) (q export) (q doc) t :: !values
      | _ -> ())
    sg;
  List.iter print_endline (List.rev !values);
  List.iter (fun n -> print_endline (Hashtbl.find decls n)) (List.rev !order)
