/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import jakarta.annotation.Nullable;
import megamek.client.ui.tileset.EquipmentModelPolicy;
import megamek.client.ui.tileset.UnitModelEquipment;
import megamek.client.ui.util.PlayerColour;
import megamek.common.alphaStrike.conversion.ASConverter;
import megamek.common.battleArmor.BattleArmor;
import megamek.common.battlefieldSupport.BFSAssetType;
import megamek.common.battlefieldSupport.BattlefieldSupportAsset;
import megamek.common.battlefieldSupport.OverlayStyle;
import megamek.common.battlefieldSupport.StripeDirection;
import megamek.common.board.Coords;
import megamek.common.equipment.WeaponMounted;
import megamek.common.icons.Camouflage;
import megamek.common.options.OptionsConstants;
import megamek.common.units.AbstractBuildingEntity;
import megamek.common.units.BuildingConstruction;
import megamek.common.units.ConvInfantry;
import megamek.common.units.Entity;
import megamek.common.units.EntityMovementMode;
import megamek.common.units.EntityWeightClass;
import megamek.common.units.FighterSquadron;
import megamek.common.units.Infantry;
import megamek.common.units.Mek;
import megamek.common.units.MobileStructure;
import megamek.common.units.ProneCause;
import megamek.common.units.ProtoMek;
import megamek.common.units.QuadMek;
import megamek.common.units.Tank;
import megamek.common.units.TripodMek;

/** Swing-owned capture after visibility filtering. Structure changes are independent of pose and damage changes. */
record UnitModelState(Structure structure, Appearance appearance, Pose pose) {
    record Structure(EntityMovementMode movement, List<UnitModelEquipment.Mount> equipment, List<Integer> members,
          int activeTroopers, boolean externalSearchlight, MekAnatomy anatomy, BodyForm bodyForm,
          UnitFamilyScale family, String unitIcon, int fieldGuns, @Nullable Building building) {
        Structure(EntityMovementMode movement, List<UnitModelEquipment.Mount> equipment, List<Integer> members,
              int activeTroopers, boolean externalSearchlight, MekAnatomy anatomy, BodyForm bodyForm,
              UnitFamilyScale family, String unitIcon, int fieldGuns) {
            this(movement, equipment, members, activeTroopers, externalSearchlight, anatomy, bodyForm, family, unitIcon,
                  fieldGuns, null);
        }
        Structure(EntityMovementMode movement, List<UnitModelEquipment.Mount> equipment, List<Integer> members,
              int activeTroopers, boolean externalSearchlight, MekAnatomy anatomy, BodyForm bodyForm,
              UnitFamilyScale family) {
            this(movement, equipment, members, activeTroopers, externalSearchlight, anatomy, bodyForm, family, null, 0);
        }
        Structure(EntityMovementMode movement, List<UnitModelEquipment.Mount> equipment, List<Integer> members,
              int activeTroopers, boolean externalSearchlight, MekAnatomy anatomy, BodyForm bodyForm) {
            this(movement, equipment, members, activeTroopers, externalSearchlight, anatomy, bodyForm,
                  anatomy == null ? UnitFamilyScale.DEFAULT : UnitFamilyScale.MEK);
        }
        Structure(EntityMovementMode movement, List<UnitModelEquipment.Mount> equipment, List<Integer> members,
              int activeTroopers, boolean externalSearchlight, MekAnatomy anatomy) {
            this(movement, equipment, members, activeTroopers, externalSearchlight, anatomy, null);
        }
        Structure(EntityMovementMode movement, List<UnitModelEquipment.Mount> equipment, List<Integer> members,
              int activeTroopers, boolean externalSearchlight) {
            this(movement, equipment, members, activeTroopers, externalSearchlight, null);
        }

        Structure {
            equipment = List.copyOf(equipment);
            members = List.copyOf(members);
        }

        String iconKey() {
            return unitIcon == null ? null : unitIcon.replace('\\', '/').toLowerCase(Locale.ROOT);
        }

        /** The same structure carrying only {@code mounts}: one roof turret or wall casemate of a building. */
        Structure withEquipment(List<UnitModelEquipment.Mount> mounts) {
            return new Structure(movement, mounts, members, activeTroopers, externalSearchlight, anatomy, bodyForm, family,
                  unitIcon, fieldGuns, building);
        }
    }

