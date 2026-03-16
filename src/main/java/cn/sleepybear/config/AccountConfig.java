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
public final class AccountConfig {
    private final String name;
    private final CloudProviderType provider;
    private final List<Path> scanPaths;
    private final List<String> reloadCommands;
    private final TencentConfig tencent;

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

    public String name() {
        return name;
    }

    public CloudProviderType provider() {
        return provider;
    }

    public List<Path> scanPaths() {
        return scanPaths;
    }

    public List<String> reloadCommands() {
        return reloadCommands;
    }

    public TencentConfig tencent() {
        return tencent;
    }

    public static final class TencentConfig {
        private final String secretId;
        private final String secretKey;
        private final String region;
        private final String dnspodDomain;
        private final String dvAuthMethod;
        private final String recordLine;
        private final int recordTtl;
        private final boolean deleteOldTxt;
        private final int apiSleepMs;
        private final int apiMaxRetries;

        public TencentConfig(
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
            this.secretId = secretId;
            this.secretKey = secretKey;
            this.region = region;
            this.dnspodDomain = dnspodDomain;
            this.dvAuthMethod = dvAuthMethod;
            this.recordLine = recordLine;
            this.recordTtl = recordTtl;
            this.deleteOldTxt = deleteOldTxt;
            this.apiSleepMs = apiSleepMs;
            this.apiMaxRetries = apiMaxRetries;
        }

        public String secretId() {
            return secretId;
        }

        public String secretKey() {
            return secretKey;
        }

        public String region() {
            return region;
        }

        public String dnspodDomain() {
            return dnspodDomain;
        }

        public String dvAuthMethod() {
            return dvAuthMethod;
        }

        public String recordLine() {
            return recordLine;
        }

        public int recordTtl() {
            return recordTtl;
        }

        public boolean deleteOldTxt() {
            return deleteOldTxt;
        }

        public int apiSleepMs() {
            return apiSleepMs;
        }

        public int apiMaxRetries() {
            return apiMaxRetries;
        }
    }
}

