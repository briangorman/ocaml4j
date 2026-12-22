package org.ocaml4j.core;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.charset.StandardCharsets;

import org.ocaml4j.core.prims.JvmPrims;

/**
 * A Java member (method, constructor or field) bound exactly by class, name and
 * descriptor, used by typed bindings. Resolution happens once, on
 * first use; after that a call is a {@link MethodHandle} invocation with
 * conversions fixed by a spec string, with no overload resolution.
 *
 * <p>Spec: one code per parameter, then ':' and the result code. Codes:
 * Z boolean, B byte, C char, S short, I int (OCaml int); J long (int64);
 * F float, D double (OCaml float); T String (OCaml string), t nullable String
 * (string option); O object (Jvm.obj), o nullable object (option); V void
 * (unit, result only). A parameter prefixed with '*' is a varargs array given
 * as an OCaml list of elements with that code. X (parameter only): the OCaml value itself.
 *
 * <p>Kind {@code fun} makes a functional interface from an OCaml function: CLASS is the interface,
 * NAME and DESCRIPTOR its abstract method, SPEC that method's conversions (Java arguments to OCaml,
 * the OCaml result to Java). The primitive takes the function and returns the instance.
 */
public final class JavaMember {
    public static final int VIRTUAL = 0, STATIC = 1, CONSTRUCTOR = 2, GET_FIELD = 3, PUT_FIELD = 4,
            GET_STATIC = 5, PUT_STATIC = 6, FUNCTION = 7;

    private final String className;
    private final String name;
    private final String descriptor;
    private final int kind;
    private final char[] params;
    private final boolean[] varargs;
    private final char result;
    private volatile MethodHandle handle;
    /** The member's own handle (fixed arity, its Java types), set by resolve. */
    private MethodHandle exact;
    private Class<?>[] varargComponent;
    /** For FUNCTION: the conversions of the interface method's arguments and result. */
    private final char[] fnParams;
    private final char fnResult;

    public JavaMember(String className, String name, String descriptor, int kind, String spec) {
        this.className = className;
        this.name = name;
        this.descriptor = descriptor;
        this.kind = kind;
        int colon = spec.indexOf(':');
        String p = spec.substring(0, colon);
        int n = 0;
        for (int i = 0; i < p.length(); i++) if (p.charAt(i) != '*') n++;
        char[] ps = new char[n];
        boolean[] va = new boolean[n];
        for (int i = 0, k = 0; i < p.length(); i++) {
            if (p.charAt(i) == '*') {
                va[k] = true;
            } else {
                ps[k++] = p.charAt(i);
            }
        }
        if (kind == FUNCTION) {
            // the primitive itself: the OCaml function to the interface's instance
            fnParams = ps;
            fnResult = spec.charAt(colon + 1);
            params = new char[] {'X'};
            varargs = new boolean[1];
            result = 'O';
        } else {
            fnParams = null;
            fnResult = 0;
            params = ps;
            varargs = va;
            result = spec.charAt(colon + 1);
        }
    }

    /** Whether binding the member needs the runtime (a function adapter calls back into it). */
    public boolean needsRuntime() {
        return kind == FUNCTION;
    }

    @Override
    public String toString() {
        return className + "." + name + descriptor;
    }

    /** Prefix of primitive names that name a Java member (typed bindings). */
    public static final String PRIMITIVE_PREFIX = "jvm:";

    private static final String[] KINDS = {"virtual", "static", "new", "get", "put", "getstatic", "putstatic", "fun"};

    /**
     * The primitive name of a member: {@code jvm:KIND CLASS NAME DESCRIPTOR SPEC}, fields separated
     * by single spaces, KIND one of virtual, static, new, get, put, getstatic, putstatic, CLASS a
     * binary name. Bindings declare members as {@code external}s with this name, so ocamlc records
     * it like a C primitive, the interpreter binds it per call site, and a compiler sees the member.
     */
    public static String primitiveName(String className, String name, String descriptor, int kind, String spec) {
        return PRIMITIVE_PREFIX + KINDS[kind] + " " + className + " " + name + " " + descriptor + " " + spec;
    }

