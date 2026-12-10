package com.stratum.common.web;

import java.time.Duration;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.stratum.common.error.ErrorCode;
import com.stratum.common.error.StratumException;

/** Parses the {@code window} and {@code bucket} query parameters used by the health and analytics APIs. */
public final class TimeWindows {

    public static final Duration MAX_WINDOW = Duration.ofDays(7);
    private static final Pattern WINDOW = Pattern.compile("(\\d{1,4})([mhd])");

    private TimeWindows() {
    }

    /** {@code 15m}, {@code 1h} or {@code 7d}; between one minute and seven days. */
    public static Duration parse(String value, String parameter) {
        Matcher m = WINDOW.matcher(value == null ? "" : value);
        if (!m.matches()) {
            throw new StratumException(ErrorCode.INVALID_REQUEST, parameter + " must look like 15m, 1h or 7d");
        }
        long n = Long.parseLong(m.group(1));
        Duration window = switch (m.group(2)) {
            case "m" -> Duration.ofMinutes(n);
            case "h" -> Duration.ofHours(n);
            default -> Duration.ofDays(n);
        };
        if (window.isZero() || window.compareTo(MAX_WINDOW) > 0) {
            throw new StratumException(ErrorCode.INVALID_REQUEST, parameter + " must be between 1m and 7d");
        }
        return window;
    }

    public static Duration parse(String value) {
        return parse(value, "window");
    }
}
