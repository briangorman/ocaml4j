package org.ocaml4j.runtime;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;

import com.oracle.truffle.api.nodes.ControlFlowException;

final class UnwindFiberBackend implements FiberBackend {
    static final class Capture extends ControlFlowException {
        final Fibers.Suspension suspension;
        final List<Integer> frames = new ArrayList<>();
        Function<Supplier<Object>, Object> resume;

        Capture(Fibers.Suspension suspension, Function<Supplier<Object>, Object> resume) {
            this.suspension = suspension;
            this.resume = resume;
        }
    }

    private final Program program;
    private Function<Supplier<Object>, Object> resume = Supplier::get;

    UnwindFiberBackend(Program program) {
        this.program = program;
    }

    @Override
    public Object run(Supplier<Object> action) {
        try {
            return program.finish(resume.apply(action));
        } catch (Capture capture) {
            resume = capture.resume;
            Fibers.appendFrames(capture.suspension, capture.frames);
            return capture.suspension;
        }
    }

    @Override
    public Object suspend(Fibers.Suspension suspension, Function<Supplier<Object>, Object> resume) {
        throw new Capture(suspension, resume);
    }
}
