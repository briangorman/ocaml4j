package org.ocaml4j.core;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Objects;

/**
 * Java code calling OCaml: interface implementations backed by an OCaml
 * handler closure, and the dispatcher used by generated subclasses
 * ({@link SubclassGenerator}).
 *
 * <p>The OCaml handler of an interface implementation has type
 * {@code string -> Jvm.obj array -> Jvm.obj}; the handler of a subclass has
 * type {@code Jvm.obj -> string -> Jvm.obj array -> Jvm.obj} (it also receives
 * {@code this}). A handler raises {@code Not_found} for methods it does not
 * implement: default interface methods then run their Java default.
 *
 * <p>Exceptions: an OCaml exception escaping the handler is thrown to Java as
 * {@link OCamlException}, except {@code Jvm.Java_exception e}, which rethrows
 * the original Java throwable {@code e} (so Java exceptions round-trip intact).
 *
 * <p>Any Java thread may call a handler; it runs on that thread.
 */
public final class JavaCallbacks {
    private JavaCallbacks() {}

    /** An OCaml closure together with the runtime that owns it. */
    public record Handler(OCamlRuntime runtime, Object closure) {}

    private static final Object NOT_HANDLED = new Object();

    public static Object implement(OCamlRuntime rt, Class<?>[] interfaces, Object closure) {
        Handler handler = new Handler(rt, closure);
        ClassLoader loader = commonLoader(interfaces);
        InvocationHandler ih = (proxy, method, args) -> invokeProxy(handler, proxy, method, args);
        return Proxy.newProxyInstance(loader, interfaces, ih);
    }

    // ------------------------------------------------------------------ functional interfaces

    private static final java.lang.invoke.MethodHandle CALL_FUNCTION, CALL_FUNCTION0, CALL_FUNCTION1,
            CALL_FUNCTION2, ADAPT;

