package org.ocaml4j.tool;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import org.tomlj.Toml;
import org.tomlj.TomlParseResult;
import org.tomlj.TomlTable;

/** A project described by ocamlj.toml. */
public final class Project {
    public static final String FILE = "ocamlj.toml";
    public static final String OCAML_VERSION = "5.5.2";

    public final Path root;
    public final String group;
    public final String artifact;
    public final String version;
    /** The main executable, as a dune path without extension (e.g. "src/main"). */
    public final String main;
    public final Map<String, String> maven;
    public final Map<String, String> opam;
    public final String opamSwitch;
    final Toolchain toolchain;
    public final String cLibs;
    /** [build] backend: "compiled" (ocamljc) or "interpreter" (the .bc on Truffle). */
    public String backend = "compiled";
    /** Per-opam-package override of build.c-libs ([c-libs] table), e.g. zarith = "java". */
    public final Map<String, String> cLibsOverrides;
    public final org.ocaml4j.tool.bindgen.Bindgen.Config bindgen;
    /** [library]: a dune library published by `ocamlj lib` for other OCaml projects (M10), or null. */
    public String libraryName;
    boolean directLibrary;
    public String libraryPath = "src";
    /** [java]: the Java facade class and the OCaml functions it exports (M10), or null. */
    public String javaClass;
    /** [java] module: the OCaml module exported with a typed facade (JavaExport), or null. */
    public String javaModule;
    public final Map<String, Export> javaExports = new LinkedHashMap<>();
    /** [run] jvm-options: options for the JVM that `ocamlj run` and `ocamlj test` start. */
    public java.util.List<String> jvmOptions = java.util.List.of();

    /** An exported OCaml function: its OCaml path and type (int, float, string, bool, unit, Jvm.obj). */
    public record Export(String ocaml, String type) {}

    /** A directory that is not an ocamlj project (ocamlj repl outside a project). */
    static Project bare(Path dir) {
        return bare(dir, System.getenv("OCAMLJ_OPAM_SWITCH"));
    }

    /** A directory that is not a project, with packages from this opam switch (ocamlj compiled). */
    static Project bare(Path dir, String opamSwitch) {
        return new Project(dir, "local", "repl", "0", "src/main", new LinkedHashMap<>(), new LinkedHashMap<>(),
                opamSwitch, "native",
                new org.ocaml4j.tool.bindgen.Bindgen.Config(java.util.List.of(), java.util.List.of(), false,
                        new java.util.TreeSet<>()));
    }

    private Project(Path root, String group, String artifact, String version, String main,
                    Map<String, String> maven, Map<String, String> opam, String opamSwitch, String cLibs,
                    org.ocaml4j.tool.bindgen.Bindgen.Config bindgen) {
        this.root = root;
        this.group = group;
        this.artifact = artifact;
        this.version = version;
        this.main = main;
        this.maven = maven;
        this.opam = opam;
        this.opamSwitch = opamSwitch != null ? opamSwitch : "ocamlj-" + OCAML_VERSION;
        this.toolchain = new Toolchain(opamSwitch);
        this.cLibs = cLibs;
        this.cLibsOverrides = new LinkedHashMap<>();
        this.bindgen = bindgen;
    }

    /** Finds ocamlj.toml in dir or a parent directory. */
    public static Project find(Path dir) throws IOException {
        for (Path d = dir.toAbsolutePath(); d != null; d = d.getParent()) {
            if (Files.exists(d.resolve(FILE))) return load(d);
        }
        throw new ToolException("no " + FILE + " in " + dir.toAbsolutePath() + " or its parents (run 'ocamlj new NAME')");
    }

