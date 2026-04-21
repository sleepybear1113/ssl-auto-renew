package cn.sleepybear.util;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Objects;

/**
 * Writes authentication audit events to a dedicated long-term log file.
 */
public final class LoginAuditLogger {
    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSXXX")
            .withZone(ZoneId.systemDefault());

    private LoginAuditLogger() {
    }

    /**
     * 记录一次登录审计事件。
     *
     * @param logsDir   日志目录
     * @param result    审计结果标识
     * @param ip        来源 IP
     * @param user      用户名
     * @param path      请求路径
     * @param detail    补充说明
     * @param userAgent User-Agent
     */
    public static synchronized void log(Path logsDir, String result, String ip, String user, String path, String detail, String userAgent) {
        Objects.requireNonNull(logsDir, "logsDir 不能为空");
        String line = TS.format(Instant.now())
                + " result=" + sanitize(result)
                + " ip=" + sanitize(ip)
                + " user=" + sanitize(user)
                + " path=" + sanitize(path)
                + " detail=" + sanitize(detail)
                + " userAgent=" + sanitize(userAgent)
                + System.lineSeparator();
        try {
            Files.createDirectories(logsDir);
            Files.writeString(
                    file(logsDir),
                    line,
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE,
                    StandardOpenOption.APPEND
            );
        } catch (IOException ignored) {
            // 审计日志失败不应阻断主流程，避免影响认证或业务处理。
        }
    }

    /**
     * 读取登录审计日志尾部若干行。
     */
    public static String tail(Path logsDir, int maxLines) throws IOException {
        Path file = file(logsDir);
        if (!Files.exists(file)) {
            return "";
        }
        return LogManager.tailLines(file, maxLines);
    }

    /**
     * 返回登录审计日志文件路径。
     */
    public static Path file(Path logsDir) {
        return logsDir.toAbsolutePath().normalize().resolve("login-audit.log");
    }

    /**
     * 规整日志字段，避免换行破坏单行日志格式。
     */
    private static String sanitize(String value) {
        if (value == null || value.isBlank()) {
            return "-";
        }
        return value.replace('\r', ' ').replace('\n', ' ').trim();
    }
}
