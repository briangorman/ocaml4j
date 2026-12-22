package org.ocaml4j.core;

import io.airlift.compress.v3.zstd.ZstdJavaCompressor;
import io.airlift.compress.v3.zstd.ZstdJavaDecompressor;

/**
 * zstd for compressed Marshal data (runtime/zstd.c), in pure Java (aircompressor), so that it
 * works wherever the JVM runs. The frames are standard zstd: a zstd-enabled ocamlrun reads ours
 * and we read its, though the compressed bytes themselves may differ.
 */
final class Zstd {
    private Zstd() {}

    static byte[] compress(byte[] data) {
        ZstdJavaCompressor c = new ZstdJavaCompressor();
        byte[] out = new byte[c.maxCompressedLength(data.length)];
        int n = c.compress(data, 0, data.length, out, 0, out.length);
        return java.util.Arrays.copyOf(out, n);
    }

    static byte[] decompress(byte[] src, int ofs, int len, int uncompressedLen) {
        byte[] out = new byte[uncompressedLen];
        int n;
        try {
            n = new ZstdJavaDecompressor().decompress(src, ofs, len, out, 0, out.length);
        } catch (RuntimeException e) {
            throw MlError.failure("input_value: compressed object, cannot decompress");
        }
        if (n != uncompressedLen) throw MlError.failure("input_value: compressed object, cannot decompress");
        return out;
    }
}
