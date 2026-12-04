package com.example.gateway.filter;

import org.springframework.http.HttpHeaders;
import org.springframework.http.server.reactive.ServerHttpRequest;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds the client IP (the rate-limit key, also in the access log). Anyone can write X-Real-IP / X-Forwarded-For,
 * so they count only from a trusted proxy (for example the frontend nginx): X-Real-IP first, else the right-most
 * X-Forwarded-For entry (the one the proxy added). Otherwise the TCP peer is the client. Only IP addresses count;
 * no DNS lookups are made.
 */
public final class ClientIpResolver {

    public static final String X_REAL_IP = "X-Real-IP";
    public static final String X_FORWARDED_FOR = "X-Forwarded-For";

    /** Trusted by the deprecated gateway.rate-limit.trust-forwarded-for=true. */
    public static final List<String> PRIVATE_NETWORKS = List.of(
            "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "127.0.0.0/8", "::1/128", "fc00::/7");

    /** For example 203.0.113.5 (ipv4() checks that each number is 0-255). */
    private static final Pattern IPV4 = Pattern.compile("\\d{1,3}(?:\\.\\d{1,3}){3}");
    /** For example 203.0.113.5:443; group 1 is the address. */
    private static final Pattern IPV4_WITH_PORT = Pattern.compile("(\\d{1,3}(?:\\.\\d{1,3}){3}):\\d{1,5}");
    /** Hex digits, ':' and '.' only, starting with a hex digit or ':' so InetAddress never treats it as a host name. */
    private static final Pattern IPV6 = Pattern.compile("[0-9A-Fa-f:][0-9A-Fa-f:.]*");
    /** For example [2001:db8::1]:443 (the port is optional); group 1 is the address. */
    private static final Pattern BRACKETED = Pattern.compile("\\[([0-9A-Fa-f:.]+)](?::\\d{1,5})?");
    /** No IP address is this long: longer text is refused right away. */
    private static final int MAX_LITERAL_LENGTH = 64;

    private final List<String> trustedProxyTexts;
    private final List<Cidr> trustedProxyRanges;

    /** @param trustedProxies IP addresses or CIDR ranges, for example 172.28.0.10, 10.0.0.0/8 or fd00::/8 */
    public ClientIpResolver(Collection<String> trustedProxies) {
        List<String> texts = new ArrayList<>();
        List<Cidr> ranges = new ArrayList<>();
        for (String entry : trustedProxies) {
            if (entry != null && !entry.isBlank()) {
                ranges.add(Cidr.parse(entry.trim()));
                texts.add(entry.trim());
            }
        }
        this.trustedProxyTexts = List.copyOf(texts);
        this.trustedProxyRanges = List.copyOf(ranges);
    }

    /** Adds the private and loopback networks when trustPrivateNetworks is true. */
    public static ClientIpResolver of(Collection<String> trustedProxies, boolean trustPrivateNetworks) {
        List<String> all = new ArrayList<>(trustedProxies);
        if (trustPrivateNetworks) {
            all.addAll(PRIVATE_NETWORKS);
        }
        return new ClientIpResolver(all);
    }

    /** The TCP peer is always the client. */
    public static ClientIpResolver trustingNobody() {
        return new ClientIpResolver(List.of());
    }

    public boolean hasTrustedProxies() {
        return !trustedProxyRanges.isEmpty();
    }

    public List<String> trustedProxies() {
        return trustedProxyTexts;
    }

    public String resolve(ServerHttpRequest request) {
        InetSocketAddress remote = request.getRemoteAddress();
        if (remote == null) {
            return "unknown";
        }
        InetAddress peer = remote.getAddress();
        if (peer == null) {
            return remote.getHostString();
        }
        if (isTrustedProxy(peer)) {
            InetAddress client = forwardedClient(request.getHeaders());
            if (client != null) {
                return client.getHostAddress();
            }
        }
        return peer.getHostAddress();
    }

    boolean isTrustedProxy(InetAddress address) {
        byte[] bytes = normalized(address);
        for (Cidr range : trustedProxyRanges) {
            if (range.contains(bytes)) {
                return true;
            }
        }
        return false;
    }

    static InetAddress forwardedClient(HttpHeaders headers) {
        InetAddress realIp = parseAddress(rightMost(headers.get(X_REAL_IP)));
        if (realIp != null) {
            return realIp;
        }
        return parseAddress(rightMost(headers.get(X_FORWARDED_FOR)));
    }

    /** A proxy appends its hop at the end of the last line. */
    private static String rightMost(List<String> values) {
        if (values == null || values.isEmpty()) {
            return null;
        }
        String lastLine = values.get(values.size() - 1);
        if (lastLine == null) {
            return null;
        }
        // No comma: lastIndexOf gives -1, so the whole line is returned.
        int lastComma = lastLine.lastIndexOf(',');
        return lastLine.substring(lastComma + 1);
    }

    /** An IPv4 or IPv6 address, maybe with brackets and/or a port; null for anything else (no DNS lookup). */
    static InetAddress parseAddress(String raw) {
        if (raw == null) {
            return null;
        }
        String text = raw.trim();
        if (text.isEmpty() || text.length() > MAX_LITERAL_LENGTH) {
            return null;
        }
        // "[2001:db8::1]:443" -> "2001:db8::1", "1.2.3.4:5678" -> "1.2.3.4"
        Matcher bracketed = BRACKETED.matcher(text);
        Matcher ipv4WithPort = IPV4_WITH_PORT.matcher(text);
        if (bracketed.matches()) {
            text = bracketed.group(1);
        } else if (ipv4WithPort.matches()) {
            text = ipv4WithPort.group(1);
        }
        return parseLiteral(text);
    }

    /** A bare IPv4 or IPv6 literal (no brackets, port or zone), else null. */
    private static InetAddress parseLiteral(String text) {
        if (IPV4.matcher(text).matches()) {
            return ipv4(text);
        }
        boolean looksLikeIpv6 = text.contains(":") && IPV6.matcher(text).matches();
        if (!looksLikeIpv6) {
            return null;
        }
        try {
            return InetAddress.getByName(text); // a literal, so no DNS lookup
        } catch (UnknownHostException | IllegalArgumentException e) {
            return null;
        }
    }

    private static InetAddress ipv4(String text) {
        String[] parts = text.split("\\.");
        byte[] bytes = new byte[4];
        for (int i = 0; i < 4; i++) {
            int octet = Integer.parseInt(parts[i]);
            if (octet > 255) {
                return null;
            }
            bytes[i] = (byte) octet;
        }
        try {
            return InetAddress.getByAddress(bytes);
        } catch (UnknownHostException e) {
            return null;
        }
    }

    /** IPv4-mapped IPv6 addresses (::ffff:a.b.c.d) become their 4 IPv4 bytes. */
    private static byte[] normalized(InetAddress address) {
        byte[] bytes = address.getAddress();
        if (address instanceof Inet6Address && bytes.length == 16 && isIpv4Mapped(bytes)) {
            return Arrays.copyOfRange(bytes, 12, 16);
        }
        return bytes;
    }

    private static boolean isIpv4Mapped(byte[] bytes) {
        for (int i = 0; i < 10; i++) {
            if (bytes[i] != 0) {
                return false;
            }
        }
        return bytes[10] == (byte) 0xff && bytes[11] == (byte) 0xff;
    }

    /**
     * An IP range (CIDR), for example 10.0.0.0/8: every address whose first 8 bits are those of 10.0.0.0.
     * A plain address is a range of one (/32 for IPv4, /128 for IPv6).
     */
    private static final class Cidr {
        private final byte[] network;
        private final int prefixLength;

        private Cidr(byte[] network, int prefixLength) {
            this.network = network;
            this.prefixLength = prefixLength;
        }

        static Cidr parse(String spec) {
            // "10.0.0.0/8" -> address "10.0.0.0" and prefix "8"
            int slash = spec.indexOf('/');
            String addressPart = spec;
            if (slash >= 0) {
                addressPart = spec.substring(0, slash);
            }
            if (addressPart.startsWith("[") && addressPart.endsWith("]")) {
                addressPart = addressPart.substring(1, addressPart.length() - 1);
            }
            InetAddress address = null;
            if (addressPart.length() <= MAX_LITERAL_LENGTH) {
                address = parseLiteral(addressPart);
            }
            if (address == null) {
                throw invalid(spec);
            }
            byte[] bytes = normalized(address);
            int maxPrefix = bytes.length * 8;
            if (slash < 0) {
                return new Cidr(bytes, maxPrefix);
            }
            String prefixText = spec.substring(slash + 1);
            if (!prefixText.matches("\\d{1,3}")) {
                throw invalid(spec);
            }
            int prefix = Integer.parseInt(prefixText);
            if (prefix > maxPrefix) {
                throw invalid(spec);
            }
            return new Cidr(bytes, prefix);
        }

        private static IllegalArgumentException invalid(String spec) {
            return new IllegalArgumentException("Invalid trusted proxy '" + spec
                    + "': expected an IP address or CIDR range such as 172.28.0.10, 10.0.0.0/8 or fd00::/8");
        }

        boolean contains(byte[] address) {
            if (address.length != network.length) {
                return false;
            }
            // Example /12: the whole first byte, then the top 4 bits of the second byte.
            int fullBytes = prefixLength / 8;
            for (int i = 0; i < fullBytes; i++) {
                if (address[i] != network[i]) {
                    return false;
                }
            }
            int remainingBits = prefixLength % 8;
            if (remainingBits == 0) {
                return true;
            }
            // For 4 bits the mask is 11110000.
            int mask = (0xFF << (8 - remainingBits)) & 0xFF;
            return (address[fullBytes] & mask) == (network[fullBytes] & mask);
        }
    }
}
