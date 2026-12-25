/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import megamek.client.ui.clientGUI.boardview.BoardTactical;
import megamek.client.ui.util.KeyCommandBind;
import megamek.common.board.Coords;
import megamek.common.enums.GamePhase;
import megamek.common.units.Entity;

/**
 * The HUD's cross-component view state on the render thread (rebuild plan B.3, C.5, C.6): what hotkeys, buttons and
 * several components change or read together. It is presentation only and never game state; everything else a view
 * shows lives in the component that shows it.
 */
final class GpuHudState {
    /**
     * The centred panels and the bot sheet; opening one closes the others (Help closes Menu, Players and Tuning). The
     * bot sheet stands at the right and leaves the board playable.
     */
    enum Dialog { NONE, HELP, MENU, PLAYERS, TUNING, BOTS }

    /** Deployment's overlay; OFF shows none. */
    enum DeployOverlay { DAMAGE, OFF }

    /**
     * The unit sheet's tabs with the Unit Display's keys that open them, F1 to F6 (unit panel design 5.1). SYSTEMS is
     * a Mek's critical table and every other unit's systems.
     */
    enum SheetTab {
        STATUS(KeyCommandBind.UD_GENERAL), CREW(KeyCommandBind.UD_PILOT), ARMOR(KeyCommandBind.UD_ARMOR),
        WEAPONS(KeyCommandBind.UD_WEAPONS), SYSTEMS(KeyCommandBind.UD_SYSTEMS), EXTRAS(KeyCommandBind.UD_EXTRAS);

        final KeyCommandBind key;

        SheetTab(KeyCommandBind key) {
            this.key = key;
        }
    }

    /**
     * The round's playback history over the board view's playback, which the board feeds each frame; the dock's
     * transport, the log, the board's pop-ups and the playback keys share it.
     */
    final GpuPlaybackHistory history;
    /** The unit the player inspects; non-owned units have a separate card on the right. */
    int inspected = Entity.NONE;
    /** The equipment number of the weapon armed for click-to-assign, or -1. */
    int armedWeapon = -1;
    /** The weapon and unit of the open aimed shot dialog (H36, R4), null while it is closed. */
    GpuFireOrders.AimTarget aiming;
    Dialog dialog = Dialog.NONE;
    /** The player id of the bot the bot sheet shows, or -1 for the first commandable bot. */
    int botSheetId = -1;
    /** A hex for the bot sheet to add to a bot's fire mission (Fire mission here), until the sheet takes it. */
    FireHex fireHex;

