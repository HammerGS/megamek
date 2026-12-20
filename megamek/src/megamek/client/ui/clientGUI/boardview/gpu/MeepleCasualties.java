/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;

import org.megamek.render.math.BoundingBox;
import org.megamek.render.math.MathUtils;
import org.megamek.render.math.Matrix4;
import org.megamek.render.math.Quaternion;
import org.megamek.render.math.Vector3;

/**
 * Meeples dying where they stood, after the view stopped drawing them for their unit: a destroyed unit's meeple and a
 * formation's lost vehicle explode into pieces ({@link MeepleShatter}, {@link MeepleDebris}). Infantry figures fall
 * after light hits, shatter after heavy hits, or carbonize after heat weapons. All fade away: a wreck has no gameplay.
 * View-owned and presentation only.
 */
final class MeepleCasualties {
    static final float FALL_SECONDS = .9f;
    static final float LIE_SECONDS = 1.5f;
    /** Thrown pieces start to fade ({@link UnitAttack#FADE_SECONDS}) this long after their explosion, at rest or flying. */
    static final float DEBRIS_SECONDS = 3;
    /** One second at normal playback, held fully visible before carbonized figures start fading. */
    static final float BURN_HOLD_SECONDS = (float) UnitMotion.Speed.NORMAL.rate;
    /** How far a soldier is knocked back, and how high it is thrown, in its standing heights. */
    private static final float KNOCKBACK = .6f, THROW = .18f;
    /** A destroyed unit's meeple breaks along this many planes, into up to sixteen pieces; a lost vehicle into four. */
    private static final int TOKEN_CUTS = 4, VEHICLE_CUTS = 2;
    /** Cosmetic break thresholds per projectile, so a large rifle volley still leaves fallen figures. */
    private static final float INFANTRY_SHATTER_DAMAGE = 2;

    /**
     * The instance the view drew for the unit until it died, holding only what is dying, and the unit as it was then
     * shown, whose camouflage it still wears.
     */
    static final class Casualty {
        final GpuUnitInstance instance;
        final BoardScene.Unit unit;
        /** The whole unit's death marker, or null for individual losses in a surviving formation. */
        final UnitFootprint.Pose pose;
        private final List<Soldier> soldiers = new ArrayList<>();
        private final List<MeepleDebris> debris = new ArrayList<>();
        private MeepleDebris.WaterEntry entry;
        /** What still waits for its cut (#shatter), drawn as it last stood meanwhile. */
        private final List<Pending> pending = new ArrayList<>();
        private final List<Blast> blasts = new ArrayList<>();
        private boolean carbonized;
        private float seconds;
        private float opacity = 1;
        private int revision;

        private Casualty(GpuUnitInstance instance, BoardScene.Unit unit, UnitFootprint.Pose pose) {
            this.instance = instance;
            this.unit = unit;
            this.pose = pose;
        }

        float opacity() { return opacity; }
        int revision() { return revision; }

        /** Group a shower of fragments into one burst at the first water contact. */
        MeepleDebris.WaterEntry waterEntry(BoardScene scene) {
            if (entry == null) {
                for (var group : debris) {
                    var hit = group.waterEntry(scene, seconds);
                    if (hit != null && (entry == null || hit.start() < entry.start())) { entry = hit; }
                }
            }
            return entry;
        }

        float seconds() { return seconds; }

        /** Infantry transports have internal explosions; infantry figures never do. */
        void explosions(GpuExplosionEffects effects) {
            effects.playbackSource(this, seconds);
            for (var blast : blasts) {
                effects.burst(blast.center(), blast.radius(), UnitAttack.smooth(seconds / UnitAttack.DEATH_SECONDS), blast.seed());
            }
        }

        boolean infantryMeeples() {
            return MeepleVisual.isMeeple(instance) && UnitAnimator.troops(unit)
                  || instance.visual() != null && instance.visual().infantry()
                        && instance.visual().rigs().stream().anyMatch(rig -> rig.meeple() || rig.vehicle());
        }

        void cancel() {
            pending.forEach(waiting -> waiting.cut().cancel(false));
        }
    }