    /**
     * Where an advanced building's weapons sit in its drawn hex: the hex's height in levels, and each wall weapon's
     * casemate. A weapon not listed rides the roof turret; {@code capital}: one of those is capital or sub-capital
     * (BuildingConstruction#isCapital), so the turret is drawn at capital scale. The turret stands at {@code roofX},
     * {@code roofY} off the hex's middle ({@link #roofSpot}).
     */
    record Building(int height, Map<Integer, Wall> walls, boolean capital, float roofX, float roofY) {
        Building {
            walls = Map.copyOf(walls);
        }

        Building(int height, Map<Integer, Wall> walls) {
            this(height, walls, false, 0, 0);
        }
    }

    /**
     * A wall weapon's casemate: the face it fires from, 0-5 clockwise from the building's front, whose three hexsides
     * are its arc, and its floor, 0 for the ground floor; where the hull meets that face in a nose short of its hexside,
     * that nose ({@link #nose}), else ({@code null}) its wall stands on the hexside.
     */
    record Wall(int face, int floor, @Nullable Nose nose) { }

    /**
     * An Angled hull's nose on a face (KitOutline#NOSE): two walls meeting on the face's axis, each leaning back toward
     * the next face's nose, or, where the hex is joined across that next face, running out to the hex corner there;
     * {@code before} the face counter-clockwise of it, {@code after} the one clockwise.
     */
    record Nose(boolean beforeJoined, boolean afterJoined) { }

    /**
     * The faces of a mobile structure's hex {@code hex}, 0-5 clockwise from the building's front, it is joined to another
     * of its hexes across; null for a static building, whose walls stand on its hexsides.
     */
    private static boolean[] joined(AbstractBuildingEntity building, Coords hex) {
        if (!(building instanceof MobileStructure) || hex == null) { return null; }
        var footprint = building.getCoordsList();
        boolean[] result = new boolean[6];
        for (int face = 0; face < 6; face++) {
            result[face] = footprint.contains(hex.translated((face + building.getFacing()) % 6));
        }
        return result;
    }

    private static boolean lone(boolean[] joined) {
        int count = 0;
        for (boolean face : joined) { count += face ? 1 : 0; }
        return count == 1;
    }

    /**
     * Where a mobile structure's hull, drawn Angled (BoardFeatures#mobile), meets face {@code face} of a hex joined
     * across {@code joined}: a nose on every outside face but the far end of a hex joined on one side alone, which runs
     * on almost to its hexside. A static building's walls stand on its hexsides: null.
     */
    private static Nose nose(boolean[] joined, int face) {
        if (joined == null || lone(joined) && joined[(face + 3) % 6]) { return null; }
        return new Nose(joined[(face + 5) % 6], joined[(face + 1) % 6]);
    }

    /**
     * Where a mobile structure's roof turret stands in a hex joined across {@code joined}, off its middle, in the model's
     * frame (face f's axis is (sin 60f, cos 60f)) and kit units (KitOutline): the point of the hex with the most room
     * between the hull's walls (Nose) on its outside faces and the hexsides it shares, so a turret the hull's walls would
     * leave overhanging moves toward the rest of the structure. A static building's, and a hex the hull leaves room
     * evenly round, stand in the middle.
     */
    static float[] roofSpot(boolean[] joined) {
        if (joined == null || java.util.stream.IntStream.range(0, 6).noneMatch(face -> joined[face])) { return new float[2]; }
        // Each limit as {nx, ny, c}: the room inside it at (x, y) is nx * x + ny * y + c.
        List<double[]> limits = new ArrayList<>();
        for (int face = 0; face < 6; face++) {
            double[] axis = axis(face);
            if (joined[face] || lone(joined) && joined[(face + 3) % 6]) {
                limits.add(new double[] { -axis[0], -axis[1], KitOutline.H });
                continue;
            }
            double[] apex = { KitOutline.NOSE * axis[0], KitOutline.NOSE * axis[1] };
            for (int side : new int[] { -1, 1 }) {
                int next = (face + side + 6) % 6;
                double angle = Math.toRadians(60 * face + 30 * side);
                double[] end = joined[next] ? new double[] { KitOutline.R * Math.sin(angle), KitOutline.R * Math.cos(angle) }
                      : new double[] { KitOutline.NOSE * axis(next)[0], KitOutline.NOSE * axis(next)[1] };
                double dx = end[0] - apex[0], dy = end[1] - apex[1], length = Math.hypot(dx, dy);
                double nx = dy / length, ny = -dx / length;
                if (nx * apex[0] + ny * apex[1] > 0) { nx = -nx; ny = -ny; }
                limits.add(new double[] { nx, ny, -(nx * apex[0] + ny * apex[1]) });
            }
        }
        float bestX = 0, bestY = 0;
        double best = room(limits, 0, 0);
        for (int x = (int) -KitOutline.H; x <= KitOutline.H; x++) {
            for (int y = (int) -KitOutline.H; y <= KitOutline.H; y++) {
                double room = room(limits, x, y);
                if (room > best + 1e-6) { best = room; bestX = x; bestY = y; }
            }
        }
        return new float[] { bestX, bestY };
    }

