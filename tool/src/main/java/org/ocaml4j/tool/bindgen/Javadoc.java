package org.ocaml4j.tool.bindgen;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * First sentences of Javadoc comments, read from Java sources: the JDK's lib/src.zip and a
 * {@code -sources.jar} beside each dependency jar, when present. Bindgen puts them in the generated
 * modules as doc comments, so editors show them on hover and in completion.
 *
 * <p>The sources are scanned, not parsed: a doc comment belongs to the declaration that follows it,
 * and members are matched by name and the simple names of their (erased) parameter types, or by
 * name and arity when that is unique.
 */
final class Javadoc implements AutoCloseable {
    private final List<ZipFile> zips = new ArrayList<>();
    /** Source path without the JDK's module directory (java/lang/String.java) → its archive. */
    private final Map<String, ZipEntryRef> sources = new HashMap<>();
    private final Map<String, Docs> parsed = new HashMap<>();

    private record ZipEntryRef(ZipFile zip, ZipEntry entry) {}

    /** The doc comments of one source file. */
    static final class Docs {
        final Map<String, String> classes = new HashMap<>();   // simple class name → doc
        final Map<String, String> members = new HashMap<>();   // Owner.name(T1,T2) → doc
        final Map<String, List<String>> byArity = new HashMap<>(); // Owner.name/n → docs

        static final Docs NONE = new Docs();
    }

    private final List<Path> jars;
    private boolean indexed;

    /** The archives are indexed on the first lookup: a run that finds its bindings cached reads none. */
    Javadoc(List<Path> jars) {
        this.jars = List.copyOf(jars);
    }

    private void index() {
        if (indexed) return;
        indexed = true;
        Path jdk = Path.of(System.getProperty("java.home"), "lib", "src.zip");
        add(jdk, true);
        for (Path j : jars) {
            String n = j.getFileName().toString();
            if (n.endsWith(".jar")) add(j.resolveSibling(n.substring(0, n.length() - 4) + "-sources.jar"), false);
        }
    }

    private void add(Path zip, boolean modules) {
        if (!Files.isRegularFile(zip)) return;
        try {
            ZipFile z = new ZipFile(zip.toFile());
            zips.add(z);
            for (var it = z.entries(); it.hasMoreElements(); ) {
                ZipEntry e = it.nextElement();
                String n = e.getName();
                if (!n.endsWith(".java")) continue;
                if (modules) n = n.substring(n.indexOf('/') + 1); // java.base/java/lang/String.java
                sources.putIfAbsent(n, new ZipEntryRef(z, e));
            }
        } catch (IOException e) {
            // no docs from an unreadable archive
        }
    }

