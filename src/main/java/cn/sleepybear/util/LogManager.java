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
 * java.util.logging setup for this project.
 * <p>
 * Teach.md suggests a daily file name like {@code logs/ssl-YYYY-MM-DD.log}.
 * This implementation creates the file for "today" at startup. If you need
 * true runtime day-rolling, implement a small handler that reopens file when date changes.
 */
public final class LogManager {
    private static final Logger ROOT = Logger.getLogger("");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ISO_LOCAL_DATE;
    private static volatile Path currentLogFile;

    private LogManager() {
    }

    public static synchronized void configure(Path logsDir, int retentionDays) throws IOException {
        Objects.requireNonNull(logsDir, "logsDir");
        if (retentionDays < 1) {
            throw new IllegalArgumentException("retentionDays must be >= 1");
        }

        Files.createDirectories(logsDir);
        cleanupOldLogs(logsDir, retentionDays);

        Path logFile = logsDir.resolve("ssl-" + DAY.format(LocalDate.now()) + ".log").toAbsolutePath().normalize();
        currentLogFile = logFile;

        // Remove existing handlers to avoid duplicated output when restarted in IDE.
        for (Handler h : ROOT.getHandlers()) {
            ROOT.removeHandler(h);
        }

        FileHandler fh = new FileHandler(logFile.toString(), true);
        fh.setEncoding(StandardCharsets.UTF_8.name());
        fh.setLevel(Level.ALL);
        fh.setFormatter(new CompactFormatter());

        ROOT.addHandler(fh);
        // Also log to console so that running in terminal still shows output.
        ConsoleHandler ch = new ConsoleHandler();
        ch.setLevel(Level.INFO);
        ch.setFormatter(new CompactFormatter());
        ROOT.addHandler(ch);
        ROOT.setLevel(Level.INFO);
    }

    public static Path currentLogFile() {
        return currentLogFile;
    }

    public static String tailCurrentLog(int maxLines) throws IOException {
        Path f = currentLogFile;
        if (f == null) return "";
        if (!Files.exists(f)) return "";
        return tailLines(f, maxLines);
    }

    public static String tailLines(Path file, int maxLines) throws IOException {
        if (maxLines <= 0) return "";
        if (!Files.isReadable(file)) return "";

        // For typical log sizes this is fine; still implemented with backward scan to avoid reading whole file.
        Deque<String> lines = new ArrayDeque<>(maxLines);
        try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "r")) {
            long len = raf.length();
            long pos = len - 1;
            int lineCount = 0;
            StringBuilder sb = new StringBuilder(256);
            while (pos >= 0 && lineCount < maxLines) {
                raf.seek(pos);
                int b = raf.read();
                if (b == '\n') {
                    if (sb.length() > 0) {
                        lines.addFirst(sb.reverse().toString());
                        sb.setLength(0);
                        lineCount++;
                    }
                } else if (b != '\r') {
                    sb.append((char) b);
                }
                pos--;
            }
            if (sb.length() > 0 && lineCount < maxLines) {
                lines.addFirst(sb.reverse().toString());
            }
        }
        return String.join("\n", lines);
    }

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
                    // Best effort cleanup: never fail startup due to log cleanup.
                }
            }
        } catch (Exception ignored) {
        }
    }

    private static final class CompactFormatter extends Formatter {
        @Override
        public String format(LogRecord r) {
            // Example:
            // 2026-03-16T12:34:56.789+0800 INFO cn.sleepybear.Main - message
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

