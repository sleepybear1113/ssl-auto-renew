package cn.sleepybear.config;

import cn.sleepybear.util.net.CidrBlock;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Properties;
import java.util.stream.Collectors;

/**
 * 配置管理器，负责加载 {@code .properties} 配置文件并生成强类型的配置模型。
 */
public final class ConfigManager {
    private ConfigManager() {
    }

    /**
     * 加载配置文件。
     *
     * @param propertiesPath 配置文件路径
     * @return 应用程序配置对象
     * @throws IOException 如果读取文件失败
     */
    public static AppConfig load(Path propertiesPath) throws IOException {
        Objects.requireNonNull(propertiesPath, "propertiesPath 不能为空");
        if (!Files.exists(propertiesPath)) {
            // 首次运行时自动生成模板配置，降低部署门槛。
            generateDefaultConfig(propertiesPath);
        }
        if (!Files.isRegularFile(propertiesPath) || !Files.isReadable(propertiesPath)) {
            throw new IllegalArgumentException("配置文件不可读: " + propertiesPath.toAbsolutePath());
        }

        Properties p = new Properties();
        try (java.io.Reader reader = Files.newBufferedReader(propertiesPath, StandardCharsets.UTF_8)) {
            p.load(reader);
        }

        long intervalSeconds = getLong(p, "app.scan.intervalSeconds", 3600L, 10L, 31_536_000L);
        int renewThresholdDays = (int) getLong(p, "app.renew.thresholdDays", 30, 1, 365);
        Path backupDir = Path.of(getString(p, "app.backup.dir", "backup")).toAbsolutePath().normalize();
        Path logsDir = Path.of(getString(p, "app.logs.dir", "logs")).toAbsolutePath().normalize();
        int retentionDays = (int) getLong(p, "app.log.retentionDays", 14, 1, 3650);
        String globalReload = getString(p, "app.reload.command", "").trim();

        WebConfig web = loadWebConfig(p);
        List<AccountConfig> accounts = loadAccounts(p);

        return new AppConfig(
                intervalSeconds,
                renewThresholdDays,
                backupDir,
                logsDir,
                retentionDays,
                globalReload.isBlank() ? null : globalReload,
                web,
                accounts
        );
    }

    /**
     * 生成默认配置模板。
     *
     * @param path 配置文件路径
     * @throws IOException 写入模板失败时抛出
     */
    private static void generateDefaultConfig(Path path) throws IOException {
        String defaultConfig = """
                #
                # ssl-auto-renew runtime config
                #
                # Note:
                # - This project is designed to run without Spring. It reads this properties file directly.
                # - Values here are examples. Do NOT commit real secrets.
                #

                #
                # Global settings
                #
                # 扫描间隔时间 (秒)
                app.scan.intervalSeconds=3600
                # 证书到期前多少天开始续期
                app.renew.thresholdDays=30
                # 备份目录
                app.backup.dir=backup
                # 日志目录
                app.logs.dir=logs
                # 日志保留天数
                app.log.retentionDays=14

                # 可选全局重载命令 (在每个账号重载命令之后执行)
                app.reload.command=

                #
                # Web admin
                #
                # 是否启用 Web 管理后台
                web.enabled=true
                # 绑定地址
                web.bind=0.0.0.0
                # 端口号
                web.port=17932

                # Web 管理后台账号密码，建议生产环境修改
                web.admin.user=admin
                web.admin.password=ssl123456

                # 允许访问的 IP 白名单 (CIDR 格式，逗号分隔，为空表示允许所有)
                # 例如: 127.0.0.1/32,192.168.1.0/24
                web.ip.allowlist=

                # 暴力破解保护
                web.auth.maxFailures=5
                web.auth.banMinutes=60

                # 管理后台界面主题: light / dark
                web.ui.theme=light
                # 运行日志默认自动刷新间隔（秒）: 1 / 5 / 10 / 30 / 60
                web.ui.logRefreshIntervalSeconds=30

                #
                # Accounts
                #
                # 支持多个账号，每个账号由一个名称标识
                # 使用 accounts=... 声明启用的账号名，逗号分隔
                accounts=
                """;
        Files.writeString(path, defaultConfig, StandardCharsets.UTF_8);
    }

