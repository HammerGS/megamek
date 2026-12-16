/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.awt.event.InputEvent;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.Input;
import com.badlogic.gdx.graphics.g2d.Batch;
import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.math.Rectangle;
import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.scenes.scene2d.Actor;
import com.badlogic.gdx.scenes.scene2d.Group;
import com.badlogic.gdx.scenes.scene2d.Stage;
import com.badlogic.gdx.scenes.scene2d.Touchable;
import com.badlogic.gdx.scenes.scene2d.ui.Container;
import com.badlogic.gdx.scenes.scene2d.ui.Skin;
import com.badlogic.gdx.scenes.scene2d.ui.TextField;
import com.badlogic.gdx.utils.TimeUtils;
import com.badlogic.gdx.utils.viewport.ScreenViewport;
import megamek.client.ui.clientGUI.ClientGUI;
import megamek.client.ui.clientGUI.boardview.NameplateMode;
import megamek.client.ui.design.DesignTokens;
import megamek.client.ui.gdx.UiKit;
import megamek.client.ui.gdx.UiModal;
import megamek.client.ui.panels.phaseDisplay.commands.MoveCommand;
import megamek.client.ui.util.KeyCommandBind;
import megamek.common.board.Coords;
import megamek.common.enums.GamePhase;
import megamek.common.units.Entity;

/**
 * The battle HUD on the render thread (rebuild plan C.4): its Stage, the layout metrics and layers, the
 * components, key dispatch with the Esc chain and the hotkeys, and board-click routing. It presents snapshots and calls
 * the source's existing commands; the client keeps every rule.
 */
final class GpuHud implements GpuBoardHud {
    /** The prototype's spacing between stacked panels. */
    private static final float STACK = 12;
    /** The top of larger overlays and panels beside the right column. */
    private static final float SECOND_ROW = 90;
    private static final float RIGHT_BOTTOM = 70;
    private static final float TOAST_BOTTOM = 232;
    /** The solution card moves beside the right column when the list would keep less than this height. */
    private static final float SOLUTION_ROOM = 430;
    private static final float CONDITIONS_WIDTH = 260;
    private static final float INITIATIVE_WIDTH = 560;
    /**
     * The phase header's greatest share of the window's width, and the least room beside the utilities that keeps it
     * in their row: its phase line and a short turn order.
     */
    private static final float PHASE_SHARE = .6f;
    private static final float PHASE_MIN = 300;
    /**
     * The side panels fade to {@link #FADED} once the camera moved this long, in seconds, over FADE_OUT seconds, and
     * come back over FADE_IN seconds when it stops.
     */
    private static final float GESTURE_DELAY = .15f;
    private static final float FADED = .2f;
    private static final float FADE_OUT = .2f;
    private static final float FADE_IN = .25f;
    /**
     * The binds MegaMek applies without a unit besides its menu bar's ({@link #unitless}): the camera, the chat, the
     * pause, the report keys, the turn timer and the HUD's own panels.
     */
    private static final Set<KeyCommandBind> UNITLESS_BINDS = EnumSet.of(KeyCommandBind.SCROLL_NORTH,
          KeyCommandBind.SCROLL_SOUTH, KeyCommandBind.SCROLL_EAST, KeyCommandBind.SCROLL_WEST,
          KeyCommandBind.CAMERA_ROTATE_LEFT, KeyCommandBind.CAMERA_ROTATE_RIGHT, KeyCommandBind.CAMERA_TILT_UP,
          KeyCommandBind.CAMERA_TILT_DOWN, KeyCommandBind.CAMERA_RESET, KeyCommandBind.CAMERA_FIT_BOARD,
          KeyCommandBind.TOGGLE_CHAT, KeyCommandBind.TOGGLE_CHAT_CMD, KeyCommandBind.PAUSE, KeyCommandBind.UNPAUSE,
          KeyCommandBind.REPORT_KEY_NEXT, KeyCommandBind.REPORT_KEY_PREV, KeyCommandBind.REPORT_KEY_SELECT_NEXT,
          KeyCommandBind.REPORT_KEY_SELECT_PREVIOUS, KeyCommandBind.REPORT_FILTER_KEY_SELECT_NEXT,
          KeyCommandBind.REPORT_KEY_FILTER, KeyCommandBind.EXTEND_TURN_TIMER, KeyCommandBind.BOT_COMMANDS,
          KeyCommandBind.PLAYBACK_TOGGLE, KeyCommandBind.PLAYBACK_PREV,
          KeyCommandBind.PLAYBACK_NEXT, KeyCommandBind.SHOW_NAMEPLATES, KeyCommandBind.UD_GENERAL,
          KeyCommandBind.UD_PILOT, KeyCommandBind.UD_ARMOR, KeyCommandBind.UD_WEAPONS, KeyCommandBind.UD_SYSTEMS,
          KeyCommandBind.UD_EXTRAS, KeyCommandBind.TACTICAL_OVERLAYS);

    /**
     * The prototype's layout sizes for one window, in stage units (its CSS pixels): the gap, the left and right column
     * widths, and the dock, log and target-card widths, with the breakpoints W <= 1500 (compact), W <= 1350 (narrow)
     * and H <= 800 (low height).
     */
    record Metrics(float width, float height, float gap, float left, float right, float dock, float log, float card,
          boolean compact, boolean narrow, boolean lowHeight) {
        static Metrics of(float width, float height) {
            boolean compact = width <= 1500;
            boolean narrow = width <= 1350;
            return new Metrics(width, height, GAP, narrow ? 250 : compact ? 270 : 300,
                  narrow ? 270 : compact ? 290 : 310, narrow ? 500 : compact ? 540 : 580,
                  narrow ? 310 : compact ? 340 : 380, narrow ? 270 : 300, compact, narrow, height <= 800);
        }

        /** The forces grid's width, min(660, W / 2 - 330) and at least the left column. */
        float grid() {
            return Math.max(left, Math.min(660, width / 2 - 330));
        }

        /** The forces list's width: the left column's, as the unit card under it. */
        float forces() {
            return left;
        }
    }

    /**
     * The board view's facts of one frame, by unit id: the view mode and whether the playback still animates; each
     * drawn unit's screen rectangle and label anchor (head) in stage units, y up, left out while its head lies behind
     * the camera; each drawn unit's animated board position in world units; the hovered hex and unit; the height of the ring the view draws on a building
     * floor under the pointer, NaN while the pointer is on the hovered hex's ground (GpuBattleView.hoverTop); and the
     * anchor of each fire target that is no unit, its hex's centre, as a unit's head is its anchor.
     */
    record HudView(boolean tactical, boolean playbackBusy, Map<Integer, Rectangle> unitRects,
          Map<Integer, Vector2> unitHeads, Map<Integer, Vector2> unitPositions, Coords hovered, int hoveredUnit,
          Map<TargetKey, Vector2> targetHeads) {
        static final HudView EMPTY = new HudView(false, false, Map.of(), Map.of(), Map.of(), null, Entity.NONE);

        HudView {
            unitRects = Map.copyOf(unitRects);
            unitHeads = Map.copyOf(unitHeads);
            unitPositions = Map.copyOf(unitPositions);
            targetHeads = Map.copyOf(targetHeads);
        }

        /** The facts while every fire target is a unit. */
        HudView(boolean tactical, boolean playbackBusy, Map<Integer, Rectangle> unitRects,
              Map<Integer, Vector2> unitHeads, Map<Integer, Vector2> unitPositions, Coords hovered, int hoveredUnit) {
            this(tactical, playbackBusy, unitRects, unitHeads, unitPositions, hovered, hoveredUnit, Map.of());
        }

        /** A fire target's anchor: a unit's head, else its hex's; null where the view draws neither. */
        Vector2 head(TargetKey target) {
            return (target.unitId() != Entity.NONE) ? unitHeads.get(target.unitId()) : targetHeads.get(target);
        }
    }

    /**
     * What every component reads in one frame. {@code dialog} is the pending native dialog, or null;
     * {@code panelBounds} are the stage bounds (y up) of the panels the last layout showed, which board labels and
     * target cards keep clear of (the prototype's HUD rectangles).
     */
    record Inputs(GpuBoardSource.Frame frame, HudView view, GpuBoardWindow.DialogRequest dialog,
          GpuBoardSource.UiPreferences preferences, Metrics metrics, List<Rectangle> panelBounds) { }

    /**
     * One hud component: it builds its actor once and shows the snapshots of each frame. Units
     * come from {@link GpuHudState#presentedUnits()} only. The Esc chain calls the {@code cancel()} of the context
     * menu, the dock, the LOS card, the unit sheet, the weapons panel and the modal; every other panel's open state is
     * a {@link GpuHudState} flag that the HUD closes.
     */
    interface Component {
        /** The actor the HUD places in the component's slot and layer. */
        Actor actor();

        /** One frame's snapshots and layout inputs. */
        void update(Inputs inputs);

        /** Frees what the component owns; the HUD calls it once. */
        default void dispose() {
        }
    }

    final Stage stage;
    final GpuHudState state;
    private final GpuBoardSource source;
    private final GpuDeployHeight deployHeight;
    private final GpuHudKit kit;
    private final GpuContextMenu contextMenu;
    /** The popover of an allied bot's waypoint, which a click on its flag opens. */
    private final GpuWaypointPopover waypoint;
    private final GpuLosPanel losPanel;
    /** The board labels draw the leaders to the target cards as the cards placed themselves this frame. */
    private final GpuBoardLabels boardLabels;
    private final GpuTargetCards targetCards;
    private final GpuRecordSheet recordSheet;
    private final GpuWeaponsPanel weapons;
    private final GpuCommandDock dock;
    private final GpuChatPanel chat;
    private final GpuLogPanel log;
    private final GpuModalDialog modal;
    /** The conditions, a strip as wide as its summary while collapsed. */
    private final GpuConditionsCard conditionsCard;
    /** The forces, a rail at the window's edge until expanded. */
    private final GpuForcesPanel forces;
    /** The contacts, a rail at the window's right edge until expanded. */
    private final GpuContactsPanel contacts;
    private final GpuPhaseHeader phaseHeader;
    private final GpuArrivalCues arrivalCues;
    private final GpuIncomingCues incomingCues;
    private final GpuBoardTags boardTags;
    private final GpuBoardTags routeRolls;
    /** The layer of Help, Menu, Players and the tuning panel: a focus in it is that dialog's Esc step. */
    private final Group dialogs;
    private final UiModal centeredDialogs;
    /** The game menu, whose pages Esc steps back through before it closes the menu. */
    private final GpuMenuPanel menu;
    /** Every component, bottom layer first and the developer tuning tool last: the order of updates. */
    private final List<Component> components;
    private final Container<Actor> phaseSlot;
    private final Container<Actor> initiativeSlot;
    private final GpuInitiativeCard initiativeCard;
    private final Container<Actor> conditionsSlot;
    private final Container<Actor> forcesSlot;
    private final Container<Actor> unitSlot;
    private final Container<Actor> otherUnitSlot;
    private final Container<Actor> sheetSlot;
    private final Container<Actor> utilitySlot;
    private final GpuUtilityBar utilities;
    private final Container<Actor> chipSlot;
    private final Container<Actor> hintSlot;
    private final Container<Actor> pickSlot;
    private final Container<Actor> minimapSlot;
    private final Container<Actor> contactsSlot;
    private final Container<Actor> weaponsSlot;
    private final Container<Actor> solutionSlot;
    private final Container<Actor> logSlot;
    private final Container<Actor> dockSlot;
    private final Container<Actor> drawerSlot;
    private final Container<Actor> chatSlot;
    private final Container<Actor> overviewSlot;
    private final Container<Actor> helpSlot;
    private final Container<Actor> menuSlot;
    private final Container<Actor> playersSlot;
    private final Container<Actor> botSlot;
    private final Container<Actor> toastSlot;
    private final Container<Actor> modalSlot;
    /** The Tactical View's north mark: part of the board drawing, under the board labels. */
    private final Container<Actor> northSlot;
    /**
     * The slots that span the window: board labels, target cards, the context menu and the tuning panel. Their Table
     * roots take presses on their widgets only (Touchable.childrenOnly, a Table's default).
     */
    private final List<Container<Actor>> windowSlots;
    /** The prototype's panels and the hint line, whose shown bounds are the frame's panel bounds. */
    private final List<Container<Actor>> panelSlots = new ArrayList<>();
    /** Keys whose press the HUD consumed, so their release is consumed as well. */
    private final Set<Integer> consumedKeys = new HashSet<>();
    private Metrics metrics;
    private float scale = 1;
    private Inputs inputs;
    private int publishedFocus = Entity.NONE;
    private int publishedCard = Entity.NONE;
    private int publishedPeek = Entity.NONE;
    private int publishedOwnCard = Entity.NONE;
    /** The unit the HUD selects once the local turn began (C.5), held while a dialog would drop the command. */
    private int pendingSelect = Entity.NONE;
    /** The key that opened the chat also types a character (Enter's newline) that must not start the message. */
    private boolean swallowTyped;
    /** The camera moves this frame; for how long, in seconds; the side panels' alpha; the last fade's nanoTime. */
    private boolean cameraMoving;
    private float gestureSeconds;
    private float fade = 1;
    private long fadeClock;

