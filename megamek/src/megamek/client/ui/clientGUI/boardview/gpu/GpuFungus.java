/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import megamek.common.board.Coords;
import org.megamek.render.math.BoundingBox;
import org.megamek.render.math.MathUtils;
import org.megamek.render.math.Matrix4;
import org.megamek.render.math.Vector2;
import org.megamek.render.math.Vector3;

/** Cosmetic spores derived from the installed mushroom props; no independent placement or simulation state. */
final class GpuFungus {
    private static final int PUFFS = 8;
    private static final float CLOUD_PUFF = .45f;
    private static final int CAPACITY = 4096;
    private final GpuEffectBatch mist = new GpuEffectBatch(CAPACITY);
    private final List<Emitter> visible = new ArrayList<>();
    private final Vector3 point = new Vector3();
    private final Vector3 width = new Vector3();
    private final Vector3 height = new Vector3();
    private final Vector3 mote = new Vector3();
    private final Vector2 travel = new Vector2();

    /** Owned by the terrain chunk, replaced with its props. Radius and phase survive camera/LOD changes. */
    record Emitter(Vector3 origin, float radius, float rise, float phase, boolean cloud) { }

    static List<Emitter> emitters(String asset, Matrix4 transform) {
        var vents = BoardFungus.vents(asset);
        if (vents.isEmpty()) { return List.of(); }
        // Basis lengths retain nonuniform authored scale after rotation; matrix row lengths mix the axes.
        float spread = Math.min(Vector3.X.cpy().rot(transform).len(), Vector3.Y.cpy().rot(transform).len());
        float height = Vector3.Z.cpy().rot(transform).len();
        return vents.stream().map(vent -> source(vent.origin().cpy().mul(transform),
              Math.max(.25f * BoardGeometry.hexScale(), vent.radius() * spread), vent.radius() * height * 6, false)).toList();
    }

    /** One low cloud per occupied hex, derived from its installed large mushrooms, regardless of woods density. */
    static Emitter cloud(Coords coords, BoundingBox colony) {
        Vector3 origin = BoardGeometry.center(coords, 0);
        float radius = BoardGeometry.height() * .34f;
        origin.z = colony.min.z + Math.max(colony.getDepth() * .18f, radius * CLOUD_PUFF * .72f);
        return source(origin, radius, radius * .14f, true);
    }

    private static Emitter source(Vector3 origin, float radius, float rise, boolean cloud) {
        float phase = MathUtils.sin(origin.x * .73f + origin.y * 1.21f + origin.z * .37f) * 437.58f;
        return new Emitter(origin, radius, rise, phase - (float) Math.floor(phase), cloud);
    }

    /** All fungal forms spill light, including the tiny scatter that never releases mist. */
    static GpuLavaLighting.Source light(int boardHeight, Coords coords, String asset, BoundingBox bounds) {
        if (!BoardFungus.asset(asset)) { return null; }
        Vector3 origin = bounds.getCenter(new Vector3());
        boolean hanging = asset.equals("fungus/cliff-mycelium");
        if (!hanging && !BoardFungus.SPORES.contains(asset)) {
            float height = BoardFungus.CUPS.contains(asset) ? .84f : .65f;
            origin.z = bounds.min.z + bounds.getDepth() * height;
        }
        float size = Math.max(bounds.getWidth(), bounds.getHeight()) * 1.1f;
        Vector3 color = hanging ? new Vector3(.12f, .8f, .9f) : new Vector3(1.1f, .3f, .18f);
        return new GpuLavaLighting.Source(coords.getX() * boardHeight + coords.getY(), origin,
              BoardFungus.SCATTER.contains(asset) ? .22f : .78f, color, size);
    }

    void begin() { visible.clear(); }

    void add(List<Emitter> sources, Camera camera) {
        for (Emitter source : sources) {
            float reach = source.cloud() ? 2 * source.radius() : source.radius() * 3 + 1.4f * source.rise();
            if (camera.frustum.sphereInFrustum(source.origin(), reach)
                  && source.radius() * BoardCamera.pixelsPerUnit(camera, source.origin()) > 1.5f) {
                visible.add(source);
            }
        }
    }

