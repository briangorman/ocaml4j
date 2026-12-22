package org.ocaml4j.core;

/** A float record of size 6, or the first 6 fields of a larger one (see FRec1). */
public sealed class FRec6 extends FRec5 permits FRec7 {
    public double d5;

    public FRec6(double d0, double d1, double d2, double d3, double d4, double d5) {
        super(d0, d1, d2, d3, d4);
        this.d5 = d5;
    }

    @Override
    public int size() {
        return 6;
    }

    @Override
    public FloatBlock copy() {
        return new FRec6(d0, d1, d2, d3, d4, d5);
    }
}
