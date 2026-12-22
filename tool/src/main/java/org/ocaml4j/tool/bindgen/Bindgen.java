package org.ocaml4j.tool.bindgen;

import java.io.IOException;
import java.lang.classfile.Signature;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Typed OCaml bindings from Java class files.
 *
 * <p>Output (a dune library "jbind", wrapped false):
 * <ul>
 * <li>{@code jtypes.ml}: one type per Java class in scope, a polymorphic variant of
 *     the class's tag and all its supertypes' tags over {@code Jvm.typed};
 * <li>one module per bound class ({@code Java_util_ArrayList}), depending only on
 *     Jtypes and Jvm, so classes can refer to each other freely;
 * <li>alias modules by package ({@code Java.Util.ArrayList}).
 * </ul>
 */
public final class Bindgen {
    public static final int VERSION = 1;

    /** What to bind. */
    public record Config(List<String> classes, List<String> packages, boolean scan, Set<String> nullable) {}

    private final ClassPath cp;
    private final Config config;
    private final Map<String, JClass> loaded = new HashMap<>();
    private final Set<String> missing = new HashSet<>();
    private final Set<String> bound = new TreeSet<>();      // classes that get a module
    private final Set<String> universe = new TreeSet<>();   // classes that get a type
    private final Map<String, String> mangled = new HashMap<>();
    private final Set<String> usedMangled = new HashSet<>();
    private final List<String> warnings = new ArrayList<>();
    private final Set<String> primitives = new TreeSet<>(); // jvm: primitive names of the externals

    private final Javadoc javadoc;

    /** Method index for the ocamlj ppx (obj#!meth): see {@link #indexClass} and {@link #indexMember}. */
    public static final String METHOD_INDEX = "methods.idx";
    private final StringBuilder index = new StringBuilder();

    /** File in the bindings directory listing "mangled-name binary-class-name" per line. */
    public static final String JTYPES_CLASSES = "jtypes.classes";

    private Bindgen(ClassPath cp, Config config, Javadoc javadoc) {
        this.cp = cp;
        this.config = config;
        this.javadoc = javadoc;
    }

    /** Result of a run: files to write (relative path → contents) and diagnostics. */
    public record Output(Map<String, String> files, List<String> classes, List<String> warnings,
                         List<String> primitives) {}

    public static Output generate(List<Path> jars, Config config, List<Path> sourceRoots) throws IOException {
        return generate(jars, config, sourceRoots, Map.of());
    }

    /** As {@link #generate}, with editor buffers (absolute path → text) read instead of the files. */
    public static Output generate(List<Path> jars, Config config, List<Path> sourceRoots, Map<Path, String> buffers)
            throws IOException {
        return generate(jars, config, sourceRoots, buffers, null);
    }

    /**
     * Where generate keeps its last output: the bindings are a function of the classes the run
     * starts from (the configured ones and those the sources name), the class path, the JDK and
     * the tool, so an edit that names no new Java class reuses them. key is a digest of those.
     */
    public interface Cache {
        Output get(String key);

        void put(String key, Output output);
    }

    /** As {@link #generate}, reusing cache's output when the run would start from the same classes. */
    public static Output generate(List<Path> jars, Config config, List<Path> sourceRoots, Map<Path, String> buffers,
            Cache cache) throws IOException {
        try (ClassPath cp = new ClassPath(jars); Javadoc docs = new Javadoc(jars)) {
            Bindgen b = new Bindgen(cp, config, docs);
            b.buffers = buffers;
            Set<String> roots = b.roots(sourceRoots);
            String key = cache == null ? null : cacheKey(jars, config, roots);
            if (key != null) {
                Output hit = cache.get(key);
                if (hit != null) return hit;
            }
            Output out = b.run(roots);
            if (key != null) cache.put(key, out);
            return out;
        }
    }

