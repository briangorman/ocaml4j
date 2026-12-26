package org.ocaml4j.tool;

import org.ocaml4j.core.Block;
import org.ocaml4j.core.BytecodeFile;
import org.ocaml4j.core.Intern;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;

/**
 * Programs compiled to Java classes by ocamljc. dune builds the .bc as for the
 * interpreter; the units it links are then compiled from their .cmt files (the typed trees dune
 * and opam packages leave next to their .cmi files), each once per content and dependencies, into
 * a per-user cache, and run with core's runtime instead of the interpreter.
 */
final class Compiled {
    private Compiled() {}

    /** A compiled program: its class path (Main first, then units, stdlib, runtime). */
    record Program(Path mainClasses, List<Path> unitClasses, Path stdClasses, List<Path> runtime,
                   Set<String> unusedStdClasses) {
        /** The linker validates the bytecode unit list against .jdeps. Remove only
         * unlinked stdlib units and their nested classes, retaining shared helpers,
         * metadata and all user classes. The runtime classpath itself stays intact. */
        boolean packageFile(Path file) {
            if (!file.getParent().equals(stdClasses)) return true;
            String name = file.getFileName().toString();
            if (!name.startsWith("M_") || !name.endsWith(".class")) return true;
            int nested = name.indexOf('$');
            return !unusedStdClasses.contains(name.substring(0, nested < 0 ? name.length() - 6 : nested));
        }

        List<Path> classpath() {
            List<Path> cp = new ArrayList<>();
            cp.add(mainClasses);
            cp.addAll(unitClasses);
            cp.add(stdClasses);
            cp.addAll(runtime);
            return cp;
        }
    }

    /** A unit compiled from its .cmt into dir (cached: by an earlier build). */
    private record Unit(String name, Path cmt, Path imports, Path dir) {
        boolean cached() { return dir != null; }
    }

    /**
     * ocamljc: the native build (dune, in an opam switch), else the one self-hosted on the JVM
     * (backend/selfhost.sh, from the toolchain bootstrapped from source), whose output is the same.
     */
    static Path ocamljc() {
        Path p = Home.root().resolve("backend/_build/default/ocamljc.exe");
        if (Files.exists(p)) return p;
        Path jar = selfHosted().resolve("ocamljc.jar");
        if (Files.isRegularFile(jar)) return jar;
        Path s = selfHosted().resolve("jvm3/ocamljc");
        if (Files.exists(s)) return s;
        throw new ToolException("ocamljc is not built: run backend/selfhost.sh (only a JDK) or (cd backend && dune build) in "
                + Home.root());
    }

    private static List<String> compilerCommand(String... flags) {
        if (ocamljc().endsWith("ocamljc.jar")) return SdkCommands.compiler(flags);
        var cmd = new ArrayList<>(List.of(ocamljc().toString()));
        cmd.addAll(List.of(flags));
        return cmd;
    }

    private static Path selfHosted() {
        return Home.root().resolve("backend/_build/selfhost");
    }

    private static boolean isSelfHosted() {
        return !Files.exists(Home.root().resolve("backend/_build/default/ocamljc.exe"));
    }

    /** The stdlib (and unix, str, threads) compiled by ocamljc: .cmi, .cmx and classes/. */
    private static Path stdlib;

    /**
     * ocamljc writes class files itself (its direct emitter), whatever OCAMLJ_EMITTER says: the java
     * emitter, which leaves Java sources for javac, is for testing the compiler (backend/emitter-test.sh).
     */
    private static final List<String> DIRECT = List.of("-jvm-emitter", "direct");

    /** The compiled standard library (backend/jstd.sh builds it on demand; about 50 ms to ask): once per process. */
    static synchronized Path stdlib() {
        if (stdlib == null) stdlib = findStdlib();
        return stdlib;
    }

    private static Path findStdlib() {
        boolean selfHosted = isSelfHosted();
        Path p = selfHosted ? selfHosted().resolve("jstd") : Home.root().resolve("backend/_build/jstd");
        if (!selfHosted && !Files.isRegularFile(Home.root().resolve("SDK_VERSION")) && !Boolean.getBoolean("ocamlj.sdk")) {
            Path jdkBin = Path.of(Home.javac()).toAbsolutePath().getParent();
            String searchPath = jdkBin + java.io.File.pathSeparator + System.getenv().getOrDefault("PATH", "");
            String output = Exec.check(Home.root(), List.of(
                    "env", "PATH=" + searchPath, "OCAMLJC=" + ocamljc(), "OCAMLJ_EMITTER=direct",
                    Home.root().resolve("backend/jstd.sh").toString()),
                    "compiled standard library build");
            p = Path.of(output.lines().reduce((first, last) -> last).orElseThrow());
        }
        if (!Files.isRegularFile(p.resolve("classes/.done")) || !Files.isRegularFile(p.resolve("stdlib.units"))) {
            throw new ToolException("the compiled stdlib is not built: " + p + " (run "
                    + (selfHosted ? "backend/selfhost.sh" : "backend/jstd.sh") + " in " + Home.root() + ")");
        }
        try {
            return p.toRealPath();
        } catch (IOException e) {
            throw new ToolException("cannot resolve compiled standard library: " + p + ": " + e.getMessage());
        }
    }

