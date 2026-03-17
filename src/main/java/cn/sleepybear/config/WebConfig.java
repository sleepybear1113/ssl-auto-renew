package cn.sleepybear.config;

import cn.sleepybear.util.net.CidrBlock;

import java.net.InetAddress;
import java.util.Collections;
import java.util.List;

/**
 * Embedded admin web server config.
 */
public record WebConfig(boolean enabled, String bindAddress, int port, String adminUser, String adminPassword,
                        List<CidrBlock> ipAllowlist, int maxFailures, int banMinutes) {
    public WebConfig(
            boolean enabled,
            String bindAddress,
            int port,
            String adminUser,
            String adminPassword,
            List<CidrBlock> ipAllowlist,
            int maxFailures,
            int banMinutes
    ) {
        this.enabled = enabled;
        this.bindAddress = bindAddress;
        this.port = port;
        this.adminUser = adminUser;
        this.adminPassword = adminPassword;
        this.ipAllowlist = ipAllowlist == null ? List.of() : Collections.unmodifiableList(ipAllowlist);
        this.maxFailures = maxFailures;
        this.banMinutes = banMinutes;
    }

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

