package org.starloco.locos.bot;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.starloco.locos.kernel.Main;

import java.io.File;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Petite base de connaissances factuelle sur le serveur, lue depuis
 * server-settings/bot-knowledge.json (rechargement a chaud) et completee
 * par des donnees dynamiques du serveur (taux, marchands, etc.).
 */
public final class BotKnowledge {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final long RELOAD_CHECK_MS = 5000L;

    private static volatile List<Entry> entries = new ArrayList<>();
    private static volatile File file;
    private static volatile long lastModified = -1L;
    private static volatile long lastLength = -1L;
    private static volatile long nextCheckAt = 0L;

    private BotKnowledge() {
    }

    private static final class Entry {
        final String id;
        final String title;
        final String text;
        final List<String> keywords;

        Entry(String id, String title, String text, List<String> keywords) {
            this.id = id;
            this.title = title;
            this.text = text;
            this.keywords = keywords;
        }
    }

    private static File resolveFile() {
        String path = System.getenv().getOrDefault("BOT_KNOWLEDGE_PATH", "server-settings/bot-knowledge.json");
        return new File(path);
    }

    private static void ensureLoaded() {
        long now = System.currentTimeMillis();
        if (now < nextCheckAt) {
            return;
        }
        nextCheckAt = now + RELOAD_CHECK_MS;
        File f = file;
        if (f == null) {
            f = resolveFile();
            file = f;
        }
        if (!f.isFile()) {
            return;
        }
        long modified = f.lastModified();
        long length = f.length();
        if (modified == lastModified && length == lastLength && !entries.isEmpty()) {
            return;
        }
        lastModified = modified;
        lastLength = length;
        try {
            JsonNode root = MAPPER.readTree(f);
            JsonNode arr = root.path("entries");
            if (!arr.isArray()) {
                return;
            }
            List<Entry> loaded = new ArrayList<>();
            for (JsonNode node : arr) {
                String id = node.path("id").asText("");
                String title = node.path("title").asText("");
                String text = node.path("text").asText("");
                List<String> keywords = new ArrayList<>();
                for (JsonNode kw : node.path("keywords")) {
                    String value = normalize(kw.asText("")).replaceAll("[^a-z0-9]+", " ").trim();
                    if (!value.isEmpty()) {
                        keywords.add(value);
                    }
                }
                if (!text.isEmpty() && !keywords.isEmpty()) {
                    loaded.add(new Entry(id, title, text, keywords));
                }
            }
            entries = loaded;
            Main.logger.info("[BotChat] Base de connaissances chargee : {} entree(s) depuis {}", loaded.size(), f.getAbsolutePath());
        } catch (Exception e) {
            Main.logger.warn("[BotChat] Base de connaissances invalide ({}), rechargement ignore", f.getAbsolutePath());
        }
    }

    /** Retourne les fiches pertinentes pour le message du joueur (au plus maxEntries). */
    public static String lookup(String message, int maxEntries) {
        if (message == null || message.trim().isEmpty() || maxEntries <= 0) {
            return "";
        }
        ensureLoaded();
        List<Entry> current = entries;
        if (current.isEmpty()) {
            return "";
        }
        String normalized = " " + normalize(message).replaceAll("[^a-z0-9]+", " ").trim() + " ";
        List<ScoredEntry> scored = new ArrayList<>();
        for (Entry entry : current) {
            int score = 0;
            for (String keyword : entry.keywords) {
                if (keyword.length() >= 2 && normalized.contains(" " + keyword + " ")) {
                    score += keyword.length() >= 5 ? 3 : 2;
                }
            }
            if (score > 0) {
                scored.add(new ScoredEntry(entry, score));
            }
        }
        if (scored.isEmpty()) {
            return "";
        }
        scored.sort((a, b) -> Integer.compare(b.score, a.score));
        StringBuilder sb = new StringBuilder();
        int count = 0;
        for (ScoredEntry scoredEntry : scored) {
            if (count >= maxEntries) {
                break;
            }
            if (count > 0) {
                sb.append(' ');
            }
            Entry entry = scoredEntry.entry;
            if (!entry.title.isEmpty()) {
                sb.append(entry.title).append(" : ");
            }
            sb.append(entry.text);
            count++;
        }
        return sb.toString();
    }

    public static String normalize(String input) {
        if (input == null) {
            return "";
        }
        String decomposed = Normalizer.normalize(input, Normalizer.Form.NFD);
        return decomposed.replaceAll("\\p{M}+", "").toLowerCase(Locale.ROOT);
    }

    private static final class ScoredEntry {
        final Entry entry;
        final int score;

        ScoredEntry(Entry entry, int score) {
            this.entry = entry;
            this.score = score;
        }
    }
}
