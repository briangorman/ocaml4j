package org.ocaml4j.core;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.TreeMap;

/**
 * Registry of primitive implementations, built from {@link Primitive}-annotated
 * static methods in the built-in primitive classes and in classes contributed
 * through {@link PrimitiveProvider} (stub packs).
 */
public final class Primitives {
    private static final List<Class<?>> BUILTIN = List.of(
            org.ocaml4j.core.prims.SysPrims.class,
            org.ocaml4j.core.prims.IoPrims.class,
            org.ocaml4j.core.prims.StringPrims.class,
            org.ocaml4j.core.prims.IntPrims.class,
            org.ocaml4j.core.prims.FloatPrims.class,
            org.ocaml4j.core.prims.ComparePrims.class,
            org.ocaml4j.core.prims.HashPrims.class,
            org.ocaml4j.core.prims.ArrayPrims.class,
            org.ocaml4j.core.prims.ObjPrims.class,
            org.ocaml4j.core.prims.MiscPrims.class,
            org.ocaml4j.core.prims.EffectPrims.class,
            org.ocaml4j.core.prims.RuntimeEventPrims.class,
            org.ocaml4j.core.prims.LexingPrims.class,
            org.ocaml4j.core.prims.BigarrayPrims.class,
            org.ocaml4j.core.prims.WeakPrims.class,
            org.ocaml4j.core.prims.DigestPrims.class,
            org.ocaml4j.core.prims.MarshalPrims.class,
            org.ocaml4j.core.prims.StrPrims.class,
            org.ocaml4j.core.prims.UnixPrims.class,
            org.ocaml4j.core.prims.ThreadPrims.class,
            org.ocaml4j.core.prims.JvmPrims.class,
            org.ocaml4j.core.prims.DynlinkPrims.class,
            org.ocaml4j.core.compiled.NatDynlink.class,
            org.ocaml4j.core.prims.JaneStreetPrims.class);

    private static volatile Map<String, Method> registry;

    private Primitives() {}

    /** All known primitive implementations, by name. */
    public static Map<String, Method> registry() {
        Map<String, Method> r = registry;
        if (r == null) {
            synchronized (Primitives.class) {
                if (registry == null) {
                    registry = build();
                }
                r = registry;
            }
        }
        return r;
    }

    public static List<String> names() {
        return new ArrayList<>(registry().keySet());
    }

