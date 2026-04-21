package cn.sleepybear.config;

import java.nio.file.Path;
import java.util.Collections;
import java.util.List;

/**
 * 单个云账号配置。
 * <p>
 * 云厂商特有字段被收敛到嵌套记录中，便于未来扩展新的服务商实现，
 * 同时保持顶层配置结构稳定。
 */
public record AccountConfig(
        String name,
        CloudProviderType provider,
        List<Path> scanPaths,
        List<String> reloadCommands,
        TencentConfig tencent
) {
    /**
     * 创建账号配置。
     *
     * @param name           账号名称
     * @param provider       云服务商类型
     * @param scanPaths      本地证书扫描目录
     * @param reloadCommands 账号级重载命令列表
     * @param tencent        腾讯云专属配置
     */
    public AccountConfig(
            String name,
            CloudProviderType provider,
            List<Path> scanPaths,
            List<String> reloadCommands,
            TencentConfig tencent
    ) {
        // 对集合字段做只读包装，避免配置模型在运行时被意外篡改。
        this.name = name;
        this.provider = provider;
        this.scanPaths = scanPaths == null ? List.of() : Collections.unmodifiableList(scanPaths);
        this.reloadCommands = reloadCommands == null ? List.of() : Collections.unmodifiableList(reloadCommands);
        this.tencent = tencent;
    }

    /**
     * 腾讯云账号专属配置。
     */
    public record TencentConfig(
            String secretId,
            String secretKey,
            String region,
            String dnspodDomain,
            String dvAuthMethod,
            String recordLine,
            int recordTtl,
            boolean deleteOldTxt,
            int apiSleepMs,
            int apiMaxRetries
    ) {
    }
}

