package de.fittrack.service.telegram;

import com.sun.net.httpserver.HttpServer;
import de.fittrack.testsupport.FakeTelegramServer;
import de.fittrack.testsupport.TestServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Hängt eine Anfrage an Telegram (Ruhezustand, Netzwechsel), darf das Herunterfahren nicht hängen:
 * stopPolling kehrt sofort zurück und der Abhol-Thread endet.
 */
class TelegramShutdownTest {

    @Test
    void stopPollingWartetNichtAufEineHaengendeAnfrage() throws Exception {
        CountDownLatch pollStarted = new CountDownLatch(1);
        HttpServer hanging = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        hanging.setExecutor(java.util.concurrent.Executors.newCachedThreadPool());
        hanging.createContext("/", ex -> {
            pollStarted.countDown();
            try {
                Thread.sleep(120_000); // antwortet (fast) nie
            } catch (InterruptedException ignored) {
                // Server wird beendet
            }
            ex.close();
        });
        hanging.start();
        try {
            TestServer.start(Map.of("TELEGRAM_BOT_TOKEN", FakeTelegramServer.TOKEN,
                    "TELEGRAM_BASE_URL", "http://127.0.0.1:" + hanging.getAddress().getPort(), "TELEGRAM_INTERVAL_SECONDS", "0"));
            TelegramService.startPolling();
            Thread poller = TelegramService.pollerThread();
            assertTrue(pollStarted.await(10, TimeUnit.SECONDS), "Abholen hat begonnen");
            Thread.sleep(200);

            long start = System.nanoTime();
            TelegramService.stopPolling();
            long ms = (System.nanoTime() - start) / 1_000_000;
            assertTrue(ms < 1000, "stopPolling blockiert nicht (" + ms + " ms)");
            assertNull(TelegramService.pollerThread());
            poller.join(5000);
            assertFalse(poller.isAlive(), "Abhol-Thread endet nach der Unterbrechung");
        } finally {
            hanging.stop(0);
        }
    }
}
