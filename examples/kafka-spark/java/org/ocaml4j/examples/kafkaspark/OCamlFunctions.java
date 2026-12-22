package org.ocaml4j.examples.kafkaspark;

import java.io.IOException;
import java.io.InputStream;
import java.io.Serializable;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

import org.apache.spark.SparkFiles;
import org.apache.spark.sql.api.java.UDF1;
import org.ocaml4j.launcher.OCamlLibrary;

/**
 * Serializable Spark functions that call OCaml functions by name.
 *
 * <p>Spark serializes every function it ships to an executor, even in local mode. An OCaml
 * closure passed as a Java function ({@code Function.of_fun} or {@code UDF1.implement}) is a
 * {@code java.lang.reflect.Proxy} whose handler holds the closure, which cannot be serialized
 * ("Task not serializable"). These wrappers serialize only a name and where the program is; on
 * the executor they look the function up in a registry of OCaml functions.
 *
 * <p>In local mode the executors are threads of the driver's JVM, whose OCaml program filled the
 * registry with {@link #register}. On a cluster an executor is another JVM: the first call there
 * starts the OCaml program in it ({@link OCamlLibrary#instance}) with the argument
 * {@code --spark-executor}, in which the program only registers its functions and returns; its
 * runtime stays loaded for the executor's lifetime. The program comes from the executor's class
 * path when it is compiled by ocamljc (the project tool's default backend: its classes and
 * ocamljc's {@code Main} reach the executors with the driver's class path or the application jar),
 * from the application jar's resource {@code ocaml/program.byte} (an interpreted uberjar), or, when
 * the driver runs an interpreted bytecode file ({@code ocamlj run}), from the copy the driver
 * shipped with {@code SparkContext.addFile}.
 *
 * <p>The tool compiles the project's Java sources (java/) and puts them on the class path of
 * run, test and the jars.
 */
public final class OCamlFunctions {
    private OCamlFunctions() {}

    /** Argument telling the OCaml program it was started in an executor. */
    public static final String EXECUTOR_ARG = "--spark-executor";
    private static final String PROGRAM_RESOURCE = "ocaml/program.byte";

    private static final ConcurrentHashMap<String, Function<Object, Object>> REGISTRY = new ConcurrentHashMap<>();
    /** The program started in this JVM by an executor, if any (kept loaded). */
    private static Object program;

    /** Registers an OCaml function ({@code Java.Util.Function.Function.of_fun f}) under a name. */
    public static void register(String name, Function<Object, Object> f) {
        REGISTRY.put(name, f);
    }

    /**
     * Whether executors find the OCaml program on their class path: compiled by ocamljc, or an
     * interpreted uberjar's resource. Otherwise the driver ships its bytecode file.
     */
    public static boolean programOnClassPath() {
        return compiledMain() != null || OCamlFunctions.class.getClassLoader().getResource(PROGRAM_RESOURCE) != null;
    }

    /** ocamljc's Main (in the unnamed package, with the units' initialisers init()), or null. */
    private static Class<?> compiledMain() {
        try {
            Class<?> main = Class.forName("Main", false, OCamlFunctions.class.getClassLoader());
            main.getMethod("init");
            return main;
        } catch (ReflectiveOperationException | LinkageError e) {
            return null;
        }
    }

    static Function<Object, Object> lookup(String name, String shippedProgram) {
        Function<Object, Object> f = REGISTRY.get(name);
        if (f != null) return f;
        synchronized (OCamlFunctions.class) {
            if (program == null && !REGISTRY.containsKey(name)) program = start(shippedProgram);
        }
        f = REGISTRY.get(name);
        if (f == null) throw new IllegalStateException("the OCaml program registers no function named " + name);
        return f;
    }

    private static Object start(String shippedProgram) {
        Class<?> main = compiledMain();
        if (main != null) return startCompiled(main);
        Path file;
        try (InputStream in = OCamlFunctions.class.getClassLoader().getResourceAsStream(PROGRAM_RESOURCE)) {
            if (in != null) {
                file = Files.createTempFile("ocaml-spark-program", ".byte");
                file.toFile().deleteOnExit();
                Files.write(file, in.readAllBytes());
            } else if (shippedProgram != null) {
                file = Path.of(SparkFiles.get(shippedProgram));
            } else {
                throw new IllegalStateException("no OCaml program in this executor: neither " + PROGRAM_RESOURCE
                        + " on the class path nor a file shipped by the driver");
            }
        } catch (IOException e) {
            throw new IllegalStateException("cannot read the OCaml program", e);
        }
        long t0 = System.nanoTime();
        OCamlLibrary lib = OCamlLibrary.instance(file.toString(), EXECUTOR_ARG);
        System.err.printf("ocaml-spark: started the OCaml program in executor JVM %d (%s) in %d ms%n",
                ProcessHandle.current().pid(), file.getFileName(), (System.nanoTime() - t0) / 1_000_000);
        return lib;
    }

    /** Starts the compiled program (Rt.library: its initialisers, which register its functions). */
    private static Object startCompiled(Class<?> main) {
        long t0 = System.nanoTime();
        try {
            java.lang.reflect.Method init = main.getMethod("init");
            Runnable program = () -> {
                try {
                    init.invoke(null);
                } catch (java.lang.reflect.InvocationTargetException e) {
                    throw e.getCause() instanceof RuntimeException r ? r : new IllegalStateException(e.getCause());
                } catch (IllegalAccessException e) {
                    throw new IllegalStateException(e);
                }
            };
            Class.forName("org.ocaml4j.core.compiled.Rt", true, main.getClassLoader())
                    .getMethod("library", String.class, String[].class, Runnable.class)
                    .invoke(null, "main", new String[] {EXECUTOR_ARG}, program);
        } catch (ReflectiveOperationException e) {
            Throwable cause = e instanceof java.lang.reflect.InvocationTargetException t ? t.getCause() : e;
            throw new IllegalStateException("cannot start the compiled OCaml program", cause);
        }
        System.err.printf("ocaml-spark: started the OCaml program in executor JVM %d (compiled) in %d ms%n",
                ProcessHandle.current().pid(), (System.nanoTime() - t0) / 1_000_000);
        return main;
    }

    /**
     * A one-argument UDF calling the OCaml function registered as name. shippedProgram is the name
     * of the program file the driver added with SparkContext.addFile, or null.
     */
    public static UDF1<Object, Object> udf1(String name, String shippedProgram) {
        return new Udf1(name, shippedProgram);
    }

    /** A one-argument UDF calling the OCaml function registered as name, with no shipped program. */
    public static UDF1<Object, Object> udf1(String name) {
        return new Udf1(name, null);
    }

    private record Udf1(String name, String shippedProgram) implements UDF1<Object, Object>, Serializable {
        @Override
        public Object call(Object x) {
            return lookup(name, shippedProgram).apply(x);
        }
    }
}