    /**
     * 加载 Web 管理台相关配置。
     */
    private static WebConfig loadWebConfig(Properties p) {
        boolean enabled = getBoolean(p, "web.enabled", true);
        String bind = getString(p, "web.bind", "0.0.0.0").trim();
        int port = (int) getLong(p, "web.port", 8080, 1, 65535);

        String user = getString(p, "web.admin.user", "admin");
        String pass = getString(p, "web.admin.password", "ssl123456");

        List<CidrBlock> allowlist = parseCidrList(getString(p, "web.ip.allowlist", "").trim());
        int maxFailures = (int) getLong(p, "web.auth.maxFailures", 5, 1, 50);
        int banMinutes = (int) getLong(p, "web.auth.banMinutes", 60, 1, 1440 * 30);
        String uiTheme = parseUiTheme(getString(p, "web.ui.theme", "light"));
        int uiLogRefreshIntervalSeconds = parseUiLogRefreshIntervalSeconds(
                (int) getLong(p, "web.ui.logRefreshIntervalSeconds", 30, 1, 60)
        );

        return new WebConfig(enabled, bind, port, user, pass, allowlist, maxFailures, banMinutes, uiTheme, uiLogRefreshIntervalSeconds);
    }

    /**
     * 加载所有账号配置。
     */
    private static List<AccountConfig> loadAccounts(Properties p) {
        String accountsRaw = getString(p, "accounts", "").trim();
        if (accountsRaw.isBlank()) {
            return List.of();
        }
        List<String> names = Arrays.stream(accountsRaw.split(","))
                .map(String::trim)
                .filter(s -> !s.isBlank())
                .distinct()
                .toList();

        List<AccountConfig> out = new ArrayList<>();
        for (String name : names) {
            String prefix = "account." + name + ".";
            CloudProviderType provider = CloudProviderType.fromConfig(getString(p, prefix + "provider", ""));

            List<Path> scanPaths = parsePathList(getString(p, prefix + "scan.paths", ""));
            if (scanPaths.isEmpty()) {
                throw new IllegalArgumentException(prefix + "scan.paths 不能为空");
            }

            List<String> reloadCommands = parseReloadCommands(getString(p, prefix + "reload.commands", ""));

            AccountConfig.TencentConfig tencent = null;
            if (provider == CloudProviderType.TENCENT) {
                String secretId = getString(p, prefix + "tencent.secretId", "").trim();
                String secretKey = getString(p, prefix + "tencent.secretKey", "").trim();
                String region = getString(p, prefix + "tencent.region", "ap-guangzhou").trim();
                String dnspodDomain = getString(p, prefix + "tencent.dnspod.domain", "").trim();
                String dvAuthMethod = getString(p, prefix + "tencent.dvAuthMethod", "DNS").trim(); // DNS_AUTO / DNS / FILE
                String recordLine = getString(p, prefix + "tencent.recordLine", "默认").trim();
                int recordTtl = (int) getLong(p, prefix + "tencent.recordTtl", 600, 1, 604800);
                boolean deleteOldTxt = getBoolean(p, prefix + "tencent.deleteOldTxt", true);
                int apiSleepMs = (int) getLong(p, prefix + "tencent.api.sleepMs", 200, 0, 5000);
                int apiMaxRetries = (int) getLong(p, prefix + "tencent.api.maxRetries", 3, 0, 10);

                if (secretId.isBlank() || secretKey.isBlank()) {
                    throw new IllegalArgumentException("账号 [" + name + "] 缺少腾讯云 API 凭据 (SecretId/SecretKey)");
                }
                tencent = new AccountConfig.TencentConfig(
                        secretId,
                        secretKey,
                        region,
                        dnspodDomain.isBlank() ? null : dnspodDomain,
                        dvAuthMethod,
                        recordLine,
                        recordTtl,
                        deleteOldTxt,
                        apiSleepMs,
                        apiMaxRetries
                );
            }

            out.add(new AccountConfig(name, provider, scanPaths, reloadCommands, tencent));
        }
        return List.copyOf(out);
    }

