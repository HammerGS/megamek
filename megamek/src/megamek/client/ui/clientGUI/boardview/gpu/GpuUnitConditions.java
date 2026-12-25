/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.toolkit.UiKit.text;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import megamek.client.ui.clientGUI.boardview.UnitStatusWords;
import megamek.client.ui.toolkit.UiKit;
import megamek.client.ui.toolkit.UiKit.Tone;
import megamek.client.ui.toolkit.UiTheme;
import megamek.client.ui.widgets.Label;
import megamek.client.ui.widgets.Table;
import megamek.client.ui.widgets.TextureRegion;
import megamek.client.ui.widgets.TextureRegionDrawable;
import megamek.common.board.Coords;
import megamek.common.compute.Compute;
import megamek.common.enums.GamePhase;
import megamek.common.game.Game;
import megamek.common.options.OptionsConstants;
import megamek.common.units.Entity;
import megamek.common.units.Mek;
import org.megamek.render.math.Color;

/**
 * What a unit is set to do beyond its next move, as the HUD tells it: a self-destruct, a shutdown or an abandonment
 * with when it happens. The plates show each as a tag, the unit lists as a line under the pilot, the card explains a
 * self-destruct, the board shows its blast and the movement dock warns when a plan ends inside one. It reads the
 * rules' state (TWGameManager resolveSelfDestruct, resolveSelfDestruction, doFusionEngineExplosion and
 * processUnitAbandonments) and decides none of them.
 */
final class GpuUnitConditions {
    /** The blast's reach in hexes past the unit's own (TO:AR p.76): four damages, at distances 0 to 3. */
    static final int BLAST_RINGS = 4;

    private GpuUnitConditions() { }

    /**
     * The condition's kind: a self-destruct, a shutdown by the player's choice ({@code SHUTDOWN}) or by heat or damage
     * ({@code FORCED_SHUTDOWN}), and an abandonment by the crew.
     */
    enum Kind { SELF_DESTRUCT, SHUTDOWN, FORCED_SHUTDOWN, ABANDONING }

    /**
     * One condition of a unit. {@code round} is the round it comes due: the self-destruct's roll in the Firing Phase,
     * the first movement phase a shutdown unit may start up in, the End Phase the crew leaves in; 0 for a forced
     * shutdown. {@code secret}: a self-destruct ordered this round, which MegaMek announces only in the End Phase, so
     * only its owner sees it. A self-destruct also has the Piloting roll's {@code target} and its {@code odds} in
     * percent, its blast's damage by distance from 0 ({@code blast}) and whether the pilot ejects first
     * ({@code ejects}); other kinds have 0, none and false.
     */
    record Condition(Kind kind, boolean secret, int round, int target, int odds, List<Integer> blast,
          boolean ejects) {
        Condition {
            blast = List.copyOf(blast);
        }

        /** A condition other than a self-destruct. */
        Condition(Kind kind, int round) {
            this(kind, false, round, 0, 0, List.of(), false);
        }

        /** How many hexes from the unit its blast reaches with damage, 0 without a blast. */
        int reach() {
            int reach = 0;
            for (int distance = 0; distance < blast.size(); distance++) {
                if (blast.get(distance) > 0) {
                    reach = distance;
                }
            }
            return reach;
        }
    }

