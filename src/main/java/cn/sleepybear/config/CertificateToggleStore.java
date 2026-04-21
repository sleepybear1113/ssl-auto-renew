package cn.sleepybear.config;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 维护证书级自动续期开关，并将状态持久化回配置文件。
 */
public final class CertificateToggleStore {
    private static final Pattern KEY_PATTERN = Pattern.compile("^account\\.([^.]+)\\.cert\\.([a-f0-9]+)\\.renew\\.enabled$");

    private final Path configPath;
    private final Map<String, Boolean> enabledById = new ConcurrentHashMap<>();

    /**
     * 创建续期开关存储。
     *
     * @param configPath 配置文件路径
     * @throws IOException 当首次加载配置失败时抛出
     */
    public CertificateToggleStore(Path configPath) throws IOException {
        this.configPath = Objects.requireNonNull(configPath, "configPath 不能为空").toAbsolutePath().normalize();
        reload();
    }

    /**
     * 判断指定证书是否启用自动续期。
     *
     * @param accountName 账号名称
     * @param certPath    证书路径
     * @return 未显式配置时默认启用
     */
    public boolean isEnabled(String accountName, Path certPath) {
        return enabledById.getOrDefault(toggleId(accountName, certPath), true);
    }

    /**
     * 根据账号与证书路径生成稳定的续期开关标识。
     *
     * @param accountName 账号名称
     * @param certPath    证书路径
     * @return 基于 SHA-256 的十六进制标识
     */
    public String toggleId(String accountName, Path certPath) {
        Objects.requireNonNull(accountName, "accountName 不能为空");
        Objects.requireNonNull(certPath, "certPath 不能为空");
        String source = accountName.trim().toLowerCase(Locale.ROOT) + "|"
                + certPath.toAbsolutePath().normalize().toString().toLowerCase(Locale.ROOT);
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(source.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                sb.append(Character.forDigit((b >>> 4) & 0x0F, 16));
                sb.append(Character.forDigit(b & 0x0F, 16));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("当前运行环境不支持 SHA-256", e);
        }
    }

    /**
     * 生成配置文件中对应的属性键。
     *
     * @param accountName 账号名称
     * @param certPath    证书路径
     * @return 对应的 properties 键名
     */
    public String configKey(String accountName, Path certPath) {
        return configKey(accountName, toggleId(accountName, certPath));
    }

    /**
     * 更新并持久化指定证书的自动续期开关。
     *
     * @param accountName 账号名称
     * @param certPath    证书路径
     * @param enabled     是否启用自动续期
     * @throws IOException 写回配置文件失败时抛出
     */
    public synchronized void setEnabled(String accountName, Path certPath, boolean enabled) throws IOException {
        Objects.requireNonNull(accountName, "accountName 不能为空");
        Objects.requireNonNull(certPath, "certPath 不能为空");

        String toggleId = toggleId(accountName, certPath);
        enabledById.put(toggleId, enabled);

        PropertiesDocument document = PropertiesDocument.load(configPath);
        if (!document.hasPropertyMatching(key -> key.startsWith("account." + accountName + ".cert."))) {
            // 首次写入某个账号的证书开关时，额外追加注释块，便于人工维护。
            document.appendBlankLine();
            document.appendComment("Managed certificate renewal switches for account: " + accountName);
        }
        document.setProperty(configKey(accountName, toggleId), Boolean.toString(enabled));
        Files.writeString(configPath, document.toText(), StandardCharsets.UTF_8);
    }

    /**
     * 从配置文件重新加载全部证书续期开关。
     *
     * @throws IOException 读取配置文件失败时抛出
     */
    public synchronized void reload() throws IOException {
        enabledById.clear();
        if (!Files.exists(configPath)) {
            return;
        }

        Properties properties = new Properties();
        try (var reader = Files.newBufferedReader(configPath, StandardCharsets.UTF_8)) {
            properties.load(reader);
        }
        for (String key : properties.stringPropertyNames()) {
            Matcher matcher = KEY_PATTERN.matcher(key);
            if (!matcher.matches()) {
                continue;
            }
            enabledById.put(matcher.group(2), parseBoolean(properties.getProperty(key)));
        }
    }

    /**
     * 生成配置文件内部使用的属性键。
     */
    private static String configKey(String accountName, String toggleId) {
        return "account." + accountName + ".cert." + toggleId + ".renew.enabled";
    }

    /**
     * 解析宽松布尔值表示。
     */
    private static boolean parseBoolean(String value) {
        if (value == null) return true;
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        if (normalized.isEmpty()) return true;
        return switch (normalized) {
            case "false", "0", "no", "n", "off" -> false;
            default -> true;
        };
    }
}

