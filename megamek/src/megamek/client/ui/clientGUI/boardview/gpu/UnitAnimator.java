/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.UnitRig.LEGS;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;

import megamek.common.units.EntityMovementType;
import megamek.common.units.FallSide;
import megamek.common.units.ProneCause;
import org.megamek.render.math.MathUtils;
import org.megamek.render.math.Matrix4;
import org.megamek.render.math.Quaternion;
import org.megamek.render.math.Vector3;

/** Per-unit rigid pose state, evaluated from authored rest transforms and the shared movement/playback clock. */
final class UnitAnimator {
    /** Floating units are tied to their hex with this faint solid stem; solid, so it needs no blending state. */
    static final org.megamek.render.math.Color TETHER_COLOR = org.megamek.render.math.Color.valueOf("A9B8B8");
    static final float HOVER_PERIOD_SECONDS = 2.6f;
    /** A wall casemate's gun shield: yaws like a building turret, within its three-hexside arc. */
    static final String CASEMATE_RIG = "building-casemate-v1";
    private static final java.util.Set<String> BUILDING_RIGS = java.util.Set.of("building-turret-v1", CASEMATE_RIG);
    /** Half a casemate's arc: three hexsides, 120 degrees, centred on its face. */
    static final float CASEMATE_ARC = 60;
    static final float HOVER_LEVELS = .2f;
    private static final float HOVER_PHASE_STEP = .381966f;
    static final float PHYSICAL_APPROACH_HEXES = UnitAttack.PHYSICAL_APPROACH_HEXES;
    /** A longer distance per cycle also lengthens airtime, without changing planted-foot speed. */
    static final float MEK_STRIDE_LENGTH = 1.6f;
    static final float MEK_STEP_LIFT = .16f;
    /** How far into a fall the knees finish buckling and the feet release the ground. */
    private static final float BUCKLE = .12f;
    /** A rigid meeple figure's hop: its length and height as fractions of the figure's height. */
    private static final float MEEPLE_HOP_LENGTH = .5f;
    private static final float MEEPLE_HOP_HEIGHT = .1f;
    /** Maximum lead/lag within the shared hover cycle, stable for each formation member. */
    private static final float MEEPLE_HOVER_PHASE_SECONDS = .2f;
    private static final float ARM_AIM_LIMIT_DEGREES = 120;
    /** A folded hull lands closer to its feet than a fully extended biped. */
    private static final float FOLDED_REACH = .8f;
    private static final float SHOULDER_ROLL = .5f;
    private final List<Body> bodies = new ArrayList<>();
    private final List<Joint> mounts = new ArrayList<>();
    private final InfantryMotion formation = new InfantryMotion();
    private final Vector3 recoilDirection = new Vector3();
    /** Each firing rotary mount's barrel turn this frame, in degrees. */
    private final Map<String, Float> mountSpin = new HashMap<>();
    private final Map<String, Float> mountRecoil = new HashMap<>();
    private final Map<String, Quaternion> retainedTurretYaw = new HashMap<>();
    private record TurretTurn(Object group, Quaternion start) { }
    private final Map<String, TurretTurn> turretTurns = new HashMap<>();
    private UnitPose pose;
    private UnitLandingSupports landingSupports;
    private UnitGroundContact groundContact;
    private final BoardSurface.Cache surfaces;
    private final Supplier<BoardScene> scene;
    private final HexCrowds crowds;
    private boolean dying;
    private boolean initialized;
    private ProneCause posture = ProneCause.NONE;
    private float crouch, fallen, kneel, airborne;
    private FallSide fallSide;
    /** How far a falling or fallen body is turned from its reported facing ({@link UnitMotion.Posture#turn}). */
    private float fallTurn;
    /** The way a falling body's middle comes down beside its feet, in model space, and how far it has, 0 to 1. */
    private final Vector3 fallDirection = new Vector3();
    private float fallReach;
    /** The carrier's door the formation goes through this frame ({@link #bay}), and how far it is through it. */
    private Vector3 bayDoor;
    private float bayProgress;
    private boolean embarking, walkedBay;

    UnitAnimator() { this(new BoardSurface.Cache()); }

    UnitAnimator(BoardSurface.Cache surfaces) { this(surfaces, () -> null); }

    UnitAnimator(BoardSurface.Cache surfaces, Supplier<BoardScene> scene) { this(surfaces, scene, new HexCrowds()); }

    /**
     * @param scene  the board the unit stands on, so that a formation stays clear of the steps around its hex
     * @param crowds the view's packing of the troops in hexes they share with other units
     */
    UnitAnimator(BoardSurface.Cache surfaces, Supplier<BoardScene> scene, HexCrowds crowds) {
        this.surfaces = surfaces;
        this.scene = scene;
        this.crowds = crowds;
    }

    record Joint(UnitPose.Joint node, Vector3 translation, Quaternion rotation, Vector3 scale) {
        Joint(UnitPose.Joint node, UnitPose.Joint rest) {
            this(node, new Vector3(rest.translation), new Quaternion(rest.rotation), new Vector3(rest.scale));
        }

        void reset() {
            node.translation.set(translation);
            node.rotation.set(rotation);
            node.scale.set(scale);
        }

        void rotate(Vector3 axis, float degrees) {
            float half = degrees * MathUtils.degreesToRadians * .5f;
            float sine = (float) Math.sin(half);
            node.rotation.mul(axis.x * sine, axis.y * sine, axis.z * sine, (float) Math.cos(half));
        }

        void turn(float degrees) {
            float half = degrees * MathUtils.degreesToRadians * .5f;
            // Turn in the parent's ground plane, before the authored leg's rest-pose pitch.
            node.rotation.mulLeft(0, 0, (float) Math.sin(half), (float) Math.cos(half));
        }
    }

    static final class Body {
        final UnitRig rig;
        final Map<String, Joint> joints = new HashMap<>();
        final Map<String, Float> travelPitch = new HashMap<>();
        final Map<Joint, Float> wheels = new HashMap<>();
        final float restFloor;
        final float restHeight;
        final Vector3 restCenter;
        /** The body's middle in its root's own frame, which a trooper lies down about. */
        final Vector3 restMiddle;
        final float cycleDistance;
        final float groundReach;
        final float stepLift;
        final float memberScale;
        final boolean forwardShoulders;
        UnitBounds.Floor floor;
        MekFall fall;
        float gait;
        float wheelSteps, lastSteps;
        /** This frame's hop of a meeple figure, in model units, added once it stands on the ground. */
        float hop;
        /** Signed world-space correction to the whole entity's hover wave. */
        float hover;
        long movementSequence = -1;

        Body(UnitRig rig, UnitPose placed, UnitPose rest) {
            this.rig = rig;
            for (var role : rig.joints().entrySet()) {
                var node = placed.joint(rig, role.getValue());
                var source = rest.joint(rig, role.getValue());
                if (node != null && source != null) {
                    joints.put(role.getKey(), new Joint(node, source));
                    if (role.getKey().startsWith("wheel-")) {
                        wheels.put(joints.get(role.getKey()), source.bounds().getDepth() * .5f);
                    }
                }
            }
            // A long, forward-mounted shoulder girdle folds around the waist on impact.
            forwardShoulders = "biped-v1".equals(rig.type()) && rig.kneeDirection("leftLeg") < 0
                  && rig.kneeDirection("rightLeg") < 0 && reachesForward("leftArm") && reachesForward("rightArm");
            var sourceRoot = rest.joint(rig, rig.joints().get("root"));
            var restBounds = sourceRoot.bounds();
            restFloor = restBounds.min.z;
            restHeight = restBounds.getDepth();
            restCenter = restBounds.getCenter(new Vector3());
            restMiddle = new Vector3(restCenter).mul(new Matrix4(sourceRoot.globalTransform).inv());
            memberScale = sourceRoot.globalTransform.getScaleY();
            float shortestLeg = Float.POSITIVE_INFINITY;
            for (String[] leg : LEGS) {
                Joint shin = joints.get(leg[1]), foot = joints.get(leg[2]);
                if (shin != null && foot != null) {
                    shortestLeg = Math.min(shortestLeg, pitchLength(shin.translation) + pitchLength(foot.translation));
                    float hipAngle = pitch(shin.translation()), shinAngle = pitch(foot.translation());
                    travelPitch.put(leg[0], -hipAngle);
                    travelPitch.put(leg[1], hipAngle - shinAngle);
                    travelPitch.put(leg[2], shinAngle);
                }
            }
            boolean longStride = rig.mek() || "proto-v1".equals(rig.type());
            cycleDistance = Float.isFinite(shortestLeg) ? shortestLeg * (longStride ? MEK_STRIDE_LENGTH : 1.2f) : 0;
            // Slightly flex the support leg so the longer step remains inside its physical reach.
            groundReach = Float.isFinite(shortestLeg) ? shortestLeg * (longStride ? .9f : .94f) : 0;
            stepLift = longStride ? MEK_STEP_LIFT : .12f;
        }

        UnitPose.Joint node(String role) {
            Joint joint = joints.get(role);
            return joint == null ? null : joint.node();
        }

        boolean reachesForward(String role) {
            Joint joint = joints.get(role);
            return joint != null && joint.translation.y > Math.abs(joint.translation.z);
        }

        static float pitch(Vector3 bone) {
            return MathUtils.atan2(bone.y, -bone.z) * MathUtils.radiansToDegrees;
        }

        static float pitchLength(Vector3 bone) {
            // The fixed lateral offset does not participate in the leg's forward/backward rotation.
            return (float) Math.hypot(bone.y, bone.z);
        }

        void rotate(String role, Vector3 axis, float degrees) {
            Joint joint = joints.get(role);
            if (joint != null) {
                joint.rotate(axis, degrees);
            }
        }

        void reset() {
            joints.values().forEach(Joint::reset);
            hover = 0;
            gait = 0;
        }
    }

    /** Fit to the completed terrain rim, including corners displaced by rivers and constructed shores. */
    private float[] stepRoom(BoardScene.Unit unit) {
        BoardScene board = scene.get();
        BoardScene.Tile tile = board == null || formation.isEmpty() ? null : board.tile(unit.location().coords());
        if (tile == null) { return InfantryFootprint.NO_STEPS; }
        var relief = surfaces.get(board, tile).relief;
        float[] room = new float[6];
        for (int edge = 0; edge < room.length; edge++) {
            room[edge] = relief.topInset(edge);
        }
        return room;
    }

    /** Where troops resting in the unit's hex stand, as the scenery dug in there marks it ({@link BoardGroundCut}). */
    private List<BoardGroundCut.Stand> stands(BoardScene.Unit unit) {
        BoardScene board = scene.get();
        BoardScene.Tile tile = board == null || formation.isEmpty() ? null : board.tile(unit.location().coords());
        return tile == null ? List.of() : surfaces.get(board, tile).stands();
    }

