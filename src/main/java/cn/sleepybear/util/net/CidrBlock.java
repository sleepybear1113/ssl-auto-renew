package cn.sleepybear.util.net;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.Objects;

/**
 * IPv4/IPv6 CIDR 网段匹配器。
 */
public final class CidrBlock {
    private final InetAddress network;
    private final int prefixBits;
    private final byte[] maskedNetwork;

    private CidrBlock(InetAddress network, int prefixBits) {
        this.network = Objects.requireNonNull(network, "network");
        this.prefixBits = prefixBits;
        this.maskedNetwork = mask(network.getAddress(), prefixBits);
    }

    /**
     * 解析 CIDR 字符串。
     *
     * @param cidr CIDR 表达式
     * @return 解析后的网段对象
     */
    public static CidrBlock parse(String cidr) {
        if (cidr == null || cidr.isBlank()) {
            throw new IllegalArgumentException("CIDR is blank");
        }
        String s = cidr.trim();
        int slash = s.indexOf('/');
        if (slash <= 0 || slash == s.length() - 1) {
            throw new IllegalArgumentException("Invalid CIDR: " + cidr);
        }
        String ip = s.substring(0, slash).trim();
        String pre = s.substring(slash + 1).trim();
        try {
            InetAddress addr = InetAddress.getByName(ip);
            int bits = Integer.parseInt(pre);
            int maxBits = (addr instanceof Inet4Address) ? 32 : 128;
            if (bits < 0 || bits > maxBits) {
                throw new IllegalArgumentException("Invalid prefix bits in CIDR: " + cidr);
            }
            return new CidrBlock(addr, bits);
        } catch (UnknownHostException | NumberFormatException e) {
            throw new IllegalArgumentException("Invalid CIDR: " + cidr, e);
        }
    }

    /**
     * 判断给定地址是否属于当前网段。
     *
     * @param address 待检查的地址
     * @return 命中网段时返回 {@code true}
     */
    public boolean contains(InetAddress address) {
        if (address == null) return false;
        if ((network instanceof Inet4Address) != (address instanceof Inet4Address)) return false;
        if ((network instanceof Inet6Address) != (address instanceof Inet6Address)) return false;
        byte[] masked = mask(address.getAddress(), prefixBits);
        return Arrays.equals(maskedNetwork, masked);
    }

    /**
     * 根据前缀位数对地址进行掩码处理。
     */
    private static byte[] mask(byte[] addr, int prefixBits) {
        byte[] out = Arrays.copyOf(addr, addr.length);
        int fullBytes = prefixBits / 8;
        int remBits = prefixBits % 8;

        for (int i = fullBytes + (remBits > 0 ? 1 : 0); i < out.length; i++) {
            out[i] = 0;
        }
        if (remBits > 0 && fullBytes < out.length) {
            int mask = 0xFF << (8 - remBits);
            out[fullBytes] = (byte) (out[fullBytes] & mask);
        }
        return out;
    }

    @Override
    public String toString() {
        return network.getHostAddress() + "/" + prefixBits;
    }
}