    /**
     * A fallen soldier: its node's local transform when it fell, its visible surface vertices and bounds' centre, the
     * ground under it, its height, the way it is knocked and the turn that makes it face the hit.
     */
    private record Soldier(UnitPose.Joint node, Matrix4 rest, Vector3[] points, Vector3 center, float floor, float height,
          Vector3 away, float turn) { }

    /**
     * A node to break whose cut is still being made on the cutter threads: {@code shown}, the casualty's node that draws
     * it as it last stood meanwhile, and how it is thrown once the cut is in.
     */
    private record Pending(UnitPose.Joint shown, UnitPose.Joint drawn, int seed, Vector3 hit, CompletableFuture<MeepleShatter.Cut> cut) { }

    private record Blast(Vector3 center, float radius, int seed) { }

    private final List<Casualty> casualties = new ArrayList<>();
    /** Meeples cut ahead of their deaths ({@link #prepare}), by death: dropped with the playback's. */
    private final Map<UnitAttack, Map<String, CompletableFuture<MeepleShatter.Cut>>> prepared = new WeakHashMap<>();

    List<Casualty> casualties() { return casualties; }

    /** A repair or a replay returning before death replaces that unit's old casualty. */
    void revived(BoardScene.Unit unit) {
        casualties.removeIf(casualty -> {
            boolean replaced = casualty.pose != null && casualty.unit.id() == unit.id() && casualty.unit.part() == unit.part();
            if (replaced) { casualty.cancel(); }
            return replaced;
        });
    }

    /**
     * Prepare fragments ahead of the explosion so a frame never slices geometry.
     *
     * @param standing the meeple as the view draws it
     */
    void prepare(UnitAttack death, GpuUnitInstance standing, BoardScene.Unit unit) {
        if (prepared.containsKey(death)) { return; }
        Map<String, CompletableFuture<MeepleShatter.Cut>> cuts = new HashMap<>();
        UnitPose.Joint meeple = standing.joint(MeepleVisual.ROOT);
        if (meeple != null) {
            int count = UnitAnimator.troops(unit) ? infantryCuts(death.cause) : TOKEN_CUTS;
            if (count > 0) { cuts.put(meeple.id, cutLater(standing, meeple, count, unit.id())); }
        } else if (standing.visual() != null && standing.visual().infantry()) {
            for (var rig : standing.visual().rigs()) {
                int count = rig.vehicle() ? VEHICLE_CUTS : rig.meeple() ? infantryCuts(death.cause) : 0;
                UnitPose.Joint figure = standing.joint(rig.container());
                UnitPose.Joint drawn = figure == null || count == 0 ? null : drawn(figure);
                if (drawn != null) {
                    cuts.put(figure.id, cutLater(standing, drawn, count, unit.id() * 31 + figure.id.hashCode()));
                }
            }
        }
        prepared.put(death, cuts);
    }

    /**
     * Takes over a destroyed unit's last drawn pose. Crew loss fades that pose unchanged; infantry figures and tokens
     * react to the killing hit, other tokens shatter, and other models fade where the death's explosion plays.
     *
     * @param standing the meeple as the view last drew it, which it no longer draws
     * @param hit      horizontal, away from the hits, as long as the damage they dealt; null to burst out evenly
     * @param death    the death playing, whose cut {@link #prepare} may have made; null for a death that did not play
     */
    void died(GpuUnitInstance standing, BoardScene.Unit unit, Vector3 hit, UnitAttack death, UnitAttack cause,
          UnitFootprint.Pose pose) {
        var casualty = new Casualty(standing, unit, pose);
        var cuts = death == null ? null : prepared.remove(death);
        UnitPose.Joint meeple = standing.joint(MeepleVisual.ROOT);
        if (death == null || !death.event.result().crewLoss()) {
            if (meeple != null) {
                int count = UnitAnimator.troops(unit) ? infantryCuts(cause) : TOKEN_CUTS;
                if (count > 0) {
                    standing.roots.clear();
                    shatter(casualty, meeple, meeple, count, unit.id(), hit, cuts == null ? null : cuts.get(meeple.id));
                } else if (cause != null && cause.burnsInfantry()) {
                    meeple.forParts(UnitPose.Part::wreck);
                    casualty.carbonized = true;
                } else {
                    standing.roots.clear();
                    fall(casualty, meeple, hit == null ? null : hit.cpy().nor(), new UnitPicking());
                }
            } else if (standing.visual() != null && standing.visual().infantry()) {
                List<UnitPose.Joint> figures = new ArrayList<>();
                for (UnitPose.Joint node : standing.roots) {
                    if (standing.visual().rigs().stream().anyMatch(rig -> node.id.equals(rig.container()))) { figures.add(node); }
                }
                figures(casualty, figures, hit, cause, cuts);
            }
        }
        casualty.instance.index();
        casualty.instance.calculateTransforms();
        casualties.add(casualty);
    }