    /**
     * The carrier's door the unit goes into or comes out of in the next {@link #apply}, in world space; null for none.
     */
    void bay(Vector3 door, float progress, boolean embarking) {
        bayDoor = door;
        bayProgress = progress;
        this.embarking = embarking;
        walkedBay = false;
    }

    /** Whether the last {@link #apply} walked figures through a door, rather than leaving the unit to go as a whole. */
    boolean walkedBay() { return walkedBay; }

    /** Conventional infantry or battle armor: drawn as a formation of figures, with or without transports. */
    static boolean troops(BoardScene.Unit unit) {
        var family = unit.model() == null || unit.model().state() == null ? null : unit.model().state().structure().family();
        return family == UnitFamilyScale.INFANTRY || family == UnitFamilyScale.BATTLE_ARMOR;
    }

    /** A material replacement rebinds nodes but keeps playback; a new/revealed unit starts directly in its pose. */
    void apply(GpuUnitModel model, UnitPose placed, BoardScene.Unit unit, UnitMotion.Sample motion,
          float clock, float seconds, boolean instant, float twist, float growth) {
        // World units per model unit of travel; a grown unit's strides and wheel turns cover more (UnitScreenScale).
        float groundScale = model.horizontalScale(unit) * growth;
        mountRecoil.clear();
        mountSpin.clear();
        if (pose != placed) {
            pose = placed;
            List<Body> previous = new ArrayList<>(bodies);
            bodies.clear();
            var rest = model.restPose();
            model.rigs().forEach(rig -> bodies.add(new Body(rig, pose, rest)));
            mounts.clear();
            for (var binding : model.equipment()) {
                for (String joint : new String[] { binding.node(), binding.aimNode(), binding.recoilNode(), binding.spinNode() }) {
                    if (joint == null) { continue; }
                    var node = pose.joint(joint);
                    var original = rest.joint(joint);
                    if (node != null && original != null) { mounts.add(new Joint(node, original)); }
                }
            }
            for (Body body : bodies) {
                previous.stream().filter(old -> old.rig.equals(body.rig)).findFirst().ifPresent(old -> {
                    body.wheelSteps = old.wheelSteps;
                    body.lastSteps = old.lastSteps;
                    body.movementSequence = old.movementSequence;
                });
            }
            formation.bind(model, pose);
            landingSupports = new UnitLandingSupports(pose, rest, model.rigs(), surfaces);
            groundContact = new UnitGroundContact(pose, rest, model.rigs(), surfaces);
        }
        ProneCause observed = motion.moving() ? motion.proneCause() : unit.location().proneCause();
        if (!motion.moving() && observed == null) {
            observed = unit.model().state().pose().proneCause();
        }
        if (observed != null) {
            posture = observed;
        }
        boolean snap = instant || !initialized;
        initialized = true;
        var sampledPosture = motion.posture();
        if (sampledPosture == null && !motion.moving()
              && (unit.location().proneCause() != null || motion.proneCause() == posture)) {
            sampledPosture = UnitMotion.Posture.of(posture, unit.location().fallSide(), hullDown(unit));
        }
        if (sampledPosture != null && sampledPosture.side() != null) { fallSide = sampledPosture.side(); }
        else if (unit.location().fallSide() != null) { fallSide = unit.location().fallSide(); }
        float previousFall = fallen;
        crouch = sampledPosture == null ? approach(crouch, posture == ProneCause.VOLUNTARY ? 1 : 0, seconds, snap) : sampledPosture.crouch();
        fallen = sampledPosture == null ? approach(fallen, posture == ProneCause.FORCED || posture == ProneCause.UNKNOWN ? 1 : 0, seconds, snap) : sampledPosture.fallen();
        kneel = sampledPosture == null ? approach(kneel, motion.moving() ? kneel
              : hullDown(unit) && posture == ProneCause.NONE ? 1 : 0, seconds, snap) : sampledPosture.kneel();
        if (fallen == 0 && posture == ProneCause.NONE) { fallSide = null; }
        fallTurn = sampledPosture != null ? sampledPosture.turn() : UnitMotion.Posture.lyingTurn(fallSide) * fallen;
        airborne = approach(airborne, motion.airborne(unit) ? 1 : 0, seconds, snap);
        bodies.forEach(Body::reset);
        mounts.forEach(Joint::reset);
        // Troops on the deck lie in their own places, not down in another platoon's hole, where nothing would show them.
        formation.apply(model, unit, motion, stepRoom(unit), posture == ProneCause.VOLUNTARY ? List.of() : stands(unit),
              crowds, seconds, snap);
        walkedBay = bayDoor != null && !formation.isEmpty();
        formation.bay(bayDoor, placed.transform, bayProgress, embarking);
        bayDoor = null;
        for (Body body : bodies) {
            boolean mek = body.rig.mek() && unit.model().state().structure().anatomy() != null;
            if (mek && fallen > 0 && !body.forwardShoulders && body.node("root") != null) {
                var side = fallSide == null ? FallSide.FRONT : fallSide;
                if (body.fall == null || body.fall.side != side) {
                    body.fall = new MekFall(body, side);
                }
            }
            var bodyMotion = motion.member(unit.id(), body.rig.container());
            boolean flying = bodyMotion.airborne(unit);
            boolean jumping = bodyMotion.type() == EntityMovementType.MOVE_JUMP;
            float moving = bodyMotion.moving() ? 1 : Math.max(0, 1 - bodyMotion.settledSeconds() / .25f);
            float envelope = bodyMotion.activity();
            float phase = (bodyMotion.stride() * 2 + bodyMotion.pivots()) * MathUtils.PI2;
            int identity = 31 * unit.id() + (body.rig.container() == null ? 0 : body.rig.container().hashCode());
            // Keep the phase small: adding a large hash to a float loses sub-step movement precision.
            // Mix adjacent troop IDs so their gait, breathing and watch motions do not synchronize.
            float seed = Math.floorMod(identity * (body.rig.trooper() ? 0x9E3779B9 : 1), 4096) * (MathUtils.PI2 / 4096);
            if (flying && body.rig.meeple() && body.rig.container() != null
                  && body.rig.container().startsWith("trooper-") && unit.attachment() == null) {
                // The view still adds the entity's wave. Replace just this member's phase, without doubling its amplitude.
                float phaseSeconds = MathUtils.sin(seed) * MEEPLE_HOVER_PHASE_SECONDS;
                body.hover = hoverOffset(clock + phaseSeconds, unit.id(), unit.part()) - hoverOffset(clock, unit.id(), unit.part());
            }
            var memberStep = formation.step(body.rig.container());
            float distance = (memberStep == null ? bodyMotion.steps() * BoardGeometry.height() / groundScale
                  : memberStep.distance()) / body.memberScale;
            float pivot = body.rig.trooper() || flying || jumping ? 0 : bodyMotion.turn() / 60;
            float travelSign = body.rig.trooper() || bodyMotion.forward() >= -.001f ? 1 : -1;
            float strideYaw = body.rig.trooper() ? 0 : MathUtils.atan2(bodyMotion.lateral() * travelSign,
                  Math.abs(bodyMotion.forward())) * MathUtils.radiansToDegrees * (1 - Math.abs(pivot));
            float stride = memberStep != null || body.rig.trooper() ? distance
                  : bodyMotion.stride() * BoardGeometry.height() / groundScale / body.memberScale;
            float localPhase = body.cycleDistance == 0 ? phase : (stride / body.cycleDistance + bodyMotion.pivots()) * MathUtils.PI2;
            if (body.rig.trooper()) {
                localPhase += seed;
            }
            if (mek || body.rig.trooper() || "proto-v1".equals(body.rig.type())) {
                float stance = mek ? Math.max(kneel, Math.max(crouch, fallen)) : 0;
                boolean quad = "quad-v1".equals(body.rig.type());
                boolean displaced = bodyMotion.type() == EntityMovementType.MOVE_NONE && bodyMotion.moving();
                float gait = jumping || flying || displaced || UnitConversion.vehiclePose(unit) > 0 ? 0
                      : (memberStep == null ? envelope : memberStep.gait()) * (1 - stance);
                // Troops rise from their animated watch stance and settle only after their own arrival.
                float activity = memberStep != null ? memberStep.standing() : smooth(bodyMotion.progress() * 12)
                      * (bodyMotion.moving() ? 1 : 1 - smooth(bodyMotion.settledSeconds() / UnitMotion.FORMATION_SETTLE_SECONDS));
                float bodyKneel = mek ? kneel : body.rig.trooper() && Math.floorMod(identity, 3) == 0 ? 1 - activity : 0;
                // Troops that have hit the deck lie flat (UnitMotion.Posture: voluntarily prone), neither kneeling nor walking.
                float lying = body.rig.trooper() ? crouch : 0;
                bodyKneel *= 1 - lying;
                if (body.rig.trooper()) { gait *= (1 - bodyKneel) * (1 - lying); }
                if (body.rig.meeple()) {
                    // Without limbs, the figure hops along its own path as a Mek token does (MeepleAnimator.bounce).
                    float hops = distance * body.memberScale / (MEEPLE_HOP_LENGTH * body.restHeight);
                    body.hop = Math.abs(MathUtils.sin(hops * MathUtils.PI)) * gait * MEEPLE_HOP_HEIGHT * body.restHeight;
                }
                float legCrouch = mek ? crouch : 0;
                // Absolute crouch angles must also account for the authored reverse-knee rest pose.
                float travel = UnitConversion.vehiclePose(unit) > 0 ? 0 : body.rig.trooper() ? activity : envelope;
                float legPose = Math.max(bodyKneel, Math.max(legCrouch, mek ? travel * (1 - fallen) : travel));
                body.travelPitch.forEach((role, angle) -> body.rotate(role, Vector3.X, angle * legPose));
                legs(body, localPhase, gait, legCrouch, jumping ? envelope : 0, strideYaw, pivot);
                kneelingLegs(body, bodyKneel);
                if (body.rig.trooper()) {
                    // Both hands keep the rifle together. The BA arm cannon already points forward at rest.
                    float carry = "infantry".equals(body.rig.family()) ? 70 - 15 * activity + 20 * bodyKneel : 0;
                    // Lying, the elbows rest on the ground ahead of the shoulders and the forearms aim the rifle forward.
                    float sway = MathUtils.sin(localPhase) * 3 * gait + 150 * lying;
                    carry = carry * (1 - lying) + 40 * lying;
                    body.rotate("leftArm", Vector3.X, sway);
                    body.rotate("rightArm", Vector3.X, sway);
                    body.rotate("leftForearm", Vector3.X, carry);
                    body.rotate("rightForearm", Vector3.X, carry);
                    body.rotate("head", Vector3.Z, MathUtils.sin(clock * .55f + seed) * 4 * (1 - activity));
                    body.rotate("torso", Vector3.X, -6 * bodyKneel + MathUtils.sin(clock * 2 + seed) * .7f * (1 - activity));
                    // Face down on the ground, head up to look along the rifle; about the body's middle rather than
                    // its feet, so it keeps its standing spot, inside its hex.
                    Joint root = body.joints.get("root");
                    if (root != null && lying > 0) {
                        UnitPose.Joint node = root.node();
                        Vector3 middle = new Vector3(body.restMiddle).scl(node.scale);
                        node.translation.add(new Vector3(middle).mul(node.rotation));
                        root.rotate(Vector3.X, -90 * lying);
                        node.translation.sub(middle.mul(node.rotation));
                    }
                    body.rotate("head", Vector3.X, 60 * lying);
                } else {
                    body.rotate("leftArm", Vector3.X, -MathUtils.sin(localPhase) * 9 * gait);
                    body.rotate("rightArm", Vector3.X, MathUtils.sin(localPhase) * 9 * gait);
                }
                if (mek) {
                    if (displaced) {
                        // Brace and skid in the resolved direction; a pushed unit does not choose to walk there.
                        body.rotate("torso", Vector3.X, -bodyMotion.forward() * 12 * envelope * (1 - fallen));
                        body.rotate("torso", Vector3.Y, bodyMotion.lateral() * 10 * envelope * (1 - fallen));
                        body.rotate("leftArm", Vector3.X, 18 * envelope * (1 - fallen));
                        body.rotate("rightArm", Vector3.X, 18 * envelope * (1 - fallen));
                    }
                    body.rotate("torso", Vector3.X, -crouch * (quad ? 8 : 24) - 6 * kneel);
                    body.rotate("leftArm", Vector3.X, crouch * 35);
                    body.rotate("rightArm", Vector3.X, crouch * 35);
                    body.rotate("leftForearm", Vector3.X, crouch * 55);
                    body.rotate("rightForearm", Vector3.X, crouch * 55);
                    body.rotate("torso", Vector3.Z, -twist);
                    body.gait = gait;
                    fallenPose(body, sampledPosture != null ? sampledPosture.rising() : fallen < previousFall,
                          sampledPosture == null ? 1 - fallen : sampledPosture.progress());
                } else if (!body.rig.trooper()) {
                    body.rotate("torso", Vector3.X, MathUtils.sin(clock * 2 + seed) * .7f * (1 - moving));
                }
            }
            if ("aircraft-v1".equals(body.rig.type())) {
                body.rotate("rotor", Vector3.Z, clock * 900 * airborne);
                body.rotate("hull", Vector3.Y, -Math.clamp(motion.turn(), -12, 12) * envelope * (flying ? airborne : 0));
                if (body.rig.landingSupports().isEmpty()) {
                    switch (unit.model().state().structure().movement()) {
                        case AERODYNE, SPHEROID, AEROSPACE -> body.joints.keySet().stream().filter(role -> role.startsWith("gear"))
                              .forEach(role -> body.rotate(role, Vector3.X, airborne * 85));
                        default -> { } // VTOL skids and airship supports are fixed, not retractable landing gear.
                    }
                }
            }
            if ("vehicle-v1".equals(body.rig.type()) || "transport-v1".equals(body.rig.type())) {
                body.rotate("hull", Vector3.X, MathUtils.sin(localPhase * 2) * .65f * envelope);
                if (motion.moving()) {
                    float traveled = body.rig.transport() ? formation.drivenDistance(body.rig.container())
                          : motion.steps() * BoardGeometry.height() / groundScale;
                    if (body.movementSequence != motion.sequence()) {
                        body.lastSteps = 0;
                        body.movementSequence = motion.sequence();
                    }
                    body.wheelSteps += (traveled - body.lastSteps) * (body.rig.transport()
                          ? formation.forward(body.rig.container()) : Math.signum(motion.forward()));
                    body.lastSteps = traveled;
                }
                body.wheels.forEach((wheel, radius) -> wheel.rotate(Vector3.X,
                      -body.wheelSteps / Math.max(.1f, radius) * MathUtils.radiansToDegrees));
            }
            if (!mek) {
                var facing = unit.model().state().pose();
                var turret = body.joints.get("turret");
                var retained = turret == null ? null : retainedTurretYaw.get(turret.node().id);
                if (BUILDING_RIGS.contains(body.rig.type()) && retained != null) {
                    turret.node().rotation.set(retained);
                } else if (CASEMATE_RIG.equals(body.rig.type())) {
                    // A wall casemate faces out of its wall until it fires; the unit's turret facing is the roof's.
                    body.rotate("turret", Vector3.Z, 0);
                } else {
                    body.rotate("turret", Vector3.Z, -(facing.secondaryFacing() - facing.facing()) * 60);
                }
            }
            if ("naval-v1".equals(body.rig.type())) {
                body.rotate("hull", Vector3.Y, MathUtils.sin(clock * .8f + seed) * .8f);
            }
            if (bodyMotion.jets() != null) {
                tiltForJump(body, model, unit, bodyMotion);
            }
        }
        dying = unit.model().state().pose().dead();
        if (dying) { deathPose(1); }
        settleContacts();
    }

