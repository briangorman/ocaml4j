package org.ocaml4j.core.prims;

import java.nio.charset.StandardCharsets;
import java.util.Objects;

import org.ocaml4j.core.Block;
import org.ocaml4j.core.Int32Box;
import org.ocaml4j.core.Int64Box;
import org.ocaml4j.core.JavaInterop;
import org.ocaml4j.core.JavaRef;
import org.ocaml4j.core.MlError;
import org.ocaml4j.core.MlString;
import org.ocaml4j.core.OCamlException;
import org.ocaml4j.core.OCamlExit;
import org.ocaml4j.core.OCamlFatalError;
import org.ocaml4j.core.OCamlRuntime;
import org.ocaml4j.core.Primitive;
import org.ocaml4j.core.Values;

/**
 * Java interop primitives behind the OCaml {@code Jvm} module. Java values are
 * passed to OCaml as {@link JavaRef} custom blocks.
 */
public final class JvmPrims {
    private JvmPrims() {}

    public static final JavaRef NULL = new JavaRef(null);

    static Object unwrap(Object v) {
        return ((JavaRef) v).target;
    }

    static JavaRef wrap(Object o) {
        return o == null ? NULL : new JavaRef(o);
    }

    static String str(Object v) {
        return ((MlString) v).toJavaString();
    }

    static Object[] args(Object arr) {
        Object[] fields = ((Block) arr).toArray();
        Object[] out = new Object[fields.length];
        for (int i = 0; i < fields.length; i++) out[i] = unwrap(fields[i]);
        return out;
    }

    /** Public form of {@link #javaException} for other core classes. */
    public static RuntimeException javaExceptionOf(OCamlRuntime rt, Throwable t) {
        return javaException(rt, t);
    }

    /** Converts a Java exception thrown by called code into the OCaml exception Jvm.Java_exception. */
    static RuntimeException javaException(OCamlRuntime rt, Throwable t) {
        if (t instanceof OCamlException || t instanceof OCamlExit || t instanceof OCamlFatalError
                || t instanceof MlError) {
            return (RuntimeException) t;
        }
        if (t instanceof JavaInterop.NoSuchMember e) {
            return MlError.failure("Jvm: " + e.getMessage());
        }
        if (t instanceof Error e && !(t instanceof StackOverflowError || t instanceof OutOfMemoryError
                || t instanceof LinkageError || t instanceof AssertionError)) {
            throw e;
        }
        // Callback.register_exception registers the exception constructor (an Object_tag block).
        Object ctor = rt.namedValues.get("Jvm.Java_exception");
        if (ctor instanceof Block b && b.tag == org.ocaml4j.core.Tags.OBJECT) {
            return new OCamlException(Block.of(0, ctor, wrap(t)));
        }
        return MlError.failure("Java exception: " + t);
    }

    @Primitive("caml_jvm_null")
    public static Object nullValue(Object unit) {
        return NULL;
    }

    @Primitive("caml_jvm_is_null")
    public static Object isNull(Object v) {
        return Values.bool(unwrap(v) == null);
    }

    @Primitive("caml_jvm_find_class")
    public static Object findClass(Object name) {
        return wrap(JavaInterop.findClass(str(name)));
    }

    @Primitive("caml_jvm_new")
    public static Object construct(OCamlRuntime rt, Object cls, Object argv) {
        try {
            return wrap(JavaInterop.construct(str(cls), args(argv)));
        } catch (Throwable t) {
            throw javaException(rt, t);
        }
    }

    @Primitive("caml_jvm_call")
    public static Object call(OCamlRuntime rt, Object receiver, Object name, Object argv) {
        try {
            return wrap(JavaInterop.call(unwrap(receiver), str(name), args(argv)));
        } catch (Throwable t) {
            throw javaException(rt, t);
        }
    }

    @Primitive("caml_jvm_call_static")
    public static Object callStatic(OCamlRuntime rt, Object cls, Object name, Object argv) {
        try {
            return wrap(JavaInterop.callStatic(str(cls), str(name), args(argv)));
        } catch (Throwable t) {
            throw javaException(rt, t);
        }
    }

    @Primitive("caml_jvm_get_field")
    public static Object getField(OCamlRuntime rt, Object receiver, Object name) {
        try {
            return wrap(JavaInterop.getField(unwrap(receiver), str(name)));
        } catch (Throwable t) {
            throw javaException(rt, t);
        }
    }

    @Primitive("caml_jvm_set_field")
    public static Object setField(OCamlRuntime rt, Object receiver, Object name, Object value) {
        try {
            JavaInterop.setField(unwrap(receiver), str(name), unwrap(value));
            return Values.UNIT;
        } catch (Throwable t) {
            throw javaException(rt, t);
        }
    }

