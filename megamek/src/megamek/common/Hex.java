/*
 * Copyright (C) 2000-2003 Ben Mazur (bmazur@sev.org)
 * Copyright (C) 2002-2025 The MegaMek Team. All Rights Reserved.
 *
 * This file is part of MegaMek.
 *
 * MegaMek is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License (GPL),
 * version 3 or (at your option) any later version,
 * as published by the Free Software Foundation.
 *
 * MegaMek is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty
 * of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * A copy of the GPL should have been included with this project;
 * if not, see <https://www.gnu.org/licenses/>.
 *
 * NOTICE: The MegaMek organization is a non-profit group of volunteers
 * creating free software for the BattleTech community.
 *
 * MechWarrior, BattleMech, `Mech and AeroTech are registered trademarks
 * of The Topps Company, Inc. All Rights Reserved.
 *
 * Catalyst Game Labs and the Catalyst Game Labs logo are trademarks of
 * InMediaRes Productions, LLC.
 *
 * MechWarrior Copyright Microsoft Corporation. MegaMek was created under
 * Microsoft's "Game Content Usage Rules"
 * <https://www.xbox.com/en-US/developers/rules> and it is not endorsed by or
 * affiliated with Microsoft.
 */

package megamek.common;

import java.io.Serial;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.StringTokenizer;
import java.util.stream.Collectors;

import jakarta.annotation.Nullable;
import megamek.common.board.BoardDecoration;
import megamek.common.board.BoardFile;
import megamek.common.board.Coords;
import megamek.common.board.HexAppearance;
import megamek.common.board.RailRoute;
import megamek.common.board.SingleLane;
import megamek.common.enums.BasementType;
import megamek.common.enums.BuildingType;
import megamek.common.equipment.Minefield;
import megamek.common.rolls.PilotingRollData;
import megamek.common.rolls.TargetRoll;
import megamek.common.units.Entity;
import megamek.common.units.EntityMovementMode;
import megamek.common.units.IBuilding;
import megamek.common.units.Terrain;
import megamek.common.units.Terrains;

/**
 * Hex represents a single hex on the board.
 *
 * @author Ben
 */
public class Hex implements Serializable {
    //region Variable Declarations
    @Serial
    private static final long serialVersionUID = 82483704768044698L;
    private Coords coords;
    private int level;
    private final Map<Integer, Terrain> terrains = new HashMap<>(1);
    private String theme;
    private final String originalTheme;
    private int fireTurn;
    private boolean strategicInferno;
    private boolean strategicRoadDamaged;
    // Each bit pair denotes one route through a wooded hex; intersecting passages retain their own endpoints.
    private Set<Integer> strategicPassages;
    // Strategic BattleForce: width in TW hexes of the water in a hex that also has ground terrain; 0 = not rolled
    private int strategicWaterWidth;

    public static int strategicPassage(int firstSide, int secondSide) {
        if (firstSide < 0 || firstSide > 5 || secondSide < 0 || secondSide > 5 || firstSide == secondSide) {
            throw new IllegalArgumentException("A passage needs two different hexsides from 0 to 5");
        }
        return (1 << firstSide) | (1 << secondSide);
    }

    public boolean hasStrategicPassage(int passage) {
        return strategicPassages().contains(passage);
    }

    public Set<Integer> strategicPassages() {
        return strategicPassages == null || !containsAnyTerrainOf(Terrains.WOODS, Terrains.JUNGLE)
              ? Set.of() : java.util.Collections.unmodifiableSet(strategicPassages);
    }

    public boolean hasStrategicPassageAt(int side) {
        return side >= 0 && side < 6 && strategicPassages().stream().anyMatch(p -> (p & (1 << side)) != 0);
    }

    public void addStrategicPassage(int passage) {
        if (strategicPassages == null) {
            strategicPassages = new HashSet<>();
        }
        strategicPassages.add(passage);
    }

    public void clearStrategicPassages() {
        strategicPassages = null;
    }


    public boolean isStrategicRoadDamaged() {
        return strategicRoadDamaged && containsTerrain(Terrains.ROAD);
    }

    public void damageStrategicRoad() {
        strategicRoadDamaged = true;
    }

    public int getStrategicWaterWidth() {
        return strategicWaterWidth;
    }

    public void setStrategicWaterWidth(int width) {
        strategicWaterWidth = width;
    }

    private Integer strategicIlluminationEnd;

    public boolean hasStrategicInferno() {
        return strategicInferno;
    }

    public void igniteStrategicInferno() {
        strategicInferno = true;
    }

    public void illuminateStrategic(int round) {
        strategicIlluminationEnd = round + 2;
    }

    public boolean isStrategicallyIlluminated(int round) {
        return strategicIlluminationEnd != null && round <= strategicIlluminationEnd;
    }

    // Null in historical serialized games. Immutable values can safely be shared by undo snapshots.
    private Map<String, HexAppearance> appearance;
    private List<BoardDecoration> decorations;
    private megamek.common.board.BuildingVolumes.Reference buildingReference;
    /**
     * Destroyed terrain (Board#collapseBuilding, a blast, or an editor's Destroyed): the building, fuel tank or
     * bridge that stood here as it stood, so that its ruin is drawn (a bridge's landings and piers, the roads ending at
     * them) and an editor can restore it. For a damaged roof this holds the former height and, when different
     * from the building, the rubble type at the surviving roof. A destroyed road keeps its former connections
     * so surviving roads end at the break without providing a road for movement rules.
     */
    private Map<Integer, Terrain> ruins;
    // Absolute route heights at destruction. Cratering can subsequently change the hex's ground level.
    // Null in older saves, whose route ruins use the unchanged ground/bridge height as a fallback.
    private Integer groundRailRuinLevel;
    private Integer bridgeRailRuinLevel;

    /**
     * What makes up a structure that can be destroyed: a building's, a fuel tank's and a bridge's terrains with the way
     * on its deck, exactly what a collapse takes from the hex (Board#collapseBuilding).
     */
    public static final int[] STRUCTURE_TERRAINS = { Terrains.BUILDING, Terrains.BLDG_CF, Terrains.BLDG_ELEV,
          Terrains.BLDG_BASEMENT_TYPE, Terrains.FUEL_TANK, Terrains.FUEL_TANK_CF, Terrains.FUEL_TANK_ELEV,
          Terrains.FUEL_TANK_MAGN, Terrains.BRIDGE, Terrains.BRIDGE_CF, Terrains.BRIDGE_ELEV, Terrains.BRIDGE_REPAIRED,
          Terrains.BRIDGE_ROAD, Terrains.BRIDGE_RAIL, Terrains.BRIDGE_MUD };

    public megamek.common.board.BuildingVolumes.Reference getBuildingReference() { return buildingReference; }

    public void setBuildingReference(megamek.common.board.BuildingVolumes.Reference reference) { buildingReference = reference; }
    //endregion Variable Declarations

    //region Constructors

    /**
     * Constructs a clear, plain hex at level 0.
     */
    public Hex() {
        this(0);
    }

    /**
     * Constructs a clean, plain hex at specified level.
     */
    public Hex(int level) {
        this(level, new Terrain[Terrains.SIZE], null, new Coords(0, 0));
    }