    /** A hex that goes into the fire mission of the bot with {@code botId}. */
    record FireHex(int botId, Coords hex) { }
    /** The fire mission the bot sheet's Artillery page shows and has not fired, which the board marks; else null. */
    GpuBotOrderMarks.Aim plannedFire;
    GpuFacingRing.Preview facingPreview;
    /** Board Shift+click since the last HUD update, including a choice of the already planned facing. */
    Coords shiftFacing;
    boolean overview;
    /** Deployment's overlay, which the Overlays popover's Expected damage chose last; null until it does. */
    DeployOverlay deployOverlay;
    boolean chatOpen;
    /** The unit sheet is open (unit panel design 2.3): one flag, one step of the Esc chain. */
    boolean recordOpen;
    /** The sheet's tab; it never changes with the phase and stays when the sheet closes. */
    SheetTab sheetTab = SheetTab.STATUS;
    /**
     * The ARMOR inspector's location, which the card doll's click and the ARMOR dolls' arrow keys choose: a location's
     * abbreviation, "DC" + arm for a shield, "" for none. Another unit keeps it while it has that location (blink
     * memory).
     */
    String selectedLocation = "";
    /**
     * The location under the pointer (graft 6): a hovered weapon row, critical slot, equipment line or doll region;
     * every visible doll outlines it and the rows and table blocks of it are tinted. "" for none; it never rebuilds the
     * sheet.
     */
    String linkedLocation = "";
    /** The expanded weapon row: its name and its ordinal among the weapons of that name; "" for none. */
    String expandedWeapon = "";
    int expandedOrdinal;
    /** The sheet sections the player collapsed, by their caption keys. */
    final Set<String> collapsedSections = new HashSet<>();
    /** The forces list is pinned open; unpinned it unfolds from its rail only while the pointer rests on it. */
    boolean forcesPinned;
    /**
     * The contacts rail is pinned open. The utility bar's contacts toggle shows and hides the rail; the pin stays as
     * it was.
     */
    boolean contactsPinned;
    /** The conditions strip is expanded to the full list of conditions. */
    boolean conditionsExpanded;
    /** The nameplate key (SHOW_NAMEPLATES) shows every nameplate: it is held, or toggled on (NameplateMode). */
    boolean allNameplates;
    private boolean logOpen;
    /** A report phase opened the closed log, so the next phase that is no report closes it again. */
    private boolean logAuto;
    private int focus = Entity.NONE;
    /** The selected allied bot lance's bot (-1 for none) and force, and the own focus when it was selected. */
    private int lanceBot = -1;
    private int lanceForce;
    private int lanceFocus = Entity.NONE;
    private GpuBots.Snapshot bots = GpuBots.Snapshot.EMPTY;
    /** Last explicit own inspection; a foreign inspection must not replace the left card during playback. */
    private int ownInspection = Entity.NONE;
    /** The player cleared the selection with the card's ✕ (clearSelection). */
    private boolean selectionCleared;
    /** The last status {@link #presented} masked, and the mask, kept so that the snapshot keeps its identity. */
    private GpuBattleStatus.Snapshot maskedStatus;
    private GpuBattleStatus.Snapshot presentedStatus;
    /** The player picked the focus outside the local turn; the next C.5 event ends the pick. */
    private boolean picked;
    private GpuBattleStatus.Snapshot status;
    /** Last status whose automatic selection has actually been presented; live turns may run ahead. */
    private GpuBattleStatus.Snapshot focusStatus;
    /** Last idle frame's unit context. Only presentation uses it; commands never execute from it. */
    private GpuBoardSource.Frame selectionFrame;
    private boolean concealedDuringPlayback;
    private GpuUnitRecord.Snapshot record;
    private GpuUnitRecord.Snapshot ownRecord;
    private boolean playbackBusy;
    private List<GpuBattleStatus.UnitStatus> presentedUnits = List.of();
    /** The units with live actions still ahead when the presented units were last brought up to date (C.6). */
    private Set<Integer> presentedAhead;
    private GpuUnitRecord.Snapshot presentedRecord = GpuUnitRecord.Snapshot.EMPTY;
    private GpuUnitRecord.Snapshot presentedOwnRecord = GpuUnitRecord.Snapshot.EMPTY;
    /** The record of the unit deployment peeks at under the pointer, for its reach on the board; Render thread. */
    GpuUnitRecord.Snapshot peekRecord = GpuUnitRecord.Snapshot.EMPTY;
    BoardTactical.GroundRun hoveredRun;

    GpuHudState(GpuPlaybackHistory history) {
        this.history = history;
    }

    /** Opens the panel, or closes it when it is already open. */
    void toggle(Dialog panel) {
        dialog = dialog == panel ? Dialog.NONE : panel;
    }

    /** Opens the bot sheet on the bot with {@code botId}, or closes it when it already shows that bot. */
    void toggleBot(int botId) {
        if (dialog == Dialog.BOTS && botSheetId == botId) {
            dialog = Dialog.NONE;
        } else {
            botSheetId = botId;
            dialog = Dialog.BOTS;
        }
    }

    /** Opens the bot sheet on the Artillery tab of the bot with {@code botId}, with {@code hex} in its fire mission. */
    void fireMissionAt(int botId, Coords hex) {
        botSheetId = botId;
        dialog = Dialog.BOTS;
        fireHex = new FireHex(botId, hex);
    }

    /**
     * The bot utility: closes the bot sheet, or opens it on the bot it showed last while the local player may still
     * command that bot, else on the first of {@code bots}. Nothing opens without a commandable bot.
     */
    void toggleBots(GpuBots.Snapshot bots) {
        if (dialog == Dialog.BOTS) {
            dialog = Dialog.NONE;
        } else if (!bots.bots().isEmpty()) {
            toggleBot(bots.bot(botSheetId) != null ? botSheetId : -1);
        }
    }

