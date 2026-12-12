/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import com.badlogic.gdx.graphics.g3d.Attribute;
import com.badlogic.gdx.graphics.g3d.attributes.BlendingAttribute;
import com.badlogic.gdx.graphics.g3d.attributes.ColorAttribute;
import com.badlogic.gdx.graphics.g3d.attributes.CubemapAttribute;
import com.badlogic.gdx.graphics.g3d.attributes.DepthTestAttribute;
import com.badlogic.gdx.graphics.g3d.attributes.DirectionalLightsAttribute;
import com.badlogic.gdx.graphics.g3d.attributes.FloatAttribute;
import com.badlogic.gdx.graphics.g3d.attributes.IntAttribute;
import com.badlogic.gdx.graphics.g3d.attributes.PointLightsAttribute;
import com.badlogic.gdx.graphics.g3d.attributes.SpotLightsAttribute;
import com.badlogic.gdx.graphics.g3d.attributes.TextureAttribute;

/**
 * Every attribute type the board draws with, declared here and nowhere else, in one fixed order: an attribute class's
 * TYPE is one of these constants. libGDX numbers a type in the order Attribute.register first meets it; while each
 * class registered its own at its first use, the terrain's workers and the render thread raced for the late numbers,
 * so a type's bit, the order materials sort in (Attributes.compareTo, which a page merge's layout follows) and the
 * draw order at depth ties changed from run to run. Loading this class registers them all, libGDX's types where
 * reading one of each class registers its own: the order the board registered them in until now (2026-11-30), so
 * every bit and every depth tie's winner stays as it was.
 */
final class GpuAttributeTypes {
    static final long BOARD_WATER_SURFACE = Registrar.type("boardWaterSurface");
    /** libGDX's FloatAttribute: reading it registers shininess, alphaTest. */
    private static final long FLOAT = FloatAttribute.Shininess;
    static final long ROAD_SURFACE = Registrar.type("roadSurface");
    static final long BUILDING_PAINT = Registrar.type("buildingPaint");
    static final long BOARD_MODEL_LIGHT = Registrar.type("boardModelLight");
    static final long UNIT_CAMOUFLAGE = Registrar.type("unitCamouflage");
    static final long UNIT_DAMAGE_OVERLAY = Registrar.type("unitDamageOverlay");
    /** libGDX's BlendingAttribute: reading it registers blended. */
    private static final long BLENDING = BlendingAttribute.Type;
    /** libGDX's TextureAttribute: reading it registers the seven textures. */
    private static final long TEXTURE = TextureAttribute.Diffuse;
    /** libGDX's ColorAttribute: reading it registers the seven colours. */
    private static final long COLOR = ColorAttribute.Diffuse;
    /** libGDX's IntAttribute: reading it registers cullface. */
    private static final long INT = IntAttribute.CullFace;
    /** libGDX's DepthTestAttribute: reading it registers depthStencil. */
    private static final long DEPTH_TEST = DepthTestAttribute.Type;
    static final long BOARD_ICE = Registrar.type("boardIce");
    static final long BOARD_SURFACE_BLEND = Registrar.type("boardSurfaceBlend");
    static final long BOARD_ENVIRONMENT_LIGHTING = Registrar.type("boardEnvironmentLighting");
    static final long BOARD_SCULPT = Registrar.type("boardSculpt");
    /** libGDX's DirectionalLightsAttribute: reading it registers directionalLights. */
    private static final long DIRECTIONAL_LIGHTS = DirectionalLightsAttribute.Type;
    static final long BOARD_LINEAR_COLORS = Registrar.type("boardLinearColors");
    static final long BOARD_GROUND = Registrar.type("boardGround");
    static final long BOARD_SCULPT_TILES = Registrar.type("boardSculptTiles");
    static final long BOARD_SCULPT_LAYERS = Registrar.type("boardSculptLayers");
    static final long BOARD_INSTANCED = Registrar.type("boardInstanced");
    static final long BOARD_SURFACE_SCAR = Registrar.type("boardSurfaceScar");
    static final long BOARD_COLUMN_GRADING = Registrar.type("boardColumnGrading");
    static final long BOARD_FOLIAGE = Registrar.type("boardFoliage");
    static final long BOARD_MODEL_SURFACE = Registrar.type("boardModelSurface");
    static final long BOARD_LIQUID_NEXT_FRAME = Registrar.type("boardLiquidNextFrame");
    static final long BOARD_VEGETATION_WIND = Registrar.type("boardVegetationWind");
    static final long BOARD_BIOME_VEGETATION = Registrar.type("boardBiomeVegetation");
    static final long ROAD_MASK = Registrar.type("roadMask");
    static final long BOARD_MAGMA_SURFACE = Registrar.type("boardMagmaSurface");
    static final long BOARD_PIT = Registrar.type("boardPit");
    static final long BOARD_BACKDROP = Registrar.type("boardBackdrop");
    static final long TERRAIN_FAMILY_CONSTANTS = Registrar.type("terrainFamilyConstants");
    /** libGDX's CubemapAttribute: reading it registers environmentCubemap. */
    private static final long CUBEMAP = CubemapAttribute.EnvironmentMap;
    static final long ROAD_COATS = Registrar.type("roadCoats");
    static final long ROAD_SOIL = Registrar.type("roadSoil");
    static final long BOARD_BRIDGE_DECK = Registrar.type("boardBridgeDeck");
    static final long ROAD_MATERIAL_MAPS = Registrar.type("roadMaterialMaps");
    static final long BOARD_IMPOSTOR = Registrar.type("boardImpostor");
    static final long BOARD_DECAL_ORDER = Registrar.type("boardDecalOrder");
    /** libGDX's PointLightsAttribute: reading it registers pointLights. */
    private static final long POINT_LIGHTS = PointLightsAttribute.Type;
    /** libGDX's SpotLightsAttribute: reading it registers spotLights. */
    private static final long SPOT_LIGHTS = SpotLightsAttribute.Type;

    private GpuAttributeTypes() { }

    /**
     * Registers every type, once, before any screen or worker builds a material (GpuHost, GpuTerrain): libGDX's
     * attribute classes, first used on several threads, would otherwise register beside the board's.
     */
    static void registerAll() {
        // Loading the class registers them.
    }

    /** Attribute.register is visible to attributes alone. */
    private abstract static class Registrar extends Attribute {
        private Registrar() { super(0); }

        static long type(String alias) { return register(alias); }
    }
}
