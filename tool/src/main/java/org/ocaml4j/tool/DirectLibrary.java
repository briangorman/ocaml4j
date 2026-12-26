package org.ocaml4j.tool;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** A flat, unwrapped library. ocamldep supplies source order, ocamlc writes the
 * archive, interfaces and typed trees consumed by Library and Compiled. */
final class DirectLibrary {
    private DirectLibrary() {}

    static void build(Project p, List<Library.Dependency> libraries) throws IOException {
        if (!p.libraryName.matches("[A-Za-z][A-Za-z0-9_]*")) {
            throw new ToolException("Invalid direct library name: " + p.libraryName);
        }
        Path src = p.root.resolve(p.libraryPath);
        if (!Files.isDirectory(src)) throw new ToolException("Missing library source directory: " + src);
        Path build = p.buildDir();
        if (src.normalize().startsWith(build.normalize())) throw new ToolException("Library sources cannot be inside " + build);
        if (Files.exists(build)) Library.deleteTree(build);
        Path modules = Files.createDirectories(build.resolve("modules"));
        Path support = Files.createDirectories(build.resolve("support"));
        Path generated = p.root.resolve(Generated.DIR);
        List<String> includes = new ArrayList<>(List.of("-I", support.toString()));
        List<String> archives = new ArrayList<>();
        Map<String, Path> owners = new HashMap<>();
        for (Library.Dependency dep : ordered(p, libraries)) {
            includes.addAll(List.of("-I", dep.dir().toString()));
            archives.add(dep.dir().resolve(dep.name() + ".cma").toString());
            checkUnits(owners, dep.dir(), ".cmi");
        }

        if (p.javaClass != null) {
            copySources(generated.resolve("jvm"), support);
            copySources(generated.resolve("bindings"), support);
            checkUnits(owners, support, ".ml");
            archive(p, support, List.of(), support.resolve("support.cma"));
        }
        copySources(src, modules);
        checkUnits(owners, modules, ".ml");
        checkUnits(owners, modules, ".mli");
        Path library = build.resolve(p.libraryName + ".cma");
        List<String> objects = archive(p, modules, includes, library);
        if (p.javaClass == null) return;

        if (p.javaModule != null) JavaExport.prepare(p, includes);
        Path main = build.resolve(Library.exportsTarget());
        Path dir = Files.createDirectories(main.getParent());
        String source = Library.EXPORTS_MAIN + ".ml";
        Files.copy(generated.resolve(Library.EXPORTS_DIR).resolve(source), dir.resolve(source));
        List<String> link = new ArrayList<>(List.of("ocamlc", "-bin-annot", "-I", modules.toString(),
                "-use-prims", generated.resolve("primitives.txt").toString()));
        link.addAll(includes);
        link.add("support.cma");
        link.addAll(archives);
        // Preserve local module initializers without forcing every member of stdlib.cma
        // and every transitive dependency into the Java facade.
        link.addAll(objects);
        link.addAll(List.of(source, "-o", main.toString()));
        Exec.check(dir, p.toolchain.exec(link), "linking Java exports");
    }

    private static List<Library.Dependency> ordered(Project p, List<Library.Dependency> libraries) {
        if (libraries.isEmpty()) return List.of();
        Map<String, Library.Dependency> available = new HashMap<>();
        for (var dep : libraries) {
            if (dep.name().equals(p.libraryName)) throw new ToolException("Duplicate OCaml library " + dep.name()
                    + " in the project and its dependencies");
            available.put(dep.name(), dep);
        }
        // The bundled OCaml distribution provides these archives outside stdlib.cma.
        Path ocaml = p.toolchain.lib().resolve("ocaml");
        for (String name : List.of("unix", "str", "threads", "runtime_events", "dynlink")) {
            Path dir = ocaml.resolve(name);
            if (Files.isRegularFile(dir.resolve(name + ".cma"))) {
                available.putIfAbsent(name, new Library.Dependency(name, dir,
                        name.equals("threads") ? List.of("unix") : List.of(), false));
            }
        }
        Set<Library.Dependency> result = new LinkedHashSet<>();
        Set<String> visiting = new LinkedHashSet<>();
        for (var dep : libraries) visit(dep, available, visiting, result);
        return List.copyOf(result);
    }

