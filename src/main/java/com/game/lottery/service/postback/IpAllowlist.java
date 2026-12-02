package com.game.lottery.service.postback;

import org.springframework.security.web.util.matcher.IpAddressMatcher;

import java.util.List;
import java.util.regex.Pattern;

/**
 * Per-network source IP allowlist (spec 7.6 step 5): literal IPv4/IPv6 addresses or CIDR ranges. Entries are checked
 * against a literal-address regex before they reach {@link IpAddressMatcher}, which would otherwise resolve host
 * names (DNS lookup).
 */
public final class IpAllowlist {

    private static final String IPV4_OCTET = "(?:25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)";
    private static final Pattern LITERAL_IP_OR_CIDR = Pattern.compile(
            "^(?:" + IPV4_OCTET + "(?:\\." + IPV4_OCTET + "){3}|[0-9A-Fa-f:]*:[0-9A-Fa-f:.]*)(?:/\\d{1,3})?$");

    private IpAllowlist() {
    }

    /** {@code true} for a literal IPv4/IPv6 address or CIDR range that {@link IpAddressMatcher} accepts. */
    public static boolean isLiteralIpOrCidr(String entry) {
        return toMatcher(entry) != null;
    }

    /** Empty allowlist = any source; otherwise the remote IP must match one entry. */
    public static boolean isAllowed(List<String> allowedIps, String remoteIp) {
        if (allowedIps == null || allowedIps.isEmpty()) {
            return true;
        }
        if (remoteIp == null || remoteIp.isBlank()) {
            return false;
        }
        for (String entry : allowedIps) {
            IpAddressMatcher matcher = toMatcher(entry);
            if (matcher != null && matches(matcher, remoteIp)) {
                return true;
            }
        }
        return false;
    }

    private static IpAddressMatcher toMatcher(String entry) {
        if (entry == null || !LITERAL_IP_OR_CIDR.matcher(entry).matches()) {
            return null;
        }
        try {
            return new IpAddressMatcher(entry);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static boolean matches(IpAddressMatcher matcher, String remoteIp) {
        try {
            return matcher.matches(remoteIp);
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }
}
