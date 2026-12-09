package com.hereliesaz.mcpserved.desktop.mcp;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsParameters;
import com.sun.net.httpserver.HttpsServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;

/** Authenticates each MCP request and serves it exclusively over TLS. */
public final class HostHttps implements AutoCloseable {
    private static final int MAX_REQUEST_BYTES = 64 * 1024;
    private static final List<String> VERSIONS = List.of("2025-03-26", "2025-06-18");
    private final HttpsServer server;
    private final ThreadPoolExecutor workers;

    /** Optional OAuth adapter for a user-enabled public tunnel. */
    public interface OAuth {
        boolean respond(HttpExchange exchange) throws IOException;
        boolean accepts(HttpExchange exchange, String credential);
        String challenge(HttpExchange exchange);
    }

    public HostHttps(InetAddress address, int port, Path keyStorePath, char[] password,
                     String token, Function<String, String> dispatch) throws Exception {
        this(address, port, keyStorePath, password, token, dispatch, null);
    }

    public HostHttps(InetAddress address, int port, Path keyStorePath, char[] password,
                     String token, Function<String, String> dispatch, OAuth oauth) throws Exception {
        if (!address.isLoopbackAddress() && !address.isSiteLocalAddress()) {
            throw new IllegalArgumentException("Choose a loopback or private LAN address.");
        }
        if (!token.matches("[a-fA-F0-9]{64}")) {
            throw new IllegalArgumentException("The bearer token must be 64 hexadecimal characters.");
        }

        SSLContext context = SSLContext.getInstance("TLS");
        try {
            KeyStore keys = KeyStore.getInstance("PKCS12");
            try (var input = Files.newInputStream(keyStorePath)) {
                keys.load(input, password);
            }
            var manager = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            manager.init(keys, password);
            context.init(manager.getKeyManagers(), null, null);
        } finally {
            Arrays.fill(password, '\0');
        }

        byte[] expected = ("Bearer " + token).getBytes(StandardCharsets.US_ASCII);
        server = HttpsServer.create(new InetSocketAddress(address, port), 32);
        server.setHttpsConfigurator(new HttpsConfigurator(context) {
            @Override public void configure(HttpsParameters parameters) {
                var tls = getSSLContext().getDefaultSSLParameters();
                tls.setProtocols(new String[]{"TLSv1.3", "TLSv1.2"});
                parameters.setSSLParameters(tls);
            }
        });
        workers = new ThreadPoolExecutor(4, 4, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(16));
        server.setExecutor(workers);
        server.createContext(oauth == null ? "/mcp" : "/", exchange -> handle(exchange, expected, dispatch, oauth));
        server.start();
    }

    public int port() {
        return server.getAddress().getPort();
    }

    private static void handle(HttpExchange exchange, byte[] expected,
                               Function<String, String> dispatch, OAuth oauth) throws IOException {
        try (exchange) {
            var headers = exchange.getRequestHeaders();
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            if (oauth != null && oauth.respond(exchange)) return;
            if (!"/mcp".equals(exchange.getRequestURI().getRawPath())) {
                exchange.sendResponseHeaders(404, -1);
                return;
            }
            // This endpoint is for native MCP clients. Reject browser origins.
            if (headers.containsKey("Origin")) {
                exchange.sendResponseHeaders(403, -1);
                return;
            }
            var authorization = headers.get("Authorization");
            String credential = authorization != null && authorization.size() == 1
                ? authorization.getFirst() : "";
            boolean bearer = MessageDigest.isEqual(expected, credential.getBytes(StandardCharsets.UTF_8));
            boolean grant = oauth != null && credential.startsWith("Bearer ")
                && oauth.accepts(exchange, credential.substring("Bearer ".length()));
            if (!bearer && !grant) {
                exchange.getResponseHeaders().set("WWW-Authenticate", oauth == null ? "Bearer" : oauth.challenge(exchange));
                exchange.sendResponseHeaders(401, -1);
                return;
            }
            if (!"POST".equals(exchange.getRequestMethod())) {
                exchange.getResponseHeaders().set("Allow", "POST");
                exchange.sendResponseHeaders(405, -1);
                return;
            }
            String version = headers.getFirst("MCP-Protocol-Version");
            if (version != null && !VERSIONS.contains(version)) {
                exchange.sendResponseHeaders(400, -1);
                return;
            }
            String contentType = Objects.toString(headers.getFirst("Content-Type"), "");
            if (!"application/json".equalsIgnoreCase(contentType.split(";", 2)[0].trim())) {
                exchange.sendResponseHeaders(415, -1);
                return;
            }
            byte[] request = exchange.getRequestBody().readNBytes(MAX_REQUEST_BYTES + 1);
            if (request.length > MAX_REQUEST_BYTES) {
                exchange.sendResponseHeaders(413, -1);
                return;
            }
            String response = dispatch.apply(new String(request, StandardCharsets.UTF_8));
            if (response == null) {
                exchange.sendResponseHeaders(202, -1);
                return;
            }
            byte[] body = response.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
        }
    }

    @Override public synchronized void close() {
        if (workers.isShutdown()) return;
        server.stop(0);
        workers.shutdownNow();
    }
}
