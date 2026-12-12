// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.harness.runtime.run;

/** Pure helpers for bounded host-init retry decisions and safe error text. */
final class SessionInitFailurePolicy {

    static final int MAX_INIT_ATTEMPTS = 3;
    private static final String BASE_REASON = "Agent initialization failed on all available hosts";
    private static final int MAX_DETAIL_LENGTH = 160;

    private SessionInitFailurePolicy() {}

    /** Terminal reason with a short, redacted host-supplied cause. */
    static String terminalReason(String message) {
        String detail = sanitize(message);
        return detail.isBlank() ? BASE_REASON + "." : BASE_REASON + ": " + detail;
    }

    private static String sanitize(String message) {
        if (message == null || message.isBlank()) {
            return "";
        }
        String sanitized = message
                .replaceAll("(?i)Authorization:\\s*Bearer\\s+\\S+", "")
                .replaceAll("(?i)GIT_CONFIG_VALUE_\\d+\\s*=\\s*\\S*", "")
                .replaceAll("(?i)(https?://)[^/@\\s]+:[^/@\\s]+@", "$1[redacted]@")
                .replaceAll("(?i)(token|password|secret|api[_-]?key)\\s*[=:]\\s*\\S+", "$1=[redacted]")
                .replaceAll("\\s+", " ")
                .replaceAll("[\\s;:,.-]+$", "")
                .trim();
        return sanitized.length() > MAX_DETAIL_LENGTH
                ? sanitized.substring(0, MAX_DETAIL_LENGTH)
                : sanitized;
    }
}
