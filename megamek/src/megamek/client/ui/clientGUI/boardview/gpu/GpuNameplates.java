/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.toolkit.UiKit.text;
import static megamek.client.ui.toolkit.UiTheme.rgba;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import megamek.client.bot.princess.BehaviorSettings;
import megamek.client.ui.clientGUI.boardview.BoardElectronicWarfare;
import megamek.client.ui.clientGUI.boardview.NameplateMode;
import megamek.client.ui.clientGUI.boardview.UnitStatusWords;
import megamek.client.ui.clientGUI.boardview.gpu.GpuBattleStatus.UnitStatus;
import megamek.client.ui.toolkit.UiButton;
import megamek.client.ui.toolkit.UiKit;
import megamek.client.ui.toolkit.UiTheme;
import megamek.client.ui.toolkit.UiTheme.EdgeBox;
import megamek.client.ui.widgets.Actor;
import megamek.client.ui.widgets.Batch;
import megamek.client.ui.widgets.Cell;
import megamek.client.ui.widgets.Container;
import megamek.client.ui.widgets.Drawable;
import megamek.client.ui.widgets.Group;
import megamek.client.ui.widgets.Image;
import megamek.client.ui.widgets.InputEvent;
import megamek.client.ui.widgets.InputListener;
import megamek.client.ui.widgets.Label;
import megamek.client.ui.widgets.Table;
import megamek.client.ui.widgets.TextButton;
import megamek.client.ui.widgets.Texture;
import megamek.client.ui.widgets.TextureRegion;
import megamek.client.ui.widgets.TextureRegionDrawable;
import megamek.client.ui.widgets.Touchable;
import megamek.common.units.Entity;
import org.megamek.render.math.Color;
import org.megamek.render.math.Rectangle;
import org.megamek.render.math.Vector2;
import org.megamek.render.math.Vector3;

/**
 * Unit nameplates and pips over the board, the lowest HUD layer
 * Every unit with a head anchor gets a team pip, or a tag while it is the focus unit, hovered,
 * inspected, the physical target or a sensor contact, while the Bot orders overlay shows an allied bot's orders about
 * it (its target priority, ignored, a blood feud against its owner) after its status words, and every unit while the
 * nameplate key shows them all or the
 * client's nameplate setting ({@link NameplateMode}) always does. A tag names the
 * unit as the client's label style does before its status words; a tag with neither
 * stays a pip (no phase words, no model repeated after the name).
 * Every unit but a sensor contact or a destroyed unit also gets its board label's marks on its head, under the pip or
 * tag: the damage tile, armor and structure bars ({@link GpuBattleStatus.Marks}), and an E(C)CM
 * source its "ECM"/"ECCM" chip beside them. A tag carries the unit's weight class letter and its gunnery and piloting
 * skills. The hovered unit's tag grows a second line with its pilot, movement points and heat (and, while deploying, a
 * coral note that it starts damaged), so the board needs no separate hover card. In the Tactical View the units' bases show the pips, marks and E(C)CM badges, so a unit has a tag or
 * nothing. The weapon target cards replace their targets' plates, and a unit whose head lies behind the camera has
 * none. The hovered unit's plate and the plate of the unit the card shows are drawn over the others, and the board
 * labels' TN badges stand on the plates ({@link #top}). It reads the presented snapshots only, on the render thread,
 * and only the movement attack buttons take presses.
 */
final class GpuNameplates implements GpuHud.Component {
    /** Beyond this many units an unhovered sensor contact shows only "?". */
    private static final int MANY_UNITS = 40;
    private static final String CONTACT_UNKNOWN = "?";
    /** .pip: a down-pointing triangle 10 wide and 7 tall. */
    private static final float PIP_WIDTH = 10;
    private static final float PIP_HEIGHT = 7;
    /**
     * .tag: 600 11px Roboto (Medium, the nearest shipped weight) on its normal line of 13 px, as the browser lays it
     * out, padding 3 7 inside a 1 px border, gap 6.
     */
    private static final float TEXT_SIZE = 11;
    private static final float LINE_HEIGHT = 13;
    private static final float PAD_Y = 4;
    private static final float PAD_X = 8;
    private static final float GAP = 6;
    /** .tag.blip: a 1 px dashed border. */
    private static final float DASH = 3;
    /** .tag .sub: weight 400 at 78 % opacity. */
    private static final float SUB_OPACITY = .78f;
    /** .pip.done (moved in the movement phase) and a destroyed unit's pip. */
    private static final float MOVED_OPACITY = .45f;
    private static final float DESTROYED_OPACITY = .3f;
    /** The Move status overlay: a moved unit's tag, the amber dot of a unit to move and the gap over its pip. */
    private static final float MOVED_TAG_OPACITY = .62f;
    /** A tag over its unit's own route ghost off its hex ({@link #yieldTo}). */
    static final float YIELDED_TAG_OPACITY = .3f;
    private static final float MOVE_DOT = 6;
    private static final float MOVE_DOT_GAP = 2;
    /** The moved unit's pill: its fill is its movement colour at this opacity, its padding 1 4. */
    private static final float PILL_FILL = .22f;
    private static final float PILL_SIZE = 10;
    private static final String DISC = "unit-disc-6";
    /**
     * .pip filter drop-shadow(0 1px 2px rgba(0, 0, 0, .8)) as wider layers one unit lower, by spread: .6 within one
     * unit of the pip, .2 at two units.
     */
    private static final float[] SHADOW = { .5f, .2f };
    private static final Color FILL = rgba(23, 35, 35, .88f);
    /**
     * The marks: the label bars, 24 long and 3 tall, the structure bar 1 under the armor bar, 3 right of the
     * damage tile, all 2 inside the tags' fill; the pip or tag stands 2 above them.
     */
    private static final float BAR_LENGTH = 24;
    private static final float BAR_HEIGHT = 3;
    private static final float BAR_GAP = 1;
    private static final float TILE_GAP = 3;
    private static final float MARKS_PAD = 2;
    private static final float MARKS_GAP = 2;
    private static final Color SELECTED_TEXT = Color.valueOf("EAF9F1");
    private static final String BEST = "GpuBoard.hud.plate.best";
    private static final String DISTANCE = "GpuBoard.hud.plate.distance";
    private static final String STATUS = "GpuBoard.hud.plate.status";
    private static final String DESTROYED = "GpuBoard.hud.plate.destroyed";
    private static final String SENSOR_CONTACT = "GpuBoard.hud.common.sensorContact";
    private static final String BOT_PRIORITY = "GpuBoard.hud.plate.botPriority";
    private static final String BOT_IGNORED = "GpuBoard.hud.plate.botIgnored";
    private static final String BOT_FEUD = "GpuBoard.hud.plate.botFeud";

