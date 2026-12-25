package org.ocaml4j.tool;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** A flat, unwrapped library. ocamldep supplies source order, ocamlc writes the
 * archive, interfaces and typed trees consumed by Library and Compiled. */
final class DirectLibrary {
    private DirectLibrary() {}

    static void build(Project p) throws IOException {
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
        List<String> includes = List.of("-I", support.toString());

        if (p.javaClass != null) {
            copySources(generated.resolve("jvm"), support);
            copySources(generated.resolve("bindings"), support);
            archive(p, support, List.of(), support.resolve("support.cma"));
        }
        copySources(src, modules);
        Path library = build.resolve(p.libraryName + ".cma");
        archive(p, modules, includes, library);
        if (p.javaClass == null) return;

        if (p.javaModule != null) JavaExport.prepare(p);
        Path main = build.resolve(Library.exportsTarget());
        Path dir = Files.createDirectories(main.getParent());
        String source = Library.EXPORTS_MAIN + ".ml";
        Files.copy(generated.resolve(Library.EXPORTS_DIR).resolve(source), dir.resolve(source));
        Exec.check(dir, p.toolchain.exec(List.of("ocamlc", "-bin-annot", "-I", support.toString(),
                "-I", modules.toString(), "-use-prims", generated.resolve("primitives.txt").toString(),
                "-linkall", "support.cma", library.toString(), source, "-o", main.toString())),
                "linking Java exports");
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

    private static void archive(Project p, Path dir, List<String> includes, Path archive) throws IOException {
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
        List<String> link = new ArrayList<>(List.of("ocamlc", "-a", "-o", archive.toString()));
        for (String file : sources) {
            if (file.endsWith(".ml")) link.add(file.substring(0, file.length() - 3) + ".cmo");
        }
        Exec.check(dir, p.toolchain.exec(link), "archiving " + archive.getFileName());
    }
}
