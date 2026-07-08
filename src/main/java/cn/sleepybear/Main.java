package cn.sleepybear;

import cn.sleepybear.config.ConfigManager;
import cn.sleepybear.config.CertificateToggleStore;
import cn.sleepybear.util.LogManager;
import cn.sleepybear.web.WebServer;
import cn.sleepybear.workflow.TencentRenewWorkflow;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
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
    private static final AtomicBoolean SCAN_RUNNING = new AtomicBoolean();

    /**
     * 启动应用程序并初始化配置、日志、管理后台与定时扫描线程。
     *
     * @param args 启动参数，首个参数可指定配置文件路径
     */
    public static void main(String[] args) {
        try {
            Path configPath = resolveConfigPath(args);
            cn.sleepybear.config.AppConfig config = ConfigManager.load(configPath);
            CertificateToggleStore toggleStore = new CertificateToggleStore(configPath);

            LogManager.configure(config.logsDir(), config.logRetentionDays());

            LOG.info("已从以下路径加载配置: " + configPath.toAbsolutePath());

            if (config.webConfig().enabled()) {
                WebServer web = new WebServer(config, configPath, toggleStore);
                web.start();
                LOG.info("Web 管理后台已启动: http://" + config.webConfig().bindAddress() + ":" + config.webConfig().port());
            } else {
                LOG.info("Web 管理后台未启用。");
            }

            Duration scanInterval = Duration.ofSeconds(config.scanIntervalSeconds());

            LOG.info("已启动定期扫描任务，扫描间隔: " + scanInterval.toSeconds() + " 秒");

            Thread schedulerThread = Thread.ofPlatform().name("ssl-auto-renew-scheduler").start(() -> {
                // 启动后先短暂等待，避免与初始化阶段的文件与网络操作竞争资源。
                sleepSilently(Duration.ofSeconds(5));
                while (!Thread.currentThread().isInterrupted()) {
                    try {
                        LOG.info("开始执行定期扫描任务...");
                        // 每次扫描都放入独立虚拟线程，避免阻塞平台调度线程。
                        Thread.startVirtualThread(() -> {
                            try {
                                runScheduledScan(config, toggleStore);
                                LOG.info("定期扫描任务执行完毕。");
                            } catch (Exception e) {
                                LOG.log(Level.SEVERE, "定期任务执行失败", e);
                            }
                        });
                    } catch (Exception e) {
                        LOG.log(Level.SEVERE, "定时调度线程异常", e);
                    }
                    sleepSilently(scanInterval);
                }
            });

            Runtime.getRuntime().addShutdownHook(new Thread(schedulerThread::interrupt, "ssl-auto-renew-shutdown"));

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

    /**
     * 解析配置文件路径。
     *
     * @param args 启动参数
     * @return 规范化后的配置文件绝对路径
     */
    private static Path resolveConfigPath(String[] args) {
        Objects.requireNonNull(args, "args 不能为空");
        if (args.length >= 1 && args[0] != null && !args[0].isBlank()) {
            return Path.of(args[0]).toAbsolutePath().normalize();
        }
        return Path.of("ssl-config.properties").toAbsolutePath().normalize();
    }

    /**
     * 以互斥方式触发一轮扫描，避免上一轮尚未结束时新一轮重复进入。
     *
     * @param config      应用配置
     * @param toggleStore 证书续期开关存储
     */
    private static void runScheduledScan(cn.sleepybear.config.AppConfig config, CertificateToggleStore toggleStore) {
        if (!SCAN_RUNNING.compareAndSet(false, true)) {
            LOG.warning("上一轮扫描尚未完成，跳过本轮调度。");
            return;
        }
        try {
            runOnce(config, toggleStore);
        } finally {
            SCAN_RUNNING.set(false);
        }
    }

    /**
     * 对所有账号执行一次扫描与续期流程。
     *
     * @param config      应用配置
     * @param toggleStore 证书续期开关存储
     */
    private static void runOnce(cn.sleepybear.config.AppConfig config, CertificateToggleStore toggleStore) {
        if (config.accounts().isEmpty()) {
            LOG.warning("未配置任何账号，跳过扫描。");
            return;
        }
        TencentRenewWorkflow wf = new TencentRenewWorkflow(config, toggleStore);
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> futures = new ArrayList<>(config.accounts().size());
            for (cn.sleepybear.config.AccountConfig account : config.accounts()) {
                futures.add(executor.submit(() -> {
                    try {
                        wf.runOnce(account);
                    } catch (Exception e) {
                        LOG.log(Level.WARNING, "账号 [" + account.name() + "] 扫描失败", e);
                    }
                }));
            }
            waitForCompletion(futures);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("等待并行账号扫描完成时被中断", e);
        }
    }

    /**
     * 等待一批并行任务全部结束。
     *
     * @param futures 并行任务句柄
     * @throws InterruptedException 当前线程被中断时抛出
     */
    private static void waitForCompletion(List<? extends Future<?>> futures) throws InterruptedException {
        for (Future<?> future : futures) {
            try {
                future.get();
            } catch (ExecutionException e) {
                LOG.log(Level.WARNING, "并行扫描任务异常结束", e.getCause());
            }
        }
    }

    /**
     * 在不中断外层流程的前提下休眠指定时长。
     *
     * @param duration 休眠时长
     */
    private static void sleepSilently(Duration duration) {
        try {
            Thread.sleep(duration);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
