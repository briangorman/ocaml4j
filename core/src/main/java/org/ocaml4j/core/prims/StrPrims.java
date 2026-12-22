package org.ocaml4j.core.prims;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;

import org.ocaml4j.core.Block;
import org.ocaml4j.core.MlError;
import org.ocaml4j.core.MlString;
import org.ocaml4j.core.Primitive;

/**
 * The Str library's regular-expression matcher (port of otherlibs/str/strstubs.c).
 * Str.regexp compiles in OCaml to a program of int instructions; this interprets it.
 */
public final class StrPrims {
    private StrPrims() {}

    private static final int CHAR = 0, CHARNORM = 1, STRING = 2, STRINGNORM = 3, CHARCLASS = 4, BOL = 5,
            EOL = 6, WORDBOUNDARY = 7, BEGGROUP = 8, ENDGROUP = 9, REFGROUP = 10, ACCEPT = 11,
            SIMPLEOPT = 12, SIMPLESTAR = 13, SIMPLEPLUS = 14, GOTO = 15, PUSHBACK = 16, SETMARK = 17,
            CHECKPROGRESS = 18;

    private static final int[] WORD_LETTERS = {
        0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0xFF, 0x03, 0xFE, 0xFF, 0xFF, 0x87, 0xFE, 0xFF, 0xFF, 0x07,
        0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0xFF, 0xFF, 0x7F, 0xFF, 0xFF, 0xFF, 0x7F, 0xFF};

    private static boolean isWordLetter(int c) {
        return ((WORD_LETTERS[c >> 3] >> (c & 7)) & 1) != 0;
    }

    private static boolean inBitset(byte[] set, int c) {
        return ((set[c >> 3] >> (c & 7)) & 1) != 0;
    }

    /** A backtrack point: either a resume point (pc, txt) or an undo of a group/register cell. */
    private record Back(boolean resume, int pc, int txt, int[] cell, int index, int oldValue) {}

    private static long l(Object v) {
        return (Long) v;
    }