    public Hex(int level, Terrain[] terrains, String theme) {
        this(level, terrains, theme, new Coords(0, 0));
    }

    /**
     * Constructs a Hex with all parameters.
     */
    public Hex(int level, Terrain[] terrains, String theme, Coords c) {
        this.level = level;
        coords = c;
        for (final Terrain t : terrains) {
            if (t != null) {
                this.terrains.put(t.getType(), t);
            }
        }

        if ((theme == null) || !theme.isBlank()) {
            this.theme = theme;
        } else {
            this.theme = null;
        }
        originalTheme = this.theme;
    }

    public Hex(int level, String terrain, String theme) {
        this(level, terrain, theme, new Coords(0, 0));
    }

    /**
     * Constructs a Hex from a combined string terrains format
     */
    public Hex(int level, String terrain, String theme, Coords c) {
        this(level, new Terrain[Terrains.SIZE], theme, c);
        for (StringTokenizer st = new StringTokenizer(terrain, ";", false); st.hasMoreTokens(); ) {
            addTerrain(new Terrain(st.nextToken()));
        }
    }
    //endregion Constructors

    /** Legacy imports discard road zero and retain the four road surfaces; other selectors mean paved road. */
    public void normalizeImportedRoad() {
        Terrain road = getTerrain(Terrains.ROAD);
        if (road != null && road.getLevel() == 0) {
            removeTerrain(Terrains.ROAD);
        } else if (road != null && (road.getLevel() < 1 || road.getLevel() > 4)) {
            addTerrain(new Terrain(Terrains.ROAD, 1, road.hasExitsSpecified(), road.getExits()));
        }
    }

    //region Getters/Setters

    /**
     * @return The level of a hex, as defined in TW. This refers to the height of the ground terrain.
     */
    public int getLevel() {
        return level;
    }

    public void setLevel(int level) {
        this.level = level;
    }

    /**
     * Moves this hex and its absolute placements by {@code delta} levels, including the Solaris elevator's alternate
     * level. Water depth, structure heights, industrial elevator shafts and surface-relative placements stay unchanged.
     */
    public void shiftLevel(int delta) {
        if (delta == 0) { return; }
        setLevel(getLevel() + delta);
        if (groundRailRuinLevel != null) { groundRailRuinLevel += delta; }
        if (bridgeRailRuinLevel != null) { bridgeRailRuinLevel += delta; }
        Terrain elevator = getTerrain(Terrains.SOLARIS_ELEVATOR);
        if (elevator != null) {
            addTerrain(new Terrain(Terrains.SOLARIS_ELEVATOR, elevator.getLevel() + delta, elevator.hasExitsSpecified(),
                  elevator.getExits()));
        }
        setDecorations(getDecorations().stream().map(object -> !object.placement().mode().equals("absolute") ? object
              : object.transform(object.x(), object.y(), object.rotation(), object.mirror(), object.scale(),
                    BoardDecoration.Placement.absolute(object.placement().level() + delta))).toList());
    }

    /**
     * The theme is intended as a tag for the tileset file to indicate a special graphic for the hex
     *
     * @return the theme name
     */
    public String getTheme() {
        return theme;
    }

    public void setTheme(String theme) {
        this.theme = theme;
    }

    public Map<String, HexAppearance> getAppearance() {
        return appearance == null ? Map.of() : appearance;
    }

    public void setAppearance(Map<String, HexAppearance> value) {
        value.forEach((owner, style) -> style.validateOwner(owner));
        appearance = value.isEmpty() ? null : Map.copyOf(value);
    }

    public List<BoardDecoration> getDecorations() {
        return decorations == null ? List.of() : decorations;
    }

    public void setDecorations(List<BoardDecoration> value) {
        if (value.stream().map(BoardDecoration::id).distinct().count() != value.size()) {
            throw new IllegalArgumentException("Duplicate object ID in hex");
        }
        decorations = value.isEmpty() ? null : List.copyOf(value);
    }

    public boolean hasAppearance() { return buildingReference != null || !getAppearance().isEmpty() || !getDecorations().isEmpty(); }

    /** The terrains of the structure destroyed here ({@link #ruinStructure}), by type; none without a ruin. */
    public java.util.Collection<Terrain> getRuins() {
        return ruins == null ? List.of() : java.util.Collections.unmodifiableCollection(ruins.values());
    }

    public boolean hasRuins() { return ruins != null && !ruins.isEmpty(); }

    /** Debris on a roof belongs to the building. It does not represent a destroyed ground rubble layer. */
    public boolean hasRuinedComponent(int type) {
        return type != Terrains.RUBBLE && getRuin(type) != null;
    }

    /** The destroyed structure's terrain of this type, or null. */
    public @Nullable Terrain getRuin(int type) { return ruins == null ? null : ruins.get(type); }

    /** Whether a terrain of this type belongs to a structure that can be destroyed ({@link #STRUCTURE_TERRAINS}). */
    public static boolean structureTerrain(int type) { return Arrays.stream(STRUCTURE_TERRAINS).anyMatch(t -> t == type); }

    /** Adds a terrain of the destroyed structure, as a board file holds it. */
    public void addRuin(Terrain terrain) {
        if (ruins == null) { ruins = new HashMap<>(); }
        ruins.put(terrain.getType(), terrain);
    }

    /** Records a destroyed route together with the absolute height it occupied before any cratering. */
    public void addRailRuin(Terrain rail, int absoluteLevel) {
        if (rail.getType() == Terrains.RAIL) { groundRailRuinLevel = absoluteLevel; }
        else if (rail.getType() == Terrains.BRIDGE_RAIL) { bridgeRailRuinLevel = absoluteLevel; }
        else { throw new IllegalArgumentException("Not a rail terrain: " + rail.getType()); }
        addRuin(rail);
    }

    public @Nullable Integer getRailRuinLevel(boolean deck) {
        return deck ? bridgeRailRuinLevel : groundRailRuinLevel;
    }

    /**
     * The structure standing here is destroyed: its terrains ({@link #STRUCTURE_TERRAINS}) leave the hex for its ruin,
     * which keeps them as they were. Nothing else changes: whoever destroys it adds the rubble.
     */
    public void ruinStructure() {
        // A structure that stands again where one fell (a repaired span, one painted over its ruin) leaves a ruin of its
        // own; with none standing the ruin stays as it is.
        if (Arrays.stream(STRUCTURE_TERRAINS).noneMatch(terrains::containsKey)) { return; }
        int deckLevel = level + (containsTerrain(Terrains.BRIDGE_ELEV) ? terrainLevel(Terrains.BRIDGE_ELEV) : 0);
        Terrain original = hasRoofRubble() ? getRuin(Terrains.BLDG_ELEV) : null;
        if (ruins != null) {
            ruins.keySet().removeIf(Hex::structureTerrain);
            ruins.remove(Terrains.RUBBLE);
        }
        bridgeRailRuinLevel = null;
        for (int type : STRUCTURE_TERRAINS) {
            Terrain terrain = terrains.remove(type);
            if (terrain != null) {
                if (type == Terrains.BRIDGE_RAIL) { addRailRuin(terrain, deckLevel); }
                else { addRuin(terrain); }
            }
        }
        // A second collapse takes down the remaining floors. The original outline still belongs to the ruin.
        if (original != null) { addRuin(original); }
    }