    /**
     * BOT_COMMANDS: the bot sheet when the local player commands a single bot (or the sheet is open), else the players
     * panel, which lists every bot with its orders row and the Pause/Continue command.
     */
    void botCommandsKey(GpuBots.Snapshot bots) {
        if (dialog == Dialog.BOTS || bots.bots().size() == 1) {
            toggleBots(bots);
        } else {
            toggle(Dialog.PLAYERS);
        }
    }

    boolean logOpen() {
        return logOpen;
    }

    /** The Log utility, its key and the log's close button. A log the phase opened stays closed until reopened. */
    void toggleLog() {
        logOpen = !logOpen;
        logAuto = false;
    }

    /** The own focus unit (C.5), or {@code Entity.NONE}. */
    int focus() {
        return focus;
    }

    /**
     * The unit the card and the record sheet show: the inspected unit, else the own focus unit (C.5) unless the player
     * closed the card. It is also the one unit the forces and contacts lists highlight and the board labels draw in
     * front.
     */
    int cardUnit() {
        return inspected != Entity.NONE ? inspected : selectionCleared ? Entity.NONE : focus;
    }

    /** The left card shows an own inspection or the own selection, independently of a foreign inspection. */
    int ownCardUnit() {
        if (selectedLance() != null) { return Entity.NONE; }
        if (inspected != Entity.NONE && alliedBotUnit(inspected)) { return inspected; }
        GpuBattleStatus.UnitStatus unit = presented(inspected);
        if (unit != null && unit.side() == GpuBattleStatus.Side.OWN) { return inspected; }
        if (selectionCleared) { return Entity.NONE; }
        unit = presented(ownInspection);
        if (unit != null && unit.side() == GpuBattleStatus.Side.OWN) { return ownInspection; }
        unit = presented(focus);
        if (unit != null && unit.side() == GpuBattleStatus.Side.OWN) { return focus; }
        // Outside the local deployment turn the card waits for a pick rather than showing the first unit.
        if (focusStatus != null && focusStatus.phase().isDeployment()) { return Entity.NONE; }
        return presentedUnits.stream()
              .filter(candidate -> candidate.side() == GpuBattleStatus.Side.OWN)
              .mapToInt(GpuBattleStatus.UnitStatus::id).findFirst().orElse(Entity.NONE);
    }

    /**
     * Only units outside the local player's control occupy the right card, allies included; an allied bot's units go
     * to the left card with their orders.
     */
    int otherCardUnit() {
        GpuBattleStatus.UnitStatus unit = presented(inspected);
        return unit != null && unit.side() != GpuBattleStatus.Side.OWN && !alliedBotUnit(inspected) ? inspected
              : Entity.NONE;
    }

    /** Whether an allied bot owns the unit, which the left card then shows with its orders. */
    boolean alliedBotUnit(int unitId) {
        return bots.alliedOwnerOf(unitId) != null;
    }

    /** The latest bots snapshot, which says whose units an allied bot owns and which lances it has. */
    GpuBots.Snapshot bots() {
        return bots;
    }

    /** Takes the frame's bots snapshot. */
    void bots(GpuBots.Snapshot snapshot) {
        bots = snapshot;
    }

    /**
     * Selects the allied CASPAR lance for the left card, ending any inspection. Princess takes orders only for single
     * units, so its lances are never selected.
     */
    void selectLance(int botId, int forceId) {
        GpuBots.BotRow bot = bots.bot(botId);
        if (bot == null || !bot.allied() || !bot.lancesSelectable()) {
            return;
        }
        inspected = Entity.NONE;
        lanceBot = botId;
        lanceForce = forceId;
        lanceFocus = focus;
    }

    /** Ends the lance selection. */
    void clearLance() {
        lanceBot = -1;
    }

    /**
     * The selected allied bot lance, or null: an inspection, a new own focus (another own unit, or the local turn
     * beginning) or the lance leaving the bot ends it.
     */
    GpuBots.Lance selectedLance() {
        if (lanceBot < 0) {
            return null;
        }
        GpuBots.BotRow bot = bots.bot(lanceBot);
        GpuBots.Lance lance = bot == null || !bot.allied() || !bot.lancesSelectable() ? null
              : bot.lances().stream().filter(each -> each.forceId() == lanceForce).findFirst().orElse(null);
        if (lance == null || inspected != Entity.NONE || focus != lanceFocus) {
            lanceBot = -1;
            return null;
        }
        return lance;
    }

