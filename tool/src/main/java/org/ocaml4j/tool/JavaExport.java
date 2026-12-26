package org.ocaml4j.tool;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A typed Java facade for an OCaml module ([java] module = "M").
 *
 * <p>The module's signature comes from its .cmi, described by ocamlj_describe (compiler-libs).
 * Every value of the module is exported, or only those marked [@@jvm.export] (optionally with a
 * Java name: [@@jvm.export "name"]) when any are. The generated Java class has a static method
 * per value, with types mapped as follows: int → long, float → double, bool → boolean, string →
 * String, char → char, bytes → byte[], int32 → int, int64 and nativeint → long, unit → no
 * parameter / void, Jvm.obj → Object, a typed Java object → its class, option → Optional,
 * list and array → List (copies), tuples → TupleN records, records → Java records, variants →
 * sealed interfaces with a record per constructor, abstract types → opaque handle classes,
 * functions → java.util.function interfaces (FunctionN beyond two arguments), type variables →
 * generic type parameters (converted dynamically, as OCamlBridge.call does), labelled
 * parameters → parameters of that name, optional parameters → Optional (plus an overload
 * without them). Values are converted (copied) at the boundary; OCaml exceptions arrive as
 * org.ocaml4j.api.OCamlError. Calls go through an OCamlBridge: the program runs compiled or interpreted.
 */
final class JavaExport {
    private JavaExport() {}

    static final String DESCRIBE_DIR = "describe";
    static final String DESCRIBE_MAIN = "ocamlj_describe";
    static final String DESCRIPTION = "exports.sexp";

    // ------------------------------------------------------------------ S-expressions

    /** An atom (String) or a list (List of Object). */
    static List<Object> parse(String text) {
        List<Object> out = new ArrayList<>();
        int[] pos = {0};
        while (true) {
            skip(text, pos);
            if (pos[0] >= text.length()) return out;
            out.add(read(text, pos));
        }
    }

    private static void skip(String s, int[] pos) {
        while (pos[0] < s.length() && Character.isWhitespace(s.charAt(pos[0]))) pos[0]++;
    }

    private static Object read(String s, int[] pos) {
        skip(s, pos);
        char c = s.charAt(pos[0]);
        if (c == '(') {
            pos[0]++;
            List<Object> l = new ArrayList<>();
            while (true) {
                skip(s, pos);
                if (s.charAt(pos[0]) == ')') {
                    pos[0]++;
                    return l;
                }
                l.add(read(s, pos));
            }
        }
        if (c == '"') {
            // OCaml %S: backslash escapes \\ \" \n \t \r \b \DDD
            StringBuilder sb = new StringBuilder();
            java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
            int i = pos[0] + 1;
            while (s.charAt(i) != '"') {
                char k = s.charAt(i);
                if (k == '\\') {
                    char e = s.charAt(i + 1);
                    switch (e) {
                        case 'n' -> { bytes.write('\n'); i += 2; }
                        case 't' -> { bytes.write('\t'); i += 2; }
                        case 'r' -> { bytes.write('\r'); i += 2; }
                        case 'b' -> { bytes.write('\b'); i += 2; }
                        case ' ' -> { bytes.write(' '); i += 2; }
                        default -> {
                            if (Character.isDigit(e)) {
                                bytes.write(Integer.parseInt(s.substring(i + 1, i + 4)));
                                i += 4;
                            } else {
                                bytes.write(e);
                                i += 2;
                            }
                        }
                    }
                } else {
                    byte[] b = String.valueOf(k).getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    bytes.write(b, 0, b.length);
                    i++;
                }
            }
            pos[0] = i + 1;
            sb.append(bytes.toString(java.nio.charset.StandardCharsets.UTF_8));
            return sb.toString();
        }
        int start = pos[0];
        while (pos[0] < s.length() && !Character.isWhitespace(s.charAt(pos[0])) && s.charAt(pos[0]) != ')'
                && s.charAt(pos[0]) != '(') pos[0]++;
        return s.substring(start, pos[0]);
    }

    @SuppressWarnings("unchecked")
    private static List<Object> list(Object o) {
        return (List<Object>) o;
    }

    // ------------------------------------------------------------------ model

    /** An OCaml type, as described: kind and children (atoms or types). */
    record T(String kind, List<Object> args) {
        T arg(int i) { return of(args.get(i)); }
        String atom(int i) { return (String) args.get(i); }

        static T of(Object o) {
            List<Object> l = list(o);
            return new T((String) l.get(0), l.subList(1, l.size()));
        }
    }

    record Value(String name, String export, T type, String expression) {}

    record Field(String name, T type) {}

    record Ctor(String name, boolean inlineRecord, List<Field> args) {}

    /** kind: record, variant or abstract; repr: regular, float, unboxed or module. */
    record Decl(String name, List<String> params, String kind, String repr, List<Field> fields, List<Ctor> ctors) {}

    record Description(List<Value> values, Map<String, Decl> decls, List<Ctor> exceptions) {}

