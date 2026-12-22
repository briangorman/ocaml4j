package org.ocaml4j.core.prims;

import java.io.File;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.SecureRandom;
import java.util.Arrays;

import org.ocaml4j.core.Block;
import org.ocaml4j.core.Io;
import org.ocaml4j.core.MlError;
import org.ocaml4j.core.MlString;
import org.ocaml4j.core.OCamlExit;
import org.ocaml4j.core.OCamlRuntime;
import org.ocaml4j.core.Primitive;
import org.ocaml4j.core.Values;

/** Sys primitives (runtime/sys.c). */
public final class SysPrims {
    private SysPrims() {}

    static String str(Object v) {
        return ((MlString) v).toJavaString();
    }

    static Path path(Object v) {
        return Path.of(str(v));
    }

    @Primitive("caml_sys_exit")
    public static Object exit(OCamlRuntime rt, Object code) {
        throw new OCamlExit((int) (long) (Long) code);
    }

    @Primitive("caml_sys_open")
    public static Object open(OCamlRuntime rt, Object path, Object flags, Object perm) {
        int mask = 0;
        Object l = flags;
        while (l instanceof Block cell) {
            mask |= 1 << (int) (long) (Long) cell.get(0);
            l = cell.get(1);
        }
        return (long) rt.io.open(str(path), mask, (int) (long) (Long) perm);
    }

    @Primitive("caml_sys_close")
    public static Object close(OCamlRuntime rt, Object fd) {
        rt.io.close((int) (long) (Long) fd);
        return Values.UNIT;
    }

    static byte[] bytes(Object v) {
        return ((MlString) v).bytes;
    }

    /** Sys_error with the C runtime's message: "path: strerror(errno)". */
    static MlError sysErr(Object p, org.ocaml4j.core.Posix.Error e) {
        return MlError.sysError(str(p) + ": " + org.ocaml4j.core.Posix.strerror(e.errno));
    }

    @Primitive("caml_sys_file_exists")
    public static Object fileExists(Object p) {
        if (org.ocaml4j.core.Posix.SUPPORTED) {
            try {
                org.ocaml4j.core.Posix.stat(bytes(p), true);
                return Values.TRUE;
            } catch (org.ocaml4j.core.Posix.Error e) {
                return Values.FALSE;
            }
        }
        return Values.bool(Files.exists(path(p)));
    }

    @Primitive("caml_sys_is_directory")
    public static Object isDirectory(Object p) {
        if (org.ocaml4j.core.Posix.SUPPORTED) {
            try {
                return Values.bool((org.ocaml4j.core.Posix.stat(bytes(p), true).mode() & 0170000) == 0040000);
            } catch (org.ocaml4j.core.Posix.Error e) {
                throw sysErr(p, e);
            }
        }
        Path f = path(p);
        if (!Files.exists(f)) throw MlError.sysError(str(p) + ": No such file or directory");
        return Values.bool(Files.isDirectory(f));
    }

    @Primitive("caml_sys_is_regular_file")
    public static Object isRegularFile(Object p) {
        if (org.ocaml4j.core.Posix.SUPPORTED) {
            try {
                return Values.bool((org.ocaml4j.core.Posix.stat(bytes(p), true).mode() & 0170000) == 0100000);
            } catch (org.ocaml4j.core.Posix.Error e) {
                throw sysErr(p, e);
            }
        }
        Path f = path(p);
        if (!Files.exists(f)) throw MlError.sysError(str(p) + ": No such file or directory");
        return Values.bool(Files.isRegularFile(f));
    }

    @Primitive("caml_sys_remove")
    public static Object remove(Object p) {
        if (org.ocaml4j.core.Posix.SUPPORTED) {
            try {
                org.ocaml4j.core.Posix.pathCall("unlink", bytes(p));
                return Values.UNIT;
            } catch (org.ocaml4j.core.Posix.Error e) {
                throw sysErr(p, e);
            }
        }
        try {
            Path f = path(p);
            if (Files.isDirectory(f)) throw MlError.sysError(str(p) + ": Is a directory");
            Files.delete(f);
        } catch (IOException e) {
            throw Io.sysError(e, str(p));
        }
        return Values.UNIT;
    }