    /**
     * {@link #apply(GpuUnitModel, UnitPose, BoardScene.Unit, UnitMotion.Sample, float, float, boolean, float,
     * float)} without zoom-out growth: the gait of a unit drawn at its size, or of one that does not walk now.
     */
    void apply(GpuUnitModel model, UnitPose placed, BoardScene.Unit unit, UnitMotion.Sample motion,
          float clock, float seconds, boolean instant, float twist) {
        apply(model, placed, unit, motion, clock, seconds, instant, twist, 1);
    }

    /**
     * Whether a tank that could go hull down where it is, but has not, waits in its strongpoint's hide at ground level
     * ({@link BoardGroundCut#hide}) instead of standing in its vehicle pit.
     */
    static boolean waiting(BoardScene.Unit unit) {
        return unit.model() != null && unit.model().state() != null && unit.model().state().pose().canHullDown()
              && !hullDown(unit);
    }

    static boolean hullDown(BoardScene.Unit unit) {
        return unit.location().hullDown() == null ? unit.model().state().pose().hullDown() : unit.location().hullDown();
    }

    /** Hold the carrier with one hand while hostile suits repeatedly strike with the other. */
    void attachmentPose(boolean hostile, float clock, UnitAttachmentMotion transition) {
        float grip = transition == null ? 1 : transition.grip();
        float travel = transition == null ? 0 : MathUtils.sin(transition.progress() * MathUtils.PI);
        float landing = transition == null || transition.boarding() || transition.event.release() == BoardScene.Release.WATER ? 0
              : MathUtils.sin(Math.clamp((transition.progress() - .65f) / .35f, 0, 1) * MathUtils.PI) * .7f;
        var startTurn = new Quaternion();
        var startPosition = new Vector3();
        for (Body body : bodies) {
            if (!body.rig.trooper()) { continue; }
            float phase = clock * 7 + Math.floorMod(body.rig.container().hashCode(), 37);
            float strike = hostile ? Math.max(0, MathUtils.sin(phase)) : 0;
            body.hover = 0;
            // Each grip is a local rotation. Blend before advancing to the next joint.
            for (var role : body.joints.entrySet()) {
                var joint = role.getValue();
                startTurn.set(joint.node.rotation);
                startPosition.set(joint.node.translation);
                joint.reset();
                switch (role.getKey()) {
                    case "leftArm" -> joint.rotate(Vector3.X, 125);
                    case "leftForearm" -> joint.rotate(Vector3.X, -35);
                    case "rightArm" -> joint.rotate(Vector3.X, 110 - strike * 60);
                    case "rightForearm" -> joint.rotate(Vector3.X, -25 + strike * 65);
                    case "leftLeg" -> joint.rotate(Vector3.X, 45);
                    case "rightLeg" -> joint.rotate(Vector3.X, 30);
                    case "leftShin" -> joint.rotate(Vector3.X, -90);
                    case "rightShin" -> joint.rotate(Vector3.X, -75);
                    case "torso" -> joint.rotate(Vector3.X, 8 + strike * 7);
                }
                joint.node.rotation.set(startTurn.slerp(joint.node.rotation, grip));
                joint.node.translation.set(startPosition.lerp(joint.node.translation, grip));
            }
            float climb = transition != null && !transition.thrown() ? travel * MathUtils.sin(phase * 1.4f) : 0;
            body.rotate("leftArm", Vector3.X, 20 * climb);
            body.rotate("rightArm", Vector3.X, -20 * climb);
            body.rotate("leftLeg", Vector3.X, 25 * climb);
            body.rotate("rightLeg", Vector3.X, -25 * climb);
            if (transition != null && transition.thrown()) {
                body.rotate("leftArm", Vector3.Y, -45 * travel);
                body.rotate("rightArm", Vector3.Y, 45 * travel);
            }
            body.rotate("leftLeg", Vector3.X, 30 * landing);
            body.rotate("rightLeg", Vector3.X, 30 * landing);
            body.rotate("leftShin", Vector3.X, -60 * landing);
            body.rotate("rightShin", Vector3.X, -60 * landing);
        }
        pose.calculateTransforms();
    }

    /** One planted boot and the opposite knee carry a biped; quadrupeds lower onto all four knees. */
    private static void kneelingLegs(Body body, float weight) {
        if (weight <= 0) { return; }
        if ("quad-v1".equals(body.rig.type())) {
            legs(body, 0, 0, weight * .85f, 0, 0, 0);
            return;
        }
        for (int index = 0; index < 3; index++) {
            String[] leg = LEGS[index];
            Joint shin = body.joints.get(leg[1]), foot = body.joints.get(leg[2]);
            if (shin == null || foot == null) { continue; }
            float bend = weight * body.rig.kneeDirection(leg[0]);
            // Match the supporting foot's reach to the other thigh, keeping the knee at ground level.
            float hip = index == 0 ? (float) Math.acos(Math.clamp(1 - Body.pitchLength(foot.translation)
                  / Math.max(.001f, Body.pitchLength(shin.translation)), -1, 1)) * MathUtils.radiansToDegrees : 0;
            float knee = index == 0 ? -hip : -90;
            body.rotate(leg[0], Vector3.X, hip * bend);
            body.rotate(leg[1], Vector3.X, knee * bend);
            body.rotate(leg[2], Vector3.X, -(hip + knee) * bend);
        }
    }

    private static float smooth(float value) {
        float t = Math.clamp(value, 0, 1);
        return t * t * (3 - 2 * t);
    }