    private static Building building(AbstractBuildingEntity armed, Coords hex, Map<Integer, Wall> walls, boolean capital) {
        float[] roof = roofSpot(joined(armed, hex));
        return new Building(hex == null ? 1 : armed.getHeight(hex), walls, capital, roof[0], roof[1]);
    }

    private static double[] axis(int face) {
        double angle = Math.toRadians(60 * face);
        return new double[] { Math.sin(angle), Math.cos(angle) };
    }

    private static double room(List<double[]> limits, double x, double y) {
        double room = Double.MAX_VALUE;
        for (double[] limit : limits) { room = Math.min(room, limit[0] * x + limit[1] * y + limit[2]); }
        return room;
    }

    /** Family-only structure; resting proportions never depend on transient gameplay height or posture. */
    record BodyForm(String configuration, int size, int turrets, List<FlightMember> fighters) {
        BodyForm(String configuration, int size, int turrets) {
            this(configuration, size, turrets, List.of());
        }

        BodyForm {
            fighters = List.copyOf(fighters);
        }
    }

    /** A squadron borrows actual visible member state; it never creates additional game entities. */
    record FlightMember(int id, Structure structure) { }

    /**
     * @param miniatureHeightScale the physical miniature's height as a multiple of the reference assault miniature,
     *                             or {@code null} when the unit is not on the {@link MiniatureHeights} list
     */
    record MekAnatomy(String configuration, List<String> hands, List<String> lowerArms, int size, int weightClass,
          @Nullable Float miniatureHeightScale) {
        MekAnatomy(String configuration, List<String> hands, List<String> lowerArms, int size, int weightClass) {
            this(configuration, hands, lowerArms, size, weightClass, null);
        }

        MekAnatomy(String configuration, List<String> hands, List<String> lowerArms) {
            this(configuration, hands, lowerArms, 3, EntityWeightClass.WEIGHT_HEAVY);
        }

        MekAnatomy {
            hands = List.copyOf(hands);
            lowerArms = List.copyOf(lowerArms);
        }

        boolean superHeavy() {
            return weightClass == EntityWeightClass.WEIGHT_SUPER_HEAVY;
        }
    }

    /** {@code bodyStage}: the whole-body damage overlay ({@link UnitModelSelection#bodyStage}), null for none. */
    record Appearance(Set<Integer> inoperableEquipment, boolean searchlightOn, Camo camo,
          Map<Integer, Appearance> fighters, UnitDamageDisplay.Stage bodyStage) {
        Appearance(Set<Integer> inoperableEquipment, boolean searchlightOn, Camo camo,
              Map<Integer, Appearance> fighters) {
            this(inoperableEquipment, searchlightOn, camo, fighters, null);
        }
        Appearance(Set<Integer> inoperableEquipment, boolean searchlightOn, Camo camo) {
            this(inoperableEquipment, searchlightOn, camo, Map.of());
        }

        Appearance {
            inoperableEquipment = Set.copyOf(inoperableEquipment);
            fighters = Map.copyOf(fighters);
        }

        /** A squadron names each fighter's root after its own unit ID. */
        int fighter(String root) {
            for (int id : fighters.keySet()) {
                if (root.equals("fighter-" + id)) { return id; }
            }
            return -1;
        }
    }

    /** Resolved pixels cross the Swing boundary; neither the icon nor an AWT image reaches the renderer. */
    record Camo(String category, String filename, int rotation, int scale, int rgb, BoardScene.Pixels image,
          Marker marker) {
        float density() { return 10f / Math.max(1, scale); }
    }

