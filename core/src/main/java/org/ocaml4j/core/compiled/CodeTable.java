package org.ocaml4j.core.compiled;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The compiled program's functions, for Marshal.Closures. Where ocamlopt writes a code pointer
 * as an offset into the program's code plus the code's digest, compiled code writes offset 0
 * and a fingerprint of the function's class name and class bytes. Javac's generated Code
 * classes usually delegate to the enclosing unit, so the enclosing class's bytes also contribute.
 * Every Code registers itself as its unit is initialized. Shared partial-application code has
 * one entry per arity. The previous name-only fingerprints do not identify a build.
 */
public final class CodeTable {
    private static final List<Code> all = new ArrayList<>();
    private static Map<String, Code> byDigest;
    private static int indexed;

    private CodeTable() {}

    static synchronized void register(Code c) {
        all.add(c);
    }

    private static MessageDigest md5() {
        try {
            return MessageDigest.getInstance("MD5");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static final ClassValue<byte[]> CLASS_DIGEST = new ClassValue<>() {
        @Override
        protected byte[] computeValue(Class<?> type) {
            var digest = md5();
            String resource = "/" + type.getName().replace('.', '/') + ".class";
            try (var in = type.getResourceAsStream(resource)) {
                if (in == null) throw new IllegalStateException("compiled code has no resource " + resource);
                in.transferTo(new DigestOutputStream(OutputStream.nullOutputStream(), digest));
                return digest.digest();
            } catch (IOException e) {
                throw new UncheckedIOException("cannot fingerprint compiled code " + resource, e);
            }
        }
    };

    /** The 16-byte digest written for c's code pointer. */
    public static byte[] digest(Code c) {
        Class<?> type = c.getClass();
        String name = type.getName();
        // A partial application's code is shared by arity (Pap.of), not registered.
        if (c instanceof Pap) name += "/" + c.arity;
        var digest = md5();
        digest.update(name.getBytes(StandardCharsets.UTF_8));
        digest.update(CLASS_DIGEST.get(type));
        Class<?> host = type.getNestHost();
        if (host != type) digest.update(CLASS_DIGEST.get(host));
        return digest.digest();
    }

    /** The function whose digest is d, or null. */
    public static synchronized Code find(byte[] d) {
        if (byDigest == null) {
            byDigest = new HashMap<>();
            for (int i = 1; i < 16; i++) byDigest.put(Arrays.toString(digest(Pap.of(i))), Pap.of(i));
        }
        for (; indexed < all.size(); indexed++) {
            Code c = all.get(indexed);
            byDigest.put(Arrays.toString(digest(c)), c);
        }
        return byDigest.get(Arrays.toString(d));
    }
}