    /** The bot whose lance is selected; only meaningful while {@link #selectedLance()} is not null. */
    int selectedLanceBot() {
        return lanceBot;
    }

    /**
     * The card's ✕: ends the inspection and clears the selection. No unit is
     * shown or highlighted, and in the local turn no unit acts ({@link #presented}) until the player selects one, or a
     * turn, a phase or the focus moves on.
     */
    void clearSelection() {
        inspected = Entity.NONE;
        ownInspection = Entity.NONE;
        selectionCleared = true;
    }

    /** A unit the player selects ends a cleared selection. */
    void restoreSelection() {
        selectionCleared = false;
        ownInspection = Entity.NONE;
    }

    /** The board plays live events, or reviews or replays them: unit commands wait ({@link #turnLocked}). */
    boolean playbackBusy() {
        return playbackBusy;
    }

    /** Unit commands wait for playback, or for the player to restore a cleared local selection. */
    boolean turnLocked(GpuBattleStatus.Snapshot status) {
        return playbackBusy || selectionCleared && status.myTurn();
    }

    /** The newest status's phase, which {@link #presented} holds back from the rest of the HUD during playback. */
    GamePhase latestPhase() {
        return status.phase();
    }

    /**
     * The frame as the HUD and the board overlay present it. Outside the local turn there is no fire preview: no
     * to-hit badges or guides from the last own unit while another player moves or fires.
     * A cleared selection has no actor, route, orders or physical options. During playback the displayed
     * unit context stays together, but no unit commands remain available. Chat and notifications stay live.
     */
    GpuBoardSource.Frame presented(GpuBoardSource.Frame frame) {
        if (playbackBusy && selectionFrame != null) {
            GpuHudData latest = frame.panels();
            GpuHudData held = selectionFrame.panels();
            GpuHudData shown = new GpuHudData(GpuBoardActions.PhaseInfo.EMPTY, GpuMovePlan.Snapshot.EMPTY,
                  GpuFireOrders.Snapshot.EMPTY, GpuPhysicalOptions.Snapshot.EMPTY, presentedRecord,
                  selectionCleared || concealedDuringPlayback ? GpuFirePreview.Snapshot.NONE : held.preview(), latest.chat(), latest.toasts(),
                  latest.los(), latest.players(), presentedOwnRecord, latest.bots());
            BoardScene scene = frame.scene() == null ? null : frame.scene().withPlaybackSelection(
                  selectionCleared ? Entity.NONE : focus);
            return new GpuBoardSource.Frame(scene, frame.timeline(), null, frame.globalCommands(), frame.tooltip(),
                  frame.hexDetails(), frame.centerRequest(), frame.boardGeneration(),
                  focus == Entity.NONE ? "" : selectionFrame.actorName(),
                  frame.scenarioAtmosphere(), frame.reports(), focusStatus, shown);
        }
        GpuBattleStatus.Snapshot status = frame.status();
        GpuHudData panels = frame.panels();
        boolean locked = turnLocked(status);
        if (!locked && (status.myTurn() || panels.preview() == GpuFirePreview.Snapshot.NONE)) {
            return frame;
        }
        if (locked && status != maskedStatus) {
            maskedStatus = status;
            presentedStatus = new GpuBattleStatus.Snapshot(status.round(), status.phase(), true,
                  status.localPlayerId(), Entity.NONE, status.turns(), status.turnIndex(), status.units(),
                  status.initiative(), status.turnOrderHidden(), List.of(), GpuBattleStatus.Arc.NONE,
                  status.incoming(), status.emplacementsOnly());
        }
        GpuHudData shown = new GpuHudData(panels.phase(), locked ? GpuMovePlan.Snapshot.EMPTY : panels.move(),
              locked ? GpuFireOrders.Snapshot.EMPTY : panels.fire(),
              locked ? GpuPhysicalOptions.Snapshot.EMPTY : panels.physical(), panels.record(),
              GpuFirePreview.Snapshot.NONE, panels.chat(), panels.toasts(), panels.los(), panels.players(),
              panels.ownRecord(), panels.bots());
        BoardScene.Context context = frame.context();
        return new GpuBoardSource.Frame(frame.scene(), frame.timeline(),
              locked && context != null && !context.selectionCleared() ? null : context,
              frame.globalCommands(), frame.tooltip(), frame.hexDetails(), frame.centerRequest(),
              frame.boardGeneration(), locked ? "" : frame.actorName(), frame.scenarioAtmosphere(), frame.reports(),
              locked ? presentedStatus : status, shown);
    }