    record Marker(int rgb, StripeDirection direction, OverlayStyle style, BoardScene.Pixels image) { }

    /**
     * @param canHullDown whether a combat vehicle could go hull down where it is, as only a fortified hex lets it
     *                    (TO:AR p.19), hull down or not
     */
    record Pose(ProneCause proneCause, int facing, int secondaryFacing, megamek.common.units.UnitLocation.Form form,
          boolean dead, boolean armsFlipped, boolean hullDown, boolean canHullDown) {
        Pose(ProneCause proneCause, int facing, int secondaryFacing, megamek.common.units.UnitLocation.Form form,
              boolean dead, boolean armsFlipped, boolean hullDown) {
            this(proneCause, facing, secondaryFacing, form, dead, armsFlipped, hullDown, false);
        }
        Pose(ProneCause proneCause, int facing, int secondaryFacing, megamek.common.units.UnitLocation.Form form,
              boolean dead, boolean armsFlipped) {
            this(proneCause, facing, secondaryFacing, form, dead, armsFlipped, false);
        }
        Pose(ProneCause proneCause, int facing, int secondaryFacing, megamek.common.units.UnitLocation.Form form,
              boolean dead) {
            this(proneCause, facing, secondaryFacing, form, dead, false);
        }
        Pose(ProneCause proneCause, int facing, int secondaryFacing, megamek.common.units.UnitLocation.Form form) {
            this(proneCause, facing, secondaryFacing, form, false);
        }
        Pose(ProneCause proneCause, int facing, int secondaryFacing) {
            this(proneCause, facing, secondaryFacing, null);
        }
    }

    static UnitModelState capture(Entity entity) {
        return capture(entity, null);
    }

    static UnitModelState capture(Entity entity, String unitIcon) {
        return capture(entity, unitIcon, -1);
    }