    /**
     * Destroys the structure standing here, as a collapse does: it becomes its ruin ({@link #ruinStructure}) under rubble
     * of {@code construction} (its building type's value), none for 0.
     */
    public void destroyStructure(int construction) {
        ruinStructure();
        if (construction > 0) { addTerrain(new Terrain(Terrains.RUBBLE, construction)); }
    }

    /** The destroyed structure is gone for good: its ruin, and the rubble that replaced it. */
    public void removeRuins() {
        if (ruins == null) { return; }
        ruins = null;
        groundRailRuinLevel = bridgeRailRuinLevel = null;
        terrains.remove(Terrains.RUBBLE);
    }

    /** Remember a destroyed road's connections for the cut ends of surviving roads. No road remains for the rules. */
    public void destroyRoad(java.util.function.Function<Coords, Hex> board) {
        Terrain road = terrains.remove(Terrains.ROAD);
        if (road == null) { return; }
        int connected = 0;
        for (int d = 0; d < 6; d++) {
            Hex next = board.apply(coords.translated(d));
            Terrain other = next == null ? null : next.getTerrain(Terrains.ROAD);
            if (other == null && next != null) { other = next.getRuin(Terrains.ROAD); }
            if (other != null && (other.getExits() & 1 << ((d + 3) % 6)) != 0) { connected |= 1 << d; }
        }
        // Store only connections that really met another road, even when either side had explicit exits.
        addRuin(new Terrain(Terrains.ROAD, road.getLevel(), true, road.getExits() & connected));
    }

    /** The surviving road's visual exits into destroyed roads; ordinary dead ends have none. */
    public int roadCuts(java.util.function.Function<Coords, Hex> board) {
        Terrain road = getTerrain(Terrains.ROAD);
        if (road == null) { return 0; }
        int cuts = 0;
        for (int d = 0; d < 6; d++) {
            Hex next = board.apply(coords.translated(d));
            Terrain lost = next == null || next.containsTerrain(Terrains.ROAD) ? null : next.getRuin(Terrains.ROAD);
            if (lost != null && (lost.getExits() & 1 << ((d + 3) % 6)) != 0) { cuts |= 1 << d; }
        }
        // Auto roads lose their derived exits when their neighbour disappears. Explicitly edited roads own their
        // current topology, so an old neighbour's damage cannot add a branch the author removed.
        return road.hasExitsSpecified() ? cuts & road.getExits() : cuts;
    }

    /** The destroyed structure stands again as it stood, and the rubble that replaced it goes. */
    public void restoreRuins() {
        if (ruins == null) { return; }
        terrains.putAll(ruins);
        // A blast can leave only deck-route history: restoring that history cannot create a track in mid-air.
        if (!terrains.containsKey(Terrains.BRIDGE)) { terrains.remove(Terrains.BRIDGE_RAIL); }
        ruins = null;
        groundRailRuinLevel = bridgeRailRuinLevel = null;
        terrains.remove(Terrains.RUBBLE);
    }

    /** Use on paste/stamp/merge, not on snapshots for undo or movement. */
    public void duplicateDecorationIds() {
        setDecorations(BoardDecoration.copies(getDecorations()));
    }
    //endregion Getters/Setters

    /**
     * @return An array that contains an id for each terrain present in this hex.
     */
    public int[] getTerrainTypes() {
        int[] result = new int[terrains.size()];
        int i = 0;
        for (Integer key : terrains.keySet()) {
            result[i++] = key;
        }
        return result;
    }

    /**
     * @return A HashSet that contains an id for each terrain present in this hex.
     */
    public Set<Integer> getTerrainTypesSet() {
        return new HashSet<>(terrains.keySet());
    }

    /**
     * Resets the theme to what was specified in the board file.
     */
    public void resetTheme() {
        setTheme(originalTheme);
    }

    /**
     * Clears the "exits" flag for all terrains in the hex where it is not manually specified.
     */
    public void clearExits() {
        for (Integer i : terrains.keySet()) {
            Terrain t = terrains.get(i);
            if ((t != null) && !t.hasExitsSpecified()) {
                t.setExits(0);
            }
        }
    }

    /**
     * Sets the "exits" flag appropriately for the neighbouring hex in the provided direction. Does not reset connects
     * in other directions. All <code>Terrain.ROAD</code>s will automatically connect to <code>Terrain.PAVEMENT</code>
     * hexes.
     *
     * @param other     the neighbouring hex in the specified direction
     * @param direction the <code>int</code> direction of the exit. This value should be between 0 and 5 (inclusive).
     *
     * @see Hex#setExits(Hex, int, boolean)
     */
    @Deprecated(since = "0.51.0", forRemoval = true)
    public void setExits(Hex other, int direction) {
        this.setExits(other, direction, true);
    }

    /**
     * Sets the "exits" flag appropriately for the neighbouring hex in the provided direction. Does not reset connects
     * in other directions.
     *
     * @param other         the neighbouring hex in the specified direction
     * @param direction     the <code>int</code> direction of the exit. This value should be between 0 and 5
     *                      (inclusive).
     * @param roadsAutoExit if to automatically exit onto Pavement hexes
     *
     * @see Hex#setExits(Hex, int)
     */
    public void setExits(Hex other, int direction, boolean roadsAutoExit) {
        for (Integer i : terrains.keySet()) {
            Terrain cTerr = getTerrain(i);
            Terrain oTerr;

            if ((cTerr == null) || cTerr.hasExitsSpecified()) {
                continue;
            }

            if (other != null) {
                oTerr = other.getTerrain(i);
            } else {
                oTerr = null;
            }

            cTerr.setExit(direction, cTerr.exitsTo(oTerr));

            // Water gets a special treatment: Water at the board edge
            // (hex == null) should usually look like ocean and
            // therefore always gets connection to outside the board
            if ((cTerr.getType() == Terrains.WATER) && (other == null)) {
                cTerr.setExit(direction, true);
            }

            // Roads exit into pavement, too.
            if ((other != null) && roadsAutoExit && (cTerr.getType() == Terrains.ROAD)
                  && other.containsTerrain(Terrains.PAVEMENT)) {
                cTerr.setExit(direction, true);
            }

            // A single-lane road joins only the roads it was drawn to: none joins it where it does not join them back.
            if ((other != null) && (cTerr.getType() == Terrains.ROAD) && SingleLane.single(other)
                  && other.getTerrain(Terrains.ROAD).hasExitsSpecified()
                  && !other.containsTerrainExit(Terrains.ROAD, (direction + 3) % 6)) {
                cTerr.setExit(direction, false);
            }

            if ((cTerr.getType() == Terrains.ROAD) && bridgeLandsFrom(other, direction)) {
                cTerr.setExit(direction, true);
            }

            // buildings must have the same building class
            if ((other != null) && (cTerr.getType() == Terrains.BUILDING)
                  && (terrainLevel(Terrains.BLDG_CLASS) != other.terrainLevel(Terrains.BLDG_CLASS))) {
                cTerr.setExit(direction, false);
            }

            // gun emplacements can only be single hex buildings
            if ((cTerr.getType() == Terrains.BUILDING)
                  && (terrainLevel(Terrains.BLDG_CLASS) == IBuilding.GUN_EMPLACEMENT)) {
                cTerr.setExit(direction, false);
            }

        }
    }

