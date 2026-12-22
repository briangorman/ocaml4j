package org.ocaml4j.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.ocaml4j.core.prims.MiscPrims;
import org.ocaml4j.core.prims.ThreadPrims;
import org.ocaml4j.core.prims.UnixPrims;

class RuntimeIsolationTest {
    private static OCamlRuntime runtime() {
        return new OCamlRuntime(BytecodeFile.synthetic(Block.atom(0)), "test", new String[0],
                System.in, System.out, System.err);
    }

    @Test
    void domainLocalStorageIsIsolatedAcrossRuntimesOnTheSameHostThread() {
        OCamlRuntime left = runtime();
        OCamlRuntime right = runtime();
        MiscPrims.dlsSet(left, 111L);
        assertEquals(0L, MiscPrims.dlsGet(right, Values.UNIT));
        MiscPrims.dlsSet(right, 222L);
        assertEquals(111L, MiscPrims.dlsGet(left, Values.UNIT));
        assertEquals(222L, MiscPrims.dlsGet(right, Values.UNIT));
    }

    @Test
    void firstSysthreadCanRunAfterItsHostCallbackReturns() throws InterruptedException {
        OCamlRuntime runtime = runtime();
        var ran = new CountDownLatch(1);
        runtime.setCaller((closure, args) -> {
            if (closure.equals("start")) return ThreadPrims.create(runtime, "worker");
            ran.countDown();
            return Values.UNIT;
        });
        var host = Thread.ofPlatform().daemon().start(() -> runtime.callback("start", Values.UNIT));
        host.join(5000);
        assertFalse(host.isAlive(), "host callback did not return");
        assertTrue(ran.await(2, TimeUnit.SECONDS), "worker did not enter OCaml after its host callback returned");
    }

    @Test
    void simulatedBrokenPipeDispositionBelongsToTheRuntime() {
        OCamlRuntime left = runtime();
        OCamlRuntime right = runtime();
        var handler = Block.of(0, "handler");
        assertEquals(Values.UNIT, left.signals.install(Posix.SIGPIPE, 1L));
        assertEquals(Values.UNIT, right.signals.install(Posix.SIGPIPE, handler));
        assertEquals(1L, left.signals.install(Posix.SIGPIPE, Values.UNIT));
        assertEquals(handler, right.signals.install(Posix.SIGPIPE, Values.UNIT));
    }

    @Test
    void failedUnixWriteNotifiesTheWritingRuntime() {
        assumeTrue(Posix.SUPPORTED);
        OCamlRuntime left = runtime();
        OCamlRuntime right = runtime();
        var notified = new AtomicReference<Object>();
        left.setCaller((closure, args) -> {
            notified.set(closure);
            return Values.UNIT;
        });
        right.setCaller(left.caller());
        left.signals.install(Posix.SIGPIPE, Block.of(0, "left"));
        right.signals.install(Posix.SIGPIPE, Block.of(0, "right"));

        Block pipe = (Block) UnixPrims.pipe(left, Values.UNIT, Values.UNIT);
        Object writer = pipe.get(1);
        try {
            UnixPrims.close(left, pipe.get(0));
            assertThrows(MlError.class, () -> UnixPrims.write(left, writer, MlString.of("x"), 0L, 1L));
            assertEquals("left", notified.get());
            assertFalse(right.signals.pending());
        } finally {
            UnixPrims.close(left, writer);
        }
    }
}
