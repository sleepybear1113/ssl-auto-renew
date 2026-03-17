package cn.sleepybear.config;

import java.nio.file.Path;
import java.util.Collections;
import java.util.List;

/**
 * One account == one set of local scan paths and one cloud identity.
 * <p>
 * The design intentionally keeps cloud-specific fields in a nested record so that adding
 * new providers later does not explode the top-level config object.
 */
public record AccountConfig(String name, CloudProviderType provider, List<Path> scanPaths, List<String> reloadCommands,
                            TencentConfig tencent) {
    public AccountConfig(
            String name,
            CloudProviderType provider,
            List<Path> scanPaths,
            List<String> reloadCommands,
            TencentConfig tencent
    ) {
        this.name = name;
        this.provider = provider;
        this.scanPaths = scanPaths == null ? List.of() : Collections.unmodifiableList(scanPaths);
        this.reloadCommands = reloadCommands == null ? List.of() : Collections.unmodifiableList(reloadCommands);
        this.tencent = tencent;
    }

    public record TencentConfig(String secretId, String secretKey, String region, String dnspodDomain,
                                String dvAuthMethod, String recordLine, int recordTtl, boolean deleteOldTxt,
                                int apiSleepMs, int apiMaxRetries) {
    }
}

