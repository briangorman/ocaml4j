package org.ocaml4j.ocaml4j;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;

import org.ocaml4j.core.BigArray;
import org.ocaml4j.core.Custom;
import org.ocaml4j.core.MlError;
import org.ocaml4j.core.MlString;
import org.ocaml4j.core.Primitive;
import org.ocaml4j.core.Values;

/**
 * The C primitives of the opam package sha (Sha1, Sha256, Sha512), over java.security.MessageDigest,
 * for c-libs = "java".
 * A context is a custom block wrapping a MessageDigest; a digest is a custom block of its bytes.
 */
public final class ShaStubs {
    private ShaStubs() {}

    static final class Ctx extends Custom {
        final MessageDigest md;

        Ctx(MessageDigest md) {
            this.md = md;
        }

        @Override
        public String identifier() {
            return "_sha_ctx";
        }
    }

    static final class Digest extends Custom {
        final byte[] bytes;

        Digest(byte[] bytes) {
            this.bytes = bytes;
        }

        @Override
        public String identifier() {
            return "_sha_digest";
        }

        @Override
        public int compareTo(Custom other, boolean total) {
            return Integer.signum(Arrays.compareUnsigned(bytes, ((Digest) other).bytes));
        }

        @Override
        public long hash() {
            return Arrays.hashCode(bytes) & 0xFFFFFFFFL;
        }
    }

    private static MessageDigest md(String alg) {
        try {
            return MessageDigest.getInstance(alg);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Object init(String alg) {
        return new Ctx(md(alg));
    }

    private static Object update(Object ctx, Object s, Object ofs, Object len) {
        ((Ctx) ctx).md.update(((MlString) s).bytes, (int) (long) (Long) ofs, (int) (long) (Long) len);
        return Values.UNIT;
    }

    private static Object updateBigarray(Object ctx, Object buf) {
        ByteBuffer data = ((BigArray) buf).data.duplicate();
        data.position(0);
        data.limit((int) ((BigArray) buf).numElements());
        ((Ctx) ctx).md.update(data);
        return Values.UNIT;
    }

    private static Object finalizeCtx(Object ctx) {
        return new Digest(((Ctx) ctx).md.digest());
    }

    private static Object copy(Object ctx) {
        try {
            return new Ctx((MessageDigest) ((Ctx) ctx).md.clone());
        } catch (CloneNotSupportedException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Object toBin(Object d) {
        return new MlString(((Digest) d).bytes.clone());
    }

    private static Object toHex(Object d) {
        return MlString.of(HexFormat.of().formatHex(((Digest) d).bytes));
    }

    private static Object ofBin(Object b, int size) {
        return new Digest(Arrays.copyOf(((MlString) b).bytes, size));
    }

    private static Object ofHex(Object h, int size) {
        String s = ((MlString) h).toJavaString();
        if (s.length() != 2 * size) throw MlError.invalidArgument("of_hex: bad length");
        try {
            return new Digest(HexFormat.of().parseHex(s));
        } catch (IllegalArgumentException e) {
            throw MlError.invalidArgument("of_hex: bad hexadecimal digit");
        }
    }

    private static Object file(String alg, Object name) {
        MessageDigest m = md(alg);
        try (InputStream in = Files.newInputStream(Path.of(((MlString) name).toJavaString()))) {
            byte[] buf = new byte[65536];
            for (int n; (n = in.read(buf)) > 0; ) m.update(buf, 0, n);
        } catch (IOException e) {
            throw MlError.failure("file error");
        }
        return new Digest(m.digest());
    }

    private static Object equal(Object a, Object b) {
        return Values.bool(Arrays.equals(((Digest) a).bytes, ((Digest) b).bytes));
    }

    // Sha1
    @Primitive("stub_sha1_init") public static Object sha1Init(Object u) { return init("SHA-1"); }
    @Primitive("stub_sha1_update") public static Object sha1Update(Object c, Object s, Object o, Object l) { return update(c, s, o, l); }
    @Primitive("stub_sha1_update_bigarray") public static Object sha1UpdateBa(Object c, Object b) { return updateBigarray(c, b); }
    @Primitive("stub_sha1_finalize") public static Object sha1Finalize(Object c) { return finalizeCtx(c); }
    @Primitive("stub_sha1_copy") public static Object sha1Copy(Object c) { return copy(c); }
    @Primitive("stub_sha1_to_bin") public static Object sha1ToBin(Object d) { return toBin(d); }
    @Primitive("stub_sha1_to_hex") public static Object sha1ToHex(Object d) { return toHex(d); }
    @Primitive("stub_sha1_of_bin") public static Object sha1OfBin(Object b) { return ofBin(b, 20); }
    @Primitive("stub_sha1_of_hex") public static Object sha1OfHex(Object h) { return ofHex(h, 20); }
    @Primitive("stub_sha1_file") public static Object sha1File(Object n) { return file("SHA-1", n); }
    @Primitive("stub_sha1_equal") public static Object sha1Equal(Object a, Object b) { return equal(a, b); }

    // Sha256
    @Primitive("stub_sha256_init") public static Object sha256Init(Object u) { return init("SHA-256"); }
    @Primitive("stub_sha256_update") public static Object sha256Update(Object c, Object s, Object o, Object l) { return update(c, s, o, l); }
    @Primitive("stub_sha256_update_bigarray") public static Object sha256UpdateBa(Object c, Object b) { return updateBigarray(c, b); }
    @Primitive("stub_sha256_finalize") public static Object sha256Finalize(Object c) { return finalizeCtx(c); }
    @Primitive("stub_sha256_copy") public static Object sha256Copy(Object c) { return copy(c); }
    @Primitive("stub_sha256_to_bin") public static Object sha256ToBin(Object d) { return toBin(d); }
    @Primitive("stub_sha256_to_hex") public static Object sha256ToHex(Object d) { return toHex(d); }
    @Primitive("stub_sha256_of_bin") public static Object sha256OfBin(Object b) { return ofBin(b, 32); }
    @Primitive("stub_sha256_of_hex") public static Object sha256OfHex(Object h) { return ofHex(h, 32); }
    @Primitive("stub_sha256_file") public static Object sha256File(Object n) { return file("SHA-256", n); }
    @Primitive("stub_sha256_equal") public static Object sha256Equal(Object a, Object b) { return equal(a, b); }

    // Sha512
    @Primitive("stub_sha512_init") public static Object sha512Init(Object u) { return init("SHA-512"); }
    @Primitive("stub_sha512_update") public static Object sha512Update(Object c, Object s, Object o, Object l) { return update(c, s, o, l); }
    @Primitive("stub_sha512_update_bigarray") public static Object sha512UpdateBa(Object c, Object b) { return updateBigarray(c, b); }
    @Primitive("stub_sha512_finalize") public static Object sha512Finalize(Object c) { return finalizeCtx(c); }
    @Primitive("stub_sha512_copy") public static Object sha512Copy(Object c) { return copy(c); }
    @Primitive("stub_sha512_to_bin") public static Object sha512ToBin(Object d) { return toBin(d); }
    @Primitive("stub_sha512_to_hex") public static Object sha512ToHex(Object d) { return toHex(d); }
    @Primitive("stub_sha512_of_bin") public static Object sha512OfBin(Object b) { return ofBin(b, 64); }
    @Primitive("stub_sha512_of_hex") public static Object sha512OfHex(Object h) { return ofHex(h, 64); }
    @Primitive("stub_sha512_file") public static Object sha512File(Object n) { return file("SHA-512", n); }
    @Primitive("stub_sha512_equal") public static Object sha512Equal(Object a, Object b) { return equal(a, b); }
}
