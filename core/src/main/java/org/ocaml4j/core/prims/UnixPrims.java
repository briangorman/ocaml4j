package org.ocaml4j.core.prims;

import static org.ocaml4j.core.Posix.INT;
import static org.ocaml4j.core.Posix.LONG;
import static org.ocaml4j.core.Posix.PTR;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import org.ocaml4j.core.Abstract;
import org.ocaml4j.core.BigArray;
import org.ocaml4j.core.Block;
import org.ocaml4j.core.Int64Box;
import org.ocaml4j.core.Io;
import org.ocaml4j.core.MlError;
import org.ocaml4j.core.MlString;
import org.ocaml4j.core.OCamlException;
import org.ocaml4j.core.OCamlExit;
import org.ocaml4j.core.OCamlRuntime;
import org.ocaml4j.core.RuntimeSignals;
import org.ocaml4j.core.Posix;
import org.ocaml4j.core.Primitive;
import org.ocaml4j.core.Values;

/**
 * The Unix library (otherlibs/unix), implemented by calling the C library through
 * java.lang.foreign (struct layouts and constants from Platform). Descriptors 0-2 go through the runtime's
 * bridged streams; all others are real OS descriptors. fork is not supported on
 * the JVM and raises Unix_error(ENOSYS); use Unix.create_process (posix_spawn).
 */
public final class UnixPrims {
    private UnixPrims() {}

    // ------------------------------------------------------------------ errors

    /** errno values in the order of the constructors of Unix.error (per platform). */
    private static final int[] ERRORS = org.ocaml4j.core.Platform.ERRORS;
    private static final int ENOSYS = org.ocaml4j.core.Platform.ENOSYS;
    private static final int EINVAL = org.ocaml4j.core.Platform.EINVAL;

    static Object errorVariant(int errno) {
        for (int i = 0; i < ERRORS.length; i++) {
            if (ERRORS[i] == errno) return (long) i;
        }
        return Block.of(0, (long) errno); // EUNKNOWNERR
    }

    static int errnoOf(Object err) {
        if (err instanceof Long l) return ERRORS[(int) (long) l];
        return (int) (long) (Long) ((Block) err).get(0);
    }

    public static RuntimeException unixError(OCamlRuntime rt, int errno, String fn, String arg) {
        // caml_raise runs pending signal handlers before raising (e.g. SIGPIPE's with EPIPE).
        if (rt.signals.pending()) rt.signals.deliver(rt);
        Object ctor = rt.namedValues.get("Unix.Unix_error");
        if (ctor == null) return MlError.failure("Unix error " + errno + " in " + fn);
        return new OCamlException(Block.of(0, ctor, errorVariant(errno), MlString.of(fn), MlString.of(arg)));
    }

    static RuntimeException unixError(OCamlRuntime rt, Posix.Error e, String fn) {
        return unixError(rt, e.errno, fn, e.arg == null ? "" : e.arg);
    }

    @FunctionalInterface
    interface Body {
        Object run();
    }

    /** Runs a body, turning failed system calls into Unix_error(errno, fn, arg). */
    static Object unix(OCamlRuntime rt, String fn, String arg, Body body) {
        try {
            return body.run();
        } catch (Posix.Error e) {
            if (e.errno == Posix.EPIPE) rt.signals.brokenPipe();
            throw unixError(rt, e.errno, fn, arg);
        }
    }

    @Primitive("caml_unix_error_message")
    public static Object errorMessage(Object err) {
        return MlString.of(Posix.strerror(errnoOf(err)));
    }

    static byte[] b(Object s) {
        return ((MlString) s).bytes;
    }

    static String str(Object s) {
        return ((MlString) s).toJavaString();
    }

    static int i(Object v) {
        return (int) (long) (Long) v;
    }

    static List<Object> list(Object l) {
        List<Object> out = new ArrayList<>();
        for (Object x = l; x instanceof Block cell; x = cell.get(1)) out.add(cell.get(0));
        return out;
    }

    static Object ofList(List<?> items) {
        Object l = Values.UNIT;
        for (int k = items.size() - 1; k >= 0; k--) l = Block.of(0, items.get(k), l);
        return l;
    }

    static Object stringArray(List<String> items) {
        if (items.isEmpty()) return Block.atom(0);
        Object[] f = new Object[items.size()];
        for (int k = 0; k < f.length; k++) f[k] = MlString.of(items.get(k));
        return Block.array(0, f);
    }

    // ------------------------------------------------------------------ process and environment

    @Primitive({"caml_unix_environment", "caml_unix_environment_unsafe"})
    public static Object environment(Object unit) {
        List<String> env = new ArrayList<>();
        for (var e : System.getenv().entrySet()) env.add(e.getKey() + "=" + e.getValue());
        return stringArray(env);
    }

    @Primitive("caml_unix_unsetenv")
    public static Object unsetenv(OCamlRuntime rt, Object name) {
        return unix(rt, "unsetenv", str(name), () -> {
            try (Arena a = Arena.ofConfined()) {
                Posix.call("unsetenv", FunctionDescriptor.of(INT, PTR), str(name), Posix.cstring(a, b(name)));
            }
            return Values.UNIT;
        });
    }

    @Primitive("caml_unix_putenv")
    public static Object putenv(OCamlRuntime rt, Object name, Object value) {
        return unix(rt, "putenv", str(name), () -> {
            try (Arena a = Arena.ofConfined()) {
                Posix.call("setenv", FunctionDescriptor.of(INT, PTR, PTR, INT), str(name),
                        Posix.cstring(a, b(name)), Posix.cstring(a, b(value)), 1);
            }
            return Values.UNIT;
        });
    }

    @Primitive("caml_unix_getpid") public static Object getpid(Object u) { return (long) ProcessHandle.current().pid(); }
    @Primitive("caml_unix_getppid") public static Object getppid(Object u) { return (long) Posix.intCall("getppid"); }
    @Primitive("caml_unix_getuid") public static Object getuid(Object u) { return (long) Posix.intCall("getuid"); }
    @Primitive("caml_unix_geteuid") public static Object geteuid(Object u) { return (long) Posix.intCall("geteuid"); }
    @Primitive("caml_unix_getgid") public static Object getgid(Object u) { return (long) Posix.intCall("getgid"); }
    @Primitive("caml_unix_getegid") public static Object getegid(Object u) { return (long) Posix.intCall("getegid"); }

    @Primitive("caml_unix_fork")
    public static Object fork(OCamlRuntime rt, Object unit) {
        throw unixError(rt, ENOSYS, "fork", "");
    }

    /** Unix._exit: terminates immediately, without at_exit functions or flushing buffers. */
    @Primitive("caml_unix_exit")
    public static Object exit(OCamlRuntime rt, Object code) {
        Runtime.getRuntime().halt(i(code));
        throw new OCamlExit(i(code));
    }

    @Primitive("caml_unix_kill")
    public static Object kill(OCamlRuntime rt, Object pid, Object signal) {
        return unix(rt, "kill", "", () -> {
            int sig = RuntimeSignals.systemSignal(i(signal));
            if (i(pid) == ProcessHandle.current().pid() && rt.signals.raiseInProcess(sig)) {
                rt.signals.deliver(rt);
            } else {
                Posix.intCall("kill", i(pid), sig);
            }
            return Values.UNIT;
        });
    }

    @Primitive("caml_unix_sigprocmask")
    public static Object sigprocmask(OCamlRuntime rt, Object cmd, Object sigs) {
        Object previous = rt.signals.mask(cmd, sigs);
        rt.signals.deliver(rt);
        return previous;
    }

    static Object processStatus(int status) {
        int sig = status & 0x7f;
        if (sig == 0) return Block.of(0, (long) ((status >> 8) & 0xff)); // WEXITED
        if (sig == 0x7f) return Block.of(2, (long) RuntimeSignals.ocamlSignal((status >> 8) & 0xff)); // WSTOPPED
        return Block.of(1, (long) RuntimeSignals.ocamlSignal(sig)); // WSIGNALED
    }

