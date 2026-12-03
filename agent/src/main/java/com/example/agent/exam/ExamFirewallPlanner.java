package com.example.agent.exam;

import java.math.BigInteger;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * 시험용 인터넷 차단의 방화벽 차단 범위를 계산한다.
 * <p>
 * Windows 방화벽은 차단 규칙을 허용 규칙보다 먼저 적용하므로, 기존 허용 규칙을 건드리지 않고
 * "허용 목록을 뺀 나머지 전체 주소"를 차단하는 규칙만 추가한다. IPv4는 전체 공간,
 * IPv6는 인터넷 주소 공간인 2000::/3을 대상으로 한다.
 * </p>
 */
public final class ExamFirewallPlanner {

    /** 이름 해석 없이 처리할 수 있는 숫자 주소만 받는다. */
    private static final Pattern IPV4 = Pattern.compile("^\\d{1,3}(\\.\\d{1,3}){3}$");
    private static final Pattern IPV6 = Pattern.compile("^[0-9a-fA-F:.]+$");
    private static final BigInteger IPV4_MAX = BigInteger.ONE.shiftLeft(32).subtract(BigInteger.ONE);
    private static final BigInteger IPV6_GLOBAL_START = new BigInteger("2000", 16).shiftLeft(112);
    private static final BigInteger IPV6_GLOBAL_END = new BigInteger("4000", 16).shiftLeft(112).subtract(BigInteger.ONE);
    /** 루프백·링크로컬·멀티캐스트·브로드캐스트처럼 인터넷이 아닌 주소는 항상 열어 둔다. */
    private static final List<String> ALWAYS_ALLOWED_V4 = List.of(
            "0.0.0.0/8", "127.0.0.0/8", "169.254.0.0/16", "224.0.0.0/4", "255.255.255.255");
    private static final List<String> PROBE_CANDIDATES = List.of("1.1.1.1", "8.8.8.8", "9.9.9.9");

    private ExamFirewallPlanner() {
    }

    public record Plan(List<String> ipv4BlockRanges, List<String> ipv6BlockRanges, String signature,
                       List<BigInteger[]> blockedV4, List<BigInteger[]> blockedV6) {

        public boolean isBlocked(String address) {
            Range parsed = parse(address);
            if (parsed == null) return false;
            for (BigInteger[] range : parsed.v4 ? blockedV4 : blockedV6) {
                if (parsed.start.compareTo(range[0]) >= 0 && parsed.start.compareTo(range[1]) <= 0) return true;
            }
            return false;
        }

        /** 차단 후 실제로 외부에 나갈 수 없는지 확인할 때 쓸, 허용 목록 밖의 공용 주소. */
        public Optional<String> externalProbe() {
            return PROBE_CANDIDATES.stream().filter(this::isBlocked).findFirst();
        }
    }

    public static Plan plan(Collection<String> allowed) {
        List<Range> v4 = new ArrayList<>();
        List<Range> v6 = new ArrayList<>();
        for (String entry : ALWAYS_ALLOWED_V4) v4.add(parse(entry));
        if (allowed != null) {
            for (String entry : allowed) {
                Range range = parse(entry);
                if (range == null) continue;
                (range.v4 ? v4 : v6).add(range);
            }
        }
        List<BigInteger[]> blockedV4 = complement(v4, BigInteger.ZERO, IPV4_MAX);
        List<BigInteger[]> blockedV6 = complement(v6, IPV6_GLOBAL_START, IPV6_GLOBAL_END);
        List<String> v4Text = blockedV4.stream().map(range -> format(range, true)).toList();
        List<String> v6Text = blockedV6.stream().map(range -> format(range, false)).toList();
        return new Plan(v4Text, v6Text, signature(v4Text, v6Text), blockedV4, blockedV6);
    }

    private record Range(boolean v4, BigInteger start, BigInteger end) {
    }

    private static Range parse(String raw) {
        if (raw == null) return null;
        String value = raw.strip();
        int prefix = -1;
        int slash = value.indexOf('/');
        String address = slash >= 0 ? value.substring(0, slash) : value;
        int zone = address.indexOf('%');
        if (zone >= 0) address = address.substring(0, zone);
        boolean v4 = IPV4.matcher(address).matches();
        boolean v6 = !v4 && address.contains(":") && IPV6.matcher(address).matches();
        if (!v4 && !v6) return null;
        try {
            if (slash >= 0) prefix = Integer.parseInt(value.substring(slash + 1).strip());
            byte[] bytes = InetAddress.getByName(address).getAddress();
            if (v4 != (bytes.length == 4)) return null;
            int bits = bytes.length * 8;
            if (prefix < 0) prefix = bits;
            if (prefix > bits) return null;
            BigInteger number = new BigInteger(1, bytes);
            BigInteger hostMask = BigInteger.ONE.shiftLeft(bits - prefix).subtract(BigInteger.ONE);
            BigInteger start = number.andNot(hostMask);
            return new Range(v4, start, start.or(hostMask));
        } catch (Exception e) {
            return null;
        }
    }

    private static List<BigInteger[]> complement(List<Range> allowed, BigInteger min, BigInteger max) {
        List<Range> sorted = allowed.stream().sorted((a, b) -> a.start.compareTo(b.start)).toList();
        List<BigInteger[]> result = new ArrayList<>();
        BigInteger cursor = min;
        for (Range range : sorted) {
            if (range.end.compareTo(cursor) < 0) continue;
            if (range.start.compareTo(max) > 0) break;
            if (range.start.compareTo(cursor) > 0) result.add(new BigInteger[]{cursor, range.start.subtract(BigInteger.ONE)});
            cursor = range.end.add(BigInteger.ONE);
            if (cursor.compareTo(max) > 0) return result;
        }
        if (cursor.compareTo(max) <= 0) result.add(new BigInteger[]{cursor, max});
        return result;
    }

    private static String format(BigInteger[] range, boolean v4) {
        String start = v4 ? formatV4(range[0]) : formatV6(range[0]);
        if (range[0].equals(range[1])) return start;
        return start + "-" + (v4 ? formatV4(range[1]) : formatV6(range[1]));
    }

    private static String formatV4(BigInteger value) {
        long number = value.longValue();
        return ((number >> 24) & 255) + "." + ((number >> 16) & 255) + "." + ((number >> 8) & 255) + "." + (number & 255);
    }

    /** RFC 5952 축약 표기 (가장 긴 0 묶음 하나를 ::로 줄인다). */
    private static String formatV6(BigInteger value) {
        int[] groups = new int[8];
        for (int i = 0; i < 8; i++) groups[i] = value.shiftRight(16 * (7 - i)).intValue() & 0xffff;
        int bestStart = -1;
        int bestLength = 1;
        for (int i = 0; i < 8; ) {
            if (groups[i] != 0) {
                i++;
                continue;
            }
            int j = i;
            while (j < 8 && groups[j] == 0) j++;
            if (j - i > bestLength) {
                bestStart = i;
                bestLength = j - i;
            }
            i = j;
        }
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < 8; i++) {
            if (i == bestStart) {
                text.append("::");
                i += bestLength - 1;
                continue;
            }
            if (text.length() > 0 && text.charAt(text.length() - 1) != ':') text.append(':');
            text.append(Integer.toHexString(groups[i]));
        }
        return text.toString();
    }

    private static String signature(List<String> v4, List<String> v6) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(String.join(",", v4).getBytes(StandardCharsets.US_ASCII));
            digest.update((byte) '|');
            digest.update(String.join(",", v6).getBytes(StandardCharsets.US_ASCII));
            return HexFormat.of().formatHex(digest.digest()).substring(0, 16);
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