    /**
     * @param other     the neighbouring hex in the specified direction
     * @param direction the <code>int</code> direction of the neighbour
     *
     * @return Whether a ground road here meets the bridge deck of {@code other}: the deck exits back within a level, and
     *       this hex holds no deck for the road to lie beneath.
     */
    public boolean bridgeLandsFrom(Hex other, int direction) {
        return (other != null) && !containsTerrain(Terrains.BRIDGE)
              && other.containsTerrainExit(Terrains.BRIDGE, (direction + 3) % 6)
              && (Math.abs(other.getLevel() + other.terrainLevel(Terrains.BRIDGE_ELEV) - getLevel()) <= 1);
    }

    /**
     * Determine if this <code>Hex</code> contains the indicated terrain that exits in the specified direction.
     *
     * @param terrType  the <code>int</code> type of the terrain.
     * @param direction the <code>int</code> direction of the exit. This value should be between 0 and 5 (inclusive).
     *
     * @return <code>true</code> if this Hex contains the indicated terrain that exits in the
     *       specified direction, or <code>false</code> if bad input is supplied, if no such terrain exists, or if it
     *       doesn't exit in that direction.
     *
     * @see Hex#setExits(Hex, int, boolean)
     */
    public boolean containsTerrainExit(int terrType, int direction) {
        boolean result = false;
        final Terrain terr = getTerrain(terrType);

        // Do we have the given terrain that has exits?
        if ((direction >= 0) && (direction <= 5) && (terr != null)) {

            // See if we have an exit in the given direction.
            final int exits = terr.getExits();
            final int exitInDir = (int) Math.pow(2, direction);
            if ((exits & exitInDir) > 0) {
                result = true;
            }
        }
        return result;
    }

    /**
     * Determines if this Hex contains any exists in the specified direction.
     *
     * @param direction the <code>int</code> direction of the exit. This value should be between 0 and 5 (inclusive).
     *
     * @return <code>true</code> if this <code>Hex</code> contains any terrain that exits in the
     *       specified direction. <code>false</code> if bad input is supplied or if no terrain exits in that direction.
     *
     * @see Hex#setExits(Hex, int, boolean)
     */
    public boolean containsExit(int direction) {
        boolean rv = false;
        for (Integer terrType : terrains.keySet()) {
            rv |= containsTerrainExit(terrType, direction);
        }
        return rv;
    }

    /**
     * @return if this hex contains a terrain type that can have exits
     */
    public boolean hasExitableTerrain() {
        boolean rv = false;
        for (Integer terrType : terrains.keySet()) {
            rv |= Terrains.exitableTerrain(terrType);
        }
        return rv;
    }

    /**
     * @return the highest level that features in this hex extend to. Above this level is assumed to be air. This
     *       assumes a ground map.
     */
    public int ceiling() {
        return ceiling(false);
    }

    /**
     * @param inAtmosphere Determines if the ceiling should be determined for an atmospheric map (eg, altitudes) or
     *                     ground map (eg, levels)
     *
     * @return the highest level or altitude (depending on flag) that features in this hex extend to. Above this level
     *       is assumed to be air.
     */
    public int ceiling(boolean inAtmosphere) {
        return level + maxTerrainFeatureElevation(inAtmosphere);
    }

    /**
     * Returns the altitude ceiling, i.e. highest terrain feature influencing aero movement, of this hex. If
     * inAtmosphere is false, the hex is assumed to be a ground map hex and the return value is 0, as airborne aero
     * movement ignores all terrain features of a ground map (TW p.92). Otherwise, the hex is assumed to be on a low
     * altitude map and the hex level and a few terrains set an altitude of this hex. Note that the returned value is
     * never below 0 to avoid having to deal with negative altitudes.
     *
     * @param inAtmosphere True if the ceiling should be determined for an atmospheric or ground map
     *
     * @return the altitude ceiling, i.e. highest terrain feature influencing aero movement, of this hex
     */
    public int ceilingAltitude(boolean inAtmosphere) {
        return inAtmosphere ? Math.max(0, level + maxTerrainFeatureElevation(true)) : 0;
    }

    /**
     * @param inAtmosphere Determines if the ceiling should be determined for an atmospheric map (eg, altitudes) or
     *                     ground map (eg, levels)
     *
     * @return the elevation or altitude of the terrain feature that rises the highest above the surface of the hex. For
     *       example, if the hex is on the ground map and contains woods, this would return 2.
     */
    public int maxTerrainFeatureElevation(boolean inAtmosphere) {
        int maxFeature = 0;
        int featureElev;
        for (Integer terrainType : terrains.keySet()) {
            featureElev = terrains.get(terrainType).getTerrainElevation(inAtmosphere);
            if (featureElev > maxFeature) {
                maxFeature = featureElev;
            }
        }
        return maxFeature;
    }

    /**
     * Returns the lowest reachable point of this hex, used for terrain types that can extend below the surface of the
     * hex, such as water and basements. Unrevealed basements will not affect this value.
     *
     * @return the lowest level that revealed features in this hex extend to. Below this level is assumed to be bedrock
     *       and/or basement. Unrevealed basements will not affect this value.
     */
    public int floor() {
        return level - depth();
    }

    /**
     * @return a level indicating how far features in this hex extends below the surface level.
     */
    public int depth() {
        return depth(false);
    }

    /**
     * Whether an elevation below the hex surface lies within this hex's building basement rather than under water,
     * so that a unit there is standing on a basement level (TW p. 179), not swimming.
     *
     * @param elevation the elevation relative to the hex surface, negative for below it
     *
     * @return {@code true} when the hex has a building whose basement reaches that far down
     */
    public boolean isBasementLevel(int elevation) {
        if ((elevation >= 0) || !containsTerrain(Terrains.BUILDING)) {
            return false;
        }
        return -elevation <= BasementType.getType(terrainLevel(Terrains.BLDG_BASEMENT_TYPE)).getDepth();
    }

    public int depth(boolean hidden) {
        int depth = 0;
        Terrain water = getTerrain(Terrains.WATER);
        Terrain basement = getTerrain(Terrains.BLDG_BASEMENT_TYPE);

        if (water != null) {
            depth += water.getLevel();
        }

        if (basement != null) {
            if (hidden) {
                depth += BasementType.getType(basement.getLevel()).getDepth();
            }
        }

        return depth;
    }

    /**
     * @return true if this hex has a terrain with a non-zero terrain factor
     */
    public boolean hasTerrainFactor() {
        for (int type : terrains.keySet()) {
            if (terrains.get(type).getTerrainFactor() > 0) {
                return true;
            }
        }
        return false;
    }

    /**
     * @param type the terrain type to check
     *
     * @return <code>true</code> if the specified terrain is represented in the hex at any level.
     *
     * @see Hex#containsTerrain(int, int)
     * @see Hex#containsAllTerrainsOf(int...)
     * @see Hex#containsAnyTerrainOf(int...)
     */
    public boolean containsTerrain(int type) {
        return getTerrain(type) != null;
    }

