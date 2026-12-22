package org.ocaml4j.launcher;

import java.util.function.Function;

import org.ocaml4j.api.OCamlBridge;
import org.ocaml4j.core.BridgeValues;

/** The bridge of a facade program packaged as bytecode (OCamlBridge.load): run by the interpreter. */
public final class InterpretedBridge extends BridgeValues {
    private final OCamlLibrary lib;

    private InterpretedBridge(OCamlLibrary lib) {
        this.lib = lib;
    }

    /** The program at that class-path resource (loaded once per JVM, as OCamlLibrary.load). */
    public static OCamlBridge load(String resource) {
        return new InterpretedBridge(OCamlLibrary.load(resource));
    }

    @Override
    public Object callRaw(String name, Object... args) {
        return lib.callRaw(name, args);
    }

    @Override
    public Object applyRaw(Object closure, Object... args) {
        return lib.applyRaw(closure, args);
    }

    @Override
    public Object closure(Function<Object[], Object> fn, int arity) {
        return lib.closure(fn, arity);
    }

    @Override
    public OCamlBridge setConcurrent(boolean concurrent) {
        lib.setConcurrent(concurrent);
        return this;
    }
}
