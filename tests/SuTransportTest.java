package dev.codex.watchworkshop;

import java.net.SocketTimeoutException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Exercises the persistent Process/su shell transport without Android runtime. */
public final class SuTransportTest {
    public static void main(String[] args) throws Exception {
        String sh = "C:\\Program Files\\Git\\bin\\sh.exe";
        try (AdbClient client = AdbClient.openProcess(sh)) {
            if (!client.isSuAlive()) {
                throw new AssertionError("case0 failed: expected isSuAlive() == true");
            }
            String out1 = client.shell("echo hello_su", 5000);
            if (!"hello_su".equals(out1.trim()) || client.exitCode() != 0) {
                throw new AssertionError("case1 failed: out=" + out1 + " rc=" + client.exitCode());
            }

            String out2 = client.shell("echo failing >&2; exit 42", 5000);
            if (!"failing".equals(out2.trim()) || client.exitCode() != 42) {
                throw new AssertionError("case2 failed: out=" + out2 + " rc=" + client.exitCode());
            }

            String out3 = client.shell("echo line1\necho line2", 5000);
            if (!"line1\nline2".equals(out3.trim().replace("\r\n", "\n")) || client.exitCode() != 0) {
                throw new AssertionError("case3 failed: out=" + out3 + " rc=" + client.exitCode());
            }

            boolean timedOut = false;
            try {
                client.shell("sleep 3", 300);
            } catch (SocketTimeoutException expected) {
                timedOut = true;
            }
            if (!timedOut) {
                throw new AssertionError("case4 failed: expected SocketTimeoutException");
            }
            if (!client.isSuBroken() || client.isSuAlive()) {
                throw new AssertionError("case4b failed: expected isSuBroken() && !isSuAlive()");
            }
        }

        CountDownLatch slowStarted = new CountDownLatch(1);
        AtomicReference<Throwable> slowError = new AtomicReference<>();
        Thread slowThread = new Thread(() -> {
            try (AdbClient slowClient = AdbClient.openProcess(sh)) {
                slowStarted.countDown();
                slowClient.shell("sleep 2", 5000);
            } catch (Throwable t) {
                slowError.set(t);
                slowStarted.countDown();
            }
        }, "su-slow-test");
        slowThread.start();
        if (!slowStarted.await(3, TimeUnit.SECONDS)) {
            throw new AssertionError("case5 failed: slow thread did not start");
        }
        long startNs = System.nanoTime();
        try (AdbClient fastClient = AdbClient.openProcess(sh)) {
            String fastOut = fastClient.shell("echo fast", 2000);
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs);
            if (!"fast".equals(fastOut.trim()) || fastClient.exitCode() != 0) {
                throw new AssertionError("case5 failed: out=" + fastOut + " rc=" + fastClient.exitCode());
            }
            if (elapsedMs >= 1000) {
                throw new AssertionError("case5 failed: fast command took " + elapsedMs + "ms");
            }
        }
        slowThread.join(6000);
        if (slowError.get() != null) {
            throw new AssertionError("case5 failed: slow thread error", slowError.get());
        }
        System.out.println("PASS SuTransportTest: 5 cases");
    }
}
