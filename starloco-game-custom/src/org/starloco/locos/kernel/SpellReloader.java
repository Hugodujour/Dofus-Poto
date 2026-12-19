package org.starloco.locos.kernel;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.starloco.locos.client.Player;
import org.starloco.locos.common.SocketManager;
import org.starloco.locos.database.DatabaseManager;
import org.starloco.locos.database.data.game.SpellData;
import org.starloco.locos.game.world.World;

import java.io.File;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Rechargement à chaud des sorts : surveille le fichier sentinelle
 * server-settings/spells-reload.json (écrit par dofus-poto lors de l'édition
 * d'un sort ou du bouton « Recharger le jeu »).
 */
public final class SpellReloader {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final AtomicBoolean STARTED = new AtomicBoolean(false);

    private static volatile File triggerFile;
    private static volatile String lastToken;

    private static final class Trigger {
        final String token;
        final boolean reloadSpells;
        final String message;

        Trigger(String token, boolean reloadSpells, String message) {
            this.token = token;
            this.reloadSpells = reloadSpells;
            this.message = message;
        }
    }

    private SpellReloader() {
    }

    public static void ensureStarted() {
        if (!STARTED.compareAndSet(false, true)) {
            return;
        }
        triggerFile = resolveFile();
        Trigger initial = readTrigger(triggerFile);
        lastToken = initial == null ? null : initial.token;
        if (initial != null) {
            Main.logger.debug("[SpellReloader] Surveillance des sorts active ({})", triggerFile.getAbsolutePath());
        }
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "SpellReloader");
            t.setDaemon(true);
            return t;
        });
        scheduler.scheduleWithFixedDelay(() -> {
            try {
                checkReload();
            } catch (Throwable t) {
                Main.logger.error("[SpellReloader] Erreur lors du rechargement des sorts", t);
            }
        }, 1500, 1000, TimeUnit.MILLISECONDS);
    }

    private static File resolveFile() {
        String explicit = System.getenv("SPELLS_RELOAD_PATH");
        if (explicit != null && !explicit.isEmpty()) {
            return new File(explicit);
        }
        String settings = System.getenv().getOrDefault("SERVER_SETTINGS_PATH", "server-settings/server.json");
        File parent = new File(settings).getParentFile();
        if (parent == null) {
            parent = new File("server-settings");
        }
        return new File(parent, "spells-reload.json");
    }

    private static Trigger readTrigger(File file) {
        if (file == null || !file.isFile()) {
            return null;
        }
        try {
            JsonNode root = MAPPER.readTree(file);
            if (root == null || !root.isObject()) {
                return null;
            }
            JsonNode requestedAt = root.get("requestedAt");
            if (requestedAt == null || !requestedAt.isNumber()) {
                return null;
            }
            JsonNode nonce = root.get("nonce");
            String token = requestedAt.asLong() + ":" + (nonce == null ? "" : nonce.asText(""));
            JsonNode reloadNode = root.get("reloadSpells");
            boolean reloadSpells = reloadNode == null || !reloadNode.isBoolean() || reloadNode.asBoolean();
            JsonNode messageNode = root.get("message");
            String message = messageNode == null || !messageNode.isTextual() ? "" : messageNode.asText("");
            return new Trigger(token, reloadSpells, message);
        } catch (Exception e) {
            return null;
        }
    }

    private static void checkReload() {
        File file = triggerFile;
        if (file == null) {
            file = resolveFile();
            triggerFile = file;
        }
        Trigger trigger = readTrigger(file);
        if (trigger == null || trigger.token.equals(lastToken)) {
            return;
        }
        lastToken = trigger.token;

        if (trigger.reloadSpells) {
            Main.logger.warn("[SpellReloader] Rechargement des sorts demandé depuis le panneau d'administration...");
            boolean ok = DatabaseManager.get(SpellData.class).reload();
            if (!ok) {
                Main.logger.error("[SpellReloader] Échec du rechargement des sorts (base de données indisponible ?)");
                return;
            }
            Main.logger.warn("[SpellReloader] Sorts rechargés depuis la base de données.");
            for (Player player : World.world.getOnlinePlayers()) {
                try {
                    SocketManager.GAME_SEND_SPELL_LIST(player);
                } catch (Exception e) {
                    Main.logger.warn("[SpellReloader] Impossible de rafraîchir les sorts du joueur {}", player.getName());
                }
            }
        }

        String message = trigger.message == null ? "" : trigger.message.trim();
        if (!message.isEmpty()) {
            message = message.replace("<", "").replace(">", "");
            if (message.length() > 300) {
                message = message.substring(0, 300);
            }
            Main.logger.warn("[SpellReloader] Message d'administration diffusé : {}", message);
            SocketManager.GAME_SEND_MESSAGE_TO_ALL(message, "B9121B");
        }
    }
}
