package org.ocaml4j.core;

import static java.lang.constant.ConstantDescs.CD_Class;
import static java.lang.constant.ConstantDescs.CD_Object;
import static java.lang.constant.ConstantDescs.CD_String;
import static java.lang.constant.ConstantDescs.CD_void;

import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.TypeKind;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Generates Java subclasses whose methods are implemented by OCaml
 *, using the JDK
 * Class-File API.
 *
 * <p>For a superclass S, interfaces I..., and a set of method names to
 * override, the generated class is:
 *
 * <pre>
 * public class S$OCaml$N extends S implements I... {
 *   public Object __ocamlHandler;
 *   // one per accessible constructor of S:
 *   public S$OCaml$N(Object handler, P1 p1, ...) { this.__ocamlHandler = handler; super(p1, ...); }
 *   // one per overridden method (named, or abstract):
 *   public R m(P1 p1, ...) { return (R) JavaCallbacks.dispatch(__ocamlHandler, this, "m", new Object[]{p1, ...}, R.class); }
 *   // for each overridden non-abstract method, a bridge to the superclass version:
 *   public R super$m(P1 p1, ...) { return super.m(p1, ...); }
 * }
 * </pre>
 */
public final class SubclassGenerator {
    private SubclassGenerator() {}

    private static final String HANDLER_FIELD = "__ocamlHandler";
    private static final ClassDesc CD_CALLBACKS = ClassDesc.of(JavaCallbacks.class.getName());
    private static final MethodTypeDesc DISPATCH_TYPE = MethodTypeDesc.of(CD_Object,
            CD_Object, CD_Object, CD_String, CD_Object.arrayType(), CD_Class);
    private static final AtomicInteger COUNTER = new AtomicInteger();

    private record Key(Class<?> superclass, List<Class<?>> interfaces, Set<String> overrides) {}

    private static final Map<Key, Class<?>> CACHE = new ConcurrentHashMap<>();

    /** Generated classes are defined by this loader, which sees the application classpath. */
    private static final class Loader extends ClassLoader {
        Loader(ClassLoader parent) {
            super(parent);
        }

        Class<?> define(String name, byte[] bytes) {
            return defineClass(name, bytes, 0, bytes.length);
        }
    }

    public static Class<?> subclass(Class<?> superclass, List<Class<?>> interfaces, Set<String> overrides) {
        Key key = new Key(superclass, List.copyOf(interfaces), Set.copyOf(overrides));
        return CACHE.computeIfAbsent(key, k -> generate(superclass, interfaces, overrides));
    }

    /** Instantiates a generated subclass, choosing the superclass constructor that matches args. */
    public static Object instantiate(Class<?> generated, Object handler, Object[] args) throws Throwable {
        Constructor<?> best = null;
        Object[] converted = null;
        for (Constructor<?> c : generated.getConstructors()) {
            Class<?>[] p = c.getParameterTypes();
            if (p.length != args.length + 1) continue;
            Object[] full = new Object[args.length + 1];
            full[0] = handler;
            boolean ok = true;
            for (int i = 0; i < args.length; i++) {
                Object v = JavaInterop.convert(args[i], p[i + 1]);
                if (v == null ? p[i + 1].isPrimitive() : !JavaInterop.box(p[i + 1]).isInstance(v)) {
                    ok = false;
                    break;
                }
                full[i + 1] = v;
            }
            if (ok) {
                best = c;
                converted = full;
                break;
            }
        }
        if (best == null) {
            throw new JavaInterop.NoSuchMember("no constructor of " + generated.getSuperclass().getName()
                    + " accepts " + args.length + " argument(s)");
        }
        try {
            return best.newInstance(converted);
        } catch (java.lang.reflect.InvocationTargetException e) {
            throw e.getCause();
        }
    }

