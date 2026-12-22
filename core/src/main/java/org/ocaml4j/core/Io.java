package org.ocaml4j.core;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.NoSuchFileException;
import java.nio.file.NotDirectoryException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * File descriptors and buffered channels (runtime/io.c, runtime/sys.c).
 * Descriptors 0, 1 and 2 are the engine's stdin/stdout/stderr streams; other
 * descriptors are files opened with caml_sys_open.
 */
public final class Io {
    /**
     * Set by the launchers, whose descriptors 1 and 2 are System.out and System.err: those
     * PrintStreams swallow write errors (a reader that went away), which checkError reveals.
     */
    public static volatile boolean processStdio;

    /**
     * A file descriptor: 0, 1 and 2 are bridged to the engine's streams (so OCaml and Java
     * output stay ordered); all others are real OS descriptors, shared with the Unix library.
     */
    public static final class Fd {
        public final int number;
        final InputStream in;
        final OutputStream out;
        final boolean nativeFd;
        final RuntimeSignals signals;
        boolean closed;
        /**
         * Where writes go instead, while set: the effect of dup2(target, this) in C, which
         * ocamlj cannot do to descriptors 0-2 because they are Java streams. Used by
         * ppx_expect to capture a test's stdout and stderr.
         */
        volatile Fd redirect;

        Fd(int number, InputStream in, OutputStream out, boolean nativeFd, RuntimeSignals signals) {
            this.number = number;
            this.in = in;
            this.out = out;
            this.nativeFd = nativeFd;
            this.signals = signals;
        }

        /** Reads without the master lock (a blocking section). */
        int read(byte[] b, int off, int len) throws IOException {
            int held = MasterLock.enterBlocking();
            try {
                return read0(b, off, len);
            } finally {
                MasterLock.leaveBlocking(held);
            }
        }

        /** Writes without the master lock (a blocking section). */
        void write(byte[] b, int off, int len) throws IOException {
            int held = MasterLock.enterBlocking();
            try {
                write0(b, off, len);
            } finally {
                MasterLock.leaveBlocking(held);
            }
        }

        private int read0(byte[] b, int off, int len) throws IOException {
            if (nativeFd) {
                try {
                    return Posix.read(number, b, off, len);
                } catch (Posix.Error e) {
                    throw new IOException(e.getMessage().substring(e.getMessage().indexOf(": ") + 2));
                }
            }
            if (in == null) throw new IOException("Bad file descriptor");
            int n = in.read(b, off, len);
            return n < 0 ? 0 : n;
        }

        private void write0(byte[] b, int off, int len) throws IOException {
            Fd target = redirect;
            if (target != null) {
                target.write0(b, off, len);
                return;
            }
            if (nativeFd) {
                try {
                    while (len > 0) {
                        int n = Posix.write(number, b, off, len);
                        off += n;
                        len -= n;
                    }
                    return;
                } catch (Posix.Error e) {
                    if (e.errno == Posix.EPIPE) signals.brokenPipe();
                    throw new IOException(e.getMessage().substring(e.getMessage().indexOf(": ") + 2));
                }
            }
            if (out == null) throw new IOException("Bad file descriptor");
            out.write(b, off, len);
            out.flush();
            if (processStdio && (number == 1 || number == 2) && (number == 1 ? System.out : System.err).checkError()) {
                // A PrintStream hides the write error; on ocamlrun this is EPIPE plus SIGPIPE.
                signals.brokenPipe();
                throw new IOException("Broken pipe");
            }
        }

        public long size() throws IOException {
            if (nativeFd) {
                try {
                    return Posix.fstat(number).size();
                } catch (Posix.Error e) {
                    throw new IOException("Illegal seek");
                }
            }
            throw new IOException("Illegal seek");
        }

        /** Sends this descriptor's writes to target (null: back to its own stream). */
        public void redirect(Fd target) {
            redirect = target;
        }

        public Fd redirect() {
            return redirect;
        }

        /** lseek(fd, 0, SEEK_CUR). */
        public long position() throws IOException {
            Fd target = redirect;
            if (target != null) return target.position();
            if (!nativeFd) throw new IOException("Illegal seek");
            try {
                return Posix.lseek(number, 0, 1);
            } catch (Posix.Error e) {
                throw new IOException("Illegal seek");
            }
        }

