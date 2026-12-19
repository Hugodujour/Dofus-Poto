package org.starloco.locos.bot;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.starloco.locos.area.map.GameCase;
import org.starloco.locos.area.map.GameMap;
import org.starloco.locos.client.Player;
import org.starloco.locos.common.CryptManager;
import org.starloco.locos.common.PathFinding;
import org.starloco.locos.common.SocketManager;
import org.starloco.locos.entity.map.InteractiveObjectTemplate;
import org.starloco.locos.entity.monster.MonsterGroup;
import org.starloco.locos.fight.CompanionFighter;
import org.starloco.locos.fight.Fight;
import org.starloco.locos.fight.Fighter;
import org.starloco.locos.game.world.World;
import org.starloco.locos.hdv.HdvShop;
import org.starloco.locos.kernel.Config;
import org.starloco.locos.kernel.Constant;
import org.starloco.locos.kernel.Main;
import org.starloco.locos.object.GameObject;
import org.starloco.locos.object.ObjectTemplate;
import org.starloco.locos.util.TimerWaiter;

import java.io.File;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Bots ambiants d'Incarnam : de faux joueurs qui se promenent, parlent,
 * jouent des scenes entre eux et voyagent d'une carte a l'autre.
 *
 * Les bots sont de simples acteurs virtuels (paquets GM/GA/cMK/cS/eD), aucun
 * compte ni connexion reseau. Configuration : config/bots.json
 * (variable d'env BOTS_CONFIG_PATH, generee par bot/generate-bots.js).
 */
public final class BotManager {
    private static final BotManager INSTANCE = new BotManager();

    public static BotManager getInstance() {
        return INSTANCE;
    }

    private static final int FIRST_BOT_ID = 800000;

    // Bucheron : uniquement du frene (objet interactif 1), tous les arbres accessibles.
    private static final int ASH_OBJECT_ID = 1;
    private static final String TREE_READY = "ready";
    private static final String TREE_LOCKED = "locked";
    private static final String TREE_IN_USE = "inuse";
    private static final String TREE_NOT_READY = "notready";
    private static final String TREE_READYING = "readying";
    private static final long ASH_HARVEST_DURATION_MS = 11900L; // 12000 - 100 * (niveau 1 - niveau min 0)
    private static final long ASH_RESPAWN_MIN_MS = 6000L;
    private static final long ASH_RESPAWN_MAX_MS = 10000L;
    // Apparence d'arme affichee pour que le client joue la bonne animation de recolte.
    private static final int FISHER_WEAPON_APPEARANCE = 596;      // Canne a peche courte
    private static final int FARMER_WEAPON_APPEARANCE = 577;      // Faux du Paysan
    private static final int LUMBERJACK_WEAPON_APPEARANCE = 454;  // Hache de Bucheron
    private static final int MOB_FIGHTER_WEAPON_APPEARANCE = 40; // Petite Epée de Boisaille

    // Paysan : uniquement du ble (objet interactif 38, skill 45), tout le ble mur de la carte.
    private static final int WHEAT_SKILL_ID = 45;
    private static final String WHEAT_READY = "ready";
    private static final String WHEAT_LOCKED = "locked";
    private static final String WHEAT_IN_USE = "inuse";
    private static final String WHEAT_NOT_READY = "notready";
    private static final String WHEAT_READYING = "readying";
    private static final long WHEAT_HARVEST_DURATION_MS = 11900L; // 12000 - 100 * (niveau 1 - niveau min 0)
    private static final long WHEAT_RESPAWN_MIN_MS = 6000L;
    private static final long WHEAT_RESPAWN_MAX_MS = 10000L;

    private static final int COMPANION_ID_BASE = 900000;

    private final List<Bot> bots = new CopyOnWriteArrayList<>();
    private final Map<String, Bot> botsByName = new ConcurrentHashMap<>();
    private final Map<Integer, Bot> botsById = new ConcurrentHashMap<>();
    /** Compagnons / mercenaires actifs : id du joueur -> bot. */
    private final Map<Integer, Bot> companionsByOwner = new ConcurrentHashMap<>();
    private final Map<Integer, List<Integer>> walkableCache = new ConcurrentHashMap<>();
    private final Map<Integer, Set<Integer>> walkableSetCache = new ConcurrentHashMap<>();
    private final Map<Integer, List<Integer>> hotspotCache = new ConcurrentHashMap<>();
    private final Map<Integer, List<Integer>> wheatCellsCache = new ConcurrentHashMap<>();
    private final Map<String, Long> lastGreet = new ConcurrentHashMap<>();
    /** Dernier bot avec qui chaque joueur a parle sur une carte (pour suivre le fil). */
    private final Map<Integer, LastTarget> lastTargetByPlayer = new ConcurrentHashMap<>();
    private static final long STICKY_TARGET_FALLBACK_TTL_MS = 5 * 60_000L;

    /** fromMapId -> toMapId -> liste d'aretes (cellule de sortie -> carte/cellule d'arrivee) */
    private final Map<Integer, Map<Integer, List<Edge>>> travelEdges = new HashMap<>();

    private final List<Conversation> conversations = new ArrayList<>();
    private final List<Conversation> incarnamConversations = new ArrayList<>();
    private final Map<Integer, Long> nextLocalConversationAt = new ConcurrentHashMap<>();
    private volatile long nextIncarnamConversationAt = 0L;
    private final List<String> globalPhrases = new ArrayList<>();
    private final List<String> incarnamPhrases = new ArrayList<>();
    private final List<String> greetings = new ArrayList<>();

    private final Random random = new Random();
    private final AtomicBoolean started = new AtomicBoolean(false);
    private ScheduledExecutorService scheduler;
    private int greetingCooldownMinutes = 10;

    private volatile File configFile;
    private volatile long configLastModified = -1L;
    private volatile long configLastLength = -1L;
    private volatile long nextConfigCheckAt = 0L;
    private volatile int generation = 0;
    private volatile JsonNode lastAppliedRoot;
    private final Object configLock = new Object();

    private BotManager() {
    }

    public void ensureStarted() {
        if (!started.compareAndSet(false, true)) {
            return;
        }
        configFile = resolveConfigFile();
        try {
            loadInitialConfig();
        } catch (Exception e) {
            Main.logger.error("[Bots] Impossible de charger la configuration des bots", e);
        }
        scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "Bots");
            t.setDaemon(true);
            return t;
        });
        // Tic rapide pour que ca bouge !
        scheduler.scheduleAtFixedRate(() -> {
            try {
                tick();
            } catch (Throwable t) {
                Main.logger.error("[Bots] erreur boucle de vie", t);
            }
        }, 1500, 500, TimeUnit.MILLISECONDS);

        BotChatAgent.getInstance().ensureStarted();
        logSummary();
        BotChatAgent.getInstance().warmUp();
    }

    private void logSummary() {
        long staticCount = bots.stream().filter(b -> !b.traveler).count();
        long travelerCount = bots.size() - staticCount;
        long convoyCount = bots.stream().filter(b -> b.teleportBack).count();
        long zaapCount = bots.stream().filter(b -> b.zaapTraveler).count();
        long fisherCount = bots.stream().filter(b -> b.fisher).count();
        long merchantCount = bots.stream().filter(b -> b.merchant).count();
        long fighterCount = bots.stream().filter(b -> b.mobFighter).count();
        Main.logger.info(String.format("[Bots] %d bot(s) charge(s) : %d statiques (dont %d pecheurs, %d marchands, %d combattants), %d voyageurs (dont %d convoi Astrub, %d voyageurs de zaap), %d conversations locales, %d conversations Incarnam",
                bots.size(), staticCount, fisherCount, merchantCount, fighterCount, travelerCount, convoyCount, zaapCount, conversations.size(), incarnamConversations.size()));
        Main.logger.info("[BotChat] " + BotChatAgent.getInstance().describeConfiguration());
    }

    // ------------------------------------------------------------------
    // Configuration
    // ------------------------------------------------------------------

    private static File resolveConfigFile() {
        String path = System.getenv().getOrDefault("BOTS_CONFIG_PATH", "config/bots.json");
        return new File(path);
    }

    private void loadInitialConfig() throws Exception {
        File file = configFile;
        if (file == null) {
            file = resolveConfigFile();
            configFile = file;
        }
        if (!file.isFile()) {
            Main.logger.warn("[Bots] Fichier de configuration introuvable : {}", file.getAbsolutePath());
            return;
        }

        JsonNode root = new ObjectMapper().readTree(file);
        applyConfig(root);
        lastAppliedRoot = root;
        configLastModified = file.lastModified();
        configLastLength = file.length();
    }

    private void checkConfigReload(long now) {
        if (now < nextConfigCheckAt) {
            return;
        }
        nextConfigCheckAt = now + 1000L;
        File file = configFile;
        if (file == null) {
            file = resolveConfigFile();
            configFile = file;
        }
        if (!file.isFile()) {
            return;
        }
        long lastModified = file.lastModified();
        long length = file.length();
        if (lastModified == configLastModified && length == configLastLength) {
            return;
        }

        JsonNode root;
        try {
            root = new ObjectMapper().readTree(file);
        } catch (Exception e) {
            configLastModified = lastModified;
            configLastLength = length;
            Main.logger.error("[Bots] Configuration invalide, rechargement ignore", e);
            return;
        }

        configLastModified = lastModified;
        configLastLength = length;
        synchronized (configLock) {
            try {
                despawnVisibleBots();
                generation++;
                applyConfig(root);
                lastAppliedRoot = root;
                spawnVisibleBots();
                Main.logger.warn(String.format("[Bots] Configuration rechargee depuis %s : %d bot(s), %d conversation(s) locale(s), %d Incarnam",
                        file.getAbsolutePath(), bots.size(), conversations.size(), incarnamConversations.size()));
            } catch (Exception e) {
                Main.logger.error("[Bots] Erreur pendant le rechargement, restauration de la configuration precedente", e);
                if (lastAppliedRoot != null) {
                    try {
                        applyConfig(lastAppliedRoot);
                        spawnVisibleBots();
                        logSummary();
                    } catch (Exception restoreError) {
                        Main.logger.error("[Bots] Impossible de restaurer la configuration precedente", restoreError);
                    }
                }
            }
        }
    }

    private void applyConfig(JsonNode root) {
        clearLoadedState();

        greetingCooldownMinutes = root.path("greetingCooldownMinutes").asInt(10);
        readStrings(root.path("phrases"), globalPhrases);
        readStrings(root.path("incarnamMessages"), incarnamPhrases);
        readStrings(root.path("greetings"), greetings);

        loadTravelEdges(root.path("travelEdges"));

        long now = System.currentTimeMillis();

        JsonNode arr = root.path("bots");
        if (arr.isArray()) {
            for (JsonNode node : arr) {
                loadBot(node, now);
            }
        }

        parseConversations(root.path("conversations"), false, now);
        parseConversations(root.path("incarnamConversations"), true, now);
    }

    private void clearLoadedState() {
        for (Bot b : bots) {
            if (b.mobFight != null) {
                try {
                    b.mobFight.endBotFight();
                } catch (Exception ignored) {
                }
                b.mobFight = null;
            }
        }
        bots.clear();
        botsByName.clear();
        botsById.clear();
        travelEdges.clear();
        hotspotCache.clear();
        conversations.clear();
        incarnamConversations.clear();
        nextLocalConversationAt.clear();
        nextIncarnamConversationAt = 0L;
        globalPhrases.clear();
        incarnamPhrases.clear();
        greetings.clear();
        greetingCooldownMinutes = 10;
        lastTargetByPlayer.clear();
        BotChatAgent.getInstance().clearConversations();
    }

    private void despawnVisibleBots() {
        for (Bot b : bots) {
            if (b.hidden) {
                continue;
            }
            GameMap map = b.map;
            if (map == null) {
                continue;
            }
            String remove = "GM|-" + b.id;
            for (Player p : map.getPlayers()) {
                if (p != null) {
                    p.send(remove);
                }
            }
        }
    }

    private void spawnVisibleBots() {
        List<GameMap> merchantMaps = new ArrayList<>();
        for (Bot b : bots) {
            if (b.hidden || b.mobFight != null) {
                continue;
            }
            GameMap map = b.map;
            if (map == null || !hasPlayers(map)) {
                continue;
            }
            if (b.merchant) {
                if (!merchantMaps.contains(map)) merchantMaps.add(map);
                continue;
            }
            String add = "GM|+" + gmPacket(b);
            for (Player p : map.getPlayers()) {
                if (p != null) {
                    p.send(add);
                }
            }
        }
        for (GameMap map : merchantMaps) {
            for (Player p : map.getPlayers()) {
                if (p != null) {
                    SocketManager.GAME_SEND_MERCHANT_LIST(p);
                }
            }
        }
    }

    private void loadTravelEdges(JsonNode node) {
        if (node == null || !node.isObject()) {
            return;
        }
        node.fields().forEachRemaining(entry -> {
            int fromMapId;
            try {
                fromMapId = Integer.parseInt(entry.getKey());
            } catch (NumberFormatException e) {
                return;
            }
            if (!entry.getValue().isArray()) {
                return;
            }
            Map<Integer, List<Edge>> byTarget = travelEdges.computeIfAbsent(fromMapId, k -> new HashMap<>());
            for (JsonNode e : entry.getValue()) {
                Edge edge = new Edge();
                edge.cell = e.path("cell").asInt(0);
                edge.to = e.path("to").asInt(0);
                edge.toCell = e.path("toCell").asInt(0);
                if (edge.cell <= 0 || edge.to <= 0 || edge.toCell <= 0) {
                    continue;
                }
                byTarget.computeIfAbsent(edge.to, k -> new ArrayList<>()).add(edge);
            }
        });
    }

    private void loadBot(JsonNode node, long now) {
        String name = node.path("name").asText("");
        if (name.isEmpty() || botsByName.containsKey(name)) {
            return;
        }
        if (!node.path("enabled").asBoolean(true)) {
            return;
        }

        Bot bot = new Bot();
        bot.id = FIRST_BOT_ID + bots.size() + 1;
        bot.name = name;
        bot.breed = clamp(node.path("breed").asInt(1), 1, 12);
        bot.sex = clamp(node.path("sex").asInt(0), 0, 1);
        bot.level = Math.max(1, node.path("level").asInt(1));
        bot.orientation = random.nextInt(8);

        JsonNode colors = node.path("colors");
        for (int i = 0; i < 3; i++) {
            String c = colors.path(i).asText("-1");
            bot.colors[i] = c.matches("[0-9a-fA-F]{6}") ? c.toLowerCase() : "-1";
        }

        bot.zaapTraveler = node.path("zaapTraveler").asBoolean(false);
        bot.fisher = node.path("fisher").asBoolean(false);
        bot.farmer = node.path("farmer").asBoolean(false);
        bot.fishingCell = node.path("fishingCell").asInt(0);
        bot.aiEnabled = node.path("aiEnabled").asBoolean(true) && !bot.zaapTraveler;
        bot.aiPrompt = node.path("aiPrompt").asText("").trim();
        if (bot.aiPrompt.length() > 500) {
            bot.aiPrompt = bot.aiPrompt.substring(0, 500);
        }
        bot.merchant = !node.path("traveler").asBoolean(false) && node.path("merchant").asBoolean(false);
        bot.mobFighter = !node.path("traveler").asBoolean(false) && node.path("mobFighter").asBoolean(false);
        String merchantMessage = node.path("merchantMessage").asText("").replace("|", " ").trim();
        if (merchantMessage.length() > 200) {
            merchantMessage = merchantMessage.substring(0, 200);
        }
        bot.merchantMessage = merchantMessage;
        String merchantCity = node.path("merchantCity").asText("").replace("|", " ").trim();
        if (merchantCity.length() > 60) {
            merchantCity = merchantCity.substring(0, 60);
        }
        bot.merchantCity = merchantCity;
        bot.merchantMessageIntervalSeconds = clamp(node.path("merchantMessageIntervalSeconds").asInt(120), 10, 3600);
        bot.silent = node.path("silent").asBoolean(false) || bot.fisher || bot.farmer || bot.merchant || bot.mobFighter || bot.zaapTraveler;
        boolean silentConvoy = node.path("traveler").asBoolean(false) && node.path("teleportBack").asBoolean(false);
        readStrings(node.path("phrases"), bot.phrases);
        if (bot.phrases.isEmpty() && !silentConvoy && !bot.silent) {
            bot.phrases.addAll(globalPhrases);
        }
        readStrings(node.path("greetings"), bot.greetings);
        if (bot.greetings.isEmpty() && !bot.silent) {
            bot.greetings.addAll(greetings);
        }

        bot.traveler = node.path("traveler").asBoolean(false) || bot.zaapTraveler;
        if (bot.traveler) {
            bot.merchant = false;
        }
        bot.lumberjack = !bot.traveler && node.path("lumberjack").asBoolean(false);
        bot.farmer = !bot.traveler && bot.farmer;
        if (bot.merchant) {
            bot.fisher = false;
            bot.farmer = false;
            bot.lumberjack = false;
            bot.mobFighter = false;
            bot.silent = true;
        }
        if (bot.mobFighter) {
            bot.merchant = false;
            bot.fisher = false;
            bot.farmer = false;
            bot.lumberjack = false;
            bot.silent = true;
        }
        if (bot.fisher) {
            bot.weaponAppearance = FISHER_WEAPON_APPEARANCE;
        } else if (bot.farmer) {
            bot.weaponAppearance = FARMER_WEAPON_APPEARANCE;
        } else if (bot.lumberjack) {
            bot.weaponAppearance = LUMBERJACK_WEAPON_APPEARANCE;
        } else if (bot.mobFighter) {
            bot.weaponAppearance = MOB_FIGHTER_WEAPON_APPEARANCE;
        }
        bot.spawnCell = node.path("cell").asInt(0);
        int preferredCell = 0;
        if (bot.traveler) {
            if (bot.zaapTraveler) {
                bot.mapId = node.path("mapId").asInt(0);
                bot.zaapMapId = bot.mapId;
                bot.map = World.world.getMap(bot.mapId);
                if (bot.map == null) {
                    Main.logger.warn("[Bots] Carte inconnue : {} (voyageur zaap {})", bot.mapId, name);
                    return;
                }
                bot.dwellMinMs = Math.max(0L, node.path("dwellMinMs").asLong(1500L));
                bot.dwellMaxMs = Math.max(bot.dwellMinMs, node.path("dwellMaxMs").asLong(4500L));
                bot.respawnMinMs = Math.max(500L, node.path("respawnMinMs").asLong(12000L));
                bot.respawnMaxMs = Math.max(bot.respawnMinMs, node.path("respawnMaxMs").asLong(35000L));
            } else {
                readInts(node.path("route"), bot.route);
                bot.route.removeIf(id -> World.world.getMap(id) == null);
                if (bot.route.size() < 2) {
                    Main.logger.warn("[Bots] Route invalide pour le voyageur {}", name);
                    return;
                }
                bot.teleportBack = node.path("teleportBack").asBoolean(false);
                bot.returnCell = node.path("returnCell").asInt(0);
                if (bot.returnCell <= 0) bot.returnCell = bot.spawnCell;
                bot.dwellMinMs = Math.max(0L, node.path("dwellMinMs").asLong(6000L));
                bot.dwellMaxMs = Math.max(bot.dwellMinMs, node.path("dwellMaxMs").asLong(20000L));
                int startIdx = clamp(node.path("startIndex").asInt(0), 0, bot.route.size() - 1);
                bot.routeIndex = startIdx;
                bot.mapId = bot.route.get(startIdx);
                bot.map = World.world.getMap(bot.mapId);
                if (bot.map == null) {
                    Main.logger.warn("[Bots] Carte inconnue : {} (voyageur {})", bot.mapId, name);
                    return;
                }
                if (startIdx > 0) {
                    Edge arrival = pickEdge(bot.route.get(startIdx - 1), bot.mapId);
                    if (arrival != null) preferredCell = arrival.toCell;
                } else {
                    preferredCell = bot.spawnCell;
                }
            }
        } else {
            bot.mapId = node.path("mapId").asInt(0);
            bot.map = World.world.getMap(bot.mapId);
            if (bot.map == null) {
                Main.logger.warn("[Bots] Carte inconnue : {} (bot {})", bot.mapId, name);
                return;
            }
            preferredCell = bot.spawnCell;
        }

        List<Integer> walkable = getWalkableCells(bot.map);
        if (walkable.isEmpty()) {
            Main.logger.warn("[Bots] Aucune case marchable sur la carte {} (bot {})", bot.mapId, name);
            return;
        }
        if (bot.zaapTraveler) {
            initZaapSpawnCells(bot, bot.map);
            if (!bot.zaapSpawnCells.isEmpty()) {
                preferredCell = bot.zaapSpawnCells.get(random.nextInt(bot.zaapSpawnCells.size()));
            }
        }
        if (bot.lumberjack) {
            initLumberjackTrees(bot, bot.map);
            if (preferredCell <= 0 || !walkable.contains(preferredCell)) {
                // Le bucheron demarre pres de son premier frene (sans jamais depasser son quota)
                preferredCell = pickLumberjackSpawnCell(bot.map, bot, walkable);
            }
        }
        if (bot.farmer) {
            if (preferredCell <= 0 || !walkable.contains(preferredCell)) {
                // Le paysan demarre pres d'un champ de ble
                preferredCell = pickFarmerSpawnCell(bot.map);
            }
        }
        if (bot.merchant) {
            if (preferredCell <= 0 || !walkable.contains(preferredCell)) {
                preferredCell = pickMerchantSpawnCell(bot.map, walkable);
            }
        }
        if (bot.mobFighter) {
            if (preferredCell <= 0 || !walkable.contains(preferredCell)) {
                preferredCell = pickMobFighterSpawnCell(bot.map, walkable);
            }
        }
        if (preferredCell > 0 && walkable.contains(preferredCell)) {
            bot.cell = preferredCell;
        } else {
            bot.cell = pickSpawnCell(bot.map, walkable);
        }
        if (bot.fisher) {
            if (bot.fishingCell <= 0) {
                bot.fishingCell = findFishingCell(bot.map, bot.cell);
            }
            int dir = orientationFromTo(bot.cell, bot.fishingCell, bot.map.getW());
            if (dir >= 0) {
                bot.orientation = dir;
            }
        }
        if (bot.merchant && Constant.isTaverne(bot.map)) {
            Main.logger.warn("[Bots] Marchand {} ignore : pas de vendeur en interieur de taverne (carte {})", name, bot.mapId);
            return;
        }
        if (bot.merchant && !loadMerchantItems(bot, node.path("merchantItems"))) {
            Main.logger.warn("[Bots] Marchand {} ignore : aucun article valide", name);
            return;
        }
        if (bot.merchant) {
            Main.logger.info(String.format("[Bots] Marchand %s sur la carte %d (case %d) : %d article(s)",
                    bot.name, bot.mapId, bot.cell, bot.merchantItems.size()));
        }
        if (bot.mobFighter) {
            Main.logger.info(String.format("[Bots] Combattant %s sur la carte %d (case %d) : %d groupe(s) de monstres",
                    bot.name, bot.mapId, bot.cell, bot.map.getMobGroups().size()));
        }

        long dwellRange = bot.dwellMaxMs - bot.dwellMinMs;
        if (bot.zaapTraveler) {
            bot.dwellUntil = now + bot.dwellMinMs + (dwellRange > 0 ? (long) (random.nextDouble() * dwellRange) : 0L);
            bot.nextActionAt = bot.dwellUntil;
        } else {
            bot.dwellUntil = now + bot.dwellMinMs + (dwellRange > 0 ? (long) (random.nextDouble() * dwellRange) : 0L)
                    + (bot.traveler && bot.routeIndex == 0 ? (bot.teleportBack ? 300L : 1200L) : 0L);
            bot.nextActionAt = now + 400L + random.nextInt(bot.traveler && bot.teleportBack ? 900 : 6000);
        }
        if (bot.merchant && !bot.merchantMessage.isEmpty()) {
            bot.nextMerchantAdvertAt = now + 15000L + random.nextInt(45000);
        }
        bots.add(bot);
        botsByName.put(bot.name, bot);
        botsById.put(bot.id, bot);
    }

    private void parseConversations(JsonNode arr, boolean incarnam, long now) {
        if (arr == null || !arr.isArray()) {
            return;
        }
        for (JsonNode node : arr) {
            if (!node.path("enabled").asBoolean(true)) {
                continue;
            }
            Conversation c = new Conversation();
            c.id = node.path("id").asText("");
            c.incarnam = incarnam;
            c.mapId = node.path("mapId").asInt(0);
            c.cooldownSeconds = Math.max(20, node.path("cooldownSeconds").asInt(120));
            readStrings(node.path("cast"), c.cast);

            int offset = 0;
            for (JsonNode l : node.path("lines")) {
                String from = l.path("from").asText("");
                String text = l.path("text").asText("");
                int delay = Math.max(0, l.path("delayMs").asInt(2400));
                if (from.isEmpty() || text.isEmpty()) {
                    continue;
                }
                offset += delay;
                c.lines.add(new Line(from, text, offset));
            }
            if (c.cast.isEmpty() || c.lines.isEmpty()) {
                continue;
            }
            c.durationMs = offset + 1800L;
            c.nextEligibleAt = now + 3000 + random.nextInt(incarnam ? 20000 : 10000);
            if (incarnam) {
                incarnamConversations.add(c);
            } else {
                conversations.add(c);
            }
        }
    }

    private static void readStrings(JsonNode array, List<String> out) {
        if (array == null || !array.isArray()) {
            return;
        }
        for (JsonNode n : array) {
            String s = n.asText("");
            if (!s.isEmpty()) {
                out.add(s);
            }
        }
    }

    private static void readInts(JsonNode array, List<Integer> out) {
        if (array == null || !array.isArray()) {
            return;
        }
        for (JsonNode n : array) {
            int v = n.asInt(0);
            if (v > 0) {
                out.add(v);
            }
        }
    }

    private static int clamp(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }

    // ------------------------------------------------------------------
    // Cases marchables / points d'interet
    // ------------------------------------------------------------------

    private List<Integer> getWalkableCells(GameMap map) {
        return walkableCache.computeIfAbsent(map.getId(), id -> {
            List<Integer> cells = new ArrayList<>();
            Set<Integer> npcCells = new HashSet<>();
            map.getNpcs().values().forEach(n -> {
                if (n != null) {
                    npcCells.add(n.getCellId());
                }
            });
            for (GameCase c : map.getCases()) {
                if (c == null) continue;
                if (!c.isWalkable(false)) continue;
                if (c.getObject() != null) continue;
                if (npcCells.contains(c.getId())) continue;
                cells.add(c.getId());
            }
            return cells;
        });
    }

    private Set<Integer> getWalkableSet(GameMap map) {
        return walkableSetCache.computeIfAbsent(map.getId(), id -> new HashSet<>(getWalkableCells(map)));
    }

    /** Points d'interet : NPCs et sorties de la carte. */
    private List<Integer> getHotspots(GameMap map) {
        return hotspotCache.computeIfAbsent(map.getId(), id -> {
            List<Integer> spots = new ArrayList<>();
            map.getNpcs().values().forEach(n -> {
                if (n != null) spots.add(n.getCellId());
            });
            Map<Integer, List<Edge>> byTarget = travelEdges.get(id);
            if (byTarget != null) {
                byTarget.values().forEach(list -> list.forEach(e -> spots.add(e.cell)));
            }
            return spots;
        });
    }

    /** Retourne l'orientation (0-7, ordre HASH a..h) d'une case vers une autre si elles sont adjacentes. */
    private static int orientationFromTo(int from, int to, int width) {
        int diff = to - from;
        if (diff == 1) return 0; // a
        if (diff == width) return 1; // b
        if (diff == 2 * width - 1) return 2; // c
        if (diff == width - 1) return 3; // d
        if (diff == -1) return 4; // e
        if (diff == -width) return 5; // f
        if (diff == -(2 * width - 1)) return 6; // g
        if (diff == -(width - 1)) return 7; // h
        return -1;
    }

    private static boolean isFishingSkill(InteractiveObjectTemplate obj) {
        return obj.allowSkill(124) || obj.allowSkill(125) || obj.allowSkill(126) || obj.allowSkill(127)
                || obj.allowSkill(128) || obj.allowSkill(129) || obj.allowSkill(130) || obj.allowSkill(131)
                || obj.allowSkill(136) || obj.allowSkill(140);
    }

    /** Cherche la zone de peche la plus proche de la case du bot. */
    private int findFishingCell(GameMap map, int fromCell) {
        int bestCell = 0;
        int bestDist = Integer.MAX_VALUE;
        for (Map.Entry<Integer, Integer> entry : map.data.interactiveObjects().entrySet()) {
            int gfx = entry.getValue();
            boolean fish = World.world.getObjectBySprite(gfx)
                    .map(BotManager::isFishingSkill)
                    .orElse(false);
            if (!fish) {
                continue;
            }
            int cell = entry.getKey();
            int dist = PathFinding.getDistanceBetween(map, fromCell, cell);
            if (dist < bestDist) {
                bestDist = dist;
                bestCell = cell;
            }
        }
        return bestCell;
    }

    private boolean isAshTree(GameMap map, int cellId) {
        Integer gfx = map.data.interactiveObjects.get(cellId);
        if (gfx == null) return false;
        return World.world.getObjectBySprite(gfx)
                .map(template -> template.getId() == ASH_OBJECT_ID)
                .orElse(false);
    }

    private static boolean isTreeReady(GameMap map, int cellId) {
        String state = map.getAnimationState(cellId);
        return state == null || TREE_READY.equals(state);
    }

    private List<Integer> adjacentWalkableCells(GameMap map, int treeCell, Set<Integer> walkable, int excludedCell) {
        int w = map.getW();
        int[] deltas = {w, w - 1, -w, -(w - 1)};
        List<Integer> cells = new ArrayList<>(4);
        for (int delta : deltas) {
            int candidate = treeCell + delta;
            if (candidate == treeCell || candidate == excludedCell) continue;
            if (walkable.contains(candidate)) cells.add(candidate);
        }
        return cells;
    }

    /**
     * Autorise tous les frenes accessibles de la carte (plus de quota 1/3).
     */
    private void initLumberjackTrees(Bot bot, GameMap map) {
        bot.harvestTrees.clear();
        int totalAsh = 0;
        Set<Integer> walkable = getWalkableSet(map);
        for (Map.Entry<Integer, Integer> entry : map.data.interactiveObjects.entrySet()) {
            int cellId = entry.getKey();
            int gfx = entry.getValue();
            boolean isAsh = World.world.getObjectBySprite(gfx)
                    .map(template -> template.getId() == ASH_OBJECT_ID)
                    .orElse(false);
            if (!isAsh || !map.data.animations.containsKey(cellId)) continue;
            totalAsh++;
            if (!adjacentWalkableCells(map, cellId, walkable, -1).isEmpty()) {
                bot.harvestTrees.add(cellId);
            }
        }
        if (totalAsh > 0) {
            Main.logger.info(String.format("[Bots] Bucheron %s : %d frene(s) sur la carte %d, %d accessible(s)",
                    bot.name, totalAsh, map.getId(), bot.harvestTrees.size()));
        }
    }

    private int pickLumberjackSpawnCell(GameMap map, Bot bot, List<Integer> walkable) {
        Set<Integer> walkableSet = getWalkableSet(map);
        List<Integer> candidates = new ArrayList<>();
        for (int treeCell : bot.harvestTrees) {
            for (int cell : adjacentWalkableCells(map, treeCell, walkableSet, -1)) {
                if (walkable.contains(cell)) candidates.add(cell);
            }
        }
        if (candidates.isEmpty()) return 0;
        return candidates.get(random.nextInt(candidates.size()));
    }

    private int pickSpawnCell(GameMap map, List<Integer> walkable) {
        List<Integer> spots = getHotspots(map);
        if (!spots.isEmpty() && random.nextDouble() < 0.6) {
            int hs = spots.get(random.nextInt(spots.size()));
            List<Integer> near = new ArrayList<>();
            for (int c : walkable) {
                if (PathFinding.getDistanceBetween(map, hs, c) <= 3) {
                    near.add(c);
                }
            }
            if (!near.isEmpty()) {
                return near.get(random.nextInt(near.size()));
            }
        }
        return walkable.get(random.nextInt(walkable.size()));
    }

    /** Cases marchables devant le zaap de la carte (adjacentes, sinon a 2 cases). */
    private void initZaapSpawnCells(Bot bot, GameMap map) {
        bot.zaapSpawnCells.clear();
        Set<Integer> walkable = getWalkableSet(map);
        int zaapCell = World.world.getZaapCellIdByMapId(map.getId());
        if (zaapCell <= 0) {
            zaapCell = bot.spawnCell;
        }
        if (zaapCell <= 0) {
            return;
        }
        for (int candidate : adjacentWalkableCellsForHarvest(map, zaapCell, walkable)) {
            if (candidate != zaapCell && !bot.zaapSpawnCells.contains(candidate)) {
                bot.zaapSpawnCells.add(candidate);
            }
        }
        if (bot.zaapSpawnCells.isEmpty()) {
            for (int candidate : walkable) {
                if (candidate != zaapCell && PathFinding.getDistanceBetween(map, zaapCell, candidate) <= 2) {
                    bot.zaapSpawnCells.add(candidate);
                }
            }
        }
        if (bot.zaapSpawnCells.isEmpty()) {
            Main.logger.warn("[Bots] Aucune case marchable devant le zaap de la carte {} (bot {})", map.getId(), bot.name);
        }
    }

    /** Place un marchand pres d'un point d'interet (PNJ ou sortie de carte). */
    private int pickMerchantSpawnCell(GameMap map, List<Integer> walkable) {
        List<Integer> spots = getHotspots(map);
        if (!spots.isEmpty()) {
            List<Integer> candidates = new ArrayList<>();
            for (int c : walkable) {
                for (int hs : spots) {
                    if (c != hs && PathFinding.getDistanceBetween(map, hs, c) <= 2) {
                        candidates.add(c);
                        break;
                    }
                }
            }
            if (!candidates.isEmpty()) {
                return candidates.get(random.nextInt(candidates.size()));
            }
        }
        return walkable.get(random.nextInt(walkable.size()));
    }

    /** Place un combattant pres d'un groupe de monstres de la carte. */
    private int pickMobFighterSpawnCell(GameMap map, List<Integer> walkable) {
        Set<Integer> walkableSet = getWalkableSet(map);
        List<Integer> candidates = new ArrayList<>();
        for (MonsterGroup group : map.getMobGroups().values()) {
            if (group == null || group.isFix()) continue;
            candidates.addAll(adjacentWalkableCellsForHarvest(map, group.getCellId(), walkableSet));
        }
        if (candidates.isEmpty()) {
            return walkable.get(random.nextInt(walkable.size()));
        }
        return candidates.get(random.nextInt(candidates.size()));
    }

    private boolean loadMerchantItems(Bot bot, JsonNode itemsNode) {
        bot.merchantItems.clear();
        if (itemsNode == null || !itemsNode.isArray()) {
            return false;
        }
        int index = 0;
        for (JsonNode itemNode : itemsNode) {
            int templateId = itemNode.path("templateId").asInt(0);
            if (templateId <= 0) continue;
            ObjectTemplate template = World.world.getObjTemplate(templateId);
            if (template == null) {
                Main.logger.warn("[Bots] Marchand {} : objet inconnu #{}", bot.name, templateId);
                continue;
            }
            int quantity = Math.max(1, itemNode.path("quantity").asInt(1));
            int price = Math.max(0, itemNode.path("price").asInt(0));
            GameObject display;
            try {
                display = template.createDisplayItem(quantity, true);
            } catch (Exception e) {
                Main.logger.warn(String.format("[Bots] Marchand %s : impossible de creer l'objet #%d (%s)",
                        bot.name, templateId, e.getMessage()));
                continue;
            }
            if (display == null) continue;
            int guid = bot.id * 1000 + index + 1;
            display.setId(guid);
            bot.merchantItems.add(new MerchantItem(guid, template, quantity, price, display));
            index++;
        }
        return !bot.merchantItems.isEmpty();
    }

    private Edge pickEdge(int fromMapId, int toMapId) {
        Map<Integer, List<Edge>> byTarget = travelEdges.get(fromMapId);
        if (byTarget == null) {
            return null;
        }
        List<Edge> list = byTarget.get(toMapId);
        if (list == null || list.isEmpty()) {
            return null;
        }
        return list.get(random.nextInt(list.size()));
    }

    // ------------------------------------------------------------------
    // Paquets
    // ------------------------------------------------------------------

    private String gmPacket(Bot b) {
        int gfx = b.breed * 10 + b.sex;
        StringBuilder sb = new StringBuilder();
        sb.append(b.cell).append(';').append(b.orientation).append(";0;");
        sb.append(b.id).append(';').append(b.name).append(';').append(b.breed).append(';');
        sb.append(gfx).append("^100;").append(b.sex).append(';');
        sb.append("0,0,0,").append(b.level + b.id).append(';');
        sb.append(b.colors[0]).append(';').append(b.colors[1]).append(';').append(b.colors[2]).append(';');
        if (b.weaponAppearance > 0) {
            sb.append(Integer.toHexString(b.weaponAppearance));
        }
        sb.append(",,,,").append(';'); // stuff (arme, coiffe, cape, familier, bouclier)
        sb.append('0').append(';');   // aura / titre
        sb.append(';');               // emote
        sb.append(';');               // emote timer
        sb.append(";;");              // guilde + embleme
        sb.append("6;");              // vitesse
        sb.append(';');               // monture
        sb.append("0;");              // mort
        return sb.toString();
    }

    /** Paquet marchand equivalent a Player.parseToMerchant() (mode marchand). */
    private String merchantPacket(Bot b) {
        int gfx = b.breed * 10 + b.sex;
        StringBuilder sb = new StringBuilder();
        sb.append(b.cell).append(';').append(b.orientation).append(";0;");
        sb.append(b.id).append(';').append(b.name).append(";-5;");
        sb.append(gfx).append("^100;");
        sb.append(b.colors[0]).append(';').append(b.colors[1]).append(';').append(b.colors[2]).append(';');
        if (b.weaponAppearance > 0) {
            sb.append(Integer.toHexString(b.weaponAppearance));
        }
        sb.append(",,,,;");
        sb.append(";;"); // guilde + embleme
        sb.append("0;"); // offlineType
        return sb.toString();
    }

    public void appendMerchantList(int mapId, StringBuilder packet) {
        if (!started.get()) {
            return;
        }
        for (Bot b : bots) {
            if (!b.merchant || b.map == null || b.map.getId() != mapId) {
                continue;
            }
            packet.append('~').append(merchantPacket(b)).append('|');
        }
    }

    public boolean isMerchantOnMap(int id, int mapId) {
        Bot b = botsById.get(id);
        return b != null && b.merchant && b.map != null && b.map.getId() == mapId;
    }

    private int merchantPrice(MerchantItem item) {
        if (item.price > 0) {
            return item.price;
        }
        int price = 0;
        try {
            price = HdvShop.getInstance().priceFor(item.template);
        } catch (Exception ignored) {
        }
        if (price <= 0) {
            price = Math.max(1, item.template.getPrice());
        }
        return price;
    }

    public void sendMerchantItemList(Player player, int botId) {
        if (player == null) {
            return;
        }
        Bot bot = botsById.get(botId);
        if (bot == null || !bot.merchant) {
            return;
        }
        StringBuilder sb = new StringBuilder("EL");
        for (int i = 0; i < bot.merchantItems.size(); i++) {
            MerchantItem item = bot.merchantItems.get(i);
            if (i > 0) sb.append('|');
            sb.append(item.guid).append(';')
                    .append(item.quantity).append(';')
                    .append(item.template.getId()).append(';')
                    .append(item.displayObject.encodeStats()).append(';')
                    .append(merchantPrice(item));
        }
        player.send(sb.toString());
    }

    public boolean buyFromMerchant(int botId, int itemGuid, int quantity, Player buyer) {
        if (buyer == null || buyer.getCurMap() == null || quantity <= 0 || quantity > 100000) {
            return false;
        }
        Bot bot = botsById.get(botId);
        if (bot == null || !bot.merchant || bot.map == null || bot.map.getId() != buyer.getCurMap().getId()) {
            return false;
        }
        MerchantItem target = null;
        for (MerchantItem item : bot.merchantItems) {
            if (item.guid == itemGuid) {
                target = item;
                break;
            }
        }
        if (target == null) {
            return false;
        }
        int buyQuantity = Math.min(quantity, target.quantity);
        int unitPrice = merchantPrice(target);
        long total = (long) unitPrice * buyQuantity;
        if (buyQuantity <= 0 || unitPrice <= 0 || total <= 0 || total > buyer.getKamas() || !buyer.addKamas(-total)) {
            return false;
        }
        buyer.addItem(target.template, buyQuantity, true, false);
        SocketManager.GAME_SEND_STATS_PACKET(buyer);
        sendMerchantItemList(buyer, botId);
        if (buyer.getGameClient() != null) {
            SocketManager.GAME_SEND_BUY_OK_PACKET(buyer.getGameClient());
        }
        return true;
    }

    private void sendToMap(GameMap map, String packet) {
        if (packet != null && packet.startsWith("cMK|")) {
            String[] parts = packet.split("\\|", 4);
            if (parts.length >= 4) {
                BotChatAgent.getInstance().recordBotMessage(map.getId(), parts[2], parts[3]);
            }
        }
        for (Player p : map.getPlayers()) {
            if (p != null) {
                p.send(packet);
            }
        }
    }

    // ------------------------------------------------------------------
    // Agent conversationnel (reponses aux joueurs)
    // ------------------------------------------------------------------

    /** Un joueur parle sur la carte (chat local ou canal Incarnam). */
    public void onPlayerChat(Player player, String message) {
        if (player == null || message == null || player.getFight() != null) {
            return;
        }
        BotChatAgent agent = BotChatAgent.getInstance();
        if (!agent.isEnabled()) {
            return;
        }
        String text = message.trim();
        if (text.isEmpty()) {
            return;
        }
        GameMap map = player.getCurMap();
        if (map == null) {
            return;
        }
        List<BotChatAgent.BotPersona> personas = new ArrayList<>();
        boolean addressed;
        long now = System.currentTimeMillis();
        String normalized = BotKnowledge.normalize(text);
        String padded = " " + normalized.replaceAll("[^a-z0-9-]+", " ").trim() + " ";
        boolean followCommand = padded.contains(" suis moi ") || padded.contains(" suis-moi ")
                || padded.contains(" suivez moi ") || padded.contains(" suivez-moi ")
                || padded.contains(" viens avec moi ") || padded.contains(" accompagne moi ")
                || padded.contains(" accompagne-moi ");
        boolean stopCommand = padded.contains(" arrete de me suivre ") || padded.contains(" arrete de suivre ")
                || padded.contains(" reste ici ") || padded.contains(" ne me suis plus ")
                || padded.contains(" demi tour ") || padded.contains(" stop ");
        boolean command = followCommand || stopCommand;
        BotChatIntent.Kind intent = BotChatIntent.classify(text);
        if (intent == BotChatIntent.Kind.ACK && !command) {
            return;
        }
        synchronized (configLock) {
            List<Bot> onMap = new ArrayList<>();
            for (Bot b : bots) {
                if (b.aiEnabled && !b.hidden && b.map != null && b.map.getId() == map.getId()) {
                    onMap.add(b);
                }
            }
            if (onMap.isEmpty()) {
                return;
            }
            List<Bot> targets = new ArrayList<>();
            List<Bot> addressedBots = findAddressedBots(text, onMap);
            if (!addressedBots.isEmpty()) {
                targets.addAll(addressedBots);
                addressed = true;
            } else {
                Bot target = findRememberedTarget(player, map);
                if (target == null) {
                    target = findNearestBot(player, map, onMap);
                }
                if (target != null) {
                    targets.add(target);
                }
                addressed = false;
            }
            if (targets.isEmpty()) {
                return;
            }
            Bot primary = targets.get(0);
            if (!command && !addressed && intent == BotChatIntent.Kind.STATEMENT
                    && !agent.hasRecentConversation(primary.id, player.getId(), 180_000L)) {
                return;
            }
            if (stopCommand) {
                for (Bot b : onMap) {
                    if (b.followPlayerId == player.getId()) {
                        stopFollowing(b);
                    }
                }
            }
            int limit = Math.min(3, targets.size());
            for (int i = 0; i < limit; i++) {
                Bot target = targets.get(i);
                if (followCommand && !stopCommand) {
                    startFollowing(target, player, now);
                }
                personas.add(buildPersona(target, map, text));
                pauseAndFace(target, map, player, now);
                if (i == 0) {
                    lastTargetByPlayer.put(player.getId(), new LastTarget(map.getId(), target.id, now));
                }
            }
        }
        for (int i = 0; i < personas.size(); i++) {
            agent.onMapMessage(player, personas.get(i), text, addressed, i * 700L);
        }
    }

    /** Un joueur chuchote a un bot : renvoie true si le bot existe et prend le message en charge. */
    public boolean onPlayerPrivateMessage(Player player, String botName, String message) {
        if (player == null || botName == null || message == null) {
            return false;
        }
        BotChatAgent agent = BotChatAgent.getInstance();
        if (!agent.isEnabled()) {
            return false;
        }
        String text = message.trim();
        if (text.isEmpty()) {
            return false;
        }
        BotChatAgent.BotPersona persona;
        synchronized (configLock) {
            Bot target = botsByName.get(botName);
            if (target == null) {
                for (Bot b : bots) {
                    if (b.name.equalsIgnoreCase(botName)) {
                        target = b;
                        break;
                    }
                }
            }
            if (target == null || !target.aiEnabled) {
                return false;
            }
            if (BotChatIntent.classify(text) == BotChatIntent.Kind.ACK) {
                return true;
            }
            persona = buildPersona(target, target.map, text);
            if (player.getCurMap() != null && target.map != null
                    && player.getCurMap().getId() == target.map.getId()) {
                pauseAndFace(target, target.map, player, System.currentTimeMillis());
            }
        }
        if (persona == null) {
            return false;
        }
        agent.onPrivateMessage(player, persona, text);
        return true;
    }

    private List<Bot> findAddressedBots(String message, List<Bot> candidates) {
        String lower = message.toLowerCase(Locale.ROOT);
        List<Mention> found = new ArrayList<>();
        for (Bot b : candidates) {
            if (b.name == null || b.name.isEmpty()) {
                continue;
            }
            int index = indexOfMention(lower, b.name.toLowerCase(Locale.ROOT));
            if (index >= 0) {
                found.add(new Mention(b, index));
            }
        }
        found.sort((a, b) -> Integer.compare(a.index, b.index));
        List<Bot> out = new ArrayList<>();
        for (Mention mention : found) {
            if (!out.contains(mention.bot)) {
                out.add(mention.bot);
                if (out.size() >= 3) {
                    break;
                }
            }
        }
        return out;
    }

    private Bot findAddressedBot(String message, List<Bot> candidates) {
        List<Bot> all = findAddressedBots(message, candidates);
        return all.isEmpty() ? null : all.get(0);
    }

    private static int indexOfMention(String lowerMessage, String lowerName) {
        if (lowerName.isEmpty()) {
            return -1;
        }
        int from = 0;
        while (true) {
            int idx = lowerMessage.indexOf(lowerName, from);
            if (idx < 0) {
                return -1;
            }
            int end = idx + lowerName.length();
            boolean leftOk = idx == 0 || !isNameChar(lowerMessage.charAt(idx - 1));
            boolean rightOk = end >= lowerMessage.length() || !isNameChar(lowerMessage.charAt(end));
            if (leftOk && rightOk) {
                return idx;
            }
            from = idx + 1;
        }
    }

    private static boolean isNameChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_';
    }

    private Bot findNearestBot(Player player, GameMap map, List<Bot> onMap) {
        int playerCell = player.getCurCell() == null ? 0 : player.getCurCell().getId();
        Bot best = null;
        int bestDistance = Integer.MAX_VALUE;
        for (Bot b : onMap) {
            int dist = PathFinding.getDistanceBetween(map, playerCell, b.cell);
            if (dist < bestDistance) {
                bestDistance = dist;
                best = b;
            }
        }
        return best;
    }

    /**
     * Dernier bot avec qui le joueur a parle sur cette carte : on continue avec
     * lui meme s'il est loin, mais jamais depuis une autre carte.
     */
    private Bot findRememberedTarget(Player player, GameMap map) {
        LastTarget last = lastTargetByPlayer.get(player.getId());
        if (last == null) {
            return null;
        }
        long now = System.currentTimeMillis();
        Bot b = botsById.get(last.botId);
        if (b == null || !b.aiEnabled || b.map == null || b.map.getId() != map.getId()) {
            return null;
        }
        boolean memoryActive = BotChatAgent.getInstance().hasRecentConversation(last.botId, player.getId(), Long.MAX_VALUE);
        if (!memoryActive && now - last.at > STICKY_TARGET_FALLBACK_TTL_MS) {
            lastTargetByPlayer.remove(player.getId(), last);
            return null;
        }
        return b;
    }

    private List<String> collectRoleLines(String botName) {
        List<String> lines = new ArrayList<>();
        for (Conversation c : conversations) {
            addRoleLines(c, botName, lines);
        }
        for (Conversation c : incarnamConversations) {
            addRoleLines(c, botName, lines);
        }
        return lines;
    }

    private static void addRoleLines(Conversation c, String botName, List<String> out) {
        for (Line line : c.lines) {
            if (out.size() >= 4) {
                return;
            }
            if (line.from != null && line.from.equalsIgnoreCase(botName)) {
                String text = line.text == null ? "" : line.text.trim();
                if (!text.isEmpty() && !out.contains(text)) {
                    out.add(text);
                }
            }
        }
    }

    private BotChatAgent.BotPersona buildPersona(Bot b, GameMap map, String message) {
        GameMap botMap = b.map != null ? b.map : map;
        String subArea = "";
        List<String> nearbyBots = new ArrayList<>();
        List<String> nearbyPlayers = new ArrayList<>();
        if (botMap != null) {
            if (botMap.getSubArea() != null && botMap.getSubArea().getName() != null) {
                subArea = botMap.getSubArea().getName();
            }
            for (Bot other : bots) {
                if (other != b && !other.hidden && other.map != null && other.map.getId() == botMap.getId()) {
                    if (other.name != null && !other.name.isEmpty() && !nearbyBots.contains(other.name)) {
                        nearbyBots.add(other.name);
                        if (nearbyBots.size() >= 8) {
                            break;
                        }
                    }
                }
            }
            for (Player p : botMap.getPlayers()) {
                if (p != null && p.isOnline() && p.getName() != null && !p.getName().isEmpty()
                        && !p.getName().equalsIgnoreCase(b.name) && !nearbyPlayers.contains(p.getName())) {
                    nearbyPlayers.add(p.getName());
                    if (nearbyPlayers.size() >= 6) {
                        break;
                    }
                }
            }
        }
        List<String> roleLines = collectRoleLines(b.name);
        return new BotChatAgent.BotPersona(
                b.id, b.name, b.breed, b.sex, b.level, b.mapId, b.cell,
                subArea, describeBotActivity(b), nearbyBots, nearbyPlayers,
                b.aiPrompt, buildKnowledgeText(message, map), b.phrases, roleLines);
    }

    private String buildKnowledgeText(String message, GameMap map) {
        StringBuilder sb = new StringBuilder();
        String staticKnowledge = BotKnowledge.lookup(message, 2);
        if (!staticKnowledge.isEmpty()) {
            sb.append(staticKnowledge).append(' ');
        }
        String facts = buildServerFacts();
        if (!facts.isEmpty()) {
            sb.append(facts);
        }
        return sb.toString().trim();
    }

    private String buildServerFacts() {
        StringBuilder sb = new StringBuilder();
        sb.append("Taux actuels du serveur : XP x").append(Config.rateXp)
                .append(", drop x").append(Config.rateDrop)
                .append(", kamas x").append(Config.rateKamas)
                .append(", metiers x").append(Config.rateJob)
                .append(", forgemagie x").append(Config.rateFm)
                .append(", honneur x").append(Config.rateHonor);
        if (Config.rateProspectThreshold > 0) {
            sb.append(", prospection minimum ").append((int) Config.rateProspectThreshold);
        }
        sb.append(". ");
        List<String> merchants = new ArrayList<>();
        for (Bot b : bots) {
            if (b.merchant && !b.merchantItems.isEmpty() && b.name != null) {
                StringBuilder item = new StringBuilder(b.name).append(" (carte ").append(b.mapId);
                if (b.map != null && b.map.getSubArea() != null && b.map.getSubArea().getName() != null) {
                    item.append(", ").append(b.map.getSubArea().getName());
                }
                int shown = 0;
                for (MerchantItem mi : b.merchantItems) {
                    if (shown >= 3) {
                        break;
                    }
                    if (mi.template != null && mi.template.getName() != null && !mi.template.getName().isEmpty()) {
                        if (shown == 0) {
                            item.append(" : ");
                        } else {
                            item.append(", ");
                        }
                        item.append(mi.template.getName());
                        shown++;
                    }
                }
                item.append(')');
                merchants.add(item.toString());
            }
        }
        if (!merchants.isEmpty()) {
            sb.append("Boutiques de bots : ");
            int limit = Math.min(7, merchants.size());
            for (int i = 0; i < limit; i++) {
                if (i > 0) {
                    sb.append(" ; ");
                }
                sb.append(merchants.get(i));
            }
            sb.append(". ");
        }
        return sb.toString().trim();
    }

    private static String describeBotActivity(Bot b) {
        if (b.merchant) {
            return "marchand : tu vends des objets aux joueurs";
        }
        if (b.lumberjack) {
            return "bûcheron : tu coupes du frêne dans la forêt";
        }
        if (b.farmer) {
            return "paysan : tu récoltes du blé dans les champs";
        }
        if (b.fisher) {
            return "pêcheur : tu pêches au bord de l'eau";
        }
        if (b.zaapTraveler) {
            return "voyageur qui apparaît devant un zaap et repart vers une autre carte";
        }
        if (b.traveler) {
            return b.teleportBack ? "membre d'un convoi qui voyage vers Astrub" : "voyageur qui parcourt les cartes";
        }
        return "aventurier qui se promène et discute avec les joueurs";
    }

    /** Indique si un bot actif pour l'agent est bien present sur la carte. */
    public boolean isBotOnMap(int botId, int mapId) {
        Bot b = botsById.get(botId);
        return b != null && b.aiEnabled && !b.hidden && b.map != null && b.map.getId() == mapId;
    }

    /** Indique si le bot existe toujours et participe a l'agent conversationnel. */
    public boolean isBotActive(int botId) {
        Bot b = botsById.get(botId);
        return b != null && b.aiEnabled;
    }

    private void startFollowing(Bot b, Player player, long now) {
        if (b == null || b.traveler || b.merchant || player == null) {
            return;
        }
        b.followPlayerId = player.getId();
        b.followUntil = now + 180_000L;
        b.nextFollowMoveAt = Math.max(b.nextFollowMoveAt, now + 3200L);
    }

    private void stopFollowing(Bot b) {
        if (b == null) {
            return;
        }
        b.followPlayerId = 0;
        b.followUntil = 0L;
        b.nextFollowMoveAt = 0L;
    }

    /** Fait suivre le joueur au bot (commande RP « suis-moi »). */
    private boolean tickFollow(Bot b, GameMap map, long now) {
        if (map == null || b.traveler || b.merchant || b.followPlayerId <= 0 || now > b.followUntil) {
            b.followPlayerId = 0;
            b.followUntil = 0L;
            return false;
        }
        Player leader = World.world.getPlayer(b.followPlayerId);
        if (leader == null || !leader.isOnline() || leader.getCurMap() == null
                || leader.getCurMap().getId() != map.getId()) {
            stopFollowing(b);
            return false;
        }
        if (now < b.busyUntil || now < b.nextFollowMoveAt) {
            return true;
        }
        int leaderCell = leader.getCurCell() == null ? 0 : leader.getCurCell().getId();
        if (leaderCell <= 0 || b.cell <= 0) {
            b.nextFollowMoveAt = now + 800L;
            return true;
        }
        int distance = PathFinding.getDistanceBetween(map, b.cell, leaderCell);
        if (distance <= 1) {
            b.nextFollowMoveAt = now + 800L;
            return true;
        }
        Set<Integer> walkable = getWalkableSet(map);
        char[] dirs = {'a', 'b', 'c', 'd', 'e', 'f', 'g', 'h'};
        ComputedPath bestPath = null;
        int bestCell = 0;
        for (char dir : dirs) {
            int candidate = PathFinding.GetCaseIDFromDirection(leaderCell, dir, map, false);
            if (candidate <= 0 || candidate == b.cell || !walkable.contains(candidate)) {
                continue;
            }
            ComputedPath path = tryPath(b, map, candidate);
            if (path != null && (bestPath == null || path.steps < bestPath.steps)) {
                bestPath = path;
                bestCell = candidate;
                if (path.steps <= 2) {
                    break;
                }
            }
        }
        if (bestPath != null) {
            sendMove(b, map, bestPath);
            b.cell = bestCell;
            long arrival = now + moveDuration(bestPath);
            b.nextActionAt = arrival + 120L;
            b.nextFollowMoveAt = arrival + 250L;
            return true;
        }
        b.nextFollowMoveAt = now + 900L;
        return true;
    }

    private static final class Mention {
        final Bot bot;
        final int index;

        Mention(Bot bot, int index) {
            this.bot = bot;
            this.index = index;
        }
    }

    /** Fait brièvement s'arrêter le bot et se tourner vers le joueur qui lui parle. */
    private void pauseAndFace(Bot b, GameMap map, Player player, long now) {
        if (b == null || map == null || player == null) {
            return;
        }
        b.busyUntil = Math.max(b.busyUntil, now + 3000L);
        int playerCell = player.getCurCell() == null ? 0 : player.getCurCell().getId();
        if (playerCell <= 0 || b.cell <= 0) {
            return;
        }
        char dir = PathFinding.getDirBetweenTwoCase(b.cell, playerCell, map, false);
        if (dir >= 'a' && dir <= 'h') {
            int orientation = dir - 'a';
            if (orientation != b.orientation) {
                b.orientation = orientation;
                sendToMap(map, "eD" + b.id + "|" + orientation);
            }
        }
    }

    private static boolean hasPlayers(GameMap map) {
        List<Player> players = map.getPlayers();
        return players != null && !players.isEmpty();
    }

    // ------------------------------------------------------------------
    // Compagnon / mercenaire PNJ (/compagnon)
    // ------------------------------------------------------------------

    /** Nombre de compagnons actuellement actifs (tous joueurs confondus). */
    public int getCompanionCount() {
        return companionsByOwner.size();
    }

    /** Indique si le joueur a deja un compagnon actif. */
    public boolean hasCompanion(Player player) {
        return player != null && companionsByOwner.containsKey(player.getId());
    }

    /** Niveau effectif du compagnon (meme niveau que le joueur + decalage configure). */
    public int computeCompanionLevel(Player player) {
        if (player == null) {
            return 1;
        }
        int lvl = player.getLevel() + CompanionSettings.getLevelOffset();
        return Math.max(1, Math.min(200, lvl));
    }

    /**
     * Invoque le compagnon du joueur a cote de lui sur sa carte.
     *
     * @return l'id de l'acteur cree, ou un code negatif (-1 deja actif, -2 limite serveur, -3 carte/case invalide)
     */
    public int summonCompanion(Player player, int classe) {
        if (player == null || !player.isOnline() || player.getCurMap() == null) {
            return -3;
        }
        if (companionsByOwner.containsKey(player.getId())) {
            return -1;
        }
        if (companionsByOwner.size() >= CompanionSettings.getMaxActive()) {
            return -2;
        }
        GameMap map = player.getCurMap();
        int cell = pickCompanionCell(map, player);
        if (cell <= 0) {
            return -3;
        }
        Bot bot = new Bot();
        int candidateId = COMPANION_ID_BASE + player.getId();
        final int checkedId = candidateId;
        if (botsById.containsKey(candidateId) || companionsByOwner.values().stream().anyMatch(c -> c.id == checkedId)) {
            candidateId = COMPANION_ID_BASE + 100000 + player.getId();
        }
        int id = candidateId;
        bot.id = id;
        bot.companion = true;
        bot.ownerPlayerId = player.getId();
        bot.companionClass = classe;
        bot.breed = clamp(classe, 1, 12);
        bot.name = companionName(player);
        bot.sex = player.getSexe();
        bot.companionLevel = computeCompanionLevel(player);
        bot.level = bot.companionLevel;
        bot.weaponAppearance = CompanionFighter.weaponAppearanceFor(bot.breed, bot.companionLevel);
        int[] colors = player.getColors();
        for (int i = 0; i < 3; i++) {
            int color = colors != null && colors.length > i ? colors[i] : -1;
            bot.colors[i] = color == -1 ? "-1" : Integer.toHexString(color);
        }
        bot.map = map;
        bot.mapId = map.getId();
        bot.cell = cell;
        bot.orientation = random.nextInt(8);
        bot.hidden = false;
        bot.silent = true;
        bot.aiEnabled = false;
        bot.nextActionAt = System.currentTimeMillis() + 500L;
        companionsByOwner.put(player.getId(), bot);

        String add = "GM|+" + gmPacket(bot);
        for (Player p : map.getPlayers()) {
            if (p != null) {
                p.send(add);
            }
        }
        Main.logger.info(String.format("[Compagnon] %s invoque %s (niveau %d, classe %d) sur la carte %d",
                player.getName(), bot.name, bot.companionLevel, bot.companionClass, map.getId()));
        return bot.id;
    }

    /** Renvoie le compagnon du joueur (le retire de la carte). */
    public boolean dismissCompanion(Player player) {
        if (player == null) {
            return false;
        }
        Bot b = companionsByOwner.remove(player.getId());
        if (b == null) {
            return false;
        }
        hideCompanionActor(b);
        return true;
    }

    private void dismissCompanionById(Bot b) {
        if (b == null) {
            return;
        }
        companionsByOwner.remove(b.ownerPlayerId, b);
        hideCompanionActor(b);
    }

    private void dismissAllCompanions() {
        for (Bot b : new ArrayList<>(companionsByOwner.values())) {
            dismissCompanionById(b);
        }
    }

    private static String companionName(Player player) {
        String name = "Eni " + (player != null && player.getName() != null ? player.getName() : "Joueur");
        return name.length() > 24 ? name.substring(0, 24) : name;
    }

    private void hideCompanionActor(Bot b) {
        if (b == null || b.hidden) {
            return;
        }
        GameMap map = b.map;
        if (map != null) {
            String remove = "GM|-" + b.id;
            for (Player p : map.getPlayers()) {
                if (p != null) {
                    p.send(remove);
                }
            }
        }
        b.hidden = true;
    }

    private void showCompanionNearOwner(Bot b, GameMap map, Player owner) {
        if (b == null || map == null) {
            return;
        }
        int cell = pickCompanionCell(map, owner);
        if (cell <= 0 && owner != null && owner.getCurCell() != null) {
            cell = owner.getCurCell().getId();
        }
        if (cell <= 0) {
            return;
        }
        b.map = map;
        b.mapId = map.getId();
        b.cell = cell;
        b.orientation = random.nextInt(8);
        b.hidden = false;
        b.nextActionAt = System.currentTimeMillis() + 400L;
        String add = "GM|+" + gmPacket(b);
        for (Player p : map.getPlayers()) {
            if (p != null) {
                p.send(add);
            }
        }
    }

    private int pickCompanionCell(GameMap map, Player owner) {
        if (map == null || owner == null || owner.getCurCell() == null) {
            return 0;
        }
        Set<Integer> walkable = getWalkableSet(map);
        int ownerCell = owner.getCurCell().getId();
        char[] dirs = {'a', 'b', 'c', 'd', 'e', 'f', 'g', 'h'};
        List<Integer> candidates = new ArrayList<>();
        for (char dir : dirs) {
            int candidate = PathFinding.GetCaseIDFromDirection(ownerCell, dir, map, false);
            if (candidate <= 0 || !walkable.contains(candidate)) {
                continue;
            }
            GameCase gc = map.getCase(candidate);
            if (gc != null && gc.getPlayers().isEmpty() && gc.getFighters().isEmpty()) {
                candidates.add(candidate);
            }
        }
        if (!candidates.isEmpty()) {
            return candidates.get(random.nextInt(candidates.size()));
        }
        List<Integer> cells = getWalkableCells(map);
        if (!cells.isEmpty()) {
            return pickSpawnCell(map, cells);
        }
        return ownerCell;
    }

    /**
     * Ajoute le compagnon des joueurs presents dans un combat PvM/Dopeul au
     * meme camp que son proprietaire.
     */
    public void attachCompanionToFight(Fight fight) {
        attachCompanionToFight(fight, true);
    }

    /**
     * @param broadcastJoin true pour envoyer le paquet GM|+ du compagnon aux
     *                      joueurs du combat (ajout en cours de placement apres
     *                      l'envoi initial des GM, ou a la fin du placement) ;
     *                      false quand l'appelant diffuse deja tous les GM.
     */
    public void attachCompanionToFight(Fight fight, boolean broadcastJoin) {
        if (fight == null || !CompanionSettings.isEnabled() || companionsByOwner.isEmpty()) {
            return;
        }
        int type = fight.getType();
        if (type != Constant.FIGHT_TYPE_PVM && type != Constant.FIGHT_TYPE_DOPEUL) {
            return;
        }
        for (int team = 0; team <= 1; team++) {
            Map<Integer, Fighter> teamMap = team == 0 ? fight.getTeam0() : fight.getTeam1();
            if (teamMap == null || teamMap.isEmpty()) {
                continue;
            }
            for (Fighter ownerFighter : new ArrayList<>(teamMap.values())) {
                if (ownerFighter == null) {
                    continue;
                }
                Player player = ownerFighter.getPlayer();
                if (player == null) {
                    continue;
                }
                Bot b = companionsByOwner.get(player.getId());
                if (b == null || !CompanionSettings.isClassSupported(b.companionClass)) {
                    continue;
                }
                if (fight.getTeam0().containsKey(b.id) || fight.getTeam1().containsKey(b.id)) {
                    continue;
                }
                int lvl = computeCompanionLevel(player);
                b.companionLevel = lvl;
                b.level = lvl;
                GameCase cell = fight.findFreeCellForCompanion(ownerFighter);
                if (cell == null) {
                    continue;
                }
                hideCompanionActor(b);
                CompanionFighter companionFighter = new CompanionFighter(b.id, fight, player, b.companionClass, lvl);
                companionFighter.setInvocator(ownerFighter);
                companionFighter.setTeam(team);
                companionFighter.setCell(cell);
                cell.addFighter(companionFighter);
                companionFighter.fullPdv();
                fight.addFighterInTeam(companionFighter, team);
                if (fight.getMapOld() != null) {
                    int teamId = team == 0 && fight.getInit0() != null ? fight.getInit0().getId()
                            : (fight.getInit1() != null ? fight.getInit1().getId() : companionFighter.getId());
                    SocketManager.GAME_SEND_ADD_IN_TEAM_PACKET_TO_MAP(fight.getMapOld(), teamId, companionFighter);
                }
                if (broadcastJoin) {
                    SocketManager.GAME_SEND_FIGHT_PLAYER_JOIN(fight, 7, companionFighter);
                }
                Main.logger.info(String.format("[Compagnon] %s rejoint le combat de %s (niveau %d, classe %d)",
                        b.name, player.getName(), lvl, b.companionClass));
            }
        }
    }

    /** Synchronise la presence du compagnon quand son proprietaire change de carte. */
    private void syncCompanionOnMapEntry(Player player) {
        if (player == null || player.getCurMap() == null) {
            return;
        }
        Bot b = companionsByOwner.get(player.getId());
        if (b == null) {
            return;
        }
        GameMap map = player.getCurMap();
        if (player.getFight() != null) {
            hideCompanionActor(b);
            b.map = map;
            b.mapId = map.getId();
            return;
        }
        if (b.hidden || b.map == null || b.map.getId() != map.getId()) {
            if (!b.hidden) {
                hideCompanionActor(b);
            }
            b.companionLevel = computeCompanionLevel(player);
            b.level = b.companionLevel;
            b.weaponAppearance = CompanionFighter.weaponAppearanceFor(b.breed, b.companionLevel);
            showCompanionNearOwner(b, map, player);
        }
    }

    private void tickCompanion(Bot b, long now) {
        Player owner = World.world.getPlayer(b.ownerPlayerId);
        if (owner == null || !owner.isOnline() || owner.getCurMap() == null || owner.getCurCell() == null) {
            dismissCompanionById(b);
            return;
        }
        GameMap ownerMap = owner.getCurMap();
        if (owner.getFight() != null) {
            if (!b.hidden) {
                hideCompanionActor(b);
            }
            b.map = ownerMap;
            b.mapId = ownerMap.getId();
            return;
        }
        if (b.hidden || b.map == null || b.map.getId() != ownerMap.getId()) {
            if (!b.hidden) {
                hideCompanionActor(b);
            }
            b.companionLevel = computeCompanionLevel(owner);
            b.level = b.companionLevel;
            b.weaponAppearance = CompanionFighter.weaponAppearanceFor(b.breed, b.companionLevel);
            showCompanionNearOwner(b, ownerMap, owner);
            return;
        }
        GameMap map = ownerMap;
        int targetLevel = computeCompanionLevel(owner);
        if (targetLevel != b.companionLevel) {
            b.companionLevel = targetLevel;
            b.level = targetLevel;
            b.weaponAppearance = CompanionFighter.weaponAppearanceFor(b.breed, b.companionLevel);
            String remove = "GM|-" + b.id;
            String add = "GM|+" + gmPacket(b);
            for (Player p : map.getPlayers()) {
                if (p != null) {
                    p.send(remove);
                    p.send(add);
                }
            }
        }
        if (now < b.nextActionAt) {
            return;
        }
        int ownerCell = owner.getCurCell().getId();
        if (ownerCell <= 0 || b.cell <= 0) {
            b.nextActionAt = now + 800L;
            return;
        }
        int distance = PathFinding.getDistanceBetween(map, b.cell, ownerCell);
        if (distance <= 1) {
            int dir = orientationFromTo(b.cell, ownerCell, map.getW());
            if (dir >= 0 && dir != b.orientation) {
                b.orientation = dir;
                sendToMap(map, "eD" + b.id + "|" + dir);
            }
            b.nextActionAt = now + 700L;
            return;
        }
        Set<Integer> walkable = getWalkableSet(map);
        char[] dirs = {'a', 'b', 'c', 'd', 'e', 'f', 'g', 'h'};
        ComputedPath bestPath = null;
        int bestCell = 0;
        for (char dir : dirs) {
            int candidate = PathFinding.GetCaseIDFromDirection(ownerCell, dir, map, false);
            if (candidate <= 0 || candidate == b.cell || !walkable.contains(candidate)) {
                continue;
            }
            ComputedPath path = tryPath(b, map, candidate);
            if (path != null && (bestPath == null || path.steps < bestPath.steps)) {
                bestPath = path;
                bestCell = candidate;
                if (path.steps <= 2) {
                    break;
                }
            }
        }
        if (bestPath != null) {
            sendMove(b, map, bestPath);
            b.cell = bestCell;
            b.nextActionAt = now + moveDuration(bestPath) + 180L;
            return;
        }
        b.nextActionAt = now + 900L;
    }

    // ------------------------------------------------------------------
    // Arrivee d'un joueur sur une carte
    // ------------------------------------------------------------------

    public void onPlayerEnterMap(Player player) {
        if (player == null || player.getCurMap() == null) {
            return;
        }
        ensureStarted();
        synchronized (configLock) {
            if (player.getCurMap() == null) {
                return;
            }
            int mapId = player.getCurMap().getId();
            syncCompanionOnMapEntry(player);
            List<Bot> onMap = new ArrayList<>();
            for (Bot b : bots) {
                if (b.map != null && b.map.getId() == mapId && !b.hidden && b.mobFight == null) {
                    onMap.add(b);
                }
            }
            for (Bot b : onMap) {
                if (b.merchant) {
                    continue;
                }
                player.send("GM|+" + gmPacket(b));
            }
            for (Bot companion : companionsByOwner.values()) {
                if (companion.ownerPlayerId == player.getId()) {
                    continue;
                }
                if (companion.map != null && companion.map.getId() == mapId && !companion.hidden) {
                    player.send("GM|+" + gmPacket(companion));
                }
            }
            if (!onMap.isEmpty()) {
                maybeGreet(player, onMap);
            }
        }
    }

    private void maybeGreet(Player player, List<Bot> onMap) {
        if (greetings.isEmpty()) {
            return;
        }
        long now = System.currentTimeMillis();
        Long last = lastGreet.get(player.getName());
        if (last != null && now - last < greetingCooldownMinutes * 60_000L) {
            return;
        }
        lastGreet.put(player.getName(), now);

        List<Bot> talkers = new ArrayList<>();
        for (Bot b : onMap) {
            if (!b.silent) {
                talkers.add(b);
            }
        }
        if (talkers.isEmpty()) {
            return;
        }
        Bot bot = talkers.get(random.nextInt(talkers.size()));
        List<String> pool = bot.greetings.isEmpty() ? greetings : bot.greetings;
        String text = pool.get(random.nextInt(pool.size())).replace("#name", player.getName());
        int mapId = player.getCurMap().getId();
        int botId = bot.id;
        String botName = bot.name;
        int greetGeneration = generation;

        TimerWaiter.addNext(() -> {
            try {
                if (greetGeneration != generation) {
                    return;
                }
                if (player.getCurMap() == null || player.getCurMap().getId() != mapId || !player.isOnline()) {
                    return;
                }
                sendToMap(player.getCurMap(), "cMK|" + botId + "|" + botName + "|" + text);
            } catch (Exception ignored) {
            }
        }, 1500 + random.nextInt(2500), TimeUnit.MILLISECONDS);
    }

    // ------------------------------------------------------------------
    // Boucle de vie
    // ------------------------------------------------------------------

    private void tick() {
        long now = System.currentTimeMillis();
        try {
            checkConfigReload(now);
        } catch (Exception e) {
            Main.logger.error("[Bots] erreur rechargement configuration", e);
        }
        try {
            if (!CompanionSettings.isEnabled()) {
                if (!companionsByOwner.isEmpty()) {
                    dismissAllCompanions();
                }
            } else if (!companionsByOwner.isEmpty()) {
                for (Bot companion : new ArrayList<>(companionsByOwner.values())) {
                    try {
                        tickCompanion(companion, now);
                    } catch (Exception e) {
                        Main.logger.warn("[Compagnon] Erreur compagnon " + companion.name, e);
                        companion.nextActionAt = now + 2000L;
                    }
                }
            }
        } catch (Exception e) {
            Main.logger.error("[Compagnon] erreur boucle compagnon", e);
        }
        Map<Integer, Boolean> inhabitedCache = new HashMap<>();

        for (Bot b : bots) {
            try {
                if (b.followPlayerId > 0 && tickFollow(b, b.map, now)) {
                    continue;
                }
                if (b.merchant) {
                    tickMerchantAdvert(b, now);
                    continue;
                }
                if (now < b.nextActionAt || now < b.busyUntil) {
                    continue;
                }
                GameMap map = b.map;
                if (map == null) {
                    b.nextActionAt = now + 4000;
                    continue;
                }

                if (b.traveler) {
                    boolean inhabited = inhabitedCache.computeIfAbsent(map.getId(), id -> hasPlayers(map));
                    tickTraveler(b, map, inhabited, now);
                    continue;
                }

                boolean inhabited = inhabitedCache.computeIfAbsent(map.getId(), id -> hasPlayers(map));
                if (b.mobFighter) {
                    tickMobFighter(b, map, inhabited, now);
                    continue;
                }
                if (b.lumberjack) {
                    tickLumberjack(b, map, inhabited, now);
                    continue;
                }
                if (!inhabited) {
                    b.nextActionAt = now + 2500 + random.nextInt(3000);
                    continue;
                }
                if (b.fisher) {
                    tickFisher(b, map, now);
                    continue;
                }
                if (b.farmer) {
                    tickFarmer(b, map, now);
                    continue;
                }
                botAction(b, map, now);
            } catch (Exception e) {
                if (b.mobFighter) {
                    Main.logger.warn("[Bots] Erreur combattant " + b.name, e);
                }
                b.nextActionAt = now + 4000;
            }
        }

        try {
            tickConversations(now);
        } catch (Exception e) {
            Main.logger.error("[Bots] erreur conversation", e);
        }
    }

    /** Marchand : annonce son article dans le canal commerce a intervalle regulier. */
    private void tickMerchantAdvert(Bot b, long now) {
        if (b.merchantMessage == null || b.merchantMessage.isEmpty() || b.merchantItems.isEmpty()) {
            return;
        }
        if (now < b.nextMerchantAdvertAt) {
            return;
        }
        long interval = Math.max(10, b.merchantMessageIntervalSeconds) * 1000L;
        b.nextMerchantAdvertAt = now + interval + random.nextInt(10000) - 5000L;
        if (World.world.getOnlinePlayers().isEmpty()) {
            return;
        }
        MerchantItem item = b.merchantItems.get(0);
        String itemName = item.template != null && item.template.getName() != null && !item.template.getName().isEmpty()
                ? item.template.getName() : "objet";
        // Le client Dofus Retro remplace le marqueur "°<index>" par un lien objet
        // gras/cliquable, a partir des donnees ajoutees en 4e champ du paquet cMK.
        String itemMarker = item.template != null ? "°0" : itemName;
        String itemData = item.template != null ? item.template.getId() + "!." : "";
        String price = formatMerchantPrice(merchantPrice(item));
        String pos = b.map == null ? "" : "[" + b.map.getX() + "," + b.map.getY() + "]";
        String text = b.merchantMessage
                .replace("%item%", itemMarker)
                .replace("%itemName%", itemName)
                .replace("%price%", price)
                .replace("%pos%", pos)
                .replace("%city%", b.merchantCity == null ? "" : b.merchantCity)
                .replace("%name%", b.name)
                .replace("|", " ")
                .trim();
        if (text.isEmpty()) {
            return;
        }
        String packet = "cMK:|" + b.id + "|" + b.name + "|" + text + "|" + itemData;
        for (Player target : World.world.getOnlinePlayers()) {
            if (target != null && target.isOnline()) {
                try {
                    target.send(packet);
                } catch (Exception ignored) {
                }
            }
        }
    }

    /** Formate un prix lisible dans le chat : 1000 kamas, 10k, 200k, 1M, 2.8M... */
    private static String formatMerchantPrice(int price) {
        if (price < 0) {
            price = 0;
        }
        if (price < 10000) {
            return price + " kamas";
        }
        if (price < 1000000) {
            return compactAmount(price / 1000.0) + "k";
        }
        return compactAmount(price / 1000000.0) + "M";
    }

    private static String compactAmount(double value) {
        if (Math.abs(value - Math.rint(value)) < 0.05) {
            return String.valueOf(Math.round(value));
        }
        String s = String.format(Locale.ROOT, "%.1f", value);
        if (s.endsWith(".0")) {
            s = s.substring(0, s.length() - 2);
        }
        return s;
    }

    /** Pecheur : reste sur place, regarde la zone de peche et joue l'animation de peche. */
    private void tickFisher(Bot b, GameMap map, long now) {
        if (b.fishingCell <= 0) {
            b.nextActionAt = now + 10000;
            return;
        }
        int dir = orientationFromTo(b.cell, b.fishingCell, map.getW());
        if (dir >= 0 && dir != b.orientation) {
            b.orientation = dir;
            sendToMap(map, "eD" + b.id + "|" + dir);
        }
        int duration = 6000 + random.nextInt(5000);
        // GA0;501;<actorId>;<cellDePeche>,<duree> : animation de recolte/peche
        SocketManager.GAME_SEND_GA_PACKET_TO_MAP(map, "0", 501, b.id, b.fishingCell + "," + duration);
        b.nextActionAt = now + duration + 1200L + random.nextInt(2500);
    }

    private void botAction(Bot b, GameMap map, long now) {
        double r = random.nextDouble();
        if (r < 0.66) {
            doMove(b, map, now);
        } else if (r < 0.83) {
            doSpeak(b, map, now);
        } else if (r < 0.93) {
            doEmote(b, map, now);
        } else {
            doLook(b, map, now);
        }
    }

    private void tickLumberjack(Bot b, GameMap map, boolean inhabited, long now) {
        if (!inhabited) {
            b.pendingHarvestTree = 0;
            b.nextActionAt = now + 2500 + random.nextInt(3000);
            return;
        }
        if (b.harvestTrees.isEmpty()) {
            botAction(b, map, now);
            return;
        }
        if (b.pendingHarvestTree > 0) {
            int treeCell = b.pendingHarvestTree;
            b.pendingHarvestTree = 0;
            if (isAshTree(map, treeCell) && isTreeReady(map, treeCell)
                    && PathFinding.getDistanceBetween(map, b.cell, treeCell) <= 1) {
                startHarvest(b, map, treeCell, now);
            } else {
                b.nextActionAt = now + 800 + random.nextInt(1200);
            }
            return;
        }

        List<Integer> ready = new ArrayList<>();
        for (int treeCell : b.harvestTrees) {
            if (isAshTree(map, treeCell) && isTreeReady(map, treeCell)) {
                ready.add(treeCell);
            }
        }
        if (ready.isEmpty()) {
            // Tous les frenes autorises sont en repousse : le bot patiente un peu.
            double r = random.nextDouble();
            if (r < 0.15 && !b.phrases.isEmpty()) {
                String msg = b.phrases.get(random.nextInt(b.phrases.size()));
                sendToMap(map, "cMK|" + b.id + "|" + b.name + "|" + msg);
                b.nextActionAt = now + 6000L + random.nextInt(6000);
            } else if (r < 0.30) {
                doEmote(b, map, now);
            } else {
                b.nextActionAt = now + 2000 + random.nextInt(2500);
            }
            return;
        }

        Collections.shuffle(ready, random);
        Set<Integer> walkable = getWalkableSet(map);
        int targetTree = 0;
        int targetCell = 0;
        ComputedPath path = null;
        for (int treeCell : ready) {
            if (PathFinding.getDistanceBetween(map, b.cell, treeCell) <= 1) {
                startHarvest(b, map, treeCell, now);
                return;
            }
            List<Integer> adjacent = adjacentWalkableCells(map, treeCell, walkable, b.cell);
            Collections.shuffle(adjacent, random);
            for (int candidate : adjacent) {
                ComputedPath candidatePath = tryPath(b, map, candidate);
                if (candidatePath != null) {
                    targetTree = treeCell;
                    targetCell = candidate;
                    path = candidatePath;
                    break;
                }
            }
            if (path != null) break;
        }
        if (path == null) {
            b.nextActionAt = now + 1500 + random.nextInt(2000);
            return;
        }
        sendMove(b, map, path);
        b.cell = targetCell;
        b.pendingHarvestTree = targetTree;
        b.nextActionAt = now + moveDuration(path) + 150L + random.nextInt(500);
    }

    private void startHarvest(Bot b, GameMap map, int treeCell, long now) {
        int diff = treeCell - b.cell;
        int w = map.getW();
        int dir = diff == w ? 1 : diff == w - 1 ? 3 : diff == -w ? 5 : diff == -(w - 1) ? 7 : -1;
        if (dir >= 0 && dir != b.orientation) {
            b.orientation = dir;
            sendToMap(map, "eD" + b.id + "|" + dir);
        }
        map.setAnimationState(treeCell, TREE_LOCKED);
        String actionParams = treeCell + "," + ASH_HARVEST_DURATION_MS;
        SocketManager.GAME_SEND_GA_PACKET_TO_MAP(map, "0", 501, b.id, actionParams);
        b.nextActionAt = now + ASH_HARVEST_DURATION_MS + 900L + random.nextInt(500);

        final GameMap harvestedMap = map;
        World.world.scheduler.schedule(() -> {
            try {
                if (TREE_LOCKED.equals(harvestedMap.getAnimationState(treeCell))) {
                    harvestedMap.setAnimationState(treeCell, TREE_IN_USE);
                    long range = ASH_RESPAWN_MAX_MS - ASH_RESPAWN_MIN_MS;
                    long respawnDelay = ASH_RESPAWN_MIN_MS + (long) (random.nextDouble() * (range + 1));
                    World.world.scheduler.schedule(() -> {
                        try {
                            if (TREE_NOT_READY.equals(harvestedMap.getAnimationState(treeCell))) {
                                harvestedMap.setAnimationState(treeCell, TREE_READYING);
                            }
                        } catch (Exception e) {
                            Main.logger.error("[Bots] erreur pendant la repousse d'un frene", e);
                        }
                    }, respawnDelay, TimeUnit.MILLISECONDS);
                }
            } catch (Exception e) {
                Main.logger.error("[Bots] erreur pendant la recolte d'un frene", e);
            }
        }, ASH_HARVEST_DURATION_MS, TimeUnit.MILLISECONDS);
    }

    private int pickFarmerSpawnCell(GameMap map) {
        Set<Integer> walkable = getWalkableSet(map);
        List<Integer> candidates = new ArrayList<>();
        for (int wheatCell : getWheatCells(map)) {
            if (!map.data.animations.containsKey(wheatCell)) continue;
            candidates.addAll(adjacentWalkableCellsForHarvest(map, wheatCell, walkable));
        }
        if (candidates.isEmpty()) return 0;
        return candidates.get(random.nextInt(candidates.size()));
    }

    private List<Integer> getWheatCells(GameMap map) {
        return wheatCellsCache.computeIfAbsent(map.getId(), id -> {
            List<Integer> cells = new ArrayList<>();
            for (Map.Entry<Integer, Integer> entry : map.data.interactiveObjects.entrySet()) {
                int cellId = entry.getKey();
                int gfx = entry.getValue();
                boolean wheat = World.world.getObjectBySprite(gfx)
                        .map(template -> template.allowSkill(WHEAT_SKILL_ID))
                        .orElse(false);
                if (wheat) cells.add(cellId);
            }
            Collections.sort(cells);
            return cells;
        });
    }

    private static boolean isWheatObject(GameMap map, int cellId) {
        Integer gfx = map.data.interactiveObjects.get(cellId);
        if (gfx == null) return false;
        return World.world.getObjectBySprite(gfx)
                .map(template -> template.allowSkill(WHEAT_SKILL_ID))
                .orElse(false);
    }

    private static boolean isWheatReady(GameMap map, int cellId) {
        if (!map.data.animations.containsKey(cellId)) return false;
        String state = map.getAnimationState(cellId);
        return state == null || WHEAT_READY.equals(state);
    }

    private boolean isWheatTargetedByOtherFarmer(Bot self, int mapId, int wheatCell) {
        for (Bot other : bots) {
            if (other == self || !other.farmer) continue;
            if (other.mapId == mapId && other.pendingHarvestWheat == wheatCell) {
                return true;
            }
        }
        return false;
    }

    private static boolean isAdjacentCell(GameMap map, int from, int to) {
        if (from == to) return false;
        char[] dirs = {'a', 'b', 'c', 'd', 'e', 'f', 'g', 'h'};
        for (char dir : dirs) {
            if (PathFinding.GetCaseIDFromDirection(from, dir, map, false) == to) {
                return true;
            }
        }
        return false;
    }

    private List<Integer> adjacentWalkableCellsForHarvest(GameMap map, int objectCell, Set<Integer> walkable) {
        char[] dirs = {'a', 'b', 'c', 'd', 'e', 'f', 'g', 'h'};
        List<Integer> cells = new ArrayList<>(8);
        for (char dir : dirs) {
            int candidate = PathFinding.GetCaseIDFromDirection(objectCell, dir, map, false);
            if (candidate >= 0 && walkable.contains(candidate)) {
                cells.add(candidate);
            }
        }
        return cells;
    }

    private void idleFarmer(Bot b, GameMap map, long now) {
        double r = random.nextDouble();
        if (r < 0.25) {
            doLook(b, map, now);
        } else if (r < 0.40) {
            doEmote(b, map, now);
        } else {
            b.nextActionAt = now + 1800L + random.nextInt(2200);
        }
    }

    /**
     * Combattant d'Incarnam : lance un vrai combat PVM (objet Fight) contre un
     * groupe de monstres existant. Le combat est verrouille et interdit aux
     * spectateurs ; le drapeau de combat s'affiche sur la carte puis le bot
     * gagne automatiquement et le groupe est programme pour reapparaitre
     * (spawnAfterTimeGroup), ce qui fait pop de nouveaux monstres.
     */
    private void tickMobFighter(Bot b, GameMap map, boolean inhabited, long now) {
        if (b.mobFight != null) {
            long elapsed = now - b.mobFightStartedAt;
            if (b.mobFightStage == 1) {
                // Laisse le drapeau de combat (verrouille, sans spectateurs)
                // visible un instant avant de passer en combat actif.
                if (elapsed >= 8000L) {
                    b.mobFight.startFight();
                    b.mobFightStage = 2;
                    b.mobFightStartedAt = now;
                    b.nextActionAt = now + 300L;
                } else {
                    b.nextActionAt = now + 250L;
                }
                return;
            }
            if (elapsed >= 7000L) {
                b.mobFight.endBotFight();
                b.mobFight = null;
                b.mobFightStage = 0;
                String add = "GM|+" + gmPacket(b);
                for (Player p : map.getPlayers()) {
                    if (p != null) p.send(add);
                }
                Main.logger.info("[Bots] Combattant " + b.name + " a vaincu le groupe sur la carte "
                        + map.getId() + " (reapparition programmee)");
                b.nextActionAt = now + 15000L + random.nextInt(15000);
                return;
            }
            b.nextActionAt = now + 250L;
            return;
        }

        if (b.mobFightPendingGroupId != 0) {
            int groupId = b.mobFightPendingGroupId;
            b.mobFightPendingGroupId = 0;
            MonsterGroup group = map.getMobGroups().get(groupId);
            if (group != null && !group.isFix() && !group.getMobs().isEmpty()) {
                if (PathFinding.getDistanceBetween(map, b.cell, group.getCellId()) > 1) {
                    b.nextActionAt = now + 300L + random.nextInt(400);
                    return;
                }
                int dir = orientationFromTo(b.cell, group.getCellId(), map.getW());
                if (dir >= 0) {
                    b.orientation = dir;
                    sendToMap(map, "eD" + b.id + "|" + dir);
                }
                int[] colors = new int[3];
                for (int i = 0; i < 3; i++) {
                    String c = b.colors[i];
                    colors[i] = c != null && c.matches("[0-9a-fA-F]{6}") ? Integer.parseInt(c, 16) : -1;
                }
                Fight fight = map.startFightVersusMonstres(b.id, b.name, b.level, b.breed, b.sex,
                        colors, b.weaponAppearance, b.cell, group);
                if (fight != null) {
                    b.mobFight = fight;
                    b.mobFightStage = 1;
                    b.mobFightStartedAt = now;
                    b.nextActionAt = now + 250L;
                    Main.logger.info("[Bots] Combattant " + b.name + " entre en combat contre le groupe "
                            + groupId + " sur la carte " + map.getId());
                } else {
                    b.nextActionAt = now + 1500L + random.nextInt(1500);
                }
                return;
            }
            b.nextActionAt = now + 1200L + random.nextInt(1500);
            return;
        }

        if (!inhabited) {
            b.nextActionAt = now + 3000L + random.nextInt(3000);
            return;
        }

        List<MonsterGroup> targets = new ArrayList<>();
        for (MonsterGroup group : map.getMobGroups().values()) {
            if (group != null && !group.isFix() && !group.getMobs().isEmpty()) {
                targets.add(group);
            }
        }
        if (targets.isEmpty()) {
            b.nextActionAt = now + 4000L + random.nextInt(4000);
            return;
        }
        Collections.shuffle(targets, random);
        Set<Integer> walkable = getWalkableSet(map);
        for (MonsterGroup group : targets) {
            List<Integer> candidates = adjacentWalkableCellsForHarvest(map, group.getCellId(), walkable);
            Collections.shuffle(candidates, random);
            for (int candidate : candidates) {
                if (candidate == b.cell) {
                    b.mobFightPendingGroupId = group.getId();
                    b.nextActionAt = now;
                    return;
                }
                ComputedPath path = tryPath(b, map, candidate);
                if (path == null) continue;
                sendMove(b, map, path);
                b.cell = candidate;
                b.mobFightPendingGroupId = group.getId();
                b.nextActionAt = now + moveDuration(path) + 150L + random.nextInt(250);
                return;
            }
        }
        b.nextActionAt = now + 3000L + random.nextInt(3000);
    }

    /** Paysan : recolte le ble mur de la carte (plus de quota 1/3). */
    private void tickFarmer(Bot b, GameMap map, long now) {
        List<Integer> wheatCells = getWheatCells(map);
        if (wheatCells.isEmpty()) {
            idleFarmer(b, map, now);
            return;
        }

        if (b.pendingHarvestWheat > 0) {
            int wheatCell = b.pendingHarvestWheat;
            b.pendingHarvestWheat = 0;
            if (isWheatObject(map, wheatCell) && isWheatReady(map, wheatCell)
                    && isAdjacentCell(map, b.cell, wheatCell)) {
                startWheatHarvest(b, map, wheatCell, now);
            } else {
                b.nextActionAt = now + 700L + random.nextInt(1200);
            }
            return;
        }

        List<Integer> ready = new ArrayList<>();
        for (int wheatCell : wheatCells) {
            if (!map.data.animations.containsKey(wheatCell)) continue;
            if (!isWheatReady(map, wheatCell)) continue;
            if (isWheatTargetedByOtherFarmer(b, map.getId(), wheatCell)) continue;
            ready.add(wheatCell);
        }
        if (ready.isEmpty()) {
            idleFarmer(b, map, now);
            return;
        }
        Collections.shuffle(ready, random);
        ready.sort(Comparator.comparingInt(cell -> PathFinding.getDistanceBetween(map, b.cell, cell)));

        // Deja a portee d'un ble mur : recolte immediate.
        for (int wheatCell : ready) {
            if (isAdjacentCell(map, b.cell, wheatCell)) {
                startWheatHarvest(b, map, wheatCell, now);
                return;
            }
        }

        Set<Integer> walkable = getWalkableSet(map);
        int targetWheat = 0;
        int targetStand = 0;
        ComputedPath path = null;
        for (int wheatCell : ready) {
            List<Integer> adjacent = adjacentWalkableCellsForHarvest(map, wheatCell, walkable);
            Collections.shuffle(adjacent, random);
            for (int candidate : adjacent) {
                ComputedPath candidatePath = tryPath(b, map, candidate);
                if (candidatePath != null) {
                    targetWheat = wheatCell;
                    targetStand = candidate;
                    path = candidatePath;
                    break;
                }
            }
            if (path != null) break;
        }
        if (path == null) {
            b.nextActionAt = now + 1200L + random.nextInt(1800);
            return;
        }
        sendMove(b, map, path);
        b.cell = targetStand;
        b.pendingHarvestWheat = targetWheat;
        b.nextActionAt = now + moveDuration(path) + 150L + random.nextInt(500);
    }

    private void startWheatHarvest(Bot b, GameMap map, int wheatCell, long now) {
        int dir = orientationFromTo(b.cell, wheatCell, map.getW());
        if (dir >= 0 && dir != b.orientation) {
            b.orientation = dir;
            sendToMap(map, "eD" + b.id + "|" + dir);
        }
        map.setAnimationState(wheatCell, WHEAT_LOCKED);
        String actionParams = wheatCell + "," + WHEAT_HARVEST_DURATION_MS;
        SocketManager.GAME_SEND_GA_PACKET_TO_MAP(map, "0", 501, b.id, actionParams);
        b.nextActionAt = now + WHEAT_HARVEST_DURATION_MS + 900L + random.nextInt(500);

        final GameMap harvestedMap = map;
        World.world.scheduler.schedule(() -> {
            try {
                if (WHEAT_LOCKED.equals(harvestedMap.getAnimationState(wheatCell))) {
                    harvestedMap.setAnimationState(wheatCell, WHEAT_IN_USE);
                    long range = WHEAT_RESPAWN_MAX_MS - WHEAT_RESPAWN_MIN_MS;
                    long respawnDelay = WHEAT_RESPAWN_MIN_MS + (long) (random.nextDouble() * (range + 1));
                    World.world.scheduler.schedule(() -> {
                        try {
                            if (WHEAT_NOT_READY.equals(harvestedMap.getAnimationState(wheatCell))) {
                                harvestedMap.setAnimationState(wheatCell, WHEAT_READYING);
                            }
                        } catch (Exception e) {
                            Main.logger.error("[Bots] erreur pendant la repousse d'un ble", e);
                        }
                    }, respawnDelay, TimeUnit.MILLISECONDS);
                }
            } catch (Exception e) {
                Main.logger.error("[Bots] erreur pendant la recolte d'un ble", e);
            }
        }, WHEAT_HARVEST_DURATION_MS, TimeUnit.MILLISECONDS);
    }

    /** Duree d'un pas de deplacement (ms) pour un acteur a vitesse 6. */
    private static final long MS_PER_STEP = 200L;

    private static final class ComputedPath {
        final String encoded;
        final int steps;

        ComputedPath(String encoded, int steps) {
            this.encoded = encoded;
            this.steps = steps;
        }
    }

    /**
     * Calcule un chemin (BFS maison sur les cases marchables) et l'encode au
     * format client : "a" + code(caseDepart) + [direction + code(case)]...
     * Le nombre de pas est exact (le chemin encode est compresse).
     */
    private ComputedPath computePath(GameMap map, int from, int to) {
        if (from == to) {
            return null;
        }
        Set<Integer> walkable = getWalkableSet(map);
        if (!walkable.contains(to)) {
            return null;
        }
        int w = map.getW();
        int[] deltas = {w, w - 1, -w, -(w - 1)};
        char[] dirs = {'b', 'd', 'f', 'h'};

        HashMap<Integer, Integer> parent = new HashMap<>();
        ArrayDeque<Integer> queue = new ArrayDeque<>();
        parent.put(from, -1);
        queue.add(from);
        while (!queue.isEmpty() && !parent.containsKey(to)) {
            int cur = queue.poll();
            for (int i = 0; i < 4; i++) {
                int next = cur + deltas[i];
                if (!walkable.contains(next) || parent.containsKey(next)) {
                    continue;
                }
                parent.put(next, cur);
                if (next == to) {
                    queue.clear();
                    break;
                }
                queue.add(next);
            }
        }
        if (!parent.containsKey(to)) {
            return null;
        }

        // Reconstitution du chemin (sans la case de depart, avec la destination)
        ArrayList<Integer> ordered = new ArrayList<>();
        for (int c = to; c != from; c = parent.get(c)) {
            ordered.add(c);
        }
        java.util.Collections.reverse(ordered);
        int steps = ordered.size();

        // Encodage : a<codeDepart><dir><codeFinSegment>...
        StringBuilder pathstr = new StringBuilder("a").append(CryptManager.cellID_To_Code(from));
        int prev = from;
        char segDir = 0;
        for (int next : ordered) {
            int diff = next - prev;
            char d;
            if (diff == w) d = 'b';
            else if (diff == w - 1) d = 'd';
            else if (diff == -w) d = 'f';
            else if (diff == -(w - 1)) d = 'h';
            else return null;
            if (segDir != 0 && d != segDir) {
                pathstr.append(segDir).append(CryptManager.cellID_To_Code(prev));
            }
            segDir = d;
            prev = next;
        }
        if (segDir != 0) {
            pathstr.append(segDir).append(CryptManager.cellID_To_Code(prev));
        }
        return new ComputedPath(pathstr.toString(), steps);
    }

    private static long moveDuration(ComputedPath path) {
        return Math.max(350L, path.steps * MS_PER_STEP);
    }

    private ComputedPath tryPath(Bot b, GameMap map, int candidate) {
        GameCase gc = map.getCase(candidate);
        if (gc == null || !gc.getPlayers().isEmpty() || !gc.isWalkable(false)) {
            return null;
        }
        return computePath(map, b.cell, candidate);
    }

    private void doMove(Bot b, GameMap map, long now) {
        List<Integer> cells = getWalkableCells(map);
        if (cells.size() < 2) {
            b.nextActionAt = now + 4000;
            return;
        }
        ComputedPath path = null;
        int target = b.cell;

        // 45% : se diriger vers un point d'interet (NPC, sortie, village...)
        List<Integer> hotspots = getHotspots(map);
        if (!hotspots.isEmpty() && random.nextDouble() < 0.45) {
            int hs = hotspots.get(random.nextInt(hotspots.size()));
            List<Integer> near = new ArrayList<>();
            for (int c : cells) {
                if (c == b.cell) continue;
                if (PathFinding.getDistanceBetween(map, hs, c) <= 2) {
                    near.add(c);
                }
            }
            if (!near.isEmpty()) {
                int candidate = near.get(random.nextInt(near.size()));
                path = tryPath(b, map, candidate);
                if (path != null) {
                    target = candidate;
                }
            }
        }

        // Sinon : balade locale autour de la position actuelle
        for (int attempt = 0; attempt < 8 && path == null; attempt++) {
            int candidate = cells.get(random.nextInt(cells.size()));
            if (candidate == b.cell) continue;
            int dist = PathFinding.getDistanceBetween(map, b.cell, candidate);
            if (dist < 2 || dist > 12) continue;
            ComputedPath p = tryPath(b, map, candidate);
            if (p != null) {
                path = p;
                target = candidate;
            }
        }

        if (path == null) {
            b.nextActionAt = now + 1000 + random.nextInt(2000);
            return;
        }
        sendMove(b, map, path);
        b.cell = target;
        // On attend la fin reelle de la marche avant la prochaine action
        b.nextActionAt = now + moveDuration(path) + 150L + random.nextInt(800);
    }

    /**
     * Envoie un deplacement de type joueur (GA<actionId>;1;<actorId>;<path>).
     * Un identifiant d'action non nul est necessaire pour que le client
     * anime les acteurs de type joueur (comme pour les vrais joueurs).
     */
    private void sendMove(Bot b, GameMap map, ComputedPath path) {
        int actionId = ++b.actionSeq;
        if (actionId <= 0 || actionId > 999) {
            actionId = 1;
            b.actionSeq = 1;
        }
        SocketManager.GAME_SEND_GA_PACKET_TO_MAP(map, String.valueOf(actionId), 1, b.id, path.encoded);
    }

    private void doSpeak(Bot b, GameMap map, long now) {
        boolean toIncarnam = !incarnamPhrases.isEmpty() && random.nextDouble() < 0.30;
        if (toIncarnam) {
            String msg = incarnamPhrases.get(random.nextInt(incarnamPhrases.size()));
            SocketManager.GAME_SEND_cMK_PACKET_INCARNAM_CHAT("^", b.id, b.name, msg);
        } else if (!b.phrases.isEmpty()) {
            String msg = b.phrases.get(random.nextInt(b.phrases.size()));
            sendToMap(map, "cMK|" + b.id + "|" + b.name + "|" + msg);
        }
        b.nextActionAt = now + 6000L + random.nextInt(8000);
    }

    private void doEmote(Bot b, GameMap map, long now) {
        int emoteId = 1 + random.nextInt(10);
        sendToMap(map, "cS" + b.id + "|" + emoteId);
        b.nextActionAt = now + 3000L + random.nextInt(4000);
    }

    private void doLook(Bot b, GameMap map, long now) {
        int dir = random.nextInt(8);
        sendToMap(map, "eD" + b.id + "|" + dir);
        b.nextActionAt = now + 1200L + random.nextInt(2500);
    }

    // ------------------------------------------------------------------
    // Voyageurs (changement de carte)
    // ------------------------------------------------------------------

    private void tickTraveler(Bot b, GameMap map, boolean inhabited, long now) {
        if (b.zaapTraveler) {
            tickZaapTraveler(b, map, now);
            return;
        }
        // Convoi arrive sur la derniere carte (Astrub) : court delai puis retour au depart
        if (b.teleportBack && b.routeIndex == b.route.size() - 1) {
            if (now >= b.returnAt) {
                teleportBackToStart(b, now);
            } else {
                b.nextActionAt = b.returnAt;
            }
            return;
        }
        if (b.headingToExit) {
            crossToNextMap(b, now);
            return;
        }
        if (b.route.size() < 2) {
            if (inhabited) botAction(b, map, now);
            else b.nextActionAt = now + 2000;
            return;
        }
        if (now >= b.dwellUntil) {
            int nextIdx = (b.routeIndex + 1) % b.route.size();
            int targetMapId = b.route.get(nextIdx);
            Edge e = pickEdge(map.getId(), targetMapId);
            if (e == null) {
                if (b.teleportBack) {
                    teleportBackToStart(b, now);
                    return;
                }
                // pas de sortie directe : on passe a la carte suivante de la route
                b.routeIndex = nextIdx;
                b.dwellUntil = now + 2500 + random.nextInt(3000);
                b.nextActionAt = now + 800;
                return;
            }
            b.nextMapId = targetMapId;
            b.nextCell = e.toCell;
            b.nextRouteIndex = nextIdx;
            b.headingToExit = true;

            ComputedPath out = computePath(map, b.cell, e.cell);
            if (out != null) {
                sendMove(b, map, out);
                b.cell = e.cell;
                // On traverse la carte en marchant jusqu'a la sortie, puis on change de carte
                b.nextActionAt = now + moveDuration(out) + 220L;
            } else {
                b.cell = e.cell;
                b.nextActionAt = now + 350L + random.nextInt(400);
            }
            return;
        }
        // En attente sur la carte
        if (b.teleportBack && b.dwellMaxMs <= 3500) {
            // Convoi : pas de pause, on repart des que possible
            b.nextActionAt = Math.min(b.dwellUntil, now + 250L + random.nextInt(250));
        } else if (inhabited) {
            botAction(b, map, now);
        } else {
            b.nextActionAt = now + 1200 + random.nextInt(1800);
        }
    }

    private void crossToNextMap(Bot b, long now) {
        GameMap oldMap = b.map;
        if (oldMap != null) {
            String remove = "GM|-" + b.id;
            for (Player p : oldMap.getPlayers()) {
                if (p != null) p.send(remove);
            }
        }
        GameMap newMap = World.world.getMap(b.nextMapId);
        if (newMap == null) {
            b.headingToExit = false;
            b.dwellUntil = now + 3000;
            b.nextActionAt = now + 3000;
            return;
        }
        b.map = newMap;
        b.mapId = newMap.getId();

        List<Integer> walkable = getWalkableCells(newMap);
        int cell = b.nextCell;
        if (!walkable.contains(cell)) {
            cell = walkable.isEmpty() ? b.nextCell : pickSpawnCell(newMap, walkable);
        }
        b.cell = cell;
        b.orientation = random.nextInt(8);

        String add = "GM|+" + gmPacket(b);
        for (Player p : newMap.getPlayers()) {
            if (p != null) p.send(add);
        }

        b.routeIndex = b.nextRouteIndex;
        b.headingToExit = false;
        if (b.teleportBack && b.routeIndex == b.route.size() - 1) {
            // Arrive a Astrub : on reste visible un court instant avant le retour au depart
            b.returnAt = now + 1400 + random.nextInt(1400);
            b.nextActionAt = b.returnAt;
            maybeTravelerBark(b, newMap, 0.5);
        } else {
            long range = b.dwellMaxMs - b.dwellMinMs;
            long dwell = range > 0 ? (long) (random.nextDouble() * range) : 0L;
            b.dwellUntil = now + b.dwellMinMs + dwell;
            b.nextActionAt = now + 300 + random.nextInt(b.teleportBack ? 600 : 1200);
            maybeTravelerBark(b, newMap, 0.45);
        }
    }

    private void maybeTravelerBark(Bot b, GameMap map, double probability) {
        // Les membres du convoi restent silencieux
        if (b.teleportBack) return;
        if (b.phrases.isEmpty() || map == null) return;
        if (map.getPlayers().isEmpty() || random.nextDouble() > probability) return;
        String msg = b.phrases.get(random.nextInt(b.phrases.size()));
        sendToMap(map, "cMK|" + b.id + "|" + b.name + "|" + msg);
    }

    // ------------------------------------------------------------------
    // Voyageurs de zaap : apparition devant le zaap, sortie reelle, disparition
    // ------------------------------------------------------------------

    private void tickZaapTraveler(Bot b, GameMap map, long now) {
        if (b.hidden) {
            if (now >= b.returnAt) {
                spawnZaapBot(b, now);
            } else {
                b.nextActionAt = b.returnAt;
            }
            return;
        }
        if (b.arrivingAt > 0) {
            if (now >= b.arrivingAt) {
                hideZaapBot(b, now);
            } else {
                b.nextActionAt = b.arrivingAt;
            }
            return;
        }
        if (b.headingToExit) {
            crossZaapToNextMap(b, now);
            return;
        }
        if (now < b.dwellUntil) {
            b.nextActionAt = b.dwellUntil;
            return;
        }
        startZaapWalkToExit(b, map, now);
    }

    private List<Edge> getMapEdges(int mapId) {
        Map<Integer, List<Edge>> byTarget = travelEdges.get(mapId);
        if (byTarget == null || byTarget.isEmpty()) {
            return Collections.emptyList();
        }
        List<Edge> all = new ArrayList<>();
        for (List<Edge> list : byTarget.values()) {
            all.addAll(list);
        }
        return all;
    }

    private void spawnZaapBot(Bot b, long now) {
        GameMap spawnMap = World.world.getMap(b.zaapMapId);
        if (spawnMap == null) {
            b.returnAt = now + 5000L;
            b.nextActionAt = b.returnAt;
            return;
        }
        List<Integer> walkable = getWalkableCells(spawnMap);
        int cell = 0;
        if (!b.zaapSpawnCells.isEmpty()) {
            List<Integer> candidates = new ArrayList<>(b.zaapSpawnCells);
            Collections.shuffle(candidates, random);
            for (int candidate : candidates) {
                if (walkable.contains(candidate)) {
                    cell = candidate;
                    break;
                }
            }
        }
        if (cell <= 0) {
            cell = walkable.isEmpty() ? 1 : pickSpawnCell(spawnMap, walkable);
        }
        b.map = spawnMap;
        b.mapId = spawnMap.getId();
        b.cell = cell;
        b.orientation = random.nextInt(8);
        b.hidden = false;
        b.headingToExit = false;
        b.arrivingAt = 0L;
        b.returnAt = 0L;
        long range = b.dwellMaxMs - b.dwellMinMs;
        long dwell = b.dwellMinMs + (range > 0 ? (long) (random.nextDouble() * range) : 0L);
        b.dwellUntil = now + dwell;
        b.nextActionAt = b.dwellUntil;

        String add = "GM|+" + gmPacket(b);
        for (Player p : spawnMap.getPlayers()) {
            if (p != null) p.send(add);
        }
    }

    private void startZaapWalkToExit(Bot b, GameMap map, long now) {
        List<Edge> edges = new ArrayList<>(getMapEdges(map.getId()));
        if (edges.isEmpty()) {
            b.dwellUntil = now + 2500L + random.nextInt(2500);
            b.nextActionAt = b.dwellUntil;
            return;
        }
        Collections.shuffle(edges, random);
        Edge chosen = null;
        ComputedPath chosenPath = null;
        int startCell = b.cell;
        for (Edge e : edges) {
            if (e.cell <= 0 || e.to <= 0 || e.toCell <= 0) continue;
            if (e.cell == startCell) {
                chosen = e;
                chosenPath = null;
                break;
            }
            ComputedPath path = computePath(map, startCell, e.cell);
            if (path != null) {
                chosen = e;
                chosenPath = path;
                break;
            }
        }
        if (chosen == null) {
            b.dwellUntil = now + 2000L + random.nextInt(2500);
            b.nextActionAt = b.dwellUntil;
            return;
        }
        b.nextMapId = chosen.to;
        b.nextCell = chosen.toCell;
        b.headingToExit = true;
        if (chosenPath != null) {
            sendMove(b, map, chosenPath);
            b.cell = chosen.cell;
            b.nextActionAt = now + moveDuration(chosenPath) + 220L;
        } else {
            b.cell = chosen.cell;
            b.nextActionAt = now + 250L + random.nextInt(300);
        }
    }

    private void crossZaapToNextMap(Bot b, long now) {
        GameMap oldMap = b.map;
        if (oldMap != null && !b.hidden) {
            String remove = "GM|-" + b.id;
            for (Player p : oldMap.getPlayers()) {
                if (p != null) p.send(remove);
            }
        }
        GameMap newMap = World.world.getMap(b.nextMapId);
        if (newMap == null) {
            hideZaapBot(b, now);
            return;
        }
        List<Integer> walkable = getWalkableCells(newMap);
        int cell = b.nextCell;
        if (!walkable.contains(cell)) {
            cell = walkable.isEmpty() ? b.nextCell : pickSpawnCell(newMap, walkable);
        }
        b.map = newMap;
        b.mapId = newMap.getId();
        b.cell = cell;
        b.orientation = random.nextInt(8);
        b.headingToExit = false;
        String add = "GM|+" + gmPacket(b);
        for (Player p : newMap.getPlayers()) {
            if (p != null) p.send(add);
        }
        // Petit instant visible sur la carte d'arrivee avant de disparaitre.
        b.arrivingAt = now + 800L + random.nextInt(1200);
        b.nextActionAt = b.arrivingAt;
    }

    private void hideZaapBot(Bot b, long now) {
        GameMap current = b.map;
        if (current != null && !b.hidden) {
            String remove = "GM|-" + b.id;
            for (Player p : current.getPlayers()) {
                if (p != null) p.send(remove);
            }
        }
        b.hidden = true;
        b.headingToExit = false;
        b.arrivingAt = 0L;
        GameMap spawnMap = World.world.getMap(b.zaapMapId);
        b.map = spawnMap;
        b.mapId = b.zaapMapId;
        long range = b.respawnMaxMs - b.respawnMinMs;
        long delay = b.respawnMinMs + (range > 0 ? (long) (random.nextDouble() * range) : 0L);
        b.returnAt = now + delay;
        b.nextActionAt = b.returnAt;
    }

    /** Renvoie un bot du convoi sur la premiere carte de sa route (depart [-2,3]). */
    private void teleportBackToStart(Bot b, long now) {
        GameMap oldMap = b.map;
        if (oldMap != null) {
            String remove = "GM|-" + b.id;
            for (Player p : oldMap.getPlayers()) {
                if (p != null) p.send(remove);
            }
        }
        GameMap startMap = World.world.getMap(b.route.get(0));
        if (startMap == null) {
            b.returnAt = now + 3000;
            b.nextActionAt = now + 3000;
            return;
        }
        b.map = startMap;
        b.mapId = startMap.getId();
        List<Integer> walkable = getWalkableCells(startMap);
        int cell = b.returnCell;
        if (cell <= 0 || !walkable.contains(cell)) {
            cell = (b.spawnCell > 0 && walkable.contains(b.spawnCell)) ? b.spawnCell
                    : (walkable.isEmpty() ? 1 : pickSpawnCell(startMap, walkable));
        }
        b.cell = cell;
        b.orientation = random.nextInt(8);
        b.routeIndex = 0;
        b.headingToExit = false;
        b.returnAt = 0;

        String add = "GM|+" + gmPacket(b);
        for (Player p : startMap.getPlayers()) {
            if (p != null) p.send(add);
        }

        long range = b.dwellMaxMs - b.dwellMinMs;
        b.dwellUntil = now + b.dwellMinMs + (range > 0 ? (long) (random.nextDouble() * range) : 0L) + 200L;
        b.nextActionAt = now + 250L + random.nextInt(350);
        maybeTravelerBark(b, startMap, 0.4);
    }

    // ------------------------------------------------------------------
    // Conversations / histoires
    // ------------------------------------------------------------------

    private void tickConversations(long now) {
        for (Conversation c : conversations) {
            if (now < c.nextEligibleAt) {
                continue;
            }
            List<Bot> cast = new ArrayList<>();
            GameMap map = null;
            boolean ok = true;
            for (String name : c.cast) {
                Bot b = botsByName.get(name);
                if (b == null || b.map == null || b.traveler) {
                    ok = false;
                    break;
                }
                if (map == null) {
                    map = b.map;
                } else if (map.getId() != b.map.getId()) {
                    ok = false;
                    break;
                }
                if (b.busyUntil > now) {
                    ok = false;
                    break;
                }
                cast.add(b);
            }
            if (!ok || map == null) {
                c.nextEligibleAt = now + 2000 + random.nextInt(2000);
                continue;
            }
            if (c.mapId != 0 && map.getId() != c.mapId) {
                c.nextEligibleAt = now + 2500;
                continue;
            }
            if (!hasPlayers(map)) {
                c.nextEligibleAt = now + 2500;
                continue;
            }
            Long mapBusyUntil = nextLocalConversationAt.get(map.getId());
            if (mapBusyUntil != null && now < mapBusyUntil) {
                c.nextEligibleAt = now + 2500;
                continue;
            }
            startLocalConversation(c, cast, map, now);
        }

        for (Conversation c : incarnamConversations) {
            if (now < c.nextEligibleAt || now < nextIncarnamConversationAt) {
                continue;
            }
            List<Bot> cast = new ArrayList<>();
            boolean ok = true;
            for (String name : c.cast) {
                Bot b = botsByName.get(name);
                if (b == null) {
                    ok = false;
                    break;
                }
                cast.add(b);
            }
            if (!ok) {
                c.nextEligibleAt = now + 60000;
                continue;
            }
            startIncarnamConversation(c, cast, now);
        }
    }

    private void startLocalConversation(Conversation c, List<Bot> cast, GameMap map, long now) {
        int mapId = map.getId();
        for (Bot b : cast) {
            b.busyUntil = now + c.durationMs + 600;
        }
        c.nextEligibleAt = now + c.cooldownSeconds * 1000L + c.durationMs + random.nextInt(15000);
        nextLocalConversationAt.put(mapId, now + c.durationMs + 12000L + random.nextInt(10000));
        final int conversationGeneration = generation;

        for (Line line : c.lines) {
            Bot speaker = botsByName.get(line.from);
            if (speaker == null) continue;
            final int botId = speaker.id;
            final String botName = speaker.name;
            final String text = line.text;
            TimerWaiter.addNext(() -> {
                try {
                    if (conversationGeneration != generation) {
                        return;
                    }
                    Bot current = botsByName.get(line.from);
                    if (current == null || current.map == null || current.map.getId() != mapId) {
                        return;
                    }
                    if (!hasPlayers(current.map)) {
                        return;
                    }
                    sendToMap(current.map, "cMK|" + botId + "|" + botName + "|" + text);
                } catch (Exception ignored) {
                }
            }, line.atMs, TimeUnit.MILLISECONDS);
        }
    }

    private void startIncarnamConversation(Conversation c, List<Bot> cast, long now) {
        c.nextEligibleAt = now + c.cooldownSeconds * 1000L + c.durationMs + random.nextInt(15000);
        nextIncarnamConversationAt = now + c.durationMs + 10000L + random.nextInt(10000);
        final int conversationGeneration = generation;
        for (Line line : c.lines) {
            Bot speaker = botsByName.get(line.from);
            if (speaker == null) continue;
            final int botId = speaker.id;
            final String botName = speaker.name;
            final String text = line.text;
            TimerWaiter.addNext(() -> {
                try {
                    if (conversationGeneration != generation) {
                        return;
                    }
                    SocketManager.GAME_SEND_cMK_PACKET_INCARNAM_CHAT("^", botId, botName, text);
                } catch (Exception ignored) {
                }
            }, line.atMs, TimeUnit.MILLISECONDS);
        }
    }

    // ------------------------------------------------------------------

    private static final class Edge {
        int cell;
        int to;
        int toCell;
    }

    private static final class LastTarget {
        final int mapId;
        final int botId;
        final long at;

        LastTarget(int mapId, int botId, long at) {
            this.mapId = mapId;
            this.botId = botId;
            this.at = at;
        }
    }

    private static final class Line {
        final String from;
        final String text;
        final int atMs;

        Line(String from, String text, int atMs) {
            this.from = from;
            this.text = text;
            this.atMs = atMs;
        }
    }

    private static final class Conversation {
        String id;
        int mapId;
        int cooldownSeconds;
        long durationMs;
        long nextEligibleAt;
        boolean incarnam;
        final List<String> cast = new ArrayList<>();
        final List<Line> lines = new ArrayList<>();
    }

    private static final class Bot {
        int id;
        int mapId;
        volatile GameMap map;
        String name;
        int breed;
        int sex;
        int level;
        final String[] colors = {"-1", "-1", "-1"};
        int cell;
        int orientation;
        int weaponAppearance;
        long nextActionAt;
        long busyUntil;
        boolean traveler;
        // static bots
        boolean silent;
        boolean fisher;
        int fishingCell;
        final List<String> phrases = new ArrayList<>();
        final List<String> greetings = new ArrayList<>();
        // travelers
        boolean zaapTraveler;
        int zaapMapId;
        final List<Integer> zaapSpawnCells = new ArrayList<>();
        long respawnMinMs;
        long respawnMaxMs;
        long arrivingAt;
        boolean hidden;
        final List<Integer> route = new ArrayList<>();
        int routeIndex;
        long dwellUntil;
        boolean headingToExit;
        int nextMapId;
        int nextCell;
        int nextRouteIndex;
        // convoi vers Astrub (retour au depart en fin de route)
        boolean teleportBack;
        int spawnCell;
        int returnCell;
        long dwellMinMs;
        long dwellMaxMs;
        long returnAt;
        // identifiant d'action GA (incremente a chaque deplacement)
        int actionSeq;
        // bucheron (frene uniquement, tous les arbres accessibles de la carte)
        boolean lumberjack;
        final List<Integer> harvestTrees = new ArrayList<>();
        int pendingHarvestTree;
        // paysan (ble uniquement, tout le ble mur de la carte)
        boolean farmer;
        int pendingHarvestWheat;
        // marchand (mode marchand / boutique de joueur)
        boolean merchant;
        final List<MerchantItem> merchantItems = new ArrayList<>();
        String merchantMessage = "";
        String merchantCity = "";
        int merchantMessageIntervalSeconds = 120;
        long nextMerchantAdvertAt;
        // combattant : vrai combat PVM verrouille et sans spectateurs
        boolean mobFighter;
        Fight mobFight;
        long mobFightStartedAt;
        int mobFightStage; // 1 = placement (drapeau visible), 2 = actif
        int mobFightPendingGroupId;
        // agent conversationnel
        boolean aiEnabled = true;
        String aiPrompt = "";
        // suivi du joueur (commande RP « suis-moi »)
        int followPlayerId;
        long followUntil;
        long nextFollowMoveAt;
        // compagnon / mercenaire PNJ (/compagnon)
        boolean companion;
        int ownerPlayerId;
        int companionClass;
        int companionLevel;
    }

    private static final class MerchantItem {
        final int guid;
        final ObjectTemplate template;
        final int quantity;
        final int price;
        final GameObject displayObject;

        MerchantItem(int guid, ObjectTemplate template, int quantity, int price, GameObject displayObject) {
            this.guid = guid;
            this.template = template;
            this.quantity = quantity;
            this.price = price;
            this.displayObject = displayObject;
        }
    }
}

