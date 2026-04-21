package cn.sleepybear.cloud;

import cn.sleepybear.config.AccountConfig;

/**
 * 云服务商客户端抽象接口。
 * <p>
 * 每个云服务商（腾讯云、阿里云等）应实现自己的客户端，主流程仅依赖此接口。
 */
public interface CloudClient {
    /**
     * 获取此客户端关联的账号配置。
     *
     * @return 客户端绑定的账号配置
     */
    AccountConfig account();
}

