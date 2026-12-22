package org.ocaml4j.core;

import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Reflection-based access to Java from OCaml: class lookup, overload
 * resolution, argument conversion and invocation. Used by the caml_jvm_*
 * primitives. Independent of Truffle.
 *
 * <p>Arguments arrive as Java objects (already unwrapped from {@link JavaRef}).
 * OCaml ints arrive as {@link Long}, floats as {@link Double}. Overload
 * resolution picks the applicable method with the lowest conversion cost:
 * an exact or widening match costs 0, narrowing a {@link Long} to
 * int/short/byte/char costs 1 (with a range check), boxing is free.
 */
public final class JavaInterop {
    private JavaInterop() {}

    private record Key(Class<?> owner, String name, boolean isStatic, List<Class<?>> argTypes) {}

    private static final Map<Key, Executable> CACHE = new ConcurrentHashMap<>();
    private static final Map<String, Class<?>> CLASSES = new ConcurrentHashMap<>();

    /** Thrown when no method or constructor matches. */
    public static final class NoSuchMember extends RuntimeException {
        private static final long serialVersionUID = 1L;

        NoSuchMember(String message) {
            super(message);
        }
    }

    public static Class<?> findClass(String name) {
        Class<?> c = CLASSES.get(name);
        if (c != null) return c;
        c = switch (name) {
            case "int" -> int.class;
            case "long" -> long.class;
            case "double" -> double.class;
            case "float" -> float.class;
            case "boolean" -> boolean.class;
            case "byte" -> byte.class;
            case "short" -> short.class;
            case "char" -> char.class;
            case "void" -> void.class;
            default -> null;
        };
        if (c == null) {
            ClassLoader[] loaders = {Thread.currentThread().getContextClassLoader(),
                    ClassLoader.getSystemClassLoader(), JavaInterop.class.getClassLoader()};
            for (ClassLoader l : loaders) {
                if (l == null) continue;
                try {
                    c = Class.forName(name, true, l);
                    break;
                } catch (ClassNotFoundException ignored) {
                    // try the next loader
                }
            }
        }
        if (c == null) throw MlError.failure("Jvm.find_class: class not found: " + name);
        CLASSES.put(name, c);
        return c;
    }

    // ------------------------------------------------------------------ invocation

    public static Object callStatic(String className, String name, Object[] args) throws Throwable {
        Class<?> owner = findClass(className);
        Method m = (Method) resolve(owner, name, true, args);
        Object[] converted = convertArgs(m, args);
        return invoke(() -> m.invoke(null, converted));
    }

    public static Object call(Object receiver, String name, Object[] args) throws Throwable {
        if (receiver == null) throw MlError.invalidArgument("Jvm.call: null receiver for method " + name);
        Method m = (Method) resolve(receiver.getClass(), name, false, args);
        Object[] converted = convertArgs(m, args);
        return invoke(() -> m.invoke(receiver, converted));
    }

    public static Object construct(String className, Object[] args) throws Throwable {
        Class<?> owner = findClass(className);
        Constructor<?> c = (Constructor<?>) resolve(owner, "<init>", true, args);
        Object[] converted = convertArgs(c, args);
        return invoke(() -> c.newInstance(converted));
    }

    public static Object getField(Object receiver, String name) throws Throwable {
        if (receiver == null) throw MlError.invalidArgument("Jvm.get_field: null receiver for field " + name);
        Field f = field(receiver.getClass(), name, false);
        return invoke(() -> f.get(receiver));
    }

    public static void setField(Object receiver, String name, Object value) throws Throwable {
        if (receiver == null) throw MlError.invalidArgument("Jvm.set_field: null receiver for field " + name);
        Field f = field(receiver.getClass(), name, false);
        Object v = convert(value, f.getType());
        invoke(() -> {
            f.set(receiver, v);
            return null;
        });
    }

    public static Object getStatic(String className, String name) throws Throwable {
        Field f = field(findClass(className), name, true);
        return invoke(() -> f.get(null));
    }

    public static void setStatic(String className, String name, Object value) throws Throwable {
        Field f = field(findClass(className), name, true);
        Object v = convert(value, f.getType());
        invoke(() -> {
            f.set(null, v);
            return null;
        });
    }

    private interface Invocation {
        Object run() throws Exception;
    }