    @Primitive("caml_unix_waitpid")
    public static Object waitpid(OCamlRuntime rt, Object flags, Object pid) {
        int opts = 0;
        for (Object f : list(flags)) opts |= i(f) == 0 ? 1 : 2; // WNOHANG, WUNTRACED
        int o = opts;
        return unix(rt, "waitpid", "", () -> {
            try (Arena a = Arena.ofConfined()) {
                MemorySegment st = a.allocate(INT);
                long r = Posix.call("waitpid", FunctionDescriptor.of(INT, INT, PTR, INT), "", i(pid), st, o);
                return Block.of(0, r, r == 0 ? Block.of(0, 0L) : processStatus(st.get(INT, 0)));
            }
        });
    }

    @Primitive("caml_unix_wait")
    public static Object waitAny(OCamlRuntime rt, Object unit) {
        return waitpid(rt, Values.UNIT, -1L);
    }

    private static MemorySegment argv(Arena a, Object arr) {
        Object[] f = ((Block) arr).toArray();
        MemorySegment v = a.allocate(PTR, f.length + 1L);
        for (int k = 0; k < f.length; k++) v.setAtIndex(PTR, k, Posix.cstring(a, b(f[k])));
        v.setAtIndex(PTR, f.length, MemorySegment.NULL);
        return v;
    }

    private static Object exec(OCamlRuntime rt, String name, Object prog, Object args, Object env) {
        rt.flushAll();
        return unix(rt, name, str(prog), () -> {
            try (Arena a = Arena.ofConfined()) {
                if (env == null) {
                    Posix.call(name, FunctionDescriptor.of(INT, PTR, PTR), str(prog), Posix.cstring(a, b(prog)),
                            argv(a, args));
                } else {
                    Posix.call(name, FunctionDescriptor.of(INT, PTR, PTR, PTR), str(prog),
                            Posix.cstring(a, b(prog)), argv(a, args), argv(a, env));
                }
            }
            return Values.UNIT;
        });
    }

    @Primitive("caml_unix_execv")
    public static Object execv(OCamlRuntime rt, Object prog, Object args) {
        return exec(rt, "execv", prog, args, null);
    }

    @Primitive("caml_unix_execvp")
    public static Object execvp(OCamlRuntime rt, Object prog, Object args) {
        return exec(rt, "execvp", prog, args, null);
    }

    @Primitive("caml_unix_execve")
    public static Object execve(OCamlRuntime rt, Object prog, Object args, Object env) {
        return exec(rt, "execve", prog, args, env);
    }

    @Primitive("caml_unix_execvpe")
    public static Object execvpe(OCamlRuntime rt, Object prog, Object args, Object env) {
        return exec(rt, "execvpe", prog, args, env);
    }

    /** spawn cmd args optenv usepath redirections: posix_spawn with dup2 file actions. */
    @Primitive("caml_unix_spawn")
    public static Object spawn(OCamlRuntime rt, Object cmd, Object args, Object optenv, Object usepath,
                               Object redirect) {
        rt.flushAll();
        Object[] red = ((Block) redirect).toArray();
        return unix(rt, "create_process", str(cmd), () -> {
            try (Arena a = Arena.ofConfined()) {
                MemorySegment actions = a.allocate(80);
                Posix.call("posix_spawn_file_actions_init", FunctionDescriptor.of(INT, PTR), "", actions);
                for (int k = 0; k < 3; k++) {
                    int src = i(red[k]);
                    if (src != k) {
                        Posix.call("posix_spawn_file_actions_adddup2", FunctionDescriptor.of(INT, PTR, INT, INT), "",
                                actions, src, k);
                    }
                }
                MemorySegment pid = a.allocate(INT);
                MemorySegment env;
                if (optenv instanceof Block some) {
                    env = argv(a, some.get(0));
                } else {
                    env = Posix.environ();
                }
                String fn = Values.isTrue(usepath) ? "posix_spawnp" : "posix_spawn";
                // posix_spawn returns the error number instead of setting errno.
                long r = Posix.call(fn, FunctionDescriptor.of(INT, PTR, PTR, PTR, PTR, PTR, PTR), str(cmd),
                        pid, Posix.cstring(a, b(cmd)), actions, MemorySegment.NULL, argv(a, args), env);
                Posix.call("posix_spawn_file_actions_destroy", FunctionDescriptor.of(INT, PTR), "", actions);
                if (r != 0) throw new Posix.Error((int) r, "create_process", str(cmd));
                return (long) pid.get(INT, 0);
            }
        });
    }

    // ------------------------------------------------------------------ files

    static final int[] OPEN_FLAGS = org.ocaml4j.core.Platform.OPEN_FLAGS;
    private static final int O_CLOEXEC = org.ocaml4j.core.Platform.O_CLOEXEC;
    private static final int O_NONBLOCK = org.ocaml4j.core.Platform.O_NONBLOCK;

    @Primitive("caml_unix_open")
    public static Object openfile(OCamlRuntime rt, Object path, Object flags, Object perm) {
        int f = O_CLOEXEC; // unless O_KEEPEXEC, as the C library does by default
        for (Object o : list(flags)) {
            int k = i(o);
            if (k == 14) f &= ~O_CLOEXEC;
            else f |= OPEN_FLAGS[k];
        }
        int fl = f;
        return unix(rt, "open", str(path), () -> (long) Posix.open(b(path), fl, i(perm)));
    }

    @Primitive("caml_unix_close")
    public static Object close(OCamlRuntime rt, Object fd) {
        return unix(rt, "close", "", () -> {
            int n = i(fd);
            if (n <= 2) {
                rt.io.close(n);
            } else {
                Posix.close(n);
                rt.io.forget(n);
            }
            return Values.UNIT;
        });
    }

    @Primitive("caml_unix_fsync")
    public static Object fsync(OCamlRuntime rt, Object fd) {
        return unix(rt, "fsync", "", () -> {
            Posix.intCall("fsync", i(fd));
            return Values.UNIT;
        });
    }

    /** Reads from fd; descriptors 0-2 use the bridged streams. */
    @Primitive("caml_unix_read")
    public static Object read(OCamlRuntime rt, Object fd, Object buf, Object ofs, Object len) {
        int n = i(fd);
        if (n <= 2) {
            Io.Channel c = rt.io.openChannel(n, false);
            int r = c.getBlock(b(buf), i(ofs), i(len));
            rt.io.closeChannel(c);
            return (long) r;
        }
        return unix(rt, "read", "", () -> {
            int count = i(len);
            if (count > 0 && rt.signals.handlesInterruptsOnCurrentThread()) {
                long flags = Posix.callVariadic("fcntl", FunctionDescriptor.of(INT, INT, INT, INT),
                        2, "", n, org.ocaml4j.core.Platform.F_GETFL, 0);
                if ((flags & O_NONBLOCK) == 0) awaitReadable(rt, n);
            }
            return (long) Posix.read(n, b(buf), i(ofs), count);
        });
    }