    /**
     * The unit's conditions as the local player may know them, in a fixed order: self-destruct, shutdown, abandoning.
     * A self-destruct ordered this round is told only to its owner ({@code own}). Rounds count as the player sees
     * them, {@code round} being the current one ({@code GpuReportLog.displayRound}). Called on the Swing thread.
     */
    static List<Condition> of(Game game, Entity entity, boolean own, int round) {
        List<Condition> conditions = new ArrayList<>();
        boolean armed = entity.getSelfDestructing() && own;
        if ((entity.getSelfDestructInitiated() || armed) && entity.hasEngine()) {
            int target = entity.getCrew().getPiloting();
            boolean aptitude = entity.getCrew().isUseNaturalAptitudePiloting(entity.getCrew().getCurrentPilotIndex());
            // The End Phase announces the attempt before the round counter advances.
            boolean secret = !entity.getSelfDestructInitiated();
            boolean nextRound = secret || game.getPhase().isEnd() || game.getPhase().isEndReport();
            conditions.add(new Condition(Kind.SELF_DESTRUCT, secret, nextRound ? round + 1 : round, target,
                  (int) Math.round(Compute.oddsAbove(target, aptitude)), blast(entity.getEngine().getRating(entity)),
                  ejects(game, entity)));
        }
        if (entity.isManualShutdown()) {
            conditions.add(new Condition(Kind.SHUTDOWN, startUpRound(game.getPhase(), round, entity)));
        } else if (entity.isShutDown()) {
            conditions.add(new Condition(Kind.FORCED_SHUTDOWN, 0));
        }
        if (entity.isPendingAbandon()) {
            int announced = entity.getAbandonmentAnnouncedRound() + round - game.getRoundCount();
            conditions.add(new Condition(Kind.ABANDONING, announced + 1));
        }
        return List.copyOf(conditions);
    }

    /**
     * A fusion engine's explosion by distance from 0 to 3: its rating, a tenth, a twentieth and a fortieth, each to the
     * nearest whole number with exact halves rounded down (TWGameManager.doFusionEngineExplosion).
     */
    static List<Integer> blast(double rating) {
        return List.of(nearest(rating), nearest(rating / 10), nearest(rating / 20), nearest(rating / 40));
    }

    private static int nearest(double value) {
        return (int) Math.ceil(value - .5);
    }

    /** Whether a Mek's pilot ejects before its engine explodes: auto-eject on, and conditional ejection allowing it. */
    private static boolean ejects(Game game, Entity entity) {
        if (!(entity instanceof Mek mek) || !mek.isAutoEject()) {
            return false;
        }
        return !game.getOptions().booleanOption(OptionsConstants.RPG_CONDITIONAL_EJECTION) || mek.isCondEjectEngine();
    }

    /**
     * The first round a shut down unit may start up in: MegaMek offers it in the movement phase, but not in the one it
     * shut down in (MovementDisplay), so this round's while its movement is still ahead, else the next one's.
     */
    private static int startUpRound(GamePhase phase, int round, Entity entity) {
        boolean ahead = phase.isBefore(GamePhase.MOVEMENT)
              || phase.isMovement() && !entity.isShutDownThisPhase() && !entity.isDone();
        return ahead ? round : round + 1;
    }

    // ------------------------------------------------------------------------------------------------ texts

    /** The condition's tag text, upper case on the plates: "SELF-DESTRUCT", "SHUT DOWN", "ABANDONING". */
    static String label(Condition condition) {
        return text(switch (condition.kind()) {
            case SELF_DESTRUCT -> "GpuBoard.hud.cond.selfDestruct";
            case SHUTDOWN, FORCED_SHUTDOWN -> "GpuBoard.hud.cond.shutDown";
            case ABANDONING -> "GpuBoard.hud.cond.abandoning";
        });
    }

    /** The condition's theme icon. */
    static String icon(Condition condition) {
        return switch (condition.kind()) {
            case SELF_DESTRUCT -> "self-destruct";
            case SHUTDOWN, FORCED_SHUTDOWN -> "power";
            case ABANDONING -> "flee";
        };
    }

    /** Coral for a self-destruct and a forced shutdown, amber for a chosen shutdown and an abandonment. */
    static Tone tone(Condition condition) {
        return condition.kind() == Kind.SELF_DESTRUCT || condition.kind() == Kind.FORCED_SHUTDOWN ? Tone.BAD
              : Tone.WARN;
    }

    /** The tone's colour. */
    static Color color(Condition condition) {
        return tone(condition).color;
    }