    GpuEffectBatch collect(Camera camera, float seconds, BoardWind.Trail wind) {
        mist.begin();
        // Alpha-blended mist shares the scene depth. Sorting the small overlapping plumes prevents dark seams.
        visible.sort(Comparator.comparingDouble((Emitter e) -> e.origin().dot(camera.direction)).reversed());
        float overhead = camera.direction.z * camera.direction.z;
        // At the batch limit retain the nearest colonies, then draw those in back-to-front order.
        int spare = CAPACITY / PUFFS - visible.size();
        for (int index = Math.max(0, visible.size() - CAPACITY / PUFFS); index < visible.size(); index++) {
            Emitter source = visible.get(index);
            float pixels = source.radius() * BoardCamera.pixelsPerUnit(camera, source.origin());
            float detail = Math.clamp((pixels - 1.5f) / 5, 0, 1);
            // Reserve all the plumes before spending any remaining quads on individual spores.
            float sparkle = Math.clamp((pixels - 3) / 9, 0, 1);
            int motes = sparkle == 0 ? 0 : Math.clamp(spare / (visible.size() - index), 0, 2);
            spare -= motes;
            float radius = source.radius();
            float life = 7 + source.phase() * 3;
            for (int puff = 0; puff < PUFFS; puff++) {
                float seed = source.phase() * 19 + puff * 2.399963f;
                float age = seconds / life + source.phase() + puff / (float) PUFFS;
                age -= (float) Math.floor(age);
                float fade = MathUtils.sin(age * MathUtils.PI);
                float phase = 1 + (int) (seed * 7) + age;
                wind.travel(age * life, travel).scl(radius * (source.cloud() ? .48f : 1.8f) / life);
                point.set(source.origin()).add(travel.x, travel.y, 0);
                if (source.cloud()) {
                    // The cool haze spreads between the stems and stays low even in a gust.
                    float drift = radius * (.45f + .21f * MathUtils.sin(seed * 1.3f) + age * .17f);
                    float turn = seed + age * .95f;
                    point.add(MathUtils.cos(turn) * drift, MathUtils.sin(turn) * drift,
                          source.rise() * age * (1 + .28f * MathUtils.sin(seed * 1.67f)));
                    // Close to the ground the same haze appears wider than it is tall.
                    // Ease back to a circular footprint when looking down into a colony.
                    float size = radius * CLOUD_PUFF * (.83f + .17f * age);
                    width.set(camera.direction).crs(camera.up).nor().scl(size * (1.4f - .4f * overhead));
                    height.set(camera.up).scl(size * (.72f + .28f * overhead));
                    mist.quad(point, width, height, -1, -phase, .125f * fade * detail);
                } else {
                    // Neighbouring parcels follow one rolling column. It widens and loses lift as it cools.
                    float curl = source.phase() * 13 + seconds * .74f - age * 9;
                    float spread = age * radius;
                    point.add(spread * (MathUtils.sin(curl) + .36f * MathUtils.cos(seed)),
                          spread * (.8f * MathUtils.cos(curl * 1.23f) + .36f * MathUtils.sin(seed)),
                          source.rise() * age * (1.57f - .31f * age));
                    float size = .59f + age * (1.8f + .31f * MathUtils.sin(seed));
                    mist.billboard(camera, point, radius * size, phase, (.31f - .14f * age) * fade * detail);
                }
                for (int i = 0; i < motes; i++) {
                    float orbit = seed + age * 3 + i * 2.4f;
                    float drift = radius * (source.cloud() ? .33f : .55f + 1.65f * age);
                    mote.set(point).add(drift * MathUtils.cos(orbit), drift * MathUtils.sin(orbit),
                          drift * .55f * MathUtils.sin(seed * 2 + age * 5 + i));
                    float size = radius * Math.clamp(2.7f / pixels, source.cloud() ? .036f : .16f,
                          source.cloud() ? .13f : .33f);
                    float glint = .72f + .26f * MathUtils.sin(seconds * 3.4f + seed + i);
                    mist.billboard(camera, mote, size, age, glint * fade * sparkle);
                }
            }
        }
        return mist;
    }

}
