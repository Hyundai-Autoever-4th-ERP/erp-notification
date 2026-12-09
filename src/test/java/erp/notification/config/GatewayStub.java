package erp.notification.config;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import tools.jackson.databind.ObjectMapper;

public final class GatewayStub implements AutoCloseable {
    private final HttpServer server;
    private final Map<String, byte[]> identities = new ConcurrentHashMap<>();
    private final ObjectMapper mapper = new ObjectMapper();

    public GatewayStub() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        server.createContext("/internal/access-identity", exchange -> {
            try (exchange) {
                String header = exchange.getRequestHeaders().getFirst("Authorization");
                if ("Bearer unavailable".equals(header)) {
                    exchange.sendResponseHeaders(503, -1);
                    return;
                }
                byte[] identity = header == null ? null : identities.get(header);
                if (identity == null) {
                    exchange.sendResponseHeaders(401, -1);
                    return;
                }
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, identity.length);
                exchange.getResponseBody().write(identity);
            }
        });
        server.start();
    }

    public String issue(String subject, String role) {
        String token = UUID.randomUUID().toString();
        identities.put("Bearer " + token, mapper.writeValueAsBytes(Map.of("subject", subject, "role", role)));
        return token;
    }

    public String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/internal/access-identity";
    }

    public void close() {
        server.stop(0);
    }
}
