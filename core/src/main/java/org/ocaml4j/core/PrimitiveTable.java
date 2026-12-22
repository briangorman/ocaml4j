package org.ocaml4j.core;

import java.io.IOException;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.invoke.MethodType;
import java.lang.reflect.Executable;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.URISyntaxException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Prints the primitives that code compiled by ocamljc (M15) may call as plain static methods:
 * public, Object parameters (after an optional OCamlRuntime) and result, and not blocking (the
 * blocking ones release the master lock through {@link PrimitiveFn#call}). One line each:
 * {@code name<TAB>class.method<TAB>takes-runtime(0|1)<TAB>arity}.
 *
 * <p>Then the signatures of the runtime and JDK classes generated code refers to, from which
 * ocamljc resolves members when it writes class files (backend/jvm_java.ml). One line each, with
 * internal names: {@code class<TAB>name<TAB>superclass<TAB>interfaces<TAB>flags<TAB>members}, the
 * members as {@code name descriptor flags} separated by bars, then the value for an int or long
 * compile-time constant.
 */
public final class PrimitiveTable {
    private PrimitiveTable() {}

    public static void main(String[] args) {
        Map<String, String> lines = new TreeMap<>();
        for (var e : Primitives.registry().entrySet()) {
            Method m = e.getValue();
            if (!Modifier.isPublic(m.getModifiers()) || !Modifier.isStatic(m.getModifiers())) continue;
            if (!Modifier.isPublic(m.getDeclaringClass().getModifiers()) || m.isVarArgs()) continue;
            if (m.getReturnType() != Object.class || MasterLock.isBlocking(e.getKey())) continue;
            Class<?>[] ps = m.getParameterTypes();
            int first = ps.length > 0 && ps[0] == OCamlRuntime.class ? 1 : 0;
            boolean ok = true;
            for (int i = first; i < ps.length; i++) ok &= ps[i] == Object.class;
            if (!ok) continue;
            lines.put(e.getKey(), e.getKey() + "\t" + m.getDeclaringClass().getName() + "." + m.getName() + "\t"
                    + first + "\t" + (ps.length - first));
        }
        lines.values().forEach(System.out::println);
        signatures().forEach(System.out::println);
    }

    /** The JDK classes generated code names. */
    private static final List<Class<?>> JDK = List.of(Object.class, String.class, Throwable.class, Math.class,
            StrictMath.class, Boolean.class, Byte.class, Short.class, Character.class, Integer.class, Long.class,
            Float.class, Double.class, Number.class, Runnable.class, Exception.class, RuntimeException.class, Error.class,
            java.lang.invoke.MethodHandle.class, java.util.Arrays.class, java.util.function.Supplier.class,
            ArrayIndexOutOfBoundsException.class);

    private static List<String> signatures() {
        List<String> rows = new ArrayList<>();
        for (Class<?> c : JDK) rows.add(signature(c));
        ClassLoader loader = PrimitiveTable.class.getClassLoader();
        for (String name : runtimeClasses()) {
            try {
                Class<?> c = Class.forName(name, false, loader);
                if (Modifier.isPublic(c.getModifiers()) && !c.isAnonymousClass()) rows.add(signature(c));
            } catch (ClassNotFoundException | NoClassDefFoundError e) {
                // needs a library that is not on this class path: no generated code names it
            }
        }
        return rows;
    }

    private static TreeSet<String> runtimeClasses() {
        String root = "org/ocaml4j/core";
        try {
            Path home = Path.of(PrimitiveTable.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            if (Files.isDirectory(home)) return classesIn(home, root);
            try (var jar = FileSystems.newFileSystem(home)) {
                return classesIn(jar.getPath("/"), root);
            }
        } catch (IOException | URISyntaxException e) {
            throw new IllegalStateException("cannot list the runtime's classes", e);
        }
    }

    private static TreeSet<String> classesIn(Path home, String root) throws IOException {
        TreeSet<String> names = new TreeSet<>();
        for (String dir : List.of(root, root + "/compiled", root + "/prims")) {
            try (Stream<Path> files = Files.list(home.resolve(dir))) {
                files.map(f -> f.getFileName().toString()).filter(f -> f.endsWith(".class"))
                        .forEach(f -> names.add((dir + "/" + f.substring(0, f.length() - 6)).replace('/', '.')));
            }
        }
        return names;
    }

    private static String signature(Class<?> c) {
        TreeSet<String> members = new TreeSet<>();
        Map<String, String> constants = constants(c);
        for (var f : c.getDeclaredFields())
            if (visible(f.getModifiers()) && !f.isSynthetic())
                members.add(f.getName() + " " + f.getType().descriptorString() + " " + f.getModifiers()
                        + (constants.containsKey(f.getName()) ? " " + constants.get(f.getName()) : ""));
        for (var m : c.getDeclaredMethods())
            if (visible(m.getModifiers()) && !m.isSynthetic()) members.add(member(m.getName(), m, m.getReturnType()));
        for (var m : c.getDeclaredConstructors())
            if (visible(m.getModifiers()) && !m.isSynthetic()) members.add(member("<init>", m, void.class));
        return String.join("\t", "class", internal(c), c.getSuperclass() == null ? "" : internal(c.getSuperclass()),
                Stream.of(c.getInterfaces()).map(PrimitiveTable::internal).collect(Collectors.joining(",")),
                Integer.toString(c.getModifiers()), String.join("|", members));
    }

    private static Map<String, String> constants(Class<?> c) {
        Map<String, String> values = new TreeMap<>();
        try (var in = c.getResourceAsStream("/" + internal(c) + ".class")) {
            if (in == null) return values;
            for (var f : ClassFile.of().parse(in.readAllBytes()).fields())
                f.findAttribute(Attributes.constantValue()).ifPresent(v -> {
                    String type = f.fieldType().stringValue();
                    if (type.equals("J") || type.equals("I"))
                        values.put(f.fieldName().stringValue(), v.constant().constantValue().toString());
                });
        } catch (IOException e) {
            throw new IllegalStateException("cannot read " + c, e);
        }
        return values;
    }

    private static boolean visible(int modifiers) {
        return (modifiers & (Modifier.PUBLIC | Modifier.PROTECTED)) != 0;
    }

    private static String member(String name, Executable m, Class<?> result) {
        return name + " " + MethodType.methodType(result, m.getParameterTypes()).descriptorString() + " " + m.getModifiers();
    }

    private static String internal(Class<?> c) {
        return c.getName().replace('.', '/');
    }
}
