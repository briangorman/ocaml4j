package org.ocaml4j.core;

/** Boxed int32 (custom block "_i"). */
public final class Int32Box extends Custom {
    public final int value;

    public Int32Box(int value) {
        this.value = value;
    }

    @Override
    public String identifier() {
        return "_i";
    }

    @Override
    public int compareTo(Custom other, boolean total) {
        return Integer.compare(value, ((Int32Box) other).value);
    }

    @Override
    public long hash() {
        return value;
    }

    @Override
    public String toString() {
        return value + "l";
    }
}
