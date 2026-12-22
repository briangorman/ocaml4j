package org.ocaml4j.core;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Debug events from the DBUG section of a bytecode executable built with -g
 * (port of read_main_debug_info / process_debug_events / event_for_location
 * in runtime/backtrace_byt.c). Maps code positions to source locations for
 * exception backtraces.
 */
public final class DebugInfo {
    /** One debug event: a code position (in words) and its source location. */
    public record Event(int pc, String filename, String defname, int startLnum, int startChr,
                        int endLnum, int endChr, int endOffset) {}

    private final Event[] events;

    private DebugInfo(Event[] events) {
        this.events = events;
    }

    /** Debug info of the program, or null if it was not linked with -g. */
    public static DebugInfo read(BytecodeFile file) {
        byte[] dbug = file.section("DBUG");
        if (dbug == null) return null;
        try {
            int pos = 0;
            int numLists = readInt(dbug, pos);
            pos += 4;
            List<Event> out = new ArrayList<>();
            for (int i = 0; i < numLists; i++) {
                int orig = readInt(dbug, pos);
                pos += 4;
                Intern.Result evl = Intern.read(dbug, pos);
                pos += evl.bytesRead();
                Intern.Result dirs = Intern.read(dbug, pos); // list of absolute directory names, unused
                pos += dirs.bytesRead();
                for (Object l = evl.value(); l instanceof Block cell; l = cell.get(1)) {
                    Block ev = (Block) cell.get(0);
                    out.add(event(ev, orig));
                }
            }
            // The C runtime's cmp_ev_info: events at the same pc (a call's "after" event and the
            // next expression's) are ordered by location, and the lookup takes the last one.
            out.sort(Comparator.comparingInt(Event::pc).thenComparingInt(Event::startLnum)
                    .thenComparingInt(Event::startChr).thenComparingInt(Event::endOffset));
            return new DebugInfo(out.toArray(new Event[0]));
        } catch (RuntimeException e) {
            // Unreadable debug info: behave as if the program had none.
            return null;
        }
    }

    private static int readInt(byte[] b, int p) {
        return ((b[p] & 0xFF) << 24) | ((b[p + 1] & 0xFF) << 16) | ((b[p + 2] & 0xFF) << 8) | (b[p + 3] & 0xFF);
    }

    private static int i(Object v) {
        return (int) (long) (Long) v;
    }

    private static Event event(Block ev, int orig) {
        // Instruct.debug_event: ev_pos (bytes), ev_module, ev_loc, ev_kind, ev_defname, ...
        long bytePos = (Long) ev.get(0) + orig;
        Block loc = (Block) ev.get(2);
        Block start = (Block) loc.get(0);
        Block end = (Block) loc.get(1);
        // Lexing.position: pos_fname, pos_lnum, pos_bol, pos_cnum
        String fname = ((MlString) start.get(0)).toJavaString();
        String defname = ev.get(4) instanceof MlString s ? s.toJavaString() : "<old bytecode>";
        int startLnum = i(start.get(1));
        int startChr = i(start.get(3)) - i(start.get(2));
        int endLnum = i(end.get(1));
        int endChr = i(end.get(3)) - i(end.get(2));
        int endOffset = i(end.get(3)) - i(start.get(2));
        return new Event((int) (bytePos / 4), fname, defname, startLnum, startChr, endLnum, endChr, endOffset);
    }

    /** The event at pc, allowing the event to be one instruction later (as the C runtime does). */
    public Event eventFor(int pc) {
        int low = 0;
        int high = events.length;
        if (high == 0) return null;
        while (low + 1 < high) {
            int m = (low + high) >>> 1;
            if (pc < events[m].pc()) high = m;
            else low = m;
        }
        if (events[low].pc() == pc) return events[low];
        if (events[low].pc() == pc + 1) return events[low];
        if (low + 1 < events.length && events[low + 1].pc() == pc + 1) return events[low + 1];
        return null;
    }
}