    static Description describe(String text) {
        List<Value> values = new ArrayList<>();
        Map<String, Decl> decls = new LinkedHashMap<>();
        List<Ctor> exceptions = new ArrayList<>();
        for (Object o : parse(text)) {
            List<Object> l = list(o);
            switch ((String) l.get(0)) {
                case "value" -> values.add(new Value((String) l.get(1), (String) l.get(2), T.of(l.get(4)), null));
                case "wrapper" -> values.add(new Value((String) l.get(1), "", T.of(l.get(3)), (String) l.get(2)));
                case "exception" -> exceptions.add(new Ctor((String) l.get(1), false, fields(l.subList(2, l.size()))));
                case "type" -> {
                    String name = (String) l.get(1);
                    List<String> params = new ArrayList<>();
                    for (Object p : list(l.get(2))) params.add((String) p);
                    List<Object> k = list(l.get(3));
                    String kind = (String) k.get(0);
                    switch (kind) {
                        case "record" -> decls.put(name, new Decl(name, params, kind, (String) k.get(1),
                                fields(k.subList(2, k.size())), List.of()));
                        case "variant" -> {
                            List<Ctor> ctors = new ArrayList<>();
                            for (Object c : k.subList(2, k.size())) {
                                List<Object> cl = list(c);
                                List<Object> args = list(cl.get(2));
                                boolean rec = args.get(0).equals("record");
                                List<Field> fs = new ArrayList<>();
                                if (rec) {
                                    fs = fields(args.subList(1, args.size()));
                                } else {
                                    for (int i = 1; i < args.size(); i++) fs.add(new Field("_" + i, T.of(args.get(i))));
                                }
                                ctors.add(new Ctor((String) cl.get(1), rec, fs));
                            }
                            decls.put(name, new Decl(name, params, kind, (String) k.get(1), List.of(), ctors));
                        }
                        default -> decls.put(name, new Decl(name, params, "abstract", "", List.of(), List.of()));
                    }
                }
                default -> throw new ToolException("bad module description: " + l.get(0));
            }
        }
        return new Description(values, decls, exceptions);
    }

    private static List<Field> fields(List<Object> fs) {
        List<Field> out = new ArrayList<>();
        for (Object f : fs) {
            List<Object> fl = list(f);
            out.add(new Field((String) fl.get(1), T.of(fl.get(3))));
        }
        return out;
    }

    // ------------------------------------------------------------------ project integration

