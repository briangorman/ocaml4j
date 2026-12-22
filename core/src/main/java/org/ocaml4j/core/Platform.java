package org.ocaml4j.core;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;

/**
 * Operating system and architecture specifics of the C library, for the parts of the runtime
 * that call it through java.lang.foreign (Unix, file I/O, signals, the C API bridge): struct
 * layouts, constants, errno numbers and signal numbers.
 *
 * <p>Supported: Linux x86_64 and aarch64 (glibc), macOS aarch64. Linux aarch64 differs from
 * x86_64 only in {@code struct stat}. macOS differs in most tables. Values are those of the
 * system headers; Linux x86_64 runs natively and Linux aarch64 under QEMU on the development
 * machine (tests/qemu/run.sh), macOS aarch64 in CI.
 */
public final class Platform {
    public enum Kind { LINUX_X86_64, LINUX_AARCH64, MACOS_AARCH64 }

    /** The current platform, or null when the C library is not supported (Unix and file I/O then fail). */
    public static final Kind KIND = detect();
    public static final boolean SUPPORTED = KIND != null;
    public static final boolean MACOS = KIND == Kind.MACOS_AARCH64;

    private Platform() {}

    private static Kind detect() {
        String os = System.getProperty("os.name", "").toLowerCase();
        String arch = System.getProperty("os.arch", "").toLowerCase();
        boolean x64 = arch.equals("amd64") || arch.equals("x86_64");
        boolean arm64 = arch.equals("aarch64") || arch.equals("arm64");
        if (os.equals("linux") && x64) return Kind.LINUX_X86_64;
        if (os.equals("linux") && arm64) return Kind.LINUX_AARCH64;
        if ((os.startsWith("mac") || os.startsWith("darwin")) && arm64) return Kind.MACOS_AARCH64;
        return null;
    }

    /** Directory name for per-platform native files (the C API bridge library). */
    public static String id() {
        if (KIND == null) {
            return System.getProperty("os.name", "?").toLowerCase().replace(' ', '_') + "-" + System.getProperty("os.arch");
        }
        return switch (KIND) {
            case LINUX_X86_64 -> "linux-x86_64";
            case LINUX_AARCH64 -> "linux-aarch64";
            case MACOS_AARCH64 -> "macos-aarch64";
        };
    }

    /** File name of a shared library built for this platform. */
    public static String sharedLibrary(String base) {
        return "lib" + base + (MACOS ? ".dylib" : ".so");
    }

    // ------------------------------------------------------------------ dlopen

    public static final int RTLD_NOW = 2;
    public static final int RTLD_GLOBAL = MACOS ? 0x8 : 0x100;

    // ------------------------------------------------------------------ struct stat

    public record Stat(long dev, long ino, long nlink, int mode, int uid, int gid, long rdev, long size,
                       double atime, double mtime, double ctime) {}

    public static final int STAT_SIZE = KIND == Kind.LINUX_AARCH64 ? 128 : 144;

    private static final ValueLayout.OfLong LONG = ValueLayout.JAVA_LONG;
    private static final ValueLayout.OfInt INT = ValueLayout.JAVA_INT;

    private static double time(MemorySegment s, long at) {
        return s.get(LONG, at) + s.get(LONG, at + 8) / 1e9;
    }

    public static Stat readStat(MemorySegment s) {
        if (KIND == Kind.MACOS_AARCH64) {
            // dev_t(4) mode(2) nlink(2) ino(8) uid gid rdev(4) pad atimespec mtimespec ctimespec birthtime size
            return new Stat(s.get(INT, 0), s.get(LONG, 8), s.get(ValueLayout.JAVA_SHORT, 6) & 0xFFFF,
                    s.get(ValueLayout.JAVA_SHORT, 4) & 0xFFFF, s.get(INT, 16), s.get(INT, 20), s.get(INT, 24),
                    s.get(LONG, 96), time(s, 32), time(s, 48), time(s, 64));
        }
        if (KIND == Kind.LINUX_AARCH64) {
            // asm-generic: dev ino mode(4) nlink(4) uid gid rdev pad size blksize pad blocks atim mtim ctim
            return new Stat(s.get(LONG, 0), s.get(LONG, 8), s.get(INT, 20), s.get(INT, 16), s.get(INT, 24),
                    s.get(INT, 28), s.get(LONG, 32), s.get(LONG, 48), time(s, 72), time(s, 88), time(s, 104));
        }
        // x86_64: dev ino nlink(8) mode uid gid pad rdev size blksize blocks atim mtim ctim
        return new Stat(s.get(LONG, 0), s.get(LONG, 8), s.get(LONG, 16), s.get(INT, 24), s.get(INT, 28),
                s.get(INT, 32), s.get(LONG, 40), s.get(LONG, 48), time(s, 72), time(s, 88), time(s, 104));
    }