    /**
     * When the condition comes due, short enough for the unit lists: "Round 4, Firing · 83%" for the owner, "83% ·
     * blast 3 hexes" for another player, "Starts up from round 4", "Leaves in round 4's End Phase"; this round's forms
     * say so. The card explains a self-destruct in full. Empty for a forced shutdown.
     */
    static String timing(Condition condition, boolean own, int round) {
        boolean now = condition.round() <= round;
        return switch (condition.kind()) {
            case SELF_DESTRUCT -> !own ? text("GpuBoard.hud.cond.explodesOther", condition.odds(), condition.reach())
                  : now ? text("GpuBoard.hud.cond.explodesNow", condition.odds())
                  : text("GpuBoard.hud.cond.explodes", condition.round(), condition.odds());
            case SHUTDOWN -> now ? text("GpuBoard.hud.cond.startUpNow")
                  : text("GpuBoard.hud.cond.startUp", condition.round());
            case FORCED_SHUTDOWN -> "";
            case ABANDONING -> now ? text("GpuBoard.hud.cond.leavesNow")
                  : text("GpuBoard.hud.cond.leaves", condition.round());
        };
    }

    /** The unit's self-destruct, or null without one. */
    static Condition selfDestruct(GpuBattleStatus.UnitStatus unit) {
        return unit.conditions().stream().filter(condition -> condition.kind() == Kind.SELF_DESTRUCT).findFirst()
              .orElse(null);
    }

    /** Whether one of the unit's conditions already tells status word {@code word} ("SD", "SELF-DESTRUCT"...). */
    static boolean tells(GpuBattleStatus.UnitStatus unit, UnitStatusWords.StatusWord word) {
        return unit.conditions().stream().anyMatch(condition -> switch (condition.kind()) {
            case SELF_DESTRUCT -> word.key().equals("SELFDESTRUCT");
            case SHUTDOWN, FORCED_SHUTDOWN -> word.key().equals("SHUTDOWN");
            case ABANDONING -> word.key().equals("ABANDONING");
        });
    }

    /**
     * The card's self-destruct lines: the roll and what a success does, the blast by distance, whether the pilot
     * ejects first, and for a secret one that the enemy does not know yet. {@code name} names the unit.
     */
    static List<String> explain(Condition condition, String name, int round) {
        List<String> lines = new ArrayList<>();
        lines.add(text(condition.round() <= round ? "GpuBoard.hud.cond.box.rollNow" : "GpuBoard.hud.cond.box.roll",
              condition.round(), condition.target(), condition.odds(), name));
        List<Integer> blast = condition.blast();
        lines.add(text("GpuBoard.hud.cond.box.blast", blast.get(0), blast.get(1), blast.get(2), blast.get(3)));
        if (condition.ejects()) {
            lines.add(text("GpuBoard.hud.cond.box.ejects"));
        }
        if (condition.secret()) {
            lines.add(text("GpuBoard.hud.cond.box.secret"));
        }
        return lines;
    }

    /**
     * A blast the local player knows of, on the board: the exploding unit, where it stands and its damage by distance.
     * {@code secret}: the owner's own, not announced yet.
     */
    record Blast(int unitId, String name, Coords at, int boardId, List<Integer> damage, boolean secret) {
        /** The damage at {@code coords} on {@code board}, 0 outside the blast. */
        int damageAt(Coords coords, int board) {
            if (coords == null || board != boardId) {
                return 0;
            }
            int distance = at.distance(coords);
            return distance < damage.size() ? damage.get(distance) : 0;
        }
    }

    /**
     * The blasts the board shows: every announced self-destruct, and the owner's secret ones only for the units
     * {@code revealed} (hovered, the focus or inspected). A plan near a secret one still reads it through
     * {@link #blasts(List)}.
     */
    static List<Blast> shown(List<GpuBattleStatus.UnitStatus> units, Set<Integer> revealed) {
        return blasts(units).stream().filter(blast -> !blast.secret() || revealed.contains(blast.unitId())).toList();
    }

    /** Every blast the local player knows of: the announced ones and its own armed ones. */
    static List<Blast> blasts(List<GpuBattleStatus.UnitStatus> units) {
        List<Blast> blasts = new ArrayList<>();
        for (GpuBattleStatus.UnitStatus unit : units) {
            Condition condition = unit.destroyed() || unit.position() == null ? null : selfDestruct(unit);
            if (condition != null) {
                blasts.add(new Blast(unit.id(), unit.chassis().isEmpty() ? unit.name() : unit.chassis(),
                      unit.position(), unit.boardId(), condition.blast(), condition.secret()));
            }
        }
        return blasts;
    }