        void seek(long pos) throws IOException {
            if (!nativeFd) throw new IOException("Illegal seek");
            try {
                Posix.lseek(number, pos, 0);
            } catch (Posix.Error e) {
                throw new IOException("Illegal seek");
            }
        }

        void close() throws IOException {
            closed = true;
            if (nativeFd) {
                try {
                    Posix.close(number);
                } catch (Posix.Error e) {
                    throw new IOException(e.getMessage().substring(e.getMessage().indexOf(": ") + 2));
                }
            }
        }
    }

    /** A buffered channel (custom block "_chan"). */
    public static final class Channel extends Custom {
        private static final int BUFFER_SIZE = 65536;

        public final Fd fd;
        public final boolean output;
        public long offset;
        public MlString name;
        final byte[] buf = new byte[BUFFER_SIZE];
        /** Output: bytes buffered. Input: read position in buf. */
        int curr;
        /** Input: number of valid bytes in buf. */
        int max;
        boolean unbuffered;
        public boolean closed;

        Channel(Fd fd, boolean output) {
            this.fd = fd;
            this.output = output;
            if (fd.nativeFd) {
                try {
                    offset = Posix.lseek(fd.number, 0, 1);
                } catch (Posix.Error e) {
                    offset = -1;
                }
            }
        }

        @Override
        public String identifier() {
            return "_chan";
        }

        @Override
        public int compareTo(Custom other, boolean total) {
            return Integer.compare(System.identityHashCode(this), System.identityHashCode(other));
        }

        /**
         * Channels are locked as in OCaml (caml_channel_mutex_lock): a thread that has to wait
         * for a channel does so without the master lock, so that the thread using the channel,
         * which may be blocked in I/O without the master lock, can take it back.
         */
        private final java.util.concurrent.locks.ReentrantLock lock = new java.util.concurrent.locks.ReentrantLock();

        void lock() {
            if (lock.tryLock()) return;
            int held = MasterLock.enterBlocking();
            try {
                lock.lock();
            } finally {
                MasterLock.leaveBlocking(held);
            }
        }

        void unlock() {
            lock.unlock();
        }

        private void checkOpen() {
            if (closed) throw MlError.sysError("Bad file descriptor");
        }

        // ---- output ----

        public void flush() {
            lock();
            try {
                if (curr == 0) return;
                try {
                    fd.write(buf, 0, curr);
                } catch (IOException e) {
                    curr = 0;
                    throw sysError(e, null);
                }
                offset += curr;
                curr = 0;
            } finally {
                unlock();
            }
        }

        public void putByte(int b) {
            lock();
            try {
                if (curr >= buf.length) flush();
                buf[curr++] = (byte) b;
                if (unbuffered) flush();
            } finally {
                unlock();
            }
        }

        public void putBytes(byte[] src, int off, int len) {
            lock();
            try {
                while (len > 0) {
                    if (curr >= buf.length) flush();
                    int n = Math.min(len, buf.length - curr);
                    System.arraycopy(src, off, buf, curr, n);
                    curr += n;
                    off += n;
                    len -= n;
                }
                if (unbuffered) flush();
            } finally {
                unlock();
            }
        }

        public void unbufferedSet(boolean u) {
            lock();
            try {
                unbuffered = u;
                if (u) flush();
            } finally {
                unlock();
            }
        }

        public boolean isUnbuffered() {
            return unbuffered;
        }

        /**
         * caml_channel_size: the file's size, found by seeking to its end and back to the
         * channel's own offset (which also undoes any lseek done on the descriptor meanwhile).
         * Buffered output is not flushed first, as in C.
         */
        public long size() {
            lock();
            try {
                if (!fd.nativeFd && !Posix.SUPPORTED) throw MlError.sysError("Illegal seek");
                // Descriptors 0-2 are read and written through Java streams: measure the OS
                // descriptor and leave its position where it was.
                long here = fd.nativeFd && offset >= 0 ? offset : Posix.lseek(fd.number, 0, 1);
                long end = Posix.lseek(fd.number, 0, 2);
                Posix.lseek(fd.number, here, 0);
                return end;
            } catch (Posix.Error e) {
                throw MlError.sysError(Posix.strerror(e.errno));
            } finally {
                unlock();
            }
        }

        public long posOut() {
            lock();
            try {
                return offset + curr;
            } finally {
                unlock();
            }
        }