    private static void awaitReadable(OCamlRuntime rt, int fd) {
        // HotSpot handles process signals on a Java signal thread. Check for delivery
        // while waiting for readiness so a blocking descriptor can still receive SIGINT.
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment pollfd = arena.allocate(8, 4);
            pollfd.set(INT, 0, fd);
            pollfd.set(ValueLayout.JAVA_SHORT, 4, (short) 1); // POLLIN
            while (true) {
                if (rt.signals.deliver(rt)) throw new Posix.Error(4, "read", ""); // EINTR
                if (Posix.call("poll", FunctionDescriptor.of(INT, PTR, LONG, INT),
                        "", pollfd, 1L, 25) != 0) return;
            }
        }
    }

    @Primitive({"caml_unix_write", "caml_unix_single_write"})
    public static Object write(OCamlRuntime rt, Object fd, Object buf, Object ofs, Object len) {
        int n = i(fd);
        if (n <= 2) {
            Io.Channel c = rt.io.openChannel(n, true);
            c.putBytes(b(buf), i(ofs), i(len));
            rt.io.closeChannel(c);
            return len;
        }
        return unix(rt, "write", "", () -> {
            int written = 0;
            int total = i(len);
            while (written < total) written += Posix.write(n, b(buf), i(ofs) + written, total - written);
            return (long) written;
        });
    }

    @Primitive("caml_unix_read_bigarray")
    public static Object readBigarray(OCamlRuntime rt, Object fd, Object ba, Object ofs, Object len) {
        byte[] tmp = new byte[i(len)];
        long r = (Long) read(rt, fd, new MlString(tmp), 0L, len);
        ((BigArray) ba).data.put(i(ofs), tmp, 0, (int) r);
        return r;
    }

    @Primitive({"caml_unix_write_bigarray"})
    public static Object writeBigarray(OCamlRuntime rt, Object fd, Object ba, Object ofs, Object len, Object single) {
        byte[] tmp = new byte[i(len)];
        ((BigArray) ba).data.get(i(ofs), tmp);
        return write(rt, fd, new MlString(tmp), 0L, len);
    }

    static boolean hasNul(byte[] s) {
        for (byte x : s) if (x == 0) return true;
        return false;
    }

    /** As the C library: channels only on open descriptors that are not datagram sockets. */
    private static void checkChannelable(OCamlRuntime rt, int fd, String fn) {
        if (fd <= 2) return;
        Posix.Stat st;
        try {
            st = Posix.fstat(fd);
        } catch (Posix.Error e) {
            throw unixError(rt, e.errno, fn, "");
        }
        if ((st.mode() & 0170000) == 0140000) {
            try (Arena a = Arena.ofConfined()) {
                MemorySegment v = a.allocate(INT);
                MemorySegment len = a.allocate(INT);
                len.set(INT, 0, 4);
                Posix.call("getsockopt", FunctionDescriptor.of(INT, INT, INT, INT, PTR, PTR), "", fd,
                        SOCKOPTS[1][3][0], SOCKOPTS[1][3][1], v, len); // SOL_SOCKET, SO_TYPE
                if (v.get(INT, 0) != 1) throw unixError(rt, EINVAL, fn, "");
            } catch (Posix.Error e) {
                throw unixError(rt, e.errno, fn, "");
            }
        }
    }

    @Primitive({"caml_unix_inchannel_of_filedescr"})
    public static Object inChannelOfDescr(OCamlRuntime rt, Object fd) {
        checkChannelable(rt, i(fd), "in_channel_of_descr");
        return rt.io.openChannel(i(fd), false);
    }

    @Primitive({"caml_unix_outchannel_of_filedescr"})
    public static Object outChannelOfDescr(OCamlRuntime rt, Object fd) {
        checkChannelable(rt, i(fd), "out_channel_of_descr");
        return rt.io.openChannel(i(fd), true);
    }

    @Primitive("caml_unix_lseek")
    public static Object lseek(OCamlRuntime rt, Object fd, Object ofs, Object cmd) {
        return unix(rt, "lseek", "", () -> Posix.lseek(i(fd), (Long) ofs, i(cmd)));
    }

    @Primitive("caml_unix_lseek_64")
    public static Object lseek64(OCamlRuntime rt, Object fd, Object ofs, Object cmd) {
        return unix(rt, "lseek", "", () -> new Int64Box(Posix.lseek(i(fd), ((Int64Box) ofs).value, i(cmd))));
    }

    @Primitive({"caml_unix_truncate", "caml_unix_truncate_64"})
    public static Object truncate(OCamlRuntime rt, Object path, Object len) {
        long l = len instanceof Int64Box x ? x.value : (Long) len;
        return unix(rt, "truncate", str(path), () -> {
            try (Arena a = Arena.ofConfined()) {
                Posix.call("truncate", FunctionDescriptor.of(INT, PTR, LONG), str(path), Posix.cstring(a, b(path)), l);
            }
            return Values.UNIT;
        });
    }

    @Primitive({"caml_unix_ftruncate", "caml_unix_ftruncate_64"})
    public static Object ftruncate(OCamlRuntime rt, Object fd, Object len) {
        long l = len instanceof Int64Box x ? x.value : (Long) len;
        return unix(rt, "ftruncate", "", () -> {
            Posix.call("ftruncate", FunctionDescriptor.of(INT, INT, LONG), "", i(fd), l);
            return Values.UNIT;
        });
    }

    static Object stats(Posix.Stat st, boolean large) {
        int fmt = st.mode() & 0170000;
        long kind = switch (fmt) {
            case 0040000 -> 1;
            case 0020000 -> 2;
            case 0060000 -> 3;
            case 0120000 -> 4;
            case 0010000 -> 5;
            case 0140000 -> 6;
            default -> 0;
        };
        return Block.of(0, st.dev(), st.ino(), kind, (long) (st.mode() & 07777), st.nlink(), (long) st.uid(),
                (long) st.gid(), st.rdev(), large ? new Int64Box(st.size()) : (Object) Values.wrap(st.size()),
                st.atime(), st.mtime(), st.ctime());
    }

    @Primitive("caml_unix_stat") public static Object stat(OCamlRuntime rt, Object p) { return unix(rt, "stat", str(p), () -> stats(Posix.stat(b(p), true), false)); }
    @Primitive("caml_unix_lstat") public static Object lstat(OCamlRuntime rt, Object p) { return unix(rt, "lstat", str(p), () -> stats(Posix.stat(b(p), false), false)); }
    @Primitive("caml_unix_fstat") public static Object fstat(OCamlRuntime rt, Object fd) { return unix(rt, "fstat", "", () -> stats(Posix.fstat(i(fd)), false)); }
    @Primitive("caml_unix_stat_64") public static Object stat64(OCamlRuntime rt, Object p) { return unix(rt, "stat", str(p), () -> stats(Posix.stat(b(p), true), true)); }
    @Primitive("caml_unix_lstat_64") public static Object lstat64(OCamlRuntime rt, Object p) { return unix(rt, "lstat", str(p), () -> stats(Posix.stat(b(p), false), true)); }
    @Primitive("caml_unix_fstat_64") public static Object fstat64(OCamlRuntime rt, Object fd) { return unix(rt, "fstat", "", () -> stats(Posix.fstat(i(fd)), true)); }

    @Primitive("caml_unix_isatty")
    public static Object isatty(Object fd) {
        try {
            return Values.bool(Posix.intCall("isatty", i(fd)) == 1);
        } catch (Posix.Error e) {
            return Values.FALSE;
        }
    }

    @Primitive("caml_unix_unlink") public static Object unlink(OCamlRuntime rt, Object p) { return unix(rt, "unlink", str(p), () -> { Posix.pathCall("unlink", b(p)); return Values.UNIT; }); }
    @Primitive("caml_unix_rmdir") public static Object rmdir(OCamlRuntime rt, Object p) { return unix(rt, "rmdir", str(p), () -> { Posix.pathCall("rmdir", b(p)); return Values.UNIT; }); }
    @Primitive("caml_unix_chdir") public static Object chdir(OCamlRuntime rt, Object p) { return unix(rt, "chdir", str(p), () -> { Posix.pathCall("chdir", b(p)); return Values.UNIT; }); }
    @Primitive("caml_unix_chroot") public static Object chroot(OCamlRuntime rt, Object p) { return unix(rt, "chroot", str(p), () -> { Posix.pathCall("chroot", b(p)); return Values.UNIT; }); }
    @Primitive("caml_unix_mkdir") public static Object mkdir(OCamlRuntime rt, Object p, Object perm) { return unix(rt, "mkdir", str(p), () -> { Posix.pathIntCall("mkdir", b(p), i(perm)); return Values.UNIT; }); }
    @Primitive("caml_unix_chmod") public static Object chmod(OCamlRuntime rt, Object p, Object perm) { return unix(rt, "chmod", str(p), () -> { Posix.pathIntCall("chmod", b(p), i(perm)); return Values.UNIT; }); }
    @Primitive("caml_unix_mkfifo") public static Object mkfifo(OCamlRuntime rt, Object p, Object perm) { return unix(rt, "mkfifo", str(p), () -> { Posix.pathIntCall("mkfifo", b(p), i(perm)); return Values.UNIT; }); }
    @Primitive("caml_unix_rename") public static Object rename(OCamlRuntime rt, Object p, Object q) { return unix(rt, "rename", str(p), () -> { Posix.pathPathCall("rename", b(p), b(q)); return Values.UNIT; }); }

    @Primitive("caml_unix_link")
    public static Object link(OCamlRuntime rt, Object follow, Object p, Object q) {
        return unix(rt, "link", str(q), () -> {
            Posix.pathPathCall("link", b(p), b(q));
            return Values.UNIT;
        });
    }

    @Primitive("caml_unix_symlink")
    public static Object symlink(OCamlRuntime rt, Object toDir, Object p, Object q) {
        return unix(rt, "symlink", str(q), () -> {
            Posix.pathPathCall("symlink", b(p), b(q));
            return Values.UNIT;
        });
    }

    @Primitive("caml_unix_has_symlink")
    public static Object hasSymlink(Object unit) {
        return Values.TRUE;
    }

    @Primitive("caml_unix_readlink")
    public static Object readlink(OCamlRuntime rt, Object p) {
        return unix(rt, "readlink", str(p), () -> {
            try (Arena a = Arena.ofConfined()) {
                MemorySegment buf = a.allocate(4096);
                long n = Posix.call("readlink", FunctionDescriptor.of(LONG, PTR, PTR, LONG), str(p),
                        Posix.cstring(a, b(p)), buf, 4096L);
                return new MlString(buf.asSlice(0, n).toArray(ValueLayout.JAVA_BYTE));
            }
        });
    }

    @Primitive("caml_unix_realpath")
    public static Object realpath(OCamlRuntime rt, Object p) {
        return unix(rt, "realpath", str(p), () -> {
            try (Arena a = Arena.ofConfined()) {
                MemorySegment buf = a.allocate(4096);
                Posix.callPtr("realpath", FunctionDescriptor.of(PTR, PTR, PTR), str(p), Posix.cstring(a, b(p)), buf);
                return MlString.of(buf.getString(0));
            }
        });
    }

    @Primitive("caml_unix_getcwd")
    public static Object getcwd(OCamlRuntime rt, Object unit) {
        return unix(rt, "getcwd", "", () -> MlString.of(Posix.getcwd()));
    }

    @Primitive("caml_unix_chown")
    public static Object chown(OCamlRuntime rt, Object p, Object uid, Object gid) {
        return unix(rt, "chown", str(p), () -> {
            try (Arena a = Arena.ofConfined()) {
                Posix.call("chown", FunctionDescriptor.of(INT, PTR, INT, INT), str(p), Posix.cstring(a, b(p)), i(uid), i(gid));
            }
            return Values.UNIT;
        });
    }

    @Primitive("caml_unix_fchown") public static Object fchown(OCamlRuntime rt, Object fd, Object u, Object g) { return unix(rt, "fchown", "", () -> { Posix.intCall("fchown", i(fd), i(u), i(g)); return Values.UNIT; }); }
    @Primitive("caml_unix_fchmod") public static Object fchmod(OCamlRuntime rt, Object fd, Object perm) { return unix(rt, "fchmod", "", () -> { Posix.intCall("fchmod", i(fd), i(perm)); return Values.UNIT; }); }
    @Primitive("caml_unix_umask") public static Object umask(Object perm) { return (long) Posix.intCall("umask", i(perm)); }

    @Primitive("caml_unix_access")
    public static Object access(OCamlRuntime rt, Object p, Object perms) {
        int mode = 0;
        int[] bits = {4, 2, 1, 0};
        for (Object o : list(perms)) mode |= bits[i(o)];
        int m = mode;
        return unix(rt, "access", str(p), () -> {
            Posix.pathIntCall("access", b(p), m);
            return Values.UNIT;
        });
    }

    @Primitive("caml_unix_dup")
    public static Object dup(OCamlRuntime rt, Object cloexec, Object fd) {
        return unix(rt, "dup", "", () -> (long) Posix.callVariadic("fcntl", FunctionDescriptor.of(INT, INT, INT, INT), 2,
                "", i(fd), Values.isTrue(cloexecDefault(cloexec)) ? org.ocaml4j.core.Platform.F_DUPFD_CLOEXEC
                        : org.ocaml4j.core.Platform.F_DUPFD, 0));
    }

    static Object cloexecDefault(Object opt) {
        return opt instanceof Block b ? b.get(0) : Values.FALSE;
    }

    @Primitive("caml_unix_dup2")
    public static Object dup2(OCamlRuntime rt, Object cloexec, Object src, Object dst) {
        return unix(rt, "dup2", "", () -> {
            Posix.intCall("dup2", i(src), i(dst));
            rt.io.forget(i(dst));
            return Values.UNIT;
        });
    }

    private static Object fcntlFlags(OCamlRuntime rt, Object fd, int getCmd, int setCmd, int bit, boolean on, String fn) {
        return unix(rt, fn, "", () -> {
            long cur = Posix.callVariadic("fcntl", FunctionDescriptor.of(INT, INT, INT, INT), 2, "", i(fd), getCmd, 0);
            long nv = on ? (cur | bit) : (cur & ~bit);
            Posix.callVariadic("fcntl", FunctionDescriptor.of(INT, INT, INT, INT), 2, "", i(fd), setCmd, (int) nv);
            return Values.UNIT;
        });
    }

    /** fcntl(fd, F_SETFD, FD_CLOEXEC), where the C library has no flag for it (macOS pipe/socket/accept). */
    private static void setCloexecFd(int fd) {
        Posix.callVariadic("fcntl", FunctionDescriptor.of(INT, INT, INT, INT), 2, "", fd,
                org.ocaml4j.core.Platform.F_SETFD, org.ocaml4j.core.Platform.FD_CLOEXEC);
    }

    @Primitive("caml_unix_set_nonblock") public static Object setNonblock(OCamlRuntime rt, Object fd) { return fcntlFlags(rt, fd, 3, 4, O_NONBLOCK, true, "set_nonblock"); }
    @Primitive("caml_unix_clear_nonblock") public static Object clearNonblock(OCamlRuntime rt, Object fd) { return fcntlFlags(rt, fd, 3, 4, O_NONBLOCK, false, "clear_nonblock"); }
    @Primitive("caml_unix_set_close_on_exec") public static Object setCloexec(OCamlRuntime rt, Object fd) { return fcntlFlags(rt, fd, 1, 2, 1, true, "set_close_on_exec"); }
    @Primitive("caml_unix_clear_close_on_exec") public static Object clearCloexec(OCamlRuntime rt, Object fd) { return fcntlFlags(rt, fd, 1, 2, 1, false, "clear_close_on_exec"); }

    @Primitive("caml_unix_pipe")
    public static Object pipe(OCamlRuntime rt, Object cloexec, Object unit) {
        return unix(rt, "pipe", "", () -> {
            try (Arena a = Arena.ofConfined()) {
                MemorySegment fds = a.allocate(INT, 2);
                boolean cx = Values.isTrue(cloexecDefault(cloexec));
                if (org.ocaml4j.core.Platform.HAS_PIPE2_ACCEPT4) {
                    Posix.call("pipe2", FunctionDescriptor.of(INT, PTR, INT), "", fds, cx ? O_CLOEXEC : 0);
                } else {
                    Posix.call("pipe", FunctionDescriptor.of(INT, PTR), "", fds);
                    if (cx) {
                        setCloexecFd(fds.getAtIndex(INT, 0));
                        setCloexecFd(fds.getAtIndex(INT, 1));
                    }
                }
                return Block.of(0, (long) fds.getAtIndex(INT, 0), (long) fds.getAtIndex(INT, 1));
            }
        });
    }

    // ---- directories: a dir_handle is an Abstract holding the DIR* address

    @Primitive("caml_unix_opendir")
    public static Object opendir(OCamlRuntime rt, Object p) {
        return unix(rt, "opendir", str(p), () -> {
            try (Arena a = Arena.ofConfined()) {
                return new Abstract(Posix.callPtr("opendir", FunctionDescriptor.of(PTR, PTR), str(p), Posix.cstring(a, b(p))));
            }
        });
    }

    @Primitive("caml_unix_readdir")
    public static Object readdir(OCamlRuntime rt, Object d) {
        MemorySegment dir = (MemorySegment) ((Abstract) d).payload;
        if (dir == null) throw unixError(rt, 9, "readdir", "");
        try {
            MemorySegment e = Posix.callPtr("readdir", FunctionDescriptor.of(PTR, PTR), "", dir);
            return MlString.of(e.reinterpret(19 + 256).getString(19));
        } catch (Posix.Error err) {
            throw MlError.endOfFile(); // NULL: end of directory
        }
    }

    @Primitive("caml_unix_rewinddir")
    public static Object rewinddir(Object d) {
        MemorySegment dir = (MemorySegment) ((Abstract) d).payload;
        try {
            Posix.call("rewinddir", FunctionDescriptor.of(INT, PTR), "", dir);
        } catch (Posix.Error ignored) {
            // rewinddir returns void; the int result is meaningless
        }
        return Values.UNIT;
    }

    @Primitive("caml_unix_closedir")
    public static Object closedir(OCamlRuntime rt, Object d) {
        Abstract h = (Abstract) d;
        MemorySegment dir = (MemorySegment) h.payload;
        if (dir == null) throw unixError(rt, 9, "closedir", "");
        h.payload = null;
        return unix(rt, "closedir", "", () -> {
            Posix.call("closedir", FunctionDescriptor.of(INT, PTR), "", dir);
            return Values.UNIT;
        });
    }

    // ------------------------------------------------------------------ time

    @Primitive({"caml_unix_time", "caml_unix_time_unboxed"})
    public static Object time(Object unit) {
        return (double) (System.currentTimeMillis() / 1000);
    }

    @Primitive({"caml_unix_gettimeofday", "caml_unix_gettimeofday_unboxed"})
    public static Object gettimeofday(Object unit) {
        java.time.Instant now = java.time.Instant.now();
        return now.getEpochSecond() + now.getNano() / 1e9;
    }

    static Object tm(MemorySegment t) {
        return Block.of(0, (long) t.get(INT, 0), (long) t.get(INT, 4), (long) t.get(INT, 8), (long) t.get(INT, 12),
                (long) t.get(INT, 16), (long) t.get(INT, 20), (long) t.get(INT, 24), (long) t.get(INT, 28),
                Values.bool(t.get(INT, 32) > 0));
    }

    private static Object timeConv(OCamlRuntime rt, String fn, Object t) {
        return unix(rt, fn, "", () -> {
            try (Arena a = Arena.ofConfined()) {
                MemorySegment clock = a.allocate(LONG);
                clock.set(LONG, 0, (long) (double) (Double) t);
                MemorySegment out = a.allocate(56);
                Posix.callPtr(fn + "_r", FunctionDescriptor.of(PTR, PTR, PTR), "", clock, out);
                return tm(out);
            }
        });
    }

    @Primitive("caml_unix_gmtime") public static Object gmtime(OCamlRuntime rt, Object t) { return timeConv(rt, "gmtime", t); }
    @Primitive("caml_unix_localtime") public static Object localtime(OCamlRuntime rt, Object t) { return timeConv(rt, "localtime", t); }

    @Primitive("caml_unix_mktime")
    public static Object mktime(OCamlRuntime rt, Object t) {
        Object[] f = ((Block) t).toArray();
        try (Arena a = Arena.ofConfined()) {
            MemorySegment tm = a.allocate(56);
            for (int k = 0; k < 6; k++) tm.set(INT, k * 4L, i(f[k]));
            tm.set(INT, 32, -1);
            long clock;
            try {
                clock = Posix.call("mktime", FunctionDescriptor.of(LONG, PTR), "", tm);
            } catch (Posix.Error e) {
                throw unixError(rt, 34, "mktime", "");
            }
            return Block.of(0, (double) clock, tm(tm));
        }
    }

    @Primitive("caml_unix_sleep")
    public static Object sleep(Object seconds) {
        double s = (Double) seconds;
        if (s > 0) {
            try {
                Thread.sleep((long) (s * 1000), (int) ((s * 1e9) % 1e6));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        return Values.UNIT;
    }

    @Primitive("caml_unix_times")
    public static Object times(Object unit) {
        var bean = java.lang.management.ManagementFactory.getThreadMXBean();
        double user = bean.isCurrentThreadCpuTimeSupported() ? bean.getCurrentThreadUserTime() / 1e9 : 0;
        double total = java.lang.management.ManagementFactory.getRuntimeMXBean().getUptime() / 1e3;
        double cpu = ((com.sun.management.OperatingSystemMXBean) java.lang.management.ManagementFactory
                .getOperatingSystemMXBean()).getProcessCpuTime() / 1e9;
        return Block.of(0, Math.max(user, cpu), Math.max(0, cpu - user), 0.0, 0.0 * total);
    }

    @Primitive("caml_unix_utimes")
    public static Object utimes(OCamlRuntime rt, Object p, Object atime, Object mtime) {
        return unix(rt, "utimes", str(p), () -> {
            try (Arena a = Arena.ofConfined()) {
                double at = (Double) atime;
                double mt = (Double) mtime;
                MemorySegment tv = MemorySegment.NULL;
                if (at != 0.0 || mt != 0.0) {
                    tv = a.allocate(32);
                    tv.set(LONG, 0, (long) at);
                    tv.set(LONG, 8, (long) ((at - Math.floor(at)) * 1e6));
                    tv.set(LONG, 16, (long) mt);
                    tv.set(LONG, 24, (long) ((mt - Math.floor(mt)) * 1e6));
                }
                Posix.call("utimes", FunctionDescriptor.of(INT, PTR, PTR), str(p), Posix.cstring(a, b(p)), tv);
            }
            return Values.UNIT;
        });
    }

    @Primitive("caml_unix_alarm")
    public static Object alarm(OCamlRuntime rt, Object secs) {
        throw unixError(rt, ENOSYS, "alarm", "");
    }

    // ------------------------------------------------------------------ users

    @Primitive("caml_unix_getlogin")
    public static Object getlogin(OCamlRuntime rt, Object unit) {
        String u = System.getProperty("user.name");
        if (u == null) throw MlError.notFound();
        return MlString.of(u);
    }

    private static Object passwd(MemorySegment p) {
        MemorySegment s = p.reinterpret(72);
        return Block.of(0, cstr(s.get(PTR, 0)), cstr(s.get(PTR, 8)), (long) s.get(INT, 16), (long) s.get(INT, 20),
                cstr(s.get(PTR, org.ocaml4j.core.Platform.PW_GECOS)), cstr(s.get(PTR, org.ocaml4j.core.Platform.PW_DIR)),
                cstr(s.get(PTR, org.ocaml4j.core.Platform.PW_SHELL)));
    }

    private static MlString cstr(MemorySegment p) {
        if (p.address() == 0) return MlString.of("");
        return MlString.of(p.reinterpret(65536).getString(0));
    }

    @Primitive("caml_unix_getpwnam")
    public static Object getpwnam(Object name) {
        try (Arena a = Arena.ofConfined()) {
            return passwd(Posix.callPtr("getpwnam", FunctionDescriptor.of(PTR, PTR), "", Posix.cstring(a, b(name))));
        } catch (Posix.Error e) {
            throw MlError.notFound();
        }
    }

    @Primitive("caml_unix_getpwuid")
    public static Object getpwuid(Object uid) {
        try {
            return passwd(Posix.callPtr("getpwuid", FunctionDescriptor.of(PTR, INT), "", i(uid)));
        } catch (Posix.Error e) {
            throw MlError.notFound();
        }
    }

    private static Object group(MemorySegment p) {
        MemorySegment s = p.reinterpret(32);
        List<String> mem = new ArrayList<>();
        MemorySegment arr = s.get(PTR, 24).reinterpret(8L * 4096);
        for (int k = 0; arr.address() != 0 && k < 4096; k++) {
            MemorySegment m = arr.getAtIndex(PTR, k);
            if (m.address() == 0) break;
            mem.add(m.reinterpret(65536).getString(0));
        }
        return Block.of(0, cstr(s.get(PTR, 0)), cstr(s.get(PTR, 8)), (long) s.get(INT, 16), stringArray(mem));
    }

    @Primitive("caml_unix_getgrnam")
    public static Object getgrnam(Object name) {
        try (Arena a = Arena.ofConfined()) {
            return group(Posix.callPtr("getgrnam", FunctionDescriptor.of(PTR, PTR), "", Posix.cstring(a, b(name))));
        } catch (Posix.Error e) {
            throw MlError.notFound();
        }
    }

    @Primitive("caml_unix_getgrgid")
    public static Object getgrgid(Object gid) {
        try {
            return group(Posix.callPtr("getgrgid", FunctionDescriptor.of(PTR, INT), "", i(gid)));
        } catch (Posix.Error e) {
            throw MlError.notFound();
        }
    }

    @Primitive("caml_unix_getgroups")
    public static Object getgroups(OCamlRuntime rt, Object unit) {
        return unix(rt, "getgroups", "", () -> {
            try (Arena a = Arena.ofConfined()) {
                MemorySegment buf = a.allocate(INT, 65536);
                int n = (int) Posix.call("getgroups", FunctionDescriptor.of(INT, INT, PTR), "", 65536, buf);
                if (n == 0) return Block.atom(0);
                Object[] f = new Object[n];
                for (int k = 0; k < n; k++) f[k] = (long) buf.getAtIndex(INT, k);
                return Block.array(0, f);
            }
        });
    }

    @Primitive("caml_unix_gethostname")
    public static Object gethostname(OCamlRuntime rt, Object unit) {
        return unix(rt, "gethostname", "", () -> {
            try (Arena a = Arena.ofConfined()) {
                MemorySegment buf = a.allocate(256);
                Posix.call("gethostname", FunctionDescriptor.of(INT, PTR, LONG), "", buf, 256L);
                return MlString.of(buf.getString(0));
            }
        });
    }

    // ------------------------------------------------------------------ sockets

    private static final int[] DOMAINS = {org.ocaml4j.core.Platform.AF_UNIX, org.ocaml4j.core.Platform.AF_INET,
        org.ocaml4j.core.Platform.AF_INET6};
    private static final int[] TYPES = {1, 2, 3, 5};

    @Primitive("caml_unix_inet_addr_of_string")
    public static Object inetAddrOfString(Object s) {
        try (Arena a = Arena.ofConfined()) {
            MemorySegment buf = a.allocate(16);
            MemorySegment src = Posix.cstring(a, b(s));
            if (Posix.call("inet_pton", FunctionDescriptor.of(INT, INT, PTR, PTR), "", 2, src, buf) == 1) {
                return new MlString(buf.asSlice(0, 4).toArray(ValueLayout.JAVA_BYTE));
            }
            if (Posix.call("inet_pton", FunctionDescriptor.of(INT, INT, PTR, PTR), "", 10, src, buf) == 1) {
                return new MlString(buf.asSlice(0, 16).toArray(ValueLayout.JAVA_BYTE));
            }
        } catch (Posix.Error ignored) {
            // fall through
        }
        throw MlError.failure("inet_addr_of_string");
    }

    @Primitive("caml_unix_string_of_inet_addr")
    public static Object stringOfInetAddr(Object addr) {
        try {
            return MlString.of(java.net.InetAddress.getByAddress(b(addr)).getHostAddress()
                    .replaceAll("(^|:)0(:0)+(:|$)", "::").replaceFirst(":::", "::"));
        } catch (java.net.UnknownHostException e) {
            throw MlError.failure("string_of_inet_addr");
        }
    }

    /** Builds a C sockaddr for an OCaml sockaddr; returns the segment, its length in sizes[0]. */
    static MemorySegment sockaddr(Arena a, Object addr, int[] len) {
        Block s = (Block) addr;
        if (s.tag == 0) { // ADDR_UNIX
            byte[] path = b(s.get(0));
            int max = org.ocaml4j.core.Platform.SUN_PATH_MAX;
            MemorySegment m = a.allocate(2 + max);
            int n = Math.min(path.length, max - 1);
            MemorySegment.copy(path, 0, m, ValueLayout.JAVA_BYTE, 2, n);
            len[0] = 2 + n + 1;
            org.ocaml4j.core.Platform.setFamily(m, org.ocaml4j.core.Platform.AF_UNIX, len[0]);
            return m;
        }
        byte[] ip = b(s.get(0));
        int port = i(s.get(1));
        if (ip.length == 4) {
            MemorySegment m = a.allocate(16);
            org.ocaml4j.core.Platform.setFamily(m, org.ocaml4j.core.Platform.AF_INET, 16);
            m.set(ValueLayout.JAVA_BYTE, 2, (byte) (port >> 8));
            m.set(ValueLayout.JAVA_BYTE, 3, (byte) port);
            MemorySegment.copy(ip, 0, m, ValueLayout.JAVA_BYTE, 4, 4);
            len[0] = 16;
            return m;
        }
        MemorySegment m = a.allocate(28);
        org.ocaml4j.core.Platform.setFamily(m, org.ocaml4j.core.Platform.AF_INET6, 28);
        m.set(ValueLayout.JAVA_BYTE, 2, (byte) (port >> 8));
        m.set(ValueLayout.JAVA_BYTE, 3, (byte) port);
        MemorySegment.copy(ip, 0, m, ValueLayout.JAVA_BYTE, 8, 16);
        len[0] = 28;
        return m;
    }

    static Object ofSockaddr(MemorySegment m, int len) {
        if (len < 2) return Block.of(0, MlString.of("")); // unnamed Unix-domain socket
        int family = org.ocaml4j.core.Platform.family(m);
        if (family == org.ocaml4j.core.Platform.AF_UNIX) {
            String path = len > 2 ? m.getString(2) : "";
            return Block.of(0, MlString.of(path));
        }
        int port = ((m.get(ValueLayout.JAVA_BYTE, 2) & 0xFF) << 8) | (m.get(ValueLayout.JAVA_BYTE, 3) & 0xFF);
        byte[] ip = family == org.ocaml4j.core.Platform.AF_INET ? m.asSlice(4, 4).toArray(ValueLayout.JAVA_BYTE) : m.asSlice(8, 16).toArray(ValueLayout.JAVA_BYTE);
        return Block.of(1, new MlString(ip), (long) port);
    }

    @Primitive("caml_unix_socket")
    public static Object socket(OCamlRuntime rt, Object cloexec, Object domain, Object type, Object proto) {
        boolean cx = Values.isTrue(cloexecDefault(cloexec));
        int t = TYPES[i(type)] | (cx ? org.ocaml4j.core.Platform.SOCK_CLOEXEC : 0);
        return unix(rt, "socket", "", () -> {
            int s = Posix.intCall("socket", DOMAINS[i(domain)], t, i(proto));
            if (cx && org.ocaml4j.core.Platform.SOCK_CLOEXEC == 0) setCloexecFd(s);
            return (long) s;
        });
    }

    @Primitive("caml_unix_socketpair")
    public static Object socketpair(OCamlRuntime rt, Object cloexec, Object domain, Object type, Object proto) {
        return unix(rt, "socketpair", "", () -> {
            try (Arena a = Arena.ofConfined()) {
                MemorySegment fds = a.allocate(INT, 2);
                Posix.call("socketpair", FunctionDescriptor.of(INT, INT, INT, INT, PTR), "", DOMAINS[i(domain)],
                        TYPES[i(type)], i(proto), fds);
                return Block.of(0, (long) fds.getAtIndex(INT, 0), (long) fds.getAtIndex(INT, 1));
            }
        });
    }

    private static Object addrCall(OCamlRuntime rt, String fn, Object fd, Object addr) {
        return unix(rt, fn, "", () -> {
            try (Arena a = Arena.ofConfined()) {
                int[] len = new int[1];
                MemorySegment m = sockaddr(a, addr, len);
                Posix.call(fn, FunctionDescriptor.of(INT, INT, PTR, INT), "", i(fd), m, len[0]);
                return Values.UNIT;
            }
        });
    }

    @Primitive("caml_unix_bind") public static Object bind(OCamlRuntime rt, Object fd, Object addr) { return addrCall(rt, "bind", fd, addr); }
    @Primitive("caml_unix_connect") public static Object connect(OCamlRuntime rt, Object fd, Object addr) { return addrCall(rt, "connect", fd, addr); }
    @Primitive("caml_unix_listen") public static Object listen(OCamlRuntime rt, Object fd, Object n) { return unix(rt, "listen", "", () -> { Posix.intCall("listen", i(fd), i(n)); return Values.UNIT; }); }
    @Primitive("caml_unix_shutdown") public static Object shutdown(OCamlRuntime rt, Object fd, Object how) { return unix(rt, "shutdown", "", () -> { Posix.intCall("shutdown", i(fd), i(how)); return Values.UNIT; }); }

    private static Object nameCall(OCamlRuntime rt, String fn, Object fd) {
        return unix(rt, fn, "", () -> {
            try (Arena a = Arena.ofConfined()) {
                MemorySegment m = a.allocate(128);
                MemorySegment len = a.allocate(INT);
                len.set(INT, 0, 128);
                Posix.call(fn, FunctionDescriptor.of(INT, INT, PTR, PTR), "", i(fd), m, len);
                return ofSockaddr(m, len.get(INT, 0));
            }
        });
    }

    @Primitive("caml_unix_getsockname") public static Object getsockname(OCamlRuntime rt, Object fd) { return nameCall(rt, "getsockname", fd); }
    @Primitive("caml_unix_getpeername") public static Object getpeername(OCamlRuntime rt, Object fd) { return nameCall(rt, "getpeername", fd); }

    @Primitive("caml_unix_accept")
    public static Object accept(OCamlRuntime rt, Object cloexec, Object fd) {
        return unix(rt, "accept", "", () -> {
            try (Arena a = Arena.ofConfined()) {
                MemorySegment m = a.allocate(128);
                MemorySegment len = a.allocate(INT);
                len.set(INT, 0, 128);
                boolean cx = Values.isTrue(cloexecDefault(cloexec));
                long s;
                if (org.ocaml4j.core.Platform.HAS_PIPE2_ACCEPT4) {
                    s = Posix.call("accept4", FunctionDescriptor.of(INT, INT, PTR, PTR, INT), "", i(fd), m, len,
                            cx ? O_CLOEXEC : 0);
                } else {
                    s = Posix.call("accept", FunctionDescriptor.of(INT, INT, PTR, PTR), "", i(fd), m, len);
                    if (cx) setCloexecFd((int) s);
                }
                return Block.of(0, s, ofSockaddr(m, len.get(INT, 0)));
            }
        });
    }

    private static int msgFlags(Object l) {
        int f = 0;
        int[] bits = {1, 4, 2};
        for (Object o : list(l)) f |= bits[i(o)];
        return f;
    }

    @Primitive("caml_unix_recv")
    public static Object recv(OCamlRuntime rt, Object fd, Object buf, Object ofs, Object len, Object flags) {
        return unix(rt, "recv", "", () -> {
            try (Arena a = Arena.ofConfined()) {
                MemorySegment m = a.allocate(Math.max(1, i(len)));
                long n = Posix.call("recv", FunctionDescriptor.of(LONG, INT, PTR, LONG, INT), "", i(fd), m, (long) i(len),
                        msgFlags(flags));
                MemorySegment.copy(m, ValueLayout.JAVA_BYTE, 0, b(buf), i(ofs), (int) n);
                return n;
            }
        });
    }

    @Primitive("caml_unix_recvfrom")
    public static Object recvfrom(OCamlRuntime rt, Object fd, Object buf, Object ofs, Object len, Object flags) {
        return unix(rt, "recvfrom", "", () -> {
            try (Arena a = Arena.ofConfined()) {
                MemorySegment m = a.allocate(Math.max(1, i(len)));
                MemorySegment addr = a.allocate(128);
                MemorySegment alen = a.allocate(INT);
                alen.set(INT, 0, 128);
                long n = Posix.call("recvfrom", FunctionDescriptor.of(LONG, INT, PTR, LONG, INT, PTR, PTR), "", i(fd), m,
                        (long) i(len), msgFlags(flags), addr, alen);
                MemorySegment.copy(m, ValueLayout.JAVA_BYTE, 0, b(buf), i(ofs), (int) n);
                return Block.of(0, n, ofSockaddr(addr, alen.get(INT, 0)));
            }
        });
    }

    @Primitive("caml_unix_send")
    public static Object send(OCamlRuntime rt, Object fd, Object buf, Object ofs, Object len, Object flags) {
        return unix(rt, "send", "", () -> {
            try (Arena a = Arena.ofConfined()) {
                MemorySegment m = a.allocate(Math.max(1, i(len)));
                MemorySegment.copy(b(buf), i(ofs), m, ValueLayout.JAVA_BYTE, 0, i(len));
                return Posix.call("send", FunctionDescriptor.of(LONG, INT, PTR, LONG, INT), "", i(fd), m, (long) i(len),
                        msgFlags(flags));
            }
        });
    }

    @Primitive({"caml_unix_sendto", "caml_unix_sendto_native"})
    public static Object sendto(OCamlRuntime rt, Object... args) {
        Object fd = args[0];
        Object buf = args[1];
        Object ofs = args[2];
        Object len = args[3];
        Object flags = args[4];
        Object addr = args[5];
        return unix(rt, "sendto", "", () -> {
            try (Arena a = Arena.ofConfined()) {
                MemorySegment m = a.allocate(Math.max(1, i(len)));
                MemorySegment.copy(b(buf), i(ofs), m, ValueLayout.JAVA_BYTE, 0, i(len));
                int[] alen = new int[1];
                MemorySegment sa = sockaddr(a, addr, alen);
                return Posix.call("sendto", FunctionDescriptor.of(LONG, INT, PTR, LONG, INT, PTR, INT), "", i(fd), m,
                        (long) i(len), msgFlags(flags), sa, alen[0]);
            }
        });
    }

    /** Socket options: (level, name) per option of each Unix.SO kind (per platform). */
    private static final int[][][] SOCKOPTS = org.ocaml4j.core.Platform.SOCKOPTS;

    @Primitive("caml_unix_getsockopt")
    public static Object getsockopt(OCamlRuntime rt, Object kind, Object fd, Object opt) {
        int k = i(kind);
        int[] lv = SOCKOPTS[k][i(opt)];
        return unix(rt, "getsockopt", "", () -> {
            try (Arena a = Arena.ofConfined()) {
                MemorySegment v = a.allocate(16);
                MemorySegment len = a.allocate(INT);
                len.set(INT, 0, 16);
                Posix.call("getsockopt", FunctionDescriptor.of(INT, INT, INT, INT, PTR, PTR), "", i(fd), lv[0], lv[1], v, len);
                return switch (k) {
                    case 0 -> Values.bool(v.get(INT, 0) != 0);
                    case 1 -> (long) v.get(INT, 0);
                    case 2 -> v.get(INT, 0) == 0 ? Values.UNIT : Block.of(0, (long) v.get(INT, 4));
                    case 3 -> org.ocaml4j.core.Platform.timeval(v);
                    default -> v.get(INT, 0) == 0 ? Values.UNIT : Block.of(0, errorVariant(v.get(INT, 0)));
                };
            }
        });
    }

    @Primitive("caml_unix_setsockopt")
    public static Object setsockopt(OCamlRuntime rt, Object kind, Object fd, Object opt, Object value) {
        int k = i(kind);
        int[] lv = SOCKOPTS[k][i(opt)];
        return unix(rt, "setsockopt", "", () -> {
            try (Arena a = Arena.ofConfined()) {
                MemorySegment v = a.allocate(16);
                int len = 4;
                switch (k) {
                    case 0 -> v.set(INT, 0, Values.isTrue(value) ? 1 : 0);
                    case 1 -> v.set(INT, 0, i(value));
                    case 2 -> {
                        if (value instanceof Block some) {
                            v.set(INT, 0, 1);
                            v.set(INT, 4, i(some.get(0)));
                        }
                        len = 8;
                    }
                    case 3 -> {
                        org.ocaml4j.core.Platform.setTimeval(v, (Double) value);
                        len = 16;
                    }
                    default -> throw unixError(rt, EINVAL, "setsockopt", "");
                }
                Posix.call("setsockopt", FunctionDescriptor.of(INT, INT, INT, INT, PTR, INT), "", i(fd), lv[0], lv[1], v, len);
                return Values.UNIT;
            }
        });
    }

    @Primitive("caml_unix_select")
    public static Object select(OCamlRuntime rt, Object rd, Object wr, Object ex, Object timeout) {
        return unix(rt, "select", "", () -> {
            try (Arena a = Arena.ofConfined()) {
                List<Object> r = list(rd);
                List<Object> w = list(wr);
                List<Object> e = list(ex);
                MemorySegment rs = a.allocate(128);
                MemorySegment ws = a.allocate(128);
                MemorySegment es = a.allocate(128);
                int max = -1;
                for (Object[] pair : new Object[][] {{r, rs}, {w, ws}, {e, es}}) {
                    @SuppressWarnings("unchecked")
                    List<Object> fds = (List<Object>) pair[0];
                    MemorySegment set = (MemorySegment) pair[1];
                    for (Object fd : fds) {
                        int n = i(fd);
                        set.set(ValueLayout.JAVA_LONG, (n / 64) * 8L, set.get(ValueLayout.JAVA_LONG, (n / 64) * 8L) | (1L << (n % 64)));
                        max = Math.max(max, n);
                    }
                }
                double t = (Double) timeout;
                MemorySegment tv = MemorySegment.NULL;
                if (t >= 0) {
                    tv = a.allocate(16);
                    tv.set(LONG, 0, (long) t);
                    tv.set(LONG, 8, (long) ((t - Math.floor(t)) * 1e6));
                }
                Posix.call("select", FunctionDescriptor.of(INT, INT, PTR, PTR, PTR, PTR), "", max + 1, rs, ws, es, tv);
                return Block.of(0, ready(r, rs), ready(w, ws), ready(e, es));
            }
        });
    }

    /** The ready descriptors, in reverse order of the input list (as the C library returns them). */
    private static Object ready(List<Object> fds, MemorySegment set) {
        Object res = Values.UNIT;
        for (Object fd : fds) {
            int n = i(fd);
            if ((set.get(ValueLayout.JAVA_LONG, (n / 64) * 8L) & (1L << (n % 64))) != 0) res = Block.of(0, fd, res);
        }
        return res;
    }

    @Primitive("caml_unix_gethostbyname")
    public static Object gethostbyname(Object name) {
        try {
            java.net.InetAddress[] addrs = java.net.InetAddress.getAllByName(str(name));
            List<Object> v4 = new ArrayList<>();
            for (java.net.InetAddress x : addrs) {
                if (x instanceof java.net.Inet4Address) v4.add(new MlString(x.getAddress()));
            }
            if (v4.isEmpty()) throw MlError.notFound();
            return Block.of(0, MlString.of(addrs[0].getCanonicalHostName()), Block.atom(0), 1L,
                    Block.array(0, v4.toArray()));
        } catch (java.net.UnknownHostException e) {
            throw MlError.notFound();
        }
    }

    @Primitive("caml_unix_gethostbyaddr")
    public static Object gethostbyaddr(Object address) {
        try {
            byte[] bytes = b(address);
            java.net.InetAddress inet = bytes.length == 16
                    ? java.net.Inet6Address.getByAddress(null, bytes, -1)
                    : java.net.InetAddress.getByAddress(bytes);
            String host = inet.getCanonicalHostName();
            if (host.equals(inet.getHostAddress())) throw MlError.notFound();
            long family = inet instanceof java.net.Inet4Address ? 1L : 2L;
            return Block.of(0, MlString.of(host), Block.atom(0), family, Block.of(0, address));
        } catch (java.net.UnknownHostException e) {
            throw MlError.notFound();
        }
    }

    @Primitive("caml_unix_getaddrinfo")
    public static Object getaddrinfo(OCamlRuntime rt, Object node, Object service, Object opts) {
        if (hasNul(b(node)) || hasNul(b(service))) return Values.UNIT; // not a C-safe string
        try (Arena a = Arena.ofConfined()) {
            MemorySegment hints = a.allocate(48);
            for (Object o : list(opts)) {
                if (o instanceof Block b) {
                    switch (b.tag) {
                        case 0 -> hints.set(INT, 4, DOMAINS[i(b.get(0))]);
                        case 1 -> hints.set(INT, 8, TYPES[i(b.get(0))]);
                        case 2 -> hints.set(INT, 12, i(b.get(0)));
                        default -> { }
                    }
                } else {
                    int flag = switch (i(o)) {
                        case 0 -> 4; // AI_NUMERICHOST
                        case 1 -> 2; // AI_CANONNAME
                        default -> 1; // AI_PASSIVE
                    };
                    hints.set(INT, 0, hints.get(INT, 0) | flag);
                }
            }
            MemorySegment res = a.allocate(PTR);
            MemorySegment n = b(node).length == 0 ? MemorySegment.NULL : Posix.cstring(a, b(node));
            MemorySegment s = b(service).length == 0 ? MemorySegment.NULL : Posix.cstring(a, b(service));
            long r = Posix.call("getaddrinfo", FunctionDescriptor.of(INT, PTR, PTR, PTR, PTR), "", n, s, hints, res);
            if (r != 0) return Values.UNIT;
            List<Object> out = new ArrayList<>();
            MemorySegment head = res.get(PTR, 0);
            for (MemorySegment p = head; p.address() != 0; ) {
                MemorySegment ai = p.reinterpret(48);
                int family = ai.get(INT, 4);
                long domain = family == org.ocaml4j.core.Platform.AF_UNIX ? 0
                        : (family == org.ocaml4j.core.Platform.AF_INET ? 1 : 2);
                int socktype = ai.get(INT, 8);
                long type = socktype == 2 ? 1 : (socktype == 3 ? 2 : (socktype == 5 ? 3 : 0));
                MemorySegment sa = ai.get(PTR, org.ocaml4j.core.Platform.AI_ADDR).reinterpret(128);
                MemorySegment canon = ai.get(PTR, org.ocaml4j.core.Platform.AI_CANONNAME);
                out.add(Block.of(0, domain, type, (long) ai.get(INT, 12), ofSockaddr(sa, ai.get(INT, 16)),
                        canon.address() == 0 ? MlString.of("") : cstr(canon)));
                p = ai.get(PTR, 40);
            }
            Posix.call("freeaddrinfo", FunctionDescriptor.of(INT, PTR), "", head);
            return ofList(out);
        } catch (Posix.Error e) {
            return Values.UNIT;
        }
    }

    @Primitive("caml_unix_getnameinfo")
    public static Object getnameinfo(OCamlRuntime rt, Object addr, Object opts) {
        Block s = (Block) addr;
        if (s.tag == 0) return Block.of(0, MlString.of(""), s.get(0));
        try {
            java.net.InetAddress ia = java.net.InetAddress.getByAddress(b(s.get(0)));
            return Block.of(0, MlString.of(ia.getHostName()), MlString.of(Long.toString((Long) s.get(1))));
        } catch (java.net.UnknownHostException e) {
            throw MlError.notFound();
        }
    }

    @Primitive({"caml_unix_sigpending", "caml_unix_sigsuspend", "caml_unix_nice",
            "caml_unix_setitimer", "caml_unix_getitimer", "caml_unix_lockf", "caml_unix_setuid", "caml_unix_setgid",
            "caml_unix_setgroups", "caml_unix_initgroups", "caml_unix_setsid", "caml_unix_tcgetattr",
            "caml_unix_tcsetattr", "caml_unix_tcsendbreak", "caml_unix_tcdrain", "caml_unix_tcflush",
            "caml_unix_tcflow", "caml_unix_map_file_bytecode", "caml_unix_getprotobyname",
            "caml_unix_getprotobynumber", "caml_unix_getservbyname", "caml_unix_getservbyport"})
    public static Object unsupported(OCamlRuntime rt, Object... args) {
        throw unixError(rt, ENOSYS, "unsupported on ocaml4j", "");
    }
}
