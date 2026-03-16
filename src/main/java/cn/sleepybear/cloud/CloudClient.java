package cn.sleepybear.cloud;

import cn.sleepybear.config.AccountConfig;

/**
 * Cloud client abstraction.
 * <p>
 * This is the upgrade route: each provider implements its own client, but the main workflow
 * depends only on this interface.
 * <p>
 * For now we only implement the foundation (request/signature) for Tencent Cloud. The certificate
 * business methods will be implemented progressively.
 */
public interface CloudClient {
    AccountConfig account();
}

