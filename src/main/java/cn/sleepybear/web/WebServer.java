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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 嵌入式管理 Web 服务器。
 * <p>
 * 安全层：
 * - 可选的 IP 白名单 (CIDR)
 * - /api/* 接口的 Basic 认证
 * - 基于 IP 的防暴力破解锁定（累计失败 -> 锁定时长）
 */
public final class WebServer {
    private static final Logger LOG = Logger.getLogger(WebServer.class.getName());

    private final AppConfig config;
    private final java.nio.file.Path configPath;
    private HttpServer server;

    private final Map<String, AuthState> authStates = new ConcurrentHashMap<>();

    public WebServer(AppConfig config, java.nio.file.Path configPath) {
        this.config = Objects.requireNonNull(config, "config 不能为空");
        this.configPath = Objects.requireNonNull(configPath, "configPath 不能为空");
    }

    /**
     * 启动 Web 服务器。
     */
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
        LOG.info("Web 服务器已在 " + addr + " 启动");
    }

    /**
     * 停止 Web 服务器。
     */
    public synchronized void stop(int delaySeconds) {
        HttpServer s = server;
        server = null;
        if (s != null) {
            LOG.info("正在停止 Web 服务器...");
            s.stop(delaySeconds);
        }
    }

    private abstract class BaseHandler implements HttpHandler {
        @Override
        public final void handle(HttpExchange exchange) {
            try {
                InetAddress remote = exchange.getRemoteAddress().getAddress();
                if (!config.webConfig().isIpAllowed(remote)) {
                    LOG.warning("拒绝非法 IP 访问: " + remote);
                    sendText(exchange, 403, "禁止访问: IP 不在白名单中");
                    return;
                }

                if (requiresAuth(exchange) && !checkAuth(exchange, remote)) {
                    return;
                }

                doHandle(exchange);
            } catch (Exception e) {
                LOG.log(Level.SEVERE, "Web 请求处理出错", e);
                safeSend(exchange, 500, "内部服务器错误");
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
            sendText(exchange, 429, "请求过多: 该 IP 暂时被锁定");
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
            LOG.warning("收到非法的 Basic Auth 编码: " + ip);
            onAuthFailure(exchange, state);
            return false;
        }

        int idx = decoded.indexOf(':');
        String user = idx >= 0 ? decoded.substring(0, idx) : decoded;
        String pass = idx >= 0 ? decoded.substring(idx + 1) : "";

        boolean ok = Objects.equals(user, config.webConfig().adminUser())
                && Objects.equals(pass, config.webConfig().adminPassword());

        if (!ok) {
            LOG.warning("登录失败: IP=" + ip + ", 用户名=" + user);
            onAuthFailure(exchange, state);
            return false;
        }

        // 验证成功 -> 重置失败计数。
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
            LOG.warning("IP 已被锁定: " + (config.webConfig().banMinutes()) + " 分钟");
        }
        requestBasicAuth(exchange);
    }

    private void requestBasicAuth(HttpExchange exchange) throws IOException {
        Headers h = exchange.getResponseHeaders();
        h.set("WWW-Authenticate", "Basic realm=\"ssl-auto-renew\"");
        sendText(exchange, 401, "未授权访问");
    }

    private final class RootHandler extends BaseHandler {
        @Override
        protected boolean requiresAuth(HttpExchange exchange) {
            return false;
        }

        @Override
        protected void doHandle(HttpExchange exchange) throws Exception {
            String path = exchange.getRequestURI().getPath();
            if (path == null || "/".equals(path)) path = "/index.html";
            if (path.startsWith("/")) path = path.substring(1);

            String contentType;
            if (path.endsWith(".html")) contentType = "text/html; charset=UTF-8";
            else if (path.endsWith(".js")) contentType = "application/javascript; charset=UTF-8";
            else if (path.endsWith(".css")) contentType = "text/css; charset=UTF-8";
            else contentType = "application/octet-stream";

            sendResource(exchange, 200, contentType, "static/" + path);
        }
    }

    private final class ApiLogsHandler extends BaseHandler {
        @Override
        protected void doHandle(HttpExchange exchange) throws Exception {
            String path = exchange.getRequestURI().getPath();
            if ("/api/logs/list".equals(path)) {
                java.util.List<java.nio.file.Path> files = LogManager.listLogFiles(config.logsDir());
                java.util.List<String> fileNames = files.stream()
                        .map(p -> p.getFileName().toString())
                        .toList();
                sendJson(exchange, 200, fileNames);
            } else if ("/api/logs/view".equals(path)) {
                Map<String, String> query = parseQuery(exchange.getRequestURI().getQuery());
                String fileName = query.get("file");
                if (fileName == null || fileName.isBlank()) {
                    sendText(exchange, 400, "Missing 'file' parameter");
                    return;
                }
                java.nio.file.Path logFile = config.logsDir().resolve(fileName).toAbsolutePath().normalize();
                if (!logFile.startsWith(config.logsDir().toAbsolutePath())) {
                    sendText(exchange, 403, "Forbidden");
                    return;
                }
                if (!java.nio.file.Files.exists(logFile)) {
                    sendText(exchange, 404, "Log file not found");
                    return;
                }
                // 返回最后 500 行，避免文件过大。
                String text = LogManager.tailLines(logFile, 500);
                sendText(exchange, 200, text);
            } else {
                // 默认行为：返回当前日志。
                String text = LogManager.tailCurrentLog(100);
                sendText(exchange, 200, text);
            }
        }

        private Map<String, String> parseQuery(String query) {
            Map<String, String> params = new java.util.HashMap<>();
            if (query == null || query.isBlank()) return params;
            for (String param : query.split("&")) {
                String[] entry = param.split("=");
                if (entry.length > 1) {
                    params.put(entry[0], entry[1]);
                } else if (entry.length == 1) {
                    params.put(entry[0], "");
                }
            }
            return params;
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
                sendText(exchange, 405, "不支持的请求方法");
            }
        }

        private void handleGet(HttpExchange exchange) throws IOException {
            String text = java.nio.file.Files.readString(configPath, StandardCharsets.UTF_8);
            sendText(exchange, 200, text);
        }

        private void handlePost(HttpExchange exchange) throws IOException {
            byte[] bodyBytes = exchange.getRequestBody().readAllBytes();
            String text = new String(bodyBytes, StandardCharsets.UTF_8);
            if (text.isBlank()) {
                sendText(exchange, 400, "Config content cannot be empty");
                return;
            }

            // 在覆盖前先创建一个备份。
            java.nio.file.Path backup = configPath.resolveSibling(configPath.getFileName().toString() + ".bak");
            try {
                if (java.nio.file.Files.exists(configPath)) {
                    java.nio.file.Files.copy(configPath, backup, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
            } catch (Exception ignored) {
            }
            java.nio.file.Files.writeString(configPath, text, StandardCharsets.UTF_8);
            LOG.info("配置文件已更新，备份已保存至: " + backup);
            sendText(exchange, 200, "保存成功 (请重启服务以使新配置生效)");
        }
    }

    private void sendJson(HttpExchange exchange, int code, Object obj) throws IOException {
        String json = cn.sleepybear.util.json.Json.stringify(obj);
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
        exchange.sendResponseHeaders(code, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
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
        exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=UTF-8");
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