    /** The member a primitive name denotes ({@link #primitiveName}). */
    public static JavaMember ofPrimitiveName(String primitive) {
        String[] f = primitive.substring(PRIMITIVE_PREFIX.length()).split(" ");
        int kind = java.util.Arrays.asList(KINDS).indexOf(f.length == 5 ? f[0] : "");
        if (kind < 0 || f[4].indexOf(':') < 0) {
            throw new OCamlFatalError("malformed Java member primitive: " + primitive);
        }
        return new JavaMember(f[1], f[2], f[3], kind, f[4]);
    }

    /** The number of OCaml arguments (a member with no parameters takes unit). */
    public int ocamlArity() {
        return Math.max(1, params.length);
    }

    /** Invokes with the arguments of the primitive's OCaml external (unit for none). */
    public Object invokePrimitive(OCamlRuntime rt, Object[] args) {
        return invoke(rt, params.length == 0 ? NO_ARGS : args);
    }

    private static final Object[] NO_ARGS = new Object[0];

    // For call sites that compile the call inline (runtime module, JavaCall).

    /** The bound member: arguments as an array of Java values, result a Java value. */
    public MethodHandle handle() {
        return resolve(null);
    }

    /** Conversion codes of the parameters (see the class comment). */
    public char[] paramCodes() {
        return params.clone();
    }

    public char resultCode() {
        return result;
    }

    /** Whether any parameter is a varargs list (converted to an array of the component type). */
    public boolean hasVarargs() {
        for (boolean v : varargs) if (v) return true;
        return false;
    }

    /** OCaml value to Java value by code (not varargs). */
    public static Object toJavaValue(Object v, char code) {
        return toJava(v, code);
    }

    /** Java value to OCaml value by code. */
    public static Object toOCamlValue(OCamlRuntime rt, Object r, char code) {
        return toOCaml(rt, r, code);
    }

    private MethodHandle resolve(OCamlRuntime rt) {
        MethodHandle h = handle;
        if (h != null) return h;
        synchronized (this) {
            if (handle != null) return handle;
            try {
                Class<?> c = JavaInterop.findClass(className);
                // A full lookup (not publicLookup) so caller-sensitive methods such as
                // DriverManager.getConnection can be bound; only public members are requested.
                MethodHandles.Lookup l = MethodHandles.lookup();
                ClassLoader loader = c.getClassLoader() != null ? c.getClassLoader() : ClassLoader.getSystemClassLoader();
                MethodHandle mh;
                Class<?>[] ptypes;
                switch (kind) {
                    case FUNCTION -> {
                        if (rt == null) throw new OCamlFatalError("function adapter bound without a runtime: " + this);
                        MethodType mt = MethodType.fromMethodDescriptorString(descriptor, loader);
                        ptypes = new Class<?>[] {Object.class};
                        mh = JavaCallbacks.functionFactory(rt, c, mt, fnParams, fnResult);
                    }
                    case VIRTUAL, STATIC, CONSTRUCTOR -> {
                        MethodType mt = MethodType.fromMethodDescriptorString(descriptor, loader);
                        ptypes = mt.parameterArray();
                        mh = switch (kind) {
                            case VIRTUAL -> l.findVirtual(c, name, mt);
                            case STATIC -> l.findStatic(c, name, mt);
                            default -> l.findConstructor(c, mt);
                        };
                    }
                    default -> {
                        Class<?> ft = MethodType.fromMethodDescriptorString("()" + descriptor, loader).returnType();
                        ptypes = new Class<?>[] {ft};
                        mh = switch (kind) {
                            case GET_FIELD -> l.findGetter(c, name, ft);
                            case PUT_FIELD -> l.findSetter(c, name, ft);
                            case GET_STATIC -> l.findStaticGetter(c, name, ft);
                            default -> l.findStaticSetter(c, name, ft);
                        };
                    }
                }
                varargComponent = new Class<?>[params.length];
                int offset = (kind == VIRTUAL || kind == GET_FIELD || kind == PUT_FIELD) ? 1 : 0;
                for (int i = 0; i < params.length; i++) {
                    if (varargs[i]) varargComponent[i] = ptypes[i - offset].getComponentType();
                }
                // Varargs methods come back as varargs collectors; asType would then wrap the array we pass.
                mh = mh.asFixedArity();
                exact = mh;
                int arity = mh.type().parameterCount();
                h = mh.asType(mh.type().generic()).asSpreader(Object[].class, arity)
                        .asType(MethodType.methodType(Object.class, Object[].class));
                handle = h;
                return h;
            } catch (ReflectiveOperationException e) {
                throw MlError.failure("Jvm: cannot bind " + this + ": " + e);
            }
        }
    }

