package org.ocaml4j.core;

/** A float record of size 7, or the first 7 fields of a larger one (see FRec1). */
public sealed class FRec7 extends FRec6 permits FRec8 {
    public double d6;

    public FRec7(double d0, double d1, double d2, double d3, double d4, double d5, double d6) {
        super(d0, d1, d2, d3, d4, d5);
        this.d6 = d6;
    }

    @Override
    public int size() {
        return 7;
    }

    @Override
    public FloatBlock copy() {
        return new FRec7(d0, d1, d2, d3, d4, d5, d6);
    }
}