    @Primitive("caml_jvm_get_static")
    public static Object getStatic(OCamlRuntime rt, Object cls, Object name) {
        try {
            return wrap(JavaInterop.getStatic(str(cls), str(name)));
        } catch (Throwable t) {
            throw javaException(rt, t);
        }
    }

    @Primitive("caml_jvm_set_static")
    public static Object setStatic(OCamlRuntime rt, Object cls, Object name, Object value) {
        try {
            JavaInterop.setStatic(str(cls), str(name), unwrap(value));
            return Values.UNIT;
        } catch (Throwable t) {
            throw javaException(rt, t);
        }
    }

    @Primitive("caml_jvm_instance_of")
    public static Object instanceOf(Object v, Object cls) {
        Object o = unwrap(v);
        return Values.bool(o != null && JavaInterop.findClass(str(cls)).isInstance(o));
    }

    @Primitive("caml_jvm_class_name")
    public static Object className(Object v) {
        Object o = unwrap(v);
        if (o == null) throw MlError.invalidArgument("Jvm.class_name: null");
        return MlString.of(o.getClass().getName());
    }

    @Primitive("caml_jvm_equals")
    public static Object equalsPrim(Object a, Object b) {
        return Values.bool(Objects.equals(unwrap(a), unwrap(b)));
    }

    @Primitive("caml_jvm_same")
    public static Object same(Object a, Object b) {
        return Values.bool(unwrap(a) == unwrap(b));
    }

    @Primitive("caml_jvm_hash_code")
    public static Object hashCodePrim(Object a) {
        return (long) Objects.hashCode(unwrap(a));
    }

    @Primitive("caml_jvm_to_java_string")
    public static Object toJavaString(Object v) {
        return MlString.of(String.valueOf(unwrap(v)));
    }

    // ------------------------------------------------------------------ conversions

    @Primitive("caml_jvm_of_string")
    public static Object ofString(Object s) {
        return wrap(new String(((MlString) s).bytes, StandardCharsets.UTF_8));
    }

    @Primitive("caml_jvm_to_string")
    public static Object toStringPrim(Object v) {
        Object o = unwrap(v);
        if (o instanceof String s) return MlString.of(s);
        if (o instanceof CharSequence cs) return MlString.of(cs.toString());
        if (o == null) throw MlError.invalidArgument("Jvm.to_string: null");
        throw MlError.invalidArgument("Jvm.to_string: not a string: " + o.getClass().getName());
    }

    @Primitive("caml_jvm_of_int")
    public static Object ofInt(Object n) {
        return wrap((Long) n);
    }

    @Primitive("caml_jvm_to_int")
    public static Object toInt(Object v) {
        Object o = unwrap(v);
        if (o instanceof Number n) return Values.wrap(n.longValue());
        if (o instanceof Character c) return (long) c;
        if (o == null) throw MlError.invalidArgument("Jvm.to_int: null");
        throw MlError.invalidArgument("Jvm.to_int: not a number: " + o.getClass().getName());
    }

    @Primitive("caml_jvm_of_int32")
    public static Object ofInt32(Object n) {
        return wrap(((Int32Box) n).value);
    }

    @Primitive("caml_jvm_to_int32")
    public static Object toInt32(Object v) {
        Object o = unwrap(v);
        if (o instanceof Number n) return new Int32Box(n.intValue());
        throw MlError.invalidArgument("Jvm.to_int32: not a number");
    }

    @Primitive("caml_jvm_of_int64")
    public static Object ofInt64(Object n) {
        return wrap(((Int64Box) n).value);
    }

    @Primitive("caml_jvm_to_int64")
    public static Object toInt64(Object v) {
        Object o = unwrap(v);
        if (o instanceof Number n) return new Int64Box(n.longValue());
        throw MlError.invalidArgument("Jvm.to_int64: not a number");
    }

    @Primitive("caml_jvm_of_float")
    public static Object ofFloat(Object d) {
        return wrap((Double) d);
    }

    @Primitive("caml_jvm_to_float")
    public static Object toFloat(Object v) {
        Object o = unwrap(v);
        if (o instanceof Number n) return n.doubleValue();
        if (o == null) throw MlError.invalidArgument("Jvm.to_float: null");
        throw MlError.invalidArgument("Jvm.to_float: not a number: " + o.getClass().getName());
    }

    @Primitive("caml_jvm_of_bool")
    public static Object ofBool(Object b) {
        return wrap(Values.isTrue(b));
    }