    /** core's jar and its dependencies: what compiled code runs on (no Truffle). */
    static List<Path> runtimeJars() {
        List<Path> out = new ArrayList<>();
        for (Path j : Home.runtimeJars()) {
            String n = j.getFileName().toString();
            if (n.startsWith("ocaml4j-core") || n.startsWith("aircompressor")) out.add(j);
        }
        return out;
    }

    // ------------------------------------------------------------------ the .bc's units

    /** The compilation units a .bc links, in link order (ocamlc numbers globals as it links). */
    static List<String> linkedUnits(Path bc) throws IOException {
        byte[] symb = BytecodeFile.read(bc).section("SYMB");
        if (symb == null) throw new ToolException(bc + " has no symbol table");
        Block table = (Block) Intern.read(symb, 0).value(); // { cnt; tbl : int Global.Map.t }
        TreeMap<Long, String> bySlot = new TreeMap<>();
        collect(table.get(1), bySlot);
        return new ArrayList<>(bySlot.values());
    }

    // a Map.t: Empty (0) | Node {l; v; d; r; h}; v is Glob_compunit (Compunit name) or Glob_predef
    private static void collect(Object node, TreeMap<Long, String> out) {
        if (!(node instanceof Block b) || b.size() < 4) return;
        collect(b.get(0), out);
        Block key = (Block) b.get(1);
        if (key.tag == 0) { // Compunit is [@@unboxed]
            Object n = key.get(0);
            out.put((Long) b.get(2), (n instanceof Block nb ? nb.get(0) : n).toString());
        }
        collect(b.get(3), out);
    }

    // ------------------------------------------------------------------ finding .cmt files

    /**
     * Unit name -> .cmt files with that name: the project's _build first, then OCaml libraries
     * unpacked from Maven jars, then the switch's installed libraries, then opam's kept build directories (packages rebuilt for their .cmt
     * files, see Opam.reinstallWithTypedTrees).
     */
    private static Map<String, List<Path>> cmtIndex(Project p, Path bc, Set<String> needed, Map<Path, List<Path>> walks)
            throws IOException {
        Map<String, List<Path>> index = new HashMap<>();
        Path parent = bc.toAbsolutePath().getParent();
        if (!bc.startsWith(p.buildDir())) {
            try (Stream<Path> files = Files.list(parent)) {
                indexTrees(index, files.sorted(), needed);
            }
            if (index.keySet().containsAll(needed)) return index;
        }
        indexDirectory(index, p.buildDir(), needed, walks);
        // cmtFor always prefers an implementation under the executable's
        // directory. Otherwise keep searching: a duplicate can win by score.
        if (needed.stream().allMatch(u -> index.getOrDefault(u, List.of()).stream()
                .anyMatch(file -> file.startsWith(parent)))) return index;
        Path prefix = p.toolchain.prefix();
        indexDirectory(index, p.root.resolve(Generated.DIR).resolve("findlib"), needed, walks);
        indexDirectory(index, prefix.resolve("lib"), needed, walks);
        // the kept build directories are for packages installed without .cmt files: only for units not
        // found yet (a second copy of an installed .cmt is the same build; the walk cost 50 ms a build)
        Set<String> notFound = new HashSet<>(needed);
        notFound.removeAll(index.keySet());
        if (p.toolchain.usesOpam() && !notFound.isEmpty()) indexDirectory(index, prefix.resolve(".opam-switch/build"), notFound, walks);
        return index;
    }

    private static void indexDirectory(Map<String, List<Path>> index, Path dir, Set<String> needed,
                                       Map<Path, List<Path>> walks) throws IOException {
        if (!Files.isDirectory(dir)) return;
        indexTrees(index, interfaceFiles(dir, walks).stream(), needed);
    }

    /** The .cmt and .cmi files under dir, in walk order, walked once per walks (one compile: the
     *  switch's lib is searched for .cmt files and then for directories of .cmi files, 50 ms a walk). */
    private static List<Path> interfaceFiles(Path dir, Map<Path, List<Path>> walks) throws IOException {
        List<Path> files = walks.get(dir);
        if (files == null) {
            try (Stream<Path> s = Files.walk(dir)) {
                files = s.filter(f -> {
                    String n = f.toString();
                    return n.endsWith(".cmt") || n.endsWith(".cmi");
                }).toList();
            }
            walks.put(dir, files);
        }
        return files;
    }

    private static void indexTrees(Map<String, List<Path>> index, Stream<Path> files, Set<String> needed) {
        files.filter(f -> f.toString().endsWith(".cmt")).forEach(f -> {
            String base = f.getFileName().toString();
            String unit = Character.toUpperCase(base.charAt(0)) + base.substring(1, base.length() - 4);
            if (needed.contains(unit)) index.computeIfAbsent(unit, k -> new ArrayList<>()).add(f);
        });
    }