    public static Project load(Path root) throws IOException {
        TomlParseResult toml = Toml.parse(root.resolve(FILE));
        if (toml.hasErrors()) {
            throw new ToolException(FILE + ": " + toml.errors().get(0).toString());
        }
        String name = require(toml, "project.name");
        int slash = name.indexOf('/');
        String group = slash < 0 ? "local" : name.substring(0, slash);
        String artifact = slash < 0 ? name : name.substring(slash + 1);
        String version = toml.getString("project.version", () -> "0.1.0");
        String main = toml.getString("project.main", () -> "src/main");
        String sw = toml.getString("build.opam-switch");
        // OCAMLJ_OPAM_SWITCH overrides it (CI, or building with another switch)
        String envSwitch = System.getenv("OCAMLJ_OPAM_SWITCH");
        if (envSwitch != null && !envSwitch.isBlank()) sw = envSwitch;
        String cLibs = toml.getString("build.c-libs", () -> "native");
        checkCLibs("build.c-libs", cLibs);
        var bindgen = new org.ocaml4j.tool.bindgen.Bindgen.Config(strings(toml, "bindgen.classes"),
                strings(toml, "bindgen.packages"), toml.getBoolean("bindgen.scan", () -> true),
                new java.util.TreeSet<>(strings(toml, "bindgen.nullable")));
        Project p = new Project(root, group, artifact, version, main, table(toml, "maven"), table(toml, "opam"), sw, cLibs,
                bindgen);
        p.backend = toml.getString("build.backend", () -> "compiled");
        String envBackend = System.getenv("OCAMLJ_BACKEND"); // overrides it (tests, comparisons)
        if (envBackend != null && !envBackend.isBlank()) p.backend = envBackend;
        if (!p.backend.equals("compiled") && !p.backend.equals("interpreter")) {
            throw new ToolException(FILE + ": build.backend is \"compiled\" or \"interpreter\", not \"" + p.backend + "\"");
        }
        p.libraryName = toml.getString("library.name");
        p.libraryPath = toml.getString("library.path", () -> "src");
        p.directLibrary = p.libraryName != null && !Files.exists(root.resolve("dune-project"))
                && !Files.exists(root.resolve("dune")) && !Files.exists(root.resolve(p.libraryPath).resolve("dune"));
        p.javaClass = toml.getString("java.class");
        p.javaModule = toml.getString("java.module");
        TomlTable exports = toml.getTable("java.exports");
        if (exports != null) {
            for (String k : exports.keySet()) {
                TomlTable e = exports.getTable(java.util.List.of(k));
                if (e == null || e.getString("ocaml") == null || e.getString("type") == null) {
                    throw new ToolException(FILE + ": java.exports." + k + " needs ocaml = \"Module.fn\" and type = \"int -> int\"");
                }
                p.javaExports.put(k, new Export(e.getString("ocaml"), e.getString("type")));
            }
        }
        if (p.javaClass != null && p.javaExports.isEmpty() && p.javaModule == null) {
            throw new ToolException(FILE + ": [java] needs module = \"M\" (a typed facade for an OCaml module) or [java.exports]");
        }
        if (p.javaModule != null && !p.javaExports.isEmpty()) {
            throw new ToolException(FILE + ": [java] takes module or [java.exports], not both");
        }
        if (p.javaModule != null && p.javaClass == null) throw new ToolException(FILE + ": [java] module needs class = \"...\"");
        p.jvmOptions = strings(toml, "run.jvm-options");
        for (var e : table(toml, "c-libs").entrySet()) {
            checkCLibs("c-libs." + e.getKey(), e.getValue());
            p.cLibsOverrides.put(e.getKey(), e.getValue());
        }
        return p;
    }

    private static void checkCLibs(String key, String v) {
        if (v.equals("native") || v.equals("java")) return;
        throw new ToolException(FILE + ": " + key + " must be \"native\" or \"java\", not \"" + v + "\"");
    }

    private static String require(TomlParseResult toml, String key) {
        String v = toml.getString(key);
        if (v == null) throw new ToolException(FILE + ": missing " + key);
        return v;
    }

    private static java.util.List<String> strings(TomlParseResult toml, String key) {
        var a = toml.getArray(key);
        java.util.List<String> out = new java.util.ArrayList<>();
        for (int i = 0; a != null && i < a.size(); i++) out.add(a.getString(i));
        return out;
    }

    private static Map<String, String> table(TomlParseResult toml, String name) {
        Map<String, String> out = new LinkedHashMap<>();
        TomlTable t = toml.getTable(name);
        if (t == null) return out;
        for (String key : t.keySet()) {
            Object v = t.get(java.util.List.of(key));
            out.put(key, String.valueOf(v));
        }
        return out;
    }

    public Path buildDir() {
        return directLibrary ? targetDir().resolve("ocaml4j-direct") : root.resolve("_build/default");
    }

    public Path mainBytecode() {
        return buildDir().resolve(main + ".bc");
    }

    public Path generatedDir() {
        return root.resolve("_ocamlj");
    }

    public Path targetDir() {
        return root.resolve("target");
    }

    public Path lockFile() {
        return root.resolve("ocamlj.lock");
    }
}