    /**
     * Builds the HUD on the render thread. The skin, the batch and the tuning model stay with their owner; the camera
     * is the board view's, which the utilities, minimap, dock, context menu and tuning panel use, and so is the
     * playback {@code history}, which the board feeds and the dock, the log, the labels and the keys review.
     */
    GpuHud(GpuBoardSource source, Skin skin, Batch batch, BoardCamera camera, GpuBoardTuning tuningModel,
          GpuPlaybackHistory history) {
        this.source = source;
        state = new GpuHudState(history);
        kit = new GpuHudKit(skin);
        stage = new Stage(new ScreenViewport(), batch) {
            @Override
            public boolean touchDown(int screenX, int screenY, int pointer, int button) {
                // A press anywhere else ends a text field's or a grip's keyboard focus (rebuild plan A.17 Q1).
                Actor focus = getKeyboardFocus();
                Vector2 point = screenToStageCoordinates(new Vector2(screenX, screenY));
                Actor target = hit(point.x, point.y, true);
                if (focus != null && (target == null || !target.isDescendantOf(focus))) {
                    setKeyboardFocus(null);
                }
                return super.touchDown(screenX, screenY, pointer, button);
            }
        };
        kit.ui.cutTips(stage);
        // The prototype's stacking, bottom to top, with the native modal above everything.
        Group labels = layer();
        Group panels = layer();
        Group overviewLayer = layer();
        Group chatLayer = layer();
        Group popover = layer();
        dialogs = layer();
        centeredDialogs = new UiModal(kit.ui, () -> state.dialog = GpuHudState.Dialog.NONE);
        centeredDialogs.setName("dialog-backdrop");
        dialogs.addActor(centeredDialogs);
        Group toastLayer = layer();
        Group modalLayer = layer();
        // First: the components with unit menus and select lists open this one.
        contextMenu = new GpuContextMenu(kit, source, state, this::select, this::waypointFlag);
        waypoint = new GpuWaypointPopover(kit, source);
        GpuNameplates nameplates = new GpuNameplates(kit, source, state);
        deployHeight = new GpuDeployHeight(source);
        GpuDeployConfirm deployConfirm = new GpuDeployConfirm(kit, source, state, nameplates, deployHeight);
        GpuMoveConfirm moveConfirm = new GpuMoveConfirm(kit, source, state, camera, nameplates, deployHeight);
        targetCards = new GpuTargetCards(kit, source, state, contextMenu);
        losPanel = new GpuLosPanel(kit.ui, stage, source, camera);
        phaseHeader = new GpuPhaseHeader(kit);
        initiativeCard = new GpuInitiativeCard(kit, source, state);
        conditionsCard = new GpuConditionsCard(kit, source, state);
        forces = new GpuForcesPanel(kit, source, state, contextMenu, this::select);
        chat = new GpuChatPanel(kit, source, state);
        GpuTacticalOverlays overlays = new GpuTacticalOverlays(kit, source, state, this::toggleDeploymentOverlay);
        // The unit panel's paperdoll geometry, read once per window (unit panel design 6.2).
        GpuPaperdolls paperdolls = new GpuPaperdolls();
        GpuUnitCard unitCard = new GpuUnitCard(kit, source, state, contextMenu, paperdolls, false);
        GpuUnitCard otherUnitCard = new GpuUnitCard(kit, source, state, contextMenu, paperdolls, true);
        recordSheet = new GpuRecordSheet(kit, source, state, contextMenu, paperdolls);
        GpuTuningPanel tuning = new GpuTuningPanel(kit, source, state, camera, tuningModel);
        GpuUtilityBar utilities = new GpuUtilityBar(kit, source, state, camera, tuningModel, tuning.button(), overlays,
              chat.button(),
              () -> {
                  if (inputs != null) {
                      camera.fit(inputs.frame().scene(), framingLeft(), framingWidth(), framingBottom(), framingTop());
                  }
              });
        GpuHintLine hint = new GpuHintLine(kit, source, state, camera);
        GpuMinimap minimap = new GpuMinimap(kit, source, state, camera);
        contacts = new GpuContactsPanel(kit, source, state, contextMenu, this::select);
        // The guides follow the contacts panel's toggles and open row; hex-anchored labels need the board camera.
        boardLabels = new GpuBoardLabels(kit, source, state, camera, contacts, nameplates);
        weapons = new GpuWeaponsPanel(kit, source, state, contextMenu);
        GpuSolutionCard solution = new GpuSolutionCard(kit, source, state);
        log = new GpuLogPanel(kit, source, state, contextMenu);
        dock = new GpuCommandDock(kit, source, state, camera, contextMenu, deployHeight);
        GpuForceOverview overview = new GpuForceOverview(kit, source, state, contextMenu, this::select);
        GpuHelpDialog help = new GpuHelpDialog(kit, source, state);
        menu = new GpuMenuPanel(kit, source, state);
        GpuPlayersPanel players = new GpuPlayersPanel(kit, state);
        GpuBotSheet bots = new GpuBotSheet(kit, source, state);
        GpuToastStack toasts = new GpuToastStack(kit, source, state);
        modal = new GpuModalDialog(kit, source, state);
        GpuHexTip hexTip = new GpuHexTip(kit, state, contextMenu);
        arrivalCues = new GpuArrivalCues(kit, source, state);
        incomingCues = new GpuIncomingCues(kit, source, state);
        boardTags = new GpuBoardTags(kit, "board-tags");
        routeRolls = new GpuBoardTags(kit, "route-rolls");
        GpuAimDialog aim = new GpuAimDialog(kit, source, state, paperdolls);
        List<Component> parts = new ArrayList<>(List.of(nameplates, deployConfirm, moveConfirm, boardLabels,
              targetCards, losPanel,
              phaseHeader,
              initiativeCard, conditionsCard, forces, unitCard, otherUnitCard, recordSheet, utilities,
              hint,
              minimap, overlays,
              contacts, weapons, solution, log, dock, chat, overview, help, menu, players, bots, contextMenu, waypoint, hexTip, aim,
              toasts, modal, arrivalCues, incomingCues, boardTags, routeRolls));

        // The Tactical View's north mark first: the prototype draws it on the board, under the labels (G4). Then the
        // prototype's #fx strokes (guides, traces, leaders) under every board label, the nameplates included (G8b).
        northSlot = slot(labels, utilities.north());
        // The hex's hover card, the unit panel's hover card and slot popover share the popover layer with the context
        // menu, which opens over them.
        List<Container<Actor>> spanning = new ArrayList<>(List.of(slot(labels, boardTags.actor()),
              slot(labels, boardLabels.fx()),
              // The edges' incoming marks lie on the board, under every unit's label and the move and deploy controls.
              slot(labels, incomingCues.boardActor()),
              slot(labels, nameplates.actor()), slot(labels, boardLabels.actor()), slot(labels, targetCards.actor()), slot(labels, losPanel.actor()),
              // A planned route's rolls over the units' labels, which crowd its hexes in the Tactical View.
              slot(labels, routeRolls.actor()),
              slot(labels, deployConfirm.actor()), slot(labels, moveConfirm.actor()),
              slot(popover, hexTip.actor()), slot(popover, incomingCues.actor()), slot(popover, arrivalCues.actor()),
              slot(popover, unitCard.overlay()),
              slot(popover, otherUnitCard.overlay()),
              slot(popover, recordSheet.overlay()),
              // A hovered roll's breakdown is what the pointer asks for: over the chips and every hover card.
              slot(popover, routeRolls.card()),
              slot(popover, waypoint.actor()),
              slot(popover, contextMenu.actor()), slot(popover, dock.confirmation().actor())));
        // Text over the board: it counts as a panel for the labels' placement, but presses pass through it.
        phaseSlot = slot(panels, phaseHeader.actor()).top().fillX();
        panelSlots.add(phaseSlot);
        conditionsSlot = panel(panels, conditionsCard.actor()).top().left().fillX();
        forcesSlot = panel(panels, forces.actor()).top().left().fillX();
        unitSlot = panel(panels, unitCard.actor()).bottom().left().fillX();
        otherUnitSlot = panel(panels, otherUnitCard.actor()).bottom().right().fillX();
        sheetSlot = panel(panels, recordSheet.actor()).fill();
        utilitySlot = panel(panels, utilities.actor()).top().right();
        chipSlot = panel(panels, utilities.chip()).top();
        minimapSlot = panel(panels, minimap.actor()).top().fillX();
        contactsSlot = panel(panels, contacts.actor()).top().fillX();
        weaponsSlot = panel(panels, weapons.actor()).top().fillX();
        logSlot = panel(panels, log.actor()).top().fillX();
        solutionSlot = panel(panels, solution.actor()).top().fillX();
        initiativeSlot = panel(panels, initiativeCard.actor()).top().fillX();
        // Side panels cover the hint line; it stays centred on the dock at its full width.
        hintSlot = slot(labels, hint.actor());
        panelSlots.add(hintSlot);
        // A hex pick's chip stands on the dock with Done and Cancel, in the hint line's place.
        pickSlot = panel(panels, hint.chip());
        dockSlot = panel(panels, dock.actor()).bottom().fillX();
        // The chat hangs under the utility bar's Chat button, over the right column.
        chatSlot = panel(chatLayer, chat.actor()).fill();
        // The dock's More panel slides out of the dock's right side, over the board beside it.
        drawerSlot = panel(chatLayer, dock.drawer().actor()).fill();
        overviewSlot = panel(overviewLayer, overview.actor()).fill();
        helpSlot = panel(centeredDialogs, help.actor()).fillX();
        menuSlot = panel(centeredDialogs, menu.actor()).fillX();
        playersSlot = panel(centeredDialogs, players.actor()).fillX();
        toastSlot = slot(toastLayer, toasts.actor()).bottom();
        // The modal's window-sized root is its scrim: every press around the dialog lands on it.
        modal.actor().setTouchable(Touchable.enabled);
        modalSlot = slot(modalLayer, modal.actor()).fill();

        // The aimed shot dialog's window-sized scrim over the panels and menus, under the toasts and the native modal.
        spanning.add(slot(dialogs, aim.actor()));
        // The bot sheet stands at the window's right over the panels and the chat, and leaves the board playable.
        botSlot = panel(dialogs, bots.actor()).fill();

        // The developer tuning utility leads the utility bar; its panel places itself.
        // Before release, delete this block, the tuningModel parameter, GpuHudState.Dialog.TUNING and GpuTuningPanel.
        parts.add(tuning);
        spanning.add(slot(dialogs, tuning.actor()));
        // The View popover hangs over the panels, the Tuning panel too.
        spanning.add(slot(dialogs, utilities.popover()));
        this.utilities = utilities;

        components = List.copyOf(parts);
        windowSlots = List.copyOf(spanning);
        // Plain Actors otherwise use their previous size as the minimum and cannot shrink after a UI-scale change.
        windowSlots.forEach(slot -> slot.minSize(0).fill());
        metrics = Metrics.of(stage.getWidth(), stage.getHeight());
    }

