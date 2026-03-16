package cn.sleepybear.web;

import cn.sleepybear.config.AppConfig;
import cn.sleepybear.util.LogManager;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Embedded admin web server.
 * <p>
 * Security layers:
 * - Optional IP allowlist (CIDR)
 * - Basic Auth for /api/*
 * - Brute-force ban by IP (max failures -> ban duration)
 */
public final class WebServer {
    private static final Logger LOG = Logger.getLogger(WebServer.class.getName());

    private final AppConfig config;
    private final java.nio.file.Path configPath;
    private HttpServer server;

    private final Map<String, AuthState> authStates = new ConcurrentHashMap<>();

    public WebServer(AppConfig config, java.nio.file.Path configPath) {
        this.config = Objects.requireNonNull(config, "config");
        this.configPath = Objects.requireNonNull(configPath, "configPath");
    }

    public synchronized void start() throws IOException {
        if (server != null) return;

        InetSocketAddress addr = new InetSocketAddress(config.webConfig().bindAddress(), config.webConfig().port());
        HttpServer s = HttpServer.create(addr, 0);
        s.setExecutor(Executors.newCachedThreadPool());

        s.createContext("/", new RootHandler());
        s.createContext("/api/logs", new ApiLogsHandler());
        s.createContext("/api/health", new ApiHealthHandler());
        s.createContext("/api/config", new ApiConfigHandler());

        s.start();
        this.server = s;
    }

    public synchronized void stop(int delaySeconds) {
        HttpServer s = server;
        server = null;
        if (s != null) {
            s.stop(delaySeconds);
        }
    }

    private abstract class BaseHandler implements HttpHandler {
        @Override
        public final void handle(HttpExchange exchange) throws IOException {
            try {
                InetAddress remote = exchange.getRemoteAddress().getAddress();
                if (!config.webConfig().isIpAllowed(remote)) {
                    sendText(exchange, 403, "Forbidden: IP not in allowlist");
                    return;
                }

                if (requiresAuth(exchange) && !checkAuth(exchange, remote)) {
                    return;
                }

                doHandle(exchange);
            } catch (Exception e) {
                LOG.log(Level.SEVERE, "Web handler error", e);
                safeSend(exchange, 500, "Internal Server Error");
            } finally {
                exchange.close();
            }
        }

        protected boolean requiresAuth(HttpExchange exchange) {
            String path = exchange.getRequestURI().getPath();
            return path != null && path.startsWith("/api/");
        }

        protected abstract void doHandle(HttpExchange exchange) throws Exception;
    }