    @Primitive("caml_jvm_to_bool")
    public static Object toBool(Object v) {
        Object o = unwrap(v);
        if (o instanceof Boolean b) return Values.bool(b);
        if (o == null) throw MlError.invalidArgument("Jvm.to_bool: null");
        throw MlError.invalidArgument("Jvm.to_bool: not a boolean: " + o.getClass().getName());
    }

    @Primitive("caml_jvm_of_bytes")
    public static Object ofBytes(Object s) {
        return wrap(((MlString) s).bytes.clone());
    }

    @Primitive("caml_jvm_to_bytes")
    public static Object toBytes(Object v) {
        Object o = unwrap(v);
        if (o instanceof byte[] b) return new MlString(b.clone());
        throw MlError.invalidArgument("Jvm.to_bytes: not a byte[]");
    }

    @Primitive("caml_jvm_of_char")
    public static Object ofChar(Object c) {
        return wrap((char) (long) (Long) c);
    }

    @Primitive("caml_jvm_array_length")
    public static Object arrayLength(Object v) {
        Object o = unwrap(v);
        if (o == null || !o.getClass().isArray()) throw MlError.invalidArgument("Jvm.array_length: not an array");
        return (long) java.lang.reflect.Array.getLength(o);
    }

    @Primitive("caml_jvm_array_get")
    public static Object arrayGet(Object v, Object i) {
        Object o = unwrap(v);
        if (o == null || !o.getClass().isArray()) throw MlError.invalidArgument("Jvm.array_get: not an array");
        return wrap(java.lang.reflect.Array.get(o, (int) (long) (Long) i));
    }

    /** Element of a Java array as an OCaml value: primitives converted, references as Jvm.obj. */
    @Primitive("caml_jvm_array_get_typed")
    public static Object arrayGetTyped(Object v, Object i) {
        Object o = unwrap(v);
        int k = (int) (long) (Long) i;
        return switch (o) {
            case int[] a -> (long) a[k];
            case byte[] a -> (long) a[k];
            case short[] a -> (long) a[k];
            case char[] a -> (long) a[k];
            case long[] a -> new Int64Box(a[k]);
            case double[] a -> a[k];
            case float[] a -> (double) a[k];
            case boolean[] a -> Values.bool(a[k]);
            case Object[] a -> wrap(a[k]);
            case null, default -> throw MlError.invalidArgument("Jvm.Array.get: not an array");
        };
    }

    @Primitive("caml_jvm_array_set_typed")
    public static Object arraySetTyped(Object v, Object i, Object x) {
        Object o = unwrap(v);
        int k = (int) (long) (Long) i;
        switch (o) {
            case int[] a -> a[k] = (int) (long) (Long) x;
            case byte[] a -> a[k] = (byte) (long) (Long) x;
            case short[] a -> a[k] = (short) (long) (Long) x;
            case char[] a -> a[k] = (char) (long) (Long) x;
            case long[] a -> a[k] = ((Int64Box) x).value;
            case double[] a -> a[k] = (Double) x;
            case float[] a -> a[k] = (float) (double) (Double) x;
            case boolean[] a -> a[k] = Values.isTrue(x);
            case Object[] a -> a[k] = unwrap(x);
            case null, default -> throw MlError.invalidArgument("Jvm.Array.set: not an array");
        }
        return Values.UNIT;
    }

    @Primitive("caml_jvm_array_create")
    public static Object arrayCreate(Object component, Object n) {
        String c = str(component);
        Class<?> cls = switch (c) {
            case "int" -> int.class;
            case "byte" -> byte.class;
            case "short" -> short.class;
            case "char" -> char.class;
            case "long" -> long.class;
            case "double" -> double.class;
            case "float" -> float.class;
            case "boolean" -> boolean.class;
            default -> JavaInterop.findClass(c);
        };
        return wrap(java.lang.reflect.Array.newInstance(cls, (int) (long) (Long) n));
    }

    @Primitive("caml_jvm_sub_bytes")
    public static Object subBytes(Object v, Object pos, Object len) {
        if (!(unwrap(v) instanceof byte[] b)) throw MlError.invalidArgument("Jvm.Array.sub_bytes: not a byte[]");
        int p = (int) (long) (Long) pos, l = (int) (long) (Long) len;
        if (p < 0 || l < 0 || p + l > b.length) throw MlError.invalidArgument("Jvm.Array.sub_bytes");
        return new MlString(java.util.Arrays.copyOfRange(b, p, p + l));
    }