    /** Returns the group positions on success, null on failure. */
    static Object reMatch(Block re, byte[] str, int txt, int endtxt, boolean partial) {
        Object[] prog = ((Block) re.get(0)).toArray();
        Object[] cpool = ((Block) re.get(1)).toArray();
        byte[] normtable = ((MlString) re.get(2)).bytes;
        int numgroups = (int) l(re.get(3));
        int numregisters = (int) l(re.get(4));
        int[] gstart = new int[numgroups];
        int[] gend = new int[numgroups];
        java.util.Arrays.fill(gstart, -1);
        java.util.Arrays.fill(gend, -1);
        int[] reg = new int[Math.max(numregisters, 1)];
        java.util.Arrays.fill(reg, -1);
        ArrayList<Back> stack = new ArrayList<>();
        int pc = 0;
        gstart[0] = txt;
        main:
        while (true) {
            long instr = l(prog[pc++]);
            int op = (int) (instr & 0xFF);
            long arg = instr >>> 8;
            long sarg = instr >> 8;
            boolean fail = false;
            boolean prefix = false;
            switch (op) {
                case CHAR -> {
                    if (txt == endtxt) prefix = true;
                    else if ((str[txt] & 0xFF) != arg) fail = true;
                    else txt++;
                }
                case CHARNORM -> {
                    if (txt == endtxt) prefix = true;
                    else if ((normtable[str[txt] & 0xFF] & 0xFF) != arg) fail = true;
                    else txt++;
                }
                case STRING, STRINGNORM -> {
                    byte[] s = ((MlString) cpool[(int) arg]).bytes;
                    for (int k = 0; k < s.length && s[k] != 0; k++) {
                        if (txt == endtxt) {
                            prefix = true;
                            break;
                        }
                        int c = str[txt] & 0xFF;
                        if (op == STRINGNORM) c = normtable[c] & 0xFF;
                        if ((s[k] & 0xFF) != c) {
                            fail = true;
                            break;
                        }
                        txt++;
                    }
                }
                case CHARCLASS -> {
                    if (txt == endtxt) prefix = true;
                    else if (!inBitset(((MlString) cpool[(int) arg]).bytes, str[txt] & 0xFF)) fail = true;
                    else txt++;
                }
                case BOL -> {
                    if (txt > 0 && str[txt - 1] != '\n') fail = true;
                }
                case EOL -> {
                    if (txt < endtxt && str[txt] != '\n') fail = true;
                }
                case WORDBOUNDARY -> {
                    if (txt == 0) {
                        if (txt == endtxt) prefix = true;
                        else if (!isWordLetter(str[txt] & 0xFF)) fail = true;
                    } else if (txt == endtxt) {
                        if (!isWordLetter(str[txt - 1] & 0xFF)) fail = true;
                    } else if (isWordLetter(str[txt - 1] & 0xFF) == isWordLetter(str[txt] & 0xFF)) {
                        fail = true;
                    }
                }
                case BEGGROUP -> {
                    int g = (int) arg;
                    stack.add(new Back(false, 0, 0, gstart, g, gstart[g]));
                    gstart[g] = txt;
                }
                case ENDGROUP -> {
                    int g = (int) arg;
                    stack.add(new Back(false, 0, 0, gend, g, gend[g]));
                    gend[g] = txt;
                }
                case REFGROUP -> {
                    int g = (int) arg;
                    if (gstart[g] < 0 || gend[g] < 0) {
                        fail = true;
                    } else {
                        for (int s = gstart[g]; s < gend[g]; s++) {
                            if (txt == endtxt) {
                                prefix = true;
                                break;
                            }
                            if (str[s] != str[txt]) {
                                fail = true;
                                break;
                            }
                            txt++;
                        }
                    }
                }
                case ACCEPT -> {
                    gend[0] = txt;
                    return groups(numgroups, gstart, gend);
                }
                case SIMPLEOPT -> {
                    byte[] set = ((MlString) cpool[(int) arg]).bytes;
                    if (txt < endtxt && inBitset(set, str[txt] & 0xFF)) txt++;
                }
                case SIMPLESTAR -> {
                    byte[] set = ((MlString) cpool[(int) arg]).bytes;
                    while (txt < endtxt && inBitset(set, str[txt] & 0xFF)) txt++;
                }
                case SIMPLEPLUS -> {
                    byte[] set = ((MlString) cpool[(int) arg]).bytes;
                    if (txt == endtxt) prefix = true;
                    else if (!inBitset(set, str[txt] & 0xFF)) fail = true;
                    else {
                        txt++;
                        while (txt < endtxt && inBitset(set, str[txt] & 0xFF)) txt++;
                    }
                }
                case GOTO -> pc = (int) (pc + sarg);
                case PUSHBACK -> stack.add(new Back(true, (int) (pc + sarg), txt, null, 0, 0));
                case SETMARK -> {
                    int r = (int) arg;
                    stack.add(new Back(false, 0, 0, reg, r, reg[r]));
                    reg[r] = txt;
                }
                case CHECKPROGRESS -> {
                    if (reg[(int) arg] == txt) fail = true;
                }
                default -> throw new org.ocaml4j.core.OCamlFatalError("impossible case in re_match");
            }
            if (prefix) {
                if (partial) {
                    gend[0] = txt;
                    return groups(numgroups, gstart, gend);
                }
                fail = true;
            }
            if (fail) {
                while (true) {
                    if (stack.isEmpty()) return null;
                    Back b = stack.remove(stack.size() - 1);
                    if (b.resume()) {
                        pc = b.pc();
                        txt = b.txt();
                        continue main;
                    }
                    b.cell()[b.index()] = b.oldValue();
                }
            }
        }
    }

