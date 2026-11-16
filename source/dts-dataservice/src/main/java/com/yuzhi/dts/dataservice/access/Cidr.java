package com.yuzhi.dts.dataservice.access;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.regex.Pattern;

/**
 * An IPv4/IPv6 network. Only IP literals are accepted (no DNS lookups). Whole-internet ranges
 * ({@code 0.0.0.0/0}, {@code ::/0}) are rejected because they would disable the allowlist.
 */
public final class Cidr {

    private static final Pattern IPV4 = Pattern.compile("^(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)(\\.(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)){3}$");
    private static final Pattern IPV6 = Pattern.compile("^[0-9A-Fa-f:.]{2,45}$");

    private final byte[] network;
    private final int prefix;
    private final String canonical;

    private Cidr(byte[] network, int prefix, String canonical) {
        this.network = network;
        this.prefix = prefix;
        this.canonical = canonical;
    }

    /** Parses {@code 10.1.2.3}, {@code 10.1.2.0/24} or an IPv6 equivalent; throws IllegalArgumentException. */
    public static Cidr parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("empty");
        }
        String value = raw.trim();
        String address = value;
        Integer prefix = null;
        int slash = value.indexOf('/');
        if (slash >= 0) {
            address = value.substring(0, slash);
            String bits = value.substring(slash + 1);
            if (!bits.matches("\\d{1,3}")) {
                throw new IllegalArgumentException("prefix");
            }
            prefix = Integer.parseInt(bits);
        }
        byte[] bytes = literal(address);
        int maxBits = bytes.length * 8;
        int bits = prefix == null ? maxBits : prefix;
        if (bits < 1 || bits > maxBits) {
            throw new IllegalArgumentException("prefix");
        }
        byte[] masked = mask(bytes, bits);
        String canonical;
        try {
            canonical = InetAddress.getByAddress(masked).getHostAddress() + "/" + bits;
        } catch (UnknownHostException ex) {
            throw new IllegalArgumentException("address");
        }
        return new Cidr(masked, bits, canonical);
    }

    public boolean matches(String ip) {
        if (ip == null || ip.isBlank()) {
            return false;
        }
        byte[] candidate;
        try {
            candidate = literal(ip.trim());
        } catch (IllegalArgumentException ex) {
            return false;
        }
        if (candidate.length != network.length) {
            candidate = ipv4MappedToIpv4(candidate, network.length);
            if (candidate == null) {
                return false;
            }
        }
        byte[] masked = mask(candidate, prefix);
        return java.util.Arrays.equals(masked, network);
    }

    public String canonical() {
        return canonical;
    }

    @Override
    public String toString() {
        return canonical;
    }

    private static byte[] literal(String address) {
        boolean v4 = IPV4.matcher(address).matches();
        boolean v6 = !v4 && address.indexOf(':') >= 0 && IPV6.matcher(address).matches();
        if (!v4 && !v6) {
            throw new IllegalArgumentException("address");
        }
        try {
            // Literal-only input (validated above), so this never performs a DNS lookup.
            // Java returns "::ffff:a.b.c.d" as a 4-byte Inet4Address.
            return InetAddress.getByName(address).getAddress();
        } catch (UnknownHostException ex) {
            throw new IllegalArgumentException("address");
        }
    }

    private static byte[] ipv4MappedToIpv4(byte[] candidate, int wantedLength) {
        if (wantedLength == 4 && candidate.length == 16) {
            for (int i = 0; i < 10; i++) {
                if (candidate[i] != 0) {
                    return null;
                }
            }
            if ((candidate[10] & 0xff) != 0xff || (candidate[11] & 0xff) != 0xff) {
                return null;
            }
            return new byte[] { candidate[12], candidate[13], candidate[14], candidate[15] };
        }
        return null;
    }

    private static byte[] mask(byte[] bytes, int bits) {
        byte[] out = bytes.clone();
        for (int i = 0; i < out.length; i++) {
            int remaining = bits - i * 8;
            if (remaining >= 8) {
                continue;
            }
            if (remaining <= 0) {
                out[i] = 0;
            } else {
                out[i] = (byte) (out[i] & (0xff << (8 - remaining)));
            }
        }
        return out;
    }
}