    /**
     * @param type  the terrain type to check
     * @param level level to check the presence of the given terrain at
     *
     * @return if the specified terrain is represented in the hex at given level.
     *
     * @see Hex#containsTerrain(int)
     * @see Hex#containsAllTerrainsOf(int...)
     * @see Hex#containsAnyTerrainOf(int...)
     */
    public boolean containsTerrain(int type, int level) {
        Terrain terrain = getTerrain(type);
        if (terrain != null) {
            return terrain.getLevel() == level;
        }
        return false;
    }

    /**
     * @param types the terrains to check
     *
     * @return if at least one of the specified terrains are represented in the hex at any level.
     *
     * @see Hex#containsTerrain(int, int)
     * @see Hex#containsTerrain(int)
     * @see Hex#containsAllTerrainsOf(int...)
     */
    public boolean containsAnyTerrainOf(int... types) {
        for (int type : types) {
            if (containsTerrain(type)) {
                return true;
            }
        }
        return false;
    }

    /**
     * @param types the terrains to check
     *
     * @return if at least one of the specified terrains are represented in the hex at any level.
     *
     * @see Hex#containsTerrain(int, int)
     * @see Hex#containsTerrain(int)
     * @see Hex#containsAllTerrainsOf(int...)
     */
    public boolean containsAnyTerrainOf(Set<Integer> types) {
        Set<Integer> keys = new HashSet<>(terrains.keySet());
        keys.retainAll(types);
        return !keys.isEmpty();
    }

    /**
     * @param types the terrains to check
     *
     * @return <code>true</code> if all the specified terrains are represented in the hex at any level.
     *
     * @see Hex#containsTerrain(int, int)
     * @see Hex#containsAllTerrainsOf(int...)
     * @see Hex#containsAnyTerrainOf(int...)
     */
    public boolean containsAllTerrainsOf(int... types) {
        for (int type : types) {
            if (!containsTerrain(type)) {
                return false;
            }
        }
        return true;
    }

    /**
     * @return True if there is pavement, a paved road or a bridge in the hex.
     */
    public boolean hasPavement() {
        if (containsAnyTerrainOf(Terrains.PAVEMENT, Terrains.BRIDGE)) {
            return true;
        } else {
            return hasPavedRoad();
        }
    }

    /**
     * If there's a road on this tile, and it's paved, return true
     */
    public boolean hasPavedRoad() {
        if (containsTerrain(Terrains.ROAD)) {
            return !Arrays.asList(Terrains.ROAD_LVL_DIRT, Terrains.ROAD_LVL_GRAVEL)
                  .contains(terrainLevel(Terrains.ROAD));
            //Return false if the road is dirt or gravel
        }
        return false;
    }

    /**
     * @return True if there is pavement, a road or a bridge in the hex.
     */
    public boolean hasPavementOrRoad() {
        return containsAnyTerrainOf(Terrains.PAVEMENT, Terrains.ROAD, Terrains.BRIDGE);
    }

    /**
     * @return True if there is any woods or jungle in this hex, including foliage (i.e., height 1 woods/jungle).
     */
    public boolean hasVegetation() {
        return containsAnyTerrainOf(Terrains.WOODS, Terrains.JUNGLE);
    }

    /**
     * @return The height of woods or jungle in this hex (1, 2 or 3), or 0 if there isn't any.
     */
    public int vegetationCeiling() {
        return containsTerrain(Terrains.FOLIAGE_ELEV) ? terrainLevel(Terrains.FOLIAGE_ELEV) : 0;
    }

    /**
     * @return True if there is water in this hex of at least depth 1 (i.e., not depth 0)
     */
    public boolean hasDepth1WaterOrDeeper() {
        return containsTerrain(Terrains.WATER) && (terrainLevel(Terrains.WATER) >= 1);
    }

    /**
     * @return True if there is a bridge in this hex. Tests if the hex has Terrains.BRIDGE. When true, the hex will also
     *       have Terrains.BRIDGE_ELEV and Terrains.BRIDGE_CF.
     */
    public boolean hasBridge() {
        return containsTerrain(Terrains.BRIDGE);
    }

    /**
     * Removes the hex's bridge deck with everything it carries: the bridge terrains, its field-repair badge and the road,
     * rail and mud on it. The ground and what lies on it stay. The one list of a deck's terrain, for a collapse and an
     * erase.
     */
    public void removeBridge() {
        for (int type : new int[] { Terrains.BRIDGE, Terrains.BRIDGE_CF, Terrains.BRIDGE_ELEV, Terrains.BRIDGE_REPAIRED,
                                    Terrains.BRIDGE_ROAD, Terrains.BRIDGE_RAIL, Terrains.BRIDGE_MUD }) {
            removeTerrain(type);
        }
    }

    /**
     * The mud on this hex's raised bridge deck ({@link Terrains#BRIDGE_MUD}) as MUD terrain, for a unit at
     * {@code elevation} on that deck; null anywhere else or on a dry deck. A deck at the hex level is the ground's own
     * surface, whose mud is the hex's MUD, so BRIDGE_MUD there has no effect.
     */
    public @Nullable Terrain deckMud(int elevation) {
        int deck = terrainLevel(Terrains.BRIDGE_ELEV);
        return (deck > 0) && (elevation == deck) && hasBridge() && containsTerrain(Terrains.BRIDGE_MUD)
              ? new Terrain(Terrains.MUD, 1) : null;
    }

    /** A scenario can start with the upper floors gone. Only the surviving height is a live building terrain. */
    public boolean hasRoofRubble() {
        Terrain original = getRuin(Terrains.BLDG_ELEV);
        return original != null && containsTerrain(Terrains.BUILDING)
              && terrainLevel(Terrains.BLDG_ELEV) > 0 && original.getLevel() > terrainLevel(Terrains.BLDG_ELEV);
    }

    /** Full height before a partial or complete collapse. Zero for ground without a building or its ruin. */
    public int originalBuildingHeight() {
        Terrain original = getRuin(Terrains.BLDG_ELEV);
        return original == null ? Math.max(0, terrainLevel(Terrains.BLDG_ELEV)) : original.getLevel();
    }

    /** The roof is a separate walking surface. Pavement, rubble and roads below do not describe it. */
    public @Nullable Terrain roofRubble(int elevation) {
        if (elevation <= 0 || elevation != terrainLevel(Terrains.BLDG_ELEV) || !hasRoofRubble()) { return null; }
        var rubble = getRuin(Terrains.RUBBLE);
        return rubble != null ? rubble : new Terrain(Terrains.RUBBLE, terrainLevel(Terrains.BUILDING));
    }

    private void clearRoofRubble() {
        if (ruins == null) { return; }
        ruins.remove(Terrains.BLDG_ELEV);
        ruins.remove(Terrains.RUBBLE);
    }

