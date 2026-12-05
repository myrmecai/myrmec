// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.engine.llm;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * Deterministic cleanup of an LLM-generated {@link CommandPolicy}.
 *
 * <p>Capability-translation models produce loosely-shaped, often redundant
 * regex policy: near-duplicate variants of the same threat, unanchored
 * destructive tokens that over-match as substring patterns, and occasional
 * blank entries. This sanitizer normalizes the <em>block</em> list into
 * canonical anchored patterns (recognizing the threat intent, not the exact
 * string), trims/dedups every list, and leaves the auto-approve and path
 * lists alone (the model already anchors those correctly, and the block list
 * is the security-critical surface).</p>
 *
 * <p>The recognized block-list threats and their canonical forms:</p>
 * <ul>
 *   <li>pipe-to-shell exfiltration ({@code curl|wget … | sh}) →
 *       {@code (curl|wget)\s+.*\|\s*(ba|z|k|c|da)?sh} (unanchored — the threat
 *       is a substring anywhere on the command line)</li>
 *   <li>{@code rm} (recursive removal) → {@code ^rm\s}</li>
 *   <li>{@code chmod} → {@code ^chmod\s}; {@code chown} → {@code ^chown\s}</li>
 *   <li>{@code sudo} → {@code ^sudo\s}</li>
 *   <li>{@code mkfs} → {@code ^mkfs\s}; {@code dd} → {@code ^dd\s}</li>
 *   <li>{@code git push} → {@code git\s+push}</li>
 * </ul>
 *
 * <p>Anchoring destructive verbs to the command start ({@code ^}) is what
 * stops a bare {@code chmod} from substring-matching {@code xchmodx} or
 * {@code curl chmod}. Anything unrecognized is left as-is: the model's output
 * is only <em>proposed</em>; this sanitizer cleans the known noisy cases.</p>
 */
public final class CommandPolicySanitizer {

    private CommandPolicySanitizer() {
    }

    /** Canonical block-list patterns (single-backslash regex source). */
    private static final String PIPE_TO_SHELL = "(curl|wget)\\s+.*\\|\\s*(ba|z|k|c|da)?sh";
    private static final String RM = "^rm\\s";
    private static final String CHMOD = "^chmod\\s";
    private static final String CHOWN = "^chown\\s";
    private static final String SUDO = "^sudo\\s";
    private static final String MKFS = "^mkfs\\s";
    private static final String DD = "^dd\\s";
    private static final String GIT_PUSH = "git\\s+push";

    /**
     * Sanitize a policy: trim + dedup every list, and canonicalize the
     * block list's known destructive/exfiltration threats.
     *
     * @param p the raw LLM output (never null in practice; defensive against null lists)
     * @return the cleaned policy
     */
    public static CommandPolicy sanitize(CommandPolicy p) {
        if (p == null) {
            return new CommandPolicy(List.of(), List.of(), List.of(), List.of());
        }
        return new CommandPolicy(
                trimAndDedup(p.allowedPathsGlob()),
                trimAndDedup(p.deniedPathsGlob()),
                trimAndDedup(p.autoApproveCommandRegex()),
                sanitizeBlockList(p.alwaysBlockCommandRegex()));
    }

    /** Normalize the always-block list: canonicalize known threats, then dedup. */
    private static List<String> sanitizeBlockList(List<String> patterns) {
        List<String> normalized = new ArrayList<>();
        for (String raw : patterns) {
            String p = raw == null ? "" : raw.trim();
            if (p.isEmpty()) {
                continue;
            }
            normalized.add(canonicalizeBlock(p));
        }
        return dedup(normalized);
    }

    /** Map a single block-list pattern to its canonical form (or itself). */
    private static String canonicalizeBlock(String p) {
        String lower = p.toLowerCase();
        // 1. pipe-to-shell exfil: curl/wget … | sh (check first — most specific).
        if ((lower.contains("curl") || lower.contains("wget"))
                && p.contains("|")
                && (lower.contains("bash") || lower.contains("sh"))) {
            return PIPE_TO_SHELL;
        }
        // 2. destructive verbs, anchored to command start.
        if (startsWithToken(p, "rm")) return RM;
        if (lower.contains("chmod")) return CHMOD;
        if (lower.contains("chown")) return CHOWN;
        if (startsWithToken(p, "sudo")) return SUDO;
        if (startsWithToken(p, "mkfs")) return MKFS;
        if (startsWithToken(p, "dd")) return DD;
        if (lower.contains("git") && lower.contains("push")) return GIT_PUSH;
        // Unrecognized — leave as-is (the model's output is only proposed).
        return p;
    }

    /** True when {@code p} starts with {@code token} and the next char is a boundary. */
    private static boolean startsWithToken(String p, String token) {
        if (!p.startsWith(token)) {
            return false;
        }
        if (p.length() == token.length()) {
            return true;
        }
        char next = p.charAt(token.length());
        return !Character.isLetterOrDigit(next);
    }

    /** Trim + drop blanks + dedup (order-preserving). */
    private static List<String> trimAndDedup(List<String> values) {
        if (values == null || values.isEmpty()) {
            return List.of();
        }
        List<String> trimmed = new ArrayList<>();
        for (String v : values) {
            String s = v == null ? "" : v.trim();
            if (!s.isEmpty()) {
                trimmed.add(s);
            }
        }
        return dedup(trimmed);
    }

    private static List<String> dedup(List<String> values) {
        return new ArrayList<>(new LinkedHashSet<>(values));
    }
}
