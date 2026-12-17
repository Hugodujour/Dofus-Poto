package org.starloco.locos.bot;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.starloco.locos.area.map.GameCase;
import org.starloco.locos.area.map.GameMap;
import org.starloco.locos.client.Player;
import org.starloco.locos.common.CryptManager;
import org.starloco.locos.common.PathFinding;
import org.starloco.locos.common.SocketManager;
import org.starloco.locos.game.world.World;
import org.starloco.locos.kernel.Main;
import org.starloco.locos.util.TimerWaiter;

import java.io.File;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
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

    private final List<Bot> bots = new CopyOnWriteArrayList<>();
    private final Map<String, Bot> botsByName = new ConcurrentHashMap<>();
    private final Map<Integer, List<Integer>> walkableCache = new ConcurrentHashMap<>();
    private final Map<Integer, Set<Integer>> walkableSetCache = new ConcurrentHashMap<>();
    private final Map<Integer, List<Integer>> hotspotCache = new ConcurrentHashMap<>();
    private final Map<String, Long> lastGreet = new ConcurrentHashMap<>();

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
        scheduler.scheduleAtFixedRate(TimerWaiter.catchRunnable(this::tick), 1500, 500, TimeUnit.MILLISECONDS);

        logSummary();
    }

    private void logSummary() {
        long staticCount = bots.stream().filter(b -> !b.traveler).count();
        long travelerCount = bots.size() - staticCount;
        long convoyCount = bots.stream().filter(b -> b.teleportBack).count();
        Main.logger.info(String.format("[Bots] %d bot(s) charge(s) : %d statiques, %d voyageurs (dont %d convoi Astrub), %d conversations locales, %d conversations Incarnam",
                bots.size(), staticCount, travelerCount, convoyCount, conversations.size(), incarnamConversations.size()));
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
        bots.clear();
        botsByName.clear();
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
    }

    private void despawnVisibleBots() {
        for (Bot b : bots) {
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
        for (Bot b : bots) {
            GameMap map = b.map;
            if (map == null || !hasPlayers(map)) {
                continue;
            }
            String add = "GM|+" + gmPacket(b);
            for (Player p : map.getPlayers()) {
                if (p != null) {
                    p.send(add);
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

        boolean silentConvoy = node.path("traveler").asBoolean(false) && node.path("teleportBack").asBoolean(false);
        readStrings(node.path("phrases"), bot.phrases);
        if (bot.phrases.isEmpty() && !silentConvoy) {
            bot.phrases.addAll(globalPhrases);
        }
        readStrings(node.path("greetings"), bot.greetings);
        if (bot.greetings.isEmpty()) {
            bot.greetings.addAll(greetings);
        }

        bot.traveler = node.path("traveler").asBoolean(false);
        bot.spawnCell = node.path("cell").asInt(0);
        int preferredCell = 0;
        if (bot.traveler) {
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
        if (preferredCell > 0 && walkable.contains(preferredCell)) {
            bot.cell = preferredCell;
        } else {
            bot.cell = pickSpawnCell(bot.map, walkable);
        }

        long dwellRange = bot.dwellMaxMs - bot.dwellMinMs;
        bot.dwellUntil = now + bot.dwellMinMs + (dwellRange > 0 ? (long) (random.nextDouble() * dwellRange) : 0L)
                + (bot.traveler && bot.routeIndex == 0 ? (bot.teleportBack ? 300L : 1200L) : 0L);
        bot.nextActionAt = now + 400L + random.nextInt(bot.traveler && bot.teleportBack ? 900 : 6000);
        bots.add(bot);
        botsByName.put(bot.name, bot);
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

    private void sendToMap(GameMap map, String packet) {
        for (Player p : map.getPlayers()) {
            if (p != null) {
                p.send(packet);
            }
        }
    }

    private static boolean hasPlayers(GameMap map) {
        List<Player> players = map.getPlayers();
        return players != null && !players.isEmpty();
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
            List<Bot> onMap = new ArrayList<>();
            for (Bot b : bots) {
                if (b.map != null && b.map.getId() == mapId) {
                    onMap.add(b);
                }
            }
            if (onMap.isEmpty()) {
                return;
            }
            for (Bot b : onMap) {
                player.send("GM|+" + gmPacket(b));
            }
            maybeGreet(player, onMap);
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

        Bot bot = onMap.get(random.nextInt(onMap.size()));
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
        Map<Integer, Boolean> inhabitedCache = new HashMap<>();

        for (Bot b : bots) {
            try {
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
                if (!inhabited) {
                    b.nextActionAt = now + 2500 + random.nextInt(3000);
                    continue;
                }
                botAction(b, map, now);
            } catch (Exception e) {
                b.nextActionAt = now + 4000;
            }
        }

        try {
            tickConversations(now);
        } catch (Exception e) {
            Main.logger.error("[Bots] erreur conversation", e);
        }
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
        long nextActionAt;
        long busyUntil;
        boolean traveler;
        // static bots
        final List<String> phrases = new ArrayList<>();
        final List<String> greetings = new ArrayList<>();
        // travelers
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
    }
}