    /**
     * Takes over the figures of {@code previous} that its formation's {@code next} assembly no longer has. Nothing if
     * it lost none.
     *
     * @param previous the instance the view drew for the unit until now, which it replaces
     * @param hit      horizontal, away from the hits, as long as the damage they dealt; null when unknown: soldiers
     *                 then fall out of their formation, clear of the survivors, and vehicles burst out evenly
     */
    void lost(GpuUnitInstance previous, GpuUnitModel next, BoardScene.Unit unit, Vector3 hit, UnitAttack cause) {
        var was = previous.visual();
        Set<String> kept = new HashSet<>();
        next.restPose().roots.forEach(node -> kept.add(node.id));
        List<UnitPose.Joint> lost = new ArrayList<>();
        for (UnitPose.Joint node : previous.roots) {
            if (!kept.contains(node.id) && was.rigs().stream().anyMatch(rig -> node.id.equals(rig.container()))) { lost.add(node); }
        }
        if (lost.isEmpty()) { return; }
        var casualty = new Casualty(previous, unit, null);
        figures(casualty, lost, hit, cause, null);
        casualty.instance.index();
        casualty.instance.calculateTransforms();
        casualties.add(casualty);
    }

    private void figures(Casualty casualty, List<UnitPose.Joint> lost, Vector3 hit, UnitAttack cause,
          Map<String, CompletableFuture<MeepleShatter.Cut>> prepared) {
        var previous = casualty.instance;
        var was = previous.visual();
        var middle = previous.transform.getTranslation(new Vector3());
        var surfaces = new UnitPicking();
        previous.roots.clear();
        for (UnitPose.Joint node : lost) {
            var rig = was.rigs().stream().filter(candidate -> node.id.equals(candidate.container())).findFirst().orElseThrow();
            var outward = node.bounds().mul(previous.transform).getCenter(new Vector3()).sub(middle);
            outward.z = 0;
            var away = hit != null ? new Vector3(hit).nor() : outward.len2() < 1e-4f ? null : outward.nor();
            boolean vehicle = rig.vehicle();
            int cuts = vehicle ? VEHICLE_CUTS : rig.meeple() ? infantryCuts(cause) : 0;
            UnitPose.Joint drawn = cuts == 0 ? null : drawn(node);
            if (drawn != null) {
                int seed = casualty.unit.id() * 31 + node.id.hashCode();
                if (vehicle) {
                    var bounds = drawn.bounds().mul(previous.transform);
                    casualty.blasts.add(new Blast(bounds.getCenter(new Vector3()),
                          bounds.getDimensions(new Vector3()).len() * .4f, seed));
                }
                shatter(casualty, node, drawn, cuts, seed, hit, prepared == null ? null : prepared.get(node.id));
            } else if (rig.meeple() && !vehicle && cause != null && cause.burnsInfantry()) {
                previous.roots.add(node);
                node.forParts(UnitPose.Part::wreck);
                casualty.carbonized = true;
            } else {
                fall(casualty, node, away, surfaces);
            }
        }
    }

    /** GLB figures and Tactical artwork tokens share the same surface-based fall and fade. */
    private static void fall(Casualty casualty, UnitPose.Joint node, Vector3 away, UnitPicking surfaces) {
        var points = surfaces.vertices(node);
        if (!points.isEmpty()) {
            casualty.instance.roots.add(node);
            casualty.soldiers.add(soldier(casualty.instance, node, away, points.toArray(Vector3[]::new)));
        }
    }