        // ---- input ----

        private boolean refill() {
            try {
                int n = fd.read(buf, 0, buf.length);
                offset += n;
                curr = 0;
                max = n;
                return n > 0;
            } catch (IOException e) {
                throw sysError(e, null);
            }
        }

        /** Next byte, or -1 at end of file. */
        public int getByte() {
            lock();
            try {
                checkOpen();
                if (curr >= max && !refill()) return -1;
                return buf[curr++] & 0xFF;
            } finally {
                unlock();
            }
        }

        /** Reads up to len bytes (at least 1 unless at EOF); returns 0 at EOF. */
        public int getBlock(byte[] dst, int off, int len) {
            lock();
            try {
                checkOpen();
                int avail = max - curr;
                if (len <= avail) {
                    System.arraycopy(buf, curr, dst, off, len);
                    curr += len;
                    return len;
                }
                if (avail > 0) {
                    System.arraycopy(buf, curr, dst, off, avail);
                    curr += avail;
                    return avail;
                }
                if (!refill()) return 0;
                int n = Math.min(len, max);
                System.arraycopy(buf, 0, dst, off, n);
                curr = n;
                return n;
            } finally {
                unlock();
            }
        }

        /**
         * caml_input_scan_line: if a newline is buffered (reading more as needed),
         * returns the count of bytes up to and including it; otherwise, at EOF or
         * when the buffer is full, returns minus the number of bytes available.
         */
        public long scanLine() {
            lock();
            try {
                checkOpen();
                int p = curr;
                while (true) {
                    if (p >= max) {
                        if (curr > 0) {
                            // Shift unread data to the beginning of the buffer.
                            System.arraycopy(buf, curr, buf, 0, max - curr);
                            max -= curr;
                            p -= curr;
                            curr = 0;
                        }
                        if (max >= buf.length) {
                            return -(max - curr);
                        }
                        int n;
                        try {
                            n = fd.read(buf, max, buf.length - max);
                        } catch (IOException e) {
                            throw sysError(e, null);
                        }
                        offset += n;
                        if (n == 0) {
                            return -(max - curr);
                        }
                        max += n;
                    }
                    if (buf[p++] == '\n') {
                        return p - curr;
                    }
                }
            } finally {
                unlock();
            }
        }

        public long posIn() {
            lock();
            try {
                return offset - (max - curr);
            } finally {
                unlock();
            }
        }

        public void seekIn(long pos) {
            lock();
            try {
                checkOpen();
                long bufStart = offset - max;
                if (pos >= bufStart && pos <= offset) {
                    curr = (int) (pos - bufStart);
                    return;
                }
                try {
                    fd.seek(pos);
                } catch (IOException e) {
                    throw sysError(e, null);
                }
                offset = pos;
                curr = max = 0;
            } finally {
                unlock();
            }
        }

        public void seekOut(long pos) {
            lock();
            try {
                checkOpen();
                flush();
                try {
                    fd.seek(pos);
                } catch (IOException e) {
                    throw sysError(e, null);
                }
                offset = pos;
            } finally {
                unlock();
            }
        }
    }

    private final Map<Integer, Fd> fds = new ConcurrentHashMap<>();
    private final AtomicInteger nextFd = new AtomicInteger(3);
    private final List<Channel> channels = new ArrayList<>();

    private final RuntimeSignals signals;

    public Io(InputStream in, OutputStream out, OutputStream err, RuntimeSignals signals) {
        this.signals = signals;
        fds.put(0, new Fd(0, in, null, false, signals));
        fds.put(1, new Fd(1, null, out, false, signals));
        fds.put(2, new Fd(2, null, err, false, signals));
    }

    /** The descriptor n; descriptors opened outside Io (Unix.pipe, sockets, ...) are native. */
    public Fd fd(int n) {
        Fd fd = fds.get(n);
        if (fd == null && n > 2 && Posix.SUPPORTED) {
            fd = new Fd(n, null, null, true, signals);
            fds.put(n, fd);
        }
        if (fd == null || fd.closed) {
            throw MlError.sysError("Bad file descriptor");
        }
        return fd;
    }

    /** Forgets descriptor n after it was closed by the Unix library. */
    public void forget(int n) {
        if (n > 2) fds.remove(n);
    }

