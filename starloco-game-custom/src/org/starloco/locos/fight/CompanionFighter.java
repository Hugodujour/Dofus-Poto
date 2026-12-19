package org.starloco.locos.fight;

import org.starloco.locos.client.Player;
import org.starloco.locos.client.other.Stats;
import org.starloco.locos.fight.spells.Spell;
import org.starloco.locos.game.world.World;
import org.starloco.locos.kernel.Constant;
import org.starloco.locos.object.ObjectSet;
import org.starloco.locos.object.ObjectTemplate;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Combattant PNJ allie invoque par la commande /compagnon.
 *
 * Herite de BotFighter (acteur joueur sans compte ni GameClient) mais possede
 * de vraies statistiques calculees a partir du niveau du joueur et du stuff
 * Eniripsa Feu du guide Gamosaurus (paliers 20/43/60/92/135/158/199, jet
 * parfait + bonus de panoplie), ainsi que les sorts Eniripsa de son niveau.
 */
public class CompanionFighter extends BotFighter {
    /** Paliers du stuff Eniripsa Feu (niveau de reference, puis IDs des objets). */
    private static final int[][] FIRE_SET_TIERS = {
            {20, 2411, 2414, 2425, 2419, 1087, 2428, 2422, 2416},
            {43, 2409, 2412, 323, 2418, 6945, 2427, 2421, 2415, 2074},
            {60, 6991, 6994, 159, 2469, 7116, 6498, 7216, 204, 7870},
            {92, 8330, 1695, 9153, 2469, 9126, 1669, 9162, 6439, 7870},
            {135, 7141, 1695, 7003, 2469, 6998, 1669, 8291, 7188, 7870},
            {158, 8474, 8280, 8272, 8470, 2469, 8473, 8471, 7103, 7870},
            {199, 8474, 8876, 9464, 8877, 8991, 8856, 8861, 9135, 7870}
    };
    private static final int[] TIER_WEAPONS = {2416, 2415, 204, 6439, 7188, 7103, 9135};

    /** Sorts Eniripsa (id, niveau d'apprentissage). */
    private static final int[][] ENIRIPSA_SPELLS = {
            {350, 1},   // Flamiche
            {125, 1},   // Mot Interdit
            {128, 1},   // Mot de Frayeur
            {121, 1},   // Mot Curatif
            {124, 3},   // Mot Soignant
            {122, 6},   // Mot Blessant
            {126, 9},   // Mot Stimulant
            {127, 13},  // Mot de Prevention
            {123, 17},  // Mot Drainant
            {130, 21},  // Mot Revitalisant
            {131, 26},  // Mot de Regeneration
            {132, 31},  // Mot d'Epine
            {133, 36},  // Mot de Jouvence
            {134, 42},  // Mot Vampirique
            {135, 48},  // Mot de Sacrifice
            {129, 54},  // Mot d'Amitie
            {136, 60},  // Mot d'Immobilisation
            {137, 70},  // Mot d'Envol
            {138, 80},  // Mot de Silence
            {139, 90},  // Mot d'Altruisme
            {140, 100}  // Mot de Reconstitution
    };

    private final Player owner;
    private final int level;
    private final int classe;
    private final int sexe;
    private final int weaponAppearance;
    private final String displayName;
    private final Stats baseStats;
    private final Map<Integer, Spell.SortStats> spells = new HashMap<>();
    private int previousCellId = 0;

    public CompanionFighter(int id, Fight fight, Player owner, int classe, int level) {
        super(id, fight, "Compagnon", level, classe, 0, new int[]{-1, -1, -1}, 0);
        this.owner = owner;
        this.level = Math.max(1, Math.min(200, level));
        this.classe = Math.max(1, Math.min(12, classe));
        this.sexe = owner != null ? owner.getSexe() : 0;
        String ownerName = owner != null && owner.getName() != null ? owner.getName() : "Joueur";
        String name = "Eni " + ownerName;
        this.displayName = name.length() > 24 ? name.substring(0, 24) : name;
        this.weaponAppearance = resolveWeaponAppearance(this.level, this.classe);
        this.baseStats = buildBaseStats(this.level);
        buildSpells(this.level);
    }

