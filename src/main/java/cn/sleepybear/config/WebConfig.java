package cn.sleepybear.config;

import cn.sleepybear.util.net.CidrBlock;

import java.net.InetAddress;
import java.util.Collections;
import java.util.List;

/**
 * 内置管理 Web 服务配置。
 */
public record WebConfig(
        boolean enabled,
        String bindAddress,
        int port,
        String adminUser,
        String adminPassword,
        List<CidrBlock> ipAllowlist,
        int maxFailures,
        int banMinutes,
        String uiTheme,
        int uiLogRefreshIntervalSeconds
) {
    /**
     * 创建 Web 管理台配置。
     *
     * @param enabled                     是否启用管理台
     * @param bindAddress                 监听地址
     * @param port                        监听端口
     * @param adminUser                   管理员用户名
     * @param adminPassword               管理员密码
     * @param ipAllowlist                 IP 白名单
     * @param maxFailures                 连续失败次数上限
     * @param banMinutes                  锁定分钟数
     * @param uiTheme                     默认主题
     * @param uiLogRefreshIntervalSeconds 日志页默认刷新间隔
     */
    public WebConfig(
            boolean enabled,
            String bindAddress,
            int port,
            String adminUser,
            String adminPassword,
            List<CidrBlock> ipAllowlist,
            int maxFailures,
            int banMinutes,
            String uiTheme,
            int uiLogRefreshIntervalSeconds
    ) {
        // 白名单列表做只读包装，防止运行时被 HTTP 线程篡改。
        this.enabled = enabled;
        this.bindAddress = bindAddress;
        this.port = port;
        this.adminUser = adminUser;
        this.adminPassword = adminPassword;
        this.ipAllowlist = ipAllowlist == null ? List.of() : Collections.unmodifiableList(ipAllowlist);
        this.maxFailures = maxFailures;
        this.banMinutes = banMinutes;
        this.uiTheme = uiTheme;
        this.uiLogRefreshIntervalSeconds = uiLogRefreshIntervalSeconds;
    }

    /**
     * 判断访问来源是否命中 IP 白名单。
     *
     * @param address 远端地址
     * @return 白名单为空或命中任一网段时返回 {@code true}
     */
    public boolean isIpAllowed(InetAddress address) {
        if (ipAllowlist == null || ipAllowlist.isEmpty()) {
            return true;
        }
        for (CidrBlock cidr : ipAllowlist) {
            if (cidr.contains(address)) {
                return true;
            }
        }
        return false;
    }
}

