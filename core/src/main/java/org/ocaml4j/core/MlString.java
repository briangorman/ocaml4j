package org.ocaml4j.core;

import java.nio.charset.StandardCharsets;

/** An OCaml string or bytes value (String_tag): a mutable byte array. */
public final class MlString {
    public byte[] bytes;

    public MlString(byte[] bytes) {
        this.bytes = bytes;
        GuestAllocations.record(bytes.length / Long.BYTES + 1);
    }

    public MlString(int length) {
        this(new byte[length]);
    }

    public static MlString of(String s) {
        return new MlString(s.getBytes(StandardCharsets.UTF_8));
    }

    public int length() {
        return bytes.length;
    }

    /** Decodes as UTF-8 (lossy for invalid sequences). */
    public String toJavaString() {
        return new String(bytes, StandardCharsets.UTF_8);
    }

    @Override
    public String toString() {
        return toJavaString();
    }
}