    /** The tag of a friendly unit, the focus unit (.mint), an enemy (.coral) and a sensor contact (.blip). */
    private enum Look {
        FRIEND(UiTheme.MINT, UiTheme.alpha(UiTheme.MINT, .45f), FILL, false),
        FOCUS(SELECTED_TEXT, UiTheme.MINT, FILL, false),
        ENEMY(UiTheme.CORAL, UiTheme.alpha(UiTheme.CORAL, .5f), FILL, false),
        CONTACT(UiTheme.BLIP, UiTheme.alpha(UiTheme.BLIP, .8f), rgba(40, 28, 20, .85f), true);

        final Color text;
        final Color sub;
        final Color border;
        final Color fill;
        final boolean dashed;

        Look(Color text, Color border, Color fill, boolean dashed) {
            this.text = text;
            sub = UiTheme.alpha(text, SUB_OPACITY);
            this.border = border;
            this.fill = fill;
            this.dashed = dashed;
        }
    }

    private final GpuHudKit kit;
    private final GpuBoardSource source;
    private final UiKit ui;
    private final GpuHudState state;
    private final Texture white;
    private final Table root = new Table();
    /** Marks, then pips, then tags, as tags carry the names the player asked to see. */
    private final Group marks = new Group();
    private final Group pips = new Group();
    private final Group tags = new Group();
    private final Container<Label> ramRolls;
    private GpuFlightActions.Ram shownRam;
    /** Each look's tag box: its fill under a one-unit border, solid or dashed (.plate .tag and .tag.blip). */
    private final Map<Look, EdgeBox> boxes = new EnumMap<>(Look.class);
    private final Map<Integer, Plate> plates = new HashMap<>();
    private final List<Actor> markOrder = new ArrayList<>();
    private final List<Actor> pipOrder = new ArrayList<>();
    private final List<Actor> tagOrder = new ArrayList<>();

    GpuNameplates(GpuHudKit kit, GpuBoardSource source, GpuHudState state) {
        this.kit = kit;
        this.source = source;
        ui = kit.ui;
        this.state = state;
        white = ui.skin.get("white", Texture.class);
        for (Look look : Look.values()) {
            EdgeBox box = new EdgeBox(white, look.fill, look.border, 1, 1, 1, 1);
            boxes.put(look, look.dashed ? box.dashed(DASH) : box);
        }
        root.setName("nameplates");
        root.setTouchable(Touchable.childrenOnly);
        for (Group layer : List.of(marks, pips, tags)) {
            layer.setTouchable(layer == tags ? Touchable.childrenOnly : Touchable.disabled);
            layer.setTransform(false);
            root.addActor(layer);
        }
        ramRolls = new Container<>(ui.label("", "hud-medium", 11, UiTheme.AMBER));
        ramRolls.setName("ram-rolls");
        ramRolls.setTouchable(Touchable.disabled);
        ramRolls.setBackground(boxes.get(Look.ENEMY));
        ramRolls.pad(PAD_Y, PAD_X, PAD_Y, PAD_X);
        root.addActor(ramRolls);
    }

    @Override
    public Actor actor() {
        return root;
    }

    /**
     * A unit anchor's point in {@code camera}'s viewport, y up, or null when the anchor lies behind the camera, where
     * the prototype hides its label (overlay.js placeLabels). The board view projects the anchors it fills
     * {@link GpuHud.HudView#unitHeads} with through this; a unit without a head gets no plate.
     */
    static Vector2 project(Camera camera, Vector3 anchor) {
        var point = new Vector3();
        return BoardCamera.project(camera, anchor, point) ? new Vector2(point.x, point.y) : null;
    }

