(* ocamljc: OCaml to JVM classes.

   The front end and middle end are ocamlopt's: type checking, Translmod.transl_store_implementation,
   Simplif, then Closure (closure conversion, direct calls, cross-module inlining through .cmx
   files). The Clambda program becomes one Java class per compilation unit:

   - a function is a static method with Object parameters (plus its closure, if it uses one) and
     an Object result, and a Code object for calls through closures (Code.callN);
   - values are the runtime's own (Long, Double, MlString, Block, FloatBlock) except closures
     (Clo), whose word layout is ocamlopt's, since Clambda addresses free variables by offset;
   - within a function, int and float expressions are Java long and double: boxed only when
     stored, passed or returned;
   - static catch/exit are labelled blocks, self tail calls loops, try a JVM handler.

   The class is generated as Java text, which keeps the generator readable. Jvm_java compiles
   that text to class files in this process; -jvm-emitter java writes it for javac instead. *)

open Clambda
module V = Backend_var
module VP = Backend_var.With_provenance
module P = Clambda_primitives

(* ------------------------------------------------------------------ names *)

let mangle s =
  let b = Buffer.create (String.length s) in
  String.iter
    (fun c ->
      match c with
      | 'A' .. 'Z' | 'a' .. 'z' | '0' .. '9' | '_' | '$' -> Buffer.add_char b c
      | c -> Printf.bprintf b "$%02x" (Char.code c))
    s;
  Buffer.contents b

let class_of_unit u = "M_" ^ mangle u

let starts_with ~prefix s =
  String.length s >= String.length prefix
  && String.sub s 0 (String.length prefix) = prefix

type ty = Obj | Long | Dbl | Bool | Clo | IntRef | Never

