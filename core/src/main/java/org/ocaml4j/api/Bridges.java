package org.ocaml4j.api;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** OCamlBridge.load: the program's bridge, by how it is packaged. */
final class Bridges {
    private Bridges() {}

    private record Key(ClassLoader loader, String name) {}

    private static final Map<Key, OCamlBridge> LOADED = new ConcurrentHashMap<>();

    static OCamlBridge load(Class<?> owner, String name) {
        ClassLoader parent = owner.getClassLoader();
        return LOADED.computeIfAbsent(new Key(parent, name), k -> start(parent, name));
    }

    private static OCamlBridge start(ClassLoader parent, String name) {
        String compiled = "ocaml/" + name + ".compiled/";
        try {
            if (parent.getResource(compiled + "Main.class") != null) {
                ClassLoader own = new ProgramLoader(parent, compiled, name);
                Class<?> c = own.loadClass("org.ocaml4j.core.compiled.CompiledBridge");
                return (OCamlBridge) c.getConstructor(String.class).newInstance(name);
            }
            if (parent.getResource("ocaml/" + name + ".byte") != null) {
                Class<?> c = Class.forName("org.ocaml4j.launcher.InterpretedBridge", true, parent);
                return (OCamlBridge) c.getMethod("load", String.class).invoke(null, "ocaml/" + name + ".byte");
            }
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException("the OCaml program " + name + " is bytecode: it needs the ocaml4j launcher"
                    + " (org.ocaml4j:ocaml4j-launcher) on the class path", e);
        } catch (java.lang.reflect.InvocationTargetException e) {
            Throwable t = e.getCause();
            if (t instanceof RuntimeException r) throw r;
            if (t instanceof Error r) throw r;
            throw new IllegalStateException("loading OCaml program " + name + " failed", t);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("loading OCaml program " + name + " failed", e);
        }
        throw new IllegalStateException("OCaml program not found on the class path: ocaml/" + name
                + ".compiled/ or ocaml/" + name + ".byte");
    }

    /**
     * The class loader of one compiled program: its classes (under prefix in the parent's
     * resources) and its own copy of the runtime (org.ocaml4j.core: module globals and the
     * runtime's state are static), first; everything else (this package, the facade's types, the
     * JDK, the program's Java dependencies) from the parent. Resources: the program's first.
     */
    static final class ProgramLoader extends ClassLoader {
        static {
            registerAsParallelCapable();
        }

        private final ClassLoader parent;
        private final String prefix;

        ProgramLoader(ClassLoader parent, String prefix, String name) {
            super("ocaml:" + name, parent);
            this.parent = parent;
            this.prefix = prefix;
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            synchronized (getClassLoadingLock(name)) {
                Class<?> c = findLoadedClass(name);
                if (c == null) {
                    String file = name.replace('.', '/') + ".class";
                    URL own = parent.getResource(prefix + file);
                    URL url = own != null ? own : name.startsWith("org.ocaml4j.core.") ? parent.getResource(file) : null;
                    if (url == null) return super.loadClass(name, resolve);
                    byte[] bytes;
                    try (InputStream in = url.openStream()) {
                        bytes = in.readAllBytes();
                    } catch (IOException e) {
                        throw new ClassNotFoundException(name, e);
                    }
                    c = defineClass(name, bytes, 0, bytes.length);
                }
                if (resolve) resolveClass(c);
                return c;
            }
        }

        @Override
        public URL getResource(String name) {
            URL own = parent.getResource(prefix + name);
            return own != null ? own : parent.getResource(name);
        }

        @Override
        public Enumeration<URL> getResources(String name) throws IOException {
            List<URL> all = new ArrayList<>(Collections.list(parent.getResources(prefix + name)));
            all.addAll(Collections.list(parent.getResources(name)));
            return Collections.enumeration(all);
        }

        @Override
        public InputStream getResourceAsStream(String name) {
            URL u = getResource(name);
            try {
                return u == null ? null : u.openStream();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }
}