    /** Up to four, eight or sixteen pieces; fire leaves a carbonized figure instead of fragments. */
    static int infantryCuts(UnitAttack cause) {
        if (cause == null || cause.burnsInfantry()) { return 0; }
        double damage = cause.infantryHitDamage();
        return damage < INFANTRY_SHATTER_DAMAGE ? 0 : damage < 5 ? 2 : damage < 10 ? 3 : TOKEN_CUTS;
    }

    /**
     * Breaks {@code drawn}, a node of the casualty's instance under {@code shown}, into pieces in its place and throws
     * them, with its {@code prepared} cut, or one started now on the cutters' threads where none was: a cut not in yet
     * leaves {@code shown} standing as it last stood until it is (#advance). Nothing is ever cut on this thread.
     */
    private void shatter(Casualty casualty, UnitPose.Joint shown, UnitPose.Joint drawn, int cuts, int seed, Vector3 hit,
          CompletableFuture<MeepleShatter.Cut> prepared) {
        var pending = new Pending(shown, drawn, seed, hit,
              prepared != null ? prepared : cutLater(casualty.instance, drawn, cuts, seed));
        if (!pending.cut().isDone()) {
            casualty.instance.roots.add(shown);
            casualty.pending.add(pending);
            return;
        }
        shatter(casualty, pending);
    }

    /** Throws the pieces of a cut that is in; one that failed, or no longer fits its node, leaves the node to fade. */
    private void shatter(Casualty casualty, Pending pending) {
        var cut = pending.cut().isCompletedExceptionally() || pending.cut().isCancelled() ? null : pending.cut().join();
        if (cut == null || !cut.matches(pending.drawn())) {
            if (!casualty.instance.roots.contains(pending.shown())) { casualty.instance.roots.add(pending.shown()); }
            return;
        }
        casualty.instance.roots.remove(pending.shown());
        var pieces = cut.pieces();
        pieces.animated = true;
        pieces.localTransform.set(pending.drawn().globalTransform);
        casualty.instance.roots.add(pieces);
        casualty.revision++;
        casualty.debris.add(new MeepleDebris(casualty.instance, pieces, cut.supports(), pending.hit(), pending.seed()));
    }

    /** Cut about the board's up direction in the mesh's own coordinates, where its camouflage was projected. */
    private static CompletableFuture<MeepleShatter.Cut> cutLater(UnitPose instance, UnitPose.Joint drawn, int cuts, int seed) {
        var frame = new Matrix4(instance.transform).mul(drawn.globalTransform);
        var up = new Vector3(Vector3.Z).rot(new Matrix4(frame).inv());
        return GpuAssets.pooled(MeepleShatter.cutter(drawn, up, cuts, seed));
    }

    /** The first node of the subtree that draws anything: a meeple vehicle's single mesh. */
    private static UnitPose.Joint drawn(UnitPose.Joint node) {
        for (var part : node.parts) {
            if (part.enabled()) { return node; }
        }
        for (UnitPose.Joint child : node.children) {
            UnitPose.Joint found = drawn(child);
            if (found != null) { return found; }
        }
        return null;
    }

    private static Soldier soldier(UnitPose instance, UnitPose.Joint node, Vector3 away, Vector3[] points) {
        var rest = new Matrix4(node.localTransform);
        node.animated = true;
        var bounds = new BoundingBox().inf();
        for (Vector3 point : points) { bounds.ext(point); }
        var center = bounds.getCenter(new Vector3());
        // A meeple figure's printed side faces its +Y.
        var front = new Vector3(Vector3.Y).rot(new Matrix4(instance.transform).mul(node.globalTransform));
        front.z = 0;
        front.nor();
        var knocked = away == null ? new Vector3(front).scl(-1) : new Vector3(away);
        float turn = MathUtils.atan2(front.x * -knocked.y - front.y * -knocked.x, front.x * -knocked.x + front.y * -knocked.y)
              * MathUtils.radiansToDegrees;
        return new Soldier(node, rest, points, center, bounds.min.z, bounds.getDepth(), knocked, turn);
    }

