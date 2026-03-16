package cn.sleepybear.cloud;

import cn.sleepybear.config.AccountConfig;
import cn.sleepybear.config.CloudProviderType;
import cn.sleepybear.tencent.TencentTc3Client;

import java.util.Objects;

/**
 * Factory for cloud clients.
 */
public final class CloudClientFactory {
    private CloudClientFactory() {
    }

    public static CloudClient create(AccountConfig account) {
        Objects.requireNonNull(account, "account");
        CloudProviderType type = account.provider();
        if (type == CloudProviderType.TENCENT) {
            return new TencentTc3Client(account);
        }
        throw new IllegalArgumentException("Unsupported provider: " + type);
    }
}