    @Override
    public void update(GpuHud.Inputs inputs) {
        GpuBattleStatus.Snapshot status = inputs.frame().status();
        GpuFireOrders.Snapshot fire = inputs.frame().panels().fire();
        GpuPhysicalOptions.Snapshot physical = inputs.frame().panels().physical();
        GpuHud.HudView view = inputs.view();
        List<UnitStatus> units = state.presentedUnits();
        // The target cards replace the plates of the attack targets and of the focused enemy (overlay.js:105).
        Set<TargetKey> carded = fire.carded();
        int physicalTarget = physical.active() ? physical.targetId() : Entity.NONE;
        boolean many = units.size() > MANY_UNITS;
        boolean all = state.allNameplates || inputs.preferences().nameplates() == NameplateMode.ALWAYS;
        // In the Tactical View the bases carry the pips, marks and E(C)CM badges.
        boolean based = view.tactical();
        BoardScene scene = inputs.frame().scene();
        Map<Integer, BoardElectronicWarfare.Source> sources = new HashMap<>();
        if (scene != null && scene.electronicWarfare() != null && !based) {
            scene.electronicWarfare().sources().forEach(source -> sources.putIfAbsent(source.entityId(), source));
        }
        // The selected allied lance's units show their plates, as an inspected unit does.
        GpuBots.Lance lance = state.selectedLance();
        Set<Integer> lanceUnits = lance == null ? Set.of() : Set.copyOf(lance.units());
        // The Bot orders overlay tags the units the allied bots single out.
        GpuBots.Snapshot bots = inputs.preferences().overlays().botOrders() ? inputs.frame().panels().bots()
              : GpuBots.Snapshot.EMPTY;
        // A unit riding on another's hull shares its carrier's head: only its pointer brings out its plate.
        Set<Integer> riders = new HashSet<>();
        if (scene != null) {
            for (var unit : scene.units()) {
                if (unit.attachment() != null) { riders.add(unit.id()); }
            }
        }
        boolean moveStatus = inputs.preferences().overlays().moveStatus();
        // Show the planned stand on the projected Mek. The unit record still reports its actual posture.
        GpuMovePlan.Snapshot plan = inputs.frame().panels().move();
        GpuStandUp stand = plan.active() ? plan.traits().stand() : null;
        String standing = stand == null || !stand.planned() ? "" : UiTheme.upper(stand.chosen().rolls()
              ? text("GpuBoard.hud.stand.marker", stand.chosen().label()) : text("GpuBoard.hud.stand.markerFree"));
        // A flight's plate reads where the plan leaves it: "ALT 5 · VEL 3".
        GpuFlight flight = plan.active() ? plan.traits().flight() : null;
        boolean planningFlight = flight != null && !plan.traits().entering();
        GpuMoveAttack.Options attacks = GpuMoveAttack.Options.NONE;
        GpuFlightActions.Ramming rams = GpuFlightActions.Ramming.NONE;
        ramRolls.setVisible(false);
        if (status.myTurn() && status.phase().isMovement() && status.actorId() == plan.entityId()
              && !state.turnLocked(status) && !state.overview && inputs.dialog() == null) {
            if (plan.planner()) {
                attacks = plan.attacks();
            } else if (planningFlight) {
                rams = flight.actions().ramming();
                attacks = rams.nameplates(plan.entityId());
            }
        }
        markOrder.clear();
        pipOrder.clear();
        tagOrder.clear();
        for (UnitStatus unit : units) {
            Integer id = unit.id();
            Vector2 head = view.unitHeads().get(id);
            boolean hovered = view.hoveredUnit() == unit.id();
            if (head == null || (!carded.isEmpty() && carded.contains(TargetKey.unit(id)))
                  || (!hovered && riders.contains(id))) {
                continue;
            }
            boolean enemy = unit.side() == GpuBattleStatus.Side.ENEMY;
            List<GpuMoveAttack> options = enemy && !unit.sensorContact() && !unit.destroyed()
                  && !attacks.choices().isEmpty() ? attacks.choices().stream()
                        .filter(a -> a.target() == unit.id() && a.boardId() == unit.boardId()
                              && a.at().equals(unit.position())).toList() : List.of();
            List<String> orders = unit.sensorContact() || unit.destroyed() ? List.of() : botTags(bots, unit);
            boolean rising = !standing.isEmpty() && unit.id() == plan.entityId();
            if (rising) {
                List<String> withStand = new ArrayList<>(orders);
                withStand.add(standing);
                orders = withStand;
            }
            boolean activeFlight = planningFlight && unit.id() == plan.entityId();
            // A self-destruct, shutdown or abandonment always shows: the player chose it, or must see it coming.
            List<GpuUnitConditions.Condition> conditions = unit.sensorContact() || unit.destroyed() ? List.of()
                  : unit.conditions();
            boolean tagged = unit.id() == state.focus() || hovered || all || unit.id() == state.inspected
                  || unit.id() == physicalTarget || lanceUnits.contains(id) || !orders.isEmpty()
                  || !conditions.isEmpty() || !options.isEmpty() || activeFlight;
            boolean reading = hovered && (attacks.shown() == null || attacks.shown().target() != unit.id());
            String sub = tagged && !unit.sensorContact()
                  ? sub(unit, reading && enemy ? state.presented(state.focus()) : null, fire, orders,
                        activeFlight ? plan.traits() : null, rising) : "";
            boolean tag = unit.sensorContact() || !options.isEmpty()
                  || tagged && !(unit.label().isEmpty() && sub.isEmpty() && conditions.isEmpty());
            if (based && !tag) {
                continue;
            }
            Plate plate = plates.get(id);
            if (plate == null) {
                plate = new Plate(id);
                plates.put(id, plate);
            }
            String blocked = reading && enemy && !unit.sensorContact() && !unit.destroyed() && flight != null
                  && !rams.picking() && rams.preview() == null ? ramBlock(unit, rams, flight.togo()) : "";
            plate.attacks(options, attacks.shown(), blocked);
            Move move = moveStatus && !unit.sensorContact() && !unit.destroyed()
                  ? Move.of(unit, status.phase().isMovement(), tag, state.history.landed(id)) : Move.NONE;
            if (unit.sensorContact()) {
                plate.tag(Look.CONTACT, hovered || !many ? text(SENSOR_CONTACT) : CONTACT_UNKNOWN, "", null,
                      "", "", Move.NONE, List.of());
            } else if (tag) {
                // The unit placed in the local deployment turn keeps its full plate, so the Deploy pair standing on it
                // (GpuDeployConfirm) does not jump as the pointer enters and leaves the unit.
                boolean placed = status.myTurn() && status.phase().isDeployment() && unit.id() == status.actorId()
                      && unit.position() != null;
                boolean expanded = (reading || placed) && !unit.destroyed();
                plate.tag(unit.id() == state.focus() ? Look.FOCUS : enemy ? Look.ENEMY : Look.FRIEND, unit.label(),
                      sub, unit, expanded ? detail(unit) : "",
                      expanded && status.phase().isDeployment() && unit.damageLevel() > 0
                            ? text("GpuBoard.hud.deploy.damaged") : "", move, conditions);
            } else {
                plate.pip(enemy ? UiTheme.CORAL : UiTheme.MINT, unit.destroyed() ? DESTROYED_OPACITY
                      : unit.done() && status.phase().isMovement() ? MOVED_OPACITY : 1, move.toMove());
            }
            // A moved unit's tag steps back, but not while the pointer reads it.
            plate.tag.getColor().a = move.moved() && !hovered && options.isEmpty() ? MOVED_TAG_OPACITY : 1;
            plate.marks(based ? null : unit);
            plate.ecm(unit.destroyed() ? null : sources.get(id));
            plate.place(head);
            if (!blocked.isEmpty()) {
                plate.keepExplanationVisible(inputs, head);
            } else if (rams.preview() != null && plate.shownAttack != null) {
                plate.showRamRolls(inputs, rams.preview());
            }
            plate.placed = true;
            if (plate.marks.hasParent()) { markOrder.add(plate.marks); }
            if (tag) {
                tagOrder.add(plate.tag);
            } else {
                pipOrder.add(plate.pip);
            }
        }
        for (Iterator<Plate> iterator = plates.values().iterator(); iterator.hasNext(); ) {
            Plate plate = iterator.next();
            if (plate.placed) {
                plate.placed = false;
            } else {
                plate.tag.remove();
                plate.pip.remove();
                plate.marks.remove();
                plate.ecm.remove();
                iterator.remove();
            }
        }
        // Each layer keeps the units' order with the hovered unit's actors and then the card unit's last, so the
        // highlighted unit's plate is never buried under another.
        Plate hovered = plates.get(attacks.shown() == null ? view.hoveredUnit() : attacks.shown().target());
        if (attacks.shown() != null && !attacks.planned()
              && (hovered == null || !hovered.options.contains(attacks.shown()))) {
            source.moves().leaveAttack(attacks.shown());
        }
        Plate card = plates.get(state.cardUnit());
        Actor hoveredMarker = hovered == null ? null : hovered.marker();
        Actor cardMarker = card == null ? null : card.marker();
        GpuHudKit.stack(pipOrder, hoveredMarker, cardMarker);
        GpuHudKit.stack(tagOrder, hoveredMarker, cardMarker);
        GpuHudKit.stack(markOrder, hovered == null ? null : hovered.marks, card == null ? null : card.marks);
    }