    /**
     * 解析路径列表，当前约定使用分号分隔多个目录。
     */
    private static List<Path> parsePathList(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        // Windows 盘符本身包含冒号，因此仅使用分号作为分隔符最稳妥。
        return Arrays.stream(raw.split("[;]"))
                .map(String::trim)
                .filter(s -> !s.isBlank())
                .map(s -> Path.of(s).toAbsolutePath().normalize())
                .distinct()
                .collect(Collectors.toList());
    }

    /**
     * 解析账号级重载命令列表。
     */
    private static List<String> parseReloadCommands(String raw) {
        if (raw == null || raw.isBlank()) return List.of();
        // 使用 "||" 分隔多个重载命令。
        return Arrays.stream(raw.split("\\|\\|"))
                .map(String::trim)
                .filter(s -> !s.isBlank())
                .toList();
    }

    /**
     * 解析 CIDR 白名单列表。
     */
    private static List<CidrBlock> parseCidrList(String raw) {
        if (raw == null || raw.isBlank()) return List.of();
        return Arrays.stream(raw.split(","))
                .map(String::trim)
                .filter(s -> !s.isBlank())
                .map(CidrBlock::parse)
                .toList();
    }

    /**
     * 解析页面主题配置。
     */
    private static String parseUiTheme(String raw) {
        String theme = raw == null ? "light" : raw.trim().toLowerCase();
        if ("light".equals(theme) || "dark".equals(theme)) {
            return theme;
        }
        throw new IllegalArgumentException("配置项 [web.ui.theme] 仅支持 light 或 dark: " + raw);
    }

    /**
     * 校验日志页面自动刷新间隔。
     */
    private static int parseUiLogRefreshIntervalSeconds(int value) {
        if (value == 1 || value == 5 || value == 10 || value == 30 || value == 60) {
            return value;
        }
        throw new IllegalArgumentException("配置项 [web.ui.logRefreshIntervalSeconds] 仅支持 1/5/10/30/60 秒: " + value);
    }

    /**
     * 读取字符串配置项。
     */
    private static String getString(Properties p, String key, String def) {
        Objects.requireNonNull(p, "p 不能为空");
        Objects.requireNonNull(key, "key 不能为空");
        String v = p.getProperty(key);
        if (v == null) return def;
        return v;
    }

    /**
     * 读取布尔配置项，支持常见宽松表示。
     */
    private static boolean getBoolean(Properties p, String key, boolean def) {
        String v = getString(p, key, Boolean.toString(def)).trim().toLowerCase();
        if ("true".equals(v) || "1".equals(v) || "yes".equals(v) || "y".equals(v) || "on".equals(v)) {
            return true;
        }
        if ("false".equals(v) || "0".equals(v) || "no".equals(v) || "n".equals(v) || "off".equals(v)) {
            return false;
        }
        throw new IllegalArgumentException("配置项 [" + key + "] 的布尔值格式错误: " + v);
    }

    /**
     * 读取长整型配置项并进行区间校验。
     */
    private static long getLong(Properties p, String key, long def, long min, long max) {
        String v = getString(p, key, Long.toString(def)).trim();
        try {
            long x = Long.parseLong(v);
            if (x < min || x > max) {
                throw new IllegalArgumentException("配置项 [" + key + "] 的数值超出范围: " + x + " (预期范围: " + min + ".." + max + ")");
            }
            return x;
        } catch (NumberFormatException nfe) {
            throw new IllegalArgumentException("配置项 [" + key + "] 的数值格式错误: " + v, nfe);
        }
    }
}