    private Group layer() {
        Group layer = new Group();
        layer.setTransform(false);
        layer.setTouchable(Touchable.childrenOnly);
        stage.addActor(layer);
        return layer;
    }

    /** A slot the HUD positions; its own empty area never takes a press meant for the board. */
    private static Container<Actor> slot(Group layer, Actor actor) {
        Container<Actor> slot = new Container<>(actor);
        slot.setTouchable(Touchable.childrenOnly);
        layer.addActor(slot);
        return slot;
    }

    /**
     * A slot for one of the prototype's panels. As there, the panel takes every press on its area, padding included,
     * so none reaches the board below it.
     */
    private Container<Actor> panel(Group layer, Actor actor) {
        actor.setTouchable(Touchable.enabled);
        Container<Actor> slot = slot(layer, actor);
        panelSlots.add(slot);
        return slot;
    }

    /** The window's logical size and the display scale; one stage unit is one prototype CSS pixel. */
    @Override
    public Stage stage() {
        return stage;
    }

    @Override
    public megamek.client.ui.gdx.UiKit uiKit() { return kit.ui; }

    @Override
    public void resize(int width, int height, float displayScale) {
        scale = displayScale;
        ((ScreenViewport) stage.getViewport()).setUnitsPerPixel(1 / displayScale);
        stage.getViewport().update(width, height, true);
        metrics = Metrics.of(stage.getWidth(), stage.getHeight());
        layout();
    }

    /**
     * One frame's snapshots. Applies the frame's state ({@link #updateState}), updates every component and lays them
     * out.
     */
    @Override
    public void update(GpuBoardSource.Frame frame, HudView view, GpuBoardWindow.DialogRequest dialog,
          GpuBoardSource.UiPreferences preferences) {
        // The panels stay where the last layout put them until this frame's layout. A cleared selection presents the
        // local turn without an acting unit (GpuHudState.presented).
        updateState(frame, view.playbackBusy(), dialog);
        inputs = new Inputs(state.presented(frame), view, dialog, preferences, metrics, panelBounds());
        // With the selection cleared no unit is being deployed: no ghost follows the pointer. Nor while the card shows
        // another own unit than the one MegaMek deploys (one that cannot deploy in this turn).
        source.holdDeploymentPreview(state.turnLocked(frame.status()) || inspectingOtherOwn(frame.status()));
        int peek = Entity.NONE;
        if (frame.status().phase().isDeployment()) {
            GpuBattleStatus.UnitStatus hovered = state.presented(view.hoveredUnit());
            if (hovered != null && hovered.side() != GpuBattleStatus.Side.OWN && !hovered.sensorContact()) {
                peek = hovered.id();
            }
        }
        if (peek != publishedPeek) {
            publishedPeek = peek;
            source.setPeekUnit(peek);
        }
        state.peekRecord = source.peekRecord();
        for (Component component : components) {
            component.update(inputs);
        }
        // The leaders run to the cards where the cards placed themselves in this frame (G9).
        boardLabels.cards(targetCards.placed());
        layout();
        fadeForCamera();
        keepModalFocus();
    }

    /** In the local deployment turn, whether the card shows an own unit that is not the one being deployed. */
    private boolean inspectingOtherOwn(GpuBattleStatus.Snapshot status) {
        if (!status.myTurn() || !status.phase().isDeployment() || state.inspected == status.actorId()) {
            return false;
        }
        GpuBattleStatus.UnitStatus unit = state.presented(state.inspected);
        return unit != null && unit.side() == GpuBattleStatus.Side.OWN;
    }

    /** Whether the player pans, orbits or turns the camera this frame; GpuBattleView reports it before the update. */
    @Override
    public void cameraGesture(boolean moving) {
        cameraMoving = moving;
    }

    /**
     * Fades the side panels while the camera moves, so the board around them shows, and brings them back when it
     * stops; the phase header, the dock, the toolbar and the minimap stay.
     */
    private void fadeForCamera() {
        long now = TimeUtils.nanoTime();
        float delta = fadeClock == 0 ? 0 : Math.min(.1f, (now - fadeClock) / 1e9f);
        fadeClock = now;
        gestureSeconds = cameraMoving ? gestureSeconds + delta : 0;
        if (gestureSeconds > GESTURE_DELAY) {
            fade = Math.max(FADED, fade - delta / FADE_OUT);
        } else {
            fade = Math.min(1, fade + delta / FADE_IN);
        }
        for (Container<Actor> slot : List.of(forcesSlot, unitSlot, otherUnitSlot, sheetSlot, conditionsSlot,
              contactsSlot, logSlot, weaponsSlot, solutionSlot, initiativeSlot)) {
            slot.getColor().a = fade;
        }
    }

    /**
     * Applies the focus rule (C.5) and the presented units (C.6) and publishes the focus and card units to the source.
     * They open and close the log and the sheet, and with them the board area between the columns, so the board view
     * applies them before its camera frames the frame; called again with the same frame, it applies nothing twice.
     */
    void updateState(GpuBoardSource.Frame frame, boolean playbackBusy, GpuBoardWindow.DialogRequest dialog) {
        int select = state.update(frame, playbackBusy);
        if (select != Entity.NONE) {
            pendingSelect = select;
        }
        if (pendingSelect != Entity.NONE && (!frame.status().myTurn() || state.focus() != pendingSelect)) {
            // The turn or the focus moved on first.
            pendingSelect = Entity.NONE;
        } else if (pendingSelect != Entity.NONE && dialog == null && !playbackBusy) {
            // Not while a dialog is pending: the source's input guard would drop the command.
            source.selectUnit(pendingSelect);
            pendingSelect = Entity.NONE;
        }
        if (state.focus() != publishedFocus) {
            publishedFocus = state.focus();
            source.setFocusUnit(publishedFocus);
        }
        int card = state.cardUnit();
        if (card != publishedCard) {
            publishedCard = card;
            source.setCardUnit(card);
        }
        int ownCard = state.ownCardUnit();
        if (ownCard != publishedOwnCard) {
            publishedOwnCard = ownCard;
            source.setOwnCardUnit(ownCard);
        }
        boolean damageShown = damagePhase(frame.status()) && state.deployOverlay == GpuHudState.DeployOverlay.DAMAGE;
        if (damageShown && deployOverlayRestore == null
              && GpuBoardActions.menuItem(frame.globalCommands(), ClientGUI.VIEW_TOGGLE_FOV_DARKEN) != null) {
            // The Damage overlay shows the unit's damage only where it sees, so it takes MegaMek's line-of-sight
            // shading while it shows.
            captureDeployOverlay(frame.globalCommands());
            setViewToggle(frame.globalCommands(), ClientGUI.VIEW_TOGGLE_FOV_DARKEN, true);
        } else if (!damageShown && deployOverlayRestore != null) {
            // Off, or out of its phases: the View toggles return to the player's own choice.
            restoreDeployOverlay(frame);
        }
    }

    /** The View items the Damage overlay switches while it shows. */
    private static final List<String> DEPLOY_OVERLAY_ITEMS = List.of(ClientGUI.VIEW_TOGGLE_FOV_DARKEN);

    /**
     * The View toggles' states before the Damage overlay took them over, in the order of {@link #DEPLOY_OVERLAY_ITEMS};
     * null while it has not.
     */
    private boolean[] deployOverlayRestore;

    /**
     * Whether the Expected damage overlay applies: placing units in deployment (past its staging) and in movement,
     * where it helps to choose a hex.
     */
    static boolean damagePhase(GpuBattleStatus.Snapshot status) {
        return status.phase().isDeployment() && !GpuInitiativeCard.staging(status) || status.phase().isMovement();
    }

    /**
     * The Overlays popover's Expected damage: shows the acting unit's expected damage to each hex it sees, or the
     * hovered enemy's; choosing it again clears it. The choice stays from deployment into movement and later rounds.
     */
    void toggleDeploymentOverlay(GpuHudState.DeployOverlay mode) {
        if (inputs == null || !damagePhase(inputs.frame().status())) {
            return;
        }
        state.deployOverlay = state.deployOverlay == mode ? GpuHudState.DeployOverlay.OFF : mode;
    }

    private void captureDeployOverlay(List<BoardScene.Command> commands) {
        deployOverlayRestore = new boolean[DEPLOY_OVERLAY_ITEMS.size()];
        for (int index = 0; index < DEPLOY_OVERLAY_ITEMS.size(); index++) {
            BoardScene.Command item = GpuBoardActions.menuItem(commands, DEPLOY_OVERLAY_ITEMS.get(index));
            deployOverlayRestore[index] = item != null && Boolean.TRUE.equals(item.selected());
        }
    }

    /** The Damage overlay on the board, or null outside its phases and while it was not chosen. */
    GpuHudState.DeployOverlay deploymentOverlay() {
        return inputs != null && damagePhase(inputs.frame().status()) ? state.deployOverlay : null;
    }

    /** Other players' arrivals the board view still marks, before this frame's update. */
    void arrivals(List<GpuArrivalCues.Cue> cues) {
        arrivalCues.cues(cues);
    }

    /** The edges the player's units still walk on from, before this frame's update. */
    void incoming(List<GpuIncomingCues.Cue> cues) {
        incomingCues.cues(cues);
    }

    /** The board's tags on the hexes the camera shows, before this frame's update. */
    void boardTags(List<GpuBoardTags.Tag> tags) {
        boardTags.tags(tags);
    }

    /** The plates of the rolls the planned route needs, before this frame's update. */
    void routeRolls(List<GpuBoardTags.Tag> tags) {
        routeRolls.tags(tags);
    }

    private void restoreDeployOverlay(GpuBoardSource.Frame frame) {
        for (int index = 0; index < DEPLOY_OVERLAY_ITEMS.size(); index++) {
            setViewToggle(frame.globalCommands(), DEPLOY_OVERLAY_ITEMS.get(index), deployOverlayRestore[index]);
        }
        deployOverlayRestore = null;
    }

    /** Ticks or clears a View check item through its own action, when it is available and differs. */
    private static void setViewToggle(List<BoardScene.Command> commands, String actionCommand, boolean on) {
        BoardScene.Command item = GpuBoardActions.menuItem(commands, actionCommand);
        if (item != null && item.enabled() && Boolean.TRUE.equals(item.selected()) != on) {
            item.action().run();
        }
    }

    /**
     * Whether a left press on {@code coords} starts the turning drag of a placement or a move: in the local deployment
     * turn, on the hex where the acting unit was just placed; in the local movement turn, on the end of the planned
     * route, or on the unit while it has none (a walk-on unit on its entry hex included). Outside the planner (a
     * flight, a landed aerospace unit, another gear) it turns while MegaMek's Turn is enabled. A release without a drag
     * stays a click.
     */
    boolean facesFrom(Coords coords) {
        return facesFrom(coords, false);
    }

    /**
     * {@link #facesFrom(Coords)}; a flight turns on the end of its route only while a turn is possible there, and on a
     * hex ahead its velocity still owes where it may turn, which the drag flies it on to first. {@code turning}: a drag
     * that already turned the flight there keeps swinging, as the turn it took may be the only one the hex allows.
     */
    boolean facesFrom(Coords coords, boolean turning) {
        if (inputs == null || coords == null || inputs.dialog() != null || inputs.frame().scene() == null) {
            return false;
        }
        GpuBattleStatus.Snapshot status = inputs.frame().status();
        if (!status.myTurn() || state.turnLocked(status)) {
            return false;
        }
        int actorId = status.actorId();
        if (status.phase().isMovement()) {
            GpuMovePlan.Snapshot plan = inputs.frame().panels().move();
            BoardScene scene = inputs.frame().scene();
            GpuFlight flight = plan.traits().flight();
            // A spheroid in atmosphere turns free in place though MegaMek disables its Turn.
            boolean turnsFree = flight != null && (flight.turnLeft().free() || flight.turnRight().free());
            if (!plan.active() || !plan.facingMatters()
                  || !(plan.planner() || plan.setsUpEntry() || turnEnabled(scene) || turnsFree)) {
                return false;
            }
            if (flight != null) {
                if (flight.owed().stream().anyMatch(owed -> owed.mark() != GpuFlight.Mark.NONE
                      && owed.boardId() == scene.boardId() && coords.equals(owed.coords()))) {
                    return true;
                }
                if (!turning && !flight.turnLeft().able() && !flight.turnRight().able()) {
                    return false;
                }
            }
            if (plan.destination() != null) {
                return coords.equals(plan.destination());
            }
            actorId = plan.entityId();
        } else if (!status.phase().isDeployment()) {
            return false;
        }
        GpuBattleStatus.UnitStatus actor = GpuHudState.unit(status, actorId);
        return actor != null && coords.equals(actor.position()) && (!status.phase().isDeployment() || actor.turns())
              && actor.boardId() == inputs.frame().scene().boardId();
    }

