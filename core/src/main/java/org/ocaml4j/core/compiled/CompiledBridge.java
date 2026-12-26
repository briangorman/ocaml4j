package org.ocaml4j.core.compiled;

import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;

import org.ocaml4j.api.OCamlBridge;
import org.ocaml4j.api.OCamlError;
import org.ocaml4j.core.BridgeValues;
import org.ocaml4j.core.JavaRef;
import org.ocaml4j.core.MasterLock;
import org.ocaml4j.core.OCamlException;
import org.ocaml4j.core.Printexc;
import org.ocaml4j.core.Values;

/**
 * The bridge of a compiled facade program (OCamlBridge.load): loaded, with this whole runtime,
 * by the program's own class loader; constructing it runs the program's top-level code (Main.init).
 */
public final class CompiledBridge extends BridgeValues {
    private final ReentrantLock lock = new ReentrantLock();
    private volatile boolean concurrent;

    public CompiledBridge(String name) throws ReflectiveOperationException {
        java.lang.reflect.Method init = Class.forName("Main", true, CompiledBridge.class.getClassLoader()).getMethod("init");
        Rt.library(name, () -> {
            try {
                init.invoke(null);
            } catch (java.lang.reflect.InvocationTargetException e) {
                throw Rt.sneaky(e.getCause());
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
        });
    }

    @Override
    public OCamlBridge setConcurrent(boolean concurrent) {
        this.concurrent = concurrent;
        return this;
    }

    @Override
    public Object callRaw(String name, Object... args) {
        Object f = Rt.rt.namedValues.get(name);
        if (f == null) throw new IllegalArgumentException("no OCaml function registered as " + name);
        return applyRaw(f, args); // no arguments: applied to unit, as the facade program registers values
    }

    @Override
    public Entry bind(String name) {
        Object f = Rt.rt.namedValues.get(name);
        if (!(f instanceof Clo c)) throw new IllegalArgumentException("no compiled function registered as " + name);
        return args -> invoke(c, args);
    }

    // A signature can expose more arguments than the closure takes (a returned function).
    private static Object direct(Clo c, Object[] a) {
        if (a.length != c.code.arity) return Rt.applyN(c, a);
        return switch (a.length) {
            case 1 -> c.code.call1(a[0], c);
            case 2 -> c.code.call2(a[0], a[1], c);
            case 3 -> c.code.call3(a[0], a[1], a[2], c);
            case 4 -> c.code.call4(a[0], a[1], a[2], a[3], c);
            default -> c.code.callN(a, c);
        };
    }

    @Override
    public Object applyRaw(Object closure, Object... args) {
        return invoke((Clo) closure, args);
    }

    private Object invoke(Clo closure, Object[] args) {
        Object[] a = args.length == 0 ? new Object[] {Values.UNIT} : args;
        boolean locked = !concurrent;
        if (locked) lock.lock();
        try {
            return MasterLock.run(Rt.rt, () -> Rt.raising(Rt.trampolined(() -> direct(closure, a))));
        } catch (OCamlException e) {
            throw new OCamlError(Printexc.format(e.value), e.value, e);
        } finally {
            if (locked) lock.unlock();
        }
    }

    @Override
    public Object closure(Function<Object[], Object> fn, int arity) {
        return callRaw("ocamlj.closure", new JavaRef(fn), (long) arity);
    }
}
