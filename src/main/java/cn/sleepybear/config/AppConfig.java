package cn.sleepybear.config;

import java.nio.file.Path;
import java.util.Collections;
import java.util.List;

/**
 * Root application configuration.
 */
public record AppConfig(long scanIntervalSeconds, int renewThresholdDays, Path backupDir, Path logsDir,
                        int logRetentionDays, String globalReloadCommand, WebConfig webConfig,
                        List<AccountConfig> accounts) {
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
}

