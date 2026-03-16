package cn.sleepybear.cert;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/**
 * Executes system commands for reload/restart.
 * <p>
 * Intended usage:
 * - account-specific commands (e.g. docker restart xxx)
 * - global command (e.g. nginx -s reload)
 */
public final class CommandExecutor {
    private CommandExecutor() {
    }

    public static Result run(String command, Duration timeout) throws IOException, InterruptedException {
        Objects.requireNonNull(command, "command");
        if (timeout == null || timeout.isZero() || timeout.isNegative()) {
            timeout = Duration.ofSeconds(60);
        }
        String cmd = command.trim();
        if (cmd.isEmpty()) {
            return new Result(0, "", "");
        }

        boolean windows = System.getProperty("os.name", "").toLowerCase().contains("win");
        List<String> argv = new ArrayList<>();
        if (windows) {
            argv.add("cmd.exe");
            argv.add("/c");
            argv.add(cmd);
        } else {
            argv.add("/bin/sh");
            argv.add("-c");
            argv.add(cmd);
        }

        ProcessBuilder pb = new ProcessBuilder(argv);
        Process p = pb.start();

        String stdout;
        String stderr;
        try (BufferedReader out = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8));
             BufferedReader err = new BufferedReader(new InputStreamReader(p.getErrorStream(), StandardCharsets.UTF_8))) {
            boolean finished = p.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS);
            if (!finished) {
                p.destroyForcibly();
                throw new IOException("Command timeout after " + timeout + ": " + cmd);
            }
            stdout = out.lines().reduce("", (a, b) -> a.isEmpty() ? b : a + "\n" + b);
            stderr = err.lines().reduce("", (a, b) -> a.isEmpty() ? b : a + "\n" + b);
        }

        return new Result(p.exitValue(), stdout, stderr);
    }

    public static final class Result {
        public final int exitCode;
        public final String stdout;
        public final String stderr;

        public Result(int exitCode, String stdout, String stderr) {
            this.exitCode = exitCode;
            this.stdout = stdout == null ? "" : stdout;
            this.stderr = stderr == null ? "" : stderr;
        }
    }
}