    /**
     * Advances every casualty by {@code seconds} and poses it, thrown pieces bouncing on {@code ground} under {@code
     * gravity} standard gravities. Once a fallen soldier has lain a moment, and {@link #DEBRIS_SECONDS} after
     * the explosion that threw its pieces, it fades away and goes; the pieces fly on as they fade.
     */
    void advance(float seconds, MeepleDebris.Ground ground, float gravity) {
        for (var iterator = casualties.iterator(); iterator.hasNext();) {
            var casualty = iterator.next();
            float previous = casualty.seconds;
            float time = casualty.seconds += seconds;
            float fade = Math.max(casualty.soldiers.isEmpty() ? 0 : FALL_SECONDS + LIE_SECONDS,
                  casualty.debris.isEmpty() && casualty.pending.isEmpty() ? 0 : DEBRIS_SECONDS);
            if (casualty.carbonized) { fade = Math.max(fade, BURN_HOLD_SECONDS); }
            // Cuts that came in since the last frame break their nodes now.
            int revision = casualty.revision;
            casualty.pending.removeIf(pending -> {
                if (!pending.cut().isDone()) { return false; }
                shatter(casualty, pending);
                return true;
            });
            if (casualty.revision != revision) { casualty.instance.index(); }
            casualty.debris.forEach(debris -> debris.advance(seconds, ground, gravity));
            if (time >= fade + UnitAttack.FADE_SECONDS) {
                casualty.cancel();
                iterator.remove();
                continue;
            }
            casualty.opacity = 1 - UnitAttack.smooth((time - fade) / UnitAttack.FADE_SECONDS);
            if (previous < FALL_SECONDS) { casualty.soldiers.forEach(soldier -> fall(casualty.instance, soldier, time, ground)); }
            casualty.debris.forEach(MeepleDebris::pose);
            casualty.instance.calculateTransforms();
        }
    }

    /** Turned to face the hit, knocked away from it and onto its back, always resting on its lowest point. */
    private static void fall(UnitPose instance, Soldier soldier, float seconds, MeepleDebris.Ground ground) {
        float progress = Math.clamp(seconds / FALL_SECONDS, 0, 1);
        var turn = new Quaternion(Vector3.Z, soldier.turn() * UnitAttack.smooth(progress / .25f));
        var back = new Vector3(Vector3.Z).crs(soldier.away());
        var pose = new Quaternion(back, 90 * UnitAttack.smooth((progress - .05f) / .8f)).mul(turn);
        float knock = KNOCKBACK * soldier.height() * (1 - (1 - progress) * (1 - progress));
        float hop = THROW * soldier.height() * MathUtils.sin(MathUtils.PI * Math.clamp(progress / .8f, 0, 1));
        var at = new Vector3(soldier.center()).mulAdd(soldier.away(), knock);
        float lowest = Float.POSITIVE_INFINITY, support = Float.NEGATIVE_INFINITY;
        var point = new Vector3();
        for (Vector3 vertex : soldier.points()) {
            pose.transform(point.set(vertex).sub(soldier.center()));
            lowest = Math.min(lowest, point.z);
            float floor = ground.height(at.x + point.x, at.y + point.y, soldier.floor() + MeepleDebris.CELL, true);
            if (Float.isFinite(floor)) { support = Math.max(support, floor - point.z); }
        }
        // The captured pose can be hopping or standing on a slope. Land on the surface under the fallen figure;
        // its original height only anchors the start of the fall, never the final resting position.
        float start = soldier.floor() - lowest;
        at.z = MathUtils.lerp(start, Float.isFinite(support) ? support : start, UnitAttack.smooth(progress)) + hop;
        var motion = new Matrix4().setToTranslation(at).rotate(pose)
              .translate(-soldier.center().x, -soldier.center().y, -soldier.center().z);
        soldier.node().localTransform.set(instance.transform).inv().mul(motion).mul(instance.transform).mul(soldier.rest());
    }

    void clear() {
        casualties.forEach(Casualty::cancel);
        prepared.values().forEach(cuts -> cuts.values().forEach(cut -> cut.cancel(false)));
        casualties.clear();
        prepared.clear();
    }
}
