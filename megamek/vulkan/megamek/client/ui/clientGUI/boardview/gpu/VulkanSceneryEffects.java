/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.VulkanSpirv.shader;
import static org.megamek.render.vulkan.VulkanEffects.Style.MIST;
import static org.megamek.render.vulkan.VulkanEffects.Style.SPRAY;

import java.io.IOException;
import java.util.List;

import com.badlogic.gdx.graphics.Camera;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.math.collision.BoundingBox;
import org.megamek.render.vulkan.VulkanEffects;
import org.megamek.render.vulkan.VulkanTarget;

/** The installed outlets survive camera and LOD changes. Only visible quads enter the frame's effects stream. */
final class VulkanSceneryEffects {
    private final List<GpuGeysers.Emitter> vents;
    private final List<GpuFungus.Emitter> spores;
    private final GpuGeysers geysers;
    private final GpuLavaMotion melt;
    private final GpuFungus fungus;
    private GpuEffectBatch spray, mist;
    private Color ground;
    private float exposure, gravity, density;

    VulkanSceneryEffects(VulkanScene.Revision revision, VulkanEffects stream, long cache, VulkanTarget target)
          throws IOException {
        vents = revision.geysers();
        spores = revision.spores();
        melt = revision.melt();
        geysers = vents.isEmpty() && melt == null ? null : new GpuGeysers();
        fungus = spores.isEmpty() ? null : new GpuFungus();
        try (var ignored = TerrainSettings.use(revision.picking().settings())) {
            for (var vent : vents) {
                if (!vent.falling()) { continue; }
                var bounds = new BoundingBox().inf().ext(vent.origin(), GpuGeysers.reach(vent));
                for (var tile : revision.picking().nearby(bounds)) {
                    var surface = revision.picking().surfaces().get(tile.coords());
                    if (surface == null) { continue; }
                    geysers.catchSpatter(vent, surface.ground());
                    geysers.catchSpatter(vent, surface.walls());
                }
            }
        }
        if (geysers != null && !stream.ready(SPRAY)) {
            stream.prepareQuad(SPRAY, cache, target, shader("effect-quads.vert"), shader("geyser-spray.frag"));
        }
        if (fungus != null && !stream.ready(MIST)) {
            stream.prepareQuad(MIST, cache, target, shader("effect-quads.vert"), shader("fungus-spores.frag"));
        }
    }

    void lighting(BoardAtmosphere.Lighting sun, float gain, BoardAtmosphere.Settings settings) {
        ground = sun.groundLight();
        exposure = gain;
        gravity = settings.gravity() * BoardAtmosphere.STANDARD_GRAVITY;
        density = BoardAtmosphere.airDensity(settings.pressure());
    }

    int collect(Camera camera, float seconds, float magmaSeconds, BoardWind.Trail wind) {
        int count = 0;
        if (fungus != null) {
            fungus.begin();
            fungus.add(spores, camera);
            mist = fungus.collect(camera, seconds, wind);
            count += mist.size();
        }
        if (geysers != null) {
            geysers.begin();
            geysers.add(vents, camera);
            spray = geysers.collect(camera, seconds, magmaSeconds, gravity, wind);
            if (melt != null && gravity > 0) {
                melt.spatter(geysers, camera);
                geysers.steam(camera, melt.steam, seconds, density, wind);
            }
            count += spray.size();
        }
        return count;
    }

    int draw(VulkanEffects.Pass pass) {
        int calls = 0;
        if (mist != null && mist.size() > 0) {
            pass.light(exposure, exposure, exposure);
            calls += pass.draw(MIST, mist.vertices(), 0, mist.size());
        }
        if (spray != null && spray.size() > 0) {
            pass.light(ground.r * exposure, ground.g * exposure, ground.b * exposure);
            calls += pass.draw(SPRAY, spray.vertices(), 0, spray.size());
        }
        return calls;
    }
}
