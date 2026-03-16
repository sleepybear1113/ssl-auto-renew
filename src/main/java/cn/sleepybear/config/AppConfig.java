package cn.sleepybear.config;

import java.nio.file.Path;
import java.util.Collections;
import java.util.List;

/**
 * Root application configuration.
 */
public final class AppConfig {
    private final long scanIntervalSeconds;
    private final int renewThresholdDays;
    private final Path backupDir;
    private final Path logsDir;
    private final int logRetentionDays;
    private final String globalReloadCommand;
    private final WebConfig webConfig;
    private final List<AccountConfig> accounts;

    public AppConfig(
            long scanIntervalSeconds,
            int renewThresholdDays,
            Path backupDir,
            Path logsDir,
            int logRetentionDays,
            String globalReloadCommand,
            WebConfig webConfig,
            List<AccountConfig> accounts
    ) {
        this.scanIntervalSeconds = scanIntervalSeconds;
        this.renewThresholdDays = renewThresholdDays;
        this.backupDir = backupDir;
        this.logsDir = logsDir;
        this.logRetentionDays = logRetentionDays;
        this.globalReloadCommand = globalReloadCommand;
        this.webConfig = webConfig;
        this.accounts = accounts == null ? List.of() : Collections.unmodifiableList(accounts);
    }

    public long scanIntervalSeconds() {
        return scanIntervalSeconds;
    }

    public int renewThresholdDays() {
        return renewThresholdDays;
    }

    public Path backupDir() {
        return backupDir;
    }

    public Path logsDir() {
        return logsDir;
    }

    public int logRetentionDays() {
        return logRetentionDays;
    }

    public String globalReloadCommand() {
        return globalReloadCommand;
    }

    public WebConfig webConfig() {
        return webConfig;
    }

    public List<AccountConfig> accounts() {
        return accounts;
    }
}

