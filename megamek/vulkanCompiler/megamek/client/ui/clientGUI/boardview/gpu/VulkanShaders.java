/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.util.shaderc.Shaderc.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

import org.megamek.render.InstancePass;
import org.megamek.render.vulkan.VulkanMaterials;
import org.megamek.render.vulkan.tools.SpirvCompiler;

/** Build-time compiler. Use the shipped placement source, independent of any local editor overrides. */
public final class VulkanShaders {
    private VulkanShaders() { }

    static String placement() throws IOException {
        return read("instance-place.glsl") + "\n" + read("board-placement.glsl") + "\n";
    }

    private static String read(String name) throws IOException {
        try (var in = Objects.requireNonNull(VulkanShaders.class.getResourceAsStream(name), name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static final String WAVE_PATCHES = "#define WAVE_PATCHES vec3(" + GpuOcean.SWELL_PATCH + ", "
          + GpuOcean.CHOP_PATCH + ", " + GpuOcean.RIPPLE_PATCH + ")\n";

    private static String waves() throws IOException {
        return WAVE_PATCHES + read("water-wave.glsl").replace("// WATER_CURRENT", read("water-current.glsl"));
    }

    private static final String BOARD_HEX = "const vec2 BOARD_HEX = vec2(" + BoardGeometry.TILE_WIDTH
          + ", " + BoardGeometry.TILE_HEIGHT + ");";

    private static String biomes() throws IOException {
        return String.join("\n", read("board-biomes.glsl"), BOARD_HEX,
              read("terrain-hexes.glsl"), read("terrain-biome-mask.glsl"));
    }

    private static String shocks() throws IOException {
        return read("terrain-shocks.glsl").replace("// SHOCK_SECONDS",
              "#define SHOCK_SECONDS " + GpuArtilleryBlast.SHOCK_SECONDS);
    }

    private static String damage() throws IOException {
        return GpuGroundDamage.SHADER_DEFINES + read("terrain-damage-mask.glsl").replace("// SHOCKS", shocks());
    }

    static String mesh(String file, boolean vulkan, boolean shadow) throws IOException {
        return mesh(file, vulkan, shadow, false);
    }

    private static String mesh(String file, boolean vulkan, boolean shadow, boolean cameraDepth) throws IOException {
        String prefix = vulkan ? "#version 450\n#define VK_BOARD\n#define MAX_SEARCHLIGHTS "
              + VulkanMaterials.MAX_SEARCHLIGHTS + "\n" : "#version 410 core\n";
        if (file.startsWith("fade.")) {
            file = file.replace("fade.", "mesh.");
            prefix += "#define FADE_PASS\n";
        }
        boolean crystal = file.startsWith("crystal.");
        if (crystal) {
            file = file.replace("crystal.", "mesh.");
            prefix += "#define CRYSTAL_PASS\n#define CRYSTAL_WIDTH " + BoardGeometry.TILE_WIDTH + "\n";
        }
        if (file.equals("reeds.frag")) {
            prefix += "#define REED_PASS\n";
            file = "cover.frag";
        }
        if (file.startsWith("cover.") || file.equals("reeds.vert") || file.startsWith("map.")) {
            prefix += """
                  #define COVER_PASS
                  layout(push_constant) uniform Camera {
                      mat4 u_view;
                      vec3 u_eye; float u_coverPixels;
                      vec4 u_groundMap;
                      vec3 u_coverRun; float u_vegetationPhase;
                      float u_grassHeight; float u_mapLayer;
                  };
                  """ + read("board-parameters.glsl") + "\n";
        } else {
            prefix += vulkan
                  ? "layout(push_constant) uniform Camera { mat4 u_view; vec3 u_eye; float u_levelClock; vec4 u_light[3]; };\n"
                  : "uniform mat4 u_view;\nuniform vec3 u_eye;\nuniform vec4 u_light[3];\n";
        }
        if (file.equals("transmission.vert")) { return prefix + placement() + read(file); }
        if (file.equals("transmission.frag")) {
            return prefix + "#define CRYSTAL_WIDTH " + BoardGeometry.TILE_WIDTH + "\n" + read("board-parameters.glsl")
                  + "\n" + damage() + "\n" + read(file).replace("// CRYSTAL_FACETS", read("crystal-facets.glsl"));
        }
        if (cameraDepth) { prefix += "#define CAMERA_DEPTH\n"; }
        if (shadow) { prefix += "#define SHADOW_PASS\n"; }
        boolean road = file.equals("road.frag");
        if (road) {
            file = "mesh.frag";
            prefix += "#define ROAD_PASS\n";
        }
        if (!shadow && !road && file.equals("mesh.frag")) { prefix += "#define THIN_LIGHTING\n"; }
        if (file.equals("magma.vert")) {
            return prefix + "#define LIQUID_PASS\n#define WAVE_METRES " + GpuOcean.LAVA_PATCH
                  + "\n#define LAVA_LIFT " + GpuWaterWaves.MAX_LAVA_LIFT + "\n"
                  + read("board-parameters.glsl") + "\n" + read("liquid-history.glsl") + "\n"
                  + read("magma-motion.glsl") + "\n" + read("mesh.vert").replace("INSTANCE_PLACE", placement());
        }
        if (file.equals("water.vert")) {
            return prefix + "#define LIQUID_PASS\n#define WATER_PASS\n#define WAVE_LIMIT "
                  + (.5f * GpuOcean.MAX_WAVE_HEIGHT) + "\n"
                  + "#define CALM_BREEZE " + GpuOcean.CALM_BREEZE + "\n"
                  + "#define WATER_CUT_HALF " + GpuWaders.CUT_HALF + "\n"
                  + read("board-parameters.glsl") + "\n" + waves() + "\n" + read("coast-timing.glsl")
                  + "\n" + read("coast-field.glsl")
                  + "\n" + read("water-discharge.glsl") + "\n" + read("water-disturbance.glsl")
                  + "\n" + read("liquid-history.glsl")
                  + "\n" + read("water-motion.glsl") + "\n" + read("mesh.vert").replace("INSTANCE_PLACE", placement());
        }
        if (file.equals("soil.vert")) {
            return prefix + "#define SOIL_PASS\n" + read("board-parameters.glsl") + "\n"
                  + read("mesh.vert").replace("INSTANCE_PLACE", placement());
        }
        boolean impostor = file.equals("impostor.frag");
        boolean soil = file.equals("soil.frag") || file.equals("soil-crust.frag");
        boolean crust = file.endsWith("crust.frag");
        boolean iceCoat = file.equals("ice-coat.frag");
        String source = iceCoat ? read("ice.frag")
              : file.equals("spray.frag") ? read("water-spray.frag").replace("#version 330 core", "")
              : read(impostor || soil || crust ? "mesh.frag" : file);
        if (crust) {
            prefix += "#define CRUST_PASS\n";
            String solid = read("terrain-magma.glsl").replace("// MAGMA_CONDITION", read("magma-solid.glsl"));
            source = source.replace("// CRUST_SURFACE", read("board-crust.glsl").replace("// CRUST_MATERIAL", solid));
        }
        if (soil) {
            prefix += "#define SOIL_PASS\n";
            source = source.replace("// SOIL_SURFACE", String.join("\n", biomes(), read("terrain-patterns.glsl"),
                  read("terrain-beach.glsl"),
                  "#define BOARD_HEX_ONLY", read("ground-layer.glsl"), read("coast-timing.glsl"),
                  read("shore-wave.glsl"), read("shore-wetting.glsl"),
                  "#define CROP_HEX_METRES (u_boardScale.x / u_metre)", "#define CROP_KEEP u_cropKeep",
                  "#define CROP_FADE u_cropFade", "#define u_detailScale u_coverParams.z",
                  "#define MEADOW_SURFACE", read("terrain-vegetation-wind.glsl"),
                  read("terrain-crops.glsl"), read("terrain-field-floor.glsl"),
                  "#define CALM_BREEZE " + GpuOcean.CALM_BREEZE, read("terrain-wetland.glsl"),
                  """
                  #define DESERT_FAMILY u_aridGravel.y
                  #define LUNAR_FAMILY u_groundFamilies.x
                  #define FUNGUS_FAMILY u_groundFamilies.y
                  #define MARS_FAMILY u_groundFamilies.z
                  #define TROPICAL_FAMILY u_groundFamilies.w
                  #define VOLCANO_FAMILY u_volcanoFamily
                  #define IF_MEDIUM(condition) if (condition)
                  #define isFamily(id, f) (abs((id) - (f)) < .5)
                  """, "#define FOOT_METRES " + BoardSurfaceBlend.FOOT_METRES, read("terrain-weathering.glsl"),
                  read("terrain-rockiness.glsl"), read("terrain-cliff.glsl"),
                  "#define SWARD_START " + GroundCoverPlan.START_PIXELS,
                  "#define SWARD_FULL " + (GroundCoverPlan.START_PIXELS + .55f
                        * (GroundCoverPlan.FULL_PIXELS - GroundCoverPlan.START_PIXELS)),
                  read("terrain-tundra-sward.glsl"), read("terrain-tundra.glsl"), read("board-fields.glsl")));
        }
        if (file.equals("map.frag")) {
            String growth = String.join("\n", biomes(), damage(), read("terrain-beach.glsl"),
                  read("ground-map.frag").replace("#version 330 core", ""));
            return prefix + source.replace("// MAP_GROWTH", String.join("\n", growth, read("road-mask.glsl"),
                  read("road-track.glsl")));
        }
        if (file.equals("reeds.vert")) {
            String reeds = String.join("\n", damage(), read("terrain-vegetation-wind.glsl"),
                  GpuBiomeVegetation.REED_DEFINES, read("terrain-biome-vegetation.glsl"));
            return prefix + source.replace("// REED_PLANTS", reeds);
        }
        if (file.equals("cover.vert")) {
            String blades = String.join("\n", GroundCoverPlan.BLADE_DEFINES, damage(),
                  "#define CROP_HEIGHT " + GpuBiomeVegetation.CROP_HEIGHT, read("color-space.glsl"),
                  read("terrain-vegetation-wind.glsl"), read("terrain-meadow.glsl"), read("terrain-tundra-sward.glsl"),
                  read("terrain-hexes.glsl"), read("terrain-crops.glsl"), read("terrain-grass.glsl"));
            return prefix + source.replace("// COVER_BLADES", blades);
        }
        if (file.equals("unit.vert")) {
            return prefix + "#define ICON_DEPTH " + MeepleVisual.ICON_DEPTH + "\n"
                  + (shadow ? "" : read("color-space.glsl") + "\n" + read("unit-damage.glsl") + "\n") + source;
        }
        if (file.equals("spray.vert")) {
            String motion = read("water-spray.glsl").replace("@SPRAY_SPEED@", Float.toString(GpuWaterfall.SPRAY_SPEED))
                  .replace("// WATER_DISCHARGE", read("water-discharge.glsl"))
                  .replace("@METRES_PER_LEVEL@", Float.toString(GpuWaterfall.METRES_PER_LEVEL))
                  .replace("@STANDARD_GRAVITY@", Float.toString(BoardAtmosphere.STANDARD_GRAVITY));
            return prefix + read("board-parameters.glsl") + "\n"
                  + source.replace("// SPRAY_MOTION", read("coast-timing.glsl") + "\n" + motion);
        }
        if (file.endsWith(".vert")) {
            if (file.equals("impostor.vert") || file.equals("eid.vert")) {
                source = source.replace("// IMPOSTOR_POSITION",
                      read("impostor-frames.glsl") + "\n" + read("impostor-position.glsl"));
            }
            if (vulkan && (file.equals("mesh.vert") || file.equals("impostor.vert"))) {
                prefix += read("tree-crown.glsl") + "\n";
                if (!shadow && file.equals("mesh.vert")) { prefix += read("board-parameters.glsl") + "\n"; }
            }
            return prefix + source.replace("INSTANCE_PLACE", placement());
        }
        if (file.equals("eid.frag")) { return prefix + source; }
        String lighting = "";
        if (!shadow) {
            // Retain the full direct GGX lobe. The analytic environment fit needs no lookup texture.
            lighting = read("color-space.glsl") + "\n" + read("tone-curve.glsl") + "\n" + read("light-model.glsl")
                  + (file.equals("cover.frag") ? "" : "\n" + read("board-parameters.glsl"))
                  + (vulkan ? "\n" + read("board-environment.glsl") : "")
                  + "\n#define analyticSkyFlag\n" + read("environment-lighting.glsl")
                  + (soil ? "\n" + read("water-bed.glsl") : "")
                  + (vulkan ? "\n" + read("cloud-shadow.glsl") + "\n#define skyVisibilityFlag\n" : "\n")
                  + read("sky-visibility.glsl")
                  + "\n" + read("visibility.glsl");
            if (vulkan && (file.equals("mesh.frag") || soil || crust || impostor || file.equals("cover.frag")
                  || file.equals("unit.frag") || file.equals("glass.frag") || file.equals("water.frag")
                  || file.equals("ice.frag") || iceCoat)) {
                lighting += "\n#define LOCAL_LIGHTS\n" + read("lava-lighting.glsl");
            }
            lighting += "\n" + read("board-lighting.glsl");
            if (vulkan && (file.equals("cover.frag") || file.equals("water.frag") || file.equals("mesh.frag")
                  || crust && !soil)) {
                lighting += "\n" + (file.equals("water.frag") ? biomes() : BOARD_HEX)
                      + "\n" + read("terrain-patterns.glsl");
            }
            if (!road && file.equals("mesh.frag")) { lighting += "\n" + read("canopy-light.glsl"); }
            if (file.equals("cover.frag")) {
                lighting += "\n" + read("rain-surface.glsl") + "\n" + read("terrain-ground-color.glsl");
                return prefix + source.replace("// COVER_LIGHTING", lighting);
            }
            if (file.equals("unit.frag")) {
                return prefix + read("unit-artwork.glsl") + "\n"
                      + source.replace("// UNIT_LIGHTING", lighting + "\n" + read("model-frame.glsl")
                      + "\n" + read("model-parallax.glsl") + "\n" + read("unit-surface.glsl")
                      + "\n" + read("unit-thermal.glsl"));
            }
            if (file.equals("spray.frag")) {
                return prefix + source.replace("// SPRAY_LIGHTING", lighting + "\n" + read("water-column.glsl"));
            }
            if (file.equals("glass.frag")) { return prefix + source.replace("MODEL_LIGHTING", lighting); }
            if (iceCoat || file.equals("ice.frag")) {
                prefix += "#define ICE_PASS\n";
                if (iceCoat) { prefix += "#define ICE_COAT\n"; }
                else { lighting += "\n" + read("water-column.glsl") + "\n" + read("liquid-view.glsl"); }
                return prefix + source.replace("MODEL_LIGHTING",
                      String.join("\n", lighting, read("rain-surface.glsl"), biomes()))
                      .replace("ICE_SURFACE_MODEL", read("terrain-ice.glsl"));
            }
            if (file.equals("magma.frag")) {
                String flow = read("magma-flow.glsl").replace("// LAVA_DISCHARGE", GpuWaterfall.LAVA_DISCHARGE)
                      .replace("// MAGMA_CURRENT", read("magma-current.glsl"));
                String molten = read("terrain-magma.glsl").replace("// MAGMA_CONDITION", flow);
                return prefix + source.replace("MODEL_LIGHTING",
                      String.join("\n", "#define WAVE_METRES " + GpuOcean.LAVA_PATCH, lighting,
                            read("liquid-history.glsl"), molten));
            }
            lighting += "\n" + read("model-frame.glsl");
            if (vulkan && file.equals("mesh.frag")) { lighting += "\n" + read("model-parallax.glsl"); }
            if (impostor) {
                prefix += "#define IMPOSTOR_PASS\n";
                lighting += "\n" + read("rain-surface.glsl") + "\n" + read("tree-crown.glsl")
                      + "\n" + read("impostor-sample.glsl")
                      .replace("// IMPOSTOR_FRAMES", read("impostor-frames.glsl"))
                      .replace("in vec3 v_impostorPoint;", "layout(location=2) in vec3 v_impostorPoint;")
                      .replace("flat in vec3 v_impostorFrame;", "layout(location=6) flat in vec3 v_impostorFrame;")
                      .replace("flat in vec4 v_impostorTree;", "layout(location=8) flat in vec4 v_impostorTree;");
            } else if (file.equals("water.frag")) {
                source = source.replace("// WATER_REFLECTION", read("water-reflection.glsl"));
                lighting += "\n" + read("liquid-history.glsl");
                lighting += "\n" + read("rain-surface.glsl");
                lighting += "\n" + read("water-discharge.glsl") + "\n" + read("water-disturbance.glsl")
                      + "\n" + read("water-sheet.glsl") + "\n";
                lighting += "\n#define WATER_RADIUS " + VulkanWater.REFRACTION_PIXELS + ".0\n";
                lighting += "#define CALM_BREEZE " + GpuOcean.CALM_BREEZE + "\n";
                lighting += """

                      #define WATER_WIDTH u_boardScale.x
                      #define WATER_LEVEL u_boardScale.y
                      """ + read("liquid-flow.glsl") + "\n"
                      + read("water-column.glsl") + "\n" + read("liquid-view.glsl") + "\n"
                      + read("water-optics.glsl").replace("// COAST_TIMING", read("coast-timing.glsl"))
                      + "\n" + read("coast-field.glsl") + "\n"
                      + waves() + "\n" + read("shore-wave.glsl")
                      + "\n" + read("water-river.glsl");
            } else {
                lighting += "\nfloat pixelMetres;\n" + read("material-weights.glsl");
                if (vulkan) {
                    lighting += "\n" + read("backdrop-clouds.glsl") + "\n" + read("rain-surface.glsl")
                          + "\n" + read("terrain-concrete.glsl")
                          + "\n" + read("terrain-ground-color.glsl") + "\n#define GROUND_DAMAGE_FRAGMENT\n"
                          + damage() + "\n" + read("scar-material.glsl");
                    if (road) {
                        lighting += "\n" + String.join("\n", read("road-mask.glsl"), read("road-track.glsl"),
                              "const vec4 roadProfile = vec4(" + BoardRoad.JOIN_REACH + ", " + BoardRoad.WHEEL_OFFSET
                                    + ", " + BoardRoad.TRACK_HALF_WIDTH + ", " + GpuRoads.WHEEL_TINT + ");",
                              read("board-road.glsl").replace("// ROAD_WEAR", read("road-wear.glsl")));
                    }
                }
            }
        }
        if (crystal && file.equals("mesh.frag")) {
            lighting += "\n" + read("crystal-facets.glsl") + "\n" + read("board-crystal.glsl").replace("// RUBY_TRANSPORT", read("ruby-transport.glsl"));
        }
        if (!shadow || cameraDepth) {
            String dissolve = read("level-dissolve.glsl")
                  .replace("flat in float v_levelDissolve;", "layout(location=7) flat in float v_levelDissolve;");
            if (vulkan) {
                dissolve = dissolve.replace("uniform float u_levelClock;", "");
            } else {
                // Use Vulkan's top-left pattern origin in the diagnostic GL context only.
                prefix += "layout(origin_upper_left) in vec4 gl_FragCoord;\n";
            }
            prefix += "\n#define levelDissolveFlag\n#define LEVEL_DISSOLVE " + TreeLod.DISSOLVE + "\n" + dissolve + "\n";
        }
        return prefix + source.replace("MODEL_LIGHTING", lighting);
    }

    /** Bake the shipped effects for linear blending directly into the board's sRGB target. */
    private static String effect(String file) throws IOException {
        String body = read(file).replace("#version 330 core", "#version 450")
              .replace("in vec2 v_uv;", "layout(location=0) in vec2 v_uv;")
              .replace("in vec2 v_effect;", "layout(location=1) in vec2 v_effect;")
              .replace("in vec4 v_color;", "layout(location=2) in vec4 v_color;")
              .replace("// LIGHT_MODEL", read("color-space.glsl"));
        if (file.equals("geyser-spray.frag") || file.equals("fungus-spores.frag")) {
            body = body.replace("// EFFECT_NOISE", read("effect-noise.glsl"))
                  .replace("uniform vec3 u_light;", "").replace("#version 450", String.join("\n",
                  "#version 450", "#define VK_BOARD", read("tone-curve.glsl"),
                  "layout(push_constant) uniform Light { layout(offset=64) vec3 u_light; };"));
        }
        if (file.equals("particles.frag")) {
            String smoke = read("particles-smoke.glsl").replace("uniform vec3 u_light;",
                  "layout(push_constant) uniform Light { layout(offset=64) vec3 u_light; };");
            body = body.replace("// PARTICLE_APPEARANCE", String.join("\n", smoke,
                  read("particles-fire.glsl"), read("particles-jet.glsl")));
        }
        return body;
    }

    private static String once(String source, String target, String replacement) {
        int at = source.indexOf(target);
        if (at < 0 || source.indexOf(target, at + 1) >= 0) { throw new IllegalStateException("Expected one " + target); }
        return source.replace(target, replacement);
    }

    /**
     * GpuElectronicWarfare's shaders for VulkanElectronicWarfare, so both boards share one look: the uniforms become
     * VulkanCellDrape's push constants, and the cell texture its table of RGBA8 words: the four side colours
     * (VulkanElectronicWarfare.COLOURS), then one per hex in column order. The shader still mixes in display space;
     * only its output turns linear.
     */
    private static String electronicWarfare(String file) throws IOException {
        String source = read(file);
        String uniforms = "(?m)^uniform [^;]*;.*\\R";
        int removed = source.split(uniforms, -1).length - 1;
        if (removed != (file.endsWith(".vert") ? 3 : 15)) { throw new IllegalStateException(file + " uniforms changed"); }
        source = source.replaceAll(uniforms, "");
        String constants = String.join("\n", "#version 450",
              "layout(push_constant) uniform Field { mat4 view; vec4 board; vec4 pulse; float duration;",
              "    float strength; float hexScale; float intensity; int flags; } pc;",
              "#define u_projTrans pc.view", "#define u_board pc.board", "#define u_hexScale pc.hexScale");
        if (file.endsWith(".vert")) {
            source = once(source, "in vec4 a_position;",
                  "layout(location=0) in vec3 a_xyz;\n#define a_position vec4(a_xyz, 1.0)");
            source = once(source, "in vec2 a_texCoord0;", "layout(location=1) in vec2 a_texCoord0;");
            source = once(source, "flat out ivec2 v_cell;", "layout(location=0) flat out ivec2 v_cell;");
            source = once(source, "out vec2 v_local;", "layout(location=1) out vec2 v_local;");
            source = once(source, "gl_Position = u_projTrans * a_position;",
                  "gl_Position = u_projTrans * a_position;\n    gl_Position.y = -gl_Position.y;");
            return once(source, "#version 330 core", constants);
        }
        constants = String.join("\n", constants, read("color-space.glsl"),
              "layout(std430, set=0, binding=0) readonly buffer Cells { uint cells[]; };",
              "vec3 sideColour(int index) { return unpackUnorm4x8(cells[index]).wzy; }",
              "#define u_tactical (pc.flags & 1)", "#define u_fieldsAll ((pc.flags >> 1) & 1)",
              "#define u_hatchAll ((pc.flags >> 2) & 1)", "#define u_fill ((pc.flags >> 3) & 1)",
              "#define u_openKinds ((pc.flags >> 4) & 15)", "#define u_strength pc.strength",
              "#define u_pulseCentre pc.pulse.xy", "#define u_pulseBorder pc.pulse.z", "#define u_pulseTime pc.pulse.w",
              "#define u_pulseDuration pc.duration",
              "#define u_pulseColour vec4(sideColour((pc.flags & 256) != 0 ? 2 : 3), pc.intensity)",
              "#define u_own sideColour(0)", "#define u_enemy sideColour(1)");
        source = once(source, "flat in ivec2 v_cell;", "layout(location=0) flat in ivec2 v_cell;");
        source = once(source, "in vec2 v_local;", "layout(location=1) in vec2 v_local;");
        source = once(source, "texelFetch(u_cells, c, 0)", "unpackUnorm4x8(cells[4 + c.x * int(u_board.y) + c.y]).wzyx");
        source = once(source, "fragColor = vec4(colour.rgb / colour.a, colour.a);",
              "fragColor = vec4(toLinear(colour.rgb / colour.a) * colour.a, colour.a);");
        return once(source, "#version 330 core", constants);
    }

    /**
     * GpuStarShells' pools for VulkanStarShells: flare-light.frag's hex arithmetic and flareLight, without its OpenGL
     * inputs and main, inside flare-pool.frag's composite.
     */
    private static String flarePool() throws IOException {
        String light = read("flare-light.frag");
        light = light.substring(0, light.indexOf("void main() {"));
        String uniforms = "(?m)^uniform [^;]*;.*\\R";
        if (light.split(uniforms, -1).length - 1 != 9) { throw new IllegalStateException("flare-light.frag changed"); }
        light = once(light.replaceAll(uniforms, ""), "#version 330 core", "");
        light = once(light, "layout(location = 0) out vec4 fragColor;", "");
        for (String array : new String[] { "u_flareHex", "u_flareCenter", "u_flareStrength" }) {
            String call = "flare" + array.substring("u_flare".length()) + "(index)";
            if (!light.contains(array + "[index]")) { throw new IllegalStateException("flare-light.frag changed"); }
            light = light.replace(array + "[index]", call);
        }
        String pool = once(read("flare-pool.frag"), "// COLOR_SPACE", read("color-space.glsl"));
        return once(pool, "// FLARE_LIGHT", light);
    }

    /** Star shells' flares in VulkanEffects' FLARE style: premultiplied, the smoke covering and the glows adding. */
    private static String starShell() throws IOException {
        return once(effect("starshell.frag"), "void main() {", "void flare() {") + String.join("\n", "",
              "void main() {",
              "    flare();",
              "    fragColor = vec4(fragColor.rgb * fragColor.a, v_effect.x > 3.5 ? fragColor.a : 0.0);",
              "}", "");
    }

    public static void main(String[] args) throws IOException {
        try (var compiler = new SpirvCompiler(args[0])) {
            compiler.compile("backdrop.vert", shaderc_vertex_shader, String.join("\n", "#version 450",
                  read("tone-curve.glsl"), read("backdrop-color.glsl"), read("backdrop.vert")));
            compiler.compile("backdrop.frag", shaderc_fragment_shader, read("backdrop.frag"));
            compiler.compile("space.vert", shaderc_vertex_shader, read("space.vert"));
            compiler.compile("space.frag", shaderc_fragment_shader, read("space.frag").replace("// SPACE_SKY",
                  String.join("\n", read("tone-curve.glsl"), read("backdrop-color.glsl"), read("space-sky.glsl"))));
            compiler.compile("occlusion", shaderc_compute_shader, read("occlusion.glsl"));
            compiler.compile("occlusion-blur", shaderc_compute_shader, read("occlusion-blur.glsl"));
            for (String stage : new String[] { "mesh.vert", "mesh.frag", "impostor.vert", "impostor.frag" }) {
                compiler.compile("depth-" + stage, stage.endsWith(".vert") ? shaderc_vertex_shader : shaderc_fragment_shader,
                      mesh(stage, true, stage.startsWith("mesh."), true));
            }
            compiler.compile("sky-volume", shaderc_compute_shader, read("sky-volume.glsl"));
            compiler.compile("cloud-field", shaderc_compute_shader,
                  read("cloud-field.glsl").replace("// CLOUD_INTEGRATION", read("cloud-integration.glsl")));
            var cues = read("depth-cues.glsl");
            var vignette = read("lens-vignette.glsl");
            compiler.compile("depth-focus", shaderc_compute_shader, read("depth-focus.glsl").replace("// DEPTH_CUES", cues));
            compiler.compile("ground-weather.vert", shaderc_vertex_shader, read("ground-weather.vert"));
            compiler.compile("ground-weather.frag", shaderc_fragment_shader, read("ground-weather.frag")
                  .replace("// DEPTH_CUES", cues)
                  .replace("// WEATHER", String.join("\n", vignette, read("tone-curve.glsl"), read("ground-layer.glsl"),
                        read("scattering-phase.glsl"), read("weather-fog.glsl"), read("weather-sand.glsl"),
                        read("cloud-shadow.glsl"), read("atmosphere-glare.glsl")
                              .replace("// SUN_VISIBILITY", read("sun-visibility.glsl")))));
            var falling = read("weather-particles.vert").replace("#version 330 core", "#version 450\n#define VK_BOARD");
            var particle = read("weather-particles.frag").replace("#version 330 core", "#version 450\n#define VK_BOARD")
                  .replace("// LIGHT_MODEL", read("color-space.glsl") + "\n" + read("tone-curve.glsl"));
            for (String name : new String[] { "weather-rain", "weather-snow", "weather-hail" }) {
                String condition = read(name + ".glsl");
                compiler.compile(name + ".vert", shaderc_vertex_shader, falling.replace("// WEATHER_CONDITION", condition));
                compiler.compile(name + ".frag", shaderc_fragment_shader, particle.replace("// WEATHER_CONDITION", condition));
            }
            compiler.compile("ghost-paint.vert", shaderc_vertex_shader, read("ghost-paint.vert"));
            compiler.compile("ghost-paint.frag", shaderc_fragment_shader, read("ghost-paint.frag")
                  .replace("// LIGHT_MODEL", read("color-space.glsl")));
            compiler.compile("chart.vert", shaderc_vertex_shader, read("chart.vert")
                  .replace("// STAR_POSITION", StartCommandEffects.STARS_VERTEX_BODY));
            compiler.compile("chart.frag", shaderc_fragment_shader, read("chart.frag")
                  .replace("// LIGHT_MODEL", read("color-space.glsl"))
                  .replace("// STAR_LIGHT", StartCommandEffects.STARS_FRAGMENT_BODY));
            compiler.compile("command-menu.frag", shaderc_fragment_shader, read("command-menu.frag")
                  .replace("// LIGHT_MODEL", read("color-space.glsl"))
                  .replace("// COMMAND_EFFECTS", StartCommandEffects.NOISE + StartCommandEffects.RAYS
                        + StartCommandEffects.MONITORS + StartCommandEffects.HOLOGRAM));
            compiler.compile("battle-menu.frag", shaderc_fragment_shader, read("battle-menu.frag")
                  .replace("// LIGHT_MODEL", read("color-space.glsl"))
                  .replace("// BEAM_COUNT", "#define BEAMS " + StartBattleEffects.MAX_BEAMS)
                  .replace("// BATTLE_EFFECTS", StartCommandEffects.NOISE + StartBattleEffects.HAZE + StartBattleEffects.GLOW));
            // Color grading, FOV, SMAA and FSR share the vertex-free fullscreen triangle.
            compiler.compile("fov.vert", shaderc_vertex_shader, read("fov.vert"));
            compiler.compile("lighting-sky.frag", shaderc_fragment_shader, read("lighting-sky.frag")
                  .replace("// TONE_CURVE", read("tone-curve.glsl")));
            compiler.compile("lightning.vert", shaderc_vertex_shader, read("lightning.vert"));
            compiler.compile("lightning.frag", shaderc_fragment_shader, read("lightning.frag"));
            compiler.compile("storm-light.frag", shaderc_fragment_shader, read("storm-light.frag")
                  .replace("// LIGHT_MODEL", String.join("\n", read("color-space.glsl"), read("tone-curve.glsl"),
                        read("effect-noise.glsl"))));
            String grade = read("color-grade.frag")
                  .replace("// ATMOSPHERE_GRADE", String.join("\n", read("color-space.glsl"), read("tone-curve.glsl"),
                        read("atmosphere-grade.glsl"), vignette));
            compiler.compile("color-grade.frag", shaderc_fragment_shader, grade);
            compiler.compile("heat-grade.frag", shaderc_fragment_shader,
                  once(grade, "#define VK_BOARD", "#define VK_BOARD\n#define HEAT_GLOW"));
            String blur = read("heat-blur.frag");
            String axis = "#version 450\n#define VK_BOARD\n#define HEAT_AXIS ";
            compiler.compile("heat-horizontal.frag", shaderc_fragment_shader,
                  once(blur, "#version 330 core", axis + 0));
            compiler.compile("heat-vertical.frag", shaderc_fragment_shader,
                  once(blur, "#version 330 core", axis + 1));
            for (String name : new String[] { "smaa-edges.frag", "smaa-weights.frag", "smaa-blend.frag",
                  "fsr-easu.frag", "fsr-rcas.frag" }) {
                String filter = read(name).replace("#version 330 core", "#version 450\n#define VK_BOARD");
                compiler.compile(name, shaderc_fragment_shader, filter);
                if (name.equals("fsr-rcas.frag")) {
                    compiler.compile("fsr-rcas-ids.frag", shaderc_fragment_shader,
                          filter.replace("#define VK_BOARD", "#define VK_BOARD\n#define READBACK_IDS"));
                }
            }
            compiler.compile("flare-pool.frag", shaderc_fragment_shader, flarePool());
            compiler.compile("ecm-field.vert", shaderc_vertex_shader, electronicWarfare("ecm-field.vert"));
            compiler.compile("ecm-field.frag", shaderc_fragment_shader, electronicWarfare("ecm-field.frag"));
            String grid = String.join("\n", "#version 450", "#define VK_BOARD", BOARD_HEX,
                  "layout(push_constant) uniform Grid { mat4 u_projTrans; vec3 u_hexSize; float u_gridShade;",
                  "    vec2 u_planes; int rows; vec3 u_levels; };");
            compiler.compile("hex-grid.vert", shaderc_vertex_shader, once(read("hex-grid.vert"), "#version 330 core", grid));
            compiler.compile("hex-grid.frag", shaderc_fragment_shader, once(read("hex-grid.frag"), "#version 330 core",
                  String.join("\n", grid, read("color-space.glsl"), read("terrain-patterns.glsl"))));
            compiler.compile("wall-dash.vert", shaderc_vertex_shader, read("wall-dash.vert"));
            compiler.compile("wall-dash.frag", shaderc_fragment_shader, read("wall-dash.frag")
                  .replace("// COLOR_SPACE", read("color-space.glsl")));
            compiler.compile("unit-mask.frag", shaderc_fragment_shader, read("unit-mask.frag"));
            compiler.compile("cut-mask.frag", shaderc_fragment_shader, read("cut-mask.frag"));
            compiler.compile("unit-outline.frag", shaderc_fragment_shader, read("unit-outline.frag")
                  .replace("// OUTLINE_COMMON", String.join("\n", read("color-space.glsl"), read("ground-layer.glsl"))));
            String fov = String.join("\n", read("color-space.glsl"), read("ground-layer.glsl"),
                  read("fov-cell.glsl"), read("atmosphere-fov.glsl"));
            compiler.compile("fov.frag", shaderc_fragment_shader, read("fov.frag").replace("// FIELD_OF_VIEW", fov));
            compiler.compile("heat-sources.frag", shaderc_fragment_shader, read("heat-sources.frag")
                  .replace("// FIELD_OF_VIEW", fov).replace("// HEAT_RADIANCE",
                        String.join("\n", read("tone-curve.glsl"), read("heat-radiance.glsl"))));
            String hexOwner = "#define BOARD_HEX_ONLY\n" + read("ground-layer.glsl");
            compiler.compile("hex-ink", shaderc_compute_shader, once(read("hex-ink.vert"), "#version 330 core",
                  "#version 450\n#define VK_BOARD\n" + read("color-space.glsl")));
            compiler.compile("hex-label.vert", shaderc_vertex_shader, read("hex-label.vert")
                  .replace("// COLOR_SPACE", read("color-space.glsl")));
            compiler.compile("hex-label.frag", shaderc_fragment_shader, read("hex-label.frag")
                  .replace("// BOARD_HEX", hexOwner));
            compiler.compile("hex-grid-overlay.frag", shaderc_fragment_shader, read("hex-grid-overlay.frag")
                  .replace("// GRID_PATTERN", String.join("\n", read("color-space.glsl"), BOARD_HEX, hexOwner,
                        read("terrain-patterns.glsl"))));
            String wave = String.join("\n", "#version 450", "#define WAVE_SIZE " + GpuOcean.SIZE,
                  "#define WAVE_BITS " + Integer.numberOfTrailingZeros(GpuOcean.SIZE),
                  "#define WAVE_LOOP " + GpuOcean.LOOP_SECONDS) + "\n";
            compiler.compile("liquid-transport", shaderc_compute_shader, String.join("\n", "#version 450",
                  read("water-current.glsl"), read("magma-current.glsl"), read("liquid-transport.glsl")
                        .replace("// SHORE_TRANSPORT", read("coast-timing.glsl") + "\n" + read("coast-field.glsl"))));
            String transform = read("ocean-spectrum.glsl") + "\n" + read("wave-fft.glsl");
            compiler.compile("lava-fft", shaderc_compute_shader,
                  wave + "#define WAVE_METRES " + GpuOcean.LAVA_PATCH + "\n" + transform);
            String ocean = wave + WAVE_PATCHES;
            compiler.compile("ocean-seed", shaderc_compute_shader,
                  ocean + read("ocean-seed.glsl").replace("// OCEAN_INITIAL", read("ocean-initial.glsl")));
            compiler.compile("ocean-fft", shaderc_compute_shader, ocean + transform);
            compiler.compile("ocean-finish", shaderc_compute_shader, ocean + "#define FOAM_ONSET " + GpuOcean.FOAM_ONSET
                  + "\n" + read("ocean-resolve.glsl").replace("// OCEAN_CREST", read("ocean-crest.glsl")));
            compiler.compile("compact", shaderc_compute_shader, InstancePass.compact(InstancePass.Target.VULKAN));
            // Apply the gust during compaction, once per visible tree instance across all of its vertices.
            String foliage = String.join("\n", placement(), "#define INSTANCE_SWAY", "#define VK_BOARD",
                  "#define u_shockCount int(u_frontCount)",
                  "#define SHOCK_FRONT(i) bounds[bounds.length() - " + GpuArtilleryBlast.MAX_SHOCKS + " + (i)]",
                  shocks(), read("terrain-vegetation-wind.glsl"),
                  """
                  void windRecord(vec4 place, inout vec4 record, inout vec4 extra) {
                      vec2 lean = vec2(0.0);
                      if (record.x > .5 && any(notEqual(u_windField.xy, vec2(0.0)))) {
                          lean = treeLean(place.xy, u_windField.zw, u_phase, u_windField.xy);
                          record.xw = vec2(1.0 + lean.x, lean.y);
                          extra = crownWaves(place.xy, u_windField.zw, u_phase, length(u_windField.xy));
                      }
                      if (u_frontCount <= 0.0) { return; }
                      vec2 push = shockWind(place.xy);
                      float strength = length(push);
                      if (strength < 1e-4) { return; }
                      // Only a hit crown packs its ambient lean with the wind coefficients. Preserve
                      // the original phases, tint, object ID, dissolve stamp and source placement.
                      extra.z = uintBitsToFloat(packHalf2x16(vec2(lean.x, extra.z)));
                      extra.w = uintBitsToFloat(packHalf2x16(vec2(lean.y, extra.w)));
                      record.xw = vec2(4.0, 0.0) + push * (sin(.1 * strength) / strength);
                  }
                  """);
            compiler.compile("cull", shaderc_compute_shader, InstancePass.cull(InstancePass.Target.VULKAN, foliage));
            for (boolean shadow : new boolean[] { false, true }) {
                String name = shadow ? "shadow" : "mesh";
                compiler.compile(name + ".vert", shaderc_vertex_shader, mesh("mesh.vert", true, shadow));
                compiler.compile(name + ".frag", shaderc_fragment_shader, mesh("mesh.frag", true, shadow));
            }
            for (String name : new String[] { "crystal.vert", "crystal.frag", "impostor.vert", "impostor.frag",
                  "transmission.vert", "transmission.frag", "ice.vert", "ice.frag", "ice-coat.frag",
                  "water.vert", "water.frag", "magma.vert", "magma.frag", "eid.vert", "eid.frag",
                  "unit.vert", "unit.frag", "map.vert", "map.frag", "cover.frag", "soil.vert", "soil.frag",
                  "crust.frag", "soil-crust.frag", "glass.frag", "reeds.vert", "reeds.frag",
                  "spray.vert", "spray.frag", "road.frag", "fade.vert", "fade.frag" }) {
                int stage = name.endsWith(".vert") ? shaderc_vertex_shader : shaderc_fragment_shader;
                compiler.compile(name, stage, mesh(name, true, false));
            }
            // One shared source and fragment stage. Bake away other plants' placement and shaping code
            // before the driver sees it. Some CPU drivers fail to optimize the combined vertex program.
            String cover = mesh("cover.vert", true, false);
            compiler.compile("cover-grass.vert", shaderc_vertex_shader, cover.replace("COVER_KIND", "0"));
            compiler.compile("cover-wheat.vert", shaderc_vertex_shader, cover.replace("COVER_KIND", "1"));
            compiler.compile("cover-maize.vert", shaderc_vertex_shader, cover.replace("COVER_KIND", "2"));
            compiler.compile("cover-tussock.vert", shaderc_vertex_shader, cover.replace("COVER_KIND", "10"));
            for (String name : new String[] { "explosion.vert", "explosion.frag",
                  "terrain-effects.vert", "terrain-effects.frag" }) {
                int stage = name.endsWith(".vert") ? shaderc_vertex_shader : shaderc_fragment_shader;
                String source = read(name).replace("#version 330 core", "#version 450\n#define VK_BOARD")
                      .replace("// LIGHT_MODEL", read("color-space.glsl"));
                compiler.compile(name, stage, source);
            }
            compiler.compile("lava-heat.vert", shaderc_vertex_shader, read("lava-heat.vert"));
            compiler.compile("lava-heat.frag", shaderc_fragment_shader, read("lava-heat.frag")
                  .replace("// LIGHT_MODEL", read("color-space.glsl")));
            compiler.compile("effect-model.vert", shaderc_vertex_shader, read("effect-model.vert"));
            compiler.compile("missile.frag", shaderc_fragment_shader, effect("missile.frag"));
            compiler.compile("effect-quads.vert", shaderc_vertex_shader, read("effect-quads.vert"));
            compiler.compile("unit-splash.frag", shaderc_fragment_shader, read("unit-splash.frag")
                  .replace("// SPLASH_LIGHTING", String.join("\n", read("color-space.glsl"), read("tone-curve.glsl"),
                        read("water-column.glsl"), read("effect-noise.glsl"))));
            for (String name : new String[] { "particles.frag", "projectiles.frag", "beams.frag",
                  "geyser-spray.frag", "fungus-spores.frag" }) {
                compiler.compile(name, shaderc_fragment_shader, effect(name));
            }
            compiler.compile("starshell.frag", shaderc_fragment_shader, starShell());
            compiler.compile("ghost.vert", shaderc_vertex_shader, read("ghost.vert"));
            compiler.compile("ghost.frag", shaderc_fragment_shader, read("ghost.frag"));
            compiler.compile("casualty.vert", shaderc_vertex_shader, read("casualty.vert")
                  .replace("// DAMAGE_PROJECTION", read("unit-damage.glsl")));
            compiler.compile("casualty.frag", shaderc_fragment_shader, read("casualty.frag")
                  .replace("// UNIT_ARTWORK", read("unit-artwork.glsl") + "\n" + read("unit-surface.glsl")));
            compiler.compile("unit-shadow.vert", shaderc_vertex_shader, mesh("unit.vert", true, true));
            compiler.finish();
        }
    }
}
