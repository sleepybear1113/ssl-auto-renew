package cn.sleepybear.config;

import cn.sleepybear.util.net.CidrBlock;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Properties;
import java.util.stream.Collectors;

/**
 * Loads {@code .properties} file and produces strongly typed config models.
 * <p>
 * Design goals:
 * - Accept reasonable defaults for teaching/demo usage
 * - Fail fast for dangerous misconfiguration (e.g. missing secrets for enabled accounts)
 * - Keep provider-specific config grouped per provider
 */
public final class ConfigManager {
    private ConfigManager() {
    }

    public static AppConfig load(Path propertiesPath) throws IOException {
        Objects.requireNonNull(propertiesPath, "propertiesPath");
        if (!Files.exists(propertiesPath)) {
            throw new IllegalArgumentException("Config file not found: " + propertiesPath.toAbsolutePath());
        }
        if (!Files.isRegularFile(propertiesPath) || !Files.isReadable(propertiesPath)) {
            throw new IllegalArgumentException("Config file not readable: " + propertiesPath.toAbsolutePath());
        }

        Properties p = new Properties();
        try (InputStream in = new BufferedInputStream(Files.newInputStream(propertiesPath))) {
            p.load(in);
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

    private static WebConfig loadWebConfig(Properties p) {
        boolean enabled = getBoolean(p, "web.enabled", true);
        String bind = getString(p, "web.bind", "0.0.0.0").trim();
        int port = (int) getLong(p, "web.port", 8080, 1, 65535);

        // Teach.md suggests defaulting credentials if absent. Keep that default, but web UI will warn.
        String user = getString(p, "web.admin.user", "admin");
        String pass = getString(p, "web.admin.password", "ssl123456");

        List<CidrBlock> allowlist = parseCidrList(getString(p, "web.ip.allowlist", "").trim());
        int maxFailures = (int) getLong(p, "web.auth.maxFailures", 5, 1, 50);
        int banMinutes = (int) getLong(p, "web.auth.banMinutes", 60, 1, 1440 * 30);

        return new WebConfig(enabled, bind, port, user, pass, allowlist, maxFailures, banMinutes);
    }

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
                throw new IllegalArgumentException(prefix + "scan.paths is empty");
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
                    throw new IllegalArgumentException("Tencent credentials missing for account: " + name);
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

    private static List<Path> parsePathList(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        // Accept both ';' and ':' separators to be cross-platform friendly.
        return Arrays.stream(raw.split("[;:]"))
                .map(String::trim)
                .filter(s -> !s.isBlank())
                .map(s -> Path.of(s).toAbsolutePath().normalize())
                .distinct()
                .collect(Collectors.toList());
    }

    private static List<String> parseReloadCommands(String raw) {
        if (raw == null || raw.isBlank()) return List.of();
        // Teach.md uses examples like "cmd1 || cmd2". Keep it.
        return Arrays.stream(raw.split("\\|\\|"))
                .map(String::trim)
                .filter(s -> !s.isBlank())
                .toList();
    }

    private static List<CidrBlock> parseCidrList(String raw) {
        if (raw == null || raw.isBlank()) return List.of();
        return Arrays.stream(raw.split(","))
                .map(String::trim)
                .filter(s -> !s.isBlank())
                .map(CidrBlock::parse)
                .toList();
    }

    private static String getString(Properties p, String key, String def) {
        Objects.requireNonNull(p, "p");
        Objects.requireNonNull(key, "key");
        String v = p.getProperty(key);
        if (v == null) return def;
        return v;
    }

    private static boolean getBoolean(Properties p, String key, boolean def) {
        String v = getString(p, key, Boolean.toString(def)).trim().toLowerCase();
        if ("true".equals(v) || "1".equals(v) || "yes".equals(v) || "y".equals(v) || "on".equals(v)) {
            return true;
        }
        if ("false".equals(v) || "0".equals(v) || "no".equals(v) || "n".equals(v) || "off".equals(v)) {
            return false;
        }
        throw new IllegalArgumentException("Invalid boolean for " + key + ": " + v);
    }

    private static long getLong(Properties p, String key, long def, long min, long max) {
        String v = getString(p, key, Long.toString(def)).trim();
        try {
            long x = Long.parseLong(v);
            if (x < min || x > max) {
                throw new IllegalArgumentException("Out of range for " + key + ": " + x + " (expected " + min + ".." + max + ")");
            }
            return x;
        } catch (NumberFormatException nfe) {
            throw new IllegalArgumentException("Invalid number for " + key + ": " + v, nfe);
        }
    }
}