    private static Object groups(int n, int[] gstart, int[] gend) {
        Object[] f = new Object[n * 2];
        for (int i = 0; i < n; i++) {
            // a group that a partial match left with its end before its start is unmatched
            // (strstubs.c re_alloc_groups, the fix for OSEC-2026-21)
            boolean ok = gstart[i] >= 0 && gend[i] >= 0 && gstart[i] <= gend[i];
            f[2 * i] = ok ? (long) gstart[i] : -1L;
            f[2 * i + 1] = ok ? (long) gend[i] : -1L;
        }
        return Block.array(0, f);
    }

    private static int startchars(Block re) {
        return (int) l(re.get(5));
    }

    @Primitive("re_string_match")
    public static Object stringMatch(Object re, Object s, Object pos) {
        byte[] str = ((MlString) s).bytes;
        long p = l(pos);
        if (p < 0 || p > str.length) throw MlError.invalidArgument("Str.string_match");
        Object r = reMatch((Block) re, str, (int) p, str.length, false);
        return r == null ? Block.atom(0) : r;
    }

    @Primitive("re_partial_match")
    public static Object partialMatch(Object re, Object s, Object pos) {
        byte[] str = ((MlString) s).bytes;
        long p = l(pos);
        if (p < 0 || p > str.length) throw MlError.invalidArgument("Str.string_partial_match");
        Object r = reMatch((Block) re, str, (int) p, str.length, true);
        return r == null ? Block.atom(0) : r;
    }

    @Primitive("re_search_forward")
    public static Object searchForward(Object re, Object s, Object pos) {
        Block r = (Block) re;
        byte[] str = ((MlString) s).bytes;
        long p = l(pos);
        if (p < 0 || p > str.length) throw MlError.invalidArgument("Str.search_forward");
        int txt = (int) p;
        int sc = startchars(r);
        byte[] start = sc == -1 ? null : ((MlString) ((Block) r.get(1)).get(sc)).bytes;
        do {
            if (start != null) {
                while (txt < str.length && start[str[txt] & 0xFF] == 0) txt++;
            }
            Object res = reMatch(r, str, txt, str.length, false);
            if (res != null) return res;
            txt++;
        } while (txt <= str.length);
        return Block.atom(0);
    }

    @Primitive("re_search_backward")
    public static Object searchBackward(Object re, Object s, Object pos) {
        Block r = (Block) re;
        byte[] str = ((MlString) s).bytes;
        long p = l(pos);
        if (p < 0 || p > str.length) throw MlError.invalidArgument("Str.search_backward");
        int txt = (int) p;
        int sc = startchars(r);
        byte[] start = sc == -1 ? null : ((MlString) ((Block) r.get(1)).get(sc)).bytes;
        do {
            if (start != null) {
                while (txt > 0 && start[txt < str.length ? str[txt] & 0xFF : 0] == 0) txt--;
            }
            Object res = reMatch(r, str, txt, str.length, false);
            if (res != null) return res;
            txt--;
        } while (txt >= 0);
        return Block.atom(0);
    }

    @Primitive("re_replacement_text")
    public static Object replacementText(Object repl, Object groups, Object orig) {
        byte[] p = ((MlString) repl).bytes;
        Object[] g = ((Block) groups).toArray();
        byte[] o = ((MlString) orig).bytes;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int i = 0; i < p.length; i++) {
            int c = p[i];
            if (c != '\\') {
                out.write(c);
                continue;
            }
            if (i + 1 >= p.length) throw MlError.failure("Str.replace: illegal backslash sequence");
            c = p[++i];
            if (c == '\\') {
                out.write('\\');
            } else if (c >= '0' && c <= '9') {
                int n = c - '0';
                if (n * 2 >= g.length) throw MlError.failure("Str.replace: reference to unmatched group");
                long start = l(g[n * 2]);
                long end = l(g[n * 2 + 1]);
                if (start == -1) throw MlError.failure("Str.replace: reference to unmatched group");
                out.write(o, (int) start, (int) (end - start));
            } else {
                out.write('\\');
                out.write(c);
            }
        }
        return new MlString(out.toByteArray());
    }
}
