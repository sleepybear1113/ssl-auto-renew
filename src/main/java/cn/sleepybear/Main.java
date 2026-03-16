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
 * Program entrypoint.
 * <p>
 * This project intentionally avoids heavy frameworks. The {@link Main} class wires up:
 * - configuration loading
 * - logging
 * - embedded admin web server (optional)
 * - periodic background job (scanning / reconciliation)
 */
public final class Main {
    private static final Logger LOG = Logger.getLogger(Main.class.getName());

    public static void main(String[] args) {
        try {
            Path configPath = resolveConfigPath(args);
            cn.sleepybear.config.AppConfig config = ConfigManager.load(configPath);

            LogManager.configure(config.logsDir(), config.logRetentionDays());

            LOG.info("Loaded config from: " + configPath.toAbsolutePath());

            if (config.webConfig().enabled()) {
                WebServer web = new WebServer(config, configPath);
                web.start();
                LOG.info("Web admin started on http://" + config.webConfig().bindAddress() + ":" + config.webConfig().port());
            } else {
                LOG.info("Web admin disabled.");
            }

            // Periodic job. The actual workflow is implemented incrementally in later modules.
            // We schedule with a small thread pool and execute work on virtual threads for scalability.
            ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(1);
            Duration scanInterval = Duration.ofSeconds(config.scanIntervalSeconds());

            scheduler.scheduleWithFixedDelay(
                    () -> Executors.newVirtualThreadPerTaskExecutor().submit(() -> {
                        try {
                            runOnce(config);
                        } catch (Exception e) {
                            LOG.log(Level.SEVERE, "Periodic job failed", e);
                        }
                    }),
                    5,
                    scanInterval.toSeconds(),
                    TimeUnit.SECONDS
            );

            // Keep main thread alive (web server uses daemon threads).
            Thread.currentThread().join();
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            // Logging may not be configured yet; still print something.
            System.err.println("Fatal: " + e.getMessage());
            e.printStackTrace(System.err);
            System.exit(1);
        }
    }

    private static Path resolveConfigPath(String[] args) {
        Objects.requireNonNull(args, "args");
        if (args.length >= 1 && args[0] != null && !args[0].isBlank()) {
            return Path.of(args[0]).toAbsolutePath().normalize();
        }
        return Path.of("config.properties").toAbsolutePath().normalize();
    }

    private static void runOnce(cn.sleepybear.config.AppConfig config) {
        if (config.accounts().isEmpty()) {
            LOG.warning("No accounts configured; skipping scan.");
            return;
        }
        TencentRenewWorkflow wf = new TencentRenewWorkflow(config);
        for (cn.sleepybear.config.AccountConfig account : config.accounts()) {
            try {
                wf.runOnce(account);
            } catch (Exception e) {
                LOG.log(Level.WARNING, "Scan failed for account: " + account.name(), e);
            }
        }
    }
}