    private static String cacheKey(List<Path> jars, Config config, Set<String> roots) throws IOException {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            StringBuilder sb = new StringBuilder("bindgen 1\n");
            sb.append(System.getProperty("java.home")).append('\n').append(System.getProperty("java.version")).append('\n');
            Path self = Path.of(Bindgen.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            stamp(sb, self);
            for (Path j : jars) stamp(sb, j);
            sb.append(config).append('\n');
            for (String r : roots) sb.append(r).append('\n');
            return java.util.HexFormat.of().formatHex(md.digest(sb.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException | java.net.URISyntaxException e) {
            return null;
        }
    }

    /** A file's or directory tree's path, sizes and modification times. */
    private static void stamp(StringBuilder sb, Path p) throws IOException {
        if (Files.isDirectory(p)) {
            try (var files = Files.walk(p)) {
                for (Path f : files.filter(Files::isRegularFile).sorted().toList()) stamp(sb, f);
            }
            return;
        }
        if (!Files.exists(p)) {
            sb.append(p).append(" -\n");
            return;
        }
        sb.append(p).append(' ').append(Files.size(p)).append(' ').append(Files.getLastModifiedTime(p).toMillis()).append('\n');
    }

    private Map<Path, String> buffers = Map.of();

    // ------------------------------------------------------------------ loading

    JClass load(String internal) {
        if (loaded.containsKey(internal)) return loaded.get(internal);
        if (missing.contains(internal)) return null;
        byte[] bytes = cp.bytes(internal);
        if (bytes == null) {
            missing.add(internal);
            return null;
        }
        JClass c = new JClass(bytes);
        loaded.put(internal, c);
        return c;
    }

    /** "java.util.Map.Entry" or "java.util.Map$Entry" → internal name, or null. */
    private String resolveBinaryName(String name) {
        String n = name.replace('.', '/');
        if (cp.exists(n)) return n;
        // turn trailing '/' separators into '$' from the right
        int i = n.lastIndexOf('/');
        while (i > 0) {
            n = n.substring(0, i) + "$" + n.substring(i + 1);
            if (cp.exists(n)) return n;
            i = n.lastIndexOf('/', i - 1);
        }
        return null;
    }

    private static final Pattern OPEN = Pattern.compile(
            "\\bopen!?\\s+([A-Z][A-Za-z0-9_]*(?:\\.[A-Z][A-Za-z0-9_]*)*)|\\b([A-Z][A-Za-z0-9_]*(?:\\.[A-Z][A-Za-z0-9_]*)*)\\.\\(");
    // the target may be one segment, resolved through opens (open Org.Apache.Spark.Sql ... module F = Functions)
    private static final Pattern ALIAS = Pattern.compile(
            "\\bmodule\\s+([A-Z][A-Za-z0-9_]*)\\s*=\\s*([A-Z][A-Za-z0-9_]*(?:\\.[A-Z][A-Za-z0-9_]*)*)");
    private static final Pattern RELATIVE = Pattern.compile(
            "(?<![.A-Za-z0-9_])([A-Z][A-Za-z0-9_]*)((?:\\.[A-Z][A-Za-z0-9_]*)*)\\.[a-z_(]");
    /** Candidate absolute paths for Head.Rest, through opens and module aliases. */
    private static void expand(String head, String rest, List<String> opens, Map<String, String> aliases,
                               Set<String> out, int depth) {
        if (depth > 4) return;
        out.add(head + rest);
        for (String op : opens) out.add(op + "." + head + rest);
        String target = aliases.get(head);
        if (target != null) {
            int dot = target.indexOf('.');
            expand(dot < 0 ? target : target.substring(0, dot), (dot < 0 ? "" : target.substring(dot)) + rest,
                    opens, aliases, out, depth + 1);
        }
    }

    private static final Pattern MODULE_PATH = Pattern.compile("\\b([A-Z][A-Za-z0-9_]*(?:\\.[A-Z][A-Za-z0-9_]*)+)");

    /** Classes referenced from OCaml sources as package paths, e.g. Java.Sql.DriverManager. */
    private Set<String> scan(List<Path> roots) throws IOException {
        Set<String> paths = new TreeSet<>();
        List<Path> sources = new ArrayList<>();
        for (Path root : roots) {
            if (!Files.isDirectory(root)) continue;
            try (Stream<Path> files = Files.walk(root)) {
                files.filter(p -> {
                    String s = p.toString();
                    return (s.endsWith(".ml") || s.endsWith(".mli")) && !s.contains("/_build/")
                            && !s.contains("/ocamlj-gen/");
                }).forEach(f -> sources.add(f.toAbsolutePath()));
            }
        }
        for (Path b : buffers.keySet()) if (!sources.contains(b.toAbsolutePath())) sources.add(b.toAbsolutePath());
        {
            {
                for (Path f : sources) {
                    String text = buffers.containsKey(f) ? buffers.get(f) : Files.readString(f);
                    Matcher m = MODULE_PATH.matcher(text);
                    while (m.find()) paths.add(m.group(1));
                    // opened paths (open P, let open P in, P.( ... )) and module aliases (module A = P)
                    List<String> opens = new ArrayList<>();
                    Map<String, String> aliases = new HashMap<>();
                    Matcher o = OPEN.matcher(text);
                    while (o.find()) opens.add(o.group(1) != null ? o.group(1) : o.group(2));
                    Matcher a = ALIAS.matcher(text);
                    while (a.find()) aliases.put(a.group(1), a.group(2));
                    Matcher r = RELATIVE.matcher(text);
                    while (r.find()) {
                        expand(r.group(1), r.group(2) == null ? "" : r.group(2), opens, aliases, paths, 0);
                    }
                }
            }
        }
        Set<String> out = new TreeSet<>();
        for (String p : paths) {
            String[] seg = p.split("\\.");
            // every split into package and class: a class may share its name with a package
            // (java.awt.Image and java.awt.image), so Java.Awt.Image.BufferedImage is tried as both
            for (int k = 1; k < seg.length; k++) {
                StringBuilder pkg = new StringBuilder();
                for (int i = 0; i < k; i++) {
                    if (i > 0) pkg.append('/');
                    pkg.append(Character.toLowerCase(seg[i].charAt(0))).append(seg[i].substring(1));
                }
                String cls = existingClass(pkg + "/", seg[k]);
                if (cls == null) continue;
                out.add(cls);
                for (int j = k + 1; j < seg.length; j++) {
                    String nested = existingClass(cls + "$", seg[j]);
                    if (nested == null) break;
                    cls = nested;
                    out.add(cls);
                }
            }
        }
        return out;
    }

    /** prefix + name, or prefix + name with a lower-case initial (org.apache.spark.sql.functions,
     *  whose module is Functions), if the class exists. */
    private String existingClass(String prefix, String name) {
        if (cp.exists(prefix + name)) return prefix + name;
        String lower = Character.toLowerCase(name.charAt(0)) + name.substring(1);
        return cp.exists(prefix + lower) ? prefix + lower : null;
    }

    // ------------------------------------------------------------------ names

    private static final Set<String> KEYWORDS = Set.of("and", "as", "assert", "asr", "begin", "class", "constraint",
            "do", "done", "downto", "else", "end", "exception", "external", "false", "for", "fun", "function",
            "functor", "if", "in", "include", "inherit", "initializer", "land", "lazy", "let", "lor", "lsl", "lsr",
            "lxor", "match", "method", "mod", "module", "mutable", "new", "nonrec", "object", "of", "open", "or",
            "private", "rec", "sig", "struct", "then", "to", "true", "try", "type", "val", "virtual", "when",
            "while", "with", "effect");
    /** Names used by the generated helpers in each class module. */
    private static final Set<String> RESERVED = Set.of("t", "jclass", "is_instance", "downcast", "of_obj", "of_exn",
            "implement", "extend", "of_fun", "upcast", "array_of_list", "to_list", "of_string", "to_string",
            "of_int", "to_int", "of_float", "to_float", "of_bool", "to_bool");

    /**
     * Conversions between OCaml values and the boxed classes, as [of_X]/[to_X] in their modules:
     * for passing an OCaml value where Java takes an Object (a generic parameter, varargs of
     * Object) and reading one back.
     */
    private static final Map<String, String[]> BOXES = Map.of(
            "java/lang/String", new String[] {"string", "Jvm.of_string s", "Jvm.to_string"},
            "java/lang/Long", new String[] {"int", "Jvm.of_int s", "Jvm.to_int"},
            "java/lang/Integer", new String[] {"int",
                    "(if s < -0x8000_0000 || s > 0x7fff_ffff then invalid_arg \"Java.Lang.Integer.of_int\";\n   Jvm.of_int32 (Int32.of_int s))",
                    "Jvm.to_int"},
            "java/lang/Double", new String[] {"float", "Jvm.of_float s", "Jvm.to_float"},
            "java/lang/Boolean", new String[] {"bool", "Jvm.of_bool s", "Jvm.to_bool"});

    /** Unique mangled name: java/util/Map$Entry → Java_util_Map_Entry. */
    String mangle(String internal) {
        String m = mangled.get(internal);
        if (m != null) return m;
        StringBuilder sb = new StringBuilder();
        for (char ch : internal.toCharArray()) {
            sb.append(Character.isLetterOrDigit(ch) && ch < 128 ? ch : '_');
        }
        sb.setCharAt(0, Character.toUpperCase(sb.charAt(0)));
        String base = sb.toString();
        String n = base;
        for (int i = 2; usedMangled.contains(n); i++) n = base + "_" + i;
        usedMangled.add(n);
        mangled.put(internal, n);
        return n;
    }

    String tag(String internal) {
        return "`" + mangle(internal);
    }

    String typeName(String internal) {
        String m = mangle(internal);
        return Character.toLowerCase(m.charAt(0)) + m.substring(1);
    }

    static String ident(String javaName) {
        String n = javaName;
        boolean allCaps = n.chars().noneMatch(Character::isLowerCase);
        if (allCaps) {
            n = n.toLowerCase();
        } else if (Character.isUpperCase(n.charAt(0))) {
            n = Character.toLowerCase(n.charAt(0)) + n.substring(1);
        }
        StringBuilder sb = new StringBuilder();
        for (char ch : n.toCharArray()) sb.append(Character.isLetterOrDigit(ch) && ch < 128 ? ch : '_');
        n = sb.toString();
        if (n.isEmpty() || Character.isDigit(n.charAt(0))) n = "_" + n;
        return n; // keywords are escaped on the final name (sanitizeKeepCase), after overload suffixes
    }

    static String tyvar(String javaName) {
        String n = ident(javaName).toLowerCase();
        if (KEYWORDS.contains(n)) n = n + "_";
        return "'" + n;
    }

    // ------------------------------------------------------------------ signatures

    static String internalOf(Signature.ClassTypeSig s) {
        return s.classDesc().descriptorString().substring(1).replace(";", "");
    }

    private static final Signature.ClassTypeSig OBJECT = Signature.ClassTypeSig.of(ClassDesc.of("java.lang.Object"));

    /** Substitutes type variables in a signature. */
    static Signature subst(Signature s, Map<String, Signature> env) {
        if (env.isEmpty()) return s;
        return switch (s) {
            case Signature.TypeVarSig tv -> env.getOrDefault(tv.identifier(), tv);
            case Signature.ArrayTypeSig a -> Signature.ArrayTypeSig.of(subst(a.componentSignature(), env));
            case Signature.ClassTypeSig c -> {
                if (c.typeArgs().isEmpty()) yield c;
                Signature.TypeArg[] args = new Signature.TypeArg[c.typeArgs().size()];
                for (int i = 0; i < args.length; i++) {
                    Signature.TypeArg a = c.typeArgs().get(i);
                    args[i] = switch (a) {
                        case Signature.TypeArg.Unbounded u -> u;
                        case Signature.TypeArg.Bounded b -> {
                            Signature.RefTypeSig bt = (Signature.RefTypeSig) subst(b.boundType(), env);
                            yield switch (b.wildcardIndicator()) {
                                case NONE -> Signature.TypeArg.of(bt);
                                case EXTENDS -> Signature.TypeArg.extendsOf(bt);
                                case SUPER -> Signature.TypeArg.superOf(bt);
                            };
                        }
                    };
                }
                yield Signature.ClassTypeSig.of(c.classDesc(), args);
            }
            default -> s;
        };
    }

    /** Collects class names referenced by a signature. */
    static void references(Signature s, Set<String> out) {
        switch (s) {
            case Signature.ClassTypeSig c -> {
                out.add(internalOf(c));
                for (Signature.TypeArg a : c.typeArgs()) {
                    if (a instanceof Signature.TypeArg.Bounded b) references(b.boundType(), out);
                }
            }
            case Signature.ArrayTypeSig a -> references(a.componentSignature(), out);
            default -> { }
        }
    }

    // ------------------------------------------------------------------ type mapping

    /** Mapping context: type variables in scope. */
    final class Ctx {
        final Map<String, String> vars = new LinkedHashMap<>();       // Java tvar → OCaml tvar
        final Map<String, Signature> erased = new HashMap<>();        // Java tvar → bound
        int fresh;

        Ctx copy() {
            Ctx c = new Ctx();
            c.vars.putAll(vars);
            c.erased.putAll(erased);
            return c;
        }

        String freshVar() {
            return "'w" + (++fresh);
        }
    }

    enum Side { PARAM, RESULT }

    record OT(String text, char code) {}

    private String objectType() {
        return "Jtypes." + typeName("java/lang/Object");
    }

    private static String apply(List<String> args, String name) {
        if (args.isEmpty()) return name;
        if (args.size() == 1) return args.get(0) + " " + name;
        return "(" + String.join(", ", args) + ") " + name;
    }

    private String tagWithArgs(String internal, List<String> args) {
        if (args.isEmpty()) return tag(internal);
        return tag(internal) + " of " + (args.size() == 1 ? args.get(0) : String.join(" * ", args));
    }

    private static Signature bound(Signature.TypeParam tp) {
        if (tp.classBound().isPresent()) return tp.classBound().get();
        if (!tp.interfaceBounds().isEmpty()) return tp.interfaceBounds().get(0);
        return OBJECT;
    }

    /** Erasure of a bound to a raw class type (avoids recursion through F-bounded type variables). */
    private static Signature eraseBound(Signature s) {
        return switch (s) {
            case Signature.ClassTypeSig c -> Signature.ClassTypeSig.of(c.classDesc());
            case Signature.ArrayTypeSig a -> Signature.ArrayTypeSig.of(eraseBound(a.componentSignature()));
            default -> OBJECT;
        };
    }

    private List<String> typeArgs(Signature.ClassTypeSig c, Ctx ctx, Side side, String prefix) {
        String internal = internalOf(c);
        JClass k = universe.contains(internal) ? load(internal) : null;
        int n = k == null ? 0 : k.typeParamCount();
        List<String> out = new ArrayList<>();
        if (n == 0) return out;
        if (c.typeArgs().size() != n) {
            for (int i = 0; i < n; i++) out.add(side == Side.PARAM ? ctx.freshVar() : prefix + typeName("java/lang/Object"));
            return out;
        }
        for (Signature.TypeArg a : c.typeArgs()) {
            switch (a) {
                case Signature.TypeArg.Unbounded u ->
                        out.add(side == Side.PARAM ? ctx.freshVar() : prefix + typeName("java/lang/Object"));
                case Signature.TypeArg.Bounded b -> {
                    switch (b.wildcardIndicator()) {
                        case NONE -> out.add(arg(b.boundType(), ctx, side, prefix));
                        case EXTENDS -> out.add(side == Side.PARAM ? ctx.freshVar() : arg(b.boundType(), ctx, side, prefix));
                        case SUPER -> out.add(side == Side.PARAM ? ctx.freshVar() : prefix + typeName("java/lang/Object"));
                    }
                }
            }
        }
        return out;
    }

    /** A type in argument position (generic arguments, array elements): Java objects stay objects. */
    String arg(Signature s, Ctx ctx, Side side, String prefix) {
        return switch (s) {
            case Signature.BaseTypeSig b -> switch (b.baseType()) {
                case 'Z' -> "bool";
                case 'J' -> "int64";
                case 'F', 'D' -> "float";
                default -> "int";
            };
            case Signature.TypeVarSig tv -> {
                String v = ctx.vars.get(tv.identifier());
                if (v != null) yield v;
                Signature b = ctx.erased.get(tv.identifier());
                yield b != null ? arg(b, ctx, side, prefix) : prefix + typeName("java/lang/Object");
            }
            case Signature.ArrayTypeSig a -> arg(a.componentSignature(), ctx, side, prefix) + " Jvm.Array.t";
            case Signature.ClassTypeSig c -> {
                String internal = internalOf(c);
                if (!universe.contains(internal)) yield prefix + typeName("java/lang/Object");
                yield apply(typeArgs(c, ctx, side, prefix), prefix + typeName(internal));
            }
            default -> prefix + typeName("java/lang/Object");
        };
    }

    private static OT base(char b) {
        return switch (b) {
            case 'Z' -> new OT("bool", 'Z');
            case 'B' -> new OT("int", 'B');
            case 'C' -> new OT("int", 'C');
            case 'S' -> new OT("int", 'S');
            case 'I' -> new OT("int", 'I');
            case 'J' -> new OT("int64", 'J');
            case 'F' -> new OT("float", 'F');
            case 'D' -> new OT("float", 'D');
            default -> new OT("unit", 'V');
        };
    }

    private static OT nullableOf(OT t, boolean nullable) {
        if (!nullable) return t;
        return new OT("(" + t.text() + ") option", Character.toLowerCase(t.code()));
    }

    /** A method parameter: subtypes accepted (open polymorphic variant). */
    OT param(Signature s, Ctx ctx, boolean nullable) {
        return switch (s) {
            case Signature.BaseTypeSig b -> base(b.baseType());
            case Signature.TypeVarSig tv -> {
                String v = ctx.vars.get(tv.identifier());
                if (v != null) yield nullableOf(new OT(v, 'O'), nullable);
                Signature b = ctx.erased.get(tv.identifier());
                yield b != null ? param(b, ctx, nullable) : nullableOf(new OT("_ Jvm.typed", 'O'), nullable);
            }
            case Signature.ArrayTypeSig a -> nullableOf(new OT(arg(a, ctx, Side.PARAM, "Jtypes."), 'O'), nullable);
            case Signature.ClassTypeSig c -> {
                String internal = internalOf(c);
                if (internal.equals("java/lang/String")) yield nullableOf(new OT("string", 'T'), nullable);
                if (!universe.contains(internal) || internal.equals("java/lang/Object")) {
                    yield nullableOf(new OT("_ Jvm.typed", 'O'), nullable);
                }
                String t = "[> " + tagWithArgs(internal, typeArgs(c, ctx, Side.PARAM, "Jtypes.")) + " ] Jvm.typed";
                yield nullableOf(new OT(t, 'O'), nullable);
            }
            default -> new OT("_ Jvm.typed", 'O');
        };
    }

    /** A result (or a callback argument): the exact closed type. */
    OT result(Signature s, Ctx ctx, boolean nullable) {
        return switch (s) {
            case Signature.BaseTypeSig b -> base(b.baseType());
            case Signature.TypeVarSig tv -> {
                String v = ctx.vars.get(tv.identifier());
                if (v != null) yield nullableOf(new OT(v, 'O'), nullable);
                Signature b = ctx.erased.get(tv.identifier());
                yield b != null ? result(b, ctx, nullable) : nullableOf(new OT(objectType(), 'O'), nullable);
            }
            case Signature.ClassTypeSig c when internalOf(c).equals("java/lang/String") ->
                    nullableOf(new OT("string", 'T'), nullable);
            default -> nullableOf(new OT(arg(s, ctx, Side.RESULT, "Jtypes."), 'O'), nullable);
        };
    }

    // ------------------------------------------------------------------ members

    /** A method as seen from a bound class: its owner's type variables substituted. */
    record Member(JClass.Method m, List<Signature> params, Signature result, List<Signature.TypeParam> typeParams,
                  String declaredIn) {}

    private static String erasedParams(String descriptor) {
        return descriptor.substring(0, descriptor.indexOf(')') + 1);
    }

    private static final Set<String> SKIPPED_OBJECT_METHODS = Set.of("wait", "notify", "notifyAll", "getClass");

    /** Supertypes of a class with substitution environments mapping their type variables to the class's context. */
    record Super(JClass cls, Map<String, Signature> env) {}

    List<Super> supertypes(JClass c, boolean includeInterfaces) {
        List<Super> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        Deque<Super> work = new ArrayDeque<>();
        work.add(new Super(c, Map.of()));
        while (!work.isEmpty()) {
            Super s = work.poll();
            if (!seen.add(s.cls().name)) continue;
            out.add(s);
            List<Signature.ClassTypeSig> sups = new ArrayList<>();
            if (s.cls().superSig() != null) sups.add(s.cls().superSig());
            if (includeInterfaces) sups.addAll(s.cls().signature.superinterfaceSignatures());
            for (Signature.ClassTypeSig sup : sups) {
                JClass k = load(internalOf(sup));
                if (k == null) continue;
                Map<String, Signature> env = new HashMap<>();
                var tps = k.signature.typeParameters();
                for (int i = 0; i < tps.size(); i++) {
                    Signature a = i < sup.typeArgs().size() && sup.typeArgs().get(i) instanceof Signature.TypeArg.Bounded b
                            ? b.boundType() : OBJECT;
                    env.put(tps.get(i).identifier(), subst(a, s.env()));
                }
                work.add(new Super(k, env));
            }
        }
        return out;
    }

    private Member member(JClass.Method m, Map<String, Signature> env, String declaredIn) {
        Map<String, Signature> e = new HashMap<>(env);
        for (var tp : m.signature().typeParameters()) e.remove(tp.identifier());
        List<Signature> ps = new ArrayList<>();
        for (Signature p : m.signature().arguments()) ps.add(subst(p, e));
        return new Member(m, ps, subst(m.signature().result(), e), m.signature().typeParameters(), declaredIn);
    }

    /** Public instance methods of a class, including inherited ones (most derived declaration wins). */
    List<Member> instanceMethods(JClass c) {
        Map<String, Member> out = new LinkedHashMap<>();
        for (Super s : supertypes(c, true)) {
            for (JClass.Method m : s.cls().methods) {
                if (!m.isPublic() || m.isStatic() || m.isSynthetic() || m.name().startsWith("<")) continue;
                if (s.cls().name.equals("java/lang/Object") && SKIPPED_OBJECT_METHODS.contains(m.name())) continue;
                if (!s.cls().isPublic && s.cls() != c && !s.cls().isInterface && !m.isPublic()) continue;
                out.putIfAbsent(m.name() + erasedParams(m.descriptor()), member(m, s.env(), s.cls().name));
            }
        }
        return new ArrayList<>(out.values());
    }

    // ------------------------------------------------------------------ run

    /** Gives a class bindings, with its enclosing classes so that a nested one is reachable. */
    private void bind(String r) {
        JClass c = load(r);
        if (c == null || !c.isPublic || c.simpleName == null) return;
        if (c.name.equals("module-info") || c.name.endsWith("/package-info")) return;
        bound.add(c.name);
        for (JClass o = c; o.outer != null; ) {
            JClass outer = load(o.outer);
            if (outer == null || !outer.isPublic) break;
            bound.add(outer.name);
            o = outer;
        }
    }

    /** The abstract methods an implementation provides (Object's public ones excluded), by name and erased parameters. */
    private List<Member> abstractMethods(List<Member> inst) {
        List<Member> abs = new ArrayList<>();
        Set<String> keys = new HashSet<>();
        for (Member m : inst) {
            if (!m.m().isAbstract()) continue;
            String key = m.m().name() + erasedParams(m.m().descriptor());
            if (OBJECT_PUBLIC.contains(key) || !keys.add(key)) continue;
            abs.add(m);
        }
        return abs;
    }

    /** A public interface with a single abstract method (Runnable, Comparator, Function). */
    private boolean isFunctional(JClass c) {
        return c.isInterface && c.isPublic && c.simpleName != null && abstractMethods(instanceMethods(c)).size() == 1;
    }

    Output run(List<Path> sourceRoots) throws IOException {
        return run(roots(sourceRoots));
    }

    /** The classes a run starts from: the configured classes and packages, and those the sources name. */
    Set<String> roots(List<Path> sourceRoots) throws IOException {
        Set<String> roots = new TreeSet<>();
        for (String c : config.classes()) {
            String n = resolveBinaryName(c);
            if (n == null) warnings.add("[bindgen] class not found: " + c);
            else roots.add(n);
        }
        for (String p : config.packages()) {
            List<String> cs = cp.classesInPackage(p);
            if (cs.isEmpty()) warnings.add("[bindgen] package not found: " + p);
            roots.addAll(cs);
        }
        if (config.scan()) roots.addAll(scan(sourceRoots));
        return roots;
    }

    private Output run(Set<String> roots) throws IOException {
        // Object is always bound: obj#!toString () and the like resolve through it for any receiver
        if (!roots.isEmpty()) roots.add("java/lang/Object");
        for (String r : roots) bind(r);
        // functional interfaces the bound classes' methods take (Consumer for forEach): they get
        // bindings too, so that of_fun and the ppx turn an OCaml function into one
        Set<String> functional = new TreeSet<>();
        for (String b : new ArrayList<>(bound)) {
            JClass c = load(b);
            List<Member> ms = new ArrayList<>(instanceMethods(c));
            for (JClass.Method m : c.methods) {
                if (m.isPublic() && !m.isSynthetic()) ms.add(member(m, Map.of(), c.name));
            }
            for (Member m : ms) {
                for (Signature p : m.params()) {
                    if (p instanceof Signature.ClassTypeSig cs && !bound.contains(internalOf(cs))) functional.add(internalOf(cs));
                }
            }
        }
        for (String f : functional) {
            JClass c = load(f);
            if (c != null && isFunctional(c)) bind(f);
        }
        // the type universe: bound classes, everything their members mention, and supertypes
        Set<String> refs = new TreeSet<>(bound);
        refs.add("java/lang/Object");
        refs.add("java/lang/String");
        refs.add("java/lang/Throwable");
        for (String b : bound) {
            JClass c = load(b);
            for (Member m : instanceMethods(c)) collect(m, refs);
            for (JClass.Method m : c.methods) {
                if ((m.isPublic() || m.isProtected()) && !m.isSynthetic()) collect(member(m, Map.of(), c.name), refs);
            }
            for (JClass.Field f : c.fields) if (f.isPublic()) references(f.signature(), refs);
            for (Super s : supertypes(c, true)) {
                for (JClass.Method m : s.cls().methods) {
                    if (m.isProtected() && !m.isStatic()) collect(member(m, s.env(), s.cls().name), refs);
                }
            }
        }
        Deque<String> work = new ArrayDeque<>(refs);
        while (!work.isEmpty()) {
            String n = work.poll();
            if (universe.contains(n)) continue;
            JClass c = load(n);
            if (c == null) continue;
            universe.add(n);
            if (c.superSig() != null) work.add(internalOf(c.superSig()));
            for (var i : c.signature.superinterfaceSignatures()) work.add(internalOf(i));
            for (var tp : c.signature.typeParameters()) {
                Set<String> bs = new TreeSet<>();
                references(bound(tp), bs);
                work.addAll(bs);
            }
        }
        for (String n : universe) mangle(n); // stable names, in sorted order

        Map<String, String> files = new TreeMap<>();
        files.put("dune", """
                ; Generated by ocamlj bindgen (do not edit).
                (library
                 (name jbind)
                 (wrapped false)
                 (libraries jvm)
                 (flags (:standard -w -a)))
                """);
        files.put("jtypes.ml", jtypes());
        // Jtypes name → Java class, for typed facades of OCaml modules (JavaExport)
        StringBuilder classes = new StringBuilder();
        for (String n : universe) classes.append(mangle(n)).append(' ').append(n.replace('/', '.')).append('\n');
        files.put(JTYPES_CLASSES, classes.toString());
        for (String b : bound) {
            files.put(fileName(mangle(b)), classModule(load(b)));
        }
        files.putAll(aliasModules());
        files.put(METHOD_INDEX, index.toString());
        return new Output(files, bound.stream().map(s -> s.replace('/', '.')).toList(), warnings,
                List.copyOf(primitives));
    }

    private static void collect(Member m, Set<String> refs) {
        for (Signature p : m.params()) references(p, refs);
        references(m.result(), refs);
        for (var tp : m.typeParams()) references(bound(tp), refs);
    }

    private static String fileName(String module) {
        return Character.toLowerCase(module.charAt(0)) + module.substring(1) + ".ml";
    }

    // ------------------------------------------------------------------ Jtypes

    /** Tags of a class and all its supertypes, with arguments. */
    private List<String> tags(JClass c, List<String> args) {
        List<String> out = new ArrayList<>();
        Ctx ctx = new Ctx();
        var tps = c.signature.typeParameters();
        for (int i = 0; i < tps.size(); i++) ctx.vars.put(tps.get(i).identifier(), args.get(i));
        Set<String> seen = new HashSet<>();
        tagsInto(c, ctx, out, seen);
        return out;
    }

    private void tagsInto(JClass c, Ctx ctx, List<String> out, Set<String> seen) {
        if (!seen.add(c.name)) return;
        List<String> args = new ArrayList<>();
        for (var tp : c.signature.typeParameters()) {
            args.add(ctx.vars.getOrDefault(tp.identifier(), typeName("java/lang/Object")));
        }
        out.add(tagWithArgs(c.name, args));
        List<Signature.ClassTypeSig> sups = new ArrayList<>();
        if (c.superSig() != null) sups.add(c.superSig());
        sups.addAll(c.signature.superinterfaceSignatures());
        if (c.isInterface && sups.isEmpty()) sups.add(OBJECT);
        for (Signature.ClassTypeSig s : sups) {
            String n = internalOf(s);
            if (!universe.contains(n)) continue;
            JClass k = load(n);
            Ctx kctx = new Ctx();
            List<String> kargs = new ArrayList<>(typeArgs(s, ctx, Side.RESULT, ""));
            // Recursive type abbreviations must be regular (Class<T> implements OfField<Class<?>> is not):
            // a generic argument is kept unless the types it mentions can reach the class being defined.
            for (int i = 0; i < kargs.size(); i++) {
                String a = kargs.get(i);
                if (a.matches("'?[A-Za-z0-9_']+")) continue;
                if (regularityRoot != null && reaches(mentions(a), regularityRoot)) kargs.set(i, typeName("java/lang/Object"));
            }
            var ktps = k.signature.typeParameters();
            for (int i = 0; i < ktps.size() && i < kargs.size(); i++) kctx.vars.put(ktps.get(i).identifier(), kargs.get(i));
            tagsInto(k, kctx, out, seen);
        }
    }

    /** The type being defined while computing tags (null: keep every argument, for the mention graph). */
    private String regularityRoot;
    private final Map<String, Set<String>> mentionGraph = new HashMap<>();
    private static final Pattern TYPE_IDENT = Pattern.compile("(?<![`'A-Za-z0-9_.])([a-z][A-Za-z0-9_]*)");

    private Set<String> mentions(String text) {
        Set<String> out = new HashSet<>();
        Matcher m = TYPE_IDENT.matcher(text);
        while (m.find()) out.add(m.group(1));
        return out;
    }

    private boolean reaches(Set<String> from, String target) {
        Deque<String> work = new ArrayDeque<>(from);
        Set<String> seen = new HashSet<>();
        while (!work.isEmpty()) {
            String n = work.poll();
            if (n.equals(target)) return true;
            if (!seen.add(n)) continue;
            work.addAll(mentionGraph.getOrDefault(n, Set.of()));
        }
        return false;
    }

    private String jtypes() {
        // the mention graph over unrestricted definitions (a superset of the final one, so the check is conservative)
        for (String n : universe) {
            JClass c = load(n);
            List<String> params = new ArrayList<>();
            for (var tp : c.signature.typeParameters()) params.add(tyvar(tp.identifier()));
            regularityRoot = null;
            Set<String> ms = new HashSet<>();
            for (String t : tags(c, params)) {
                int of = t.indexOf(" of ");
                if (of >= 0) ms.addAll(mentions(t.substring(of + 4)));
            }
            mentionGraph.put(typeName(n), ms);
        }
        StringBuilder sb = new StringBuilder();
        boolean first = true;
        Map<String, List<String>> generic = new LinkedHashMap<>();
        for (String n : universe) {
            JClass c = load(n);
            List<String> params = new ArrayList<>();
            for (var tp : c.signature.typeParameters()) params.add(tyvar(tp.identifier()));
            sb.append(first ? "type " : "and ");
            first = false;
            // only a generic type can be used with other arguments than its own
            regularityRoot = params.isEmpty() ? null : typeName(n);
            if (!params.isEmpty()) generic.put(typeName(n), params);
            sb.append(apply(params, typeName(n))).append(" =\n  [ ")
                    .append(String.join("\n  | ", tags(c, params))).append(" ] Jvm.typed\n");
        }
        // Java type arguments are objects: (string, int) HashMap.t is a type error, not a
        // ClassCastException when a get returns a Java object as a string. The constraints go on
        // abbreviations after the recursive definition, in which OCaml would check them against
        // types it considers abstract (raw_ names: the unconstrained types).
        Matcher m = Pattern.compile("\\b[a-z][A-Za-z0-9_]*\\b").matcher(sb);
        StringBuilder group = new StringBuilder("(* Generated by ocamlj bindgen (do not edit): one type per Java class in scope. *)\n\n");
        while (m.find()) {
            String t = m.group();
            m.appendReplacement(group, generic.containsKey(t) ? "raw_" + t : t);
        }
        m.appendTail(group);
        group.append('\n');
        for (var e : generic.entrySet()) {
            String applied = apply(e.getValue(), e.getKey());
            group.append("type ").append(applied).append(" = ").append(apply(e.getValue(), "raw_" + e.getKey()));
            for (String tp : e.getValue()) group.append(" constraint ").append(tp).append(" = _ Jvm.typed");
            group.append('\n');
        }
        return group.toString();
    }

    // ------------------------------------------------------------------ class modules

    private Ctx classCtx(JClass c) {
        Ctx ctx = new Ctx();
        for (var tp : c.signature.typeParameters()) ctx.vars.put(tp.identifier(), tyvar(tp.identifier()));
        return ctx;
    }

    private String selfType(JClass c, Ctx ctx) {
        List<String> args = new ArrayList<>();
        for (var tp : c.signature.typeParameters()) args.add(ctx.vars.get(tp.identifier()));
        return "[> " + tagWithArgs(c.name, args) + " ] Jvm.typed";
    }

    private String classType(JClass c) {
        List<String> args = new ArrayList<>();
        for (var tp : c.signature.typeParameters()) args.add(tyvar(tp.identifier()));
        return apply(args, "t");
    }

    /** Context for a member: the class's variables plus the method's own (bound if used in parameters). */
    private Ctx memberCtx(Ctx classCtx, Member m, boolean eraseAll) {
        Ctx ctx = classCtx.copy();
        Set<String> inParams = new HashSet<>();
        for (Signature p : m.params()) tyvarsIn(p, inParams);
        for (var tp : m.typeParams()) {
            String id = tp.identifier();
            if (!eraseAll && inParams.contains(id)) {
                String v = tyvar(id);
                while (ctx.vars.containsValue(v)) v = v + "_";
                ctx.vars.put(id, v);
            } else {
                ctx.vars.remove(id);
                ctx.erased.put(id, eraseBound(bound(tp)));
            }
        }
        return ctx;
    }

    private static void tyvarsIn(Signature s, Set<String> out) {
        switch (s) {
            case Signature.TypeVarSig tv -> out.add(tv.identifier());
            case Signature.ArrayTypeSig a -> tyvarsIn(a.componentSignature(), out);
            case Signature.ClassTypeSig c -> {
                for (var a : c.typeArgs()) if (a instanceof Signature.TypeArg.Bounded b) tyvarsIn(b.boundType(), out);
            }
            default -> { }
        }
    }

    private static String simpleParamName(ClassDesc d) {
        String n = d.displayName();
        n = n.replace("[]", "_array");
        int dollar = n.lastIndexOf('$');
        if (dollar >= 0) n = n.substring(dollar + 1);
        return n;
    }

    /** Assigns OCaml names: overloaded members get a suffix from their parameter types. */
    private static Map<Object, String> assignNames(Map<Object, String> bases, Map<Object, String> descriptors,
                                                   Set<String> taken) {
        return assignNames(bases, descriptors, taken, true);
    }

    /** checkReserved: avoid the names of the generated helpers (for Java members, not for the helpers). */
    private static Map<Object, String> assignNames(Map<Object, String> bases, Map<Object, String> descriptors,
                                                   Set<String> taken, boolean checkReserved) {
        Map<String, List<Object>> groups = new LinkedHashMap<>();
        for (var e : bases.entrySet()) groups.computeIfAbsent(e.getValue(), k -> new ArrayList<>()).add(e.getKey());
        Map<Object, String> out = new LinkedHashMap<>();
        for (var g : groups.entrySet()) {
            String base = g.getKey();
            List<Object> members = g.getValue();
            for (Object m : members) {
                String name = base;
                String desc = descriptors.get(m);
                if (members.size() > 1 && desc != null) {
                    MethodTypeDesc mt = MethodTypeDesc.ofDescriptor(desc);
                    if (mt.parameterCount() > 0) {
                        StringBuilder sb = new StringBuilder(base);
                        for (ClassDesc p : mt.parameterList()) sb.append('_').append(simpleParamName(p));
                        name = sb.toString();
                    }
                }
                name = sanitizeKeepCase(name);
                while (taken.contains(name) || (checkReserved && RESERVED.contains(name))) name = name + "'";
                taken.add(name);
                out.put(m, name);
            }
        }
        return out;
    }

    private static String sanitizeKeepCase(String n) {
        StringBuilder sb = new StringBuilder();
        for (char ch : n.toCharArray()) sb.append(Character.isLetterOrDigit(ch) && ch < 128 || ch == '\'' ? ch : '_');
        String s = sb.toString();
        if (KEYWORDS.contains(s)) s = s + "_";
        return s;
    }

    private static String ocamlString(String s) {
        StringBuilder sb = new StringBuilder("\"");
        for (byte b : s.getBytes(StandardCharsets.UTF_8)) {
            int c = b & 0xFF;
            if (c == '"' || c == '\\') sb.append('\\').append((char) c);
            else if (c >= 32 && c < 127) sb.append((char) c);
            else sb.append(String.format("\\x%02x", c));
        }
        return sb.append('"').toString();
    }

    private static String floatLiteral(double d) {
        if (Double.isNaN(d)) return "Float.nan";
        if (d == Double.POSITIVE_INFINITY) return "Float.infinity";
        if (d == Double.NEGATIVE_INFINITY) return "Float.neg_infinity";
        String h = Double.toHexString(d);
        return h.startsWith("-") ? "(" + h + ")" : h;
    }

    private String spec(List<OT> params, OT result, boolean varargsLast) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < params.size(); i++) {
            if (varargsLast && i == params.size() - 1) sb.append('*');
            sb.append(params.get(i).code());
        }
        return sb.append(':').append(result.code()).toString();
    }

