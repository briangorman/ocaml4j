package org.ocaml4j.core.compiled;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import javax.tools.ToolProvider;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CodeTableTest {
    @TempDir
    Path work;

    @Test
    void fingerprintIncludesTheMethodBodyInTheEnclosingUnit() throws Exception {
        Path original = compile("original", 7);
        Path changed = compile("changed", -5);
        byte[] saved = readFingerprint(original);
        assertArrayEquals(saved, readFingerprint(original));
        assertFalse(Arrays.equals(saved, readFingerprint(changed)));
    }

    private Path compile(String name, int offset) throws Exception {
        Path dir = Files.createDirectory(work.resolve(name));
        Path source = dir.resolve("ClosureUnit.java");
        Files.writeString(source, """
                import org.ocaml4j.core.compiled.Clo;
                import org.ocaml4j.core.compiled.Code;
                public class ClosureUnit {
                    public static final Code CODE = new Code(1) {
                        @Override public Object call1(Object a, Clo ignored) {
                            return apply((Long) a);
                        }
                    };
                    private static long apply(long a) { return a + (%dL); }
                }
                """.formatted(offset));
        String classpath = Path.of(Code.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null,
                "-classpath", classpath, "-d", dir.toString(), source.toString()));
        return dir;
    }

    private static byte[] readFingerprint(Path unit) throws Exception {
        try (var loader = new URLClassLoader(new URL[]{unit.toUri().toURL()}, Code.class.getClassLoader())) {
            Code code = (Code) loader.loadClass("ClosureUnit").getField("CODE").get(null);
            return CodeTable.digest(code);
        }
    }
}