    /** Whether MegaMek's Turn command is enabled now, which turns a unit the planner leaves to MegaMek. */
    private static boolean turnEnabled(BoardScene scene) {
        String turn = MoveCommand.MOVE_TURN.getCmd();
        return scene.commands().stream().anyMatch(command -> command.id().equals(turn) && command.enabled());
    }

    /** Whether deployment turns the unit it places: a press-drag aims it, and the hints say so. */
    boolean deployTurns() {
        if (inputs == null) {
            return true;
        }
        GpuBattleStatus.Snapshot status = inputs.frame().status();
        GpuBattleStatus.UnitStatus actor = GpuHudState.unit(status, status.actorId());
        return actor == null || actor.turns();
    }

    /**
     * Turns the placed unit toward {@code coords}, as MegaMek's Shift+click in deployment does; in movement the plan
     * turns the route's end (G9, at the MP the turn costs), and a walk-on unit's bare entry without spending MP.
     */
    void faceToward(Coords coords) {
        faceToward(null, coords);
    }

    /** {@link #faceToward(Coords)} in a drag from {@code from}: a flight's hex ahead flies it there and turns there. */
    void faceToward(Coords from, Coords coords) {
        if (coords == null) {
            return;
        }
        if (inputs != null && inputs.frame().status().phase().isMovement()) {
            BoardScene scene = inputs.frame().scene();
            if (scene != null) {
                source.moves().faceToward(from, coords, scene.boardId());
            }
            return;
        }
        source.hover(coords, InputEvent.SHIFT_DOWN_MASK);
        source.click(coords, false, InputEvent.SHIFT_DOWN_MASK);
    }

    /** Holds deployment's ghost on {@code hex}, turned to {@code facing}, while a press-drag aims it. */
    void pinPlacement(Coords hex, int facing) {
        source.pinDeploymentPreview(hex, facing);
    }

    /** The deployment ghost follows the pointer again. */
    void unpinPlacement() {
        source.unpinDeploymentPreview();
    }

    /**
     * Ctrl+wheel: steps the placed unit's height by {@code amountY} notches, the deploying unit's or the walk-on unit's
     * setting up its entry; false while it has no height choice.
     */
    boolean wheelHeight(float amountY) {
        if (inputs == null) {
            return false;
        }
        GpuBattleStatus.Snapshot status = inputs.frame().status();
        boolean free = status.myTurn() && !state.turnLocked(status) && inputs.dialog() == null && !state.overview;
        int unitId = !free ? -1 : status.phase().isDeployment() ? status.actorId()
              : status.phase().isMovement() ? inputs.frame().panels().move().entityId() : -1;
        // The movement plan's choice exists only while the unit sets up its entry (MovementDisplay.entryHeights).
        return deployHeight.wheel(unitId, amountY);
    }

    /** Only the highest modal owns focus, including file pickers above a pending game prompt. */
    private void keepModalFocus() {
        UiModal active = UiModal.active(stage);
        if (active == modal.actor()) { modal.focus(); }
        else if (active != null) { active.focus(); }
    }

    /** The stage bounds (y up) of the shown panels, as the last layout placed them. */
    List<Rectangle> panelBounds() {
        List<Rectangle> bounds = new ArrayList<>();
        for (Container<Actor> slot : panelSlots) {
            if (shown(slot)) {
                slot.validate();
                Actor panel = slot.getActor();
                bounds.add(new Rectangle(slot.getX() + panel.getX(), slot.getY() + panel.getY(), panel.getWidth(),
                      panel.getHeight()));
            }
        }
        return List.copyOf(bounds);
    }

    /** Draws the HUD over the board. The kit's sprite masks follow the units, reports and toasts of the snapshots. */
    @Override
    public void draw() {
        Set<BoardScene.Pixels> sprites = new HashSet<>();
        if (inputs != null) {
            state.presentedUnits().stream().map(GpuBattleStatus.UnitStatus::icon).forEach(sprites::add);
            inputs.frame().status().units().stream().map(GpuBattleStatus.UnitStatus::icon).forEach(sprites::add);
            sprites.addAll(inputs.frame().reports().icons().values());
            inputs.frame().panels().toasts().toasts().stream().map(GpuToasts.Toast::icon).forEach(sprites::add);
            sprites.remove(null);
        }
        kit.update(sprites);
        stage.getViewport().apply();
        stage.act(Math.min(Gdx.graphics.getDeltaTime(), .1f));
        stage.draw();
    }

    /** True over a HUD widget, and everywhere while a dialog is pending (its scrim takes every press). */
    @Override
    public boolean hit(int x, int y) {
        if (inputs != null && inputs.dialog() != null) {
            return true;
        }
        Vector2 point = stage.screenToStageCoordinates(new Vector2(x, y));
        return stage.hit(point.x, point.y, true) != null;
    }

    /** True over the minimap's canvas, which a drag moves the camera on (the prototype's grab pointer). */
    @Override
    public boolean dragsCamera(int x, int y) {
        Vector2 point = stage.screenToStageCoordinates(new Vector2(x, y));
        Actor target = stage.hit(point.x, point.y, true);
        return target != null && "minimap-canvas".equals(target.getName());
    }

    @Override
    public boolean isTextEditing() {
        return stage.getKeyboardFocus() instanceof TextField;
    }

    private boolean centeredDialogOpen() {
        return state.dialog == GpuHudState.Dialog.HELP || state.dialog == GpuHudState.Dialog.MENU
              || state.dialog == GpuHudState.Dialog.PLAYERS;
    }

    @Override
    public boolean isModal() {
        return otherModal() != null || centeredDialogOpen() || inputs != null && inputs.dialog() != null;
    }

    /**
     * The stage's open modal unless it is the centred dialogs' or the pending dialog's layer: the HUD state opens and
     * closes those two, and their layers only follow it at the next update, so a closed dialog holds no key a frame
     * longer.
     */
    private UiModal otherModal() {
        UiModal active = UiModal.active(stage);
        return active == centeredDialogs || active == modal.actor() ? null : active;
    }

    /**
     * A key press (C.4), with its libGDX code and its AWT code and modifiers. Returns true when the HUD consumed it;
     * the board view then neither moves the camera nor forwards it to Swing. The order: a pending dialog takes every
     * key; the CANCEL bind runs the Esc chain; a focused text field takes every other key; a focused grip or menu gets
     * the key first; then the hotkeys.
     */
    @Override
    public boolean keyDown(int key, int awt, int modifiers) {
        swallowTyped = false;
        UiModal active = otherModal();
        if (active != null) {
            active.focus(); stage.keyDown(key); consumedKeys.add(key); return true;
        }
        boolean consumed = inputs != null && dispatch(key, binds(awt, modifiers));
        if (consumed) {
            consumedKeys.add(key);
        }
        return consumed;
    }

    private boolean dispatch(int key, Set<KeyCommandBind> binds) {
        if (inputs.dialog() != null) {
            // The modal's controls handle Enter and the arrows; CANCEL presses its cancel button.
            if (binds.contains(KeyCommandBind.CANCEL)) {
                modal.cancel();
            } else {
                stage.keyDown(key);
            }
            return true;
        }
        if (binds.contains(KeyCommandBind.GAME_MENU)) {
            state.toggle(GpuHudState.Dialog.MENU);
            stage.setKeyboardFocus(null);
            return true;
        }
        if (centeredDialogOpen()) {
            if (binds.contains(KeyCommandBind.CANCEL)) {
                // The menu's pages go back one at a time; Esc on its first page, or over another dialog, closes it
                if (state.dialog != GpuHudState.Dialog.MENU || !menu.back()) {
                    state.dialog = GpuHudState.Dialog.NONE;
                    stage.setKeyboardFocus(null);
                }
            } else if (binds.contains(KeyCommandBind.KEY_BINDS)) {
                state.toggle(GpuHudState.Dialog.HELP);
            } else {
                centeredDialogs.focus();
                stage.keyDown(key);
            }
            return true;
        }
        if (binds.contains(KeyCommandBind.CANCEL) && dock.cancel()) {
            return true;
        }
        if (binds.contains(KeyCommandBind.CANCEL)) {
            return escape() || state.turnLocked(inputs.frame().status());
        }
        Actor focus = stage.getKeyboardFocus();
        if (focus instanceof TextField) {
            stage.keyDown(key);
            return true;
        }
        // A focused grip reorders on Alt+Up/Down and an open menu takes its navigation keys.
        return focus != null && stage.keyDown(key) || hotkey(binds, focus != null);
    }

    /**
     * True when the release belongs to a press the HUD consumed. Releasing the nameplate key ends the nameplates,
     * whatever other modifier is still held, unless the key toggles them.
     */
    @Override
    public boolean keyUp(int key, int awt) {
        if (inputs != null && !toggledNameplates() && inputs.preferences().binds().stream()
              .anyMatch(bind -> bind.command() == KeyCommandBind.SHOW_NAMEPLATES && bind.keyCode() == awt)) {
            state.allNameplates = false;
        }
        stage.keyUp(key);
        return consumedKeys.remove(key);
    }

    /** A typed character; true while a text field or a pending dialog takes the keyboard. */
    @Override
    public boolean keyTyped(char character) {
        if (swallowTyped) {
            swallowTyped = false;
            return true;
        }
        boolean typing = isTextEditing() || isModal();
        return stage.keyTyped(character) || typing;
    }

    /** The window lost the focus: no key is held any more. */
    @Override
    public void focusLost() {
        if (!toggledNameplates()) {
            state.allNameplates = false;
        }
        consumedKeys.clear();
        losPanel.dismiss();
        // A modal Swing dialog blocks the input, so a press held now never sees its release.
        stage.cancelTouchFocus();
    }

    /** The nameplate key toggles every nameplate instead of showing them while it is held. */
    private boolean toggledNameplates() {
        return inputs != null && inputs.preferences().nameplates() == NameplateMode.TOGGLE;
    }

    private Set<KeyCommandBind> binds(int awt, int modifiers) {
        return binds(inputs.preferences().binds(), awt, modifiers);
    }

    /**
     * The commands of {@code binds}, the key bindings the client captured on the Swing thread, that a key press with
     * the AWT code and modifiers {@code awt} and {@code modifiers} invokes.
     */
    static Set<KeyCommandBind> binds(List<GpuBoardSource.Bind> binds, int awt, int modifiers) {
        Set<KeyCommandBind> matched = EnumSet.noneOf(KeyCommandBind.class);
        for (GpuBoardSource.Bind bind : binds) {
            if (KeyCommandBind.matches(bind.keyCode(), bind.modifiers(), awt, modifiers)) {
                matched.add(bind.command());
            }
        }
        return matched;
    }

