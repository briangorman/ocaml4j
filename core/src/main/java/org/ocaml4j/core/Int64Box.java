package org.ocaml4j.core;

/** Boxed int64 (custom block "_j"). */
public final class Int64Box extends Custom {
    public final long value;

    public Int64Box(long value) {
        this.value = value;
    }

    @Override
    public String identifier() {
        return "_j";
    }

    @Override
    public int compareTo(Custom other, boolean total) {
        return Long.compare(value, ((Int64Box) other).value);
    }

    @Override
    public long hash() {
        return (int) (value >>> 32) ^ (int) value;
    }

    @Override
    public String toString() {
        return value + "L";
    }
}