    /**
     * The Swing-owned tileset supplies the icon identity; the renderer only receives this immutable snapshot.
     *
     * @param part the drawn part of a large unit, or -1 for all of it: an armed building drawn hex by hex captures only
     *             the equipment in that hex
     */
    static UnitModelState capture(Entity entity, String unitIcon, int part) {
        List<UnitModelEquipment.Mount> equipment = new ArrayList<>();
        Set<Integer> inoperable = new TreeSet<>();
        var armed = entity instanceof AbstractBuildingEntity building && UnitModelEquipment.armedStructure(building)
              ? building : null;
        var hex = armed == null ? null : part < 0 ? armed.getPosition() : armed.getSecondaryPositions().get(part);
        Map<Integer, Wall> walls = new HashMap<>();
        boolean capital = false;
        for (var mount : entity.getEquipment()) {
            if (armed != null && part >= 0 && !java.util.Objects.equals(hex, armed.getLocationCoords(mount.getLocation()))) {
                continue;
            }
            // A building's turret-mounted weapons ride its roof; one facing a wall fires from a casemate in it.
            if (armed != null && mount instanceof WeaponMounted weapon && UnitModelEquipment.wallMounted(armed, weapon)) {
                walls.put(mount.getEquipmentNum(), new Wall(weapon.getFacing(), armed.getLocationLevel(mount.getLocation()),
                      nose(joined(armed, armed.getLocationCoords(mount.getLocation())), weapon.getFacing())));
            } else if (armed != null && mount instanceof WeaponMounted && BuildingConstruction.isCapital(mount.getType())) {
                capital = true;
            }
            var visual = UnitModelEquipment.describe(entity, mount);
            if (visual.policy() != EquipmentModelPolicy.NONE) {
                equipment.add(visual);
                if (mount.isInoperable()) {
                    inoperable.add(mount.getEquipmentNum());
                }
            }
        }
        List<Integer> members = new ArrayList<>();
        int troopers = 0;
        if (entity instanceof BattleArmor armor) {
            for (int location = 1; location < armor.locations(); location++) {
                if (armor.getInternal(location) > 0) {
                    members.add(location);
                }
            }
            troopers = members.size();
        } else if (entity instanceof Infantry infantry) {
            troopers = Math.max(0, infantry.getActiveTroopers());
        } else if (entity instanceof BattlefieldSupportAsset asset
              && (asset.getAssetType() == BFSAssetType.CONV_INFANTRY || asset.getAssetType() == BFSAssetType.BATTLE_ARMOR)) {
            // A support card has no personnel locations. Its family marker is one representative figure.
            troopers = 1;
            members.add(1);
        }
        Camouflage camo = entity.getCamouflageOrElseOwners();
        Marker marker = entity instanceof BattlefieldSupportAsset && camo != null && camo.getOverlayStyle().isVisible()
              ? new Marker(camo.getOverlayColor().getRGB(), camo.getOverlayDirection(), camo.getOverlayStyle(), null) : null;
        Camo appearance = camo == null ? null : new Camo(camo.getCategory(), camo.getFilename(),
              camo.getRotationAngle(), camo.getScale(),
              camo.isColourCamouflage() ? PlayerColour.parseFromString(camo.getFilename()).getHex() : 0xFFFFFF, null, marker);
        MekAnatomy anatomy = entity instanceof Mek mek ? new MekAnatomy(mek instanceof QuadMek ? "quad"
              : mek instanceof TripodMek ? "tripod" : "biped",
              UnitModelEquipment.armsWith(mek, Mek.ACTUATOR_HAND), UnitModelEquipment.armsWith(mek, Mek.ACTUATOR_LOWER_ARM),
              ASConverter.sizeFor(mek), mek.getWeightClass(),
              MiniatureHeights.instance().heightScale(mek.getUnitFileUUID())) : null;
        List<FlightMember> fighters = new ArrayList<>();
        Map<Integer, Appearance> fighterAppearances = new HashMap<>();
        if (entity instanceof FighterSquadron squadron && entity.getGame() != null) {
            for (var fighter : squadron.getActiveSubEntities()) {
                var member = capture(fighter);
                fighters.add(new FlightMember(fighter.getId(), member.structure()));
                fighterAppearances.put(fighter.getId(), member.appearance());
            }
        }
        var movement = entity instanceof megamek.common.units.QuadVee ? EntityMovementMode.QUAD : entity.getMovementMode();
        var form = new BodyForm(entity instanceof ProtoMek proto ? (proto.isQuad() ? "quad-proto"
              : proto.isGlider() ? "glider-proto" : "proto") : movement.name(),
              anatomy != null ? anatomy.size() : ASConverter.canConvert(entity) ? ASConverter.sizeFor(entity) : 2,
              entity instanceof Tank tank ? tank.getTurretCount() : 0, fighters);
        // Meks/vehicles receive a generic rules searchlight at game start; that is not an authored lamp housing.
        // The design quirk still describes hardware when optional quirk effects are disabled. Mounted lamps
        // already have their own equipment entries, and explicitly added lights on other families remain visible.
        boolean externalLamp = entity.hasExternalSearchlight() && (!entity.getsAutoExternalSearchlight()
              || entity.getQuirks().booleanOption(OptionsConstants.QUIRK_POS_SEARCHLIGHT));
        return new UnitModelState(new Structure(movement, equipment, members, troopers,
              externalLamp, anatomy, form, UnitFamilyScale.forEntity(entity), unitIcon,
              entity instanceof ConvInfantry infantry ? infantry.activeFieldWeapons().size() : 0,
              armed == null ? null : building(armed, hex, walls, capital)),
              new Appearance(inoperable, entity.isUsingSearchlight(), appearance, fighterAppearances,
                    UnitModelSelection.bodyStage(entity)),
              new Pose(entity instanceof Mek ? entity.getProneCause() : ProneCause.NONE,
                    entity.getFacing(), entity.getSecondaryFacing(), megamek.common.units.UnitLocation.Form.capture(entity),
                    entity.isDestroyed() || entity.isDoomed(),
                    // Ask both: a unit that cannot flip should never be shown flipped, whatever the flag says.
                    entity.canFlipArms() && entity.getArmsFlipped(), entity.isHullDown(), canHullDown(entity)));
    }

    /** Whether a combat vehicle could go hull down where it is: a fortified hex, with the rule in play (TO:AR p.19). */
    private static boolean canHullDown(Entity entity) {
        var game = entity.getGame();
        var hex = game == null ? null : game.getHexOf(entity);
        return entity instanceof Tank tank && tank.isHullDownCapable() && hex != null
              && hex.containsTerrain(megamek.common.units.Terrains.FORTIFIED)
              && game.getOptions().booleanOption(OptionsConstants.ADVANCED_GROUND_MOVEMENT_TAC_OPS_HULL_DOWN);
    }
}