    private static void visit(Library.Dependency dep, Map<String, Library.Dependency> available,
                              Set<String> visiting, Set<Library.Dependency> result) {
        if (result.contains(dep)) return;
        if (!visiting.add(dep.name())) throw new ToolException("OCaml library dependency cycle: "
                + String.join(" -> ", visiting) + " -> " + dep.name());
        for (String name : dep.requires()) {
            if (name.equals("stdlib")) continue;
            var required = available.get(name);
            if (required == null) throw new ToolException("OCaml library " + dep.name() + " requires " + name
                    + ". Add its Maven dependency or use a Dune project with the required package.");
            visit(required, available, visiting, result);
        }
        visiting.remove(dep.name());
        result.add(dep);
    }

    /** Unwrapped libraries share the compiler's module namespace. */
    private static void checkUnits(Map<String, Path> owners, Path dir, String suffix) throws IOException {
        try (var files = Files.list(dir)) {
            for (Path file : files.sorted().toList()) {
                String name = file.getFileName().toString();
                if (name.length() <= suffix.length() || !name.endsWith(suffix)) continue;
                if (suffix.equals(".mli") && Files.exists(dir.resolve(name.substring(0, name.length() - 1)))) continue;
                String unit = Character.toUpperCase(name.charAt(0)) + name.substring(1, name.length() - suffix.length());
                Path previous = owners.putIfAbsent(unit, file);
                if (previous != null) throw new ToolException("Duplicate OCaml module " + unit + " in "
                        + previous + " and " + file);
            }
        }
    }

    private static void copySources(Path from, Path to) throws IOException {
        try (var files = Files.list(from)) {
            for (Path path : files.filter(Files::isRegularFile).toList()) {
                String name = path.getFileName().toString();
                if (!name.endsWith(".ml") && !name.endsWith(".mli")) continue;
                if (!name.matches("[a-zA-Z][a-zA-Z0-9_']*\\.mli?")) {
                    throw new ToolException("Invalid OCaml source name: " + name);
                }
                Files.copy(path, to.resolve(name));
            }
        }
    }

    private static List<String> archive(Project p, Path dir, List<String> includes, Path archive) throws IOException {
        List<String> dep = new ArrayList<>(List.of("ocamldep", "-sort"));
        try (var files = Files.list(dir)) {
            files.map(f -> f.getFileName().toString()).sorted().forEach(dep::add);
        }
        if (dep.stream().noneMatch(s -> s.endsWith(".ml"))) {
            throw new ToolException("No .ml files in " + p.libraryPath);
        }
        String order = Exec.check(dir, p.toolchain.exec(dep), "ordering OCaml sources");
        List<String> sources = List.of(order.strip().split("\\s+"));
        if (sources.size() != dep.size() - 2 || !sources.containsAll(dep.subList(2, dep.size()))) {
            throw new ToolException("Unexpected ocamldep output: " + order);
        }
        List<String> compile = new ArrayList<>(List.of("ocamlc", "-bin-annot", "-c"));
        compile.addAll(includes);
        compile.addAll(sources);
        Exec.check(dir, p.toolchain.exec(compile), "compiling " + archive.getFileName());
        List<String> objects = new ArrayList<>();
        for (String file : sources) {
            if (file.endsWith(".ml")) objects.add(dir.resolve(file.substring(0, file.length() - 3) + ".cmo").toString());
        }
        List<String> link = new ArrayList<>(List.of("ocamlc", "-a", "-o", archive.toString()));
        link.addAll(objects);
        Exec.check(dir, p.toolchain.exec(link), "archiving " + archive.getFileName());
        return objects;
    }
}
