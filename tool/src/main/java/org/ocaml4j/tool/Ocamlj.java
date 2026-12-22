package org.ocaml4j.tool;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * The ocamlj project tool:
 * new, deps, build, run, test, jar, uberjar, licenses.
 */
public final class Ocamlj {
    private Ocamlj() {}

    static final String RUNTIME_VERSION = runtimeVersion();

    private static String runtimeVersion() {
        try (var version = Ocamlj.class.getResourceAsStream("/META-INF/ocaml4j/version")) {
            if (version == null) throw new IllegalStateException("Missing ocaml4j core version");
            return new String(version.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).strip();
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    static final List<String> COMMANDS = List.of("new", "deps", "build", "run", "test", "jar", "uberjar", "licenses",
            "stubs", "lib", "deploy", "repl", "help");

    public static void main(String[] args) {
        int status;
        try {
            status = run(args);
        } catch (ToolException e) {
            System.err.println("ocamlj: " + e.getMessage());
            status = 1;
        } catch (IOException e) {
            System.err.println("ocamlj: " + e);
            status = 1;
        }
        System.exit(status);
    }

    static int run(String[] args) throws IOException {
        return run(Path.of("").toAbsolutePath(), args);
    }

    /**
     * Runs a command for the project in (or above) cwd. Public for in-process callers such as the
     * Maven plugin; ocamlj.home must name the ocaml4j installation.
     */
    public static int run(Path cwd, String[] args) throws IOException {
        if (args.length == 0 || args[0].equals("help")) {
            usage();
            return args.length == 0 ? 2 : 0;
        }
        String cmd = args[0];
        String[] rest = Arrays.copyOfRange(args, 1, args.length);
        return switch (cmd) {
            case "new" -> {
                if (rest.length != 1) throw new ToolException("usage: ocamlj new NAME");
                String name = rest[0];
                Path dir = cwd.resolve(name.contains("/") ? name.substring(name.indexOf('/') + 1) : name);
                Scaffold.create(dir, name);
                Log.info("created " + dir + " (next: cd " + dir.getFileName() + " && ocamlj run)");
                yield 0;
            }
            case "deps" -> {
                deps(Project.find(cwd), Arrays.asList(rest).contains("--update"));
                yield 0;
            }
            case "build" -> {
                Project p = Project.find(cwd);
                build(p);
                if (Files.exists(p.mainBytecode())) compiledOrNull(p, p.mainBytecode());
                yield 0;
            }
            case "run" -> {
                Project p = Project.find(cwd);
                Deps d = build(p);
                yield execute(p, p.mainBytecode(), d.jars, rest);
            }
            case "test" -> test(Project.find(cwd));
            case "compiled" -> {
                // a bytecode program built outside a project (ocamlfind, with -bin-annot), compiled and run
                String sw = "ocamlj-" + Project.OCAML_VERSION;
                int i = 0;
                if (rest.length > 1 && rest[0].equals("--switch")) {
                    sw = rest[1];
                    i = 2;
                }
                if (rest.length <= i) throw new ToolException("usage: ocamlj compiled [--switch SWITCH] program.byte [args]");
                Path bc = cwd.resolve(rest[i]).toAbsolutePath().normalize();
                Project p = Project.bare(bc.getParent(), sw);
                yield Compiled.run(p, Compiled.compile(p, bc), List.of(), Arrays.copyOfRange(rest, i + 1, rest.length));
            }
            case "lsp" -> Lsp.run(Project.find(cwd));
            case "jar" -> {
                Project p = Project.find(cwd);
                Deps d = build(p);
                Path jar = Packager.thinJar(p, p.mainBytecode(), d.jars, d.lock, compiledOrNull(p, p.mainBytecode()));
                Log.info("wrote " + p.root.relativize(jar) + " (run: java -jar " + p.root.relativize(jar) + ")");
                yield 0;
            }
            case "uberjar" -> {
                Project p = Project.find(cwd);
                Deps d = build(p);
                String report = Licenses.report(Licenses.collect(d.lock, p.opamSwitch),
                        Licenses.nativeLibraries(d.lock, p.opamSwitch));
                Path jar = Packager.uberJar(p, p.mainBytecode(), d.jars, report, d.lock, compiledOrNull(p, p.mainBytecode()));
                Files.writeString(p.targetDir().resolve("licenses.txt"), report);
                Log.info("wrote " + p.root.relativize(jar) + " (run: java -jar " + p.root.relativize(jar) + ")");
                if (report.contains("Review before distributing")) Log.info("see target/licenses.txt: some licenses need review");
                yield 0;
            }
            case "repl" -> {
                yield repl(cwd, rest);
            }
            case "lib" -> {
                Project p = Project.find(cwd);
                Deps d = build(p);
                Path jar = Library.pack(p, d);
                Log.info("wrote " + p.root.relativize(jar) + " and its POM (install with 'ocamlj deploy')");
                yield 0;
            }
            case "deploy" -> {
                Project p = Project.find(cwd);
                Deps d = build(p);
                Path jar = Library.pack(p, d);
                Path pom = p.targetDir().resolve(p.artifact + "-" + p.version + ".pom");
                String repo = null;
                for (int i = 0; i < rest.length; i++) {
                    if (rest[i].equals("--repository") && i + 1 < rest.length) repo = rest[++i];
                    else if (rest[i].startsWith("--repository=")) repo = rest[i].substring("--repository=".length());
                }
                String coords = p.group + ":" + p.artifact + ":" + p.version;
                if (repo == null) {
                    MavenDeps.install(coords, jar, pom);
                    Log.info("installed " + coords + " into the local Maven repository (~/.m2)");
                } else {
                    MavenDeps.deploy(coords, jar, pom, repo);
                    Log.info("deployed " + coords + " to " + repo);
                }
                yield 0;
            }
            case "stubs" -> {
                Project p = Project.find(cwd);
                Deps d = build(p);
                var missing = JavaStubs.missing(p, programs(p), JavaStubs.classesDir(p), d.jars);
                if (missing.isEmpty()) {
                    Log.info("every primitive the programs call has an implementation");
                } else {
                    Path f = JavaStubs.writeSkeletons(p, missing);
                    Log.info("wrote " + missing.size() + " stub skeleton(s) to " + p.root.relativize(f));
                }
                yield 0;
            }
            case "licenses" -> {
                Project p = Project.find(cwd);
                Deps d = deps(p, false);
                System.out.print(Licenses.report(Licenses.collect(d.lock, p.opamSwitch),
                        Licenses.nativeLibraries(d.lock, p.opamSwitch)));
                yield 0;
            }
            default -> throw new ToolException("unknown command '" + cmd + "' (commands: " + String.join(", ", COMMANDS) + ")");
        };
    }

    static void usage() {
        System.err.println("""
                usage: ocamlj COMMAND [args]
                  new NAME         create a project
                  deps [--update]  resolve Maven and opam dependencies, write ocamlj.lock
                  build            compile the project: bytecode, then Java classes ([build] backend, default "compiled")
                  run [args]       build and run the main program
                  test             build and run every test/*.bc
                  lsp              language server for editors: ocamllsp plus Java bindings on demand
                  jar              thin jar (target/NAME-VERSION.jar + target/lib/)
                  uberjar          single runnable jar (target/NAME-VERSION-standalone.jar)
                  licenses         licenses of all bundled components
                  lib              package [library] (for OCaml projects) and/or [java] (for Java projects)
                  deploy [--repository URL]  install the lib jar into ~/.m2, or deploy it to a repository
                  repl [args]      the OCaml toplevel on the JVM (in a project: Maven jars and Jvm loaded)
                  stubs            write Java skeletons for primitives that have no stub (c-libs = "java")
                  compiled [--switch SW] program.byte [args]  compile a bytecode program built with -bin-annot and run it
                ocamlj [--cp jars] program.byte [args]   run a bytecode program directly
                """);
    }

    /** Resolved dependencies of a project. */
    record Deps(Lockfile lock, List<Path> jars) {}

    static Deps deps(Project p, boolean update) throws IOException {
        Log.phase("deps");
        Lockfile old = update ? null : Lockfile.read(p.lockFile());
        boolean lockMatches = old != null && sameRequests(p, old);
        // Maven resolution can depend on the platform (OS-activated profiles): a lock made on other
        // platforms is completed with this one's artifacts (Lockfile.withMavenFor)
        String platform = org.ocaml4j.core.Platform.id();
        boolean resolvedHere = lockMatches && old.platforms.contains(platform);
        List<MavenDeps.Resolved> maven;
        if (resolvedHere) {
            maven = MavenDeps.resolveLocked(old.mavenFor(platform));
        } else {
            if (!p.maven.isEmpty()) Log.info("resolving Maven dependencies" + (lockMatches ? " for " + platform : ""));
            maven = MavenDeps.resolve(p.maven);
            // The runtime itself (ocaml4j, Truffle, polyglot) comes from the installation, not from
            // the dependencies of OCaml libraries published with `ocamlj lib`.
            maven = maven.stream().filter(r -> !r.coords().startsWith("org.ocaml4j:")
                    && !r.coords().startsWith("org.graalvm.")).toList();
        }
        Log.phase("maven resolved");
        Opam.ensureSwitch(p.opamSwitch);
        Log.phase("opam switch");
        Map<String, String> wanted = new java.util.LinkedHashMap<>();
        if (lockMatches) {
            for (Lockfile.OpamEntry e : old.opam) wanted.put(e.name(), e.version());
        } else {
            wanted.putAll(p.opam);
        }
        Map<String, String> installed = Opam.installed(p.opamSwitch);
        boolean need = !installed.containsKey("dune");
        for (var e : wanted.entrySet()) {
            String have = installed.get(e.getKey());
            String v = e.getValue();
            if (have == null || !(v.equals("*") || v.equals("latest") || v.equals(have))) need = true;
        }
        if (need) {
            Opam.install(p.opamSwitch, wanted);
            installed = Opam.installed(p.opamSwitch);
        }
        Log.phase("opam packages");
        List<Lockfile.OpamEntry> opam = new ArrayList<>();
        for (String name : wanted.keySet()) {
            String v = installed.get(name);
            if (v == null) throw new ToolException("opam package " + name + " is not installed in " + p.opamSwitch);
            opam.add(new Lockfile.OpamEntry(name, v));
        }
        List<Lockfile.MavenEntry> me = new ArrayList<>();
        List<Path> jars = new ArrayList<>();
        for (MavenDeps.Resolved r : maven) {
            // a SNAPSHOT is mutable by definition (a library rebuilt and installed locally): no checksum
            me.add(new Lockfile.MavenEntry(r.coords(), MavenDeps.isSnapshot(r.coords()) ? null : r.sha256()));
            jars.add(r.file());
        }
        // Stub libraries are recorded by the build (their DLLS section only exists after compiling);
        // preserve the entries when the lock still matches, and drop them on re-resolution/reload.
        List<Lockfile.StublibEntry> stublibs = lockMatches ? old.stublibs : List.of();
        Lockfile lock = resolvedHere ? new Lockfile(Project.OCAML_VERSION, RUNTIME_VERSION, old.platforms, old.maven, opam, stublibs)
                : lockMatches ? old.withMavenFor(platform, me)
                : new Lockfile(Project.OCAML_VERSION, RUNTIME_VERSION, List.of(platform), me, opam, stublibs);
        if (!resolvedHere) {
            lock.write(p.lockFile());
            Log.info("wrote ocamlj.lock (" + me.size() + " Maven artifacts, " + opam.size() + " opam packages)");
        }
        // the project's own Java classes (java/, stubs/) are compiled first, so that the bindings
        // cover them as well as the Maven jars
        Path projectClasses = JavaStubs.compile(p, jars);
        Log.phase("project Java");
        Generated.write(p, projectClasses == null ? jars : concat(List.of(projectClasses), jars));
        Log.phase("bindings");
        Library.unpackDependencies(p, jars);
        Library.writeExportsProgram(p);
        JavaExport.writeDescriber(p);
        Log.phase("deps done");
        return new Deps(lock, jars);
    }

    /** Whether the lockfile was produced from the current [maven]/[opam] requests. */
    private static boolean sameRequests(Project p, Lockfile lock) {
        for (var e : p.maven.entrySet()) {
            String prefix = e.getKey() + ":";
            boolean found = lock.maven.stream().anyMatch(m -> m.coords().startsWith(prefix)
                    && m.coords().endsWith(":" + e.getValue()));
            if (!found) return false;
        }
        for (var e : p.opam.entrySet()) {
            boolean found = lock.opam.stream().anyMatch(o -> o.name().equals(e.getKey())
                    && (e.getValue().equals("*") || e.getValue().equals("latest") || o.version().equals(e.getValue())));
            if (!found) return false;
        }
        return lock.opam.size() == p.opam.size();
    }

    /** Test executables: the names in test/dune (name/names fields), built as test/NAME.bc. */
    static List<String> testTargets(Project p) throws IOException {
        Path dune = p.root.resolve("test/dune");
        List<String> out = new ArrayList<>();
        if (!Files.exists(dune)) return out;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\(names?\\s+([^)]*)\\)").matcher(Files.readString(dune));
        while (m.find()) {
            for (String n : m.group(1).trim().split("\\s+")) if (!n.isEmpty()) out.add("test/" + n + ".bc");
        }
        return out;
    }

    /**
     * Builds the bytecode targets only (main and tests): dune's @default would also build .exe
     * targets, which need a C toolchain and a native runtime.
     */
    static Deps build(Project p) throws IOException {
        Deps d = deps(p, false);
        Path stubClasses = JavaStubs.compile(p, d.jars);
        if (stubClasses != null) d = new Deps(d.lock, concat(List.of(stubClasses), d.jars));
        if (p.javaModule != null) JavaExport.prepare(p);
        boolean hasMain = definesExecutable(p.root.resolve(p.main));
        List<String> cmd = new ArrayList<>(List.of("dune", "build", "--root", "."));
        if (hasMain || (p.libraryName == null && p.javaClass == null)) cmd.add(p.main + ".bc");
        if (p.libraryName != null) cmd.add(p.libraryPath + "/" + p.libraryName + ".cma");
        if (p.javaClass != null) cmd.add(Library.exportsTarget());
        cmd.addAll(testTargets(p));
        Log.phase("dune");
        int st = Exec.inherit(p.root, Opam.exec(p.opamSwitch, cmd), Library.duneEnvironment(p));
        if (st != 0) throw new ToolException("build failed");
        Log.phase("dune done");
        if (!Files.exists(p.mainBytecode()) && (p.libraryName != null || p.javaClass != null)) {
            return recordStublibs(p, d); // a library project without a main program
        }
        if (!Files.exists(p.mainBytecode())) {
            throw new ToolException("main executable " + p.root.relativize(p.mainBytecode())
                    + " was not built: check project.main in ocamlj.toml and (modes byte) in its dune file");
        }
        if (JavaStubs.used(p)) JavaStubs.report(JavaStubs.missing(p, programs(p), stubClasses, d.jars));
        return recordStublibs(p, d);
    }

    /** Whether the dune file next to path defines an executable with path's base name. */
    static boolean definesExecutable(Path path) throws IOException {
        Path dune = path.getParent().resolve("dune");
        if (!Files.exists(dune)) return false;
        String text = Files.readString(dune);
        String name = path.getFileName().toString();
        return text.contains("(executable") && java.util.regex.Pattern.compile(
                "\\(names?\\s+[^)]*\\b" + java.util.regex.Pattern.quote(name) + "\\b").matcher(text).find();
    }

    /** The main program and the test programs. */
    static List<Path> programs(Project p) throws IOException {
        List<Path> out = new ArrayList<>();
        out.add(p.mainBytecode());
        for (String t : testTargets(p)) out.add(p.buildDir().resolve(t));
        return out;
    }

    private static <T> List<T> concat(List<T> a, List<T> b) {
        List<T> out = new ArrayList<>(a);
        out.addAll(b);
        return out;
    }

    /**
     * Records the C stub libraries the built programs need in ocamlj.lock, with checksums.
     * A library that changed behind the lockfile fails the build so
     * that `ocamlj deps --update` makes the change explicit.
     */
    private static Deps recordStublibs(Project p, Deps d) throws IOException {
        List<Path> programs = new ArrayList<>();
        programs.add(p.mainBytecode());
        for (String t : testTargets(p)) programs.add(p.buildDir().resolve(t));
        List<Lockfile.StublibEntry> entries = Stubs.entries(Stubs.collect(p, programs, d.lock, true));
        String platform = org.ocaml4j.core.Platform.id();
        if (entries.equals(d.lock.stublibsFor(platform))) return d;
        Lockfile updated = d.lock.withStublibsFor(platform, entries);
        updated.write(p.lockFile());
        if (!entries.isEmpty()) {
            Log.info("ocamlj.lock: " + entries.size() + " C stub librar" + (entries.size() == 1 ? "y" : "ies")
                    + " (" + String.join(", ", entries.stream().map(Lockfile.StublibEntry::name).toList()) + ")");
        }
        return new Deps(updated, d.jars);
    }

    /** The program compiled by ocamljc when that is the project's backend, else null (the .bc is interpreted). */
    static Compiled.Program compiledOrNull(Project p, Path bc) throws IOException {
        return p.backend.equals("compiled") ? Compiled.compile(p, bc) : null;
    }

    /** Runs a program built by dune with the project's backend: compiled by ocamljc, or interpreted. */
    static int execute(Project p, Path bc, List<Path> jars, String[] args) throws IOException {
        if (p.backend.equals("compiled")) return Compiled.run(p, Compiled.compile(p, bc), jars, args);
        return runProgram(p, bc, jars, args);
    }

    /** Runs a bytecode program on the runtime, with the Maven jars on the JVM's classpath. */
    static int runProgram(Project p, Path program, List<Path> jars, String[] args) {
        List<Path> cp = new ArrayList<>(Home.runtimeJars());
        cp.addAll(jars);
        List<String> cmd = new ArrayList<>(List.of(Home.java(), "-Xmx" + System.getProperty("ocamlj.heap", "4g"),
                "--add-exports=java.base/jdk.internal.vm=ALL-UNNAMED", "--add-exports=java.base/jdk.internal.access=ALL-UNNAMED",
                "--enable-native-access=ALL-UNNAMED", "--sun-misc-unsafe-memory-access=allow",
                "-cp", String.join(java.io.File.pathSeparator, cp.stream().map(Path::toString).toList()),
                "org.ocaml4j.launcher.Main", program.toString()));
        if (Boolean.getBoolean("ocamlj.profileInterop")) cmd.add(1, "-Docamlj.profileInterop=true");
        for (var e : JavaStubs.runtimeProperties(p).entrySet()) cmd.add(1, "-D" + e.getKey() + "=" + e.getValue());
        String fibers = System.getProperty("ocamlj.fibers");
        if (fibers != null) cmd.add(1, "-Docamlj.fibers=" + fibers);
        // [run] jvm-options, before the class path; an -Xmx there replaces the default heap
        if (p.jvmOptions.stream().anyMatch(o -> o.startsWith("-Xmx"))) cmd.removeIf(o -> o.startsWith("-Xmx"));
        int at = cmd.indexOf("-cp");
        cmd.addAll(at, p.jvmOptions);
        cmd.addAll(Arrays.asList(args));
        // C stub libraries of opam packages are found like ocamlrun finds them (M6).
        String stublibs = Opam.stublibs(p.opamSwitch).toString();
        String existing = System.getenv("CAML_LD_LIBRARY_PATH");
        String path = existing == null || existing.isEmpty() ? stublibs : stublibs + ":" + existing;
        return Exec.inherit(p.root, cmd, Map.of("CAML_LD_LIBRARY_PATH", path));
    }

    /**
     * `ocamlj repl` (M11): the OCaml toplevel running on ocaml4j. In a project, the project's
     * Maven jars are on the class path and the Jvm library is loaded, so Java classes can be used
     * interactively. The toplevel comes from OCAMLJ_TOOLCHAIN (scripts/build-jvm-toolchain.sh) or
     * the project's opam switch.
     */
    static int repl(Path cwd, String[] args) throws IOException {
        Project p;
        try {
            p = Project.find(cwd);
        } catch (ToolException e) {
            p = null;
        }
        String tc = System.getenv("OCAMLJ_TOOLCHAIN");
        Path toplevel = tc != null ? Path.of(tc, "libexec", "ocaml.byte")
                : Opam.switchPrefix(p != null ? p.opamSwitch : "ocamlj-" + Project.OCAML_VERSION).resolve("bin/ocaml");
        if (!Files.exists(toplevel)) throw new ToolException("no OCaml toplevel at " + toplevel);
        List<String> topArgs = new ArrayList<>();
        List<Path> jars = List.of();
        if (p != null) {
            Deps d = deps(p, false);
            jars = d.jars;
            String target = Generated.DIR + "/jvm/jvm.cma";
            if (Exec.inherit(p.root, Opam.exec(p.opamSwitch, List.of("dune", "build", "--root", ".", target))) == 0) {
                Path lib = p.buildDir().resolve(Generated.DIR).resolve("jvm");
                topArgs.addAll(List.of("-I", lib.resolve(".jvm.objs/byte").toString(), lib.resolve("jvm.cma").toString()));
            }
        } else {
            p = Project.bare(cwd);
        }
        topArgs.addAll(Arrays.asList(args));
        return runProgram(p, toplevel, jars, topArgs.toArray(String[]::new));
    }

    static int test(Project p) throws IOException {
        Deps d = build(p);
        Path testDir = p.buildDir().resolve("test");
        List<Path> tests = new ArrayList<>();
        if (Files.isDirectory(testDir)) {
            try (Stream<Path> s = Files.list(testDir)) {
                s.filter(f -> f.toString().endsWith(".bc")).sorted().forEach(tests::add);
            }
        }
        if (tests.isEmpty()) {
            Log.info("no test executables in test/ (expected executables with (modes byte))");
            return 0;
        }
        int failed = 0;
        for (Path t : tests) {
            int st = execute(p, t, d.jars, new String[0]);
            String name = t.getFileName().toString();
            if (st == 0) {
                Log.info("PASS " + name);
            } else {
                Log.info("FAIL " + name + " (exit " + st + ")");
                failed++;
            }
        }
        Log.info((tests.size() - failed) + "/" + tests.size() + " test programs passed");
        return failed == 0 ? 0 : 1;
    }
}