    /**
     * The Esc chain (C.4), one step per press: a running hex pick ends without its order (it can run beside an open
     * sheet), what is open closes, then a pending action is dropped (the
     * armed weapon, the route, the chosen physical attack; MegaMek's own movement, aerospace and the other gears the
     * planner leaves to it, gets CANCEL while its display has a path, gear or hex pick to drop), then the inspected
     * unit goes, a running playback skips to its results as the dock's Skip does, and the selection clears as the
     * card's close button clears it. With nothing left, the Menu opens, as a game's Esc does. CANCEL never reaches
     * FIRING, TARGETING, OFFBOARD or PHYSICAL, where it would clear the declared attacks.
     */
    private boolean escape() {
        // A row dragged in a list (attacks or weapons) goes home first.
        if (targetCards.cancelDrag() || recordSheet.cancelDrag() || weapons.cancelDrag()) {
            return true;
        }
        if (utilities.closeView()) {
            return true;
        }
        GamePhase phase = inputs.frame().status().phase();
        Actor focus = stage.getKeyboardFocus();
        // A popover's content holds the focus while it is open; its owner's step closes it. So do the list of an open
        // Help, Menu or Players dialog and the tuning panel's choice list: the dialog's step closes it with them.
        boolean inDialog = focus != null && state.dialog != GpuHudState.Dialog.NONE && focus.isDescendantOf(dialogs);
        if (focus != null && !inDialog && !focus.isDescendantOf(contextMenu.actor())
              && !focus.isDescendantOf(waypoint.actor())
              && !focus.isDescendantOf(dock.drawer().actor())
              && !focus.isDescendantOf(recordSheet.overlay())) {
            stage.setKeyboardFocus(null);
        } else if (contextMenu.back() || waypoint.back() || dock.drawer().close()) {
            return true;
        } else if (picking(inputs)) {
            // A pick runs beside an open sheet (the bot sheet's strategic hexes): Esc cancels it before the sheet.
            source.players().endPick(false);
        } else if (state.dialog != GpuHudState.Dialog.NONE) {
            state.dialog = GpuHudState.Dialog.NONE;
            if (inDialog) {
                stage.setKeyboardFocus(null);
            }
        } else if (state.overview) {
            state.overview = false;
        } else if (state.chatOpen) {
            state.chatOpen = false;
        } else if (losPanel.cancel() || recordSheet.cancel()) {
            // The sheet's step: its popover, the expanded weapon row, then the sheet (U3).
            return true;
        } else if (weapons.cancel()) {
            return true;
        } else if (planning(inputs) && unloadPick(inputs) != null) {
            // A unit's hex pick beside the carrier closes first; the unit stays aboard.
            source.moves().cancelUnloadPick();
        } else if (planning(inputs) && (!inputs.frame().panels().move().route().isEmpty()
              || transportPlanned(inputs.frame().panels().move()))) {
            source.moves().clearRoute();
        } else if (planning(inputs) && inputs.frame().panels().move().walkedOn()) {
            // Like MegaMek's Esc: the route goes first, then the walk-on unit's placement.
            source.moves().withdrawWalkOn();
        } else if (!state.turnLocked(inputs.frame().status()) && dock.clearPlacement()) {
            // Deployment: the placed unit goes back off the board, as the X over it does.
            return true;
        } else if (dock.releaseChosen()) {
            return true;
        } else if (ramming(inputs)) {
            // A flight's ram: Esc leaves the pick, or disarms the ram, where CANCEL would clear the whole flight.
            source.moves().leaveRam();
        } else if (swingMovement(inputs)) {
            return false;
        } else if (state.inspected != Entity.NONE) {
            state.inspected = Entity.NONE;
        } else if (state.selectedLance() != null) {
            state.clearLance();
        } else if (!phase.isEndReport() && state.history.running()) {
            state.history.skip();
        } else if (state.ownCardUnit() != Entity.NONE) {
            state.clearSelection();
        } else {
            state.dialog = GpuHudState.Dialog.MENU;
        }
        return true;
    }

    /** The local movement turn of a flight that picks its ram's target or has one armed. */
    private static boolean ramming(Inputs inputs) {
        GpuMovePlan.Snapshot move = inputs.frame().panels().move();
        GpuFlight flight = move.traits().flight();
        GpuFlightActions.Ramming ramming = (flight == null) ? GpuFlightActions.Ramming.NONE
              : flight.actions().ramming();
        return inputs.frame().status().myTurn() && inputs.frame().status().phase().isMovement() && move.active()
              && (ramming.picking() || ramming.armed() != null);
    }

    /**
     * The local movement turn outside the planner (G20) while MegaMek's own movement display has a path, gear or hex
     * pick to drop: its CANCEL takes Esc.
     */
    private static boolean swingMovement(Inputs inputs) {
        GpuMovePlan.Snapshot move = inputs.frame().panels().move();
        return inputs.frame().status().myTurn() && inputs.frame().status().phase().isMovement() && move.active()
              && !move.planner() && move.cancellable();
    }

    /**
     * The local movement turn of a unit the HUD plans for. Other movement (aerospace, vector movement, charge or DFA
     * gears; plan A.7 G20) keeps MegaMek's own keys, CANCEL and board tool. The hint line and the hex menu read it too.
     */
    static boolean planning(Inputs inputs) {
        GpuBattleStatus.Snapshot status = inputs.frame().status();
        return status.myTurn() && status.phase().isMovement() && inputs.frame().panels().move().planner();
    }

    /**
     * A bot order picks hexes (its HexTargetPicker runs): a left board click picks a hex, the Done key ends the pick
     * with the order and Esc without it. The hint line reads it too.
     */
    /** Whether a hex pick takes the board's left clicks, so no press starts a turning or placing drag. */
    boolean picking() {
        return inputs != null && picking(inputs);
    }

    static boolean picking(Inputs inputs) {
        return inputs.frame().panels().players().pick() != null;
    }

    /**
     * The C.4 hotkey table; binds it does not list stay with the camera and Swing. The targeting display's phases
     * (TARGETING, OFFBOARD) keep MegaMek's own keys and board tool, as its turn has no native orders (lead decision
     * D1). The physical attack keys PHYS_PUNCH, PHYS_KICK and PHYS_PUSH stay MegaMek's too: with the native dialogs,
     * which skip the physical "To hit" question, they declare their attack at once.
     */
    private boolean hotkey(Set<KeyCommandBind> binds, boolean focused) {
        GpuBattleStatus.Snapshot status = inputs.frame().status();
        GamePhase phase = status.phase();
        boolean moving = planning(inputs);
        boolean locked = state.turnLocked(status);
        boolean firing = status.myTurn() && phase.isFiring() && !locked;
        GpuMovePlan.Mode mode = binds.contains(KeyCommandBind.MOVE_MODE_WALK) ? GpuMovePlan.Mode.WALK
              : binds.contains(KeyCommandBind.MOVE_MODE_RUN) ? GpuMovePlan.Mode.RUN
              : binds.contains(KeyCommandBind.MOVE_MODE_JUMP) ? GpuMovePlan.Mode.JUMP : null;
        int framed = status.actorId() != Entity.NONE ? status.actorId() : state.inspected;
        if (state.logOpen() && log.key(binds)) {
            // The report keys (REPORT_KEY_NEXT and the like) find and filter in the open log.
            return true;
        }
        if (binds.contains(KeyCommandBind.SHOW_NAMEPLATES)) {
            // Alt with a focused grip belongs to the grip's reordering.
            if (!toggledNameplates()) {
                state.allNameplates = !focused;
            } else if (!focused) {
                state.allNameplates = !state.allNameplates;
            }
        } else if (binds.contains(KeyCommandBind.ROUND_REPORT)) {
            state.toggleLog();
        } else if (binds.contains(KeyCommandBind.KEY_BINDS)) {
            state.toggle(GpuHudState.Dialog.HELP);
        } else if (binds.contains(KeyCommandBind.BOT_COMMANDS)) {
            state.botCommandsKey(inputs.frame().panels().bots());
        } else if (binds.contains(KeyCommandBind.LOS_SETTING)) {
            // View > Ruler / LOS Tool opens the native measurement panel.
            BoardScene.Command ruler = GpuBoardActions.menuItem(inputs.frame().globalCommands(),
                  ClientGUI.VIEW_LOS_SETTING);
            if (ruler != null && ruler.enabled()) {
                ruler.action().run();
            }
        } else if (binds.contains(KeyCommandBind.UNIT_OVERVIEW) || binds.contains(KeyCommandBind.FORCE_DISPLAY)) {
            state.overview = !state.overview;
        } else if (binds.contains(KeyCommandBind.UNIT_DISPLAY)) {
            // With the overview open, the key closes it and shows the sheet (unit panel design 12).
            state.recordOpen = state.overview || !state.recordOpen;
            state.overview = false;
        } else if (sheetTab(binds) != null) {
            GpuRecordSheet.show(state, sheetTab(binds));
        } else if (binds.contains(KeyCommandBind.TACTICAL_OVERLAYS)) {
            utilities.toggleOverlays();
        } else if (binds.contains(KeyCommandBind.TOGGLE_CHAT) && shown(initiativeSlot) && !locked) {
            // While the initiative card is up, Enter answers it as its Continue does.
            if (!initiativeCard.proceed()) {
                dock.main();
            }
        } else if (binds.contains(KeyCommandBind.TOGGLE_CHAT) || binds.contains(KeyCommandBind.TOGGLE_CHAT_CMD)) {
            state.chatOpen = true;
            chat.focus();
            // The "/" of TOGGLE_CHAT_CMD starts the message; the character of TOGGLE_CHAT (Enter's newline) does not.
            swallowTyped = !binds.contains(KeyCommandBind.TOGGLE_CHAT_CMD);
        } else if (binds.contains(KeyCommandBind.DONE) && picking(inputs)) {
            source.players().endPick(true);
        } else if (binds.contains(KeyCommandBind.DONE)) {
            // The dock's main action, as its form has it: none in the chat form of a locked turn; in a report the
            // playback's skip, which a running playback (a locked turn) still offers.
            dock.main();
        } else if (binds.contains(KeyCommandBind.NEXT_UNIT) || binds.contains(KeyCommandBind.PREV_UNIT)) {
            if (inputs.view().playbackBusy()) { return true; }
            // MegaMek's next or previous unit becomes the selected one, also when it is the current unit again.
            state.restoreSelection();
            return false;
        } else if (moving && mode != null) {
            source.moves().setMode(mode);
        } else if (moving && (binds.contains(KeyCommandBind.TURN_LEFT) || binds.contains(KeyCommandBind.TURN_RIGHT))) {
            source.moves().turn(binds.contains(KeyCommandBind.TURN_LEFT) ? -1 : 1);
        } else if (status.myTurn() && phase.isDeployment() && !locked && deployTurns()
              && (binds.contains(KeyCommandBind.TURN_LEFT) || binds.contains(KeyCommandBind.TURN_RIGHT))) {
            // The placed unit turns as its arrows turn it; MegaMek ignores a unit not placed yet.
            source.turnPlaced(status.actorId(), binds.contains(KeyCommandBind.TURN_LEFT) ? -1 : 1);
        } else if (firing
              && (binds.contains(KeyCommandBind.TWIST_LEFT) || binds.contains(KeyCommandBind.TWIST_RIGHT))) {
            dock.twist(binds.contains(KeyCommandBind.TWIST_LEFT) ? -1 : 1);
        } else if (moving && binds.contains(KeyCommandBind.UNDO_LAST_STEP)) {
            source.moves().undo();
        } else if (firing && binds.contains(KeyCommandBind.UNDO_LAST_STEP)) {
            source.fire().removeLast();
        } else if (moving && binds.contains(KeyCommandBind.CLEAR_ORDERS)) {
            source.moves().clearRoute();
        } else if (firing && binds.contains(KeyCommandBind.CLEAR_ORDERS)) {
            dock.clearOrders();
        } else if (phase.isReport() && binds.contains(KeyCommandBind.PLAYBACK_TOGGLE)) {
            state.history.togglePaused();
        } else if (phase.isReport()
              && (binds.contains(KeyCommandBind.PLAYBACK_PREV) || binds.contains(KeyCommandBind.PLAYBACK_NEXT))) {
            state.history.step(binds.contains(KeyCommandBind.PLAYBACK_PREV) ? -1 : 1);
        } else if (!phase.isReport() && binds.contains(KeyCommandBind.CENTER_ON_SELECTED) && framed != Entity.NONE) {
            source.locateUnit(framed);
        } else {
            // MegaMek gets the rest, but with the selection cleared in the local turn only the binds of no unit.
            return locked && !binds.stream().allMatch(GpuHud::unitless);
        }
        return true;
    }