    /** Parameters of a method: varargs become an OCaml list of the element type. */
    private List<OT> paramTypes(Member m, Ctx ctx, boolean varargs) {
        List<OT> out = new ArrayList<>();
        boolean[] nulls = m.m().nullableParams();
        int offset = nulls.length - m.params().size();
        for (int i = 0; i < m.params().size(); i++) {
            Signature p = m.params().get(i);
            boolean nullable = i + offset >= 0 && i + offset < nulls.length && nulls[i + offset];
            if (varargs && i == m.params().size() - 1 && p instanceof Signature.ArrayTypeSig a) {
                Signature el = a.componentSignature();
                OT e = el instanceof Signature.ClassTypeSig cs && !internalOf(cs).equals("java/lang/String")
                        ? new OT(arg(el, ctx, Side.PARAM, "Jtypes."), 'O')
                        : param(el, ctx, false);
                out.add(new OT(e.text() + " list", e.code()));
            } else {
                out.add(param(p, ctx, nullable));
            }
        }
        return out;
    }

    private boolean isThrowable(JClass c) {
        for (JClass k = c; k != null; ) {
            if (k.name.equals("java/lang/Throwable")) return true;
            if (k.superSig() == null) return false;
            k = load(internalOf(k.superSig()));
        }
        return false;
    }