    static {
        try {
            var l = java.lang.invoke.MethodHandles.lookup();
            CALL_FUNCTION = l.findStatic(JavaCallbacks.class, "callFunction", java.lang.invoke.MethodType.methodType(
                    Object.class, OCamlRuntime.class, char[].class, char.class, Object.class, Object[].class));
            CALL_FUNCTION0 = l.findStatic(JavaCallbacks.class, "callFunction0", java.lang.invoke.MethodType.methodType(
                    Object.class, OCamlRuntime.class, char[].class, char.class, Object.class));
            CALL_FUNCTION1 = l.findStatic(JavaCallbacks.class, "callFunction1", java.lang.invoke.MethodType.methodType(
                    Object.class, OCamlRuntime.class, char[].class, char.class, Object.class, Object.class));
            CALL_FUNCTION2 = l.findStatic(JavaCallbacks.class, "callFunction2", java.lang.invoke.MethodType.methodType(
                    Object.class, OCamlRuntime.class, char[].class, char.class, Object.class, Object.class, Object.class));
            ADAPT = l.findStatic(JavaCallbacks.class, "adapt", java.lang.invoke.MethodType.methodType(Object.class,
                    Class.class, java.lang.invoke.MethodType.class, java.lang.invoke.MethodHandle.class, Object.class));
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /**
     * A handle from an OCaml function to an instance of the functional interface {@code iface},
     * whose method (of type {@code mt}) converts its arguments by {@code codes}, applies the
     * function (to unit when there are none) and converts the result by {@code resultCode}
     * (typed bindings' of_fun, {@link JavaMember#FUNCTION}). Unlike {@link #implement}, nothing
     * is looked up by name per call and no reflection is involved: the instance is a
     * {@link java.lang.invoke.MethodHandleProxies} class calling the adapted handle.
     */
    public static java.lang.invoke.MethodHandle functionFactory(OCamlRuntime rt, Class<?> iface,
            java.lang.invoke.MethodType mt, char[] codes, char resultCode) {
        // (fn, a1 .. an) -> Object: without arrays for up to two arguments
        java.lang.invoke.MethodHandle collected = switch (mt.parameterCount()) {
            case 0 -> java.lang.invoke.MethodHandles.insertArguments(CALL_FUNCTION0, 0, rt, codes, resultCode);
            case 1 -> java.lang.invoke.MethodHandles.insertArguments(CALL_FUNCTION1, 0, rt, codes, resultCode);
            case 2 -> java.lang.invoke.MethodHandles.insertArguments(CALL_FUNCTION2, 0, rt, codes, resultCode);
            default -> java.lang.invoke.MethodHandles.insertArguments(CALL_FUNCTION, 0, rt, codes, resultCode)
                    .asCollector(Object[].class, mt.parameterCount());
        };
        return java.lang.invoke.MethodHandles.insertArguments(ADAPT, 0, iface, mt, collected);
    }

    private static Object adapt(Class<?> iface, java.lang.invoke.MethodType mt, java.lang.invoke.MethodHandle collected,
                                Object fn) {
        // the interface method's types: Java primitives boxed on the way in, unboxed on the way out
        return java.lang.invoke.MethodHandleProxies.asInterfaceInstance(iface, collected.bindTo(fn).asType(mt));
    }

    private static Object callFunction0(OCamlRuntime rt, char[] codes, char resultCode, Object fn) throws Throwable {
        try {
            return JavaMember.ocamlToJava(rt.callback1(fn, Values.UNIT), resultCode);
        } catch (OCamlException e) {
            throw fromOCaml(rt, e);
        } catch (MlError e) {
            throw rt.toOCaml(e);
        }
    }

    private static Object callFunction1(OCamlRuntime rt, char[] codes, char resultCode, Object fn, Object a0)
            throws Throwable {
        try {
            return JavaMember.ocamlToJava(rt.callback1(fn, JavaMember.javaToOCaml(rt, a0, codes[0])), resultCode);
        } catch (OCamlException e) {
            throw fromOCaml(rt, e);
        } catch (MlError e) {
            throw rt.toOCaml(e);
        }
    }

    private static Object callFunction2(OCamlRuntime rt, char[] codes, char resultCode, Object fn, Object a0,
                                        Object a1) throws Throwable {
        try {
            return JavaMember.ocamlToJava(rt.callback2(fn, JavaMember.javaToOCaml(rt, a0, codes[0]),
                    JavaMember.javaToOCaml(rt, a1, codes[1])), resultCode);
        } catch (OCamlException e) {
            throw fromOCaml(rt, e);
        } catch (MlError e) {
            throw rt.toOCaml(e);
        }
    }

    /** An OCaml exception leaving a callback: the Java exception it wraps, if any. */
    private static Throwable fromOCaml(OCamlRuntime rt, OCamlException e) {
        Throwable original = javaExceptionOf(rt, e.value);
        return original != null ? original : e;
    }

    private static Object callFunction(OCamlRuntime rt, char[] codes, char resultCode, Object fn, Object[] args)
            throws Throwable {
        Object[] a;
        if (codes.length == 0) {
            a = new Object[] {Values.UNIT};
        } else {
            a = new Object[codes.length];
            for (int i = 0; i < a.length; i++) a[i] = JavaMember.javaToOCaml(rt, args[i], codes[i]);
        }
        Object r;
        try {
            r = rt.callback(fn, a);
        } catch (OCamlException e) {
            Throwable original = javaExceptionOf(rt, e.value);
            if (original != null) throw original;
            throw e;
        } catch (MlError e) {
            throw rt.toOCaml(e);
        }
        return JavaMember.ocamlToJava(r, resultCode);
    }

    private static ClassLoader commonLoader(Class<?>[] interfaces) {
        for (Class<?> i : interfaces) {
            if (i.getClassLoader() != null) return i.getClassLoader();
        }
        return JavaCallbacks.class.getClassLoader();
    }

    private static Object invokeProxy(Handler h, Object proxy, Method method, Object[] args) throws Throwable {
        Object[] a = args == null ? new Object[0] : args;
        if (method.getDeclaringClass() == Object.class) {
            switch (method.getName()) {
                case "equals":
                    return proxy == a[0];
                case "hashCode":
                    return System.identityHashCode(proxy);
                case "toString":
                    return "OCaml implementation of " + proxy.getClass().getInterfaces()[0].getName();
                default:
                    break;
            }
        }
        Object r = callHandler(h, null, method.getName(), a);
        if (r == NOT_HANDLED) {
            if (method.isDefault()) {
                return InvocationHandler.invokeDefault(proxy, method, a);
            }
            throw new UnsupportedOperationException("OCaml implementation does not handle " + method.getName());
        }
        return toReturnType(r, method.getReturnType());
    }

    /**
     * Called by generated subclass methods.
     *
     * @param handler the {@link Handler} stored in the instance
     * @param self    the Java object ({@code this})
     * @param name    the method name
     * @param args    the arguments, boxed
     * @param returnType the declared return type of the method
     */
    public static Object dispatch(Object handler, Object self, String name, Object[] args, Class<?> returnType)
            throws Throwable {
        Object r = callHandler((Handler) handler, self, name, args);
        if (r == NOT_HANDLED) {
            throw new UnsupportedOperationException("OCaml subclass does not handle " + name);
        }
        return toReturnType(r, returnType);
    }

    private static Object toReturnType(Object r, Class<?> type) {
        if (type == void.class) return null;
        Object v = JavaInterop.convert(r, type);
        if (v == null && type.isPrimitive()) {
            throw new NullPointerException("OCaml handler returned null for primitive return type " + type);
        }
        return v;
    }

    private static Object callHandler(Handler h, Object self, String name, Object[] args) throws Throwable {
        OCamlRuntime rt = h.runtime();
        Object[] wrapped = new Object[args.length];
        for (int i = 0; i < args.length; i++) wrapped[i] = wrap(args[i]);
        Object argBlock = wrapped.length == 0 ? Block.atom(0) : Block.array(0, wrapped);
        Object result;
        try {
            if (self == null) {
                result = rt.callback(h.closure(), MlString.of(name), argBlock);
            } else {
                result = rt.callback(h.closure(), wrap(self), MlString.of(name), argBlock);
            }
        } catch (OCamlException e) {
            if (isNotFound(rt, e.value)) return NOT_HANDLED;
            Throwable original = javaExceptionOf(rt, e.value);
            if (original != null) throw original;
            throw e;
        } catch (MlError e) {
            throw rt.toOCaml(e);
        }
        return ((JavaRef) result).target;
    }

    private static boolean isNotFound(OCamlRuntime rt, Object exn) {
        return exn == rt.predefinedException(MlError.Kind.NOT_FOUND);
    }

    /** If exn is Jvm.Java_exception t, returns t. */
    static Throwable javaExceptionOf(OCamlRuntime rt, Object exn) {
        Object ctor = rt.namedValues.get("Jvm.Java_exception");
        if (ctor != null && exn instanceof Block b && b.tag == 0 && b.size() == 2
                && b.get(0) == ctor && b.get(1) instanceof JavaRef ref
                && ref.target instanceof Throwable t) {
            return t;
        }
        return null;
    }

    private static Object wrap(Object o) {
        return o == null ? org.ocaml4j.core.prims.JvmPrims.NULL : new JavaRef(o);
    }

    static boolean same(Object a, Object b) {
        return Objects.equals(a, b);
    }
}
