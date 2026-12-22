(* Typed record layouts (core's TRec): a record of 2 to 12 fields whose int fields are Java longs
   and the others Objects, in a class per layout. This module names the layouts, maps fields to the
   class's members, and writes a layout's class as Java text, which the emitter compiles (or javac,
   with -jvm-emitter java) into the output of each compilation that uses it.

   A layout (n, mask) has n fields, bit k of mask set when field k is a long. Up to 8 fields the
   class is TRec1_R<n>_<mask>, with fields l<k> or o<k> and accessors gl<k>, sl<k>, go<k>... From 9
   to 12 a class serves every mask with p Object and l long fields, TRec1_L<p>_<l>, with the mask in
   the object: its members are numbered by position among the fields of their sort, and the
   accessors take the mask, which they test, and the field's index, for the fallback.

   The classes are in the unnamed package, as the units' classes, and every output that allocates
   or reads a layout carries its class: a program can hold several copies, from separately compiled
   libraries, which the class path resolves to one. So the class a name denotes must not change:
   the 1 of TRec1 is the version of the definitions below, to be raised with any change to the
   members, their meaning or the base class's contract. Classes of different versions coexist; a
   record of one is read by another's accessors through the general fallback (Rt.fi<k>...), as
   one made by Marshal or Obj is.

   The list cell holding an int, R2_1, is core's TRec.R2_1: the runtime's helpers test for it. *)

let version = 1

(* The largest record of a class per mask, and the largest typed record (core's TRec.LARGE) *)
let small = 8
let max_fields = 12

type t = int * int

let long (_, mask) k = mask land (1 lsl k) <> 0

(* The number of long fields *)
let longs (n, mask) =
  let c = ref 0 in
  for k = 0 to n - 1 do if mask land (1 lsl k) <> 0 then incr c done;
  !c

(* Whether a record of this layout takes no more memory than the Block<n> of the same fields, on a
   64-bit JVM with compressed references: both have 20 bytes before their fields (header, tag, and
   Block's sidecar, the TRec's opts filling the tag's padding), a reference takes 4 bytes, a long 8,
   and objects are 8-byte aligned. A boxed int outside -128..127 is another 16 bytes. *)
let no_larger ((n, _) as l) =
  let align b = (b + 7) land lnot 7 in
  n <= small && align (20 + (4 * n) + (4 * longs l)) <= align (20 + (4 * n))

(* Field k's position among the fields of its sort (long or Object) *)
let rank (_, mask) k =
  let rec bits m = if m = 0 then 0 else (m land 1) + bits (m lsr 1) in
  let longs = bits (mask land ((1 lsl k) - 1)) in
  if mask land (1 lsl k) <> 0 then longs else k - longs

let in_core (n, mask) = n = 2 && mask = 1

let class_name ((n, mask) as l) =
  if in_core l then "TRec.R2_1"
  else if n <= small then Printf.sprintf "TRec%d_R%d_%d" version n mask
  else
    let objects = rank l n in
    Printf.sprintf "TRec%d_L%d_%d" version objects (n - objects)

(* The classes the current unit names, to be written with it *)
let used : (string, t) Hashtbl.t = Hashtbl.create 16

let reset () = Hashtbl.reset used

(* The class of a layout, for code that names it: one of the classes [requested] then returns *)
let use ((n, _) as l) =
  let name = class_name l in
  if not (in_core l) then
    (* a class of 9 or more fields is the same for every mask of its sorts: one of them *)
    Hashtbl.replace used name (if n <= small then l else (n, (1 lsl (n - rank l n)) - 1));
  name

let requested () = List.sort compare (Hashtbl.fold (fun name l acc -> (name, l) :: acc) used [])

(* The accessor [op] (gl, sl, go, ...) of field k *)
let access ((n, mask) as l) op k args =
  if n <= small then Printf.sprintf "%s.%s%d(%s)" (use l) op k (String.concat ", " args)
  else Printf.sprintf "%s.%s%d(%s, %d, %d)" (use l) op (rank l k) (String.concat ", " args) mask k

(* A record of this layout, from expressions of its fields' Java types. [options]: bit k set if field
   k may hold a bare option (TRec.opts). *)
let make ((n, mask) as l) ~options tag fields =
  let opts = ref 0 in
  for k = 0 to n - 1 do
    if options land (1 lsl k) <> 0 && not (long l k) then opts := !opts lor (1 lsl if n <= small then k else rank l k)
  done;
  if n <= small then
    Printf.sprintf "new %s(%d, %s%s)" (use l) tag (if !opts = 0 then "" else string_of_int !opts ^ ", ")
      (String.concat ", " fields)
  else
    let longs, objects = List.partition (fun (k, _) -> long l k) (List.mapi (fun k f -> (k, f)) fields) in
    Printf.sprintf "new %s(%d, %d, %d, %s)" (use l) tag mask !opts (String.concat ", " (List.map snd (objects @ longs)))

(* A record of this layout from boxed values, which are an ordinary block if one for an int field is
   not an int *)
let of_values ((n, mask) as l) tag fields =
  if n <= small then Printf.sprintf "%s.of(%d, %s)" (use l) tag (String.concat ", " fields)
  else Printf.sprintf "%s.of(%d, %d, new Object[] {%s})" (use l) tag mask (String.concat ", " fields)

(* ------------------------------------------------------------------ classes *)

let header =
  "import org.ocaml4j.core.*;\nimport org.ocaml4j.core.compiled.Rt;\n\n"

let source_small ((n, mask) as l) =
  let name = class_name l in
  let b = Buffer.create 4096 in
  let w fmt = Printf.bprintf b fmt in
  let ks = List.init n Fun.id in
  let is_long k = long l k in
  let fld k = if is_long k then Printf.sprintf "l%d" k else Printf.sprintf "o%d" k in
  let jty k = if is_long k then "long" else "Object" in
  let all f sep = String.concat sep (List.map f ks) in
  w "%s/** A typed record of %d fields; long fields: %s (Trec_layout, version %d). */\n" header n
    (String.concat ", " (List.map string_of_int (List.filter is_long ks))) version;
  w "public final class %s extends TRec {\n" name;
  List.iter (fun k -> w "public %s %s;\n" (jty k) (fld k)) ks;
  let params = all (fun k -> jty k ^ " " ^ fld k) ", " and assign = all (fun k -> Printf.sprintf "this.%s = %s;\n" (fld k) (fld k)) "" in
  w "public %s(int tag, %s) {\nsuper(tag, 0);\n%s}\n" name params assign;
  if not (List.for_all is_long ks) then w "public %s(int tag, int opts, %s) {\nsuper(tag, opts);\n%s}\n" name params assign;
  (* from boxed values: an ordinary block if a value for an int field is not an int *)
  w "public static Block of(int tag, %s) {\n" (all (Printf.sprintf "Object v%d") ", ");
  w "if (%s) return new %s(tag, %s);\n"
    (String.concat " && " (List.filter_map (fun k -> if is_long k then Some (Printf.sprintf "v%d instanceof Long" k) else None) ks))
    name (all (fun k -> if is_long k then Printf.sprintf "((Long) v%d).longValue()" k else Printf.sprintf "v%d" k) ", ");
  w "return Block.of(tag, new Object[] {%s});\n}\n"
    (all (fun k -> if is_long k then Printf.sprintf "v%d" k else Printf.sprintf "ArrayBlock.boxed(v%d)" k) ", ");
  w "@Override public int size() {\nreturn %d;\n}\n" n;
  w "@Override public int mask() {\nreturn %d;\n}\n" mask;
  w "@Override public Block copy() {\nreturn new %s(tag, %s);\n}\n" name (all (fun k -> if is_long k then fld k else Printf.sprintf "v%d()" k) ", ");
  w "@Override public Object slot(int i) {\nswitch (i) {\n";
  List.iter (fun k -> w "case %d: return %s;\n" k (if is_long k then Printf.sprintf "Long.valueOf(l%d)" k else Printf.sprintf "v%d()" k)) ks;
  w "default: throw new ArrayIndexOutOfBoundsException(i);\n}\n}\n";
  w "@Override public void setSlot(int i, Object v) {\nswitch (i) {\n";
  List.iter
    (fun k ->
      if is_long k then w "case %d:\nif (v instanceof Long x) l%d = x.longValue(); else throw notInt(i, v);\nreturn;\n" k k
      else w "case %d:\no%d = v;\nreturn;\n" k k)
    ks;
  w "default: throw new ArrayIndexOutOfBoundsException(i);\n}\n}\n";
  (* type-directed accessors: this class first, then the general helper *)
  List.iter
    (fun k ->
      if is_long k then begin
        w "public static long gl%d(Object x) {\nreturn x instanceof %s t ? t.l%d : Rt.fi%d(x);\n}\n" k name k k;
        w "public static void sl%d(Object x, long v) {\nif (x instanceof %s t) t.l%d = v; else Rt.seti%d(x, v);\n}\n" k name k k
      end
      else begin
        w "public static Object go%d(Object x) {\nreturn x instanceof %s t && t.o%d != null ? t.o%d : Rt.fm%d(x);\n}\n" k name k k k;
        w "public static void so%d(Object x, Object v) {\nif (x instanceof %s t) t.o%d = v; else Rt.setm%d(x, v);\n}\n" k name k k;
        (* a field whose type may be an array's or an option's (see TRec's comment) *)
        w "public Object v%d() {\nObject o = o%d;\nreturn o instanceof Object[] a ? wrapped(%d, a) : (opts & %d) != 0 ? option(%d, o) : o;\n}\n"
          k k k (1 lsl k) k;
        w "public static Object ga%d(Object x) {\nreturn x instanceof %s t && t.o%d != null ? t.v%d() : Rt.fm%d(x);\n}\n" k name k k k;
        w "public static void sp%d(Object x, Object v) {\nif (x instanceof %s t && (t.opts & %d) != 0) t.o%d = bare(v); else so%d(x, new Block1(0, v));\n}\n"
          k name (1 lsl k) k k;
        w "public static void sr%d(Object x, Object v) {\nif (x instanceof %s t) t.o%d = v; else Rt.setm%d(x, ArrayBlock.boxed(v));\n}\n" k name k k
      end)
    ks;
  w "}\n";
  Buffer.contents b

let source_large ((n, _) as l) =
  let name = class_name l in
  let p = rank l n in
  let nl = n - p in
  let b = Buffer.create 4096 in
  let w fmt = Printf.bprintf b fmt in
  let ps = List.init p Fun.id and ls = List.init nl Fun.id in
  let params = String.concat ", " (List.map (Printf.sprintf "Object o%d") ps @ List.map (Printf.sprintf "long l%d") ls) in
  w "%s/** A typed record of %d Object fields and %d long ones, of any mask (Trec_layout, version %d). */\n" header p nl version;
  w "public final class %s extends TRec {\n" name;
  List.iter (w "public Object o%d;\n") ps;
  List.iter (w "public long l%d;\n") ls;
  w "public final int mask;\n";
  w "public %s(int tag, int mask, int opts, %s) {\nsuper(tag, opts);\nthis.mask = mask;\n%s}\n" name params
    (String.concat "" (List.map (fun j -> Printf.sprintf "this.o%d = o%d;\n" j j) ps @ List.map (fun j -> Printf.sprintf "this.l%d = l%d;\n" j j) ls));
  (* from boxed values in the record's order: an ordinary block if one for an int field is not an int *)
  w "public static Block of(int tag, int mask, Object[] f) {\nObject[] o = new Object[%d];\nlong[] n = new long[%d];\n" p nl;
  w "if (!split(mask, f, o, n)) return boxed(tag, f);\n";
  w "return new %s(tag, mask, 0, %s);\n}\n" name
    (String.concat ", " (List.map (Printf.sprintf "o[%d]") ps @ List.map (Printf.sprintf "n[%d]") ls));
  w "@Override public int size() {\nreturn %d;\n}\n" n;
  w "@Override public int mask() {\nreturn mask;\n}\n";
  w "@Override public Block copy() {\nreturn new %s(tag, mask, 0, %s);\n}\n" name
    (String.concat ", " (List.map (Printf.sprintf "v%d()") ps @ List.map (Printf.sprintf "l%d") ls));
  let cases last f = List.iter (fun j -> w "%s:\n%s" (if j = last then "default" else Printf.sprintf "case %d" j) (f j)) in
  w "@Override public Object slot(int i) {\nif (i < 0 || i >= %d) throw new ArrayIndexOutOfBoundsException(i);\n" n;
  w "int j = Integer.bitCount(mask & ((1 << i) - 1));\nif ((mask >> i & 1) != 0) {\nswitch (j) {\n";
  cases (nl - 1) (Printf.sprintf "return Long.valueOf(l%d);\n") ls;
  w "}\n}\nswitch (i - j) {\n";
  cases (p - 1) (Printf.sprintf "return v%d();\n") ps;
  w "}\n}\n";
  w "@Override public void setSlot(int i, Object v) {\nif (i < 0 || i >= %d) throw new ArrayIndexOutOfBoundsException(i);\n" n;
  w "int j = Integer.bitCount(mask & ((1 << i) - 1));\nif ((mask >> i & 1) != 0) {\nif (!(v instanceof Long)) throw notInt(i, v);\n";
  w "long x = ((Long) v).longValue();\nswitch (j) {\n";
  cases (nl - 1) (Printf.sprintf "l%d = x;\nreturn;\n") ls;
  w "}\n}\nswitch (i - j) {\n";
  cases (p - 1) (Printf.sprintf "o%d = v;\nreturn;\n") ps;
  w "}\n}\n";
  let test = Printf.sprintf "x instanceof %s t && t.mask == mask" name in
  List.iter
    (fun j ->
      w "public static long gl%d(Object x, int mask, int k) {\nreturn %s ? t.l%d : ((Long) Rt.field(x, k)).longValue();\n}\n" j test j;
      w "public static void sl%d(Object x, long v, int mask, int k) {\nif (%s) t.l%d = v; else ((Block) x).set(k, Long.valueOf(v));\n}\n" j test j)
    ls;
  List.iter
    (fun j ->
      w "public static Object go%d(Object x, int mask, int k) {\nreturn %s && t.o%d != null ? t.o%d : Rt.field(x, k);\n}\n" j test j j;
      w "public static void so%d(Object x, Object v, int mask, int k) {\nif (%s) t.o%d = v; else ((Block) x).set(k, v);\n}\n" j test j;
      w "public Object v%d() {\nObject o = o%d;\nreturn o instanceof Object[] a ? wrapped(%d, a) : (opts & %d) != 0 ? option(%d, o) : o;\n}\n"
        j j j (1 lsl j) j;
      w "public static Object ga%d(Object x, int mask, int k) {\nreturn %s && t.o%d != null ? t.v%d() : Rt.field(x, k);\n}\n" j test j j;
      w "public static void sp%d(Object x, Object v, int mask, int k) {\nif (%s && (t.opts & %d) != 0) t.o%d = bare(v); else so%d(x, new Block1(0, v), mask, k);\n}\n"
        j test (1 lsl j) j j;
      w "public static void sr%d(Object x, Object v, int mask, int k) {\nif (%s) t.o%d = v; else ((Block) x).set(k, ArrayBlock.boxed(v));\n}\n" j test j)
    ps;
  w "}\n";
  Buffer.contents b

(* The Java text of a layout's class *)
let source ((n, _) as l) = if n <= small then source_small l else source_large l
