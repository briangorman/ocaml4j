package org.ocaml4j.core.prims;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

import org.ocaml4j.core.Abstract;
import org.ocaml4j.core.Io;
import org.ocaml4j.core.MlError;
import org.ocaml4j.core.MlString;
import org.ocaml4j.core.Primitive;
import org.ocaml4j.core.Values;

/** Digest primitives: MD5 (runtime/md5.c) and BLAKE2b (runtime/blake2.c, RFC 7693). */
public final class DigestPrims {
    private DigestPrims() {}

    static MessageDigest md5() {
        try {
            return MessageDigest.getInstance("MD5");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @Primitive({"caml_md5_string", "caml_md5_bytes"})
    public static Object md5String(Object s, Object ofs, Object len) {
        MessageDigest md = md5();
        md.update(((MlString) s).bytes, (int) (long) (Long) ofs, (int) (long) (Long) len);
        return new MlString(md.digest());
    }

    /** Digest of len bytes of the channel, or of the rest of the channel if len < 0. */
    @Primitive("caml_md5_chan")
    public static Object md5Chan(Object chan, Object len) {
        Io.Channel c = (Io.Channel) chan;
        MessageDigest md = md5();
        long toread = (Long) len;
        byte[] buf = new byte[4096];
        if (toread < 0) {
            int n;
            while ((n = c.getBlock(buf, 0, buf.length)) > 0) md.update(buf, 0, n);
        } else {
            while (toread > 0) {
                int n = c.getBlock(buf, 0, (int) Math.min(buf.length, toread));
                if (n == 0) throw MlError.endOfFile();
                md.update(buf, 0, n);
                toread -= n;
            }
        }
        return new MlString(md.digest());
    }

    // ---------------------------------------------------------------- BLAKE2b

    /** BLAKE2b state (RFC 7693). */
    static final class Blake2b {
        private static final long[] IV = {
            0x6a09e667f3bcc908L, 0xbb67ae8584caa73bL, 0x3c6ef372fe94f82bL, 0xa54ff53a5f1d36f1L,
            0x510e527fade682d1L, 0x9b05688c2b3e6c1fL, 0x1f83d9abfb41bd6bL, 0x5be0cd19137e2179L};
        private static final int[][] SIGMA = {
            {0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15},
            {14, 10, 4, 8, 9, 15, 13, 6, 1, 12, 0, 2, 11, 7, 5, 3},
            {11, 8, 12, 0, 5, 2, 15, 13, 10, 14, 3, 6, 7, 1, 9, 4},
            {7, 9, 3, 1, 13, 12, 11, 14, 2, 6, 5, 10, 4, 0, 15, 8},
            {9, 0, 5, 7, 2, 4, 10, 15, 14, 1, 11, 12, 6, 8, 3, 13},
            {2, 12, 6, 10, 0, 11, 8, 3, 4, 13, 7, 5, 15, 14, 1, 9},
            {12, 5, 1, 15, 14, 13, 4, 10, 0, 7, 6, 3, 9, 2, 8, 11},
            {13, 11, 7, 14, 12, 1, 3, 9, 5, 0, 15, 4, 8, 6, 2, 10},
            {6, 15, 14, 9, 11, 3, 0, 8, 12, 2, 13, 7, 1, 4, 10, 5},
            {10, 2, 8, 4, 7, 6, 1, 5, 15, 11, 9, 14, 3, 12, 13, 0},
            {0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15},
            {14, 10, 4, 8, 9, 15, 13, 6, 1, 12, 0, 2, 11, 7, 5, 3}};

        final long[] h = new long[8];
        final byte[] buf = new byte[128];
        int buflen;
        long t0, t1;
        final int outlen;

        Blake2b(int outlen, byte[] key) {
            if (outlen < 1 || outlen > 64 || key.length > 64) throw MlError.invalidArgument("Digest.BLAKE2");
            this.outlen = outlen;
            System.arraycopy(IV, 0, h, 0, 8);
            h[0] ^= 0x01010000L ^ ((long) key.length << 8) ^ outlen;
            if (key.length > 0) {
                update(key, 0, key.length);
                update(new byte[128 - key.length], 0, 128 - key.length);
            }
        }

        private static long load(byte[] b, int p) {
            long v = 0;
            for (int i = 7; i >= 0; i--) v = (v << 8) | (b[p + i] & 0xFF);
            return v;
        }

        private void compress(byte[] block, boolean last) {
            long[] v = new long[16];
            long[] m = new long[16];
            System.arraycopy(h, 0, v, 0, 8);
            System.arraycopy(IV, 0, v, 8, 8);
            v[12] ^= t0;
            v[13] ^= t1;
            if (last) v[14] = ~v[14];
            for (int i = 0; i < 16; i++) m[i] = load(block, i * 8);
            for (int r = 0; r < 12; r++) {
                int[] s = SIGMA[r];
                g(v, 0, 4, 8, 12, m[s[0]], m[s[1]]);
                g(v, 1, 5, 9, 13, m[s[2]], m[s[3]]);
                g(v, 2, 6, 10, 14, m[s[4]], m[s[5]]);
                g(v, 3, 7, 11, 15, m[s[6]], m[s[7]]);
                g(v, 0, 5, 10, 15, m[s[8]], m[s[9]]);
                g(v, 1, 6, 11, 12, m[s[10]], m[s[11]]);
                g(v, 2, 7, 8, 13, m[s[12]], m[s[13]]);
                g(v, 3, 4, 9, 14, m[s[14]], m[s[15]]);
            }
            for (int i = 0; i < 8; i++) h[i] ^= v[i] ^ v[i + 8];
        }

        private static void g(long[] v, int a, int b, int c, int d, long x, long y) {
            v[a] = v[a] + v[b] + x;
            v[d] = Long.rotateRight(v[d] ^ v[a], 32);
            v[c] = v[c] + v[d];
            v[b] = Long.rotateRight(v[b] ^ v[c], 24);
            v[a] = v[a] + v[b] + y;
            v[d] = Long.rotateRight(v[d] ^ v[a], 16);
            v[c] = v[c] + v[d];
            v[b] = Long.rotateRight(v[b] ^ v[c], 63);
        }

        private void increment(int n) {
            t0 += n;
            if (Long.compareUnsigned(t0, n) < 0) t1++;
        }

        void update(byte[] in, int off, int len) {
            while (len > 0) {
                if (buflen == 128) {
                    increment(128);
                    compress(buf, false);
                    buflen = 0;
                }
                int n = Math.min(len, 128 - buflen);
                System.arraycopy(in, off, buf, buflen, n);
                buflen += n;
                off += n;
                len -= n;
            }
        }

        byte[] digest() {
            increment(buflen);
            java.util.Arrays.fill(buf, buflen, 128, (byte) 0);
            compress(buf, true);
            byte[] out = new byte[outlen];
            for (int i = 0; i < outlen; i++) out[i] = (byte) (h[i / 8] >>> (8 * (i % 8)));
            return out;
        }
    }

    @Primitive("caml_blake2_create")
    public static Object blake2Create(Object hashlen, Object key) {
        return new Abstract(new Blake2b((int) (long) (Long) hashlen, ((MlString) key).bytes));
    }

    @Primitive("caml_blake2_update")
    public static Object blake2Update(Object state, Object buf, Object ofs, Object len) {
        ((Blake2b) ((Abstract) state).payload).update(((MlString) buf).bytes, (int) (long) (Long) ofs,
                (int) (long) (Long) len);
        return Values.UNIT;
    }

    @Primitive("caml_blake2_final")
    public static Object blake2Final(Object state, Object hashlen) {
        return new MlString(((Blake2b) ((Abstract) state).payload).digest());
    }

    @Primitive({"caml_blake2_string", "caml_blake2_bytes"})
    public static Object blake2String(Object hashlen, Object key, Object buf, Object ofs, Object len) {
        Blake2b b = new Blake2b((int) (long) (Long) hashlen, ((MlString) key).bytes);
        b.update(((MlString) buf).bytes, (int) (long) (Long) ofs, (int) (long) (Long) len);
        return new MlString(b.digest());
    }
}