    /** The directories of lib holding .cmi files, but the compiler's own (lib/ocaml: the stdlib is jstd's). */
    private static List<Path> interfaceDirs(Path lib, Map<Path, List<Path>> walks) throws IOException {
        if (!Files.isDirectory(lib)) return List.of();
        return interfaceFiles(lib, walks).stream().filter(f -> f.toString().endsWith(".cmi") && !f.startsWith(lib.resolve("ocaml")))
                .map(Path::getParent).distinct().sorted().toList();
    }

    /** The opam packages (directories of the switch's lib) whose .cmi files declare these units. */
    private static Set<String> packagesOf(Project p, List<String> units) throws IOException {
        Path lib = p.toolchain.lib();
        Set<String> files = new HashSet<>();
        for (String u : units) files.add(Character.toLowerCase(u.charAt(0)) + u.substring(1) + ".cmi");
        Set<String> out = new java.util.TreeSet<>();
        try (Stream<Path> s = Files.walk(lib)) {
            s.filter(f -> files.contains(f.getFileName().toString())).forEach(f -> {
                String pkg = lib.relativize(f).getName(0).toString();
                if (!pkg.equals("ocaml")) out.add(pkg); // the compiler's own libraries come with no build
            });
        }
        return out;
    }

    /** The .cmt of a unit: one next to the program (its executable's objects) wins. */
    private static Path cmtFor(String unit, Path program, Map<String, List<Path>> index, Set<String> linked) {
        List<Path> c = index.get(unit);
        if (c == null || c.isEmpty()) return null;
        if (c.size() == 1) return c.get(0);
        Path dir = program.getParent();
        for (Path f : c) if (f.startsWith(dir)) return f;
        // implementations of one interface (digestif's c and ocaml): the one whose directory's other
        // modules the program links; at a tie the first (the project's, then the switch's)
        Path best = c.get(0);
        int bestScore = Integer.MIN_VALUE;
        for (Path f : c) {
            int score = siblingScore(f.getParent(), linked);
            if (score > bestScore) {
                best = f;
                bestScore = score;
            }
        }
        return best;
    }

    /** The modules of dir (from .ml, .cmt and .cmx files) the program links, less those it does not. */
    private static int siblingScore(Path dir, Set<String> linked) {
        Set<String> mods = new HashSet<>();
        try (Stream<Path> s = Files.list(dir)) {
            s.map(f -> f.getFileName().toString()).filter(n -> n.endsWith(".ml") || n.endsWith(".cmt") || n.endsWith(".cmx"))
                    .forEach(n -> {
                        String b = n.substring(0, n.lastIndexOf('.'));
                        if (!b.isEmpty()) mods.add(Character.toUpperCase(b.charAt(0)) + b.substring(1));
                    });
        } catch (IOException e) {
            return 0;
        }
        int score = 0;
        for (String m : mods) score += linked.contains(m) ? 1 : -1;
        return score;
    }

    // ------------------------------------------------------------------ compiling

    private static Path cacheRoot() {
        String xdg = System.getenv("XDG_CACHE_HOME");
        Path base = xdg != null && !xdg.isEmpty() ? Path.of(xdg) : Path.of(System.getProperty("user.home"), ".cache");
        return base.resolve("ocamlj/compiled");
    }

