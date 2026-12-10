package com.enunas.backend.tax;

import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

/** Localhost stand-in for the BZSt eVatR REST API (no real network in tests). */
public class FakeEvatr {

    public static final String VALID = "{\"id\":\"x1\",\"anfrageZeitpunkt\":\"2026-12-10T10:00:00+01:00\","
            + "\"status\":\"evatr-0000\",\"ergFirmenname\":\"A\",\"ergStrasse\":\"A\",\"ergPlz\":\"A\",\"ergOrt\":\"A\"}";

    public volatile int status = 200;
    public volatile String body = VALID;
    public volatile String lastRequest;
    public final AtomicInteger calls = new AtomicInteger();
    private final HttpServer server;

    public FakeEvatr() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        server.createContext("/app/v1/abfrage", ex -> {
            calls.incrementAndGet();
            lastRequest = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)
                    + " [" + ex.getRequestMethod() + "]";
            byte[] out = body.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(status, out.length);
            ex.getResponseBody().write(out);
            ex.close();
        });
        server.start();
    }

    public String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/app";
    }

    public void reset() {
        status = 200;
        body = VALID;
        lastRequest = null;
        calls.set(0);
    }
}
