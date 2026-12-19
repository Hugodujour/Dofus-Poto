package org.starloco.locos.fight.ia.type;

import org.starloco.locos.common.PathFinding;
import org.starloco.locos.fight.CompanionFighter;
import org.starloco.locos.fight.Fight;
import org.starloco.locos.fight.Fighter;
import org.starloco.locos.fight.ia.AbstractIA;
import org.starloco.locos.fight.ia.util.Function;
import org.starloco.locos.fight.spells.Spell;
import org.starloco.locos.kernel.Constant;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * IA simple du compagnon Eniripsa Feu :
 * 1. soigne l'allié (ou lui-même) le plus blessé ;
 * 2. lance ses buffs utiles (Mot Stimulant, Mot de Prévention, Mot de Régénération) ;
 * 3. attaque avec ses sorts de feu (Flamiche, Mot Interdit), en avançant si besoin.
 */
public class CompanionIA extends AbstractIA {
    private static final int[] HEAL_SPELLS = {140, 130, 124, 121}; // du plus puissant au plus faible
    private static final int[] ATTACK_SPELLS = {350, 125};       // Flamiche, Mot Interdit
    private final Function function = Function.getInstance();
    private static final int MAX_ACTIONS = 40;

    public CompanionIA(Fight fight, Fighter fighter) {
        super(fight, fighter, (byte) MAX_ACTIONS);
    }

    @Override
    public void apply() {
        if (stop || fighter == null || fighter.isDead() || !fighter.canPlay()
                || fight.getState() >= Constant.FIGHT_STATE_FINISHED) {
            stop = true;
            return;
        }
        if (!fight.getCurAction().isEmpty()) {
            addNext(this::apply, 100);
            return;
        }
        boolean acted;
        try {
            acted = act();
        } catch (Exception e) {
            e.printStackTrace();
            if ("casting".equals(fight.getCurAction()) || "deplace".equals(fight.getCurAction())) {
                fight.setCurAction("");
            }
            acted = false;
        }
        if (!acted) {
            stop = true;
            endTurn();
            return;
        }
        count--;
        if (count <= 0) {
            stop = true;
            endTurn();
            return;
        }
        addNext(this::apply, 900);
    }

    private boolean act() {
        if (!(fighter instanceof CompanionFighter)) {
            return false;
        }
        CompanionFighter companion = (CompanionFighter) fighter;
        Map<Integer, Spell.SortStats> spells = companion.getCompanionSpells();
        if (spells == null || spells.isEmpty()) {
            return false;
        }
        if (fighter.getCurPa(fight) <= 0) {
            return false;
        }

        // 1) Soins : allié le plus blessé sous 75 % des PV.
        Fighter wounded = findWoundedAlly(75);
        if (wounded != null) {
            Spell.SortStats heal = firstCastableSpell(spells, HEAL_SPELLS, wounded);
            if (heal != null) {
                return cast(heal, wounded);
            }
            if (fighter.getCurPm(fight) > 0) {
                Spell.SortStats healSpell = firstKnownSpell(spells, HEAL_SPELLS);
                if (healSpell != null && function.moveToAttack(fight, fighter, wounded, healSpell)) {
                    return true;
                }
            }
        }

        // 2) Buffs : Mot Stimulant (soi), Mot de Prévention (joueur), Mot de Régénération (allié blessé).
        if (tryBuff(spells, 126, fighter)) {
            return true;
        }
        Fighter ownerFighter = fighter.getInvocator();
        if (ownerFighter != null && !ownerFighter.isDead()) {
            if (tryBuff(spells, 127, ownerFighter)) {
                return true;
            }
        } else if (tryBuff(spells, 127, fighter)) {
            return true;
        }
        Fighter regenTarget = findWoundedAlly(85);
        if (regenTarget != null && !regenTarget.getSpellValueBool(131) && tryBuff(spells, 131, regenTarget)) {
            return true;
        }

        // 3) Attaque : sorts de feu sur l'ennemi le plus proche/le plus faible.
        List<Fighter> enemies = aliveEnemies();
        if (enemies.isEmpty()) {
            return false;
        }
        for (int spellId : ATTACK_SPELLS) {
            Spell.SortStats attack = spells.get(spellId);
            if (attack == null || !fight.canLaunchSpell(fighter, attack, null)) {
                continue;
            }
            for (Fighter enemy : enemies) {
                if (enemy.getCell() == null) {
                    continue;
                }
                if (fight.canCastSpell1(fighter, attack, enemy.getCell(), -1)) {
                    return cast(attack, enemy);
                }
            }
        }

        // 4) Déplacement vers l'ennemi le plus proche pour se mettre à portée.
        if (fighter.getCurPm(fight) > 0) {
            Fighter target = enemies.get(0);
            if (target.getCell() != null) {
                for (int spellId : ATTACK_SPELLS) {
                    Spell.SortStats attack = spells.get(spellId);
                    if (attack == null) {
                        continue;
                    }
                    if (function.moveToAttack(fight, fighter, target, attack)) {
                        return true;
                    }
                }
            }
        }

        // 5) À défaut, se rapprocher du joueur pour rester à ses côtés.
        if (ownerFighter != null && !ownerFighter.isDead() && fighter.getCurPm(fight) > 0
                && ownerFighter.getCell() != null && fighter.getCell() != null) {
            if (PathFinding.getDistanceBetween(fight.getMap(), fighter.getCell().getId(), ownerFighter.getCell().getId()) > 2
                    && function.moveNearIfPossible(fight, fighter, ownerFighter)) {
                return true;
            }
        }
        return false;
    }