    public Player getOwner() {
        return owner;
    }

    public int getPreviousCellId() {
        return previousCellId;
    }

    public void setPreviousCellId(int previousCellId) {
        this.previousCellId = previousCellId;
    }

    public Map<Integer, Spell.SortStats> getCompanionSpells() {
        return spells;
    }

    @Override
    public String getPacketsName() {
        return displayName;
    }

    @Override
    public int getType() {
        return 1;
    }

    @Override
    public int getLvl() {
        return level;
    }

    @Override
    public int baseMaxPdv() {
        return (level - 1) * 5 + 50 + baseStats.getEffect(Constant.STATS_ADD_VITA);
    }

    @Override
    protected Stats getBaseStats() {
        return new Stats(new HashMap<>(baseStats.getEffects()));
    }

    @Override
    public int getDefaultGfx() {
        return classe * 10 + sexe;
    }

    @Override
    public int[] getColors() {
        if (owner != null) {
            int[] colors = owner.getColors();
            if (colors != null && colors.length == 3) {
                return new int[]{colors[0], colors[1], colors[2]};
            }
        }
        return new int[]{-1, -1, -1};
    }

    @Override
    public Optional<Spell.SortStats> spellRankForID(int id) {
        return Optional.ofNullable(spells.get(id));
    }

    @Override
    protected Stream<String> getGMPacketParts() {
        int[] colors = getColors();
        String stuff;
        if (weaponAppearance > 0) {
            stuff = Integer.toHexString(weaponAppearance) + ",,,,";
        } else {
            stuff = ",,,,";
        }
        return Stream.of(
                String.valueOf(classe),
                (classe * 10 + sexe) + "^100",
                String.valueOf(sexe),
                String.valueOf(level),
                "0,0,0," + (level + getId()),
                colors[0] == -1 ? "-1" : Integer.toHexString(colors[0]),
                colors[1] == -1 ? "-1" : Integer.toHexString(colors[1]),
                colors[2] == -1 ? "-1" : Integer.toHexString(colors[2]),
                stuff,
                String.valueOf(getPdv()),
                String.valueOf(getTotalStats().getEffect(Constant.STATS_ADD_PA)),
                String.valueOf(getTotalStats().getEffect(Constant.STATS_ADD_PM)),
                String.valueOf(getTotalStats().getEffect(Constant.STATS_ADD_RP_NEU)),
                String.valueOf(getTotalStats().getEffect(Constant.STATS_ADD_RP_TER)),
                String.valueOf(getTotalStats().getEffect(Constant.STATS_ADD_RP_FEU)),
                String.valueOf(getTotalStats().getEffect(Constant.STATS_ADD_RP_EAU)),
                String.valueOf(getTotalStats().getEffect(Constant.STATS_ADD_RP_AIR)),
                String.valueOf(getTotalStats().getEffect(Constant.STATS_ADD_ADODGE)),
                String.valueOf(getTotalStats().getEffect(Constant.STATS_ADD_MDODGE))
        );
    }

    @Override
    boolean canLoot() {
        return false;
    }

    @Override
    public boolean aiControlled() {
        return true;
    }

    // ------------------------------------------------------------------
    // Calcul des statistiques (niveau + points + stuff Eniripsa Feu)
    // ------------------------------------------------------------------

    /** Apparence d'arme (id de template) pour un compagnon de cette classe/niveau (0 si aucune). */
    public static int weaponAppearanceFor(int classe, int lvl) {
        if (classe != Constant.CLASS_ENIRIPSA) {
            return 0;
        }
        int tier = resolveTierIndex(lvl);
        int weaponId = TIER_WEAPONS[tier];
        ObjectTemplate template = World.world.getObjTemplate(weaponId);
        if (template == null || template.getLevel() > lvl) {
            return 0;
        }
        return weaponId;
    }

    private int resolveWeaponAppearance(int lvl, int breed) {
        return weaponAppearanceFor(breed, lvl);
    }

