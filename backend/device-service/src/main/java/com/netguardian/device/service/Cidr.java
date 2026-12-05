package com.netguardian.device.service;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** IPv4 CIDR arithmetic used by the discovery guards. */
public record Cidr(long network, int prefix) {

    private static final Pattern IPV4 = Pattern.compile("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$");
    private static final List<Cidr> PRIVATE = List.of(parse("10.0.0.0/8"), parse("172.16.0.0/12"), parse("192.168.0.0/16"));

    public static Long parseIpv4(String ip) {
        if (ip == null) return null;
        Matcher m = IPV4.matcher(ip.trim());
        if (!m.matches()) return null;
        long v = 0;
        for (int i = 1; i <= 4; i++) {
            int part = Integer.parseInt(m.group(i));
            if (part > 255) return null;
            v = v * 256 + part;
        }
        return v;
    }

    public static boolean isValidIpv4(String ip) {
        return parseIpv4(ip) != null;
    }

    /** @return the normalized range (host bits cleared) or null when malformed. */
    public static Cidr parse(String cidr) {
        if (cidr == null) return null;
        String[] parts = cidr.trim().split("/");
        if (parts.length != 2) return null;
        Long ip = parseIpv4(parts[0]);
        int prefix;
        try { prefix = Integer.parseInt(parts[1]); } catch (NumberFormatException e) { return null; }
        if (ip == null || prefix < 0 || prefix > 32) return null;
        long size = 1L << (32 - prefix);
        return new Cidr((ip / size) * size, prefix);
    }

    public long size() {
        return 1L << (32 - prefix);
    }

    /** Usable hosts: network and broadcast excluded except for /31 and /32. */
    public long hostCount() {
        return prefix >= 31 ? size() : size() - 2;
    }

    public long firstHost() {
        return prefix >= 31 ? network : network + 1;
    }

    public boolean contains(Cidr inner) {
        return inner.prefix >= prefix && inner.network >= network && inner.network + inner.size() <= network + size();
    }

    public boolean isPrivate() {
        return PRIVATE.stream().anyMatch(p -> p.contains(this));
    }

    public static String format(long ip) {
        return ((ip >> 24) & 255) + "." + ((ip >> 16) & 255) + "." + ((ip >> 8) & 255) + "." + (ip & 255);
    }

    @Override
    public String toString() {
        return format(network) + "/" + prefix;
    }
}