    /**
     * The primitive table this runtime advertises to ocamlc (`ocamlj -p`, used by
     * `ocamlc -use-runtime`): every primitive of the standard OCaml 5.5 runtime,
     * implemented or not (unimplemented ones fail only when called), plus the
     * primitives this runtime adds.
     */
    public static List<String> advertisedNames() {
        java.util.TreeSet<String> all = new java.util.TreeSet<>(registry().keySet());
        try (var in = Primitives.class.getResourceAsStream("standard-primitives.txt")) {
            if (in != null) {
                for (String line : new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).split("\\R")) {
                    if (!line.isBlank()) all.add(line.trim());
                }
            }
        } catch (java.io.IOException e) {
            throw new OCamlFatalError("cannot read standard primitive list", e);
        }
        return new ArrayList<>(all);
    }

    /** Where projects and stub artifacts list their Java stub classes (c-libs = "java"). */
    public static final String STUB_LIST = "META-INF/ocamlj/stubs.txt";

    /** Classes named in every META-INF/ocamlj/stubs.txt on the class path (one class name per line). */
    private static List<Class<?>> listedStubClasses() {
        List<Class<?>> out = new ArrayList<>();
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        if (loader == null) loader = Primitives.class.getClassLoader();
        try {
            var urls = loader.getResources(STUB_LIST);
            while (urls.hasMoreElements()) {
                try (var in = urls.nextElement().openStream()) {
                    for (String line : new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).split("\\R")) {
                        String name = line.strip();
                        if (name.isEmpty() || name.startsWith("#")) continue;
                        out.add(Class.forName(name, true, loader));
                    }
                }
            }
        } catch (java.io.IOException | ClassNotFoundException e) {
            throw new OCamlFatalError("cannot load the Java stubs listed in " + STUB_LIST + ": " + e, e);
        }
        return out;
    }

    private static Map<String, Method> build() {
        Map<String, Method> map = new TreeMap<>();
        List<Class<?>> classes = new ArrayList<>(BUILTIN);
        for (PrimitiveProvider p : ServiceLoader.load(PrimitiveProvider.class)) {
            classes.addAll(p.primitiveClasses());
        }
        classes.addAll(listedStubClasses());
        for (Class<?> c : classes) {
            for (Method m : c.getDeclaredMethods()) {
                Primitive ann = m.getAnnotation(Primitive.class);
                if (ann == null) continue;
                if (!Modifier.isStatic(m.getModifiers())) {
                    throw new IllegalStateException("primitive must be static: " + m);
                }
                for (String name : ann.value()) {
                    map.putIfAbsent(name, m);
                }
            }
        }
        return Collections.unmodifiableMap(map);
    }

    /**
     * Binds a primitive for a runtime. Returns null if no implementation exists.
     * The returned function takes exactly the OCaml-level arguments.
     */
    /**
     * A primitive with no implementation in c-libs = "java" mode: calling it raises Failure, as a
     * missing primitive does in js_of_ocaml.
     */
    public static PrimitiveFn missing(String name) {
        MethodHandle raise = MethodHandles.insertArguments(MISSING, 0, name);
        return new PrimitiveFn(name, -1, MethodHandles.dropArguments(raise, 0, Object[].class));
    }

    private static final MethodHandle MISSING;
    private static final MethodHandle INVOKE_MEMBER;

    /** A Java member named by a typed binding's external (JavaMember.primitiveName). */
    private static PrimitiveFn bindJavaMember(String name, OCamlRuntime rt) {
        JavaMember member = JavaMember.ofPrimitiveName(name);
        MethodHandle call = MethodHandles.insertArguments(INVOKE_MEMBER, 0, member, rt);
        return new PrimitiveFn(name, member.ocamlArity(), call, member);
    }

    static {
        try {
            MISSING = MethodHandles.lookup().findStatic(Primitives.class, "raiseMissing",
                    MethodType.methodType(Object.class, String.class));
            INVOKE_MEMBER = MethodHandles.lookup().findVirtual(JavaMember.class, "invokePrimitive",
                    MethodType.methodType(Object.class, OCamlRuntime.class, Object[].class));
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private static Object raiseMissing(String name) {
        throw MlError.failure(name + " not implemented (c-libs = java)");
    }

    public static PrimitiveFn bind(String name, OCamlRuntime rt) {
        if (name.startsWith(JavaMember.PRIMITIVE_PREFIX)) return bindJavaMember(name, rt);
        Method m = registry().get(name);
        if (m == null) return null;
        try {
            m.setAccessible(true);
            MethodHandle mh = MethodHandles.lookup().unreflect(m);
            Class<?>[] params = m.getParameterTypes();
            if (params.length > 0 && params[0] == OCamlRuntime.class) {
                mh = MethodHandles.insertArguments(mh, 0, rt);
            }
            int arity = mh.type().parameterCount();
            boolean varargs = arity == 1 && mh.type().parameterType(0) == Object[].class
                    && m.getAnnotation(Primitive.class) != null && m.isVarArgs();
            MethodHandle spread;
            if (varargs) {
                spread = mh.asType(MethodType.methodType(Object.class, Object[].class));
                arity = -1;
            } else {
                spread = mh.asType(MethodType.genericMethodType(arity))
                        .asSpreader(Object[].class, arity);
            }
            return new PrimitiveFn(name, arity, spread);
        } catch (IllegalAccessException e) {
            throw new OCamlFatalError("cannot bind primitive " + name, e);
        }
    }
}
