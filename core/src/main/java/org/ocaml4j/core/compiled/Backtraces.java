package org.ocaml4j.core.compiled;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

import org.ocaml4j.core.Block;
import org.ocaml4j.core.MlString;
import org.ocaml4j.core.OCamlException;
import org.ocaml4j.core.OCamlRuntime;
import org.ocaml4j.core.Values;

/**
 * Exception backtraces and call stacks of compiled code, from JVM stack traces. ocamljc puts each
 * call, raise and checked access that can appear in a backtrace on its own Java line and writes a
 * table, $debug() in each class, from those lines to OCaml locations (entries). A backtrace slot
 * is an entry's global index; an entry of an inlined call links to its enclosing frame's entry.
 *
 * As ocamlopt records a backtrace while the exception unwinds to its handler, the handler (Rt.exn)
 * keeps the frames of the exception's stack trace that lie above the handler's frame.
 */
public final class Backtraces {
    private Backtraces() {}

    /** Whether this JVM runs compiled code (set by Rt.start); the backtrace primitives check it. */
    public static volatile boolean active;

    private record Entry(boolean raise, MlString file, long line, long startChr, long endOffset, long endLine,
            long endChr, boolean inlined, MlString defname, int next, boolean tail) {}

    private static final List<Entry> ENTRIES = new ArrayList<>();
    private static final ConcurrentHashMap<String, int[]> LINES = new ConcurrentHashMap<>();
    private static final int[] NONE = {};
    /**
     * The scopes (Unit.f) of functions that ocamljc inlines and ocamlopt does not (H rows of a
     * unit's table): their inlined frames are reported as ordinary frames, as in ocamlopt's.
     */
    private static final java.util.Set<String> HINTED = ConcurrentHashMap.newKeySet();

    /**
     * The slot of the generated Main's frame, which calls the units' initialisers: as ocamlopt's
     * caml_program frame, it counts in raw backtraces but has no location (conversions skip it).
     */
    static final int STARTUP = Integer.MAX_VALUE;

    /** The slot of a stack frame: its line's entry, or -1 (no location: runtime code, a tail call). */
    static int slot(StackTraceElement frame) {
        if (frame.getClassName().equals("Main") && frame.getMethodName().equals("init")) return STARTUP;
        int[] lines = LINES.computeIfAbsent(frame.getClassName(), Backtraces::load);
        int line = frame.getLineNumber();
        return line >= 0 && line < lines.length && lines[line] >= 0 ? skipTail(lines[line]) : -1;
    }

    /**
     * A call in tail position of a hinted function, inlined: ocamlopt, which does not inline it,
     * leaves no frame of it (its tail call replaced it), so the frame is the one it was inlined into.
     */
    private static int skipTail(int slot) {
        for (;;) {
            Entry e = entry(slot);
            if (e == null || !e.tail() || !e.inlined() || e.next() < 0 || !hinted(e.defname())) return slot;
            slot = e.next();
        }
    }

    private static int[] load(String className) {
        if (className.indexOf('$') >= 0 || className.startsWith("org.ocaml4j.") || className.startsWith("java.")
                || className.startsWith("jdk.") || className.startsWith("sun.")) {
            return NONE;
        }
        String text;
        try {
            ClassLoader loader = Thread.currentThread().getContextClassLoader();
            Class<?> c = Class.forName(className, false, loader != null ? loader : Backtraces.class.getClassLoader());
            Method m = c.getMethod("$debug");
            text = String.join("", (String[]) m.invoke(null));
        } catch (ReflectiveOperationException | LinkageError | ClassCastException e) {
            return NONE;
        }
        List<int[]> lineRows = new ArrayList<>();
        List<String[]> entryRows = new ArrayList<>();
        int maxLine = 0;
        for (String row : text.split("\n")) {
            if (row.isEmpty()) continue;
            String[] f = row.split("\t", -1);
            if (f[0].equals("L")) {
                int line = Integer.parseInt(f[1]);
                lineRows.add(new int[] {line, Integer.parseInt(f[2])});
                maxLine = Math.max(maxLine, line);
            } else if (f[0].equals("E")) {
                entryRows.add(f);
            } else if (f[0].equals("H")) {
                HINTED.add(f[1]);
            }
        }
        int base;
        synchronized (ENTRIES) {
            base = ENTRIES.size();
            for (String[] f : entryRows) {
                int next = Integer.parseInt(f[10]);
                ENTRIES.add(new Entry(f[1].equals("R"), bytes(f[2]), Long.parseLong(f[3]), Long.parseLong(f[4]),
                        Long.parseLong(f[5]), Long.parseLong(f[6]), Long.parseLong(f[7]), f[8].equals("1"),
                        bytes(f[9]), next < 0 ? -1 : base + next, f.length > 11 && f[11].equals("1")));
            }
        }
        int[] lines = new int[maxLine + 1];
        Arrays.fill(lines, -1);
        for (int[] r : lineRows) lines[r[0]] = base + r[1];
        return lines;
    }

