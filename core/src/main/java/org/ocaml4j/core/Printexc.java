package org.ocaml4j.core;

/** Port of caml_format_exception (runtime/printexc.c). */
public final class Printexc {
    private Printexc() {}

    public static String format(Object exn) {
        StringBuilder buf = new StringBuilder();
        if (exn instanceof Block b && b.tag == 0) {
            buf.append(constructorName(b.get(0)));
            Object bucket;
            int start;
            if (b.size() == 2 && b.get(1) instanceof Block arg && arg.tag == 0
                    && isSpecial(b.get(0))) {
                bucket = arg;
                start = 0;
            } else {
                bucket = b;
                start = 1;
            }
            Object[] fields = ((Block) bucket).toArray();
            buf.append('(');
            for (int i = start; i < fields.length; i++) {
                if (i > start) buf.append(", ");
                Object v = fields[i];
                if (v instanceof Long l) {
                    buf.append(l.longValue());
                } else if (v instanceof MlString s) {
                    buf.append('"').append(s.toJavaString()).append('"');
                } else {
                    buf.append('_');
                }
            }
            buf.append(')');
        } else if (exn instanceof Block b) {
            buf.append(((MlString) b.get(0)).toJavaString());
        } else {
            buf.append(String.valueOf(exn));
        }
        return buf.toString();
    }

    private static String constructorName(Object ctor) {
        if (ctor instanceof Block c && c.size() > 0 && c.get(0) instanceof MlString s) {
            return s.toJavaString();
        }
        return "_";
    }

    /** Match_failure, Assert_failure and Undefined_recursive_module print their tuple argument flat. */
    private static boolean isSpecial(Object ctor) {
        String name = constructorName(ctor);
        return name.equals("Match_failure") || name.equals("Assert_failure")
                || name.equals("Undefined_recursive_module");
    }
}
