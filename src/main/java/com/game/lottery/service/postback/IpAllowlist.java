package com.game.lottery.service.postback;

import org.springframework.security.web.util.matcher.IpAddressMatcher;

import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Parsing and matching of {@code advertiser_networks.allowed_ips} entries: literal IPv4/IPv6 addresses or CIDR ranges.
 * The single parser for every consumer (network admin validation, the per-network check of spec 7.6 step 5 and the
 * postback rate-limit bypass of 10.3), so they always agree on what an entry means. Entries are checked against a
 * literal-address regex before they reach {@link IpAddressMatcher}, which would otherwise resolve host names (DNS
 * lookup).
 */
public final class IpAllowlist {

    private static final String IPV4_OCTET = "(?:25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)";
    private static final Pattern LITERAL_IP_OR_CIDR = Pattern.compile(
            "^(?:" + IPV4_OCTET + "(?:\\." + IPV4_OCTET + "){3}|[0-9A-Fa-f:]*:[0-9A-Fa-f:.]*)(?:/\\d{1,3})?$");
    private static final int IPV4_BITS = 32;
    private static final int IPV6_BITS = 128;

    private IpAllowlist() {
    }

    /**
     * Parses one entry (surrounding whitespace ignored). Host names, malformed addresses and out-of-range prefixes
     * yield {@link Optional#empty()}; no DNS lookup is ever made.
     */
    public static Optional<IpAddressMatcher> parseEntry(String entry) {
        if (entry == null) {
            return Optional.empty();
        }
        String trimmed = entry.trim();
        if (!LITERAL_IP_OR_CIDR.matcher(trimmed).matches()) {
            return Optional.empty();
        }
        try {
            return Optional.of(new IpAddressMatcher(trimmed));
        } catch (IllegalArgumentException ex) {
            return Optional.empty();
        }
    }

    /** {@code true} for a literal IPv4/IPv6 address or CIDR range that {@link IpAddressMatcher} accepts. */
    public static boolean isLiteralIpOrCidr(String entry) {
        return parseEntry(entry).isPresent();
    }

    /**
     * {@code true} when a literal entry covers a wider range than allowed: its prefix is shorter than
     * {@code minIpv4Prefix} (IPv4 notation) or {@code minIpv6Prefix} (IPv6 notation, IPv4-mapped forms included). A
     * plain address counts as a full-length prefix ({@code /32} or {@code /128}).
     */
    public static boolean isBroaderThan(String entry, int minIpv4Prefix, int minIpv6Prefix) {
        String trimmed = entry.trim();
        boolean ipv6 = trimmed.indexOf(':') >= 0;
        int slash = trimmed.indexOf('/');
        int prefix = slash < 0 ? (ipv6 ? IPV6_BITS : IPV4_BITS) : Integer.parseInt(trimmed.substring(slash + 1));
        return prefix < (ipv6 ? minIpv6Prefix : minIpv4Prefix);
    }

    /** Empty allowlist = any source; otherwise the remote IP must match one parseable entry. */
    public static boolean isAllowed(List<String> allowedIps, String remoteIp) {
        if (allowedIps == null || allowedIps.isEmpty()) {
            return true;
        }
        if (remoteIp == null || remoteIp.isBlank()) {
            return false;
        }
        for (String entry : allowedIps) {
            Optional<IpAddressMatcher> matcher = parseEntry(entry);
            if (matcher.isPresent() && matches(matcher.get(), remoteIp)) {
                return true;
            }
        }
        return false;
    }

    /** Null-safe match that treats an unparseable remote address as "no match". */
    public static boolean matches(IpAddressMatcher matcher, String remoteIp) {
        try {
            return matcher.matches(remoteIp);
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }
}
