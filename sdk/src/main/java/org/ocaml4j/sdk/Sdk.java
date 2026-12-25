package org.ocaml4j.sdk;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.jar.JarFile;

/** Entry point for the self-contained SDK. OCaml tools need real files on disk. */
public final class Sdk {
    private Sdk() {}

    public static void main(String[] args) throws Exception {
        Path jar = Path.of(Sdk.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        Path root = install(jar);
        String version = Files.readString(root.resolve("core/target/classes/META-INF/ocaml4j/version")).strip();
        Path tools = root.resolve("tool/target");
        String cp = tools.resolve("ocaml4j-tool-" + version + ".jar") + File.pathSeparator + tools.resolve("lib/*");
        var cmd = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin/java").toString(),
                "-Docamlj.home=" + root, "-Docamlj.sdk=true", "-Docamlj.portable=true",
                "-Duser.home=" + System.getProperty("user.home"), "-cp", cp, "org.ocaml4j.tool.SdkCommands"));
        cmd.addAll(List.of(args));
        ProcessBuilder process = new ProcessBuilder(cmd).inheritIO();
        process.environment().put("OCAMLLIB", root.resolve("toolchain/lib/ocaml").toString());
        System.exit(process.start().waitFor());
    }

    private static Path install(Path jar) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (var in = new DigestInputStream(Files.newInputStream(jar), digest)) {
            in.transferTo(OutputStream.nullOutputStream());
        }
        Path cache = Files.createDirectories(Path.of(System.getProperty("user.home"), ".cache", "ocaml4j", "sdk"));
        Path root = cache.resolve(HexFormat.of().formatHex(digest.digest()));
        if (Files.isRegularFile(root.resolve("SDK_VERSION"))) return root;
        Path temp = Files.createTempDirectory(cache, "install-");
        try (var archive = new JarFile(jar.toFile())) {
            for (var entry : archive.stream().filter(e -> e.getName().startsWith("sdk/") && !e.isDirectory()).toList()) {
                Path file = temp.resolve(entry.getName().substring(4)).normalize();
                if (!file.startsWith(temp)) throw new IOException("Invalid SDK path " + entry.getName());
                Files.createDirectories(file.getParent());
                try (var input = archive.getInputStream(entry)) {
                    Files.copy(input, file);
                }
            }
            if (!Files.isRegularFile(temp.resolve("SDK_VERSION"))) throw new IOException("Missing SDK payload");
            try {
                Files.move(temp, root, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException race) {
                if (!Files.isRegularFile(root.resolve("SDK_VERSION"))) throw race;
            }
        } finally {
            if (Files.exists(temp)) {
                try (var files = Files.walk(temp)) {
                    for (Path p : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(p);
                }
            }
        }
        return root;
    }
}
