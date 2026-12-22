package org.ocaml4j.runtime;

import org.ocaml4j.core.MasterLock;
import org.ocaml4j.core.OCamlException;
import org.ocaml4j.core.OCamlExit;
import org.ocaml4j.core.OCamlRuntime;
import org.ocaml4j.core.Printexc;
import org.ocaml4j.core.Values;
import org.ocaml4j.core.prims.MiscPrims;

/** Runs a program to completion and computes its exit status, like caml_main. */
final class ProgramRunner {
    private ProgramRunner() {}

    static int run(Program program, boolean library) {
        return MasterLock.run(program.rt, () -> runEntered(program, library));
    }

    private static int runEntered(Program program, boolean library) {
        OCamlRuntime rt = program.rt;
        boolean initialized = false;
        try {
            program.runMain();
            rt.flushAll();
            initialized = true;
            return 0;
        } catch (OCamlExit e) {
            if (library) throw e;
            rt.flushAll();
            return e.status;
        } catch (OCamlException e) {
            if (library) throw e;
            try {
                handleUncaught(program, e.value);
            } catch (OCamlExit exit) {
                // e.g. Printexc.set_uncaught_exception_handler calling exit
                rt.flushAll();
                return exit.status;
            }
            rt.flushAll();
            return 2;
        } finally {
            if (rt.interopProfile != null) rt.io.writeStderr(rt.interopProfile.summary());
            if (!library || !initialized) rt.signals.close();
        }
    }

    /** Port of caml_fatal_uncaught_exception. */
    static void handleUncaught(Program program, Object exn) {
        OCamlRuntime rt = program.rt;
        Object handler = rt.namedValues.get("Printexc.handle_uncaught_exception");
        if (handler != null) {
            try {
                program.apply(handler, exn, Values.FALSE);
            } catch (OCamlException ignored) {
                // handle_uncaught_exception does not raise
            }
            return;
        }
        String trace = rt.backtraceActive && rt.backtraceState().pos > 0
                ? MiscPrims.formatCurrentBacktrace(rt) : "";
        String msg = Printexc.format(exn);
        Object atExit = rt.namedValues.get("Pervasives.do_at_exit");
        if (atExit != null) {
            try {
                program.apply(atExit, Values.UNIT);
            } catch (OCamlExit | OCamlException ignored) {
                // ignore exceptions raised during at_exit processing
            }
        }
        rt.io.writeStderr("Fatal error: exception " + msg + "\n" + trace);
    }
}
