package cn.sleepybear.cloud;

import cn.sleepybear.config.AccountConfig;
import cn.sleepybear.config.CloudProviderType;
import cn.sleepybear.tencent.TencentTc3Client;

import java.util.Objects;

/**
 * 云客户端工厂类。
 */
public final class CloudClientFactory {
    private CloudClientFactory() {
    }

    /**
     * 根据账号配置创建对应的云客户端。
     *
     * @param account 账号配置
     * @return 对应的云客户端实例
     */
    public static CloudClient create(AccountConfig account) {
        Objects.requireNonNull(account, "account 不能为空");
        CloudProviderType type = account.provider();
        if (type == CloudProviderType.TENCENT) {
            // 当前仅实现腾讯云，后续扩展其他厂商时按此分派即可。
            return new TencentTc3Client(account);
        }
        throw new IllegalArgumentException("暂不支持的云服务商: " + type);
    }
}

