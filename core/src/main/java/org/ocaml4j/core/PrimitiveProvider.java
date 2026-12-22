package org.ocaml4j.core;

import java.util.List;

/** Service interface for stub packs that contribute primitive implementations. */
public interface PrimitiveProvider {
    List<Class<?>> primitiveClasses();
}