    private String classModule(JClass c) {
        StringBuilder sb = new StringBuilder();
        String jname = c.binaryName();
        String jclass = jname;
        sb.append("(* Generated by ocamlj bindgen from ").append(jname).append(" (do not edit). *)\n\n");
        String cdoc = javadoc.classDoc(c.name);
        if (cdoc != null) sb.append(Javadoc.ocamlComment(cdoc)).append("\n\n");
        Ctx cctx = classCtx(c);
        String tdef = classType(c);
        sb.append("type ").append(tdef).append(" = ")
                .append(tdef.equals("t") ? "Jtypes." + typeName(c.name) : tdef.substring(0, tdef.length() - 1) + "Jtypes." + typeName(c.name))
                .append("\n");
        sb.append("let jclass = ").append(ocamlString(jclass)).append("\n");
        sb.append("let is_instance (o : _ Jvm.typed) = Jvm.instance_of (Jvm.to_obj o) jclass\n");
        sb.append("let downcast (o : _ Jvm.typed) : ").append(tdef).append(" =\n")
                .append("  if Jvm.is_null_typed o || is_instance o then Jvm.unsafe_typed (Jvm.to_obj o)\n")
                .append("  else invalid_arg (Jvm.class_name (Jvm.to_obj o) ^ \" is not a \" ^ jclass)\n");
        sb.append("let of_obj (o : Jvm.obj) : ").append(tdef).append(" = downcast (Jvm.unsafe_typed o)\n");
        // upcast: sound without a check, as a type with this class's tag is an instance of it;
        // unlike (o :> t), it does not need o's exact type
        List<String> targs = new ArrayList<>();
        for (var tp : c.signature.typeParameters()) targs.add(tyvar(tp.identifier()));
        sb.append("let upcast (o : [> ").append(tagWithArgs(c.name, targs)).append(" ] Jvm.typed) : ").append(tdef)
                .append(" = Jvm.unsafe_typed (Jvm.to_obj o)\n");
        sb.append("let array_of_list (l : ").append(tdef).append(" list) : ").append(tdef)
                .append(" Jvm.Array.t = Jvm.Array.of_list jclass l\n");
        if (supertypes(c, true).stream().anyMatch(sup -> sup.cls().name.equals("java/lang/Iterable"))) {
            sb.append("let to_list (o : [> ").append(tag("java/lang/Iterable")).append(" of 'e ] Jvm.typed) : 'e list =\n")
                    .append("  Stdlib.List.map Jvm.unsafe_typed (Jvm.to_list (Jvm.to_obj o))\n");
        }
        String[] box = BOXES.get(c.name);
        if (box != null) {
            String name = box[0];
            sb.append("let of_").append(name).append(" (s : ").append(name).append(") : t = Jvm.unsafe_typed (")
                    .append(box[1]).append(")\n");
            sb.append("let to_").append(name).append(" (o : [> ").append(tag(c.name)).append(" ] Jvm.typed) : ")
                    .append(name).append(" = ").append(box[2]).append(" (Jvm.to_obj o)\n");
        }
        if (isThrowable(c)) {
            sb.append("let of_exn : exn -> ").append(tdef).append(" option = function\n")
                    .append("  | Jvm.Java_exception e when Jvm.instance_of e jclass -> Some (Jvm.unsafe_typed e)\n")
                    .append("  | _ -> None\n");
        }
        // nested classes that are bound
        for (String b : bound) {
            JClass k = load(b);
            if (c.name.equals(k.outer)) {
                sb.append("module ").append(Character.toUpperCase(k.simpleName.charAt(0))).append(k.simpleName.substring(1))
                        .append(" = ").append(mangle(k.name)).append("\n");
            }
        }
        sb.append("\n");

        // collect members
        List<Member> ctors = new ArrayList<>();
        List<Member> statics = new ArrayList<>();
        if (!c.isInterface && !c.isAbstract) {
            for (JClass.Method m : c.methods) {
                if (m.name().equals("<init>") && m.isPublic() && !m.isSynthetic()) ctors.add(member(m, Map.of(), c.name));
            }
        }
        for (JClass.Method m : c.methods) {
            if (m.isStatic() && m.isPublic() && !m.isSynthetic() && !m.name().startsWith("<")) {
                statics.add(member(m, Map.of(), c.name));
            }
        }
        List<Member> inst = instanceMethods(c);
        List<JClass.Field> fields = c.fields.stream().filter(JClass.Field::isPublic).toList();

        Map<Object, String> bases = new LinkedHashMap<>();
        Map<Object, String> descs = new LinkedHashMap<>();
        // Constructors are "create", or "make" when the class has its own method named create (URI.create).
        boolean hasCreate = statics.stream().anyMatch(m -> m.m().name().equals("create"))
                || inst.stream().anyMatch(m -> m.m().name().equals("create"));
        for (Member m : ctors) {
            bases.put(m, hasCreate ? "make" : "create");
            descs.put(m, m.m().descriptor());
        }
        for (Member m : statics) {
            bases.put(m, ident(m.m().name()));
            descs.put(m, m.m().descriptor());
        }
        for (Member m : inst) {
            bases.put(m, ident(m.m().name()));
            descs.put(m, m.m().descriptor());
        }
        for (JClass.Field f : fields) {
            if (f.isStatic() && f.isFinal()) bases.put(f, ident(f.name()));
            else bases.put(f, "get_" + f.name());
        }
        Set<String> taken = new HashSet<>();
        Map<Object, String> names = assignNames(bases, descs, taken);
        indexClass(c);
        for (Member m : ctors) indexMember(names.get(m), "<init>", 'c', m, false);
        for (Member m : statics) {
            indexMember(names.get(m), m.m().name(), 's', m, m.m().nullableResult() || nullableConfigured(c, m.m().name()));
        }
        for (Member m : inst) {
            indexMember(names.get(m), m.m().name(), 'v', m, m.m().nullableResult() || nullableConfigured(c, m.m().name()));
        }
        for (JClass.Field f : fields) {
            if (f.isStatic() && f.isFinal() && f.constant() != null) continue;
            String r = nullableConfigured(c, f.name()) ? "-" : resultClass(f.signature());
            index.append("f ").append(names.get(f)).append(' ').append(f.name()).append(' ')
                    .append(f.isStatic() ? 'S' : 'I').append(' ').append(f.isFinal() ? '-' : 'w').append(' ')
                    .append(kindCode(f.signature())).append(' ').append(r).append('\n');
        }

        int[] counter = {0};
        // constructors
        for (Member m : ctors) {
            Ctx ctx = memberCtx(cctx, m, false);
            List<OT> ps = paramTypes(m, ctx, m.m().isVarargs());
            OT r = new OT(tdef, 'O');
            emitCall(sb, names.get(m), c, m, ps, r, ctx, 2, null, counter);
        }
        for (Member m : statics) {
            Ctx ctx = memberCtx(new Ctx(), m, false);
            List<OT> ps = paramTypes(m, ctx, m.m().isVarargs());
            OT r = result(m.result(), ctx, m.m().nullableResult() || nullableConfigured(c, m.m().name()));
            emitCall(sb, names.get(m), c, m, ps, r, ctx, 1, null, counter);
        }
        for (Member m : inst) {
            Ctx ctx = memberCtx(cctx, m, false);
            List<OT> ps = paramTypes(m, ctx, m.m().isVarargs());
            OT r = result(m.result(), ctx, m.m().nullableResult() || nullableConfigured(c, m.m().name()));
            emitCall(sb, names.get(m), c, m, ps, r, ctx, 0, selfType(c, ctx), counter);
        }
        for (JClass.Field f : fields) emitField(sb, names.get(f), c, f, cctx, counter, taken);
        if (c.isInterface) emitImplement(sb, c, cctx, inst, tdef);
        else if (!c.isFinal) emitExtend(sb, c, cctx, tdef);
        return sb.toString();
    }