    /** The annotation pass uses framebuffer pixels. The plate positions are in stage units, also y up. */
    void addBounds(List<Rectangle> occupied, float scale) {
        if (ramRolls.isVisible()) {
            occupied.add(new Rectangle(ramRolls.getX() * scale, ramRolls.getY() * scale,
                  ramRolls.getWidth() * scale, ramRolls.getHeight() * scale));
        }
        for (var plate : plates.values()) {
            var marker = plate.marker();
            occupied.add(new Rectangle(marker.getX() * scale, marker.getY() * scale,
                  marker.getWidth() * scale, marker.getHeight() * scale));
        }
    }

    /**
     * Steps the unit's tag back this frame to {@code opacity} where it covers {@code clear}, the screen area of its
     * route's ghost off its own hex (a flight's ghost hangs above the next hex, behind the plate), so the ghost and its
     * turn arrows read.
     */
    void yieldTo(int unitId, Rectangle clear, float opacity) {
        Plate plate = plates.get(unitId);
        if (plate == null || !plate.tag.hasParent()) {
            return;
        }
        Table tag = plate.tag;
        if (clear.overlaps(new Rectangle(tag.getX(), tag.getY(), tag.getWidth(), tag.getHeight()))) {
            tag.getColor().a = Math.min(tag.getColor().a, opacity);
        }
    }

    /** Keep the active unit's tag beside its trajectory when the line would run through the text. */
    void clearVector(int unitId, GpuHud.Inputs inputs, Vector2 origin, Vector2 target, float width) {
        Plate plate = plates.get(unitId);
        if (plate == null || !plate.tag.hasParent()) {
            return;
        }
        Table tag = plate.tag;
        var line = new GpuCardPlacement.Line(origin.x, origin.y, target.x, target.y, MARKS_GAP);
        if (line.overlaps(tag.getX(), tag.getY(), tag.getWidth(), tag.getHeight())) {
            float x = tag.getX();
            float side = target.x > origin.x ? -1 : 1;
            tag.setX(Math.round(origin.x + side * ((width + tag.getWidth()) / 2 + MARKS_GAP) - tag.getWidth() / 2));
            if (!plate.clear(tag, inputs)) {
                tag.setX(x);
            }
        }
    }

    /** The top of the unit's plate this frame, y up, or {@code head} when it has none. */
    float top(int unitId, float head) {
        Plate plate = plates.get(unitId);
        return plate == null ? head : plate.marker().getY() + plate.marker().getHeight();
    }

    /** Keep the upper chevrons clear of the unit's tag and damage marks, especially in Tactical View. */
    void clearRing(int unitId, Vector2 head, float top) {
        Plate plate = plates.get(unitId);
        if (plate != null && head != null && top > 0 && head.y < top) {
            plate.place(new Vector2(head.x, top));
        }
    }

    /** The width of the unit's shown marker (its tag, else its pip), or 0 without one. */
    float width(int unitId) {
        Plate plate = plates.get(unitId);
        return plate == null ? 0 : plate.marker().getWidth();
    }

    /**
     * A tag's lighter part: "destroyed", or the board label's status words in their order (but those its condition tags
     * tell), the allied bots' orders
     * about the unit ({@link #botTags}) and, for an enemy hovered while the focus unit {@code from} acts, the actor's
     * best roll of the weapons phase (or why there is none), else the distance from the focus unit; empty without any
     * of these.
     */
    private static String sub(UnitStatus unit, UnitStatus from, GpuFireOrders.Snapshot fire, List<String> orders,
          GpuMovePlan.Traits planned, boolean rising) {
        if (unit.destroyed()) {
            return text(DESTROYED);
        }
        if (unit.statusWords().isEmpty() && orders.isEmpty() && from == null && planned == null
              && unit.altitude() <= 0) {
            return "";
        }
        List<String> parts = new ArrayList<>(unit.statusWords().stream()
              .filter(word -> !rising || !("PRONE".equals(word.key()) || "HULLDOWN".equals(word.key())))
              .filter(word -> !GpuUnitConditions.tells(unit, word)).map(UnitStatusWords.StatusWord::label).toList());
        parts.addAll(orders);
        if (planned == null ? unit.altitude() > 0 : planned.altitude()) {
            parts.add(UiTheme.upper(text("GpuBoard.hud.flight.chipAlt",
                  planned == null ? unit.altitude() : planned.elevation())));
        }
        if (planned != null) {
            parts.add(UiTheme.upper(planned.flight().vector()
                  ? text("SpaceFlight.chipDrift", planned.flight().space().drift())
                  : text("GpuBoard.hud.flight.chipVel", planned.flight().velocity())));
        }
        if (from != null) {
            parts.add(hoverDetail(unit, from, fire));
        }
        return parts.stream().filter(part -> !part.isEmpty()).reduce((line, part) -> text(STATUS, line, part))
              .orElse("");
    }

    private static String ramBlock(UnitStatus unit, GpuFlightActions.Ramming rams, int remaining) {
        for (var target : rams.targets()) {
            if (target.id() == unit.id() && !target.able() && target.boardId() == unit.boardId()
                  && target.coords().equals(unit.position())) {
                String reason = text("GpuBoard.hud.flight.ramBlocked", target.why());
                return remaining > 0 ? reason + "\n" + text("GpuBoard.hud.flight.ramRemaining", remaining) : reason;
            }
        }
        return "";
    }