    private static void tiltForJump(Body body, GpuUnitModel model, BoardScene.Unit unit, UnitMotion.Sample motion) {
        Joint root = body.joints.get("root");
        if (root == null) { return; }
        float scale = model.horizontalScale(unit);
        // Compensate for display height scaling so the world-space lean stays within the trajectory's tilt limit.
        double angle = Math.atan(Math.tan(Math.toRadians(motion.jets().tilt())) * model.verticalScale(scale, unit) / scale);
        float forward = body.rig.trooper() ? 1 : motion.forward();
        float lateral = body.rig.trooper() ? 0 : motion.lateral();
        // Lookup-table sine/cosine are not an exactly unit-length axis, which nonuniform height scaling amplifies.
        float sine = (float) (Math.sin(angle / 2) / Math.hypot(forward, lateral)), cosine = (float) Math.cos(angle / 2);
        // Troop containers already face their own travel; other bodies keep their game's facing during the jump.
        root.node().rotation.mulLeft(-forward * sine, lateral * sine, 0, cosine);
    }

    private void settleContacts() {
        pose.calculateTransforms();
        // Preserve each body's authored contact level (including naval waterlines); only articulated land bodies settle.
        for (Body body : bodies) {
            if (body.rig.trooper() || "proto-v1".equals(body.rig.type())
                  || body.joints.containsKey("leftLeg") || body.joints.containsKey("FLL")) {
                UnitPose.Joint root = body.joints.get("root").node();
                // Keep the same support through the first stride. Switching to a rotated part's
                // box as soon as the hull stands can lift the planted sole in one frame.
                boolean articulated = body.rig.mek() && !dying && (fallen > 0 || body.gait > 0);
                float bottom;
                if (articulated) {
                    if (body.floor == null) { body.floor = new UnitBounds.Floor(root); }
                    bottom = body.floor.height();
                } else {
                    bottom = root.bounds().min.z;
                }
                if (Float.isFinite(bottom)) {
                    float scale = root.parent == null ? 1 : root.parent.globalTransform.getScaleZ();
                    if (articulated && fallen > 0) {
                        // A fall topples the body over its feet, which keep their spot: its middle comes down beside them
                        // toward the side it fell on, and lies from where it stood, inside its hex. A hip pivot would
                        // throw it into another hex; one at its middle would dive like a goalkeeper.
                        var center = root.bounds().getCenter(new Vector3());
                        var beside = new Vector3(fallDirection).scl(body.restHeight * .5f * fallReach);
                        // A walking pose is asymmetric. Give the feet time to release it as the knees buckle.
                        float weight = smooth(fallen / BUCKLE);
                        root.translation.x += ((body.restCenter.x - center.x) * weight + beside.x) / scale;
                        root.translation.y += ((body.restCenter.y - center.y) * weight + beside.y) / scale;
                    }
                    root.translation.z += (body.restFloor + formation.verticalOffset(body.rig.container()) - bottom) / scale;
                }
            }
        }
        pose.calculateTransforms();
    }

    private void fallenPose(Body body, boolean rising, float progress) {
        if (fallen <= 0 || !body.joints.containsKey("root")) { return; }
        var side = fallSide == null ? FallSide.FRONT : fallSide;
        float lead = UnitMotion.Posture.lead(side);
        // Where its middle comes down beside its feet (settleContacts): as far as it has toppled, back as it gets up.
        fallDirection.set(MathUtils.sinDeg(lead), MathUtils.cosDeg(lead), 0)
              .rotate(Vector3.Z, rising ? UnitMotion.Posture.lyingTurn(side) : fallTurn);
        if (body.forwardShoulders) {
            foldedFall(body, side, rising, progress);
            return;
        }
        // The limbs absorb most of the shared impact rebound. Keep the hull close to the ground.
        float down = fallen * (1.75f - .75f * fallen);
        fallReach = rising ? 1 - progress : MathUtils.sinDeg(90 * down);
        if (rising) {
            // Unfold the resting joints while drawing the legs underneath the body.
            if (body.fall.flatHull) {
                // A broad hull already rests level. Unfold the hips in the original tipping plane
                // while turning, so the body never levers itself upright on a wing.
                body.node("root").rotation.mul(new Quaternion(Vector3.Z, UnitMotion.Posture.lyingTurn(side) * fallen))
                      .mul(UnitMotion.Posture.tip(side, 90 * fallen));
                body.fall.apply(fallen);
            } else {
                body.node("root").rotation.mul(UnitMotion.Posture.rising(side, progress));
                body.fall.apply(fallen * fallen);
                if (side == FallSide.REAR && UnitMotion.Posture.lyingTurn(side) != 0) {
                    // Tuck the legs in and let the hips lead the roll, keeping the upper shoulder low.
                    float roll = UnitMotion.Posture.roll(progress, UnitMotion.Posture.ROLL_END);
                    float tuck = 4 * roll * (1 - roll);
                    for (var leg : LEGS) {
                        var hip = body.joints.get(leg[0]);
                        if (hip != null) { hip.rotate(Vector3.Y, Math.signum(hip.translation.x) * 24 * tuck); }
                    }
                    body.rotate("torso", Vector3.Y, -30 * tuck);
                }
            }
            float rise = smooth((progress - .2f) / .8f);
            float brace = smooth(progress / .55f);
            // The planted gait already supplies the first step's knee bend and rest-pose correction.
            float kneel = MathUtils.sin(MathUtils.PI * progress) * .72f * (1 - body.gait);
            if ("quad-v1".equals(body.rig.type())) { legs(body, 0, 0, kneel * .85f, 0, 0, 0); }
            else {
                // One foot comes underneath the hips while the other knee and both hands carry the weight.
                int count = "tripod-v1".equals(body.rig.type()) ? 3 : 2;
                for (int index = 0; index < count; index++) {
                    var leg = LEGS[index];
                    // Blend from the authored rest angles; adding a deep bend to them can fold past 180 degrees.
                    for (String role : leg) { body.rotate(role, Vector3.X, body.travelPitch.getOrDefault(role, 0f) * kneel); }
                    float bend = kneel * body.rig.kneeDirection(leg[0]);
                    float hip = (index == 0 ? 85 : 55) * bend, knee = (index == 0 ? -125 : -120) * bend;
                    body.rotate(leg[0], Vector3.X, hip);
                    body.rotate(leg[1], Vector3.X, knee);
                    body.rotate(leg[2], Vector3.X, -hip - knee);
                }
            }
            body.rotate("torso", Vector3.X, -12 * kneel);
            body.rotate("leftArm", Vector3.X, 80 * brace * (1 - rise));
            body.rotate("rightArm", Vector3.X, 80 * brace * (1 - rise));
            body.rotate("leftForearm", Vector3.X, 65 * kneel);
            body.rotate("rightForearm", Vector3.X, 65 * kneel);
        } else {
            // The fall itself gathers speed (UnitMotion.fall); the body turns only as the posture says, never spins.
            body.node("root").rotation.mul(new Quaternion(Vector3.Z, fallTurn))
                  .mul(UnitMotion.Posture.tip(side, 90 * down));
            // It loses its balance before it goes down: the knees give, the torso leans back against the fall and the
            // arms flail. Going down, the arms reach for the ground on the side it falls to; lying, they rest.
            float contact = smooth(down);
            body.fall.apply(contact);
            float buckle = smooth(fallen / BUCKLE);
            float struggle = MathUtils.sin(MathUtils.PI * smooth(fallen / .5f));
            float brace = MathUtils.sin(MathUtils.PI * smooth((fallen - BUCKLE) / .66f));
            legs(body, 0, 0, .3f * buckle * (1 - contact), 0, 0, 0);
            body.rotate("torso", UnitMotion.Posture.tipAxis(side), -14 * struggle);
            float forward = MathUtils.cosDeg(lead) * 28 * brace, out = MathUtils.sinDeg(lead) * 36 * brace;
            body.rotate("leftArm", Vector3.X, 30 * struggle + forward);
            body.rotate("rightArm", Vector3.X, -22 * struggle + forward);
            body.rotate("leftArm", Vector3.Y, 35 * struggle + Math.max(0, -out));
            body.rotate("rightArm", Vector3.Y, -45 * struggle - Math.max(0, out));
            body.rotate("leftForearm", Vector3.X, 24 * struggle + 12 * brace);
            body.rotate("rightForearm", Vector3.X, 18 * struggle + 14 * brace);
        }
    }

    /**
     * Let the hips tip under the long horizontal hull. Counter-pitch at the waist so the arms and legs take
     * the load instead of balancing on the gun barrels. The brief brace peaks halfway down and releases on impact.
     */
    private void foldedFall(Body body, FallSide side, boolean rising, float progress) {
        float down = rising ? fallen : fallen * (2 - fallen);
        float roll = 1;
        var root = body.joints.get("root").node().rotation;
        if (rising && UnitMotion.Posture.lyingTurn(side) != 0) {
            // Total Warfare faces where the Mek fell. Roll off the back onto the left shoulder,
            // away from the cannon, then push up from that side without spinning around the vertical.
            if (side == FallSide.REAR) {
                roll = UnitMotion.Posture.roll(progress, SHOULDER_ROLL);
                float push = Math.max(0, (progress - .25f) / .75f);
                down = 1 - push * push * (2 - push);
                root.mul(lyingRotation(side).slerp(lyingRotation(FallSide.LEFT), roll).slerp(new Quaternion(), 1 - down));
                if (roll < 1) {
                    // Draw the lower foot in and keep the opposite leg and arm close to the ground.
                    float clear = 4 * roll * (1 - roll);
                    body.rotate("torso", Vector3.Y, -38 * clear);
                    body.rotate("rightArm", Vector3.Z, 10 * clear);
                    body.rotate("leftLeg", Vector3.X, 26 * clear);
                    body.rotate("rightLeg", Vector3.X, -30 * clear);
                    foldedLimbs(body, side, 1 - roll, 0);
                }
                side = FallSide.LEFT;
            } else {
                root.mul(new Quaternion().slerp(lyingRotation(side), down));
            }
        } else {
            root.mul(new Quaternion(Vector3.Z, fallTurn)).mul(UnitMotion.Posture.tip(side, foldedTip(side) * down));
        }
        fallReach = FOLDED_REACH * MathUtils.sinDeg(90 * down);
        float brace = 4 * down * (1 - down) * (rising ? 1 - body.gait : 1);
        legs(body, 0, 0, .42f * brace, 0, 0, 0);
        foldedLimbs(body, side, down * roll, brace);
    }

    private static float foldedTip(FallSide side) {
        return switch (side) {
            case FRONT -> 96;
            case REAR -> 68;
            case LEFT, RIGHT -> 94;
        };
    }

    private static Quaternion lyingRotation(FallSide side) {
        return new Quaternion(Vector3.Z, UnitMotion.Posture.lyingTurn(side)).mul(UnitMotion.Posture.tip(side, foldedTip(side)));
    }

