package com.enunas.backend.ai;

import com.sun.net.httpserver.HttpServer;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;

/** A stand-in for api.openai.com, so the real SDK builds and parses real requests. */
class FakeOpenAi {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    final List<String> requests = new CopyOnWriteArrayList<>();
    final List<String> authHeaders = new CopyOnWriteArrayList<>();
    private final HttpServer server;
    private volatile int status = 200;
    private volatile String outputText = "{}";
    private volatile long delayMillis = 0;

    FakeOpenAi() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/", exchange -> {
            requests.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            authHeaders.add(exchange.getRequestHeaders().getFirst("Authorization"));
            try {
                Thread.sleep(delayMillis);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            String body = status == 200 ? response(outputText) : "{\"error\":{\"message\":\"boom\"}}";
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
    }

    String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
    }

    void reset() {
        requests.clear();
        authHeaders.clear();
        status = 200;
        outputText = "{}";
        delayMillis = 0;
    }

    void answer(String json) {
        outputText = json;
    }

    void fail(int httpStatus) {
        status = httpStatus;
    }

    void delay(long millis) {
        delayMillis = millis;
    }

    private static String response(String text) {
        return JSON.writeValueAsString(Map.of(
                "id", "resp_1", "object", "response", "created_at", 1, "status", "completed", "model", "fake",
                "output", List.of(Map.of("type", "message", "id", "msg_1", "role", "assistant", "status", "completed",
                        "content", List.of(Map.of("type", "output_text", "text", text, "annotations", List.of())))),
                "usage", Map.of("input_tokens", 10, "output_tokens", 5, "total_tokens", 15,
                        "input_tokens_details", Map.of("cached_tokens", 0),
                        "output_tokens_details", Map.of("reasoning_tokens", 0))));
    }
}
