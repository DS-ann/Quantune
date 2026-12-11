package com.dsann.music.update;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class VersionUtils {

    private static final Pattern VERSION_PATTERN =
            Pattern.compile("^[vV]?(\\d+)\\.(\\d+)\\.(\\d+)$");

    private VersionUtils() {
    }

    public static boolean isValidVersion(String value) {
        return parse(value) != null;
    }

    public static boolean isNewer(String remoteVersion, String localVersion) {
        return compareVersions(remoteVersion, localVersion) > 0;
    }

    public static boolean isSameVersion(String first, String second) {
        return compareVersions(first, second) == 0
                && isValidVersion(first)
                && isValidVersion(second);
    }

    public static int compareVersions(String first, String second) {
        int[] firstParts = parse(first);
        int[] secondParts = parse(second);
        if (firstParts == null || secondParts == null) return 0;

        for (int i = 0; i < 3; i++) {
            if (firstParts[i] > secondParts[i]) return 1;
            if (firstParts[i] < secondParts[i]) return -1;
        }
        return 0;
    }

    private static int[] parse(String value) {
        if (value == null) return null;
        Matcher matcher = VERSION_PATTERN.matcher(value.trim());
        if (!matcher.matches()) return null;

        try {
            return new int[] {
                    Integer.parseInt(matcher.group(1)),
                    Integer.parseInt(matcher.group(2)),
                    Integer.parseInt(matcher.group(3))
            };
        } catch (NumberFormatException ignored) {
            return null;
        }
    }
}