    private static void foldedLimbs(Body body, FallSide side, float down, float brace) {
        if (side == FallSide.LEFT || side == FallSide.RIGHT) {
            // The lower arm braces ahead of the cockpit. The upper leg swings clear of the lower shin.
            boolean right = side == FallSide.RIGHT;
            float sign = right ? 1 : -1;
            body.rotate("torso", Vector3.Z, -sign * 4 * down);
            body.rotate("torso", Vector3.Y, sign * (16 * down - 8 * brace));
            body.rotate(right ? "rightArm" : "leftArm", Vector3.Z, sign * 10 * down);
            foldArm(body, right, 52 * down + 12 * brace, sign * 5 * down, -42 * down - 18 * brace, -sign * 5 * down);
            // Turn the grip parallel to the deck so a held weapon (e.g. the MAD-3H's mace) lies flat.
            body.rotate(right ? "rightForearm" : "leftForearm", Vector3.Y, -sign * 29 * down);
            foldArm(body, !right, 22 * down + 20 * brace, -sign * 53 * down, -39 * down, -sign * 36 * down);
            foldLeg(body, right, -29 * down - 15 * brace, sign * 2 * down, 0, 11 * down, 10 * down);
            foldLeg(body, !right, 38 * down + 15 * brace, -sign * 65 * down, 0, -35 * down, 0);
        } else if (side == FallSide.REAR) {
            // Roll onto a shoulder beside the dorsal gun as the feet slide out in front.
            body.rotate("torso", Vector3.X, 95 * down);
            body.rotate("torso", Vector3.Y, 26 * down);
            body.rotate("rightArm", Vector3.Z, -7 * down);
            body.rotate("leftArm", Vector3.Z, 13 * down);
            foldArm(body, true, 153 * down, -19 * down, -81 * down, -19 * down);
            foldArm(body, false, 136 * down, down, -115 * down, 20 * down);
            body.rotate("rightForearm", Vector3.Y, 60 * down);
            body.rotate("leftForearm", Vector3.Y, 78 * down);
            foldLeg(body, true, 3 * down, -14 * down, 9 * down, -48 * down, -18 * down);
            foldLeg(body, false, 0, 8 * down, -12 * down, -43 * down, -25 * down);
        } else {
            // The knees buckle first. Then the forearms spread and the shins trail behind the pelvis.
            body.rotate("torso", Vector3.X, 83 * down - 9 * brace);
            foldArm(body, true, 14 * down + 18 * brace, -34 * down, -5 * down - 27 * brace, -22 * down);
            foldArm(body, false, 16 * down + 8 * brace, 34 * down, -7 * down - 22 * brace, 25 * down);
            foldLeg(body, true, 25 * down, -14 * down, 9 * down, -55 * down, 110 * down);
            foldLeg(body, false, 8 * down, 19 * down, -14 * down, -42 * down, 94 * down);
        }
    }

    private static void foldArm(Body body, boolean right, float pitch, float roll, float elbow, float spread) {
        var arm = right ? "rightArm" : "leftArm";
        var forearm = right ? "rightForearm" : "leftForearm";
        body.rotate(arm, Vector3.Y, roll);
        body.rotate(arm, Vector3.X, pitch);
        body.rotate(forearm, Vector3.Z, spread);
        body.rotate(forearm, Vector3.X, elbow);
    }

    private static void foldLeg(Body body, boolean right, float pitch, float roll, float spread, float knee, float ankle) {
        var leg = LEGS[right ? 1 : 0];
        body.rotate(leg[0], Vector3.Z, spread);
        body.rotate(leg[0], Vector3.Y, roll);
        body.rotate(leg[0], Vector3.X, pitch);
        body.rotate(leg[1], Vector3.X, knee);
        body.rotate(leg[2], Vector3.X, ankle);
    }

    /** Called after footprint fitting and world placement, before final bounds, picking, shadows and drawing. */
    boolean groundSupports(BoardScene scene, BoardScene.Unit unit, UnitMotion.Sample motion) {
        if (dying) { return false; }
        boolean rough = formation.roughGround(pose, scene, unit, motion, surfaces, stepRoom(unit));
        boolean contact = groundContact != null && groundContact.apply(scene, unit, motion,
              1 - smooth(Math.max(fallen, Math.max(crouch, kneel)) / BUCKLE),
              container -> container == null ? !waiting(unit) : formation.parked(container));
        boolean lifted = liftMembers();
        return (landingSupports != null && landingSupports.apply(scene, unit, motion)) || contact || rough || lifted;
    }

    /** Apply member hops/hover after contact settling and placement, using the actual displayed vertical scale. */
    private boolean liftMembers() {
        boolean lifted = false;
        for (Body body : bodies) {
            if (body.hop == 0 && body.hover == 0) { continue; }
            float lift = body.hop + body.hover / pose.transform.getScaleZ();
            if (lift == 0) { continue; }
            UnitPose.Joint root = body.joints.get("root").node();
            root.translation.z += lift / (root.parent == null ? 1 : root.parent.globalTransform.getScaleZ());
            lifted = true;
        }
        if (lifted) { pose.calculateTransforms(); }
        return lifted;
    }

    void conversion(UnitConversion conversion, BoardScene.Unit unit) {
        if (UnitConversion.quadVee(unit)) {
            float vehicle = UnitConversion.vehiclePose(unit);
            if (conversion != null && conversion.event.entityId() == unit.id()) {
                vehicle = MathUtils.lerp(UnitConversion.vehiclePose(conversion.event.before()),
                      UnitConversion.vehiclePose(conversion.event.after()), conversion.progress());
            }
            for (var body : bodies) {
                if (!body.rig.mek()) { continue; }
                for (String[] leg : LEGS) {
                    if (!body.joints.containsKey(leg[0])) { continue; }
                    // Opposed upper legs fold alongside the hull; feet stay level as drive pads.
                    float sign = leg[0].startsWith("F") ? 1 : -1;
                    body.rotate(leg[0], Vector3.X, sign * 85 * vehicle);
                    body.rotate(leg[1], Vector3.X, -sign * 170 * vehicle);
                    body.rotate(leg[2], Vector3.X, sign * 85 * vehicle);
                }
            }
            settleContacts();
            return;
        }
        if (conversion == null || conversion.event.entityId() != unit.id()) { return; }
        float fold = conversion.fold();
        for (var body : bodies) {
            if (body.rig.mek()) {
                legs(body, 0, 0, fold * .65f, 0, 0, 0);
                body.rotate("leftArm", Vector3.X, 65 * fold);
                body.rotate("rightArm", Vector3.X, 65 * fold);
                body.rotate("torso", Vector3.X, -25 * fold);
                body.joints.forEach((role, joint) -> {
                    if (role.startsWith("wing")) { joint.rotate(Vector3.Y, -Math.signum(joint.translation.x) * 70 * fold); }
                });
            } else {
                body.joints.forEach((role, joint) -> {
                    if (role.startsWith("wing")) { joint.rotate(Vector3.Y, -Math.signum(joint.translation.x) * 65 * fold); }
                });
                body.rotate("turret", Vector3.X, 20 * fold);
                body.joints.keySet().stream().filter(role -> role.startsWith("gear"))
                      .forEach(role -> body.rotate(role, Vector3.X, 85 * fold));
            }
        }
        settleContacts();
    }

    /** Add a resolved clip to this frame's rest-based pose, before placement, emitters, bounds and shadows. */
    void attack(GpuUnitModel model, BoardScene.Unit unit, UnitAttack attack) {
        attack(model, unit, attack, true, true);
    }

    void attacks(GpuUnitModel model, BoardScene.Unit unit, List<UnitAttack> attacks) {
        if (attacks.isEmpty()) { return; }
        var strongest = attacks.stream().filter(attack -> attack.event.entityId() == unit.id())
              .max(java.util.Comparator.comparingDouble(UnitAttack::recoil)).orElse(null);
        var impact = attacks.stream().filter(attack -> attack.event.target() != null && attack.event.target().id() == unit.id())
              .max(java.util.Comparator.comparingDouble(UnitAttack::impact)).orElse(null);
        for (var attack : attacks) {
            if (attack == impact || attack.event.entityId() == unit.id()) {
                attack(model, unit, attack, attack == strongest || !attack.shot(), attack == impact);
            }
        }
    }

    private void attack(GpuUnitModel model, BoardScene.Unit unit, UnitAttack attack, boolean bodyPose, boolean impactPose) {
        if (attack == null || pose == null) {
            return;
        }
        var event = attack.event;
        if (attack.removal()) {
            if (unit.id() == event.entityId()) {
                float envelope = UnitAttack.smooth(attack.seconds / .18f)
                      * (1 - UnitAttack.smooth((attack.seconds - attack.contactSeconds) / .55f));
                float shake = MathUtils.sin(attack.seconds * 18) * envelope;
                boolean brush = event.result().kind() == megamek.common.ResolvedAttack.Kind.BRUSH_OFF;
                for (Body body : bodies) {
                    body.rotate("torso", Vector3.Y, 10 * shake);
                    body.rotate("torso", Vector3.Z, 12 * shake);
                    body.rotate("hull", Vector3.Y, 7 * shake);
                    body.rotate("hull", Vector3.X, 4 * shake);
                    String arm = event.result().limb() == megamek.common.units.Mek.LOC_LEFT_ARM ? "leftArm" : "rightArm";
                    body.rotate(brush ? arm : "leftArm", Vector3.X, (90 + 25 * shake) * envelope);
                    body.rotate(brush ? arm.replace("Arm", "Forearm") : "rightArm", Vector3.X, 65 * envelope);
                }
                pose.calculateTransforms();
            }
            return;
        }
        if (attack.death()) {
            // A death that joined its hit's action waits for that hit to land.
            if (unit.id() == event.entityId() && attack.seconds >= 0) {
                dying = true;
                deathPose(attack.deathProgress());
                settleContacts();
            }
            return;
        }
        if (dying) { return; }
        if (unit.id() == event.entityId()) {
            int location = event.result().limb();
            boolean left = location == megamek.common.units.Mek.LOC_LEFT_ARM || location == megamek.common.units.Mek.LOC_LEFT_LEG;
            String arm = left ? "leftArm" : "rightArm";
            for (Body body : bodies) {
                if (attack.shot() && bodyPose) {
                    if (location == megamek.common.units.Mek.LOC_LEFT_ARM || location == megamek.common.units.Mek.LOC_RIGHT_ARM) {
                        body.rotate(arm, Vector3.X, -5 * attack.recoil());
                    } else {
                        body.rotate("torso", Vector3.X, -2 * attack.recoil());
                    }
                    body.rotate("hull", Vector3.X, -2 * attack.recoil());
                }
            }
            if (attack.shot()) {
                for (var binding : model.equipment()) {
                    if (attack.fires(binding)) {
                        mountRecoil.merge(binding.node(), attack.recoil(binding), Math::max);
                        if (binding.spinNode() != null) { mountSpin.merge(binding.node(), attack.spin(binding), Math::max); }
                    }
                }
            }
        }
        if (impactPose && event.target() != null && unit.id() == event.target().id()) {
            for (Body body : bodies) {
                body.rotate("torso", Vector3.X, -2 * attack.impact());
                body.rotate("hull", Vector3.X, -1 * attack.impact());
            }
            dodge(model, unit, attack);
        }
        pose.calculateTransforms();
        applyRecoil(model);
    }

