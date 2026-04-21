package cn.sleepybear.config;

import java.nio.file.Path;
import java.util.Collections;
import java.util.List;

/**
 * 应用级根配置。
 */
public record AppConfig(
        long scanIntervalSeconds,
        int renewThresholdDays,
        Path backupDir,
        Path logsDir,
        int logRetentionDays,
        String globalReloadCommand,
        WebConfig webConfig,
        List<AccountConfig> accounts
) {
    /**
     * 创建不可变的应用配置对象。
     *
     * @param scanIntervalSeconds 扫描间隔秒数
     * @param renewThresholdDays  触发续期的剩余天数阈值
     * @param backupDir           证书备份目录
     * @param logsDir             日志目录
     * @param logRetentionDays    日志保留天数
     * @param globalReloadCommand 全局重载命令
     * @param webConfig           Web 管理台配置
     * @param accounts            账号列表
     */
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
        // 在构造阶段将集合包装为只读视图，避免运行中被外部代码意外修改。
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