    /**
     * What the allied bots' orders say about a unit of another player, each once: its priority as a target, that it is
     * ignored, and a blood feud against its owner.
     */
    static List<String> botTags(GpuBots.Snapshot bots, UnitStatus unit) {
        if (bots.bots().isEmpty()) { return List.of(); }
        Set<String> tags = new LinkedHashSet<>();
        for (GpuBots.BotRow bot : bots.bots()) {
            if (!bot.allied() || bot.id() == unit.ownerId()) {
                continue;
            }
            GpuBots.Behavior behavior = bot.behavior();
            Integer priority = behavior == null ? null : behavior.priorities().get(unit.id());
            if (priority != null && priority > 0) {
                int level = Math.min(BehaviorSettings.LOWEST_TARGET_PRIORITY,
                      Math.max(BehaviorSettings.HIGHEST_TARGET_PRIORITY, priority));
                tags.add(text(BOT_PRIORITY, text("GpuBoard.hud.bots.priority." + level)));
            }
            if (behavior != null && behavior.ignored().contains(unit.id())) {
                tags.add(text(BOT_IGNORED));
            }
            if (bot.enemyPlayers().stream().anyMatch(player -> player.dishonored()
                  && player.id() == unit.ownerId())) {
                tags.add(text(BOT_FEUD));
            }
        }
        return List.copyOf(tags);
    }

    /**
     * A tag's chip: the unit's weight class letter (L, M, H, A; other classes their first letter) and its gunnery and
     * piloting skills, as "H 4/5"; empty for a destroyed unit.
     */
    static String chip(UnitStatus unit) {
        if (unit.destroyed()) {
            return "";
        }
        String letter = unit.weightClass().isBlank() ? "" : unit.weightClass().strip().substring(0, 1).toUpperCase();
        return text("GpuBoard.hud.plate.skills", letter, unit.gunnery(), unit.piloting()).strip();
    }

    /**
     * A unit's mark under the Move status overlay in the movement phase: an amber dot while it still moves, else, once
     * it moved, a dimmed tag with a pill saying how it moved and, when it counts, its target movement modifier ("RAN
     * +2") in its movement colour; a unit that held its position says so in a muted pill ("HELD +0"). {@link #NONE}
     * marks nothing.
     */
    record Move(boolean toMove, boolean moved, String pill, int rgb) {
        static final Move NONE = new Move(false, false, "", 0);

        private static final Move PENDING = new Move(true, false, "", 0);

        static Move of(UnitStatus unit, boolean movement, boolean tag, Boolean landed) {
            // Pips only show the dot. Only a tag needs a translated movement description.
            if (unit.dfaPending()) {
                return tag ? pill(unit, text("GpuBoard.hud.plate.dfaPending"), Color.rgb888(UiTheme.VIOLET), movement)
                      : NONE;
            } else if (!movement) {
                return NONE;
            } else if (unit.pending()) {
                return PENDING;
            } else if (!tag || !unit.done()) {
                return NONE;
            } else if (landed != null) {
                String label = text(landed ? "GpuBoard.hud.labels.landed" : "GpuBoard.hud.labels.landingFailed");
                return pill(unit, UiTheme.upper(label), Color.rgb888(landed ? UiTheme.MINT : UiTheme.CORAL), true);
            } else if (unit.moved().isEmpty()) {
                return pill(unit, text("GpuBoard.hud.plate.held"), Color.rgb888(UiTheme.MUTED), true);
            }
            return pill(unit, UiTheme.upper(unit.moved()), unit.moveRgb(), true);
        }

        private static Move pill(UnitStatus unit, String label, int rgb, boolean moved) {
            return new Move(false, moved, unit.tmmShown()
                  ? text("GpuBoard.hud.plate.moved", label, String.format(Locale.ROOT, "%+d", unit.tmm())) : label, rgb);
        }
    }

    /** The hovered unit's second line: its pilot, movement points and, when it runs hot, its heat. */
    static String detail(UnitStatus unit) {
        List<String> parts = new ArrayList<>();
        if (!unit.pilot().isBlank()) {
            parts.add(unit.pilot().strip());
        }
        parts.add(text("GpuBoard.hud.forces.mp", unit.walk(), unit.run(), unit.jump()));
        if (unit.heat() > 0) {
            parts.add(text("GpuBoard.hud.plate.heat", unit.heat()));
        }
        return parts.stream().reduce((line, part) -> text(STATUS, line, part)).orElse("");
    }

    /** The hovered enemy's part: the focus unit's best roll on it while it declares fire, else its distance, or "". */
    private static String hoverDetail(UnitStatus unit, UnitStatus from, GpuFireOrders.Snapshot fire) {
        if (fire.editable()) {
            GpuFireOrders.Badge best = fire.hoverBest();
            if (best == null || best.targetId() != unit.id()) {
                return "";
            }
            return best.reason() == null || best.reason().isEmpty()
                  ? text(BEST, GpuHudKit.shown(best.value()), Math.round(best.odds())) : best.reason();
        }
        boolean measured = from.position() != null && unit.position() != null && from.boardId() == unit.boardId();
        return measured ? text(DISTANCE, from.position().distance(unit.position())) : "";
    }

    /**
     * One unit's plate: its marker, the tag (.plate .tag) or the pip (.plate .pip), and its marks; the marks sit
     * bottom-centred on the unit's head with the marker centred above them, or the marker alone on the head.
     */
    private final class Plate {
        final int id;
        boolean placed;
        final Table tag = new Table();
        /** The Move status overlay's amber dot before the name, and the moved unit's pill after the status words. */
        final Image dot = new Image(ui.skin.getDrawable(DISC));
        final Cell<Image> dotCell;
        final Label pillText = ui.label("", "hud-medium", PILL_SIZE, Color.WHITE);
        final Container<Label> pill = new Container<>(pillText);
        final Cell<Container<Label>> pillCell;
        final Label name = ui.label("", "hud-medium", TEXT_SIZE, Color.WHITE);
        final Label chip = ui.label("", "hud-medium", TEXT_SIZE, Color.WHITE);
        final Cell<Label> chipCell;
        final Label sub = ui.label("", "hud-body", TEXT_SIZE, Color.WHITE);
        final Cell<Label> subCell;
        /** The unit's condition tags after the status words: "SELF-DESTRUCT", "SHUT DOWN", "ABANDONING". */
        final Table conditionTags = new Table();
        final Cell<Table> conditionCell;
        private List<GpuUnitConditions.Condition> conditions = List.of();
        /** The hovered unit's second line: pilot, movement points and heat, then an alert in coral. */
        final Table detailRow = new Table();
        final Label detail = ui.label("", "hud-body", TEXT_SIZE, Color.WHITE);
        final Label alert = ui.label("", "hud-medium", TEXT_SIZE, UiTheme.CORAL);
        final Cell<Label> alertCell;
        final Cell<Table> detailCell;
        final Table attackRow = new Table();
        final Cell<Table> attackCell;
        final Label attackDetail = ui.label("", "hud-medium", 11, UiTheme.TEXT);
        final Cell<Label> attackDetailCell;
        private List<GpuMoveAttack> options = List.of();
        private GpuMoveAttack shownAttack;
        final Pip pip = new Pip();
        final UnitMarks marks = new UnitMarks();
        /** An E(C)CM source's chip, in the marks' row. */
        final Table ecm = new Table();
        final Label ecmText = ui.label("", "hud-medium", TEXT_SIZE, Color.WHITE);
        private Look look;
        private UnitStatus taggedUnit;
        private Move move = Move.NONE;
        private BoardElectronicWarfare.Source ecmSource;

