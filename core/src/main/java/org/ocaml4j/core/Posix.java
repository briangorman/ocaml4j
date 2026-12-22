package org.ocaml4j.core;

import java.lang.foreign.AddressLayout;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.VarHandle;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Calls into the C library through java.lang.foreign, for the Unix library and for
 * file I/O shared with it. Every call captures errno. Struct layouts and constants
 * come from {@link Platform} (Linux x86_64 and aarch64, macOS aarch64); other
 * platforms fail with an explicit error.
 */
public final class Posix {
    private Posix() {}

    public static final boolean SUPPORTED = Platform.SUPPORTED;

    private static final Linker LINKER = Linker.nativeLinker();
    private static final SymbolLookup LIBC = LINKER.defaultLookup();
    private static final MemoryLayout CAPTURE = Linker.Option.captureStateLayout();
    private static final VarHandle ERRNO = CAPTURE.varHandle(MemoryLayout.PathElement.groupElement("errno"));
    private static final Map<String, MethodHandle> HANDLES = new ConcurrentHashMap<>();

    public static final ValueLayout.OfInt INT = ValueLayout.JAVA_INT;
    public static final ValueLayout.OfLong LONG = ValueLayout.JAVA_LONG;
    public static final AddressLayout PTR = ValueLayout.ADDRESS;

    /** errno of the last failed call on this thread. */
    private static final ThreadLocal<int[]> LAST_ERRNO = ThreadLocal.withInitial(() -> new int[1]);

    /** A failed system call: errno plus the name of the call. */
    public static final class Error extends RuntimeException {
        private static final long serialVersionUID = 1L;
        public final int errno;
        public final String call;
        public final String arg;

        public Error(int errno, String call, String arg) {
            super(call + ": " + strerror(errno), null, false, false);
            this.errno = errno;
            this.call = call;
            this.arg = arg;
        }
    }

    static void requireSupported() {
        if (!SUPPORTED) {
            throw new OCamlFatalError("Unix primitives and file I/O need Linux (x86_64, aarch64) or macOS (aarch64), not "
                    + System.getProperty("os.name") + "/" + System.getProperty("os.arch") + ")");
        }
    }

    private static MethodHandle handle(String name, FunctionDescriptor fd, int firstVariadic) {
        String key = name + fd + firstVariadic;
        MethodHandle h = HANDLES.get(key);
        if (h != null) return h;
        requireSupported();
        MemorySegment sym = LIBC.find(name).orElseThrow(() -> new OCamlFatalError("libc symbol not found: " + name));
        Linker.Option capture = Linker.Option.captureCallState("errno");
        h = firstVariadic >= 0
                ? LINKER.downcallHandle(sym, fd, capture, Linker.Option.firstVariadicArg(firstVariadic))
                : LINKER.downcallHandle(sym, fd, capture);
        HANDLES.put(key, h);
        return h;
    }

    /** Calls a libc function returning int or long; a negative result raises {@link Error}. */
    public static long call(String name, FunctionDescriptor fd, String arg, Object... args) {
        return callVariadic(name, fd, -1, arg, args);
    }

