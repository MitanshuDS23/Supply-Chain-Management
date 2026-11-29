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
 * Finds the client IP of a request (used as the rate-limit key and in the access log).
 *
 * <p>Anyone can write an {@code X-Real-IP} or {@code X-Forwarded-For} header, so these headers are believed
 * only when the request comes straight from one of the configured trusted proxies (for example the frontend
 * nginx). Then the client is {@code X-Real-IP} if it holds an IP address, else the right-most
 * {@code X-Forwarded-For} element (the one the trusted proxy added). In every other case the address of the
 * TCP connection is the client. Values that are not IP addresses are ignored; no DNS lookups are made.
 */
public final class ClientIpResolver {

    public static final String X_REAL_IP = "X-Real-IP";
    public static final String X_FORWARDED_FOR = "X-Forwarded-For";

    /** What the deprecated {@code gateway.rate-limit.trust-forwarded-for=true} trusts: private and loopback networks. */
    public static final List<String> PRIVATE_NETWORKS = List.of(
            "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "127.0.0.0/8", "::1/128", "fc00::/7");

    private static final Pattern IPV4 = Pattern.compile("\\d{1,3}(?:\\.\\d{1,3}){3}");
    private static final Pattern IPV4_WITH_PORT = Pattern.compile("(\\d{1,3}(?:\\.\\d{1,3}){3}):\\d{1,5}");
    /** Hex digits, ':' and '.' only, starting with a hex digit or ':' so InetAddress never treats it as a host name. */
    private static final Pattern IPV6 = Pattern.compile("[0-9A-Fa-f:][0-9A-Fa-f:.]*");
    private static final Pattern BRACKETED = Pattern.compile("\\[([0-9A-Fa-f:.]+)](?::\\d{1,5})?");
    private static final int MAX_LITERAL_LENGTH = 64;

    private final List<String> trustedSpecs;
    private final List<Cidr> trustedProxies;

    /** @param trustedProxies IP addresses or CIDR ranges, e.g. {@code 172.28.0.10}, {@code 10.0.0.0/8}, {@code fd00::/8} */
    public ClientIpResolver(Collection<String> trustedProxies) {
        List<String> specs = new ArrayList<>();
        List<Cidr> ranges = new ArrayList<>();
        for (String entry : trustedProxies) {
            if (entry != null && !entry.isBlank()) {
                ranges.add(Cidr.parse(entry.trim()));
                specs.add(entry.trim());
            }
        }
        this.trustedSpecs = List.copyOf(specs);
        this.trustedProxies = List.copyOf(ranges);
    }

    /** The configured proxies, plus the private and loopback networks if {@code trustPrivateNetworks} is set. */
    public static ClientIpResolver of(Collection<String> trustedProxies, boolean trustPrivateNetworks) {
        List<String> all = new ArrayList<>(trustedProxies);
        if (trustPrivateNetworks) {
            all.addAll(PRIVATE_NETWORKS);
        }
        return new ClientIpResolver(all);
    }

    /** Forwarding headers are ignored: the TCP peer is always the client. */
    public static ClientIpResolver trustingNobody() {
        return new ClientIpResolver(List.of());
    }

    public boolean hasTrustedProxies() {
        return !trustedProxies.isEmpty();
    }

    /** The trusted proxies as configured (addresses and CIDR ranges). */
    public List<String> trustedProxies() {
        return trustedSpecs;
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
        for (Cidr range : trustedProxies) {
            if (range.contains(bytes)) {
                return true;
            }
        }
        return false;
    }

    /** X-Real-IP if it is an IP address, else the right-most X-Forwarded-For element if that is one, else null. */
    static InetAddress forwardedClient(HttpHeaders headers) {
        InetAddress realIp = parseAddress(rightMost(headers.get(X_REAL_IP)));
        return realIp != null ? realIp : parseAddress(rightMost(headers.get(X_FORWARDED_FOR)));
    }

    /** Last comma-separated element of the last header line (a proxy appends its hop at the end). */
    private static String rightMost(List<String> values) {
        if (values == null || values.isEmpty()) {
            return null;
        }
        String last = values.get(values.size() - 1);
        return last == null ? null : last.substring(last.lastIndexOf(',') + 1);
    }

    /**
     * Parses an IPv4 or IPv6 literal, optionally bracketed and/or with a port ({@code 1.2.3.4:5678},
     * {@code [2001:db8::1]:443}). Returns null for anything else; never resolves host names.
     */
    static InetAddress parseAddress(String raw) {
        if (raw == null) {
            return null;
        }
        String text = raw.trim();
        if (text.isEmpty() || text.length() > MAX_LITERAL_LENGTH) {
            return null;
        }
        // Drop the brackets and/or the port: "[2001:db8::1]:443" -> "2001:db8::1", "1.2.3.4:5678" -> "1.2.3.4"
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
        boolean looksLikeIpv6 = text.indexOf(':') >= 0 && IPV6.matcher(text).matches();
        if (!looksLikeIpv6) {
            return null;
        }
        try {
            return InetAddress.getByName(text); // a literal: no DNS lookup (it starts with a hex digit or ':')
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

    /** Address bytes, with IPv4-mapped IPv6 addresses (::ffff:a.b.c.d) reduced to their IPv4 form. */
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

    /** An IPv4 or IPv6 network; a plain address is a /32 or /128. */
    private static final class Cidr {
        private final byte[] network;
        private final int prefixLength;

        private Cidr(byte[] network, int prefixLength) {
            this.network = network;
            this.prefixLength = prefixLength;
        }

        static Cidr parse(String spec) {
            int slash = spec.indexOf('/');
            String addressPart = slash >= 0 ? spec.substring(0, slash) : spec;
            if (addressPart.startsWith("[") && addressPart.endsWith("]")) {
                addressPart = addressPart.substring(1, addressPart.length() - 1);
            }
            InetAddress address = addressPart.length() <= MAX_LITERAL_LENGTH ? parseLiteral(addressPart) : null;
            if (address == null) {
                throw invalid(spec);
            }
            byte[] bytes = normalized(address);
            int maxPrefix = bytes.length * 8;
            int prefix = maxPrefix;
            if (slash >= 0) {
                String bits = spec.substring(slash + 1);
                if (!bits.matches("\\d{1,3}") || Integer.parseInt(bits) > maxPrefix) {
                    throw invalid(spec);
                }
                prefix = Integer.parseInt(bits);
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
            int mask = (0xFF << (8 - remainingBits)) & 0xFF;
            return (address[fullBytes] & mask) == (network[fullBytes] & mask);
        }
    }
}