    /** A resolved melee miss gets a short evasive step, restored from the rest pose on every frame. */
    private void dodge(GpuUnitModel model, BoardScene.Unit unit, UnitAttack attack) {
        float weight = attack.dodgeWeight();
        if (weight <= 0) { return; }
        boolean standing = fallen < .01f && crouch < .01f && kneel < .01f;
        float facing = model.placedFacing(unit.location().facing() * 60);
        var away = attack.dodgeOffset(new Vector3()).rotate(Vector3.Z, facing).scl(1 / model.horizontalScale(unit));
        for (Body body : bodies) {
            var root = body.joints.get("root");
            if (root == null) { continue; }
            var local = away.cpy();
            if (root.node().parent != null) { local.rot(root.node().parent.globalTransform.cpy().inv()); }
            root.node().translation.add(local);
            if (standing) {
                float gait = MathUtils.sin(weight * MathUtils.PI);
                float phase = body.cycleDistance == 0 ? 0 : away.len() / body.memberScale / body.cycleDistance * MathUtils.PI2;
                body.travelPitch.forEach((role, angle) -> body.rotate(role, Vector3.X, angle * gait));
                legs(body, phase, gait, 0, 0, MathUtils.atan2(away.x, away.y) * MathUtils.radiansToDegrees, 0);
                body.rotate("torso", Vector3.X, -6 * weight * away.cpy().nor().y);
            }
        }
        if (standing) { settleContacts(); }
    }

    /** Aim a whole salvo together, once the attacker and its victims have their world poses. */
    void aimAttack(GpuUnitModel model, UnitAttack attack, List<UnitAttack> attacks,
          Function<UnitAttack, UnitPose> victims, UnitPicking picking) {
        var unit = attack.event.attacker();
        var victim = victims.apply(attack);
        var origin = UnitAttack.center(pose, unit.location(), new Vector3());
        if (attack.shot()) {
            // Prime the shared impact point before the individual mounts correct their aim.
            attack.endpoint(victim, origin, new Vector3());
            aimShots(model, unit, attacks, victims);
        } else {
            aim(model, unit, attack, attack.contact(victim, origin, picking, new Vector3()), victim);
        }
    }

    /** Add constrained target tracking after both participants have their final world placement. */
    void aim(GpuUnitModel model, BoardScene.Unit unit, UnitAttack attack, Vector3 target, UnitPose victim) {
        if (attack.removal()) { return; }
        if (pose == null || attack == null || attack.event.entityId() != unit.id() || attack.aimWeight() <= 0
              || dying) { return; }
        if (attack.shot()) {
            aimShots(model, unit, List.of(attack), ignored -> victim);
        } else if (fallen < .01f && crouch < .01f && kneel < .01f && unit.model().state().structure().anatomy() != null) {
            physicalContact(model, attack, target, victim);
        }
    }

    private record Aim(UnitAttack attack, UnitEquipmentAssembly.Binding binding, UnitModelDescriptor.Emitter emitter,
          UnitPose.Joint joint, float limit, UnitPose victim) {
        float start() { return attack.group == null ? attack.delay : attack.group.start; }
        float clock() { return attack.group == null ? attack.seconds + attack.delay : attack.group.clock; }
        Object group() { return attack.group == null ? attack : attack.group; }
        float turn() { return attack.group == null ? UnitAttack.smooth(attack.seconds / UnitAttack.ANTICIPATION_SECONDS) : attack.group.turn(); }
        float recovery(float time) {
            return attack.group == null ? 1 - UnitAttack.smooth((time - attack.delay - attack.firingEndSeconds()) / UnitAttack.RECOVERY_SECONDS)
                  : attack.group.recovery(time);
        }
    }

    /** One target pass poses each shared joint once, then each gun corrects for its own hit/miss point. */
    void aimShots(GpuUnitModel model, BoardScene.Unit unit, List<UnitAttack> attacks,
          Function<UnitAttack, UnitPose> victims) {
        if (pose == null || dying) { return; }
        Map<UnitPose.Joint, List<Aim>> requests = new java.util.LinkedHashMap<>();
        for (var attack : attacks) {
            if (!attack.shot() || attack.event.entityId() != unit.id()) { continue; }
            for (var binding : model.equipment()) {
                var attachment = pose.joint(binding.node());
                if (!attack.fires(binding) || attachment == null || !attachment.visible()) { continue; }
                var emitter = binding.emitters().stream().filter(item -> "muzzle".equals(item.role())
                      || "beam".equals(item.role()) || "launcher".equals(item.role())).findFirst().orElse(null);
                if (emitter == null) { continue; }
                UnitPose.Joint joint = attachment;
                float limit = 25;
                for (UnitPose.Joint ancestor = attachment.parent; ancestor != null; ancestor = ancestor.parent) {
                    String role = role(ancestor);
                    if ("turret".equals(role) || "turret2".equals(role) || "leftForearm".equals(role) || "rightForearm".equals(role)
                          || "leftArm".equals(role) || "rightArm".equals(role)) {
                        joint = ancestor;
                        // Resting arm barrels point down: reaching level fire alone can require 90 degrees.
                        limit = "turret".equals(role) || "turret2".equals(role) ? 180 : ARM_AIM_LIMIT_DEGREES;
                        break;
                    }
                }
                requests.computeIfAbsent(joint, ignored -> new ArrayList<>())
                      .add(new Aim(attack, binding, emitter, joint, limit, victims.apply(attack)));
            }
        }
        for (var entry : requests.entrySet()) {
            Aim current = null, previous = null;
            for (var request : entry.getValue()) {
                if (request.clock() >= request.start() && (current == null || request.start() > current.start())) { current = request; }
            }
            if (current == null) { continue; }
            if (buildingTurret(entry.getKey())) {
                UnitPose.Joint joint = entry.getKey();
                TurretTurn turn = turretTurns.get(joint.id);
                if (turn == null || turn.group() != current.group()) {
                    turn = new TurretTurn(current.group(), new Quaternion(joint.rotation));
                    turretTurns.put(joint.id, turn);
                }
                joint.rotation.set(turn.start());
                pose.calculateTransforms();
                joint.rotation.mulLeft(new Quaternion().slerp(aimRotation(current, joint, 180), current.turn()));
                if (current.turn() >= .999f) { retainedTurretYaw.put(joint.id, new Quaternion(joint.rotation)); }
                pose.calculateTransforms();
                for (var request : entry.getValue()) {
                    var binding = request.binding();
                    UnitPose.Joint aim = pose.joint(binding.aimNode() == null ? binding.node() : binding.aimNode());
                    if (request.group() == current.group() && aim != joint) {
                        aim.rotation.mulLeft(new Quaternion().slerp(aimRotation(request, aim, 25), current.turn()));
                        pose.calculateTransforms();
                    }
                }
                continue;
            }
            for (var request : entry.getValue()) {
                if (request.start() < current.start() && (previous == null || request.start() > previous.start())) { previous = request; }
            }
            var from = previous == null ? new Quaternion()
                  : new Quaternion().slerp(aimRotation(previous, previous.joint(), previous.limit()), previous.recovery(current.start()));
            var rotation = from.slerp(aimRotation(current, current.joint(), current.limit()), current.turn());
            float weight = current.recovery(current.clock());
            entry.getKey().rotation.mulLeft(new Quaternion().slerp(rotation, weight));
            pose.calculateTransforms();
            for (var request : entry.getValue()) {
                var attachment = pose.joint(request.binding().aimNode() == null
                      ? request.binding().node() : request.binding().aimNode());
                if (request.group() == current.group() && attachment != request.joint()) {
                    attachment.rotation.mulLeft(new Quaternion().slerp(aimRotation(request, attachment, 25), current.turn() * weight));
                    pose.calculateTransforms();
                }
            }
        }
        applyRecoil(model);
    }

    /** Re-evaluate after aiming as well: a gun's own correction changes its barrel direction inside the arm. */
    private void applyRecoil(GpuUnitModel model) {
        // Each frame starts with the mounts at rest. Only the firing ones need a correction.
        if (mountRecoil.isEmpty()) { return; }
        var rest = model.restPose();
        boolean changed = false;
        for (var binding : model.equipment()) {
            Float recoil = mountRecoil.get(binding.node());
            if (recoil == null) { continue; }
            if (binding.aimNode() != null) {
                if (binding.recoilNode() != null) {
                    applyWeaponRecoil(pose, rest, binding, recoil);
                    changed = true;
                }
                if (binding.spinNode() != null) {
                    applyWeaponSpin(pose, rest, binding, mountSpin.getOrDefault(binding.node(), 0f));
                    changed = true;
                }
                continue;
            }
            var node = pose.joint(binding.node());
            var original = rest.joint(binding.node());
            if (node == null || original == null) { continue; }
            var emitter = binding.emitters().isEmpty() ? null : binding.emitters().getFirst();
            barrelDirection(node, emitter, recoilDirection);
            node.translation.set(original.translation).mulAdd(recoilDirection, -UnitAttack.RECOIL_DISTANCE * recoil);
            changed = true;
        }
        // The correction of one mount is independent of the others. Publish the new joint transforms together.
        if (changed) { pose.calculateTransforms(); }
    }

    /** Authored barrel direction in the attachment parent's space, including its fitting and emitter transforms. */
    private Vector3 barrelDirection(UnitPose.Joint attachment, UnitModelDescriptor.Emitter emitter, Vector3 result) {
        UnitPose.Joint source = emitter == null ? attachment : pose.joint(emitter.node());
        if (emitter == null || source == null) {
            return result.set(Vector3.Y).mul(attachment.rotation).nor();
        }
        var forward = emitter.direction();
        result.set(forward.get(0), forward.get(1), forward.get(2)).rot(source.globalTransform);
        if (attachment.parent != null) {
            result.rot(attachment.parent.globalTransform.cpy().inv());
        }
        return result.nor();
    }

    /** Local -Y travel of the barrel/breech; the fixed collar and attachment datum do not move. */
    static void applyWeaponRecoil(UnitPose posed, UnitPose rest, UnitEquipmentAssembly.Binding binding, float strength) {
        if (binding.recoilNode() == null) { return; }
        UnitPose.Joint node = posed.joint(binding.recoilNode()), original = rest.joint(binding.recoilNode());
        if (node == null || original == null) { return; }
        node.translation.set(original.translation).mulAdd(Vector3.Y, -UnitAttack.RECOIL_DISTANCE * strength);
    }

