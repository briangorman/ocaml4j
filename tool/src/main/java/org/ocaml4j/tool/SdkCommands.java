package org.ocaml4j.tool;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/** Shell-free entry points for the packaged JVM toolchain. */
public final class SdkCommands {
    private SdkCommands() {}

    public static void main(String[] args) throws IOException {
        try {
            System.exit(dispatch(List.of(args)));
        } catch (ToolException e) {
            System.err.println("ocaml4j: " + e.getMessage());
            System.exit(1);
        }
    }

    private static int dispatch(List<String> args) throws IOException {
        String command = args.isEmpty() ? "help" : args.getFirst();
        var rest = new ArrayList<>(args);
        if (!rest.isEmpty()) rest.removeFirst();
        return switch (command) {
            case "compile", "run" -> program(command, rest);
            case "lib", "install" -> {
                if (rest.size() > 1) throw new ToolException("usage: " + command + " [project-directory]");
                Path path = Path.of(rest.isEmpty() ? "." : rest.getFirst()).toAbsolutePath().normalize();
                yield Ocamlj.run(path, new String[]{command.equals("install") ? "deploy" : "lib"});
            }
            case "ocamlc" -> {
                rest.addAll(0, List.of("ocamlc", "-I", Home.root().resolve("ocaml-lib/_build").toString(), "jvm.cma"));
                yield Exec.inherit(null, bytecode(rest));
            }
            case "ocamlrun", "ocamldep", "ocamllex", "ocamlobjinfo", "ocaml" -> Exec.inherit(null, bytecode(args));
            case "help", "--help", "-h" -> {
                System.out.println("""
                        java -jar ocaml4j-sdk.jar compile FILE.ml ... [-o DIR]
                        java -jar ocaml4j-sdk.jar run FILE.ml ... [-- ARGS...]
                        java -jar ocaml4j-sdk.jar run DIR [-- ARGS...]
                        java -jar ocaml4j-sdk.jar lib [project-directory]
                        java -jar ocaml4j-sdk.jar install [project-directory]
                        java -jar ocaml4j-sdk.jar ocamlc FILE.ml -o FILE.byte
                        java -jar ocaml4j-sdk.jar ocamlrun FILE.byte [ARGS...]""");
                yield 0;
            }
            default -> throw new ToolException("unknown command " + command + " (try help)");
        };
    }

    private static List<String> javaCommand(List<Path> paths, String main) {
        String cp = paths.stream().map(Path::toString).collect(Collectors.joining(File.pathSeparator));
        return new ArrayList<>(List.of(Home.java(), "-Xmx4g", "--enable-native-access=ALL-UNNAMED",
                "--sun-misc-unsafe-memory-access=allow", "--add-exports=java.base/jdk.internal.vm=ALL-UNNAMED",
                "--add-exports=java.base/jdk.internal.access=ALL-UNNAMED", "-cp", cp, main));
    }

    static List<String> bytecode(List<String> args) {
        var cmd = javaCommand(Home.runtimeJars(), "org.ocaml4j.launcher.Main");
        String tool = args.getFirst();
        if (!tool.equals("ocamlrun")) cmd.add(Home.root().resolve("toolchain/libexec/" + tool + ".byte").toString());
        if (tool.equals("ocamlc")) {
            // Executed explicitly by the Java interpreter. No platform launcher or shell probe.
            cmd.add("-without-runtime");
            if (!args.contains("-use-prims"))
                cmd.addAll(List.of("-use-prims", Home.root().resolve("toolchain/primitives.txt").toString()));
        }
        cmd.addAll(args.subList(1, args.size()));
        return cmd;
    }

    static List<String> compiler(String... flags) {
        var paths = new ArrayList<>(Compiled.runtimeJars());
        paths.add(Compiled.stdlib().resolve("classes"));
        paths.add(Compiled.ocamljc());
        var cmd = javaCommand(paths, "Main");
        cmd.addAll(List.of(flags));
        return cmd;
    }

    private static int program(String command, List<String> args) throws IOException {
        if (args.isEmpty()) throw new ToolException("expected an OCaml source file or compiled directory");
        int split = args.indexOf("--");
        List<String> argv = split < 0 ? List.of() : List.copyOf(args.subList(split + 1, args.size()));
        if (split >= 0) args.subList(split, args.size()).clear();
        Path std = Compiled.stdlib();
        Path out = Path.of("target/ocaml4j");
        if (command.equals("run") && args.size() == 1 && Files.isDirectory(Path.of(args.getFirst()))) {
            out = Path.of(args.getFirst());
        } else {
            int index = args.indexOf("-o");
            if (index >= 0) {
                args.remove(index);
                if (index == args.size()) throw new ToolException("missing output directory after -o");
                out = Path.of(args.remove(index));
            }
            StringBuilder units = new StringBuilder(Files.readString(std.resolve("stdlib.units")).strip()
                    .replaceFirst(",Std_exit$", ""));
            int sources = 0;
            for (String arg : args) {
                if (!arg.endsWith(".ml")) continue;
                String name = Path.of(arg).getFileName().toString();
                if (name.length() <= 3) throw new ToolException("invalid OCaml source name");
                units.append(',').append(Character.toUpperCase(name.charAt(0))).append(name, 1, name.length() - 3);
                sources++;
            }
            if (sources == 0) throw new ToolException("expected at least one .ml source");
            Files.createDirectories(out.resolve("classes"));
            var cmd = compiler("-d", out.toString(), "-I", std.toString(), "-prims",
                    Home.root().resolve("backend/_build/prims.tsv").toString(), "-nostdlib", "-nocwd");
            cmd.addAll(args);
            cmd.addAll(List.of("-main", units + ",Std_exit"));
            int status = Exec.inherit(null, cmd);
            if (status != 0 || command.equals("compile")) return status;
        }
        var paths = new ArrayList<>(Compiled.runtimeJars());
        paths.add(std.resolve("classes"));
        paths.add(out.resolve("classes"));
        var run = javaCommand(paths, "Main");
        run.addAll(argv);
        return Exec.inherit(null, run);
    }
}