(* A typed closure's class, offset of its captures, and their Java types. *)
type closure_layout = string * int * ty list

(* Options loaded once by the driver from the runtime's PrimitiveTable. *)
type direct_primitives = (string, string * bool * int) Hashtbl.t

(* What a direct call site must handle from its callee (see call_facts below): whether it may
   return a raised exception, and whether it may throw a deferred tail call (TailCall). *)
type call_facts = { may_raise : bool; may_tail : bool }

(* One Java compilation unit, including the symbols and backtrace entries discovered
   while expanding its initializer, functions and constant closures. *)
type emission = {
  unit_name : string;
  visible_units : string list;
  (* Units referenced by this class, written to its .jdeps for linking. *)
  referenced : (string, unit) Hashtbl.t;
  direct_prims : direct_primitives;
  prims : (string, string) Hashtbl.t;
  (* Java binding name to its MethodHandle helper and arity. *)
  java_members : (string, string * int) Hashtbl.t;
  predefs : (string, string) Hashtbl.t;
  (* Pending functions, labels already enqueued, unboxed signatures and let-rec groups. *)
  fun_queue : ufunction Queue.t;
  fun_seen : (string, unit) Hashtbl.t;
  fun_kinds : (string, Lambda.value_kind list * Lambda.value_kind) Hashtbl.t;
  fun_group : (string, string list) Hashtbl.t;
  (* Single-function closures use typed capture fields, with word() as the fallback. *)
  typed_clos : (string, closure_layout) Hashtbl.t;
  (* Call facts of this unit's functions, and of other units' (from their .cmx), by label. *)
  call_facts : (string, call_facts) Hashtbl.t;
  unit_facts : (string, (string, call_facts) Hashtbl.t) Hashtbl.t;
  (* Other units' functions with an unboxed method, or with a second version (option_return.ml);
     and this unit's with a second version *)
  unit_sigs : (string, ty list * ty) Hashtbl.t;
  option_returns : (string, ufunction) Hashtbl.t;
  long_consts : (string, string) Hashtbl.t;
  mutable send_sites : int;  (* method caches for sends, one static int[1] per site *)
  mutable dbg_entries : string list;
  mutable dbg_count : int;
  dbg_seen : (string, int) Hashtbl.t;
  const_buf : Buffer.t;
  codes_buf : Buffer.t;
  funs_buf : Buffer.t;
  lit_methods : Buffer.t;  (* helpers for large literals *)
  out : Buffer.t;
}

(* The unit that defines an ocamlopt symbol: camlUNIT, camlUNIT.name (OCaml 5.1+; camlUNIT$name
   where the mangling is not Linux-like, macOS for one: Compilenv.symbol_separator), or
   camlUNIT__name (Flambda's own symbols; unit names contain "__" too, so the longest
   known unit that prefixes the symbol). *)
(* owner_of's answers, for the visible units they were found among (a set of their names) *)
let owner_cache : (string, string) Hashtbl.t = Hashtbl.create 256
let owner_units = ref []
let owner_set : (string, unit) Hashtbl.t = Hashtbl.create 1024

let rec owner state sym =
  let u = owner_of state sym in
  if u <> state.unit_name then Hashtbl.replace state.referenced u ();
  u

and owner_of state sym =
  if !owner_units != state.visible_units then begin
    Hashtbl.reset owner_cache;
    Hashtbl.reset owner_set;
    List.iter (fun u -> Hashtbl.replace owner_set u ()) state.visible_units;
    owner_units := state.visible_units
  end;
  match Hashtbl.find_opt owner_cache sym with
  | Some u -> u
  | None ->
      let u = owner_of_uncached state sym in
      Hashtbl.add owner_cache sym u;
      u

(* The longest visible unit that is the symbol, or a prefix of it followed by the symbol separator
   or "__" *)
and owner_of_uncached _state sym =
  if not (starts_with ~prefix:"caml" sym) then failwith ("ocamljc: unexpected symbol " ^ sym);
  let rest = String.sub sym 4 (String.length sym - 4) in
  let n = String.length rest in
  let rec longest i =
    if i <= 0 then None
    else if (rest.[i] = Compilenv.symbol_separator || (rest.[i] = '_' && i + 1 < n && rest.[i + 1] = '_'))
            && Hashtbl.mem owner_set (String.sub rest 0 i)
    then Some (String.sub rest 0 i)
    else longest (i - 1)
  in
  match if Hashtbl.mem owner_set rest then Some rest else longest (n - 1) with
  | Some u -> u
  | None -> (
      match String.index_opt rest Compilenv.symbol_separator with
      | Some i -> String.sub rest 0 i
      | None -> rest)

(* ------------------------------------------------------------------ symbols and functions *)

let java_member state name arity =
  match Hashtbl.find_opt state.java_members name with
  | Some (f, _) -> f
  | None ->
      let f = "J_" ^ string_of_int (Hashtbl.length state.java_members) in
      Hashtbl.add state.java_members name (f, arity);
      f

(* The let rec group of functions lifted out of their enclosing function (lift_local_functions),
   by label: the functions it lifts join the group of the toplevel function they came from, but
   keep the group they were defined in for tail calls, as before lifting. A function that is
   not in the table (a group without lifted functions, a wrapper Closure split off) belongs to
   every group of its closure. *)
let lifted_groups : (string, int) Hashtbl.t = Hashtbl.create 16

(* Parameters that lift_local_functions and unbox_closures add for a captured ref cell: the
   function reads them with the cell hint (IntRef), as it read the captured cell. *)
let ref_params : (Backend_var.t, unit) Hashtbl.t = Hashtbl.create 16

(* A closure's labels, as let rec groups for tail calls (see lifted_groups). *)
let tail_group (labels : string list) lbl =
  match Hashtbl.find_opt lifted_groups lbl with
  | None -> labels
  | Some g ->
      List.filter
        (fun l -> match Hashtbl.find_opt lifted_groups l with None -> true | Some g' -> g = g')
        labels

let enqueue_funs state (funs : ufunction list) =
  let labels = List.map (fun (f : ufunction) -> f.label) funs in
  List.iter
    (fun (f : ufunction) ->
      let kinds = (List.map snd f.params, f.return) and group = tail_group labels f.label in
      Hashtbl.replace state.fun_kinds f.label kinds;
      Hashtbl.replace state.fun_group f.label group;
      if Hashtbl.mem state.option_returns f.label then begin
        let lbl = Option_return.variant f.label in
        Hashtbl.replace state.fun_kinds lbl kinds;
        Hashtbl.replace state.fun_group lbl (List.map Option_return.variant group)
      end)
    funs

let enqueue_fun state (f : ufunction) =
  if not (Hashtbl.mem state.fun_seen f.label) then begin
    Hashtbl.add state.fun_seen f.label ();
    Queue.add f state.fun_queue
  end

let symbol_ref state sym =
  (* %standard_library_default (OCaml 5.4+): ocamlopt's caml_standard_library_nat, which Main sets *)
  if sym = Ident.name Compilenv.stdlib_symbol_name then "Rt.standardLibraryNat()"
  else if starts_with ~prefix:"caml_exn_" sym then begin
    let name = String.sub sym 9 (String.length sym - 9) in
    (match Hashtbl.find_opt state.predefs name with
     | Some _ -> ()
     | None -> Hashtbl.add state.predefs name ("EXN_" ^ mangle name));
    Hashtbl.find state.predefs name
  end
  else
    let u = owner state sym in
    if u = state.unit_name then mangle sym else class_of_unit u ^ "." ^ mangle sym

(* Primitives whose results have an [@@immediate] abstract type that is not an int here: effect
   stacks (Effect's ('a, 'b) stack, a pointer outside the heap in ocamlopt). *)
let opaque_immediate = function
  | Clambda.Uprim (Clambda_primitives.Pccall d, _, _) ->
      List.mem d.Primitive.prim_name
        [ "caml_alloc_stack"; "caml_continuation_use_noexc"; "caml_continuation_use_and_update_handler_noexc" ]
  | _ -> false

(* Primitives callable as static methods (core's PrimitiveTable): name -> (method, takes the
   runtime, arity). Others go through a PrimitiveFn. *)
let load_prims direct_prims file =
  In_channel.with_open_text file (fun ic ->
      let rec loop () =
        match In_channel.input_line ic with
        | None -> ()
        | Some l ->
            (match String.split_on_char '\t' l with
             | [ name; meth; rt; arity ] -> Hashtbl.replace direct_prims name (meth, rt = "1", int_of_string arity)
             | _ -> Jvm_java.add_row l);
            loop ()
      in
      loop ())

let prim_field state name =
  match Hashtbl.find_opt state.prims name with
  | Some f -> f
  | None ->
      let f = "P_" ^ mangle name ^ "_" ^ string_of_int (Hashtbl.length state.prims) in
      Hashtbl.add state.prims name f;
      f

(* ------------------------------------------------------------------ literals *)

let java_string s =
  let b = Buffer.create (String.length s + 2) in
  Buffer.add_char b '"';
  String.iter
    (fun c ->
      match c with
      | '"' -> Buffer.add_string b "\\\""
      | '\\' -> Buffer.add_string b "\\\\"
      | ' ' .. '~' -> Buffer.add_char b c
      (* octal: javac turns \uXXXX escapes into characters before lexing *)
      | c -> Printf.bprintf b "\\%03o" (Char.code c))
    s;
  Buffer.add_char b '"';
  Buffer.contents b

(* ------------------------------------------------------------------ debug information *)

(* The scopes (Unit.f) of the unit's functions that only ocamljc inlines (mark_iterators), as
   H rows of $debug(): core's Backtraces reports their inlined frames as ordinary ones, as
   ocamlopt, which does not inline them, would. *)
let hinted_scopes : string list ref = ref []

(* A call in tail position (mark_tail_calls) carries this suffix on its location's file name, as
   the 1 in the last column of its E row: when a hinted function is inlined there, the caller's
   frame is dropped from backtraces, as ocamlopt's tail call leaves none. *)
let tail_mark = "\000tail"

let strip_tail_mark file =
  let n = String.length file and m = String.length tail_mark in
  if n >= m && String.sub file (n - m) m = tail_mark then (String.sub file 0 (n - m), true) else (file, false)

(* Backtraces: each call, raise, primitive call and checked access that
   can appear in a backtrace starts a Java line with a marker /*@N*/; after the class is
   generated, the markers' Java lines and the entries go to a static method $debug(), which core's
   compiled/Backtraces reads to map JVM stack frames to OCaml locations. An entry is
   kind (R raise, C call), file, line, start char, end offset, end line, end char, inlined,
   scope name, next (the enclosing inlined frame's entry, or -1). *)
let dbg_entry state kind (d : Debuginfo.t) =
  match List.rev d with
  | [] -> None
  | items -> (
      (* innermost first; all but the outermost were inlined *)
      let n = List.length items in
      let rows =
        List.mapi
          (fun i (it : Debuginfo.item) ->
            let end_chr = it.dinfo_char_end + it.dinfo_start_bol - it.dinfo_end_bol in
            let file, tail = strip_tail_mark it.dinfo_file in
            ( Printf.sprintf "%c\t%s\t%d\t%d\t%d\t%d\t%d\t%d\t%s" kind file it.dinfo_line
                it.dinfo_char_start it.dinfo_char_end it.dinfo_end_line end_chr
                (if i < n - 1 then 1 else 0)
                (Debuginfo.Scoped_location.string_of_scopes it.dinfo_scopes),
              i,
              tail ))
          items
      in
      let key = String.concat "\n" (List.map (fun (r, _, t) -> if t then r ^ "\tt" else r) rows) in
      match Hashtbl.find_opt state.dbg_seen key with
      | Some id -> Some id
      | None ->
          let base = state.dbg_count in
          List.iter
            (fun (row, i, tail) ->
              state.dbg_entries <-
                Printf.sprintf "E\t%s\t%d%s" row (if i < n - 1 then base + i + 1 else -1) (if tail then "\t1" else "")
                :: state.dbg_entries)
            rows;
          state.dbg_count <- base + n;
          Hashtbl.add state.dbg_seen key base;
          Some base)

(* The marker to put right before the method name of an invocation (javac gives an invocation the
   line of its opening parenthesis). *)
let mark state kind d = match dbg_entry state kind d with None -> "" | Some id -> Printf.sprintf "\n/*@%d*/" id

(* The $debug() method of a generated class: its markers' lines, then its entries. *)
let debug_method state text =
  let rows = Buffer.create 4096 in
  List.iteri
    (fun i line ->
      if String.length line > 3 && String.sub line 0 3 = "/*@" then
        match String.index_from_opt line 3 '*' with
        | Some j -> Printf.bprintf rows "L\t%d\t%s\n" (i + 1) (String.sub line 3 (j - 3))
        | None -> ())
    (String.split_on_char '\n' text);
  List.iter (fun e -> Printf.bprintf rows "%s\n" e) (List.rev state.dbg_entries);
  List.iter (fun scope -> Printf.bprintf rows "H\t%s\n" scope) !hinted_scopes;
  let all = Buffer.contents rows in
  (* string constants are limited to 65535 bytes *)
  let rec chunks i acc =
    if i >= String.length all then List.rev acc
    else
      let n = min 16000 (String.length all - i) in
      chunks (i + n) (java_string (String.sub all i n) :: acc)
  in
  Printf.sprintf "public static String[] $debug() {\nreturn new String[] {%s};\n}\n"
    (String.concat ",\n" (chunks 0 []))

(* An MlString constant: Rt.str of Latin-1 text (in pieces: class-file constants are limited). *)
let mlstring s =
  let n = String.length s in
  if n <= 16000 then "Rt.str(" ^ java_string s ^ ")"
  else begin
    let parts = ref [] in
    let i = ref 0 in
    while !i < n do
      let len = min 16000 (n - !i) in
      parts := java_string (String.sub s !i len) :: !parts;
      i := !i + len
    done;
    "Rt.strs(" ^ String.concat ", " (List.rev !parts) ^ ")"
  end

let long_lit n = Printf.sprintf "%dL" n

let double_lit f =
  match classify_float f with
  | FP_nan -> "Double.NaN"
  | FP_infinite -> if f > 0. then "Double.POSITIVE_INFINITY" else "Double.NEGATIVE_INFINITY"
  | _ -> Printf.sprintf "%h" f

(* ------------------------------------------------------------------ typed Java expressions *)

type java_expr = Java of string | Wrap63 of string

type ex = {
  e : java_expr;
  ty : ty;
  simple : bool;  (* a variable or a literal: may be evaluated late or twice *)
}

let expr_text x =
  match x.e with
  | Java text -> text
  | Wrap63 text -> "(((" ^ text ^ ") << 1) >> 1)"

let never = { e = Java ""; ty = Never; simple = true }

let unit_ex = { e = Java "0L"; ty = Long; simple = true }

(* A block with these fields (Java expressions), of the class for its size: an atom,
   Block1..Block8 (field k declared in Block{k+1}), or BlockN (fields from 8 on in an array). *)
let new_block tag fields =
  match fields with
  | [] -> Printf.sprintf "Block.atom(%d)" tag
  | _ when List.length fields <= 8 ->
      Printf.sprintf "new Block%d(%d, %s)" (List.length fields) tag (String.concat ", " fields)
  | _ ->
      let first = List.filteri (fun i _ -> i < 8) fields and rest = List.filteri (fun i _ -> i >= 8) fields in
      Printf.sprintf "new BlockN(%d, %s, new Object[] {%s})" tag (String.concat ", " first) (String.concat ", " rest)

(* The largest typed record: TRec.LARGE *)
let typed_max = Trec_layout.max_fields

(* Typed records (core's TRec): a record of 2 to 12 fields whose int fields (int, char, bool, unit,
   constant-only variants: those whose value kind is Pintval) are Java longs and the others Objects,
   in a class per layout (Trec_layout), which the unit's output carries.
   The layout comes from the record's declaration (record_class, from the typed tree), at the
   allocation and at each access whose record type the typed tree gives, so both agree unless a
   field's type is abstract at one of them: an access tests for the exact class and falls back to
   the general helper (Rt.fi<k>, fm<k>...) for any other value.

   Which records: mutable ones with at least one int field. A long can cost more than a
   compressed reference, but avoids a separate Long when the box would be fresh.
   With accesses typed across units this was faster than requiring half the fields to be ints
   (the rule of the first version, TBlock, whose fields were an Object and a long slot each):
   AWFY CD 0.93-0.94x, DeltaBlue on GraalVM 0.73x against 0.85x. Immutable records keep Block1..8: typing them too (constants, tuples and
   constructors share their shapes) gained nothing measurable. A constructor's inline record is the
   exception (class_of_shape): no other value shares its shape. See COMPILER-GAPS.md. *)
let typed_layout ~mutable_ (kinds : Lambda.value_kind list) =
  let n = List.length kinds in
  let mask = List.fold_left (fun m (k, kind) -> if kind = Lambda.Pintval then m lor (1 lsl k) else m) 0
      (List.mapi (fun k kind -> (k, kind)) kinds) in
  if n >= 2 && n <= typed_max && mask <> 0 && mutable_ then Some (n, mask) else None

let trec_long = Trec_layout.long
let trec_access = Trec_layout.access
let trec_new = Trec_layout.make

(* All-float records of the unit being compiled: Pmakearray Pfloatarray builds both them and float
   array literals, so the typed tree says which is which. The locations of the unit's float record
   expressions, minus any shared with an array expression (ppx code can reuse a location): a
   Pmakearray Pfloatarray of 1 to 8 elements whose debug info is exactly one of these is a record,
   an FRec1..8 with double fields. Anything else (an array, a record built in code inlined from
   another unit, a constant record) stays a FloatBlock over a double[]: Rt.ff0..7 read both. *)
let float_record_locs : (string * int * int, unit) Hashtbl.t = Hashtbl.create 16

(* Without the tag of a copy of a functor (Functor_inline.retag) *)
let loc_key (l : Location.t) =
  (l.loc_start.pos_fname, snd (Functor_inline.untag l.loc_start.pos_cnum), snd (Functor_inline.untag l.loc_end.pos_cnum))

let scan_float_records (structure : Typedtree.structure) =
  Hashtbl.reset float_record_locs;
  let arrays = Hashtbl.create 16 in
  let expr (it : Tast_iterator.iterator) (e : Typedtree.expression) =
    (match e.exp_desc with
     | Texp_record { representation = Record_float; _ } -> Hashtbl.replace float_record_locs (loc_key e.exp_loc) ()
     | Texp_array _ -> Hashtbl.replace arrays (loc_key e.exp_loc) ()
     | _ -> ());
    Tast_iterator.default_iterator.expr it e
  in
  let it = { Tast_iterator.default_iterator with expr } in
  it.structure it structure;
  Hashtbl.iter (fun k () -> Hashtbl.remove float_record_locs k) arrays

let is_float_record_site (dbg : Debuginfo.t) =
  match dbg with
  | [ _ ] -> Hashtbl.mem float_record_locs (loc_key (Debuginfo.to_location dbg))
  | _ -> false

(* Type-directed field access. Rt.fi0..7, fm0..7 and their setters test for a Block first and a
   typed record (TRec) out of line, as any value may reach them. Where the typed tree says which
   record a field belongs to, and ocamljc makes that record a TRec (typed_layout, from the declared
   types of its fields) or a LongRef (one mutable int), the access tests for that exact class first
   (TRec1_R<n>_<mask>.gl<k>, sl<k>, go<k>, so<k>; Rt.getRefInt, setRefInt), the general helper
   being the fallback for any other value: a record made by the interpreter, Marshal, Obj, a
   constant, or one made where its field types were abstract. An allocation of a typed record
   takes its layout from the same place.

   The sites are found by location, as float records are: the location of a Texp_field,
   Texp_setfield, Texp_record or record pattern (Matching reads a pattern's fields at its
   location), when no other expression or pattern of the unit has it (ppx code can reuse one).
   A unit exports its sites in its .cmx (with the facts, below), so that code inlined from it keeps
   them: the debug info of an inlined primitive is the one of its own unit (the last item, with
   -g). A site found for the wrong primitive is harmless: the fast path tests the exact class,
   whose field k is what the layout says, and falls back to what the access would be without the
   site (an int read only where the primitive's kind says Immediate). *)
type record_class = Typed_record of int * int | Long_ref | Generic  (* Generic: a block *)

type site_kind = Get of int | Set of int | Whole  (* field pos read or written; a record or pattern *)

(* For raw_storage.ml and option_fields.ml. rs_fields: bit k set unless field k's type is certainly
   neither an array's nor an option's, which the field may hold without their block; bit k + 16 when it
   is ['a array], the storage of a polymorphic buffer; bit k + 32 when it is an option. *)
type record_site = {
  rs_class : record_class;
  rs_kind : site_kind;
  rs_fields : int;
  rs_params : (int * string) list;  (* fields of a functor parameter's type: see params_of *)
  rs_shape : record_shape;  (* when rs_params is not empty *)
  rs_proven : int;  (* the fields of rs_params that the copy this site is in has proven ints *)
}

(* What a record's class follows from: its number of fields, the int ones (bit k), whether one is
   mutable, whether it is a constructor's (an inline record) *)
and record_shape = { n : int; ints : int; mut : bool; inlined : bool }

let no_shape = { n = 0; ints = 0; mut = false; inlined = false }

let record_sites : (string * int * int, record_site) Hashtbl.t = Hashtbl.create 64

(* Types the compiler cannot see into count: the field may be one where it is stored. *)
let maybe_unwrapped env ty =
  try
    match Types.get_desc (Ctype.expand_head_opt env ty) with
    | Ttuple _ | Tarrow _ | Tobject _ | Tvariant _ | Tpackage _ -> false
    | Tconstr (p, _, _) when List.exists (Path.same p) Predef.[ path_string; path_bytes; path_float; path_int ] -> false
    | Tconstr (p, _, _) when Path.same p Predef.path_option -> true
    | Tconstr (p, _, _) -> (
        match (Env.find_type p env).type_kind with
        | Type_record (_, Record_unboxed _) | Type_variant (_, Variant_unboxed) -> true
        | Type_record _ | Type_variant _ | Type_open -> false
        | _ -> true)
    | _ -> true
  with _ -> true

let polymorphic_array env ty =
  try
    match Types.get_desc (Ctype.expand_head_opt env ty) with
    | Tconstr (p, [ elt ], _) when Path.same p Predef.path_array -> (
        match Types.get_desc elt with Tvar _ -> true | _ -> false)
    | _ -> false
  with _ -> false

let is_option env ty =
  try
    match Types.get_desc (Ctype.expand_head_opt env ty) with
    | Tconstr (p, _, _) -> Path.same p Predef.path_option
    | _ -> false
  with _ -> false

let unwrapped_fields env (lbl : Data_types.label_description) =
  let mask = ref 0 in
  Array.iteri
    (fun k (l : Data_types.label_description) ->
      if k < typed_max then begin
        if maybe_unwrapped env l.lbl_arg then mask := !mask lor (1 lsl k);
        if polymorphic_array env l.lbl_arg then mask := !mask lor (1 lsl (k + 16));
        if is_option env l.lbl_arg then mask := !mask lor (1 lsl (k + 32))
      end)
    lbl.lbl_all;
  !mask

let class_of_shape s =
  let kinds = List.init s.n (fun k -> if s.ints land (1 lsl k) <> 0 then Lambda.Pintval else Lambda.Pgenval) in
  let typed l = Typed_record (fst l, snd l) in
  if s.mut && s.n = 1 && s.ints = 1 then Some Long_ref
  else if s.mut then Option.map typed (typed_layout ~mutable_:true kinds)
  else
    (* an immutable record of a constructor (Node of { l; v; r; h }), which no tuple or other
       constructor shares: typed when that costs no memory, or when it has two int fields, of which
       one at least is likely to be outside the boxed ints' cache (a key beside a height). A typed
       map of int keys took 20% less time than one of blocks. *)
    match typed_layout ~mutable_:true kinds with
    | Some l when s.inlined && (Trec_layout.no_larger l || (fst l <= Trec_layout.small && Trec_layout.longs l >= 2)) ->
        Some (typed l)
    | _ -> None

let record_shape env (lbl : Data_types.label_description) =
  match lbl.lbl_repres with
  | Record_regular | Record_inlined _ -> (
      try
        let all = Array.to_list lbl.lbl_all in
        if List.exists (fun (l : Data_types.label_description) -> l.lbl_atomic <> Nonatomic) all then None
        else
          let mut = List.exists (fun (l : Data_types.label_description) -> l.lbl_mut = Mutable) all in
          let ints = ref 0 in
          List.iteri
            (fun k (l : Data_types.label_description) ->
              if Typeopt.value_kind env l.lbl_arg = Lambda.Pintval then ints := !ints lor (1 lsl k))
            all;
          let inlined = match lbl.lbl_repres with Record_inlined _ -> true | _ -> false in
          Some { n = List.length all; ints = !ints; mut; inlined }
      with _ -> None)
  | Record_float | Record_unboxed _ | Record_extension _ -> None

(* The functor applications of the unit, by location: the types that the argument defines as ints,
   such as Int's t, for Functor_inline.run. *)
let application_ints : (string * int * int, string list) Hashtbl.t = Hashtbl.create 8

let int_types (arg : Typedtree.module_expr) =
  try
    match Mtype.scrape arg.mod_env (Env.scrape_alias arg.mod_env arg.mod_type) with
    | Mty_signature sg ->
        List.filter_map
          (function
            | Types.Sig_type (id, { type_params = []; type_manifest = Some ty; _ }, _, _)
              when Typeopt.value_kind arg.mod_env ty = Lambda.Pintval ->
                Some (Ident.name id)
            | _ -> None)
          sg
    | _ -> []
  with _ -> []

(* The functor parameters of the unit, with the position of their functor in its file *)
let functor_params : (Ident.t, int) Hashtbl.t = Hashtbl.create 8

(* The fields of a functor parameter's type (field v : Ord.t, Ord a parameter): (k, "Ord/123.t"),
   the parameter's name, its functor's position, and the type's name. Where a copy of the functor
   is for an argument that defines that type as an int, they are ints (Functor_inline.facts). *)
let param_type env ty =
  match Types.get_desc (Ctype.expand_head_opt env ty) with
  | Tconstr (Pdot (Pident id, t), [], _) when Hashtbl.mem functor_params id ->
      Some (Printf.sprintf "%s/%d.%s" (Ident.name id) (Hashtbl.find functor_params id) t)
  | _ -> None

(* An array of a parameter's type: its elements' fact, then "[]" *)
let param_array env ty =
  try
    match Types.get_desc (Ctype.expand_head_opt env ty) with
    | Tconstr (p, [ elt ], _) when Path.same p Predef.path_array -> Option.map (fun t -> t ^ "[]") (param_type env elt)
    | _ -> None
  with _ -> None

let params_of env (lbl : Data_types.label_description) =
  let found = ref [] in
  Array.iteri
    (fun k (l : Data_types.label_description) ->
      if k < typed_max then
        try
          match param_type env l.lbl_arg, param_array env l.lbl_arg with
          | Some p, _ | None, Some p -> found := (k, p) :: !found
          | None, None -> ()
        with _ -> ())
    lbl.lbl_all;
  List.rev !found

(* Code growth: the copies of a functor that the unit's interface hides keep only the functions it
   uses. A module the interface hides still has a slot of the unit's global block (at or after
   [exported], the coercion's length), read only by this unit's code (or copies of it inlined
   elsewhere, whose reads are here too). Where every read of a slot, or of a let-bound module block,
   is a field's, the block's other pure fields become 0, and the functions that nothing refers to
   then are dropped. Effects, exceptions and other values stay. *)
let prune_modules ~module_ident ~exported lam =
  let open Lambda in
  let is_global = function Lambda.Lprim (Pgetglobal id, [], _) -> Ident.same id module_ident | _ -> false in
  let module H = Hashtbl in
  let pure_field = function
    | Lambda.Lvar _ | Lconst _ | Lfunction _ -> true
    | Lprim (Pfield _, [ Lvar _ ], _) -> true
    | _ -> false
  in
  let rec prune_tail used l =
    match l with
    | Lambda.Llet (k, vk, id, d, b) -> Lambda.Llet (k, vk, id, d, prune_tail used b)
    | Lletrec (bs, b) -> Lletrec (bs, prune_tail used b)
    | Lsequence (a, b) -> Lsequence (a, prune_tail used b)
    | Lprim (Pmakeblock (0, mut, None), fields, loc) ->
        Lprim
          ( Pmakeblock (0, mut, None),
            List.mapi
              (fun i f -> if List.mem i used || not (pure_field f) then f else Lambda.Lconst (Lambda.const_int 0))
              fields,
            loc )
    | l -> l
  in
  let changed = ref true and lam = ref lam and rounds = ref 0 in
  while !changed && !rounds < 6 do
    changed := false;
    incr rounds;
    (* uses: ident -> fields read; bare uses; slots *)
    let fields = H.create 256 and bare = H.create 256 and slot_fields = H.create 8 and slot_bare = H.create 8 in
    let slot_of = H.create 8 and all_bare = ref false in
    let rec uses (l : Lambda.lambda) =
      match l with
      | Lprim (Pfield (k, _, _), [ Lprim (Pfield (g, _, _), [ glob ], _) ], _) when is_global glob ->
          H.add slot_fields g k
      | Lprim (Pfield (g, _, _), [ glob ], _) when is_global glob -> H.replace slot_bare g ()
      | Lprim (Psetfield (g, _, _), [ glob; Lvar id ], _) when is_global glob -> H.replace slot_of id g
      | l when is_global l -> all_bare := true
      | Lprim (Pfield (n, _, _), [ Lvar id ], _) -> H.add fields id n
      | Lvar id | Lmutvar id -> H.replace bare id ()
      | Lassign (id, e) | Lifused (id, e) -> H.replace bare id (); uses e
      | l -> Lambda.shallow_iter ~tail:uses ~non_tail:uses l
    in
    uses !lam;
    let candidate id =
      (not (H.mem bare id))
      && match H.find_opt slot_of id with
         | None -> true
         | Some g -> g >= exported && (not !all_bare) && not (H.mem slot_bare g)
    in
    let used id =
      H.find_all fields id @ (match H.find_opt slot_of id with Some g -> H.find_all slot_fields g | None -> [])
    in
    let rec prune (l : Lambda.lambda) =
      match l with
      | Llet (k, vk, id, d, b) when candidate id ->
          let d' = prune_tail (used id) d in
          if d' <> d then changed := true;
          Llet (k, vk, id, prune d', prune b)
      | l -> Lambda.shallow_map prune l
    in
    lam := prune !lam
  done;
  (* dead functions, by reference counts *)
  let counts = Hashtbl.create 1024 in
  let rec count d (l : Lambda.lambda) =
    (match l with
     | Lvar id | Lmutvar id | Lassign (id, _) | Lifused (id, _) ->
         Hashtbl.replace counts id (d + Option.value ~default:0 (Hashtbl.find_opt counts id))
     | _ -> ());
    Lambda.shallow_iter ~tail:(count d) ~non_tail:(count d) l
  in
  count 1 !lam;
  let n id = Option.value ~default:0 (Hashtbl.find_opt counts id) in
  let rec removable (d : Lambda.lambda) =
    match d with
    | Lfunction _ | Lvar _ | Lconst _ -> true
    | Lprim (Pfield _, [ Lvar _ ], _) -> true
    | Lprim (Pmakeblock (0, _, None), fs, _) -> List.for_all removable fs
    | _ -> false
  in
  let rec dead (l : Lambda.lambda) =
    match l with
    | Llet (k, vk, id, d, b) ->
        let b = dead b in
        if n id = 0 && removable d then begin count (-1) d; b end else Llet (k, vk, id, dead d, b)
    | Lletrec (bs, b) ->
        let b = dead b in
        let inner = Hashtbl.create 8 in
        let rec self (l : Lambda.lambda) =
          (match l with
           | Lvar id when List.exists (fun (rb : Lambda.rec_binding) -> Ident.same rb.id id) bs ->
               Hashtbl.replace inner id (1 + Option.value ~default:0 (Hashtbl.find_opt inner id))
           | _ -> ());
          Lambda.shallow_iter ~tail:self ~non_tail:self l
        in
        List.iter (fun (rb : Lambda.rec_binding) -> self (Lfunction rb.def)) bs;
        if List.for_all (fun (rb : Lambda.rec_binding) -> n rb.id = Option.value ~default:0 (Hashtbl.find_opt inner rb.id)) bs
        then begin List.iter (fun (rb : Lambda.rec_binding) -> count (-1) (Lfunction rb.def)) bs; b end
        else Lletrec (List.map (fun (rb : Lambda.rec_binding) -> { rb with def = dead_fun rb.def }) bs, b)
    | l -> Lambda.shallow_map dead l
  and dead_fun (lf : Lambda.lfunction) =
    Lambda.lfunction' ~kind:lf.kind ~params:lf.params ~return:lf.return ~body:(dead lf.body) ~attr:lf.attr ~loc:lf.loc
  in
  if !rounds = 1 && not !changed then !lam else dead !lam

(* The array accesses of the unit (by location, as array_sites) whose array is of a parameter's
   type ("Ord/123.t[]"), and other units' *)
let param_arrays : (string * int * int, string) Hashtbl.t = Hashtbl.create 16
let other_param_arrays : (string * int * int, string) Hashtbl.t = Hashtbl.create 16

(* Array sites from the typed tree, as hints only: the runtime checks the actual storage on every
   access. [Flags]: Pintarray includes all immediates, and these are of a bool array. [Pointers]:
   an array of a type with both constants and blocks (a list, an option). Array.make n [] would
   start it as a long[], to be converted when the first block is stored; Rt.makePointers starts a
   long enough one as an Object[]. Polymorphic buffers can reuse an already boxed element in small
   arrays. (Chars and enumerations in byte[] storage were removed on 2026-12-21: no benchmark but
   Havlak used them, for 0.7% of its allocation.) *)
type array_site = Flags | Pointers | Polymorphic

let array_sites : (string * int * int, array_site) Hashtbl.t = Hashtbl.create 64

let bool_array ty =
  match Types.get_desc ty with
  | Tconstr (p, [ elt ], _) when Path.same p Predef.path_array ->
      (match Types.get_desc elt with
       | Tconstr (q, [], _) -> Path.same q Predef.path_bool
       | _ -> false)
  | _ -> false

let array_layout env ty =
  try
    match Types.get_desc (Ctype.expand_head_opt env ty) with
    | Tconstr (p, [ elt ], _) when Path.same p Predef.path_array -> (
        match Types.get_desc (Ctype.expand_head_opt env elt) with
        | Tvar _ -> Some Polymorphic
        | Tconstr (q, _, _) -> (
            match (Env.find_type q env).type_kind with
            | Type_variant (constructors, Variant_regular) ->
                let constant (c : Types.constructor_declaration) = c.cd_args = Cstr_tuple [] in
                if List.for_all constant constructors then None
                else if List.exists constant constructors then Some Pointers else None
            | _ -> None)
        | _ -> None)
    | _ -> None
  with _ -> None

let scan_record_sites (structure : Typedtree.structure) =
  Hashtbl.reset record_sites;
  Hashtbl.reset array_sites;
  (* Array syntax gives the ghost Array.get/set identifier and the application
     the same location. Only applications compete for a primitive site. *)
  let applications = Hashtbl.create 128 in
  let seen = Hashtbl.create 1024 in
  let note l = Hashtbl.replace seen l (1 + Option.value ~default:0 (Hashtbl.find_opt seen l)) in
  let site loc env (lbl : Data_types.label_description) kind =
    match record_shape env lbl with
    | None -> ()
    | Some shape -> (
        let params = params_of env lbl in
        match class_of_shape shape, params with
        | None, [] -> ()
        | c, _ ->
            Hashtbl.replace record_sites (loc_key loc)
              { rs_class = Option.value c ~default:Generic; rs_kind = kind; rs_fields = unwrapped_fields env lbl;
                rs_params = params; rs_shape = (if params = [] then no_shape else shape); rs_proven = 0 })
  in
  let module_expr (it : Tast_iterator.iterator) (m : Typedtree.module_expr) =
    (match m.mod_desc with
     | Tmod_functor (Named (Some id, _, _), _) -> Hashtbl.replace functor_params id m.mod_loc.loc_start.pos_cnum
     | Tmod_apply (_, arg, _) -> (
         match int_types arg with [] -> () | ts -> Hashtbl.replace application_ints (loc_key m.mod_loc) ts)
     | _ -> ());
    Tast_iterator.default_iterator.module_expr it m
  in
  let expr (it : Tast_iterator.iterator) (e : Typedtree.expression) =
    note (loc_key e.exp_loc);
    (match e.exp_desc with
     | Texp_apply (_, (_, Arg first) :: _) ->
         let k = loc_key e.exp_loc in
         if Hashtbl.mem applications k then begin Hashtbl.remove array_sites k; Hashtbl.remove param_arrays k end
         else begin
           Hashtbl.add applications k ();
           Option.iter (Hashtbl.replace param_arrays k) (param_array first.exp_env first.exp_type);
           if bool_array e.exp_type || bool_array first.exp_type then Hashtbl.add array_sites k Flags
           else
             Option.iter (Hashtbl.add array_sites k) (array_layout e.exp_env e.exp_type)
         end
     | Texp_field (_, _, lbl) -> site e.exp_loc e.exp_env lbl (Get lbl.lbl_pos)
     | Texp_setfield (_, _, lbl, _) -> site e.exp_loc e.exp_env lbl (Set lbl.lbl_pos)
     | Texp_record { fields; _ } when Array.length fields > 0 -> site e.exp_loc e.exp_env (fst fields.(0)) Whole
     | _ -> ());
    Tast_iterator.default_iterator.expr it e
  in
  let pat : type k. Tast_iterator.iterator -> k Typedtree.general_pattern -> unit =
   fun it p ->
    note (loc_key p.pat_loc);
    (match (p.pat_desc : k Typedtree.pattern_desc) with
     | Tpat_record ((_, lbl, _) :: _, _) -> site p.pat_loc p.pat_env lbl Whole
     | _ -> ());
    Tast_iterator.default_iterator.pat it p
  in
  let it = { Tast_iterator.default_iterator with expr; pat; module_expr } in
  Hashtbl.reset functor_params;
  Hashtbl.reset application_ints;
  Hashtbl.reset param_arrays;
  it.structure it structure;
  Hashtbl.filter_map_inplace (fun k s -> if Hashtbl.find seen k = 1 then Some s else None) record_sites

(* The sites as exported in the .cmx: "#F file" then "#<kind> start end pos n mask fields" lines, kind g
   (a read of field pos), s (a write), w (a record or pattern), and l for a LongRef's sites. "#a start end" is an Array.make's of Pointers,
   a choice of storage that is right for any element. Not Polymorphic: inlined where the elements
   are ints (Array.init), it would box them (fannkuch took twice as long). *)
let export_sites () =
  let by_file = Hashtbl.create 4 in
  let add f line = Hashtbl.replace by_file f (line :: Option.value ~default:[] (Hashtbl.find_opt by_file f)) in
  Hashtbl.iter
    (fun (f, a, b) s ->
      match s with
      | Pointers -> add f (Printf.sprintf "#a %d %d" a b)
      | Polymorphic | Flags -> ())
    array_sites;
  Hashtbl.iter (fun (f, a, b) p -> add f (Printf.sprintf "#p %d %d %s" a b p)) param_arrays;
  Hashtbl.iter
    (fun (f, a, b) s ->
      let kind, pos = match s.rs_kind with Get p -> ('g', p) | Set p -> ('s', p) | Whole -> ('w', -1) in
      let line =
        match s.rs_class, s.rs_params with
        | _, (_ :: _ as params) ->
            (* "#P kind start end pos fields n ints mutable inline k=param,...": readers of the other
               lines skip these *)
            let sh = s.rs_shape in
            Printf.sprintf "#P %c %d %d %d %d %d %d %d %d %s" kind a b pos s.rs_fields sh.n sh.ints (Bool.to_int sh.mut)
              (Bool.to_int sh.inlined) (String.concat "," (List.map (fun (k, p) -> Printf.sprintf "%d=%s" k p) params))
        | Typed_record (n, mask), [] -> Printf.sprintf "#%c %d %d %d %d %d %d" kind a b pos n mask s.rs_fields
        | Long_ref, [] -> Printf.sprintf "#l%c %d %d %d 1 1 0" kind a b pos
        | Generic, [] -> ""
      in
      if line <> "" then add f line)
    record_sites;
  Hashtbl.fold (fun f lines acc -> ("#F " ^ f) :: List.sort compare lines @ acc) by_file []

(* Sites of other units, from their exported lines (see imported_sites) *)
let other_sites : (string * int * int, record_site) Hashtbl.t = Hashtbl.create 64

let other_array_sites : (string * int * int, array_site) Hashtbl.t = Hashtbl.create 64

let import_sites lines =
  let file = ref "" in
  List.iter
    (fun line ->
      if String.length line > 3 && String.sub line 0 3 = "#F " then file := String.sub line 3 (String.length line - 3)
      else
        match String.split_on_char ' ' line with
        | [ k; a; b; pos; n; mask; fields ] when String.length k >= 2 && k.[0] = '#' -> (
            try
              let a = int_of_string a and b = int_of_string b and pos = int_of_string pos in
              let n = int_of_string n and mask = int_of_string mask in
              let lr = k.[1] = 'l' in
              let kc = if lr then k.[2] else k.[1] in
              let rs_kind = match kc with 'g' -> Get pos | 's' -> Set pos | _ -> Whole in
              let rs_class = if lr then Long_ref else Typed_record (n, mask) in
              Hashtbl.replace other_sites (!file, a, b)
                { rs_class; rs_kind; rs_fields = int_of_string fields; rs_params = []; rs_shape = no_shape; rs_proven = 0 }
            with _ -> ())
        | [ "#P"; kind; a; b; pos; fields; n; ints; mut; inl; params ] when String.length kind = 1 -> (
            try
              let i = int_of_string in
              let pos = i pos in
              let rs_kind = match kind.[0] with 'g' -> Get pos | 's' -> Set pos | _ -> Whole in
              let rs_shape = { n = i n; ints = i ints; mut = mut = "1"; inlined = inl = "1" } in
              let rs_params =
                List.map
                  (fun kp -> let e = String.index kp '=' in (i (String.sub kp 0 e), String.sub kp (e + 1) (String.length kp - e - 1)))
                  (String.split_on_char ',' params)
              in
              Hashtbl.replace other_sites (!file, i a, i b)
                { rs_class = Option.value (class_of_shape rs_shape) ~default:Generic; rs_kind; rs_fields = i fields;
                  rs_params; rs_shape; rs_proven = 0 }
            with _ -> ())
        | [ "#p"; a; b; p ] -> (
            match int_of_string_opt a, int_of_string_opt b with
            | Some a, Some b -> Hashtbl.replace other_param_arrays (!file, a, b) p
            | _ -> ())
        | [ "#a"; a; b ] -> (
            match int_of_string_opt a, int_of_string_opt b with
            | Some a, Some b -> Hashtbl.replace other_array_sites (!file, a, b) Pointers
            | _ -> ())
        | _ -> ())
    lines

(* The innermost location of a primitive's debug info: its own, in the unit it was written in. *)
let site_key (dbg : Debuginfo.t) =
  match List.rev dbg with
  | [] -> None
  | d :: _ -> Some (loc_key (Debuginfo.to_location [ d ]))

(* The expansion a primitive is in (Functor_inline.facts), 0 if none *)
let site_tag (dbg : Debuginfo.t) =
  match List.rev dbg with
  | [] -> 0
  | d :: _ -> fst (Functor_inline.untag (Debuginfo.to_location [ d ]).loc_start.pos_cnum)

(* [load] reads the imported units' sites (load_other_sites) *)
let array_site ?(load = ignore) dbg =
  Option.bind (site_key dbg) (fun k ->
      match Hashtbl.find_opt array_sites k with
      | Some s -> Some s
      | None -> load (); Hashtbl.find_opt other_array_sites k)

let int_array_access dbg =
  match array_site dbg with
  | Some Flags -> ("getFlag", "setFlag")
  | _ -> ("ageti", "aseti")

(* Field n of a value (usually a block; Rt.f0..f7 also read a compiled closure's slots). *)
let field_read e n = if n < 8 then Printf.sprintf "Rt.f%d(%s)" n e else Printf.sprintf "Rt.fN(%s, %d)" e n

let field_write e n v = if n < 8 then Printf.sprintf "Rt.set%d(%s, %s)" n e v else Printf.sprintf "Rt.setN(%s, %d, %s)" e n v

let java_type = function
  | Obj | IntRef | Never -> "Object"
  | Long -> "long"
  | Dbl -> "double"
  | Bool -> "boolean"
  | Clo -> "Clo"

let default_value = function
  | Obj | Clo | IntRef | Never -> "null"
  | Long -> "0L"
  | Dbl -> "0.0"
  | Bool -> "false"

(* A cast of an Object value. Through Object unless it is a variable: an expression typed Obj
   can have a narrower Java type (new Block(..), Double.valueOf(..)), and javac rejects a cast
   between unrelated classes, which unsound code (Obj.magic, unreachable GADT cases) can need. *)
let as_object e =
  let ident = String.for_all (fun c -> c = '_' || c = '$' || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')) e in
  if ident then e else "((Object) " ^ e ^ ")"

let cast cls e = Printf.sprintf "((%s) %s)" cls (as_object e)

(* Float primitives that core's FloatPrims implements as exactly one java.lang.Math call
   (floatResult(Math.m(d(x)...))): primitive -> (method, arity). *)
let math_prims : (string, string * int) Hashtbl.t =
  let t = Hashtbl.create 32 in
  List.iter
    (fun (p, m, n) -> Hashtbl.replace t p (m, n))
    [ ("caml_abs_float", "abs", 1); ("caml_exp_float", "exp", 1); ("caml_floor_float", "floor", 1);
      ("caml_ceil_float", "ceil", 1); ("caml_nextafter_float", "nextAfter", 2); ("caml_log_float", "log", 1);
      ("caml_sqrt_float", "sqrt", 1); ("caml_cbrt_float", "cbrt", 1); ("caml_power_float", "pow", 2);
      ("caml_sin_float", "sin", 1); ("caml_sinh_float", "sinh", 1); ("caml_cos_float", "cos", 1);
      ("caml_cosh_float", "cosh", 1); ("caml_tan_float", "tan", 1); ("caml_tanh_float", "tanh", 1);
      ("caml_asin_float", "asin", 1); ("caml_acos_float", "acos", 1); ("caml_atan_float", "atan", 1);
      ("caml_atan2_float", "atan2", 2); ("caml_hypot_float", "hypot", 2); ("caml_expm1_float", "expm1", 1);
      ("caml_log1p_float", "log1p", 1); ("caml_copysign_float", "copySign", 2) ];
  t

(* Boxed int literals outside Long's cache (-128..127), which Long.valueOf allocates each time:
   static final fields of the unit, declared first in its class. *)
let is_long_literal e =
  let n = String.length e in
  n >= 2 && e.[n - 1] = 'L'
  && String.for_all (fun c -> (c >= '0' && c <= '9') || c = '-') (String.sub e 0 (n - 1))
  && (match Int64.of_string_opt (String.sub e 0 (n - 1)) with
      | Some v -> Int64.compare v (-128L) < 0 || Int64.compare v 127L > 0
      | None -> false)

let boxed_long state e =
  if is_long_literal e then begin
    match Hashtbl.find_opt state.long_consts e with
    | Some f -> f
    | None ->
        let f = "LC_" ^ String.map (fun c -> if c = '-' then 'm' else c) (String.sub e 0 (String.length e - 1)) in
        Hashtbl.replace state.long_consts e f;
        f
  end
  else "Long.valueOf(" ^ e ^ ")"

let conv state x target =
  (* A cell hint carries through lets and closure captures. Its Java type stays Object:
     generic blocks can reach the same read after a closure is unmarshalled. *)
  let boxed_ty = function IntRef -> Obj | t -> t in
  let source = boxed_ty x.ty and target = boxed_ty target in
  let e = expr_text x in
  if source = target then e
  else
    match (source, target) with
    | Long, Obj -> boxed_long state e
    | Dbl, Obj -> "Double.valueOf(" ^ e ^ ")"
    | Bool, Obj -> "Values.bool(" ^ e ^ ")"
    | Clo, Obj -> e
    | Obj, Long -> cast "Long" e ^ ".longValue()"
    | Bool, Long -> "(" ^ e ^ " ? 1L : 0L)"
    | Obj, Dbl -> cast "Double" e ^ ".doubleValue()"
    | Long, Dbl -> "((double) " ^ e ^ ")" (* not produced by typed code *)
    | Obj, Bool -> "Rt.truthy(" ^ e ^ ")"
    | Long, Bool -> "(" ^ e ^ " != 0L)"
    | Obj, Clo -> cast "Clo" e
    | _, Never | Never, _ -> failwith "ocamljc: conversion of an unreachable value"
    | _ ->
        failwith
          (Printf.sprintf "ocamljc: cannot convert %s to %s" (java_type x.ty) (java_type target))

let ex ?(simple = false) ty e = { e = Java e; ty; simple }

(* The poll point of a loop (while, for, a self-recursive function): the flag read opaquely (so
   the JIT cannot hoist it out of the loop) but only every 1024 iterations, which keeps the
   loop's optimisation (an opaque read in every iteration cost up to 2.4x under Graal). A loop
   waiting for a signal handler or another thread still polls every few microseconds. *)
let counted_poll pc = Printf.sprintf "if ((++%s & 1023) == 0) Rt.poll();\n" pc

(* Body buffers keep Java spelling separate from local lifetimes. Most Java
   expressions are still assembled as strings. A private delimiter carries a
   local's identity through that assembly; it cannot appear in Java literals
   emitted by java_string. It is removed when the statement is recorded. *)
module Body = struct
  module Names = Set.Make (String)

  let reference name = "\000" ^ name ^ "\000"

  type fragment = { text : string; uses : Names.t }
  type statement = {
    code : code;
    declaration : string option;
    uses : Names.t;
    may_collect : bool;
    falls_through : bool;
  }
  and code =
    | Line of string
    | Group of (string * statement list) list * string

  type frame = {
    enclosing : statement list;
    mutable header : fragment;
    mutable arms : (fragment * statement list) list;
  }
  type t = {
    mutable rev : statement list;
    mutable frames : frame list;
    mutable length : int;
  }

  let create () = { rev = []; frames = []; length = 0 }
  let length b = b.length
  let clear b = b.rev <- []; b.frames <- []; b.length <- 0

  let fragment text =
    match String.index_opt text '\000' with
    | None -> { text; uses = Names.empty }
    | Some first ->
        let out = Buffer.create (String.length text) in
        let rec collect start opening uses =
          Buffer.add_substring out text start (opening - start);
          let closing = String.index_from text (opening + 1) '\000' in
          let name = String.sub text (opening + 1) (closing - opening - 1) in
          Buffer.add_string out name;
          let uses = Names.add name uses in
          let start = closing + 1 in
          match String.index_from_opt text start '\000' with
          | Some next -> collect start next uses
          | None ->
              Buffer.add_substring out text start (String.length text - start);
              { text = Buffer.contents out; uses }
        in
        collect 0 first Names.empty

  let add_fragment b text =
    let f = fragment text in
    b.length <- b.length + String.length f.text;
    f

  let line ?declaration ?(may_collect = true) ?(falls_through = true) b text =
    let f = add_fragment b text in
    b.rev <- { code = Line f.text; declaration; uses = f.uses; may_collect; falls_through } :: b.rev

  let emit b fmt = Printf.ksprintf (line b) fmt
  let emit_pure b fmt = Printf.ksprintf (line ~may_collect:false b) fmt
  let emit_exit b fmt = Printf.ksprintf (line ~falls_through:false b) fmt

  let declare b ~reference jty name init =
    let declaration = if reference then Some (fragment name).text else None in
    let rhs = match init with None -> "" | Some value -> " = " ^ value in
    line ?declaration ~may_collect:(Option.is_some init) b (jty ^ " " ^ name ^ rhs ^ ";\n")

  let open_group b fmt =
    Printf.ksprintf (fun text ->
        let header = add_fragment b text in
        b.frames <- { enclosing = b.rev; header; arms = [] } :: b.frames;
        b.rev <- []) fmt

  let next_arm b fmt =
    Printf.ksprintf (fun text ->
        match b.frames with
        | [] -> invalid_arg "Body.next_arm"
        | f :: _ ->
            f.arms <- (f.header, List.rev b.rev) :: f.arms;
            f.header <- add_fragment b text;
            b.rev <- []) fmt

  let close_group ?(falls_through = true) b =
    match b.frames with
    | [] -> invalid_arg "Body.close_group"
    | f :: rest ->
        let arms = List.rev ((f.header, List.rev b.rev) :: f.arms) in
        let uses =
          List.fold_left
            (fun uses ((header : fragment), body) ->
              List.fold_left
                (fun uses statement -> Names.union uses statement.uses)
                (Names.union uses header.uses) body)
            Names.empty arms
        in
        (* Opening fragments can call, for example switch scrutinees and if
           conditions, so treat the group as a possible collection point. *)
        let closing = (add_fragment b "}\n").text in
        let code = Group (List.map (fun (header, body) -> header.text, body) arms, closing) in
        b.frames <- rest;
        b.rev <- { code; declaration = None; uses; may_collect = true; falls_through } :: f.enclosing

  let append dst src =
    if src.frames <> [] then invalid_arg "Body.append: open group";
    dst.rev <- src.rev @ dst.rev;
    dst.length <- dst.length + src.length

  (* Any use in a control-flow group keeps a reference declared outside it
     alive until the group exits. This includes loop back edges, exceptions,
     and jumps to enclosing labels. Declarations inside an arm are local to
     that arm, so they can still be cleared before a collection within it. *)
  let render b =
    if b.frames <> [] then invalid_arg "Body.render: open group";
    let out = Buffer.create b.length in
    let rec statements code =
      let steps = Array.of_list code in
      let count = Array.length steps in
      let last_use = Hashtbl.create 16 and last_collect = ref (-1) in
      let clears = Array.make count [] in
      for i = count - 1 downto 0 do
        let s = steps.(i) in
        Names.iter (fun name -> if not (Hashtbl.mem last_use name) then Hashtbl.add last_use name i) s.uses;
        Option.iter (fun name ->
            let last = Option.value (Hashtbl.find_opt last_use name) ~default:i in
            if last < !last_collect && steps.(last).falls_through then
              clears.(last) <- name :: clears.(last)) s.declaration;
        if s.may_collect && !last_collect < 0 then last_collect := i
      done;
      Array.iteri (fun i s ->
          (match s.code with
           | Line text -> Buffer.add_string out text
           | Group (arms, closing) ->
               List.iter (fun (opening, body) -> Buffer.add_string out opening; statements body) arms;
               Buffer.add_string out closing);
          List.iter (fun name -> Printf.bprintf out "%s = null;\n" name) clears.(i)) steps
    in
    statements (List.rev b.rev);
    Buffer.contents out
end

(* Join of branch types: the type of an if/switch/catch/try result. *)
let join a b =
  match (a, b) with
  | Never, t | t, Never -> t
  | a, b when a = b -> a
  | Clo, Obj | Obj, Clo -> Obj
  | _ -> Obj

(* ------------------------------------------------------------------ function context *)

type catch_info = {
  label : string;
  vars : (string * ty) list;
  mutable used : bool;
}

type fctx = {
  emission : emission;
  counter : int ref;
  ranges : (V.t, int * int) Hashtbl.t;
  mutable own_env : (string * closure_layout) option;
  (* Tail arms of oversized functions may emit their own static methods. *)
  outline : (fctx -> Body.t -> ulambda -> ex option) option;
  flabel : string;
  fparams : string list;  (* Java names of the parameters (env last), for self tail calls *)
  mutable self_used : bool;
  returns : bool;  (* a method returning a value (functions; not the void initialisers) *)
  mutable ret : ty;  (* its Java result: Obj, or Long for an int-returning function's f$u *)
  fparam_tys : ty list;  (* the parameters' Java types (Long, Dbl for unboxed ones) *)
  mutable in_try : int;  (* try bodies of this method around the code being compiled *)
  vars : (V.t, string * ty) Hashtbl.t;
  mutable_vars : (V.t, unit) Hashtbl.t;
  catches : (int, catch_info) Hashtbl.t;
}

(* Size of the methods large code is split into (characters of Java; see split_init). *)
let split_chars = 16000

let fresh counter prefix =
  incr counter;
  prefix ^ string_of_int !counter

let var_name counter v = mangle (V.name v) ^ "_" ^ string_of_int (incr counter; !counter)

let emit_java = Printf.bprintf
let emit = Body.emit

let reference_type = function Obj | Clo | IntRef -> true | Long | Dbl | Bool | Never -> false
let local_name ty name = if reference_type ty then Body.reference name else name
let declare buf ty name init = Body.declare buf ~reference:(reference_type ty) (java_type ty) name init

let with_buf f =
  let b = Body.create () in
  let r = f b in
  (b, r)

let bind ctx v name ty = Hashtbl.add ctx.vars v (name, ty)

let unbind ctx v = Hashtbl.remove ctx.vars v

(* A Java statement from an expression evaluated only for its effects. *)
let discard buf x =
  if x.ty = Never || x.simple then ()
  else
    match x.ty with
    | Obj | Clo | IntRef -> emit buf "Rt.ignore(%s);\n" (expr_text x)
    | Long | Dbl | Bool -> emit buf "Rt.ignore(%s);\n" (expr_text x)
    | Never -> ()

(* The Java type of a let-bound variable. *)
let let_ty mut (kind : P.value_kind) def x =
  match (mut, kind) with
  | _, P.Pintval when not (opaque_immediate def) -> Long
  | _, P.Pfloatval -> Dbl
  | Asttypes.Mutable, _ -> Obj
  | Asttypes.Immutable, _ -> ( match x.ty with Long | Dbl | Clo | IntRef -> x.ty | Bool -> Long | _ -> Obj)

(* Binds a value to a fresh temporary, so that it is evaluated now. *)
let spill ctx buf x =
  if x.simple || x.ty = Never then x
  else begin
    let t = local_name x.ty (fresh ctx.counter "t") in
    declare buf x.ty t (Some (expr_text x));
    { x with e = Java t; simple = true }
  end

(* Unboxed signatures: a function with int or float parameters, or an int result, is compiled
   to f$u with long/double parameters and a long result (Rt.RAISED for an exception, see Rt),
   and f, with Object ones, wraps it for closures and other units. Direct calls in the unit call
   f$u. *)
let kind_ty (k : Lambda.value_kind) = match k with Pintval -> Long | Pfloatval -> Dbl | _ -> Obj

let sig_of_kinds (ks, (r : Lambda.value_kind)) =
  (List.map kind_ty ks, (match r with Pintval -> Long | Pfloatval -> Dbl | _ -> Obj))

let sig_of (f : ufunction) = sig_of_kinds (List.map snd f.params, f.return)

(* A function's parameter types and result type; another unit's once its facts have been read. *)
let fun_sig state lbl =
  match Hashtbl.find_opt state.fun_kinds lbl with
  | Some kinds -> Some (sig_of_kinds kinds)
  | None -> Hashtbl.find_opt state.unit_sigs lbl

let unboxed_sig (ptys, rty) = rty <> Obj || List.exists (fun t -> t <> Obj) ptys

(* ------------------------------------------------------------------ call facts *)

(* Leaner call sites. A non-tail call site checks its result for a returned exception
   (instanceof OCamlException, or Rt.RAISED for f$u) and catches the tail calls its callee
   defers (TailCall, see tail_call). A direct call needs neither when the callee cannot do it:

   - may_raise: the function may return an exception. It does if, outside the try bodies of
     its own method (where raises and propagation throw), it raises, calls a function that may
     raise (directly or in tail position), or calls an unknown function (a closure, a method,
     an effect primitive). Exceptions that are thrown (primitives' errors, Stack_overflow,
     signal handlers, Java exceptions, raises inside a try, the initialisers' raises) unwind to
     the nearest handler without the call site's help, so they do not count.
   - may_tail: the function may throw a TailCall. It does if it has a tail call that tail_call
     may throw (to a function of its own let rec group other than its own loop, to a closure,
     a method, an effect primitive), or a plain tail call (out of its group) to a function that
     may throw one.

   Both are least fixpoints over the unit's functions, starting from "cannot". Functions of other
   units have the facts their .cmx records (export_facts); unknown ones may do both. *)
let unknown_facts = { may_raise = true; may_tail = true }

(* Facts are written into the .cmx's ui_send_fun (send functions needed: used only by ocamlopt's
   linker, never by ocamljc), so that the .cmx's CRC covers them: a unit compiled against a .cmx
   is recompiled with the same rules as for cross-module inlining. The list is a marker, the
   length of a text, and its bytes, 7 per int. *)
let facts_marker = 0x6f636a6366_01

let encode_facts text =
  let n = String.length text in
  let word i =
    let w = ref 0 in
    for k = 6 downto 0 do
      let j = (7 * i) + k in
      w := (!w lsl 8) lor (if j < n then Char.code text.[j] else 0)
    done;
    !w
  in
  facts_marker :: n :: List.init ((n + 6) / 7) word

let decode_facts = function
  | m :: n :: words when m = facts_marker && n >= 0 && List.length words = (n + 6) / 7 ->
      let b = Bytes.create n in
      List.iteri
        (fun i w -> for k = 0 to 6 do let j = (7 * i) + k in if j < n then Bytes.set b j (Char.chr ((w lsr (8 * k)) land 0xff)) done)
        words;
      Some (Bytes.to_string b)
  | _ -> None

(* The facts this unit exports: "label rt" per line, '-' for a fact that does not hold; then, if the
   function has an unboxed method (f$u), the types of its result and parameters (O, L or D), with a
   '?' if it has a second version for callers that match its option (option_return.ml). Only the
   functions with something to say. *)
let export_facts state (funs : ufunction list) =
  let lines =
    List.filter_map
      (fun (fn : ufunction) ->
        let lbl = fn.label in
        let f = Option.value (Hashtbl.find_opt state.call_facts lbl) ~default:unknown_facts in
        let facts = Printf.sprintf "%s %c%c" lbl (if f.may_raise then 'r' else '-') (if f.may_tail then 't' else '-') in
        let (tys, ret) as sg = sig_of fn in
        let matched = Hashtbl.mem state.option_returns lbl in
        if unboxed_sig sg || matched then
          let ty = function Long -> "L" | Dbl -> "D" | _ -> "O" in
          Some (Printf.sprintf "%s %s%s" facts (String.concat "" (List.map ty (ret :: tys))) (if matched then "?" else ""))
        else if f.may_raise && f.may_tail then None
        else Some facts)
      funs
  in
  String.concat "\n" (List.sort compare lines @ export_sites () @ Functor_inline.export ())

(* Another unit's facts, as lines: from the .cmx that Closure read for it (the same file, by its
   CRC), so only for units this one imports. *)
let unit_lines : (string, string list) Hashtbl.t = Hashtbl.create 16

let imported_lines u =
  match Hashtbl.find_opt unit_lines u with
  | Some l -> l
  | None ->
      let lines =
        try
          match List.assoc_opt u (Compilenv.current_unit_infos ()).Cmx_format.ui_imports_cmx with
          | Some (Some crc) -> (
              let ui, crc' = Compilenv.read_unit_info (Load_path.find_normalized (u ^ ".cmx")) in
              if ui.Cmx_format.ui_name <> u || crc <> crc' then []
              else match decode_facts ui.Cmx_format.ui_send_fun with Some text -> String.split_on_char '\n' text | None -> [])
          | _ -> []
        with _ -> []
      in
      Hashtbl.replace unit_lines u lines;
      lines

let imported_facts state u =
  match Hashtbl.find_opt state.unit_facts u with
  | Some t -> t
  | None ->
      let t = Hashtbl.create 64 in
      let sites = ref [] in
      List.iter
        (fun line ->
          if String.starts_with ~prefix:Functor_inline.line_prefix line then ()
          else if String.length line > 0 && line.[0] = '#' then sites := line :: !sites
          else
            match String.split_on_char ' ' line with
            | lbl :: fl :: rest when String.length fl = 2 -> (
                let facts = { may_raise = fl.[0] <> '-'; may_tail = fl.[1] <> '-' } in
                Hashtbl.replace t lbl facts;
                match rest with
                | [ types ] when types <> "" ->
                    let n = String.length types in
                    let matched = types.[n - 1] = '?' in
                    let ty i = match types.[i] with 'L' -> Long | 'D' -> Dbl | _ -> Obj in
                    let sg = (List.init ((if matched then n - 1 else n) - 1) (fun i -> ty (i + 1)), ty 0) in
                    Hashtbl.replace state.unit_sigs lbl sg;
                    if matched then begin
                      let lbl = Option_return.variant lbl in
                      Hashtbl.replace t lbl facts;
                      Hashtbl.replace state.unit_sigs lbl sg
                    end
                | _ -> ())
            | _ -> ())
        (imported_lines u);
      import_sites (List.rev !sites);
      Hashtbl.replace state.unit_facts u t;
      t

(* Another unit's functor, by its label (caml<Unit>.<name>), to be expanded (Functor_inline) *)
let imported_functors : (string, (string, Functor_inline.def Lazy.t) Hashtbl.t) Hashtbl.t = Hashtbl.create 16

let imported_functor label =
  match String.index_opt label Compilenv.symbol_separator with
  | Some i when String.starts_with ~prefix:"caml" label ->
      let u = String.sub label 4 (i - 4) in
      let t =
        match Hashtbl.find_opt imported_functors u with
        | Some t -> t
        | None ->
            let t = Hashtbl.create 8 in
            List.iter
              (fun l -> Option.iter (fun (label, f) -> Hashtbl.replace t label f) (Functor_inline.import_line l))
              (imported_lines u);
            Hashtbl.replace imported_functors u t;
            t
      in
      Option.map Lazy.force (Hashtbl.find_opt t label)
  | _ -> None

(* The record sites of the units this one imports (see record_sites), read once per unit. *)
let other_sites_loaded = ref false

let load_other_sites state =
  if not !other_sites_loaded then begin
    other_sites_loaded := true;
    List.iter
      (fun (u, crc) -> if crc <> None && u <> state.unit_name then ignore (imported_facts state u))
      (Compilenv.current_unit_infos ()).Cmx_format.ui_imports_cmx
  end

let record_site state dbg =
  let refine s =
    match s.rs_params, Hashtbl.find_opt Functor_inline.facts (site_tag dbg) with
    | [], _ | _, None -> s
    | params, Some facts ->
        let proven = List.fold_left (fun m (k, p) -> if List.mem p facts then m lor (1 lsl k) else m) 0 params in
        (* an int array: an ordinary one, not a polymorphic buffer's storage (Raw_storage) *)
        let arrays =
          List.fold_left
            (fun m (k, p) ->
              if String.ends_with ~suffix:"[]" p && List.mem (String.sub p 0 (String.length p - 2)) facts then
                m lor (1 lsl k) lor (1 lsl (k + 16))
              else m)
            0 params
        in
        let s = { s with rs_fields = s.rs_fields land lnot arrays } in
        if proven = 0 then s
        else
          let shape = { s.rs_shape with ints = s.rs_shape.ints lor proven } in
          { s with rs_class = Option.value (class_of_shape shape) ~default:Generic; rs_proven = proven }
  in
  match site_key dbg with
  | None -> None
  | Some k -> (
      match Hashtbl.find_opt record_sites k with
      | Some s -> Some (refine s)
      | None ->
          load_other_sites state;
          Option.map refine (Hashtbl.find_opt other_sites k))

(* The site's layout, if it is a typed record's and field n's (a read if not set). *)
let site_layout site ~set n =
  match site with
  | Some { rs_class = Typed_record (arity, mask); rs_kind } when n < arity -> (
      match rs_kind with
      | Get p when p = n && not set -> Some (arity, mask)
      | Set p when p = n && set -> Some (arity, mask)
      | Whole -> Some (arity, mask)
      | _ -> None)
  | _ -> None

(* The layout of the typed record whose Object field n a site reads or writes, if that may hold a
   bare array ([buffer]: if raw_storage.ml may put one there). *)
let array_field ?(buffer = false) state dbg ~set n =
  match if n < typed_max then record_site state dbg else None with
  | Some s when s.rs_fields land (1 lsl if buffer then n + 16 else n) <> 0 -> (
      match site_layout (Some s) ~set n with Some l when not (trec_long l n) -> Some l | _ -> None)
  | _ -> None

let block_layout state dbg mut shape =
  match record_site state dbg, mut, shape with
  | Some { rs_class = Typed_record (n, mask); rs_kind = Whole }, _, _ -> Some (n, mask)
  | Some _, _, _ -> None
  | None, Asttypes.Mutable, Some kinds -> typed_layout ~mutable_:true kinds
  | None, _, _ -> None

(* Whether field n, of a typed record, is declared an option *)
let option_field state dbg ~set n =
  match if n < typed_max then record_site state dbg else None with
  | Some s when s.rs_fields land (1 lsl (n + 32)) <> 0 -> site_layout (Some s) ~set n <> None
  | _ -> false

let option_mask state dbg =
  match record_site state dbg with
  | Some { rs_class = Typed_record _; rs_kind = Whole; rs_fields } -> (rs_fields lsr 32) land 0xffff
  | _ -> 0

let is_long_ref_site = function Some { rs_class = Long_ref; _ } -> true | _ -> false

(* The facts of a direct call's callee. *)
let callee_facts state lbl =
  let u = owner_of state lbl in
  let t = if u = state.unit_name then state.call_facts else imported_facts state u in
  Option.value (Hashtbl.find_opt t lbl) ~default:unknown_facts

(* The unit's functions (those of closures in the initialiser, in constants, and in functions),
   each with its let rec group. *)
let unit_functions main (consts : preallocated_constant list) =
  let funs = ref [] in
  let rec go u =
    match u with
    | Uvar _ | Uconst _ | Uunreachable -> ()
    | Uclosure (fs, fvs) -> add fs; List.iter go fvs
    | Udirect_apply (_, args, _) -> List.iter go args
    | Ugeneric_apply (f, args, _) -> go f; List.iter go args
    | Uoffset (e, _) | Uphantom_let (_, _, e) | Uassign (_, e) -> go e
    | Ulet (_, _, _, d, b) -> go d; go b
    | Uprim (_, args, _) -> List.iter go args
    | Uswitch (e, sw, _) -> go e; Array.iter go sw.us_actions_consts; Array.iter go sw.us_actions_blocks
    | Ustringswitch (e, cases, d) -> go e; List.iter (fun (_, a) -> go a) cases; Option.iter go d
    | Ustaticfail (_, args) -> List.iter go args
    | Ucatch (_, _, b, h) | Utrywith (b, _, h) | Usequence (b, h) | Uwhile (b, h) -> go b; go h
    | Uifthenelse (a, b, c) | Ufor (_, a, b, _, c) -> go a; go b; go c
    | Usend (_, a, b, args, _) -> go a; go b; List.iter go args
  and add (fs : ufunction list) =
    let labels = List.map (fun (f : ufunction) -> f.label) fs in
    List.iter (fun (f : ufunction) -> funs := (f, tail_group labels f.label) :: !funs; go f.body) fs
  in
  go main;
  List.iter (fun (c : preallocated_constant) ->
      match c.definition with Uconst_closure (fs, _, _) -> add fs | _ -> ()) consts;
  List.rev !funs

(* One function's facts, given its callees' ([lookup]). The tail positions are expr's. A
   non-tail application of a known closure ([known], see known_callee) is the direct call expr
   makes of it. *)
let function_facts ~known lookup ((f : ufunction), group) =
  let raises = ref false and tails = ref false in
  let unknown ~tail ~in_try = if not in_try then raises := true; if tail then tails := true in
  let direct ~tail ~in_try lbl =
    let c = lookup lbl in
    if c.may_raise && not in_try then raises := true;
    if tail && (List.mem lbl group || c.may_tail) then tails := true
  in
  let rec go ~tail ~in_try u =
    let nt = go ~tail:false ~in_try in
    let same = go ~tail ~in_try in
    match u with
    | Uvar _ | Uconst _ | Uunreachable -> ()
    | Udirect_apply (lbl, args, _) ->
        List.iter nt args;
        if tail && lbl = f.label && List.length args = List.length f.params then () (* a loop *)
        else direct ~tail ~in_try lbl
    | Ugeneric_apply (g, args, _) when not tail && Option.is_some (known g (List.length args)) ->
        nt g;
        List.iter nt args;
        direct ~tail ~in_try (Option.get (known g (List.length args)) : ufunction).label
    | Ugeneric_apply (g, args, _) -> nt g; List.iter nt args; unknown ~tail ~in_try
    | Usend (_, m, o, args, _) -> nt m; nt o; List.iter nt args; unknown ~tail ~in_try
    | Uprim (P.Praise _, args, _) -> List.iter nt args; if not in_try then raises := true
    | Uprim ((P.Prunstack | P.Pperform | P.Presume | P.Preperform), args, _) ->
        List.iter nt args; unknown ~tail ~in_try
    | Uprim (_, args, _) -> List.iter nt args
    | Uclosure (_, fvs) -> List.iter nt fvs
    | Uoffset (e, _) | Uassign (_, e) -> nt e
    | Uphantom_let (_, _, b) -> same b
    | Ulet (_, _, _, d, b) -> nt d; same b
    | Uswitch (e, sw, _) -> nt e; Array.iter same sw.us_actions_consts; Array.iter same sw.us_actions_blocks
    | Ustringswitch (e, cases, d) -> nt e; List.iter (fun (_, a) -> same a) cases; Option.iter same d
    | Ustaticfail (_, args) -> List.iter nt args
    | Ucatch (_, _, b, h) -> same b; same h
    | Utrywith (b, _, h) -> go ~tail:false ~in_try:true b; same h
    | Uifthenelse (a, b, c) -> nt a; same b; same c
    | Usequence (a, b) -> nt a; same b
    | Uwhile (a, b) -> nt a; nt b
    | Ufor (_, a, b, _, c) -> nt a; nt b; nt c
  in
  go ~tail:true ~in_try:false f.body;
  { may_raise = !raises; may_tail = !tails }

let analyse_calls ~note ~known state main consts =
  let funs = unit_functions main consts in
  note main;
  List.iter (fun ((f : ufunction), _) -> note f.body) funs;
  let t = state.call_facts in
  List.iter (fun ((f : ufunction), _) -> Hashtbl.replace t f.label { may_raise = false; may_tail = false }) funs;
  let lookup lbl = callee_facts state lbl in
  let changed = ref true in
  while !changed do
    changed := false;
    List.iter
      (fun (((f : ufunction), _) as fg) ->
        let old = Hashtbl.find t f.label in
        let n = function_facts ~known lookup fg in
        let n = { may_raise = old.may_raise || n.may_raise; may_tail = old.may_tail || n.may_tail } in
        if n <> old then begin Hashtbl.replace t f.label n; changed := true end)
      funs
  done

(* ------------------------------------------------------------------ calls *)

(* A call in tail position (other than a self call, which loops): a plain call, except that
   every Rt.TAIL_LIMIT-th one is thrown to the nearest non-tail call site (core's TailCall), so
   that unbounded tail recursion runs in bounded stack. [args] are evaluated into final
   temporaries for the deferred call; [call ts] is the call on them. *)
(* Application of f (an Object expression) to n arguments: the closure's entry for its arity
   when it matches (each site keeps its own type profile), else Rt.applyN's general case. *)
let apply_expr ctx mk f args n =
  if n <= 4 then
    let c = fresh ctx.counter "c" in
    Printf.sprintf "(%s instanceof Clo %s && %s.code.arity == %d ? %s%s.code.call%d(%s, %s) : %sRt.apply%d(%s, %s))"
      (as_object f) c c n mk c n args c mk n f args
  else Printf.sprintf "%sRt.applyN(%s, new Object[] {%s})" mk f args

let tail_call ctx buf args call =
  let ts =
    List.map
      (fun a ->
        let t = fresh ctx.counter "a" in
        emit buf "final Object %s = %s;\n" t a;
        t)
      args
  in
  emit buf "if (Rt.tailDue()) throw new TailCall(() -> %s);\n" (call ts);
  { e = Java (call ts); ty = Obj; simple = false }

(* Exceptions raised by OCaml code are returned, not thrown, between methods: a JVM throw costs
   40-90 ns for each compiled frame it unwinds (an OCaml raise, under 1 ns), while a throw caught
   in the same compiled method is a jump. A raise returns its exception (an OCamlException) from
   the method, unless a try of the method encloses it (it throws, to that handler) or the method
   returns no value (the initialisers). Every non-tail call checks its result and does the same;
   a tail call passes it on. Core turns a returned exception into a throw where Java calls OCaml
   (Rt's OCamlCaller, Effects). Java exceptions (primitives' errors) still unwind as before. *)
let propagates ctx = ctx.returns && ctx.in_try = 0

let raise_stmt ctx e =
  if not (propagates ctx) then "throw " ^ e ^ ";\n"
  else if ctx.ret = Long then "return Rt.raiseLong(" ^ e ^ ");\n"
  else if ctx.ret = Dbl then "return Rt.raiseDbl(" ^ e ^ ");\n"
  else "return " ^ e ^ ";\n"

(* Passes on the exception e (an Object holding an OCamlException) that a call returned. *)
let propagate ctx e =
  if not (propagates ctx) then "throw (OCamlException) " ^ e ^ ";\n"
  else if ctx.ret = Long then "return Rt.raiseLong(" ^ e ^ ");\n"
  else if ctx.ret = Dbl then "return Rt.raiseDbl(" ^ e ^ ");\n"
  else "return " ^ e ^ ";\n"

(* A call in non-tail position: it completes the tail calls thrown to it, and passes on an
   exception its callee returned. *)
let nontail_call ?(facts = unknown_facts) ctx buf e =
  let r = local_name Obj (fresh ctx.counter "r") in
  if facts.may_tail then begin
    let tc = fresh ctx.counter "tc" in
    declare buf Obj r None;
    Body.open_group buf "try {\n";
    emit buf "%s = %s;\n" r e;
    Body.next_arm buf "} catch (TailCall %s) {\n" tc;
    emit buf "%s = Rt.trampoline(%s);\n" r tc;
    Body.close_group buf
  end
  else declare buf Obj r (Some e);
  (* the trampoline's result may be an exception whatever the callee's facts *)
  if facts.may_raise || facts.may_tail then emit buf "if (%s instanceof OCamlException) %s" r (propagate ctx r);
  { e = Java r; ty = Obj; simple = true }

(* A call of an int-returning function's long variant (f$u) in non-tail position. *)
let nontail_call_long ?(facts = unknown_facts) ctx buf e =
  let r = fresh ctx.counter "r" in
  if facts.may_tail then begin
    let tc = fresh ctx.counter "tc" in
    declare buf Long r None;
    Body.open_group buf "try {\n";
    emit buf "%s = %s;\n" r e;
    Body.next_arm buf "} catch (TailCall %s) {\n" tc;
    emit buf "%s = Rt.retLong(Rt.trampoline(%s));\n" r tc;
    Body.close_group buf
  end
  else declare buf Long r (Some e);
  if facts.may_raise || facts.may_tail then begin
    let x = fresh ctx.counter "x" in
    Body.open_group buf "if (%s == Rt.RAISED) {\n" r;
    let x = local_name Obj x in
    declare buf Obj x (Some "Rt.takeRaised()");
    emit buf "if (%s != null) %s" x (propagate ctx x);
    Body.close_group buf
  end;
  { e = Java r; ty = Long; simple = true }

(* The same for a float-returning function's double variant (Rt.RAISED_D for an exception). *)
let nontail_call_dbl ?(facts = unknown_facts) ctx buf e =
  let r = fresh ctx.counter "r" in
  if facts.may_tail then begin
    let tc = fresh ctx.counter "tc" in
    declare buf Dbl r None;
    Body.open_group buf "try {\n";
    emit buf "%s = %s;\n" r e;
    Body.next_arm buf "} catch (TailCall %s) {\n" tc;
    emit buf "%s = Rt.retDbl(Rt.trampoline(%s));\n" r tc;
    Body.close_group buf
  end
  else declare buf Dbl r (Some e);
  if facts.may_raise || facts.may_tail then begin
    let x = fresh ctx.counter "x" in
    Body.open_group buf "if (Rt.raisedD(%s)) {\n" r;
    let x = local_name Obj x in
    declare buf Obj x (Some "Rt.takeRaised()");
    emit buf "if (%s != null) %s" x (propagate ctx x);
    Body.close_group buf
  end;
  { e = Java r; ty = Dbl; simple = true }

(* A long-returning call's result where an Object is needed (a returned exception stays one). *)
let box_long e = "Rt.boxLong(" ^ e ^ ")"

(* An unboxed method's result where an Object is needed. *)
let box_ret ?(raises = true) rty e =
  match rty with
  | Long -> if raises then box_long e else "Long.valueOf(" ^ e ^ ")"
  | Dbl -> if raises then "Rt.boxDbl(" ^ e ^ ")" else "Double.valueOf(" ^ e ^ ")"
  | _ -> e

(* ------------------------------------------------------------------ expressions *)


(* The variables an arm mentions, and its size in nodes; Exit if it cannot be a method of its
   own: it jumps to a handler outside it (Ustaticfail), or calls the function itself (a self tail
   call is a jump to the method's start). Closures' bodies are other methods: only their free
   variables count. *)
let arm_vars ?(visit = fun _ -> ()) ?(check_exits = true) ~self (u : ulambda) =
  let vars = Hashtbl.create 16 and size = ref 0 and catches = Hashtbl.create 4 in
  let rec go u =
    incr size;
    visit u;
    match u with
    | Uvar v -> Hashtbl.replace vars v ()
    | Uconst _ | Uunreachable -> ()
    | Udirect_apply (lbl, args, _) -> if lbl = self then raise Exit else List.iter go args
    | Ugeneric_apply (f, args, _) -> go f; List.iter go args
    | Uclosure (_, fvs) -> List.iter go fvs
    | Uoffset (e, _) -> go e
    | Ulet (_, _, _, d, b) -> go d; go b
    | Uphantom_let (_, _, b) -> go b
    | Uprim (_, args, _) -> List.iter go args
    | Uswitch (e, sw, _) -> go e; Array.iter go sw.us_actions_consts; Array.iter go sw.us_actions_blocks
    | Ustringswitch (e, cases, d) -> go e; List.iter (fun (_, a) -> go a) cases; Option.iter go d
    | Ustaticfail (n, args) -> if check_exits && not (Hashtbl.mem catches n) then raise Exit else List.iter go args
    | Ucatch (n, _, b, h) -> Hashtbl.replace catches n (); go b; go h
    | Utrywith (b, _, h) -> go b; go h
    | Uifthenelse (a, b, c) -> go a; go b; go c
    | Usequence (a, b) | Uwhile (a, b) -> go a; go b
    | Ufor (_, a, b, _, c) -> go a; go b; go c
    | Uassign (v, e) -> Hashtbl.replace vars v (); go e
    | Usend (_, a, b, args, _) -> go a; go b; List.iter go args
  in
  go u;
  (Hashtbl.fold (fun v () acc -> v :: acc) vars [], !size)

(* Int ranges stay within +-2^61. Range arithmetic uses Int64 so that we can
   reject results outside that interval before narrowing. An array index whose range
   fits an int is cast, and the JVM's own bounds check raises. Rt.ai's check that the index fits
   keeps the JIT from treating the index as an int (fannkuch: 13% slower on Graal with it). *)
let rec range ranges (u : ulambda) =
  let ok (a, b) = if a <= b && a >= -(1 lsl 61) && b <= 1 lsl 61 then Some (a, b) else None in
  let arithmetic op a b = op (Int64.of_int a) (Int64.of_int b) in
  let checked (a, b) =
    if a <= b && a >= -0x2000_0000_0000_0000L && b <= 0x2000_0000_0000_0000L then
      ok (Int64.to_int a, Int64.to_int b)
    else None
  in
  let add = arithmetic Int64.add and sub = arithmetic Int64.sub in
  let two a b f = match range ranges a, range ranges b with Some x, Some y -> f x y | _ -> None in
  match u with
  | Uconst (Uconst_int n) -> ok (n, n)
  | Uvar v -> Hashtbl.find_opt ranges v
  | Uprim ((Parraylength _ | Pstringlength | Pbyteslength), _, _) -> Some (0, 0x7fffffff)
  | Uprim (Paddint, [ a; b ], _) -> two a b (fun (a1, a2) (b1, b2) -> checked (add a1 b1, add a2 b2))
  | Uprim (Psubint, [ a; b ], _) -> two a b (fun (a1, a2) (b1, b2) -> checked (sub a1 b2, sub a2 b1))
  | Uprim (Pmulint, [ a; b ], _) ->
      two a b (fun (l, h) (m, n) ->
          (* Test before multiplying: even Int64 can overflow for two OCaml ints. *)
          let x = max (abs l) (abs h) and y = max (abs m) (abs n) in
          if y <> 0 && x > (1 lsl 61) / y then None
          else
            let a, b, c, d = l * m, l * n, h * m, h * n in
            ok (min (min a b) (min c d), max (max a b) (max c d)))
  | Uprim (Pnegint, [ a ], _) -> Option.map (fun (l, h) -> (-h, -l)) (range ranges a)
  | Uprim (Pasrint, [ a; Uconst (Uconst_int n) ], _) when n >= 0 && n < 63 ->
      Option.map (fun (l, h) -> (l asr n, h asr n)) (range ranges a)
  | Uprim (Poffsetint n, [ a ], _) -> Option.bind (range ranges a) (fun (a1, a2) -> checked (add a1 n, add a2 n))
  | Uprim (Pandint, [ a; b ], _) -> (
      (* x land c is in [0, c] for c >= 0 *)
      match range ranges a, range ranges b with
      | Some (l, h), _ when l >= 0 -> Some (0, h)
      | _, Some (l, h) when l >= 0 -> Some (0, h)
      | _ -> None)
  | _ -> None

let fits_int ranges u = match range ranges u with Some (a, b) -> a >= -0x80000000 && b <= 0x7fffffff | None -> false

(* A counted poll first fires on iteration 1024. Only omit a counter when
   even the largest inclusive trip count cannot reach that first poll. *)
let needs_for_poll ranges lo hi dir =
  match range ranges lo, range ranges hi with
  | Some (a, b), Some (c, d) ->
      let first, last = if dir = Asttypes.Upto then a, d else c, b in
      Int64.sub (Int64.of_int last) (Int64.of_int first) >= 1023L
  | _ -> true

(* Propagate comparisons of disjoint intervals. Restrict operands to variables
   and literals: the range of e.g. an array length says nothing about effects
   or exceptions in the computation of the array itself. *)
let known_comparison ranges cmp a b =
  let operand = function Uvar _ | Uconst (Uconst_int _) -> true | _ -> false in
  if not (operand a && operand b) then None else
  match range ranges a, range ranges b with
  | Some (l, h), Some (m, n) ->
      let lt a b c d = if b < c then Some true else if a >= d then Some false else None in
      let eq () =
        if h < m || n < l then Some false
        else if l = h && m = n then Some (l = m) else None
      in
      (match (cmp : Lambda.integer_comparison) with
       | Clt -> lt l h m n | Cgt -> lt m n l h
       | Cle -> Option.map not (lt m n l h) | Cge -> Option.map not (lt l h m n)
       | Ceq -> eq () | Cne -> Option.map not (eq ()))
  | _ -> None

module Parity_vars = Set.Make (V)

(* Affine integer expressions modulo two. The set contains the variables
   occurring an odd number of times. Each accepted expression is pure, and
   63-bit wrapping preserves its low bit. *)
let rec int_parity = function
  | Uconst (Uconst_int n) -> Some (n land 1, Parity_vars.empty)
  | Uvar v -> Some (0, Parity_vars.singleton v)
  | Uprim (Pnegint, [a], _) -> int_parity a
  | Uprim (Poffsetint n, [a], _) ->
      Option.map (fun (bit, vars) -> (bit lxor (n land 1), vars)) (int_parity a)
  | Uprim ((Paddint | Psubint), [a; b], _) -> (
      match int_parity a, int_parity b with
      | Some (x, a), Some (y, b) ->
          Some (x lxor y, Parity_vars.union (Parity_vars.diff a b) (Parity_vars.diff b a))
      | _ -> None)
  | _ -> None

let rec even_int u =
  match u with
  | Uprim (Pmulint, [a; b], _) ->
      even_int a || even_int b ||
      (match int_parity a, int_parity b with
       | Some (x, a), Some (y, b) -> x <> y && Parity_vars.equal a b
       | _ -> false)
  | _ ->
      match int_parity u with
      | Some (0, vars) -> Parity_vars.is_empty vars
      | _ -> false

(* Version a small loop whose unboxed locals move towards each other under a
   strict comparison. With lo < hi, lo + 1 and hi - 1 remain in [lo, hi].
   The same interval therefore bounds every iteration if the entry endpoints
   fit a JVM int. The general loop still handles wider OCaml indices. *)
let bounded_while ctx cond body =
  let prove lo hi =
    if V.compare lo hi = 0 then None else
    match Hashtbl.find_opt ctx.vars lo, Hashtbl.find_opt ctx.vars hi with
    | Some (lo_name, Long), Some (hi_name, Long) ->
        let lo_moves = ref 0 and hi_moves = ref 0 and indexed = ref false in
        let visit = function
          | Uwhile _ | Ufor _ -> raise Exit
          | Uassign (v, rhs) when V.compare v lo = 0 || V.compare v hi = 0 ->
              let moves, delta = if V.compare v lo = 0 then (lo_moves, 1) else (hi_moves, -1) in
              (match rhs with
               | Uprim (Poffsetint n, [Uvar src], _) when n = delta && V.compare src v = 0 ->
                   incr moves
               | _ -> raise Exit)
          | Uprim ((Parrayrefs (Pintarray | Paddrarray | Pfloatarray)
                   | Parraysets (Pintarray | Paddrarray | Pfloatarray)), _ :: Uvar v :: _, _)
            when V.compare v lo = 0 || V.compare v hi = 0 ->
              indexed := true
          | _ -> ()
        in
        (try
           let _, size = arm_vars ~visit ~self:"" body in
           if !indexed && !lo_moves = 1 && !hi_moves = 1 && size <= 96 then
             Some (lo, lo_name, hi, hi_name)
           else None
         with Exit -> None)
    | _ -> None
  in
  match cond with
  | Uprim (Pintcomp Clt, [Uvar lo; Uvar hi], _) -> prove lo hi
  | Uprim (Pintcomp Cgt, [Uvar hi; Uvar lo], _) -> prove lo hi
  | _ -> None

(* A private cursor initialized just before a while, updated only by a
   nonnegative stride at the end. Include the initial and final values as
   well as the values reaching the body. A failed proof keeps 63-bit math. *)
let cursor_range ranges v init body =
  match body with
  | Uwhile (Uprim (Pintcomp (Cle | Clt), [Uvar test; bound], _),
            Usequence (work, Uassign (dst, Uprim (Paddint, [Uvar src; step], _))))
    when V.same v test && V.same v dst && V.same v src ->
      let simple = function Uvar _ | Uconst (Uconst_int _) -> true | _ -> false in
      if not (simple bound && simple step) then None else
      (match range ranges init, range ranges bound, range ranges step with
       | Some (l, h), Some (_, stop), Some (delta, max_delta)
         when l >= 0 && delta >= 0 && stop <= 0x7fffffff && max_delta <= 0x7fffffff ->
           let visit = function Uassign (x, _) when V.same v x -> raise Exit | _ -> () in
           (try
              ignore (arm_vars ~visit ~self:"" work);
              Some (0, max h (stop + max_delta))
            with Exit -> None)
       | _ -> None)
  | _ -> None

(* Limit loop duplication to small array loops that will lose an index check. *)
let has_checked_loop_index ranges v body =
  let indexed = ref false and cursors = ref [] in
  let visit = function
    | Ulet (Mutable, Pintval, vp, init, (Uwhile _ as body)) ->
        let x = VP.var vp in
        (match cursor_range ranges x init body with
         | Some (_, h) when h <= 0x7fffffff -> cursors := x :: !cursors
         | _ -> ())
    | Uwhile (Uprim (Pintcomp _, [Uvar x; _], _), _) when List.exists (V.same x) !cursors -> ()
    | Uwhile _ | Ufor _ -> raise Exit
    | Uprim ((Parrayrefs (Pintarray | Paddrarray | Pfloatarray)
             | Parraysets (Pintarray | Paddrarray | Pfloatarray)), _ :: idx :: _, _) ->
        (match idx with
         | Uvar x
         | Uprim (Poffsetint _, [Uvar x], _)
         | Uprim ((Paddint | Psubint), [Uvar x; Uconst (Uconst_int _)], _)
           when (V.same x v && fits_int ranges idx) || List.exists (V.same x) !cursors ->
             indexed := true
         | _ -> ())
    | _ -> ()
  in
  try
    let _, size = arm_vars ~visit ~self:"" body in
    !indexed && size <= 96
  with Exit -> false

(* The children of a node, mapped (bodies of the functions of a closure included). *)
let map_children (f : ulambda -> ulambda) (u : ulambda) : ulambda =
  match u with
  | Uvar _ | Uconst _ | Uunreachable -> u
  | Udirect_apply (l, args, d) -> Udirect_apply (l, List.map f args, d)
  | Ugeneric_apply (g, args, d) -> Ugeneric_apply (f g, List.map f args, d)
  | Uclosure (fs, fvs) -> Uclosure (List.map (fun (fd : ufunction) -> { fd with body = f fd.body }) fs, List.map f fvs)
  | Uoffset (e, n) -> Uoffset (f e, n)
  | Ulet (m, k, v, d, b) -> Ulet (m, k, v, f d, f b)
  | Uphantom_let (v, d, b) -> Uphantom_let (v, d, f b)
  | Uassign (v, e) -> Uassign (v, f e)
  | Uprim (p, args, d) -> Uprim (p, List.map f args, d)
  | Uswitch (e, sw, d) ->
      Uswitch (f e, { sw with us_actions_consts = Array.map f sw.us_actions_consts;
                              us_actions_blocks = Array.map f sw.us_actions_blocks }, d)
  | Ustringswitch (e, cases, d) -> Ustringswitch (f e, List.map (fun (s, a) -> (s, f a)) cases, Option.map f d)
  | Ustaticfail (n, args) -> Ustaticfail (n, List.map f args)
  | Ucatch (n, ids, b, h) -> Ucatch (n, ids, f b, f h)
  | Utrywith (b, v, h) -> Utrywith (f b, v, f h)
  | Uifthenelse (a, b, c) -> Uifthenelse (f a, f b, f c)
  | Usequence (a, b) -> Usequence (f a, f b)
  | Uwhile (a, b) -> Uwhile (f a, f b)
  | Ufor (v, a, b, d, c) -> Ufor (v, f a, f b, d, f c)
  | Usend (k, a, b, args, d) -> Usend (k, f a, f b, List.map f args, d)

let iter_children (f : ulambda -> unit) (u : ulambda) = ignore (map_children (fun x -> f x; x) u)

(* map_children, telling f whether a child is in tail position (as expr compiles it) when the
   node is (a function's body is in its own) *)
let map_on_children (f : bool -> ulambda -> ulambda) tail (u : ulambda) : ulambda =
  let t = f tail and nt = f false in
  match u with
  | Ulet (m, k, v, d, b) -> Ulet (m, k, v, nt d, t b)
  | Uphantom_let (v, d, b) -> Uphantom_let (v, d, t b)
  | Uswitch (e, sw, d) ->
      Uswitch (nt e, { sw with us_actions_consts = Array.map t sw.us_actions_consts;
                               us_actions_blocks = Array.map t sw.us_actions_blocks }, d)
  | Ustringswitch (e, cases, d) -> Ustringswitch (nt e, List.map (fun (s, a) -> (s, t a)) cases, Option.map t d)
  | Ucatch (n, ids, b, h) -> Ucatch (n, ids, t b, t h)
  | Utrywith (b, v, h) -> Utrywith (nt b, v, t h)
  | Uifthenelse (a, b, c) -> Uifthenelse (nt a, t b, t c)
  | Usequence (a, b) -> Usequence (nt a, t b)
  | Uclosure (fs, fvs) -> Uclosure (List.map (fun (fd : ufunction) -> { fd with body = f true fd.body }) fs, List.map nt fvs)
  | _ -> map_children nt u

let on_children (f : bool -> ulambda -> unit) tail (u : ulambda) =
  ignore (map_on_children (fun tail x -> f tail x; x) tail u)

(* Primitives whose result is an int, whatever their operands. *)
let int_result = function
  | P.Pnegint | Paddint | Psubint | Pmulint | Pdivint _ | Pmodint _ | Pandint | Porint | Pxorint
  | Plslint | Plsrint | Pasrint | Poffsetint _ | Pcompare_ints | Pcompare_floats | Pcompare_bints _
  | Pintcomp _ | Pfloatcomp _ | Pbintcomp _ | Psequand | Psequor | Pnot | Pisint | Pisout
  | Pintoffloat | Pintofbint _ | Pstringlength | Pbyteslength | Parraylength _
  | Pstringrefu | Pstringrefs | Pbytesrefu | Pbytesrefs | Parrayrefu Pintarray | Parrayrefs Pintarray -> true
  | Pfield (n, Immediate, _) -> n < 8
  | _ -> false

let occurs_var v (u : ulambda) =
  let rec go u = match u with Uvar x when V.same x v -> raise Exit | _ -> iter_children go u in
  try go u; false with Exit -> true

(* Closure inlining can expose allocations after Simplif has finished.
   A block is local only if every use is a direct field operation. In
   particular a bare use in a capture, call, alias or return aborts the
   rewrite. Bound the speculative walk on large generated functions. *)
let scalarize vp fields mutable_float body =
  let v = VP.var vp and budget = ref 256 in
  let rec replace u =
    decr budget;
    if !budget < 0 then raise Exit;
    match u with
    | Uprim (Pfield (i, _, _), [Uvar x], _) when V.same x v ->
        if i < 0 || i >= Array.length fields then raise Exit;
        Uvar fields.(i)
    | Uprim (Psetfield (0, _, Assignment), [Uvar x; rhs], _) when mutable_float && V.same x v ->
        Uassign (fields.(0), replace rhs)
    | Uvar x | Uassign (x, _) when V.same x v -> raise Exit
    | Uclosure (fs, captures) -> Uclosure (fs, List.map replace captures)
    | _ -> map_children replace u
  in
  try Some (replace body) with Exit -> None

(* Variables have unique stamps. Accumulate immutable facts while descending;
   each nested function gets a fresh analysis when compiled separately. *)
let rec simplify_locals ranges u =
  let go = simplify_locals ranges in
  let simplify = function
    | Uprim (Pintcomp cmp, [a; b], _) as original ->
        (match known_comparison ranges cmp a b with
         | Some value -> Uconst (Uconst_int (Bool.to_int value))
         | None -> original)
    | Uifthenelse (Uconst (Uconst_int n), yes, no) -> if n = 0 then no else yes
    | Uvar x as original ->
        (match Hashtbl.find_opt ranges x with
         | Some (lo, hi) when lo = hi -> Uconst (Uconst_int lo)
         | _ -> original)
    | other -> other
  in
  match u with
  | Uclosure (fs, captures) -> Uclosure (fs, List.map go captures)
  | Ufor (vp, lo, hi, dir, body) ->
      let lo = go lo and hi = go hi in
      (match range ranges lo, range ranges hi with
       | Some (l1, l2), Some (h1, h2) ->
           let l, h = if dir = Asttypes.Upto then (l1, h2) else (h1, l2) in
           if l <= h then Hashtbl.replace ranges (VP.var vp) (l, h)
       | _ -> ());
      Ufor (vp, lo, hi, dir, go body)
  | Ulet (Immutable, kind, vp, def, body) ->
      let def = go def in
      Option.iter (Hashtbl.replace ranges (VP.var vp)) (range ranges def);
      let body = go body in
      let keep () = Ulet (Immutable, kind, vp, def, body) in
      (match def with
       | Uprim (Pmakeblock (0, Mutable, Some [Pfloatval]), [init], _) ->
           (match scalarize vp [|VP.var vp|] true body with
            | Some b -> Ulet (Mutable, Pfloatval, vp, init, b)
            | None -> keep ())
       | Uprim (Pmakeblock (_, Immutable, Some kinds), args, _)
         when List.length args <= 4 && List.length kinds = List.length args ->
           let fields = Array.of_list (List.map (fun _ -> V.create_local "field") args) in
           (match scalarize vp fields false body with
            | None -> keep ()
            | Some b ->
                (* The rightmost argument must execute first, even for unused fields. *)
                List.fold_left2 (fun b x (k, d) -> Ulet (Immutable, k, VP.create x, d, b))
                  b (Array.to_list fields) (List.combine kinds args))
       | _ -> keep ())
  | _ -> simplify (map_children go u)

(* Closures bound by an immutable let to a single function, by variable (unique in a unit).
   Closure makes a call of such a closure direct in the source, but not in inlined code: there
   the closure passed to an inlined higher-order function (see mark_iterators) is a let-bound
   variable, called through Code.callN. known_callee makes that call direct again. *)
let known_closures : (V.t, ufunction) Hashtbl.t = Hashtbl.create 64

(* Notes a body's closures (not those of the functions it defines: see compile_function). *)
let rec note_known_closures (u : ulambda) =
  let go = note_known_closures in
  match u with
  | Ulet (Asttypes.Immutable, _, vp, (Uclosure ([ fd ], _) as d), b) ->
      Hashtbl.replace known_closures (VP.var vp) fd;
      go d;
      go b
  | Ulet (_, _, _, d, b) -> go d; go b
  | Uvar _ | Uconst _ | Uunreachable -> ()
  | Udirect_apply (_, args, _) | Ustaticfail (_, args) | Uprim (_, args, _) -> List.iter go args
  | Ugeneric_apply (f, args, _) -> go f; List.iter go args
  | Uclosure (_, fvs) -> List.iter go fvs
  | Uoffset (e, _) | Uphantom_let (_, _, e) | Uassign (_, e) -> go e
  | Uswitch (e, sw, _) -> go e; Array.iter go sw.us_actions_consts; Array.iter go sw.us_actions_blocks
  | Ustringswitch (e, cases, d) -> go e; List.iter (fun (_, a) -> go a) cases; Option.iter go d
  | Ucatch (_, _, b, h) | Utrywith (b, _, h) | Usequence (b, h) | Uwhile (b, h) -> go b; go h
  | Uifthenelse (a, b, c) | Ufor (_, a, b, _, c) -> go a; go b; go c
  | Usend (_, a, b, args, _) -> go a; go b; List.iter go args

(* The function a generic application of f to n arguments calls, when f is a known closure of
   a curried function of arity n (as Rt.applyN would find): a let-bound closure, or a constant
   one (an inlined function's parameter, given a toplevel function). *)
let known_callee f n =
  match f with
  | Uvar v -> (
      match Hashtbl.find_opt known_closures v with Some fd when fd.arity = n -> Some fd | _ -> None)
  | Uconst (Uconst_ref (_, Some (Uconst_closure ([ fd ], _, [])))) when fd.arity = n -> Some fd
  | _ -> None

(* ------------------------------------------------------------------ ints in inlined polymorphic code *)

(* Code inlined from a polymorphic function keeps its generic value kinds: the element List.filter
   reads is an Object to a predicate that takes an int, List.fold_left's accumulator a boxed int.
   [infer_ints] refines kinds to Pintval where Clambda alone shows that the value is an int:

   - by the values stored (a greatest fixpoint): a mutable local, a handler's variable or a
     function's result which only ever receives ints;
   - by demand (a least one): a parameter, or a local read from an immutable field, which the
     code uses as an int before anything else can happen (a call, a branch, a raise). A value used
     as an int only after a test may not be one (Obj.is_int, a GADT's constructor). It must also
     not be needed boxed, or the box the field holds would be allocated again.

   The signatures this gives functions are the unit's own: f, for closures and other units, keeps
   its Object parameters and result.

   List cells. A cell [h :: t] (any immutable two-field block of tag 0) whose head is an unboxed
   int is a TRec.R2_1, with the int in the cell, instead of a Block2 and a Long (32 bytes for
   56), if every use of the lists it can be part of is in the unit and reads the elements as ints
   (analyse_flow). A list that goes anywhere else keeps its boxes: a polymorphic reader would
   allocate them again at each read (List.map then List.sort: 13% slower on GraalVM and 26% on
   HotSpot). Reads of the variables in [int_cells] test for the cell's class first. *)
let int_cells : (V.t, unit) Hashtbl.t = Hashtbl.create 64

(* The variables of let rec records made as their typed class: see dummy_record. *)
let dummy_records : (V.t, int * int) Hashtbl.t = Hashtbl.create 16

(* Is a block of this tag, mutability and fields a cell? Destination-passing style (OCaml's
   Tmc, for List.map and the like) allocates one as mutable, with this integer in its tail until
   the rest of the list is known. Other mutable blocks can have their field 0 assigned. *)
let tmc_placeholder =
  match Lambda.dummy_constant with Lconst (Const_int n) -> n | _ -> 0xBBBB / 2

let is_cell tag (mut : Asttypes.mutable_flag) args =
  match tag, mut, args with
  | 0, Immutable, [ _; _ ] -> true
  | 0, Mutable, [ _; Uconst (Uconst_int n) ] -> n = tmc_placeholder
  | _ -> false

(* Primitives on ints only. *)
let int_operands = function
  | P.Pnegint | Paddint | Psubint | Pmulint | Pdivint _ | Pmodint _ | Pandint | Porint | Pxorint
  | Plslint | Plsrint | Pasrint | Poffsetint _ | Pcompare_ints | Pfloatofint
  | Pintcomp (Clt | Cgt | Cle | Cge) -> true
  | _ -> false

(* Where lists go. Variables, and functions' results, which can hold the same cells are one class
   (union-find): a let, an assignment, an argument of a direct call, an exit's argument, a tail
   read from a cell or stored in one. A class is [generic] if one of its values reaches anything
   else: another unit's function, an unknown one, a closure, a block, an exported function's
   result. *)
type node = Var of V.t | Result of string
type sink = Into of node | Drop (* only tested *) | Escape

type flow = {
  parent : (node, node) Hashtbl.t;
  generic : (node, unit) Hashtbl.t;  (* roots *)
  heads : (V.t, sink) Hashtbl.t;  (* a variable that is a cell's head, and where the cell goes *)
  mutable element_reads : (V.t * V.t) list;  (* let x = field 0 of c: x, c *)
  mutable cells : (sink * ulambda) list;  (* where a cell goes, and its head *)
}

let rec class_of flow n =
  match Hashtbl.find_opt flow.parent n with
  | None -> n
  | Some p -> let r = class_of flow p in if r <> p then Hashtbl.replace flow.parent n r; r

let is_generic flow n = Hashtbl.mem flow.generic (class_of flow n)
let set_generic flow n = Hashtbl.replace flow.generic (class_of flow n) ()

let unite flow a b =
  let a = class_of flow a and b = class_of flow b in
  if a <> b then begin
    Hashtbl.replace flow.parent a b;
    if Hashtbl.mem flow.generic a then Hashtbl.replace flow.generic b ()
  end

let goes flow n = function Into m -> unite flow n m | Escape -> set_generic flow n | Drop -> ()

(* Maps a node's children, telling [f] where each child's value goes, given where the node's does.
   [callee] finds the function of the unit that a node calls, with its arguments; [exits] gives
   the variables of the enclosing handlers. Not the bodies of the functions of a closure. *)
let map_sinks ~callee ~exits f sink u =
  let var vp = Into (Var (VP.var vp)) in
  match callee u with
  | Some ((fd : ufunction), args) when List.length args = List.length fd.params || List.length args = fd.arity ->
      let args = List.mapi (fun i a ->
          let vp = fst (List.nth fd.params i) in
          let env = match fd.env with Some e -> V.same e (VP.var vp) | None -> false in
          if env then a else f (var vp) a) args in
      (match u with
       | Udirect_apply (l, _, d) -> Udirect_apply (l, args, d)
       | Ugeneric_apply (g, _, d) -> Ugeneric_apply (g, args, d)
       | _ -> assert false)
  | _ ->
  match u with
  | Ulet (m, k, vp, d, b) -> let d = f (var vp) d in Ulet (m, k, vp, d, f sink b)
  | Uphantom_let (v, d, b) -> Uphantom_let (v, d, f sink b)
  | Uassign (v, e) -> Uassign (v, f (Into (Var v)) e)
  | Usequence (a, b) -> let a = f Drop a in Usequence (a, f sink b)
  | Uwhile (a, b) -> let a = f Drop a in Uwhile (a, f Drop b)
  | Ufor (v, a, b, d, c) -> let a = f Drop a in let b = f Drop b in Ufor (v, a, b, d, f Drop c)
  | Uifthenelse (a, b, c) -> let a = f Drop a in let b = f sink b in Uifthenelse (a, b, f sink c)
  | Uswitch (e, sw, d) ->
      let e = f Drop e in
      let c = Array.map (f sink) sw.us_actions_consts in
      Uswitch (e, { sw with us_actions_consts = c; us_actions_blocks = Array.map (f sink) sw.us_actions_blocks }, d)
  | Ustringswitch (e, cases, d) ->
      let e = f Drop e in
      let cases = List.map (fun (s, a) -> (s, f sink a)) cases in
      Ustringswitch (e, cases, Option.map (f sink) d)
  | Utrywith (a, v, b) -> let a = f sink a in Utrywith (a, v, f sink b)
  | Ustaticfail (n, args) -> (
      match List.assoc_opt n exits with
      | Some ids when List.length ids = List.length args ->
          Ustaticfail (n, List.map2 (fun (vp, _) a -> f (var vp) a) ids args)
      | _ -> map_children (f Escape) u)
  | Uprim (Pfield (1, _, _), [ x ], _) when (match x with Uvar _ -> false | _ -> true) -> map_children (f sink) u
  | Uprim ((Pfield _ | Pisint | Pintcomp _), _, _) -> map_children (f Drop) u
  | Uprim (p, _, _) when int_operands p -> map_children (f Drop) u
  | Uprim (Psetfield_computed (k, i), [ Uvar c; o; v ], d) ->
      Uprim (Psetfield_computed (k, i), [ Uvar c; f Drop o; f (Into (Var c)) v ], d)
  | Uprim (Pmakeblock (tag, mut, shape), ([ h; t ] as args), d) when is_cell tag mut args ->
      let h = f Escape h in
      Uprim (Pmakeblock (tag, mut, shape), [ h; f sink t ], d)
  | _ -> map_children (f Escape) u

let analyse_flow ~callee (funs : ufunction list) main (consts : preallocated_constant list) =
  let flow = { parent = Hashtbl.create 256; generic = Hashtbl.create 64; heads = Hashtbl.create 64;
               element_reads = []; cells = [] } in
  let closures = Hashtbl.create 64 in   (* a constant closure's symbol: its functions *)
  let exposed (fs : ufunction list) = List.iter (fun (f : ufunction) -> set_generic flow (Result f.label)) fs in
  List.iter (fun (c : preallocated_constant) ->
      match c.definition with Uconst_closure (fs, _, _) -> Hashtbl.replace closures c.symbol fs | _ -> ()) consts;
  let constant = function
    | Uconst_ref (s, _) -> Option.iter exposed (Hashtbl.find_opt closures s)
    | Uconst_int _ -> ()
  in
  List.iter (fun (c : preallocated_constant) ->
      match c.definition with Uconst_block (_, fields) -> List.iter constant fields | _ -> ()) consts;
  let rec go exits sink u =
    (match callee u with
     | Some ((fd : ufunction), _) -> goes flow (Result fd.label) sink
     | None -> (
         match u with
         | Uvar v ->
             goes flow (Var v) sink;
             Option.iter (fun fd -> exposed [ fd ]) (Hashtbl.find_opt known_closures v)
         | Uconst c -> constant c
         | Uclosure (fs, _) -> exposed fs
         | Uprim (Pfield (1, _, _), [ Uvar c ], _) -> goes flow (Var c) sink
         | Uprim (Pfield (0, Pointer, _), [ Uvar c ], _) -> (
             match sink with
             | Into (Var x) -> flow.element_reads <- (x, c) :: flow.element_reads
             | Into (Result _) | Escape -> set_generic flow (Var c)
             | Drop -> ())
         | Uprim (Pmakeblock (tag, mut, _), ([ h; _ ] as args), _) when is_cell tag mut args ->
             flow.cells <- (sink, h) :: flow.cells;
             (match h with Uvar v -> Hashtbl.add flow.heads v sink | _ -> ())
         | _ -> ()));
    match u with
    | Ulet (Immutable, _, _, Uclosure ([ _ ], fvs), b) -> List.iter (go exits Escape) fvs; go exits sink b
    | Ucatch (n, ids, b, h) -> go ((n, ids) :: exits) sink b; go exits sink h
    | Uclosure (_, fvs) -> List.iter (go exits Escape) fvs
    | _ -> ignore (map_sinks ~callee ~exits (fun s a -> go exits s a; a) sink u)
  in
  go [] Drop main;
  List.iter (fun (f : ufunction) -> go [] (Into (Result f.label)) f.body) funs;
  flow

(* The shape, compared physically, of the cells [infer_ints] chooses for expr. *)
let int_cell_shape : P.block_shape = Some [ Lambda.Pintval; Lambda.Pgenval ]

type intness = Nothing (* does not return *) | Int | Any

(* Whether argument i of the Pmakeblock at dbg goes into a long field of a copy of a functor that the
   argument's type made one (see prove_fields): an int, as a use of it *)
let proven_store : (Debuginfo.t -> int -> bool) ref = ref (fun _ _ -> false)

(* The stores into int arrays that were arrays of a parameter's type (prove_fields): their value is
   that type, an int, as for proven_store *)
let proven_arrays : Debuginfo.t list ref = ref []

(* The reads of polymorphic arrays that infer_ints made int reads, by debug info: a bare array's
   (Raw_storage, known only later) is still read as a reference and cast *)
let int_reads : (Debuginfo.t, unit) Hashtbl.t = Hashtbl.create 16

let infer_ints main (consts : preallocated_constant list) =
  Hashtbl.reset int_cells;
  Hashtbl.reset int_reads;
  Hashtbl.reset dummy_records;
  Hashtbl.reset known_closures;
  let funs = List.map fst (unit_functions main consts) in
  note_known_closures main;
  List.iter (fun (f : ufunction) -> note_known_closures f.body) funs;
  let is_int_kind k = k = Lambda.Pintval in
  (* label -> which parameters are ints *)
  let params = Hashtbl.create 64 in
  List.iter (fun (f : ufunction) ->
      Hashtbl.replace params f.label (Array.of_list (List.map (fun (_, k) -> is_int_kind k) f.params))) funs;
  let int_param lbl i =
    match Hashtbl.find_opt params lbl with Some a -> i < Array.length a && a.(i) | None -> false in
  let by_label = Hashtbl.create 64 in
  let param_of = Hashtbl.create 64 in
  List.iter (fun (f : ufunction) ->
      Hashtbl.replace by_label f.label f;
      List.iteri (fun i (vp, _) -> Hashtbl.replace param_of (VP.var vp) (f.label, i)) f.params) funs;
  let callee u =
    match u with
    | Udirect_apply (l, args, _) -> Some (l, args)
    | Ugeneric_apply (f, args, _) -> Option.map (fun (fd : ufunction) -> (fd.label, args)) (known_callee f (List.length args))
    | _ -> None
  in
  let unit_callee u =
    Option.bind (callee u) (fun (l, args) -> Option.map (fun f -> (f, args)) (Hashtbl.find_opt by_label l)) in
  let flow = analyse_flow ~callee:unit_callee funs main consts in
  let int_class = function Into n -> not (is_generic flow n) | Drop | Escape -> false in
  let is v = function Uvar x -> V.same x v | _ -> false in
  (* [v] used as an int before any effect: `Found, `Pure (no use, no effect) or `Stop *)
  let rec demand v u =
    let rec all = function
      | [] -> `Pure
      | a :: rest -> (match demand v a with `Pure -> all rest | r -> r)
    in
    let then_ r k = match r with `Pure -> k () | r -> r in
    let both a b = match a, b with `Found, `Found -> `Found | `Pure, `Pure -> `Pure | _ -> `Stop in
    match callee u with
    | Some (l, args) ->
        then_ (all (List.rev args)) (fun () ->
            if List.exists Fun.id (List.mapi (fun i a -> is v a && int_param l i) args) then `Found else `Stop)
    | None ->
    match u with
    | Uvar _ | Uconst _ -> `Pure
    | Uprim ((Psequand | Psequor), a :: _, _) -> then_ (demand v a) (fun () -> `Stop)
    | Uprim (p, args, dbg) ->
        then_ (all (List.rev args)) (fun () ->
            if int_operands p then
              if List.exists (is v) args then `Found
              else match p with Pdivint _ | Pmodint _ -> `Stop | _ -> `Pure
            else
              match p, args with
              | Pmakeblock _, _ when List.exists Fun.id (List.mapi (fun i a -> is v a && !proven_store dbg i) args) -> `Found
              | (Parraysetu Pintarray | Parraysets Pintarray), [ _; _; x ] when is v x -> `Found
              | _ ->
              match p with
              | Pfield _ | Pmakeblock _ | Pintcomp _ | Pisint | Pnot -> `Pure
              | _ -> `Stop)
    | Ulet (_, _, _, d, b) when is v d ->
        (* an alias, as inlining binds arguments *)
        let alias = match u with Ulet (_, _, vp, _, _) -> VP.var vp | _ -> assert false in
        (match demand alias b with `Found -> `Found | _ -> demand v b)
    | Ulet (_, _, _, d, b) | Usequence (d, b) -> then_ (demand v d) (fun () -> demand v b)
    | Uphantom_let (_, _, b) -> demand v b
    | Uassign (_, e) | Uoffset (e, _) -> demand v e
    | Uifthenelse (c, a, b) -> then_ (demand v c) (fun () -> both (demand v a) (demand v b))
    | Uswitch (e, _, _) | Ustringswitch (e, _, _) -> then_ (demand v e) (fun () -> `Stop)
    | Ustaticfail (_, args) -> then_ (all (List.rev args)) (fun () -> `Stop)
    | Ucatch (_, _, b, _) -> (match demand v b with `Found -> `Found | _ -> `Stop)
    | Uclosure (_, fvs) -> all (List.rev fvs)
    | _ -> `Stop
  in
  (* every use of [v] is as an int, or as the head of a cell; [lbl]: the function it is parameter
     [i] of, which a self call may pass it to *)
  let rec unboxed_uses ?self v u =
    let go = unboxed_uses ?self v in
    let operands ok args = List.for_all Fun.id (List.mapi (fun i a -> if is v a then ok i else go a) args) in
    match callee u, u with
    | Some (l, args), _ -> operands (fun i -> int_param l i || self = Some (l, i)) args
    | None, Uvar _ -> not (is v u)
    | None, Uprim (p, args, _) when int_operands p -> operands (fun _ -> true) args
    | None, Uprim (Pintcomp _, args, _) -> operands (fun _ -> true) args
    | None, Uprim (Pmakeblock (tag, mut, _), args, _) when is_cell tag mut args ->
        operands (fun i -> i = 0 && List.for_all int_class (Hashtbl.find_all flow.heads v)) args
    | None, Uprim (Pmakeblock _, args, dbg) -> operands (fun i -> !proven_store dbg i) args
    | None, Uprim ((Parraysetu Pintarray | Parraysets Pintarray), args, _) -> operands (fun i -> i >= 1) args
    | None, Ulet (_, _, vp, d, b) when is v d -> unboxed_uses ?self (VP.var vp) b && go b
    | _ -> (
        let ok = ref true in
        try iter_children (fun a -> if not (go a) then begin ok := false; raise Exit end) u; !ok
        with Exit -> false)
  in
  (* [v] goes into a field that the type of a copy of a functor makes an int (proven_store): then v
     is that type, an int, wherever it is used *)
  let rec proven_use v u =
    match u with
    | Uprim (Pmakeblock _, args, dbg) when List.exists Fun.id (List.mapi (fun i a -> is v a && !proven_store dbg i) args) -> true
    | Uprim ((Parraysetu Pintarray | Parraysets Pintarray), [ _; _; x ], dbg) when is v x && List.memq dbg !proven_arrays -> true
    | Ulet (_, _, vp, d, b) when is v d -> proven_use (VP.var vp) b || proven_use v b
    | _ -> (try iter_children (fun a -> if proven_use v a then raise Exit) u; false with Exit -> true)
  in
  (* demand: parameters and field reads *)
  let demanded = Hashtbl.create 64 in
  let int_locals = Hashtbl.create 64 in
  let reads = ref [] in
  let rec find_reads u =
    (match u with
     | Ulet (_, k, vp, d, _)
       when is_int_kind k || (match d with Uprim (Pfield (_, Immediate, _), _, _) -> true | _ -> false) ->
         Hashtbl.replace int_locals (VP.var vp) ()
     | Ulet (Immutable, k, vp, Uprim (Pfield (n, Pointer, Immutable), [ Uvar _ ], _), b) when n < 8 && not (is_int_kind k) && k <> Pfloatval ->
         reads := (VP.var vp, b) :: !reads
     | Ulet (Immutable, k, vp, Uprim ((Parrayrefu Pgenarray | Parrayrefs Pgenarray), a :: _, _), b)
       when not (is_int_kind k) && k <> Pfloatval && not (Raw_storage.is_raw a) ->
         (* an element of a polymorphic array, inlined where it is used as an int *)
         reads := (VP.var vp, b) :: !reads
     | _ -> ());
    match u with Uclosure (_, fvs) -> List.iter find_reads fvs | _ -> iter_children find_reads u
  in
  find_reads main;
  List.iter (fun (f : ufunction) -> find_reads f.body) funs;
  let given = Hashtbl.copy params and all_reads = !reads in
  let rec settle () =
    Hashtbl.reset demanded;
    Hashtbl.iter (fun l a -> Hashtbl.replace params l (Array.copy a)) given;
    reads := all_reads;
    let changed = ref true and rounds = ref 0 in
    while !changed && !rounds < 8 do
      changed := false;
      incr rounds;
      List.iter (fun (f : ufunction) ->
          let a = Hashtbl.find params f.label in
          List.iteri (fun i (vp, k) ->
              let v = VP.var vp in
              let env = match f.env with Some e -> V.same e v | None -> false in
              if i < Array.length a && not a.(i) && not env && k <> Lambda.Pfloatval
                 && ((demand v f.body = `Found && unboxed_uses ~self:(f.label, i) v f.body) || proven_use v f.body)
              then begin a.(i) <- true; changed := true end)
            f.params) funs;
      reads := List.filter (fun (v, b) ->
          if demand v b = `Found && unboxed_uses v b then begin
            Hashtbl.replace demanded v ();
            changed := true;
            false
          end else true) !reads
    done;
    (* an element that stays boxed makes its list's class generic, which can make others *)
    let int_var x =
      Hashtbl.mem demanded x || Hashtbl.mem int_locals x
      || (match Hashtbl.find_opt param_of x with Some (l, i) -> int_param l i | None -> false) in
    let boxed = List.filter (fun (x, c) ->
        not (int_var x) && not (is_generic flow (Var c))) flow.element_reads in
    if boxed <> [] then begin
      List.iter (fun (_, c) -> set_generic flow (Var c)) boxed;
      settle ()
    end
  in
  settle ();
  (* values: optimistic, refuted until stable *)
  let vars = Hashtbl.create 256 and results = Hashtbl.create 64 in
  List.iter (fun (f : ufunction) ->
      let a = Hashtbl.find params f.label in
      List.iteri (fun i (vp, _) -> if i < Array.length a && a.(i) then Hashtbl.replace vars (VP.var vp) ()) f.params;
      if f.return <> Pfloatval then Hashtbl.replace results f.label ()) funs;
  let sources = ref [] in   (* a variable and an expression it receives *)
  let source v u = Hashtbl.replace vars v (); sources := (v, u) :: !sources in
  let never = ref [] in
  let rec collect exits u =
    let go = collect exits in
    match u with
    | Ulet (_, k, vp, d, b) ->
        let v = VP.var vp in
        if is_int_kind k && not (opaque_immediate d) || Hashtbl.mem demanded v then Hashtbl.replace vars v ()
        else if k = Pfloatval || opaque_immediate d then never := v :: !never
        else source v d;
        go d; go b
    | Uassign (v, e) -> sources := (v, e) :: !sources; go e
    | Ufor (vp, a, b, _, c) -> Hashtbl.replace vars (VP.var vp) (); go a; go b; go c
    | Ucatch (n, ids, b, h) ->
        List.iter (fun (vp, k) -> if k <> Lambda.Pfloatval then Hashtbl.replace vars (VP.var vp) ()) ids;
        collect ((n, ids) :: exits) b;
        go h
    | Ustaticfail (n, args) ->
        Option.iter (fun ids ->
            if List.length ids = List.length args then
              List.iter2 (fun (vp, k) a -> if not (is_int_kind k) then sources := (VP.var vp, a) :: !sources) ids args)
          (List.assoc_opt n exits);
        List.iter go args
    | Uclosure (_, fvs) -> List.iter go fvs
    | _ -> iter_children go u
  in
  collect [] main;
  List.iter (fun (f : ufunction) -> collect [] f.body) funs;
  List.iter (Hashtbl.remove vars) !never;
  let rec value ~result u =
    let value = value ~result in
    let join a b = match a, b with Nothing, x | x, Nothing -> x | Int, Int -> Int | _ -> Any in
    match callee u with
    | Some (l, _) -> result l
    | None ->
    match u with
    | Uconst (Uconst_int _) -> Int
    | Uvar v -> if Hashtbl.mem vars v then Int else Any
    | Uprim (Praise _, _, _) | Ustaticfail _ | Uunreachable -> Nothing
    | Uprim (p, _, _) -> if int_result p then Int else Any
    | Uassign _ | Uwhile _ | Ufor _ -> Int
    | Ulet (_, _, _, _, b) | Uphantom_let (_, _, b) | Usequence (_, b) -> value b
    | Uifthenelse (_, a, b) -> join (value a) (value b)
    | Ucatch (_, _, b, h) | Utrywith (b, _, h) -> join (value b) (value h)
    | Uswitch (_, sw, _) ->
        let actions a = Array.fold_left (fun r a -> join r (value a)) Nothing a in
        join (actions sw.us_actions_consts) (actions sw.us_actions_blocks)
    | Ustringswitch (_, cases, d) ->
        List.fold_left (fun r (_, a) -> join r (value a)) (match d with Some d -> value d | None -> Nothing) cases
    | _ -> Any
  in
  let optimistic l = if Hashtbl.mem results l then Int else Any in
  let changed = ref true in
  while !changed do
    changed := false;
    List.iter (fun (v, u) ->
        if Hashtbl.mem vars v && value ~result:optimistic u = Any then begin Hashtbl.remove vars v; changed := true end)
      !sources;
    List.iter (fun (f : ufunction) ->
        if Hashtbl.mem results f.label && not (is_int_kind f.return) && value ~result:optimistic f.body = Any
        then begin Hashtbl.remove results f.label; changed := true end)
      funs
  done;
  (* a function that only raises or loops stays as it is: some path must return an int *)
  let returns = Hashtbl.create 64 in
  let proven l = if Hashtbl.mem returns l then Int else if Hashtbl.mem results l then Nothing else Any in
  let changed = ref true in
  while !changed do
    changed := false;
    List.iter (fun (f : ufunction) ->
        if Hashtbl.mem results f.label && not (Hashtbl.mem returns f.label)
           && (is_int_kind f.return || value ~result:proven f.body = Int)
        then begin Hashtbl.replace returns f.label (); changed := true end)
      funs
  done;
  (* mutable locals that only ever hold one constant: the offset of a destination-passing
     style result's hole *)
  let constants = Hashtbl.create 16 in
  let constant u =
    match u with
    | Uconst (Uconst_int n) -> Some (Some n)
    | Uvar v -> Hashtbl.find_opt constants v   (* Some None: no value known yet *)
    | _ -> None
  in
  List.iter (fun (v, _) -> Hashtbl.replace constants v None) !sources;
  let others = Hashtbl.create 16 in   (* int variables' definitions are not in [sources] *)
  let rec note_defs u =
    (match u with
     | Ulet (_, _, vp, d, _) -> Hashtbl.replace constants (VP.var vp) None; Hashtbl.add others (VP.var vp) d
     | Ufor (vp, _, _, _, _) -> Hashtbl.add others (VP.var vp) Uunreachable; Hashtbl.replace constants (VP.var vp) None
     | Ucatch (_, ids, _, _) -> List.iter (fun (vp, _) -> Hashtbl.add others (VP.var vp) Uunreachable) ids
     | _ -> ());
    match u with Uclosure (_, fvs) -> List.iter note_defs fvs | _ -> iter_children note_defs u
  in
  note_defs main;
  List.iter (fun (f : ufunction) -> note_defs f.body) funs;
  let defs = Hashtbl.fold (fun v d acc -> (v, d) :: acc) others !sources in
  let changed = ref true in
  while !changed do
    changed := false;
    List.iter (fun (v, d) ->
        match Hashtbl.find_opt constants v with
        | None -> ()
        | Some old -> (
            match constant d with
            | None -> Hashtbl.remove constants v; changed := true
            | Some None -> ()
            | Some (Some n) ->
                if old = None then begin Hashtbl.replace constants v (Some n); changed := true end
                else if old <> Some n then begin Hashtbl.remove constants v; changed := true end))
      defs
  done;
  (* the cells that hold their int, and the variables they are read through *)
  let int_head h = (match h with Uconst _ -> false | _ -> true) && value ~result:proven h = Int in
  let with_cells = Hashtbl.create 16 in
  List.iter (fun (sink, h) ->
      match sink with
      | Into n when int_class sink && int_head h -> Hashtbl.replace with_cells (class_of flow n) ()
      | _ -> ()) flow.cells;
  let rec mark exits sink u =
    match u with
    | Ucatch (n, ids, b, h) -> let b = mark ((n, ids) :: exits) sink b in Ucatch (n, ids, b, mark exits sink h)
    | Uclosure (fs, fvs) -> Uclosure (List.map mark_fun fs, List.map (mark exits Escape) fvs)
    | _ ->
        (match u with
         | Uprim (Pfield ((0 | 1), _, _), [ Uvar c ], _) when Hashtbl.mem with_cells (class_of flow (Var c)) ->
             Hashtbl.replace int_cells c ()
         | _ -> ());
        let u =
          match u with
          | Uprim (Pmakeblock (tag, mut, _), ([ h; _ ] as args), d) when is_cell tag mut args && int_class sink && int_head h ->
              Uprim (Pmakeblock (tag, mut, int_cell_shape), args, d)
          | _ -> u
        in
        map_sinks ~callee:unit_callee ~exits (mark exits) sink u
  and mark_fun (f : ufunction) = { f with body = mark [] (Into (Result f.label)) f.body } in
  let some_cells = Hashtbl.length with_cells > 0 in
  (* the rewrite *)
  let refine v k = if k <> Lambda.Pfloatval && Hashtbl.mem vars v then Lambda.Pintval else k in
  let refine_fun (f : ufunction) body =
    let a = Hashtbl.find params f.label in
    { f with body;
             params = List.mapi (fun i (vp, k) -> (vp, if i < Array.length a && a.(i) then Lambda.Pintval else k)) f.params;
             return = (if Hashtbl.mem returns f.label then Lambda.Pintval else f.return) }
  in
  let rec go u =
    match map_children go u with
    | Uclosure (fs, fvs) -> Uclosure (List.map (fun (f : ufunction) -> refine_fun f f.body) fs, fvs)
    | Ulet (Mutable, k, vp, d, b) -> Ulet (Mutable, refine (VP.var vp) k, vp, d, b)
    | Ulet (Immutable, _, vp, Uprim (Pfield (n, _, m), x, dbg), b) when Hashtbl.mem demanded (VP.var vp) ->
        Ulet (Immutable, Lambda.Pintval, vp, Uprim (Pfield (n, Immediate, m), x, dbg), b)
    | Ulet (Immutable, _, vp, Uprim (Parrayrefu Pgenarray, x, dbg), b) when Hashtbl.mem demanded (VP.var vp) ->
        Hashtbl.replace int_reads dbg ();
        Ulet (Immutable, Lambda.Pintval, vp, Uprim (Parrayrefu Pintarray, x, dbg), b)
    | Ulet (Immutable, _, vp, Uprim (Parrayrefs Pgenarray, x, dbg), b) when Hashtbl.mem demanded (VP.var vp) ->
        Hashtbl.replace int_reads dbg ();
        Ulet (Immutable, Lambda.Pintval, vp, Uprim (Parrayrefs Pintarray, x, dbg), b)
    | Ucatch (n, ids, b, h) -> Ucatch (n, List.map (fun (vp, k) -> (vp, refine (VP.var vp) k)) ids, b, h)
    | Uprim (Psetfield_computed (k, init), [ x; Uvar o; v ], dbg) as u -> (
        match Hashtbl.find_opt constants o with
        | Some (Some n) -> Uprim (Psetfield_computed (k, init), [ x; Uconst (Uconst_int n); v ], dbg)
        | _ -> u)
    | u -> u
  in
  let consts =
    List.map (fun (c : preallocated_constant) ->
        match c.definition with
        | Uconst_closure (fs, l, fvs) ->
            { c with definition = Uconst_closure (List.map (fun f -> let f = if some_cells then mark_fun f else f in refine_fun f (go f.body)) fs, l, fvs) }
        | _ -> c) consts
  in
  (go (if some_cells then mark [] Drop main else main), consts)

(* Joins of branches in tail position, where the result is the method's. In a method that
   returns a long (or a double), an Object arm, usually a call that raises (invalid_arg), is
   unboxed there as the return would do it, so that the other arms need no box. *)
let join_arms ctx ~tail tys =
  let ty = List.fold_left join Never tys in
  if ty = Obj && tail && propagates ctx
     && ((ctx.ret = Long && List.exists (fun t -> t = Long || t = Bool) tys
          && List.for_all (fun t -> t = Long || t = Bool || t = Obj || t = Never) tys)
         || (ctx.ret = Dbl && List.mem Dbl tys && List.for_all (fun t -> t = Dbl || t = Obj || t = Never) tys))
  then ctx.ret
  else ty

(* An arm's value as the joined type: an Object one may be a returned exception (join_arms). *)
let conv_arm ctx ~tail (x : ex) ty =
  if tail && x.ty = Obj && ty = Long && propagates ctx then "Rt.retLong(" ^ expr_text x ^ ")"
  else if tail && x.ty = Obj && ty = Dbl && propagates ctx then "Rt.retDbl(" ^ expr_text x ^ ")"
  else conv ctx.emission x ty

let rec expr ctx buf ~tail (u : ulambda) : ex =
  let state = ctx.emission in
  let fresh = fresh ctx.counter in
  let var_name = var_name ctx.counter in
  let conv = conv ctx.emission in
  let mark = mark ctx.emission in
  match u with
  | Uvar v -> (
      match Hashtbl.find_opt ctx.vars v with
      | Some (name, ty) -> { e = Java name; ty; simple = not (Hashtbl.mem ctx.mutable_vars v) }
      | None -> failwith ("ocamljc: unbound variable " ^ V.unique_name v))
  | Uconst c -> const state c
  | Udirect_apply (lbl, args, dbg) ->
      if tail && lbl = ctx.flabel && List.length args = List.length ctx.fparams then begin
        (* self tail call: assign the parameters and loop *)
        match eval_args ctx buf args with
        | None -> never
        | Some xs ->
            (* a parameter passed unchanged (a lifted function's extra ones) keeps its value *)
            let temps =
              List.map2
                (fun (x, p) pty ->
                  if (x.ty = pty || (x.ty = IntRef && pty = Obj)) && x.e = Java p then None
                  else begin
                    let t = local_name pty (fresh "t") in
                    declare buf pty t (Some (conv x pty));
                    Some t
                  end)
                (List.combine xs ctx.fparams) ctx.fparam_tys
            in
            List.iter2 (fun p t -> Option.iter (emit buf "%s = %s;\n" p) t) ctx.fparams temps;
            Body.emit_exit buf "continue self;\n";
            ctx.self_used <- true;
            never
      end
      else (
        match eval_args ctx buf args with
        | None -> never
        | Some [ a; i; b; j; n ] when List.exists Raw_storage.is_raw args ->
            (* Stdlib's Array.blit (see Raw_storage); the function itself raises its exception *)
            let a, b = (spill ctx buf { a with e = Java (conv a Obj); ty = Obj }, spill ctx buf { b with e = Java (conv b Obj); ty = Obj }) in
            let int x = spill ctx buf { x with e = Java (conv x Long); ty = Long } in
            let i = int i and j = int j and n = int n in
            let text x = conv x Long and boxed x = conv x Obj and array x = "ArrayBlock.boxed(" ^ expr_text x ^ ")" in
            let call =
              Printf.sprintf "(Rt.rawBlit(%s, %s, %s, %s, %s) ? Long.valueOf(0L) : %s%s.%s(%s, %s, %s, %s, %s))"
                (expr_text a) (text i) (expr_text b) (text j) (text n) (mark 'C' dbg)
                (class_of_unit (owner state lbl)) (mangle lbl) (array a) (boxed i) (array b) (boxed j) (boxed n)
            in
            if tail then ex Obj call else nontail_call ~facts:(callee_facts state lbl) ctx buf call
        | Some xs ->
            let o = owner state lbl in
            let callee = if o = state.unit_name then mangle lbl else class_of_unit o ^ "." ^ mangle lbl in
            let in_group =
              match Hashtbl.find_opt state.fun_group ctx.flabel with Some g -> List.mem lbl g | None -> true
            in
            let facts = callee_facts state lbl in
            match fun_sig state lbl with
            | Some ((ptys, rty) as sg) when unboxed_sig sg && List.length ptys = List.length xs ->
                if o <> state.unit_name then begin
                  let ty : ty -> Jvm_java.ty = function Long -> Long | Dbl -> Double | _ -> Class Jvm_java.object_ in
                  Hashtbl.replace Jvm_java.unit_methods (class_of_unit o, mangle lbl ^ "$u") (List.map ty ptys, ty rty)
                end;
                let ucall args = callee ^ "$u(" ^ String.concat ", " args ^ ")" in
                let args = List.map2 (fun x t -> conv x t) xs ptys in
                (* the result in tail position, as the method returns it *)
                let tail_result args =
                  if rty <> Obj && ctx.ret <> rty then ex Obj (box_ret ~raises:facts.may_raise rty (ucall args))
                  else ex rty (ucall args)
                in
                if tail && not in_group then tail_result args
                else if tail then begin
                  let ts =
                    List.map2
                      (fun a t ->
                        let v = fresh "a" in
                        emit buf "final %s %s = %s;\n" (java_type t) v a;
                        v)
                      args ptys
                  in
                  let boxed = List.map2 (fun v t -> conv { e = Java v; ty = t; simple = true } Obj) ts ptys in
                  emit buf "if (Rt.tailDue()) throw new TailCall(() -> %s(%s));\n" callee (String.concat ", " boxed);
                  tail_result ts
                end
                else if rty = Long then nontail_call_long ~facts ctx buf (mark 'C' dbg ^ ucall args)
                else if rty = Dbl then nontail_call_dbl ~facts ctx buf (mark 'C' dbg ^ ucall args)
                else nontail_call ~facts ctx buf (mark 'C' dbg ^ ucall args)
            | _ ->
            let args = List.map (fun x -> conv x Obj) xs in
            if tail && not in_group then
              (* a cycle of direct tail calls stays inside one let rec group: a call out of the
                 caller's group cannot grow the stack without bound *)
              ex Obj (callee ^ "(" ^ String.concat ", " args ^ ")")
            else if tail then
              (* a tail call leaves no frame in native code: no location *)
              tail_call ctx buf args (fun ts -> callee ^ "(" ^ String.concat ", " ts ^ ")")
            else nontail_call ~facts ctx buf (mark 'C' dbg ^ callee ^ "(" ^ String.concat ", " args ^ ")"))
  | Ugeneric_apply (f, args, dbg) when (not tail) && Option.is_some (known_callee f (List.length args)) ->
      (* a direct call, with the closure as its environment if it takes one (as Closure's
         direct_apply). Not in tail position: a direct tail call out of the caller's let rec
         group is not trampolined, and the callee may call the caller back. *)
      let fd = Option.get (known_callee f (List.length args)) in
      let args = if List.length fd.params > abs fd.arity then args @ [ f ] else args in
      expr ctx buf ~tail (Udirect_apply (fd.label, args, dbg))
  | Ugeneric_apply (f, args, dbg) -> (
      match eval_args ctx buf (f :: args) with
      | None -> never
      | Some (fx :: xs) ->
          let n = List.length xs in
          let fx = spill ctx buf { fx with e = Java (conv fx Obj); ty = Obj } in
          let xs = List.map (fun x -> spill ctx buf { x with e = Java (conv x Obj); ty = Obj }) xs in
          let args = String.concat ", " (List.map expr_text xs) in
          let direct mk f args = apply_expr ctx mk f args n in
          (* a predicate's test of two values by a function it was given *)
          if tail && n = 2 && ctx.ret = Long then
            emit buf "if (Rt.isEquality(%s)) return (Rt.equality(%s, %s) ? 1L : 0L);\n" (expr_text fx) (expr_text fx) args;
          if tail then
            tail_call ctx buf ((expr_text fx) :: List.map expr_text xs) (fun ts ->
                direct "" (List.hd ts) (String.concat ", " (List.tl ts)))
          else nontail_call ctx buf (direct (mark 'C' dbg) (expr_text fx) args)
      | Some [] -> assert false)
  | Uclosure (funs, fvs) -> (
      match eval_args ctx buf fvs with
      | None -> never
      | Some xs -> (
          match funs with
          | [ f ] when xs <> [] && owner state f.label = state.unit_name ->
              (* typed closure (see typed_clos): registered before the function is compiled *)
              let cls, _, tys =
                match Hashtbl.find_opt state.typed_clos f.label with
                | Some t -> t
                | None ->
                    let tys = List.map (fun x -> match x.ty with Long | Dbl | IntRef -> x.ty | _ -> Obj) xs in
                    let t = ("K_" ^ mangle f.label, (if f.arity <> 1 then 3 else 2), tys) in
                    Hashtbl.replace state.typed_clos f.label t;
                    t
              in
              enqueue_funs state funs;
              List.iter (enqueue_fun state) funs;
              ex Clo (Printf.sprintf "new %s(%s)" cls
                        (String.concat ", " (code_ref state f.label :: List.map2 conv xs tys)))
          | [ f ] when xs = [] ->
              (* a closed function: one closure, shared, as ocamlopt's static ones *)
              enqueue_funs state funs;
              enqueue_fun state f;
              ex Clo (Printf.sprintf "%s.closed(%d)" (code_ref state f.label) (if f.arity <> 1 then 3 else 2))
          | _ ->
              enqueue_funs state funs;
              List.iter (enqueue_fun state) funs;
              ex Clo (closure_block state funs (List.map (fun x -> conv x Obj) xs))))
  | Uoffset (c, n) ->
      let x = expr ctx buf ~tail:false c in
      if x.ty = Never then never
      else if n = 0 then { x with e = Java (conv x Clo); ty = Clo }
      else ex Clo (Printf.sprintf "Rt.offset(%s, %d)" (conv x Obj) n)
  | Ulet (_, _, vp, Uclosure (funs, []), body) when not (occurs_var (VP.var vp) body) ->
      (* a closure nothing uses (see unbox_closures): only its functions *)
      enqueue_funs state funs;
      List.iter (enqueue_fun state) funs;
      expr ctx buf ~tail body
  | Ulet (mut, kind, vp, def, body) -> (
      let v = VP.var vp in
      let x = match dummy_record ctx v def body with Some x -> x | None -> expr ctx buf ~tail:false def in
      if x.ty = Never then never
      else
        let ty = let_ty mut kind def x in
        let name = local_name ty (var_name v) in
        declare buf ty name (Some (conv x ty));
        bind ctx v name ty;
        if mut = Asttypes.Mutable then Hashtbl.replace ctx.mutable_vars v ();
        let cursor =
          if mut = Asttypes.Mutable && kind = P.Pintval then cursor_range ctx.ranges v def body
          else None
        in
        Option.iter (Hashtbl.add ctx.ranges v) cursor;
        let r = expr ctx buf ~tail body in
        Option.iter (fun _ -> Hashtbl.remove ctx.ranges v) cursor;
        unbind ctx v;
        r)
  | Uphantom_let (_, _, body) -> expr ctx buf ~tail body
  | Uprim (p, args, dbg) -> prim ctx buf ~tail p args dbg
  | Uswitch (arg, sw, _) -> switch ctx buf ~tail arg sw
  | Ustringswitch (arg, cases, default) -> stringswitch ctx buf ~tail arg cases default
  | Ustaticfail (n, args) -> (
      let c =
        match Hashtbl.find_opt ctx.catches n with
        | Some c -> c
        | None -> failwith (Printf.sprintf "ocamljc: exit %d outside its catch" n)
      in
      match eval_args ctx buf args with
      | None -> never
      | Some xs ->
          (* through temporaries: the arguments may read the handler's variables *)
          let temps =
            List.map2
              (fun x (_, ty) ->
                let t = local_name ty (fresh "t") in
                declare buf ty t (Some (conv x ty));
                t)
              xs c.vars
          in
          List.iter2 (fun (name, _) t -> emit buf "%s = %s;\n" name t) c.vars temps;
          Body.emit_exit buf "break %s;\n" c.label;
          c.used <- true;
          never)
  | Ucatch (n, ids, body, handler) ->
      let vars =
        List.map
          (fun (vp, kind) ->
            let ty = match kind with P.Pintval -> Long | P.Pfloatval -> Dbl | _ -> Obj in
            (VP.var vp, local_name ty (var_name (VP.var vp)), ty))
          ids
      in
      List.iter (fun (_, name, ty) -> declare buf ty name (Some (default_value ty))) vars;
      let label = fresh "exit" in
      let info = { label; vars = List.map (fun (_, n, t) -> (n, t)) vars; used = false } in
      Hashtbl.add ctx.catches n info;
      let bbuf, bx = with_buf (fun b -> expr ctx b ~tail body) in
      Hashtbl.remove ctx.catches n;
      List.iter (fun (v, name, ty) -> bind ctx v name ty) vars;
      List.iter (fun (v, _, _) -> Hashtbl.replace ctx.mutable_vars v ()) vars;
      let hbuf, hx =
        if info.used then with_buf (fun b -> arm ctx b ~tail handler) else (Body.create (), never)
      in
      List.iter (fun (v, _, _) -> unbind ctx v) vars;
      let ty = join_arms ctx ~tail [ bx.ty; hx.ty ] in
      if ty = Never then begin
        Body.open_group buf "%s: {\n" label;
        Body.append buf bbuf;
        Body.close_group ~falls_through:info.used buf;
        if info.used then Body.append buf hbuf;
        never
      end
      else begin
        let r = local_name ty (fresh "r") and done_ = fresh "done" in
        declare buf ty r (Some (default_value ty));
        Body.open_group buf "%s: {\n" done_;
        Body.open_group buf "%s: {\n" label;
        Body.append buf bbuf;
        if bx.ty <> Never then begin
          emit buf "%s = %s;\n" r (conv_arm ctx ~tail bx ty);
          Body.emit_exit buf "break %s;\n" done_
        end;
        Body.close_group ~falls_through:info.used buf;
        if info.used then begin
          Body.append buf hbuf;
          if hx.ty <> Never then emit buf "%s = %s;\n" r (conv_arm ctx ~tail hx ty)
        end;
        Body.close_group buf;
        ex ~simple:true ty r
      end
  | Utrywith (body, vp, handler) ->
      ctx.in_try <- ctx.in_try + 1;
      let bbuf, bx = Fun.protect ~finally:(fun () -> ctx.in_try <- ctx.in_try - 1) (fun () -> with_buf (fun b -> expr ctx b ~tail:false body)) in
      let v = VP.var vp in
      let name = local_name Obj (var_name v) in
      bind ctx v name Obj;
      let hbuf, hx = with_buf (fun b -> arm ctx b ~tail handler) in
      unbind ctx v;
      let ty = join bx.ty hx.ty in
      let r = local_name ty (fresh "r") and t = fresh "x" in
      if ty <> Never then declare buf ty r (Some (default_value ty));
      Body.open_group buf "try {\n";
      Body.append buf bbuf;
      if bx.ty <> Never then emit buf "%s = %s;\n" r (conv bx ty);
      Body.next_arm buf "} catch (Throwable %s) {\n" t;
      declare buf Obj name (Some (Printf.sprintf "Rt.exn(%s)" t));
      Body.append buf hbuf;
      if hx.ty <> Never then emit buf "%s = %s;\n" r (conv hx ty);
      Body.close_group ~falls_through:(ty <> Never) buf;
      if ty = Never then never else ex ~simple:true ty r
  | Uifthenelse (c, a, b) -> (
      match cond ctx buf c with
      | `Never -> never
      | `Const true -> expr ctx buf ~tail a
      | `Const false -> expr ctx buf ~tail b
      | `Cond ce ->
          let abuf, ax = with_buf (fun bf -> arm ctx bf ~tail a) in
          let bbuf, bx = with_buf (fun bf -> arm ctx bf ~tail b) in
          let ty = join_arms ctx ~tail [ ax.ty; bx.ty ] in
          if ty <> Never && Body.length abuf = 0 && Body.length bbuf = 0
             && ax.ty <> Never && bx.ty <> Never
          then ex ty (Printf.sprintf "(%s ? %s : %s)" ce (conv_arm ctx ~tail ax ty) (conv_arm ctx ~tail bx ty))
          else begin
            let r = local_name ty (fresh "r") in
            if ty <> Never then declare buf ty r (Some (default_value ty));
            Body.open_group buf "if (%s) {\n" ce;
            Body.append buf abuf;
            if ax.ty <> Never then emit buf "%s = %s;\n" r (conv_arm ctx ~tail ax ty);
            Body.next_arm buf "} else {\n";
            Body.append buf bbuf;
            if bx.ty <> Never then emit buf "%s = %s;\n" r (conv_arm ctx ~tail bx ty);
            Body.close_group ~falls_through:(ty <> Never) buf;
            if ty = Never then never else ex ~simple:true ty r
          end)
  | Usequence (a, b) ->
      let x = expr ctx buf ~tail:false a in
      if x.ty = Never then never
      else begin
        discard buf x;
        expr ctx buf ~tail b
      end
  | Uwhile (c, body) ->
      (match bounded_while ctx c body with
       | None -> while_expr ctx buf c body
       | Some (lo, lo_name, hi, hi_name) ->
           Body.open_group buf "if (%s >= Integer.MIN_VALUE && %s <= Integer.MAX_VALUE) {\n" lo_name hi_name;
           let pc = fresh "poll" in
           Body.emit_pure buf "int %s = 0;\n" pc;
           Body.open_group buf "while (%s < %s) {\n" lo_name hi_name;
           emit buf "%s" (counted_poll pc);
           let int_bounds = (-0x80000000, 0x7fffffff) in
           Hashtbl.add ctx.ranges lo int_bounds;
           Hashtbl.add ctx.ranges hi int_bounds;
           let fast = Fun.protect
               ~finally:(fun () -> Hashtbl.remove ctx.ranges lo; Hashtbl.remove ctx.ranges hi)
               (fun () -> expr ctx buf ~tail:false body)
           in
           discard buf fast;
           Body.close_group buf;
           Body.next_arm buf "} else {\n";
           ignore (while_expr ctx buf c body);
           Body.close_group buf;
           unit_ex)
  | Ufor (vp, lo, hi, dir, body) -> (
      (* lo is evaluated before hi, as ocamlopt does (eval_args goes from the right) *)
      match eval_args ctx buf [ hi; lo ] with
      | None -> never
      | Some [ hx; lx ] ->
          let up = dir = Asttypes.Upto in
          (* An int induction variable lets the JVM see the array index directly.
             Leave room for the update after the last iteration. *)
          let narrow =
            fits_int ctx.ranges lo &&
            (match range ctx.ranges hi with
            | Some (l, h) ->
                l >= -0x80000000 && h <= 0x7fffffff
                && (if up then h < 0x7fffffff else l > -0x80000000)
            | None -> false)
          in
          let first, last = conv lx Long, conv hx Long in
          let lo_ = fresh "lo" and hi_ = fresh "hi" in
          let v = VP.var vp in
          let name = var_name v in
          let cast_int x = "(int) (" ^ x ^ ")" in
          let loop narrow low high =
            (* OCaml arithmetic and argument boxing still treat this value as a long. *)
            bind ctx v (if narrow then "((long) " ^ name ^ ")" else name) Long;
            let bbuf, bx = with_buf (fun b -> expr ctx b ~tail:false body) in
            unbind ctx v;
            let poll = needs_for_poll ctx.ranges lo hi dir in
            let pc = fresh "poll" in
            if poll then Body.emit_pure buf "int %s = 0;\n" pc;
            Body.open_group buf "for (%s %s = %s; %s %s %s; ) {\n"
              (if narrow then "int" else "long") name low name
              (if up then "<=" else ">=") high;
            if poll then emit buf "%s" (counted_poll pc);
            Body.append buf bbuf;
            if bx.ty <> Never then begin
              discard buf bx;
              emit buf "%s%s;\n" name (if up then "++" else "--")
            end;
            Body.close_group buf
          in
          if narrow then begin
            emit buf "int %s = %s;\nint %s = %s;\n" lo_ (cast_int first) hi_ (cast_int last);
            loop true lo_ hi_
          end else begin
            emit buf "long %s = %s;\nlong %s = %s;\n" lo_ first hi_ last;
            let guarded =
              match range ctx.ranges lo, range ctx.ranges hi with
              | Some (l, h), None when up && l >= 0 && h <= 0x7fff_fffe ->
                  (* Leave room for doubling the induction variable or adding
                     a stride up to the limit. Only refine an immutable bound. *)
                  let limit = 0x3fff_ffff in
                  let bound = match hi with
                    | Uvar x when not (Hashtbl.mem ctx.mutable_vars x) -> Some x
                    | _ -> None
                  in
                  Hashtbl.add ctx.ranges v (l, limit);
                  Option.iter (fun x -> Hashtbl.add ctx.ranges x (l, limit)) bound;
                  Fun.protect ~finally:(fun () ->
                      Hashtbl.remove ctx.ranges v;
                      Option.iter (Hashtbl.remove ctx.ranges) bound)
                    (fun () ->
                      if l <= limit && has_checked_loop_index ctx.ranges v body then begin
                        Body.open_group buf "if (%s >= %s && %s <= %d) {\n" hi_ lo_ hi_ limit;
                        loop true (cast_int lo_) (cast_int hi_);
                        Body.next_arm buf "} else {\n";
                        true
                      end else false)
              | _ -> false
            in
            loop false lo_ hi_;
            if guarded then Body.close_group buf
          end;
          unit_ex
      | Some _ -> assert false)
  | Uassign (v, e) -> (
      let x = expr ctx buf ~tail:false e in
      if x.ty = Never then never
      else
        match Hashtbl.find_opt ctx.vars v with
        | Some (name, ty) ->
            emit buf "%s = %s;\n" name (conv x ty);
            unit_ex
        | None -> failwith "ocamljc: assignment to an unbound variable")
  | Usend (kind, met, obj, args, dbg) -> (
      (* the method's closure, applied to the object and the arguments *)
      match eval_args ctx buf (met :: obj :: args) with
      | None -> never
      | Some (mx :: ox :: xs) ->
          let ox = spill ctx buf { ox with e = Java (conv ox Obj); ty = Obj } in
          let meth =
            match kind with
            | Lambda.Self ->
                Printf.sprintf "Rt.field(Rt.f0(%s), (int) %s)" (expr_text ox) (conv mx Long)
            | Lambda.Public | Lambda.Cached ->
                let sc = Printf.sprintf "SC%d" state.send_sites in
                state.send_sites <- state.send_sites + 1;
                Printf.sprintf "Rt.method(%s, %s, %s)" (expr_text ox) (conv mx Long) sc
          in
          (* a cached send's first two arguments are ocamlopt's method cache and position *)
          let xs = match (kind, xs) with Lambda.Cached, _ :: _ :: rest -> rest | _ -> xs in
          let all = (expr_text ox) :: List.map (fun x -> conv x Obj) xs in
          let n = List.length all in
          if tail then
            tail_call ctx buf (meth :: all) (fun ts -> apply_expr ctx "" (List.hd ts) (String.concat ", " (List.tl ts)) n)
          else begin
            let m = spill ctx buf (ex Obj meth) in
            nontail_call ctx buf (apply_expr ctx (mark 'C' dbg) (expr_text m) (String.concat ", " all) n)
          end
      | Some _ -> assert false)
  | Uunreachable ->
      Body.emit_exit buf "throw Rt.unsupported(\"unreachable code reached\");\n";
      never

and while_expr ctx buf c body =
  let fresh = fresh ctx.counter in
  let cbuf, cx = with_buf (fun b -> cond ctx b c) in
  match cx with
  | `Const false ->
      Body.append buf cbuf;
      unit_ex
  | `Never ->
      Body.append buf cbuf;
      never
  | `Const true ->
      (* exits only by an exception or an exit to an enclosing catch *)
      let bbuf, bx = with_buf (fun b -> expr ctx b ~tail:false body) in
      let pc = fresh "poll" in
      Body.emit_pure buf "int %s = 0;\n" pc;
      Body.open_group buf "while (true) {\n";
      emit buf "%s" (counted_poll pc);
      Body.append buf cbuf;
      Body.append buf bbuf;
      discard buf bx;
      Body.close_group ~falls_through:false buf;
      never
  | `Cond ce ->
      let bbuf, bx = with_buf (fun b -> expr ctx b ~tail:false body) in
      let pc = fresh "poll" in
      Body.emit_pure buf "int %s = 0;\n" pc;
      if Body.length cbuf = 0 then Body.open_group buf "while (%s) {\n" ce
      else begin
        Body.open_group buf "while (true) {\n";
        Body.append buf cbuf;
        emit buf "if (!(%s)) break;\n" ce
      end;
      emit buf "%s" (counted_poll pc);
      Body.append buf bbuf;
      discard buf bx;
      Body.close_group buf;
      unit_ex

and const state (c : uconstant) : ex =
  match c with
  | Uconst_int n -> ex ~simple:true Long (long_lit n)
  | Uconst_ref (_, Some (Uconst_float f)) -> ex ~simple:true Dbl (double_lit f)
  | Uconst_ref (sym, _) -> ex ~simple:true Obj (symbol_ref state sym)

(* A closure block in ocamlopt's layout: each function's Code at its offset (2 words for arity 1,
   3 otherwise, plus an infix header between functions), then the free variables. *)
and closure_block state funs fvs =
  let words = ref [] in
  List.iteri
    (fun i (f : ufunction) ->
      if i > 0 then words := "null" :: !words;
      words := code_ref state f.label :: !words;
      words := "null" :: !words;
      if f.arity <> 1 then words := "null" :: !words)
    funs;
  let words = List.rev !words @ fvs in
  "new Clo(new Object[] {" ^ String.concat ", " words ^ "}, 0)"

and code_ref state lbl =
  let o = owner state lbl in
  let f = "C_" ^ mangle lbl in
  if o = state.unit_name then f else class_of_unit o ^ "." ^ f

(* Evaluates arguments right to left, as ocamlrun does. Each argument's statements go to its own
   buffer; when more than one argument needs statements or is not simple, every such argument
   is bound to a temporary in evaluation order. A caller that has proved its arguments pure
   may let statement-free expressions be evaluated in Java's order. None means an argument
   does not return. *)
and eval_args ?(reorder = false) ctx buf args : ex list option =
  (* compile from the right; stop at an argument that does not return *)
  let rec go acc = function
    | [] -> Ok acc
    | a :: rest ->
        let b, x = with_buf (fun b -> expr ctx b ~tail:false a) in
        if x.ty = Never then Error ((b, x) :: acc) else go ((b, x) :: acc) rest
  in
  match go [] (List.rev args) with
  | Error rev_done ->
      (* rev_done: the arguments evaluated, last evaluated first *)
      List.iter (fun (b, x) -> Body.append buf b; discard buf x) (List.rev rev_done);
      None
  | Ok evaluated ->
      (* evaluated: in source order (built from the right) *)
      let complex = List.filter (fun (b, x) -> Body.length b > 0 || not x.simple) evaluated in
      if List.length complex <= 1 || (reorder && List.for_all (fun (b, _) -> Body.length b = 0) evaluated) then begin
        List.iter (fun (b, _) -> Body.append buf b) evaluated;
        Some (List.map snd evaluated)
      end
      else begin
        (* in evaluation order: rightmost first *)
        let spilled =
          List.map
            (fun (b, x) ->
              Body.append buf b;
              spill ctx buf x)
            (List.rev evaluated)
        in
        Some (List.rev spilled)
      end

(* A condition: a Java boolean expression, a constant, or no value. *)
and cond ctx buf u =
  match u with
  | Uconst (Uconst_int n) -> `Const (n <> 0)
  | Ugeneric_apply (f, ([ _; _ ] as args), dbg) when known_callee f 2 = None -> (
      match eval_args ctx buf (f :: args) with
      | Some xs ->
          let f, a, b =
            match List.map (fun x -> expr_text (spill ctx buf { x with e = Java (conv ctx.emission x Obj); ty = Obj })) xs with
            | [ f; a; b ] -> (f, a, b)
            | _ -> assert false
          in
          let r = fresh ctx.counter "r" in
          declare buf Bool r None;
          Body.open_group buf "if (Rt.isEquality(%s)) {\n" f;
          emit buf "%s = Rt.equality(%s, %s, %s);\n" r f a b;
          Body.next_arm buf "} else {\n";
          let x = nontail_call ctx buf (apply_expr ctx (mark ctx.emission 'C' dbg) f (a ^ ", " ^ b) 2) in
          emit buf "%s = %s;\n" r (conv ctx.emission x Bool);
          Body.close_group buf;
          `Cond r
      | None -> `Never)
  | _ ->
      let x = expr ctx buf ~tail:false u in
      if x.ty = Never then `Never else `Cond (conv ctx.emission x Bool)

(* let rec r = { ... }: caml_alloc_dummy makes r and caml_update_dummy copies the record into it
   (value_rec_compiler.ml). Where the record is a typed one, r is made as its class at once, and
   the update sets its fields. Not if a long field's value is not known to be an int here: the
   copy then reports it. *)
and dummy_record ctx v def body =
  let known_int = function
    | Uconst (Uconst_int _) -> true
    | Uvar x -> (match Hashtbl.find_opt ctx.vars x with Some (_, Long) -> true | _ -> false)
    | Uprim (p, _, _) -> int_result p
    | _ -> false
  in
  let found = ref None in
  let rec find u =
    match u with
    | Uprim (Pccall { prim_name = "caml_update_dummy"; _ }, [ Uvar x; r ], _) when V.same x v ->
        found := Some r; raise Exit
    | _ -> iter_children find u
  in
  match def with
  | Uprim (Pccall { prim_name = "caml_alloc_dummy"; _ }, [ Uconst (Uconst_int size) ], _) -> (
      Hashtbl.remove dummy_records v;
      (try find body with Exit -> ());
      match !found with
      | Some (Uprim (Pmakeblock (tag, mut, shape), fields, dbg)) -> (
          match block_layout ctx.emission dbg mut shape with
          | Some ((n, _) as l)
            when n = size && List.length fields = n
                 && List.for_all Fun.id (List.mapi (fun k f -> not (trec_long l k) || known_int f) fields) ->
              Hashtbl.replace dummy_records v l;
              let init k = if trec_long l k then "0L" else "Long.valueOf(0L)" in
              Some (ex Obj (trec_new l ~options:(option_mask ctx.emission dbg) tag (List.init n init)))
          | _ -> None)
      | _ -> None)
  | _ -> None

and prim ctx buf ~tail (p : P.primitive) args dbg : ex =
  match p with
  | (Pmakeblock _ | Pmakearray _) when List.length args > 512 -> (
      match big_literal ctx buf p args with Some x -> x | None -> prim_ ctx buf ~tail p args dbg)
  | _ -> prim_ ctx buf ~tail p args dbg

(* An array or block literal of hundreds of elements (a generated parser's tables): its elements
   evaluated in methods of 256 each, of the variables they mention, as the outliner does; a
   method of Java is limited to 64 KB of bytecode. None if an element jumps out (Ustaticfail) or
   mentions a mutable variable. *)
and big_literal ctx buf (p : P.primitive) args =
  let state = ctx.emission in
  let fresh = fresh ctx.counter in
  let var_name = var_name ctx.counter in
  let conv = conv ctx.emission in
  let ety, jty =
    match p with
    | Pmakearray (Pfloatarray, _) -> (Dbl, "double")
    | Pmakearray (Pintarray, _) -> (Long, "long")
    | _ -> (Obj, "Object")
  in
  let rec chunks l = if List.length l <= 256 then [ l ] else List.filteri (fun i _ -> i < 256) l :: chunks (List.filteri (fun i _ -> i >= 256) l) in
  let chunks = chunks args in
  match
    List.map
      (fun c ->
        let vs, _ = arm_vars ~self:"" (Uprim (Pmakeblock (0, Immutable, None), c, Debuginfo.none)) in
        let vs = List.filter (fun v -> Hashtbl.mem ctx.vars v) vs in
        if List.exists (fun v -> Hashtbl.mem ctx.mutable_vars v) vs then raise Exit;
        (c, vs))
      chunks
  with
  | exception Exit -> None
  | chunks ->
      let methods =
        List.map
          (fun (c, vs) ->
            let name = "lit$" ^ fresh "c" in
            let c2 =
              (* returns = false: an exception is thrown from it, as from the initialisers *)
              { ctx with fparams = []; self_used = false; returns = false; ret = Obj; fparam_tys = []; in_try = 0;
                vars = Hashtbl.create 16; mutable_vars = Hashtbl.create 4; catches = Hashtbl.create 4 }
            in
            let params, actuals =
              List.split
                (List.map
                   (fun v ->
                     let n, ty = Hashtbl.find ctx.vars v in
                     let pn = var_name v in
                     bind c2 v pn ty;
                     (java_type ty ^ " " ^ pn, n))
                   vs)
            in
            let b = Body.create () in
            (match eval_args c2 b c with
             | None -> ()
             | Some xs -> Body.emit_exit b "return new %s[] {%s};\n" jty (String.concat ", " (List.map (fun x -> conv x ety) xs)));
            emit_java state.lit_methods "static %s[] %s(%s) {\n%s}\n\n" jty name (String.concat ", " params)
              (Body.render b);
            (name, actuals))
          chunks
      in
      (* from the right, as arguments are evaluated *)
      let temps =
        List.rev
          (List.map
             (fun (name, actuals) ->
               let t = fresh "t" in
               emit buf "%s[] %s = %s(%s);\n" jty t name (String.concat ", " actuals);
               t)
             (List.rev methods))
      in
      let parts = String.concat ", " temps in
      Some
        (ex Obj
           (match p with
            | Pmakearray (Pfloatarray, _) -> "new FloatBlock(Rt.catDbl(" ^ parts ^ "))"
            | Pmakearray (Pintarray, _) -> "new ArrayBlock(0, Rt.catLong(" ^ parts ^ "))"
            | Pmakearray (Pgenarray, _) -> "Rt.makeArray(Rt.catObj(" ^ parts ^ "))"
            | Pmakearray (Paddrarray, _) -> "Block.array(0, Rt.catObj(" ^ parts ^ "))"
            | Pmakeblock (tag, _, _) -> Printf.sprintf "Block.of(%d, Rt.catObj(%s))" tag parts
            | _ -> assert false))

and prim_ ctx buf ~tail (p : P.primitive) args dbg : ex =
  let state = ctx.emission in
  let fresh = fresh ctx.counter in
  let conv = conv ctx.emission in
  let mark = mark ctx.emission in
  let reorder =
    (* Inline pure operands so that multiplication can use their unwrapped forms. *)
    match p, args with
    | Pmulint, [a; b] -> Option.is_some (int_parity a) && Option.is_some (int_parity b)
    | _ -> false
  in
  let args_or_never k =
    match eval_args ~reorder ctx buf args with None -> never | Some xs -> k xs
  in
  let long xs i = conv (List.nth xs i) Long in
  let dbl xs i = conv (List.nth xs i) Dbl in
  let obj xs i = conv (List.nth xs i) Obj in
  let int_op f = args_or_never (fun xs -> ex Long (f xs)) in
  let wrapped_int e = { e = Wrap63 e; ty = Long; simple = false } in
  let wrapped_op f = args_or_never (fun xs -> wrapped_int (f xs)) in
  (* Modular arithmetic sees the same low 63 bits before and after a wrap. *)
  let modular_operand xs i =
    let x = List.nth xs i in
    match x.e with
    | Wrap63 e -> "(" ^ e ^ ")"
    | Java _ -> conv x Long
  in
  let bin_long op ~wrap =
    args_or_never (fun xs ->
        let operand = if wrap && (op = "+" || op = "-" || op = "*") then modular_operand else long in
        let e = "(" ^ operand xs 0 ^ " " ^ op ^ " " ^ operand xs 1 ^ ")" in
        if wrap then wrapped_int e else ex Long e)
  in
  let bin_dbl op = args_or_never (fun xs -> ex Dbl ("(" ^ dbl xs 0 ^ " " ^ op ^ " " ^ dbl xs 1 ^ ")")) in
  let stmt_unit s = args_or_never (fun xs -> emit buf "%s;\n" (s xs); unit_ex) in
  let mls xs i = cast "MlString" (obj xs i) in
  let idx xs i = "(int) " ^ long xs i in
  (* the index of a bounds-checked access: on the marker's line, so that the JVM's exception gets
     the access's location; Rt.ai also rejects indices that do not fit an int *)
  let checked_ix xs i =
    if fits_int ctx.ranges (List.nth args i) then "(int) (" ^ long xs i ^ ")" else "Rt.ai(" ^ long xs i ^ ")"
  in
  let cidx xs i = mark 'C' dbg ^ checked_ix xs i in
  let bbox k e =
    match k with
    | Primitive.Pint32 -> "new Int32Box(" ^ e ^ ")"
    | Pint64 -> "new Int64Box(" ^ e ^ ")"
    | Pnativeint -> "new NativeIntBox(" ^ e ^ ")"
  in
  let bunbox k e =
    match k with
    | Primitive.Pint32 -> cast "Int32Box" e ^ ".value"
    | Pint64 -> cast "Int64Box" e ^ ".value"
    | Pnativeint -> cast "NativeIntBox" e ^ ".value"
  in
  let bbin k op =
    args_or_never (fun xs ->
        ex Obj (bbox k (Printf.sprintf "(%s %s %s)" (bunbox k (obj xs 0)) op (bunbox k (obj xs 1)))))
  in
  let bshift k op =
    args_or_never (fun xs ->
        ex Obj (bbox k (Printf.sprintf "(%s %s (int) %s)" (bunbox k (obj xs 0)) op (long xs 1))))
  in
  let effect_call f =
    args_or_never (fun xs -> if tail then ex Obj (f xs) else nontail_call ctx buf (f xs))
  in
  let int_cell = function [ Uvar c ] -> Hashtbl.mem int_cells c | _ -> false in
  let unsupported what = args_or_never (fun _ ->
      Body.emit_exit buf "throw Rt.unsupported(%s);\n" (java_string what);
      never)
  in
  let args_ = args in
  match p with
  | Pread_symbol s -> ex ~simple:true Obj (symbol_ref state s)
  | Pmakeblock (tag, mut, shape) ->
      (* a typed record's layout: its declaration's (see record_sites), or else the shape's *)
      let layout = block_layout state dbg mut shape in
      let args = List.map (fun a -> Option.value (Option_fields.bare_payload a) ~default:a) args_ in
      let args_or_never k = match eval_args ctx buf args with None -> never | Some xs -> k xs in
      args_or_never (fun xs ->
          match mut, shape, xs, layout with
          | Mutable, Some [ Lambda.Pintval ], [ x ], _ when x.ty = Long || x.ty = Bool ->
              ex IntRef (Printf.sprintf "new LongRef(%d, %s)" tag (conv x Long))
          | _, _, _, Some ((n, _) as l) when List.length xs = n ->
              (* a typed record (TRec): its int fields in long fields. A value not known to be an
                 int for one of them (an Obj, or another kind than the shape's Pintval) goes
                 through R.of, which makes an ordinary block if it is not one *)
              let kinds = match shape with Some k when List.length k = n -> k | _ -> List.map (fun _ -> Lambda.Pgenval) xs in
              let direct =
                List.for_all2 (fun (k, x) _ -> (not (trec_long l k)) || x.ty = Long || x.ty = Bool)
                  (List.mapi (fun k x -> (k, x)) xs) kinds
              in
              let some = List.map (fun a -> Option_fields.bare_payload a <> None) args_ in
              if direct then
                let field k some x =
                  if trec_long l k then conv x Long
                  else if some then "TRec.bare(" ^ conv x Obj ^ ")"
                  else conv x Obj
                in
                ex Obj (trec_new l ~options:(option_mask state dbg) tag (List.mapi (fun k (some, x) -> field k some x) (List.combine some xs)))
              else
                let fields = List.map2 (fun some x -> if some then "new Block1(0, " ^ conv x Obj ^ ")" else conv x Obj) some xs in
                ex Obj (Trec_layout.of_values l tag fields)
          | _, _, [ h; t ], None when shape == int_cell_shape && h.ty = Long ->
              (* a list cell with a computed int: see infer_ints *)
              ex Obj (Printf.sprintf "new TRec.R2_1(0, %s, %s)" (conv h Long) (conv t Obj))
          | _ -> ex Obj (new_block tag (List.map (fun x -> conv x Obj) xs)))
  | Pfield (n, kind, mut) ->
      let site = if n < typed_max then record_site state dbg else None in
      let layout = site_layout site ~set:false n in
      let long_field = match layout with Some l -> trec_long l n | None -> false in
      args_or_never (fun xs ->
          match xs with
          | [ x ] when x.ty = Clo -> (
              match ctx.own_env with
              | Some (v, (cls, start, tys)) when v = (expr_text x) && n >= start && n - start < List.length tys ->
                  (* the function's own typed closure: its field, or word() of another closure *)
                  let i = n - start in
                  let ty = List.nth tys i in
                  let k = fresh "k" in
                  let other = conv (ex Obj (Printf.sprintf "%s.word(%d)" (expr_text x) n)) ty in
                  ex ty (Printf.sprintf "(%s instanceof %s %s ? %s.v%d : %s)" (expr_text x) cls k k i other)
              | _ -> ex Obj (Printf.sprintf "%s.env(%d)" (expr_text x) n))
          | [ x ] when x.ty = IntRef && n = 0 && kind = Lambda.Immediate ->
              ex Long (Printf.sprintf "Rt.getRefInt(%s)" (conv x Obj))
          | [ x ] when n = 0 && kind = Lambda.Immediate && is_long_ref_site site ->
              (* a record of one mutable int (see record_sites) *)
              ex Long (Printf.sprintf "Rt.getRefInt(%s)" (as_object (conv x Obj)))
          | [ x ] when long_field && kind = Lambda.Immediate ->
              ex Long (trec_access (Option.get layout) "gl" n [ as_object (conv x Obj) ])
          | [ x ] when layout <> None && not long_field ->
              let read = if array_field state dbg ~set:false n = None then "go" else "ga" in
              ex Obj (trec_access (Option.get layout) read n [ as_object (conv x Obj) ])
          | [ x ] when n = 0 && x.ty = Obj && layout = None && kind = Lambda.Immediate && int_cell args ->
              ex Long (Printf.sprintf "TRec.R2_1.gl0(%s)" (as_object (expr_text x)))
          | [ x ] when n = 1 && x.ty = Obj && layout = None && kind = Lambda.Pointer && int_cell args ->
              ex Obj (Printf.sprintf "TRec.R2_1.go1(%s)" (as_object (expr_text x)))
          | [ x ] when kind = Lambda.Immediate && n < 8 ->
              (* a typed record's long field, or any block's boxed field *)
              ex Long (Printf.sprintf "Rt.fi%d(%s)" n (as_object (conv x Obj)))
          | [ x ] when mut = Asttypes.Mutable && n < 8 ->
              (* a mutable field: also a typed record's *)
              ex Obj (Printf.sprintf "Rt.fm%d(%s)" n (as_object (conv x Obj)))
          | [ x ] ->
              (* usually a block; a closure when inlined code reads a free variable of a
                 closure it got from elsewhere (the type check costs what the cast would) *)
              ex Obj (field_read (as_object (conv x Obj)) n)
          | _ -> assert false)
  | Pfield_computed -> args_or_never (fun xs -> ex Obj (Printf.sprintf "Rt.field(%s, %s)" (obj xs 0) (idx xs 1)))
  | Psetfield (n, _, _) when (match args with [ _; v ] -> Raw_storage.is_raw v | _ -> false) ->
      let l = Option.get (array_field state dbg ~set:true n) in
      stmt_unit (fun xs -> trec_access l "sr" n [ as_object (obj xs 0); obj xs 1 ])
  | Psetfield (n, _, _) when (match args with [ _; v ] -> Option_fields.bare_payload v <> None | _ -> false) ->
      let site = record_site state dbg in
      let l = Option.get (site_layout site ~set:true n) in
      let args = match args with [ r; v ] -> [ r; Option.get (Option_fields.bare_payload v) ] | _ -> assert false in
      (match eval_args ctx buf args with
       | None -> never
       | Some xs ->
           emit buf "%s;\n" (trec_access l "sp" n [ as_object (obj xs 0); obj xs 1 ]);
           unit_ex)
  | Pccall { prim_name; _ } when prim_name = Option_fields.some_marker ->
      args_or_never (fun xs -> ex Obj ("Rt.some(" ^ obj xs 0 ^ ")"))
  | Pccall { prim_name; _ } when prim_name = Option_fields.bare_marker ->
      args_or_never (fun xs -> ex Obj ("new Block1(0, " ^ obj xs 0 ^ ")"))
  | Pccall { prim_name; _ } when prim_name = Option_return.payload_marker ->
      args_or_never (function [ x ] -> x | _ -> assert false)
  | Pccall { prim_name; _ } when prim_name = Option_return.none_marker -> ex ~simple:true Obj "null"
  | Pccall { prim_name; _ } when prim_name = Option_return.is_none_marker ->
      (* an unboxed payload: no branch made null *)
      args_or_never (function [ { ty = Long | Dbl | Bool; _ } ] -> ex Bool "false" | xs -> ex Bool ("(" ^ obj xs 0 ^ " == null)"))
  | Pccall { prim_name; _ } when prim_name = Raw_storage.marker -> (
      match args with
      | [ Uprim (Pfield (n, _, _), r, dbg) ] ->
          let l = Option.get (array_field state dbg ~set:false n) in
          (match eval_args ctx buf r with
           | Some [ x ] -> ex Obj (trec_access l "go" n [ as_object (conv x Obj) ])
           | _ -> never)
      | [ Uprim (Pccall _, make, dbg) ] -> (
          match eval_args ctx buf make with
          | Some [ n; x ] -> ex Obj (Printf.sprintf "%sRt.rawMake(%s, %s)" (mark 'C' dbg) (conv n Long) (conv x Obj))
          | _ -> never)
      | _ -> assert false)
  | Psetfield (n, kind, init) ->
      let site = if n < typed_max && init = Lambda.Assignment then record_site state dbg else None in
      let layout = site_layout site ~set:true n in
      let long_field = match layout with Some l -> trec_long l n | None -> false in
      let int_value v = v.ty = Long || v.ty = Bool || v.ty = Obj in
      stmt_unit (function
        | [ cell; v ] when cell.ty = IntRef && n = 0 && (v.ty = Long || v.ty = Bool) ->
            Printf.sprintf "Rt.setRefInt(%s, %s)" (conv cell Obj) (conv v Long)
        | [ x; v ] when n = 0 && kind = Lambda.Immediate && int_value v && is_long_ref_site site ->
            Printf.sprintf "Rt.setRefInt(%s, %s)" (as_object (conv x Obj)) (conv v Long)
        | [ x; v ] when long_field && kind = Lambda.Immediate && int_value v ->
            trec_access (Option.get layout) "sl" n [ as_object (conv x Obj); conv v Long ]
        | [ x; v ] when layout <> None && not long_field ->
            trec_access (Option.get layout) "so" n [ as_object (conv x Obj); conv v Obj ]
        | [ x; v ] when kind = Lambda.Immediate && n < 8 && (v.ty = Long || v.ty = Bool || v.ty = Obj) ->
            Printf.sprintf "Rt.seti%d(%s, %s)" n (as_object (conv x Obj)) (conv v Long)
        | xs when init = Lambda.Assignment && n < 8 -> Printf.sprintf "Rt.setm%d(%s, %s)" n (obj xs 0) (obj xs 1)
        | xs -> field_write (obj xs 0) n (obj xs 1))
  | Psetfield_computed _ when (match args with [ _; Uconst (Uconst_int 1); _ ] -> true | _ -> false) ->
      stmt_unit (fun xs -> Printf.sprintf "Rt.setTail(%s, %s)" (obj xs 0) (obj xs 2))
  | Psetfield_computed _ ->
      stmt_unit (fun xs -> Printf.sprintf "Rt.setField(%s, %s, %s)" (obj xs 0) (idx xs 1) (obj xs 2))
  | Pfloatfield n when n < 8 -> args_or_never (fun xs -> ex Dbl (Printf.sprintf "Rt.ff%d(%s)" n (obj xs 0)))
  | Psetfloatfield (n, _) when n < 8 -> stmt_unit (fun xs -> Printf.sprintf "Rt.setff%d(%s, %s)" n (obj xs 0) (dbl xs 1))
  | Pfloatfield n -> args_or_never (fun xs -> ex Dbl (Printf.sprintf "%s.values[%d]" (cast "FloatBlock" (obj xs 0)) n))
  | Psetfloatfield (n, _) ->
      stmt_unit (fun xs -> Printf.sprintf "%s.values[%d] = %s" (cast "FloatBlock" (obj xs 0)) n (dbl xs 1))
  | Pduprecord _ -> args_or_never (fun xs -> ex Obj ("Rt.dupRecord(" ^ obj xs 0 ^ ")"))
  | Pccall d when (d.Primitive.prim_name = "caml_make_vect" || d.prim_name = "caml_array_make")
                    && List.length args = 2 && Option.is_some (array_site ~load:(fun () -> load_other_sites state) dbg) ->
      let make, length =
        match Option.get (array_site dbg) with
        | Flags -> ("makeFlags", obj)
        | Pointers -> ("makePointers", long)
        | Polymorphic -> ("makeGeneric", long)
      in
      args_or_never (fun xs -> ex Obj (Printf.sprintf "%sRt.%s(%s, %s)" (mark 'C' dbg) make (length xs 0) (obj xs 1)))
  | Pccall { Primitive.prim_name = "caml_update_dummy"; _ }
    when (match args with [ Uvar r; Uprim (Pmakeblock _, _, _) ] -> Hashtbl.mem dummy_records r | _ -> false) -> (
      match args with
      | [ Uvar r; Uprim (_, fields, _) ] -> (
          let l = Hashtbl.find dummy_records r in
          let r = conv (expr ctx buf ~tail:false (Uvar r)) Obj in
          match eval_args ctx buf fields with
          | None -> never
          | Some xs ->
              List.iteri
                (fun k x ->
                  let long = trec_long l k in
                  emit buf "%s;\n"
                    (trec_access l (if long then "sl" else "so") k [ as_object r; conv x (if long then Long else Obj) ]))
                xs;
              unit_ex)
      | _ -> assert false)
  | Pccall d when d.Primitive.prim_name = "caml_hash" && List.length args = 4 ->
      int_op (fun xs ->
          Printf.sprintf "%sorg.ocaml4j.core.prims.HashPrims.hashLong(%s, %s, %s, %s)"
            (mark 'C' dbg) (long xs 0) (long xs 1) (long xs 2) (obj xs 3))
  | Pccall d when d.Primitive.prim_name = "caml_atomic_exchange_field" && List.length args = 3 ->
      args_or_never (fun xs -> ex Obj (Printf.sprintf "Rt.atomicExchange(%s, %s, %s)" (obj xs 0) (long xs 1) (obj xs 2)))
  | Pccall d when d.Primitive.prim_name = "caml_atomic_cas_field" && List.length args = 4 ->
      args_or_never (fun xs ->
          ex Bool (Printf.sprintf "Rt.atomicCas(%s, %s, %s, %s)" (obj xs 0) (long xs 1) (obj xs 2) (obj xs 3)))
  | Pccall d when d.Primitive.prim_name = "caml_atomic_fetch_add_field" && List.length args = 3 ->
      int_op (fun xs -> Printf.sprintf "Rt.atomicFetchAdd(%s, %s, %s)" (obj xs 0) (long xs 1) (long xs 2))
  | Pccall d when Hashtbl.mem math_prims d.Primitive.prim_name && List.length args = snd (Hashtbl.find math_prims d.Primitive.prim_name) ->
      (* the float primitives core implements as one Math call: on unboxed doubles *)
      args_or_never (fun xs ->
          let m, _ = Hashtbl.find math_prims d.Primitive.prim_name in
          ex Dbl ("Math." ^ m ^ "(" ^ String.concat ", " (List.map (fun x -> conv x Dbl) xs) ^ ")"))
  | Pccall d ->
      args_or_never (fun xs ->
          let args = List.map (fun x -> conv x Obj) xs in
          match Hashtbl.find_opt state.direct_prims d.Primitive.prim_name with
          | Some (meth, rt, arity) when arity = List.length xs ->
              ex Obj (mark 'C' dbg ^ meth ^ "(" ^ String.concat ", " ((if rt then [ "Rt.rt" ] else []) @ args) ^ ")")
          | _ when starts_with ~prefix:"jvm:" d.Primitive.prim_name ->
              (* a typed binding's Java member: through its handle, not the primitive table *)
              let f = java_member state d.Primitive.prim_name (List.length xs) in
              ex Obj (mark 'C' dbg ^ f ^ "(" ^ String.concat ", " args ^ ")")
          | _ ->
          let f = prim_field state d.Primitive.prim_name in
          ex Obj
            (Printf.sprintf "%s%s.call(new Object[] {%s})" (mark 'C' dbg) f
               (String.concat ", " (List.map (fun x -> conv x Obj) xs))))
  | Praise k ->
      args_or_never (fun xs ->
          (match k with
           | Lambda.Raise_notrace -> Body.emit_exit buf "%s" (raise_stmt ctx (Printf.sprintf "Rt.raiseNotrace(%s)" (obj xs 0)))
           | Raise_regular -> Body.emit_exit buf "%s" (raise_stmt ctx (Printf.sprintf "%sRt.raise(%s)" (mark 'R' dbg) (obj xs 0)))
           | Raise_reraise -> Body.emit_exit buf "%s" (raise_stmt ctx (Printf.sprintf "%sRt.reraise(%s)" (mark 'R' dbg) (obj xs 0))));
          never)
  | Psequand | Psequor -> (
      let is_and = p = Psequand in
      match args with
      | [ a; b ] -> (
          match cond ctx buf a with
          | `Never -> never
          | `Const v when v <> is_and -> ex ~simple:true Bool (if v then "true" else "false")
          | `Const _ -> (
              match cond ctx buf b with
              | `Never -> never
              | `Const v -> ex ~simple:true Bool (if v then "true" else "false")
              | `Cond cb -> ex Bool cb)
          | `Cond ca -> (
              let bbuf, cb = with_buf (fun bf -> cond ctx bf b) in
              match cb with
              | `Cond cb when Body.length bbuf = 0 ->
                  ex Bool (Printf.sprintf "(%s %s %s)" ca (if is_and then "&&" else "||") cb)
              | _ ->
                  let t = fresh "b" in
                  emit buf "boolean %s = %s;\n" t ca;
                  Body.open_group buf "if (%s%s) {\n" (if is_and then "" else "!") t;
                  Body.append buf bbuf;
                  (match cb with
                   | `Cond cb -> emit buf "%s = %s;\n" t cb
                   | `Const v -> emit buf "%s = %b;\n" t v
                   | `Never -> ());
                  Body.close_group buf;
                  ex ~simple:true Bool t))
      | _ -> assert false)
  | Pnot -> (
      match args with
      | [ a ] -> (
          match cond ctx buf a with
          | `Never -> never
          | `Const v -> ex ~simple:true Bool (if v then "false" else "true")
          | `Cond c -> ex Bool ("!" ^ c))
      | _ -> assert false)
  | Pnegint when Option.is_some (range ctx.ranges (Uprim (p, args, dbg))) ->
      int_op (fun xs -> "(-(" ^ long xs 0 ^ "))")
  | Pnegint -> wrapped_op (fun xs -> "-" ^ modular_operand xs 0)
  | Paddint -> bin_long "+" ~wrap:(Option.is_none (range ctx.ranges (Uprim (p, args, dbg))))
  | Psubint -> bin_long "-" ~wrap:(Option.is_none (range ctx.ranges (Uprim (p, args, dbg))))
  | Pmulint -> bin_long "*" ~wrap:(Option.is_none (range ctx.ranges (Uprim (p, args, dbg))))
  | Pdivint _ when (match args with [a; Uconst (Uconst_int 2)] -> even_int a | _ -> false) ->
      (* Arithmetic right shift rounds down, which agrees with division for even inputs. *)
      int_op (fun xs -> "(" ^ long xs 0 ^ " >> 1)")
  (* by a nonzero constant: Java's division (truncating, as OCaml's) without the zero check *)
  | Pdivint Safe when (match args with [ _; Uconst (Uconst_int c) ] -> c <> 0 | _ -> false) ->
      (* only min_int / -1 leaves the 63-bit range *)
      bin_long "/" ~wrap:(match args with [ _; Uconst (Uconst_int -1) ] -> true | _ -> false)
  | Pmodint Safe when (match args with [ _; Uconst (Uconst_int c) ] -> c <> 0 | _ -> false) ->
      bin_long "%" ~wrap:false
  | Pdivint Safe -> wrapped_op (fun xs -> Printf.sprintf "%sRt.div(%s, %s)" (mark 'R' dbg) (long xs 0) (long xs 1))
  | Pmodint Safe -> int_op (fun xs -> Printf.sprintf "%sRt.mod(%s, %s)" (mark 'R' dbg) (long xs 0) (long xs 1))
  | Pdivint Unsafe -> bin_long "/" ~wrap:true
  | Pmodint Unsafe -> bin_long "%" ~wrap:false
  | Pandint -> bin_long "&" ~wrap:false
  | Porint -> bin_long "|" ~wrap:false
  | Pxorint -> bin_long "^" ~wrap:false
  | Plslint -> bin_long "<<" ~wrap:true
  | Pasrint -> bin_long ">>" ~wrap:false
  | Plsrint -> int_op (fun xs -> Printf.sprintf "Rt.lsr(%s, %s)" (long xs 0) (long xs 1))
  | Pintcomp c -> (
      match args with
      | [ Uprim (Pccall d, ([ _; _ ] as operands), loc); Uconst (Uconst_int 0) ]
      | [ Uconst (Uconst_int 0); Uprim (Pccall d, ([ _; _ ] as operands), loc) ]
        when (c = Ceq || c = Cne) && d.Primitive.prim_name = "caml_compare" -> (
          match eval_args ctx buf operands with
          | None -> never
          | Some xs ->
              let call = Printf.sprintf "%sorg.ocaml4j.core.prims.ComparePrims.sameTotal(%s, %s)"
                  (mark 'C' loc) (obj xs 0) (obj xs 1) in
              ex Bool (if c = Ceq then call else "!(" ^ call ^ ")"))
      | _ ->
          args_or_never (fun xs ->
            let both_long = List.for_all (fun x -> x.ty = Long || x.ty = Bool) xs in
            match c with
            | (Ceq | Cne) when not both_long ->
                (* physical equality (also of ints: Clambda has no other); against an int known
                   unboxed, a test of the other side's box *)
                let e =
                  match xs with
                  | [ a; b ] when a.ty = Long || b.ty = Long ->
                      let o, l = if a.ty = Long then (b, a) else (a, b) in
                      let v = fresh "l" in
                      Printf.sprintf "(%s instanceof Long %s && %s.longValue() == %s)" (as_object (conv o Obj)) v v (conv l Long)
                  | _ -> Printf.sprintf "Rt.eq(%s, %s)" (obj xs 0) (obj xs 1)
                in
                ex Bool (if c = Ceq then e else "!" ^ e)
            | _ ->
                let op =
                  match c with
                  | Ceq -> "==" | Cne -> "!=" | Clt -> "<" | Cgt -> ">" | Cle -> "<=" | Cge -> ">="
                in
                ex Bool (Printf.sprintf "(%s %s %s)" (long xs 0) op (long xs 1))))
  | Pcompare_ints -> int_op (fun xs -> Printf.sprintf "((long) Long.compare(%s, %s))" (long xs 0) (long xs 1))
  | Pcompare_floats -> int_op (fun xs -> Printf.sprintf "Rt.compareFloats(%s, %s)" (dbl xs 0) (dbl xs 1))
  | Poffsetint n ->
      args_or_never (fun xs ->
          let sum = Printf.sprintf "%s + %dL" (long xs 0) n in
          if Option.is_some (range ctx.ranges (Uprim (p, args, dbg))) then ex Long ("(" ^ sum ^ ")") else wrapped_int sum)
  | Poffsetref n ->
      stmt_unit (fun xs -> Printf.sprintf "Rt.offsetRef(%s, %dL)" (obj xs 0) n)
  | Pintoffloat -> wrapped_op (fun xs -> "(long) " ^ dbl xs 0)
  | Pfloatofint -> args_or_never (fun xs -> ex Dbl ("((double) " ^ long xs 0 ^ ")"))
  | Pnegfloat -> args_or_never (fun xs -> ex Dbl ("(-" ^ dbl xs 0 ^ ")"))
  | Pabsfloat -> args_or_never (fun xs -> ex Dbl ("Math.abs(" ^ dbl xs 0 ^ ")"))
  | Paddfloat -> bin_dbl "+"
  | Psubfloat -> bin_dbl "-"
  | Pmulfloat -> bin_dbl "*"
  | Pdivfloat -> bin_dbl "/"
  | Pfloatcomp c ->
      args_or_never (fun xs ->
          let a = dbl xs 0 and b = dbl xs 1 in
          let pos op = Printf.sprintf "(%s %s %s)" a op b in
          let neg op = Printf.sprintf "!(%s %s %s)" a op b in
          ex Bool
            (match c with
             | CFeq -> pos "==" | CFneq -> pos "!=" | CFlt -> pos "<" | CFnlt -> neg "<"
             | CFgt -> pos ">" | CFngt -> neg ">" | CFle -> pos "<=" | CFnle -> neg "<="
             | CFge -> pos ">=" | CFnge -> neg ">="))
  | Pstringlength | Pbyteslength -> int_op (fun xs -> "((long) " ^ mls xs 0 ^ ".bytes.length)")
  | Pstringrefu | Pbytesrefu ->
      int_op (fun xs -> Printf.sprintf "((long) (%s.bytes[%s] & 0xFF))" (mls xs 0) (idx xs 1))
  | Pstringrefs | Pbytesrefs ->
      int_op (fun xs -> Printf.sprintf "((long) (%s.bytes[%s] & 0xFF))" (mls xs 0) (cidx xs 1))
  | Pbytessetu ->
      stmt_unit (fun xs -> Printf.sprintf "%s.bytes[%s] = (byte) %s" (mls xs 0) (idx xs 1) (long xs 2))
  | Pbytessets ->
      stmt_unit (fun xs -> Printf.sprintf "%s.bytes[%s] = (byte) %s" (mls xs 0) (cidx xs 1) (long xs 2))
  | Pmakearray (kind, _) ->
      args_or_never (fun xs ->
          match kind with
          | Pfloatarray when List.length xs >= 1 && List.length xs <= 8 && is_float_record_site dbg ->
              (* a float record (see float_record_locs) *)
              ex Obj (Printf.sprintf "new FRec%d(%s)" (List.length xs) (String.concat ", " (List.map (fun x -> conv x Dbl) xs)))
          | Pfloatarray ->
              ex Obj ("new FloatBlock(new double[] {" ^ String.concat ", " (List.map (fun x -> conv x Dbl) xs) ^ "})")
          | Pgenarray ->
              ex Obj ("Rt.makeArray(new Object[] {" ^ String.concat ", " (List.map (fun x -> conv x Obj) xs) ^ "})")
          | Pintarray ->
              (* over a long[] (see ArrayBlock) *)
              ex Obj ("new ArrayBlock(0, new long[] {" ^ String.concat ", " (List.map (fun x -> conv x Long) xs) ^ "})")
          | Paddrarray ->
              ex Obj ("Block.array(0, new Object[] {" ^ String.concat ", " (List.map (fun x -> conv x Obj) xs) ^ "})"))
  | Pduparray _ -> args_or_never (fun xs -> ex Obj ("Rt.dupArray(" ^ obj xs 0 ^ ")"))
  | Parraylength kind ->
      int_op (fun xs ->
          match kind with
          | Paddrarray | Pintarray -> "Rt.alen(" ^ obj xs 0 ^ ")"
          | Pgenarray | Pfloatarray -> "Rt.arrayLength(" ^ obj xs 0 ^ ")")
  | Parrayrefu kind | Parrayrefs kind ->
      let idx = match p with Parrayrefs _ -> cidx | _ -> idx in
      args_or_never (fun xs ->
          match kind with
          | Pintarray when Raw_storage.is_raw (List.hd args) && Hashtbl.mem int_reads dbg ->
              (* a polymorphic buffer's element, read as an int (infer_ints) *)
              let mk, ix = match p with Parrayrefs _ -> (mark 'C' dbg, checked_ix xs 1) | _ -> ("", long xs 1) in
              ex Long (Printf.sprintf "((Long) %sRt.arrayGet(%s, %s)).longValue()" mk (obj xs 0) ix)
          | Paddrarray | Pintarray ->
              (* checked: the call on the marker's line (its exception is the access's) *)
              let mk, ix = match p with Parrayrefs _ -> (mark 'C' dbg, checked_ix xs 1) | _ -> ("", idx xs 1) in
              if kind = Pintarray then
                let get, _ = int_array_access dbg in
                ex Long (Printf.sprintf "%sRt.%s(%s, %s)" mk get (obj xs 0) ix)
              else ex Obj (Printf.sprintf "%sRt.aget(%s, %s)" mk (obj xs 0) ix)
          | Pfloatarray -> ex Dbl (Printf.sprintf "Rt.faget(%s, %s)" (cast "FloatBlock" (obj xs 0)) (idx xs 1))
          | Pgenarray ->
              (* checked: an index that may not fit an int goes through Rt.ai, as above *)
              let mk, ix = match p with Parrayrefs _ -> (mark 'C' dbg, checked_ix xs 1) | _ -> ("", long xs 1) in
              ex Obj (Printf.sprintf "%sRt.arrayGet(%s, %s)" mk (obj xs 0) ix))
  | Parraysetu kind | Parraysets kind ->
      let idx = match p with Parraysets _ -> cidx | _ -> idx in
      stmt_unit (fun xs ->
          match kind with
          | Paddrarray | Pintarray ->
              let mk, ix = match p with Parraysets _ -> (mark 'C' dbg, checked_ix xs 1) | _ -> ("", idx xs 1) in
              if kind = Pintarray then
                let _, set = int_array_access dbg in
                Printf.sprintf "%sRt.%s(%s, %s, %s)" mk set (obj xs 0) ix (long xs 2)
              else Printf.sprintf "%sRt.aset(%s, %s, %s)" mk (obj xs 0) ix (obj xs 2)
          | Pfloatarray -> Printf.sprintf "Rt.faset(%s, %s, %s)" (cast "FloatBlock" (obj xs 0)) (idx xs 1) (dbl xs 2)
          | Pgenarray ->
              let mk, ix = match p with Parraysets _ -> (mark 'C' dbg, checked_ix xs 1) | _ -> ("", long xs 1) in
              Printf.sprintf "%sRt.arraySet(%s, %s, %s)" mk (obj xs 0) ix (obj xs 2))
  | Pisint -> args_or_never (fun xs -> ex Bool ("(" ^ obj xs 0 ^ " instanceof Long)"))
  | Pisout -> args_or_never (fun xs -> ex Bool (Printf.sprintf "Rt.isout(%s, %s)" (long xs 0) (long xs 1)))
  (* atomics: (block, field), Atomic.t's field being 0 (OCaml 5.4+ atomic record fields) *)
  | Patomic_load -> args_or_never (fun xs -> ex Obj (Printf.sprintf "Rt.atomicLoad(%s, %s)" (obj xs 0) (long xs 1)))
  | Ppoll -> stmt_unit (fun _ -> "Rt.poll()")
  | Pmakelazyblock tag -> args_or_never (fun xs -> ex Obj (new_block (Lambda.tag_of_lazy_tag tag) [ conv (List.hd xs) Obj ]))
  | Popaque -> args_or_never (fun xs -> List.hd xs)
  | Pdls_get -> ex Obj (prim_field state "caml_domain_dls_get" ^ ".call(new Object[] {0L})")
  (* boxed integers: the runtime's boxes, unboxed to Java int (Int32) or long for each operation *)
  | Pbintofint k -> args_or_never (fun xs -> ex Obj (bbox k (if k = Pint32 then "(int) " ^ long xs 0 else long xs 0)))
  | Pintofbint k -> wrapped_op (fun xs -> "(long) " ^ bunbox k (obj xs 0))
  | Pcvtbint (src, dst) ->
      args_or_never (fun xs ->
          let v = bunbox src (obj xs 0) in
          ex Obj (bbox dst (if dst = Pint32 then "(int) " ^ v else "(long) " ^ v)))
  | Pnegbint k -> args_or_never (fun xs -> ex Obj (bbox k ("-" ^ bunbox k (obj xs 0))))
  | Paddbint k -> bbin k "+"
  | Psubbint k -> bbin k "-"
  | Pmulbint k -> bbin k "*"
  | Pdivbint { size = k; _ } -> bbin k "/"
  | Pmodbint { size = k; _ } -> bbin k "%"
  | Pandbint k -> bbin k "&"
  | Porbint k -> bbin k "|"
  | Pxorbint k -> bbin k "^"
  | Plslbint k -> bshift k "<<"
  | Plsrbint k -> bshift k ">>>"
  | Pasrbint k -> bshift k ">>"
  | Pbintcomp (k, c) ->
      args_or_never (fun xs ->
          let op = match c with Ceq -> "==" | Cne -> "!=" | Clt -> "<" | Cgt -> ">" | Cle -> "<=" | Cge -> ">=" in
          ex Bool (Printf.sprintf "(%s %s %s)" (bunbox k (obj xs 0)) op (bunbox k (obj xs 1))))
  | Pcompare_bints k ->
      int_op (fun xs ->
          Printf.sprintf "((long) %s.compare(%s, %s))" (if k = Pint32 then "Integer" else "Long")
            (bunbox k (obj xs 0)) (bunbox k (obj xs 1)))
  | Pbbswap k ->
      args_or_never (fun xs ->
          ex Obj (bbox k (Printf.sprintf "%s.reverseBytes(%s)" (if k = Pint32 then "Integer" else "Long") (bunbox k (obj xs 0)))))
  | Pbswap16 -> int_op (fun xs -> let a = long xs 0 in Printf.sprintf "(((%s & 0xFFL) << 8) | ((%s >> 8) & 0xFFL))" a a)
  (* bigarrays: the runtime's generic primitives for now *)
  | Pbigarrayref (_, n, _, _) ->
      args_or_never (fun xs ->
          ex Obj (Printf.sprintf "%s.call(new Object[] {%s})" (prim_field state (Printf.sprintf "caml_ba_get_%d" n))
                    (String.concat ", " (List.map (fun x -> conv x Obj) xs))))
  | Pbigarrayset (_, n, _, _) ->
      args_or_never (fun xs ->
          ex Obj (Printf.sprintf "%s.call(new Object[] {%s})" (prim_field state (Printf.sprintf "caml_ba_set_%d" n))
                    (String.concat ", " (List.map (fun x -> conv x Obj) xs))))
  | Pbigarraydim n ->
      args_or_never (fun xs ->
          ex Obj (Printf.sprintf "%s.call(new Object[] {%s})" (prim_field state (Printf.sprintf "caml_ba_dim_%d" n)) (obj xs 0)))
  (* bigstring loads and stores: the runtime's primitives (they check bounds either way) *)
  | Pbigstring_load (size, _) ->
      let n = match size with Sixteen -> 16 | Thirty_two -> 32 | Sixty_four -> 64 in
      args_or_never (fun xs ->
          ex Obj
            (Printf.sprintf "%s%s.call(new Object[] {%s, %s})" (mark 'C' dbg)
               (prim_field state (Printf.sprintf "caml_ba_uint8_get%d" n)) (obj xs 0) (obj xs 1)))
  | Pbigstring_set (size, _) ->
      let n = match size with Sixteen -> 16 | Thirty_two -> 32 | Sixty_four -> 64 in
      args_or_never (fun xs ->
          ex Obj
            (Printf.sprintf "%s%s.call(new Object[] {%s, %s, %s})" (mark 'C' dbg)
               (prim_field state (Printf.sprintf "caml_ba_uint8_set%d" n)) (obj xs 0) (obj xs 1) (obj xs 2)))
  (* 16/32/64-bit little-endian loads and stores (ocamlopt's amd64 byte order) *)
  | Pstring_load (size, _) | Pbytes_load (size, _) ->
      args_or_never (fun xs ->
          let b = mls xs 0 ^ ".bytes" and i = idx xs 1 in
          match size with
          | Sixteen -> ex Long (Printf.sprintf "Rt.load16(%s, %s)" b i)
          | Thirty_two -> ex Obj (Printf.sprintf "new Int32Box(Rt.load32(%s, %s))" b i)
          | Sixty_four -> ex Obj (Printf.sprintf "new Int64Box(Rt.load64(%s, %s))" b i))
  | Pbytes_set (size, _) ->
      stmt_unit (fun xs ->
          let b = mls xs 0 ^ ".bytes" and i = idx xs 1 in
          match size with
          | Sixteen -> Printf.sprintf "Rt.store16(%s, %s, %s)" b i (long xs 2)
          | Thirty_two -> Printf.sprintf "Rt.store32(%s, %s, %s.value)" b i (cast "Int32Box" (obj xs 2))
          | Sixty_four -> Printf.sprintf "Rt.store64(%s, %s, %s.value)" b i (cast "Int64Box" (obj xs 2)))
  | Pint_as_pointer -> unsupported "Pint_as_pointer"
  (* effects: fibers on JVM continuations (core's compiled/Effects) *)
  (* they call OCaml code (handlers, the resumed computation): call sites, tail or not *)
  | Prunstack -> effect_call (fun xs -> Printf.sprintf "Effects.runstack(%s, %s, %s)" (obj xs 0) (obj xs 1) (obj xs 2))
  | Pperform -> effect_call (fun xs -> Printf.sprintf "%sEffects.perform(%s)" (mark 'C' dbg) (obj xs 0))
  | Presume ->
      effect_call (fun xs -> Printf.sprintf "Effects.resume(%s, %s, %s, %s)" (obj xs 0) (obj xs 1) (obj xs 2) (obj xs 3))
  | Preperform -> effect_call (fun xs -> Printf.sprintf "Effects.reperform(%s, %s, %s)" (obj xs 0) (obj xs 1) (obj xs 2))

(* A branch of a conditional: outlined in a function too large for one method (outliner) *)
and arm ctx buf ~tail u =
  match ctx.outline with
  | Some f when tail && ctx.returns && ctx.in_try = 0 -> (
      match f ctx buf u with Some x -> x | None -> expr ctx buf ~tail u)
  | _ -> expr ctx buf ~tail u

and switch ctx buf ~tail arg sw =
  let fresh = fresh ctx.counter in
  let conv = conv ctx.emission in
  let x = expr ctx buf ~tail:false arg in
  if x.ty = Never then never
  else begin
    let x = spill ctx buf x in
    (* compile each action once; group the indices that share it *)
    let compile_actions index actions =
      let n = Array.length actions in
      let groups = Array.make n [] in
      Array.iteri (fun i a -> groups.(a) <- i :: groups.(a)) index;
      List.filter_map
        (fun a ->
          if groups.(a) = [] then None
          else
            let b, r = with_buf (fun b -> arm ctx b ~tail actions.(a)) in
            Some (List.rev groups.(a), b, r))
        (List.init n Fun.id)
    in
    let consts = compile_actions sw.us_index_consts sw.us_actions_consts in
    let blocks = compile_actions sw.us_index_blocks sw.us_actions_blocks in
    let ty = join_arms ctx ~tail (List.map (fun (_, _, (r : ex)) -> r.ty) (consts @ blocks)) in
    let r = local_name ty (fresh "r") in
    if ty <> Never then declare buf ty r (Some (default_value ty));
    let emit_switch scrutinee groups =
      Body.open_group buf "switch (%s) {\n" scrutinee;
      (* the action of the most indices is the default (a type with hundreds of constructors
         would otherwise list them all in each switch) *)
      let largest =
        List.fold_left (fun m (idxs, _, _) -> max m (List.length idxs)) 0 groups
      in
      let default, others = List.partition (fun (idxs, _, _) -> List.length idxs = largest) groups in
      let default, others = match default with d :: rest -> ([ d ], rest @ others) | [] -> ([], others) in
      let others = List.sort (fun (a, _, _) (b, _, _) -> compare a b) others in
      let arm labels (b, (rx : ex)) =
        labels ();
        Body.open_group buf "{\n";
        Body.append buf b;
        if rx.ty <> Never then begin
          emit buf "%s = %s;\n" r (conv_arm ctx ~tail rx ty);
          Body.emit_exit buf "break;\n"
        end;
        Body.close_group ~falls_through:false buf
      in
      List.iter (fun (idxs, b, rx) -> arm (fun () -> List.iter (fun i -> Body.emit_pure buf "case %d:\n" i) idxs) (b, rx)) others;
      List.iter (fun (_, b, rx) -> arm (fun () -> Body.emit_pure buf "default:\n") (b, rx)) default;
      Body.close_group ~falls_through:(ty <> Never) buf
    in
    let on_int () = emit_switch ("(int) " ^ conv x Long) consts in
    let on_tag () = emit_switch (cast "Block" (conv x Obj) ^ ".tag") blocks in
    (match (consts, blocks) with
     | [], [] -> Body.emit_exit buf "throw Rt.unsupported(\"empty switch\");\n"
     | _, [] -> on_int ()
     | [], _ -> on_tag ()
     | _ ->
         Body.open_group buf "if (%s instanceof Long) {\n" (conv x Obj);
         on_int ();
         Body.next_arm buf "} else {\n";
         on_tag ();
         Body.close_group ~falls_through:(ty <> Never) buf);
    if ty = Never then never else ex ~simple:true ty r
  end

and stringswitch ctx buf ~tail arg cases default =
  let fresh = fresh ctx.counter in
  let conv = conv ctx.emission in
  let x = expr ctx buf ~tail:false arg in
  if x.ty = Never then never
  else begin
    let x = spill ctx buf { x with e = Java (conv x Obj); ty = Obj } in
    let compiled = List.map (fun (s, a) -> (Some s, with_buf (fun b -> arm ctx b ~tail a))) cases in
    let compiled =
      match default with
      | Some d -> compiled @ [ (None, with_buf (fun b -> arm ctx b ~tail d)) ]
      | None -> (
          (* exhaustive: the last case is the else branch *)
          match List.rev compiled with
          | (_, last) :: rest -> List.rev rest @ [ (None, last) ]
          | [] -> [])
    in
    let ty = List.fold_left (fun t (_, (_, (r : ex))) -> join t r.ty) Never compiled in
    let r = local_name ty (fresh "r") in
    if ty <> Never then declare buf ty r (Some (default_value ty));
    List.iteri
      (fun i (s, (b, (rx : ex))) ->
        let test = match s with
          | Some s -> Printf.sprintf "if (Rt.strEq(%s, %s)) " (expr_text x) (java_string s)
          | None -> ""
        in
        if i = 0 then Body.open_group buf "%s{\n" test
        else Body.next_arm buf "} else %s{\n" test;
        Body.append buf b;
        if rx.ty <> Never then emit buf "%s = %s;\n" r (conv rx ty))
      compiled;
    if compiled <> [] then Body.close_group ~falls_through:(ty <> Never) buf;
    if ty = Never then never else ex ~simple:true ty r
  end

(* ------------------------------------------------------------------ functions *)

(* Whether the function takes its closure: Closure appends env to the parameters unless the
   function is closed (f.env is set either way). *)
let takes_env (f : ufunction) = List.length f.params > abs f.arity

(* The elements of a body's spine: statements and lets, then the last expression. *)
(* A function body as a list of statements and lets, and its last expression. The definition of
   a let is flattened into the spine (Clambda's variables are unique, so this does not capture):
   [let x = (a; b) in c] is [a; let x = b in c], and [let x = (let y = d in e) in c] is
   [let y = d in let x = e in c], and statements likewise ((a; b); c and (let y = d in e); c),
   as in a functor body: [<its tests>; <its structure>]. *)
let spine_of u =
  let rec go u acc =
    match u with
    | Usequence (Usequence (a, b), c) -> go (Usequence (a, Usequence (b, c))) acc
    | Usequence (Ulet (mut, kind, vp, d, e), c) -> go (Ulet (mut, kind, vp, d, Usequence (e, c))) acc
    | Usequence (a, b) -> go b (`Stmt a :: acc)
    | Ulet (mut, kind, vp, Usequence (a, b), body) -> go (Ulet (mut, kind, vp, b, body)) (`Stmt a :: acc)
    | Ulet (mut, kind, vp, Ulet (m2, k2, vp2, d2, b2), body) ->
        go (Ulet (m2, k2, vp2, d2, Ulet (mut, kind, vp, b2, body))) acc
    | Ulet (mut, kind, vp, def, body) -> go body (`Let (mut, kind, vp, def) :: acc)
    | last -> (List.rev acc, last)
  in
  go u []

(* The JVM frame shared by split helpers outlives any of their individual
   method bodies. Find each stored variable's last spine element before
   assigning it a slot. Treat loops, handlers and closure captures as uses
   of the whole element, whose normal exit is the first safe clear point. *)
let spine_releases elements tail =
  let last_use = Hashtbl.create 32 in
  let note i u =
    let vars, _ = arm_vars ~check_exits:false ~self:"" u in
    List.iter (fun v -> Hashtbl.replace last_use v i) vars
  in
  List.iteri (fun i -> function `Stmt u | `Let (_, _, _, u) -> note i u) elements;
  let count = List.length elements in
  Option.iter (note count) tail;
  let releases = Array.make count [] in
  List.iteri
    (fun i -> function
      | `Stmt _ -> ()
      | `Let (_, _, vp, _) ->
          let v = VP.var vp in
          let last = max i (Option.value (Hashtbl.find_opt last_use v) ~default:i) in
          if last < count then releases.(last) <- v :: releases.(last))
    elements;
  releases

let frame_slot slots =
  let i = !slots in
  incr slots;
  Printf.sprintf "fr$[%d]" i

let clear_frame_slots ctx buf releases =
  List.iter
    (fun v -> let name, _ = Hashtbl.find ctx.vars v in Body.emit_pure buf "%s = null;\n" name)
    releases

(* A typed closure's class (see typed_clos): its free variables as fields, and ocamlopt's words
   (code pointer, closure info, the free variables) for generic code (Obj, marshal, hash). *)
let typed_clo_class out (cls, start, tys) =
  let fields = List.mapi (fun i t -> (i, t)) tys in
  emit_java out "public static final class %s extends Clo {\n" cls;
  List.iter (fun (i, t) -> emit_java out "public %s v%d;\n" (java_type t) i) fields;
  emit_java out "public %s(Code c%s) {\nsuper(c);\n%s}\n" cls
    (String.concat "" (List.map (fun (i, t) -> Printf.sprintf ", %s v%d" (java_type t) i) fields))
    (String.concat "" (List.map (fun (i, _) -> Printf.sprintf "this.v%d = v%d;\n" i i) fields));
  emit_java out "@Override public int words() { return %d; }\n" (start + List.length tys);
  let box i = function
    | Long -> Printf.sprintf "Long.valueOf(v%d)" i
    | Dbl -> Printf.sprintf "Double.valueOf(v%d)" i
    | _ -> Printf.sprintf "v%d" i
  in
  let unbox = function
    | Long -> "((Long) v).longValue()"
    | Dbl -> "((Double) v).doubleValue()"
    | _ -> "v"
  in
  emit_java out "@Override public Object word(int i) {\nswitch (i) {\ncase 0: return code;\n";
  List.iter (fun (i, t) -> emit_java out "case %d: return %s;\n" (start + i) (box i t)) fields;
  emit_java out "default: return null;\n}\n}\n";
  emit_java out "@Override public void setWord(int i, Object v) {\nswitch (i) {\n";
  List.iter (fun (i, t) -> emit_java out "case %d: v%d = %s; break;\n" (start + i) i (unbox t)) fields;
  emit_java out "default: break;\n}\n}\n}\n\n"

(* How a class, generated as Java text, becomes class files. [Direct]: by Jvm_java, in this
   process. [Java]: the text is written for javac, the reference Direct is tested against. *)
type emitter = Direct | Java
let emitter = ref (match Sys.getenv_opt "OCAMLJ_EMITTER" with
  | None | Some "" | Some "direct" -> Direct
  | Some "java" -> Java
  | Some s -> failwith ("Unknown OCAMLJ_EMITTER: " ^ s))

(* Written under a temporary name and renamed: the project tool runs several ocamljc processes in
   one output directory, and units in different ones can write the same record layout's class. *)
let write_file path data =
  let tmp, oc =
    Filename.open_temp_file ~mode:[ Open_binary ] ~perms:0o644 ~temp_dir:(Filename.dirname path) (Filename.basename path) ".tmp"
  in
  Fun.protect ~finally:(fun () -> close_out oc) (fun () -> output_string oc data);
  Sys.rename tmp path

let write_class dir name data =
  let classes = Filename.concat dir "classes" in
  (try if not (Sys.file_exists classes) then Sys.mkdir classes 0o755 with Sys_error _ when Sys.is_directory classes -> ());
  write_file (Filename.concat classes (name ^ ".class")) data

(* The drivers compile only sources emitted by this invocation. Old Java files
   in a reused output directory must not be compiled again. *)
let java_sources = ref []

(* The class [cls], generated as [text]. *)
let write_java dir cls text =
  match !emitter with
  | Direct -> (
      match Jvm_java.compile text with
      | files -> List.iter (fun (name, data) -> write_class dir name data) files
      | exception Jvm_java.Error e -> failwith (Printf.sprintf "ocamljc: class %s: %s" cls e))
  | Java ->
      let file = cls ^ ".java" in
      write_file (Filename.concat dir file) text;
      java_sources := file :: !java_sources

(* The typed record classes the unit names (Trec_layout), written once per output directory. Their
   signatures are declared first: the unit's code names them. *)
let written_layouts : (string * string, unit) Hashtbl.t = Hashtbl.create 16

let write_layouts dir =
  List.iter
    (fun (name, l) ->
      if not (Hashtbl.mem written_layouts (dir, name)) then begin
        Hashtbl.replace written_layouts (dir, name) ();
        let text = Trec_layout.source l in
        (match !emitter with
         | Direct -> (try Jvm_java.declare text with Jvm_java.Error e -> failwith (Printf.sprintf "ocamljc: class %s: %s" name e))
         | Java -> ());
        write_java dir name text
      end)
    (Trec_layout.requested ())

(* Whether a function, of this unit or another, has a second version (option_return.ml) *)
let has_second_version state lbl =
  Hashtbl.mem state.option_returns lbl
  ||
  let u = owner_of state lbl in
  u <> state.unit_name && (ignore (imported_facts state u); Hashtbl.mem state.unit_sigs (Option_return.variant lbl))

let compile_function state out (f : ufunction) =
  let counter = ref 0 in
  let ranges = Hashtbl.create 64 in
  let body = Vector_opt.run map_children f.body in
  let body = Option_return.run ~map_children ~producer:(has_second_version state) body in
  let body = simplify_locals ranges body in
  let body =
    Raw_storage.run ~map_children body
      ~field:(fun dbg ~set n -> array_field state dbg ~set n <> None)
      ~buffer:(fun dbg n -> array_field ~buffer:true state dbg ~set:true n <> None)
      ~block:(fun dbg mut shape n k ->
        n <= typed_max && array_field ~buffer:true state dbg ~set:true k <> None
        && (match block_layout state dbg mut shape with Some (m, _) -> m = n | None -> false))
      ~maker:(fun dbg -> array_site dbg = Some Polymorphic)
  in
  let body =
    Option_fields.run ~map_children body ~field:(option_field state)
      ~block:(fun dbg mut shape n k ->
        option_mask state dbg land (1 lsl k) <> 0
        && (match block_layout state dbg mut shape with Some (m, _) -> m = n | None -> false))
  in
  let f = { f with body } in
  note_known_closures f.body;
  let conv = conv state in
  let all = List.map (fun (vp, _) -> VP.var vp) f.params in
  let env_var = if takes_env f then f.env else None in
  (* set where the closure's variable is declared, with its Java name *)
  let env_info = Option.bind env_var (fun _ -> Hashtbl.find_opt state.typed_clos f.label) in
  let own ctx n = ctx.own_env <- Option.map (fun layout -> (n, layout)) env_info in
  let names = List.map (fun v -> if Some v = env_var then "env_" else var_name counter v) all in
  let ((ptys, rty) as sg) = sig_of f in
  let unboxed = unboxed_sig sg in
  (* the method with the body: f$u when its signature is unboxed (f then wraps it) *)
  let mb = mangle f.label ^ if unboxed then "$u" else "" in
  if unboxed then begin
    (* f, for closures and other units *)
    let sig_ = String.concat ", " (List.map (fun n -> "Object " ^ n) names) in
    let args = List.map2 (fun n t -> conv { e = Java n; ty = Obj; simple = true } t) names ptys in
    let call = mb ^ "(" ^ String.concat ", " args ^ ")" in
    emit_java out "public static Object %s(%s) {\nreturn %s;\n}\n\n" (mangle f.label) sig_
      (box_ret ~raises:(callee_facts state f.label).may_raise rty call)
  end;
  let new_ctx ?outline () =
    let ctx =
      {
        emission = state;
        counter;
        ranges;
        own_env = None;
        outline;
        flabel = f.label;
        fparams = names;
        self_used = false;
        returns = true;
        ret = rty;
        fparam_tys = ptys;
        in_try = 0;
        vars = Hashtbl.create 32;
        mutable_vars = Hashtbl.create 8;
        catches = Hashtbl.create 8;
      }
    in
    List.iter2
      (fun v (n, t) ->
        if Some v <> env_var then bind ctx v n (if t = Obj && Hashtbl.mem ref_params v then IntRef else t))
      all (List.combine names ptys);
    ctx
  in
  (* the method's result statement for x *)
  let return_ ctx buf (x : ex) =
    if x.ty <> Never then
      if ctx.ret = Long then
        Body.emit_exit buf "return %s;\n" (if x.ty = Obj then "Rt.retLong(" ^ (expr_text x) ^ ")" else conv x Long)
      else if ctx.ret = Dbl then
        Body.emit_exit buf "return %s;\n" (if x.ty = Obj then "Rt.retDbl(" ^ (expr_text x) ^ ")" else conv x Dbl)
      else Body.emit_exit buf "return %s;\n" (conv x Obj)
  in
  let typed_params = String.concat ", " (List.map2 (fun n t -> java_type t ^ " " ^ n) names ptys) in
  (* the closure, cast once per call (or per iteration of a self tail call, or per part) *)
  let env_cast ctx buf =
    match env_var with
    | Some v ->
        let n = local_name Clo (var_name counter v) in
        declare buf Clo n (Some "(Clo) env_");
        own ctx n;
        bind ctx v n Clo
    | None -> ()
  in
  let ctx = new_ctx () in
  let body = Body.create () in
  env_cast ctx body;
  let x = expr ctx body ~tail:true f.body in
  return_ ctx body x;
  let elements, last = spine_of f.body in
  let ctx, body, parts =
    if Body.length body <= 2 * split_chars || List.length elements < 2 then (ctx, body, Buffer.create 0)
    else begin
      (* Too large for one method (64 KB of bytecode; the JIT skips methods over 8,000 bytes):
         the spine's statements and lets in methods f$pK(parameters, frame), the lets in the
         frame array (per call: functions are reentrant), the last expression (the tail
         position) in the function itself. A part returns null, or the exception it raised. *)
      let ctx = new_ctx () in
      (* the closure's name, declared by each part and by the function *)
      let env_name = Option.map (fun v -> let n = local_name Clo (var_name counter v) in own ctx n; bind ctx v n Clo; n) env_var in
      let declare_env buf = Option.iter (fun n -> declare buf Clo n (Some "(Clo) env_")) env_name in
      let parts = Buffer.create 65536 and calls = Buffer.create 1024 in
      let slots = ref 0 and k = ref 0 in
      let current = Body.create () and ended = ref false in
      let psig = typed_params ^ ", Object[] fr$" in
      let pargs = String.concat ", " (names @ [ "fr$" ]) in
      let flush () =
        if Body.length current > 0 then begin
          let pb = Body.create () in
          declare_env pb;
          Body.append pb current;
          if not !ended then Body.emit_exit pb "return null;\n";
          emit_java parts "static Object %s$p%d(%s) {\n%s}\n\n" mb !k psig (Body.render pb);
          emit_java calls "{\nObject p$ = %s$p%d(%s);\nif (p$ instanceof OCamlException) %s}\n" mb !k pargs (propagate { ctx with ret = rty } "p$");
          incr k;
          Body.clear current;
          ended := false
        end
      in
      ctx.ret <- Obj; (* parts return Object: null, or the exception raised *)
      let releases = spine_releases elements (Some last) in
      List.iteri
        (fun i e ->
          let b = Body.create () in
          let ends =
            match e with
            | `Stmt u ->
                let x = expr ctx b ~tail:false u in
                discard b x;
                x.ty = Never
            | `Let (mut, _kind, vp, def) ->
                let x = expr ctx b ~tail:false def in
                if x.ty = Never then true
                else begin
                  let v = VP.var vp in
                  let slot = frame_slot slots in
                  emit b "%s = %s;\n" slot (conv x Obj);
                  bind ctx v slot Obj;
                  if mut = Asttypes.Mutable then Hashtbl.replace ctx.mutable_vars v ();
                  false
                end
          in
          if not ends then clear_frame_slots ctx b releases.(i);
          if Body.length current + Body.length b > split_chars then flush ();
          Body.append current b;
          if ends then begin ended := true; flush () end)
        elements;
      flush ();
      ctx.ret <- rty;
      let body = Body.create () in
      declare_env body;
      emit body "Object[] fr$ = new Object[%d];\n" !slots;
      emit body "%s" (Buffer.contents calls);
      let x = expr ctx body ~tail:true last in
      return_ ctx body x;
      (ctx, body, parts)
    end
  in
  let ctx, body, parts =
    if Body.length body <= 2 * split_chars then (ctx, body, parts)
    else begin
      (* Still too large: a body that is one large conditional (a 150-way match on a method's
         name, in generated bindings). Compiled again with its arms in tail position outlined:
         each becomes a method f$aK of the variables it mentions, which the arm returns the
         result of. Nothing runs after an arm in tail position, so passing the variables'
         values is enough, even for mutable ones. *)
      let outlined = Buffer.create 65536 in
      let outline (c : fctx) _buf u =
        match arm_vars ~self:f.label u with
        | exception Exit -> None
        | _, size when size < 8 -> None
        | vs, _ ->
            let vs = List.filter (fun v -> Hashtbl.mem c.vars v) vs in
            let name = mb ^ "$" ^ fresh counter "a" in
            let c2 =
              { c with fparams = []; self_used = false; ret = rty; fparam_tys = []; in_try = 0;
                vars = Hashtbl.create 16; mutable_vars = Hashtbl.create 4; catches = Hashtbl.create 4 }
            in
            let params, args =
              List.split
                (List.map
                   (fun v ->
                     let n, ty = Hashtbl.find c.vars v in
                     let pn = var_name counter v in
                     bind c2 v pn ty;
                     if Hashtbl.mem c.mutable_vars v then Hashtbl.replace c2.mutable_vars v ();
                     (java_type ty ^ " " ^ pn, n))
                   vs)
            in
            let b = Body.create () in
            let x = expr c2 b ~tail:true u in
            return_ c2 b x;
            emit_java outlined "static %s %s(%s) {\n%s}\n\n" (java_type rty) name (String.concat ", " params)
              (Body.render b);
            Some (ex rty (name ^ "(" ^ String.concat ", " args ^ ")"))
      in
      let ctx = new_ctx ~outline () in
      let body = Body.create () in
      env_cast ctx body;
      let x = expr ctx body ~tail:true f.body in
      return_ ctx body x;
      (ctx, body, outlined)
    end
  in
  emit_java out "public static %s %s(%s) {\n" (java_type rty) mb typed_params;
  if ctx.self_used then begin
    let pc = fresh counter "poll" in
    emit_java out "int %s = 0;\nself: while (true) {\n%s%s}\n" pc (counted_poll pc) (Body.render body)
  end
  else Buffer.add_string out (Body.render body);
  emit_java out "}\n\n";
  Buffer.add_buffer out parts

(* The Code object through which closures call the function. *)
(* Whether a function makes objects: calls CamlinternalOO.create_object_opt (a class's object
   initialiser, see code_object). Closures' bodies are other functions. *)
let makes_objects (f : ufunction) =
  let prefix = "camlCamlinternalOO.create_object_opt" in
  let rec go u =
    match u with
    | Udirect_apply (lbl, args, _) ->
        (String.length lbl >= String.length prefix && String.sub lbl 0 (String.length prefix) = prefix)
        || List.exists go args
    | Uvar _ | Uconst _ | Uunreachable -> false
    | Ugeneric_apply (f, args, _) -> go f || List.exists go args
    | Uclosure (_, fvs) -> List.exists go fvs
    | Uoffset (e, _) | Uphantom_let (_, _, e) | Uassign (_, e) -> go e
    | Ulet (_, _, _, d, b) -> go d || go b
    | Uprim (_, args, _) -> List.exists go args
    | Uswitch (e, sw, _) ->
        go e || Array.exists go sw.us_actions_consts || Array.exists go sw.us_actions_blocks
    | Ustringswitch (e, cases, d) ->
        go e || List.exists (fun (_, a) -> go a) cases || Option.fold ~none:false ~some:go d
    | Ustaticfail (_, args) -> List.exists go args
    | Ucatch (_, _, b, h) | Utrywith (b, _, h) | Usequence (b, h) | Uwhile (b, h) -> go b || go h
    | Uifthenelse (a, b, c) | Ufor (_, a, b, _, c) -> go a || go b || go c
    | Usend (_, a, b, args, _) -> go a || go b || List.exists go args
  in
  go f.body

(* A class's object initialiser is called through partial applications made by CamlinternalOO
   (make_class: env_init applied to its environment; inherits: a superclass's initialiser). Its
   partial applications get a Pap class of their own (P_label_k, k arguments given) that calls
   it directly: a call through the shared Pap's code is megamorphic and never inlined. *)
let pap_classes out (f : ufunction) =
  let m = mangle f.label in
  let arity = f.arity in
  let env = takes_env f in
  let ks = List.filter (fun k -> arity - k <= 4) (List.init (max 0 (arity - 1)) (fun i -> i + 1)) in
  List.iter
    (fun k ->
      let r = arity - k in
      let bs = List.init r (fun i -> "b" ^ string_of_int i) in
      let given = List.init k (fun i -> Printf.sprintf "w[%d]" (i + 2)) in
      emit_java out
        "public static final class P_%s_%d extends Pap {\n\
         static final P_%s_%d I = new P_%s_%d();\n\
         P_%s_%d() { super(%d); }\n\
         @Override public Object call%d(%s, Clo env) {\n\
         Object[] w = env.w;\n\
         return %s(%s%s);\n}\n}\n"
        m k m k m k m k r r
        (String.concat ", " (List.map (fun b -> "Object " ^ b) bs))
        m (String.concat ", " (given @ bs)) (if env then ", (Clo) w[1]" else ""))
    ks;
  if ks = [] then ""
  else
    Printf.sprintf "@Override public Pap partial(int given) {\nswitch (given) {\n%sdefault: return null;\n}\n}\n"
      (String.concat "" (List.map (fun k -> Printf.sprintf "case %d: return P_%s_%d.I;\n" k m k) ks))

let code_object out (f : ufunction) =
  let m = mangle f.label in
  let env = if takes_env f then ", env" else "" in
  let arity = abs f.arity in
  let partial = if f.arity >= 2 && makes_objects f then pap_classes out f else "" in
  if f.arity < 0 then begin
    (* tupled: called through a closure with the tuple *)
    let fields = List.init arity (fun i -> Printf.sprintf "t.get(%d)" i) in
    emit_java out
      "public static final Code C_%s = new Code(1) {\n\
       public Object call1(Object a, Clo env) { Block t = (Block) a; return %s(%s%s); }\n\
       };\n"
      m m (String.concat ", " fields) env
  end
  else if arity >= 1 && arity <= 4 then begin
    let equality =
      match f.params, f.body with
      | [ (a, ka); (b, kb) ], Uprim (P.Pintcomp Ceq, [ Uvar x; Uvar y ], _)
        when V.same x (VP.var a) && V.same y (VP.var b) && not (takes_env f) -> (
          match kind_ty ka, kind_ty kb with
          | Long, Long -> Some 1
          | Obj, Obj -> Some 2
          | _ -> None)
      | _ -> None
    in
    let ps = List.init arity (fun i -> "a" ^ string_of_int i) in
    emit_java out
      "public static final Code C_%s = new %s {\n\
       public Object call%d(%s, Clo env) { return %s(%s%s); }\n\
       %s};\n"
      m
      (match equality with Some e -> Printf.sprintf "EqualityCode(%d)" e | None -> Printf.sprintf "Code(%d)" arity)
      arity
      (String.concat ", " (List.map (fun p -> "Object " ^ p) ps))
      m (String.concat ", " ps) env partial
  end
  else begin
    let ps = List.init arity (fun i -> Printf.sprintf "a[%d]" i) in
    emit_java out
      "public static final Code C_%s = new Code(%d) {\n\
       public Object callN(Object[] a, Clo env) { return %s(%s%s); }\n\
       %s};\n"
      m arity m (String.concat ", " ps) env partial
  end

(* ------------------------------------------------------------------ constants *)

let uconst_java state (c : uconstant) =
  match c with
  | Uconst_int n -> "Long.valueOf(" ^ long_lit n ^ ")"
  | Uconst_ref (s, _) -> symbol_ref state s

let structured_java state (d : ustructured_constant) =
  match d with
  | Uconst_float f -> "Double.valueOf(" ^ double_lit f ^ ")"
  | Uconst_int32 n -> Printf.sprintf "new Int32Box(%ld)" n
  | Uconst_int64 n -> Printf.sprintf "new Int64Box(%LdL)" n
  | Uconst_nativeint n -> Printf.sprintf "new NativeIntBox(%ndL)" n
  | Uconst_block (tag, fields) ->
      new_block tag (List.map (uconst_java state) fields)
  | Uconst_float_array fl ->
      "new FloatBlock(new double[] {" ^ String.concat ", " (List.map double_lit fl) ^ "})"
  | Uconst_string s -> mlstring s
  | Uconst_closure (funs, _, fvs) ->
      enqueue_funs state funs;
      List.iter (enqueue_fun state) funs;
      closure_block state funs (List.map (uconst_java state) fvs)

(* A static definition of the unit: a preallocated block, a structured constant, or the closure
   of one function of a constant set of closures (LABEL_closure, Flambda). *)
type static_def = { name : string; deps : string list; init : unit -> string }

(* Word offsets of each function in a closure block (see closure_block). *)
let closure_offsets (funs : ufunction list) =
  let pos = ref 0 in
  List.map
    (fun (f : ufunction) ->
      let p = !pos in
      pos := !pos + (if f.arity <> 1 then 3 else 2) + 1;
      (f, p))
    funs

let static_defs state (blocks : preallocated_block list) (consts : preallocated_constant list) =
  let ref_deps l = List.filter_map (function Uconst_ref (s, _) -> Some s | Uconst_int _ -> None) l in
  let defs = ref [] in
  List.iter
    (fun (b : preallocated_block) ->
      let deps = List.filter_map (function Some (Uconst_field_ref s) -> Some s | _ -> None) b.fields in
      let init () =
        let fields =
          List.map
            (function
              | None -> "0L"
              | Some (Uconst_field_int n) -> long_lit n
              | Some (Uconst_field_ref s) -> symbol_ref state s)
            b.fields
        in
        new_block b.tag fields
      in
      defs := { name = b.symbol; deps; init } :: !defs)
    blocks;
  List.iter
    (fun (c : preallocated_constant) ->
      let deps =
        match c.definition with
        | Uconst_block (_, fields) -> ref_deps fields
        | Uconst_closure (_, _, fvs) -> ref_deps fvs
        | _ -> []
      in
      defs := { name = c.symbol; deps; init = (fun () -> structured_java state c.definition) } :: !defs;
      match c.definition with
      | Uconst_closure (funs, _, _) ->
          List.iter
            (fun ((f : ufunction), off) ->
              let name = f.label ^ "_closure" in
              if name <> c.symbol then
                defs :=
                  {
                    name;
                    deps = [ c.symbol ];
                    init = (fun () -> Printf.sprintf "Rt.offset(%s, %d)" (mangle c.symbol) off);
                  }
                  :: !defs)
            (closure_offsets funs)
      | _ -> ())
    consts;
  (* each definition after those of this unit it refers to *)
  let defs = List.rev !defs in
  let by_name = Hashtbl.create 64 in
  List.iter (fun d -> Hashtbl.replace by_name d.name d) defs;
  let visited = Hashtbl.create 64 and out = ref [] in
  let rec visit d =
    if not (Hashtbl.mem visited d.name) then begin
      Hashtbl.add visited d.name ();
      List.iter (fun s -> Option.iter visit (Hashtbl.find_opt by_name s)) d.deps;
      out := d :: !out
    end
  in
  List.iter visit defs;
  List.rev !out

(* ------------------------------------------------------------------ units *)

let header = "import org.ocaml4j.core.*;\nimport org.ocaml4j.core.compiled.*;\n\n"

(* ------------------------------------------------------------------ large methods *)

(* Generated methods are kept under about [split_chars] characters of Java (some 8 KB of
   bytecode): the JVM limits a method to 64 KB of bytecode, and HotSpot does not JIT-compile
   methods over 8,000 bytes (DontCompileHugeMethods), which matters for a module initialiser
   holding a program's main loop. *)

(* A module initialiser too large for one method, split along its top-level spine (sequences
   and lets) into methods init$K, called in order by init(). Those methods share
   a per-invocation frame for bindings on the spine. *)
let split_init ctx main =
  let fresh = fresh ctx.counter in
  let var_name = var_name ctx.counter in
  let conv = conv ctx.emission in
  let rec spine u acc =
    match u with
    | Usequence (a, b) -> spine b (`Stmt a :: acc)
    | Ulet (mut, kind, vp, def, body) -> spine body (`Let (mut, kind, vp, def) :: acc)
    | last -> List.rev (`Stmt last :: acc)
  in
  let methods = Buffer.create 65536 in
  let k = ref 0 and slots = ref 0 in
  (* the statements of a spine, in methods init$K; returns the calls of those methods *)
  let rec split_spine u =
    let calls = Buffer.create 256 and current = Body.create () in
    let elements = spine u [] in
    let releases = spine_releases elements None in
    let flush () =
      if Body.length current > 0 then begin
        emit_java methods "static void init$%d(Object[] fr$) {\n%s}\n\n" !k (Body.render current);
        emit_java calls "init$%d(fr$);\n" !k;
        incr k;
        Body.clear current
      end
    in
    let element i e =
      let b = Body.create () in
      let ends =
        match e with
        | `Stmt (Utrywith (body, vp, handler) as u) ->
            let x = expr ctx b ~tail:false u in
            if Body.length b <= split_chars then begin
              discard b x;
              x.ty = Never
            end
            else begin
              (* a top-level try ... with around a large body (a test file's whole code):
                 its body's spine split too, the methods called inside the try *)
              Body.clear b;
              let first_slot = !slots in
              let inner = split_spine body in
              let end_slot = !slots in
              let v = VP.var vp in
              let name = local_name Obj (var_name v) and t = fresh "x" in
              bind ctx v name Obj;
              let hbuf, hx = with_buf (fun hb -> expr ctx hb ~tail:false handler) in
              unbind ctx v;
              Body.open_group b "try {\n";
              emit b "%s" (Buffer.contents inner);
              Body.next_arm b "} catch (Throwable %s) {\n" t;
              (* An exception can skip the ordinary last-use clears. These
                 slots belong only to the protected body, never the handler. *)
              if first_slot < end_slot then
                emit b "java.util.Arrays.fill(fr$, %d, %d, null);\n" first_slot end_slot;
              declare b Obj name (Some (Printf.sprintf "Rt.exn(%s)" t));
              Body.append b hbuf;
              discard b hx;
              Body.close_group b;
              false
            end
        | `Stmt u ->
            let x = expr ctx b ~tail:false u in
            discard b x;
            x.ty = Never
        | `Let (mut, _, vp, def) ->
            let x = expr ctx b ~tail:false def in
            if x.ty = Never then true
            else begin
              let v = VP.var vp in
              let slot = frame_slot slots in
              emit b "%s = %s;\n" slot (conv x Obj);
              bind ctx v slot Obj;
              if mut = Asttypes.Mutable then Hashtbl.replace ctx.mutable_vars v ();
              false
            end
      in
      if not ends then clear_frame_slots ctx b releases.(i);
      if Body.length current + Body.length b > split_chars then flush ();
      Body.append current b;
      (* code after a raise is unreachable: javac rejects it in the same method *)
      if ends then flush ()
    in
    List.iteri element elements;
    flush ();
    calls
  in
  let calls = split_spine main in
  (Printf.sprintf "Object[] fr$ = new Object[%d];\n%s" !slots (Buffer.contents calls), methods)

(* Closures that do not escape. A closure of one function, let-bound, that is only ever the
   environment of direct calls of its function, is not built: its captured values are bound to
   variables where it was, and passed to the function as extra parameters, last, where it read
   them from its environment. This is mostly a closure given to an iterator that Closure (or
   mark_iterators) inlined, as [Vector.for_each v (fun x -> ...)]: the inlined loop calls the
   function directly, with its closure. The function must use its environment only to read
   those values and to call itself, and be built in one place only. The function's body, its
   locations and its calls' are unchanged, and the extra arguments are variables, so
   exceptions, backtraces and evaluation order are too. A function that calls a closure it
   captures is left as it is: AWFY's harness loop ([go], calling the benchmark and its check)
   ran a third slower on HotSpot with them as parameters (Sieve 33 ms to 45 ms), as round 2's
   loopify found for the same loop. *)
let unbox_closure_max_params = 16

let unbox_closures (main : ulambda) (consts : preallocated_constant list) =
  let built = Hashtbl.create 64 and kinds = Hashtbl.create 256 in
  let add_kind vp k = Hashtbl.replace kinds (VP.var vp) k in
  let note_funs (fs : ufunction list) =
    List.iter
      (fun (fd : ufunction) ->
        Hashtbl.replace built fd.label (1 + Option.value ~default:0 (Hashtbl.find_opt built fd.label));
        List.iter (fun (vp, k) -> add_kind vp k) fd.params)
      fs
  in
  let rec scan u =
    (match u with
     | Uclosure (fs, _) -> note_funs fs
     | Ulet (_, k, vp, d, _) ->
         add_kind vp k;
         (match d with
          | Uprim (P.Pmakeblock (0, Asttypes.Mutable, _), [ _ ], _) -> Hashtbl.replace ref_params (VP.var vp) ()
          | _ -> ())
     | Ucatch (_, ids, _, _) -> List.iter (fun (vp, k) -> add_kind vp k) ids
     | Ufor (vp, _, _, _, _) -> add_kind vp Lambda.Pintval
     | _ -> ());
    iter_children scan u
  in
  scan main;
  List.iter
    (fun (c : preallocated_constant) ->
      match c.definition with
      | Uconst_closure (fs, _, _) -> note_funs fs; List.iter (fun (fd : ufunction) -> scan fd.body) fs
      | _ -> ())
    consts;
  let drop_last l = List.rev (List.tl (List.rev l)) in
  (* a call of [lbl] with [n] arguments whose last is [is_env]: its other arguments *)
  let env_call lbl n is_env u =
    match u with
    | Udirect_apply (l, args, _) when l = lbl && List.length args = n && is_env (List.hd (List.rev args)) ->
        Some (drop_last args)
    | _ -> None
  in
  let unbox vp (fd : ufunction) fvs body =
    let v = VP.var vp in
    let n = fd.arity + 1 and nfv = List.length fvs in
    let start = if fd.arity <> 1 then 3 else 2 in
    match fd.env with
    | Some e
      when fd.arity >= 1 && List.length fd.params = n
           && V.same (VP.var (fst (List.hd (List.rev fd.params)))) e
           && Hashtbl.find_opt built fd.label = Some 1
           && fd.arity + nfv <= unbox_closure_max_params ->
        let is_v = function Uvar x | Uoffset (Uvar x, 0) -> V.same x v | _ -> false in
        let is_e = function Uvar x | Uoffset (Uvar x, 0) -> V.same x e | _ -> false in
        (* a generic call of the closure is direct for expr (known_callee) when not a tail call *)
        let call tail u =
          match env_call fd.label n is_v u, u with
          | Some args, _ -> Some args
          | None, Ugeneric_apply (f, args, _) when (not tail) && is_v f && List.length args = fd.arity -> Some args
          | None, _ -> None
        in
        let rec uses_ok tail u =
          match call tail u with
          | Some args -> List.iter (uses_ok false) args
          | None -> (match u with Uvar x when V.same x v -> raise Exit | _ -> on_children uses_ok tail u)
        in
        let rec env_ok u =
          match u with
          | Uprim (P.Pfield (k, _, _), [ Uvar x ], _) when V.same x e ->
              if k < start || k >= start + nfv then raise Exit
          | _ -> (
              match env_call fd.label n is_e u with
              | Some args -> List.iter env_ok args
              | None -> (match u with Uvar x when V.same x e -> raise Exit | _ -> iter_children env_ok u))
        in
        (* see above: a call of a captured closure *)
        let applies_capture =
          let r = ref false in
          let rec g u =
            (match u with
             | Ugeneric_apply (Uprim (P.Pfield (_, _, _), [ Uvar x ], _), _, _) when V.same x e -> r := true
             | _ -> ());
            iter_children g u
          in
          g fd.body; !r
        in
        (match if applies_capture then raise Exit; uses_ok true body; env_ok fd.body with
         | exception Exit -> None
         | () ->
             let kind = function Uvar x -> Option.value ~default:Lambda.Pgenval (Hashtbl.find_opt kinds x) | _ -> Lambda.Pgenval in
             let temps = List.map (fun fv -> (V.create_local "cv", kind fv, fv)) fvs in
             let ps = List.map (fun (_, k, _) -> (V.create_local "cv", k)) temps in
             List.iter2
               (fun (_, _, fv) (p, _) ->
                 match fv with Uvar x when Hashtbl.mem ref_params x -> Hashtbl.replace ref_params p () | _ -> ())
               temps ps;
             let rec in_fun u =
               match u with
               | Uprim (P.Pfield (k, _, _), [ Uvar x ], _) when V.same x e -> Uvar (fst (List.nth ps (k - start)))
               | _ -> (
                   match env_call fd.label n is_e u with
                   | Some args ->
                       let d = match u with Udirect_apply (_, _, d) -> d | _ -> assert false in
                       Udirect_apply (fd.label, List.map in_fun args @ List.map (fun (p, _) -> Uvar p) ps, d)
                   | None -> map_children in_fun u)
             in
             let rec at_calls tail u =
               match call tail u with
               | Some args ->
                   let d = match u with Udirect_apply (_, _, d) | Ugeneric_apply (_, _, d) -> d | _ -> assert false in
                   Udirect_apply (fd.label, List.map (at_calls false) args @ List.map (fun (t, _, _) -> Uvar t) temps, d)
               | None -> map_on_children at_calls tail u
             in
             let fd =
               { fd with
                 arity = fd.arity + nfv;
                 params = drop_last fd.params @ List.map (fun (p, k) -> (VP.create p, k)) ps;
                 body = in_fun fd.body;
                 env = None }
             in
             (* the closure stays, unused (expr does not build it), for its function *)
             Some
               (List.fold_right
                  (fun (t, k, fv) acc -> Ulet (Asttypes.Immutable, k, VP.create t, fv, acc))
                  temps
                  (Ulet (Asttypes.Immutable, Lambda.Pgenval, vp, Uclosure ([ fd ], []), at_calls true body))))
    | _ -> None
  in
  let rec go u =
    let u = map_children go u in
    match u with
    | Ulet (Asttypes.Immutable, _, vp, Uclosure ([ fd ], fvs), body) -> (
        match unbox vp fd fvs body with Some u -> u | None -> u)
    | _ -> u
  in
  let consts =
    List.map
      (fun (c : preallocated_constant) ->
        match c.definition with
        | Uconst_closure (fs, l, fvs) ->
            { c with definition = Uconst_closure (List.map (fun (fd : ufunction) -> { fd with body = go fd.body }) fs, l, fvs) }
        | _ -> c)
      consts
  in
  (go main, consts)

(* The fields of copies of functors that their argument's type makes ints (record_site): read as ints,
   and, for infer_ints, stored as ints *)
let prove_fields state main consts =
  let proven dbg ~read n =
    match record_site state dbg with
    | Some { rs_class = Typed_record (a, m); rs_proven; rs_kind } when rs_proven land (1 lsl n) <> 0 && trec_long (a, m) n -> (
        match rs_kind with Whole -> true | Get p -> read && p = n | Set _ -> false)
    | _ -> false
  in
  (* an access to an array of a parameter's type, in a copy where that type is an int *)
  let int_array dbg =
    match site_key dbg, Hashtbl.find_opt Functor_inline.facts (site_tag dbg) with
    | Some k, Some facts -> (
        let p =
          match Hashtbl.find_opt param_arrays k with
          | Some p -> Some p
          | None -> load_other_sites state; Hashtbl.find_opt other_param_arrays k
        in
        match p with
        | Some p -> List.mem (String.sub p 0 (String.length p - 2)) facts
        | None -> false)
    | _ -> false
  in
  proven_store := (fun dbg i -> proven dbg ~read:false i);
  let rec go u =
    match map_children go u with
    | Uprim (Pfield (n, Pointer, m), args, dbg) when proven dbg ~read:true n -> Uprim (Pfield (n, Immediate, m), args, dbg)
    | Uprim (Parrayrefu Pgenarray, args, dbg) when int_array dbg -> Uprim (Parrayrefu Pintarray, args, dbg)
    | Uprim (Parrayrefs Pgenarray, args, dbg) when int_array dbg -> Uprim (Parrayrefs Pintarray, args, dbg)
    | Uprim (Parraysetu Pgenarray, args, dbg) when int_array dbg -> proven_arrays := dbg :: !proven_arrays; Uprim (Parraysetu Pintarray, args, dbg)
    | Uprim (Parraysets Pgenarray, args, dbg) when int_array dbg -> proven_arrays := dbg :: !proven_arrays; Uprim (Parraysets Pintarray, args, dbg)
    | u -> u
  in
  let consts =
    List.map
      (fun (c : preallocated_constant) ->
        match c.definition with
        | Uconst_closure (fs, l, fvs) ->
            { c with definition = Uconst_closure (List.map (fun (fd : ufunction) -> { fd with body = go fd.body }) fs, l, fvs) }
        | _ -> c)
      consts
  in
  (go main, consts)

let emit_unit ~outdir ~unit_name ~visible_units ~required ~direct_prims
    ((main, blocks, consts) : Clambda.with_constants) =
  let state =
    {
      unit_name;
      visible_units;
      referenced = Hashtbl.create 16;
      direct_prims;
      prims = Hashtbl.create 16;
      java_members = Hashtbl.create 16;
      predefs = Hashtbl.create 8;
      fun_queue = Queue.create ();
      fun_seen = Hashtbl.create 64;
      fun_kinds = Hashtbl.create 64;
      fun_group = Hashtbl.create 64;
      typed_clos = Hashtbl.create 16;
      call_facts = Hashtbl.create 64;
      unit_facts = Hashtbl.create 8;
      unit_sigs = Hashtbl.create 64;
      option_returns = Hashtbl.create 16;
      long_consts = Hashtbl.create 16;
      send_sites = 0;
      dbg_entries = [];
      dbg_count = 0;
      dbg_seen = Hashtbl.create 64;
      const_buf = Buffer.create 4096;
      codes_buf = Buffer.create 4096;
      funs_buf = Buffer.create 16384;
      lit_methods = Buffer.create 4096;
      out = Buffer.create 32768;
    }
  in
  let main, consts = unbox_closures main consts in
  let main, consts = prove_fields state main consts in
  let main, consts = infer_ints main consts in
  proven_store := (fun _ _ -> false);
  proven_arrays := [];
  Hashtbl.reset known_closures;
  (* as ocamlopt links: the units referred to before inlining too *)
  List.iter (fun u -> if u <> unit_name then Hashtbl.replace state.referenced u ()) required;
  let cls = class_of_unit unit_name in
  analyse_calls ~note:note_known_closures ~known:known_callee state main consts;
  let funs = List.map fst (unit_functions main consts) in
  Hashtbl.iter (Hashtbl.replace state.option_returns)
    (Option_return.producers ~iter_children ~imported:(has_second_version state) funs);
  Hashtbl.iter
    (fun lbl (_ : ufunction) ->
      Hashtbl.replace state.call_facts (Option_return.variant lbl) (Hashtbl.find state.call_facts lbl))
    state.option_returns;
  (Compilenv.current_unit_infos ()).ui_send_fun <- encode_facts (export_facts state funs);
  (* constants first: they enqueue the functions of constant closures *)
  let const_buf = state.const_buf in
  let defs = static_defs state blocks consts in
  let inits = List.map (fun d -> Printf.sprintf "%s = %s;\n" (mangle d.name) (d.init ())) defs in
  let total = List.fold_left (fun n i -> n + String.length i) 0 inits in
  if total <= 4 * split_chars then begin
    List.iter (fun d -> emit_java const_buf "public static final Object %s;\n" (mangle d.name)) defs;
    emit_java const_buf "static {\n";
    List.iter (Buffer.add_string const_buf) inits;
    emit_java const_buf "}\n\n"
  end
  else begin
    (* too large for one static initialiser (64 KB of bytecode): methods, so not final *)
    List.iter (fun d -> emit_java const_buf "public static Object %s;\n" (mangle d.name)) defs;
    let methods = Buffer.create total and calls = Buffer.create 256 and cur = Buffer.create split_chars in
    let k = ref 0 in
    let flush () =
      if Buffer.length cur > 0 then begin
        emit_java methods "private static void consts$%d() {\n%s}\n" !k (Buffer.contents cur);
        emit_java calls "consts$%d();\n" !k;
        incr k;
        Buffer.clear cur
      end
    in
    List.iter (fun i -> if Buffer.length cur + String.length i > split_chars then flush (); Buffer.add_string cur i) inits;
    flush ();
    emit_java const_buf "static {\n%s}\n%s\n" (Buffer.contents calls) (Buffer.contents methods)
  end;
  (* the initialiser, then every function reached *)
  let init_buf = Body.create () in
  let ctx =
    {
      emission = state;
      counter = ref 0;
      ranges = Hashtbl.create 64;
      own_env = None;
      outline = None;
      flabel = "";
      fparams = [];
      self_used = false;
      returns = false;
      ret = Obj;
      fparam_tys = [];
      in_try = 0;
      vars = Hashtbl.create 64;
      mutable_vars = Hashtbl.create 8;
      catches = Hashtbl.create 8;
    }
  in
  note_known_closures main;
  let x = expr ctx init_buf ~tail:false main in
  discard init_buf x;
  let init_buf, init_methods =
    if Body.length init_buf <= split_chars then (Body.render init_buf, Buffer.create 0)
    else begin
      Hashtbl.reset ctx.vars;
      Hashtbl.reset ctx.mutable_vars;
      split_init ctx main
    end
  in
  let funs_buf = state.funs_buf and codes_buf = state.codes_buf in
  while not (Queue.is_empty state.fun_queue) do
    let f = Queue.pop state.fun_queue in
    code_object codes_buf f;
    compile_function state funs_buf f;
    if Hashtbl.mem state.option_returns f.label then
      compile_function state funs_buf (Option_return.second_version ~producer:(has_second_version state) f)
  done;
  let out = state.out in
  Buffer.add_string out header;
  emit_java out "public final class %s {\n" cls;
  Hashtbl.iter (fun lit f -> emit_java out "static final Long %s = %s;\n" f lit) state.long_consts;
  Hashtbl.iter (fun name f -> emit_java out "static final PrimitiveFn %s = Rt.prim(%s);\n" f (java_string name)) state.prims;
  Hashtbl.iter
    (fun name (f, n) ->
      let ps = List.init n (fun i -> "Object a" ^ string_of_int i) and xs = List.init n (fun i -> "a" ^ string_of_int i) in
      emit_java out "static final java.lang.invoke.MethodHandle H%s = Rt.javaMember(%s, %d);\n" f (java_string name) n;
      emit_java out "static Object %s(%s) {\ntry { return (Object) H%s.invokeExact(%s); } catch (Throwable t) { throw Rt.sneaky(t); }\n}\n"
        f (String.concat ", " ps) f (String.concat ", " xs))
    state.java_members;
  for i = 0 to state.send_sites - 1 do emit_java out "static final int[] SC%d = new int[1];\n" i done;
  Hashtbl.iter (fun name f -> emit_java out "static final Object %s = Rt.predef(%s);\n" f (java_string name)) state.predefs;
  Buffer.add_buffer out codes_buf;
  Buffer.add_buffer out const_buf;
  emit_java out "public static void init() {\n";
  Buffer.add_string out init_buf;
  emit_java out "}\n\n";
  Buffer.add_buffer out init_methods;
  Buffer.add_buffer out funs_buf;
  Hashtbl.iter (fun _ t -> typed_clo_class out t) state.typed_clos;
  Buffer.add_buffer out state.lit_methods;
  Buffer.add_string out (debug_method state (Buffer.contents out));
  emit_java out "}\n";
  write_layouts outdir;
  write_java outdir cls (Buffer.contents out);
  Out_channel.with_open_bin (Filename.concat outdir (cls ^ ".jdeps")) (fun oc ->
      Hashtbl.iter (fun u () -> Printf.fprintf oc "%s\n" u) state.referenced);
  (* the record layout classes it uses, which the project tool stores with the unit's own *)
  Out_channel.with_open_bin (Filename.concat outdir (cls ^ ".layouts")) (fun oc ->
      List.iter (fun (name, _) -> Printf.fprintf oc "%s\n" name) (Trec_layout.requested ()))

(* ------------------------------------------------------------------ driver *)

module Backend = struct
  let symbol_for_global' = Compilenv.symbol_for_global'
  let closure_symbol = Compilenv.closure_symbol
  let really_import_approx = Import_approx.really_import_approx
  let import_symbol = Import_approx.import_symbol
  (* amd64's Arch.size_int, Arch.big_endian and Proc.max_arguments_for_tailcalls (10 in registers
     + 64 in the domain state), as constants: ocamljc links only compiler-libs' common and
     middle-end libraries, which the bytecode-only toolchain bootstrapped on the JVM has (the
     native compiler's library, with Arch and Proc, needs a native configuration) *)
  let size_int = 8
  let big_endian = false
  let max_sensible_number_of_arguments = 10 + 64 - 1
end

let backend = (module Backend : Backend_intf.S)

let outdir = ref "."

(* Compmisc.init_path, which each unit needs (the output directory gains its .cmi and .cmx files,
   and a .cmt adds its own directories), reads every directory of the load path again: a project
   with many opam libraries has hundreds, and reading them took half the time of compiling its
   units. The others do not change during a run, so their listings are kept; the output
   directory is read again each time. With -H directories, it falls back to Compmisc. *)
let dir_listings : (string, Load_path.Dir.t) Hashtbl.t = Hashtbl.create 64
let path_key = ref None

let changing_dir d =
  let absolute d = if Filename.is_relative d then Filename.concat (Sys.getcwd ()) d else d in
  d = "" || d = !outdir || absolute d = absolute !outdir

let listing d =
  if changing_dir d then Load_path.Dir.create ~hidden:false d
  else
    match Hashtbl.find_opt dir_listings d with
    | Some l -> l
    | None -> let l = Load_path.Dir.create ~hidden:false d in Hashtbl.add dir_listings d l; l

let init_path () =
  let key = (!Clflags.include_dirs, !Clflags.hidden_include_dirs, !Clflags.no_std_include, !Clflags.use_threads,
             !Clflags.no_cwd, !Compenv.last_include_dirs, !Compenv.first_include_dirs) in
  match !path_key with
  | Some (k, visible) when k = key ->
      (* as Load_path.init: appended in order, the first directory with a file name wins *)
      Load_path.init ~auto_include:Compmisc.auto_include ~visible:[] ~hidden:[];
      List.iter (fun d -> Load_path.append_dir (listing d)) visible;
      Env.reset_cache ()
  | _ ->
      Compmisc.init_path ();
      List.iter (fun l -> let d = Load_path.Dir.path l in if not (changing_dir d) then Hashtbl.replace dir_listings d l)
        (Load_path.get_visible ());
      let { Load_path.visible; hidden } = Load_path.get_paths () in
      path_key := if hidden = [] then Some (key, visible) else None

(* Higher-order iterators: small functions that apply one of their parameters in a loop
   (Array.iter, iteri, init, map, fold_left, a for_each over a growable vector...), and tiny
   wrappers that pass a parameter on to a call (a set's for_each calling its vector's). Closure's
   threshold (-inline 10) is below their size once an iterator is inlined; [@inline] lets
   Closure inline them where they are called, across units through the .cmx. The loop then calls
   the closure built at the call site, which known_callee turns into a direct call: the JIT can
   inline it, and remove the closure. *)
(* Recursive iterators (List.iter, fold_left, exists, for_all, Array.exists's local loop, the
   destination-passing half of List.map after TMC, a program's own [let rec go i = ...]): Closure
   never inlines a recursive function. A small function whose recursive calls are all tail calls,
   and that applies a closure (a parameter passed unchanged, or a free variable), becomes a loop
   instead: the parameters that change are mutable variables, a tail call assigns them (its
   arguments evaluated right to left into temporaries first, as a call evaluates them), and any
   other result leaves the loop through a static exit. It is then not recursive, and
   mark_iterators can mark it. A local loop called once ([go 0]) is then substituted at that
   call. Native code runs a self tail call in the same frame, so stack use and backtraces are
   unchanged. *)
let loop_max_size = 64

let loopify lam =
  let open Lambda in
  let mentions id l = Ident.Set.mem id (free_variables l) in
  let size_ok l =
    let size = ref 0 in
    let rec go l =
      incr size;
      if !size > loop_max_size then raise Exit;
      iter_head_constructor go l
    in
    try go l; true with Exit -> false
  in
  let const_bool b = Lconst (const_int (if b then 1 else 0)) in
  (* the loop version of [fun params -> body], whose tail calls of [id] are self calls *)
  let loop_of id outer (lf : lfunction) =
    let n = List.length lf.params in
    let self_args = ref [] in
    (* every occurrence of id is a tail call with all arguments; no functions inside (a mutable
       variable cannot be captured) *)
    let rec check tail l =
      match l with
      | Lfunction _ | Lletrec _ | Levent _ | Lifused _ -> raise Exit
      | Lvar v when Ident.same v id -> raise Exit
      | Lapply { ap_func = Lvar v; ap_args; _ } when Ident.same v id ->
          if not tail || List.length ap_args <> n then raise Exit;
          self_args := ap_args :: !self_args;
          List.iter (check false) ap_args
      | Lifthenelse (c, a, b) -> check false c; check tail a; check tail b
      | Lsequence (a, b) -> check false a; check tail b
      | Llet (_, _, _, d, b) | Lmutlet (_, _, d, b) -> check false d; check tail b
      | Lstaticcatch (b, _, h) -> check tail b; check tail h
      | Ltrywith (b, _, h) -> check false b; check tail h
      | Lswitch (e, sw, _) ->
          check false e;
          List.iter (fun (_, a) -> check tail a) sw.sw_consts;
          List.iter (fun (_, a) -> check tail a) sw.sw_blocks;
          Option.iter (check tail) sw.sw_failaction
      | Lstringswitch (e, cases, d, _) ->
          check false e; List.iter (fun (_, a) -> check tail a) cases; Option.iter (check tail) d
      | Lprim ((Psequor | Psequand), [ a; b ], _) -> check false a; check tail b
      | _ -> iter_head_constructor (check false) l
    in
    check true lf.body;
    if !self_args = [] || lf.kind <> Curried then raise Exit;
    (* the parameters every self call passes unchanged keep their binding *)
    let varying =
      List.mapi
        (fun i (p, k) ->
          let same args = match List.nth args i with Lvar v -> Ident.same v p | _ -> false in
          if List.for_all same !self_args then None else Some (p, k, Ident.create_local (Ident.name p)))
        lf.params
    in
    let invariant =
      List.filter_map (fun (o, (p, _)) -> if o = None then Some p else None) (List.combine varying lf.params)
    in
    (* it applies a closure that a call site can know: an invariant parameter, or a parameter
       of the enclosing function (a local loop, once substituted into it) *)
    let free = free_variables (Lfunction lf) in
    let rec applies l =
      match l with
      | Lapply { ap_func = Lvar f; _ }
        when List.exists (Ident.same f) invariant || (Ident.Set.mem f free && List.exists (Ident.same f) outer) -> true
      | _ ->
          let found = ref false in
          iter_head_constructor (fun l -> if not !found && applies l then found := true) l;
          !found
    in
    if not (applies lf.body) then raise Exit;
    let mut =
      List.filter_map (function Some (p, _, v) -> Some (p, v) | None -> None) varying
    in
    let rec subst l =
      match l with
      | Lvar v -> (
          match List.find_opt (fun (p, _) -> Ident.same p v) mut with Some (_, m) -> Lmutvar m | None -> l)
      | _ -> shallow_map subst l
    in
    let exit = next_raise_count () in
    let result l = Lstaticraise (exit, [ l ]) in
    (* the loop body for a tail expression: assignments for a self call, else an exit *)
    let rec tail l =
      if not (mentions id l) then result (subst l)
      else
        match l with
        | Lapply { ap_args; _ } ->
            let temps =
              List.filter_map
                (fun (o, a) -> Option.map (fun (_, k, v) -> (v, k, Ident.create_local "arg", a)) o)
                (List.combine varying ap_args)
            in
            let assigns =
              List.fold_right (fun (v, _, t, _) acc -> Lsequence (Lassign (v, Lvar t), acc)) temps lambda_unit
            in
            (* right to left: the last argument is bound outermost *)
            List.fold_left (fun acc (_, k, t, a) -> Llet (Strict, k, t, subst a, acc)) assigns temps
        | Lifthenelse (c, a, b) -> Lifthenelse (subst c, tail a, tail b)
        | Lsequence (a, b) -> Lsequence (subst a, tail b)
        | Llet (str, k, x, d, b) -> Llet (str, k, x, subst d, tail b)
        | Lmutlet (k, x, d, b) -> Lmutlet (k, x, subst d, tail b)
        | Lstaticcatch (b, ids, h) -> Lstaticcatch (tail b, ids, tail h)
        | Lswitch (e, sw, loc) ->
            Lswitch
              ( subst e,
                { sw with
                  sw_consts = List.map (fun (i, a) -> (i, tail a)) sw.sw_consts;
                  sw_blocks = List.map (fun (i, a) -> (i, tail a)) sw.sw_blocks;
                  sw_failaction = Option.map tail sw.sw_failaction },
                loc )
        | Lstringswitch (e, cases, d, loc) ->
            Lstringswitch (subst e, List.map (fun (c, a) -> (c, tail a)) cases, Option.map tail d, loc)
        | Lprim (Psequor, [ a; b ], _) -> Lifthenelse (subst a, result (const_bool true), tail b)
        | Lprim (Psequand, [ a; b ], _) -> Lifthenelse (subst a, tail b, result (const_bool false))
        (* a self call in a try handler: a static exit cannot leave a try *)
        | _ -> raise Exit
    in
    let r = Ident.create_local "res" in
    let loop =
      Lstaticcatch (Lwhile (const_bool true, tail lf.body), (exit, [ (r, lf.return) ]), Lvar r)
    in
    let body =
      List.fold_right
        (fun o acc -> match o with Some (p, k, v) -> Lmutlet (k, v, Lvar p, acc) | None -> acc)
        varying loop
    in
    lfunction' ~kind:lf.kind ~params:lf.params ~return:lf.return ~body ~attr:lf.attr ~loc:lf.loc
  in
  let try_loop id outer lf = if size_ok lf.body then (try Some (loop_of id outer lf) with Exit -> None) else None in
  (* [cont] with its single full call of [id] replaced by the function's body *)
  let substitute_call id (lf : lfunction) cont =
    let calls = ref 0 and other = ref false in
    (* the call must be in tail position, as ocamlopt's frame of the function is then gone *)
    let rec count tail l =
      match l with
      | Lapply { ap_func = Lvar v; ap_args; _ } when Ident.same v id ->
          if not tail || List.length ap_args <> List.length lf.params then other := true else incr calls;
          List.iter (count false) ap_args
      | Lvar v when Ident.same v id -> other := true
      | Lifthenelse (c, a, b) -> count false c; count tail a; count tail b
      | Lsequence (a, b) -> count false a; count tail b
      | Llet (_, _, _, d, b) | Lmutlet (_, _, d, b) -> count false d; count tail b
      | _ -> iter_head_constructor (count false) l
    in
    count true cont;
    if !calls <> 1 || !other then None
    else
      let rec go l =
        match l with
        | Lapply { ap_func = Lvar v; ap_args; _ } when Ident.same v id ->
            (* right to left, as the call would evaluate them *)
            List.fold_left
              (fun acc ((p, k), a) -> Llet (Strict, k, p, a, acc))
              lf.body (List.combine lf.params ap_args)
        | _ -> shallow_map go l
      in
      Some (go cont)
  in
  (* outer: the enclosing function's parameters; tail: whether lam is in tail position in it *)
  let params (lf : lfunction) = List.map fst lf.params in
  let rec map outer tail lam =
    match lam with
    | Lletrec (bindings, body) -> (
        let bindings = List.map (fun { id; def } -> { id; def = map_lfunction (map (params def) true) def }) bindings in
        let body = map outer tail body in
        (* in dependency order: a binding that refers to no other of the group goes first *)
        let split bindings =
          match
            List.partition
              (fun { id; def } ->
                List.for_all
                  (fun { id = id'; _ } -> Ident.same id id' || not (mentions id' (Lfunction def)))
                  bindings)
              bindings
          with
          | [], rest -> `Group rest
          | b :: _, _ -> `First (b, List.filter (fun b' -> b' != b) bindings)
        in
        let rec build bindings =
          match bindings with
          | [] -> body
          | _ -> (
              match split bindings with
              | `Group rest -> Lletrec (rest, body)
              | `First ({ id; def }, rest) -> (
                  let cont = build rest in
                  if not (mentions id (Lfunction def)) then Llet (Strict, Pgenval, id, Lfunction def, cont)
                  else
                    match try_loop id outer def with
                    | None -> Lletrec ([ { id; def } ], cont)
                    | Some lf -> (
                        match if tail then substitute_call id lf cont else None with
                        | Some l ->
                            hinted_scopes :=
                              Debuginfo.Scoped_location.string_of_scoped_location lf.loc :: !hinted_scopes;
                            l
                        (* a local loop not substituted gains nothing: keep it as it was *)
                        | None when outer <> [] -> Lletrec ([ { id; def } ], cont)
                        | None -> Llet (Strict, Pgenval, id, Lfunction lf, cont))))
        in
        build bindings)
    | Lfunction lf -> Lfunction (map_lfunction (map (params lf) true) lf)
    | Llet (str, k, x, d, b) -> Llet (str, k, x, map outer false d, map outer tail b)
    | Lmutlet (k, x, d, b) -> Lmutlet (k, x, map outer false d, map outer tail b)
    | Lsequence (a, b) -> Lsequence (map outer false a, map outer tail b)
    | Lifthenelse (c, a, b) -> Lifthenelse (map outer false c, map outer tail a, map outer tail b)
    | _ -> shallow_map (map outer false) lam
  in
  map [] false lam

(* Lambda lifting. A local let rec function that does not escape (every occurrence of it is an
   application to all its parameters) would be a closure allocated each time its enclosing
   function runs, its free variables read from it. It becomes a function of the toplevel group
   it is in instead, taking its free variables as extra parameters, last: the closure of that
   group is built once, and the function is closed. A free variable defined outside the
   enclosing toplevel function stays free, as do the functions lifted already. The function is
   not lifted if a free variable is mutable, or is a local function that is not lifted (as a
   parameter, its calls would no longer be direct). Its body is unchanged (its locations and
   scopes too, so backtraces are), and so is the order in which its calls evaluate their
   arguments (the extra ones are variables). The enclosing function no longer defines a
   function, so Closure may now inline it, where ocamlopt would not: its scope is hinted, as
   mark_iterators's are, and the lifted functions keep their own let rec group for tail calls
   (lifted_groups). Self tail calls pass the extra parameters unchanged, so they stay loops. *)
let lift_max_extra = 8
let lift_max_params = 12

let lift_local_functions lam =
  let open Lambda in
  let group_ids = ref 0 in
  let new_group ids =
    incr group_ids;
    List.iter (fun id -> Hashtbl.replace lifted_groups (Compilenv.make_symbol (Some (Ident.unique_name id))) !group_ids) ids
  in
  (* whether l calls one of vars (a function that calls a closure it captures, as AWFY's harness
     loop does, measured slower on HotSpot as a lifted function: see unbox_closures) *)
  let applies_one_of vars l =
    let rec go l =
      match l with
      | Lapply { ap_func = Lvar f; _ } when List.exists (Ident.same f) vars -> raise Exit
      | _ -> iter_head_constructor go l
    in
    try go l; false with Exit -> true
  in
  (* the functions lifted out of the current toplevel function *)
  let lifted = ref [] in
  (* every occurrence of a function of the group is an application to all its parameters *)
  let full_applications arity l =
    let rec go l =
      match l with
      | Lvar v when Ident.Map.mem v arity -> raise Exit
      | Lapply { ap_func = Lvar v; ap_args; _ } when Ident.Map.mem v arity ->
          if List.length ap_args <> Ident.Map.find v arity then raise Exit;
          List.iter go ap_args
      | _ -> iter_head_constructor go l
    in
    try go l; true with Exit -> false
  in
  let rec add_args extra l =
    match l with
    | Lapply ({ ap_func = Lvar v; ap_args; _ } as ap) when Ident.Map.mem v extra ->
        Lapply { ap with ap_args = List.map (add_args extra) ap_args @ Ident.Map.find v extra }
    | _ -> shallow_map (add_args extra) l
  in
  (* Inside a toplevel function: kinds of the variables bound in it, those that are mutable, and
     those bound to local functions that are not lifted. encl: the enclosing function's loc. *)
  let add_kinds kinds l = List.fold_left (fun m (x, k) -> Ident.Map.add x k m) kinds l in
  let cells = ref Ident.Set.empty in
  let rec inner ((kinds, mut, funs) as ctx) encl l =
    match l with
    | Lfunction lf -> Lfunction (in_function ctx lf)
    | Llet (str, k, x, d, b) ->
        (match d with Lprim (Pmakeblock (0, Mutable, _), [ _ ], _) -> cells := Ident.Set.add x !cells | _ -> ());
        let funs' = match d with Lfunction _ -> Ident.Set.add x funs | _ -> funs in
        let d = inner ctx encl d in
        Llet (str, k, x, d, inner (Ident.Map.add x k kinds, mut, funs') encl b)
    | Lmutlet (k, x, d, b) ->
        Lmutlet (k, x, inner ctx encl d, inner (kinds, Ident.Set.add x mut, funs) encl b)
    | Lfor (x, lo, hi, dir, b) ->
        Lfor (x, inner ctx encl lo, inner ctx encl hi, dir, inner (Ident.Map.add x Pintval kinds, mut, funs) encl b)
    | Lstaticcatch (b, (n, ids), h) ->
        Lstaticcatch (inner ctx encl b, (n, ids), inner (add_kinds kinds ids, mut, funs) encl h)
    | Ltrywith (b, x, h) -> Ltrywith (inner ctx encl b, x, inner (Ident.Map.add x Pgenval kinds, mut, funs) encl h)
    | Lletrec (bs, body) -> (
        match lift ctx encl bs body with
        | Some l -> l
        | None ->
            let ids = List.map (fun { id; _ } -> id) bs in
            let ctx =
              ( add_kinds kinds (List.map (fun id -> (id, Pgenval)) ids),
                mut,
                List.fold_left (fun s id -> Ident.Set.add id s) funs ids )
            in
            Lletrec (List.map (fun { id; def } -> { id; def = in_function ctx def }) bs, inner ctx encl body))
    | _ -> shallow_map (inner ctx encl) l
  and in_function (kinds, mut, funs) (lf : lfunction) =
    let body = inner (add_kinds kinds lf.params, mut, funs) (Some lf.loc) lf.body in
    lfunction' ~kind:lf.kind ~params:lf.params ~return:lf.return ~body ~attr:lf.attr ~loc:lf.loc
  and lift (kinds, mut, funs) encl bs body =
    let ids = List.map (fun { id; _ } -> id) bs in
    let free =
      Ident.Set.diff (free_variables (Lletrec (bs, lambda_unit))) (Ident.Set.of_list ids)
    in
    (* the free variables bound inside the toplevel function *)
    let extra = List.filter (fun v -> Ident.Map.mem v kinds || Ident.Set.mem v mut) (Ident.Set.elements free) in
    let arity =
      List.fold_left (fun m { id; def } -> Ident.Map.add id (List.length def.params) m) Ident.Map.empty bs
    in
    if
      List.exists (fun v -> Ident.Set.mem v mut || Ident.Set.mem v funs) extra
      || List.length extra > lift_max_extra
      || List.exists
           (fun { def; _ } ->
             def.kind <> Curried || def.attr.stub || def.attr.is_a_functor
             || List.length def.params + List.length extra > lift_max_params)
           bs
      || not (List.for_all (fun { def; _ } -> full_applications arity def.body) bs && full_applications arity body)
      || List.exists (fun { def; _ } -> applies_one_of extra def.body) bs
    then None
    else begin
      let args = List.map (fun v -> Lvar v) extra in
      let calls = List.fold_left (fun m id -> Ident.Map.add id args m) Ident.Map.empty ids in
      new_group ids;
      List.iter
        (fun { id; def } ->
          let fresh = List.map (fun v -> (v, Ident.rename v)) extra in
          let renaming = List.fold_left (fun m (v, v') -> Ident.Map.add v v' m) Ident.Map.empty fresh in
          let body' = rename renaming (add_args calls def.body) in
          let params = def.params @ List.map (fun (v, v') -> (v', Ident.Map.find v kinds)) fresh in
          List.iter (fun (v, v') -> if Ident.Set.mem v !cells then Hashtbl.replace ref_params v' ()) fresh;
          let def =
            lfunction' ~kind:def.kind ~params ~return:def.return ~body:body' ~attr:def.attr ~loc:def.loc
          in
          (* defined at toplevel: what it defines may be lifted, with its own variables *)
          let def = in_function (Ident.Map.empty, Ident.Set.empty, Ident.Set.empty) def in
          lifted := { id; def } :: !lifted)
        bs;
      Option.iter
        (fun loc -> hinted_scopes := Debuginfo.Scoped_location.string_of_scoped_location loc :: !hinted_scopes)
        encl;
      Some (inner (kinds, mut, funs) encl (add_args calls body))
    end
  in
  (* each toplevel function (built once), with what it lifts: in its group if they refer to it
     (as the group it was in, for tail calls), else in a group of their own just before it *)
  let empty = (Ident.Map.empty, Ident.Set.empty, Ident.Set.empty) in
  let lifted_from fns =
    lifted := [];
    let fns = List.map (in_function empty) fns in
    let l = List.rev !lifted in
    lifted := [];
    (fns, l)
  in
  let mentions_any ids l =
    List.exists (fun { def; _ } -> List.exists (fun id -> Ident.Set.mem id (free_variables (Lfunction def))) ids) l
  in
  let rec top l =
    match l with
    | Llet (str, k, x, Lfunction lf, b) -> (
        let b = top b in
        match lifted_from [ lf ] with
        | [ lf ], [] -> Llet (str, k, x, Lfunction lf, b)
        | [ lf ], l when mentions_any [ x ] l -> new_group [ x ]; Lletrec ({ id = x; def = lf } :: l, b)
        | [ lf ], l -> Lletrec (l, Llet (str, k, x, Lfunction lf, b))
        | _ -> assert false)
    | Lletrec (bs, b) -> (
        let ids = List.map (fun { id; _ } -> id) bs in
        let b = top b in
        match lifted_from (List.map (fun { def; _ } -> def) bs) with
        | fns, l ->
            let bs = List.map2 (fun id def -> { id; def }) ids fns in
            if l = [] then Lletrec (bs, b)
            else if mentions_any ids l then begin new_group ids; Lletrec (bs @ l, b) end
            else Lletrec (l, Lletrec (bs, b)))
    | Lfunction lf -> (
        match lifted_from [ lf ] with
        | [ lf ], [] -> Lfunction lf
        | [ lf ], l -> Lletrec (l, Lfunction lf)
        | _ -> assert false)
    | _ -> shallow_map top l
  in
  top lam

(* Marks the locations of the calls in tail position of a function (see tail_mark). *)
let mark_tail_calls lam =
  let open Lambda in
  let mark (loc : scoped_location) : scoped_location =
    match loc with
    | Loc_known { loc; scopes } ->
        (* both ends: Debuginfo uses the end only when its file is the start's *)
        let mark_pos (p : Lexing.position) = { p with pos_fname = p.pos_fname ^ tail_mark } in
        Debuginfo.Scoped_location.of_location ~scopes
          { loc with loc_start = mark_pos loc.loc_start; loc_end = mark_pos loc.loc_end }
    | Loc_unknown -> loc
  in
  let rec go tail l =
    match l with
    | Lfunction lf ->
        Lfunction (lfunction' ~kind:lf.kind ~params:lf.params ~return:lf.return ~body:(go true lf.body)
                     ~attr:lf.attr ~loc:lf.loc)
    | Lletrec (bs, b) -> Lletrec (List.map (fun { id; def } -> { id; def = map_lfunction (go true) def }) bs, go tail b)
    | Lapply ap ->
        Lapply
          { ap with
            ap_func = go false ap.ap_func;
            ap_args = List.map (go false) ap.ap_args;
            ap_loc = (if tail then mark ap.ap_loc else ap.ap_loc) }
    | Lifthenelse (c, a, b) -> Lifthenelse (go false c, go tail a, go tail b)
    | Lsequence (a, b) -> Lsequence (go false a, go tail b)
    | Llet (str, k, x, d, b) -> Llet (str, k, x, go false d, go tail b)
    | Lmutlet (k, x, d, b) -> Lmutlet (k, x, go false d, go tail b)
    | Lstaticcatch (b, ids, h) -> Lstaticcatch (go tail b, ids, go tail h)
    | Ltrywith (b, x, h) -> Ltrywith (go false b, x, go tail h)
    | Lswitch (e, sw, loc) ->
        Lswitch
          ( go false e,
            { sw with
              sw_consts = List.map (fun (i, a) -> (i, go tail a)) sw.sw_consts;
              sw_blocks = List.map (fun (i, a) -> (i, go tail a)) sw.sw_blocks;
              sw_failaction = Option.map (go tail) sw.sw_failaction },
            loc )
    | Lstringswitch (e, cases, d, loc) ->
        Lstringswitch (go false e, List.map (fun (c, a) -> (c, go tail a)) cases, Option.map (go tail) d, loc)
    | Lprim (((Psequor | Psequand) as p), [ a; b ], loc) -> Lprim (p, [ go false a; go tail b ], loc)
    | _ -> shallow_map (go false) l
  in
  go false lam

let iterator_max_size = 80
let forwarder_max_size = 8

let mark_iterators lam =
  let open Lambda in
  (* the unit's functions marked so far: a function that passes a parameter on to one of them
     (List.map to its loop, map_dps) is marked too, up to an iterator's size *)
  let marked = ref [] in
  let is_iterator (lf : lfunction) =
    let size = ref 0 and applies = ref false and forwards = ref false and to_iterator = ref false in
    let param = function Lvar p -> List.exists (fun (q, _) -> Ident.same p q) lf.params | _ -> false in
    let rec go in_loop lam =
      incr size;
      if !size > iterator_max_size then raise Exit;
      match lam with
      (* Closure does not inline functions that define functions *)
      | Lfunction _ | Lletrec _ -> raise Exit
      | Lapply { ap_func; ap_args; _ } ->
          if in_loop && param ap_func then applies := true;
          if List.exists param ap_args then begin
            forwards := true;
            match ap_func with
            | Lvar g when List.exists (Ident.same g) !marked -> to_iterator := true
            | _ -> ()
          end;
          iter_head_constructor (go in_loop) lam
      | Lwhile (c, b) -> go true c; go true b
      | Lfor (_, lo, hi, _, b) -> go in_loop lo; go in_loop hi; go true b
      | _ -> iter_head_constructor (go in_loop) lam
    in
    (* Some hinted: marked; hinted unless it is a plain forwarder, small and without functions,
       which Closure inlines in ocamlopt's code too *)
    if lf.attr.inline = Default_inline && (not lf.attr.stub) && (not lf.attr.is_a_functor) then
      match go false lf.body with
      | () ->
          if !applies || !to_iterator || Vector_opt.constructor lf then Some true
          else if !forwards && !size <= forwarder_max_size then Some false
          else None
      | exception Exit -> None
    else None
  in
  let rec map lam =
    match lam with
    | Lfunction lf ->
        let body = map lf.body in
        let attr =
          match is_iterator lf with
          | Some hinted ->
              if hinted then
                hinted_scopes := Debuginfo.Scoped_location.string_of_scoped_location lf.loc :: !hinted_scopes;
              { lf.attr with inline = Hint_inline }
          | None -> lf.attr
        in
        lfunction ~kind:lf.kind ~params:lf.params ~return:lf.return ~body ~attr ~loc:lf.loc
    | Llet (str, k, id, (Lfunction _ as d), body) ->
        (* the definition first: the body's functions may forward to it *)
        let d = map d in
        (match d with Lfunction { attr = { inline = Hint_inline; _ }; _ } -> marked := id :: !marked | _ -> ());
        Llet (str, k, id, d, map body)
    | _ -> shallow_map map lam
  in
  map lam

(* From Lambda on: the unit's Java class (and its .cmx, .jdeps), for a typed structure and its
   coercion to the unit's interface. *)
let rec compile_typed direct_prims ~modname ~output_prefix ~ppf_dump (structure, coercion) =
      Compilenv.reset modname;
      (* Closure, as ocamlopt without Flambda (Flambda is not supported) *)
      if Config.flambda then failwith "ocamljc: built with a Flambda compiler; use a non-Flambda switch";
      Clflags.use_inlining_arguments_set Clflags.classic_arguments;
      scan_float_records structure;
      scan_record_sites structure;
      Trec_layout.reset ();
      Hashtbl.reset other_sites;
      Hashtbl.reset other_array_sites;
      Hashtbl.reset other_param_arrays;
      other_sites_loaded := false;
      Hashtbl.reset unit_lines;
      Hashtbl.reset imported_functors;
      let program = Translmod.transl_store_implementation modname (structure, coercion) in
      hinted_scopes := [];
      Hashtbl.reset lifted_groups;
      Hashtbl.reset ref_params;
      let program =
        { program with
          Lambda.code =
            mark_iterators
              (mark_tail_calls (lift_local_functions
                    (loopify
                       (prune_modules ~module_ident:program.Lambda.module_ident
                          ~exported:(match coercion with Typedtree.Tcoerce_structure (l, _) -> List.length l | _ -> max_int)
                        @@ Functor_inline.run ~import:imported_functor ~module_ident:program.Lambda.module_ident
                          ~int_types:(function
                            | Debuginfo.Scoped_location.Loc_known { loc; _ } -> Hashtbl.find_opt application_ints (loc_key loc)
                            | Loc_unknown -> None)
                          (Simplif.simplify_lambda program.Lambda.code))))) }
      in
      if !Clflags.dump_lambda then Format.eprintf "%a@." Printlambda.lambda program.Lambda.code;
      Ident.Set.iter Compilenv.require_global program.required_globals;
      let clambda =
        Closure_middle_end.lambda_to_clambda ~backend ~prefixname:output_prefix ~ppf_dump program
      in
      (* every unit in the load path: inlined code can refer to units not imported here *)
      let units files =
        List.filter_map
          (fun f -> if Filename.check_suffix f ".cmi" then Some (String.capitalize_ascii (Filename.chop_suffix f ".cmi")) else None)
          files
      in
      let visible_units =
        modname
        :: List.concat_map (fun d -> units (Load_path.Dir.files d)) (Load_path.get_visible ())
        @ List.concat_map
            (fun dir -> match Sys.readdir dir with files -> units (Array.to_list files) | exception Sys_error _ -> [])
            (Load_path.get_paths ()).hidden
      in
      let required = List.map Ident.name (Ident.Set.elements program.required_globals) in
      emit_unit ~outdir:!outdir ~unit_name:modname ~visible_units ~required ~direct_prims clambda;
      Compilenv.save_unit_info (output_prefix ^ ".cmx")

and compile_impl direct_prims source_file output_prefix =
  Compile_common.with_info ~native:true ~tool_name:"ocamljc" ~dump_ext:"cmx"
    (Unit_info.make ~source_file Impl output_prefix)
  @@ fun info ->
  Compile_common.implementation info ~backend:(fun info typed ->
      compile_typed direct_prims ~modname:(Unit_info.modname info.target) ~output_prefix ~ppf_dump:info.ppf_dump
        (typed.Typedtree.structure, typed.coercion))

(* A structure's signature as ocamlc saves it for a unit without an .mli: the items a later one
   of the same name (and namespace) shadows left out (let x = ref 0 ... let x () = !x). *)
let unshadowed (sg : Types.signature) =
  let seen = Hashtbl.create 64 in
  let key (it : Types.signature_item) =
    match it with
    | Sig_value (id, _, _) -> ("v", Ident.name id)
    | Sig_type (id, _, _, _) -> ("t", Ident.name id)
    | Sig_typext (id, _, _, _) -> ("e", Ident.name id)
    | Sig_module (id, _, _, _, _) -> ("m", Ident.name id)
    | Sig_modtype (id, _, _) -> ("mt", Ident.name id)
    | Sig_class (id, _, _, _) -> ("c", Ident.name id)
    | Sig_class_type (id, _, _, _) -> ("ct", Ident.name id)
  in
  List.fold_left
    (fun acc it ->
      let k = key it in
      if Hashtbl.mem seen k then acc else (Hashtbl.add seen k (); it :: acc))
    [] (List.rev sg)

(* Moves the identifier stamp counter past the stamps of the identifiers a typed tree binds or
   refers to (see compile_cmt). *)
let skip_stamps (str : Typedtree.structure) =
  let max = ref 0 in
  let note id =
    let u = Ident.unique_name id in
    match String.rindex_opt u '_' with
    | Some i -> (
        match int_of_string_opt (String.sub u (i + 1) (String.length u - i - 1)) with
        | Some n when n > !max -> max := n
        | _ -> ())
    | None -> ()
  in
  let rec note_path (p : Path.t) =
    match p with
    | Pident id -> note id
    | Pdot (p, _) | Pextra_ty (p, _) -> note_path p
    | Papply (a, b) -> note_path a; note_path b
  in
  let open Typedtree in
  let d = Tast_iterator.default_iterator in
  let it =
    {
      d with
      pat =
        (fun (type k) sub (p : k general_pattern) ->
          (match p.pat_desc with Tpat_var (id, _, _) -> note id | Tpat_alias (_, id, _, _, _) -> note id | _ -> ());
          d.pat sub p);
      expr =
        (fun sub e ->
          (match e.exp_desc with
           | Texp_ident (p, _, _) -> note_path p
           | Texp_function (params, _) -> List.iter (fun fp -> note fp.fp_param) params
           | Texp_for (id, _, _, _, _, _) -> note id
           | Texp_instvar (_, p, _) | Texp_setinstvar (_, p, _, _) -> note_path p
           | _ -> ());
          d.expr sub e);
      module_expr =
        (fun sub m ->
          (match m.mod_desc with
           | Tmod_ident (p, _) -> note_path p
           | Tmod_functor (Named (Some id, _, _), _) -> note id
           | _ -> ());
          d.module_expr sub m);
      module_binding = (fun sub mb -> Option.iter note mb.mb_id; d.module_binding sub mb);
      value_description = (fun sub v -> note v.val_id; d.value_description sub v);
      extension_constructor = (fun sub x -> note x.ext_id; d.extension_constructor sub x);
      class_structure =
        (fun sub c ->
          Types.Meths.iter (fun _ id -> note id) c.cstr_meths;
          d.class_structure sub c);
      class_field =
        (fun sub f ->
          (match f.cf_desc with Tcf_val (_, _, id, _, _) -> note id | _ -> ());
          d.class_field sub f);
    }
  in
  it.structure it str;
  let target = !max in
  let rec go () =
    let u = Ident.unique_name (Ident.create_local "skip") in (* skip_N *)
    if int_of_string (String.sub u 5 (String.length u - 5)) <= target then go ()
  in
  go ()

(* A unit typed by ocamlc (dune, an opam package): its .cmt holds the typed tree after ppx and
   with the flags it was compiled with, its environments reduced to summaries. They are rebuilt
   from the .cmi files in the load path (the -I directories, where the tool puts the .cmi files
   next to ocamljc's .cmx), and the coercion to the unit's .cmi is computed again, as
   Typemod.type_implementation does. Modules linked only through an alias (required globals,
   recorded while typing) are not known here: the tool links the units the .bc links. *)
let compile_cmt direct_prims cmt_file output_prefix =
  let cmt = Cmt_format.read_cmt cmt_file in
  let modname = cmt.Cmt_format.cmt_modname in
  let structure =
    match cmt.cmt_annots with
    | Implementation s -> s
    | _ -> failwith ("ocamljc: " ^ cmt_file ^ " is not the .cmt of an implementation")
  in
  (* Interpret artifact flags in a fresh scope, retaining the driver's
     explicit debug/typing settings but never a previous artifact's flags. *)
  let debug = !Clflags.debug in
  let flags =
    [ Clflags.classic, false; Clflags.recursive_types, false;
      Clflags.unsafe, false; Clflags.noassert, false;
      Clflags.principal, !Clflags.principal;
      Clflags.debug, debug;
      Clflags.no_alias_deps, !Clflags.no_alias_deps ]
  in
  let saved = List.map (fun (flag, _) -> flag, !flag) flags in
  let set_flags = List.iter (fun (flag, value) -> flag := value) in
  Fun.protect ~finally:(fun () -> set_flags saved) @@ fun () ->
  set_flags flags;
  Array.iter
    (function
      | "-nolabels" -> Clflags.classic := true
      | "-labels" | "-modern" -> Clflags.classic := false
      | "-rectypes" -> Clflags.recursive_types := true
      | "-no-rectypes" -> Clflags.recursive_types := false
      | "-principal" -> Clflags.principal := true
      | "-no-principal" -> Clflags.principal := false
      | "-unsafe" -> Clflags.unsafe := true
      | "-noassert" -> Clflags.noassert := true
      | "-g" -> Clflags.debug := true
      | "-no-g" -> Clflags.debug := debug
      | "-no-alias-deps" -> Clflags.no_alias_deps := true
      | "-alias-deps" -> Clflags.no_alias_deps := false
      | _ -> ())
    cmt.cmt_args;
  (* The typed tree's identifiers have the stamps of the process that wrote the .cmt; those made
     from here on (pattern matching's, Closure's) must not reuse them: local identifiers are
     compared by stamp, and a collision substitutes one variable for another. *)
  skip_stamps structure;
  init_path ();
  (* then the directories it was typed with (the interfaces of libraries it mentions but the
     program does not link, aliases only), after those given: theirs hold ocamlopt's .cmx files *)
  let dir d = if Filename.is_relative d then Filename.concat cmt.cmt_builddir d else d in
  List.iter
    (fun d -> let d = dir d in if Sys.file_exists d && Sys.is_directory d then Load_path.append_dir (listing d))
    (cmt.cmt_loadpath.visible @ cmt.cmt_loadpath.hidden);
  (* the unit being compiled, named as the .cmt names it (Unit_info derives the name from the
     prefix's basename: dune's wrapped modules such as Lib__Foo keep their capitalisation) *)
  let source_file = Option.value cmt.cmt_sourcefile ~default:cmt_file in
  Env.set_current_unit
    (Unit_info.make ~check_modname:false ~source_file Impl
       (Filename.concat (Filename.dirname output_prefix) modname));
  Envaux.reset_cache ();
  let rebuild = { Tast_mapper.default with env = (fun _ e -> Envaux.env_of_only_summary e) } in
  let structure = rebuild.structure rebuild structure in
  let initial_env = Envaux.env_of_only_summary cmt.cmt_initial_env in
  let cmi =
    try Load_path.find_normalized (String.uncapitalize_ascii modname ^ ".cmi")
    with Not_found ->
      (* a library's private module whose .cmi was not installed (topkg packages install only
         the public ones): written from the typed tree, as ocamlc wrote it for a unit without
         an .mli; the units that use it read it from the output directory *)
      let path = Filename.concat !outdir (String.uncapitalize_ascii modname ^ ".cmi") in
      let cmti = Filename.remove_extension cmt_file ^ ".cmti" in
      let sg =
        if Sys.file_exists cmti then
          (* its interface, from the .mli's typed tree *)
          match (Cmt_format.read_cmt cmti).cmt_annots with
          | Interface s -> s.sig_type
          | _ -> structure.str_type
        else unshadowed structure.str_type
      in
      ignore (Env.save_signature ~alerts:Misc.Stdlib.String.Map.empty sg (Unit_info.Artifact.from_filename path));
      path
  in
  let intf = Env.read_signature (Unit_info.Artifact.from_filename cmi) in
  let coercion, _ =
    Includemod.compunit initial_env ~mark:false cmt_file structure.str_type cmi intf
      (Shape.leaf (Shape.Uid.of_compilation_unit_id (Ident.create_persistent modname)))
  in
  compile_typed direct_prims ~modname ~output_prefix ~ppf_dump:Format.err_formatter (structure, coercion);
  (* Inlining can remove an import from the generated Java entirely. Keep the
     compiler's imports separately from the initialisation graph in .jdeps. *)
  let ui = Compilenv.current_unit_infos () in
  Out_channel.with_open_bin (output_prefix ^ ".imports") (fun oc ->
      List.iter (fun (name, _) -> Printf.fprintf oc "%s\n" name)
        (cmt.cmt_imports @ ui.ui_imports_cmi @ ui.ui_imports_cmx))

(* Main.java: initialises, in the order of [order], the units reachable from [roots] through
   the .jdeps files (in the output directory and the load path), as ocamlopt links only the
   library units a program uses. *)
let write_main ?map_file order roots =
  let dirs = !outdir :: !Clflags.include_dirs in
  let deps u =
    let f = class_of_unit u ^ ".jdeps" in
    match List.find_opt (fun d -> Sys.file_exists (Filename.concat d f)) dirs with
    | Some d ->
        In_channel.with_open_text (Filename.concat d f) In_channel.input_lines
        |> List.filter (fun l -> l <> "")
    | None -> failwith ("ocamljc: no " ^ f ^ " (compile " ^ u ^ " first)")
  in
  let needed = Hashtbl.create 64 in
  let rec visit u =
    if not (Hashtbl.mem needed u) then begin
      Hashtbl.add needed u ();
      List.iter visit (deps u)
    end
  in
  List.iter visit roots;
  Hashtbl.iter
    (fun u () -> if not (List.mem u order) then failwith ("ocamljc: unit " ^ u ^ " missing from -main"))
    needed;
  let units = List.filter (Hashtbl.mem needed) order in
  let inits =
    String.concat "\n"
      (List.mapi (fun i u -> Printf.sprintf "%s.init(); NatDynlink.inited(%d);" (class_of_unit u) (i + 1)) units)
  in
  (* Dynlink's view of the program (caml_natdynlink_getmap, as ocamlopt's caml_globals_map): each
     unit with its interface's and its .cmx's CRCs, which plugins' imports are checked against *)
  let global_map =
    List.concat_map
      (fun u ->
        let f = String.uncapitalize_ascii u ^ ".cmx" in
        match List.find_opt (fun d -> Sys.file_exists (Filename.concat d f)) dirs with
        | None -> [ u; ""; "" ]
        | Some d -> (
            match Compilenv.read_unit_info (Filename.concat d f) with
            | exception _ -> [ u; ""; "" ]
            | ui, crc ->
                let intf =
                  match List.assoc_opt u ui.Cmx_format.ui_imports_cmi with
                  | Some (Some c) -> Digest.to_hex c
                  | _ -> ""
                in
                [ u; intf; Digest.to_hex crc ]))
      units
  in
  (* Project builds package the checksums alongside Main.class. An implementation
     edit then updates Dynlink without changing the initializer bytecode. *)
  let install_map =
    match map_file with
    | None ->
        Printf.sprintf "NatDynlink.setGlobalMap(new String[] {%s});"
          (String.concat ", " (List.map (fun x -> "\"" ^ x ^ "\"") global_map))
    | Some file ->
        Out_channel.with_open_bin file (fun oc ->
            List.iter (fun x -> Printf.fprintf oc "%s\n" x) global_map);
        "NatDynlink.loadGlobalMap(Main.class);"
  in
  write_java !outdir "Main" (Printf.sprintf
    "import org.ocaml4j.core.compiled.Rt;\n\
     import org.ocaml4j.core.compiled.NatDynlink;\n\n\
     public final class Main {\n\
     static {\n\
     %s\n\
     Rt.setStandardLibraryDefault(%s);\n\
     }\n\n\
     public static void main(String[] args) {\n\
     Rt.main(\"main\", args, () -> init());\n\
     }\n\n\
     /** The units' initialisers in link order (a library's, run by CompiledBridge). */\n\
     public static void init() {\n\
     %s\n\
     }\n\
     }\n"
    install_map
    (* the standard library location this program was linked with, as asmlink.ml embeds it *)
    (java_string (Option.value ~default:Config.standard_library_default !Clflags.standard_library_default))
    inits)

(* ocamljc -shared: a plugin's header (ocaml/dynheader, as the caml_plugin_header of ocamlopt's
   .cmxs: the units with their CRCs and imports, which Dynlink checks against the program) and
   ocaml/units.properties (unit to class), in the output directory; bin/ocamljc jars them with the
   classes (core's NatDynlink loads them). *)
let write_plugin_header units =
  let dir = Filename.concat !outdir "ocaml" in
  if not (Sys.file_exists dir) then Sys.mkdir dir 0o755;
  let dynunit (u, cmx) =
    let ui, crc = Compilenv.read_unit_info cmx in
    {
      Cmxs_format.dynu_name = u;
      dynu_crc = crc;
      dynu_imports_cmi = ui.Cmx_format.ui_imports_cmi;
      dynu_imports_cmx = ui.ui_imports_cmx;
      dynu_defines = ui.ui_defines;
    }
  in
  let header = { Cmxs_format.dynu_magic = Config.cmxs_magic_number; dynu_units = List.map dynunit units } in
  Out_channel.with_open_bin (Filename.concat dir "dynheader") (fun oc -> output_value oc header);
  Out_channel.with_open_bin (Filename.concat dir "units.properties") (fun oc ->
      List.iter (fun (u, _) -> Printf.fprintf oc "%s=%s\n" u (class_of_unit u)) units)

(* Compiling allocates a lot of short-lived data (AWFY's 113 KB of source: 470 MB). A 32 MB minor
   heap made that compilation 12% faster; larger ones did not help. OCAMLRUNPARAM overrides it. *)
let () = if Sys.getenv_opt "OCAMLRUNPARAM" = None then Gc.set { (Gc.get ()) with minor_heap_size = 4 * 1024 * 1024 }

let () =
  let direct_prims : direct_primitives = Hashtbl.create 512 in
  let map_file = ref None in
  let files = ref [] and main = ref None and name = ref None and link = ref None and shared = ref false in
  let print_imports = ref false in
  let spec =
    [
      ("-I", Arg.String (fun d -> Clflags.include_dirs := d :: !Clflags.include_dirs), "DIR  add DIR to the load path");
      ("-d", Arg.Set_string outdir, "DIR  output directory for classes, .cmi and .cmx files");
      ("-o", Arg.String (fun n -> name := Some n), "NAME  output prefix of the next file (stdlib__List)");
      ("-nostdlib", Arg.Set Clflags.no_std_include, " do not add the standard library directory");
      ("-jvm-emitter", Arg.Symbol (["direct"; "java"], (fun e -> emitter := if e = "java" then Java else Direct)),
       " how classes are written: by ocamljc itself (direct, the default), or as Java sources for javac (java)");
      ("-dlambda", Arg.Set Clflags.dump_lambda, " print the Lambda code given to Closure");
      ("-dclambda", Arg.Set Clflags.dump_clambda, " print Closure's output");
      ("-g", Arg.Set Clflags.debug, " keep inlined frames in backtraces (as ocamlopt -g)");
      ("-nocwd", Arg.Set Clflags.no_cwd, " do not add the current directory to the load path");
      ("-prims", Arg.String (load_prims direct_prims), "FILE  primitives to call directly (core's PrimitiveTable)");
      ("-pp", Arg.String (fun c -> Clflags.preprocessor := Some c), "CMD  preprocess sources with CMD");
      ("-nopervasives", Arg.Set Clflags.nopervasives, " do not open Stdlib");
      ("-open", Arg.String (fun m -> Clflags.open_modules := m :: !Clflags.open_modules), "M  open module M");
      ("-no-alias-deps", Arg.Set Clflags.no_alias_deps, " module aliases are not dependencies");
      ("-nolabels", Arg.Set Clflags.classic, " ignore labels");
      ("-strict-sequence", Arg.Set Clflags.strict_sequence, " left of a sequence must be unit");
      ("-principal", Arg.Set Clflags.principal, " principal typing");
      ("-w", Arg.String (fun s -> ignore (Warnings.parse_options false s)), "SPEC  warnings");
      ( "-main",
        Arg.String (fun s -> main := Some (String.split_on_char ',' s)),
        "UNITS  write Main.java: the link order (comma-separated); the units reachable from those compiled now and Std_exit are initialised" );
      ("-print-imports", Arg.Set print_imports,
       " print each .cmt's unit and the units it imports (a line each: UNIT IMPORT...), without compiling");
      ("-shared", Arg.Set shared, " write a plugin's header (ocaml/dynheader) for the units compiled now");
      ("-global-map", Arg.String (fun p -> map_file := Some p), "FILE  external Dynlink map for project -link");
      ( "-link",
        Arg.String (fun s -> link := Some (String.split_on_char ',' s)),
        "UNITS  write Main.java initialising exactly these units, in this order (the units of a .bc)" );
    ]
  in
  (* then every other ocamlopt option, so that programs build with their usual flags *)
  let module Options = Main_args.Make_optcomp_options (Main_args.Default.Optmain) in
  let spec = spec @ List.filter (fun (k, _, _) -> not (List.exists (fun (k', _, _) -> k = k') spec)) Options.list in
  Arg.parse spec
    (fun f ->
      let prefix =
        match !name with
        | Some n ->
            name := None;
            n
        | None -> Filename.remove_extension (Filename.basename f)
      in
      files := (f, Filename.concat !outdir prefix) :: !files)
    "ocamljc [options] files: compile OCaml to JVM classes";
  Clflags.native_code := true;
  (* the output directory first: its .cmx files shadow ocamlopt's in the library directories *)
  Clflags.include_dirs := !Clflags.include_dirs @ [ !outdir ];
  if !print_imports then begin
    (* what the project tool schedules parallel compilations by *)
    List.iter
      (fun (f, _) ->
        if Filename.check_suffix f ".cmt" then begin
          let cmt = Cmt_format.read_cmt f in
          print_string cmt.Cmt_format.cmt_modname;
          List.iter (fun (u, _) -> if u <> cmt.cmt_modname then (print_char ' '; print_string u)) cmt.cmt_imports;
          print_newline ()
        end)
      (List.rev !files);
    exit 0
  end;
  try
    List.iter
      (fun (f, prefix) ->
        init_path ();
        if Filename.check_suffix f ".mli" then
          (* Optcompile.interface, without the native compiler's library *)
          Compile_common.with_info ~native:true ~tool_name:"ocamlopt" ~dump_ext:"cmi"
            (Unit_info.make ~source_file:f Intf prefix) Compile_common.interface
        else if Filename.check_suffix f ".cmt" then compile_cmt direct_prims f prefix
        else compile_impl direct_prims f prefix)
      (List.rev !files);
    (* roots: the units compiled now, and Std_exit (at_exit functions, flushing) *)
    let compiled () =
      List.filter_map
        (fun (f, prefix) ->
          if Filename.check_suffix f ".mli" then None
          else if Filename.check_suffix f ".cmt" then
            Some (Cmt_format.read_cmt f).Cmt_format.cmt_modname
          else Some (String.capitalize_ascii (Filename.basename prefix)))
        (List.rev !files)
    in
    Option.iter
      (fun order -> write_main order (compiled () @ if List.mem "Std_exit" order then [ "Std_exit" ] else []))
      !main;
    Option.iter (fun order -> write_main ?map_file:!map_file order order) !link;
    if !shared then
      write_plugin_header
        (List.filter_map
           (fun (f, prefix) ->
             if Filename.check_suffix f ".mli" then None
             else
               let u =
                 if Filename.check_suffix f ".cmt" then (Cmt_format.read_cmt f).Cmt_format.cmt_modname
                 else String.capitalize_ascii (Filename.basename prefix)
               in
               Some (u, prefix ^ ".cmx"))
           (List.rev !files));
    if Sys.getenv_opt "OCAMLJC_LIST_JAVA" = Some "1" then
      Out_channel.with_open_bin (Filename.concat !outdir ".java-sources") (fun oc ->
          List.iter (fun name -> Printf.fprintf oc "%s\n" name) (List.rev !java_sources))
  with e ->
    Location.report_exception Format.err_formatter e;
    exit 2
