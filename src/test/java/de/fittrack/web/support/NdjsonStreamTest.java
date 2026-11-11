package de.fittrack.web.support;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.servlet.ServletOutputStream;
import javax.servlet.WriteListener;
import javax.servlet.http.HttpServletResponse;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Verbesserungen 24 und 35: Heartbeat, Abbruch und ein hängender Client, der andere Streams nicht aufhält. */
class NdjsonStreamTest {

    /** Ausgabe, die mitschreibt und auf Wunsch blockiert oder einen Verbindungsabbruch meldet. */
    static final class FakeOut extends ServletOutputStream {
        final ByteArrayOutputStream data = new ByteArrayOutputStream();
        volatile CountDownLatch block;
        volatile boolean broken;

        @Override
        public void write(int b) throws IOException {
            write(new byte[] {(byte) b}, 0, 1);
        }

        @Override
        public synchronized void write(byte[] b, int off, int len) throws IOException {
            if (broken) throw new IOException("Broken pipe");
            CountDownLatch latch = block;
            if (latch != null) {
                try {
                    latch.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            data.write(b, off, len);
        }

        @Override
        public boolean isReady() {
            return true;
        }

        @Override
        public void setWriteListener(WriteListener listener) {
            // nicht benötigt
        }

        String text() {
            synchronized (this) {
                return data.toString(StandardCharsets.UTF_8);
            }
        }
    }

    private static HttpServletResponse response(FakeOut out) {
        return (HttpServletResponse) Proxy.newProxyInstance(NdjsonStreamTest.class.getClassLoader(),
                new Class<?>[] {HttpServletResponse.class}, (proxy, method, args) -> {
                    if (method.getName().equals("getOutputStream")) return out;
                    if (method.getReturnType() == boolean.class) return false;
                    return null;
                });
    }

    @BeforeEach
    void fast() {
        NdjsonStream.heartbeatMs = 50;
    }

    @AfterEach
    void reset() {
        NdjsonStream.heartbeatMs = 5000;
    }

    @Test
    void heartbeatSchicktLeerzeilenWennNichtsPassiert() throws Exception {
        FakeOut out = new FakeOut();
        try (NdjsonStream stream = NdjsonStream.open(response(out))) {
            stream.send(de.fittrack.lib.Json.obj("type", "start"));
            Thread.sleep(300);
            assertTrue(out.text().startsWith("{\"type\":\"start\"}\n\n"), out.text());
            assertFalse(stream.signal().aborted());
        }
    }

    @Test
    void verbindungsabbruchStopptDenStream() throws Exception {
        FakeOut out = new FakeOut();
        NdjsonStream stream = NdjsonStream.open(response(out));
        out.broken = true;
        stream.send(de.fittrack.lib.Json.obj("type", "progress"));
        assertTrue(stream.signal().aborted(), "Abbruch soll die KI-Anfrage stoppen");
        stream.end();
    }

    @Test
    void haengenderClientBlockiertDieHeartbeatsAndererStreamsNicht() throws Exception {
        FakeOut stuck = new FakeOut();
        FakeOut healthy = new FakeOut();
        NdjsonStream a = NdjsonStream.open(response(stuck));
        NdjsonStream b = NdjsonStream.open(response(healthy));
        CountDownLatch release = new CountDownLatch(1);
        stuck.block = release;
        Thread writer = new Thread(() -> a.send(de.fittrack.lib.Json.obj("type", "delta")));
        writer.start();
        Thread.sleep(100); // a hängt jetzt im Schreiben und hält sein Lock
        int before = healthy.text().length();
        Thread.sleep(400);
        assertTrue(healthy.text().length() > before, "Stream b bekommt weiter Leerzeilen");
        release.countDown();
        writer.join(2000);
        a.end();
        b.end();
    }
}