    public static long callVariadic(String name, FunctionDescriptor fd, int firstVariadic, String arg,
                                    Object... args) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment state = arena.allocate(CAPTURE);
            Object[] full = new Object[args.length + 1];
            full[0] = state;
            System.arraycopy(args, 0, full, 1, args.length);
            Object r = handle(name, fd, firstVariadic).invokeWithArguments(full);
            long v = r instanceof Integer i ? i : (r instanceof Long l ? l : 0);
            if (v < 0) {
                int errno = (int) ERRNO.get(state, 0L);
                LAST_ERRNO.get()[0] = errno;
                throw new Error(errno, name, arg);
            }
            return v;
        } catch (Error | OCamlFatalError e) {
            throw e;
        } catch (Throwable t) {
            throw new OCamlFatalError("native call " + name + " failed", t);
        }
    }

    /** Calls a libc function returning a pointer; NULL raises {@link Error}. */
    public static MemorySegment callPtr(String name, FunctionDescriptor fd, String arg, Object... args) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment state = arena.allocate(CAPTURE);
            Object[] full = new Object[args.length + 1];
            full[0] = state;
            System.arraycopy(args, 0, full, 1, args.length);
            MemorySegment r = (MemorySegment) handle(name, fd, -1).invokeWithArguments(full);
            if (r.address() == 0) {
                int errno = (int) ERRNO.get(state, 0L);
                throw new Error(errno, name, arg);
            }
            return r;
        } catch (Error | OCamlFatalError e) {
            throw e;
        } catch (Throwable t) {
            throw new OCamlFatalError("native call " + name + " failed", t);
        }
    }

    /** EPIPE on Linux and macOS. */
    public static final int EPIPE = 32;
    /** SIGPIPE on Linux and macOS. */
    public static final int SIGPIPE = 13;

    /** Terminates the process by sig with its default action, as the kernel would. */
    public static void dieBySignal(int sig) {
        try {
            MethodHandle signal = LINKER.downcallHandle(LIBC.find("signal").orElseThrow(),
                    FunctionDescriptor.of(PTR, INT, PTR));
            MethodHandle raise = LINKER.downcallHandle(LIBC.find("raise").orElseThrow(), FunctionDescriptor.of(INT, INT));
            MemorySegment ignored = (MemorySegment) signal.invoke(sig, MemorySegment.NULL); // SIG_DFL
            int unused = (int) raise.invoke(sig);
        } catch (Throwable t) {
            // fall through: exit with the status a shell reports for the signal
        }
        Runtime.getRuntime().halt(128 + sig);
    }

    /** strerror without errno capture. */
    public static String strerror(int errno) {
        try {
            MethodHandle h = HANDLES.computeIfAbsent("strerror", k -> LINKER.downcallHandle(
                    LIBC.find("strerror").orElseThrow(), FunctionDescriptor.of(PTR, INT)));
            MemorySegment s = (MemorySegment) h.invoke(errno);
            return s.reinterpret(4096).getString(0);
        } catch (Throwable t) {
            return "error " + errno;
        }
    }

    public static MemorySegment cstring(Arena arena, String s) {
        return arena.allocateFrom(s, StandardCharsets.UTF_8);
    }

    public static MemorySegment cstring(Arena arena, byte[] s) {
        MemorySegment m = arena.allocate(s.length + 1L);
        MemorySegment.copy(s, 0, m, ValueLayout.JAVA_BYTE, 0, s.length);
        m.set(ValueLayout.JAVA_BYTE, s.length, (byte) 0);
        return m;
    }

    // ------------------------------------------------------------------ common calls

    public static int open(byte[] path, int flags, int mode) {
        try (Arena a = Arena.ofConfined()) {
            return (int) callVariadic("open", FunctionDescriptor.of(INT, PTR, INT, INT), 2,
                    new String(path, StandardCharsets.UTF_8), cstring(a, path), flags, mode);
        }
    }

    public static void close(int fd) {
        call("close", FunctionDescriptor.of(INT, INT), "", fd);
    }

    public static int read(int fd, byte[] buf, int off, int len) {
        try (Arena a = Arena.ofConfined()) {
            MemorySegment m = a.allocate(Math.max(1, len));
            int n = (int) call("read", FunctionDescriptor.of(LONG, INT, PTR, LONG), "", fd, m, (long) len);
            MemorySegment.copy(m, ValueLayout.JAVA_BYTE, 0, buf, off, n);
            return n;
        }
    }

    public static int write(int fd, byte[] buf, int off, int len) {
        try (Arena a = Arena.ofConfined()) {
            MemorySegment m = a.allocate(Math.max(1, len));
            MemorySegment.copy(buf, off, m, ValueLayout.JAVA_BYTE, 0, len);
            return (int) call("write", FunctionDescriptor.of(LONG, INT, PTR, LONG), "", fd, m, (long) len);
        }
    }

    public static long lseek(int fd, long ofs, int whence) {
        return call("lseek", FunctionDescriptor.of(LONG, INT, LONG, INT), "", fd, ofs, whence);
    }

    public static final int STAT_SIZE = Platform.STAT_SIZE;

    public record Stat(long dev, long ino, long nlink, int mode, int uid, int gid, long rdev, long size,
                       double atime, double mtime, double ctime) {}

    private static Stat readStat(MemorySegment s) {
        Platform.Stat p = Platform.readStat(s);
        return new Stat(p.dev(), p.ino(), p.nlink(), p.mode(), p.uid(), p.gid(), p.rdev(), p.size(), p.atime(),
                p.mtime(), p.ctime());
    }

    public static Stat stat(byte[] path, boolean follow) {
        try (Arena a = Arena.ofConfined()) {
            MemorySegment buf = a.allocate(STAT_SIZE);
            call(follow ? "stat" : "lstat", FunctionDescriptor.of(INT, PTR, PTR),
                    new String(path, StandardCharsets.UTF_8), cstring(a, path), buf);
            return readStat(buf);
        }
    }

    public static Stat fstat(int fd) {
        try (Arena a = Arena.ofConfined()) {
            MemorySegment buf = a.allocate(STAT_SIZE);
            call("fstat", FunctionDescriptor.of(INT, INT, PTR), "", fd, buf);
            return readStat(buf);
        }
    }

    public static int pathCall(String name, byte[] path) {
        try (Arena a = Arena.ofConfined()) {
            return (int) call(name, FunctionDescriptor.of(INT, PTR), new String(path, StandardCharsets.UTF_8),
                    cstring(a, path));
        }
    }

    public static int pathIntCall(String name, byte[] path, int x) {
        try (Arena a = Arena.ofConfined()) {
            return (int) call(name, FunctionDescriptor.of(INT, PTR, INT), new String(path, StandardCharsets.UTF_8),
                    cstring(a, path), x);
        }
    }

    public static int pathPathCall(String name, byte[] p1, byte[] p2) {
        try (Arena a = Arena.ofConfined()) {
            return (int) call(name, FunctionDescriptor.of(INT, PTR, PTR), new String(p1, StandardCharsets.UTF_8),
                    cstring(a, p1), cstring(a, p2));
        }
    }

    public static int intCall(String name, int... args) {
        MemoryLayout[] params = new MemoryLayout[args.length];
        Object[] boxed = new Object[args.length];
        for (int i = 0; i < args.length; i++) {
            params[i] = INT;
            boxed[i] = args[i];
        }
        return (int) call(name, FunctionDescriptor.of(INT, params), "", boxed);
    }

    /** The process environment (char **environ). */
    public static MemorySegment environ() {
        requireSupported();
        if (Platform.MACOS) {
            // environ is not exported to libraries on macOS: char ***_NSGetEnviron(void)
            MemorySegment p = (MemorySegment) callPtrNoErrno("_NSGetEnviron");
            return p.reinterpret(8).get(PTR, 0);
        }
        MemorySegment var = LIBC.find("environ").orElseThrow().reinterpret(8);
        return var.get(PTR, 0);
    }

    private static Object callPtrNoErrno(String name) {
        try {
            MethodHandle h = HANDLES.computeIfAbsent(name + "-plain", k -> LINKER.downcallHandle(
                    LIBC.find(name).orElseThrow(), FunctionDescriptor.of(PTR)));
            return h.invoke();
        } catch (Throwable t) {
            throw new OCamlFatalError(name + " failed", t);
        }
    }

    /** getenv through the C library, so that Unix.putenv is visible; null if unset. */
    public static String getenv(byte[] name) {
        try (Arena a = Arena.ofConfined()) {
            MethodHandle h = HANDLES.computeIfAbsent("getenv-plain", k -> LINKER.downcallHandle(
                    LIBC.find("getenv").orElseThrow(), FunctionDescriptor.of(PTR, PTR)));
            MemorySegment r = (MemorySegment) h.invoke(cstring(a, name));
            return r.address() == 0 ? null : r.reinterpret(1 << 20).getString(0);
        } catch (Throwable t) {
            return null;
        }
    }

    /** Entries of a directory (excluding . and ..), through opendir/readdir. */
    public static java.util.List<String> readDirectory(byte[] path) {
        try (Arena a = Arena.ofConfined()) {
            MemorySegment dir = callPtr("opendir", FunctionDescriptor.of(PTR, PTR),
                    new String(path, StandardCharsets.UTF_8), cstring(a, path));
            java.util.List<String> out = new java.util.ArrayList<>();
            try {
                MethodHandle rd = HANDLES.computeIfAbsent("readdir-plain", k -> LINKER.downcallHandle(
                        LIBC.find("readdir").orElseThrow(), FunctionDescriptor.of(PTR, PTR)));
                while (true) {
                    MemorySegment e = (MemorySegment) rd.invoke(dir);
                    if (e.address() == 0) break;
                    String name = e.reinterpret(Platform.DIRENT_NAME + 256).getString(Platform.DIRENT_NAME);
                    if (!name.equals(".") && !name.equals("..")) out.add(name);
                }
            } catch (Throwable t) {
                throw new OCamlFatalError("readdir failed", t);
            } finally {
                call("closedir", FunctionDescriptor.of(INT, PTR), "", dir);
            }
            return out;
        }
    }

    public static String getcwd() {
        try (Arena a = Arena.ofConfined()) {
            MemorySegment buf = a.allocate(4096);
            callPtr("getcwd", FunctionDescriptor.of(PTR, PTR, LONG), "", buf, 4096L);
            return buf.getString(0);
        }
    }
}
