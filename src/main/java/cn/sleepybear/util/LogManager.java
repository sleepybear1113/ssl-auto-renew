package cn.sleepybear.util;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Objects;
import java.util.logging.ConsoleHandler;
import java.util.logging.FileHandler;
import java.util.logging.Formatter;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

/**
 * 本项目的 java.util.logging 日志配置类。
 * <p>
 * 每天生成一个日志文件，格式为：{@code logs/ssl-YYYY-MM-DD.log}。
 */
public final class LogManager {
    private static final Logger ROOT = Logger.getLogger("");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ISO_LOCAL_DATE;
    private static volatile Path currentLogFile;

    private LogManager() {
    }

    /**
     * 配置日志系统。
     *
     * @param logsDir        日志存储目录
     * @param retentionDays  日志保留天数
     * @throws IOException 如果创建目录或文件失败
     */
    public static synchronized void configure(Path logsDir, int retentionDays) throws IOException {
        Objects.requireNonNull(logsDir, "logsDir 不能为空");
        if (retentionDays < 1) {
            throw new IllegalArgumentException("retentionDays 必须大于或等于 1");
        }

        Files.createDirectories(logsDir);
        cleanupOldLogs(logsDir, retentionDays);

        Path logFile = logsDir.resolve("ssl-" + DAY.format(LocalDate.now()) + ".log").toAbsolutePath().normalize();
        currentLogFile = logFile;

        // 移除现有的处理程序，防止重复输出（如在 IDE 中多次运行）。
        for (Handler h : ROOT.getHandlers()) {
            ROOT.removeHandler(h);
        }

        FileHandler fh = new FileHandler(logFile.toString(), true);
        fh.setEncoding(StandardCharsets.UTF_8.name());
        fh.setLevel(Level.ALL);
        fh.setFormatter(new CompactFormatter());

        ROOT.addHandler(fh);
        // 同时输出到控制台。
        ConsoleHandler ch = new ConsoleHandler();
        ch.setLevel(Level.INFO);
        ch.setFormatter(new CompactFormatter());
        ROOT.addHandler(ch);
        ROOT.setLevel(Level.INFO);
    }

    /**
     * 返回当前正在写入的日志文件。
     *
     * @return 当前日志文件路径
     */
    public static Path currentLogFile() {
        return currentLogFile;
    }

    /**
     * 获取日志目录下的所有日志文件列表。
     *
     * @param logsDir 日志目录
     * @return 按最后修改时间倒序排列的日志文件列表
     */
    public static java.util.List<Path> listLogFiles(Path logsDir) {
        if (logsDir == null || !Files.isDirectory(logsDir)) {
            return java.util.List.of();
        }
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(logsDir, "ssl-*.log")) {
            java.util.List<Path> out = new java.util.ArrayList<>();
            for (Path p : ds) {
                out.add(p);
            }
            out.sort((p1, p2) -> {
                try {
                    return Files.getLastModifiedTime(p2).compareTo(Files.getLastModifiedTime(p1));
                } catch (IOException e) {
                    return 0;
                }
            });
            return out;
        } catch (IOException e) {
            return java.util.List.of();
        }
    }

    /**
     * 获取当前日志文件的最后若干行。
     */
    public static String tailCurrentLog(int maxLines) throws IOException {
        Path f = currentLogFile;
        if (f == null) return "";
        if (!Files.exists(f)) return "";
        return tailLines(f, maxLines);
    }

    /**
     * 读取文件尾部若干行内容。
     *
     * @param file     日志文件
     * @param maxLines 最大行数
     * @return 尾部文本内容
     * @throws IOException 读取失败时抛出
     */
    public static String tailLines(Path file, int maxLines) throws IOException {
        if (maxLines <= 0) return "";
        if (!Files.isReadable(file)) return "";

        // 采用逆向读取，避免读取整个大文件。
        Deque<String> lines = new ArrayDeque<>(maxLines);
        try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "r")) {
            long len = raf.length();
            long pos = len - 1;
            int lineCount = 0;
            java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
            while (pos >= 0 && lineCount < maxLines) {
                raf.seek(pos);
                int b = raf.read();
                if (b == '\n') {
                    if (baos.size() > 0) {
                        byte[] bytes = baos.toByteArray();
                        reverseBytes(bytes);
                        lines.addFirst(new String(bytes, StandardCharsets.UTF_8));
                        baos.reset();
                        lineCount++;
                    }
                } else if (b != '\r') {
                    baos.write(b);
                }
                pos--;
            }
            if (baos.size() > 0 && lineCount < maxLines) {
                byte[] bytes = baos.toByteArray();
                reverseBytes(bytes);
                lines.addFirst(new String(bytes, StandardCharsets.UTF_8));
            }
        }
        return String.join("\n", lines);
    }

    /**
     * 原地反转字节数组，供逆向读取日志时恢复文本顺序。
     */
    private static void reverseBytes(byte[] bytes) {
        int i = 0, j = bytes.length - 1;
        while (i < j) {
            byte tmp = bytes[i];
            bytes[i] = bytes[j];
            bytes[j] = tmp;
            i++;
            j--;
        }
    }

    /**
     * 清理旧的日志文件。
     */
    private static void cleanupOldLogs(Path logsDir, int retentionDays) {
        long now = System.currentTimeMillis();
        long cutoff = now - (long) retentionDays * 86_400_000L;

        try (DirectoryStream<Path> ds = Files.newDirectoryStream(logsDir, "ssl-*.log")) {
            for (Path p : ds) {
                try {
                    if (Files.isRegularFile(p) && Files.getLastModifiedTime(p).toMillis() < cutoff) {
                        Files.deleteIfExists(p);
                    }
                } catch (Exception ignored) {
                    // 尽力而为。
                }
            }
        } catch (Exception ignored) {
        }
    }

    /**
     * 紧凑的日志格式化器。
     */
    private static final class CompactFormatter extends Formatter {
        @Override
        public String format(LogRecord r) {
            String ts = java.time.ZonedDateTime.ofInstant(
                    java.time.Instant.ofEpochMilli(r.getMillis()),
                    java.time.ZoneId.systemDefault()
            ).format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSZ"));

            String level = r.getLevel().getName();
            String logger = r.getLoggerName();
            String msg = formatMessage(r);

            StringBuilder sb = new StringBuilder(256);
            sb.append(ts).append(' ')
                    .append(level).append(' ')
                    .append(logger == null ? "-" : logger)
                    .append(" - ")
                    .append(msg)
                    .append('\n');

            if (r.getThrown() != null) {
                sb.append(stackTrace(r.getThrown())).append('\n');
            }
            return sb.toString();
        }

        /**
         * 将异常及其 cause 链格式化为多行堆栈文本。
         */
        private String stackTrace(Throwable t) {
            StringBuilder sb = new StringBuilder(512);
            sb.append(t).append('\n');
            for (StackTraceElement e : t.getStackTrace()) {
                sb.append("\tat ").append(e).append('\n');
            }
            Throwable c = t.getCause();
            if (c != null && c != t) {
                sb.append("Caused by: ").append(stackTrace(c));
            }
            return sb.toString();
        }
    }
}