    /** Offset of d_name in struct dirent. */
    public static final int DIRENT_NAME = MACOS ? 21 : 19;

    // ------------------------------------------------------------------ errno

    /** errno values in the order of the constructors of Unix.error. */
    public static final int[] ERRORS = MACOS ? new int[] {
        7, 13, 35, 9, 16, 10, 11, 33, 17, 14, 27, 4, 22, 5, 21, 24, 31, 63, 23, 19, 2, 8, 77, 12, 28, 78, 20, 66,
        25, 6, 1, 32, 34, 30, 29, 3, 18, 35, 36, 37, 38, 39, 40, 41, 42, 43, 44, 102, 46, 47, 48, 49, 50, 51,
        52, 53, 54, 55, 56, 57, 58, 59, 60, 61, 64, 65, 62, 84
    } : new int[] {
        7, 13, 11, 9, 16, 10, 35, 33, 17, 14, 27, 4, 22, 5, 21, 24, 31, 36, 23, 19, 2, 8, 37, 12, 28, 38, 20, 39,
        25, 6, 1, 32, 34, 30, 29, 3, 18, 11, 115, 114, 88, 89, 90, 91, 92, 93, 94, 95, 96, 97, 98, 99, 100, 101,
        102, 103, 104, 105, 106, 107, 108, 109, 110, 111, 112, 113, 40, 75
    };
    public static final int ENOSYS = MACOS ? 78 : 38;
    public static final int EINVAL = 22;
    public static final int ERANGE = 34;

    // ------------------------------------------------------------------ files

    public static final int O_WRONLY = 1, O_RDWR = 2;
    public static final int O_NONBLOCK = MACOS ? 0x4 : 04000;
    public static final int O_APPEND = MACOS ? 0x8 : 02000;
    public static final int O_CREAT = MACOS ? 0x200 : 0100;
    public static final int O_TRUNC = MACOS ? 0x400 : 01000;
    public static final int O_EXCL = MACOS ? 0x800 : 0200;
    public static final int O_NOCTTY = MACOS ? 0x20000 : 0400;
    public static final int O_DSYNC = MACOS ? 0x400000 : 010000;
    public static final int O_SYNC = MACOS ? 0x80 : 04010000;
    public static final int O_RSYNC = MACOS ? 0 : 04010000; // macOS has no O_RSYNC; OCaml treats it as 0
    public static final int O_CLOEXEC = MACOS ? 0x1000000 : 02000000;

    /** Unix.open_flag in constructor order (O_KEEPEXEC, the last, is handled by the caller). */
    public static final int[] OPEN_FLAGS = {0, O_WRONLY, O_RDWR, O_NONBLOCK, O_APPEND, O_CREAT, O_TRUNC, O_EXCL,
        O_NOCTTY, O_DSYNC, O_SYNC, O_RSYNC, 0, O_CLOEXEC, 0};

    public static final int F_DUPFD = 0, F_GETFD = 1, F_SETFD = 2, F_GETFL = 3, F_SETFL = 4, FD_CLOEXEC = 1;
    public static final int F_DUPFD_CLOEXEC = MACOS ? 67 : 1030;

    /** Linux has pipe2 and accept4 with flags; macOS needs the plain call plus fcntl. */
    public static final boolean HAS_PIPE2_ACCEPT4 = !MACOS;

    // ------------------------------------------------------------------ sockets

    public static final int AF_UNIX = 1, AF_INET = 2;
    public static final int AF_INET6 = MACOS ? 30 : 10;
    /** SOCK_CLOEXEC for socket(); 0 on macOS, where close-on-exec is set with fcntl. */
    public static final int SOCK_CLOEXEC = MACOS ? 0 : 02000000;
    /** macOS sockaddrs start with a length byte, then a one-byte family; Linux has a two-byte family. */
    public static final boolean SOCKADDR_LEN = MACOS;
    public static final int SUN_PATH_MAX = MACOS ? 104 : 108;

