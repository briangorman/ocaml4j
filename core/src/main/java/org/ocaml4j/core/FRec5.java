package org.ocaml4j.core;

/** A float record of size 5, or the first 5 fields of a larger one (see FRec1). */
public sealed class FRec5 extends FRec4 permits FRec6 {
    public double d4;

    public FRec5(double d0, double d1, double d2, double d3, double d4) {
        super(d0, d1, d2, d3);
        this.d4 = d4;
    }

    @Override
    public int size() {
        return 5;
    }

    @Override
    public FloatBlock copy() {
        return new FRec5(d0, d1, d2, d3, d4);
    }
}
