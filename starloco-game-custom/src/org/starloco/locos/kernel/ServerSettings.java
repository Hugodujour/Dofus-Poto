package org.starloco.locos.kernel;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.starloco.locos.bot.BotChatAgent;
import org.starloco.locos.bot.CompanionSettings;

import java.io.File;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Surcharges serveur (rates XP/drop, reglages de depart, modes...) editables
 * depuis le panneau web. Le fichier JSON est surveille et applique a chaud
 * aux champs statiques de {@link Config}.
 */
public final class ServerSettings {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final AtomicBoolean STARTED = new AtomicBoolean(false);

    private static volatile File settingsFile;
    private static volatile long lastModified = -1L;
    private static volatile long lastLength = -1L;
    private static volatile JsonNode lastValidRoot;

    private ServerSettings() {
    }

    public static void ensureStarted() {
        if (!STARTED.compareAndSet(false, true)) {
            return;
        }
        settingsFile = resolveFile();
        try {
            loadInitial();
        } catch (Exception e) {
            Main.logger.error("[ServerSettings] Impossible de charger les reglages serveur", e);
        }
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "ServerSettings");
            t.setDaemon(true);
            return t;
        });
        scheduler.scheduleAtFixedRate(() -> {
            try {
                checkReload();
            } catch (Exception e) {
                Main.logger.error("[ServerSettings] Erreur de rechargement", e);
            }
        }, 1500, 1000, TimeUnit.MILLISECONDS);
    }

    private static File resolveFile() {
        String path = System.getenv().getOrDefault("SERVER_SETTINGS_PATH", "server-settings/server.json");
        return new File(path);
    }

    private static void loadInitial() throws Exception {
        File file = settingsFile;
        if (file == null || !file.isFile()) {
            return;
        }
        JsonNode root = MAPPER.readTree(file);
        int applied = apply(root);
        lastValidRoot = root;
        lastModified = file.lastModified();
        lastLength = file.length();
        if (applied > 0) {
            Main.logger.info("[ServerSettings] {} reglage(s) serveur applique(s) depuis {}", applied, file.getAbsolutePath());
        }
    }

    private static void checkReload() {
        File file = settingsFile;
        if (file == null) {
            file = resolveFile();
            settingsFile = file;
        }
        if (!file.isFile()) {
            return;
        }
        long modified = file.lastModified();
        long length = file.length();
        if (modified == lastModified && length == lastLength) {
            return;
        }
        lastModified = modified;
        lastLength = length;

        JsonNode root;
        try {
            root = MAPPER.readTree(file);
        } catch (Exception e) {
            Main.logger.error("[ServerSettings] Fichier JSON invalide, rechargement ignore", e);
            return;
        }
        int applied = apply(root);
        lastValidRoot = root;
        Main.logger.warn("[ServerSettings] Reglages serveur recharges : {} champ(s) applique(s)", applied);
    }

    private static int apply(JsonNode root) {
        if (root == null || !root.isObject()) {
            return 0;
        }
        int applied = 0;

        JsonNode rates = root.path("rates");
        if (rates.isObject()) {
            applied += applyShort(rates, "xp", 0, 32000, v -> Config.rateXp = v);
            applied += applyShort(rates, "drop", 0, 32000, v -> Config.rateDrop = v);
            applied += applyDouble(rates, "prospectThreshold", 0d, 100000d, v -> Config.rateProspectThreshold = v);
            applied += applyShort(rates, "kamas", 0, 32000, v -> Config.rateKamas = v);
            applied += applyShort(rates, "job", 0, 32000, v -> Config.rateJob = v);
            applied += applyShort(rates, "fm", 0, 32000, v -> Config.rateFm = v);
            applied += applyShort(rates, "honor", 0, 32000, v -> Config.rateHonor = v);
        }

        JsonNode character = root.path("character");
        if (character.isObject()) {
            applied += applyInt(character, "startLevel", 1, 200, v -> Config.startLevel = v);
            applied += applyInt(character, "startKamas", 0, 2_000_000_000, v -> Config.startKamas = v);
            applied += applyString(character, "startMessage", 500, v -> Config.startMessage = v);
            applied += applyInt(character, "startMap", -1, 100_000_000, v -> Config.startMap = v);
            applied += applyInt(character, "startCell", -1, 100_000, v -> Config.startCell = v);
        }

        JsonNode gameplay = root.path("gameplay");
        if (gameplay.isObject()) {
            applied += applyInt(gameplay, "limitByIp", -1, 1000, v -> Config.limitByIp = v);
            applied += applyInt(gameplay, "timeByTurn", 1, 300, v -> Constant.TIME_BY_TURN = v * 1000);
            applied += applyBool(gameplay, "maxPets", v -> Config.maxPets = v);
            applied += applyBool(gameplay, "allZaap", v -> Config.allZaap = v);
            applied += applyBool(gameplay, "allEmotes", v -> Config.allEmotes = v);
            applied += applyBool(gameplay, "allowMulePvp", v -> Config.allowMulePvp = v);
            applied += applyBool(gameplay, "subscription", v -> Config.subscription = v);
            applied += applyBool(gameplay, "resetLimit", v -> Config.resetLimit = v);
            applied += applyBool(gameplay, "autoReboot", v -> Config.autoReboot = v);
        }

        JsonNode modes = root.path("modes");
        if (modes.isObject()) {
            applied += applyBool(modes, "christmas", v -> Config.modeChristmas = v);
            applied += applyBool(modes, "halloween", v -> Config.modeHalloween = v);
            applied += applyBool(modes, "heroic", v -> Config.modeHeroic = v);
            applied += applyBool(modes, "event", v -> Config.modeEvent = v);
            applied += applyInt(modes, "timeBetweenEvent", 1, 86400, v -> Config.timeBetweenEvent = v);
        }

        JsonNode botChat = root.path("botChat");
        if (botChat.isObject()) {
            BotChatAgent agent = BotChatAgent.getInstance();
            applied += applyBool(botChat, "enabled", agent::setEnabled);
            applied += applyString(botChat, "url", 300, agent::setUrl);
            applied += applyString(botChat, "model", 120, agent::setModel);
            applied += applyInt(botChat, "timeoutMs", 1000, 60000, agent::setTimeoutMs);
            applied += applyInt(botChat, "cooldownMs", 0, 60000, v -> agent.setCooldownMs(v));
            applied += applyInt(botChat, "gpuLayers", 0, 200, agent::setGpuLayers);
            applied += applyInt(botChat, "maxChars", 40, 500, agent::setMaxChars);
            applied += applyInt(botChat, "contextLines", 0, 12, agent::setContextLines);
            applied += applyInt(botChat, "memoryTurns", 0, 20, agent::setMemoryTurns);
            applied += applyInt(botChat, "memoryMinutes", 1, 240, agent::setMemoryMinutes);
            applied += applyInt(botChat, "replyDelayMinMs", 3000, 30000, agent::setReplyDelayMinMs);
            applied += applyInt(botChat, "replyDelayMaxMs", 3000, 30000, agent::setReplyDelayMaxMs);
            applied += applyBool(botChat, "followUpEnabled", agent::setFollowUpEnabled);
            applied += applyInt(botChat, "followUpMinutes", 1, 30, agent::setFollowUpMinutes);
            applied += applyDouble(botChat, "temperature", 0d, 2d, agent::setTemperature);
            applied += applyString(botChat, "extraPrompt", 600, agent::setExtraPrompt);
        }

        JsonNode companion = root.path("companion");
        if (companion.isObject()) {
            applied += applyBool(companion, "companionEnabled", CompanionSettings::setEnabled);
            applied += applyInt(companion, "companionMaxActive", 1, 1000, CompanionSettings::setMaxActive);
            applied += applyInt(companion, "companionLevelOffset", -199, 199, CompanionSettings::setLevelOffset);
            applied += applyString(companion, "companionAllowedClasses", 100, CompanionSettings::setAllowedClasses);
        }

        return applied;
    }

    private interface IntSetter {
        void set(int value);
    }

    private interface ShortSetter {
        void set(short value);
    }

    private interface DoubleSetter {
        void set(double value);
    }

    private interface BoolSetter {
        void set(boolean value);
    }

    private interface StringSetter {
        void set(String value);
    }

    private static boolean present(JsonNode parent, String key) {
        return parent.has(key) && !parent.get(key).isNull();
    }

    private static int applyInt(JsonNode obj, String key, int min, int max, IntSetter setter) {
        if (!present(obj, key)) return 0;
        JsonNode node = obj.get(key);
        if (!node.isNumber() && !node.isTextual()) {
            Main.logger.warn("[ServerSettings] Valeur invalide pour {} (entier attendu)", key);
            return 0;
        }
        int value;
        try {
            value = node.isNumber() ? node.asInt() : Integer.parseInt(node.asText().trim());
        } catch (Exception e) {
            Main.logger.warn("[ServerSettings] Valeur invalide pour {}", key);
            return 0;
        }
        if (value < min || value > max) {
            Main.logger.warn(String.format("[ServerSettings] %s hors limites [%d, %d] : %d", key, min, max, value));
            return 0;
        }
        setter.set(value);
        return 1;
    }

    private static int applyShort(JsonNode obj, String key, int min, int max, ShortSetter setter) {
        int[] holder = {0};
        int applied = applyInt(obj, key, min, max, v -> holder[0] = v);
        if (applied > 0) {
            setter.set((short) holder[0]);
        }
        return applied;
    }

    private static int applyDouble(JsonNode obj, String key, double min, double max, DoubleSetter setter) {
        if (!present(obj, key)) return 0;
        JsonNode node = obj.get(key);
        if (!node.isNumber() && !node.isTextual()) {
            Main.logger.warn("[ServerSettings] Valeur invalide pour {} (nombre attendu)", key);
            return 0;
        }
        double value;
        try {
            value = node.isNumber() ? node.asDouble() : Double.parseDouble(node.asText().trim());
        } catch (Exception e) {
            Main.logger.warn("[ServerSettings] Valeur invalide pour {}", key);
            return 0;
        }
        if (Double.isNaN(value) || value < min || value > max) {
            Main.logger.warn(String.format("[ServerSettings] %s hors limites [%s, %s] : %s", key, min, max, value));
            return 0;
        }
        setter.set(value);
        return 1;
    }

    private static int applyBool(JsonNode obj, String key, BoolSetter setter) {
        if (!present(obj, key)) return 0;
        JsonNode node = obj.get(key);
        if (!node.isBoolean()) {
            Main.logger.warn("[ServerSettings] Valeur invalide pour {} (booleen attendu)", key);
            return 0;
        }
        setter.set(node.asBoolean());
        return 1;
    }

    private static int applyString(JsonNode obj, String key, int maxLength, StringSetter setter) {
        if (!present(obj, key)) return 0;
        JsonNode node = obj.get(key);
        if (!node.isTextual()) {
            Main.logger.warn("[ServerSettings] Valeur invalide pour {} (texte attendu)", key);
            return 0;
        }
        String value = node.asText();
        if (value.length() > maxLength) {
            value = value.substring(0, maxLength);
        }
        setter.set(value);
        return 1;
    }
}