    /**
     * The dock's warning for a movement plan of unit {@code moving} that ends at {@code end}: the worst blast of
     * another unit there, "Ends 2 hexes from the Warhammer: 14 damage if it explodes"; null outside every blast.
     */
    static String blastNote(List<GpuBattleStatus.UnitStatus> units, int moving, Coords end, int boardId) {
        Blast worst = null;
        int damage = 0;
        for (Blast blast : blasts(units)) {
            int at = blast.unitId() == moving ? 0 : blast.damageAt(end, boardId);
            if (at > damage) {
                worst = blast;
                damage = at;
            }
        }
        if (worst == null) {
            return null;
        }
        int distance = worst.at().distance(end);
        return distance == 0 ? text("GpuBoard.hud.cond.blastNoteHex", worst.name(), damage)
              : text("GpuBoard.hud.cond.blastNote", distance, worst.name(), damage);
    }

    // ------------------------------------------------------------------------------------------------ the lists' line

    /** The tint behind a condition tag, as the plates' movement pill has. */
    static final float TAG_FILL = .22f;

    /**
     * The unit lists' condition line under the pilot: each condition's tag, then when the first that has one comes due,
     * "SELF-DESTRUCT  Round 4, Firing · 83%".
     */
    static final class Line extends Table {
        /** The line's height in a unit row. */
        static final float HEIGHT = 16;
        private final UiKit ui;
        private final Table tags = new Table();
        private final Label timing;
        private List<Condition> shown = List.of();
        private String shownTiming = "";

        Line(UiKit ui) {
            this.ui = ui;
            timing = ui.label("", "hud-small", 11, UiTheme.MUTED);
            timing.setEllipsis(true);
            add(tags).left();
            add(timing).growX().minWidth(0).padLeft(6).left();
        }

        /** Shows {@code conditions}, told to their owner's side when {@code own}, in round {@code round}. */
        void show(List<Condition> conditions, boolean own, int round) {
            String when = conditions.stream().map(condition -> timing(condition, own, round))
                  .filter(text -> !text.isEmpty()).findFirst().orElse("");
            if (conditions.equals(shown) && when.equals(shownTiming)) {
                return;
            }
            shown = conditions;
            shownTiming = when;
            tags.clearChildren();
            // The first condition's tag reads in full; the others are icons, leaving the timing its room.
            for (int i = 0; i < conditions.size(); i++) {
                Condition condition = conditions.get(i);
                tags.add(tag(ui, condition, 10, i == 0 ? label(condition) : "")).padRight(4);
            }
            timing.setText(when);
        }
    }

    /** Unlike the lists, the map has no separate timing line. */
    static Table plateTag(UiKit ui, Condition condition, float size) {
        String caption = condition.kind() == Kind.SELF_DESTRUCT
              ? text("GpuBoard.hud.cond.selfDestructPlate", condition.round()) : label(condition);
        return tag(ui, condition, size, caption);
    }

    private static Table tag(UiKit ui, Condition condition, float size, String caption) {
        boolean compact = caption.isEmpty();
        Color color = color(condition);
        Table box = new Table();
        box.pad(0, compact ? 2 : 4, 0, compact ? 2 : 4);
        box.setBackground(new TextureRegionDrawable(new TextureRegion(ui.skin.get("white",
              megamek.client.ui.widgets.Texture.class))).tint(UiTheme.alpha(color, TAG_FILL)));
        // An icon's minimum size is 0, so its cell holds it at its size where a row runs short.
        box.add(ui.icon(icon(condition), size + 1, color)).size(size + 1).padRight(compact ? 0 : 3);
        if (!compact) {
            box.add(ui.label(UiTheme.upper(caption), "hud-medium", size, color));
        }
        if (condition.secret()) {
            box.add(ui.icon("hidden", size + 1, color)).size(size + 1).padLeft(3);
        }
        return box;
    }
}