    private static int resolveTierIndex(int lvl) {
        int index = 0;
        for (int i = 0; i < FIRE_SET_TIERS.length; i++) {
            if (lvl >= FIRE_SET_TIERS[i][0]) {
                index = i;
            }
        }
        return index;
    }

    private Stats buildBaseStats(int lvl) {
        Map<Integer, Integer> stats = new HashMap<>();
        // Memes bases que les personnages joueurs (cf. Stats#Stats(boolean, Player)).
        stats.put(Constant.STATS_ADD_PA, lvl < 100 ? 6 : 7);
        stats.put(Constant.STATS_ADD_PM, 3);
        stats.put(Constant.STATS_ADD_PROS, 100);
        stats.put(Constant.STATS_ADD_PODS, 1000);
        stats.put(Constant.STATS_SUMMON_COUNT, 1);
        stats.put(Constant.STATS_ADD_INIT, 1);

        // Points de caracteristique : priorite Intelligence jusqu'a 300 (voie Feu), le reste en Vitalite.
        int remaining = Math.max(0, (lvl - 1) * 5);
        int intelligence = 0;
        while (remaining > 0 && intelligence < 300) {
            int cost = intelligence < 100 ? 1 : intelligence < 200 ? 2 : 3;
            if (remaining < cost) {
                break;
            }
            remaining -= cost;
            intelligence++;
        }
        if (intelligence > 0) {
            stats.put(Constant.STATS_ADD_INTE, intelligence);
        }
        if (remaining > 0) {
            stats.put(Constant.STATS_ADD_VITA, remaining);
        }

        if (classe == Constant.CLASS_ENIRIPSA) {
            Stats gear = computeFireGearStats(lvl);
            if (gear != null) {
                for (Map.Entry<Integer, Integer> entry : gear.getEffects().entrySet()) {
                    if (entry.getKey() == null || entry.getValue() == null) {
                        continue;
                    }
                    stats.merge(entry.getKey(), entry.getValue(), Integer::sum);
                }
            }
        }
        return new Stats(stats);
    }

    private static Stats computeFireGearStats(int lvl) {
        int tier = resolveTierIndex(lvl);
        int[] tierItems = FIRE_SET_TIERS[tier];
        Stats gear = new Stats(false, null);
        Map<Integer, Integer> panoCounts = new HashMap<>();
        List<Integer> includedIds = new ArrayList<>();
        for (int i = 1; i < tierItems.length; i++) {
            int itemId = tierItems[i];
            ObjectTemplate template = World.world.getObjTemplate(itemId);
            if (template == null || template.getLevel() > lvl) {
                continue;
            }
            Stats itemStats = template.generateNewStatsFromTemplate(template.getStrTemplate(), true);
            if (itemStats != null) {
                gear = Stats.cumulStat(gear, itemStats);
            }
            includedIds.add(itemId);
            int panoId = template.getPanoId();
            if (panoId > 0) {
                panoCounts.merge(panoId, 1, Integer::sum);
            }
        }
        for (Map.Entry<Integer, Integer> entry : panoCounts.entrySet()) {
            ObjectSet set = World.world.getItemSet(entry.getKey());
            if (set != null) {
                gear = Stats.cumulStat(gear, set.getBonusStatByItemNumb(entry.getValue()));
            }
        }
        return gear;
    }

    private void buildSpells(int lvl) {
        for (int[] entry : ENIRIPSA_SPELLS) {
            int spellId = entry[0];
            int unlock = entry[1];
            if (lvl < unlock) {
                continue;
            }
            int rank = 1 + (lvl - unlock) * 5 / 99;
            rank = Math.max(1, Math.min(6, rank));
            Spell spell = World.world.getSort(spellId);
            if (spell == null) {
                continue;
            }
            Spell.SortStats stats = spell.getStatsByLevel(rank);
            if (stats == null) {
                stats = spell.getStatsByLevel(1);
            }
            if (stats != null) {
                spells.put(spellId, stats);
            }
        }
    }
}