    /** The docs of the source file declaring a class (internal name, nested classes included). */
    Docs of(String internal) {
        index();
        int dollar = internal.indexOf('$');
        String top = dollar < 0 ? internal : internal.substring(0, dollar);
        return parsed.computeIfAbsent(top, t -> {
            ZipEntryRef r = sources.get(t + ".java");
            if (r == null) return Docs.NONE;
            try (InputStream in = r.zip().getInputStream(r.entry())) {
                return scan(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            } catch (IOException e) {
                return Docs.NONE;
            }
        });
    }

    /** The class's doc, or null. */
    String classDoc(String internal) {
        return of(internal).classes.get(simpleName(internal));
    }

    /** A member's doc, or null. name is "<init>" for constructors. */
    String memberDoc(String internal, String name, String descriptor) {
        Docs d = of(internal);
        String owner = simpleName(internal);
        String key = owner + "." + (name.equals("<init>") ? owner : name);
        List<String> params = descriptorParams(descriptor);
        String exact = d.members.get(key + "(" + String.join(",", params) + ")");
        if (exact != null) return exact;
        List<String> sameArity = d.byArity.get(key + "/" + params.size());
        return sameArity != null && sameArity.size() == 1 ? sameArity.get(0) : null;
    }

    /** A field's doc, or null. */
    String fieldDoc(String internal, String name) {
        return of(internal).members.get(simpleName(internal) + "." + name);
    }

    private static String simpleName(String internal) {
        String s = internal.substring(internal.lastIndexOf('/') + 1);
        return s.substring(s.lastIndexOf('$') + 1);
    }

    /** Simple names of a descriptor's parameter types: int, String, Object[]. */
    static List<String> descriptorParams(String descriptor) {
        List<String> out = new ArrayList<>();
        int i = 1;
        while (descriptor.charAt(i) != ')') {
            int dims = 0;
            while (descriptor.charAt(i) == '[') { dims++; i++; }
            String t;
            char c = descriptor.charAt(i);
            if (c == 'L') {
                int end = descriptor.indexOf(';', i);
                String cls = descriptor.substring(i + 1, end);
                t = simpleName(cls);
                i = end + 1;
            } else {
                t = switch (c) {
                    case 'Z' -> "boolean"; case 'B' -> "byte"; case 'C' -> "char"; case 'S' -> "short";
                    case 'I' -> "int"; case 'J' -> "long"; case 'F' -> "float"; default -> "double";
                };
                i++;
            }
            out.add(t + "[]".repeat(dims));
        }
        return out;
    }

    // ------------------------------------------------------------------ scanning

    private static Docs scan(String src) {
        Docs docs = new Docs();
        List<String> owners = new ArrayList<>(); // enclosing class names, innermost last
        List<Integer> ownerDepth = new ArrayList<>();
        int depth = 0;
        String pending = null;
        int n = src.length();
        int i = 0;
        StringBuilder decl = new StringBuilder();
        while (i < n) {
            char c = src.charAt(i);
            if (c == '/' && i + 1 < n && src.charAt(i + 1) == '*') {
                int end = src.indexOf("*/", i + 2);
                if (end < 0) break;
                if (i + 2 < n && src.charAt(i + 2) == '*' && end > i + 2) {
                    pending = src.substring(i + 3, end);
                    decl.setLength(0);
                }
                i = end + 2;
                continue;
            }
            if (c == '/' && i + 1 < n && src.charAt(i + 1) == '/') {
                int end = src.indexOf('\n', i);
                i = end < 0 ? n : end + 1;
                continue;
            }
            if (c == '"' || c == '\'') {
                if (c == '"' && src.startsWith("\"\"\"", i)) {
                    int end = src.indexOf("\"\"\"", i + 3);
                    i = end < 0 ? n : end + 3;
                    continue;
                }
                int j = i + 1;
                while (j < n && src.charAt(j) != c) j += src.charAt(j) == '\\' ? 2 : 1;
                i = j + 1;
                decl.append(' ');
                continue;
            }
            if (c == '{' || c == ';' || (c == '=' && depthOfParens(decl) == 0)) {
                String d = decl.toString();
                String cls = className(d);
                if (cls != null) {
                    if (pending != null) docs.classes.putIfAbsent(cls, firstSentence(pending));
                    if (c == '{') {
                        owners.add(cls);
                        ownerDepth.add(depth);
                    }
                } else if (pending != null && !owners.isEmpty() && ownerDepth.get(ownerDepth.size() - 1) == depth - 1) {
                    member(docs, owners.get(owners.size() - 1), d, firstSentence(pending));
                }
                pending = null;
                decl.setLength(0);
                if (c == '{') depth++;
                if (c == '=') {
                    // skip the initialiser up to its ';' at this nesting
                    int j = i + 1, nest = 0;
                    while (j < n) {
                        char k = src.charAt(j);
                        if (k == '"' || k == '\'') {
                            int m = j + 1;
                            while (m < n && src.charAt(m) != k) m += src.charAt(m) == '\\' ? 2 : 1;
                            j = m + 1;
                            continue;
                        }
                        if (k == '{' || k == '(' || k == '[') nest++;
                        else if (k == '}' || k == ')' || k == ']') nest--;
                        else if ((k == ';' || k == ',') && nest == 0) break;
                        j++;
                    }
                    i = j + 1;
                    continue;
                }
                i++;
                continue;
            }
            if (c == '}') {
                depth--;
                if (!ownerDepth.isEmpty() && ownerDepth.get(ownerDepth.size() - 1) == depth) {
                    owners.remove(owners.size() - 1);
                    ownerDepth.remove(ownerDepth.size() - 1);
                }
                pending = null;
                decl.setLength(0);
                i++;
                continue;
            }
            decl.append(c);
            i++;
        }
        return docs;
    }

    private static int depthOfParens(CharSequence s) {
        int d = 0;
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) == '(') d++;
            else if (s.charAt(i) == ')') d--;
        }
        return d;
    }

    private static final java.util.regex.Pattern CLASS_DECL =
            java.util.regex.Pattern.compile("(?:^|\\s)(?:class|interface|enum|record|@interface)\\s+(\\w+)");

    private static String className(String decl) {
        String d = stripAnnotations(decl);
        if (d.contains("(") && !d.matches("(?s).*\\brecord\\s+\\w+.*")) return null;
        var m = CLASS_DECL.matcher(d);
        return m.find() ? m.group(1) : null;
    }

    private static String stripAnnotations(String decl) {
        // @Foo and @Foo(...) annotations
        StringBuilder out = new StringBuilder();
        int i = 0;
        while (i < decl.length()) {
            char c = decl.charAt(i);
            if (c == '@' && !decl.startsWith("@interface", i)) {
                int j = i + 1;
                while (j < decl.length() && (Character.isJavaIdentifierPart(decl.charAt(j)) || decl.charAt(j) == '.')) j++;
                while (j < decl.length() && Character.isWhitespace(decl.charAt(j))) j++;
                if (j < decl.length() && decl.charAt(j) == '(') {
                    int nest = 0;
                    for (; j < decl.length(); j++) {
                        if (decl.charAt(j) == '(') nest++;
                        else if (decl.charAt(j) == ')' && --nest == 0) { j++; break; }
                    }
                }
                i = j;
                continue;
            }
            out.append(c);
            i++;
        }
        return out.toString();
    }

    private static void member(Docs docs, String owner, String decl, String doc) {
        String d = stripAnnotations(decl).strip();
        int paren = d.indexOf('(');
        if (paren < 0) {
            // a field: the last identifier
            var m = java.util.regex.Pattern.compile("(\\w+)\\s*$").matcher(d);
            if (m.find()) docs.members.putIfAbsent(owner + "." + m.group(1), doc);
            return;
        }
        var m = java.util.regex.Pattern.compile("(\\w+)\\s*$").matcher(d.substring(0, paren));
        if (!m.find()) return;
        String name = m.group(1);
        int close = d.lastIndexOf(')');
        if (close < paren) return;
        List<String> params = new ArrayList<>();
        for (String p : splitTopLevel(d.substring(paren + 1, close))) {
            String t = p.strip().replaceAll("\\bfinal\\s+", "");
            if (t.isEmpty()) continue;
            boolean varargs = t.contains("...");
            t = t.replace("...", " ");
            t = eraseGenerics(t).strip();
            int sp = t.lastIndexOf(' ');
            String type = sp < 0 ? t : t.substring(0, sp).strip();
            String dims = "";
            while (type.endsWith("[]")) { dims += "[]"; type = type.substring(0, type.length() - 2).strip(); }
            type = type.substring(type.lastIndexOf('.') + 1);
            // a type variable erases to its bound; Object is the usual one
            if (type.length() == 1 && Character.isUpperCase(type.charAt(0))) type = "Object";
            params.add(type + dims + (varargs ? "[]" : ""));
        }
        String key = owner + "." + name;
        docs.members.putIfAbsent(key + "(" + String.join(",", params) + ")", doc);
        docs.byArity.computeIfAbsent(key + "/" + params.size(), k -> new ArrayList<>()).add(doc);
    }

    private static List<String> splitTopLevel(String s) {
        List<String> out = new ArrayList<>();
        int nest = 0, start = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '<' || c == '(') nest++;
            else if (c == '>' || c == ')') nest--;
            else if (c == ',' && nest == 0) {
                out.add(s.substring(start, i));
                start = i + 1;
            }
        }
        out.add(s.substring(start));
        return out;
    }

    private static String eraseGenerics(String t) {
        StringBuilder out = new StringBuilder();
        int nest = 0;
        for (char c : t.toCharArray()) {
            if (c == '<') nest++;
            else if (c == '>') nest--;
            else if (nest == 0) out.append(c);
        }
        return out.toString();
    }

    // ------------------------------------------------------------------ text

    /** The first sentence of a doc comment, as odoc text, or null when there is none. */
    static String firstSentence(String raw) {
        StringBuilder text = new StringBuilder();
        for (String line : raw.split("\\R")) {
            String l = line.strip();
            if (l.startsWith("*")) l = l.substring(1).strip();
            if (l.startsWith("@")) break; // block tags
            text.append(l).append(' ');
        }
        String s = inlineTags(text.toString());
        s = s.replaceAll("(?s)<[^>]*>", "").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "'")
                .replace("&#64;", "@").replace("&nbsp;", " ").replace("&amp;", "&");
        s = s.replaceAll("\\s+", " ").strip();
        // the first sentence ends at a period followed by white space (Javadoc's rule)
        int end = -1;
        for (int i = 0; i + 1 < s.length(); i++) {
            if (s.charAt(i) == '.' && Character.isWhitespace(s.charAt(i + 1)) && !inCode(s, i)) {
                end = i + 1;
                break;
            }
        }
        if (end > 0) s = s.substring(0, end);
        if (s.isEmpty()) return null;
        if (s.length() > 400) s = s.substring(0, 397) + "...";
        return s;
    }

    /** Whether position i is inside a [code] span produced by inlineTags. */
    private static boolean inCode(String s, int i) {
        int open = 0;
        for (int k = 0; k < i; k++) {
            if (s.charAt(k) == '\u0001') open++;
            else if (s.charAt(k) == '\u0002') open--;
        }
        return open > 0;
    }

    /** {@code x} and {@link A#b label}; code spans are marked \1...\2 until escaping. */
    private static String inlineTags(String s) {
        StringBuilder out = new StringBuilder();
        int i = 0;
        while (i < s.length()) {
            if (s.startsWith("{@", i)) {
                int nest = 0, j = i;
                for (; j < s.length(); j++) {
                    if (s.charAt(j) == '{') nest++;
                    else if (s.charAt(j) == '}' && --nest == 0) break;
                }
                String body = s.substring(i + 2, Math.min(j, s.length()));
                int sp = body.indexOf(' ');
                String tag = sp < 0 ? body : body.substring(0, sp);
                String arg = sp < 0 ? "" : body.substring(sp + 1).strip();
                switch (tag) {
                    case "code", "literal", "value" -> out.append('\u0001').append(arg).append('\u0002');
                    case "link", "linkplain" -> {
                        int ls = arg.indexOf(' ');
                        String label = ls < 0 ? arg.replace('#', '.') : arg.substring(ls + 1);
                        if (label.startsWith(".")) label = label.substring(1);
                        if (tag.equals("link")) out.append('\u0001').append(label).append('\u0002');
                        else out.append(label);
                    }
                    default -> out.append(arg);
                }
                i = j + 1;
                continue;
            }
            out.append(s.charAt(i++));
        }
        return out.toString();
    }

    /** A doc comment for OCaml: odoc markup escaped, code spans as [...], no string quotes. */
    static String ocamlComment(String sentence) {
        StringBuilder out = new StringBuilder("(** ");
        boolean code = false;
        for (int i = 0; i < sentence.length(); i++) {
            char c = sentence.charAt(i);
            switch (c) {
                case '\u0001' -> { out.append('['); code = true; }
                case '\u0002' -> { out.append(']'); code = false; }
                // A string or character quote in a comment must be balanced for the OCaml lexer.
                case '"' -> out.append('\'');
                case '[', ']' -> out.append(code ? (c == '[' ? "(" : ")") : "\\" + c);
                case '{', '}', '@' -> out.append(code ? String.valueOf(c) : "\\" + c);
                case '*' -> out.append(i + 1 < sentence.length() && sentence.charAt(i + 1) == ')' ? "* " : "*");
                case '(' -> out.append(i + 1 < sentence.length() && sentence.charAt(i + 1) == '*' ? "( " : "(");
                default -> out.append(c);
            }
        }
        return out.append(" *)").toString();
    }

    @Override
    public void close() throws IOException {
        for (ZipFile z : zips) z.close();
    }
}