    /**
     * Index lines for a class: "class MODULE BINARY-NAME SUPERTYPE,..." (all supertypes, binary
     * names), then one per member: "m LABEL JAVA-NAME KIND PARAM-KINDS RESULT-CLASS" with KIND c
     * (constructor), s (static) or v (instance method), PARAM-KINDS comma-separated (- for none),
     * and "f LABEL JAVA-NAME S|I -|w KIND RESULT-CLASS" for fields (w: has a setter set_NAME).
     * Parameter kinds: the Java base type (B S I J F D Z C), T string,
     * Lclass object of a class, [ array, ? type variable or other. RESULT-CLASS is a binary
     * class name, ":K" for a base type or String (kinds as for parameters), or - otherwise.
     * A functional interface has "m of_fun of_fun F - -" (its module's of_fun).
     */
    private void indexClass(JClass c) {
        List<String> sups = new ArrayList<>();
        for (Super s : supertypes(c, true)) sups.add(s.cls().name.replace('/', '.'));
        index.append("class ").append(mangle(c.name)).append(' ').append(c.binaryName()).append(' ')
                .append(String.join(",", sups)).append('\n');
    }

    private void indexMember(String label, String javaName, char kind, Member m, boolean nullable) {
        List<String> ps = new ArrayList<>();
        for (Signature p : m.params()) ps.add(kindCode(p));
        index.append("m ").append(label).append(' ').append(javaName).append(' ').append(kind).append(' ')
                .append(ps.isEmpty() ? "-" : String.join(",", ps)).append(' ')
                .append(kind == 'c' || nullable ? "-" : resultClass(m.result())).append('\n');
    }

