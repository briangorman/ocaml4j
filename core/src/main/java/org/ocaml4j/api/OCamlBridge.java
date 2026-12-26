package org.ocaml4j.api;

import java.util.List;
import java.util.Optional;
import java.util.function.Function;

/**
 * What a generated Java facade ([java]) needs of an OCaml program: its
 * registered functions (Callback.register) and conversions between Java values and the program's
 * values, which the facade only holds as Object. One implementation runs the bytecode on the
 * interpreter (the launcher's), another runs the program compiled to classes, loaded by a class
 * loader of its own (with its own copy of the runtime), so that several compiled libraries can
 * share a JVM. Facades get theirs from {@link #load}.
 */
public interface OCamlBridge {
    /**
     * The program packaged with owner (a facade class) under ocaml/NAME: compiled classes in
     * ocaml/NAME.compiled/ or bytecode in ocaml/NAME.byte (the launcher must then be on the
     * class path). Loaded once per class loader and name; its top-level code runs then.
     */
    static OCamlBridge load(Class<?> owner, String name) {
        return Bridges.load(owner, name);
    }

    /** Calls the function registered (Callback.register) under name, with OCaml values; unit if none. */
    Object callRaw(String name, Object... args);

    @FunctionalInterface
    interface Entry {
        Object invoke(Object... args);
    }

    /** Resolve a generated export once. Interpreted programs retain dynamic dispatch. */
    default Entry bind(String name) {
        return args -> callRaw(name, args);
    }

    /** Applies an OCaml closure to OCaml values (all at once, as a curried application). */
    Object applyRaw(Object closure, Object... args);

    /** An OCaml closure of that arity calling fn (through the facade program's "ocamlj.closure"). */
    Object closure(Function<Object[], Object> fn, int arity);

    /** Calls a registered function with Java arguments converted dynamically (ofAny), the result by toAny. */
    default Object call(String name, Object... args) {
        Object[] a = new Object[args.length];
        for (int i = 0; i < args.length; i++) a[i] = ofAny(args[i]);
        return toAny(callRaw(name, a));
    }

    /** Lets calls run in parallel instead of one at a time (for libraries known to be thread-safe). */
    OCamlBridge setConcurrent(boolean concurrent);

    Object unit();

    Object ofLong(long v);
    long toLong(Object v);
    Object ofDouble(double v);
    double toDouble(Object v);
    Object ofBoolean(boolean v);
    boolean toBoolean(Object v);
    Object ofChar(char v);
    char toChar(Object v);
    Object ofString(String s);
    String toString(Object v);
    Object ofBytes(byte[] b);
    byte[] toBytes(Object v);
    Object ofInt32(int v);
    int toInt32(Object v);
    Object ofInt64(long v);
    long toInt64(Object v);
    Object ofNativeint(long v);
    long toNativeint(Object v);
    Object ofJava(Object o);
    Object toJava(Object v);
    Object block(int tag, Object... fields);
    Object floats(double... fields);
    boolean isBlock(Object v);
    int constant(Object v);
    int tag(Object v);
    Object field(Object v, int i);
    double floatField(Object v, int i);
    <A> Object ofOptional(Optional<A> o, Function<A, Object> conv);
    <A> Optional<A> toOptional(Object v, Function<Object, A> conv);
    <A> Object ofList(List<A> l, Function<A, Object> conv);
    <A> List<A> toList(Object v, Function<Object, A> conv);
    <A> Object ofArray(List<A> l, Function<A, Object> conv, boolean floats);
    <A> List<A> toArrayList(Object v, Function<Object, A> conv);
    Object ofAny(Object v);
    Object toAny(Object v);
}