    private boolean cast(Spell.SortStats spell, Fighter target) {
        if (spell == null || target == null || target.getCell() == null) {
            return false;
        }
        int result = fight.tryCastSpell(fighter, spell, target.getCell().getId());
        return result == 0 || result == 5;
    }

    private boolean tryBuff(Map<Integer, Spell.SortStats> spells, int spellId, Fighter target) {
        if (target == null || target.isDead() || target.getSpellValueBool(spellId)) {
            return false;
        }
        Spell.SortStats buff = spells.get(spellId);
        if (buff == null) {
            return false;
        }
        if (fight.canCastSpell1(fighter, buff, target.getCell(), -1)) {
            return cast(buff, target);
        }
        return false;
    }

    private Spell.SortStats firstCastableSpell(Map<Integer, Spell.SortStats> spells, int[] ids, Fighter target) {
        for (int id : ids) {
            Spell.SortStats spell = spells.get(id);
            if (spell == null || target == null || target.getCell() == null) {
                continue;
            }
            if (spell.getPACost() > fighter.getCurPa(fight)) {
                continue;
            }
            if (fight.canCastSpell1(fighter, spell, target.getCell(), -1)) {
                return spell;
            }
        }
        return null;
    }

    private Spell.SortStats firstKnownSpell(Map<Integer, Spell.SortStats> spells, int[] ids) {
        for (int id : ids) {
            Spell.SortStats spell = spells.get(id);
            if (spell != null) {
                return spell;
            }
        }
        return null;
    }

    private Fighter findWoundedAlly(int thresholdPercent) {
        Fighter best = null;
        int lowestPercent = thresholdPercent;
        for (Fighter f : fight.getFighters(3)) {
            if (f == null || f.isDead() || f.getTeam() != fighter.getTeam() || f.getCell() == null) {
                continue;
            }
            if (f.getPdvMax() <= 0) {
                continue;
            }
            int percent = (f.getPdv() * 100) / f.getPdvMax();
            if (percent < lowestPercent || (percent == lowestPercent && best == null && percent < thresholdPercent)) {
                lowestPercent = percent;
                best = f;
            }
        }
        return best;
    }

    private List<Fighter> aliveEnemies() {
        List<Fighter> enemies = new ArrayList<>();
        for (Fighter f : fight.getFighters(3)) {
            if (f == null || f.isDead() || f.isHidden() || f.getTeam() == fighter.getTeam() || f.getCell() == null) {
                continue;
            }
            enemies.add(f);
        }
        enemies.sort(Comparator
                .comparingInt((Fighter f) -> PathFinding.getDistanceBetween(fight.getMap(), fighter.getCell().getId(), f.getCell().getId()))
                .thenComparingInt(Fighter::getPdv));
        return enemies;
    }
}