    private static String kindCode(Signature s) {
        if (s instanceof Signature.BaseTypeSig b) {
            char t = b.baseType();
            return t == 'V' ? "?" : String.valueOf(t);
        }
        if (s instanceof Signature.ArrayTypeSig) return "[";
        if (s instanceof Signature.ClassTypeSig cs) {
            String n = internalOf(cs);
            return n.equals("java/lang/String") ? "T" : "L" + n.replace('/', '.');
        }
        return "?";
    }

    /** A result for the index: a class's binary name, ":K" for a scalar or string kind, or "-". */
    private String resultClass(Signature s) {
        if (s instanceof Signature.ClassTypeSig cs) {
            String n = internalOf(cs);
            if (n.equals("java/lang/String")) return ":T";
            if (universe.contains(n)) return n.replace('/', '.');
        }
        if (s instanceof Signature.BaseTypeSig b && b.baseType() != 'V') return ":" + b.baseType();
        return "-";
    }

    private boolean nullableConfigured(JClass c, String member) {
        return config.nullable().contains(c.binaryName() + "." + member)
                || config.nullable().contains(c.binaryName().replace('$', '.') + "." + member);
    }

    /**
     * A Java member as an OCaml external whose primitive name encodes it
     * ({@code JavaMember.primitiveName}): ocamlc records it like a C primitive, the interpreter binds
     * it per call site with the arguments it already has, and a compiler sees the exact member.
     */
    private void external(StringBuilder sb, String name, List<String> paramTypes, String resultType,
                          String className, String member, String descriptor, int kind, String spec) {
        external(sb, null, name, paramTypes, resultType, className, member, descriptor, kind, spec);
    }

