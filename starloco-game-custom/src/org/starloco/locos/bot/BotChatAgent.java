package org.starloco.locos.bot;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.starloco.locos.area.map.GameMap;
import org.starloco.locos.client.Player;
import org.starloco.locos.common.SocketManager;
import org.starloco.locos.game.world.World;
import org.starloco.locos.kernel.Main;

import java.io.File;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Agent conversationnel des bots : repond aux joueurs sur le chat (carte,
 * canal Incarnam ou message prive) en jouant le role du bot interpelle ou du
 * bot le plus proche. Le texte est genere par un petit modele local via l'API
 * Ollama (http://host.docker.internal:11434 par defaut).
 *
 * Le traitement est asynchrone : le thread reseau du jeu n'est jamais bloque
 * par l'inference. Les reglages sont appliques a chaud depuis server.json
 * (section botChat) via {@link org.starloco.locos.kernel.ServerSettings}.
 */
public final class BotChatAgent {
    private static final BotChatAgent INSTANCE = new BotChatAgent();

    public static BotChatAgent getInstance() {
        return INSTANCE;
    }

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String KEEP_ALIVE = "24h";
    private static final int MAX_CONCURRENT_REQUESTS = 4;
    private static final int MODEL_NUM_CTX = 2048;
    private static final int MAX_STORED_TURNS = 20;
    private static final int MAX_HISTORY_PER_MAP = 20;
    private static final int MAX_RECENT_EXCHANGES = 40;
    private static final int MIN_REPLY_DELAY_MS = 3000;
    private static final int MAX_HISTORY_AGE_MS = 5 * 60 * 1000;
    private static final long ERROR_LOG_INTERVAL_MS = 30_000L;
    private static final long MEMORY_SAVE_INTERVAL_MS = 2000L;
    private static final long STATE_SAVE_INTERVAL_MS = 2000L;

    private static final String[] POSITIVE_WORDS = {
            "merci", "merci beaucoup", "salut", "bonjour", "coucou", "hello", "bonsoir",
            "gg", "bravo", "super", "genial", "cool", "top", "sympa", "gentil", "drole",
            "marrant", "rigolo", "ami", "amie", "copain", "copine", "respect", "aime",
            "adore", "belle", "beau", "magnifique", "parfait", "excellent", "formidable",
            "cadeau", "partage", "aide", "aider", "s il te plait", "stp", "bien joue"
    };
    private static final String[] NEGATIVE_WORDS = {
            "idiot", "idiote", "con", "conne", "debile", "nul", "nulle", "ferme la",
            "ta gueule", "gueule", "voleur", "voleuse", "arnaque", "deteste", "hais",
            "cretin", "cretine", "moche", "inutile", "merde", "fdp", "connard", "connasse",
            "salope", "pute", "nique", "casse toi", "tricheur", "tricheuse", "triche",
            "degage", "va te faire", "abruti", "abrutie", "bouffon", "clown", "ordure"
    };

    private static final String[] BREEDS = {
            "", "Féca", "Osamodas", "Enutrof", "Sram", "Xélor", "Ecaflip",
            "Eniripsa", "Iop", "Crâ", "Sadida", "Sacrieur", "Pandawa"
    };

    private static final ExecutorService HTTP_EXECUTOR = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "BotChat-HTTP");
        t.setDaemon(true);
        return t;
    });

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(2))
            .executor(HTTP_EXECUTOR)
            .build();

    // Reglages (server.json -> section botChat), modifiables a chaud.
    private volatile boolean enabled = true;
    private volatile String url = "http://host.docker.internal:11434";
    private volatile String model = "gemma3:1b";
    private volatile int timeoutMs = 15000;
    private volatile long cooldownMs = 1000L;
    private volatile int gpuLayers = 0;
    private volatile int maxChars = 180;
    private volatile int contextLines = 4;
    private volatile int memoryTurns = 8;
    private volatile int memoryMinutes = 30;
    private volatile int replyDelayMinMs = 3000;
    private volatile int replyDelayMaxMs = 4000;
    private volatile boolean followUpEnabled = true;
    private volatile int followUpMinutes = 3;
    private volatile double temperature = 0.8d;
    private volatile String extraPrompt = "";

    private final Map<Integer, Long> lastAttemptByBot = new ConcurrentHashMap<>();
    private final Set<Integer> busyBots = ConcurrentHashMap.newKeySet();
    private final AtomicInteger inFlight = new AtomicInteger();
    private final Map<Integer, Deque<HistoryLine>> historyByMap = new ConcurrentHashMap<>();
    private final Map<String, ConversationMemory> conversations = new ConcurrentHashMap<>();
    private final Map<String, PendingFollowUp> pendingFollowUps = new ConcurrentHashMap<>();
    private volatile long lastErrorLogAt = 0L;

    // Persistance / etat pour dofus-poto
    private final AtomicBoolean started = new AtomicBoolean(false);
    private volatile File dataDir;
    private volatile File memoryFile;
    private volatile File stateFile;
    private volatile File commandFile;
    private volatile String lastCommandNonce = "";
    private final AtomicBoolean memoryDirty = new AtomicBoolean(false);
    private final AtomicBoolean stateDirty = new AtomicBoolean(false);
    private volatile long lastMemorySaveAt = 0L;
    private volatile long lastStateSaveAt = 0L;
    private volatile boolean persistenceWarned = false;

    // Statistiques / historique pour la page admin
    private final AtomicLong statRequests = new AtomicLong();
    private final AtomicLong statReplies = new AtomicLong();
    private final AtomicLong statErrors = new AtomicLong();
    private final AtomicLong statLatencyMs = new AtomicLong();
    private final Deque<RecentExchange> recentExchanges = new ArrayDeque<>();

    private BotChatAgent() {
    }

    // ------------------------------------------------------------------
    // Configuration (appelee par ServerSettings)
    // ------------------------------------------------------------------

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public void setUrl(String url) {
        if (url != null && !url.trim().isEmpty()) {
            this.url = url.trim();
        }
    }

    public void setModel(String model) {
        if (model != null && !model.trim().isEmpty()) {
            this.model = model.trim();
        }
    }

    public void setTimeoutMs(int timeoutMs) {
        this.timeoutMs = Math.max(1000, Math.min(60000, timeoutMs));
    }

    public void setCooldownMs(int cooldownMs) {
        this.cooldownMs = Math.max(0L, Math.min(60000L, cooldownMs));
    }

    public void setMaxChars(int maxChars) {
        this.maxChars = Math.max(40, Math.min(500, maxChars));
    }

    public void setContextLines(int contextLines) {
        this.contextLines = Math.max(0, Math.min(12, contextLines));
    }

    public void setMemoryTurns(int memoryTurns) {
        this.memoryTurns = Math.max(0, Math.min(20, memoryTurns));
    }

    public void setMemoryMinutes(int memoryMinutes) {
        this.memoryMinutes = Math.max(1, Math.min(240, memoryMinutes));
    }

    public void setGpuLayers(int gpuLayers) {
        this.gpuLayers = Math.max(0, Math.min(200, gpuLayers));
    }

    public void setReplyDelayMinMs(int replyDelayMinMs) {
        this.replyDelayMinMs = Math.max(MIN_REPLY_DELAY_MS, Math.min(30000, replyDelayMinMs));
    }

    public void setReplyDelayMaxMs(int replyDelayMaxMs) {
        this.replyDelayMaxMs = Math.max(MIN_REPLY_DELAY_MS, Math.min(30000, replyDelayMaxMs));
    }

    public void setFollowUpEnabled(boolean followUpEnabled) {
        this.followUpEnabled = followUpEnabled;
        if (!followUpEnabled) {
            pendingFollowUps.clear();
            stateDirty.set(true);
        }
    }

    public void setFollowUpMinutes(int followUpMinutes) {
        this.followUpMinutes = Math.max(1, Math.min(30, followUpMinutes));
    }

    public void setTemperature(double temperature) {
        if (!Double.isNaN(temperature) && !Double.isInfinite(temperature)) {
            this.temperature = Math.max(0d, Math.min(2d, temperature));
        }
    }

    public void setExtraPrompt(String extraPrompt) {
        this.extraPrompt = extraPrompt == null ? "" : extraPrompt.trim();
    }

    public String describeConfiguration() {
        if (!enabled) {
            return "Agent conversationnel desactive.";
        }
        return "Agent conversationnel actif : modele=" + model + ", url=" + url
                + ", timeout=" + timeoutMs + "ms, cooldown=" + cooldownMs + "ms"
                + ", gpu=" + gpuLayers
                + ", memoire=" + memoryTurns + " tours/" + memoryMinutes + "min"
                + ", delai=" + replyDelayMinMs + "-" + replyDelayMaxMs + "ms"
                + ", relance=" + (followUpEnabled ? followUpMinutes + "min" : "off")
                + ", conversations=" + conversations.size();
    }

    /** Oublie toutes les conversations (rechargement de la config des bots). */
    public void clearConversations() {
        conversations.clear();
        pendingFollowUps.clear();
        memoryDirty.set(true);
        stateDirty.set(true);
    }

    /**
     * Demarre la persistance (memoire + etat admin) et la boucle de relances.
     * Appele par BotManager.ensureStarted() au demarrage du serveur de jeu.
     */
    public void ensureStarted() {
        if (!started.compareAndSet(false, true)) {
            return;
        }
        try {
            String dir = System.getenv("BOT_CHAT_DATA_DIR");
            if (dir == null || dir.trim().isEmpty()) {
                dir = "server-settings";
            }
            File d = new File(dir.trim());
            if (!d.exists() && !d.mkdirs()) {
                Main.logger.warn("[BotChat] Impossible de creer le dossier de donnees {}", d.getAbsolutePath());
            }
            dataDir = d;
            memoryFile = new File(d, "bot-memory.json");
            stateFile = new File(d, "bot-chat-state.json");
            commandFile = new File(d, "bot-chat-command.json");
            loadMemoryFile();
            primeCommandNonce();
            writeStateFile();
            ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "BotChat-Maintenance");
                t.setDaemon(true);
                return t;
            });
            scheduler.scheduleAtFixedRate(() -> {
                try {
                    tickMaintenance();
                } catch (Throwable t) {
                    logFailure("maintenance", t);
                }
            }, 1000L, 1000L, TimeUnit.MILLISECONDS);
        } catch (Throwable t) {
            logFailure("demarrage persistance", t);
        }
    }

    /**
     * Charge le modele en arriere-plan au demarrage du serveur pour eviter
     * que le premier message d'un joueur attende le chargement (parfois long).
     */
    public void warmUp() {
        if (!enabled) {
            return;
        }
        try {
            final String warmModel = model;
            final String endpoint = resolveEndpoint(url);
            ObjectNode payload = MAPPER.createObjectNode();
            payload.put("model", warmModel);
            payload.put("stream", false);
            payload.put("keep_alive", KEEP_ALIVE);
            ArrayNode messages = payload.putArray("messages");
            ObjectNode user = messages.addObject();
            user.put("role", "user");
            user.put("content", "ping");
            ObjectNode options = payload.putObject("options");
            options.put("num_predict", 1);
            options.put("num_ctx", MODEL_NUM_CTX);
            options.put("num_gpu", gpuLayers);
            long warmTimeout = Math.max((long) timeoutMs, 120_000L);
            HttpRequest request = HttpRequest.newBuilder(URI.create(endpoint))
                    .timeout(Duration.ofMillis(warmTimeout))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(MAPPER.writeValueAsString(payload), StandardCharsets.UTF_8))
                    .build();
            HTTP.sendAsync(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
                    .orTimeout(warmTimeout, TimeUnit.MILLISECONDS)
                    .whenComplete((response, error) -> {
                        if (error != null) {
                            logFailure("prechargement du modele " + warmModel, unwrap(error));
                        } else if (response != null && response.statusCode() >= 200 && response.statusCode() < 300) {
                            Main.logger.info("[BotChat] Modele {} charge et pret.", warmModel);
                        } else if (response != null) {
                            logFailure("prechargement HTTP " + response.statusCode(), null);
                        }
                    });
        } catch (Throwable t) {
            logFailure("prechargement du modele", t);
        }
    }

    // ------------------------------------------------------------------
    // Memoire de chat par carte (contexte pour le modele)
    // ------------------------------------------------------------------

    /** Enregistre un message de bot (cMK local) pour servir de contexte ulterieur. */
    public void recordBotMessage(int mapId, String author, String text) {
        if (mapId <= 0 || author == null || author.isEmpty() || text == null || text.isEmpty()) {
            return;
        }
        recordHistory(mapId, author, text);
    }

    private void recordHistory(int mapId, String author, String text) {
        String clean = text.replace('\n', ' ').replace('\r', ' ').trim();
        if (clean.isEmpty()) {
            return;
        }
        if (clean.length() > 220) {
            clean = clean.substring(0, 220) + "...";
        }
        Deque<HistoryLine> queue = historyByMap.computeIfAbsent(mapId, k -> new ArrayDeque<>());
        synchronized (queue) {
            queue.addLast(new HistoryLine(System.currentTimeMillis(), author, clean));
            while (queue.size() > MAX_HISTORY_PER_MAP) {
                queue.removeFirst();
            }
        }
    }

    private List<HistoryLine> snapshotHistory(int mapId, int limit) {
        List<HistoryLine> out = new ArrayList<>();
        if (limit <= 0) {
            return out;
        }
        Deque<HistoryLine> queue = historyByMap.get(mapId);
        if (queue == null) {
            return out;
        }
        long cutoff = System.currentTimeMillis() - MAX_HISTORY_AGE_MS;
        synchronized (queue) {
            for (HistoryLine line : queue) {
                if (line.at >= cutoff) {
                    out.add(line);
                }
            }
        }
        int from = Math.max(0, out.size() - limit);
        return new ArrayList<>(out.subList(from, out.size()));
    }

    // ------------------------------------------------------------------
    // Memoire par conversation (bot + joueur) pour suivre le fil et la relation
    // ------------------------------------------------------------------

    private static String conversationKey(int botId, int playerId) {
        return botId + ":" + playerId;
    }

    private ConversationMemory liveMemory(int botId, int playerId) {
        String key = conversationKey(botId, playerId);
        ConversationMemory memory = conversations.get(key);
        if (memory == null) {
            return null;
        }
        long now = System.currentTimeMillis();
        long ttl = memoryMinutes * 60_000L;
        synchronized (memory) {
            if (now - memory.lastUsedAt > ttl) {
                conversations.remove(key, memory);
                return null;
            }
        }
        return memory;
    }

    private List<Turn> snapshotConversation(int botId, int playerId) {
        if (memoryTurns <= 0) {
            return Collections.emptyList();
        }
        ConversationMemory memory = liveMemory(botId, playerId);
        if (memory == null) {
            return Collections.emptyList();
        }
        synchronized (memory) {
            List<Turn> out = new ArrayList<>(memory.turns);
            if (out.size() > memoryTurns) {
                out = new ArrayList<>(out.subList(out.size() - memoryTurns, out.size()));
            }
            return out;
        }
    }

    private int currentAffinity(int botId, int playerId) {
        if (memoryTurns <= 0) {
            return 0;
        }
        ConversationMemory memory = liveMemory(botId, playerId);
        if (memory == null) {
            return 0;
        }
        return memory.affinity;
    }

    private int currentExchanges(int botId, int playerId) {
        if (memoryTurns <= 0) {
            return 0;
        }
        ConversationMemory memory = liveMemory(botId, playerId);
        if (memory == null) {
            return 0;
        }
        return memory.exchanges;
    }

    private void appendConversation(int botId, int playerId, String botName, String playerName,
                                    String userMessage, String reply, int affinityDelta) {
        if (memoryTurns <= 0 || userMessage == null || userMessage.isEmpty() || reply == null || reply.isEmpty()) {
            return;
        }
        long now = System.currentTimeMillis();
        String key = conversationKey(botId, playerId);
        ConversationMemory memory = conversations.computeIfAbsent(key, k -> {
            ConversationMemory created = new ConversationMemory();
            created.botId = botId;
            created.playerId = playerId;
            return created;
        });
        synchronized (memory) {
            if (botName != null && !botName.isEmpty()) {
                memory.botName = botName;
            }
            if (playerName != null && !playerName.isEmpty()) {
                memory.playerName = playerName;
            }
            memory.turns.addLast(new Turn(now, userMessage, reply));
            while (memory.turns.size() > MAX_STORED_TURNS) {
                memory.turns.removeFirst();
            }
            memory.lastUsedAt = now;
            memory.affinity = clampAffinity(memory.affinity + affinityDelta);
            memory.exchanges++;
            memory.summary = "Vous vous êtes parlé " + memory.exchanges + " fois. Dernier échange : \""
                    + truncateText(userMessage, 90) + "\" -> \"" + truncateText(reply, 90) + "\".";
        }
        memoryDirty.set(true);
        stateDirty.set(true);
    }

    private static int clampAffinity(int value) {
        return Math.max(-100, Math.min(100, value));
    }

    private static String relationLabel(int affinity) {
        if (affinity >= 60) {
            return "ami proche";
        }
        if (affinity >= 20) {
            return "sympathique";
        }
        if (affinity > -20) {
            return "neutre";
        }
        if (affinity > -60) {
            return "méfiant";
        }
        return "hostile";
    }

    private static String buildRelationNote(int affinity, int exchanges) {
        String label = relationLabel(affinity);
        String tone;
        if (affinity >= 60) {
            tone = "Tu apprécies beaucoup ce joueur : sois chaleureux, complice et un peu taquin.";
        } else if (affinity >= 20) {
            tone = "Tu apprécies ce joueur : sois sympathique et détendu.";
        } else if (affinity > -20) {
            tone = "Tu restes cordial mais neutre avec ce joueur.";
        } else if (affinity > -60) {
            tone = "Tu te méfies de ce joueur : sois plus sec et distant.";
        } else {
            tone = "Tu es hostile envers ce joueur : réponds sèchement sans le saluer.";
        }
        return "Ta relation avec ce joueur : " + label + " (affinité " + affinity + "/100, "
                + Math.max(0, exchanges) + " échange(s)). " + tone + " ";
    }

    private static int sentimentDelta(String message) {
        if (message == null || message.isEmpty()) {
            return 0;
        }
        String normalized = " " + BotKnowledge.normalize(message).replaceAll("[^a-z0-9]+", " ").trim() + " ";
        int positive = 0;
        int negative = 0;
        for (String word : POSITIVE_WORDS) {
            String w = BotKnowledge.normalize(word);
            if (normalized.contains(w) && hasPhrase(normalized, w)) {
                positive++;
            }
        }
        for (String word : NEGATIVE_WORDS) {
            String w = BotKnowledge.normalize(word);
            if (normalized.contains(w) && hasPhrase(normalized, w)) {
                negative++;
            }
        }
        int delta = positive * 4 - negative * 7;
        if (delta > 15) {
            delta = 15;
        }
        if (delta < -25) {
            delta = -25;
        }
        return delta;
    }

    private static boolean hasPhrase(String padded, String phrase) {
        if (phrase.isEmpty()) {
            return false;
        }
        return padded.contains(" " + phrase + " ");
    }

    private static String truncateText(String text, int max) {
        if (text == null) {
            return "";
        }
        String clean = text.replace('\n', ' ').replace('\r', ' ').trim();
        if (clean.length() <= max) {
            return clean;
        }
        return clean.substring(0, Math.max(0, max - 3)) + "...";
    }

    /** Vrai si ce bot a deja parle recemment a ce joueur (pour poursuivre une conversation). */
    public boolean hasRecentConversation(int botId, int playerId, long maxAgeMs) {
        if (memoryTurns <= 0) {
            return false;
        }
        ConversationMemory memory = liveMemory(botId, playerId);
        if (memory == null) {
            return false;
        }
        long now = System.currentTimeMillis();
        synchronized (memory) {
            return !memory.turns.isEmpty() && now - memory.lastUsedAt <= Math.max(0L, maxAgeMs);
        }
    }

    // ------------------------------------------------------------------
    // Points d'entree
    // ------------------------------------------------------------------

    /** Reponse publique sur la carte ou le bot se trouve (extraDelayMs pour repondre apres un autre bot). */
    public void onMapMessage(Player player, BotPersona bot, String message, boolean addressed, long extraDelayMs) {
        if (!enabled || player == null || bot == null || message == null) {
            return;
        }
        String text = cleanIncoming(message);
        if (text.isEmpty()) {
            return;
        }
        if (!acquireSlot(bot.id)) {
            return;
        }
        final int playerId = player.getId();
        final String playerName = player.getName();
        final int playerMapId = player.getCurMap() != null ? player.getCurMap().getId() : bot.mapId;
        final String convKey = conversationKey(bot.id, playerId);
        pendingFollowUps.remove(convKey);
        stateDirty.set(true);
        statRequests.incrementAndGet();
        final long startedAt = System.currentTimeMillis();
        try {
            long now = startedAt;
            List<HistoryLine> context = snapshotHistory(playerMapId, contextLines);
            List<Turn> history = snapshotConversation(bot.id, playerId);
            int affinityDelta = sentimentDelta(text);
            int effectiveAffinity = clampAffinity(currentAffinity(bot.id, playerId) + affinityDelta);
            int exchangeNumber = currentExchanges(bot.id, playerId) + 1;
            String relationNote = buildRelationNote(effectiveAffinity, exchangeNumber);
            recordHistory(playerMapId, playerName, text);

            String systemPrompt = buildSystemPrompt(bot, maxChars, extraPrompt, relationNote);
            String userPrompt = buildUserPrompt(player, text, addressed, false);
            String contextText = buildContextText(context, now, bot.knowledgeText);
            ObjectNode payload = buildPayload(model, systemPrompt, contextText, history, userPrompt, maxChars, temperature);
            String endpoint = resolveEndpoint(url);
            HttpRequest request = HttpRequest.newBuilder(URI.create(endpoint))
                    .timeout(Duration.ofMillis(timeoutMs))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(MAPPER.writeValueAsString(payload), StandardCharsets.UTF_8))
                    .build();

            CompletableFuture<HttpResponse<String>> future = HTTP.sendAsync(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            future.orTimeout(timeoutMs, TimeUnit.MILLISECONDS).whenComplete((response, error) -> {
                String reply;
                try {
                    reply = extractReply(response, error, bot, maxChars);
                } catch (Throwable t) {
                    recordFailure("reponse carte", t, bot.id);
                    return;
                }
                if (reply.isEmpty()) {
                    statErrors.incrementAndGet();
                    stateDirty.set(true);
                    releaseSlot(bot.id);
                    return;
                }
                final String finalReply = reply;
                Runnable delivery = () -> {
                    try {
                        boolean delivered = deliverMapReply(player, bot, finalReply);
                        if (delivered) {
                            appendConversation(bot.id, playerId, bot.name, playerName, text, finalReply, affinityDelta);
                            recordSuccess(bot.name, playerName, text, finalReply, startedAt);
                            scheduleFollowUp(convKey, bot, playerId, playerName, playerMapId, finalReply, System.currentTimeMillis());
                        }
                    } catch (Throwable t) {
                        logFailure("livraison reponse carte", t);
                    } finally {
                        releaseSlot(bot.id);
                    }
                };
                scheduleDelivery(finalReply, extraDelayMs, startedAt, delivery);
            });
        } catch (Throwable t) {
            recordFailure("preparation requete", t, bot.id);
        }
    }

    /** Reponse en message prive (chuchotement) au joueur. */
    public void onPrivateMessage(Player player, BotPersona bot, String message) {
        if (!enabled || player == null || bot == null || message == null) {
            return;
        }
        String text = cleanIncoming(message);
        if (text.isEmpty()) {
            return;
        }
        if (!acquireSlot(bot.id)) {
            return;
        }
        final int playerId = player.getId();
        final String playerName = player.getName();
        pendingFollowUps.remove(conversationKey(bot.id, playerId));
        stateDirty.set(true);
        statRequests.incrementAndGet();
        final long startedAt = System.currentTimeMillis();
        try {
            List<Turn> history = snapshotConversation(bot.id, playerId);
            int affinityDelta = sentimentDelta(text);
            int effectiveAffinity = clampAffinity(currentAffinity(bot.id, playerId) + affinityDelta);
            int exchangeNumber = currentExchanges(bot.id, playerId) + 1;
            String relationNote = buildRelationNote(effectiveAffinity, exchangeNumber);
            String systemPrompt = buildSystemPrompt(bot, maxChars, extraPrompt, relationNote);
            String userPrompt = buildUserPrompt(player, text, true, true);
            String contextText = "";
            ObjectNode payload = buildPayload(model, systemPrompt, contextText, history, userPrompt, maxChars, temperature);
            String endpoint = resolveEndpoint(url);
            HttpRequest request = HttpRequest.newBuilder(URI.create(endpoint))
                    .timeout(Duration.ofMillis(timeoutMs))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(MAPPER.writeValueAsString(payload), StandardCharsets.UTF_8))
                    .build();

            CompletableFuture<HttpResponse<String>> future = HTTP.sendAsync(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            future.orTimeout(timeoutMs, TimeUnit.MILLISECONDS).whenComplete((response, error) -> {
                String reply;
                try {
                    reply = extractReply(response, error, bot, maxChars);
                } catch (Throwable t) {
                    recordFailure("reponse privee", t, bot.id);
                    return;
                }
                if (reply.isEmpty()) {
                    statErrors.incrementAndGet();
                    stateDirty.set(true);
                    releaseSlot(bot.id);
                    return;
                }
                final String finalReply = reply;
                Runnable delivery = () -> {
                    try {
                        boolean delivered = deliverPrivateReply(player, bot, finalReply);
                        if (delivered) {
                            appendConversation(bot.id, playerId, bot.name, playerName, text, finalReply, affinityDelta);
                            recordSuccess(bot.name, playerName, "[prive] " + text, finalReply, startedAt);
                        }
                    } catch (Throwable t) {
                        logFailure("livraison reponse privee", t);
                    } finally {
                        releaseSlot(bot.id);
                    }
                };
                scheduleDelivery(finalReply, 0L, startedAt, delivery);
            });
        } catch (Throwable t) {
            recordFailure("preparation requete privee", t, bot.id);
        }
    }

    private void recordFailure(String context, Throwable error, int botId) {
        statErrors.incrementAndGet();
        stateDirty.set(true);
        releaseSlot(botId);
        logFailure(context, error);
    }

    // ------------------------------------------------------------------
    // Relances proactives / suivi
    // ------------------------------------------------------------------

    private void scheduleFollowUp(String key, BotPersona bot, int playerId, String playerName,
                                  int mapId, String lastReply, long now) {
        if (!followUpEnabled || memoryTurns <= 0 || bot == null || mapId <= 0) {
            return;
        }
        long base = Math.max(1, followUpMinutes) * 60_000L;
        long jitter = ThreadLocalRandom.current().nextLong(-15_000L, 30_000L);
        long dueAt = now + base + jitter;
        if (dueAt < now + 30_000L) {
            dueAt = now + 30_000L;
        }
        pendingFollowUps.put(key, new PendingFollowUp(key, bot, playerId, playerName, mapId, dueAt));
        stateDirty.set(true);
    }

    private void handleFollowUps(long now) {
        if (pendingFollowUps.isEmpty()) {
            return;
        }
        List<PendingFollowUp> due = new ArrayList<>();
        for (Map.Entry<String, PendingFollowUp> entry : pendingFollowUps.entrySet()) {
            PendingFollowUp fu = entry.getValue();
            if (fu != null && now >= fu.dueAt) {
                if (pendingFollowUps.remove(entry.getKey(), fu)) {
                    due.add(fu);
                }
            }
        }
        for (PendingFollowUp fu : due) {
            try {
                sendFollowUp(fu);
            } catch (Throwable t) {
                logFailure("relance", t);
            }
        }
        if (!due.isEmpty()) {
            stateDirty.set(true);
        }
    }

    private void sendFollowUp(PendingFollowUp fu) {
        if (!enabled || fu == null || fu.bot == null) {
            return;
        }
        Player player = World.world.getPlayer(fu.playerId);
        if (player == null || !player.isOnline() || player.getCurMap() == null
                || player.getCurMap().getId() != fu.mapId) {
            return;
        }
        if (!BotManager.getInstance().isBotOnMap(fu.bot.id, fu.mapId)) {
            return;
        }
        ConversationMemory memory = liveMemory(fu.bot.id, fu.playerId);
        if (memory == null) {
            return;
        }
        if (!acquireSlot(fu.bot.id)) {
            return;
        }
        statRequests.incrementAndGet();
        final long startedAt = System.currentTimeMillis();
        try {
            List<Turn> history = snapshotConversation(fu.bot.id, fu.playerId);
            int affinity = currentAffinity(fu.bot.id, fu.playerId);
            int exchanges = currentExchanges(fu.bot.id, fu.playerId);
            String relationNote = buildRelationNote(affinity, exchanges);
            String systemPrompt = buildSystemPrompt(fu.bot, maxChars, extraPrompt, relationNote);
            String userPrompt = "Le joueur " + fu.playerName
                    + " est toujours sur la carte près de toi et ne t'a pas répondu depuis quelques minutes. "
                    + "Tu reprends la conversation avec lui en une phrase très courte, naturelle et dans ton personnage, "
                    + "pour relancer ce que tu lui avais dit ou posé comme question, sans être insistant.";
            List<HistoryLine> context = snapshotHistory(fu.mapId, contextLines);
            String contextText = buildContextText(context, startedAt, fu.bot.knowledgeText);
            ObjectNode payload = buildPayload(model, systemPrompt, contextText, history, userPrompt, maxChars, temperature);
            String endpoint = resolveEndpoint(url);
            HttpRequest request = HttpRequest.newBuilder(URI.create(endpoint))
                    .timeout(Duration.ofMillis(timeoutMs))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(MAPPER.writeValueAsString(payload), StandardCharsets.UTF_8))
                    .build();
            CompletableFuture<HttpResponse<String>> future = HTTP.sendAsync(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            future.orTimeout(timeoutMs, TimeUnit.MILLISECONDS).whenComplete((response, error) -> {
                String reply;
                try {
                    reply = extractReply(response, error, fu.bot, maxChars);
                } catch (Throwable t) {
                    recordFailure("relance", t, fu.bot.id);
                    return;
                }
                if (reply.isEmpty()) {
                    statErrors.incrementAndGet();
                    stateDirty.set(true);
                    releaseSlot(fu.bot.id);
                    return;
                }
                final String finalReply = reply;
                Runnable delivery = () -> {
                    try {
                        boolean delivered = deliverMapReply(player, fu.bot, finalReply);
                        if (delivered) {
                            appendConversation(fu.bot.id, fu.playerId, fu.bot.name, fu.playerName,
                                    "(quelques minutes plus tard)", finalReply, 0);
                            recordSuccess(fu.bot.name, fu.playerName, "(relance)", finalReply, startedAt);
                        }
                    } catch (Throwable t) {
                        logFailure("livraison relance", t);
                    } finally {
                        releaseSlot(fu.bot.id);
                    }
                };
                scheduleDelivery(finalReply, 0L, startedAt, delivery);
            });
        } catch (Throwable t) {
            recordFailure("preparation relance", t, fu.bot.id);
        }
    }

    private void recordSuccess(String botName, String playerName, String userMessage, String reply, long startedAt) {
        long latency = Math.max(0L, System.currentTimeMillis() - startedAt);
        statReplies.incrementAndGet();
        statLatencyMs.addAndGet(latency);
        synchronized (recentExchanges) {
            recentExchanges.addLast(new RecentExchange(System.currentTimeMillis(), botName, playerName,
                    truncateText(userMessage, 220), truncateText(reply, 220), latency));
            while (recentExchanges.size() > MAX_RECENT_EXCHANGES) {
                recentExchanges.removeFirst();
            }
        }
        stateDirty.set(true);
    }

    // ------------------------------------------------------------------
    // Persistance memoire, etat admin et commandes
    // ------------------------------------------------------------------

    private void tickMaintenance() {
        long now = System.currentTimeMillis();
        processCommandFile();
        handleFollowUps(now);
        cleanupExpiredConversations(now);
        if (memoryDirty.get() && now - lastMemorySaveAt >= MEMORY_SAVE_INTERVAL_MS) {
            writeMemoryFile();
        }
        if (stateDirty.getAndSet(false) || now - lastStateSaveAt >= STATE_SAVE_INTERVAL_MS) {
            writeStateFile();
        }
    }

    private void cleanupExpiredConversations(long now) {
        long ttl = memoryMinutes * 60_000L;
        boolean changed = false;
        for (Map.Entry<String, ConversationMemory> entry : conversations.entrySet()) {
            ConversationMemory memory = entry.getValue();
            if (memory != null && now - memory.lastUsedAt > ttl) {
                if (conversations.remove(entry.getKey(), memory)) {
                    pendingFollowUps.remove(entry.getKey());
                    changed = true;
                }
            }
        }
        Iterator<Map.Entry<String, PendingFollowUp>> it = pendingFollowUps.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, PendingFollowUp> entry = it.next();
            if (!conversations.containsKey(entry.getKey())) {
                it.remove();
                changed = true;
            }
        }
        if (changed) {
            memoryDirty.set(true);
            stateDirty.set(true);
        }
    }

    private void loadMemoryFile() {
        File file = memoryFile;
        if (file == null || !file.isFile()) {
            return;
        }
        try {
            JsonNode root = MAPPER.readTree(file);
            JsonNode arr = root.path("conversations");
            if (!arr.isArray()) {
                return;
            }
            int loaded = 0;
            for (JsonNode node : arr) {
                int botId = node.path("botId").asInt(0);
                int playerId = node.path("playerId").asInt(0);
                if (botId <= 0 || playerId <= 0) {
                    continue;
                }
                ConversationMemory memory = new ConversationMemory();
                memory.botId = botId;
                memory.playerId = playerId;
                memory.botName = node.path("botName").asText("");
                memory.playerName = node.path("playerName").asText("");
                memory.lastUsedAt = node.path("lastUsedAt").asLong(0L);
                memory.affinity = clampAffinity(node.path("affinity").asInt(0));
                memory.exchanges = Math.max(0, node.path("exchanges").asInt(0));
                memory.summary = node.path("summary").asText("");
                JsonNode turns = node.path("turns");
                if (turns.isArray()) {
                    for (JsonNode turnNode : turns) {
                        String user = turnNode.path("user").asText("");
                        String assistant = turnNode.path("assistant").asText("");
                        long at = turnNode.path("at").asLong(0L);
                        if (!user.isEmpty() && !assistant.isEmpty()) {
                            memory.turns.addLast(new Turn(at, user, assistant));
                        }
                    }
                    while (memory.turns.size() > MAX_STORED_TURNS) {
                        memory.turns.removeFirst();
                    }
                }
                conversations.put(conversationKey(botId, playerId), memory);
                loaded++;
            }
            if (loaded > 0) {
                Main.logger.info("[BotChat] Memoire rechargee : {} conversation(s) depuis {}", loaded, file.getAbsolutePath());
            }
        } catch (Exception e) {
            Main.logger.warn("[BotChat] Memoire illisible ({}), on repart de zero", file.getAbsolutePath());
        }
    }

    private void writeMemoryFile() {
        File file = memoryFile;
        if (file == null) {
            return;
        }
        lastMemorySaveAt = System.currentTimeMillis();
        try {
            ObjectNode root = MAPPER.createObjectNode();
            root.put("version", 1);
            root.put("updatedAt", lastMemorySaveAt);
            ArrayNode arr = root.putArray("conversations");
            for (Map.Entry<String, ConversationMemory> entry : conversations.entrySet()) {
                ConversationMemory memory = entry.getValue();
                synchronized (memory) {
                    ObjectNode node = arr.addObject();
                    node.put("key", entry.getKey());
                    node.put("botId", memory.botId);
                    node.put("botName", memory.botName == null ? "" : memory.botName);
                    node.put("playerId", memory.playerId);
                    node.put("playerName", memory.playerName == null ? "" : memory.playerName);
                    node.put("lastUsedAt", memory.lastUsedAt);
                    node.put("affinity", memory.affinity);
                    node.put("exchanges", memory.exchanges);
                    node.put("summary", memory.summary == null ? "" : memory.summary);
                    ArrayNode turns = node.putArray("turns");
                    for (Turn turn : memory.turns) {
                        ObjectNode tn = turns.addObject();
                        tn.put("at", turn.at);
                        tn.put("user", turn.user);
                        tn.put("assistant", turn.assistant);
                    }
                }
            }
            writeJsonAtomic(file, root);
            memoryDirty.set(false);
        } catch (Exception e) {
            logPersistenceFailure("sauvegarde memoire", e);
        }
    }

    private void writeStateFile() {
        File file = stateFile;
        if (file == null) {
            return;
        }
        lastStateSaveAt = System.currentTimeMillis();
        try {
            ObjectNode root = MAPPER.createObjectNode();
            root.put("updatedAt", lastStateSaveAt);
            root.put("enabled", enabled);
            root.put("model", model);
            root.put("maxChars", maxChars);
            root.put("memoryTurns", memoryTurns);
            root.put("memoryMinutes", memoryMinutes);
            root.put("followUpEnabled", followUpEnabled);
            root.put("followUpMinutes", followUpMinutes);

            List<ConversationMemory> list = new ArrayList<>(conversations.values());
            list.sort((a, b) -> Long.compare(b.lastUsedAt, a.lastUsedAt));
            ArrayNode convArray = root.putArray("conversations");
            for (ConversationMemory memory : list) {
                synchronized (memory) {
                    ObjectNode node = convArray.addObject();
                    node.put("key", conversationKey(memory.botId, memory.playerId));
                    node.put("botId", memory.botId);
                    node.put("botName", memory.botName == null ? "" : memory.botName);
                    node.put("playerId", memory.playerId);
                    node.put("playerName", memory.playerName == null ? "" : memory.playerName);
                    node.put("turns", memory.turns.size());
                    node.put("exchanges", memory.exchanges);
                    node.put("affinity", memory.affinity);
                    node.put("relation", relationLabel(memory.affinity));
                    node.put("summary", memory.summary == null ? "" : memory.summary);
                    node.put("lastUsedAt", memory.lastUsedAt);
                }
            }

            ObjectNode stats = root.putObject("stats");
            long replies = statReplies.get();
            stats.put("requests", statRequests.get());
            stats.put("replies", replies);
            stats.put("errors", statErrors.get());
            stats.put("avgLatencyMs", replies > 0 ? statLatencyMs.get() / replies : 0L);
            stats.put("activeFollowUps", pendingFollowUps.size());

            ArrayNode recent = root.putArray("recent");
            synchronized (recentExchanges) {
                for (RecentExchange ex : recentExchanges) {
                    ObjectNode node = recent.addObject();
                    node.put("at", ex.at);
                    node.put("bot", ex.botName);
                    node.put("player", ex.playerName);
                    node.put("message", ex.message);
                    node.put("reply", ex.reply);
                    node.put("latencyMs", ex.latencyMs);
                }
            }

            ArrayNode followUps = root.putArray("followUps");
            for (PendingFollowUp fu : pendingFollowUps.values()) {
                ObjectNode node = followUps.addObject();
                node.put("bot", fu.bot == null ? "" : fu.bot.name);
                node.put("player", fu.playerName == null ? "" : fu.playerName);
                node.put("mapId", fu.mapId);
                node.put("dueAt", fu.dueAt);
            }

            writeJsonAtomic(file, root);
            stateDirty.set(false);
        } catch (Exception e) {
            stateDirty.set(true);
            logPersistenceFailure("ecriture etat", e);
        }
    }

    /** Evite de rejouer une ancienne commande admin (fichier non supprime) au redemarrage. */
    private void primeCommandNonce() {
        File file = commandFile;
        if (file == null || !file.isFile()) {
            return;
        }
        try {
            JsonNode root = MAPPER.readTree(file);
            String nonce = root.path("nonce").asText("");
            if (!nonce.isEmpty()) {
                lastCommandNonce = nonce;
            }
        } catch (Exception ignored) {
        }
    }

    private void processCommandFile() {
        File file = commandFile;
        if (file == null || !file.isFile()) {
            return;
        }
        try {
            JsonNode root = MAPPER.readTree(file);
            String nonce = root.path("nonce").asText("");
            if (nonce.isEmpty() || nonce.equals(lastCommandNonce)) {
                return;
            }
            lastCommandNonce = nonce;
            String action = root.path("action").asText("");
            boolean changed = false;
            if ("forget".equals(action)) {
                String key = root.path("conversationKey").asText("");
                if (!key.isEmpty()) {
                    changed = conversations.remove(key) != null;
                    pendingFollowUps.remove(key);
                }
            } else if ("forget-all".equals(action)) {
                changed = !conversations.isEmpty() || !pendingFollowUps.isEmpty();
                conversations.clear();
                pendingFollowUps.clear();
            }
            if (changed) {
                memoryDirty.set(true);
                stateDirty.set(true);
                Main.logger.info("[BotChat] Commande admin {} appliquee ({} conversation(s) restante(s))",
                        action, conversations.size());
            }
        } catch (Exception e) {
            logFailure("commande admin", e);
        }
    }

    private void writeJsonAtomic(File target, JsonNode node) throws Exception {
        File parent = target.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        File tmp = new File(target.getAbsolutePath() + ".tmp");
        MAPPER.writeValue(tmp, node);
        try {
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception e) {
            MAPPER.writeValue(target, node);
            if (tmp.exists()) {
                tmp.delete();
            }
        }
    }

    private void logPersistenceFailure(String context, Throwable error) {
        if (persistenceWarned) {
            return;
        }
        persistenceWarned = true;
        String detail = error == null ? "" : (" : " + (error.getMessage() == null
                ? error.getClass().getSimpleName() : error.getMessage()));
        Main.logger.warn("[BotChat] Persistance impossible (" + context + ")" + detail);
    }

    private void scheduleDelivery(String reply, long extraDelayMs, long startedAt, Runnable delivery) {
        long targetDelay = computeReplyDelay(reply);
        long elapsed = Math.max(0L, System.currentTimeMillis() - startedAt);
        long delay = Math.max(0L, targetDelay - elapsed) + Math.max(0L, extraDelayMs);
        try {
            if (delay <= 0L) {
                delivery.run();
            } else {
                CompletableFuture.delayedExecutor(delay, TimeUnit.MILLISECONDS, HTTP_EXECUTOR).execute(delivery);
            }
        } catch (Throwable t) {
            logFailure("planification reponse", t);
            delivery.run();
        }
    }

    /** Delai humain total entre le message du joueur et la reponse (aleatoire dans la plage configuree, minimum 3 s impose). */
    private long computeReplyDelay(String reply) {
        int min = Math.max(MIN_REPLY_DELAY_MS, replyDelayMinMs);
        int max = Math.max(min, replyDelayMaxMs);
        return min + ThreadLocalRandom.current().nextInt(max - min + 1);
    }

    private boolean acquireSlot(int botId) {
        long now = System.currentTimeMillis();
        Long last = lastAttemptByBot.get(botId);
        if (last != null && now - last < cooldownMs) {
            return false;
        }
        if (inFlight.get() >= MAX_CONCURRENT_REQUESTS) {
            return false;
        }
        if (!busyBots.add(botId)) {
            return false;
        }
        if (inFlight.incrementAndGet() > MAX_CONCURRENT_REQUESTS) {
            inFlight.decrementAndGet();
            busyBots.remove(botId);
            return false;
        }
        lastAttemptByBot.put(botId, now);
        return true;
    }

    private void releaseSlot(int botId) {
        busyBots.remove(botId);
        inFlight.decrementAndGet();
    }

    // ------------------------------------------------------------------
    // Livraison des reponses
    // ------------------------------------------------------------------

    private boolean deliverMapReply(Player player, BotPersona bot, String reply) {
        if (player == null || !player.isOnline() || player.getCurMap() == null || bot == null
                || player.getCurMap().getId() != bot.mapId) {
            return false;
        }
        int playerMapId = player.getCurMap().getId();
        GameMap map = World.world.getMap(bot.mapId);
        if (map == null) {
            return false;
        }
        String packet = "cMK|" + bot.id + "|" + bot.name + "|" + reply;
        for (Player target : map.getPlayers()) {
            if (target != null) {
                target.send(packet);
            }
        }
        recordHistory(playerMapId, bot.name, reply);
        return true;
    }

    private boolean deliverPrivateReply(Player player, BotPersona bot, String reply) {
        if (player == null || !player.isOnline()) {
            return false;
        }
        SocketManager.GAME_SEND_cMK_PACKET(player, "F", bot.id, bot.name, reply);
        return true;
    }

    // ------------------------------------------------------------------
    // Construction de la requete Ollama
    // ------------------------------------------------------------------

    private String buildSystemPrompt(BotPersona bot, int maxChars, String extraPrompt, String relationNote) {
        String breed = breedName(bot.breed);
        String gender = bot.sex == 1 ? "une aventurière" : "un aventurier";
        StringBuilder sb = new StringBuilder();
        sb.append("Tu joues le rôle de ").append(bot.name).append(", ").append(gender)
                .append(" ").append(breed).append(" de niveau ").append(bot.level)
                .append(" dans Dofus Retro (serveur Incarnam). ");
        if (bot.subAreaName != null && !bot.subAreaName.isEmpty()) {
            sb.append("Tu te trouves à ").append(bot.subAreaName).append(". ");
        }
        if (bot.activity != null && !bot.activity.isEmpty()) {
            sb.append("Ton activité : ").append(bot.activity).append(". ");
        }
        List<String> others = new ArrayList<>();
        if (bot.nearbyBots != null) {
            others.addAll(bot.nearbyBots);
        }
        if (bot.nearbyPlayers != null) {
            for (String p : bot.nearbyPlayers) {
                if (p != null && !p.isEmpty() && !others.contains(p)) {
                    others.add(p);
                }
            }
        }
        if (!others.isEmpty()) {
            sb.append("Aventuriers aussi présents sur la carte : ");
            for (int i = 0; i < others.size(); i++) {
                if (i > 0) {
                    sb.append(", ");
                }
                sb.append(others.get(i));
            }
            sb.append(". ");
        }
        List<String> samples = sampleLines(bot);
        if (!samples.isEmpty()) {
            sb.append("Ton caractère et tes préoccupations habituelles : ");
            for (int i = 0; i < samples.size(); i++) {
                if (i > 0) {
                    sb.append(" / ");
                }
                sb.append('"').append(samples.get(i)).append('"');
            }
            sb.append(". ");
        }
        sb.append("Réponds en français, en une ou deux phrases très courtes (maximum ")
                .append(maxChars).append(" caractères), comme un vrai joueur sur le chat du jeu. ");
        sb.append("Tu te souviens des échanges précédents avec ce joueur et tu poursuis la conversation naturellement sans te répéter. ");
        if (relationNote != null && !relationNote.isEmpty()) {
            sb.append(relationNote);
        }
        sb.append("Si le message ne mérite pas de réponse (simple ok, remerciement, message qui ne t'est pas adressé), réponds uniquement par [SILENCE]. ");
        sb.append("Reste toujours dans ton personnage, ne dis jamais que tu es un bot, une IA ou un modèle, ")
                .append("ne parle pas de code ni de serveur, et n'utilise ni guillemets, ni astérisques, ni emojis, ni retours à la ligne. ");
        if (bot.knowledgeText != null && !bot.knowledgeText.isEmpty()) {
            sb.append("Informations fiables sur le serveur (utilise-les seulement si c'est pertinent) : ")
                    .append(bot.knowledgeText).append(' ');
        }
        if (bot.aiPrompt != null && !bot.aiPrompt.isEmpty()) {
            sb.append(bot.aiPrompt).append(' ');
        }
        if (extraPrompt != null && !extraPrompt.isEmpty()) {
            sb.append(extraPrompt);
        }
        return sb.toString();
    }

    private List<String> sampleLines(BotPersona bot) {
        List<String> out = new ArrayList<>();
        if (bot.phrases != null) {
            for (String phrase : bot.phrases) {
                if (phrase != null && !phrase.trim().isEmpty() && !out.contains(phrase.trim())) {
                    out.add(phrase.trim());
                    if (out.size() >= 4) {
                        break;
                    }
                }
            }
        }
        if (out.size() < 4 && bot.roleLines != null) {
            for (String line : bot.roleLines) {
                if (line != null && !line.trim().isEmpty() && !out.contains(line.trim())) {
                    out.add(line.trim());
                    if (out.size() >= 4) {
                        break;
                    }
                }
            }
        }
        return out;
    }

    private String intentHint(String message) {
        BotChatIntent.Kind kind = BotChatIntent.classify(message);
        if (kind == BotChatIntent.Kind.GREETING) {
            return "C'est un salut : réponds par une salutation courte et naturelle.";
        }
        if (kind == BotChatIntent.Kind.QUESTION) {
            return "C'est une question : réponds-y directement.";
        }
        if (kind == BotChatIntent.Kind.STATEMENT) {
            return "C'est une remarque ou une confidence : réagis brièvement si c'est pertinent.";
        }
        return "";
    }

    private String buildUserPrompt(Player player, String message, boolean addressed, boolean privateMessage) {
        String playerName = player.getName();
        String playerBreed = breedName(player.getClasse());
        String playerInfo = playerName + " (" + playerBreed + ", niveau " + player.getLevel() + ")";
        String hint = intentHint(message);
        String suffix = hint.isEmpty() ? "" : " " + hint;
        if (privateMessage) {
            return "Le joueur " + playerInfo + " t'envoie ce message privé : \"" + message
                    + "\". Réponds-lui en privé, brièvement et dans ton personnage." + suffix;
        }
        if (addressed) {
            return "Le joueur " + playerInfo + " t'interpelle sur le chat de la carte : \"" + message
                    + "\". Réponds-lui directement, brièvement et dans ton personnage." + suffix;
        }
        return "Le joueur " + playerInfo + " parle sur le chat de la carte : \"" + message
                + "\". Tu es le bot le plus proche de lui : réponds-lui naturellement, brièvement et dans ton personnage." + suffix;
    }

    private String buildContextText(List<HistoryLine> context, long now, String knowledgeText) {
        if (context == null || context.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder("Derniers messages sur la carte :\n");
        for (HistoryLine line : context) {
            if (line == null || line.text == null || line.text.isEmpty()) {
                continue;
            }
            sb.append(line.author).append(" : ").append(line.text.replace('\n', ' ')).append('\n');
        }
        return sb.toString().trim();
    }

    private ObjectNode buildPayload(String model, String systemPrompt, String contextText,
                                    List<Turn> history, String userPrompt, int maxChars, double temperature) {
        ObjectNode root = MAPPER.createObjectNode();
        root.put("model", model);
        root.put("stream", false);
        root.put("keep_alive", KEEP_ALIVE);
        ArrayNode messages = root.putArray("messages");
        ObjectNode system = messages.addObject();
        system.put("role", "system");
        system.put("content", systemPrompt);
        if (contextText != null && !contextText.isEmpty()) {
            ObjectNode context = messages.addObject();
            context.put("role", "system");
            context.put("content", contextText);
        }
        if (history != null) {
            for (Turn turn : history) {
                if (turn == null || turn.user == null || turn.assistant == null) {
                    continue;
                }
                ObjectNode previousUser = messages.addObject();
                previousUser.put("role", "user");
                previousUser.put("content", turn.user);
                ObjectNode previousAssistant = messages.addObject();
                previousAssistant.put("role", "assistant");
                previousAssistant.put("content", turn.assistant);
            }
        }
        ObjectNode user = messages.addObject();
        user.put("role", "user");
        user.put("content", userPrompt);
        ObjectNode options = root.putObject("options");
        options.put("temperature", temperature);
        options.put("top_p", 0.9d);
        options.put("num_predict", Math.max(32, Math.min(140, maxChars / 2 + 16)));
        options.put("num_ctx", MODEL_NUM_CTX);
        options.put("num_gpu", gpuLayers);
        return root;
    }

    private String resolveEndpoint(String baseUrl) {
        String trimmed = baseUrl == null ? "" : baseUrl.trim();
        if (trimmed.isEmpty()) {
            trimmed = "http://host.docker.internal:11434";
        }
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        if (trimmed.endsWith("/api/chat")) {
            return trimmed;
        }
        return trimmed + "/api/chat";
    }

    // ------------------------------------------------------------------
    // Lecture / nettoyage de la reponse
    // ------------------------------------------------------------------

    private String extractReply(HttpResponse<String> response, Throwable error, BotPersona bot, int maxChars) {
        if (error != null) {
            Throwable cause = unwrap(error);
            logFailure("modele injoignable (" + resolveEndpoint(url) + ")", cause);
            return "";
        }
        if (response == null) {
            return "";
        }
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            String body = response.body() == null ? "" : response.body().replace('\n', ' ');
            if (body.length() > 160) {
                body = body.substring(0, 160);
            }
            logFailure("HTTP " + response.statusCode() + " : " + body, null);
            return "";
        }
        String body = response.body();
        if (body == null || body.isEmpty()) {
            return "";
        }
        String raw;
        try {
            JsonNode root = MAPPER.readTree(body);
            raw = root.path("message").path("content").asText("");
            if (raw.isEmpty()) {
                raw = root.path("response").asText("");
            }
        } catch (Exception e) {
            logFailure("reponse JSON invalide", e);
            return "";
        }
        String reply = sanitizeReply(raw, bot.name, maxChars);
        if (reply.isEmpty()) {
            return "";
        }
        Main.logger.debug("[BotChat] {} repond : {}", bot.name, reply);
        return reply;
    }

    private String sanitizeReply(String raw, String botName, int maxChars) {
        if (raw == null) {
            return "";
        }
        String s = raw;
        String trimmedRaw = s.trim();
        if (trimmedRaw.matches("(?iu)^[\\[<(]\\s*(silence|ne pas r[eé]pondre|aucune r[eé]ponse|pas de r[eé]ponse)\\s*[\\])>]$")) {
            return "";
        }
        // Certains modeles a raisonnement ajoutent un bloc de reflexion : on ne garde que la reponse.
        s = s.replaceAll("(?s)\\u003cthink\\u003e.*?\\u003c/think\\u003e", " ");
        int closeThink = s.lastIndexOf("\u003c/think\u003e");
        if (closeThink >= 0) {
            s = s.substring(closeThink + "\u003c/think\u003e".length());
        }
        s = s.replace("|", " ");
        s = s.replace("<", " ");
        s = s.replace(">", " ");
        s = s.replace("\u00a0", " ");
        s = s.replaceAll("[\\r\\n\\t]+", " ");
        s = s.replaceAll("\\s{2,}", " ").trim();
        s = s.replace("*", "");
        // Retire les emojis / pictogrammes que le petit modele ajoute parfois.
        s = s.replaceAll("[\\x{1F000}-\\x{1FFFF}\\x{2600}-\\x{27BF}\\x{FE00}-\\x{FE0F}\\x{200D}]", " ");
        s = s.replaceAll("\\s{2,}", " ").trim();
        // Retire un eventuel prefixe "NomDuBot :" genere par le modele.
        if (botName != null && !botName.isEmpty()) {
            Pattern prefix = Pattern.compile("(?iu)^\\s*" + Pattern.quote(botName) + "\\s*[:>\\-]\\s*");
            Matcher m = prefix.matcher(s);
            if (m.find()) {
                s = s.substring(m.end()).trim();
            }
        }
        s = stripWrappingQuotes(s);
        s = s.trim();
        if (s.length() > maxChars) {
            int cut = Math.max(0, maxChars - 3);
            int lastSpace = s.lastIndexOf(' ', cut);
            if (lastSpace > cut / 2) {
                cut = lastSpace;
            }
            s = s.substring(0, cut).trim() + "...";
        }
        return s.trim();
    }

    private static String stripWrappingQuotes(String s) {
        boolean changed = true;
        while (changed && s.length() >= 2) {
            changed = false;
            if ((s.startsWith("\"") && s.endsWith("\""))
                    || (s.startsWith("'") && s.endsWith("'"))
                    || (s.startsWith("`") && s.endsWith("`"))
                    || (s.startsWith("«") && s.endsWith("»"))
                    || (s.startsWith("“") && s.endsWith("”"))) {
                s = s.substring(1, s.length() - 1).trim();
                changed = true;
            }
        }
        return s;
    }

    private String cleanIncoming(String message) {
        String s = message.replace("\u00a0", " ");
        s = s.replaceAll("[\\r\\n\\t]+", " ").trim();
        s = s.replaceAll("\\s{2,}", " ");
        if (s.length() > 320) {
            s = s.substring(0, 320) + "...";
        }
        return s;
    }

    private static String breedName(int breed) {
        if (breed >= 1 && breed < BREEDS.length) {
            return BREEDS[breed];
        }
        return "aventurier";
    }

    private static Throwable unwrap(Throwable t) {
        Throwable current = t;
        while ((current instanceof java.util.concurrent.CompletionException
                || current instanceof java.util.concurrent.ExecutionException)
                && current.getCause() != null) {
            current = current.getCause();
        }
        return current;
    }

    private void logFailure(String context, Throwable error) {
        long now = System.currentTimeMillis();
        if (now - lastErrorLogAt < ERROR_LOG_INTERVAL_MS) {
            return;
        }
        lastErrorLogAt = now;
        String detail = error == null ? "" : (" : " + (error.getMessage() == null
                ? error.getClass().getSimpleName() : error.getMessage()));
        Main.logger.warn("[BotChat] Echec de generation (" + context + ")" + detail);
    }

    // ------------------------------------------------------------------
    // Structures
    // ------------------------------------------------------------------

    private static final class HistoryLine {
        final long at;
        final String author;
        final String text;

        HistoryLine(long at, String author, String text) {
            this.at = at;
            this.author = author;
            this.text = text;
        }
    }

    private static final class Turn {
        final long at;
        final String user;
        final String assistant;

        Turn(long at, String user, String assistant) {
            this.at = at;
            this.user = user;
            this.assistant = assistant;
        }
    }

    private static final class ConversationMemory {
        int botId;
        int playerId;
        volatile String botName = "";
        volatile String playerName = "";
        final Deque<Turn> turns = new ArrayDeque<>();
        volatile long lastUsedAt;
        volatile int affinity;
        volatile int exchanges;
        volatile String summary = "";
    }

    private static final class PendingFollowUp {
        final String key;
        final BotPersona bot;
        final int playerId;
        final String playerName;
        final int mapId;
        final long dueAt;

        PendingFollowUp(String key, BotPersona bot, int playerId, String playerName, int mapId, long dueAt) {
            this.key = key;
            this.bot = bot;
            this.playerId = playerId;
            this.playerName = playerName;
            this.mapId = mapId;
            this.dueAt = dueAt;
        }
    }

    private static final class RecentExchange {
        final long at;
        final String botName;
        final String playerName;
        final String message;
        final String reply;
        final long latencyMs;

        RecentExchange(long at, String botName, String playerName, String message, String reply, long latencyMs) {
            this.at = at;
            this.botName = botName == null ? "" : botName;
            this.playerName = playerName == null ? "" : playerName;
            this.message = message == null ? "" : message;
            this.reply = reply == null ? "" : reply;
            this.latencyMs = latencyMs;
        }
    }

    /** Instantane du bot et de son style au moment de la demande. */
    public static final class BotPersona {
        public final int id;
        public final String name;
        public final int breed;
        public final int sex;
        public final int level;
        public final int mapId;
        public final int cell;
        public final String subAreaName;
        public final String activity;
        public final List<String> nearbyBots;
        public final List<String> nearbyPlayers;
        public final String aiPrompt;
        public final String knowledgeText;
        public final List<String> phrases;
        public final List<String> roleLines;

        public BotPersona(int id, String name, int breed, int sex, int level, int mapId, int cell,
                          String subAreaName, String activity, List<String> nearbyBots,
                          List<String> nearbyPlayers, String aiPrompt, String knowledgeText,
                          List<String> phrases, List<String> roleLines) {
            this.id = id;
            this.name = name;
            this.breed = breed;
            this.sex = sex;
            this.level = level;
            this.mapId = mapId;
            this.cell = cell;
            this.subAreaName = subAreaName == null ? "" : subAreaName;
            this.activity = activity == null ? "" : activity;
            this.nearbyBots = nearbyBots == null ? Collections.emptyList() : new ArrayList<>(nearbyBots);
            this.nearbyPlayers = nearbyPlayers == null ? Collections.emptyList() : new ArrayList<>(nearbyPlayers);
            this.aiPrompt = aiPrompt == null ? "" : aiPrompt.trim();
            this.knowledgeText = knowledgeText == null ? "" : knowledgeText.trim();
            this.phrases = phrases == null ? Collections.emptyList() : new ArrayList<>(phrases);
            this.roleLines = roleLines == null ? Collections.emptyList() : new ArrayList<>(roleLines);
        }
    }
}