        Plate(int id) {
            this.id = id;
            tag.setName("nameplate-" + id);
            tag.setTouchable(Touchable.childrenOnly);
            tag.pad(PAD_Y, PAD_X, PAD_Y, PAD_X);
            // Each line is its own row, so the wider hover line does not spread the name line's columns apart.
            Table nameRow = new Table();
            nameRow.setTouchable(Touchable.disabled);
            detailRow.setTouchable(Touchable.disabled);
            dot.setColor(UiTheme.AMBER);
            dotCell = nameRow.add((Image) null).size(MOVE_DOT).padRight(5);
            nameRow.add(name).height(LINE_HEIGHT);
            chipCell = nameRow.add(chip).height(LINE_HEIGHT);
            subCell = nameRow.add(sub).height(LINE_HEIGHT);
            conditionCell = nameRow.add((Table) null).height(LINE_HEIGHT);
            pill.pad(0, 4, 0, 4);
            pillCell = nameRow.add((Container<Label>) null).height(LINE_HEIGHT);
            tag.add(nameRow).left().row();
            detailRow.add(detail).height(LINE_HEIGHT);
            alertCell = detailRow.add(alert).height(LINE_HEIGHT);
            detailCell = tag.add(detailRow).left();
            tag.row();
            attackDetail.setTouchable(Touchable.disabled);
            attackDetailCell = tag.add((Label) null);
            tag.row();
            attackRow.setTouchable(Touchable.childrenOnly);
            attackCell = tag.add((Table) null);
            pip.setName("pip-" + id);
            marks.setName("marks-" + id);
            ecm.setName("ecm-" + id);
            ecm.setTouchable(Touchable.disabled);
            ecm.pad(1, 5, 1, 5);
            ecm.add(ecmText).height(LINE_HEIGHT);
        }

        /** Keep the strip centred at its natural width as extra detail grows the plate upwards. */
        void attacks(List<GpuMoveAttack> choices, GpuMoveAttack attack, String blocked) {
            GpuMoveAttack selected = attack != null && choices.contains(attack) ? attack : null;
            if (choices.equals(options) && Objects.equals(shownAttack, selected)
                  && (selected != null || attackDetail.textEquals(blocked))) {
                return;
            }
            if (!choices.equals(options)) {
                options = choices;
                attackRow.clearChildren();
                for (GpuMoveAttack choice : options) {
                    float gap = attackRow.hasChildren() ? 1 : 0;
                    attackRow.add(attackButton(choice)).height(29).padLeft(gap);
                }
                attackCell.setActor(options.isEmpty() ? null : attackRow).padTop(options.isEmpty() ? 0 : 4);
            }
            shownAttack = selected;
            boolean show = selected != null || !blocked.isEmpty();
            Cell<Label> cell = blocked.isEmpty() ? attackDetailCell.center() : attackDetailCell.left();
            cell.setActor(show ? attackDetail : null).padTop(show ? 3 : 0);
            attackDetail.setText(selected == null ? blocked : selected.damage());
            attackDetail.setColor(blocked.isEmpty() ? UiTheme.TEXT : UiTheme.AMBER);
            for (int i = 0; i < options.size(); i++) {
                ((UiButton) attackRow.getCells().get(i).getActor()).pressed(options.get(i).equals(selected));
            }
            tag.pack();
        }

        private UiButton attackButton(GpuMoveAttack attack) {
            Color accent = attack.accent();
            TextButton.TextButtonStyle style = new TextButton.TextButtonStyle();
            style.font = ui.skin.getFont("hud-button");
            style.fontColor = accent;
            style.checkedFontColor = style.downFontColor = style.overFontColor = UiTheme.FILL_INK;
            style.up = new EdgeBox(white, UiTheme.alpha(accent, .08f), UiTheme.alpha(accent, .4f), 1, 1, 1, 1);
            style.checked = style.down = style.over = ui.skin.newDrawable("white", accent);
            UiButton button = new UiButton(ui, "hud");
            button.setName("attack-" + id + "-" + attack.type());
            button.setStyle(style);
            button.pad(0, 9, 0, 9);
            UiKit.Icon icon = ui.icon(attack.icon(), 14, accent);
            button.icons.add(icon);
            icon.setTouchable(Touchable.disabled);
            button.add(icon).size(14).padRight(5);
            button.setText(UiTheme.upper(text("GpuBoard.hud.attack.option", attack.label(), attack.odds())));
            button.getLabel().setTouchable(Touchable.disabled);
            UiKit.size(button.getLabel(), "hud-button", 12);
            button.add(button.getLabel());
            UiKit.onChange(button, () -> source.moves().showAttack(attack, true));
            button.addListener(new InputListener() {
                @Override
                public void enter(InputEvent event, float x, float y, int pointer, Actor fromActor) {
                    if (pointer == -1) {
                        source.moves().showAttack(attack, false);
                    }
                }

                @Override
                public void exit(InputEvent event, float x, float y, int pointer, Actor toActor) {
                    if (pointer == -1) {
                        source.moves().leaveAttack(attack);
                    }
                }
            });
            return button;
        }

        /** Shows the unit's marks, or none for a sensor contact (it has none), a destroyed unit or null. */
        void marks(UnitStatus unit) {
            if (unit == null || unit.destroyed() || !unit.marks().shown()) {
                marks.remove();
                return;
            }
            if (marks.getParent() == null) {
                GpuNameplates.this.marks.addActor(marks);
            }
            marks.set(unit);
        }