    private void external(StringBuilder sb, String doc, String name, List<String> paramTypes, String resultType,
                          String className, String member, String descriptor, int kind, String spec) {
        if (doc != null) sb.append(Javadoc.ocamlComment(doc)).append('\n');
        String prim = org.ocaml4j.core.JavaMember.primitiveName(className, member, descriptor, kind, spec);
        primitives.add(prim);
        sb.append("external ").append(name).append(" : ");
        if (paramTypes.isEmpty()) sb.append("unit -> ");
        for (String t : paramTypes) sb.append(parenArrow(t)).append(" -> ");
        sb.append(resultType).append("\n  = ").append(ocamlString(prim)).append('\n');
    }

    /** A type as an arrow's argument: a function type needs parentheses. */
    private static String parenArrow(String t) {
        return t.contains("->") ? "(" + t + ")" : t;
    }

    private void emitCall(StringBuilder sb, String name, JClass c, Member m, List<OT> ps, OT r, Ctx ctx, int kind,
                          String self, int[] counter) {
        List<OT> specParams = new ArrayList<>();
        if (self != null) specParams.add(new OT(self, 'O'));
        specParams.addAll(ps);
        String jname = kind == 2 ? "<init>" : m.m().name();
        String doc = inheritedDoc(m.declaredIn() != null ? m.declaredIn() : c.name, jname, m.m().descriptor(),
                new HashSet<>());
        external(sb, doc, name, specParams.stream().map(OT::text).toList(), r.text(), c.binaryName(), jname,
                m.m().descriptor(), kind, spec(specParams, r, m.m().isVarargs()));
    }

    /** A method's doc, or that of the method it overrides when it has none (Javadoc's rule). */
    private String inheritedDoc(String cls, String name, String descriptor, Set<String> seen) {
        if (!seen.add(cls)) return null;
        String d = javadoc.memberDoc(cls, name, descriptor);
        if (d != null || name.equals("<init>")) return d;
        JClass k = load(cls);
        if (k == null) return null;
        if (k.superSig() != null) {
            d = inheritedDoc(internalOf(k.superSig()), name, descriptor, seen);
            if (d != null) return d;
        }
        for (var i : k.signature.superinterfaceSignatures()) {
            d = inheritedDoc(internalOf(i), name, descriptor, seen);
            if (d != null) return d;
        }
        return null;
    }

    private void emitField(StringBuilder sb, String name, JClass c, JClass.Field f, Ctx cctx, int[] counter,
                           Set<String> taken) {
        boolean nullable = nullableConfigured(c, f.name());
        if (f.isStatic() && f.isFinal() && f.constant() != null) {
            Signature s = f.signature();
            char b = s instanceof Signature.BaseTypeSig bt ? bt.baseType() : 'L';
            Object v = f.constant();
            String lit;
            String ty;
            switch (b) {
                case 'Z' -> { ty = "bool"; lit = ((Integer) v) != 0 ? "true" : "false"; }
                case 'B', 'C', 'S', 'I' -> { ty = "int"; lit = v.toString(); if (lit.startsWith("-")) lit = "(" + lit + ")"; }
                case 'J' -> { ty = "int64"; lit = v + "L"; if (lit.startsWith("-")) lit = "(" + lit + ")"; }
                case 'F' -> { ty = "float"; lit = floatLiteral(((Float) v).doubleValue()); }
                case 'D' -> { ty = "float"; lit = floatLiteral((Double) v); }
                default -> { ty = "string"; lit = ocamlString(v.toString()); }
            }
            String cdoc = javadoc.fieldDoc(c.name, f.name());
            if (cdoc != null) sb.append(Javadoc.ocamlComment(cdoc)).append('\n');
            sb.append("let ").append(name).append(" : ").append(ty).append(" = ").append(lit).append('\n');
            return;
        }
        String fdoc = javadoc.fieldDoc(c.name, f.name());
        Ctx ctx = f.isStatic() ? new Ctx() : cctx;
        OT r = result(f.signature(), ctx, nullable);
        OT p = param(f.signature(), ctx, nullable);
        String desc = f.descriptor();
        if (f.isStatic()) {
            if (f.isEnumConstant() && desc.equals("L" + c.name + ";")) {
                // Enum constants are values, read once when the module is initialised.
                String get = "_get_" + name;
                external(sb, get, List.of(), r.text(), c.binaryName(), f.name(), desc, 5, ":" + r.code());
                if (fdoc != null) sb.append(Javadoc.ocamlComment(fdoc)).append('\n');
                sb.append("let ").append(name).append(" : ").append(r.text()).append(" = ").append(get).append(" ()\n");
                return;
            }
            external(sb, fdoc, name, List.of(), r.text(), c.binaryName(), f.name(), desc, 5, ":" + r.code());
            if (!f.isFinal()) {
                String sname = "set_" + f.name();
                while (taken.contains(sname)) sname += "'";
                taken.add(sname);
                external(sb, sname, List.of(p.text()), "unit", c.binaryName(), f.name(), desc, 6, p.code() + ":V");
            }
        } else {
            String self = selfType(c, ctx);
            external(sb, fdoc, name, List.of(self), r.text(), c.binaryName(), f.name(), desc, 3, "O:" + r.code());
            if (!f.isFinal()) {
                String sname = "set_" + f.name();
                while (taken.contains(sname)) sname += "'";
                taken.add(sname);
                external(sb, sname, List.of(self, p.text()), "unit", c.binaryName(), f.name(), desc, 4,
                        "O" + p.code() + ":V");
            }
        }
    }

    private static final Set<String> OBJECT_PUBLIC = Set.of("equals(Ljava/lang/Object;)", "hashCode()", "toString()");

    /** A callback: OCaml handler type, conversion of Java arguments in, and of the result out. */
    private record Callback(String label, Member m, List<OT> args, OT result) {}

    private Callback callback(JClass c, String label, Member m, Ctx cctx) {
        Ctx ctx = memberCtx(cctx, m, true);
        List<OT> args = new ArrayList<>();
        // arguments Java passes in: options where they may be null, as a member's results are
        // (annotated @Nullable, or the member listed in [bindgen] nullable)
        boolean[] nulls = m.m().nullableParams();
        int offset = nulls.length - m.params().size();
        boolean configured = nullableConfigured(c, m.m().name());
        for (int i = 0; i < m.params().size(); i++) {
            boolean nullable = configured || (i + offset >= 0 && i + offset < nulls.length && nulls[i + offset]);
            args.add(result(m.params().get(i), ctx, nullable));
        }
        OT r = param(m.result(), ctx, false);
        if (r.text().contains("[>") || r.text().startsWith("_")) {
            // results handed back to Java: accept any object of the right class
            r = new OT(r.text(), r.code());
        }
        return new Callback(label, m, args, r);
    }

    private String handlerType(Callback cb, String self) {
        StringBuilder t = new StringBuilder();
        if (self != null) t.append(self).append(" -> ");
        if (cb.args().isEmpty()) t.append("unit -> ");
        for (OT a : cb.args()) t.append(a.text()).append(" -> ");
        return t.append(cb.result().text()).toString();
    }

    private String dispatchCase(Callback cb, String fn, boolean withSelf) {
        StringBuilder call = new StringBuilder(fn);
        if (withSelf) call.append(" (Jvm.unsafe_typed __self)");
        if (cb.args().isEmpty()) call.append(" ()");
        for (int i = 0; i < cb.args().size(); i++) {
            call.append(" (Obj.obj (Jvm.Raw.conv_in ").append(ocamlString(String.valueOf(cb.args().get(i).code())))
                    .append(" __args.(").append(i).append(")))");
        }
        return "Jvm.Raw.conv_out " + ocamlString(String.valueOf(cb.result().code())) + " (Obj.repr (" + call + "))";
    }