    /**
     * An own unit the player picked outside the local turn becomes the focus, the unit the card and the panels show as
     * selected. It stays the focus even where no turn of the phase accepts it,
     * until the local turn begins or ends; at the next phase's start it stays while a turn of that phase accepts it.
     */
    void pick(int id) {
        focus = id;
        picked = true;
    }

    static int pending(List<GpuBattleStatus.UnitStatus> units) {
        int count = 0;
        for (var unit : units) {
            if (unit.side() == GpuBattleStatus.Side.OWN && unit.pending()) { count++; }
        }
        return count;
    }

    void runNext(BoardScene.Command command) {
        if (command != null && command.enabled()) {
            // Restore selection even if the phase chooses the same unit again.
            restoreSelection();
            command.action().run();
        }
    }

    /**
     * The units every component shows (C.6): held while the playback still has live events to present, those a review
     * holds back included.
     */
    List<GpuBattleStatus.UnitStatus> presentedUnits() {
        return presentedUnits;
    }

    /** The presented unit {@code id} (C.6), or null. */
    GpuBattleStatus.UnitStatus presented(int id) {
        return presentedUnits.stream().filter(unit -> unit.id() == id).findFirst().orElse(null);
    }

    /** The record sheet data, held like the units while it is still the same unit. */
    GpuUnitRecord.Snapshot presentedRecord() {
        return presentedRecord;
    }

    /** Each card uses only its unit's record; a changed selection waits for the EDT capture. */
    GpuUnitRecord.Snapshot presentedRecord(int unitId) {
        return presentedRecord.unitId() == unitId ? presentedRecord
              : presentedOwnRecord.unitId() == unitId ? presentedOwnRecord : GpuUnitRecord.Snapshot.EMPTY;
    }

    /**
     * Applies the newest status. The units are presented from the last status captured while the playback was idle
     * (C.6); a closed log opens itself for the report phases after initiative and closes again with the next phase
     * that is no report, while a log the player opened stays open (A.10 J1); the focus unit follows C.5.
     *
     * @return the unit the HUD selects once because the local turn began with the focus able to act, or
     *       {@code Entity.NONE}
     */
    int update(GpuBattleStatus.Snapshot next, GpuUnitRecord.Snapshot nextRecord, boolean busy) {
        return update(next, nextRecord, nextRecord, busy);
    }

    private int update(GpuBattleStatus.Snapshot next, GpuUnitRecord.Snapshot nextRecord,
          GpuUnitRecord.Snapshot nextOwnRecord, boolean busy) {
        GpuBattleStatus.UnitStatus inspection = presented(inspected);
        if (inspection != null && inspection.side() == GpuBattleStatus.Side.OWN) {
            ownInspection = inspected;
        }
        Set<Integer> ahead = busy ? history.unitsAhead() : null;
        if (next == status && nextRecord == record && nextOwnRecord == ownRecord && busy == playbackBusy
              && java.util.Objects.equals(ahead, presentedAhead)
              && (nextOwnRecord.unitId() != ownCardUnit()
                    || nextOwnRecord.unitId() == presentedOwnRecord.unitId())
              && (nextRecord.unitId() != cardUnit() || nextRecord.unitId() == presentedRecord.unitId())) {
            return Entity.NONE;
        }
        GpuBattleStatus.Snapshot previous = focusStatus == null ? GpuBattleStatus.Snapshot.EMPTY : focusStatus;
        status = next;
        record = nextRecord;
        ownRecord = nextOwnRecord;
        playbackBusy = busy;
        presentedAhead = ahead;
        if (!busy || presentedUnits.isEmpty()) {
            presentedUnits = next.units();
            presentedRecord = nextRecord;
            presentedOwnRecord = nextOwnRecord;
        } else {
            presentedUnits = settleMoves(presentedUnits, next, ahead);
            if (nextRecord.unitId() != presentedRecord.unitId() && nextRecord.unitId() == cardUnit()) {
                presentedRecord = nextRecord;
            }
        }
        if (nextOwnRecord.unitId() != presentedOwnRecord.unitId() && nextOwnRecord.unitId() == ownCardUnit()) {
            presentedOwnRecord = nextOwnRecord;
        }
        if (busy && focusStatus != null) {
            return Entity.NONE;
        }
        focusStatus = next;
        boolean phaseStart = next.round() != previous.round() || next.phase() != previous.phase();
        if (phaseStart) {
            boolean autoLog = next.phase().isReport() && !next.phase().isInitiativeReport();
            if (autoLog && !logOpen) {
                logOpen = true;
                logAuto = true;
            } else if (!autoLog && logAuto) {
                logOpen = false;
                logAuto = false;
            }
        }
        return updateFocus(previous, next, phaseStart);
    }

