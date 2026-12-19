package org.starloco.locos.fight;

import org.starloco.locos.client.other.Stats;
import org.starloco.locos.fight.spells.Spell;
import org.starloco.locos.kernel.Constant;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Combattant PNJ (bot) utilise pour les combats PVM d'Incarnam.
 * Il n'est lie a aucun Account/GameClient : il apparait comme un joueur
 * dans le combat (type 1, paquet GM standard) et joue automatiquement ses
 * tours (IA Blank = passe le tour). Le combat reste un vrai Fight.
 */
public class BotFighter extends Fighter {
    private final String name;
    private final int level;
    private final int classe;
    private final int sexe;
    private final int[] colors;
    private final int weaponAppearance;

    public BotFighter(int id, Fight fight, String name, int level, int classe, int sexe,
                      int[] colors, int weaponAppearance) {
        super(id, fight);
        this.name = name;
        this.level = Math.max(1, level);
        this.classe = Math.max(1, Math.min(12, classe));
        this.sexe = Math.max(0, Math.min(1, sexe));
        this.colors = colors != null && colors.length == 3 ? colors : new int[]{-1, -1, -1};
        this.weaponAppearance = weaponAppearance;
    }

    @Override
    public String getPacketsName() {
        return name;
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
        // Assez resistant pour ne pas mourir pendant le combat fictif.
        return 50000;
    }

    @Override
    protected Stats getBaseStats() {
        Map<Integer, Integer> stats = new HashMap<>();
        stats.put(Constant.STATS_ADD_PA, 6);
        stats.put(Constant.STATS_ADD_PM, 3);
        stats.put(Constant.STATS_ADD_INIT, 1000 + level);
        stats.put(Constant.STATS_ADD_PROS, 100);
        stats.put(Constant.STATS_ADD_SAGE, 0);
        stats.put(Constant.STATS_ADD_FORC, 0);
        stats.put(Constant.STATS_ADD_INTE, 0);
        stats.put(Constant.STATS_ADD_CHAN, 0);
        stats.put(Constant.STATS_ADD_AGIL, 0);
        stats.put(Constant.STATS_ADD_ADODGE, 0);
        stats.put(Constant.STATS_ADD_MDODGE, 0);
        stats.put(Constant.STATS_ADD_RP_NEU, 0);
        stats.put(Constant.STATS_ADD_RP_TER, 0);
        stats.put(Constant.STATS_ADD_RP_FEU, 0);
        stats.put(Constant.STATS_ADD_RP_EAU, 0);
        stats.put(Constant.STATS_ADD_RP_AIR, 0);
        return new Stats(stats);
    }

    @Override
    public int getDefaultGfx() {
        return classe * 10 + sexe;
    }

    @Override
    public int[] getColors() {
        return new int[]{colors[0], colors[1], colors[2]};
    }

    @Override
    public Optional<Spell.SortStats> spellRankForID(int id) {
        return Optional.empty();
    }

    @Override
    protected Stream<String> getGMPacketParts() {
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
}