    @Primitive("caml_jvm_array_of_list")
    public static Object arrayOfList(Object cls, Object list) {
        java.util.List<Object> items = new java.util.ArrayList<>();
        Object l = list;
        while (l instanceof Block cell) {
            items.add(unwrap(cell.get(0)));
            l = cell.get(1);
        }
        Class<?> c = JavaInterop.findClass(str(cls));
        Object array = java.lang.reflect.Array.newInstance(c, items.size());
        for (int i = 0; i < items.size(); i++) {
            java.lang.reflect.Array.set(array, i, JavaInterop.convert(items.get(i), c));
        }
        return wrap(array);
    }

    // ------------------------------------------------------------------ typed bindings (M5)

    @Primitive("caml_jvm_member")
    public static Object member(Object cls, Object name, Object desc, Object kind, Object spec) {
        return new JavaRef(new org.ocaml4j.core.JavaMember(str(cls), str(name), str(desc),
                (int) (long) (Long) kind, str(spec)));
    }

    @Primitive("caml_jvm_invoke")
    public static Object invoke(OCamlRuntime rt, Object member, Object argv) {
        // Arguments come as a list: an array literal of Obj.t whose first element is a float would be
        // built as a flat float array.
        java.util.List<Object> args = new java.util.ArrayList<>(4);
        for (Object l = argv; l instanceof Block cell; l = cell.get(1)) args.add(cell.get(0));
        return ((org.ocaml4j.core.JavaMember) unwrap(member)).invoke(rt, args.toArray());
    }

    /** Typed conversion of a callback argument (Java value in a JavaRef) to OCaml, by spec code. */
    @Primitive("caml_jvm_conv_in")
    public static Object convIn(OCamlRuntime rt, Object code, Object v) {
        return org.ocaml4j.core.JavaMember.javaToOCaml(rt, unwrap(v), (char) ((MlString) code).bytes[0]);
    }

    /** Typed conversion of a callback result (OCaml value) to a Java value in a JavaRef, by spec code. */
    @Primitive("caml_jvm_conv_out")
    public static Object convOut(Object code, Object v) {
        return wrap(org.ocaml4j.core.JavaMember.ocamlToJava(v, (char) ((MlString) code).bytes[0]));
    }

    /**
     * Calls a Java function on OCaml values, unconverted: f is a JavaRef to a
     * java.util.function.Function from an Object[] of OCaml values to an OCaml value. Used by
     * the closures that typed Java facades make from Java functions (ocamlj [java] module).
     */
    @Primitive("caml_jvm_apply_raw")
    @SuppressWarnings("unchecked")
    public static Object applyRaw(OCamlRuntime rt, Object f, Object args) {
        Object[] a = args instanceof Block b ? b.toArray() : new Object[0];
        try {
            return ((java.util.function.Function<Object[], Object>) ((JavaRef) f).target).apply(a);
        } catch (RuntimeException | Error e) {
            throw javaException(rt, e);
        }
    }

    // ------------------------------------------------------------------ Java calling OCaml

    static java.util.List<String> stringList(Object list) {
        java.util.List<String> out = new java.util.ArrayList<>();
        Object l = list;
        while (l instanceof Block cell) {
            out.add(str(cell.get(0)));
            l = cell.get(1);
        }
        return out;
    }

    @Primitive("caml_jvm_implement")
    public static Object implement(OCamlRuntime rt, Object interfaces, Object handler) {
        try {
            java.util.List<String> names = stringList(interfaces);
            Class<?>[] ifaces = new Class<?>[names.size()];
            for (int i = 0; i < ifaces.length; i++) {
                ifaces[i] = JavaInterop.findClass(names.get(i));
                if (!ifaces[i].isInterface()) {
                    throw MlError.invalidArgument("Jvm.implement: not an interface: " + names.get(i));
                }
            }
            return wrap(org.ocaml4j.core.JavaCallbacks.implement(rt, ifaces, handler));
        } catch (Throwable t) {
            throw javaException(rt, t);
        }
    }

    @Primitive("caml_jvm_extend")
    public static Object extend(OCamlRuntime rt, Object superclass, Object interfaces, Object overrides,
                                Object ctorArgs, Object handler) {
        try {
            Class<?> sup = JavaInterop.findClass(str(superclass));
            java.util.List<Class<?>> ifaces = new java.util.ArrayList<>();
            for (String n : stringList(interfaces)) ifaces.add(JavaInterop.findClass(n));
            java.util.Set<String> names = new java.util.LinkedHashSet<>(stringList(overrides));
            Class<?> generated = org.ocaml4j.core.SubclassGenerator.subclass(sup, ifaces, names);
            Object h = new org.ocaml4j.core.JavaCallbacks.Handler(rt, handler);
            return wrap(org.ocaml4j.core.SubclassGenerator.instantiate(generated, h, args(ctorArgs)));
        } catch (Throwable t) {
            throw javaException(rt, t);
        }
    }
}
