package org.starloco.locos.hdv;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.starloco.locos.game.world.World;
import org.starloco.locos.kernel.Constant;
import org.starloco.locos.kernel.Main;
import org.starloco.locos.object.GameObject;
import org.starloco.locos.object.ObjectTemplate;

import java.io.File;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Boutique automatique des HDV : remplit les hotels des ventes d'armes avec
 * un exemplaire de chaque arme au jet parfait et recalcule/actualise les prix.
 *
 * Configuration : server-settings/hdv-shop.json
 * (variable d'env HDV_SHOP_CONFIG_PATH).
 */
public final class HdvShop {
    private static final HdvShop INSTANCE = new HdvShop();

    public static HdvShop getInstance() {
        return INSTANCE;
    }

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final AtomicBoolean started = new AtomicBoolean(false);
    private final Object syncLock = new Object();
    private final Set<Integer> failedTemplates = new HashSet<>();

    private volatile File configFile;
    private volatile long configLastModified = -1L;
    private volatile long configLastLength = -1L;
    private volatile long nextRestockAt = 0L;
    private ScheduledExecutorService scheduler;

    // Configuration (valeurs par defaut surchargees par le fichier JSON)
    private volatile boolean enabled = true;
    private volatile List<Integer> configuredHdvMaps = new ArrayList<>();
    private volatile int sellerAccountId = 0;
    private volatile int restockIntervalSeconds = 60;
    private volatile boolean respectLvlMax = true;
    private volatile boolean cleanupObsoleteListings = true;
    private volatile boolean includeWeapons = true;
    private volatile boolean includeEquipment = true;
    private volatile boolean includeResources = true;
    private volatile boolean includeMetierItems = true;
    private volatile boolean infiniteStock = true;

    // Types d'equipements vendus en plus des armes (armes = Constant.isTypeWeapon).
    private static final int[] EQUIPMENT_TYPES = {
            Constant.ITEM_TYPE_AMULETTE,
            Constant.ITEM_TYPE_ANNEAU,
            Constant.ITEM_TYPE_CEINTURE,
            Constant.ITEM_TYPE_BOTTES,
            Constant.ITEM_TYPE_COIFFE,
            Constant.ITEM_TYPE_CAPE,
            Constant.ITEM_TYPE_DOFUS,
            Constant.ITEM_TYPE_SAC_DOS,
            Constant.ITEM_TYPE_BOUCLIER
    };

    // Types de ressources / matieres premieres (drops, metiers, cuisine, alchimie, forgemagie...).
    private static final int[] RESOURCE_TYPES = {
            15, // Ressource
            33, 34, 35, 36, 37, 38, 39, 40, 41, 42,
            46, 47, 48, 49, 50, 51, 52, 53, 54, 55, 56, 57, 58, 59,
            60, 61, 62, 63, 64, 65, 66, 68, 69, 70, 71,
            88, 95, 96, 98,
            103, 104, 105, 106, 107, 108, 109, 110, 111
    };

    // Categories propres aux HDV de metiers / speciaux (alchimiste, bricoleur,
    // bibliotheque, forgemagie, parchemins, fees, pierres d'ame vides, animaux...).
    // Les types dynamiques (certificats de familier/monture, fantomes, pierres d'ame
    // pleines) ne sont pas generes en stock car ils dependent d'un objet capture.
    private static final int[] METIER_TYPES = {
            12, 13, 14, 18, 25, 26, 28, 43, 44, 45,
            72, 73, 74, 75, 76, 78, 83, 84, 86, 87, 93, 112, 116
    };

    private volatile double priceBase = 50d;
    private volatile double levelExponent = 2.2d;
    private volatile double perfectJetMultiplier = 2d;
    private volatile int minPrice = 100;
    private volatile int maxPrice = 50_000_000;
    private volatile int roundTo = 100;

    // Grille specifique aux ressources (moins chere que l'equipement).
    private volatile double resourcePriceBase = 10d;
    private volatile double resourceLevelExponent = 1d;
    private volatile double resourcePriceMultiplier = 1d;
    private volatile int resourceMinPrice = 100;
    private volatile int resourceMaxPrice = 5_000_000;
    private volatile int resourceRoundTo = 100;

    // Grille par paliers (interpolation log-lineaire) + multiplicateurs.
    private volatile List<double[]> pricePoints = new ArrayList<>();
    private volatile List<double[]> resourcePricePoints = new ArrayList<>();
    private volatile Map<Integer, Double> typeMultipliers = new HashMap<>();
    private volatile Map<Integer, Double> resourceTypeMultipliers = new HashMap<>();
    private volatile Map<Integer, Double> utilityMultipliers = new HashMap<>();
    private volatile double maxUtilityMultiplier = 4d;
    private volatile double prixFloorMultiplier = 2d;

    // Grille des objets de metiers / speciaux (potions, parchemins, runes, fees, familiers...).
    private volatile List<double[]> metierPricePoints = new ArrayList<>();
    private volatile Map<Integer, Double> metierTypeMultipliers = new HashMap<>();
    private volatile int metierMinPrice = 100;
    private volatile int metierMaxPrice = 5_000_000;
    private volatile int metierRoundTo = 10;
    private volatile double metierPrixFloorMultiplier = 2d;

    // Prix figés issus de l'étude du marché historique (hdv-price-overrides.json).
    private volatile String priceOverridesFile = "hdv-price-overrides.json";
    private volatile Map<Integer, Integer> priceOverrides = new HashMap<>();
    private volatile File overridesFile;
    private volatile long overridesLastModified = -1L;
    private volatile long overridesLastLength = -1L;

    // Fichier sentinelle pour forcer la re-creation complete du stock (bouton dofus-poto / run.sh reseed-hdv).
    private volatile File reseedTriggerFile;
    private volatile String lastReseedToken;

    private HdvShop() {
    }

    public void ensureStarted() {
        if (!started.compareAndSet(false, true)) {
            return;
        }
        configFile = resolveConfigFile();
        loadConfig(true);
        reseedTriggerFile = resolveReseedFile();
        lastReseedToken = readReseedToken(reseedTriggerFile);
        try {
            syncShop(true);
        } catch (Exception e) {
            Main.logger.error("[HdvShop] Erreur lors du chargement initial de la boutique HDV", e);
        }
        nextRestockAt = System.currentTimeMillis() + restockIntervalSeconds * 1000L;

        scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "HdvShop");
            t.setDaemon(true);
            return t;
        });
        scheduler.scheduleWithFixedDelay(() -> {
            try {
                tick();
            } catch (Throwable t) {
                Main.logger.error("[HdvShop] Erreur dans la boucle de reapprovisionnement", t);
            }
        }, 1000, 1000, TimeUnit.MILLISECONDS);
    }

    private void tick() {
        boolean configChanged = reloadConfigIfChanged();
        boolean overridesChanged = reloadOverridesIfChanged();
        boolean reseedRequested = checkReseedTrigger();
        long now = System.currentTimeMillis();
        if (reseedRequested) {
            forceReseed();
            nextRestockAt = now + restockIntervalSeconds * 1000L;
        } else if (configChanged || overridesChanged || now >= nextRestockAt) {
            syncShop(configChanged || overridesChanged);
            nextRestockAt = now + restockIntervalSeconds * 1000L;
        }
    }

    private File resolveReseedFile() {
        String explicit = System.getenv("HDV_RESESEED_PATH");
        if (explicit != null && !explicit.trim().isEmpty()) {
            return new File(explicit.trim());
        }
        File base = configFile == null ? null : configFile.getParentFile();
        if (base == null) base = new File("server-settings");
        return new File(base, "hdv-reseed.json");
    }

    private static String readReseedToken(File file) {
        if (file == null || !file.isFile()) return null;
        try {
            JsonNode root = MAPPER.readTree(file);
            if (root == null || !root.isObject()) return null;
            JsonNode requestedAt = root.get("requestedAt");
            if (requestedAt == null || !requestedAt.isNumber()) return null;
            JsonNode nonce = root.get("nonce");
            return requestedAt.asLong() + ":" + (nonce == null ? "" : nonce.asText(""));
        } catch (Exception e) {
            return null;
        }
    }

    private boolean checkReseedTrigger() {
        File file = reseedTriggerFile;
        if (file == null) {
            file = resolveReseedFile();
            reseedTriggerFile = file;
        }
        String token = readReseedToken(file);
        if (token == null || token.equals(lastReseedToken)) {
            return false;
        }
        lastReseedToken = token;
        return true;
    }

    private void forceReseed() {
        synchronized (syncLock) {
            int removed = 0;
            for (BigStore store : new ArrayList<>(World.world.getHdvs())) {
                removed += removeAllShopListings(store, true);
            }
            failedTemplates.clear();
            Main.logger.warn("[HdvShop] Reinitialisation complete demandee : {} annonce(s) retiree(s), recreation du stock...", removed);
        }
        syncShop(true);
    }

    private static File resolveConfigFile() {
        String path = System.getenv().getOrDefault("HDV_SHOP_CONFIG_PATH", "server-settings/hdv-shop.json");
        return new File(path);
    }

    // ------------------------------------------------------------------
    // Configuration
    // ------------------------------------------------------------------

    private void loadConfig(boolean initial) {
        File file = configFile;
        if (file == null) {
            file = resolveConfigFile();
            configFile = file;
        }
        if (file == null || !file.isFile()) {
            if (initial) {
                Main.logger.info("[HdvShop] Configuration absente ({}), utilisation des valeurs par defaut", file);
            }
            return;
        }
        try {
            JsonNode root = MAPPER.readTree(file);
            applyConfig(root);
            loadPriceOverrides(true);
            configLastModified = file.lastModified();
            configLastLength = file.length();
            Main.logger.info("[HdvShop] Configuration chargee depuis {}", file.getAbsolutePath());
        } catch (Exception e) {
            Main.logger.error("[HdvShop] Configuration invalide, valeurs par defaut conservees : " + e.getMessage());
            configLastModified = file.lastModified();
            configLastLength = file.length();
        }
    }

    private boolean reloadConfigIfChanged() {
        File file = configFile;
        if (file == null) {
            file = resolveConfigFile();
            configFile = file;
        }
        if (file == null || !file.isFile()) {
            long mod = file == null ? -1L : file.lastModified();
            if (mod != configLastModified) {
                configLastModified = mod;
                configLastLength = -1L;
            }
            return false;
        }
        long modified = file.lastModified();
        long length = file.length();
        if (modified == configLastModified && length == configLastLength) {
            return false;
        }
        configLastModified = modified;
        configLastLength = length;
        try {
            JsonNode root = MAPPER.readTree(file);
            applyConfig(root);
            loadPriceOverrides(false);
            failedTemplates.clear();
            Main.logger.warn("[HdvShop] Configuration rechargee depuis {}", file.getAbsolutePath());
            return true;
        } catch (Exception e) {
            Main.logger.error("[HdvShop] Fichier JSON invalide, rechargement ignore : " + e.getMessage());
            return false;
        }
    }

    private void applyConfig(JsonNode root) {
        if (root == null || !root.isObject()) {
            return;
        }
        enabled = boolValue(root, "enabled", enabled);
        sellerAccountId = intValue(root, "sellerAccountId", sellerAccountId, -1, 2_000_000_000);
        restockIntervalSeconds = intValue(root, "restockIntervalSeconds", restockIntervalSeconds, 5, 86400);
        respectLvlMax = boolValue(root, "respectLvlMax", respectLvlMax);
        cleanupObsoleteListings = boolValue(root, "cleanupObsoleteListings", cleanupObsoleteListings);
        includeWeapons = boolValue(root, "includeWeapons", includeWeapons);
        includeEquipment = boolValue(root, "includeEquipment", includeEquipment);
        includeResources = boolValue(root, "includeResources", includeResources);
        includeMetierItems = boolValue(root, "includeMetierItems", includeMetierItems);
        infiniteStock = boolValue(root, "infiniteStock", infiniteStock);

        JsonNode overridesName = root.get("priceOverridesFile");
        if (overridesName != null && overridesName.isTextual() && !overridesName.asText().trim().isEmpty()) {
            priceOverridesFile = overridesName.asText().trim();
        }

        JsonNode maps = root.get("hdvMaps");
        if (maps != null && maps.isArray()) {
            List<Integer> list = new ArrayList<>();
            for (JsonNode node : maps) {
                if (node.isInt() || node.isTextual()) {
                    try {
                        list.add(node.isInt() ? node.asInt() : Integer.parseInt(node.asText().trim()));
                    } catch (Exception ignored) {
                    }
                }
            }
            configuredHdvMaps = list;
        }

        JsonNode pricing = root.path("pricing");
        if (pricing.isObject()) {
            priceBase = doubleValue(pricing, "base", priceBase, 0d, 100_000_000d);
            levelExponent = doubleValue(pricing, "levelExponent", levelExponent, 0d, 10d);
            perfectJetMultiplier = doubleValue(pricing, "perfectJetMultiplier", perfectJetMultiplier, 0d, 100_000d);
            minPrice = intValue(pricing, "minPrice", minPrice, 1, 2_000_000_000);
            maxPrice = intValue(pricing, "maxPrice", maxPrice, 1, 2_000_000_000);
            roundTo = intValue(pricing, "roundTo", roundTo, 1, 1_000_000);
            if (maxPrice < minPrice) {
                maxPrice = minPrice;
            }
            pricePoints = parsePoints(pricing.get("points"));
            typeMultipliers = parseNumberMap(pricing.get("typeMultipliers"));
            utilityMultipliers = parseNumberMap(pricing.get("utilityMultipliers"));
            maxUtilityMultiplier = doubleValue(pricing, "maxUtilityMultiplier", maxUtilityMultiplier, 1d, 1000d);
            prixFloorMultiplier = doubleValue(pricing, "prixFloorMultiplier", prixFloorMultiplier, 0d, 1000d);

            JsonNode resources = pricing.path("resources");
            if (resources.isObject()) {
                resourcePriceBase = doubleValue(resources, "base", resourcePriceBase, 0d, 100_000_000d);
                resourceLevelExponent = doubleValue(resources, "levelExponent", resourceLevelExponent, 0d, 10d);
                resourcePriceMultiplier = doubleValue(resources, "multiplier", resourcePriceMultiplier, 0d, 100_000d);
                resourceMinPrice = intValue(resources, "minPrice", resourceMinPrice, 1, 2_000_000_000);
                resourceMaxPrice = intValue(resources, "maxPrice", resourceMaxPrice, 1, 2_000_000_000);
                resourceRoundTo = intValue(resources, "roundTo", resourceRoundTo, 1, 1_000_000);
                if (resourceMaxPrice < resourceMinPrice) {
                    resourceMaxPrice = resourceMinPrice;
                }
                resourcePricePoints = parsePoints(resources.get("points"));
                resourceTypeMultipliers = parseNumberMap(resources.get("typeMultipliers"));
            }

            JsonNode metier = pricing.path("metier");
            if (metier.isObject()) {
                metierMinPrice = intValue(metier, "minPrice", metierMinPrice, 1, 2_000_000_000);
                metierMaxPrice = intValue(metier, "maxPrice", metierMaxPrice, 1, 2_000_000_000);
                metierRoundTo = intValue(metier, "roundTo", metierRoundTo, 1, 1_000_000);
                metierPrixFloorMultiplier = doubleValue(metier, "prixFloorMultiplier", metierPrixFloorMultiplier, 0d, 1000d);
                if (metierMaxPrice < metierMinPrice) {
                    metierMaxPrice = metierMinPrice;
                }
                metierPricePoints = parsePoints(metier.get("points"));
                metierTypeMultipliers = parseNumberMap(metier.get("typeMultipliers"));
            }
        }
    }

    private static List<double[]> parsePoints(JsonNode node) {
        List<double[]> list = new ArrayList<>();
        if (node == null || !node.isArray()) return list;
        for (JsonNode item : node) {
            if (!item.isObject()) continue;
            JsonNode lvl = item.get("level");
            JsonNode price = item.get("price");
            if (lvl == null || price == null) continue;
            try {
                double l = lvl.isNumber() ? lvl.asDouble() : Double.parseDouble(lvl.asText().trim());
                double p = price.isNumber() ? price.asDouble() : Double.parseDouble(price.asText().trim());
                if (l > 0 && p > 0) list.add(new double[]{l, p});
            } catch (Exception ignored) {
            }
        }
        list.sort(Comparator.comparingDouble(p -> p[0]));
        return list;
    }

    private static Map<Integer, Double> parseNumberMap(JsonNode node) {
        Map<Integer, Double> map = new HashMap<>();
        if (node == null || !node.isObject()) return map;
        java.util.Iterator<Map.Entry<String, JsonNode>> it = node.fields();
        while (it.hasNext()) {
            Map.Entry<String, JsonNode> entry = it.next();
            try {
                int key = Integer.parseInt(entry.getKey().trim());
                JsonNode v = entry.getValue();
                double value = v.isNumber() ? v.asDouble() : Double.parseDouble(v.asText().trim());
                if (Double.isFinite(value) && value > 0) map.put(key, value);
            } catch (Exception ignored) {
            }
        }
        return map;
    }

    private File resolveOverridesFile() {
        File file = new File(priceOverridesFile);
        if (!file.isAbsolute()) {
            File base = configFile == null ? null : configFile.getParentFile();
            if (base != null) file = new File(base, priceOverridesFile);
        }
        return file;
    }

    private void loadPriceOverrides(boolean initial) {
        File file = resolveOverridesFile();
        overridesFile = file;
        if (file == null || !file.isFile()) {
            priceOverrides = new HashMap<>();
            overridesLastModified = -1L;
            overridesLastLength = -1L;
            if (initial) {
                Main.logger.info("[HdvShop] Pas de fichier de prix figes ({})", file);
            }
            return;
        }
        try {
            JsonNode root = MAPPER.readTree(file);
            Map<Integer, Integer> map = new HashMap<>();
            if (root != null && root.isObject()) {
                java.util.Iterator<Map.Entry<String, JsonNode>> it = root.fields();
                while (it.hasNext()) {
                    Map.Entry<String, JsonNode> entry = it.next();
                    try {
                        int id = Integer.parseInt(entry.getKey().trim());
                        JsonNode v = entry.getValue();
                        int price = v.isNumber() ? v.asInt() : Integer.parseInt(v.asText().trim());
                        if (price > 0) map.put(id, price);
                    } catch (Exception ignored) {
                    }
                }
            }
            priceOverrides = map;
            overridesLastModified = file.lastModified();
            overridesLastLength = file.length();
            Main.logger.info("[HdvShop] {} prix figes charges depuis {}", map.size(), file.getAbsolutePath());
        } catch (Exception e) {
            Main.logger.error("[HdvShop] Fichier de prix figes invalide : " + e.getMessage());
            overridesLastModified = file.lastModified();
            overridesLastLength = file.length();
        }
    }

    private boolean reloadOverridesIfChanged() {
        File file = resolveOverridesFile();
        if (file == null) return false;
        long modified = file.isFile() ? file.lastModified() : -1L;
        long length = file.isFile() ? file.length() : -1L;
        if (file.equals(overridesFile) && modified == overridesLastModified && length == overridesLastLength) {
            return false;
        }
        if (!file.isFile() && (overridesFile == null || !overridesFile.isFile())) {
            overridesFile = file;
            overridesLastModified = modified;
            overridesLastLength = length;
            return false;
        }
        loadPriceOverrides(false);
        failedTemplates.clear();
        Main.logger.warn("[HdvShop] Prix figes recharges depuis {}", file.getAbsolutePath());
        return true;
    }

    private static boolean boolValue(JsonNode node, String key, boolean fallback) {
        JsonNode value = node.get(key);
        return value != null && value.isBoolean() ? value.asBoolean() : fallback;
    }

    private static int intValue(JsonNode node, String key, int fallback, int min, int max) {
        JsonNode value = node.get(key);
        if (value == null) return fallback;
        double raw;
        try {
            raw = value.isNumber() ? value.asDouble() : Double.parseDouble(value.asText().trim());
        } catch (Exception e) {
            return fallback;
        }
        if (Double.isNaN(raw) || raw < min || raw > max) return fallback;
        return (int) raw;
    }

    private static double doubleValue(JsonNode node, String key, double fallback, double min, double max) {
        JsonNode value = node.get(key);
        if (value == null) return fallback;
        double raw;
        try {
            raw = value.isNumber() ? value.asDouble() : Double.parseDouble(value.asText().trim());
        } catch (Exception e) {
            return fallback;
        }
        if (Double.isNaN(raw) || raw < min || raw > max) return fallback;
        return raw;
    }

    // ------------------------------------------------------------------
    // Boutique
    // ------------------------------------------------------------------

    private boolean isResourceType(int type) {
        if (type <= 0 || !includeResources) return false;
        for (int t : RESOURCE_TYPES) {
            if (t == type) return true;
        }
        return false;
    }

    private boolean isMetierType(int type) {
        if (type <= 0 || !includeMetierItems) return false;
        for (int t : METIER_TYPES) {
            if (t == type) return true;
        }
        return false;
    }

    private boolean isShopType(int type) {
        if (type <= 0) return false;
        if (includeWeapons && Constant.isTypeWeapon(type)) return true;
        if (includeEquipment) {
            for (int t : EQUIPMENT_TYPES) {
                if (t == type) return true;
            }
        }
        if (includeMetierItems) {
            for (int t : METIER_TYPES) {
                if (t == type) return true;
            }
        }
        return isResourceType(type);
    }

    private List<BigStore> resolveTargetStores() {
        List<BigStore> result = new ArrayList<>();
        Set<Integer> seen = new LinkedHashSet<>();

        if (!configuredHdvMaps.isEmpty()) {
            for (Integer mapId : configuredHdvMaps) {
                if (mapId == null) continue;
                BigStore store = World.world.getHdv(mapId);
                if (store == null) {
                    Main.logger.warn("[HdvShop] HDV introuvable pour la carte {}", mapId);
                    continue;
                }
                if (seen.add(store.getHdvId())) {
                    result.add(store);
                }
            }
            return result;
        }

        // Mode automatique : tous les HDV accessibles ayant au moins une categorie d'arme.
        List<BigStore> stores = new ArrayList<>(World.world.getHdvs());
        stores.sort(Comparator.comparingInt(BigStore::getHdvId));
        for (BigStore store : stores) {
            // Les HDV rediriges (ex. Brakmar -> Bonta) ne sont pas accessibles directement.
            if (World.world.changeHdv(store.getHdvId()) != store.getHdvId()) continue;
            boolean shopCategory = false;
            for (int type : store.getCategories()) {
                if (isShopType(type)) {
                    shopCategory = true;
                    break;
                }
            }
            if (!shopCategory) continue;
            if (seen.add(store.getHdvId())) {
                result.add(store);
            }
        }
        return result;
    }

    private static double interpolate(List<double[]> points, int level) {
        if (points == null || points.isEmpty()) return Double.NaN;
        double l = Math.max(1, level);
        double[] first = points.get(0);
        if (l <= first[0]) return first[1];
        for (int i = 1; i < points.size(); i++) {
            double[] a = points.get(i - 1);
            double[] b = points.get(i);
            if (l <= b[0]) {
                double t = (Math.log(l) - Math.log(a[0])) / (Math.log(b[0]) - Math.log(a[0]));
                return a[1] * Math.pow(b[1] / a[1], t);
            }
        }
        return points.get(points.size() - 1)[1];
    }

    private static int clampRound(double raw, int min, int max, int rounding) {
        if (!Double.isFinite(raw)) raw = max;
        long rounded = Math.round(raw / rounding) * (long) rounding;
        long clamped = Math.max(min, Math.min(max, rounded));
        return (int) clamped;
    }

    private double utilityMultiplier(ObjectTemplate template) {
        if (utilityMultipliers.isEmpty()) return 1d;
        String str = template.getStrTemplate();
        if (str == null || str.isEmpty()) return 1d;
        Set<Integer> effectIds = new HashSet<>();
        for (String part : str.split(",")) {
            if (part == null || part.trim().isEmpty()) continue;
            String[] split = part.split("#");
            try {
                effectIds.add(Integer.parseInt(split[0], 16));
            } catch (Exception ignored) {
            }
        }
        double mult = 1d;
        for (Map.Entry<Integer, Double> entry : utilityMultipliers.entrySet()) {
            if (effectIds.contains(entry.getKey())) {
                mult *= entry.getValue();
            }
        }
        return Math.max(1d, Math.min(Math.max(1d, maxUtilityMultiplier), mult));
    }

    /**
     * Prix HDV (ou prix fige) d'un objet, utilise aussi par les bots marchands.
     */
    public int priceFor(ObjectTemplate template) {
        if (template == null) return 0;
        return computePrice(template);
    }

    private int computePrice(ObjectTemplate template) {
        Integer override = priceOverrides.get(template.getId());
        if (override != null && override > 0) {
            return override;
        }
        int level = Math.max(1, template.getLevel());
        boolean resource = isResourceType(template.getType());
        boolean metier = !resource && isMetierType(template.getType());

        if (resource || metier) {
            List<double[]> points = metier ? metierPricePoints : resourcePricePoints;
            Map<Integer, Double> multipliers = metier ? metierTypeMultipliers : resourceTypeMultipliers;
            int min = metier ? metierMinPrice : resourceMinPrice;
            int max = metier ? metierMaxPrice : resourceMaxPrice;
            int rounding = metier ? metierRoundTo : resourceRoundTo;
            double raw = interpolate(points, level);
            if (Double.isNaN(raw)) {
                raw = resourcePriceBase * Math.pow(level, resourceLevelExponent) * resourcePriceMultiplier;
            }
            raw *= multipliers.getOrDefault(template.getType(), 1d);
            if (metier && metierPrixFloorMultiplier > 0d && template.getPrice() > 0) {
                raw = Math.max(raw, template.getPrice() * metierPrixFloorMultiplier);
            }
            return clampRound(raw, min, max, rounding);
        }

        double raw = interpolate(pricePoints, level);
        if (Double.isNaN(raw)) {
            raw = priceBase * Math.pow(level, levelExponent) * perfectJetMultiplier;
        }
        raw *= typeMultipliers.getOrDefault(template.getType(), 1d);
        raw *= utilityMultiplier(template);
        if (prixFloorMultiplier > 0d && template.getPrice() > 0) {
            raw = Math.max(raw, template.getPrice() * prixFloorMultiplier);
        }
        return clampRound(raw, minPrice, maxPrice, roundTo);
    }

    private boolean storeAccepts(BigStore store, ObjectTemplate template) {
        if (!store.hasCategory(template.getType())) return false;
        return !respectLvlMax || template.getLevel() <= store.getLvlMax();
    }

    private void syncShop(boolean logAlways) {
        synchronized (syncLock) {
            List<BigStore> allStores = new ArrayList<>(World.world.getHdvs());
            List<BigStore> targetStores = enabled ? resolveTargetStores() : new ArrayList<>();
            Set<Integer> targetIds = new HashSet<>();
            for (BigStore store : targetStores) targetIds.add(store.getHdvId());

            int removed = 0;
            int added = 0;
            int updated = 0;
            int failed = 0;

            if (!enabled || (cleanupObsoleteListings && sellerAccountId == 0)) {
                for (BigStore store : allStores) {
                    if (!targetIds.contains(store.getHdvId())) {
                        removed += removeAllShopListings(store);
                    }
                }
            }
            if (!enabled) {
                for (BigStore store : targetStores) {
                    removed += removeAllShopListings(store);
                }
                if (removed > 0 || logAlways) {
                    Main.logger.info("[HdvShop] Boutique desactivee : {} annonce(s) retiree(s)", removed);
                }
                return;
            }
            if (targetStores.isEmpty()) {
                Main.logger.warn("[HdvShop] Aucun HDV cible trouve");
                return;
            }

            // Inventaire actuel de la boutique par HDV.
            Map<Integer, Map<Integer, BigStoreListing>> existingByStore = new HashMap<>();
            for (BigStore store : targetStores) {
                List<BigStoreListing> owned = store.getListingsByOwner(sellerAccountId);
                if (cleanupObsoleteListings) {
                    // Nettoyage des annonces de la boutique devenues inutiles / doublons.
                    Map<Integer, List<BigStoreListing>> byTemplate = new HashMap<>();
                    for (BigStoreListing listing : owned) {
                        GameObject obj = listing.getGameObject();
                        ObjectTemplate template = obj == null ? null : obj.getTemplate();
                        if (template == null || !isShopType(template.getType()) || !storeAccepts(store, template)) {
                            if (store.removeShopListing(listing)) {
                                removed++;
                            }
                            continue;
                        }
                        byTemplate.computeIfAbsent(template.getId(), k -> new ArrayList<>()).add(listing);
                    }
                    List<BigStoreListing> kept = new ArrayList<>();
                    for (List<BigStoreListing> list : byTemplate.values()) {
                        list.sort(Comparator.comparingInt(BigStoreListing::getId));
                        kept.add(list.get(0));
                        for (int i = 1; i < list.size(); i++) {
                            if (store.removeShopListing(list.get(i))) {
                                removed++;
                            }
                        }
                    }
                    owned = kept;
                }
                Map<Integer, BigStoreListing> byTemplate = new HashMap<>();
                for (BigStoreListing listing : owned) {
                    GameObject obj = listing.getGameObject();
                    ObjectTemplate template = obj == null ? null : obj.getTemplate();
                    if (template != null && isShopType(template.getType()) && storeAccepts(store, template)) {
                        listing.setInfinite(infiniteStock);
                        byTemplate.putIfAbsent(template.getId(), listing);
                    }
                }
                existingByStore.put(store.getHdvId(), byTemplate);
            }

            for (ObjectTemplate template : World.world.getObjTemplates()) {
                if (!isShopType(template.getType())) continue;
                if (failedTemplates.contains(template.getId())) continue;

                List<BigStore> neededStores = new ArrayList<>();
                for (BigStore store : targetStores) {
                    if (storeAccepts(store, template)) neededStores.add(store);
                }
                if (neededStores.isEmpty()) continue;

                int price = computePrice(template);
                boolean creationAttempted = false;
                try {
                    for (BigStore store : neededStores) {
                        Map<Integer, BigStoreListing> existing = existingByStore.get(store.getHdvId());
                        BigStoreListing listing = existing.get(template.getId());
                        if (listing != null) {
                            if (listing.getPrice() != price && store.updateListingPrice(listing, price)) {
                                updated++;
                            }
                            continue;
                        }
                        creationAttempted = true;
                        GameObject obj = template.createNewItem(1, true);
                        if (obj == null) {
                            failed++;
                            continue;
                        }
                        World.world.addGameObject(obj);
                        BigStoreListing toAdd = new BigStoreListing(price, (byte) 0, sellerAccountId, obj);
                        toAdd.setInfinite(infiniteStock);
                        if (!store.addEntry(toAdd)) {
                            World.world.removeGameObject(obj.getGuid());
                            failed++;
                            continue;
                        }
                        existing.put(template.getId(), toAdd);
                        added++;
                    }
                } catch (Exception e) {
                    if (creationAttempted) {
                        failedTemplates.add(template.getId());
                        failed++;
                        Main.logger.warn("[HdvShop] Objet ignore #" + template.getId() + " (" + template.getName() + ") : " + e.getMessage());
                    } else {
                        Main.logger.error("[HdvShop] Erreur sur l'objet #" + template.getId(), e);
                    }
                }
            }

            if (logAlways || added > 0 || updated > 0 || removed > 0 || failed > 0) {
                Main.logger.info(String.format("[HdvShop] %d HDV cible(s) - %d annonce(s) ajoutee(s), %d prix actualise(s), %d retiree(s), %d echec(s)",
                        targetStores.size(), added, updated, removed, failed));
            }
        }
    }

    private int removeAllShopListings(BigStore store) {
        return removeAllShopListings(store, false);
    }

    private int removeAllShopListings(BigStore store, boolean force) {
        if (!force && !cleanupObsoleteListings && sellerAccountId != 0) return 0;
        int removed = 0;
        List<BigStoreListing> owned = store.getListingsByOwner(sellerAccountId);
        for (BigStoreListing listing : owned) {
            if (store.removeShopListing(listing)) {
                removed++;
            }
        }
        return removed;
    }
}