    private boolean checkAuth(HttpExchange exchange, InetAddress remote) throws IOException {
        String ip = remote == null ? "unknown" : remote.getHostAddress();
        AuthState state = authStates.computeIfAbsent(ip, k -> new AuthState());
        long now = System.currentTimeMillis();

        if (state.banUntilEpochMs > now) {
            sendText(exchange, 429, "Too Many Requests: temporarily banned");
            return false;
        }

        String auth = exchange.getRequestHeaders().getFirst("Authorization");
        if (auth == null || !auth.startsWith("Basic ")) {
            requestBasicAuth(exchange);
            return false;
        }

        String decoded;
        try {
            byte[] bytes = Base64.getDecoder().decode(auth.substring("Basic ".length()));
            decoded = new String(bytes, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException iae) {
            onAuthFailure(exchange, state);
            return false;
        }

        int idx = decoded.indexOf(':');
        String user = idx >= 0 ? decoded.substring(0, idx) : decoded;
        String pass = idx >= 0 ? decoded.substring(idx + 1) : "";

        boolean ok = Objects.equals(user, config.webConfig().adminUser())
                && Objects.equals(pass, config.webConfig().adminPassword());

        if (!ok) {
            onAuthFailure(exchange, state);
            return false;
        }

        // Success -> reset.
        state.failures = 0;
        state.lastFailureEpochMs = 0;
        return true;
    }

    private void onAuthFailure(HttpExchange exchange, AuthState state) throws IOException {
        long now = System.currentTimeMillis();
        state.failures++;
        state.lastFailureEpochMs = now;

        if (state.failures >= config.webConfig().maxFailures()) {
            long banMs = (long) config.webConfig().banMinutes() * 60_000L;
            state.banUntilEpochMs = now + banMs;
            state.failures = 0;
        }
        requestBasicAuth(exchange);
    }

    private void requestBasicAuth(HttpExchange exchange) throws IOException {
        Headers h = exchange.getResponseHeaders();
        h.set("WWW-Authenticate", "Basic realm=\"ssl-auto-renew\"");
        sendText(exchange, 401, "Unauthorized");
    }

    private final class RootHandler extends BaseHandler {
        @Override
        protected boolean requiresAuth(HttpExchange exchange) {
            return false;
        }

        @Override
        protected void doHandle(HttpExchange exchange) throws Exception {
            String path = exchange.getRequestURI().getPath();
            if (path == null || "/".equals(path) || "/index.html".equals(path)) {
                sendResource(exchange, 200, "text/html; charset=utf-8", "static/index.html");
                return;
            }
            sendText(exchange, 404, "Not Found");
        }
    }

    private final class ApiLogsHandler extends BaseHandler {
        @Override
        protected void doHandle(HttpExchange exchange) throws Exception {
            String text = LogManager.tailCurrentLog(100);
            sendText(exchange, 200, text);
        }
    }

    private final class ApiHealthHandler extends BaseHandler {
        @Override
        protected void doHandle(HttpExchange exchange) throws Exception {
            String body = "ok " + Instant.now();
            sendText(exchange, 200, body);
        }
    }

    private final class ApiConfigHandler extends BaseHandler {
        @Override
        protected void doHandle(HttpExchange exchange) throws Exception {
            String method = exchange.getRequestMethod();
            if ("GET".equalsIgnoreCase(method)) {
                handleGet(exchange);
            } else if ("POST".equalsIgnoreCase(method)) {
                handlePost(exchange);
            } else {
                sendText(exchange, 405, "Method Not Allowed");
            }
        }

        private void handleGet(HttpExchange exchange) throws IOException {
            byte[] data = java.nio.file.Files.readAllBytes(configPath);
            exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
            exchange.sendResponseHeaders(200, data.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(data);
            }
        }

        private void handlePost(HttpExchange exchange) throws IOException {
            byte[] body = exchange.getRequestBody().readAllBytes();
            String text = new String(body, StandardCharsets.UTF_8);
            if (text.isBlank()) {
                sendText(exchange, 400, "Empty body");
                return;
            }
            // Simple safety: create a backup before overwrite.
            java.nio.file.Path backup = configPath.resolveSibling(configPath.getFileName().toString() + ".bak");
            try {
                if (java.nio.file.Files.exists(configPath)) {
                    java.nio.file.Files.copy(configPath, backup, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
            } catch (Exception ignored) {
            }
            java.nio.file.Files.writeString(configPath, text, StandardCharsets.UTF_8);
            sendText(exchange, 200, "OK (restart service to apply new config)");
        }
    }

    private void sendResource(HttpExchange exchange, int code, String contentType, String resourcePath) throws IOException {
        InputStream in = WebServer.class.getClassLoader().getResourceAsStream(resourcePath);
        if (in == null) {
            sendText(exchange, 404, "Resource not found: " + resourcePath);
            return;
        }
        byte[] bytes;
        try {
            bytes = in.readAllBytes();
        } finally {
            try {
                in.close();
            } catch (Exception ignored) {
            }
        }
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.sendResponseHeaders(code, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    private void sendText(HttpExchange exchange, int code, String text) throws IOException {
        byte[] bytes = (text == null ? "" : text).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
        exchange.sendResponseHeaders(code, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    private void safeSend(HttpExchange exchange, int code, String text) {
        try {
            sendText(exchange, code, text);
        } catch (Exception ignored) {
        }
    }

    private static final class AuthState {
        volatile int failures;
        volatile long lastFailureEpochMs;
        volatile long banUntilEpochMs;
    }
}