    /**
     * The held units with the movement of every unit whose live actions have all played (C.6): once a unit's move has
     * played, the lists and its plate show it moved, its modifier included, without waiting for the moves after it.
     * Its damage stays held until the queue ends. Nothing changes while a review holds the live queue
     * ({@code ahead} null), or once the newest status belongs to another phase than the one presented.
     */
    private List<GpuBattleStatus.UnitStatus> settleMoves(List<GpuBattleStatus.UnitStatus> held,
          GpuBattleStatus.Snapshot next, Set<Integer> ahead) {
        if (ahead == null || focusStatus == null || next.round() != focusStatus.round()
              || next.phase() != focusStatus.phase()) {
            return held;
        }
        java.util.Map<Integer, GpuBattleStatus.UnitStatus> latest = new java.util.HashMap<>();
        for (GpuBattleStatus.UnitStatus unit : next.units()) {
            latest.put(unit.id(), unit);
        }
        return held.stream().map(unit -> {
            GpuBattleStatus.UnitStatus now = latest.get(unit.id());
            return now == null || ahead.contains(unit.id()) || unit.sensorContact() || now.sensorContact()
                  ? unit : unit.withMove(now);
        }).toList();
    }

    /** Snapshot the unit context only at the queue's idle boundary, never at an intermediate action's contact. */
    int update(GpuBoardSource.Frame frame, boolean busy) {
        if (selectionFrame != null && selectionFrame.boardGeneration() != frame.boardGeneration()) {
            selectionFrame = null;
            focusStatus = null;
            status = null;
            ownInspection = Entity.NONE;
            presentedUnits = List.of();
            presentedRecord = GpuUnitRecord.Snapshot.EMPTY;
            presentedOwnRecord = GpuUnitRecord.Snapshot.EMPTY;
        }
        if (!busy || selectionFrame == null) {
            selectionFrame = frame;
            concealedDuringPlayback = false;
        }
        bots(frame.panels().bots() == null ? GpuBots.Snapshot.EMPTY : frame.panels().bots());
        int select = update(frame.status(), frame.panels().record(), frame.panels().ownRecord(), busy);
        for (BoardScene.Animation event : frame.timeline()) {
            if (busy && event instanceof BoardScene.Concealed hidden && frame.scene() != null
                  && hidden.boardId() == frame.scene().boardId()) {
                // Visibility changes revoke retained identities immediately, even while other actions remain queued.
                concealedDuringPlayback = true;
                presentedUnits = presentedUnits.stream().filter(unit -> unit.id() != hidden.entityId()).toList();
                if (presentedRecord.unitId() == hidden.entityId()) { presentedRecord = GpuUnitRecord.Snapshot.EMPTY; }
                if (presentedOwnRecord.unitId() == hidden.entityId()) {
                    presentedOwnRecord = GpuUnitRecord.Snapshot.EMPTY;
                }
                if (focus == hidden.entityId()) { focus = Entity.NONE; }
                if (ownInspection == hidden.entityId()) { ownInspection = Entity.NONE; }
                if (inspected == hidden.entityId()) { inspected = Entity.NONE; }
                GpuBattleStatus.Snapshot held = focusStatus;
                focusStatus = new GpuBattleStatus.Snapshot(held.round(), held.phase(), held.myTurn(), held.localPlayerId(),
                      held.actorId() == hidden.entityId() ? Entity.NONE : held.actorId(), held.turns(), held.turnIndex(),
                      presentedUnits, held.initiative(), held.turnOrderHidden(),
                      held.links().stream().filter(link -> link.fromId() != hidden.entityId()
                            && link.toId() != hidden.entityId()).toList(), GpuBattleStatus.Arc.NONE, held.incoming(),
                      held.emplacementsOnly());
            }
        }
        return select;
    }