    public synchronized Channel openChannel(int fdNumber, boolean output) {
        Channel ch = new Channel(fd(fdNumber), output);
        if (output && fdNumber == 2) ch.unbuffered = false;
        channels.add(ch);
        return ch;
    }

    public synchronized List<Channel> outputChannels() {
        List<Channel> out = new ArrayList<>();
        for (Channel c : channels) {
            if (c.output && !c.closed) out.add(c);
        }
        return out;
    }

    /** close_in / close_out: flushes, then closes the descriptor (except 0-2), as the C runtime does. */
    public void closeChannel(Channel ch) {
        ch.lock();
        try {
            if (ch.closed) return;
            try {
                if (ch.output) ch.flush();
            } finally {
                ch.closed = true;
                ch.curr = ch.max = 0;
                synchronized (this) {
                    channels.remove(ch);
                }
            }
        } finally {
            ch.unlock();
        }
        Fd fd = ch.fd;
        if (fd.nativeFd && !fd.closed) {
            try {
                fd.close();
            } catch (IOException e) {
                throw sysError(e, null);
            } finally {
                fds.remove(fd.number);
            }
        }
    }

    /** Writes directly to file descriptor 2, bypassing OCaml channels. */
    public void writeStderr(String s) {
        try {
            byte[] b = s.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            fd(2).write(b, 0, b.length);
        } catch (IOException e) {
            // nothing sensible to do
        }
    }

    public void flushAll() {
        for (Channel c : outputChannels()) {
            try {
                c.flush();
            } catch (RuntimeException ignored) {
                // Like the C runtime, ignore errors while flushing at exit.
            }
        }
    }

    /**
     * caml_sys_open. flags is a bit set of Stdlib.open_flag constructors:
     * 0 rdonly, 1 wronly, 2 append, 3 creat, 4 trunc, 5 excl, 6 binary, 7 text, 8 nonblock.
     */
    public int open(String path, int flags, int perm) {
        if (!Posix.SUPPORTED) throw MlError.sysError(path + ": file I/O is not supported on this platform");
        int f = 0;
        boolean wr = (flags & (1 << 1)) != 0 || (flags & (1 << 2)) != 0;
        boolean rd = (flags & (1 << 0)) != 0;
        if (rd && wr) f |= Platform.O_RDWR;
        else if (wr) f |= Platform.O_WRONLY;
        if ((flags & (1 << 2)) != 0) f |= Platform.O_APPEND;
        if ((flags & (1 << 3)) != 0) f |= Platform.O_CREAT;
        if ((flags & (1 << 4)) != 0) f |= Platform.O_TRUNC;
        if ((flags & (1 << 5)) != 0) f |= Platform.O_EXCL;
        if ((flags & (1 << 8)) != 0) f |= Platform.O_NONBLOCK;
        f |= Platform.O_CLOEXEC; // as the C runtime does
        try {
            int n = Posix.open(path.getBytes(java.nio.charset.StandardCharsets.UTF_8), f, perm);
            fds.put(n, new Fd(n, null, null, true, signals));
            return n;
        } catch (Posix.Error e) {
            throw MlError.sysError(path + ": " + Posix.strerror(e.errno));
        }
    }

    public void close(int n) {
        Fd fd = fds.remove(n);
        if (fd == null && n > 2) fd = new Fd(n, null, null, Posix.SUPPORTED, signals);
        if (fd == null) throw MlError.sysError("Bad file descriptor");
        try {
            fd.close();
        } catch (IOException e) {
            throw sysError(e, null);
        }
    }

    /** Builds Sys_error with the message format of the C runtime ("path: reason"). */
    public static MlError sysError(IOException e, String path) {
        String reason;
        if (e instanceof NoSuchFileException) {
            reason = "No such file or directory";
        } else if (e instanceof AccessDeniedException) {
            reason = "Permission denied";
        } else if (e instanceof FileAlreadyExistsException) {
            reason = "File exists";
        } else if (e instanceof NotDirectoryException) {
            reason = "Not a directory";
        } else if (e.getMessage() != null && e.getMessage().contains("Is a directory")) {
            reason = "Is a directory";
        } else {
            reason = e.getMessage() == null ? e.toString() : e.getMessage();
        }
        return MlError.sysError(path == null ? reason : path + ": " + reason);
    }
}