    @Primitive("caml_sys_rename")
    public static Object rename(Object from, Object to) {
        if (org.ocaml4j.core.Posix.SUPPORTED) {
            try {
                org.ocaml4j.core.Posix.pathPathCall("rename", bytes(from), bytes(to));
                return Values.UNIT;
            } catch (org.ocaml4j.core.Posix.Error e) {
                throw sysErr(from, e);
            }
        }
        try {
            Files.move(path(from), path(to), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw Io.sysError(e, str(from));
        }
        return Values.UNIT;
    }

    @Primitive("caml_sys_chdir")
    public static Object chdir(Object p) {
        if (!org.ocaml4j.core.Posix.SUPPORTED) throw MlError.sysError(str(p) + ": chdir is not supported here");
        try {
            org.ocaml4j.core.Posix.pathCall("chdir", bytes(p));
            return Values.UNIT;
        } catch (org.ocaml4j.core.Posix.Error e) {
            throw sysErr(p, e);
        }
    }

    @Primitive("caml_sys_mkdir")
    public static Object mkdir(Object p, Object perm) {
        if (org.ocaml4j.core.Posix.SUPPORTED) {
            try {
                org.ocaml4j.core.Posix.pathIntCall("mkdir", bytes(p), (int) (long) (Long) perm);
                return Values.UNIT;
            } catch (org.ocaml4j.core.Posix.Error e) {
                throw sysErr(p, e);
            }
        }
        try {
            Files.createDirectory(path(p));
        } catch (IOException e) {
            throw Io.sysError(e, str(p));
        }
        return Values.UNIT;
    }

    @Primitive("caml_sys_rmdir")
    public static Object rmdir(Object p) {
        if (org.ocaml4j.core.Posix.SUPPORTED) {
            try {
                org.ocaml4j.core.Posix.pathCall("rmdir", bytes(p));
                return Values.UNIT;
            } catch (org.ocaml4j.core.Posix.Error e) {
                throw sysErr(p, e);
            }
        }
        try {
            Files.delete(path(p));
        } catch (IOException e) {
            throw Io.sysError(e, str(p));
        }
        return Values.UNIT;
    }

    @Primitive("caml_sys_getcwd")
    public static Object getcwd(Object unit) {
        if (org.ocaml4j.core.Posix.SUPPORTED) return MlString.of(org.ocaml4j.core.Posix.getcwd());
        return MlString.of(System.getProperty("user.dir"));
    }

    @Primitive({"caml_sys_getenv", "caml_sys_unsafe_getenv"})
    public static Object getenv(Object name) {
        String v = org.ocaml4j.core.Posix.SUPPORTED ? org.ocaml4j.core.Posix.getenv(bytes(name))
                : System.getenv(str(name));
        if (v == null) throw MlError.notFound();
        return MlString.of(v);
    }

    private static Block stringArray(String[] items) {
        if (items.length == 0) return Block.atom(0);
        Object[] f = new Object[items.length];
        for (int i = 0; i < items.length; i++) f[i] = MlString.of(items[i]);
        return Block.array(0, f);
    }

    @Primitive("caml_sys_argv")
    public static Object argv(OCamlRuntime rt, Object unit) {
        return argvBlock(rt);
    }

    private static Block argvBlock(OCamlRuntime rt) {
        synchronized (rt) {
            Object cached = rt.namedValues.get("ocaml4j.argv");
            if (cached instanceof Block b) return b;
            String[] all = new String[rt.argv.length + 1];
            all[0] = rt.executableName;
            System.arraycopy(rt.argv, 0, all, 1, rt.argv.length);
            Block b = stringArray(all);
            rt.namedValues.put("ocaml4j.argv", b);
            return b;
        }
    }

    @Primitive("caml_sys_get_argv")
    public static Object getArgv(OCamlRuntime rt, Object unit) {
        return Block.of(0, MlString.of(rt.executableName), argvBlock(rt));
    }

    @Primitive("caml_sys_modify_argv")
    public static Object modifyArgv(OCamlRuntime rt, Object newArgv) {
        rt.namedValues.put("ocaml4j.argv", newArgv);
        return Values.UNIT;
    }

    @Primitive("caml_sys_getenv_opt")
    public static Object getenvOpt(Object name) {
        String v = org.ocaml4j.core.Posix.SUPPORTED ? org.ocaml4j.core.Posix.getenv(bytes(name))
                : System.getenv(str(name));
        return v == null ? Values.UNIT : Block.of(0, MlString.of(v));
    }

    /** Filename.get_temp_dir_name's fallback on Unix: the empty string (sys.c), so TMPDIR or /tmp decide. */
    @Primitive("caml_sys_temp_dir_name")
    public static Object tempDirName(Object unit) {
        return MlString.of("");
    }

    @Primitive("caml_sys_io_buffer_size")
    public static Object ioBufferSize(Object unit) {
        return 65536L; // IO_BUFFER_SIZE
    }

    @Primitive("caml_sys_proc_self_exe")
    public static Object procSelfExe(OCamlRuntime rt, Object unit) {
        return Block.of(0, MlString.of(rt.executableName));
    }

    @Primitive("caml_sys_convert_signal_number")
    public static Object convertSignalNumber(Object signo) {
        return (long) org.ocaml4j.core.RuntimeSignals.systemSignal((int) (long) (Long) signo);
    }

    @Primitive("caml_sys_rev_convert_signal_number")
    public static Object revConvertSignalNumber(Object signo) {
        return (long) org.ocaml4j.core.RuntimeSignals.ocamlSignal((int) (long) (Long) signo);
    }

    /**
     * %standard_library_default (OCaml 5.4+, relocatable compilers): the program's own OSLD
     * section if it has one (ocamlc writes it in executables that use the primitive, often
     * relative to the executable), else the runtime's default (startup_byt.c).
     */
    @Primitive("caml_sys_const_standard_library_default")
    public static Object standardLibraryDefault(OCamlRuntime rt, Object unit) {
        byte[] osld = rt.file.section("OSLD");
        if (osld != null) return new MlString(osld);
        return MlString.of(org.ocaml4j.core.compiled.Rt.standardLibraryDefault());
    }

    /**
     * Where the standard library is (sys.c caml_sys_get_stdlib_dirs, unix.c
     * caml_locate_standard_library): a default starting "./" or "../" (or exactly "." or "..") is
     * relative to the executable's directory, which is also returned; any other is used as is.
     */
    @Primitive("caml_sys_get_stdlib_dirs")
    public static Object stdlibDirs(OCamlRuntime rt, Object stdlibDefault) {
        String dflt = ((MlString) stdlibDefault).toJavaString();
        boolean relative = dflt.equals(".") || dflt.equals("..") || dflt.startsWith("./") || dflt.startsWith("../");
        if (!relative) return Block.of(0, stdlibDefault, Values.UNIT);
        java.nio.file.Path exe = java.nio.file.Path.of(rt.executableName);
        String root = exe.getParent() == null ? "." : exe.getParent().toString();
        String candidate = root + "/" + dflt;
        try {
            candidate = java.nio.file.Path.of(candidate).toRealPath().toString();
        } catch (java.io.IOException | java.nio.file.InvalidPathException e) {
            // as realpath failing: the path as built, for error messages
        }
        return Block.of(0, MlString.of(candidate), Block.of(0, MlString.of(root)));
    }

    @Primitive("caml_sys_executable_name")
    public static Object executableName(OCamlRuntime rt, Object unit) {
        return MlString.of(rt.executableName);
    }

    @Primitive("caml_sys_system_command")
    public static Object systemCommand(OCamlRuntime rt, Object cmd) {
        rt.flushAll();
        try {
            Process p = new ProcessBuilder("/bin/sh", "-c", str(cmd)).inheritIO().start();
            return (long) p.waitFor();
        } catch (IOException e) {
            throw Io.sysError(e, null);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return 255L;
        }
    }

    @Primitive({"caml_sys_time", "caml_sys_time_include_children"})
    public static Object time(Object unit) {
        var bean = ManagementFactory.getThreadMXBean();
        long ns = bean.isCurrentThreadCpuTimeSupported() ? bean.getCurrentThreadCpuTime() : System.nanoTime();
        return ns / 1e9;
    }

    @Primitive("caml_sys_random_seed")
    public static Object randomSeed(Object unit) {
        SecureRandom r = new SecureRandom();
        Object[] f = new Object[12];
        for (int i = 0; i < f.length; i++) f[i] = (long) (r.nextInt() & 0x3FFFFFFF);
        return Block.array(0, f);
    }

    @Primitive("caml_sys_const_big_endian") public static Object bigEndian(Object u) { return Values.FALSE; }
    @Primitive("caml_sys_const_word_size") public static Object wordSize(Object u) { return 64L; }
    @Primitive("caml_sys_const_int_size") public static Object intSize(Object u) { return 63L; }
    @Primitive("caml_sys_const_max_wosize") public static Object maxWosize(Object u) { return (1L << 54) - 1; }
    @Primitive("caml_sys_const_ostype_unix") public static Object osUnix(Object u) { return Values.TRUE; }
    @Primitive("caml_sys_const_ostype_win32") public static Object osWin32(Object u) { return Values.FALSE; }
    @Primitive("caml_sys_const_ostype_cygwin") public static Object osCygwin(Object u) { return Values.FALSE; }
    @Primitive("caml_sys_const_backend_type") public static Object backendType(Object u) { return 1L; }

    @Primitive("caml_sys_get_config")
    public static Object getConfig(Object unit) {
        return Block.of(0, MlString.of("Unix"), 64L, Values.FALSE);
    }

    @Primitive("caml_sys_read_directory")
    public static Object readDirectory(Object p) {
        if (org.ocaml4j.core.Posix.SUPPORTED) {
            try {
                return stringArray(org.ocaml4j.core.Posix.readDirectory(bytes(p)).toArray(new String[0]));
            } catch (org.ocaml4j.core.Posix.Error e) {
                throw sysErr(p, e);
            }
        }
        File[] files = path(p).toFile().listFiles();
        if (files == null) throw MlError.sysError(str(p) + ": No such file or directory");
        String[] names = Arrays.stream(files).map(File::getName).toArray(String[]::new);
        return stringArray(names);
    }

    @Primitive("caml_sys_isatty")
    public static Object isatty(Object chan) {
        return Values.FALSE;
    }

    @Primitive("caml_xdg_defaults")
    public static Object xdgDefaults(Object unit) {
        return Values.UNIT;
    }

    @Primitive("caml_unix_time")
    public static Object unixTime(Object unit) {
        return System.currentTimeMillis() / 1000.0;
    }
}
