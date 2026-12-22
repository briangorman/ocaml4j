package org.ocaml4j.core;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a static method as the implementation of an OCaml primitive
 * ({@code external ... = "name"}). Parameters and the result are OCaml values
 * ({@link Object}); an optional first parameter of type {@link OCamlRuntime}
 * receives the running program's runtime.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface Primitive {
    /** Primitive names implemented by this method. */
    String[] value();
}
