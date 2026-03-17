package cn.sleepybear;

import cn.sleepybear.config.ConfigManager;
import cn.sleepybear.util.LogManager;
import cn.sleepybear.web.WebServer;
import cn.sleepybear.workflow.TencentRenewWorkflow;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 程序入口点。
 * <p>
 * 该项目故意避免使用笨重的框架。{@link Main} 类负责串联：
 * - 配置加载
 * - 日志管理
 * - 嵌入式管理 Web 服务器（可选）
 * - 定期后台任务（证书扫描与续期）
 */
public final class Main {
    private static final Logger LOG = Logger.getLogger(Main.class.getName());

    public static void main(String[] args) {
        try {
            Path configPath = resolveConfigPath(args);
            cn.sleepybear.config.AppConfig config = ConfigManager.load(configPath);

            LogManager.configure(config.logsDir(), config.logRetentionDays());

            LOG.info("已从以下路径加载配置: " + configPath.toAbsolutePath());

            if (config.webConfig().enabled()) {
                WebServer web = new WebServer(config, configPath);
                web.start();
                LOG.info("Web 管理后台已启动: http://" + config.webConfig().bindAddress() + ":" + config.webConfig().port());
            } else {
                LOG.info("Web 管理后台未启用。");
            }

            // 定期执行任务。
            ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(1);
            Duration scanInterval = Duration.ofSeconds(config.scanIntervalSeconds());

            LOG.info("已启动定期扫描任务，扫描间隔: " + scanInterval.toSeconds() + " 秒");

            scheduler.scheduleWithFixedDelay(
                    () -> {
                        LOG.info("开始执行定期扫描任务...");
                        Executors.newVirtualThreadPerTaskExecutor().submit(() -> {
                            try {
                                runOnce(config);
                                LOG.info("定期扫描任务执行完毕。");
                            } catch (Exception e) {
                                LOG.log(Level.SEVERE, "定期任务执行失败", e);
                            }
                        });
                    },
                    5,
                    scanInterval.toSeconds(),
                    TimeUnit.SECONDS
            );

            // 保持主线程存活。
            Thread.currentThread().join();
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            // 此时日志系统可能尚未配置完成，直接打印到标准错误输出。
            System.err.println("致命错误: " + e.getMessage());
            e.printStackTrace(System.err);
            System.exit(1);
        }
    }

    private static Path resolveConfigPath(String[] args) {
        Objects.requireNonNull(args, "args 不能为空");
        if (args.length >= 1 && args[0] != null && !args[0].isBlank()) {
            return Path.of(args[0]).toAbsolutePath().normalize();
        }
        return Path.of("ssl-config.properties").toAbsolutePath().normalize();
    }

    private static void runOnce(cn.sleepybear.config.AppConfig config) {
        if (config.accounts().isEmpty()) {
            LOG.warning("未配置任何账号，跳过扫描。");
            return;
        }
        TencentRenewWorkflow wf = new TencentRenewWorkflow(config);
        for (cn.sleepybear.config.AccountConfig account : config.accounts()) {
            try {
                wf.runOnce(account);
            } catch (Exception e) {
                LOG.log(Level.WARNING, "账号 [" + account.name() + "] 扫描失败", e);
            }
        }
    }
}