    private static String sha(MessageDigest md) {
        return HexFormat.of().formatHex(md.digest()).substring(0, 24);
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void digestFile(MessageDigest md, Path f) throws IOException {
        try (InputStream in = Files.newInputStream(f)) {
            byte[] buf = new byte[1 << 16];
            for (int n; (n = in.read(buf)) > 0; ) md.update(buf, 0, n);
        }
    }

    /** What every unit's output depends on: ocamljc, the primitives, core and the stdlib. */
    private static final Map<Path, String> toolchainKeys = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * The toolchain's key: a digest of ocamljc, the primitive table, the runtime jars and the
     * compiled standard library. Hashing them all takes a few hundred milliseconds, so the key is
     * kept per process, and between processes under a stamp of the immutable
     * library generation and each mutable input's path, size and modification time.
     */
    private static String toolchainKey(Path std) throws IOException {
        String known = toolchainKeys.get(std);
        if (known != null) return known;
        List<Path> files = new ArrayList<>();
        files.add(ocamljc());
        if (isSelfHosted() && !ocamljc().endsWith("ocamljc.jar")) files.addAll(regularFiles(selfHosted().resolve("jvm3/classes")));
        files.add(Home.root().resolve("backend/_build/prims.tsv"));
        files.addAll(runtimeJars());
        // jstd.py publishes immutable generations by atomic rename. Its SHA-256
        // covers the compiler, scripts, JDK, runtime, sources and build flags.
        // SDK copies and self-hosted directories can be mutable: keep scanning.
        String generation = std.getFileName().toString();
        boolean published = std.getParent().getFileName().toString().equals("jstd.generations")
                && generation.matches("[0-9a-f]{64}")
                && Files.readString(std.resolve("classes/.done")).strip().equals(generation);
        MessageDigest st = sha256();
        if (published) st.update(generation.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        else files.addAll(regularFiles(std));
        for (Path f : files) {
            var a = Files.readAttributes(f, java.nio.file.attribute.BasicFileAttributes.class);
            st.update((f.toAbsolutePath() + "|" + a.size() + "|" + a.lastModifiedTime().toMillis() + "\n")
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        Path stampFile = cacheRoot().resolve("toolchain-keys").resolve(sha(st));
        if (Files.exists(stampFile)) {
            String k = Files.readString(stampFile).strip();
            if (k.matches("[0-9a-f]{24}")) {
                toolchainKeys.put(std, k);
                return k;
            }
        }
        String k = fullToolchainKey(std, published ? generation : null);
        Files.createDirectories(stampFile.getParent());
        Path tmp = Files.createTempFile(stampFile.getParent(), "key", ".tmp");
        Files.writeString(tmp, k + "\n");
        Files.move(tmp, stampFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        toolchainKeys.put(std, k);
        return k;
    }

    private static List<Path> regularFiles(Path root) throws IOException {
        try (Stream<Path> paths = Files.walk(root)) {
            return paths.filter(Files::isRegularFile).sorted().toList();
        }
    }

    private static String fullToolchainKey(Path std, String generation) throws IOException {
        MessageDigest md = sha256();
        digestFile(md, ocamljc());
        if (isSelfHosted() && !ocamljc().endsWith("ocamljc.jar")) digestTree(md, selfHosted().resolve("jvm3/classes"));
        digestFile(md, Home.root().resolve("backend/_build/prims.tsv"));
        for (Path j : runtimeJars()) digestFile(md, j);
        if (generation == null) digestTree(md, std);
        else md.update(generation.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return sha(md);
    }

    private static void digestTree(MessageDigest md, Path root) throws IOException {
        try (Stream<Path> paths = Files.walk(root)) {
            for (Path file : paths.filter(Files::isRegularFile).sorted().toList()) {
                md.update(root.relativize(file).toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                md.update((byte) 0);
                MessageDigest contents = sha256();
                digestFile(contents, file);
                md.update(contents.digest());
            }
        }
    }

    // The import list is a lookup hint for this exact typed tree and interface.
    // The actual cache key also includes the versions of its earlier dependencies.
    private static Path importIndex(Path cache, String name, Path cmt) throws IOException {
        MessageDigest md = sha256();
        digestFile(md, cmt);
        Path cmi = siblingCmi(cmt);
        Path intf = cmi != null ? cmi : cmt.resolveSibling(cmt.getFileName() + "i");
        if (Files.exists(intf)) digestFile(md, intf);
        return cache.resolve("imports").resolve(name + "-" + sha(md));
    }

    /**
     * The cache directories of a build's units. A unit's directory is named by its typed tree and
     * interface (its import index) and by the exported interfaces (.cmi, .cmx) of the build's units it
     * imports, which is all ocamljc reads of them: a unit whose imports compiled to the same
     * interfaces as before comes from the cache.
     */
    private static final class Keys {
        /** The build's units and their places in link order: a unit's imports that count are earlier ones
         *  (an executable's alias module, Dune__exe, and its modules name each other). */
        private final Map<String, Integer> project = new HashMap<>();
        /** The units' imports: their import index's, else (no index yet) the typed tree's. */
        private final Map<String, List<String>> imports = new HashMap<>();
        private final Map<Path, String> exports = new HashMap<>();

        Keys(List<Unit> units) throws IOException {
            for (Unit u : units) {
                project.put(u.name, project.size());
                if (Files.exists(u.imports)) imports.put(u.name, Files.readAllLines(u.imports));
            }
        }

        /** The imports of the units without an import index, from their typed trees. */
        void printImports(Project p, List<Unit> units) {
            List<Unit> unknown = units.stream().filter(u -> !u.cached() && !imports.containsKey(u.name)).toList();
            if (unknown.isEmpty()) return;
            List<String> cmd = compilerCommand("-print-imports");
            for (Unit u : unknown) cmd.add(u.cmt.toString());
            Exec.Result r = Exec.capture(p.root, cmd);
            List<String> lines = r.output().lines().filter(l -> !l.isBlank()).toList();
            if (r.status() != 0 || lines.size() != unknown.size()) throw new ToolException("ocamljc -print-imports:\n" + r.output());
            for (int i = 0; i < unknown.size(); i++) {
                List<String> words = List.of(lines.get(i).trim().split(" "));
                imports.put(unknown.get(i).name, words.subList(1, words.size()));
            }
        }

        private Map<String, Path> dirs(List<Unit> units) {
            Map<String, Path> out = new HashMap<>();
            for (Unit u : units) if (u.cached()) out.put(u.name, u.dir);
            return out;
        }

        private Map<String, Path> resolved = Map.of();

        /** Whether the unit's imports among the build's units all have their directories. */
        boolean ready(Unit u) {
            List<String> deps = imports.get(u.name);
            if (deps == null) return false;
            for (String d : deps) if (earlier(d, u) && !resolved.containsKey(d)) return false;
            return true;
        }

        private boolean earlier(String dep, Unit u) {
            Integer i = project.get(dep);
            return i != null && i < project.get(u.name);
        }

        /** The unit's directory, given its imports, if they all have theirs; else null. */
        Path dir(Unit u, List<String> deps) throws IOException {
            MessageDigest md = sha256();
            md.update(u.imports.getFileName().toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            for (String dep : deps) {
                if (!earlier(dep, u)) continue; // stdlib is covered by toolchainKey
                Path dir = resolved.get(dep);
                if (dir == null) return null;
                md.update((byte) 0);
                md.update(dep.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                md.update((byte) 1);
                md.update(exports(dir).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            return u.imports.getParent().getParent().resolve(u.name + "-" + sha(md));
        }

        private String exports(Path dir) throws IOException {
            String e = exports.get(dir);
            if (e == null) {
                MessageDigest md = sha256();
                try (Stream<Path> s = Files.list(dir)) {
                    for (Path f : s.filter(f -> f.toString().endsWith(".cmi") || f.toString().endsWith(".cmx")).sorted().toList()) {
                        md.update(f.getFileName().toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                        md.update((byte) 0);
                        digestFile(md, f);
                    }
                }
                e = sha(md);
                exports.put(dir, e);
            }
            return e;
        }

        /** Gives the units found in the cache their directories, in link order (imports first). */
        void resolveCached(List<Unit> units) throws IOException {
            resolved = dirs(units);
            for (int i = 0; i < units.size(); i++) {
                Unit u = units.get(i);
                if (u.cached() || !Files.exists(u.imports)) continue;
                List<String> deps = imports.get(u.name);
                Path dir = deps == null ? null : dir(u, deps);
                if (dir != null && Files.exists(dir.resolve("ok"))) {
                    units.set(i, new Unit(u.name, u.cmt, u.imports, dir));
                    resolved.put(u.name, dir);
                }
            }
        }

        /** After compiling a unit: its imports (now indexed) and directory, null if an import has none yet. */
        Path compiled(Unit u, List<String> deps) throws IOException {
            imports.put(u.name, deps);
            return dir(u, deps);
        }

        void resolve(String unit, Path dir) {
            resolved.put(unit, dir);
        }
    }

    /** Compiles a round of units (none imports another) and stores each in its cache directory. */
    private static void compileRound(Project p, Path std, List<Unit> compiled, List<Unit> round, List<String> base,
                                     Keys keys, Path cache) throws IOException {
        Log.info("compiling " + round.size() + " unit" + (round.size() == 1 ? "" : "s") + " to Java classes");
        Path stage = Files.createTempDirectory(cache, "stage-");
        try {
            List<String> cmd = compilerCommand("-d", stage.toString());
            for (Unit u : compiled) if (u.cached()) cmd.addAll(List.of("-I", u.dir.toString()));
            cmd.addAll(base);
            for (Unit u : round) {
                Path cmi = siblingCmi(u.cmt);
                if (cmi != null) Files.copy(cmi, stage.resolve(cmi.getFileName()), StandardCopyOption.REPLACE_EXISTING);
            }
            Log.phase("ocamljc");
            compileLevel(p, cmd, round.stream().map(Unit::cmt).toList());
            Log.phase("ocamljc done");
            for (Unit u : round) {
                String prefix = u.cmt.getFileName().toString().replaceFirst("[.]cmt$", "");
                var deps = new java.util.TreeSet<>(Files.readAllLines(stage.resolve(prefix + ".imports")));
                deps.addAll(Files.readAllLines(stage.resolve("M_" + mangle(u.name) + ".jdeps")));
                deps.remove(u.name);
                List<String> imports = List.copyOf(deps);
                Path tmp = Files.createTempFile(stage, "imports-", ".tmp");
                Files.write(tmp, imports);
                Files.move(tmp, u.imports, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                // an import the typed tree did not name, not compiled yet: the unit waits for it
                Path dir = keys.compiled(u, imports);
                if (dir == null) continue;
                store(stage, u.name, siblingCmi(u.cmt), dir);
                compiled.set(compiled.indexOf(u), new Unit(u.name, u.cmt, u.imports, dir));
                keys.resolve(u.name, dir);
            }
            Log.phase("units published");
        } finally {
            deleteTree(stage);
        }
    }

    static Program compile(Project p, Path bc) throws IOException {
        Path std = stdlib();
        Log.phase("stdlib");
        Set<String> stdUnits = new HashSet<>(List.of(Files.readString(std.resolve("stdlib.units")).trim().split(",")));
        List<String> units = linkedUnits(bc);
        Set<String> linked = new HashSet<>(units);
        Set<String> needed = new HashSet<>(linked);
        needed.removeAll(stdUnits);
        Map<Path, List<Path>> walks = new HashMap<>();
        Map<String, List<Path>> index = cmtIndex(p, bc, needed, walks);
        List<String> noCmt = new ArrayList<>();
        for (String u : units) if (!stdUnits.contains(u) && cmtFor(u, bc, index, linked) == null) noCmt.add(u);
        if (p.toolchain.usesOpam() && !noCmt.isEmpty()) {
            // installed without .cmt files (not built by dune): rebuild their packages once
            Set<String> packages = packagesOf(p, noCmt);
            if (!packages.isEmpty()) {
                Opam.reinstallWithTypedTrees(p.opamSwitch, packages);
                walks.clear();
                index = cmtIndex(p, bc, needed, walks);
            }
        }
        Log.phase("units indexed");
        Path cache = cacheRoot().resolve("v2").resolve(toolchainKey(std) + "-direct");
        Files.createDirectories(cache.resolve("imports"));

        List<Unit> compiled = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        for (String u : units) {
            if (stdUnits.contains(u)) continue;
            Path cmt = cmtFor(u, bc, index, linked);
            if (cmt == null) {
                missing.add(u);
                continue;
            }
            compiled.add(new Unit(u, cmt, importIndex(cache, u, cmt), null));
        }
        if (!missing.isEmpty()) {
            throw new ToolException("no .cmt for " + String.join(", ", missing)
                    + ": the compiled backend compiles units from their typed trees, which dune and opam packages"
                    + " leave next to their .cmi files; to run the bytecode instead, set [build] backend = \"interpreter\"");
        }
        Keys keys = new Keys(compiled);
        keys.resolveCached(compiled);
        Log.phase("cache checked");
        if (compiled.stream().anyMatch(u -> !u.cached())) {
            LinkedHashSet<Path> includes = new LinkedHashSet<>();
            includes.add(std);
            for (Unit u : compiled) includes.add(u.cmt.getParent()); // interfaces only linked through types
            // last, every installed library's interfaces: a unit can name modules of a library the program
            // does not link (in types only, as ppx_inline_test_lib's config), which Translcore still looks up
            includes.addAll(interfaceDirs(p.root.resolve(Generated.DIR).resolve("findlib"), walks));
            includes.addAll(interfaceDirs(p.toolchain.lib(), walks));
            List<String> base = new ArrayList<>();
            for (Path d : includes) base.addAll(List.of("-I", d.toString()));
            base.addAll(List.of("-prims", Home.root().resolve("backend/_build/prims.tsv").toString(),
                    "-nostdlib", "-nocwd", "-w", "-a"));
            base.addAll(DIRECT);
            Log.phase("interface dirs");
            keys.printImports(p, compiled);
            // in rounds: the misses whose imports are all compiled, in parallel; then the units
            // their output leaves unchanged come from the cache (an edit to a module's body that
            // does not change its .cmx recompiles only that module)
            while (compiled.stream().anyMatch(u -> !u.cached())) {
                List<Unit> round = compiled.stream().filter(u -> !u.cached() && keys.ready(u)).toList();
                if (round.isEmpty()) throw new ToolException("units that import each other: "
                        + compiled.stream().filter(u -> !u.cached()).map(Unit::name).toList());
                compileRound(p, std, compiled, round, base, keys, cache);
                keys.resolveCached(compiled);
            }
        }

        // Main: initialises exactly the .bc's units, in its order
        String name = bc.getFileName().toString().replaceAll("\\.bc$", "");
        Path prog = p.targetDir().resolve("jvm").resolve(p.root.relativize(bc.getParent()).toString().replace('/', '_') + "_" + name);
        List<Path> unitClasses = compiled.stream().map(u -> u.dir.resolve("classes")).toList();
        Map<String, String> settings = settings(p, bc);
        // the same units (by key) and settings as the last build: Main is up to date
        StringBuilder stamp = new StringBuilder(cache.getFileName() + "\n" + String.join(",", units) + "\n");
        for (Unit u : compiled) stamp.append(u.dir.getFileName()).append('\n');
        stamp.append(settings).append('\n');
        Path stampFile = prog.resolve("stamp");
        Path classes = prog.resolve("classes");
        Path map = classes.resolve("ocaml/global-map");
        Path bytecode = classes.resolve("Main.class");
        String oldStamp = Files.exists(stampFile) ? Files.readString(stampFile) : "";
        if (!oldStamp.contentEquals(stamp) || !Files.exists(bytecode) || !Files.exists(map)) {
            Files.createDirectories(map.getParent());
            // A failed link or javac must never leave a valid stamp for partial output.
            Files.deleteIfExists(stampFile);
            Path stage = Files.createTempDirectory(prog, "link-");
            try {
                List<String> cmd = compilerCommand("-d", stage.toString());
                cmd.addAll(DIRECT);
                for (Unit u : compiled) cmd.addAll(List.of("-I", u.dir.toString()));
                cmd.addAll(List.of("-I", std.toString(), "-prims",
                        Home.root().resolve("backend/_build/prims.tsv").toString(), "-nostdlib", "-nocwd", "-global-map",
                        stage.resolve("global-map").toString(), "-link", String.join(",", units)));
                Log.phase("link");
                Exec.Result r = Exec.capture(p.root, cmd);
                if (r.status() != 0) throw new ToolException("ocamljc -link failed:\n" + r.output());
                Log.phase("link done");
                // The only unit references are static init() calls with a fixed ABI.
                Path emitted = stage.resolve("classes");
                if (Files.isDirectory(emitted)) {
                    try (Stream<Path> files = Files.list(emitted)) {
                        for (Path file : files.toList()) {
                            Path target = classes.resolve(file.getFileName());
                            if (!Files.exists(target) || Files.mismatch(target, file) != -1)
                                Files.move(file, target, StandardCopyOption.REPLACE_EXISTING);
                        }
                    }
                }
                Files.deleteIfExists(prog.resolve("Main.java")); // left by builds with the java emitter
                Files.move(stage.resolve("global-map"), map, StandardCopyOption.REPLACE_EXISTING);
                for (var e : settings.entrySet()) Files.writeString(map.resolveSibling(e.getKey()), e.getValue());
                Files.writeString(stampFile, stamp);
                Log.phase("main compiled");
            } finally {
                deleteTree(stage);
            }
        }
        Set<String> unused = new HashSet<>();
        for (String unit : stdUnits) if (!linked.contains(unit)) unused.add("M_" + mangle(unit));
        return new Program(prog.resolve("classes"), unitClasses, std.resolve("classes"), runtimeJars(), Set.copyOf(unused));
    }

    /** How many ocamljc processes compile at once: OCAMLJ_JOBS, else one per processor. */
    static int jobs() {
        String env = System.getenv("OCAMLJ_JOBS");
        if (env != null && !env.isBlank()) {
            try {
                return Math.max(1, Integer.parseInt(env.trim()));
            } catch (NumberFormatException e) {
                throw new ToolException("OCAMLJ_JOBS is not a number: " + env);
            }
        }
        return Math.max(1, Runtime.getRuntime().availableProcessors());
    }

    /**
     * Compiles .cmt files none of which imports another with ocamljc (cmd: the command without
     * them), shared among OCAMLJ_JOBS processes by the size of the .cmt files. A unit's classes do
     * not depend on which others a process compiled with it, beyond the numbering of its labels.
     */
    static void compileLevel(Project p, List<String> cmd, List<Path> cmts) throws IOException {
        int jobs = jobs();
        if (jobs == 1 || cmts.size() == 1) {
            run(p, cmd, cmts);
            return;
        }
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(jobs);
        try {
            List<java.util.concurrent.Future<?>> running = new ArrayList<>();
            for (List<Path> group : groups(cmts, jobs)) running.add(pool.submit(() -> {
                run(p, cmd, group);
                return null;
            }));
            for (var f : running) {
                try {
                    f.get();
                } catch (java.util.concurrent.ExecutionException e) {
                    if (e.getCause() instanceof ToolException t) throw t;
                    throw new IOException(e.getCause());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new ToolException("interrupted");
                }
            }
        } finally {
            pool.shutdownNow();
        }
    }

    /** At most n groups of about equal size in bytes, each in link order. */
    private static List<List<Path>> groups(List<Path> units, int n) throws IOException {
        int k = Math.min(n, units.size());
        long[] load = new long[k];
        List<List<Path>> out = new ArrayList<>();
        for (int i = 0; i < k; i++) out.add(new ArrayList<>());
        List<Path> bySize = new ArrayList<>(units);
        Map<Path, Long> size = new HashMap<>();
        for (Path u : units) size.put(u, Files.size(u));
        bySize.sort((a, b) -> Long.compare(size.get(b), size.get(a)));
        for (Path u : bySize) {
            int least = 0;
            for (int i = 1; i < k; i++) if (load[i] < load[least]) least = i;
            load[least] += size.get(u);
            out.get(least).add(u);
        }
        for (List<Path> g : out) g.sort(java.util.Comparator.comparingInt(units::indexOf));
        return out;
    }

    private static void run(Project p, List<String> cmd, List<Path> cmts) {
        List<String> full = new ArrayList<>(cmd);
        for (Path c : cmts) full.add(c.toString());
        Exec.Result r = Exec.capture(p.root, full);
        if (r.status() != 0) throw new ToolException("ocamljc failed:\n" + r.output());
    }

    /**
     * The settings Rt.start reads from the class path (files of ocaml/ by name): the runtime
     * properties (as a jar's JarMain), and the C stub libraries the .bc names (its DLLS and DLPT
     * sections).
     */
    private static Map<String, String> settings(Project p, Path bc) throws IOException {
        BytecodeFile f = BytecodeFile.read(bc);
        Map<String, String> out = new TreeMap<>();
        out.put("compiled.properties", "# written by ocamlj: the program's C stub libraries\n"
                + "dlls=" + escape(String.join(",", f.sharedLibraries())) + "\n"
                + "dllpath=" + escape(String.join(java.io.File.pathSeparator, f.sharedLibraryPaths())) + "\n");
        StringBuilder r = new StringBuilder("# written by ocamlj\n");
        for (var e : new TreeMap<>(JavaStubs.runtimeProperties(p)).entrySet()) {
            r.append(e.getKey()).append('=').append(escape(e.getValue())).append('\n');
        }
        out.put("runtime.properties", r.toString());
        return out;
    }

    /** A value in a .properties file (backslashes, as in Windows paths, are escapes there). */
    private static String escape(String v) {
        return v.replace("\\", "\\\\");
    }

    private static String classpath(List<Path> units, Path std) {
        List<String> cp = new ArrayList<>();
        for (Path d : units) cp.add(d.toString());
        cp.add(std.resolve("classes").toString());
        for (Path j : runtimeJars()) cp.add(j.toString());
        return String.join(java.io.File.pathSeparator, cp);
    }

    private static Path siblingCmi(Path cmt) {
        String b = cmt.getFileName().toString();
        Path cmi = cmt.resolveSibling(b.substring(0, b.length() - 4) + ".cmi");
        return Files.exists(cmi) ? cmi : null;
    }

    /** Moves a unit's files out of the staging directory into its cache directory. */
    private static void store(Path stage, String unit, Path cmi, Path dir) throws IOException {
        Path tmp = Files.createTempDirectory(dir.getParent(), "unit-");
        Files.createDirectories(tmp.resolve("classes"));
        String prefix = cmi == null ? Character.toLowerCase(unit.charAt(0)) + unit.substring(1)
                : cmi.getFileName().toString().replaceAll("\\.cmi$", "");
        for (String f : List.of(prefix + ".cmi", prefix + ".cmx")) {
            if (Files.exists(stage.resolve(f))) Files.move(stage.resolve(f), tmp.resolve(f));
        }
        String cls = "M_" + mangle(unit);
        try (Stream<Path> s = Files.list(stage)) {
            for (Path f : s.toList()) {
                String n = f.getFileName().toString();
                if (n.equals(cls + ".java") || n.equals(cls + ".jdeps")) Files.move(f, tmp.resolve(n));
            }
        }
        try (Stream<Path> s = Files.list(stage.resolve("classes"))) {
            for (Path f : s.toList()) {
                String n = f.getFileName().toString();
                if (n.equals(cls + ".class") || n.startsWith(cls + "$")) Files.move(f, tmp.resolve("classes").resolve(n));
            }
        }
        // the record layout classes it uses (TRec1_...), shared by the batch's units: copied
        Path layouts = stage.resolve(cls + ".layouts");
        if (Files.exists(layouts)) {
            for (String l : Files.readAllLines(layouts)) {
                if (l.isBlank()) continue;
                Files.copy(stage.resolve("classes").resolve(l + ".class"), tmp.resolve("classes").resolve(l + ".class"),
                        StandardCopyOption.REPLACE_EXISTING);
            }
        }
        Files.writeString(tmp.resolve("ok"), "");
        try {
            Files.move(tmp, dir, StandardCopyOption.ATOMIC_MOVE);
        } catch (java.nio.file.FileAlreadyExistsException | java.nio.file.DirectoryNotEmptyException e) {
            deleteTree(tmp); // another build stored it first
        }
    }

    /** ocamljc's mangling of unit names into class names. */
    static String mangle(String s) {
        StringBuilder b = new StringBuilder();
        for (char c : s.toCharArray()) {
            if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '$') b.append(c);
            else b.append(String.format("$%02x", (int) c));
        }
        return b.toString();
    }

    static void deleteTree(Path dir) throws IOException {
        if (!Files.exists(dir)) return;
        try (Stream<Path> s = Files.walk(dir)) {
            for (Path f : s.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(f);
        }
    }

    /** Runs a compiled program with the Maven jars, as Ocamlj.runProgram runs a .bc. */
    static int run(Project p, Program prog, List<Path> jars, String[] args) {
        List<Path> cp = new ArrayList<>(prog.classpath());
        cp.addAll(jars);
        List<String> cmd = new ArrayList<>(List.of(Home.java(), "-Xmx" + System.getProperty("ocamlj.heap", "4g"),
                "--add-exports=java.base/jdk.internal.vm=ALL-UNNAMED",
                // Gc.full_major waits for reference processing through it (Finalisers)
                "--add-exports=java.base/jdk.internal.access=ALL-UNNAMED", "--enable-native-access=ALL-UNNAMED",
                "-cp", String.join(java.io.File.pathSeparator, cp.stream().map(Path::toString).toList()), "Main"));
        if (p.jvmOptions.stream().anyMatch(o -> o.startsWith("-Xmx"))) cmd.removeIf(o -> o.startsWith("-Xmx"));
        cmd.addAll(cmd.indexOf("-cp"), p.jvmOptions);
        cmd.addAll(List.of(args));
        // C stub libraries of opam packages, found as ocamlrun finds them (M6)
        String stublibs = p.toolchain.stublibs().toString();
        String existing = System.getenv("CAML_LD_LIBRARY_PATH");
        String path = existing == null || existing.isEmpty() ? stublibs : stublibs + ":" + existing;
        return Exec.inherit(p.root, cmd, Map.of("CAML_LD_LIBRARY_PATH", path));
    }
}
