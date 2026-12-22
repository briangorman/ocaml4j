package org.ocaml4j.core;

/** An opaque block with Abstract_tag holding a Java payload (runtime internals). */
public final class Abstract {
    public Object payload;

    public Abstract(Object payload) {
        this.payload = payload;
    }
}