    /** ocamljc writes each byte of a name as one char (octal escapes). */
    private static MlString bytes(String s) {
        return new MlString(s.getBytes(StandardCharsets.ISO_8859_1));
    }

    private static Entry entry(long slot) {
        synchronized (ENTRIES) {
            return slot >= 0 && slot < ENTRIES.size() ? ENTRIES.get((int) slot) : null;
        }
    }

    /** Whether a slot has a location (caml_debuginfo_extract is not NULL). */
    public static boolean known(long slot) {
        return entry(slot) != null;
    }

    /** Printexc.backtrace_slot of a slot (caml_convert_debuginfo). */
    public static Object convert(long slot) {
        Entry e = entry(slot);
        if (e == null) return Block.of(1, Values.FALSE);
        return Block.of(0, Values.bool(e.raise()), e.file(), e.line(), e.startChr(), e.endOffset(), e.endLine(),
                e.endChr(), Values.bool(e.inlined() && !hinted(e.defname())), e.defname());
    }

    /** Whether a scope names a function of an H row of its unit's table (loaded on demand). */
    private static boolean hinted(MlString defname) {
        String scope = new String(defname.bytes, StandardCharsets.ISO_8859_1);
        int dot = scope.indexOf('.');
        if (dot <= 0) return false;
        // the unit's class, named as ocamljc's class_of_unit
        StringBuilder cls = new StringBuilder("M_");
        for (char ch : scope.substring(0, dot).toCharArray()) {
            if ((ch >= 'A' && ch <= 'Z') || (ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9') || ch == '_' || ch == '$') {
                cls.append(ch);
            } else {
                cls.append(String.format("$%02x", (int) ch));
            }
        }
        LINES.computeIfAbsent(cls.toString(), Backtraces::load);
        return HINTED.contains(scope);
    }

    /** The slot of the frame an inlined slot was inlined into, or -1. */
    public static long next(long slot) {
        Entry e = entry(slot);
        if (e == null) return -1;
        int n = e.next();
        // a hinted function inlined at a tail call: in ocamlopt's code the caller's frame is gone
        if (n >= 0 && e.inlined() && hinted(e.defname())) {
            Entry outer = entry(n);
            if (outer != null && outer.tail()) n = outer.next();
        }
        return n >= 0 ? skipTail(n) : n;
    }

    /**
     * caml_stash_backtrace, at the handler of t (whose OCaml value is exn): a raise starts a new
     * backtrace, a re-raise of the exception being recorded continues it; then the frames from
     * the raise up to the handler's are recorded.
     */
    static void stash(OCamlRuntime rt, Throwable t, Object exn) {
        if (t instanceof OCamlException o && !o.recordBacktrace) return; // raise_notrace
        OCamlRuntime.BacktraceState st = rt.backtraceState();
        boolean reraise = t instanceof OCamlException o && o.reraise;
        if (!reraise || exn != st.lastExn) {
            st.pos = 0;
            st.lastExn = exn;
        }
        StackTraceElement[] raised = t.getStackTrace();
        if (raised.length == 0) return;
        // the handler's frame: the first one below the runtime's in the current stack, found in
        // the exception's trace by its distance from the bottom (absent when a fiber's code raised)
        StackTraceElement[] here = new Throwable().getStackTrace();
        int h = 0;
        while (h < here.length && isRuntime(here[h])) h++;
        int last = raised.length - 1;
        if (h < here.length) {
            int k = raised.length - (here.length - h);
            if (k >= 0 && raised[k].getClassName().equals(here[h].getClassName())
                    && raised[k].getMethodName().equals(here[h].getMethodName())) {
                last = k;
            }
        }
        for (int i = 0; i <= last && st.pos < OCamlRuntime.BACKTRACE_BUFFER_SIZE; i++) {
            int s = slot(raised[i]);
            if (s >= 0) st.buffer[st.pos++] = s;
        }
    }

    private static boolean isRuntime(StackTraceElement e) {
        String c = e.getClassName();
        return c.startsWith("org.ocaml4j.core.") || c.startsWith("java.") || c.startsWith("jdk.");
    }

    /** caml_get_current_callstack: the slots of the current frames, innermost first. */
    static Object callstack(long max) {
        List<Object> slots = new ArrayList<>();
        addSlots(slots, new Throwable().getStackTrace(), max);
        return toBlock(slots);
    }

    static void addSlots(List<Object> slots, StackTraceElement[] frames, long max) {
        for (StackTraceElement e : frames) {
            if (slots.size() >= max) break;
            int s = slot(e);
            if (s >= 0) slots.add((long) s);
        }
    }

    static Object toBlock(List<Object> slots) {
        return slots.isEmpty() ? Block.atom(0) : Block.array(0, slots.toArray());
    }
}