    /** Turns a rotary barrel cluster about its barrel axis (local +Y) from its rest pose. */
    private static void applyWeaponSpin(UnitPose posed, UnitPose rest, UnitEquipmentAssembly.Binding binding, float degrees) {
        if (binding.spinNode() == null) { return; }
        UnitPose.Joint node = posed.joint(binding.spinNode()), original = rest.joint(binding.spinNode());
        if (node == null || original == null) { return; }
        node.rotation.set(original.rotation).mul(new Quaternion(Vector3.Y, degrees));
    }

    private Quaternion aimRotation(Aim request, UnitPose.Joint joint, float limit) {
        var attack = request.attack();
        var origin = new Vector3();
        var forward = new Vector3();
        request.emitter().world(pose, origin, forward);
        var aim = attack.endpoint(request.victim(), origin, new Vector3());
        int ordinal = (request.binding().node() + ":1").hashCode();
        if (attack.event.result().hit() && !attack.defensive() && !attack.arcing(request.binding())) {
            attack.hitEndpoint(request.victim(), origin, ordinal, 0, 1, aim);
        } else if (!attack.event.result().hit() && !attack.defensive()) {
            if ("laser".equals(request.emitter().effect()) || "ppc".equals(request.emitter().effect())) {
                attack.beamAim(request.victim(), origin, ordinal, aim);
            } else if (!attack.arcing(request.binding())) { attack.endpoint(request.victim(), origin, true, ordinal, aim); }
        }
        float loft = attack.arcing(request.binding()) ? MathUtils.PI * UnitAttack.arcHeight(origin, aim) : 0;
        return trackingRotation(joint, forward, aim.sub(origin).add(0, 0, loft).nor(), limit,
              request.binding().pitchOnly() && joint.id.equals(request.binding().aimNode()), request.binding().depression());
    }

    /** Deterministic rigid collapse; restored wrecks use the terminal pose without replaying an event. */
    private void deathPose(float progress) {
        for (Body body : bodies) {
            deathPose(body, progress);
        }
    }

    private static void deathPose(Body body, float progress) {
        Joint root = body.joints.get("root");
        if (root == null) { return; }
        body.reset();
        body.hop = 0;
        if (body.rig.mek() || body.rig.trooper() || "proto-v1".equals(body.rig.type())) {
            // Outward-looking troops fall forward, preserving space between the formation's bodies; meeple figures fall
            // on their backs, as their casualties do (MeepleCasualties).
            root.rotate(Vector3.X, (body.rig.meeple() ? 90 : body.rig.trooper() ? -90 : "quad-v1".equals(body.rig.type()) ? 65 : 90)
                  * progress);
            body.rotate("leftArm", Vector3.X, -22 * progress);
            body.rotate("rightArm", Vector3.X, 18 * progress);
            body.rotate("head", Vector3.Y, 18 * progress);
        } else if ("naval-v1".equals(body.rig.type())) {
            root.rotate(Vector3.Y, 28 * progress);
            root.node().translation.z -= body.restHeight * .6f * progress;
        } else if ("static-v1".equals(body.rig.type())) {
            root.node().scale.z *= 1 - .6f * progress;
        } else {
            root.rotate(Vector3.Y, ("aircraft-v1".equals(body.rig.type()) ? 32 : 12) * progress);
            body.rotate("turret", Vector3.Z, 24 * progress);
        }
    }

    /** A cosmetic casualty ratio, rounded to representative figures; the next apply restores their live poses. */
    void previewCasualties(float loss) {
        if (loss <= 0 || dying) { return; }
        int casualties = Math.round(bodies.size() * Math.clamp(loss, 0, 1));
        if (casualties == 0) { return; }
        for (int index = bodies.size() - casualties; index < bodies.size(); index++) {
            deathPose(bodies.get(index), 1);
        }
        settleContacts();
    }

    private record StrikePart(Joint upper, Joint lower, UnitPose.Joint tip, Vector3 point) {
        Vector3 world(UnitPose pose) { return point.cpy().mul(tip.globalTransform).mul(pose.transform); }
    }

    /** Contact uses the authored physical-weapon tip, or the visible hand/foot of the game-selected limb. */
    private StrikePart strikePart(GpuUnitModel model, Body body, UnitAttack attack, boolean left) {
        if (!body.rig.mek()) { return null; }
        boolean kick = attack.event.result().kind() == megamek.common.ResolvedAttack.Kind.KICK;
        String role = kick ? body.rig.kickingLeg(attack.event.result().limb()) : left ? "leftArm" : "rightArm";
        String lowerRole = kick ? role.equals("leftLeg") ? "leftShin" : role.equals("rightLeg") ? "rightShin" : role + "Shin"
              : left ? "leftForearm" : "rightForearm";
        Joint upper = body.joints.get(role), lower = body.joints.get(lowerRole);
        if (upper == null || !upper.node().visible()) { return null; }
        if (attack.event.result().kind() == megamek.common.ResolvedAttack.Kind.CLUB) {
            for (var binding : model.equipment()) {
                if (!attack.fires(binding)) { continue; }
                for (var emitter : binding.emitters()) {
                    UnitPose.Joint tip = pose.joint(emitter.node());
                    if ("contact".equals(emitter.role()) && tip != null && tip.visible()) {
                        var p = emitter.position();
                        return new StrikePart(upper, lower, tip, new Vector3(p.get(0), p.get(1), p.get(2)));
                    }
                }
            }
            return null; // A missing physical weapon cannot turn into a punch.
        }
        String tipRole = kick ? role.equals("leftLeg") ? "leftFoot" : role.equals("rightLeg") ? "rightFoot" : role + "Foot" : "";
        UnitPose.Joint tip = kick && body.joints.containsKey(tipRole) ? body.joints.get(tipRole).node()
              : pose.joint(upper.node().id + "@hand");
        if (tip == null) { tip = lower == null ? upper.node() : lower.node(); }
        UnitPose.Joint rest = model.restPose().joint(tip.id);
        var bounds = rest == null ? null : rest.bounds();
        if (bounds == null || !bounds.isValid() || !tip.visible()) { return null; }
        var point = bounds.getCenter(new Vector3());
        if (kick) { point.y = bounds.max.y; } else { point.z = bounds.min.z; }
        point.mul(rest.globalTransform.cpy().inv());
        return new StrikePart(upper, lower, tip, point);
    }

    private void physicalContact(GpuUnitModel model, UnitAttack attack, Vector3 target, UnitPose victim) {
        boolean left = attack.event.result().limb() == megamek.common.units.Mek.LOC_LEFT_ARM
              || attack.event.result().limb() == megamek.common.units.Mek.LOC_LEFT_LEG;
        // A death from above comes down on its target's top when it hits, from the base the move left it on.
        float landing = attack.landing(pose.world().min.z, victim);
        for (Body body : bodies) {
            var part = strikePart(model, body, attack, left);
            // A charge, a ram and a death from above throw the whole body: without the arm it reaches with, it still
            // comes on.
            if (part == null && !attack.carriesOn()) { continue; }
            if (attack.approach == null) {
                // Measure the stance facing the target, before the swing. This remains a visual offset only.
                var direction = BoardGeometry.center(attack.event.destination().coords(), 0)
                      .sub(BoardGeometry.center(attack.event.attacker().location().coords(), 0))
                      .rot(pose.transform.cpy().inv());
                attack.approachTurn = MathUtils.atan2(direction.x, direction.y) * MathUtils.radiansToDegrees;
                var facing = pose.transform.cpy().rotate(Vector3.Z, -attack.approachTurn);
                var inverse = facing.cpy().inv();
                var pivot = part == null ? new Vector3() : part.upper.node().globalTransform.getTranslation(new Vector3());
                float reach = 0;
                if (part != null) {
                    var tip = part.world(pose).mul(pose.transform.cpy().inv());
                    reach = pivot.dst(tip);
                    if (part.lower != null) {
                        var elbow = part.lower.node().globalTransform.getTranslation(new Vector3());
                        reach = pivot.dst(elbow) + elbow.dst(tip);
                    }
                }
                var approach = target.cpy().mul(inverse).sub(pivot);
                float vertical = approach.z;
                approach.z = 0;
                float horizontalReach = (float) Math.sqrt(Math.max(0, reach * reach - vertical * vertical)) * .88f;
                float distance = Math.max(0, approach.len() - horizontalReach);
                attack.approach = approach.nor().scl(distance).rot(facing)
                      .limit(BoardGeometry.height() * PHYSICAL_APPROACH_HEXES);
            }
            pose.transform.rotate(Vector3.Z, -attack.approachTurn * attack.approachFacingWeight());
            float travel = attack.approachWeight();
            float t = attack.travelProgress();
            float gait = Math.clamp(Math.min(t, 1 - t) * 10, 0, 1);
            var local = attack.approach.cpy().rot(pose.transform.cpy().inv());
            float distance = local.len() * travel / body.memberScale;
            float yaw = MathUtils.atan2(local.x, local.y) * MathUtils.radiansToDegrees;
            float phase = body.cycleDistance == 0 ? 0 : distance / body.cycleDistance * MathUtils.PI2;
            body.travelPitch.forEach((role, angle) -> body.rotate(role, Vector3.X, angle * gait));
            legs(body, phase, gait, 0, 0, yaw, 0);
            body.rotate("leftArm", Vector3.X, -MathUtils.sin(phase) * 16 * gait);
            body.rotate("rightArm", Vector3.X, MathUtils.sin(phase) * 16 * gait);
            meleePose(body, attack, left);
            settleContacts();
            pose.transform.trn(attack.approach.x * travel, attack.approach.y * travel, attack.leap(landing));
            float weight = attack.contactWeight();
            if (weight > 0 && part != null) { reach(part, target, weight); }
            if (attack.shoves()) {
                var other = strikePart(model, body, attack, !left);
                if (other != null && weight > 0) { reach(other, target, weight); }
            }
        }
    }