    /** The editor changes the surviving height. A collapse during play always uses {@link #destroyStructure}. */
    public void setStandingFloors(int floors) {
        Terrain original = getRuin(Terrains.BLDG_ELEV);
        if (original == null) { original = getTerrain(Terrains.BLDG_ELEV); }
        Terrain building = containsTerrain(Terrains.BUILDING) ? getTerrain(Terrains.BUILDING) : getRuin(Terrains.BUILDING);
        if (original == null || building == null || building.getLevel() == BuildingType.WALL.getTypeValue()
              || floors < 0 || floors > original.getLevel()) {
            throw new IllegalArgumentException("Invalid number of standing building floors: " + floors);
        }
        if (floors == 0) {
            if (containsTerrain(Terrains.BUILDING)) { destroyStructure(building.getLevel()); }
            return;
        }
        if (!containsTerrain(Terrains.BUILDING)) { restoreRuins(); }
        if (floors == original.getLevel()) {
            addTerrain(original);
            clearRoofRubble();
        } else {
            addRuin(original);
            addTerrain(new Terrain(Terrains.BLDG_ELEV, floors));
        }
    }

    /**
     * @return the level of the terrain specified, or Terrain.LEVEL_NONE if the terrain is not present in the hex
     */
    public int terrainLevel(int type) {
        Terrain terrain = getTerrain(type);
        if (terrain != null) {
            return terrain.getLevel();
        }
        return Terrain.LEVEL_NONE;
    }

    /**
     * @param type the specified type
     *
     * @return the terrain of the specified type, or <code>null</code> if the terrain is not present in the hex
     */
    public @Nullable Terrain getTerrain(int type) {
        return terrains.get(type);
    }

    /**
     * @param type  the preferred type to get
     * @param types the terrain types to check
     *
     * @return Returns the Terrain for the preferred type, then an unspecified one of the given types of Terrain, or
     *       null if none are preset.
     */
    public @Nullable Terrain getAnyTerrainOf(int type, int... types) {
        if (containsTerrain(type)) {
            return terrains.get(type);
        }

        for (int moreTypes : types) {
            if (containsTerrain(moreTypes)) {
                return terrains.get(moreTypes);
            }
        }

        return null;
    }

    /**
     * @param terrain the terrain to add to this hex
     */
    public void addTerrain(Terrain terrain) {
        terrains.put(terrain.getType(), terrain);
    }

    /**
     * @param type the terrain type to remove
     */
    public void removeTerrain(int type) {
        if ((type == Terrains.BUILDING || type == Terrains.BLDG_ELEV) && hasRoofRubble()) { clearRoofRubble(); }
        terrains.remove(type);
    }

    /**
     * Removes all Terrains from the hex.
     */
    public void removeAllTerrains() {
        if (hasRoofRubble()) { clearRoofRubble(); }
        terrains.clear();
    }

    /**
     * @return the number of terrain attributes present
     */
    public int terrainsPresent() {
        return terrains.size();
    }

    /**
     * FIXME : I should be a clone implementation, not this
     *
     * @return new hex which is equal to this
     */
    public Hex duplicate() {
        Terrain[] terrainCopy = new Terrain[Terrains.SIZE];
        for (Integer i : terrains.keySet()) {
            terrainCopy[i] = new Terrain(terrains.get(i));
        }
        Hex copy = new Hex(level, terrainCopy, theme, coords);
        copy.strategicInferno = strategicInferno;
        copy.strategicRoadDamaged = strategicRoadDamaged;
        copy.strategicWaterWidth = strategicWaterWidth;
        if (strategicPassages != null) {
            copy.strategicPassages = new HashSet<>(strategicPassages);
        }
        copy.strategicIlluminationEnd = strategicIlluminationEnd;
        copy.appearance = appearance;
        copy.decorations = decorations;
        copy.buildingReference = buildingReference;
        if (ruins != null) { ruins.values().forEach(ruin -> copy.addRuin(new Terrain(ruin))); }
        copy.groundRailRuinLevel = groundRailRuinLevel;
        copy.bridgeRailRuinLevel = bridgeRailRuinLevel;
        return copy;
    }

    /**
     * Adds terrain modifiers to PSRs made in this hex
     */
    public void applyTerrainPilotingModifiers(EntityMovementMode moveMode, PilotingRollData roll,
          boolean enteringRubble) {
        terrains.values().forEach(t -> t.applyPilotingModifier(moveMode, roll, enteringRubble));
    }

    /**
     * @return extra movement cost for entering the hex
     */
    public int movementCost(Entity entity) {
        int rv = 0;
        for (final Terrain terrain : terrains.values()) {
            rv += terrain.movementCost(entity);
        }
        return rv;
    }

    /**
     * @return the modifier to the roll to ignite this hex
     */
    public int getIgnitionModifier() {
        int mod = 0;
        for (final Terrain terrain : terrains.values()) {
            if (terrain != null) {
                mod += terrain.ignitionModifier();
            }
        }
        return mod;
    }

    /**
     * @return if this hex is ignitable
     */
    public boolean isIgnitable() {
        return (containsTerrain(Terrains.WOODS) || containsTerrain(Terrains.JUNGLE)
              || containsTerrain(Terrains.BUILDING) || containsTerrain(Terrains.FUEL_TANK)
              || containsTerrain(Terrains.FIELDS) || containsTerrain(Terrains.INDUSTRIAL));
    }

    /**
     * Returns true if the hex is valid for takeoff - either clear, has pavement, or a road
     */
    public boolean isClearForTakeoff() {
        if (hasPavementOrRoad()) {
            return true;
        }
        return getBaseTerrainType() == 0;
    }

    public boolean isClearForLanding() {
        return !containsTerrain(Terrains.IMPASSABLE);
    }

    /**
     * Returns the "Base Terrain" for the hex, or 0 if it is clear
     */
    public int getBaseTerrainType() {
        for (int terrain : terrains.keySet()) {
            if (Terrains.isBaseTerrain(terrain)) {
                return terrain;
            }
        }
        return 0;
    }

    public int getFireTurn() {
        return fireTurn;
    }

    public void incrementFireTurn() {
        fireTurn = fireTurn + 1;
    }

    public void resetFireTurn() {
        fireTurn = 0;
    }

    /**
     * get any modifiers to a bog-down roll in this hex. Takes the worst modifier. If there is no bog-down chance in
     * this hex, then it returns TargetRoll.AUTOMATIC_SUCCESS
     */
    public int getBogDownModifier(EntityMovementMode moveMode, boolean largeVee) {
        int mod = TargetRoll.AUTOMATIC_SUCCESS;
        for (final Terrain terrain : terrains.values()) {
            if ((terrain != null) && (mod < terrain.getBogDownModifier(moveMode, largeVee))) {
                mod = terrain.getBogDownModifier(moveMode, largeVee);
            }
        }
        return mod;
    }

    /**
     * get any modifiers to an unstuck roll in this hex.
     */
    public void getUnstuckModifier(int elev, PilotingRollData rollTarget) {
        for (final Terrain terrain : terrains.values()) {
            terrain.getUnstuckModifier(elev, rollTarget);
        }
    }

    /** Manual cliff edges apply to drops of one or two floor levels; larger drops are generated automatically. */
    public boolean canHaveCliffTopTowards(@Nullable Hex otherHex) {
        return otherHex != null && (floor() - otherHex.floor() == 1 || floor() - otherHex.floor() == 2);
    }

