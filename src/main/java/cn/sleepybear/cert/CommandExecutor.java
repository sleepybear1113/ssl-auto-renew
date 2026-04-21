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
 * 命令执行器，负责执行系统命令（如服务重载、重启等）。
 */
public final class CommandExecutor {
    private CommandExecutor() {
    }

    /**
     * 运行系统命令。
     *
     * @param command 待执行的命令字符串
     * @param timeout 超时时间
     * @return 执行结果，包含退出码、标准输出和标准错误
     * @throws IOException          如果发生 I/O 错误
     * @throws InterruptedException 如果线程被中断
     */
    public static Result run(String command, Duration timeout) throws IOException, InterruptedException {
        Objects.requireNonNull(command, "command 不能为空");
        if (timeout == null || timeout.isZero() || timeout.isNegative()) {
            timeout = Duration.ofSeconds(60);
        }
        String cmd = command.trim();
        if (cmd.isEmpty()) {
            return new Result(0, "", "");
        }

        // 根据当前操作系统选择默认 shell，保持命令字符串语义与用户习惯一致。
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
                throw new IOException("命令执行超时 (" + timeout + "): " + cmd);
            }
            stdout = out.lines().reduce("", (a, b) -> a.isEmpty() ? b : a + "\n" + b);
            stderr = err.lines().reduce("", (a, b) -> a.isEmpty() ? b : a + "\n" + b);
        }

        return new Result(p.exitValue(), stdout, stderr);
    }

    /**
     * 进程执行结果。
     *
     * @param exitCode 退出码
     * @param stdout   标准输出
     * @param stderr   标准错误
     */
    public record Result(int exitCode, String stdout, String stderr) {
        /**
         * 创建执行结果，并确保输出字段非空。
         */
        public Result(int exitCode, String stdout, String stderr) {
            this.exitCode = exitCode;
            this.stdout = stdout == null ? "" : stdout;
            this.stderr = stderr == null ? "" : stderr;
        }
    }
}

