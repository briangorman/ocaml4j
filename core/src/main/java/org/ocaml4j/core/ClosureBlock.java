package org.ocaml4j.core;

/**
 * The block behind one or more closures. A single function's closure has
 * layout [code; closinfo; env...]. A set of mutually recursive functions
 * defined by CLOSUREREC shares one block:
 * [code0; info0; infix1; code1; info1; infix2; code2; info2; ...; env...],
 * where function i starts at field 3*i. {@link Closure} objects for each
 * function are created once and kept in {@link #closures} so that
 * OFFSETCLOSURE returns the same (physically equal) value every time.
 */
public final class ClosureBlock {
    public final Object[] fields;
    public final Closure[] closures;

    public ClosureBlock(Object[] fields, int nfuncs) {
        this.fields = fields;
        GuestAllocations.record(fields.length);
        this.closures = new Closure[nfuncs];
        for (int i = 0; i < nfuncs; i++) {
            closures[i] = new Closure(this, 3 * i);
        }
    }

    public Object get(int i) {
        return fields[i];
    }

    public void set(int i, Object v) {
        fields[i] = v;
    }

    public int size() {
        return fields.length;
    }
}