    /**
     * Whether MegaMek may get {@code bind} while the player cleared the selection in the local turn: its menu bar's
     * binds and {@link #UNITLESS_BINDS} act on no unit. Every other bind stays with the HUD, so MegaMek's current unit
     * never acts.
     */
    private static boolean unitless(KeyCommandBind bind) {
        return bind.isMenuBar || UNITLESS_BINDS.contains(bind);
    }

    /** The unit sheet's tab of the Unit Display's keys F1 to F6 ({@code UD_GENERAL} to {@code UD_EXTRAS}), or null. */
    private static GpuHudState.SheetTab sheetTab(Set<KeyCommandBind> binds) {
        for (GpuHudState.SheetTab tab : GpuHudState.SheetTab.values()) {
            if (binds.contains(tab.key)) {
                return tab;
            }
        }
        return null;
    }

    /**
     * A press on the board, outside every panel; GpuBattleView calls it on every board pointer-down, before a drag
     * pans or orbits. As a press outside them in the prototype, it ends a keyboard focus and closes the open menu.
     */
    @Override
    public void boardPress() {
        if (inputs != null && inputs.dialog() == null) {
            stage.setKeyboardFocus(null);
            contextMenu.cancel();
            waypoint.cancel();
        }
    }

    /**
     * A short board click (C.4) on {@code coords} and the unit {@code unitId} picked there ({@code Entity.NONE} for
     * none), at screen pixel ({@code x}, {@code y}), with the world height of the terrain the pointer hit
     * ({@code pointedZ}; NaN on a unit, or in the Tactical View). A right click opens the context menu and never
     * changes orders; Alt opens the native LOS ruler at the pointed height, and a plain left
     * click ends a measurement waiting for its second point with that measurement's modifier;
     * while a bot order picks hexes, a left click picks one. A left click that takes no unit, on an allied bot's
     * waypoint flag the Bot orders overlay shows, opens its popover. Any other left
     * click takes the unit {@link #clickedUnit} gives.
     */
    void boardClick(Coords coords, int unitId, int button, int modifiers, int x, int y, float pointedZ) {
        boardClick(coords, unitId, button, modifiers, x, y, pointedZ, false);
    }

    /**
     * The click, which as the second of a double click ({@code doubleClick}) also sends what it did in the local turn:
     * the unit it placed in deployment, the route it plotted in the movement planner.
     */
    void boardClick(Coords coords, int unitId, int button, int modifiers, int x, int y, float pointedZ,
          boolean doubleClick) {
        if (inputs == null || inputs.dialog() != null || coords == null || inputs.frame().scene() == null) {
            return;
        }
        int clickModifiers = GpuBoardSource.isMeasurement(modifiers) ? modifiers
              : modifiers | inputs.frame().panels().los().pending();
        if (button == Input.Buttons.RIGHT) {
            Vector2 point = stage.screenToStageCoordinates(new Vector2(x, y));
            contextMenu.open(coords, unitId, point.x, point.y, pointedZ);
        } else if (button == Input.Buttons.LEFT && GpuBoardSource.isMeasurement(clickModifiers)) {
            source.measure(coords, clickModifiers, pointedZ);
        } else if (button == Input.Buttons.LEFT && picking(inputs)) {
            source.players().pickHex(coords);
        } else if (button == Input.Buttons.LEFT) {
            int clicked = clickedUnit(coords, unitId);
            GpuBots.Waypoint flag = clicked == Entity.NONE ? waypointFlag(coords) : null;
            if (flag != null) {
                Vector2 point = stage.screenToStageCoordinates(new Vector2(x, y));
                GpuBots.BotRow bot = inputs.frame().panels().bots().bots().stream()
                      .filter(row -> row.id() == flag.botId()).findFirst().orElseThrow();
                waypoint.open(flag, bot.phaseLines(), point.x, point.y);
            } else {
                leftClick(coords, GpuHudState.unit(inputs.frame().status(), clicked), modifiers, pointedZ,
                      doubleClick);
            }
        }
    }

    /**
     * The allied bot's waypoint whose flag a left click on {@code coords} edits, or a left drag from it moves: while the
     * Bot orders overlay shows the flags, outside the local movement plan, whose clicks plot the move. Null for none.
     */
    GpuBots.Waypoint waypointFlag(Coords coords) {
        if (inputs == null || inputs.dialog() != null || coords == null || inputs.frame().scene() == null) {
            return null;
        }
        GpuBots.Snapshot bots = inputs.frame().panels().bots();
        if (bots == null || !inputs.preferences().overlays().botOrders() || planning(inputs) || picking(inputs)) {
            return null;
        }
        return bots.waypointAt(coords, inputs.frame().scene().boardId());
    }

    /** The end of a drag from {@code flag}'s waypoint: the units go by {@code to} instead. */
    void moveWaypoint(GpuBots.Waypoint flag, Coords to) {
        if (to != null && !to.equals(flag.hex())) {
            waypoint.cancel();
            source.botOrders().moveWaypoint(flag.botId(), flag.units(), flag.guideId(), flag.index(), flag.hex(), to);
        }
    }

    /**
     * The unit a left click with this pick takes, which the board view's hover shows too (its cursor, outline, tag and
     * route preview): the unit {@link #boardUnit} gives, or the next of its hex's units ({@link #cycled}).
     */
    int clickedUnit(Coords coords, int unitId) {
        int taken = boardUnit(coords, unitId);
        return taken == Entity.NONE || inputs == null ? taken : cycled(coords, taken);
    }

    /** The open hex pick of a unit to set down beside its carrier, or null. */
    private static GpuTransport.Pick unloadPick(Inputs inputs) {
        GpuTransport transport = inputs.frame().panels().move().traits().transport();
        return (transport == null) ? null : transport.pick();
    }

    /** Whether the plan loads or unloads anyone where its route ends. */
    private static boolean transportPlanned(GpuMovePlan.Snapshot move) {
        GpuTransport transport = move.traits().transport();
        return (transport != null) && transport.planned();
    }

    /**
     * The unit a left click with this pick takes before a stack's turn ({@link #clickedUnit}). In the local planning
     * turn it is none, so the click plans the move there as in an empty hex, on a hex of the plan's envelope, the legal
     * end hexes the board highlights on the actor's board, other than the actor's own hex: a unit's model there as
     * well as the ground; on a transport the actor can board ({@link GpuMovePlan.Snapshot#mounts}); and on a hex
     * around a carrier picked for a unit to set down in. Otherwise it is the picked unit, which a click selects or
     * inspects.
     */
    int boardUnit(Coords coords, int unitId) {
        if (unitId == Entity.NONE || coords == null || inputs == null || inputs.frame().scene() == null
              || !planning(inputs) || state.turnLocked(inputs.frame().status())) {
            return unitId;
        }
        GpuTransport.Pick pick = unloadPick(inputs);
        if ((pick != null) && (pick.open().contains(coords) || pick.blocked().containsKey(coords))) {
            return Entity.NONE;
        }
        GpuMovePlan.Snapshot move = inputs.frame().panels().move();
        GpuBattleStatus.Snapshot status = inputs.frame().status();
        GpuBattleStatus.UnitStatus actor = GpuHudState.unit(status, status.actorId());
        boolean destination = actor != null && actor.boardId() == inputs.frame().scene().boardId()
              && move.envelope().containsKey(coords) && !coords.equals(actor.position());
        return destination || move.mounts().contains(unitId) ? Entity.NONE : unitId;
    }

    /**
     * The unit a left click on {@code coords} takes instead of the picked {@code unitId}: while the unit the HUD shows
     * as taken (the fire orders' focused target, else the card's unit) stands in that hex, the next of the hex's units
     * after it, so repeated clicks on a stack select, inspect or focus its units in turn.
     * Only units the status lists take part, not the wrecks the board draws too, and while a click focuses
     * targets (the local FIRING turn) no sensor contact, which it cannot focus.
     */
    private int cycled(Coords coords, int unitId) {
        GpuBattleStatus.Snapshot status = inputs.frame().status();
        boolean aiming = status.myTurn() && status.phase().isFiring() && !state.turnLocked(status);
        List<Integer> stack = GpuContextMenu.stack(inputs.frame().scene(), coords).stream().filter(id -> {
            GpuBattleStatus.UnitStatus unit = GpuHudState.unit(status, id);
            return unit != null && !(aiming && unit.sensorContact());
        }).toList();
        for (int shown : new int[] { inputs.frame().panels().fire().focus().key().unitId(), state.cardUnit() }) {
            int at = shown == Entity.NONE ? -1 : stack.indexOf(shown);
            if (at >= 0) {
                return stack.get((at + 1) % stack.size());
            }
        }
        return unitId;
    }

    /**
     * Left click by phase: the HUD's own gestures during the local turn, MegaMek's board tool for everything else of
     * that turn, and the selection rule outside it, as for a unit row. A double click's second click then confirms the
     * route it plotted (Confirm move) or deploys the unit it placed (Deploy), when the route or the unit ends there.
     */
    private void leftClick(Coords coords, GpuBattleStatus.UnitStatus unit, int modifiers, float pointedZ,
          boolean doubleClick) {
        GpuBattleStatus.Snapshot status = inputs.frame().status();
        GpuHudData data = inputs.frame().panels();
        GamePhase phase = status.phase();
        boolean own = unit != null && unit.side() == GpuBattleStatus.Side.OWN;
        boolean shift = (modifiers & InputEvent.SHIFT_DOWN_MASK) != 0;
        boolean control = (modifiers & InputEvent.CTRL_DOWN_MASK) != 0;
        if (!status.myTurn() || state.turnLocked(status)) {
            // Outside the local turn, and in it with the selection cleared: a unit is selected or inspected, a hex
            // does nothing.
            if (unit != null) {
                select(unit.id());
            }
        } else if (source.strategic()) {
            // SBF: a left click is MegaMek's board click on the hex, a formation's too
            source.click(coords, false, modifiers);
        } else if (planning(inputs)) {
            if (shift) {
                source.moves().faceToward(coords, inputs.frame().scene().boardId());
            } else if (!control && dock.layMineAt(coords)) {
                // The open mine form took the click on the hex its mine goes in.
                return;
            } else if (unit == null || control) {
                source.moves().planTo(coords, inputs.frame().scene().boardId(), control, pointedZ);
                if (doubleClick) {
                    source.moves().confirmAt(coords, inputs.frame().scene().boardId());
                }
            } else {
                select(unit.id());
            }
        } else if (phase.isFiring() && shift) {
            // Shift+click twists the torso toward the hex, also one a unit stands in, as MegaMek's Shift+click does
            // (FiringDisplay.hexMoused): it selects and targets nothing, and the armed weapon stays armed.
            source.hover(coords, modifiers);
            source.click(coords, false, modifiers);
        } else if (phase.isFiring() && unit != null) {
            if (!own) { state.inspected = unit.id(); }
            if (own) {
                select(unit.id());
            } else if (unit.sensorContact()) {
                // Not targetable (H19): the fire orders refuse it with their toast, and the armed weapon stays armed.
                source.fire().focusTarget(TargetKey.unit(unit.id()));
            } else {
                GpuContextMenu.focusTarget(source, state, TargetKey.unit(unit.id()));
            }
        } else if (phase.isFiring()) {
            // A hex: MegaMek's board click chooses its target, a building or a wooded hex too, and the armed weapon
            // fires at it once, as at an enemy.
            source.hover(coords, modifiers);
            source.fire().clickHex(coords, modifiers, state.armedWeapon);
            state.armedWeapon = -1;
        } else if (phase.isPhysical() && unit != null) {
            if (own) {
                select(unit.id());
            } else {
                state.inspected = unit.id();
                if (data.physical().adjacentTargets().contains(unit.id())) {
                    source.physical().target(unit.id());
                }
            }
        } else if (phase.isDeployment() && inspectingOtherOwn(status)) {
            // The card shows an own unit that cannot deploy in this turn: a click places nothing, so MegaMek's current
            // unit is not placed unseen; a unit there is selected or inspected.
            if (unit != null) {
                select(unit.id());
            }
        } else if (phase.isMovement() && shift && data.move().active() && data.move().traits().flight() != null) {
            // A flight turns toward the hex at its route's end, a spheroid in atmosphere too, whose MegaMek Turn (and
            // so its Shift+click) is disabled though it turns free.
            source.moves().faceToward(coords, inputs.frame().scene().boardId());
        } else {
            // Deployment, the targeting display's phases (D1), non-planner movement and every other tool of the turn.
            if (unit != null && !own) { state.inspected = unit.id(); }
            source.hover(coords, modifiers);
            source.click(coords, false, modifiers);
            if (doubleClick && phase.isDeployment()) {
                source.deployAt(coords);
            }
        }
    }