    /**
     * C.5: candidates are the own pending units in ascending id order, the order the phase's "next" command walks. A
     * phase starts at the first, or at the player's pick while it is a candidate; a finished local turn, or a focus
     * that stops being a candidate without a pick holding it, moves to the next candidate after it; during the local
     * turn the focus is the actor. The actor's commit reaches the status before its turn ends, so the focus waits for
     * the turn's end and moves on once. Outside the local deployment turn there is no focus unless the player picks one.
     */
    private int updateFocus(GpuBattleStatus.Snapshot previous, GpuBattleStatus.Snapshot next, boolean phaseStart) {
        List<Integer> candidates = next.units().stream()
              .filter(unit -> unit.side() == GpuBattleStatus.Side.OWN && !unit.sensorContact() && unit.pending())
              .map(GpuBattleStatus.UnitStatus::id).sorted().toList();
        int before = focus;
        boolean newTurn = next.turnIndex() != previous.turnIndex();
        boolean turnBegins = next.myTurn() && (phaseStart || !previous.myTurn() || newTurn);
        boolean turnEnded = !phaseStart && previous.myTurn() && (!next.myTurn() || newTurn);
        if (phaseStart && !(picked && candidates.contains(focus))) {
            focus = candidates.isEmpty() ? Entity.NONE : candidates.get(0);
        } else if (turnEnded) {
            focus = after(candidates, focus);
        } else if (!turnBegins && next.myTurn() && next.actorId() != previous.actorId()
              && own(next, next.actorId())) {
            // A selection during the local turn; the turn's first actor is the phase display's choice (below).
            focus = next.actorId();
        }
        // The player's pick holds until one of these events, or until the unit is no own unit any more.
        picked &= !phaseStart && !turnBegins && !turnEnded && own(next, focus);
        boolean duringTurn = next.myTurn() && !turnBegins;
        if (!duringTurn && !picked && !candidates.contains(focus)) {
            focus = after(candidates, focus);
        }
        int select = Entity.NONE;
        if (turnBegins) {
            GpuBattleStatus.UnitStatus unit = unit(next, focus);
            GamePhase phase = next.phase();
            if (unit != null && unit.canActNow() && (phase.isMovement() || phase.isFiring() || phase.isPhysical())) {
                // Overrides the phase display's own choice at the start of its turn.
                select = focus == next.actorId() ? Entity.NONE : focus;
            } else if (own(next, next.actorId())) {
                focus = next.actorId();
            }
        }
        if (next.phase().isDeployment() && !next.myTurn() && !picked) {
            // Outside the local deployment turn no unit is about to be placed: none is selected until the player
            // picks one, and the local turn selects the unit it places.
            focus = Entity.NONE;
        }
        // A cleared selection ends with the next turn, phase or focus unit.
        if (focus != before || phaseStart || turnBegins || turnEnded) { ownInspection = Entity.NONE; }
        selectionCleared &= !phaseStart && !turnBegins && !turnEnded && focus == before;
        return select;
    }

    /** The first candidate after {@code id}, wrapping around, or {@code Entity.NONE} without candidates. */
    private static int after(List<Integer> candidates, int id) {
        return candidates.stream().filter(candidate -> candidate > id).findFirst()
              .orElse(candidates.isEmpty() ? Entity.NONE : candidates.get(0));
    }

    /** The status of unit {@code id}, or null. */
    static GpuBattleStatus.UnitStatus unit(GpuBattleStatus.Snapshot status, int id) {
        return status.units().stream().filter(unit -> unit.id() == id).findFirst().orElse(null);
    }

    private static boolean own(GpuBattleStatus.Snapshot status, int id) {
        GpuBattleStatus.UnitStatus unit = unit(status, id);
        return unit != null && unit.side() == GpuBattleStatus.Side.OWN;
    }
}
