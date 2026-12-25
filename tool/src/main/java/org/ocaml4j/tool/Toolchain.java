package org.ocaml4j.tool;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** The OCaml tools and libraries used together for one build. */
final class Toolchain {
    private final Path bundled;
    private final String sw;
    private record Package(String version, String license) {}
    private final Map<String, Package> packages = new HashMap<>();

    Toolchain(String requestedSwitch) {
        String override = System.getenv("OCAMLJ_TOOLCHAIN");
        String home = System.getProperty("ocamlj.home");
        if (override != null && !override.isBlank()) {
            bundled = Path.of(override).toAbsolutePath();
        } else if (requestedSwitch == null && home != null && Files.isRegularFile(Path.of(home, "SDK_VERSION"))) {
            bundled = Path.of(home, "toolchain");
        } else {
            bundled = null;
        }
        sw = bundled == null ? requestedSwitch : null;
        if (bundled != null && Files.isRegularFile(bundled.resolve("packages.txt"))) {
            try {
                for (String line : Files.readAllLines(bundled.resolve("packages.txt"))) {
                    String[] fields = line.split("[|]", 3);
                    if (fields.length != 3) throw new ToolException("Invalid toolchain package metadata: " + line);
                    String license = fields[2].replace("\"", "").strip();
                    packages.put(fields[0], new Package(fields[1], license.isBlank() ? "unknown" : license));
                }
            } catch (IOException e) {
                throw new ToolException("Cannot read toolchain package metadata", e);
            }
        }
    }

    boolean usesOpam() { return sw != null; }
    boolean bundled() { return bundled != null; }

    String license(String name) {
        if (usesOpam()) return Opam.license(sw, name);
        Package pkg = packages.get(name);
        return pkg == null ? "unknown" : pkg.license();
    }

    Path prefix() {
        if (bundled != null) return bundled;
        if (usesOpam()) return Opam.switchPrefix(sw);
        // Source checkout with an OCaml installation already on PATH.
        return Path.of(Exec.check(null, List.of("ocamlc", "-where"), "locating OCaml").strip())
                .getParent().getParent();
    }

    Path lib() { return prefix().resolve("lib"); }
    Path stublibs() { return bundled() ? bundled.resolve("stublibs") : lib().resolve("stublibs"); }
    Path toplevel() { return prefix().resolve(bundled() ? "libexec/ocaml.byte" : "bin/ocaml"); }

    List<String> exec(List<String> command) {
        if (usesOpam()) return Opam.exec(sw, command);
        if (!bundled()) return command;
        if (command.getFirst().equals("dune") && !Files.isExecutable(bundled.resolve("bin/dune"))) {
            throw new ToolException("This project requires Dune. Use the full SDK or build a flat [library] without Dune files.");
        }
        if (Boolean.getBoolean("ocamlj.portable") && bundled.equals(Home.root().resolve("toolchain"))) {
            return SdkCommands.bytecode(command);
        }
        List<String> result = new ArrayList<>(command);
        result.set(0, bundled.resolve("bin").resolve(command.getFirst()).toString());
        return result;
    }

    Map<String, String> duneEnvironment(Path findlib) {
        if (bundled()) return Map.of("OCAMLJ", Home.root().resolve("bin/ocamlj").toString(),
                "OCAMLJ_PPX", Home.root().resolve("ocaml-lib/_build/ocamlj_ppx.bc").toString(),
                "OCAMLJ_FINDLIB", Files.isDirectory(findlib) ? findlib.toString() : "");
        if (!Files.isDirectory(findlib)) return Map.of();
        return Map.of("OCAMLPATH", findlib + java.io.File.pathSeparator + lib());
    }

    private static boolean matches(String wanted, String installed) {
        return installed != null && (wanted.equals("*") || wanted.equals("latest") || wanted.equals(installed));
    }

    Map<String, String> installed(Map<String, String> wanted) {
        if (!usesOpam()) {
            Map<String, String> found = new HashMap<>();
            for (var request : wanted.entrySet()) {
                Package pkg = packages.get(request.getKey());
                if (pkg == null || !matches(request.getValue(), pkg.version())) {
                    throw new ToolException("Missing OCaml package " + request.getKey() + " " + request.getValue()
                            + ". Select an opam switch with OCAMLJ_OPAM_SWITCH or [build] opam-switch.");
                }
                found.put(request.getKey(), pkg.version());
            }
            return found;
        }
        Opam.ensureSwitch(sw);
        Map<String, String> installed = Opam.installed(sw);
        boolean need = !installed.containsKey("dune");
        for (var e : wanted.entrySet()) {
            if (!matches(e.getValue(), installed.get(e.getKey()))) need = true;
        }
        if (!need) return installed;
        Opam.install(sw, wanted);
        return Opam.installed(sw);
    }
}
