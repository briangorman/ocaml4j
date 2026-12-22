package org.ocaml4j.core;

/** A float record of size 8, or the first 8 fields of a larger one (see FRec1). */
public final class FRec8 extends FRec7 {
    public double d7;

    public FRec8(double d0, double d1, double d2, double d3, double d4, double d5, double d6, double d7) {
        super(d0, d1, d2, d3, d4, d5, d6);
        this.d7 = d7;
    }

    @Override
    public int size() {
        return 8;
    }

    @Override
    public FloatBlock copy() {
        return new FRec8(d0, d1, d2, d3, d4, d5, d6, d7);
    }
}