    /** ocamlj-gen/describe/: the describer, built by dune with compiler-libs. */
    static void writeDescriber(Project p) throws IOException {
        Path dir = p.root.resolve(Generated.DIR).resolve(DESCRIBE_DIR);
        if (p.javaModule == null) {
            if (Files.exists(dir)) Library.deleteTree(dir);
            return;
        }
        Files.createDirectories(dir);
        if (!p.directLibrary) Files.writeString(dir.resolve("dune"), "; generated by ocamlj (do not edit)\n(executable\n (name " + DESCRIBE_MAIN
                + ")\n (modes byte)\n (libraries compiler-libs.common))\n");
        Files.copy(Home.root().resolve("ocaml-lib/export/" + DESCRIBE_MAIN + ".ml"), dir.resolve(DESCRIBE_MAIN + ".ml"),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }

    /**
     * Builds the library and the describer, describes the module, and writes the exports program
     * (ocamlj-gen/java/) and the description (for the facade, at `ocamlj lib`).
     */
    static void prepare(Project p, List<String> includes) throws IOException {
        String describer = Generated.DIR + "/" + DESCRIBE_DIR + "/" + DESCRIBE_MAIN + ".bc";
        if (p.directLibrary) {
            Path output = Files.createDirectories(p.buildDir().resolve(Generated.DIR).resolve(DESCRIBE_DIR));
            Files.copy(p.root.resolve(Generated.DIR).resolve(DESCRIBE_DIR).resolve(DESCRIBE_MAIN + ".ml"),
                    output.resolve(DESCRIBE_MAIN + ".ml"), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            Exec.check(output, p.toolchain.exec(List.of("ocamlc", "-I", "+compiler-libs", "ocamlcommon.cma",
                    DESCRIBE_MAIN + ".ml", "-o", DESCRIBE_MAIN + ".bc")), "building the signature reader");
        } else {
            buildDescriber(p, describer);
        }
        Path objs = p.directLibrary ? p.buildDir().resolve("modules")
                : p.buildDir().resolve(p.libraryPath).resolve("." + p.libraryName + ".objs/byte");
        List<String> run = new ArrayList<>(List.of("ocamlrun", p.buildDir().resolve(describer).toString(),
                "-I", objs.toString()));
        if (p.directLibrary) {
            run.addAll(includes);
        } else {
            addObjectPaths(p, objs, run);
        }
        writeDescription(p, run);
    }

    private static void buildDescriber(Project p, String describer) {
        List<String> cmd = new ArrayList<>(List.of("dune", "build", "--root", ".", describer,
                p.libraryPath + "/" + p.libraryName + ".cma"));
        if (Exec.inherit(p.root, p.toolchain.exec(cmd), Library.duneEnvironment(p)) != 0) {
            throw new ToolException("build failed");
        }
    }

    private static void addObjectPaths(Project p, Path objs, List<String> run) throws IOException {
        try (var dirs = Files.walk(p.root.resolve("_build/default"))) {
            for (Path dir : dirs.filter(f -> f.getFileName().toString().endsWith(".objs") && Files.isDirectory(f.resolve("byte")))
                    .sorted().toList()) {
                if (!dir.resolve("byte").equals(objs)) {
                    run.add("-I");
                    run.add(dir.resolve("byte").toString());
                }
            }
        }
    }

    private static void writeDescription(Project p, List<String> run) throws IOException {
        run.add(p.javaModule);
        String text = Exec.check(p.root, p.toolchain.exec(run), "describing module " + p.javaModule);
        Description d = describe(text);
        Path dir = p.root.resolve(Generated.DIR).resolve(Library.EXPORTS_DIR);
        Files.createDirectories(dir);
        String old = Files.exists(dir.resolve(DESCRIPTION)) ? Files.readString(dir.resolve(DESCRIPTION)) : null;
        if (!text.equals(old)) Files.writeString(dir.resolve(DESCRIPTION), text);
        Generator g = new Generator(p, d);
        writeIfChanged(dir.resolve(Library.EXPORTS_MAIN + ".ml"), g.registrations());
        if (!p.directLibrary) writeIfChanged(dir.resolve("dune"), "; generated by ocamlj (do not edit)\n(executable\n (name "
                + Library.EXPORTS_MAIN + ")\n (modes byte)\n (libraries " + p.libraryName + " jvm)\n"
                + " (link_flags (-linkall (:include %{project_root}/" + Generated.DIR + "/link_flags.sexp))))\n");
        for (String w : g.warnings) Log.info(w);
    }

    private static void writeIfChanged(Path f, String text) throws IOException {
        if (Files.exists(f) && Files.readString(f).equals(text)) return;
        Files.writeString(f, text);
    }

    /** The facade source, from the description `prepare` saved. */
    static String facade(Project p) throws IOException {
        Path f = p.root.resolve(Generated.DIR).resolve(Library.EXPORTS_DIR).resolve(DESCRIPTION);
        if (!Files.exists(f)) throw new ToolException("module " + p.javaModule + " was not described: run ocamlj build");
        return new Generator(p, describe(Files.readString(f))).facade();
    }

    // ------------------------------------------------------------------ generation

    static final class Generator {
        private final Project p;
        private final Description d;
        private final String cls;        // fully qualified facade class
        private final String simple;
        private final Map<String, String> javaClasses = new HashMap<>();
        private final Map<String, String> typeNames = new HashMap<>(); // OCaml type name → Java name
        final List<String> warnings = new ArrayList<>();
        private final List<Value> exported = new ArrayList<>();
        private final Map<Value, String> javaNames = new LinkedHashMap<>();
        private final Set<Integer> tuples = new java.util.TreeSet<>();
        private final Set<Integer> functions = new java.util.TreeSet<>();
        private final Map<Ctor, String> exceptions = new LinkedHashMap<>();
        private int fresh;
        /** Type parameters of the declaration whose converters are being generated. */
        private List<String> declParams = List.of();

        Generator(Project p, Description d) throws IOException {
            this.p = p;
            this.d = d;
            this.cls = p.javaClass;
            this.simple = cls.substring(cls.lastIndexOf('.') + 1);
            Path classes = p.root.resolve(Generated.DIR).resolve("bindings")
                    .resolve(org.ocaml4j.tool.bindgen.Bindgen.JTYPES_CLASSES);
            if (Files.exists(classes)) {
                for (String line : Files.readAllLines(classes)) {
                    String[] kv = line.split(" ");
                    // module names (Java_lang_String) → Jtypes type names (java_lang_String)
                    if (kv.length == 2 && !kv[0].isEmpty()) {
                        javaClasses.put(Character.toLowerCase(kv[0].charAt(0)) + kv[0].substring(1), kv[1].replace('$', '.'));
                    }
                }
            }
            Set<String> used = new java.util.HashSet<>(Set.of(simple));
            for (Decl decl : d.decls.values()) {
                String base = decl.name.substring(decl.name.lastIndexOf('.') + 1);
                String n;
                if (base.equals("t")) {
                    int dot = decl.name.lastIndexOf('.');
                    String mod = dot < 0 ? p.javaModule : decl.name.substring(0, dot);
                    n = upper(mod.substring(mod.lastIndexOf('.') + 1));
                } else {
                    n = upper(camel(base));
                }
                while (used.contains(n)) n = n + "_";
                used.add(n);
                typeNames.put(decl.name, n);
            }
            for (Decl decl : d.decls.values()) {
                if (decl.repr.equals("module") && !supportedFields(decl.fields)) {
                    warnings.add("java: skipping module type " + decl.name + " (unsupported or polymorphic member)");
                    typeNames.remove(decl.name);
                }
            }
            for (Ctor ex : d.exceptions) {
                if (!supportedFields(ex.args)) {
                    warnings.add("java: leaving " + ex.name + " as OCamlError (unsupported payload)");
                    continue;
                }
                String name = camel(ex.name) + "Exception";
                while (!used.add(name)) name += "_";
                exceptions.put(ex, name);
            }
            boolean marked = d.values.stream().anyMatch(v -> !v.export.isEmpty());
            Set<String> names = new java.util.HashSet<>();
            for (Value v : d.values) {
                if (marked && v.export.isEmpty()) continue;
                String why = unsupported(v.type, new java.util.HashSet<>());
                if (why != null) {
                    if (marked) throw new ToolException(p.javaModule + "." + v.name + " is marked [@@jvm.export] but " + why);
                    warnings.add("java: skipping " + p.javaModule + "." + v.name + ": " + why);
                    continue;
                }
                String jn = v.export.isEmpty() || v.export.equals("*") ? camel(v.name) : v.export;
                jn = javaIdent(jn);
                if (!names.add(jn)) throw new ToolException("java: two exports named " + jn);
                exported.add(v);
                javaNames.put(v, jn);
            }
        }

        private boolean supportedFields(List<Field> fields) {
            Set<String> vars = new java.util.HashSet<>();
            for (Field f : fields) {
                collectVars(f.type, vars);
                if (!vars.isEmpty() || unsupported(f.type, new java.util.HashSet<>()) != null) return false;
            }
            return true;
        }

        /** Why a type cannot cross to Java, or null. */
        private String unsupported(T t, Set<String> seen) {
            switch (t.kind) {
                case "unsupported":
                    return "its type mentions " + t.atom(0) + ", which has no Java mapping";
                case "named": {
                    Decl decl = d.decls.get(t.atom(0));
                    if (decl == null || !typeNames.containsKey(decl.name)) return "type " + t.atom(0) + " is not described";
                    if (seen.add(decl.name)) {
                        for (Field f : decl.fields) { String w = unsupported(f.type, seen); if (w != null) return w; }
                        for (Ctor c : decl.ctors) for (Field f : c.args) { String w = unsupported(f.type, seen); if (w != null) return w; }
                    }
                    for (int i = 1; i < t.args.size(); i++) { String w = unsupported(t.arg(i), seen); if (w != null) return w; }
                    return null;
                }
                default:
                    for (Object a : t.args) {
                        if (a instanceof List<?>) { String w = unsupported(T.of(a), seen); if (w != null) return w; }
                    }
                    return null;
            }
        }

        // --------------------------------------------------- OCaml side

        String registrations() {
            StringBuilder sb = new StringBuilder("(* Generated by ocamlj (do not edit): ").append(p.javaModule)
                    .append(" exported to Java as ").append(cls).append(". *)\n\n");
            sb.append("external apply_raw : Jvm.obj -> Obj.t array -> Obj.t = \"caml_jvm_apply_raw\"\n\n");
            sb.append("(* OCaml closures that call Java functions (OCamlLibrary.closure) *)\n");
            sb.append("let () =\n  Callback.register \"ocamlj.closure\" (fun f n ->\n    match n with\n");
            for (int n = 1; n <= 8; n++) {
                StringBuilder ps = new StringBuilder(), as = new StringBuilder();
                for (int i = 0; i < n; i++) {
                    ps.append(" a").append(i);
                    as.append(i > 0 ? "; " : "").append("Obj.repr a").append(i);
                }
                sb.append("    | ").append(n).append(" -> Obj.repr (fun").append(ps).append(" -> Obj.obj (apply_raw f [| ")
                        .append(as).append(" |]))\n");
            }
            sb.append("    | _ -> invalid_arg \"ocamlj.closure: arity\")\n\n");
            for (Value v : exported) {
                String ocaml = v.expression != null ? v.expression : p.javaModule + "." + v.name;
                String key = cls + "." + javaNames.get(v);
                if (v.type.kind.equals("arrow")) {
                    sb.append("let () = Callback.register \"").append(key).append("\" ").append(ocaml).append('\n');
                } else {
                    sb.append("let () = Callback.register \"").append(key).append("\" (fun () -> ").append(ocaml).append(")\n");
                }
            }
            if (!exceptions.isEmpty()) {
                sb.append("let () = Callback.register \"").append(cls).append(".$exception\" (function\n");
                int index = 0;
                for (Ctor ex : exceptions.keySet()) {
                    sb.append("  | ").append(p.javaModule).append('.').append(ex.name)
                            .append(ex.args.isEmpty() ? "" : " _").append(" -> ").append(index++).append('\n');
                }
                sb.append("  | _ -> -1)\n");
            }
            return sb.toString();
        }

        // --------------------------------------------------- Java side

        String facade() {
            StringBuilder body = new StringBuilder();
            body.append("    private static final class $Entries {\n");
            for (Value v : exported) {
                String name = javaNames.get(v);
                body.append("        static final OCamlBridge.Entry ").append(name)
                        .append(" = b().bind(\"").append(cls).append('.').append(name).append("\");\n");
            }
            body.append("    }\n");
            if (!exceptions.isEmpty()) exceptionTypes(body);
            for (Value v : exported) method(body, v);
            StringBuilder types = new StringBuilder();
            for (Decl decl : d.decls.values()) {
                if (typeNames.containsKey(decl.name)) declaration(types, decl);
            }
            // tuples and functions are found while generating the rest
            StringBuilder support = new StringBuilder();
            for (int n : tuples) {
                List<String> ps = new ArrayList<>(), cs = new ArrayList<>();
                for (int i = 1; i <= n; i++) {
                    ps.add("T" + i);
                    cs.add("T" + i + " _" + i);
                }
                support.append("\n    /** An OCaml ").append(n).append("-tuple. */\n    public record Tuple").append(n)
                        .append('<').append(String.join(", ", ps)).append(">(").append(String.join(", ", cs)).append(") {}\n");
            }
            for (int n : functions) {
                List<String> ps = new ArrayList<>(), cs = new ArrayList<>();
                for (int i = 1; i <= n; i++) {
                    ps.add("A" + i);
                    cs.add("A" + i + " a" + i);
                }
                support.append("\n    /** A function of ").append(n).append(" arguments. */\n    @FunctionalInterface\n    public interface Function")
                        .append(n).append('<').append(String.join(", ", ps)).append(", R> {\n        R apply(")
                        .append(String.join(", ", cs)).append(");\n    }\n");
            }
            int dot = cls.lastIndexOf('.');
            StringBuilder sb = new StringBuilder();
            if (dot > 0) sb.append("package ").append(cls, 0, dot).append(";\n\n");
            sb.append("import java.util.List;\nimport java.util.Optional;\nimport java.util.function.*;\n\n");
            sb.append("import org.ocaml4j.api.OCamlBridge;\n\n");
            sb.append("/**\n * The OCaml module ").append(p.javaModule).append(" of ").append(p.group).append(':')
                    .append(p.artifact).append(" (generated by ocamlj from its signature).\n")
                    .append(" * Values are copied at the boundary; calls may come from any thread.\n */\n");
            sb.append("@SuppressWarnings({\"unchecked\", \"rawtypes\"})\n");
            sb.append("public final class ").append(simple).append(" {\n");
            sb.append("    private ").append(simple).append("() {}\n\n");
            sb.append(Library.bridgeAccessor(simple, cls));
            sb.append(body).append(types).append(support).append("}\n");
            return sb.toString();
        }

        private void exceptionTypes(StringBuilder sb) {
            String error = "org.ocaml4j.api.OCamlError";
            StringBuilder cases = new StringBuilder();
            int index = 0;
            for (var entry : exceptions.entrySet()) {
                Ctor ex = entry.getKey();
                String name = entry.getValue();
                sb.append("\n    public static final class ").append(name).append(" extends ").append(error).append(" {\n");
                for (Field f : ex.args) {
                    sb.append("        public final ").append(jtype(f.type, false)).append(' ')
                            .append(javaIdent(f.name)).append(";\n");
                }
                sb.append("        private ").append(name).append("(").append(error).append(" e) {\n            super(e);\n");
                int slot = 1; // slot zero holds the exception constructor
                for (Field f : ex.args) {
                    sb.append("            this.").append(javaIdent(f.name)).append(" = ")
                            .append(toJava(f.type, "b().field(e.value(), " + slot++ + ")")).append(";\n");
                }
                sb.append("        }\n    }\n");
                cases.append("            case ").append(index++).append(" -> new ").append(name).append("(e);\n");
            }
            sb.append("\n    private static Object invoke(OCamlBridge.Entry entry, Object... args) {\n")
                    .append("        try { return entry.invoke(args); }\n")
                    .append("        catch (").append(error).append(" e) { throw translate(e); }\n    }\n")
                    .append("    private static ").append(error).append(" translate(").append(error).append(" e) {\n")
                    .append("        return switch ((int) b().toLong(b().callRaw(\"").append(cls)
                    .append(".$exception\", e.value()))) {\n").append(cases)
                    .append("            default -> e;\n        };\n    }\n");
        }

        private void method(StringBuilder sb, Value v) {
            List<String> labels = new ArrayList<>();
            List<T> params = new ArrayList<>();
            T r = v.type;
            while (r.kind.equals("arrow")) {
                labels.add(r.atom(0));
                params.add(r.arg(1));
                r = r.arg(2);
            }
            LinkedHashSet<String> vars = new LinkedHashSet<>();
            collectVars(v.type, vars);
            String generics = vars.isEmpty() ? "" : "<" + String.join(", ", vars.stream().map(this::typeVar).toList()) + "> ";
            String jname = javaNames.get(v);
            boolean anyOptional = labels.stream().anyMatch(l -> l.startsWith("?"));
            for (int variant = 0; variant < (anyOptional ? 2 : 1); variant++) {
                boolean omitOptional = variant == 1;
                List<String> decl = new ArrayList<>(), args = new ArrayList<>(), passed = new ArrayList<>();
                Set<String> used = new java.util.HashSet<>();
                for (int i = 0; i < params.size(); i++) {
                    String l = labels.get(i);
                    T t = params.get(i);
                    boolean optional = l.startsWith("?");
                    if (optional && omitOptional) {
                        args.add("b().unit()");
                        passed.add(null);
                        continue;
                    }
                    if (!optional && t.kind.equals("unit")) {
                        args.add("b().unit()");
                        continue;
                    }
                    String name = l.isEmpty() ? "a" + i : javaIdent(camel(l.substring(1)));
                    while (!used.add(name)) name = name + "_";
                    if (optional) {
                        decl.add("Optional<" + jtype(t, true) + "> " + name);
                        args.add(ofOptional(t, name));
                    } else {
                        decl.add(jtype(t, false) + " " + name);
                        args.add(toOCaml(t, name));
                    }
                }
                sb.append("\n    /** OCaml: ").append(p.javaModule).append('.').append(v.name)
                        .append(omitOptional ? " without its optional arguments" : "").append(" */\n");
                String result = r.kind.equals("unit") ? "void" : jtype(r, false);
                sb.append("    public static ").append(generics).append(result).append(' ').append(jname).append('(')
                        .append(String.join(", ", decl)).append(") {\n");
                String entry = "$Entries." + jname;
                String arguments = String.join(", ", args);
                String call = exceptions.isEmpty() ? entry + ".invoke(" + arguments + ")"
                        : "invoke(" + entry + (args.isEmpty() ? "" : ", " + arguments) + ")";
                if (r.kind.equals("unit")) sb.append("        ").append(call).append(";\n");
                else sb.append("        return ").append(toJava(r, call)).append(";\n");
                sb.append("    }\n");
            }
        }

        private String ofOptional(T t, String name) {
            String x = "x" + (fresh++);
            return "b().ofOptional(" + name + ", " + x + " -> " + toOCaml(t, x) + ")";
        }

        private void collectVars(T t, Set<String> out) {
            if (t.kind.equals("var")) out.add(t.atom(0));
            for (Object a : t.args) if (a instanceof List<?>) collectVars(T.of(a), out);
        }

        private String typeVar(String v) {
            return v.toUpperCase();
        }

        /** The Java type for an OCaml type; boxed for type arguments. */
        String jtype(T t, boolean boxed) {
            return switch (t.kind) {
                case "int", "int64", "nativeint" -> boxed ? "Long" : "long";
                case "float" -> boxed ? "Double" : "double";
                case "bool" -> boxed ? "Boolean" : "boolean";
                case "char" -> boxed ? "Character" : "char";
                case "int32" -> boxed ? "Integer" : "int";
                case "string" -> "String";
                case "bytes" -> "byte[]";
                case "unit" -> "Void";
                case "jobj" -> "Object";
                case "jclass" -> javaClasses.getOrDefault(t.atom(0), "Object");
                case "option" -> "Optional<" + jtype(t.arg(0), true) + ">";
                case "list", "array" -> "List<" + jtype(t.arg(0), true) + ">";
                case "var" -> typeVar(t.atom(0));
                case "tuple" -> {
                    tuples.add(t.args.size());
                    List<String> ps = new ArrayList<>();
                    for (int i = 0; i < t.args.size(); i++) ps.add(jtype(t.arg(i), true));
                    yield "Tuple" + t.args.size() + "<" + String.join(", ", ps) + ">";
                }
                case "named" -> {
                    String n = typeNames.get(t.atom(0));
                    if (t.args.size() == 1) yield n;
                    List<String> ps = new ArrayList<>();
                    for (int i = 1; i < t.args.size(); i++) ps.add(jtype(t.arg(i), true));
                    yield n + "<" + String.join(", ", ps) + ">";
                }
                case "arrow" -> functionType(t);
                default -> throw new ToolException("java: no Java type for " + t.kind);
            };
        }

        private record Fn(List<T> params, T result) {}

        private static Fn uncurry(T t) {
            List<T> ps = new ArrayList<>();
            while (t.kind.equals("arrow")) {
                ps.add(t.arg(1));
                t = t.arg(2);
            }
            return new Fn(ps, t);
        }

        private String functionType(T t) {
            Fn f = uncurry(t);
            boolean unitResult = f.result.kind.equals("unit");
            List<String> ps = new ArrayList<>();
            for (T x : f.params) ps.add(jtype(x, true));
            String r = jtype(f.result, true);
            if (f.params.size() == 1 && f.params.get(0).kind.equals("unit")) {
                return unitResult ? "Runnable" : "Supplier<" + r + ">";
            }
            if (f.params.size() == 1) return unitResult ? "Consumer<" + ps.get(0) + ">" : "Function<" + ps.get(0) + ", " + r + ">";
            if (f.params.size() == 2) {
                return unitResult ? "BiConsumer<" + ps.get(0) + ", " + ps.get(1) + ">"
                        : "BiFunction<" + ps.get(0) + ", " + ps.get(1) + ", " + r + ">";
            }
            functions.add(f.params.size());
            return "Function" + f.params.size() + "<" + String.join(", ", ps) + ", " + r + ">";
        }

        /** Java expression converting Java expression e (of jtype(t)) to an OCaml value. */
        String toOCaml(T t, String e) {
            String x = "x" + (fresh++);
            return switch (t.kind) {
                case "int" -> "b().ofLong(" + e + ")";
                case "float" -> "b().ofDouble(" + e + ")";
                case "bool" -> "b().ofBoolean(" + e + ")";
                case "char" -> "b().ofChar(" + e + ")";
                case "int32" -> "b().ofInt32(" + e + ")";
                case "int64" -> "b().ofInt64(" + e + ")";
                case "nativeint" -> "b().ofNativeint(" + e + ")";
                case "string" -> "b().ofString(" + e + ")";
                case "bytes" -> "b().ofBytes(" + e + ")";
                case "unit" -> "b().unit()";
                case "jobj", "jclass" -> "b().ofJava(" + e + ")";
                case "option" -> "b().ofOptional(" + e + ", " + x + " -> " + toOCaml(t.arg(0), x) + ")";
                case "list" -> "b().ofList(" + e + ", " + x + " -> " + toOCaml(t.arg(0), x) + ")";
                case "array" -> "b().ofArray(" + e + ", " + x + " -> " + toOCaml(t.arg(0), x) + ", "
                        + t.arg(0).kind.equals("float") + ")";
                case "var" -> declParams.contains(t.atom(0)) ? "of" + typeVar(t.atom(0)) + ".apply(" + e + ")"
                        : "b().ofAny(" + e + ")";
                case "tuple" -> {
                    List<String> fs = new ArrayList<>();
                    for (int i = 0; i < t.args.size(); i++) fs.add(toOCaml(t.arg(i), e + "._" + (i + 1) + "()"));
                    yield "b().block(0, " + String.join(", ", fs) + ")";
                }
                case "named" -> "ocaml" + typeNames.get(t.atom(0)) + "(" + e + converters(t, true) + ")";
                case "arrow" -> closureOf(t, e);
                default -> throw new ToolException("java: cannot convert " + t.kind);
            };
        }

        /** Java expression converting OCaml value expression e to jtype(t). */
        String toJava(T t, String e) {
            String x = "x" + (fresh++);
            return switch (t.kind) {
                case "int" -> "b().toLong(" + e + ")";
                case "float" -> "b().toDouble(" + e + ")";
                case "bool" -> "b().toBoolean(" + e + ")";
                case "char" -> "b().toChar(" + e + ")";
                case "int32" -> "b().toInt32(" + e + ")";
                case "int64" -> "b().toInt64(" + e + ")";
                case "nativeint" -> "b().toNativeint(" + e + ")";
                case "string" -> "b().toString(" + e + ")";
                case "bytes" -> "b().toBytes(" + e + ")";
                case "unit" -> "(Void) null";
                case "jobj" -> "b().toJava(" + e + ")";
                case "jclass" -> "(" + jtype(t, false) + ") b().toJava(" + e + ")";
                case "option" -> "b().toOptional(" + e + ", " + x + " -> " + toJava(t.arg(0), x) + ")";
                case "list" -> "b().toList(" + e + ", " + x + " -> " + toJava(t.arg(0), x) + ")";
                case "array" -> "b().toArrayList(" + e + ", " + x + " -> " + toJava(t.arg(0), x) + ")";
                case "var" -> declParams.contains(t.atom(0)) ? "to" + typeVar(t.atom(0)) + ".apply(" + e + ")"
                        : "(" + typeVar(t.atom(0)) + ") b().toAny(" + e + ")";
                case "tuple" -> {
                    List<String> fs = new ArrayList<>();
                    for (int i = 0; i < t.args.size(); i++) fs.add(toJava(t.arg(i), "b().field(" + e + ", " + i + ")"));
                    yield "new " + jtype(t, false) + "(" + String.join(", ", fs) + ")";
                }
                case "named" -> "java" + typeNames.get(t.atom(0)) + "(" + e + converters(t, false) + ")";
                case "arrow" -> functionOf(t, e);
                default -> throw new ToolException("java: cannot convert " + t.kind);
            };
        }

        /** Converter lambdas for a named type's arguments. */
        private String converters(T t, boolean toOCaml) {
            StringBuilder sb = new StringBuilder();
            for (int i = 1; i < t.args.size(); i++) {
                String x = "x" + (fresh++);
                T a = t.arg(i);
                String boxed = jtype(a, true);
                sb.append(", (").append(toOCaml ? "Function<" + boxed + ", Object>" : "Function<Object, " + boxed + ">")
                        .append(") ").append(x).append(" -> ").append(toOCaml ? toOCaml(a, x) : toJava(a, x));
            }
            return sb.toString();
        }

        /** An OCaml closure calling the Java function e. */
        private String closureOf(T t, String e) {
            Fn f = uncurry(t);
            String xs = "xs" + (fresh++);
            List<String> args = new ArrayList<>();
            for (int i = 0; i < f.params.size(); i++) args.add(toJava(f.params.get(i), xs + "[" + i + "]"));
            String jt = functionType(t);
            String fn = "((" + jt + ") " + e + ")";
            boolean unitParam = f.params.size() == 1 && f.params.get(0).kind.equals("unit");
            boolean unitResult = f.result.kind.equals("unit");
            String call;
            if (unitParam) call = unitResult ? fn + ".run()" : fn + ".get()";
            else if (unitResult) call = fn + ".accept(" + String.join(", ", args) + ")";
            else call = fn + ".apply(" + String.join(", ", args) + ")";
            String body = unitResult ? "{ " + call + "; return b().unit(); }" : toOCaml(f.result, call);
            return "b().closure(" + xs + " -> " + body + ", " + f.params.size() + ")";
        }

        /** A Java function calling the OCaml closure e. */
        private String functionOf(T t, String e) {
            Fn f = uncurry(t);
            String c = "c" + (fresh++);
            List<String> ps = new ArrayList<>(), args = new ArrayList<>();
            boolean unitParam = f.params.size() == 1 && f.params.get(0).kind.equals("unit");
            for (int i = 0; i < f.params.size(); i++) {
                String a = "a" + (fresh++);
                ps.add(a);
                args.add(toOCaml(f.params.get(i), a));
            }
            String target = exceptions.isEmpty() ? "b().applyRaw(" + c
                    : "invoke(argv -> b().applyRaw(" + c + ", argv)";
            String call = target + (unitParam ? ", b().unit()" : ", " + String.join(", ", args)) + ")";
            String body = f.result.kind.equals("unit") ? "{ " + call + "; }" : toJava(f.result, call);
            String lambda = "(" + (unitParam ? "" : String.join(", ", ps)) + ") -> " + body;
            return "((Function<Object, " + functionType(t) + ">) " + c + " -> " + lambda + ").apply(" + e + ")";
        }

        private void declaration(StringBuilder sb, Decl decl) {
            declParams = decl.params;
            try {
                declarationBody(sb, decl);
            } finally {
                declParams = List.of();
            }
        }

        private void declarationBody(StringBuilder sb, Decl decl) {
            String n = typeNames.get(decl.name);
            List<String> tps = decl.params.stream().map(this::typeVar).toList();
            String gen = tps.isEmpty() ? "" : "<" + String.join(", ", tps) + ">";
            String self = n + gen;
            // converter parameters for type parameters
            StringBuilder toOcParams = new StringBuilder(), toJParams = new StringBuilder(), passOc = new StringBuilder(),
                    passJ = new StringBuilder();
            for (String tp : tps) {
                toOcParams.append(", Function<").append(tp).append(", Object> of").append(tp);
                toJParams.append(", Function<Object, ").append(tp).append("> to").append(tp);
                passOc.append(", of").append(tp);
                passJ.append(", to").append(tp);
            }
            sb.append("\n    /** OCaml type ").append(decl.name).append(". */\n");
            switch (decl.kind) {
                case "record" -> {
                    sb.append("    public record ").append(self).append('(').append(String.join(", ",
                            decl.fields.stream().map(f -> jtype(f.type, false) + " " + javaIdent(f.name)).toList()))
                            .append(") {}\n");
                    String v = "v";
                    List<String> oc = new ArrayList<>(), j = new ArrayList<>();
                    for (int i = 0; i < decl.fields.size(); i++) {
                        Field f = decl.fields.get(i);
                        String get = "r." + javaIdent(f.name) + "()";
                        switch (decl.repr) {
                            case "float" -> {
                                oc.add(get);
                                j.add("b().floatField(v, " + i + ")");
                            }
                            case "unboxed" -> {
                                oc.add(toOCaml(f.type, get));
                                j.add(toJava(f.type, v));
                            }
                            default -> {
                                oc.add(toOCaml(f.type, get));
                                j.add(toJava(f.type, "b().field(v, " + i + ")"));
                            }
                        }
                    }
                    String ocBody = switch (decl.repr) {
                        case "float" -> "b().floats(" + String.join(", ", oc) + ")";
                        case "unboxed" -> oc.get(0);
                        default -> "b().block(0, " + String.join(", ", oc) + ")";
                    };
                    sb.append("    static ").append(gen.isEmpty() ? "" : gen + " ").append("Object ocaml").append(n).append('(')
                            .append(self).append(" r").append(toOcParams).append(") {\n        return ").append(ocBody).append(";\n    }\n");
                    sb.append("    static ").append(gen.isEmpty() ? "" : gen + " ").append(self).append(" java").append(n)
                            .append("(Object v").append(toJParams).append(") {\n        return new ")
                            .append(gen.isEmpty() ? n : n + "<>").append('(').append(String.join(", ", j)).append(");\n    }\n");
                }
                case "variant" -> {
                    List<String> permits = new ArrayList<>();
                    for (Ctor c : decl.ctors) permits.add(n + "." + javaIdent(c.name));
                    sb.append("    public sealed interface ").append(self).append(" permits ").append(String.join(", ", permits))
                            .append(" {\n");
                    for (Ctor c : decl.ctors) {
                        sb.append("        record ").append(javaIdent(c.name)).append(gen).append('(')
                                .append(String.join(", ", c.args.stream().map(f -> jtype(f.type, false) + " " + javaIdent(f.name)).toList()))
                                .append(") implements ").append(self).append(" {}\n");
                    }
                    sb.append("    }\n");
                    // to OCaml
                    sb.append("    static ").append(gen.isEmpty() ? "" : gen + " ").append("Object ocaml").append(n).append('(')
                            .append(self).append(" r").append(toOcParams).append(") {\n");
                    int constant = 0, block = 0;
                    StringBuilder consts = new StringBuilder(), blocks = new StringBuilder();
                    for (Ctor c : decl.ctors) {
                        String cn = n + "." + javaIdent(c.name) + gen;
                        String var = "c" + (fresh++);
                        if (c.args.isEmpty()) {
                            sb.append("        if (r instanceof ").append(n).append('.').append(javaIdent(c.name))
                                    .append(") return b().ofLong(").append(constant).append(");\n");
                            consts.append("            case ").append(constant++).append(" -> new ").append(n).append('.')
                                    .append(javaIdent(c.name)).append(gen.isEmpty() ? "" : "<>").append("();\n");
                            continue;
                        }
                        List<String> oc = new ArrayList<>(), j = new ArrayList<>();
                        for (int i = 0; i < c.args.size(); i++) {
                            Field f = c.args.get(i);
                            oc.add(toOCaml(f.type, var + "." + javaIdent(f.name) + "()"));
                            j.add(toJava(f.type, decl.repr.equals("unboxed") ? "v" : "b().field(v, " + i + ")"));
                        }
                        String ocv = decl.repr.equals("unboxed") ? oc.get(0) : "b().block(" + block + ", " + String.join(", ", oc) + ")";
                        sb.append("        if (r instanceof ").append(cn).append(' ').append(var).append(") return ").append(ocv).append(";\n");
                        String make = "new " + n + "." + javaIdent(c.name) + (gen.isEmpty() ? "" : "<>") + "(" + String.join(", ", j) + ")";
                        if (decl.repr.equals("unboxed")) blocks.append("        return ").append(make).append(";\n");
                        else blocks.append("            case ").append(block).append(" -> ").append(make).append(";\n");
                        block++;
                    }
                    sb.append("        throw new IllegalArgumentException(\"null ").append(n).append("\");\n    }\n");
                    // to Java
                    sb.append("    static ").append(gen.isEmpty() ? "" : gen + " ").append(self).append(" java").append(n)
                            .append("(Object v").append(toJParams).append(") {\n");
                    if (decl.repr.equals("unboxed")) {
                        sb.append(blocks);
                    } else {
                        if (constant > 0) {
                            sb.append("        if (!b().isBlock(v)) return switch (b().constant(v)) {\n").append(consts)
                                    .append("            default -> throw new IllegalStateException(\"bad ").append(n).append("\");\n        };\n");
                        }
                        if (block > 0) {
                            sb.append("        return switch (b().tag(v)) {\n").append(blocks)
                                    .append("            default -> throw new IllegalStateException(\"bad ").append(n).append("\");\n        };\n");
                        } else {
                            sb.append("        throw new IllegalStateException(\"bad ").append(n).append("\");\n");
                        }
                    }
                    sb.append("    }\n");
                }
                default -> {
                    sb.append("    /** An opaque OCaml value: obtained from and passed back to OCaml functions. */\n");
                    sb.append("    public static final class ").append(self).append(" {\n        final Object value;\n\n        ")
                            .append(n).append("(Object value) {\n            this.value = value;\n        }\n    }\n");
                    sb.append("    static ").append(gen.isEmpty() ? "" : gen + " ").append("Object ocaml").append(n).append('(')
                            .append(self).append(" r").append(toOcParams).append(") {\n        return r.value;\n    }\n");
                    sb.append("    static ").append(gen.isEmpty() ? "" : gen + " ").append(self).append(" java").append(n)
                            .append("(Object v").append(toJParams).append(") {\n        return new ")
                            .append(gen.isEmpty() ? n : n + "<>").append("(v);\n    }\n");
                }
            }
        }
    }

    // ------------------------------------------------------------------ names

    /** snake_case → camelCase. */
    static String camel(String s) {
        StringBuilder sb = new StringBuilder();
        boolean up = false;
        for (char c : s.toCharArray()) {
            if (c == '_' && sb.length() > 0) {
                up = true;
            } else if (c == '\'') {
                sb.append('_');
            } else {
                sb.append(up ? Character.toUpperCase(c) : c);
                up = false;
            }
        }
        return sb.toString();
    }

    static String upper(String s) {
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    private static final Set<String> JAVA_KEYWORDS = Set.of("abstract", "assert", "boolean", "break", "byte", "case",
            "catch", "char", "class", "const", "continue", "default", "do", "double", "else", "enum", "extends", "final",
            "finally", "float", "for", "goto", "if", "implements", "import", "instanceof", "int", "interface", "long",
            "native", "new", "package", "private", "protected", "public", "return", "short", "static", "strictfp",
            "super", "switch", "synchronized", "this", "throw", "throws", "transient", "try", "void", "volatile",
            "while", "true", "false", "null", "var", "record", "yield", "sealed", "permits", "_");

    static String javaIdent(String s) {
        return JAVA_KEYWORDS.contains(s) ? s + "_" : s;
    }
}