    private static void meleePose(Body body, UnitAttack attack, boolean left) {
        float swing = attack.strike(), windup = attack.windup();
        String arm = left ? "leftArm" : "rightArm";
        String forearm = left ? "leftForearm" : "rightForearm";
        switch (attack.event.result().kind()) {
            case PUNCH -> {
                body.rotate(arm, Vector3.X, -25 * windup + 105 * swing);
                body.rotate(arm, Vector3.Y, (left ? -1 : 1) * 35 * windup * (1 - swing));
                body.rotate(forearm, Vector3.X, 65 * windup - 60 * swing);
                body.rotate("torso", Vector3.Z, (left ? 1 : -1) * 15 * windup * (1 - swing));
            }
            case KICK -> {
                String leg = body.rig.kickingLeg(attack.event.result().limb());
                float bend = body.rig.kneeDirection(leg);
                body.rotate(leg, Vector3.X, bend * 30 * windup + 35 * swing);
                body.rotate("leftLeg".equals(leg) ? "leftShin" : "rightLeg".equals(leg) ? "rightShin" : leg + "Shin",
                      Vector3.X, bend * (-65 * windup + 55 * swing));
            }
            case PUSH, CHARGE, DFA -> {
                body.rotate("leftArm", Vector3.X, 65 * windup + 15 * swing);
                body.rotate("rightArm", Vector3.X, 65 * windup + 15 * swing);
                body.rotate("leftForearm", Vector3.X, 35 * windup * (1 - swing));
                body.rotate("rightForearm", Vector3.X, 35 * windup * (1 - swing));
                // A charge throws its whole weight into the shove.
                body.rotate("torso", Vector3.X, (attack.charge() ? 28 : 12) * swing);
            }
            case CLUB -> {
                body.rotate(arm, Vector3.X, attack.thrust() ? 65 * windup + 20 * swing : 155 * windup - 85 * swing);
                body.rotate(forearm, Vector3.X, (attack.thrust() ? -30 : 20) * windup * (1 - swing));
                body.rotate(arm, Vector3.Y, (left ? -1 : 1) * 15 * windup);
            }
            default -> { }
        }
    }

    private void reach(StrikePart part, Vector3 target, float weight) {
        var goal = part.world(pose).lerp(target, weight);
        for (int iteration = 0; iteration < 40; iteration++) {
            if (part.lower != null) { reachJoint(part, part.lower.node(), goal); }
            reachJoint(part, part.upper.node(), goal);
            if (part.world(pose).dst2(goal) < .01f) { break; }
        }
    }

    private void reachJoint(StrikePart part, UnitPose.Joint joint, Vector3 goal) {
        var pivot = joint.globalTransform.getTranslation(new Vector3()).mul(pose.transform);
        track(joint, part.world(pose).sub(pivot).nor(), goal.cpy().sub(pivot).nor(), 100, 1);
    }

    Vector3 physicalTip(GpuUnitModel model, UnitAttack attack) {
        boolean left = attack.event.result().limb() == megamek.common.units.Mek.LOC_LEFT_ARM
              || attack.event.result().limb() == megamek.common.units.Mek.LOC_LEFT_LEG;
        for (Body body : bodies) {
            var part = strikePart(model, body, attack, left);
            if (part != null) { return part.world(pose); }
        }
        return null;
    }

    private String role(UnitPose.Joint node) {
        for (var body : bodies) {
            for (var joint : body.joints.entrySet()) {
                if (joint.getValue().node() == node) { return joint.getKey(); }
            }
        }
        return "";
    }

    private boolean buildingTurret(UnitPose.Joint node) {
        return bodies.stream().anyMatch(body -> BUILDING_RIGS.contains(body.rig.type())
              && body.joints.get("turret") != null && body.joints.get("turret").node() == node);
    }

    private boolean casemate(UnitPose.Joint node) {
        return bodies.stream().anyMatch(body -> CASEMATE_RIG.equals(body.rig.type())
              && body.joints.get("turret") != null && body.joints.get("turret").node() == node);
    }

    private Matrix4 parentWorld(UnitPose.Joint node) {
        var parent = new Matrix4(pose.transform);
        return node.parent == null ? parent : parent.mul(node.parent.globalTransform);
    }

    private void track(UnitPose.Joint joint, Vector3 forward, Vector3 target, float limit, float weight) {
        joint.rotation.mulLeft(new Quaternion().slerp(trackingRotation(joint, forward, target, limit), weight));
        pose.calculateTransforms();
    }

    private Quaternion trackingRotation(UnitPose.Joint joint, Vector3 forward, Vector3 target, float limit) {
        return trackingRotation(joint, forward, target, limit, false, 0);
    }

    /** @param depression a pitch-only mount's visual depression stop in degrees */
    private Quaternion trackingRotation(UnitPose.Joint joint, Vector3 forward, Vector3 target, float limit, boolean pitchOnly,
          float depression) {
        var inverse = parentWorld(joint).inv();
        forward.rot(inverse).nor();
        target.rot(inverse).nor();
        if (forward.isZero() || target.isZero()) { return new Quaternion(); }
        if (pitchOnly) {
            // A weapon's transverse trunnion is a hinge, not a ball joint.
            float angle = MathUtils.atan2(forward.y * target.z - forward.z * target.y,
                  forward.y * target.y + forward.z * target.z) * MathUtils.radiansToDegrees;
            // The weapon clears the hull down to its binding's stop (-20 degrees unless front bays sit below the
            // barrel). This is a visual mechanical stop; it does not alter legal firing arcs.
            return new Quaternion(Vector3.X, Math.clamp(angle, Math.max(-limit, -depression), limit));
        }
        if (buildingTurret(joint)) {
            // The bearing can yaw; barrel elevation belongs to the weapon's aim joint. A wall casemate's shield turns
            // only within its weapons' arc, three hexsides centred on its face: its rest heading, wherever it now points.
            float angle = MathUtils.atan2(forward.x * target.y - forward.y * target.x,
                  forward.x * target.x + forward.y * target.y) * MathUtils.radiansToDegrees;
            if (casemate(joint)) {
                float current = joint.rotation.getAngleAround(Vector3.Z);
                current = current > 180 ? current - 360 : current;
                angle = Math.clamp(current + angle, -CASEMATE_ARC, CASEMATE_ARC) - current;
            }
            return new Quaternion(Vector3.Z, angle);
        }
        var rotation = new Quaternion().setFromCross(forward, target);
        float angle = rotation.getAngle();
        return new Quaternion().slerp(rotation, Math.min(1, limit / Math.max(.001f, angle)));
    }

    private static void legs(Body body, float phase, float gait, float crouch, float jump, float yaw, float pivot) {
        for (int index = 0; index < LEGS.length; index++) {
            String[] pair = LEGS[index];
            // Tripods use three phases; quads alternate diagonal pairs. Other bipeds alternate their two legs.
            float offset = "tripod-v1".equals(body.rig.type()) && index < 3 ? index * MathUtils.PI2 / 3
                  : switch (index) { case 1, 4, 5, 8, 9 -> MathUtils.PI; default -> 0; };
            if (gait > 0 && crouch == 0 && jump == 0 && body.cycleDistance > 0
                  && plantedStep(body, pair, phase + offset, gait, yaw, pivot)) {
                continue;
            }
            float swing = MathUtils.sin(phase + offset);
            float bend = body.rig.kneeDirection(pair[0]);
            float hip = 22 * swing * gait + bend * (62 * crouch + 22 * jump);
            float knee = bend * (-34 * Math.max(0, swing) * gait - 112 * crouch - 48 * jump);
            body.rotate(pair[0], Vector3.X, hip);
            body.rotate(pair[1], Vector3.X, knee);
            body.rotate(pair[2], Vector3.X, -hip - knee);
        }
    }

    /** Two rigid leg segments reach a ground-relative foot path; cadence comes from distance, not a timer. */
    private static boolean plantedStep(Body body, String[] roles, float phase, float weight, float yaw, float pivot) {
        Joint shin = body.joints.get(roles[1]), foot = body.joints.get(roles[2]);
        if (shin == null || foot == null) {
            return false;
        }
        float upper = Body.pitchLength(shin.translation), lower = Body.pitchLength(foot.translation);
        if (upper < .001f || lower < .001f) {
            return false;
        }
        float cycle = phase / MathUtils.PI2 + .25f;
        cycle -= (float) Math.floor(cycle);
        // A planted foot counters half a hexside of rotation per support phase. Opposite sides of
        // the pelvis travel in opposite directions and a tripod's central leg only lifts.
        float width = body.cycleDistance * .5f;
        if (pivot != 0) {
            float offset = body.joints.get(roles[0]).translation.x;
            width = width * (1 - Math.abs(pivot)) - offset * (MathUtils.PI / 6) * pivot;
        }
        float y, lift = 0;
        if (cycle < .5f) {
            // During support, the foot travels backwards exactly as far as the body advances.
            y = width * (.5f - cycle * 2);
        } else {
            float t = (cycle - .5f) * 2;
            // Match the support velocity at liftoff/touchdown, lifting only during the returning step.
            y = width * (-.5f - t + 6 * t * t - 4 * t * t * t);
            float sine = MathUtils.sin(t * MathUtils.PI);
            lift = (upper + lower) * body.stepLift * sine * sine;
        }
        // Asymmetric authored poses must still put both supporting feet on the same ground plane.
        float z = body.groundReach - lift;
        var angles = reach(upper, lower, y, z, body.rig.kneeDirection(roles[0]));
        // Keep the torso facing its game direction while the leg's stepping plane follows lateral travel.
        body.joints.get(roles[0]).turn(-yaw * weight);
        body.rotate(roles[0], Vector3.X, angles.hip * weight);
        body.rotate(roles[1], Vector3.X, angles.knee * weight);
        body.rotate(roles[2], Vector3.X, -(angles.hip + angles.knee) * weight);
        return true;
    }

    record LegAngles(float hip, float knee) { }

    /** Both the stride and the slope correction reach an ankle in its own leg's bend plane. */
    static LegAngles reach(float upper, float lower, float y, float z, float bend) {
        float reach = Math.max(.001f, (float) Math.hypot(y, z));
        float kneeCos = Math.clamp((upper * upper + lower * lower - reach * reach) / (2 * upper * lower), -1, 1);
        float hipCos = Math.clamp((upper * upper + reach * reach - lower * lower) / (2 * upper * reach), -1, 1);
        float hip = (MathUtils.atan2(y, z) + bend * (float) Math.acos(hipCos)) * MathUtils.radiansToDegrees;
        float knee = bend * ((float) Math.acos(kneeCos) - MathUtils.PI) * MathUtils.radiansToDegrees;
        return new LegAngles(hip, knee);
    }

    private static float approach(float from, float to, float seconds, boolean instant) {
        if (instant) {
            return to;
        }
        return from + Math.signum(to - from) * Math.min(Math.abs(to - from), (float) (Math.max(0, seconds) / UnitMotion.POSTURE_SECONDS));
    }

    static float hoverOffset(float seconds, int id, int part) {
        return HOVER_LEVELS * BoardGeometry.level() * MathUtils.sin(MathUtils.PI2 * seconds / HOVER_PERIOD_SECONDS
              + MathUtils.PI2 * HOVER_PHASE_STEP * (id + part));
    }

    /** Level a floating visual's stem ends at, or NaN when no stem is drawn for this token at this time. */
    static float tetherGround(BoardScene.Unit unit, int tileElevation, Vector3 center, boolean moving) {
        float ground = tileElevation * BoardGeometry.level();
        return unit.airborne() && !moving && center.z > ground ? ground : Float.NaN;
    }
}
