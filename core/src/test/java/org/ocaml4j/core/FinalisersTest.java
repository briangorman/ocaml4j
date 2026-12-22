package org.ocaml4j.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.ocaml4j.core.prims.MiscPrims;

class FinalisersTest {
    /**
     * Gc.full_major runs the finalisers of dead values before it returns, also while another
     * thread (compiled programs' ocamlj-poll) asks whether finalisers are due.
     */
    @Test
    void fullMajorRunsDueFinalisersDespiteAConcurrentPoll() throws InterruptedException {
        var runtime = new OCamlRuntime(BytecodeFile.synthetic(Block.atom(0)), "test", new String[0],
                System.in, System.out, System.err);
        var ran = new AtomicInteger();
        runtime.setCaller((closure, args) -> {
            ran.incrementAndGet();
            return Values.UNIT;
        });
        var stop = new AtomicBoolean();
        var poller = Thread.ofPlatform().daemon().start(() -> {
            while (!stop.get()) runtime.finalisers.mayBeDue();
        });
        try {
            for (int i = 1; i <= 200; i++) {
                runtime.finalisers.register("finaliser", new Object(), true);
                MiscPrims.gcMajor(runtime, Values.UNIT);
                assertEquals(i, ran.get(), "finalisers run after full_major number " + i);
            }
        } finally {
            stop.set(true);
            poller.join();
        }
    }
}
