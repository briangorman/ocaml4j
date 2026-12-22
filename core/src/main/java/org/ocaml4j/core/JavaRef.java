package org.ocaml4j.core;

import java.util.Objects;

/** A reference to a Java object held by OCaml code (custom block "_java"). */
public final class JavaRef extends Custom {
    public final Object target;

    public JavaRef(Object target) {
        this.target = target;
    }

    @Override
    public String identifier() {
        return "_java";
    }

    @Override
    public int compareTo(Custom other, boolean total) {
        Object a = target;
        Object b = ((JavaRef) other).target;
        if (Objects.equals(a, b)) {
            return 0;
        }
        if (a instanceof Comparable<?> && b != null && a.getClass() == b.getClass()) {
            @SuppressWarnings("unchecked")
            Comparable<Object> ca = (Comparable<Object>) a;
            return Integer.signum(ca.compareTo(b));
        }
        return Integer.compare(System.identityHashCode(a), System.identityHashCode(b)) | 1;
    }

    @Override
    public long hash() {
        return Objects.hashCode(target);
    }

    @Override
    public String toString() {
        return "<java " + target + ">";
    }
}