    /** Whether an authored cliff edge faces this neighbor. */
    public boolean hasCliffTopTowards(Hex otherHex) {
        return containsTerrain(Terrains.CLIFF_TOP)
              && getTerrain(Terrains.CLIFF_TOP).hasExitsSpecified()
              && ((getTerrain(Terrains.CLIFF_TOP).getExits() & (1 << coords.direction(otherHex.getCoords()))) != 0);
    }

    /** Returns the position of this hex on the board. */
    public Coords getCoords() {
        return coords;
    }

    /**
     * Sets the coords of this hex. DO NOT USE outside board.java! WILL NOT MOVE THE HEX. Only the position of the hex
     * in the board's data[] determines the actual location of the hex.
     */
    public void setCoords(Coords c) {
        coords = c;
    }

    /**
     * Terrain types that never make a hex unclear ({@link #isClear}): art tokens (cleared rubble aside), automatic and
     * authored edge markers, lying limbs, metal content (sensors only), deployment zones, the woods' height helper, a
     * malformed "none", the bridge family with what its deck carries: a bridge above the ground is judged by
     * {@link #isClearDeck}; and the ground rail, which counts while intact ({@link RailRoute#groundRail}).
     */
    private static final Set<Integer> NOT_CLEARING = Set.of(0, Terrains.FLUFF, Terrains.GROUND_FLUFF,
          Terrains.ROAD_FLUFF, Terrains.WATER_FLUFF, Terrains.BLDG_FLUFF, Terrains.ARMS, Terrains.LEGS,
          Terrains.METAL_CONTENT, Terrains.DEPLOYMENT_ZONE, Terrains.CLIFF_TOP, Terrains.CLIFF_BOTTOM,
          Terrains.INCLINE_TOP, Terrains.INCLINE_BOTTOM, Terrains.INCLINE_HIGH_TOP, Terrains.INCLINE_HIGH_BOTTOM,
          Terrains.FOLIAGE_ELEV, Terrains.BRIDGE, Terrains.BRIDGE_CF, Terrains.BRIDGE_ELEV, Terrains.BRIDGE_REPAIRED,
          Terrains.BRIDGE_ROAD, Terrains.BRIDGE_RAIL, Terrains.BRIDGE_MUD, Terrains.RAIL);

    /**
     * Whether the hex's ground is CLEAR (the rules' "clear hex", e.g. TO:AR p.57 and p.61): it shows only basic ground.
     * Looks, themes, art tokens and placed objects never count, nor do inclines. Any other terrain does (water of any
     * depth, woods, rough, rubble, roads, pavement, mud, snow, ice, buildings, heavy industry and every other structure,
     * smoke, fire...), and so do cleared rubble, a rail on the ground and a built bridge deck at the hex's level (its
     * surface). A bridge above the ground and a suspended maglev do not.
     */
    public boolean isClear() {
        for (int type : terrains.keySet()) {
            if (!NOT_CLEARING.contains(type)) {
                return false;
            }
        }
        return Math.max(terrainLevel(Terrains.FLUFF), terrainLevel(Terrains.GROUND_FLUFF))
              < Terrains.CLEARED_RUBBLE_FLUFF_BASE
              && !(hasBridge() && terrainLevel(Terrains.BRIDGE_ELEV) <= 0 && !isClearDeck())
              && !RailRoute.groundRail(this);
    }

    /**
     * Whether the hex's bridge deck is CLEAR: a natural bridge ({@link HexAppearance#NATURAL_BRIDGE}) carrying no road,
     * no rail and no mud. A built deck never is; an untyped bridge is built, as the 3D board draws it.
     */
    public boolean isClearDeck() {
        return hasBridge() && HexAppearance.bridgeBuilt(getAppearance()) == Boolean.FALSE
              && !containsAnyTerrainOf(Terrains.BRIDGE_ROAD, Terrains.BRIDGE_MUD) && !RailRoute.deckRail(this);
    }

    /** Determine whether a minefield of the given type can be placed here.
     * @param minefieldType one of the constants from the Minefield class
     */
    public boolean canPlaceMinefield(int minefieldType) {
    	switch (minefieldType) {
    	case Minefield.TYPE_TRIPWIRE:
    		return !containsAnyTerrainOf(Terrains.INVALID_TRIPWIRE_TERRAIN);
    	case Minefield.TYPE_PITFALL:
    		return !containsAnyTerrainOf(Terrains.INVALID_PITFALL_TERRAIN);
    	}

    	return true;
    }

