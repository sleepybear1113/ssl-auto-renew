package cn.sleepybear.web;

import cn.sleepybear.config.AccountConfig;
import cn.sleepybear.config.AppConfig;
import cn.sleepybear.config.CertificateToggleStore;
import cn.sleepybear.config.ConfigManager;
import cn.sleepybear.scanner.CertLocalInfo;
import cn.sleepybear.scanner.CertScanner;
import cn.sleepybear.util.LogManager;
import cn.sleepybear.util.LoginAuditLogger;
import cn.sleepybear.util.json.Json;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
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
    private final Path configPath;
    private final CertificateToggleStore toggleStore;
    private HttpServer server;

    private final Map<String, AuthState> authStates = new ConcurrentHashMap<>();

    /**
     * 创建管理后台 Web 服务。
     *
     * @param config      应用配置
     * @param configPath  配置文件路径
     * @param toggleStore 证书续期开关存储
     */
    public WebServer(AppConfig config, Path configPath, CertificateToggleStore toggleStore) {
        this.config = Objects.requireNonNull(config, "config 不能为空");
        this.configPath = Objects.requireNonNull(configPath, "configPath 不能为空");
        this.toggleStore = Objects.requireNonNull(toggleStore, "toggleStore 不能为空");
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
        s.createContext("/api/certs", new ApiCertificatesHandler());
        s.createContext("/api/login-audit", new ApiLoginAuditHandler());

        s.start();
        this.server = s;
        LOG.info("Web 服务器已在 " + addr + " 启动");
    }

    /**
     * 停止 Web 服务器。
     */
    //noinspection unused
    public synchronized void stop(int delaySeconds) {
        HttpServer s = server;
        server = null;
        if (s != null) {
            LOG.info("正在停止 Web 服务器...");
            s.stop(delaySeconds);
        }
    }

    /**
     * 统一的请求处理基类，负责 IP 白名单和认证拦截。
     */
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
                    // 认证失败时响应已在 checkAuth 中写回，此处直接结束请求。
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

        /**
         * 判断当前请求是否需要 Basic 认证。
         */
        protected boolean requiresAuth(HttpExchange exchange) {
            String path = exchange.getRequestURI().getPath();
            return path != null && path.startsWith("/api/");
        }

        /**
         * 子类的实际请求处理逻辑。
         */
        protected abstract void doHandle(HttpExchange exchange) throws Exception;
    }

    /**
     * 校验 Basic 认证并执行基于 IP 的失败锁定策略。
     */
    private boolean checkAuth(HttpExchange exchange, InetAddress remote) throws IOException {
        String ip = remote == null ? "unknown" : remote.getHostAddress();
        String path = exchange.getRequestURI() == null ? "-" : exchange.getRequestURI().getPath();
        String userAgent = exchange.getRequestHeaders().getFirst("User-Agent");
        AuthState state = authStates.computeIfAbsent(ip, ignored -> new AuthState());
        long now = System.currentTimeMillis();

        AuthStateSnapshot snapshot = state.snapshot();
        if (snapshot.banUntilEpochMs() > now) {
            LoginAuditLogger.log(config.logsDir(), "LOGIN_BANNED", ip, snapshot.lastUser(), path,
                    "IP temporarily locked until epochMs=" + snapshot.banUntilEpochMs(), userAgent);
            sendText(exchange, 429, "请求过多: 该 IP 暂时被锁定");
            return false;
        }

        String auth = exchange.getRequestHeaders().getFirst("Authorization");
        if (auth == null || !auth.startsWith("Basic ")) {
            LoginAuditLogger.log(config.logsDir(), "LOGIN_MISSING_AUTH", ip, "-", path,
                    "Authorization header missing", userAgent);
            requestBasicAuth(exchange);
            return false;
        }

        String decoded;
        try {
            byte[] bytes = Base64.getDecoder().decode(auth.substring("Basic ".length()));
            decoded = new String(bytes, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException iae) {
            LOG.warning("收到非法的 Basic Auth 编码: " + ip);
            onAuthFailure(exchange, state, ip, "-", path, userAgent, "invalid basic auth encoding");
            return false;
        }

        int idx = decoded.indexOf(':');
        String user = idx >= 0 ? decoded.substring(0, idx) : decoded;
        String pass = idx >= 0 ? decoded.substring(idx + 1) : "";
        state.rememberUser(user);

        boolean ok = Objects.equals(user, config.webConfig().adminUser())
                && Objects.equals(pass, config.webConfig().adminPassword());

        if (!ok) {
            LOG.warning("登录失败: IP=" + ip + ", 用户名=" + user);
            onAuthFailure(exchange, state, ip, user, path, userAgent, "invalid username or password");
            return false;
        }

        state.resetAfterSuccess();
        LoginAuditLogger.log(config.logsDir(), "LOGIN_SUCCESS", ip, user, path, "authenticated", userAgent);
        return true;
    }

    /**
     * 记录认证失败状态，并在达到阈值时锁定来源 IP。
     */
    private void onAuthFailure(HttpExchange exchange, AuthState state, String ip, String user,
                               String path, String userAgent, String detail) throws IOException {
        long now = System.currentTimeMillis();
        AuthFailureResult failureResult = state.recordFailure(
                now,
                user,
                config.webConfig().maxFailures(),
                config.webConfig().banMinutes(),
                detail
        );

        if (failureResult.locked()) {
            LOG.warning("IP 已被锁定: " + config.webConfig().banMinutes() + " 分钟");
            LoginAuditLogger.log(config.logsDir(), "LOGIN_LOCKED", ip, user, path, failureResult.detail(), userAgent);
        } else {
            LoginAuditLogger.log(config.logsDir(), "LOGIN_FAILURE", ip, user, path, failureResult.detail(), userAgent);
        }
        requestBasicAuth(exchange);
    }

    /**
     * 返回标准的 Basic 认证挑战响应。
     */
    private void requestBasicAuth(HttpExchange exchange) throws IOException {
        Headers h = exchange.getResponseHeaders();
        h.set("WWW-Authenticate", "Basic realm=\"ssl-auto-renew\"");
        sendText(exchange, 401, "未授权访问");
    }

    /**
     * 静态资源处理器。
     */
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

    /**
     * 运行日志查询接口。
     */
    private final class ApiLogsHandler extends BaseHandler {
        @Override
        protected void doHandle(HttpExchange exchange) throws Exception {
            String path = exchange.getRequestURI().getPath();
            if ("/api/logs/list".equals(path)) {
                List<Path> files = LogManager.listLogFiles(config.logsDir());
                List<String> fileNames = files.stream()
                        .map(p -> p.getFileName().toString())
                        .toList();
                sendJson(exchange, 200, fileNames);
                return;
            }
            if ("/api/logs/view".equals(path)) {
                Map<String, String> query = parseQuery(exchange.getRequestURI().getQuery());
                String fileName = query.get("file");
                if (fileName == null || fileName.isBlank()) {
                    sendText(exchange, 400, "Missing 'file' parameter");
                    return;
                }
                Path logsDir = config.logsDir().toAbsolutePath().normalize();
                Path logFile = logsDir.resolve(fileName).normalize();
                if (!logFile.startsWith(logsDir)) {
                    // 防止通过 ../../ 等路径穿越读取任意文件。
                    sendText(exchange, 403, "Forbidden");
                    return;
                }
                if (!java.nio.file.Files.exists(logFile)) {
                    sendText(exchange, 404, "Log file not found");
                    return;
                }
                sendText(exchange, 200, LogManager.tailLines(logFile, 500));
                return;
            }
            sendText(exchange, 200, LogManager.tailCurrentLog(100));
        }
    }

    /**
     * 健康检查接口。
     */
    private final class ApiHealthHandler extends BaseHandler {
        @Override
        protected void doHandle(HttpExchange exchange) throws Exception {
            String body = "ok " + Instant.now();
            sendText(exchange, 200, body);
        }
    }

    /**
     * 配置文件读取与保存接口。
     */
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

        /**
         * 返回当前配置文件原文，便于源码编辑模式直接展示。
         */
        private void handleGet(HttpExchange exchange) throws IOException {
            String text = java.nio.file.Files.readString(configPath, StandardCharsets.UTF_8);
            sendText(exchange, 200, text);
        }

        /**
         * 保存前端提交的新配置文本。
         */
        private void handlePost(HttpExchange exchange) throws IOException {
            String text = readRequestText(exchange);
            if (text.isBlank()) {
                sendText(exchange, 400, "Config content cannot be empty");
                return;
            }

            // 先备份旧配置，避免用户误操作后无法回滚。
            Path backup = configPath.resolveSibling(configPath.getFileName().toString() + ".bak");
            try {
                if (java.nio.file.Files.exists(configPath)) {
                    java.nio.file.Files.copy(configPath, backup, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
            } catch (Exception ignored) {
            }
            java.nio.file.Files.writeString(configPath, text, StandardCharsets.UTF_8);
            toggleStore.reload();
            LOG.info("配置文件已更新，备份已保存至: " + backup);
            sendText(exchange, 200, "保存成功 (大部分配置请重启服务生效；证书续期开关会立即生效)");
        }
    }

    /**
     * 本地证书列表与续期开关接口。
     */
    private final class ApiCertificatesHandler extends BaseHandler {
        @Override
        protected void doHandle(HttpExchange exchange) throws Exception {
            String path = exchange.getRequestURI().getPath();
            String method = exchange.getRequestMethod();
            if ("/api/certs".equals(path) && "GET".equalsIgnoreCase(method)) {
                sendJson(exchange, 200, buildCertificatePayload());
                return;
            }
            if ("/api/certs/toggle".equals(path) && "POST".equalsIgnoreCase(method)) {
                handleToggle(exchange);
                return;
            }
            sendText(exchange, 404, "Not Found");
        }

        /**
         * 更新一个或多个证书的自动续期开关。
         */
        private void handleToggle(HttpExchange exchange) throws IOException {
            Map<String, Object> body;
            try {
                body = Json.parseObject(readRequestText(exchange));
            } catch (Exception e) {
                sendText(exchange, 400, "请求体必须是有效 JSON");
                return;
            }

            String accountName = asString(body.get("accountName"));
            String certPathRaw = asString(body.get("certPath"));
            List<String> certPaths = asStringList(body.get("certPaths"));
            Boolean enabled = asBoolean(body.get("enabled"));
            if (accountName == null || accountName.isBlank() || enabled == null
                    || ((certPathRaw == null || certPathRaw.isBlank()) && certPaths.isEmpty())) {
                sendText(exchange, 400, "缺少 accountName / certPath(s) / enabled 参数");
                return;
            }

            List<Path> normalizedPaths = new ArrayList<>();
            if (!certPaths.isEmpty()) {
                for (String raw : certPaths) {
                    try {
                        normalizedPaths.add(Path.of(raw).toAbsolutePath().normalize());
                    } catch (Exception e) {
                        sendText(exchange, 400, "非法证书路径: " + raw);
                        return;
                    }
                }
            } else {
                try {
                    normalizedPaths.add(Path.of(certPathRaw).toAbsolutePath().normalize());
                } catch (Exception e) {
                    sendText(exchange, 400, "非法证书路径: " + certPathRaw);
                    return;
                }
            }

            // 统一写入标准化后的绝对路径，保证开关键与扫描结果稳定对应。
            for (Path certPath : normalizedPaths) {
                toggleStore.setEnabled(accountName, certPath, enabled);
            }
            Map<String, Object> resp = new LinkedHashMap<>();
            resp.put("ok", true);
            resp.put("accountName", accountName);
            resp.put("certPaths", normalizedPaths.stream().map(Path::toString).toList());
            resp.put("enabled", enabled);
            resp.put("toggleIds", normalizedPaths.stream().map(path -> toggleStore.toggleId(accountName, path)).toList());
            sendJson(exchange, 200, resp);
        }
    }

    /**
     * 登录审计日志接口。
     */
    private final class ApiLoginAuditHandler extends BaseHandler {
        @Override
        protected void doHandle(HttpExchange exchange) throws Exception {
            if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendText(exchange, 405, "不支持的请求方法");
                return;
            }
            sendText(exchange, 200, LoginAuditLogger.tail(config.logsDir(), 1000));
        }
    }

    /**
     * 构建证书概览接口返回体。
     */
    private Map<String, Object> buildCertificatePayload() {
        AppConfig effectiveConfig = loadEffectiveConfig();
        Instant now = Instant.now();
        List<Map<String, Object>> items = new ArrayList<>();
        List<Map<String, Object>> accounts = new ArrayList<>();
        List<Map<String, Object>> errors = new ArrayList<>();
        int enabledCount = 0;
        int disabledCount = 0;
        int expiredCount = 0;
        int expiringCount = 0;

        CertScanner scanner = new CertScanner();
        for (AccountConfig account : effectiveConfig.accounts()) {
            int accountTotal = 0;
            int accountEnabled = 0;
            int accountDisabled = 0;
            int accountExpired = 0;
            int accountExpiring = 0;
            try {
                List<CertLocalInfo> locals = new ArrayList<>(scanner.scan(account));
                // 对同一私钥/域名/有效期的多份证书文件进行聚合，避免界面重复展示。
                List<GroupedCertificateInfo> groupedInfos = groupCertificates(account.name(), locals);
                groupedInfos.sort(Comparator
                        .comparing((GroupedCertificateInfo info) -> ChronoUnit.DAYS.between(now, info.notAfter()))
                        .thenComparing(GroupedCertificateInfo::primaryDomain)
                        .thenComparing(info -> info.keyPath().toString()));
                for (GroupedCertificateInfo info : groupedInfos) {
                    long daysLeft = ChronoUnit.DAYS.between(now, info.notAfter());
                    boolean enabled = info.certPaths().stream().allMatch(path -> toggleStore.isEnabled(account.name(), path));
                    boolean expired = daysLeft < 0;
                    boolean expiringSoon = daysLeft <= effectiveConfig.renewThresholdDays();

                    accountTotal++;
                    if (enabled) accountEnabled++; else accountDisabled++;
                    if (expired) accountExpired++;
                    if (expiringSoon) accountExpiring++;

                    if (enabled) enabledCount++; else disabledCount++;
                    if (expired) expiredCount++;
                    if (expiringSoon) expiringCount++;

                    items.add(toCertificateItem(account.name(), info, now, enabled, expired, expiringSoon));
                }
            } catch (Exception e) {
                LOG.log(Level.WARNING, "读取账号本地证书状态失败: " + account.name(), e);
                Map<String, Object> error = new LinkedHashMap<>();
                error.put("accountName", account.name());
                error.put("message", e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
                errors.add(error);
            }
            Map<String, Object> summary = new LinkedHashMap<>();
            summary.put("accountName", account.name());
            summary.put("total", accountTotal);
            summary.put("enabled", accountEnabled);
            summary.put("disabled", accountDisabled);
            summary.put("expired", accountExpired);
            summary.put("expiring", accountExpiring);
            accounts.add(summary);
        }

        items.sort(Comparator
                .comparing((Map<String, Object> item) -> ((Number) item.get("daysLeft")).longValue())
                .thenComparing(item -> String.valueOf(item.get("accountName")))
                .thenComparing(item -> String.valueOf(item.get("fileName"))));

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("scannedAt", now.toString());
        payload.put("thresholdDays", effectiveConfig.renewThresholdDays());
        payload.put("total", items.size());
        payload.put("enabled", enabledCount);
        payload.put("disabled", disabledCount);
        payload.put("expired", expiredCount);
        payload.put("expiring", expiringCount);
        payload.put("accounts", accounts);
        payload.put("errors", errors);
        payload.put("items", items);
        return payload;
    }

    /**
     * 将聚合后的证书信息转换为前端展示项。
     */
    private Map<String, Object> toCertificateItem(String accountName, GroupedCertificateInfo info, Instant now,
                                                  boolean enabled, boolean expired, boolean expiringSoon) {
        long daysLeft = ChronoUnit.DAYS.between(now, info.notAfter());
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("toggleId", toggleStore.toggleId(accountName, info.primaryCertPath()));
        item.put("toggleIds", info.certPaths().stream().map(path -> toggleStore.toggleId(accountName, path)).toList());
        item.put("accountName", accountName);
        item.put("fileName", info.fileNames().isEmpty() ? info.primaryCertPath().getFileName().toString() : info.fileNames().getFirst());
        item.put("fileNames", info.fileNames());
        item.put("primaryDomain", info.primaryDomain());
        item.put("commonName", info.commonName());
        item.put("subjectAlternativeNames", info.subjectAlternativeNames());
        item.put("subjectDn", info.subjectDn());
        item.put("issuerDn", info.issuerDn());
        item.put("notBefore", info.notBefore().toString());
        item.put("notAfter", info.notAfter().toString());
        item.put("daysLeft", daysLeft);
        item.put("expired", expired);
        item.put("expiringSoon", expiringSoon);
        item.put("enabled", enabled);
        item.put("certPath", info.primaryCertPath().toString());
        item.put("certPaths", info.certPaths().stream().map(Path::toString).toList());
        item.put("keyPath", info.keyPath().toString());
        return item;
    }

    /**
     * 重新加载最新配置；若失败则回退到启动时配置。
     */
    private AppConfig loadEffectiveConfig() {
        try {
            return ConfigManager.load(configPath);
        } catch (Exception e) {
            LOG.log(Level.WARNING, "重新加载配置失败，回退到启动时配置", e);
            return config;
        }
    }

    /**
     * 对扫描结果按业务维度聚合，减少同一证书多文件副本造成的重复展示。
     */
    private List<GroupedCertificateInfo> groupCertificates(String accountName, List<CertLocalInfo> locals) {
        Map<String, GroupedCertificateBuilder> grouped = new LinkedHashMap<>();
        for (CertLocalInfo info : locals) {
            String key = accountName + "|" + info.keyPath() + "|" + info.primaryDomain() + "|" + info.notAfter();
            grouped.computeIfAbsent(key, ignored -> new GroupedCertificateBuilder(accountName, info)).add(info);
        }
        return new ArrayList<>(grouped.values().stream().map(GroupedCertificateBuilder::build).toList());
    }

    /**
     * 读取请求体文本。
     */
    private String readRequestText(HttpExchange exchange) throws IOException {
        byte[] bodyBytes = exchange.getRequestBody().readAllBytes();
        return new String(bodyBytes, StandardCharsets.UTF_8);
    }

    /**
     * 解析 URL 查询参数。
     */
    private Map<String, String> parseQuery(String query) {
        Map<String, String> params = new java.util.HashMap<>();
        if (query == null || query.isBlank()) return params;
        for (String param : query.split("&")) {
            if (param.isEmpty()) continue;
            String[] entry = param.split("=", 2);
            String key = urlDecode(entry[0]);
            String value = entry.length > 1 ? urlDecode(entry[1]) : "";
            params.put(key, value);
        }
        return params;
    }

    /**
     * 对 URL 参数做 UTF-8 解码。
     */
    private String urlDecode(String value) {
        return URLDecoder.decode(value == null ? "" : value, StandardCharsets.UTF_8);
    }

    /**
     * 宽松地将对象转换为字符串。
     */
    private static String asString(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    /**
     * 宽松地将对象转换为布尔值。
     */
    private static Boolean asBoolean(Object value) {
        if (value instanceof Boolean b) return b;
        if (value instanceof String s) {
            String normalized = s.trim().toLowerCase();
            if ("true".equals(normalized) || "1".equals(normalized) || "yes".equals(normalized) || "on".equals(normalized)) {
                return true;
            }
            if ("false".equals(normalized) || "0".equals(normalized) || "no".equals(normalized) || "off".equals(normalized)) {
                return false;
            }
        }
        return null;
    }

    /**
     * 将对象转换为字符串列表。
     */
    private static List<String> asStringList(Object value) {
        if (!(value instanceof List<?> list)) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (Object item : list) {
            if (item == null) continue;
            String str = String.valueOf(item).trim();
            if (!str.isEmpty()) out.add(str);
        }
        return out;
    }

    /**
     * 返回 JSON 响应。
     */
    @SuppressWarnings("SameParameterValue")
    private void sendJson(HttpExchange exchange, int code, Object obj) throws IOException {
        String json = Json.stringify(obj);
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
        exchange.sendResponseHeaders(code, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    /**
     * 从类路径返回静态资源内容。
     */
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

    /**
     * 返回纯文本响应。
     */
    @SuppressWarnings("SameParameterValue")
    private void sendText(HttpExchange exchange, int code, String text) throws IOException {
        byte[] bytes = (text == null ? "" : text).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=UTF-8");
        exchange.sendResponseHeaders(code, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    /**
     * 安全地发送错误响应，适用于异常兜底场景。
     */
    @SuppressWarnings("SameParameterValue")
    private void safeSend(HttpExchange exchange, int code, String text) {
        try {
            sendText(exchange, code, text);
        } catch (Exception ignored) {
        }
    }

    /**
     * 记录单个来源 IP 的认证失败状态。
     */
    private static final class AuthState {
        private int failures;
        private long banUntilEpochMs;
        private String lastUser = "-";

        private synchronized AuthStateSnapshot snapshot() {
            return new AuthStateSnapshot(banUntilEpochMs, lastUser);
        }

        private synchronized void rememberUser(String user) {
            lastUser = user;
        }

        private synchronized void resetAfterSuccess() {
            failures = 0;
            banUntilEpochMs = 0;
        }

        private synchronized AuthFailureResult recordFailure(
                long now,
                String user,
                int maxFailures,
                int banMinutes,
                String detail
        ) {
            failures++;
            lastUser = user;

            if (failures >= maxFailures) {
                long banMs = (long) banMinutes * 60_000L;
                banUntilEpochMs = now + banMs;
                failures = 0;
                return new AuthFailureResult(true, detail + "; locked for " + banMinutes + " minutes");
            }
            return new AuthFailureResult(false, detail);
        }
    }

    /**
     * 认证状态快照，仅暴露当前决策所需字段。
     */
    private record AuthStateSnapshot(long banUntilEpochMs, String lastUser) {
    }

    /**
     * 认证失败处理结果。
     */
    private record AuthFailureResult(boolean locked, String detail) {
    }

    /**
     * 聚合后的证书展示信息。
     */
    private record GroupedCertificateInfo(String accountName, String primaryDomain, String commonName,
                                          List<String> subjectAlternativeNames, String subjectDn, String issuerDn,
                                          Instant notBefore, Instant notAfter, Path keyPath,
                                          List<Path> certPaths, List<String> fileNames) {
        /**
         * 返回主证书路径，作为切换开关的主键展示值。
         */
        private Path primaryCertPath() {
            return certPaths.getFirst();
        }
    }

    /**
     * 用于累积同组证书信息的构建器。
     */
    private static final class GroupedCertificateBuilder {
        private final String accountName;
        private final String primaryDomain;
        private final String commonName;
        private final String subjectDn;
        private final String issuerDn;
        private final Instant notBefore;
        private final Instant notAfter;
        private final Path keyPath;
        private final Set<String> subjectAlternativeNames = new HashSet<>();
        private final List<Path> certPaths = new ArrayList<>();
        private final List<String> fileNames = new ArrayList<>();

        /**
         * 基于首个证书条目初始化聚合器。
         */
        private GroupedCertificateBuilder(String accountName, CertLocalInfo seed) {
            this.accountName = accountName;
            this.primaryDomain = seed.primaryDomain();
            this.commonName = seed.commonName();
            this.subjectDn = seed.subjectDn();
            this.issuerDn = seed.issuerDn();
            this.notBefore = seed.notBefore();
            this.notAfter = seed.notAfter();
            this.keyPath = seed.keyPath();
            add(seed);
        }

        /**
         * 累积新的证书文件副本信息。
         */
        private void add(CertLocalInfo info) {
            if (!certPaths.contains(info.certPath())) {
                certPaths.add(info.certPath());
                fileNames.add(info.fileName());
            }
            subjectAlternativeNames.addAll(info.subjectAlternativeNames());
        }

        /**
         * 构建最终的只读聚合结果。
         */
        private GroupedCertificateInfo build() {
            certPaths.sort(Comparator.comparing(Path::toString));
            fileNames.sort(String::compareToIgnoreCase);
            List<String> sans = new ArrayList<>(subjectAlternativeNames);
            sans.sort(String::compareToIgnoreCase);
            return new GroupedCertificateInfo(
                    accountName,
                    primaryDomain,
                    commonName,
                    sans,
                    subjectDn,
                    issuerDn,
                    notBefore,
                    notAfter,
                    keyPath,
                    List.copyOf(certPaths),
                    List.copyOf(fileNames)
            );
        }
    }
}

