package org.starloco.locos.bot;

import org.starloco.locos.kernel.Constant;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * Reglages a chaud du compagnon / mercenaire PNJ (/compagnon), lus depuis la
 * section "companion" de server.json (ServerSettings).
 */
public final class CompanionSettings {
    private static volatile boolean enabled = true;
    private static volatile int maxActive = 100;
    private static volatile int levelOffset = 0;
    private static volatile Set<Integer> allowedClasses = Collections.singleton(Constant.CLASS_ENIRIPSA);

    private CompanionSettings() {
    }

    public static boolean isEnabled() {
        return enabled;
    }

    public static void setEnabled(boolean value) {
        enabled = value;
    }

    public static int getMaxActive() {
        return maxActive;
    }

    public static void setMaxActive(int value) {
        maxActive = Math.max(1, Math.min(1000, value));
    }

    public static int getLevelOffset() {
        return levelOffset;
    }

    public static void setLevelOffset(int value) {
        levelOffset = Math.max(-199, Math.min(199, value));
    }

    public static void setAllowedClasses(String csv) {
        Set<Integer> ids = new HashSet<>();
        if (csv != null) {
            for (String part : csv.split("[,;\\s]+")) {
                String token = part.trim();
                if (token.isEmpty()) {
                    continue;
                }
                try {
                    int id = Integer.parseInt(token);
                    if (id >= 1 && id <= 12) {
                        ids.add(id);
                    }
                } catch (NumberFormatException ignored) {
                }
            }
        }
        allowedClasses = Collections.unmodifiableSet(ids);
    }

    public static Set<Integer> getAllowedClasses() {
        return allowedClasses;
    }

    public static boolean isClassAllowed(int classe) {
        return allowedClasses.contains(classe);
    }

    /** Classes pour lesquelles un compagnon est reellement implemente. */
    public static boolean isClassSupported(int classe) {
        return classe == Constant.CLASS_ENIRIPSA;
    }

    public static String describe() {
        return String.format("enabled=%s, maxActive=%d, levelOffset=%d, allowedClasses=%s",
                enabled, maxActive, levelOffset, allowedClasses);
    }
}