    /**
     * Returns true when the hex has no invalid terrain. When the given list of errors is not null, any error reports
     * from this hex are added to it.
     *
     * @param errors A list to add error messages to
     *
     * @return True if the hex is valid
     */
    public boolean isValid(@Nullable List<String> errors) {
        List<String> newErrors = new ArrayList<>();

        // Check individual terrains for validity
        for (final Terrain terrain : terrains.values()) {
            if (terrain == null) {
                newErrors.add("Hex contains a null terrain.");
            } else {
                terrain.isValid(newErrors);
            }
        }

        // Rapids
        if (containsTerrain(Terrains.RAPIDS)) {
            if (!containsTerrain(Terrains.WATER)) {
                newErrors.add("Rapids must occur within water.");
            }

            if (depth() < 1) {
                newErrors.add("Rapids must occur in depth 1 or greater.");
            }
        }

        // Foliage (Woods and Jungles)
        if (containsTerrain(Terrains.WOODS) && containsTerrain(Terrains.JUNGLE)) {
            newErrors.add("Woods and Jungle cannot appear in the same hex.");
        }

        if ((containsTerrain(Terrains.WOODS) || containsTerrain(Terrains.JUNGLE))
              && containsTerrain(Terrains.FOLIAGE_ELEV)) {
            int wl = terrainLevel(Terrains.WOODS);
            int jl = terrainLevel(Terrains.JUNGLE);
            int el = terrainLevel(Terrains.FOLIAGE_ELEV);

            boolean isLightOrHeavy = wl == 1 || jl == 1 || wl == 2 || jl == 2;
            boolean isUltra = wl == 3 || jl == 3;

            if (!((el == 1) || (isLightOrHeavy && el == 2) || (isUltra && el == 3))) {
                newErrors.add(
                      "Foliage elevation is wrong, must be 1 or 2 for Light/Heavy and 1 or 3 for Ultra Woods/Jungle.");
            }
        }
        if (!(containsTerrain(Terrains.WOODS) || containsTerrain(Terrains.JUNGLE))
              && containsTerrain(Terrains.FOLIAGE_ELEV)) {
            newErrors.add("Woods and Jungle Elevation terrain present without Woods or Jungle.");
        }

        // Buildings must have at least BUILDING, BLDG_ELEV and BLDG_CF; a destroyed one leaves its class, armour and art,
        // as a collapse does (Board#collapseBuilding).
        if (getRuin(Terrains.BUILDING) == null && containsAnyTerrainOf(Terrains.BUILDING, Terrains.BLDG_ELEV, Terrains.BLDG_CF, Terrains.BLDG_FLUFF,
              Terrains.BLDG_ARMOR, Terrains.BLDG_CLASS, Terrains.BLDG_BASE_COLLAPSED, Terrains.BLDG_BASEMENT_TYPE)
              && !containsAllTerrainsOf(Terrains.BUILDING, Terrains.BLDG_ELEV, Terrains.BLDG_CF)) {
            newErrors.add("Incomplete Building! A hex with any building terrain must at least contain "
                  + "a building type, building elevation and building CF.");
        }

        // Bridges must have all BRIDGE, BRIDGE_ELEV and BRIDGE_CF
        if (containsAnyTerrainOf(Terrains.BRIDGE, Terrains.BRIDGE_ELEV, Terrains.BRIDGE_CF, Terrains.BRIDGE_MUD)
              && !containsAllTerrainsOf(Terrains.BRIDGE, Terrains.BRIDGE_ELEV, Terrains.BRIDGE_CF)) {
            newErrors.add("Incomplete Bridge! A hex with any bridge terrain must contain "
                  + "the bridge type, bridge elevation and the bridge CF.");
        }

        // A deck can lie under water, but not under the ground the water stands on.
        if (hasBridge() && containsTerrain(Terrains.BRIDGE_ELEV) && terrainLevel(Terrains.BRIDGE_ELEV) < -depth()) {
            newErrors.add("Bridge below the ground! A bridge deck must not lie lower than the floor of its hex.");
        }

        // A road or rail on a deck needs the bridge, and runs only along its exits. Automatic bridge exits follow the
        // neighbours, so only specified ones can be checked here.
        Terrain bridge = getTerrain(Terrains.BRIDGE);
        for (int deckWay : new int[] { Terrains.BRIDGE_ROAD, Terrains.BRIDGE_RAIL }) {
            Terrain way = getTerrain(deckWay);
            if (way == null) {
                continue;
            }
            String name = Terrains.getDisplayName(deckWay, way.getLevel());
            if (bridge == null) {
                newErrors.add(name + " needs a bridge in its hex.");
            } else if (bridge.hasExitsSpecified() && ((way.getExits() & ~bridge.getExits() & 63) != 0)) {
                newErrors.add(name + " leaves by a side the bridge has no exit to.");
            }
        }

        // Fuel Tanks must have all of FUEL_TANK, _ELEV, _CF and _MAGN
        if (containsAnyTerrainOf(Terrains.FUEL_TANK, Terrains.FUEL_TANK_CF,
              Terrains.FUEL_TANK_ELEV, Terrains.FUEL_TANK_MAGN)
              && !containsAllTerrainsOf(Terrains.FUEL_TANK, Terrains.FUEL_TANK_CF,
              Terrains.FUEL_TANK_ELEV, Terrains.FUEL_TANK_MAGN)) {
            newErrors.add("Incomplete Fuel Tank! A hex with any fuel tank terrain must contain "
                  + "the fuel tank type, elevation, CF and the fuel tank magnitude.");
        }

        if (containsAllTerrainsOf(Terrains.FUEL_TANK, Terrains.BUILDING)) {
            newErrors.add("A hex cannot have both a Building and a Fuel Tank.");
        }

        if (errors != null) {
            errors.addAll(newErrors);
        }

        return newErrors.isEmpty();
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder("Level: ").append(getLevel()).append("  Features: ");
        for (final Terrain terrain : terrains.values()) {
            if (terrain != null) {
                switch (terrain.getType()) {
                    case Terrains.WOODS:
                        if (terrain.getLevel() == 2) {
                            sb.append("Heavy Woods");
                        } else if (terrain.getLevel() == 1) {
                            sb.append("Light Woods");
                        } else {
                            sb.append("??? Woods");
                        }
                        break;
                    case Terrains.WATER:
                        sb.append("Water, depth: ").append(terrain.getLevel());
                        break;
                    case Terrains.ROAD:
                        sb.append("Road");
                        break;
                    case Terrains.ROUGH:
                        sb.append("Rough");
                        break;
                    case Terrains.RUBBLE:
                        sb.append("Rubble");
                        break;
                    case Terrains.SWAMP:
                        sb.append("Swamp");
                        break;
                    case Terrains.ARMS:
                        sb.append("Arm");
                        break;
                    case Terrains.LEGS:
                        sb.append("Leg");
                        break;
                    default:
                        sb.append(Terrains.getName(terrain.getType())).append("(")
                              .append(terrain.getLevel()).append(", ")
                              .append(terrain.getTerrainFactor()).append(")");
                }
                sb.append("; ");
            }
        }

        return sb.toString();
    }

    /**
     * Returns a string representation of this Hex to use for copy/paste actions. The string contains the elevation,
     * theme and terrains of this Hex except automatic terrains (such as inclines). The generated string can be parsed
     * to generate a copy of the hex using {@link #parseClipboardString(String)}.
     *
     * @return A string representation to use when copying a hex to the clipboard.
     */
    public String getClipboardString() {
        // Only the native clipboard carries looks and a destroyed structure's ruin.
        if (hasAppearance() || hasRuins()) { return BoardFile.clipboard(this); }
        StringBuilder hexString = new StringBuilder("MegaMek Hex///");
        hexString.append("Level###").append(getLevel()).append("///");
        hexString.append("Theme###").append(getTheme()).append("///");
        hexString.append("Terrain###");
        List<String> terrains = Arrays.stream(getTerrainTypes())
              .filter(t -> !Terrains.AUTOMATIC.contains(t))
              .mapToObj(t -> getTerrain(t).toString()).collect(Collectors.toList());
        hexString.append(String.join(";", terrains));
        return hexString.toString();
    }

    /**
     * Returns a new Hex parsed from a clipboard string representation. Returns null when the clipboard String is not
     * created by {@link #getClipboardString()} (i.e., when it does not at least start with "MegaMek Hex").
     *
     * @param clipboardString The string representation of the Hex to parse
     *
     * @return A hex containing any features that could be parsed from clipboardString
     */
    public static @Nullable Hex parseClipboardString(String clipboardString) {
        if (clipboardString.startsWith("MegaMek Hex2\n")) {
            try { return BoardFile.fromClipboard(clipboardString); }
            catch (java.io.IOException failure) { return null; }
        }
        if (!clipboardString.startsWith("MegaMek Hex")) {
            return null;
        }

        String theme = "";
        int hexLevel = 0;
        String terrainString = "";
        String[] tokens = clipboardString.split("///");
        for (String token : tokens) {
            String[] infos = token.split("###");
            if (infos.length < 2) {
                continue;
            }
            switch (infos[0]) {
                case "MegaMek Hex":
                    // This is just a header
                case "Level":
                    try {
                        hexLevel = Integer.parseInt(infos[1]);
                    } catch (NumberFormatException ignored) {
                        // hexLevel stays at 0
                    }
                    break;
                case "Theme":
                    // getClipboardString writes a hex without a theme as "null"
                    theme = infos[1].equals("null") ? "" : infos[1];
                    break;
                case "Terrain":
                    terrainString = infos[1];
                    break;
            }
        }
        Hex hex = new Hex(hexLevel, terrainString, theme, new Coords(0, 0));
        hex.normalizeImportedRoad();
        return hex;
    }
}