        /**
         * Shows the E(C)CM chip of {@code source} in its side's colour (the E(C)CM record's own or enemy field), at 40 %
         * when TacOps ECCM negated its field and with a small "A" for an Angel suite; none for null.
         */
        void ecm(BoardElectronicWarfare.Source source) {
            if (source == null) {
                ecm.remove();
                ecmSource = null;
                return;
            }
            if (ecm.getParent() == null) {
                GpuNameplates.this.marks.addActor(ecm);
            }
            if (source.equals(ecmSource)) {
                return;
            }
            ecmSource = source;
            Look side = source.own() ? Look.FRIEND : Look.ENEMY;
            String kind = text(source.ecm() ? "GpuBoard.hud.plate.ecm" : "GpuBoard.hud.plate.eccm");
            ecmText.setText(source.angel() ? text("GpuBoard.hud.plate.angel", kind) : kind);
            ecmText.setColor(side.text);
            ecm.setBackground(boxes.get(side));
            ecm.getColor().a = source.suppressed() ? .4f : 1;
            ecm.pack();
            ecm.setSize(Math.round(ecm.getWidth()), Math.round(ecm.getHeight()));
        }

        void tag(Look look, String nameText, String subText, UnitStatus unit, String detailText, String alertText,
              Move move, List<GpuUnitConditions.Condition> conditions) {
            pip.remove();
            if (tag.getParent() == null) {
                tags.addActor(tag);
            }
            // The skill string belongs to the immutable status, independent of focus, hover and camera movement.
            String chipText = unit == null ? "" : unit == taggedUnit ? chip.getText() : chip(unit);
            taggedUnit = unit;
            if (look == this.look && name.textEquals(nameText) && sub.textEquals(subText)
                  && chip.textEquals(chipText) && detail.textEquals(detailText) && alert.textEquals(alertText)
                  && move.equals(this.move) && conditions.equals(this.conditions)) {
                return;
            }
            this.look = look;
            this.move = move;
            this.conditions = conditions;
            tag.setBackground(boxes.get(look));
            dotCell.setActor(move.toMove() ? dot : null);
            dotCell.size(move.toMove() ? MOVE_DOT : 0).padRight(move.toMove() ? 5 : 0);
            name.setText(nameText);
            name.setColor(look.text);
            chip.setText(chipText);
            chip.setColor(look.text);
            chipCell.padLeft(nameText.isEmpty() || chipText.isEmpty() ? 0 : GAP);
            sub.setText(subText);
            sub.setColor(look.sub);
            subCell.padLeft(nameText.isEmpty() && chipText.isEmpty() || subText.isEmpty() ? 0 : GAP);
            conditionTags.clearChildren();
            for (GpuUnitConditions.Condition condition : conditions) {
                float gap = conditionTags.hasChildren() ? 4 : 0;
                conditionTags.add(GpuUnitConditions.plateTag(ui, condition, PILL_SIZE)).height(LINE_HEIGHT).padLeft(gap);
            }
            conditionCell.setActor(conditions.isEmpty() ? null : conditionTags);
            conditionCell.padLeft(conditions.isEmpty() || nameText.isEmpty() && chipText.isEmpty()
                  && subText.isEmpty() ? 0 : GAP);
            boolean pilled = !move.pill().isEmpty();
            pillCell.setActor(pilled ? pill : null);
            pillCell.padLeft(pilled ? GAP : 0);
            if (pilled) {
                Color color = new Color(1, 1, 1, 1);
                Color.rgb888ToColor(color, move.rgb());
                pillText.setText(move.pill());
                pillText.setColor(color);
                pill.setBackground(new TextureRegionDrawable(new TextureRegion(white))
                      .tint(UiTheme.alpha(color, PILL_FILL)));
            }
            detail.setText(detailText);
            detail.setColor(look.sub);
            alert.setText(alertText);
            alertCell.padLeft(detailText.isEmpty() || alertText.isEmpty() ? 0 : GAP);
            boolean detailed = !detailText.isEmpty() || !alertText.isEmpty();
            detailCell.setActor(detailed ? detailRow : null);
            detailCell.padTop(detailed ? 1 : 0);
            tag.pack();
            // Whole units keep the one-unit border on the pixel grid, as the browser snaps the box's edges.
            tag.setSize(Math.round(tag.getWidth()), Math.round(tag.getHeight()));
        }

        void pip(Color color, float opacity, boolean toMove) {
            taggedUnit = null;
            tag.remove();
            if (pip.getParent() == null) {
                pips.addActor(pip);
            }
            pip.setColor(color.r, color.g, color.b, opacity);
            pip.toMove(toMove);
        }

        void place(Vector2 head) {
            float bottom = Math.round(head.y);
            Actor shown = marker();
            if (ecm.hasParent()) {
                // Right of the marks' row, or of the marker without marks.
                Actor beside = marks.hasParent() ? marks : shown;
                ecm.setPosition(Math.round(head.x + beside.getWidth() / 2 + MARKS_GAP), bottom);
            }
            if (marks.hasParent()) {
                marks.setPosition(Math.round(head.x - marks.getWidth() / 2), bottom);
                bottom += marks.getHeight() + MARKS_GAP;
            }
            shown.setPosition(Math.round(head.x - shown.getWidth() / 2), bottom);
        }

        /** Keep the roll breakdown clear of the turn header without moving the button under the pointer. */
        void showRamRolls(GpuHud.Inputs inputs, GpuFlightActions.Ram ram) {
            if (!ram.equals(shownRam)) {
                shownRam = ram;
                ramRolls.getActor().setText(ram.rolls());
                ramRolls.pack();
            }
            ramRolls.setVisible(true);
            float width = ramRolls.getWidth();
            float top = tag.getY() + tag.getHeight();
            ramRolls.setPosition(Math.round(tag.getX() + (tag.getWidth() - width) / 2), top);
            if (clear(ramRolls, inputs)) {
                return;
            }
            for (float x : new float[] { tag.getX() + tag.getWidth(), tag.getX() - width }) {
                ramRolls.setPosition(x, top - ramRolls.getHeight());
                if (clear(ramRolls, inputs)) {
                    return;
                }
            }
            var target = new Rectangle(tag.getX(), tag.getY(), tag.getWidth(), tag.getHeight());
            Rectangle aircraft = inputs.view().unitRects().get(id);
            if (aircraft != null) {
                target.merge(aircraft);
            }
            keepVisible(ramRolls, inputs, target);
        }

        void keepExplanationVisible(GpuHud.Inputs inputs, Vector2 head) {
            if (!clear(tag, inputs)) {
                Rectangle target = inputs.view().unitRects().getOrDefault(id, new Rectangle(head.x, head.y, 0, 0));
                keepVisible(tag, inputs, target);
            }
        }