    private static Class<?> generate(Class<?> superclass, List<Class<?>> interfaces, Set<String> overrides) {
        if (Modifier.isFinal(superclass.getModifiers()) || superclass.isInterface()) {
            throw new JavaInterop.NoSuchMember("cannot subclass " + superclass.getName());
        }
        String name = superclass.getName().startsWith("java.")
                ? "org.ocaml4j.generated." + superclass.getSimpleName() + "$OCaml$" + COUNTER.incrementAndGet()
                : superclass.getName() + "$OCaml$" + COUNTER.incrementAndGet();
        ClassDesc self = ClassDesc.of(name);
        ClassDesc superDesc = desc(superclass);

        Map<String, Method> toOverride = methodsToOverride(superclass, interfaces, overrides);

        byte[] bytes = ClassFile.of().build(self, cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_SUPER);
            cb.withSuperclass(superDesc);
            cb.withInterfaceSymbols(interfaces.stream().map(SubclassGenerator::desc).toList());
            cb.withField(HANDLER_FIELD, CD_Object, ClassFile.ACC_PUBLIC);

            for (Constructor<?> c : superclass.getDeclaredConstructors()) {
                int mods = c.getModifiers();
                if (!(Modifier.isPublic(mods) || Modifier.isProtected(mods))) continue;
                Class<?>[] params = c.getParameterTypes();
                List<ClassDesc> ps = new ArrayList<>();
                ps.add(CD_Object);
                for (Class<?> p : params) ps.add(desc(p));
                cb.withMethod("<init>", MethodTypeDesc.of(CD_void, ps), ClassFile.ACC_PUBLIC, mb -> mb.withCode(code -> {
                    code.aload(0);
                    code.aload(1);
                    code.putfield(self, HANDLER_FIELD, CD_Object);
                    code.aload(0);
                    int slot = 2;
                    for (Class<?> p : params) {
                        TypeKind k = TypeKind.from(desc(p));
                        code.loadLocal(k, slot);
                        slot += k.slotSize();
                    }
                    code.invokespecial(superDesc, "<init>", MethodTypeDesc.of(CD_void,
                            Arrays.stream(params).map(SubclassGenerator::desc).toList()));
                    code.return_();
                }));
            }

            for (Method m : toOverride.values()) {
                Class<?>[] params = m.getParameterTypes();
                Class<?> ret = m.getReturnType();
                MethodTypeDesc mtd = MethodTypeDesc.of(desc(ret),
                        Arrays.stream(params).map(SubclassGenerator::desc).toList());
                int flags = ClassFile.ACC_PUBLIC;
                cb.withMethod(m.getName(), mtd, flags, mb -> mb.withCode(code -> {
                    code.aload(0);
                    code.getfield(self, HANDLER_FIELD, CD_Object);
                    code.aload(0);
                    code.ldc(m.getName());
                    code.loadConstant(params.length);
                    code.anewarray(CD_Object);
                    int slot = 1;
                    for (int i = 0; i < params.length; i++) {
                        code.dup();
                        code.loadConstant(i);
                        TypeKind k = TypeKind.from(desc(params[i]));
                        code.loadLocal(k, slot);
                        box(code, params[i]);
                        code.aastore();
                        slot += k.slotSize();
                    }
                    if (ret.isPrimitive()) {
                        code.getstatic(desc(JavaInterop.box(ret)), "TYPE", CD_Class);
                    } else {
                        code.ldc(desc(ret));
                    }
                    code.invokestatic(CD_CALLBACKS, "dispatch", DISPATCH_TYPE);
                    unboxAndReturn(code, ret);
                }));
                if (!Modifier.isAbstract(m.getModifiers()) && !m.getDeclaringClass().isInterface()) {
                    cb.withMethod("super$" + m.getName(), mtd, ClassFile.ACC_PUBLIC, mb -> mb.withCode(code -> {
                        code.aload(0);
                        int slot = 1;
                        for (Class<?> p : params) {
                            TypeKind k = TypeKind.from(desc(p));
                            code.loadLocal(k, slot);
                            slot += k.slotSize();
                        }
                        code.invokespecial(superDesc, m.getName(), mtd);
                        code.return_(TypeKind.from(desc(ret)));
                    }));
                }
            }
        });
        ClassLoader parent = ClassLoader.getSystemClassLoader();
        return new Loader(parent).define(name, bytes);
    }

    /** Overridable methods with the given names, plus all abstract methods, keyed by name and descriptor. */
    private static Map<String, Method> methodsToOverride(Class<?> superclass, List<Class<?>> interfaces,
                                                         Set<String> names) {
        Map<String, Method> out = new LinkedHashMap<>();
        List<Class<?>> types = new ArrayList<>();
        types.add(superclass);
        types.addAll(interfaces);
        for (Class<?> t : types) {
            for (Class<?> c = t; c != null; c = c.getSuperclass()) {
                collect(c, names, out);
                for (Class<?> i : allInterfaces(c)) collect(i, names, out);
            }
        }
        // Drop abstract methods that a concrete superclass method already implements.
        out.values().removeIf(m -> Modifier.isAbstract(m.getModifiers()) && !names.contains(m.getName())
                && hasConcrete(superclass, m));
        return out;
    }

    private static boolean hasConcrete(Class<?> c, Method m) {
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            try {
                Method found = k.getDeclaredMethod(m.getName(), m.getParameterTypes());
                if (!Modifier.isAbstract(found.getModifiers())) return true;
            } catch (NoSuchMethodException ignored) {
                // keep looking
            }
        }
        return false;
    }

    private static List<Class<?>> allInterfaces(Class<?> c) {
        List<Class<?>> out = new ArrayList<>();
        for (Class<?> i : c.getInterfaces()) {
            out.add(i);
            out.addAll(allInterfaces(i));
        }
        return out;
    }

    private static void collect(Class<?> c, Set<String> names, Map<String, Method> out) {
        for (Method m : c.getDeclaredMethods()) {
            int mods = m.getModifiers();
            if (Modifier.isStatic(mods) || Modifier.isFinal(mods) || Modifier.isPrivate(mods)) continue;
            if (!(Modifier.isPublic(mods) || Modifier.isProtected(mods))) continue;
            if (m.isBridge() || m.isSynthetic()) continue;
            if (!names.contains(m.getName()) && !Modifier.isAbstract(mods)) continue;
            String key = m.getName() + MethodTypeDesc.of(desc(m.getReturnType()),
                    Arrays.stream(m.getParameterTypes()).map(SubclassGenerator::desc).toList()).descriptorString();
            out.putIfAbsent(key, m);
        }
    }

    static ClassDesc desc(Class<?> c) {
        return c.describeConstable().orElseThrow();
    }

    private static void box(CodeBuilder code, Class<?> p) {
        if (!p.isPrimitive()) return;
        Class<?> boxed = JavaInterop.box(p);
        code.invokestatic(desc(boxed), "valueOf", MethodTypeDesc.of(desc(boxed), desc(p)));
    }

    private static void unboxAndReturn(CodeBuilder code, Class<?> ret) {
        if (ret == void.class) {
            code.pop();
            code.return_();
            return;
        }
        if (!ret.isPrimitive()) {
            code.checkcast(desc(ret));
            code.areturn();
            return;
        }
        Class<?> boxed = JavaInterop.box(ret);
        code.checkcast(desc(boxed));
        code.invokevirtual(desc(boxed), ret.getName() + "Value", MethodTypeDesc.of(desc(ret)));
        code.return_(TypeKind.from(desc(ret)));
    }
}