    private static Object invoke(Invocation inv) throws Throwable {
        try {
            return inv.run();
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    private static Field field(Class<?> owner, String name, boolean isStatic) {
        try {
            Field f = owner.getField(name);
            if (Modifier.isStatic(f.getModifiers()) != isStatic) {
                throw new NoSuchMember((isStatic ? "static " : "instance ") + "field not found: "
                        + owner.getName() + "." + name);
            }
            return f;
        } catch (NoSuchFieldException e) {
            throw new NoSuchMember("field not found: " + owner.getName() + "." + name);
        }
    }

    // ------------------------------------------------------------------ overload resolution

    private static Executable resolve(Class<?> owner, String name, boolean isStatic, Object[] args) {
        List<Class<?>> argTypes = new ArrayList<>(args.length);
        for (Object a : args) argTypes.add(a == null ? null : a.getClass());
        Key key = new Key(owner, name, isStatic, argTypes);
        Executable cached = CACHE.get(key);
        if (cached != null) return cached;

        Executable[] candidates;
        if (name.equals("<init>")) {
            candidates = owner.getConstructors();
        } else {
            candidates = Arrays.stream(owner.getMethods())
                    .filter(m -> m.getName().equals(name) && Modifier.isStatic(m.getModifiers()) == isStatic)
                    .toArray(Executable[]::new);
        }
        Executable best = null;
        int bestCost = Integer.MAX_VALUE;
        for (Executable e : candidates) {
            int cost = cost(e, args);
            if (cost < 0) continue;
            if (cost < bestCost || (cost == bestCost && best != null && moreSpecific(e, best))) {
                best = e;
                bestCost = cost;
            }
        }
        if (best == null) {
            String what = name.equals("<init>") ? "constructor " + owner.getName()
                    : (isStatic ? "static method " : "method ") + owner.getName() + "." + name;
            throw new NoSuchMember("no " + what + " accepts arguments " + describe(args));
        }
        if (best instanceof Method m) best = accessible(m);
        CACHE.put(key, best);
        return best;
    }

    private static String describe(Object[] args) {
        StringBuilder sb = new StringBuilder("(");
        for (int i = 0; i < args.length; i++) {
            if (i > 0) sb.append(", ");
            sb.append(args[i] == null ? "null" : args[i].getClass().getSimpleName());
        }
        return sb.append(')').toString();
    }

    /** Finds a version of the method declared in a public class or interface, so it can be invoked. */
    private static Method accessible(Method m) {
        if (Modifier.isPublic(m.getDeclaringClass().getModifiers()) && m.getDeclaringClass().getModule().isExported(
                packageName(m.getDeclaringClass()))) {
            return m;
        }
        Method found = findPublic(m.getDeclaringClass(), m.getName(), m.getParameterTypes());
        return found != null ? found : m;
    }

    private static String packageName(Class<?> c) {
        return c.getPackageName();
    }

    private static Method findPublic(Class<?> c, String name, Class<?>[] params) {
        if (c == null) return null;
        if (Modifier.isPublic(c.getModifiers()) && c.getModule().isExported(c.getPackageName())) {
            try {
                return c.getMethod(name, params);
            } catch (NoSuchMethodException ignored) {
                // a generic method the class specialises (Map.put(Object, Object) for a
                // private class's put(String, String)): a declaration taking wider types
                for (Method m : c.getMethods()) {
                    if (!m.getName().equals(name) || m.getParameterCount() != params.length
                            || Modifier.isStatic(m.getModifiers())) continue;
                    Class<?>[] ps = m.getParameterTypes();
                    boolean wider = true;
                    for (int i = 0; i < ps.length && wider; i++) wider = box(ps[i]).isAssignableFrom(box(params[i]));
                    if (wider) return m;
                }
            }
        }
        for (Class<?> i : c.getInterfaces()) {
            Method m = findPublic(i, name, params);
            if (m != null) return m;
        }
        return findPublic(c.getSuperclass(), name, params);
    }

    private static boolean moreSpecific(Executable a, Executable b) {
        Class<?>[] pa = a.getParameterTypes();
        Class<?>[] pb = b.getParameterTypes();
        if (pa.length != pb.length) return false;
        for (int i = 0; i < pa.length; i++) {
            if (!box(pb[i]).isAssignableFrom(box(pa[i]))) return false;
        }
        return true;
    }

    /** Conversion cost of passing args to e, or -1 if not applicable. */
    private static int cost(Executable e, Object[] args) {
        Class<?>[] params = e.getParameterTypes();
        if (e.isVarArgs()) {
            if (args.length < params.length - 1) return -1;
            if (args.length == params.length && fits(args[args.length - 1], params[params.length - 1]) >= 0) {
                return fixedCost(params, args, params.length);
            }
            int fixed = fixedCost(params, args, params.length - 1);
            if (fixed < 0) return -1;
            Class<?> component = params[params.length - 1].getComponentType();
            int total = fixed + 10;
            for (int i = params.length - 1; i < args.length; i++) {
                int c = fits(args[i], component);
                if (c < 0) return -1;
                total += c;
            }
            return total;
        }
        if (params.length != args.length) return -1;
        return fixedCost(params, args, params.length);
    }

    private static int fixedCost(Class<?>[] params, Object[] args, int n) {
        int total = 0;
        for (int i = 0; i < n; i++) {
            int c = fits(args[i], params[i]);
            if (c < 0) return -1;
            total += c;
        }
        return total;
    }

    /** Cost of passing value v as parameter type p, or -1 if not possible. */
    private static int fits(Object v, Class<?> p) {
        if (v == null) return p.isPrimitive() ? -1 : 0;
        Class<?> bp = box(p);
        if (bp.isInstance(v)) return 0;
        if (v instanceof Long l) {
            if (bp == Integer.class) return (l >= Integer.MIN_VALUE && l <= Integer.MAX_VALUE) ? 1 : -1;
            if (bp == Short.class) return (l >= Short.MIN_VALUE && l <= Short.MAX_VALUE) ? 2 : -1;
            if (bp == Byte.class) return (l >= Byte.MIN_VALUE && l <= Byte.MAX_VALUE) ? 3 : -1;
            if (bp == Character.class) return (l >= 0 && l <= Character.MAX_VALUE) ? 4 : -1;
            if (bp == Double.class || bp == Float.class) return 5;
            if (bp == Object.class || bp == Number.class) return 0;
            return -1;
        }
        if (v instanceof Integer i) {
            if (bp == Long.class) return 0;
            if (bp == Double.class || bp == Float.class) return 2;
            if (bp == Short.class) return (i >= Short.MIN_VALUE && i <= Short.MAX_VALUE) ? 1 : -1;
            if (bp == Byte.class) return (i >= Byte.MIN_VALUE && i <= Byte.MAX_VALUE) ? 1 : -1;
            return -1;
        }
        if (v instanceof Double) {
            if (bp == Float.class) return 1;
            return -1;
        }
        if (v instanceof Float && bp == Double.class) return 0;
        if (v instanceof String s && (bp == Character.class) && s.length() == 1) return 3;
        return -1;
    }

    static Class<?> box(Class<?> c) {
        if (!c.isPrimitive()) return c;
        if (c == int.class) return Integer.class;
        if (c == long.class) return Long.class;
        if (c == double.class) return Double.class;
        if (c == float.class) return Float.class;
        if (c == boolean.class) return Boolean.class;
        if (c == byte.class) return Byte.class;
        if (c == short.class) return Short.class;
        if (c == char.class) return Character.class;
        return Void.class;
    }

    private static Object[] convertArgs(Executable e, Object[] args) {
        Class<?>[] params = e.getParameterTypes();
        if (e.isVarArgs() && !(args.length == params.length
                && fits(args[args.length - 1], params[params.length - 1]) >= 0)) {
            int fixed = params.length - 1;
            Object[] out = new Object[params.length];
            for (int i = 0; i < fixed; i++) out[i] = convert(args[i], params[i]);
            Class<?> component = params[fixed].getComponentType();
            Object array = java.lang.reflect.Array.newInstance(component, args.length - fixed);
            for (int i = fixed; i < args.length; i++) {
                java.lang.reflect.Array.set(array, i - fixed, convert(args[i], component));
            }
            out[fixed] = array;
            return out;
        }
        Object[] out = new Object[args.length];
        for (int i = 0; i < args.length; i++) out[i] = convert(args[i], params[i]);
        return out;
    }

    /** Converts an argument to the exact type expected by a parameter. */
    public static Object convert(Object v, Class<?> p) {
        if (v == null) return null;
        Class<?> bp = box(p);
        if (bp.isInstance(v)) return v;
        if (v instanceof Number n) {
            if (bp == Integer.class) return n.intValue();
            if (bp == Long.class) return n.longValue();
            if (bp == Short.class) return n.shortValue();
            if (bp == Byte.class) return n.byteValue();
            if (bp == Double.class) return n.doubleValue();
            if (bp == Float.class) return n.floatValue();
            if (bp == Character.class) return (char) n.intValue();
        }
        if (v instanceof String s && bp == Character.class && s.length() == 1) return s.charAt(0);
        return v;
    }
}