    /**
     * The one selection rule (the prototype's app.js selectUnit), for board clicks and for the unit rows, cards and
     * menus of the components: an own unit that can act now in the local MOVEMENT, FIRING, TARGETING, OFFBOARD or
     * PHYSICAL turn is selected through that phase's command (the fire orders' in FIRING, the display's own selection
     * elsewhere). Outside the local turn, where MegaMek selects nothing, an own unit becomes the focus (C.5), which the
     * card and the panels show as the selected unit. Any other unit is inspected.
     * Selecting ends an inspection and a cleared selection (the card's ✕); selecting the acting unit again posts
     * nothing, so its plan stays, unless the selection was cleared.
     */
    void select(int unitId) {
        GpuBattleStatus.Snapshot status = inputs == null ? GpuBattleStatus.Snapshot.EMPTY : inputs.frame().status();
        GpuBattleStatus.UnitStatus unit = GpuHudState.unit(status, unitId);
        if (unit == null) {
            return;
        }
        state.clearLance();
        if (inputs.view().playbackBusy()) {
            state.inspected = unitId;
            return;
        }
        if (unit.side() == GpuBattleStatus.Side.OWN && !status.myTurn()) {
            state.restoreSelection();
            state.inspected = Entity.NONE;
            state.pick(unitId);
            return;
        }
        if (GpuDeployment.unpickable(status, unit)) {
            return;
        }
        boolean ready = acts(status, unit);
        // Only a selection ends a cleared one; an inspected unit leaves it cleared. With the selection cleared the
        // presented status has no actor, so MegaMek selects even its current unit again, afresh.
        state.inspected = ready ? Entity.NONE : unitId;
        if (ready) {
            state.restoreSelection();
        }
        if (ready && unitId != status.actorId()) {
            if (status.phase().isFiring()) {
                source.fire().selectUnit(unitId);
            } else {
                source.selectUnit(unitId);
            }
        }
    }

    /**
     * Whether {@link #select} makes the unit the actor: an own unit that can act now in the local DEPLOYMENT, MOVEMENT,
     * FIRING, TARGETING, OFFBOARD or PHYSICAL turn. The unit menus offer "Select" for it and "Inspect" for any other.
     */
    static boolean acts(GpuBattleStatus.Snapshot status, GpuBattleStatus.UnitStatus unit) {
        GamePhase phase = status.phase();
        return status.myTurn() && unit.side() == GpuBattleStatus.Side.OWN && unit.canActNow()
              && (phase.isFiring() || phase.isMovement() || phase.isPhysical() || phase.isTargeting()
              || phase.isOffboard() || phase.isDeployment());
    }

    @Override
    public float framingLeft() { return (2 * metrics.gap() + leftWidth()) * scale; }

    @Override
    public float framingWidth() {
        return Math.max(1, (metrics.width() - 4 * metrics.gap() - leftWidth() - rightWidth()) * scale);
    }

    /** The left column's width: the grid's while the unit sheet is open (unit panel design 3.6). */
    private float leftWidth() {
        return GpuRecordSheet.open(state) && !state.overview ? metrics.grid() : metrics.left();
    }

    /** The right column's width: the log's while it is open (r1 3.15). */
    private float rightWidth() {
        return state.logOpen() ? metrics.log() : metrics.right();
    }