    public static void setFamily(MemorySegment sa, int family, int len) {
        if (SOCKADDR_LEN) {
            sa.set(ValueLayout.JAVA_BYTE, 0, (byte) len);
            sa.set(ValueLayout.JAVA_BYTE, 1, (byte) family);
        } else {
            sa.set(ValueLayout.JAVA_SHORT_UNALIGNED, 0, (short) family);
        }
    }

    public static int family(MemorySegment sa) {
        return SOCKADDR_LEN ? sa.get(ValueLayout.JAVA_BYTE, 1) & 0xFF : sa.get(ValueLayout.JAVA_SHORT_UNALIGNED, 0);
    }

    private static final int SOL_SOCKET = MACOS ? 0xffff : 1, IPPROTO_TCP = 6, IPPROTO_IPV6 = 41;

    /** Socket options: (level, name) per option of each Unix.SO kind (bool, int, optint, float, error). */
    public static final int[][][] SOCKOPTS = MACOS ? new int[][][] {
        {{SOL_SOCKET, 0x1}, {SOL_SOCKET, 0x20}, {SOL_SOCKET, 0x4}, {SOL_SOCKET, 0x8}, {SOL_SOCKET, 0x10},
         {SOL_SOCKET, 0x100}, {SOL_SOCKET, 0x2}, {IPPROTO_TCP, 1}, {IPPROTO_IPV6, 27}, {SOL_SOCKET, 0x200}},
        {{SOL_SOCKET, 0x1001}, {SOL_SOCKET, 0x1002}, {SOL_SOCKET, 0x1007}, {SOL_SOCKET, 0x1008},
         {SOL_SOCKET, 0x1004}, {SOL_SOCKET, 0x1003}},
        {{SOL_SOCKET, 0x80}},
        {{SOL_SOCKET, 0x1006}, {SOL_SOCKET, 0x1005}},
        {{SOL_SOCKET, 0x1007}}
    } : new int[][][] {
        {{SOL_SOCKET, 1}, {SOL_SOCKET, 6}, {SOL_SOCKET, 2}, {SOL_SOCKET, 9}, {SOL_SOCKET, 5}, {SOL_SOCKET, 10},
         {SOL_SOCKET, 30}, {IPPROTO_TCP, 1}, {IPPROTO_IPV6, 26}, {SOL_SOCKET, 15}},
        {{SOL_SOCKET, 7}, {SOL_SOCKET, 8}, {SOL_SOCKET, 4}, {SOL_SOCKET, 3}, {SOL_SOCKET, 18}, {SOL_SOCKET, 19}},
        {{SOL_SOCKET, 13}},
        {{SOL_SOCKET, 20}, {SOL_SOCKET, 21}},
        {{SOL_SOCKET, 4}}
    };

    /** struct timeval: tv_usec is a long on Linux, an int on macOS. */
    public static void setTimeval(MemorySegment v, double seconds) {
        long sec = (long) seconds;
        long usec = (long) ((seconds - Math.floor(seconds)) * 1e6);
        v.set(LONG, 0, sec);
        if (MACOS) v.set(INT, 8, (int) usec);
        else v.set(LONG, 8, usec);
    }

    public static double timeval(MemorySegment v) {
        return v.get(LONG, 0) + (MACOS ? v.get(INT, 8) : v.get(LONG, 8)) / 1e6;
    }

    /** struct addrinfo: ai_canonname and ai_addr are swapped on macOS. */
    public static final int AI_ADDR = MACOS ? 32 : 24, AI_CANONNAME = MACOS ? 24 : 32;

    /** struct passwd: macOS has pw_change and pw_class before pw_gecos. */
    public static final int PW_GECOS = MACOS ? 40 : 24, PW_DIR = MACOS ? 48 : 32, PW_SHELL = MACOS ? 56 : 40;

    // ------------------------------------------------------------------ signals

    /**
     * System signal numbers in the order of OCaml's Sys.sigabrt (-1) ... Sys.sigxfsz (-28), as in
     * runtime/signals.c; 0 where the platform has no such signal (SIGPOLL on macOS).
     */
    public static final int[] SIGNALS = MACOS ? new int[] {
        6, 14, 8, 1, 4, 2, 9, 13, 3, 11, 15, 30, 31, 20, 19, 17, 18, 21, 22, 26, 27, 10, 0, 12, 5, 16, 24, 25
    } : new int[] {
        6, 14, 8, 1, 4, 2, 9, 13, 3, 11, 15, 10, 12, 17, 18, 19, 20, 21, 22, 26, 27, 7, 29, 31, 5, 23, 24, 25
    };
}