    /** Invokes with OCaml arguments (a block of values in spec order); returns an OCaml value. */
    public Object invoke(OCamlRuntime rt, Object[] args) {
        InteropProfile profile = rt.interopProfile;
        long start = profile == null ? 0 : System.nanoTime();
        MethodHandle h = resolve(rt);
        Object[] java = new Object[args.length];
        for (int i = 0; i < args.length; i++) {
            java[i] = varargs[i] ? toJavaArray(args[i], params[i], varargComponent[i]) : toJava(args[i], params[i]);
        }
        Object r;
        long beforeInvoke = profile == null ? 0 : System.nanoTime();
        long afterInvoke;
        try {
            r = (Object) h.invokeExact(java);
        } catch (Throwable t) {
            throw JvmPrims.javaExceptionOf(rt, t);
        } finally {
            afterInvoke = profile == null ? 0 : System.nanoTime();
        }
        Object converted = toOCaml(rt, r, result);
        if (profile != null) profile.record(System.nanoTime() - start, afterInvoke - beforeInvoke);
        return converted;
    }

    // ------------------------------------------------------------------ compiled code

    private static final MethodHandle TO_JAVA, TO_JAVA_ARRAY, TO_OCAML, RETHROW;

    static {
        try {
            MethodHandles.Lookup l = MethodHandles.lookup();
            TO_JAVA = l.findStatic(JavaMember.class, "toJava", MethodType.methodType(Object.class, Object.class, char.class));
            TO_JAVA_ARRAY = l.findStatic(JavaMember.class, "toJavaArray",
                    MethodType.methodType(Object.class, Object.class, char.class, Class.class));
            TO_OCAML = l.findStatic(JavaMember.class, "toOCaml",
                    MethodType.methodType(Object.class, OCamlRuntime.class, Object.class, char.class));
            RETHROW = l.findStatic(JavaMember.class, "rethrow",
                    MethodType.methodType(Object.class, OCamlRuntime.class, Throwable.class));
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private static Object rethrow(OCamlRuntime rt, Throwable t) {
        throw JvmPrims.javaExceptionOf(rt, t);
    }

    /**
     * The member as a handle on OCaml values, for code compiled by ocamljc: the
     * primitive's OCaml arguments (unit for a member with no parameters) to its OCaml result,
     * with the conversions of {@link #invoke} and its exception mapping fused in, so that the JIT
     * compiles a call through a constant handle to the conversions and the Java call itself.
     */
    public MethodHandle ocamlHandle(OCamlRuntime rt) {
        resolve(rt);
        MethodHandle h = exact;
        Class<?>[] ptypes = h.type().parameterArray();
        MethodHandle[] filters = new MethodHandle[ptypes.length];
        for (int i = 0; i < ptypes.length; i++) {
            MethodHandle f = varargs[i]
                    ? MethodHandles.insertArguments(TO_JAVA_ARRAY, 1, params[i], varargComponent[i])
                    : MethodHandles.insertArguments(TO_JAVA, 1, params[i]);
            filters[i] = f.asType(MethodType.methodType(ptypes[i], Object.class));
        }
        h = MethodHandles.filterArguments(h, 0, filters);
        h = h.asType(h.type().changeReturnType(Object.class)); // void: null
        h = MethodHandles.filterReturnValue(h,
                MethodHandles.insertArguments(MethodHandles.insertArguments(TO_OCAML, 2, result), 0, rt));
        if (params.length == 0) h = MethodHandles.dropArguments(h, 0, Object.class); // the unit argument
        MethodHandle handler = MethodHandles.dropArguments(RETHROW.bindTo(rt), 1, h.type().parameterArray());
        h = MethodHandles.catchException(h, Throwable.class, handler);
        return h.asType(MethodType.genericMethodType(h.type().parameterCount()));
    }

    // ------------------------------------------------------------------ conversions

    private static long smallInt(Object v, long min, long max, String what) {
        long n = (Long) v;
        if (n < min || n > max) throw MlError.invalidArgument("Jvm: " + n + " does not fit in a Java " + what);
        return n;
    }

    static Object toJava(Object v, char code) {
        return switch (code) {
            case 'Z' -> Values.isTrue(v);
            case 'B' -> (byte) smallInt(v, Byte.MIN_VALUE, 255, "byte");
            case 'C' -> (char) smallInt(v, 0, Character.MAX_VALUE, "char");
            case 'S' -> (short) smallInt(v, Short.MIN_VALUE, Short.MAX_VALUE, "short");
            case 'I' -> (int) smallInt(v, Integer.MIN_VALUE, Integer.MAX_VALUE, "int");
            case 'J' -> ((Int64Box) v).value;
            case 'F' -> (float) (double) (Double) v;
            case 'D' -> (Double) v;
            case 'T' -> new String(((MlString) v).bytes, StandardCharsets.UTF_8);
            case 't' -> v instanceof Block b ? toJava(b.get(0), 'T') : null;
            case 'O' -> ((JavaRef) v).target;
            case 'o' -> v instanceof Block b ? ((JavaRef) b.get(0)).target : null;
            case 'X' -> v;
            default -> throw new OCamlFatalError("bad conversion code " + code);
        };
    }

    private static Object toJavaArray(Object list, char code, Class<?> component) {
        java.util.List<Object> items = new java.util.ArrayList<>();
        for (Object l = list; l instanceof Block cell; l = cell.get(1)) items.add(toJava(cell.get(0), code));
        Object array = java.lang.reflect.Array.newInstance(component, items.size());
        for (int i = 0; i < items.size(); i++) java.lang.reflect.Array.set(array, i, items.get(i));
        return array;
    }

    static Object toOCaml(OCamlRuntime rt, Object r, char code) {
        switch (code) {
            case 'V':
                return Values.UNIT;
            case 'Z':
                return Values.bool((Boolean) r);
            case 'B':
                return (long) (Byte) r;
            case 'C':
                return (long) (Character) r;
            case 'S':
                return (long) (Short) r;
            case 'I':
                return (long) (Integer) r;
            case 'J':
                return new Int64Box((Long) r);
            case 'F':
                return (double) (Float) r;
            case 'D':
                return r;
            case 'T':
                if (r == null) {
                    throw JvmPrims.javaExceptionOf(rt, new NullPointerException("a String result was null "
                            + "(mark the method nullable in [bindgen] to get an option)"));
                }
                return MlString.of((String) r);
            case 't':
                return r == null ? Values.UNIT : Block.of(0, MlString.of((String) r));
            case 'O':
                return r == null ? JvmPrims.NULL : new JavaRef(r);
            case 'o':
                return r == null ? Values.UNIT : Block.of(0, new JavaRef(r));
            default:
                throw new OCamlFatalError("bad conversion code " + code);
        }
    }

    /** Converts a Java value to OCaml by code; used by typed callbacks. */
    public static Object javaToOCaml(OCamlRuntime rt, Object r, char code) {
        return toOCaml(rt, r, code);
    }

    /** Converts an OCaml value to Java by code; used by typed callbacks. */
    public static Object ocamlToJava(Object v, char code) {
        return code == 'V' ? null : toJava(v, code);
    }
}
