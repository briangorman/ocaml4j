package org.ocaml4j.tests;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** H2 calls this alias on a virtual thread while a second virtual thread releases it. */
public final class JdbcParkProbe {
    private static final CountDownLatch ENTERED = new CountDownLatch(1);
    private static final CountDownLatch RELEASED = new CountDownLatch(1);

    private JdbcParkProbe() {}

    public static int waitForRelease() throws InterruptedException {
        ENTERED.countDown();
        await(RELEASED, "second virtual thread could not use the carrier");
        return 42;
    }

    public static void awaitEntry() throws InterruptedException {
        await(ENTERED, "JDBC alias did not execute");
    }

    public static void release() {
        RELEASED.countDown();
    }

    private static void await(CountDownLatch latch, String failure) throws InterruptedException {
        if (!latch.await(30, TimeUnit.SECONDS)) throw new IllegalStateException(failure);
    }
}
