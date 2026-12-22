package org.ocaml4j.core;

/** Boxed nativeint (custom block "_n"); 64-bit on this runtime. */
public final class NativeIntBox extends Custom {
    public final long value;

    public NativeIntBox(long value) {
        this.value = value;
    }

    @Override
    public String identifier() {
        return "_n";
    }

    @Override
    public int compareTo(Custom other, boolean total) {
        return Long.compare(value, ((NativeIntBox) other).value);
    }

    @Override
    public long hash() {
        return (value >> 32) ^ (value >> 63) ^ value;
    }

    @Override
    public String toString() {
        return value + "n";
    }
}
