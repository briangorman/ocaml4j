package org.ocaml4j.tool;

import java.io.BufferedInputStream;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.ocaml4j.tool.bindgen.ClassIndex;

/**
 * `ocamlj lsp`: a Language Server Protocol proxy in front of the project switch's ocamllsp.
 * Messages pass through unchanged, except that the proxy
 *
 * <ul>
 * <li>follows the open documents, and when one mentions a Java class path that has no bindings yet
 *     (Java.Util.Concurrent.ConcurrentHashMap), regenerates the bindings with the unsaved text,
 *     rebuilds the jbind library and has ocamllsp check the open documents again;
 * <li>adds completions for packages and classes under Java. (from the class path, with the
 *     Javadoc's first sentence), and waits for a pending regeneration before asking ocamllsp, so
 *     the members of a class just typed complete too.
 * </ul>
 *
 * Editors run it as their OCaml language server from the project directory: `ocamlj lsp`.
 */
final class Lsp {
    private final Project p;
    private final List<Path> jars;
    private final OutputStream client;
    private OutputStream server;
    private final ClassIndex index;
    private final Set<String> topPackages = new HashSet<>();
    private final Map<String, StringBuilder> docs = new ConcurrentHashMap<>();
    private final Map<String, Long> versions = new ConcurrentHashMap<>();
    private final Set<String> seenPaths = ConcurrentHashMap.newKeySet();
    private final Map<Object, List<Object>> pendingCompletions = new ConcurrentHashMap<>();
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "ocamlj-lsp-bindings");
        t.setDaemon(true);
        return t;
    });
    private volatile Future<?> regeneration;
    /** Requests the proxy itself sends to ocamllsp (hover on a receiver), by id. */
    private final Map<String, java.util.concurrent.CompletableFuture<Object>> ownRequests = new ConcurrentHashMap<>();
    private final java.util.concurrent.atomic.AtomicLong ownIds = new java.util.concurrent.atomic.AtomicLong();

    private Lsp(Project p, List<Path> jars, OutputStream client) throws IOException {
        this.p = p;
        this.jars = jars;
        this.client = client;
        this.index = new ClassIndex(jars);
        for (String top : index.subpackages("")) topPackages.add(capitalize(top));
    }

    static int run(Project p) throws IOException {
        // stdout carries the protocol: everything else goes to stderr
        OutputStream out = new FileOutputStream(FileDescriptor.out);
        System.setOut(System.err);
        Exec.stdoutToStderr = true;
        Ocamlj.Deps d = Ocamlj.deps(p, false);
        // ocaml-lsp-server in the project's switch, installed on first use (as dune is)
        if (!p.toolchain.usesOpam()) throw new ToolException("ocamlj lsp requires an explicit opam switch (OCAMLJ_OPAM_SWITCH)");
        if (Exec.capture(p.root, p.toolchain.exec(List.of("sh", "-c", "command -v ocamllsp"))).status() != 0) {
            Log.info("installing ocaml-lsp-server into opam switch " + p.opamSwitch + " (once, a few minutes)");
            if (Exec.inherit(null, List.of("opam", "install", "-y", "ocaml-lsp-server", "--switch=" + p.opamSwitch)) != 0) {
                throw new ToolException("installing ocaml-lsp-server failed");
            }
        }
        // deps compiled the project's java/ sources: their classes get bindings too
        List<Path> jars = new java.util.ArrayList<>(d.jars());
        if (Files.isDirectory(JavaStubs.classesDir(p))) jars.add(0, JavaStubs.classesDir(p));
        Lsp lsp = new Lsp(p, jars, out);
        lsp.buildBindings();
        return lsp.serve();
    }

    // ------------------------------------------------------------------ plumbing

    private static Map<String, Object> read(InputStream in) throws IOException {
        int length = -1;
        StringBuilder line = new StringBuilder();
        while (true) {
            int c = in.read();
            if (c < 0) return null;
            if (c == '\n') {
                String l = line.toString().strip();
                line.setLength(0);
                if (l.isEmpty()) {
                    if (length >= 0) break;
                    continue;
                }
                if (l.toLowerCase().startsWith("content-length:")) length = Integer.parseInt(l.substring(15).strip());
            } else {
                line.append((char) c);
            }
        }
        byte[] body = in.readNBytes(length);
        return Json.obj(Json.parse(new String(body, StandardCharsets.UTF_8)));
    }

    private static void write(OutputStream out, Object msg) throws IOException {
        byte[] body = Json.write(msg).getBytes(StandardCharsets.UTF_8);
        synchronized (out) {
            out.write(("Content-Length: " + body.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            out.write(body);
            out.flush();
        }
    }

    private int serve() throws IOException {
        List<String> cmd = p.toolchain.exec(List.of("ocamllsp"));
        ProcessBuilder b = new ProcessBuilder(cmd).directory(p.root.toFile())
                .redirectError(ProcessBuilder.Redirect.INHERIT);
        b.environment().putAll(Library.duneEnvironment(p));
        Process proc = b.start();
        server = proc.getOutputStream();
        InputStream fromServer = new BufferedInputStream(proc.getInputStream());
        Thread pump = new Thread(() -> {
            try {
                Map<String, Object> msg;
                while ((msg = read(fromServer)) != null) fromServer(msg);
            } catch (IOException e) {
                Log.info("lsp: server stream: " + e.getMessage());
            }
            System.exit(proc.isAlive() ? 1 : proc.exitValue());
        }, "ocamlj-lsp-server");
        pump.setDaemon(true);
        pump.start();
        InputStream in = new BufferedInputStream(System.in);
        Map<String, Object> msg;
        while ((msg = read(in)) != null) {
            fromClient(msg);
            if ("exit".equals(msg.get("method"))) break;
        }
        server.close();
        try {
            if (!proc.waitFor(5, TimeUnit.SECONDS)) proc.destroy();
        } catch (InterruptedException e) {
            proc.destroy();
        }
        return 0;
    }

    // ------------------------------------------------------------------ client → server

    private void fromClient(Map<String, Object> msg) throws IOException {
        String method = (String) msg.get("method");
        if (method != null) {
            switch (method) {
                case "textDocument/didOpen" -> {
                    String uri = (String) Json.get(msg, "params", "textDocument", "uri");
                    docs.put(uri, new StringBuilder((String) Json.get(msg, "params", "textDocument", "text")));
                    versions.put(uri, ((Number) Json.get(msg, "params", "textDocument", "version")).longValue());
                    noticeReferences(uri);
                }
                case "textDocument/didChange" -> {
                    String uri = (String) Json.get(msg, "params", "textDocument", "uri");
                    StringBuilder text = docs.computeIfAbsent(uri, k -> new StringBuilder());
                    for (Object c : Json.arr(Json.get(msg, "params", "contentChanges"))) applyChange(text, Json.obj(c));
                    Object v = Json.get(msg, "params", "textDocument", "version");
                    if (v instanceof Number n) versions.put(uri, n.longValue());
                    noticeReferences(uri);
                }
                case "textDocument/didClose" -> {
                    String uri = (String) Json.get(msg, "params", "textDocument", "uri");
                    docs.remove(uri);
                    versions.remove(uri);
                }
                case "textDocument/completion" -> {
                    awaitRegeneration();
                    List<Object> extra = javaCompletions(msg);
                    extra.addAll(methodCompletions(msg));
                    if (!extra.isEmpty()) pendingCompletions.put(msg.get("id"), extra);
                }
                default -> { }
            }
        }
        write(server, msg);
    }

    /** Applies one LSP content change (full text, or a range in UTF-16 units, as Java strings are). */
    private static void applyChange(StringBuilder text, Map<String, Object> change) {
        Object range = change.get("range");
        String newText = (String) change.get("text");
        if (range == null) {
            text.setLength(0);
            text.append(newText);
            return;
        }
        int start = offset(text, Json.obj(Json.get(range, "start")));
        int end = offset(text, Json.obj(Json.get(range, "end")));
        text.replace(start, end, newText);
    }

    private static int offset(CharSequence text, Map<String, Object> pos) {
        int line = ((Number) pos.get("line")).intValue();
        int ch = ((Number) pos.get("character")).intValue();
        int i = 0;
        for (int l = 0; l < line && i < text.length(); i++) if (text.charAt(i) == '\n') l++;
        int lineEnd = i;
        while (lineEnd < text.length() && text.charAt(lineEnd) != '\n') lineEnd++;
        return Math.min(i + ch, lineEnd);
    }

    // ------------------------------------------------------------------ server → client

    private void fromServer(Map<String, Object> msg) throws IOException {
        if (msg.containsKey("id") && !msg.containsKey("method")) {
            var own = ownRequests.remove(String.valueOf(msg.get("id")));
            if (own != null) {
                own.complete(msg.get("result"));
                return;
            }
            List<Object> extra = pendingCompletions.remove(msg.get("id"));
            if (extra != null) msg.put("result", merge(msg.get("result"), extra));
        }
        write(client, msg);
    }

    private static Object merge(Object result, List<Object> extra) {
        List<Object> items = new ArrayList<>();
        if (Json.arr(result) != null) items.addAll(Json.arr(result));
        else if (Json.obj(result) != null && Json.arr(Json.obj(result).get("items")) != null) {
            items.addAll(Json.arr(Json.obj(result).get("items")));
        }
        Set<String> labels = new HashSet<>();
        for (Object i : items) labels.add(String.valueOf(Json.get(i, "label")));
        for (Object e : extra) if (labels.add(String.valueOf(Json.get(e, "label")))) items.add(e);
        Map<String, Object> list = new LinkedHashMap<>();
        // incomplete: a class picked now gets bindings, and with them members to complete
        list.put("isIncomplete", Boolean.TRUE);
        list.put("items", items);
        return list;
    }

    // ------------------------------------------------------------------ bindings on demand

    private static final Pattern MODULE_PATH = Pattern.compile("\\b([A-Z][A-Za-z0-9_]*(?:\\.[A-Z][A-Za-z0-9_]*)+)");

    /** Starts a regeneration when a document mentions Java paths not seen before. */
    private void noticeReferences(String uri) {
        if (!(uri.endsWith(".ml") || uri.endsWith(".mli"))) return;
        StringBuilder text = docs.get(uri);
        if (text == null) return;
        Matcher m = MODULE_PATH.matcher(text);
        boolean fresh = false;
        while (m.find()) {
            String path = m.group(1);
            if (!topPackages.contains(path.substring(0, path.indexOf('.')))) continue;
            if (seenPaths.add(path)) fresh = true;
        }
        if (fresh) regeneration = worker.submit(this::regenerate);
    }

    private void awaitRegeneration() {
        Future<?> f = regeneration;
        if (f == null) return;
        try {
            f.get(60, TimeUnit.SECONDS);
        } catch (Exception e) {
            Log.info("lsp: bindings: " + e);
        }
    }

    private void regenerate() {
        try {
            Map<Path, String> buffers = new LinkedHashMap<>();
            for (var e : docs.entrySet()) {
                Path f = pathOf(e.getKey());
                if (f != null) buffers.put(f, e.getValue().toString());
            }
            Path dir = p.root.resolve(Generated.DIR).resolve("bindings");
            String before = Generated.bindingsFingerprint(dir);
            List<String> prims = Generated.writeBindings(p, dir, jars, buffers);
            if (before.equals(Generated.bindingsFingerprint(dir))) return;
            Generated.writePrimitives(p, prims);
            buildBindings();
            // have ocamllsp check the open documents against the new bindings
            for (var e : docs.entrySet()) {
                Map<String, Object> change = new LinkedHashMap<>();
                change.put("text", e.getValue().toString());
                Map<String, Object> td = new LinkedHashMap<>();
                td.put("uri", e.getKey());
                td.put("version", versions.getOrDefault(e.getKey(), 0L));
                Map<String, Object> params = new LinkedHashMap<>();
                params.put("textDocument", td);
                params.put("contentChanges", List.of(change));
                Map<String, Object> msg = new LinkedHashMap<>();
                msg.put("jsonrpc", "2.0");
                msg.put("method", "textDocument/didChange");
                msg.put("params", params);
                write(server, msg);
            }
        } catch (Exception e) {
            Log.info("lsp: regenerating bindings failed: " + e);
        }
    }

    /** Builds what merlin reads: the jvm and jbind libraries' .cmi files and the ppx. */
    private void buildBindings() {
        List<String> cmd = List.of("dune", "build", "--root", ".", Generated.DIR + "/jvm/jvm.cma",
                Generated.DIR + "/bindings/jbind.cma", Generated.DIR + "/ppx/ocamlj_ppx.bc");
        int st = Exec.inherit(p.root, p.toolchain.exec(cmd), Library.duneEnvironment(p));
        if (st != 0) Log.info("lsp: building the bindings failed (status " + st + ")");
        // @check also writes the per-directory configuration merlin reads (flags, -pp, paths);
        // errors in the project's own code are the editor's business, not a failure here
        Exec.inherit(p.root, p.toolchain.exec(List.of("dune", "build", "--root", ".", "@check")),
                Library.duneEnvironment(p));
    }

    private static Path pathOf(String uri) {
        try {
            return uri.startsWith("file:") ? Path.of(new URI(uri)).toAbsolutePath() : null;
        } catch (Exception e) {
            return null;
        }
    }

    // ------------------------------------------------------------------ completion

    private static final Pattern PATH_BEFORE_CURSOR =
            Pattern.compile("(?<![A-Za-z0-9_.])([A-Z][A-Za-z0-9_]*(?:\\.[A-Z][A-Za-z0-9_]*)*)\\.([A-Za-z0-9_]*)$");

    /** Packages and classes for a Java.Some.Package. path before the cursor. */
    private List<Object> javaCompletions(Map<String, Object> msg) {
        List<Object> out = new ArrayList<>();
        String uri = (String) Json.get(msg, "params", "textDocument", "uri");
        StringBuilder text = docs.get(uri);
        Object pos = Json.get(msg, "params", "position");
        if (text == null || pos == null) return out;
        int at = offset(text, Json.obj(pos));
        int lineStart = text.lastIndexOf("\n", Math.max(0, at - 1)) + 1;
        Matcher m = PATH_BEFORE_CURSOR.matcher(text.substring(lineStart, at));
        if (!m.find()) return out;
        String[] seg = m.group(1).split("\\.");
        if (!topPackages.contains(seg[0])) return out;
        StringBuilder pkg = new StringBuilder();
        for (String s : seg) {
            if (pkg.length() > 0) pkg.append('.');
            pkg.append(Character.toLowerCase(s.charAt(0))).append(s.substring(1));
        }
        String prefix = m.group(2);
        String pk = pkg.toString();
        if (!index.isPackage(pk)) return out;
        for (String sub : index.subpackages(pk)) {
            String label = capitalize(sub);
            if (label.startsWith(prefix)) out.add(item(label, 9, pk + "." + sub, "package " + pk + "." + sub));
        }
        for (ClassIndex.Entry e : index.classes(pk)) {
            String label = capitalize(e.simpleName());
            if (label.startsWith(prefix)) out.add(item(label, 7, e.binaryName(), e.doc()));
        }
        return out;
    }

    private static final Pattern RECEIVER_BEFORE_CURSOR =
            Pattern.compile("([A-Za-z_][A-Za-z0-9_']*)\\s*#!(\\.?)([A-Za-z0-9_]*)$");

    /**
     * Methods (or, after #!., fields) for obj#! before the cursor: the receiver's type comes from
     * ocamllsp (a hover the proxy sends itself), its class's members from the method index.
     */
    private List<Object> methodCompletions(Map<String, Object> msg) {
        List<Object> out = new ArrayList<>();
        String uri = (String) Json.get(msg, "params", "textDocument", "uri");
        StringBuilder text = docs.get(uri);
        Object pos = Json.get(msg, "params", "position");
        if (text == null || pos == null) return out;
        int at = offset(text, Json.obj(pos));
        int lineStart = text.lastIndexOf("\n", Math.max(0, at - 1)) + 1;
        Matcher m = RECEIVER_BEFORE_CURSOR.matcher(text.substring(lineStart, at));
        if (!m.find()) return out;
        boolean fields = !m.group(2).isEmpty();
        String prefix = m.group(3);
        // hover at the receiver's first character
        Map<String, Object> hp = new LinkedHashMap<>();
        Map<String, Object> td = new LinkedHashMap<>();
        td.put("uri", uri);
        hp.put("textDocument", td);
        Map<String, Object> rpos = new LinkedHashMap<>();
        rpos.put("line", Json.get(pos, "line"));
        rpos.put("character", (long) (m.start(1)));
        hp.put("position", rpos);
        String id = "ocamlj-" + ownIds.incrementAndGet();
        var future = new java.util.concurrent.CompletableFuture<Object>();
        ownRequests.put(id, future);
        Map<String, Object> req = new LinkedHashMap<>();
        req.put("jsonrpc", "2.0");
        req.put("id", id);
        req.put("method", "textDocument/hover");
        req.put("params", hp);
        String type;
        try {
            write(server, req);
            type = Json.write(future.get(10, TimeUnit.SECONDS));
        } catch (Exception e) {
            ownRequests.remove(id);
            return out;
        }
        String cls = classOfType(type);
        if (cls == null) return out;
        Map<String, List<String>> members = indexMembers(cls, fields);
        for (var e : members.entrySet()) {
            if (!e.getKey().startsWith(prefix)) continue;
            out.add(item(e.getKey(), fields ? 5 : 2, String.join(" | ", e.getValue()), null));
        }
        return out;
    }

    private static final Pattern JTYPE = Pattern.compile("Jtypes\\.(?:raw_)?([a-z][A-Za-z0-9_]*)|\\b(?:raw_)?(java_[A-Za-z0-9_]+|javax_[A-Za-z0-9_]+|org_[A-Za-z0-9_]+|com_[A-Za-z0-9_]+|io_[A-Za-z0-9_]+)\\b");

    /** The flat module name (Java_util_ArrayList) of the class a hover's type text names. */
    private String classOfType(String type) {
        Matcher m = JTYPE.matcher(type);
        while (m.find()) {
            String t = m.group(1) != null ? m.group(1) : m.group(2);
            String mod = capitalize(t);
            if (indexClasses().containsKey(mod)) return mod;
        }
        // a module path: Java.Util.ArrayList.t
        Matcher p2 = Pattern.compile("\\b([A-Z][A-Za-z0-9_]*(?:\\.[A-Z][A-Za-z0-9_]*)+)\\.t\\b").matcher(type);
        while (p2.find()) {
            String[] seg = p2.group(1).split("\\.");
            StringBuilder mod = new StringBuilder();
            for (int i = 0; i < seg.length; i++) {
                if (i > 0) mod.append('_');
                mod.append(i == 0 ? seg[i] : i < seg.length - 1 ? Character.toLowerCase(seg[i].charAt(0)) + seg[i].substring(1) : seg[i]);
            }
            if (indexClasses().containsKey(mod.toString())) return mod.toString();
        }
        return null;
    }

    private Map<String, List<String>> indexLines() {
        Map<String, List<String>> byClass = new LinkedHashMap<>();
        Path idx = p.root.resolve(Generated.DIR).resolve("bindings")
                .resolve(org.ocaml4j.tool.bindgen.Bindgen.METHOD_INDEX);
        try {
            List<String> current = null;
            for (String line : java.nio.file.Files.readAllLines(idx)) {
                if (line.startsWith("class ")) {
                    current = new ArrayList<>();
                    byClass.put(line.split(" ")[1], current);
                } else if (current != null) {
                    current.add(line);
                }
            }
        } catch (IOException e) {
            // no index yet
        }
        return byClass;
    }

    private Map<String, List<String>> indexClasses() {
        return indexLines();
    }

    /** Java name → generated labels (overloads), for a class's instance methods or fields. */
    private Map<String, List<String>> indexMembers(String mod, boolean fields) {
        Map<String, List<String>> out = new java.util.TreeMap<>();
        List<String> lines = indexLines().get(mod);
        if (lines == null) return out;
        for (String line : lines) {
            String[] f = line.split(" ");
            if (!fields && f[0].equals("m") && f.length >= 4 && f[3].equals("v")) {
                out.computeIfAbsent(f[2], k -> new ArrayList<>()).add(f[1] + (f[4].equals("-") ? "" : " (" + f[4] + ")"));
            } else if (fields && f[0].equals("f") && f.length >= 4 && f[3].equals("I")) {
                out.computeIfAbsent(f[2], k -> new ArrayList<>()).add(f[1]);
            }
        }
        return out;
    }

    private static Map<String, Object> item(String label, int kind, String detail, String doc) {
        Map<String, Object> i = new LinkedHashMap<>();
        i.put("label", label);
        i.put("kind", (long) kind);
        i.put("detail", detail);
        if (doc != null) i.put("documentation", doc.replace('\u0001', '`').replace('\u0002', '`'));
        return i;
    }

    private static String capitalize(String s) {
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }
}
