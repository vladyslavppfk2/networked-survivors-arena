package ua.diploma.survivors.server.admin;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

/**
 * Мінімальний службовий HTTP-сервер (JDK httpserver, без залежностей):
 * {@code GET /health} — для Docker healthcheck і скриптів експериментів.
 * Ігровий трафік сюди не ходить.
 */
public final class AdminHttpServer implements AutoCloseable {

    private final HttpServer server;

    public AdminHttpServer(InetSocketAddress bindAddress, Supplier<String> healthJson) throws IOException {
        server = HttpServer.create(bindAddress, 0);
        server.setExecutor(Executors.newSingleThreadExecutor(r -> Thread.ofPlatform().name("admin-http").daemon(true).unstarted(r)));
        server.createContext("/health", exchange -> respond(exchange, healthJson.get()));
    }

    public void start() {
        server.start();
    }

    public InetSocketAddress localAddress() {
        return server.getAddress();
    }

    private static void respond(HttpExchange exchange, String json) throws IOException {
        try (exchange) {
            if (!"GET".equals(exchange.getRequestMethod())) {
                exchange.sendResponseHeaders(405, -1);
                return;
            }
            byte[] body = json.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        }
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