    private void emitImplement(StringBuilder sb, JClass c, Ctx cctx, List<Member> inst, String tdef) {
        List<Member> abs = abstractMethods(inst);
        if (abs.isEmpty()) return;
        Map<Object, String> bases = new LinkedHashMap<>();
        Map<Object, String> descs = new LinkedHashMap<>();
        for (Member m : abs) {
            bases.put(m, ident(m.m().name()));
            descs.put(m, m.m().descriptor());
        }
        Map<Object, String> labels = assignNames(bases, descs, new HashSet<>(), false);
        List<Callback> cbs = new ArrayList<>();
        for (Member m : abs) cbs.add(callback(c, labels.get(m), m, cctx));
        sb.append("\n(* An instance whose methods are OCaml functions. *)\nlet implement");
        for (Callback cb : cbs) sb.append(" ~(").append(cb.label()).append(" : ").append(handlerType(cb, null)).append(')');
        sb.append(" () : ").append(tdef).append(" =\n  Jvm.Raw.implement [ jclass ] (fun __name __args ->\n")
                .append("    match __name, Stdlib.Array.length __args with\n");
        Set<String> seen = new HashSet<>();
        for (Callback cb : cbs) {
            String key = cb.m().m().name() + "/" + cb.args().size();
            if (!seen.add(key)) continue;
            sb.append("    | ").append(ocamlString(cb.m().m().name())).append(", ").append(cb.args().size())
                    .append(" -> ").append(dispatchCase(cb, cb.label(), false)).append('\n');
        }
        sb.append("    | _ -> raise Not_found)\n");
        if (cbs.size() == 1) {
            // a functional interface: an OCaml function is enough (Comparator.of_fun (fun a b -> ...))
            Callback cb = cbs.get(0);
            // an external (JavaMember kind fun): the instance converts by the method's static types
            // and calls the function directly, with no lookup by name or reflection per call
            StringBuilder spec = new StringBuilder();
            for (OT a : cb.args()) spec.append(a.code());
            spec.append(':').append(cb.result().code());
            sb.append('\n');
            external(sb, "The functional interface implemented by an OCaml function.", "of_fun",
                    List.of(handlerType(cb, null)), tdef, c.binaryName(), cb.m().m().name(),
                    cb.m().m().descriptor(), org.ocaml4j.core.JavaMember.FUNCTION, spec.toString());
            index.append("m of_fun of_fun F - -\n");   // for the ppx: a function literal argument becomes of_fun f
        }
    }

    private void emitExtend(StringBuilder sb, JClass c, Ctx cctx, String tdef) {
        List<Member> ctors = new ArrayList<>();
        for (JClass.Method m : c.methods) {
            if (m.name().equals("<init>") && (m.isPublic() || m.isProtected()) && !m.isSynthetic()) {
                ctors.add(member(m, Map.of(), c.name));
            }
        }
        if (ctors.isEmpty()) return;
        // overridable methods: non-final instance methods of the class and its superclasses, abstract interface methods
        Map<String, Member> over = new LinkedHashMap<>();
        for (Super s : supertypes(c, true)) {
            boolean isObject = s.cls().name.equals("java/lang/Object");
            for (JClass.Method m : s.cls().methods) {
                if (m.isStatic() || m.isSynthetic() || m.name().startsWith("<") || !(m.isPublic() || m.isProtected())) continue;
                if (s.cls().isInterface && !m.isAbstract()) continue;
                if (isObject && !m.name().equals("toString")) continue;
                String key = m.name() + erasedParams(m.descriptor());
                if (m.isFinal()) {
                    over.putIfAbsent(key, null);
                    continue;
                }
                over.putIfAbsent(key, member(m, s.env(), s.cls().name));
            }
        }
        List<Member> ms = over.values().stream().filter(m -> m != null).toList();
        // one label per name and arity (Java's dispatch to the handler is by name)
        Map<String, Member> byNameArity = new LinkedHashMap<>();
        for (Member m : ms) byNameArity.putIfAbsent(m.m().name() + "/" + m.params().size(), m);
        Map<Object, String> bases = new LinkedHashMap<>();
        Map<Object, String> descs = new LinkedHashMap<>();
        for (Member m : byNameArity.values()) {
            bases.put(m, ident(m.m().name()));
            descs.put(m, m.m().descriptor());
        }
        Map<Object, String> labels = assignNames(bases, descs, new HashSet<>(), false);
        List<Callback> cbs = new ArrayList<>();
        for (Member m : byNameArity.values()) cbs.add(callback(c, labels.get(m), m, cctx));

        sb.append("\n(* Subclassing: each optional argument overrides a method; the handler gets the instance first. *)\n");
        sb.append("let _extend (__ctor_args : Jvm.obj array)");
        for (Callback cb : cbs) {
            sb.append(" (").append(cb.label()).append(" : (").append(handlerType(cb, tdef)).append(") option)");
        }
        sb.append(" : ").append(tdef).append(" =\n  let __overrides = List.filter_map (fun __x -> __x) [ ");
        List<String> ov = new ArrayList<>();
        for (Callback cb : cbs) {
            ov.add("(match " + cb.label() + " with Some _ -> Some " + ocamlString(cb.m().m().name()) + " | None -> None)");
        }
        sb.append(String.join("; ", ov)).append(" ] in\n");
        sb.append("  Jvm.Raw.extend jclass __overrides __ctor_args (fun __self __name __args ->\n")
                .append("    match __name, Stdlib.Array.length __args with\n");
        for (Callback cb : cbs) {
            sb.append("    | ").append(ocamlString(cb.m().m().name())).append(", ").append(cb.args().size())
                    .append(" -> (match ").append(cb.label()).append(" with Some __f -> ")
                    .append(dispatchCase(cb, "__f", true)).append(" | None -> Jvm.call_super __self __name __args)\n");
        }
        sb.append("    | _ -> Jvm.call_super __self __name __args)\n");
        // one extend function per constructor
        Map<Object, String> cbases = new LinkedHashMap<>();
        Map<Object, String> cdescs = new LinkedHashMap<>();
        for (Member m : ctors) {
            cbases.put(m, "extend");
            cdescs.put(m, m.m().descriptor());
        }
        Map<Object, String> cnames = assignNames(cbases, cdescs, new HashSet<>(), false);
        for (Member m : ctors) {
            Ctx ctx = memberCtx(cctx, m, false);
            List<OT> ps = paramTypes(m, ctx, false);
            sb.append("let ").append(cnames.get(m));
            for (Callback cb : cbs) sb.append(" ?").append(cb.label());
            List<String> conv = new ArrayList<>();
            for (int i = 0; i < ps.size(); i++) {
                sb.append(" (a").append(i).append(" : ").append(ps.get(i).text()).append(')');
                conv.add("Jvm.Raw.conv_out " + ocamlString(String.valueOf(ps.get(i).code())) + " (Obj.repr a" + i + ")");
            }
            if (ps.isEmpty()) sb.append(" ()");
            sb.append(" : ").append(tdef).append(" =\n  _extend [| ").append(String.join("; ", conv)).append(" |]");
            for (Callback cb : cbs) sb.append(' ').append(cb.label());
            sb.append('\n');
        }
    }

    // ------------------------------------------------------------------ package aliases

    /** A package in the alias tree: subpackages and the classes directly in it. */
    private record Node(Map<String, Node> children, Map<String, String> classes) {
        Node() {
            this(new TreeMap<>(), new TreeMap<>());
        }
    }

    private Map<String, String> aliasModules() {
        Node root = new Node();
        for (String b : bound) {
            JClass c = load(b);
            if (c.isNested) continue; // reachable through the enclosing class module
            String[] seg = b.split("/");
            Node n = root;
            for (int i = 0; i < seg.length - 1; i++) n = n.children().computeIfAbsent(capitalize(seg[i]), k -> new Node());
            n.classes().put(capitalize(seg[seg.length - 1]), mangle(b));
        }
        Map<String, String> files = new TreeMap<>();
        for (var top : root.children().entrySet()) {
            StringBuilder sb = new StringBuilder("(* Generated by ocamlj bindgen (do not edit): Java packages as modules. *)\n");
            emitNode(sb, top.getValue(), "");
            files.put(fileName(top.getKey()), sb.toString());
        }
        return files;
    }

    private void emitNode(StringBuilder sb, Node node, String indent) {
        Set<String> merged = new HashSet<>();
        for (var e : node.classes().entrySet()) {
            String name = e.getKey();
            Node pkg = node.children().get(name);
            if (pkg != null) {
                // a class named like a package (java.awt.Image, java.awt.image): one module with
                // the class's contents and the package's classes, unless their names collide
                Set<String> inner = nestedModuleNames(e.getValue());
                boolean collide = pkg.classes().keySet().stream().anyMatch(inner::contains)
                        || pkg.children().keySet().stream().anyMatch(inner::contains);
                if (!collide) {
                    sb.append(indent).append("module ").append(name).append(" = struct\n");
                    sb.append(indent).append("  include ").append(e.getValue()).append('\n');
                    emitNode(sb, pkg, indent + "  ");
                    sb.append(indent).append("end\n");
                    merged.add(name);
                    continue;
                }
                warnings.add("[bindgen] class " + e.getValue() + " clashes with a package; available as " + name + "_");
                name = name + "_";
            }
            sb.append(indent).append("module ").append(name).append(" = ").append(e.getValue()).append('\n');
        }
        for (var e : node.children().entrySet()) {
            if (merged.contains(e.getKey())) continue;
            sb.append(indent).append("module ").append(e.getKey()).append(" = struct\n");
            emitNode(sb, e.getValue(), indent + "  ");
            sb.append(indent).append("end\n");
        }
    }

    /** Module names a class module defines for its nested classes. */
    private Set<String> nestedModuleNames(String mangledClass) {
        Set<String> names = new HashSet<>();
        for (String b : bound) {
            if (!mangle(b).equals(mangledClass)) continue;
            for (String n : bound) {
                JClass k = load(n);
                if (b.equals(k.outer)) names.add(Character.toUpperCase(k.simpleName.charAt(0)) + k.simpleName.substring(1));
            }
        }
        return names;
    }

    private static String capitalize(String s) {
        StringBuilder sb = new StringBuilder();
        for (char ch : s.toCharArray()) sb.append(Character.isLetterOrDigit(ch) && ch < 128 ? ch : '_');
        String r = sb.toString();
        return Character.toUpperCase(r.charAt(0)) + r.substring(1);
    }
}