        private boolean clear(Actor actor, GpuHud.Inputs inputs) {
            var box = new Rectangle(actor.getX(), actor.getY(), actor.getWidth(), actor.getHeight());
            return box.x >= 0 && box.y >= 0 && box.x + box.width <= inputs.metrics().width()
                  && box.y + box.height <= inputs.metrics().height()
                  && inputs.panelBounds().stream().noneMatch(box::overlaps);
        }

        private void keepVisible(Actor actor, GpuHud.Inputs inputs, Rectangle target) {
            var screen = new Rectangle(0, 0, inputs.metrics().width(), inputs.metrics().height());
            var card = new GpuCardPlacement.Card(id, actor.getWidth(), actor.getHeight(), target);
            Rectangle clear = GpuCardPlacement.place(List.of(card), screen, inputs.panelBounds(), List.of(target))
                  .get(id);
            actor.setPosition(Math.round(clear.x), Math.round(clear.y));
        }

        /** The shown marker: the tag, else the pip. */
        Actor marker() {
            return tag.getParent() != null ? tag : pip;
        }
    }

    /**
     * The pip: the team-coloured triangle over a soft shadow, drawn from the skin's white texel, with the Move status
     * overlay's amber dot above it while its unit still moves.
     */
    private final class Pip extends Actor {
        private final float[] vertices = new float[20];
        private final Drawable disc = ui.skin.getDrawable(DISC);
        private boolean toMove;

        Pip() {
            setSize(PIP_WIDTH, PIP_HEIGHT);
            setTouchable(Touchable.disabled);
        }

        void toMove(boolean toMove) {
            this.toMove = toMove;
            setHeight(PIP_HEIGHT + (toMove ? MOVE_DOT_GAP + MOVE_DOT : 0));
        }

        @Override
        public void draw(Batch batch, float parentAlpha) {
            Color color = getColor();
            float alpha = color.a * parentAlpha;
            float left = getX();
            float right = left + PIP_WIDTH;
            float top = getY() + PIP_HEIGHT;
            float middle = left + PIP_WIDTH / 2;
            for (int spread = SHADOW.length; spread > 0; spread--) {
                triangle(batch, left - spread, right + spread, top + spread - 1, middle, getY() - spread - 1,
                      Color.toFloatBits(0, 0, 0, SHADOW[spread - 1] * alpha));
            }
            triangle(batch, left, right, top, middle, getY(), Color.toFloatBits(color.r, color.g, color.b, alpha));
            if (toMove) {
                float previous = batch.getPackedColor();
                batch.setColor(UiTheme.AMBER.r, UiTheme.AMBER.g, UiTheme.AMBER.b, parentAlpha);
                disc.draw(batch, middle - MOVE_DOT / 2, top + MOVE_DOT_GAP, MOVE_DOT, MOVE_DOT);
                batch.setPackedColor(previous);
            }
        }

        /** A triangle as a quad whose last two corners meet at the tip. */
        private void triangle(Batch batch, float left, float right, float top, float tipX, float tipY, float color) {
            corner(0, left, top, color);
            corner(5, right, top, color);
            corner(10, tipX, tipY, color);
            corner(15, tipX, tipY, color);
            batch.draw(white, vertices, 0, vertices.length);
        }

        private void corner(int offset, float x, float y, float color) {
            vertices[offset] = x;
            vertices[offset + 1] = y;
            vertices[offset + 2] = color;
            vertices[offset + 3] = .5f;
            vertices[offset + 4] = .5f;
        }
    }

    /**
     * A unit's marks on the tags' fill, as UnitAnnotations draws them: the damage tile, if
     * any, then the armor bar over the structure bar, if the unit has one, each on the label's grey track.
     */
    private final class UnitMarks extends Actor {
        private final Color damage = new Color();
        private final Color armor = new Color();
        private final Color structure = new Color();
        private boolean tile;
        private boolean structureBar;
        private float armorShare;
        private float structureShare;

        UnitMarks() {
            setTouchable(Touchable.disabled);
        }

        void set(UnitStatus unit) {
            GpuBattleStatus.Marks marks = unit.marks();
            tile = marks.damageArgb() != 0;
            structureBar = marks.structureArgb() != 0;
            Color.argb8888ToColor(damage, marks.damageArgb());
            Color.argb8888ToColor(armor, marks.armorArgb());
            Color.argb8888ToColor(structure, marks.structureArgb());
            // A unit without armor at all (ARMOR_NA) shows an empty bar.
            armorShare = Math.max(0, (float) unit.armor());
            structureShare = Math.max(0, (float) unit.structure());
            float content = tile ? Math.max(GpuHudKit.DAMAGE_TILE, bars()) : bars();
            setSize(2 * MARKS_PAD + (tile ? GpuHudKit.DAMAGE_TILE + TILE_GAP : 0) + BAR_LENGTH,
                  2 * MARKS_PAD + content);
        }

        private float bars() {
            return structureBar ? 2 * BAR_HEIGHT + BAR_GAP : BAR_HEIGHT;
        }

        @Override
        public void draw(Batch batch, float parentAlpha) {
            float previous = batch.getPackedColor();
            float alpha = getColor().a * parentAlpha;
            ui.fill(batch, FILL, alpha, getX(), getY(), getWidth(), getHeight());
            float x = getX() + MARKS_PAD;
            if (tile) {
                kit.damageTile(batch, damage, alpha, x, getY() + (getHeight() - GpuHudKit.DAMAGE_TILE) / 2);
                x += GpuHudKit.DAMAGE_TILE + TILE_GAP;
            }
            float top = getY() + (getHeight() + bars()) / 2;
            bar(batch, alpha, x, top - BAR_HEIGHT, armorShare, armor);
            if (structureBar) {
                bar(batch, alpha, x, top - 2 * BAR_HEIGHT - BAR_GAP, structureShare, structure);
            }
            batch.setPackedColor(previous);
        }

        private void bar(Batch batch, float alpha, float x, float y, float share, Color fill) {
            ui.fill(batch, GpuHudKit.LABEL_GREY, alpha, x, y, BAR_LENGTH, BAR_HEIGHT);
            ui.fill(batch, fill, alpha, x, y, BAR_LENGTH * Math.min(share, 1), BAR_HEIGHT);
        }
    }
}