    /**
     * Places every slot as the prototype's CSS and layout() do (r1 section 2), from the metrics and the current
     * content sizes. Panels of the middle area stack below the top row's panels they would overlap and stay above
     * the dock; the tactical chip hides when the top row has no room for it (the pressed Tactical-view utility shows
     * the mode).
     */
    private void layout() {
        if (inputs == null) {
            return;
        }
        Metrics m = metrics;
        float width = m.width();
        float height = m.height();
        float gap = m.gap();
        boolean logOpen = state.logOpen();
        boolean weaponsOpen = !logOpen && inputs.frame().panels().fire().active();
        // The forces overview covers both columns and the middle; what lies under it is hidden, where the prototype
        // blurs it (shot 12).
        boolean covered = state.overview;
        GpuBattleStatus.Snapshot shownStatus = inputs.frame().status();
        // The deployment order before the first deployment: no unit can act yet, so it shows no force or unit panel,
        // only the order card, which carries its own Continue.
        boolean staging = GpuInitiativeCard.staging(shownStatus);
        // Every initiative card carries its own Continue and names the phase, so the dock, the phase header and the
        // conditions wait for the board.
        boolean initiative = GpuInitiativeCard.showing(shownStatus);
        unitSlot.setVisible(!covered && !staging);
        otherUnitSlot.setVisible(!covered && !staging);
        phaseSlot.setVisible(!initiative);
        conditionsSlot.setVisible(!initiative);
        // In deployment the dock carries Deploy, Clear and the placed unit's height, with the same pair over the
        // placed unit as a shortcut. A game of bots only keeps its Pause and Continue there, also below the card.
        dockSlot.setVisible(!initiative || inputs.frame().panels().players().pause().offered());
        // A hex pick shows in its chip, with Done and Cancel, in the hint line's place.
        boolean picking = picking(inputs);
        hintSlot.setVisible(!covered && !m.narrow() && !picking);
        pickSlot.setVisible(!covered && picking);
        initiativeSlot.setVisible(!covered);
        forcesSlot.setVisible(!covered && !staging);
        boolean sheet = GpuRecordSheet.open(state) && !covered;
        sheetSlot.setVisible(sheet);
        minimapSlot.setVisible(!covered && inputs.preferences().minimapEnabled());
        logSlot.setVisible(!covered && logOpen);
        weaponsSlot.setVisible(!covered && weaponsOpen);
        solutionSlot.setVisible(!covered && weaponsOpen);
        // The contacts: the Forces panel lists only the player's side, so this panel lists the rest while it is on.
        contactsSlot.setVisible(!covered && !logOpen && !weaponsOpen && inputs.preferences().contactsEnabled());
        chatSlot.setVisible(state.chatOpen);
        overviewSlot.setVisible(state.overview);
        helpSlot.setVisible(state.dialog == GpuHudState.Dialog.HELP);
        menuSlot.setVisible(state.dialog == GpuHudState.Dialog.MENU);
        playersSlot.setVisible(state.dialog == GpuHudState.Dialog.PLAYERS);
        botSlot.setVisible(state.dialog == GpuHudState.Dialog.BOTS);
        centeredDialogs.setBounds(0, 0, width, height);
        centeredDialogs.open(centeredDialogOpen());
        modalSlot.setVisible(inputs.dialog() != null);
        windowSlots.forEach(slot -> slot.setBounds(0, 0, width, height));
        modalSlot.setBounds(0, 0, width, height);

        float utilityWidth = utilitySlot.getPrefWidth();
        float utilityLeft = width - gap - utilityWidth;
        float utilityHeight = utilitySlot.getPrefHeight();
        place(utilitySlot, utilityLeft, gap, utilityWidth, utilityHeight);

        // Top centre: the phase header, as wide as its turn order needs, at most PHASE_SHARE of the window, between the
        // columns and clear of the utilities on both sides of the centre (the user's design of 2026-11-14). Where the
        // utilities leave less than PHASE_MIN beside them, it lies below their row.
        float phaseLeft = 2 * gap + leftWidth();
        float phaseRight = width - 2 * gap - rightWidth();
        float phaseRoom = Math.min(width * PHASE_SHARE, phaseRight - phaseLeft);
        float besideUtilities = 2 * (utilityLeft - STACK - width / 2);
        boolean phaseBelow = besideUtilities < PHASE_MIN;
        if (!phaseBelow) {
            phaseRight = Math.min(phaseRight, utilityLeft - STACK);
            phaseRoom = Math.min(Math.min(phaseRoom, besideUtilities), phaseRight - phaseLeft);
        }
        float phaseTop = phaseBelow ? utilityHeight + 2 * gap : gap;
        float phaseWidth = Math.min(phaseRoom, phaseSlot.getPrefWidth());
        place(phaseSlot, centred(phaseWidth, phaseLeft, phaseRight), phaseTop, phaseWidth, height(phaseSlot));
        float phaseBottom = shown(phaseSlot) ? phaseTop + phaseSlot.getHeight() : 0;

        // Left column: forces from the top (below the utilities where they reach over it) to the unit card. While the
        // unit sheet is open (unit panel design 3.3) the forces shrink to their strip, the card to its mini form, and
        // the sheet fills the column between them at the grid's width; it does not move the dock.
        float cardHeight = height(unitSlot);
        place(unitSlot, gap, height - gap - cardHeight, m.left(), cardHeight);
        float forcesWidth = m.forces();
        float forcesTop = utilityLeft < m.left() + 2 * gap ? utilityHeight + 2 * gap : gap;
        float forcesBottom = cardHeight > 0 ? height - gap - cardHeight - STACK : height - gap;
        // The list and its rail are as tall as their units, within the column; the rows scroll past that.
        float forcesHeight = sheet ? height(forcesSlot) : Math.min(height(forcesSlot), forcesBottom - forcesTop);
        float shownForcesWidth = forces.folded() ? GpuForcesPanel.RAIL_WIDTH : forcesWidth;
        place(forcesSlot, gap, forcesTop, shownForcesWidth, forcesHeight);
        float sheetTop = forcesTop + forcesHeight + STACK;
        place(sheetSlot, gap, sheetTop, m.grid(), forcesBottom - sheetTop);

        // The secondary inspector reserves the bottom of the right column before its other panels are sized.
        float otherCardHeight = height(otherUnitSlot);
        place(otherUnitSlot, width - gap - m.right(), height - gap - otherCardHeight, m.right(), otherCardHeight);
        float rightReserve = gap + (otherCardHeight > 0 ? otherCardHeight + STACK : 0);
        // Right column: utilities, minimap, contacts / weapons / log, solution card, secondary inspector.
        float rightStart = gap + utilityHeight + gap;
        float minimapHeight = height(minimapSlot);
        float columnMinimum = shown(weaponsSlot) ? weapons.minimumHeight()
              : shown(logSlot) ? logSlot.getMinHeight() + 60
              : shown(contactsSlot) ? contactsSlot.getMinHeight() + 40 : 0;
        if (columnMinimum > 0 && minimapHeight > 0) {
            // Keep the panel's controls and one list row usable above the inspector, even in a short window.
            minimapHeight = Math.min(minimapHeight, height - rightStart - gap - rightReserve - columnMinimum);
            if (minimapHeight < minimapSlot.getMinHeight()) {
                minimapSlot.setVisible(false);
                minimapHeight = 0;
            }
        }
        place(minimapSlot, width - gap - m.right(), rightStart, m.right(), minimapHeight);
        float rightWidth = rightWidth();
        float rightTop = minimapHeight > 0 ? rightStart + minimapHeight + gap : rightStart;
        float solutionHeight = height(solutionSlot);
        boolean beside = solutionHeight > 0
              && height - rightTop - rightReserve - solutionHeight - STACK < SOLUTION_ROOM;
        float rightBottom = height - rightReserve - (solutionHeight > 0 && !beside ? solutionHeight + STACK : 0);
        for (Container<Actor> column : List.of(contactsSlot, weaponsSlot, logSlot)) {
            // The contacts fold to their rail at the window's edge, as the forces do at the other.
            float columnWidth = column == contactsSlot && contacts.folded() ? GpuForcesPanel.RAIL_WIDTH : rightWidth;
            place(column, width - gap - columnWidth, rightTop, columnWidth, rightBottom - rightTop);
        }
        place(solutionSlot, width - gap - m.right(), height - rightReserve - solutionHeight, m.right(),
              solutionHeight);

        // The bot sheet: a small dialog's width at the window's right, from under the utility bar to the bottom edge.
        float botWidth = Math.min(DesignTokens.shipped().size().get("dialog.sm"), width - 2 * gap);
        place(botSlot, width - gap - botWidth, rightStart, botWidth, Math.max(0, height - rightStart - gap));

        // Middle band between the columns: the dock along the bottom edge (battle HUD layout, zone 2), centred in the
        // window and clear of whatever reaches its height at either side: the unit card, or the forces list and the
        // open unit sheet without one; the other unit's card, a right-column panel or the bot sheet. The hint line and
        // a pick's chip stand above it.
        float bandLeft = gap + Math.max(sheet ? m.grid() : forcesWidth, m.left()) + gap;
        float bandRight = width - gap - rightWidth - gap;
        float dockHeight = height(dockSlot);
        float dockTop = height - gap - dockHeight;
        float dockLeft = gap;
        for (Container<Actor> side : List.of(unitSlot, forcesSlot, sheetSlot)) {
            if (shown(side) && side.getHeight() > 0 && side.getY() < gap + dockHeight) {
                dockLeft = Math.max(dockLeft, side.getX() + side.getWidth() + gap);
            }
        }
        float dockRight = width - gap;
        for (Container<Actor> side : List.of(otherUnitSlot, contactsSlot, weaponsSlot, logSlot, solutionSlot,
              botSlot)) {
            if (shown(side) && side.getHeight() > 0 && side.getY() < gap + dockHeight) {
                dockRight = Math.min(dockRight, side.getX() - gap);
            }
        }
        float dockWidth = Math.max(0, Math.min(m.dock(), dockRight - dockLeft));
        float dockX = staging ? centred(dockWidth, 0, width) : centred(dockWidth, dockLeft, dockRight);
        place(dockSlot, dockX, dockTop, dockWidth, dockHeight);
        float pickHeight = height(pickSlot);
        // The chat: the right column's width, from under the utility bar, as tall as its grip chose within the window.
        float chatWidth = Math.max(m.right(), rightWidth);
        float chatHeight = chat.height(height - rightStart - rightReserve);
        place(chatSlot, width - gap - chatWidth, rightStart, chatWidth, chatHeight);
        float hintWidth = hintSlot.getPrefWidth();
        float hintHeight = hintSlot.getPrefHeight();
        float hintBottom = gap + (dockHeight > 0 ? dockHeight + STACK : 0);
        float hintX = dockSlot.getX() + (dockSlot.getWidth() - hintWidth) / 2;
        place(hintSlot, hintX, height - hintBottom - hintHeight, hintWidth, hintHeight);
        float pickWidth = Math.min(pickSlot.getPrefWidth(), dockWidth);
        place(pickSlot, dockSlot.getX() + (dockWidth - pickWidth) / 2, dockTop - STACK - pickHeight,
              pickWidth, pickHeight);
        // The More panel, sized to its commands: right of the dock, up to the window edge, or up to the right column
        // while one of its panels reaches down beside the dock. It takes the columns that room holds, no more than the
        // dock's height needs, and grows upward from the dock's bottom when they need more rows. Without room for one
        // column there, it lies above the dock, at most the dock's width and right-aligned under More, only as tall as
        // its rows, and grows upward over the hint line.
        GpuMoreDrawer drawer = dock.drawer();
        drawerSlot.setVisible(shown(dockSlot));
        if (!drawerSlot.isVisible() || isModal()) {
            drawer.close();
        }
        boolean rightColumn = shown(contactsSlot) || shown(weaponsSlot) || shown(logSlot) || shown(solutionSlot)
              || shown(otherUnitSlot);
        float drawerX = dockSlot.getX() + dockSlot.getWidth() + STACK;
        float drawerRight = rightColumn ? bandRight + gap : width - gap;
        int besideColumns = Math.min(drawer.columnsFor(drawerRight - drawerX), drawer.columnsAt(dockHeight));
        // A short drawer can fit below the minimap, but a taller one must fit to its left or above the dock.
        if (besideColumns > 0 && shown(minimapSlot)
              && overlapsHorizontally(minimapSlot, drawerX, drawer.widthFor(besideColumns))
              && gap + Math.max(dockHeight, drawer.height(besideColumns)) + STACK > minimapSlot.getY()) {
            besideColumns = Math.min(besideColumns,
                  drawer.columnsFor(minimapSlot.getX() - drawerX - STACK));
        }
        drawer.above(besideColumns == 0);
        if (besideColumns > 0) {
            float drawerHeight = Math.min(Math.max(dockHeight, drawer.height(besideColumns)), dockTop + dockHeight - gap);
            place(drawerSlot, drawerX, dockTop + dockHeight - drawerHeight, drawer.widthFor(besideColumns),
                  drawerHeight);
        } else {
            float room = Math.max(0, dockTop - STACK - gap);
            int columns = Math.max(1, Math.min(drawer.columnsFor(dockWidth),
                  drawer.columnsAt(Math.min(dockHeight, room))));
            float aboveHeight = Math.min(drawer.height(columns), room);
            float aboveWidth = drawer.widthFor(columns);
            place(drawerSlot, dockSlot.getX() + dockSlot.getWidth() - aboveWidth, dockTop - STACK - aboveHeight,
                  aboveWidth, aboveHeight);
        }

        // Top row: the conditions card beside the left column (the sheet's width while it is open), below the phase
        // header where they would meet; the tactical chip centred under the header.
        float conditionsX = gap + leftWidth() + STACK;
        // A narrow window has no space beside the toolbar; keep the card usable in the middle band below it.
        boolean conditionsBelow = conditionsX + CONDITIONS_WIDTH + STACK > utilityLeft;
        float conditionsRight = conditionsBelow ? bandRight : utilityLeft - STACK;
        float conditionsWidth = Math.max(0, Math.min(CONDITIONS_WIDTH, conditionsRight - conditionsX));
        if (!state.conditionsExpanded) {
            conditionsWidth = conditionsCard.stripWidth(conditionsWidth);
        }
        float conditionsTop = conditionsBelow ? rightStart : gap;
        if (overlapsHorizontally(phaseSlot, conditionsX, conditionsWidth) && shown(phaseSlot)) {
            conditionsTop = Math.max(conditionsTop, phaseBottom + STACK);
        }
        place(conditionsSlot, conditionsX, conditionsTop, conditionsWidth, height(conditionsSlot));
        float chipLeft = Math.max(gap + leftWidth(), shown(conditionsSlot) ? conditionsX + conditionsWidth : 0) + STACK;
        float chipRight = width - gap - rightWidth() - STACK;
        float chipWidth = chipSlot.getPrefWidth();
        float chipX = centred(chipWidth, chipLeft, chipRight);
        float chipTop = Math.max(gap, phaseBottom + STACK);
        // Without the phase header (initiative) a narrow window's utility bar reaches over the chip's place.
        if (overlapsHorizontally(utilitySlot, chipX, chipWidth)) {
            chipTop = Math.max(chipTop, utilityHeight + 2 * gap);
        }
        chipSlot.setVisible(chipRight - chipLeft >= chipWidth);
        place(chipSlot, chipX, chipTop, chipWidth, height(chipSlot));
        // The north mark stays centred under the chip's place, whether or not the chip has room (G4).
        float northWidth = northSlot.getPrefWidth();
        place(northSlot, (width - northWidth) / 2,
              Math.max(GpuUtilityBar.NORTH_TOP, chipTop + chipSlot.getPrefHeight() + STACK), northWidth,
              northSlot.getPrefHeight());

        float initiativeWidth = Math.min(INITIATIVE_WIDTH, bandRight - bandLeft);
        float initiativeX = centred(initiativeWidth, bandLeft, bandRight);
        // The initiative card is a beat between phases, answered before play goes on: it stands in the window's middle.
        float initiativeTop = Math.max(gap, (height - height(initiativeSlot)) / 2);

        // Panels of the middle area, each below what it would overlap; one without room for its minimum is hidden.
        stack(initiativeSlot, initiativeX, initiativeTop, initiativeWidth,
              List.of(utilitySlot, phaseSlot, conditionsSlot, chipSlot));
        if (beside) {
            stack(solutionSlot, width - gap - 2 * m.right() - STACK, SECOND_ROW, m.right(),
                  List.of(phaseSlot, conditionsSlot, chipSlot));
        }

        // Overlays: forces overview, centred dialogs and toasts. The overview ends above the dock, whose status says
        // why the unit commands wait while it is open.
        float overviewBottom = Math.max(RIGHT_BOTTOM, gap + dockHeight + STACK);
        place(overviewSlot, gap, SECOND_ROW, width - 2 * gap, height - SECOND_ROW - overviewBottom);
        float dialogWidth = Math.min(UiKit.DIALOG_WIDTH, width - 2 * gap);
        // The game menu is the lobby's, a column of buttons as wide as its dialog there
        float menuWidth = Math.min(DesignTokens.shipped().size().get("dialog.sm"), width - 2 * gap);
        for (Container<Actor> dialog : List.of(helpSlot, menuSlot, playersSlot)) {
            float dialogHeight = Math.min(height(dialog), height - UiKit.DIALOG_MARGIN);
            float shownWidth = dialog == menuSlot ? menuWidth : dialogWidth;
            place(dialog, (width - shownWidth) / 2, (height - dialogHeight) / 2, shownWidth, dialogHeight);
        }
        float toastWidth = Math.min(GpuToastStack.MAX_WIDTH, width - 2 * gap);
        // Toasts stand above the dock, which grows with its rows and notes
        float toastBottom = Math.max(TOAST_BOTTOM, gap + dockHeight + STACK);
        place(toastSlot, (width - toastWidth) / 2, SECOND_ROW, toastWidth, height - SECOND_ROW - toastBottom);
        dockSlot.validate();
        dock.layoutConfirmation(width, height);
    }

    /**
     * Places a panel of the middle area at {@code top}, or below every shown panel of {@code above} it overlaps, and
     * keeps it above the dock, hint line and a pick's chip where they share columns and above the prototype's bottom margin
     * elsewhere. A panel with less room than its minimum height (a scrolling panel's header) is hidden for the frame:
     * its slot would keep that minimum and spill over the dock.
     */
    private void stack(Container<Actor> slot, float x, float top, float width, List<Container<Actor>> above) {
        float height = metrics.height();
        for (Container<Actor> other : above) {
            if (shown(other) && overlapsHorizontally(other, x, width)) {
                top = Math.max(top, height - other.getY() + STACK);
            }
        }
        float bottom = height - RIGHT_BOTTOM;
        for (Container<Actor> below : List.of(dockSlot, hintSlot, pickSlot, otherUnitSlot)) {
            if (shown(below) && overlapsHorizontally(below, x, width)) {
                bottom = Math.min(bottom, height - below.getY() - below.getHeight() - STACK);
            }
        }
        if (shown(slot) && bottom - top < slot.getMinHeight()) {
            slot.setVisible(false);
        }
        place(slot, x, top, width, Math.min(height(slot), bottom - top));
    }

    private static boolean overlapsHorizontally(Actor actor, float x, float width) {
        return x < actor.getX() + actor.getWidth() && actor.getX() < x + width;
    }

    /** Centred in the window when that fits between {@code left} and {@code right}, else as close as it can. */
    private float centred(float width, float left, float right) {
        return MathUtils.clamp((metrics.width() - width) / 2, left, right - width);
    }

    /** Places a slot by its distance from the window's top, as the prototype's CSS does. */
    private void place(Container<Actor> slot, float x, float top, float width, float height) {
        slot.setBounds(x, metrics.height() - top - Math.max(0, height), width, Math.max(0, height));
    }

    /** The slot's content height, or zero while the HUD or the component hides it. */
    private static float height(Container<Actor> slot) {
        return shown(slot) ? slot.getPrefHeight() : 0;
    }

    private static boolean shown(Container<Actor> slot) {
        return slot.isVisible() && slot.getActor() != null && slot.getActor().isVisible();
    }

    @Override
    public void dispose() {
        components.forEach(Component::dispose);
        stage.dispose();
        kit.dispose();
    }
}
