/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.panels.phaseDisplay.commands.MoveCommand.*;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import jakarta.annotation.Nullable;
import megamek.client.ui.Messages;
import megamek.client.ui.panels.phaseDisplay.commands.MoveCommand;

/**
 * The movement menu's usable commands grouped by what they do, in a fixed order
 * that ends with the commands that take the unit out of the battle. A command MegaMek adds later lands in Other.
 */
final class GpuMoveSections {
    enum Section {
        ATTACK("attack"),
        MOVEMENT("movement"),
        STANCE("stance"),
        TERRAIN("terrain"),
        CARRY("carry"),
        UNIT("unit"),
        OTHER("other"),
        LEAVE("leave");

        private final String key;

        Section(String key) {
            this.key = key;
        }

        String title() {
            return Messages.getString("GpuBoard.hud.more.section." + key);
        }
    }

    private static final Map<MoveCommand, Section> SECTIONS = new EnumMap<>(MoveCommand.class);
    private static final Map<String, MoveCommand> COMMANDS = new HashMap<>();

    static {
        for (MoveCommand command : MoveCommand.values()) {
            COMMANDS.put(command.getCmd(), command);
        }
        put(Section.ATTACK, MOVE_CHARGE, MOVE_DFA, MOVE_RAM, MOVE_STRAFE, MOVE_BOMB);
        put(Section.MOVEMENT, MOVE_TURN_LEFT, MOVE_TURN_RIGHT, MOVE_YAW, MOVE_RECKLESS, MOVE_BOOTLEGGER, MOVE_EVADE, MOVE_EVADE_AERO, MOVE_MODE_CONVERT,
              MOVE_MODE_LEG, MOVE_MODE_VEE, MOVE_MODE_AIR, MOVE_RAISE_ELEVATION, MOVE_LOWER_ELEVATION, MOVE_HOVER,
              MOVE_ROLL, MOVE_ACC, MOVE_DEC, MOVE_ACCELERATION, MOVE_DECELERATION, MOVE_MANEUVER, MOVE_THRUST,
              MOVE_END_OVER, MOVE_TAKE_OFF, MOVE_VERT_TAKE_OFF, MOVE_LAND, MOVE_VERT_LAND, MOVE_ENVELOPE,
              MOVE_LONGEST_RUN, MOVE_LONGEST_WALK);
        put(Section.STANCE, MOVE_GET_UP, MOVE_CAREFUL_STAND, MOVE_GO_PRONE, MOVE_HULL_DOWN, MOVE_BRACE, MOVE_DIG_IN,
              MOVE_HIT_DECK, MOVE_TAKE_COVER, MOVE_FORTIFY);
        put(Section.TERRAIN, MOVE_CLIMB_MODE, MOVE_SWIM, MOVE_DESCEND, MOVE_ELEVATOR_UP, MOVE_ELEVATOR_DOWN,
              MOVE_CLEAR, MOVE_CLEAR_RUBBLE, MOVE_BUILD_BRIDGE, MOVE_LAY_MINE, MOVE_SEARCHLIGHT);
        put(Section.CARRY, MOVE_LOAD, MOVE_UNLOAD, MOVE_MOUNT, MOVE_TOW, MOVE_DISCONNECT, MOVE_MODULE_LINK,
              MOVE_MODULE_UNLINK, MOVE_PICKUP_CARGO, MOVE_DROP_CARGO, MOVE_SHAKE_OFF, MOVE_LAUNCH, MOVE_DOCK,
              MOVE_RECOVER, MOVE_DROP, MOVE_JOIN);
        put(Section.UNIT, MOVE_UNJAM, MOVE_CHAFF, MOVE_DUMP, MOVE_CALL_SUPPORT, MOVE_SHUTDOWN, MOVE_STARTUP);
        put(Section.LEAVE, MOVE_FLEE, MOVE_FLY_OFF, MOVE_LAUNCH_ESCAPE_POD, MOVE_ABANDON, MOVE_EJECT,
              MOVE_SELF_DESTRUCT);
    }

    private GpuMoveSections() { }

    private static void put(Section section, MoveCommand... commands) {
        for (MoveCommand command : commands) {
            SECTIONS.put(command, section);
        }
    }

    static @Nullable MoveCommand command(String id) {
        return COMMANDS.get(id);
    }

    static String icon(String id) {
        return switch (command(id)) {
            case MOVE_CHARGE -> "charge";
            case MOVE_DFA -> "south";
            case MOVE_RAM -> "ram";
            case MOVE_STRAFE -> "target";
            case MOVE_BOMB, MOVE_VERT_LAND -> "vertical-land";
            case MOVE_RECKLESS -> "bolt";
            case MOVE_CLIMB_MODE -> "climb";
            case MOVE_SHUTDOWN, MOVE_STARTUP -> "power";
            case MOVE_EJECT, MOVE_LAUNCH_ESCAPE_POD -> "eject";
            case MOVE_ABANDON -> "walk";
            case MOVE_SELF_DESTRUCT -> "self-destruct";
            case MOVE_FLEE -> "flee";
            case MOVE_FLY_OFF, MOVE_TAKE_OFF, MOVE_LAUNCH -> "fly-off";
            case MOVE_LAND, MOVE_RECOVER -> "land";
            case MOVE_EVADE, MOVE_EVADE_AERO -> "evade";
            case MOVE_ROLL -> "maneuver-6";
            case MOVE_MANEUVER, MOVE_BOOTLEGGER -> "maneuver";
            case MOVE_DUMP -> "delete";
            case MOVE_LOAD, MOVE_MOUNT -> "walk-on";
            case MOVE_SWIM -> "water";
            case MOVE_SEARCHLIGHT -> "searchlight";
            case MOVE_LAY_MINE -> "mine";
            case MOVE_ACCELERATION, MOVE_ACC -> "add";
            case MOVE_DECELERATION, MOVE_DEC -> "remove";
            case MOVE_HOVER -> "hover";
            case MOVE_RAISE_ELEVATION, MOVE_ELEVATOR_UP, MOVE_VERT_TAKE_OFF -> "arrow-up";
            case MOVE_LOWER_ELEVATION, MOVE_ELEVATOR_DOWN, MOVE_DESCEND, MOVE_DROP -> "arrow-down";
            case MOVE_MODULE_LINK, MOVE_TOW, MOVE_JOIN, MOVE_DOCK -> "link";
            case MOVE_MODULE_UNLINK, MOVE_DISCONNECT -> "link-off";
            case MOVE_PICKUP_CARGO -> "inventory";
            case MOVE_BUILD_BRIDGE -> "bridge";
            case MOVE_CLEAR_RUBBLE, MOVE_CLEAR, MOVE_FORTIFY -> "dig-in";
            case null -> "move";
            default -> GpuMoveContext.icon(id);
        };
    }

    /** {@code commands} grouped into their sections, in the sections' order; each keeps the commands' own order. */
    static List<GpuMoreDrawer.Section> group(List<BoardScene.Command> commands) {
        Map<Section, List<String>> ids = new EnumMap<>(Section.class);
        for (BoardScene.Command item : commands) {
            Section section = SECTIONS.getOrDefault(command(item.id()), Section.OTHER);
            ids.computeIfAbsent(section, key -> new ArrayList<>()).add(item.id());
        }
        List<GpuMoreDrawer.Section> sections = new ArrayList<>();
        ids.forEach((section, members) -> sections.add(new GpuMoreDrawer.Section(section.title(), members)));
        return sections;
    }
}
