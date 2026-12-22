package com.game.lottery.service.postback;

import com.game.lottery.service.postback.adapter.InvalidPostbackException;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Strict parsing of a (signed) postback query string (spec 7.2): split on {@code &}, then on the first {@code =},
 * URL-decode name and value with UTF-8 ({@code +} is a space). Percent-decoding is lenient: a {@code %} that does not
 * start a valid {@code %XX} escape is kept literally. A value counts as absent when it is empty or an unreplaced macro
 * such as {@code [%REF%]}, checked on the raw and on the decoded value ({@code [%ACTIVITY:TYPE%]} contains the valid
 * escape {@code %AC}).
 */
public final class QueryParams {

    /** Unreplaced provider macro, e.g. {@code [%REF%]}. */
    private static final Pattern MACRO = Pattern.compile("^\\[%.*%]$");
    private static final int HEX_RADIX = 16;
    static final String REDACTED = "***";

    private final Map<String, List<Value>> values;

    private QueryParams(Map<String, List<Value>> values) {
        this.values = values;
    }

    private record Value(String raw, String decoded) {

        boolean absent() {
            return decoded.isEmpty() || MACRO.matcher(decoded).matches() || MACRO.matcher(raw).matches();
        }
    }

    /** Parses {@code query} (without the leading {@code ?}); {@code null} or empty gives no parameters. */
    public static QueryParams parse(String query) {
        Map<String, List<Value>> values = new LinkedHashMap<>();
        if (query != null && !query.isEmpty()) {
            for (String pair : query.split("&", -1)) {
                if (pair.isEmpty()) {
                    continue;
                }
                int eq = pair.indexOf('=');
                String name = decode(eq < 0 ? pair : pair.substring(0, eq));
                String raw = eq < 0 ? "" : pair.substring(eq + 1);
                values.computeIfAbsent(name, key -> new ArrayList<>()).add(new Value(raw, decode(raw)));
            }
        }
        return new QueryParams(values);
    }

    /** Number of occurrences of {@code name} (absent values included). */
    public int count(String name) {
        List<Value> list = values.get(name);
        return list == null ? 0 : list.size();
    }

    /** Throws when any of the security-relevant {@code names} occurs more than once (rule 2). */
    public void requireAtMostOnce(Collection<String> names) {
        for (String name : names) {
            if (name != null && count(name) > 1) {
                throw new InvalidPostbackException("duplicate parameter " + name);
            }
        }
    }

    /**
     * The value of {@code name}, empty when the parameter is missing, empty or an unreplaced macro (rule 3). Callers
     * check duplicates with {@link #requireAtMostOnce} first; this returns the first value.
     */
    public Optional<String> value(String name) {
        List<Value> list = values.get(name);
        if (list == null || list.isEmpty() || list.get(0).absent()) {
            return Optional.empty();
        }
        return Optional.of(list.get(0).decoded());
    }

    /** All decoded values of {@code name} (absent values included). */
    public List<String> all(String name) {
        return values.getOrDefault(name, List.of()).stream().map(Value::decoded).toList();
    }

    /** {@code query} with the value of every parameter in {@code names} replaced by {@value #REDACTED}. */
    public static String redact(String query, Set<String> names) {
        if (query == null || query.isEmpty() || names.isEmpty()) {
            return query;
        }
        List<String> out = new ArrayList<>();
        for (String pair : query.split("&", -1)) {
            int eq = pair.indexOf('=');
            String rawName = eq < 0 ? pair : pair.substring(0, eq);
            out.add(names.contains(decode(rawName)) ? rawName + "=" + REDACTED : pair);
        }
        return String.join("&", out);
    }

    /** Lenient {@code application/x-www-form-urlencoded} decoding with UTF-8. */
    public static String decode(String raw) {
        if (raw.indexOf('%') < 0 && raw.indexOf('+') < 0) {
            return raw;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream(raw.length());
        int i = 0;
        while (i < raw.length()) {
            char ch = raw.charAt(i);
            if (ch == '+') {
                out.write(' ');
                i++;
            } else if (ch == '%' && i + 2 < raw.length() && isHex(raw.charAt(i + 1)) && isHex(raw.charAt(i + 2))) {
                out.write(Integer.parseInt(raw.substring(i + 1, i + 3), HEX_RADIX));
                i += 3;
            } else {
                byte[] bytes = String.valueOf(ch).getBytes(StandardCharsets.UTF_8);
                if (Character.isHighSurrogate(ch) && i + 1 < raw.length()) {
                    bytes = raw.substring(i, i + 2).getBytes(StandardCharsets.UTF_8);
                    i++;
                }
                out.write(bytes, 0, bytes.length);
                i++;
            }
        }
        return out.toString(StandardCharsets.UTF_8);
    }

    private static boolean isHex(char ch) {
        return (ch >= '0' && ch <= '9') || (ch >= 'a' && ch <= 'f') || (ch >= 'A' && ch <= 'F');
    }
}
