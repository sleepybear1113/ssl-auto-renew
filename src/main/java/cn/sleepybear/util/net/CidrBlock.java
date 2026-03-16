package cn.sleepybear.util.net;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.Objects;

/**
 * CIDR block matcher for IPv4/IPv6.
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

    public boolean contains(InetAddress address) {
        if (address == null) return false;
        if ((network instanceof Inet4Address) != (address instanceof Inet4Address)) return false;
        if ((network instanceof Inet6Address) != (address instanceof Inet6Address)) return false;
        byte[] masked = mask(address.getAddress(), prefixBits);
        return Arrays.equals(maskedNetwork, masked);
    }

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

