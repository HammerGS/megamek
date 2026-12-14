/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.IntStream;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.Camera;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.GLTexture;
import com.badlogic.gdx.graphics.Mesh;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.TextureArray;
import com.badlogic.gdx.graphics.VertexAttribute;
import com.badlogic.gdx.graphics.VertexAttributes;
import com.badlogic.gdx.graphics.g2d.TextureRegion;
import com.badlogic.gdx.graphics.g3d.Attribute;
import com.badlogic.gdx.graphics.g3d.Attributes;
import com.badlogic.gdx.graphics.g3d.Environment;
import com.badlogic.gdx.graphics.g3d.Material;
import com.badlogic.gdx.graphics.g3d.Model;
import com.badlogic.gdx.graphics.g3d.ModelBatch;
import com.badlogic.gdx.graphics.g3d.ModelInstance;
import com.badlogic.gdx.graphics.g3d.Renderable;
import com.badlogic.gdx.graphics.g3d.RenderableProvider;
import com.badlogic.gdx.graphics.g3d.Shader;
import com.badlogic.gdx.graphics.g3d.attributes.BlendingAttribute;
import com.badlogic.gdx.graphics.g3d.attributes.ColorAttribute;
import com.badlogic.gdx.graphics.g3d.attributes.DepthTestAttribute;
import com.badlogic.gdx.graphics.g3d.attributes.DirectionalLightsAttribute;
import com.badlogic.gdx.graphics.g3d.attributes.FloatAttribute;
import com.badlogic.gdx.graphics.g3d.attributes.IntAttribute;
import com.badlogic.gdx.graphics.g3d.attributes.TextureAttribute;
import com.badlogic.gdx.graphics.g3d.model.Node;
import com.badlogic.gdx.graphics.g3d.model.NodePart;
import com.badlogic.gdx.graphics.g3d.shaders.BaseShader;
import com.badlogic.gdx.graphics.g3d.shaders.DefaultShader;
import com.badlogic.gdx.graphics.g3d.shaders.DepthShader;
import com.badlogic.gdx.graphics.g3d.utils.DefaultShaderProvider;
import com.badlogic.gdx.graphics.g3d.utils.MeshPartBuilder;
import com.badlogic.gdx.graphics.g3d.utils.RenderContext;
import com.badlogic.gdx.graphics.g3d.utils.RenderableSorter;
import com.badlogic.gdx.graphics.g3d.utils.ShaderProvider;
import com.badlogic.gdx.graphics.glutils.ShaderProgram;
import com.badlogic.gdx.math.Intersector;
import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.BoundingBox;
import com.badlogic.gdx.math.collision.OrientedBoundingBox;
import com.badlogic.gdx.math.collision.Ray;
import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.Disposable;
import com.badlogic.gdx.utils.FloatArray;
import com.badlogic.gdx.utils.IntArray;
import megamek.client.ui.clientGUI.boardview.gpu.GpuTerrainLayer.MeshBatch;
import megamek.common.board.BoardBillboard;
import megamek.common.board.BoardFlag;
import megamek.common.board.BuildingInteriors;
import megamek.common.board.Coords;
import megamek.common.board.HexAppearance;
import megamek.logging.MMLogger;

/** Chunked solid hex columns, flat decals and authored features; owns all GL resources it creates. */
final class GpuTerrain implements Disposable {
    private static final MMLogger LOGGER = MMLogger.create(GpuTerrain.class);
    static {
        // The terrain's workers build materials, whose Attributes.set sorts through libGDX's shared sorter, while the
        // render thread sorts its batches: every thread sorts with one of its own (GpuThreadSort).
        GpuThreadSort.install();
        // And their attribute types take their bits in one fixed order, not in the order threads first use them.
        GpuAttributeTypes.registerAll();
    }
    static final int CHUNK_SIZE = TerrainLod.CHUNK_SIZE;
    /** A sculpt vertex's kind (terrain-sculpt.frag, dry ground below .125) on a natural bridge's muddy deck top. */
    static final float DECK_MUD_KIND = .1f;
    /** Muddy rock shell; its occlusion byte carries depth below the local top edge for the shader's draining fade. */
    static final float DECK_MUD_RIM_KIND = 140 / 255f;
    private final GpuAssets assets;
    /** Whether {@link #assets} belong to another terrain ({@link #GpuTerrain(GpuTerrain)}). */
    private final boolean borrowedAssets;
    /** Whether {@link #assets} are this terrain's own, disposed with it: neither borrowed nor the window's. */
    private final boolean ownsAssets;
    private final BoardSurface.Cache pickingSurfaces = new BoardSurface.Cache();
    private final GpuRoads.Masks roadMaskData = new GpuRoads.Masks();
    /** The board's road masks on the card, each different one once; the chunks hold uses of it. */
    private final GpuRoadMaskAtlas roadMaskAtlas = new GpuRoadMaskAtlas();

    /** The board's road masks (a falling deck's coats keep theirs there: TerrainFalls). */
    GpuRoadMaskAtlas roadMasks() { return roadMaskAtlas; }
    private final boolean liquidShaderAnimation;
    private final boolean proceduralWater;
    /** Any 2D texture, for material slots and samplers that a draw binds but never reads. */
    private final Texture rainNoise = rainNoise();
    private final TextureArray surfaceNoise = GpuWaterShader.surfaceNoise();
    /** Wind waves for every open water surface, advanced once per frame. */
    private final GpuOcean ocean = new GpuOcean();
    private final GpuWaterExposure waterExposure = new GpuWaterExposure();
    /** What units stir in the water, read by the water once (u_waterWake). */
    private final GpuWaterWake waterWake = new GpuWaterWake();
    /** The units' cross-sections at the water, which the water reads near them. */
    private final GpuWaterCut waterCut = new GpuWaterCut();
    /** Whether #animate moved the water and found its waders this frame. */
    private boolean waterAnimated;
    /** The nearest wave of this frame; the scene's depth keeps the beds and units beneath it. */
    private final GpuWaterDepth waterDepth = new GpuWaterDepth();
    private final GpuCutoutFade cutoutFade = new GpuCutoutFade();
    /**
     * The editor's side view, whose size differs from the board's: one glass target between them would be rebuilt twice
     * a frame. It borrows the board's resolve program.
     */
    private final GpuCutoutFade sectionFade = new GpuCutoutFade(cutoutFade);
    private final BoundingBox fadeBounds = new BoundingBox();
    /** Where this frame's faded texels can lie in the view (GpuCutoutFade#cover): only there are their sums laid. */
    private final float[] fadeArea = new float[4];
    private final BoundingBox fadeReach = new BoundingBox();
    /** This frame's faded texels to draw (#gatherFades), once, or once on each side of the glass. */
    private final Array<Renderable> fadesGathered = new Array<>();
    /** The shared FFT engine with a viscous lava spectrum, independent of wind. */
    private final GpuOcean lavaOcean = new GpuOcean(true);
    /** Units standing partly in open water, which the water laps against. */
    private final GpuWaders waders = new GpuWaders();
    private final GpuUnitModels unitModels;
    /**
     * A Classic hex's art: its column art with its rims in its base slot, which a water neighbour's bank borrows, and
     * a natural bridge's cap art in its rims slot. Enhanced packs none.
     */
    private record GroundSlot(Coords coords, boolean rims) { }
    private final GpuTextures<GroundSlot> ground = new GpuTextures<>(true, true);
    private final BoardRim rims = new BoardRim();
    private final GpuTextures<Coords> scenery = new GpuTextures<>(false, true);
    /**
     * Family programs and the generic program each sorts with (familyGroup); others sort alone. A program's entry lives
     * from its init, once its provider keeps it, until its dispose: a shader edit disposes the programs it replaced only
     * after their replacements are installed, and a rejected edit disposes the replacements it prepared.
     */
    private final Map<Shader, Shader> shaderGroups = new IdentityHashMap<>();
    private final GpuTerrainBatch terrainBatch = new GpuTerrainBatch(material -> material.has(Ground.TYPE)
          && !material.has(GpuLiquidShader.Frame.TYPE) && !material.has(GpuWaterShader.TYPE), this::shaderGroup,
          material -> this.fieldMorphs.bind(material), material -> GpuFamilyPrograms.order(material, Sculpt.TYPE));
    /** The compact ground material's table (-Dmegamek.gpu.compactGround), uploaded with the first program that reads it. */
    private final GroundFamilies groundFamilies = new GroundFamilies();
    /**
     * The buffers of the road coats and the authored paint (GpuDrawBuckets' records): one pool for the far level,
     * which a chunk keeps for good once built, and one for the levels that come and go. A slab is freed when its
     * last mesh leaves, so the two are apart: far meshes among the others would hold those slabs for good.
     */
    private final GpuGeometryPool farGeometry = new GpuGeometryPool(), detailGeometry = new GpuGeometryPool();
    /**
     * The opaque ground's buffers, far level and the others as above. Apart from the coats' and the paint's: paint
     * has a ground layout, and among ground meshes one paint bucket would cross many more slabs (a draw each).
     */
    private final GpuGeometryPool farGround = new GpuGeometryPool(), detailGround = new GpuGeometryPool();
    /**
     * Road coats and authored paint in board-wide draws: the parts of one material are one bucket (for paint: equal
     * images on equal layers, GpuDecalOrder#layer), drawn by one call per slab of the pools.
     */
    private final GpuBucketBridge overlayBuckets = new GpuBucketBridge();
    /**
     * The opaque ground in board-wide draws: the parts of one material are one bucket. An orthographic view draws the
     * buckets; a perspective view's programs take values per part (#detail), and a height-field chunk binds its own
     * record (TerrainField), so there every part is submitted alone.
     */
    private final GpuBucketBridge groundBuckets = new GpuBucketBridge();
    /** The chunks near to far along the view (#groundOrder), and what the order was taken for. */
    private int[] groundOrder = new int[0];
    private final Vector3 groundDirection = new Vector3();
    private int groundRows;
    private final GpuWaterPages waterPages = new GpuWaterPages();
    private final GatheringBatch batch = new GatheringBatch(GpuShaderManager.exclusiveProvider("Terrain",
          () -> new TerrainShaders(false)), terrainBatch);
    /**
     * Ground cover's own batch, flushed between the depth pre-pass and the colour batch's flush (renderCover): grass in
     * the colour batch would end its terrain grouping (GpuTerrainBatch). It shares the colour batch's programs and
     * render context, and owns no GL resource: it is never disposed, which would dispose the shared programs.
     */
    private final ModelBatch coverBatch = new ModelBatch(batch.getRenderContext(), batch.getShaderProvider(),
          new GpuOpaqueSorter());
    /**
     * The depth twins of the terrain's programs (depthPrepass), from the same shader ladder; renderPrepass draws them.
     * Created with the first twin, so a terrain without the pre-pass composes and registers no second ladder.
     */
    private ShaderProvider prepassShaders;

    /**
     * The terrain's shader ladder. With {@code depthOnly} it builds each program's depth twin instead: the same prefix,
     * vertex stage and setters, and a fragment stage that writes depth alone, after a cutout's alpha test, which it repeats
     * exactly (terrain-foliage.frag's depthPrepassFlag). Every vertex stage declares gl_Position invariant, and a cutout's
     * also the inputs of its alpha test, so a program and its twin cover the same pixels at the same depth (a tree
     * impostor writes its texels' surface depth, the colour program a hair nearer: terrain-foliage.frag).
     */
    private final class TerrainShaders extends DefaultShaderProvider {
        private final boolean depthOnly;
        /**
         * A solid surface twin's fragment stage, read while the provider is built: the shader editor tracks the files a
         * provider reads then, so an edit of it rebuilds the twins.
         */
        private final String depthFragment;
        private final String ice = GpuShaderSource.read("terrain-ice.glsl");
        private final DefaultShader.Config instancedPropShader;

        // A scar patch draws with its receiver's program (GpuSurfaceScars): every vertex stage forwards the patch's
        // page UV, and the sculpt and model fragment stages draw the patch.
        TerrainShaders(boolean depthOnly) {
            this(depthOnly, GpuCloudShadow.fragment(GpuUnitShader.fragment()));
        }

        private TerrainShaders(boolean depthOnly, String modelFragment) {
            super(GpuSurfaceScars.vertex(invariantPosition(GpuCloudShadow.vertex(GpuUnitShader.linearVertex(
                        GpuShaderSource.read("model.vert"))))),
                  GpuSurfaceScars.fragment(modelFragment));
            // Scar patches have their own non-instanced mesh layout (GpuSurfaceScars.layout).
            instancedPropShader = new DefaultShader.Config(GpuTreeInstances.vertex(config.vertexShader), modelFragment);
            this.depthOnly = depthOnly;
            depthFragment = depthOnly ? GpuShaderSource.read("terrain-depth.frag") : null;
        }

        private final DefaultShader.Config groundShader = new DefaultShader.Config(config.vertexShader,
              litFragment("terrain-normal.frag"));
        private final DefaultShader.Config pitShader = new DefaultShader.Config(config.vertexShader,
              GpuShaderSource.read("terrain-pit.frag"));
        private final DefaultShader.Config backdropShader = new DefaultShader.Config(config.vertexShader,
              GpuShaderSource.read("terrain-backdrop.frag"));
        private final DefaultShader.Config roadShader = new DefaultShader.Config(GpuRoads.vertex(config.vertexShader),
              litFragment("terrain-road.frag"));
        private final DefaultShader.Config sculptShader = new DefaultShader.Config(
              GpuSurfaceBlend.vertex(config.vertexShader), litFragment("terrain-sculpt.frag"));
        private final DefaultShader.Config foliageShader = new DefaultShader.Config(coverageVertex(config.vertexShader),
              litFragment("terrain-foliage.frag"));
        private final DefaultShader.Config instancedFoliageShader = new DefaultShader.Config(
              GpuTreeInstances.vertex(foliageShader.vertexShader, true), foliageShader.fragmentShader);
        private final DefaultShader.Config vegetationShader = new DefaultShader.Config(GpuGroundCover.vertex(config.vertexShader),
              GpuCloudShadow.fragment(GpuShaderSource.terrainLighting(GpuShaderSource.read("terrain-vegetation.frag"))));
        private final DefaultShader.Config biomeVegetationShader = new DefaultShader.Config(
              GpuBiomeVegetation.vertex(config.vertexShader), vegetationShader.fragmentShader);
        private final DefaultShader.Config waterShader = new DefaultShader.Config(GpuWaterWaves.vertex(config.vertexShader),
              litFragment("water-surface.frag"));
        private final DefaultShader.Config waterDepthShader = new DefaultShader.Config(waterShader.vertexShader,
              GpuShaderSource.read("water-depth.frag"));
        private final DefaultShader.Config waterfallShader = new DefaultShader.Config(config.vertexShader,
              litFragment("water-fall.frag"));
        private final DefaultShader.Config sprayShader = new DefaultShader.Config(GpuWaterfall.vertex(config.vertexShader),
              litFragment("water-spray.frag"));
        // The board-edge section's top follows the waves it meets (water-waves.vert).
        private final DefaultShader.Config waterCutShader = new DefaultShader.Config(waterShader.vertexShader,
              litFragment("water-cut.frag"));
        private final DefaultShader.Config waterBeyondShader = new DefaultShader.Config(waterShader.vertexShader,
              GpuShaderSource.read("water-beyond.frag"));
        private final DefaultShader.Config liquidShader = new DefaultShader.Config(config.vertexShader,
              GpuLiquidShader.fragment(config.fragmentShader));
        private final DefaultShader.Config waterLiquidShader = new DefaultShader.Config(waterShader.vertexShader,
              GpuLiquidShader.fragment(waterShader.fragmentShader));
        private final DefaultShader.Config waterfallLiquidShader = new DefaultShader.Config(config.vertexShader,
              GpuLiquidShader.fragment(waterfallShader.fragmentShader));
        private final DefaultShader.Config solidMagmaShader = new DefaultShader.Config(config.vertexShader,
              litFragment("terrain-magma-solid.frag"));
        private final DefaultShader.Config flowingMagmaShader = new DefaultShader.Config(config.vertexShader,
              litFragment("terrain-magma-flow.frag"));

        @Override
        protected Shader createShader(Renderable renderable) {
            boolean linearTexture = linearDiffuse(renderable.material);
            int ordinaryFamily = GpuSurfaceBlend.ordinaryFamily(renderable.material);
            var waterMode = waterMode(renderable.material);
            var magma = renderable.material.get(GpuMagmaShader.class, GpuMagmaShader.TYPE);
            boolean flowingMagma = flowingMagma(renderable.material);
            boolean animated = renderable.material.has(GpuLiquidShader.Frame.TYPE);
            // The plain and foliage shaders, the only ones with instanced variants, first: instancedShader decides them.
            DefaultShader.Config chosen = instancedShader(renderable.material)
                  ? renderable.material.has(Foliage.TYPE)
                        ? GpuTreeInstances.instanced(renderable) ? instancedFoliageShader : foliageShader
                        : GpuTreeInstances.instanced(renderable) ? instancedPropShader : config
                  : renderable.material.has(Pit.TYPE) ? pitShader
                  : renderable.material.has(GpuBackdrop.TYPE) ? backdropShader
                  : magma != null && !renderable.material.has(Sculpt.TYPE)
                        ? flowingMagma ? flowingMagmaShader : solidMagmaShader
                  : renderable.material.has(GpuBiomeVegetation.Kind.TYPE) ? biomeVegetationShader
                  : renderable.material.has(GpuGroundCover.Wind.TYPE) ? vegetationShader
                  : renderable.material.has(Sculpt.TYPE) ? sculptShader
                  : renderable.material.has(Ground.TYPE)
                        ? renderable.material.has(GpuRoads.TYPE) || renderable.material.has(BridgeDeck.TYPE)
                              ? roadShader : groundShader
                  : waterMode != null ? switch (waterMode) {
                      case SURFACE -> animated ? waterLiquidShader : waterShader;
                      case DEPTH -> waterDepthShader;
                      case FALL -> animated ? waterfallLiquidShader : waterfallShader;
                      case SPRAY -> sprayShader;
                      case CUT -> waterCutShader;
                      case BEYOND -> waterBeyondShader;
                  } : animated ? liquidShader : config;
            // Only these programs use model.frag (GpuUnitShader.fragment); custom surfaces own their factor colours.
            boolean modelColors = chosen == config || chosen == instancedPropShader || chosen == liquidShader;
            // An instanced tree's foliage always dissolves between levels, a kit structure's parts only in a dissolve's
            // groups (GpuTreeInstances#dissolving): a discard costs the others their early depth test.
            boolean dissolveGroup = GpuTreeInstances.dissolves(renderable.material) && chosen != instancedFoliageShader;
            boolean dissolving = dissolveGroup || chosen == instancedFoliageShader;
            // The rows the compact ground reads in this program: a family program's sculpted family and its palette's
            // (the compact blend evaluates each, design.md 8.17), a generic one's any.
            float[] groundFamilies = GpuFamilyPrograms.constants(renderable.material, Sculpt.TYPE);
            int groundRows = groundFamilies == null ? -1 : 0;
            if (groundFamilies != null) { for (float family : groundFamilies) { groundRows |= 1 << (int) family; } }
            String prefix = GpuCloudShadow.prefix(renderable, chosen)
                  + (renderable.environment != null ? "#define sceneUnlitFlag\n" : "")
                  + (renderable.material.has(Sculpt.TYPE) || waterMode != null
                        || renderable.material.has(GpuGroundCover.Wind.TYPE)
                        || renderable.material.has(GpuBiomeVegetation.Kind.TYPE)
                        || renderable.material.has(Impostor.TYPE)
                        || renderable.material.has(GpuRoads.Coats.TYPE) ? "#define vertexDataFlag\n" : "")
                  + "#define LUNAR_FAMILY " + BoardScene.Surface.LUNAR.ordinal() + ".0\n"
                  + "#define FUNGUS_FAMILY " + BoardScene.Surface.FUNGUS.ordinal() + ".0\n"
                  + "#define DESERT_FAMILY " + BoardScene.Surface.DESERT.ordinal() + ".0\n"
                  + "#define MARS_FAMILY " + BoardScene.Surface.MARS.ordinal() + ".0\n"
                  + "#define VOLCANO_FAMILY " + BoardScene.Surface.VOLCANO.ordinal() + ".0\n"
                  + "#define TROPICAL_FAMILY " + BoardScene.Surface.TROPICAL.ordinal() + ".0\n"
                  + "#define VOLCANIC_CRUST_FAMILY " + BoardSurfaceBlend.CRUST + ".0\n"
                  + "#define VOLCANIC_BANK_FAMILY " + BoardSurfaceBlend.BANK + ".0\n"
                  + "#define FOOT_METRES " + BoardSurfaceBlend.FOOT_METRES + "\n"
                  + "#define CLOSE_PIXEL " + GpuAssets.CLOSE_PIXEL + "\n"
                  // The compact ground's table rows (ground-material.glsl), one a surface family, and its rules.
                  + (chosen == sculptShader && GroundFamilies.ON ? "#define GROUND_FAMILIES " + GroundFamilies.COUNT + "\n"
                        + GroundFamilies.defines(groundKinds(groundRows, renderable), environmentLighting::has) : "")
                  + TerrainField.prefix(renderable.material)
                  + (SUBLEVEL_FLOORS ? "#define sublevelFloorFlag\n#define FLOOR_FAMILIES " + FLOORS.length + "\n" : "")
                  + GpuIceShader.prefix(renderable.material)
                  // Procedural water reads no authored colour: it spares that texture unit.
                  + (proceduralWater ? "" : "#define authoredWaterFlag\n")
                  + (renderable.material.has(GpuBiomeVegetation.Kind.TYPE) ? "#define biomeVegetationFlag\n" : "")
                  + (renderable.material.has(GpuSurfaceBlend.TYPE) ? "#define terrainBlendFlag\n" : "")
                  + (ordinaryFamily != -1 ? "#define VOLCANIC_ORDINARY_FAMILY " + ordinaryFamily + "\n" : "")
                  + (renderable.material.has(GpuMagmaShader.TYPE) ? "#define volcanicFlag\n" : "")
                  + (chosen == sculptShader && magma == null && plainSculptFinish(groundRows)
                        ? "#define plainSculptFinishFlag\n" : "")
                  + (renderable.material.has(GpuRoads.TYPE) ? "#define roadFlag\n" : "")
                  + (renderable.material.has(GpuRoads.Mask.TYPE) ? "#define roadMaskFlag\n" : "")
                  + (renderable.material.has(GpuRoads.Coats.TYPE) ? "#define roadCoatFlag\n" : "")
                  + (renderable.material.has(GpuRoads.Soil.TYPE) ? "#define roadSoilFlag\n" : "")
                  + (renderable.material.has(BridgeDeck.TYPE) ? "#define bridgeDeckFlag\n" : "")
                  + (renderable.material.has(GpuRoads.Maps.TYPE) ? "#define roadMapsFlag\n" : "")
                  + (renderable.material.has(Impostor.TYPE) && GpuTreeInstances.instanced(renderable)
                        ? "#define impostorFlag\n" : "")
                  + (dissolving ? "#define levelDissolveFlag\n#define LEVEL_DISSOLVE " + TreeLod.DISSOLVE + "\n" : "")
                  // Only sculpted ground has the biome stage; the marker still keeps the environments' programs apart.
                  + (!renderable.material.has(Sculpt.TYPE) ? "" : pruning ? GpuBiomeSurface.prefix(renderable)
                        : "#define biomeMaskFlag\n")
                  // The canopy's tint, on a board with woods (GpuEnvironmentLighting.canopy).
                  + (renderable.material.has(Sculpt.TYPE) && renderable.environment != null
                        && GpuEnvironmentLighting.of(renderable.environment) != null
                        && GpuEnvironmentLighting.of(renderable.environment).canopy ? "#define canopyFlag\n" : "");
            String fragment = chosen.fragmentShader;
            if (GpuIceShader.mode(renderable.material) != 0) {
                fragment = GpuIceShader.fragment(fragment, ice);
            }
            if (renderable.material.has(GpuTilesetTerrain.Grading.TYPE)) {
                fragment = GpuTilesetTerrain.fragment(fragment);
            }
            // Unlit tactical pages share this provider but draw after scene composition in display units.
            if (renderable.environment != null && waterMode != GpuWaterShader.Mode.DEPTH) {
                fragment = GpuSceneRadiance.fragment(fragment);
            }
            String shaderName = "GPU terrain / " + (renderable.material.has(Sculpt.TYPE) ? "sculpt"
                  : renderable.material.has(Pit.TYPE) ? "pit"
                  : renderable.material.has(GpuBackdrop.TYPE) ? "backdrop"
                  : magma != null ? flowingMagma ? "magma-flow" : "magma-solid"
                  : waterMode != null ? "water-" + waterMode : renderable.material.has(Ground.TYPE) ? "ground" : "model")
                  + (renderable.material.has(GpuSurfaceBlend.TYPE) ? " blend" : "")
                  + (ordinaryFamily != -1 ? " ordinary-" + ordinaryFamily : "")
                  + (renderable.material.has(GpuMagmaShader.TYPE) ? " volcanic" : "")
                  + (GpuIceShader.mode(renderable.material) != 0 ? " ice-" + GpuIceShader.variant(renderable.material) : "")
                  + (GpuEnvironmentLighting.cloudShadow(renderable.environment) != null ? " cloud" : "")
                  + (renderable.environment != null && renderable.environment.shadowMap != null ? " shadow" : "")
                  + (GpuTreeInstances.instanced(renderable) ? " instanced" : "")
                  + (dissolveGroup ? " dissolve" : "")
                  + GpuFamilyPrograms.name(renderable.material, Sculpt.TYPE);
            // From the colour program's stages: the prefix is also the vertex stage's, which a twin shares.
            prefix += GpuShaderSource.finishPrefix(FINISHES.size(), SCULPT_LAYERS.size(), chosen.vertexShader, fragment);
            if (depthOnly) {
                // A cutout's twin returns after its alpha test (GpuGlsl.source moves the version line above the define),
                // an instanced tree's after its dissolve too, solid parts included; another solid surface's twin has an
                // empty fragment stage.
                fragment = renderable.material.has(FloatAttribute.AlphaTest) || chosen == instancedFoliageShader
                      ? "#define depthPrepassFlag\n" + fragment : depthFragment;
                shaderName += " depth twin";
            }
            // Sculpted relief draws tessellated where the context offers it (GpuTessellation), and its twin alike.
            boolean tessellated = tessellates(renderable);
            if (tessellated) {
                shaderName += " tessellated";
                prefix += "#define tessellationFlag\n";
                if (GpuTessellation.hasContacts(renderable.meshPart.mesh.getVertexAttributes())) {
                    prefix += "#define terrainContactFlag\n";
                }
            }
            // The pre-pass draws twin by twin (renderPrepass): a twin sorts with no program. A dissolve's program sorts as
            // its program at rest, so that their parts keep their order and tie winners (GpuTreeInstances#dissolving):
            // that program is made first where missing, or this one waits while it links.
            Shader group = depthOnly ? null : dissolveGroup ? shaderGroup(getShader(resting(renderable)))
                  : familyGroup(renderable, shaders);
            DefaultShader result = new DefaultShader(renderable, chosen,
                  GpuGlsl.compile(shaderName, prefix + GpuFamilyPrograms.defines(renderable.material, Sculpt.TYPE),
                        fieldVertex(renderable.material, tessellated ? GpuTessellation.vertex(chosen.vertexShader)
                              : chosen.vertexShader), fragment)) {
                private final float[] families = GpuFamilyPrograms.constants(renderable.material, Sculpt.TYPE);
                private final int baseAliases = families == null ? 0 : GpuFamilyPrograms.baseAliases(renderable.material);
                private final boolean levelTops = families != null && GpuFamilyPrograms.isFlat(renderable.material);
                private final int normalMapsUniform = register("u_normalMaps");
                private final int iceNormalsUniform = register("u_iceNormals");
                private final int magmaTimeUniform = register("u_magmaTime");
                private final int magmaOceanUniform = register("u_magmaOcean");
                private final int magmaOceanScaleUniform = register("u_magmaOceanScale");
                private final int roadProfileUniform = register("u_roadProfile");
                private final int wetnessUniform = register("u_wetness");
                private final int viewDirectionUniform = register("u_viewDirection");
                private final int viewPositionUniform = register("u_viewPosition");
                private final int perspectiveUniform = register("u_perspective");
                private final int surfaceNoiseUniform = register("u_surfaceNoise");
                private final int groundDamageUniform = register("u_groundDamage");
                private final int groundDamageSizeUniform = register("u_groundDamageSize");
                private final int groundDamageGridUniform = register("u_groundDamageGrid");
                private final int groundScorchUniform = register("u_groundScorch");
                private final int rainScaleUniform = register("u_rainScale");
                private final int rainTimeUniform = register("u_rainTime");
                private final int rippleDetailUniform = register("u_rippleDetail");
                private final int rainDetailUniform = register("u_rainDetail");
                private final int skyUniform = register("u_rainSky");
                private final int horizonUniform = register("u_rainHorizon");
                private final int waterEffectsUniform = register("u_waterEffects");
                private final int gravityUniform = register("u_gravity");
                private final int windUniform = register("u_wind");
                private final int prevailingUniform = register("u_prevailingDirection");
                private final int waterGustUniform = register("u_waterGust");
                private final int waterWindUniform = register("u_waterWind");
                private final int waterDriftUniform = register("u_waterDrift");
                private final int waterStormUniform = register("u_waterStorm");
                private final int vegetationPhaseUniform = register("u_vegetationPhase");
                private final int levelClockUniform = register("u_levelClock");
                private final int shocksUniform = register("u_shocks");
                private final int shockCountUniform = register("u_shockCount");
                private final int mirroredUniform = register("u_mirrored");
                private final int metreUniform = register("u_worldMetre");
                private final int coverPixelsUniform = register("u_coverPixels");
                private final int coverShareUniform = register("u_coverShare");
                private final int detailScaleUniform = register("u_detailScale");
                private final int coverHexWidthUniform = register("u_coverHexWidth");
                private final int grassHeightUniform = register("u_grassHeight");
                private final int groundCoverUniform = register("u_groundCover");
                private final int groundHeightUniform = register("u_groundHeight");
                private final int groundMapUniform = register("u_groundMap");
                private final int groundLevelsUniform = register("u_groundLevels");
                private final int gridShadeUniform = register("u_gridShade");
                private final int[] waterOceanUniforms = { register("u_waterOcean0"), register("u_waterOcean1"),
                      register("u_waterOcean2") };
                private final int waterShapeUniform = register("u_waterShape");
                private final int wavePixelsUniform = register("u_wavePixels");
                private final int waveFadeUniform = register("u_waveFade");
                private final int waterExposureUniform = register("u_waterExposure");
                private final int waterNearestUniform = register("u_waterNearest");
                private final int waterExposureMapUniform = register("u_waterExposureMap");
                private final int waterWakeUniform = register("u_waterWake");
                private final int waterWakeMapUniform = register("u_waterWakeMap");
                private final int waterCutUniform = register("u_waterCut");
                private final int waterCutCountUniform = register("u_waterCutCount");
                private final int waterCutsUniform = register("u_waterCuts");
                private final int waterCutFlowsUniform = register("u_waterCutFlows");
                private final int waterCutWindsUniform = register("u_waterCutWinds");
                private final int waterOceanScaleUniform = register("u_waterOceanScale");
                private final int levelUniform = register("u_levelHeight");
                private final int sculptMetreUniform = register("u_metre");
                private final int waterLineUniform = register("u_waterLine");
                private final int biomeBoardUniform = register("u_biomeBoard");
                private final int iceBoardUniform = register("u_iceBoard");
                private final int biomeSoilUniform = register("u_biomeSoilLayer");
                private final int meadowFinishUniform = register("u_meadowFinish");
                private final int biomeSoilTileUniform = register("u_biomeSoilTile");
                private final int mudMaterialUniform = register("u_mudMaterial");
                private final int flatRockUniform = register("u_flatRock");
                private final int surfaceLayersUniform = register("u_surfaceLayers");
                // Upload before render-time texture-unit assignment, like the other shared maps.
                private final GpuAssets.FinishArrays finishArrays = program.hasUniform("u_finishSurface[0]")
                      ? assets.finishArrays(FINISHES, SCULPT_LAYERS.size()) : null;
                private int surfaceLayersUnit = -1;
                private final int tundraLayersUniform = register("u_tundraLayers");
                private final int tundraTilesUniform = register("u_tundraTiles");
                private final int fullSizeColorUniform = register("u_fullSizeColor");
                private final int fullSizeDataUniform = register("u_fullSizeData");
                // The full-size arrays (tundra carpets, ice, lava), uploaded with the program like the finish arrays.
                // Before drawing: creating these from a uniform setter would disturb the active texture bindings.
                private final GpuAssets.MaterialArrays fullSizeMaps = program.hasUniform("u_fullSizeColor")
                      || program.hasUniform("u_fullSizeData") ? assets.fullSizeMaps() : null;
                private int fullSizeColorUnit = -1, fullSizeDataUnit = -1;
                // The compact ground's table block at its binding (GroundFamilies), once a link or binary load.
                private final boolean groundTable = GroundFamilies.bindBlock(program.getHandle());
                // A height-field program's morph block at its binding (TerrainField), once a link or binary load.
                private final boolean fieldMorph = TerrainField.bindBlock(program.getHandle());
                private final int treePitMaterialUniform = register("u_treePitMaterial");
                private final int scorchedMaterialUniform = register("u_scorchedMaterial");
                private final Vector3 detailPosition = new Vector3();
                private int surfaceNoiseUnit = -1;
                private int groundDamageUnit = -1;
                private int groundCoverUnit = -1, groundHeightUnit = -1;
                private final int[] waterOceanUnits = { -1, -1, -1 };
                private int magmaOceanUnit = -1;
                private int waterShapeUnit = -1;
                private int waterExposureUnit = -1;
                private int waterWakeUnit = -1;
                private int waterCutUnit = -1;
                private int waterNearestUnit = -1;
                private long globalsPass = -1;
                private final long instances = instanceMask(renderable);
                private final int iceMode = GpuIceShader.variant(renderable.material);
                private final boolean ruby = GpuCrystalTransmission.ruby(renderable.material);
                private final int environmentFlags = GpuEnvironmentLighting.flags(renderable.environment);
                private final VertexAttributes createdLayout = renderable.meshPart.mesh.getVertexAttributes();
                private final long vertexLayout = GpuSurfaceScars.receiverLayout(createdLayout);
                private final int textureCoordinates = createdLayout.getTextureCoordinates();

                @Override
                public boolean canRender(Renderable other) {
                    // libGDX binds only the instance attributes of the renderable a shader was created for (instanceMask).
                    // Family programs (GpuFamilyPrograms) first: the provider's scan rejects them cheaply.
                    return GpuFamilyPrograms.draws(families, baseAliases, levelTops, other.material, Sculpt.TYPE)
                          && sameMaterialVariant(other.material, iceMode, linearTexture, ordinaryFamily, waterMode,
                                flowingMagma, ruby)
                          // A shadow map changes the compiled samplers without changing the environment's mask.
                          && shadowMap == (other.environment != null && other.environment.shadowMap != null)
                          && tessellates(other) == tessellated
                          && instances == instanceMask(other)
                          && (chosen == instancedFoliageShader || GpuTreeInstances.dissolves(other.material) == dissolveGroup)
                          && drawsLayout(other);
                }

                /**
                 * DefaultShader.canRender without a scar patch's marking and page UV: a receiver's program draws its
                 * patches (GpuSurfaceScars), and a program first made for a patch draws its receiver. The environment's
                 * mask leaves out its lighting's features (GpuEnvironmentLighting.flags): they are compared here. The
                 * attributes that set only uniforms (GpuOpaqueSorter.PER_DRAW: a building's paint, a model's light)
                 * are left out: one program draws a material with or without them.
                 */
                private boolean drawsLayout(Renderable other) {
                    VertexAttributes vertices = other.meshPart.mesh.getVertexAttributes();
                    long mask = (other.environment == null ? 0 : other.environment.getMask()) | other.material.getMask()
                          | IntAttribute.CullFace | DepthTestAttribute.Type;
                    return (other.bones == null || other.bones.length <= config.numBones
                          && vertices.getBoneWeights() <= config.numBoneWeights)
                          && vertices.getTextureCoordinates() == textureCoordinates
                          && ((mask ^ attributesMask) & ~(GpuSurfaceScars.Marking.TYPE | GpuOpaqueSorter.PER_DRAW)) == 0
                          && GpuSurfaceScars.receiverLayout(vertices) == vertexLayout
                          && (other.environment != null) == lighting
                          && GpuEnvironmentLighting.flags(other.environment) == environmentFlags;
                }

                @Override
                public void init(ShaderProgram program, Renderable created) {
                    // The attributes a program binds come from the mesh it was created for: add its patches' page UV.
                    Mesh layout = GpuSurfaceScars.layout(program, created.meshPart.mesh);
                    if (layout == null) {
                        GpuSurfaceScars.requireDistinct(created.meshPart.mesh.getVertexAttributes());
                        super.init(program, created);
                        return;
                    }
                    Renderable mapped = new Renderable().set(created);
                    mapped.meshPart.mesh = layout;
                    try { super.init(program, mapped); } finally { layout.dispose(); }
                }

                @Override
                public void begin(Camera camera, RenderContext context) {
                    super.begin(camera, context);
                    // Blended road layers repeatedly switch programs. Their camera, weather and light inputs
                    // stay constant for this render call; uniforms remain resident when another program binds.
                    if (globalsPass == shadingPass) { return; }
                    globalsPass = shadingPass;
                    if (groundTable) { bindGroundFamilies(); }
                    set(normalMapsUniform, normalMaps ? 1f : 0f);
                    set(iceNormalsUniform, normalMaps ? 1f : 0f);
                    set(magmaTimeUniform, magmaClock);
                    set(magmaOceanScaleUniform, lavaOcean.texture() == null ? 0f : GpuOcean.lavaScale());
                    set(roadProfileUniform, BoardRoad.JOIN_REACH, BoardRoad.WHEEL_OFFSET,
                          BoardRoad.TRACK_HALF_WIDTH, GpuRoads.WHEEL_TINT);
                    set(wetnessUniform, wetness);
                    set(viewDirectionUniform, camera.direction);
                    set(viewPositionUniform, camera.position);
                    set(perspectiveUniform, camera.projection.val[Matrix4.M33] == 0 ? 1f : 0f);
                    set(waterEffectsUniform, waterEffects && waterVisible() ? 1f : 0f);
                    set(gravityUniform, gravity);
                    set(windUniform, breeze);
                    set(prevailingUniform, wind.x, wind.y);
                    set(waterGustUniform, ocean.gust());
                    // The swell turns slowly. Wind patches and wetland ripples travel with the air above it.
                    Vector3 waterWind = ocean.wind();
                    set(waterWindUniform, waterWind == null ? wind : waterWind);
                    set(waterDriftUniform, windMotion.travel);
                    set(waterStormUniform, ocean.gain());
                    set(vegetationPhaseUniform, vegetationPhase);
                    set(levelClockUniform, clock);
                    // The live blasts' fronts: plants bend and sway, scorch spreads, as each passes (terrain-shocks.glsl).
                    set(shockCountUniform, shockCount);
                    if (shockCount > 0 && has(shocksUniform)) { program.setUniform4fv(loc(shocksUniform), shocks, 0, shockCount * 4); }
                    set(metreUniform, BoardRelief.detailMetres(1));
                    set(coverHexWidthUniform, BoardGeometry.width());
                    set(grassHeightUniform, grassHeight);
                    if (has(groundMapUniform)) {
                        // The ground map's place, on which the meadow's blades place themselves (terrain-grass.glsl).
                        float[] frame = groundCover.map().frame(), levels = groundCover.map().levels();
                        set(groundMapUniform, frame[0], frame[1], frame[2], frame[3]);
                        set(groundLevelsUniform, levels[0], levels[1]);
                    }
                    set(coverShareUniform, switches.get(BoardSwitch.MEADOW_SHARE), switches.get(BoardSwitch.CROP_SHARE));
                    set(detailScaleUniform, switches.get(BoardSwitch.DETAIL_SCALE));
                    // Scene pixels: the render resolution's target, not the window's.
                    set(coverPixelsUniform, BoardGeometry.width()
                          * Math.abs(camera.projection.val[Matrix4.M11]) * camera.viewportHeight * .5f
                          * Gdx.graphics.getBackBufferHeight() * BoardCamera.renderScale / Math.max(1f, Gdx.graphics.getHeight()));
                    set(gridShadeUniform, BoardGeometry.tuning().gridShade());
                    set(levelUniform, BoardGeometry.level());
                    // Authored scorch also shows where combat scars do not (the editor, its previews).
                    boolean damaged = combatScars && groundDamage.marks() > 0
                          && groundDamage.texture() != null;
                    set(groundDamageSizeUniform, damaged ? groundDamage.width() : 0, damaged ? groundDamage.height() : 0);
                    set(groundDamageGridUniform, groundDamage.tileWorldSize(), (float) groundDamage.tileColumns(), (float) groundDamage.tileRows());
                    boolean scorched = groundDamage.scorchShown() && groundDamage.texture() != null;
                    set(groundScorchUniform, scorched ? 1f : 0f, scorched ? groundDamage.scorchHeat() : 0f);
                    set(sculptMetreUniform, BoardRelief.metres(1));
                    set(waterLineUniform, BoardGeometry.hexScale());
                    set(waterExposureMapUniform, waterExposure.mapping[0], waterExposure.mapping[1],
                          waterExposure.mapping[2], waterExposure.mapping[3]);
                    set(waterWakeMapUniform, waterWake.mapping[0], waterWake.mapping[1], waterWake.mapping[2],
                          waterWake.mapping[3]);
                    // Tile i is wader i's: the flow past it is the waders' own.
                    set(waterCutCountUniform, waterCut.count);
                    if (waterCut.count > 0 && has(waterCutsUniform)) {
                        program.setUniform4fv(loc(waterCutsUniform), waterCut.tiles, 0, waterCut.count * 4);
                        program.setUniform4fv(loc(waterCutFlowsUniform), waders.flows, 0, waterCut.count * 4);
                        program.setUniform4fv(loc(waterCutWindsUniform), waterCut.winds, 0, waterCut.count * 4);
                    }
                    set(wavePixelsUniform, BoardGeometry.width() * Math.abs(camera.projection.val[Matrix4.M11])
                          * Gdx.graphics.getBackBufferHeight() * BoardCamera.renderScale * .5f);
                    float waveStart = Math.max(8, TerrainLod.tuning().threshold(2) * 1.1f);
                    set(waveFadeUniform, waveStart, Math.max(50, waveStart + 1));
                    if (has(biomeBoardUniform) || has(iceBoardUniform)) {
                        set(biomeBoardUniform, (float) biomes.width(), (float) biomes.height());
                        set(iceBoardUniform, (float) biomes.iceWidth(), (float) biomes.iceHeight());
                    }
                    if (has(biomeSoilUniform)) {
                        set(biomeSoilUniform, 2f * SCULPT_LAYERS.indexOf("biome-soil"));
                        set(biomeSoilTileUniform, assets.sculptTile("biome-soil") * .45f);
                    }
                    if (has(meadowFinishUniform)) {
                        float tile = assets.sculptTile("grassland-ground");
                        set(meadowFinishUniform, SCULPT_LAYERS.indexOf("grassland-ground"), tile,
                              tile * BoardRelief.metres(1));
                    }
                    if (has(mudMaterialUniform)) {
                        set(mudMaterialUniform, 2f * SCULPT_LAYERS.indexOf("biome-mud"),
                              assets.sculptTile("biome-mud"));
                    }
                    if (has(flatRockUniform)) {
                        set(flatRockUniform, 2f * SCULPT_LAYERS.indexOf("temperate-cliff"),
                              2f * SCULPT_LAYERS.indexOf("rock-ground"),
                              assets.sculptTile("rock-ground"));
                    }
                    if (finishArrays != null) {
                        float[] surface = finishArrays.surface(), tint = finishArrays.tint(), glow = finishArrays.glow();
                        program.setUniform4fv("u_finishSurface[0]", surface, 0, surface.length);
                        if (program.hasUniform("u_finishEmission[0]")) {
                            program.setUniform4fv("u_finishEmission[0]", tint, 0, tint.length);
                        }
                        if (program.hasUniform("u_finishGlow[0]")) { program.setUniform3fv("u_finishGlow[0]", glow, 0, glow.length); }
                        float[] relief = finishArrays.relief();
                        if (relief.length > 0 && program.hasUniform("u_finishRelief[0]")) {
                            program.setUniform2fv("u_finishRelief[0]", relief, 0, relief.length);
                        }
                    }
                    if (SUBLEVEL_FLOORS && program.hasUniform("u_floorMaterials[0]")) {
                        float[] floors = new float[2 * FLOORS.length];
                        for (int family = 0; family < FLOORS.length; family++) {
                            String floor = FLOORS[family];
                            floors[2 * family] = floor == null ? -1 : 2f * SCULPT_LAYERS.indexOf(floor);
                            floors[2 * family + 1] = floor == null ? 0 : assets.sculptTile(floor);
                        }
                        program.setUniform2fv("u_floorMaterials[0]", floors, 0, floors.length);
                    }
                    if (program.hasUniform("u_roadRelief[0]")) {
                        float[] relief = assets.roadRelief();
                        program.setUniform4fv("u_roadRelief[0]", relief, 0, relief.length);
                    }
                    if (has(tundraLayersUniform)) {
                        set(tundraLayersUniform, (float) SCULPT_LAYERS.indexOf("tundra-ground") * 2,
                              (float) SCULPT_LAYERS.indexOf("tundra-mat") * 2,
                              (float) SCULPT_LAYERS.indexOf("tundra-crust") * 2,
                              (float) SCULPT_LAYERS.indexOf("tundra-ground-variant") * 2);
                        set(tundraTilesUniform, assets.sculptTile("tundra-ground"), assets.sculptTile("tundra-mat"),
                              assets.sculptTile("tundra-crust"), assets.sculptTile("tundra-ground-variant"));
                    }
                    if (has(treePitMaterialUniform)) {
                        set(treePitMaterialUniform, 2f * SCULPT_LAYERS.indexOf("concrete-mulch"),
                              assets.sculptTile("concrete-mulch"));
                    }
                    if (has(scorchedMaterialUniform)) {
                        set(scorchedMaterialUniform, 2f * SCULPT_LAYERS.indexOf("ground-scorch"),
                              assets.sculptTile("ground-scorch"));
                    }
                    // BaseShader skips uniforms absent from a program. All lit surfaces share the same rain clock.
                    set(rainScaleUniform, 1f / BoardGeometry.width());
                    set(rainTimeUniform, clock);
                    Color sky = atmosphere == null ? GpuColor.linear(Color.GRAY) : atmosphere.sky();
                    Color horizon = atmosphere == null ? GpuColor.linear(Color.LIGHT_GRAY) : atmosphere.horizon();
                    set(skyUniform, sky.r, sky.g, sky.b);
                    set(horizonUniform, horizon.r, horizon.g, horizon.b);
                    if (has(waterOceanScaleUniform)) {
                        // Without the wave simulation the water keeps its static ripples alone.
                        if (ocean.texture() == null) { set(waterOceanScaleUniform, 0f, 0f, 0f); }
                        else { set(waterOceanScaleUniform, GpuOcean.scale(0), GpuOcean.scale(1), GpuOcean.scale(2)); }
                    }
                    // Orthographic projected size is shared by every part in this pass.
                    if (camera.projection.val[Matrix4.M33] != 0) { setDetailUniforms(); }
                }

                @Override
                protected void bindMaterial(Attributes attributes) {
                    super.bindMaterial(attributes);
                    GpuUnitShader.bindSceneBlending(context, attributes);
                    // A scar patch (opaque, like its receiver) covers the receiver where its image does: elsewhere it
                    // ends with alpha 0 (scar-material.glsl), which this blending leaves unseen. It writes no depth.
                    if (attributes.has(GpuSurfaceScars.Marking.TYPE)) {
                        context.setBlending(true, GL20.GL_SRC_ALPHA, GL20.GL_ONE_MINUS_SRC_ALPHA, GL20.GL_ONE,
                              GL20.GL_ONE_MINUS_SRC_ALPHA);
                        context.setDepthMask(false);
                    }
                    // A draw the depth pre-pass drew keeps that depth: it shades only where its own depth won, writing none.
                    // A tree impostor writes its own, a hair nearer than its twin's (terrain-foliage.frag), so the frame
                    // ends with the depths it has without the pre-pass.
                    if (prepassed && twin(this, attributes) != null) {
                        context.setDepthTest(prepassDepthFunction);
                        context.setDepthMask(impostor(attributes));
                    }
                }

                @Override
                public void render(Renderable part, Attributes attributes) {
                    if (fieldMorph) { fieldMorphs.bind(part.material); }
                    // Chunk/material textures can evict these shared textures from the binder's LRU slots.
                    // Touch them for each draw so their sampler uniforms never point at another chunk's field.
                    // BaseShader.set skips uniforms absent from this shader; resident textures are reused.
                    if (finishArrays != null) {
                        surfaceLayersUnit = bindShared(surfaceLayersUniform, finishArrays.maps(), surfaceLayersUnit);
                    }
                    surfaceNoiseUnit = bindShared(surfaceNoiseUniform, surfaceNoise, surfaceNoiseUnit);
                    if (fullSizeMaps != null) {
                        fullSizeColorUnit = bindShared(fullSizeColorUniform, fullSizeMaps.color(), fullSizeColorUnit);
                        fullSizeDataUnit = bindShared(fullSizeDataUniform, fullSizeMaps.data(), fullSizeDataUnit);
                    }
                    if (has(groundDamageUniform)) {
                        groundDamageUnit = bindShared(groundDamageUniform, groundDamage.binding(), groundDamageUnit);
                    }
                    if (has(groundCoverUniform)) {
                        groundCoverUnit = bindShared(groundCoverUniform, groundCover.map().cover(), groundCoverUnit);
                        groundHeightUnit = bindShared(groundHeightUniform, groundCover.map().height(), groundHeightUnit);
                    }
                    for (int cascade = 0; cascade < waterOceanUniforms.length; cascade++) {
                        Texture waves = ocean.waves(cascade);
                        waterOceanUnits[cascade] = bindShared(waterOceanUniforms[cascade],
                              waves == null ? rainNoise : waves, waterOceanUnits[cascade]);
                    }
                    if (has(waterShapeUniform)) {
                        Texture shape = ocean.displacement();
                        waterShapeUnit = bindShared(waterShapeUniform, shape == null ? rainNoise : shape, waterShapeUnit);
                    }
                    if (has(waterExposureUniform)) {
                        waterExposureUnit = bindShared(waterExposureUniform, waterExposure.texture(), waterExposureUnit);
                    }
                    if (has(waterWakeUniform)) {
                        waterWakeUnit = bindShared(waterWakeUniform, waterWake.texture(), waterWakeUnit);
                    }
                    if (has(waterCutUniform)) {
                        waterCutUnit = bindShared(waterCutUniform, waterCut.texture(), waterCutUnit);
                    }
                    if (has(waterNearestUniform) && waterDepth.texture() != null) {
                        waterNearestUnit = bindShared(waterNearestUniform, waterDepth.texture(), waterNearestUnit);
                    }
                    if (has(magmaOceanUniform)) {
                        Texture waves = lavaOcean.texture();
                        magmaOceanUnit = bindShared(magmaOceanUniform, waves == null ? rainNoise : waves, magmaOceanUnit);
                    }
                    if (camera.projection.val[Matrix4.M33] == 0) {
                        detailPosition.set(part.meshPart.center).mul(part.worldTransform);
                        setDetailUniforms();
                    }
                    // A mirror image drawn as it is (not instanced) reverses its winding: its visible faces are back faces.
                    if (has(mirroredUniform)) { set(mirroredUniform, part.worldTransform.det3x3() < 0 ? 1f : 0f); }
                    if (tessellated) { GpuTessellation.render(part, () -> super.render(part, attributes)); }
                    else { super.render(part, attributes); }
                }

                @Override
                public void init() {
                    super.init();
                    if (group != null) { shaderGroups.put(this, group); }
                }

                @Override
                public void dispose() {
                    shaderGroups.remove(this);
                    // A replaced colour program (a key) or twin (a value) leaves its pairs: their draws draw as before
                    // until the warm-up pairs the replacements, behind the loading stage (prepareTerrainMaterials).
                    if (prepassTwins.remove(this) != null | prepassTwins.values().removeIf(twin -> twin == this)) {
                        terrainMaterialsReady = false;
                    }
                    super.dispose();
                }

                private int bindShared(int uniform, GLTexture texture, int previousUnit) {
                    if (!has(uniform)) { return previousUnit; }
                    int unit = context.textureBinder.bind(texture);
                    // The binder must see every use even when resident; only the redundant sampler upload is skipped.
                    if (unit != previousUnit) { set(uniform, unit); }
                    return unit;
                }

                private void setDetailUniforms() {
                    ShadingDetail detail = detailAt(camera, detailPosition);
                    set(rippleDetailUniform, detail.ripple());
                    set(rainDetailUniform, detail.rain());
                }
            };
            if (modelColors) {
                GpuUnitShader.registerMaterialColors(result, renderable.environment != null || linearTexture);
            }
            GpuCloudShadow.register(result);
            GpuBackdrop.register(result);
            GpuEnvironmentLighting.register(result);
            if (renderable.environment != null) {
                var lighting = renderable.environment.get(GpuEnvironmentLighting.class, GpuEnvironmentLighting.TYPE);
                // Texture uploads must finish before local setters begin assigning the draw's sampler bindings.
                if (lighting != null) { lighting.texture(); }
            }
            GpuLavaLighting.register(result, lavaLighting);
            GpuTreeInstances.registerPiece(result);
            GpuAmbientOcclusion.register(result);
            if (tessellated) {
                GpuTessellation.tessellated(result.program);
                GpuTessellation.register(result);
            }
            GpuModelMaterial.register(result);
            GpuModelLight.register(result, () -> clock);
            GpuSurfaceScars.register(result);
            GpuLiquidShader.register(result);
            GpuMagmaShader.register(result, rainNoise);
            GpuIceShader.register(result, assets);
            GpuWaterShader.register(result);
            for (boolean glow : new boolean[] { false, true }) {
                result.register(glow ? "u_biomeGlow" : "u_biomeFinish", new BaseShader.LocalSetter() {
                    @Override
                    public void set(BaseShader target, int id, Renderable renderable, Attributes attributes) {
                        var kind = attributes.get(GpuBiomeVegetation.Kind.class, GpuBiomeVegetation.Kind.TYPE);
                        if (kind == null) { return; }
                        float[] values = glow ? kind.glow : kind.surface;
                        target.set(id, values[0], values[1], values[2]);
                    }
                });
            }
            result.register("u_biomeLod", new BaseShader.LocalSetter() {
                @Override
                public void set(BaseShader target, int id, Renderable renderable, Attributes attributes) {
                    var kind = attributes.get(GpuBiomeVegetation.Kind.class, GpuBiomeVegetation.Kind.TYPE);
                    if (kind != null) { target.set(id, kind.value); }
                }
            });
            result.register("u_groundResponse", new BaseShader.LocalSetter() {
                @Override
                public void set(BaseShader target, int id, Renderable renderable, Attributes attributes) {
                    Ground ground = attributes.get(Ground.class, Ground.TYPE);
                    if (ground != null) { target.set(id, ground.value); }
                }
            });
            if (result.program.hasUniform("u_bankMaterials")) {
                // Fine, wave-washed sand takes over from the inland SAND ripples toward the water.
                float[] soil = bankMaterials("temperate-bank", "dirt-debris");
                float sandLayer = SCULPT_LAYERS.indexOf(BEACH_MATERIAL), sandTile = assets.sculptTile(BEACH_MATERIAL);
                result.register("u_beachMaterial", new BaseShader.LocalSetter() {
                    @Override
                    public void set(BaseShader target, int id, Renderable renderable, Attributes attributes) {
                        target.set(id, sandLayer, sandTile, groundResponse(BoardScene.Surface.SAND));
                    }
                });
                result.register("u_bankMaterials", new BaseShader.LocalSetter() {
                    @Override
                    public void set(BaseShader target, int id, Renderable renderable, Attributes attributes) {
                        target.set(id, soil[0], soil[1], soil[2], soil[3]);
                    }
                });
                // Both wet and dry ground use the same edges at a river mouth.
                result.register("u_beachField", new BaseShader.LocalSetter() {
                    @Override
                    public void set(BaseShader target, int id, Renderable renderable, Attributes attributes) {
                        Ground ground = attributes.get(Ground.class, Ground.TYPE);
                        var field = ground == null ? null : ground.field;
                        target.set(id, field == null ? rainNoise : field.texture);
                    }
                });
                result.register("u_beachMap", new BaseShader.LocalSetter() {
                    @Override
                    public void set(BaseShader target, int id, Renderable renderable, Attributes attributes) {
                        Ground ground = attributes.get(Ground.class, Ground.TYPE);
                        var field = ground == null ? null : ground.field;
                        if (field == null) { target.set(id, 0f, 0f, 0f, 0f); }
                        else { target.set(id, field.scaleX, field.scaleY, field.offsetX, field.offsetY); }
                    }
                });
                result.register("u_beachShoreCount", new BaseShader.LocalSetter() {
                    @Override
                    public void set(BaseShader target, int id, Renderable renderable, Attributes attributes) {
                        Ground ground = attributes.get(Ground.class, Ground.TYPE);
                        float[] shore = ground == null ? null : ground.beach;
                        target.set(id, shore == null ? 0f : shore.length / 4);
                        if (shore != null) {
                            target.program.setUniform4fv("u_beachShore[0]", shore, 0, shore.length);
                        }
                    }
                });
            }
            result.register("u_roadFinish", new BaseShader.LocalSetter() {
                @Override
                public void set(BaseShader target, int id, Renderable renderable, Attributes attributes) {
                    GpuRoads.Maps maps = attributes.get(GpuRoads.Maps.class, GpuRoads.Maps.TYPE);
                    if (maps != null) { target.set(id, (float) maps.material); }
                }
            });
            result.register("u_roadSurface", new BaseShader.LocalSetter() {
                @Override
                public void set(BaseShader target, int id, Renderable renderable, Attributes attributes) {
                    GpuRoads.Maps maps = attributes.get(GpuRoads.Maps.class, GpuRoads.Maps.TYPE);
                    if (maps != null) { target.set(id, maps.textureDescription); }
                }
            });
            for (boolean roads : new boolean[] { true, false }) {
                for (boolean color : new boolean[] { true, false }) {
                    String uniform = (roads ? "u_road" : "u_sculpt") + (color ? "Colors" : "Data");
                    result.register(uniform, new BaseShader.LocalSetter() {
                        @Override
                        public void set(BaseShader target, int id, Renderable renderable, Attributes attributes) {
                            GpuRoads.Coats coats = attributes.get(GpuRoads.Coats.class, GpuRoads.Coats.TYPE);
                            if (coats != null) {
                                var maps = roads ? coats.roads : coats.sculpt;
                                target.set(id, color ? maps.color() : maps.data());
                            }
                        }
                    });
                }
            }
            result.register("u_roadMask", new BaseShader.LocalSetter() {
                @Override
                public void set(BaseShader target, int id, Renderable renderable, Attributes attributes) {
                    var mask = attributes.get(TextureAttribute.class, GpuRoads.Mask.TYPE);
                    // The coat's texture names the board's mask array, which its layers lie in.
                    if (mask != null) { target.set(id, GpuRoadMaskAtlas.array(mask.textureDescription.texture)); }
                }
            });
            result.register("u_bridgeDeckCoverage", new BaseShader.LocalSetter() {
                @Override
                public void set(BaseShader target, int id, Renderable renderable, Attributes attributes) {
                    FloatAttribute deck = attributes.get(FloatAttribute.class, BridgeDeck.TYPE);
                    target.set(id, deck == null ? 1 : deck.value);
                }
            });
            result.register("u_roadTransition", new BaseShader.LocalSetter() {
                @Override
                public void set(BaseShader target, int id, Renderable renderable, Attributes attributes) {
                    FloatAttribute road = attributes.get(FloatAttribute.class, GpuRoads.TYPE);
                    target.set(id, road == null ? 0 : road.value);
                }
            });
            result.register("u_sculptLayers", new BaseShader.LocalSetter() {
                @Override
                public void set(BaseShader target, int id, Renderable renderable, Attributes attributes) {
                    SculptLayers maps = attributes.get(SculptLayers.class, SculptLayers.TYPE);
                    if (maps != null) { target.set(id, maps.layers[0], maps.layers[1], maps.layers[2], maps.layers[3]); }
                }
            });
            result.register("u_foliage", new BaseShader.LocalSetter() {
                @Override
                public void set(BaseShader target, int id, Renderable renderable, Attributes attributes) {
                    Foliage foliage = attributes.get(Foliage.class, Foliage.TYPE);
                    if (foliage != null) { target.set(id, foliage.value); }
                }
            });
            result.register("u_instanceTint", new BaseShader.LocalSetter() {
                @Override
                public void set(BaseShader target, int id, Renderable renderable, Attributes attributes) {
                    Foliage foliage = attributes.get(Foliage.class, Foliage.TYPE);
                    target.set(id, foliage == null ? 0 : foliage.tint);
                }
            });
            result.register("u_foliageProxy", new BaseShader.LocalSetter() {
                @Override
                public void set(BaseShader target, int id, Renderable renderable, Attributes attributes) {
                    String role = renderable.material.id;
                    target.set(id, "canopy-cutout".equals(role) || "canopy-snow-cutout".equals(role) ? 1f : 0f);
                }
            });
            result.register("u_sculptTiles", new BaseShader.LocalSetter() {
                @Override
                public void set(BaseShader target, int id, Renderable renderable, Attributes attributes) {
                    SculptTiles tiles = attributes.get(SculptTiles.class, SculptTiles.TYPE);
                    if (tiles != null) { target.set(id, tiles.metres[0], tiles.metres[1], tiles.metres[2], tiles.metres[3]); }
                }
            });
            result.register("u_sculptFamily", new BaseShader.LocalSetter() {
                @Override
                public void set(BaseShader target, int id, Renderable renderable, Attributes attributes) {
                    Sculpt sculpt = attributes.get(Sculpt.class, Sculpt.TYPE);
                    if (sculpt != null) { target.set(id, sculpt.value); }
                }
            });
            result.register("u_coverFamilies", new BaseShader.LocalSetter() {
                @Override
                public void set(BaseShader target, int id, Renderable renderable, Attributes attributes) {
                    GpuSurfaceBlend blend = attributes.get(GpuSurfaceBlend.class, GpuSurfaceBlend.TYPE);
                    if (blend != null) {
                        target.set(id, blend.families[0], blend.families[1], blend.families[2], blend.families[3]);
                    }
                }
            });
            result.register("u_coverResponses", new BaseShader.LocalSetter() {
                @Override
                public void set(BaseShader target, int id, Renderable renderable, Attributes attributes) {
                    GpuSurfaceBlend blend = attributes.get(GpuSurfaceBlend.class, GpuSurfaceBlend.TYPE);
                    if (blend != null) { target.set(id, blend.responses[0], blend.responses[1], blend.responses[2], blend.responses[3]); }
                }
            });
            for (boolean color : new boolean[] { true, false }) {
                result.register(color ? "u_terrainLayers" : "u_terrainData", new BaseShader.LocalSetter() {
                    @Override
                    public void set(BaseShader target, int id, Renderable renderable, Attributes attributes) {
                        SculptLayers layers = attributes.get(SculptLayers.class, SculptLayers.TYPE);
                        if (layers != null) { target.set(id, color ? layers.texture.color() : layers.texture.data()); }
                    }
                });
            }
            for (int family = 0; family < 4; family++) {
                int index = family;
                for (boolean layers : new boolean[] { false, true }) {
                    result.register((layers ? "u_coverLayers" : "u_coverTiles") + family, new BaseShader.LocalSetter() {
                        @Override
                        public void set(BaseShader target, int id, Renderable renderable, Attributes attributes) {
                            GpuSurfaceBlend blend = attributes.get(GpuSurfaceBlend.class, GpuSurfaceBlend.TYPE);
                            if (blend != null) {
                                float[] values = (layers ? blend.layers : blend.tiles)[index];
                                target.set(id, values[0], values[1], values[2], values[3]);
                            }
                        }
                    });
                }
            }
            return result;
        }
    }

    /** The colour batch; the depth pre-pass draws the renderables it gathered before they flush (renderPrepass). */
    private static final class GatheringBatch extends ModelBatch {
        GatheringBatch(ShaderProvider shaders, RenderableSorter sorter) { super(shaders, sorter); }

        /** This flush's renderables in submission order, until end() flushes them. */
        Array<Renderable> gathered() { return renderables; }

        /** Moves this flush's renderables into {@code into}, to be submitted again: end() then draws none of them. */
        void take(Array<Renderable> into) {
            into.clear();
            into.addAll(renderables);
            renderables.clear();
        }
    }

    private final ModelBatch depthBatch = new ModelBatch(GpuShaderManager.provider("Shadows", () ->
          fieldDepth(GpuTreeInstances.depthProvider(new DepthShader.Config(null, GpuShaderSource.replaceOnce(
                GpuShaderSource.read("shadow-depth.frag"), "// SHADOW_MAP_PASS", "#define SHADOW_PASS\n//",
                "shadow depth")), this::registerTables))),
          terrainBatch);
    private final Map<ModelInstance, Integer> flagRevisions = new java.util.IdentityHashMap<>();
    /** Bumped when installed chunks change, the ground under the flags' grids (GpuFlag.ground). */
    private int flagScene;
    private int flagFrame;
    /** The view last drawn: cloth outside it holds its pose. Null until one draws, or for a view-less render. */
    private Camera flagView;
    /** The sun's shadow map and its caches; the terrain's depth pass and the units cast into it. */
    private final GpuTerrainShadows shadowMap = new GpuTerrainShadows(new GpuTerrainShadows.Casters() {
        @Override
        public void terrain(Camera light, List<ModelInstance> units) {
            renderDepth(light, units, depthBatch, true, false);
            if (TerrainField.ON) {
                // The field's chunks drawn: the shape each now casts (fieldWeights compares the view's with it).
                for (Chunk chunk : chunks) {
                    if (chunk != null && chunk.lod != null && light.frustum.boundsInFrustum(chunk.bounds)) {
                        chunk.shadowShape = chunk.lod.ordinal() + 1 - chunk.fieldWeight;
                    }
                }
            }
        }

        @Override
        public void units(Camera light, List<ModelInstance> units) {
            depthBatch.begin(light);
            try { renderDepthUnits(light, units, depthBatch); }
            finally { depthBatch.end(); }
        }

        @Override
        public BoundingBox bounds(ModelInstance unit) {
            if (unit != fallCaster) { return unitBounds(unit); }
            float reach = BoardGeometry.width();
            BoundingBox bounds = destruction.bounds(new BoundingBox());
            return bounds.set(bounds.min.sub(reach, reach, reach), bounds.max.add(reach, reach, 0));
        }

        @Override
        public int revision(ModelInstance unit) {
            return unit == fallCaster ? destruction.shadowRevision() : flagRevisions.getOrDefault(unit, 0);
        }
    });

    void shadersChanged() { refreshShadows(); }

    /** The local lights' texture and the falls in it, for a shadow program: falling pieces cast where they are. */
    private void registerTables(DepthShader shader) {
        GpuLavaLighting.register(shader, lavaLighting);
        // Standing trees sway in a blast's wind in the depth passes too (terrain-shocks.glsl).
        shader.register("u_shockCount", new BaseShader.GlobalSetter() {
            @Override
            public void set(BaseShader target, int id, Renderable renderable, Attributes attributes) {
                target.set(id, shockCount);
            }
        });
        shader.register("u_shocks", new BaseShader.GlobalSetter() {
            @Override
            public void set(BaseShader target, int id, Renderable renderable, Attributes attributes) {
                if (shockCount > 0 && target.has(id)) { target.program.setUniform4fv(target.loc(id), shocks, 0, shockCount * 4); }
            }
        });
    }

    /** What selects a sculpt material's generic program besides its families; the family marker is left out. */
    private static Object familyVariant(Material material) {
        return List.of(material.getMask() & ~GpuFamilyPrograms.Constants.TYPE, GpuIceShader.variant(material),
              linearDiffuse(material), GpuSurfaceBlend.ordinaryFamily(material), GpuTessellation.curved(material));
    }

    /**
     * Draw order decides depth-tie winners. A family program sorts as the generic program that draws its material
     * unmarked, so swapping it in changes no pixel (GpuOpaqueSorter): that program's group, from the provider's programs.
     * Null for a generic program.
     */
    private Shader familyGroup(Renderable renderable, Iterable<Shader> programs) {
        if (!renderable.material.has(GpuFamilyPrograms.Constants.TYPE)) { return null; }
        Renderable generic = new Renderable().set(renderable);
        generic.material = new Material(renderable.material);
        generic.material.remove(GpuFamilyPrograms.Constants.TYPE);
        for (Shader program : programs) {
            if (program.canRender(generic)) { return shaderGroup(program); }
        }
        return null;
    }

    /** A dissolve group's draw as its parts draw at rest (GpuTreeInstances#dissolving). */
    private static Renderable resting(Renderable renderable) {
        Renderable resting = new Renderable().set(renderable);
        resting.material = GpuTreeInstances.dissolving(renderable.material, false);
        return resting;
    }

    /** The shader whose draws a shader's draws sort among: its generic program for a family program. */
    private Shader shaderGroup(Shader shader) {
        Shader program = GpuShaderProvider.unwrap(shader);
        return shaderGroups.getOrDefault(program, program);
    }

    /**
     * The depth twin a draw of this colour program takes part in the pre-pass with, or null: it draws as before. The
     * pre-pass and the colour pass both ask, so a draw takes part in both or in neither.
     */
    private Shader twin(Shader colour, Attributes material) {
        Prepass category = prepass(material);
        return prepasses(category) && (category != Prepass.OBJECTS || !objectsFar)
              && (category != Prepass.RELIEF || environmentLighting.ambientOcclusion != null || reliefFar)
              ? prepassTwins.get(shaderGroup(colour)) : null;
    }

    /**
     * Whether the depth pre-pass draws a category: those of depthPrepass, and all relief while ambient occlusion reads
     * the pre-pass depth (GpuAmbientOcclusion in the environment's lighting, so its switch prepares the twins as a
     * lighting change) or the relief pre-pass switch saves shading the relief's hidden faces (part of the lighting's
     * program key, so its twins are prepared behind the loading stage too).
     */
    private boolean prepasses(Prepass category) {
        return category != null && (depthPrepass.contains(category)
              || (category == Prepass.RELIEF || category == Prepass.CLIFFS)
                    && (environmentLighting.ambientOcclusion != null || environmentLighting.has(BoardSwitch.RELIEF_PREPASS)));
    }

    /**
     * The pre-pass category of an opaque, depth-writing draw whose twin repeats its coverage exactly; null for any other
     * draw. Blended, decal, scar, tileset, water, liquid, vegetation and road-mask draws, alpha-tested ground and
     * objects, and objects other than building shells stay out.
     */
    private static Prepass prepass(Attributes material) {
        var blend = material.get(BlendingAttribute.class, BlendingAttribute.Type);
        if (blend != null && blend.blended || material.has(DepthTestAttribute.Type)
              || material.has(GpuSurfaceScars.Marking.TYPE)
              || material.has(GpuTilesetTerrain.Grading.TYPE)) { return null; }
        // terrain-foliage.frag discards by the alpha test, and an instanced tree by its dissolve, which their twins
        // repeat. Plants are GLB models too (GpuModelMaterial), so they are told apart first.
        if (material.has(Foliage.TYPE)) { return material.has(Impostor.TYPE) ? Prepass.IMPOSTORS : Prepass.FOLIAGE; }
        // model.frag discards only under an alpha test or while a level dissolves (GpuTreeInstances#dissolving): an opaque
        // shell's empty twin repeats its coverage otherwise. Other objects select the same programs, so the flag decides
        // each draw (GpuModelMaterial.occluder).
        var surface = material.get(GpuModelMaterial.class, GpuModelMaterial.TYPE);
        if (surface != null) {
            return surface.occluder && !material.has(FloatAttribute.AlphaTest) && !GpuTreeInstances.dissolves(material)
                  ? Prepass.OBJECTS : null;
        }
        // The relief's fragment stages never discard; these materials' stages do, or are not relief.
        if (blend != null || material.has(FloatAttribute.AlphaTest) || material.has(GpuWaterShader.TYPE)
              || material.has(GpuLiquidShader.Frame.TYPE) || material.has(GpuGroundCover.Wind.TYPE)
              || material.has(GpuBiomeVegetation.Kind.TYPE) || material.has(GpuRoads.Mask.TYPE)) { return null; }
        Ground ground = material.get(Ground.class, Ground.TYPE);
        if (ground != null && ground.cliffs) { return Prepass.CLIFFS; }
        return ground != null || material.has(Sculpt.TYPE) || material.has(Pit.TYPE)
              || material.has(GpuMagmaShader.TYPE) ? Prepass.RELIEF : null;
    }

    /** Relief that a cliff chunk measures and marks (Ground.cliffs): all but the pits' and bare magma's. */
    static boolean cliffRelief(Attributes material) {
        return prepass(material) == Prepass.RELIEF && material.has(Ground.TYPE);
    }

    /** Every terrain vertex stage: a depth twin and its colour program place each vertex identically. */
    private static String invariantPosition(String vertex) {
        return GpuShaderSource.replaceOnce(vertex, "void main() {", "invariant gl_Position;\nvoid main() {",
              "depth pre-pass");
    }

    /** A cutout's vertex stage: the outputs its alpha test reads are invariant too (foliage-coverage.glsl). */
    private static String coverageVertex(String vertex) {
        return GpuShaderSource.replaceOnce(vertex, "void main() {",
              GpuShaderSource.read("foliage-coverage.glsl") + "\nvoid main() {", "depth pre-pass");
    }

    /** Native checks follow the family programs a view requested. */
    GpuFamilyPrograms familyPrograms() { return familyPrograms; }

    /**
     * Redraw the shadow map at the next pass, as terrain, light and shader changes do. The camera's level changes do
     * not: the map's trees and scatter take their levels from its texel (renderDepth), and a building's or the scatter's
     * visibility change waits, with the previous silhouette, for the camera movement that changed it to refit the shadow.
     */
    void refreshShadows() { shadowMap.invalidate(); }

    /** The terrain's shadow casters changed within {@code region} alone: the map is redrawn there (GpuTerrainShadows). */
    void refreshShadows(BoundingBox region) { shadowMap.invalidate(region); }

    record ShadingDetail(float ripple, float rain) { }

    static ShadingDetail detail(Camera camera, Renderable part) {
        return detailAt(camera, part == null ? Vector3.Zero : new Vector3(part.meshPart.center).mul(part.worldTransform));
    }

    private static ShadingDetail detailAt(Camera camera, Vector3 position) {
        float pixels = BoardGeometry.width() * BoardCamera.pixelsPerUnit(camera, position);
        return new ShadingDetail(MathUtils.clamp((pixels * Math.abs(camera.direction.z) - 28) / 60, 0, 1),
              MathUtils.clamp((pixels - 12) / 28, 0, 1));
    }
    /** The tree models and the stands' lists (GpuTreeInstances#list). */
    private final GpuTreeInstances trees;
    /**
     * Every instanced draw: building parts, placed objects, trees, fades, outlines and falling pieces, in every pass
     * (GpuIndirectInstances).
     */
    private final GpuIndirectInstances indirect;
    private final Environment environment = new Environment();
    private final GpuEnvironmentLighting environmentLighting = new GpuEnvironmentLighting();
    private final GpuCrystalTransmission crystalTransmission = new GpuCrystalTransmission();
    private final GpuLavaLighting lavaLighting;
    /** Kit structures falling where they stood, drawn instanced in every pass (GpuDestruction). */
    private final GpuDestruction destruction;
    /** What the playback brings down: its cuts, takes and pieces, between the chunks here and {@link #destruction}. */
    private final TerrainFalls falls;
    /** The live nuclear blasts' shock fronts (terrain-shocks.glsl), four floats each, and how many there are. */
    private final float[] shocks = new float[GpuArtilleryBlast.MAX_SHOCKS * 4];
    private int shockCount;
    private final List<Chunk> chunks = new ArrayList<>();
    // At most four in-flight chunks (two for the camera) and eight replaced chunks. Half the cores, at most eight,
    // build terrain: each chunk spreads its hexes across the pool, while the other half keeps rendering, input and
    // garbage collection responsive. All GL ownership stays on the render thread.
    static final int DEFAULT_WORKERS = Math.max(1, Math.min(8, Runtime.getRuntime().availableProcessors() / 2));
    /** Sections built at once, so also the most task lines the loading screen shows. */
    static final int BUILD_JOBS = 4;
    /**
     * Camera refinements in flight: the next chunk prepares on the workers while this one's render-thread stages run.
     * Its hexes already spread across the pool, so a third or fourth only shared the busy workers, delayed the first
     * installs and lengthened frames.
     */
    static final int REFINE_JOBS = 2;
    private final ExecutorService detailWorker = TerrainSettings.workers(DEFAULT_WORKERS);
    private final Map<Integer, Chunk> detailCache = new LinkedHashMap<>();
    /**
     * Each chunk's far level (TerrainLod#FAR) once built, while another level is installed: kept for the board's life,
     * outside the replaced-chunk cache's eight, so a zoom out to the whole board takes it at once (installCached)
     * instead of building every chunk again, two at a time. A rebuild retires those of the chunks it rebuilds
     * (advanceBuild). Valencia's 384 chunks: 55 MB of vertices.
     */
    private final Map<Integer, Chunk> farCache = new HashMap<>();
    /** {@code columns}: a Classic chunk ({@link #setColumns}). */
    /** {@code stale}: a camera job a zoom has passed (wanted): its workers stop at their next check. */
    private record DetailJob(long generation, int index, Chunk source, TerrainLod lod, BoardScene scene,
          TerrainSettings settings, float floor, boolean rebuilding, boolean columns, CompletableFuture<Prepared> surfaces,
          ChunkBuild build, CompletableFuture<Void> meshes, TerrainLoadProgress progress, AtomicBoolean stale) {
        boolean ready() { return build == null ? surfaces.isDone() : meshes == null || meshes.isDone(); }
    }
    record Prepared(Map<Coords, BoardSurface> surfaces, GpuWaterShader.Field.Prepared water,
          GpuWaterShader.Field.Prepared lava,
          Map<Coords, BoardTacticalGeometry.Surface> topography, Map<Coords, BoardPlants> plants,
          Map<Coords, SculptPlan> sculpts,
          Map<Coords, BoardFlow.Current> currents, Map<Coords, List<RoadPatch>> roads,
          Map<Coords, BoardBridge.Deck> bridges, Map<Coords, BoardBridge.Shape> bridgeShapes,
          Map<Coords, Map<BoardSurface.Side, List<BoardSurface.Face>>> walls, Set<Coords> reused,
          Map<Coords, List<BoardDecals.Stamp>> paint, boolean paintOnly,
          Map<GpuAuthoredBuilding.Layout, GpuAuthoredBuilding.Prepared> authored,
          Map<Coords, BoardSurface> plantSupports, boolean objectsOnly,
          Map<Coords, ChunkMesh.Hex> field, Map<Coords, ChunkMesh.Hex> far) {
        Prepared(Map<Coords, BoardSurface> surfaces, GpuWaterShader.Field.Prepared water, GpuWaterShader.Field.Prepared lava,
              Map<Coords, BoardTacticalGeometry.Surface> topography, Map<Coords, BoardPlants> plants,
              Map<Coords, SculptPlan> sculpts, Map<Coords, BoardFlow.Current> currents, Map<Coords, List<RoadPatch>> roads,
              Map<Coords, BoardBridge.Deck> bridges, Map<Coords, BoardBridge.Shape> bridgeShapes,
              Map<Coords, Map<BoardSurface.Side, List<BoardSurface.Face>>> walls, Set<Coords> reused,
              Map<Coords, List<BoardDecals.Stamp>> paint, boolean paintOnly,
              Map<GpuAuthoredBuilding.Layout, GpuAuthoredBuilding.Prepared> authored, Map<Coords, BoardSurface> plantSupports) {
            this(surfaces, water, lava, topography, plants, sculpts, currents, roads, bridges, bridgeShapes, walls, reused, paint,
                  paintOnly, authored, plantSupports, false, Map.of(), Map.of());
        }

        /** The masks of these roads' patches, each once: a chunk's road mask atlas ({@link Chunk#roadMasks}). */
        static Map<BoardScene.Pixels, BoardScene.Pixels> roadMasks(Map<Coords, List<RoadPatch>> roads) {
            Map<BoardScene.Pixels, BoardScene.Pixels> masks = new HashMap<>();
            roads.values().forEach(patches -> patches.forEach(p -> masks.put(p.mask().pixels(), p.mask().pixels())));
            return masks;
        }
    }
    record RoadPatch(GpuRoads.Patch patch, GpuRoads.MaskData mask,
          List<BoardTacticalGeometry.Triangle> triangles, boolean flat, BoardScene.Tile source) { }
    /** {@code columns}: the Classic graphics' build ({@link #setColumns}). */
    private record Request(long generation, BoardScene scene, TerrainSettings settings, boolean columns,
          boolean tessellated) { }
    private record UpdatePlan(float floor, BoardConcrete coast, Map<Coords, BoardFlow.Current> currents,
          boolean all, Set<Coords> changed, Set<Coords> changedTiles, Set<Coords> paintOnly, Map<GroundSlot, BoardScene.Pixels> colors,
          Map<Coords, BoardScene.Pixels> scenery,
          Map<Coords, List<BoardDecals.Stamp>> paint, Set<Coords> groundChanges, FieldBoard field) { }
    private Map<Coords, List<BoardDecals.Stamp>> installedPaint = Map.of();
    private static final class Rebuild {
        final Request request;
        final CompletableFuture<UpdatePlan> preparation;
        final TerrainLoadProgress progress;
        final Set<Integer> remaining = new HashSet<>();
        final Set<Integer> started = new HashSet<>();
        final Map<Integer, Chunk> replacements = new HashMap<>();
        UpdatePlan plan;

        Rebuild(Request request, CompletableFuture<UpdatePlan> preparation, TerrainLoadProgress progress) {
            this.request = request;
            this.preparation = preparation;
            this.progress = progress;
        }
    }
    /**
     * The jobs in flight besides {@link #detailJob}, the one whose render-thread stage runs: a rebuild's sections
     * (queueChunks) or the camera's refinements (refineChunks), never both.
     */
    private final List<DetailJob> pending = new ArrayList<>();
    private DetailJob detailJob;
    /**
     * A detail level installed (replaceDetail) and the camera scan that starts the next one it wants (refineChunks) has
     * not run since: the frame ends after an install, so until that scan the refinement may go on ({@link #busy}).
     */
    private boolean scanDue;
    private volatile long meshGeneration;
    private Request requested;
    private Rebuild rebuild;
    /** The playback checkpoint may prepare its next terrain while retaining the current one until impact. */
    private boolean revealTerrain = true;
    private TerrainSettings installedSettings;
    private EditorRoutes editorRoutes;
    /** The elevators a scene change moves this frame ({@link #present}); null while none moves. */
    private Lifts lifts;
    private final ArrayDeque<Chunk> retiredChunks = new ArrayDeque<>();
    private final Set<Coords> atlasChanges = new HashSet<>();
    private final Set<Coords> atlasTileChanges = new HashSet<>();
    private Map<GroundSlot, BoardScene.Pixels> terrainPixels = Map.of();
    private Map<Coords, BoardScene.Pixels> sceneryPixels = Map.of();
    private final GpuGroundCover groundCover = new GpuGroundCover();
    private final GpuBiomeVegetation biomeVegetation = new GpuBiomeVegetation();
    /** The chunks whose hexes ground cover may draw (renderCover), and the hexes of those it last listed. */
    private final java.util.BitSet coverChunks = new java.util.BitSet(), coverShown = new java.util.BitSet();
    private final BoundingBox coverGuard = new BoundingBox();
    private List<BoardScene.Tile> coverCandidates = List.of(), coverTiles;
    /** The lists last asked about fields, crystals and biomes, and the answers: a list changes only with the board. */
    private List<BoardScene.Tile> fieldsTiles, crystalTiles, biomeTiles, cellWallTiles;
    private boolean cellWallsPresent;
    private boolean fields, biomesActive, crystals;
    private final GpuBiomeSurface biomes;
    private final GpuGroundDamage groundDamage = new GpuGroundDamage();
    private final GpuSurfaceScars surfaceScars = new GpuSurfaceScars(groundDamage);
    private long scarSurfaceRevision;
    private boolean combatScars = GpuGroundDamage.COMBAT_SCARS;
    /** A board the editor changes, and its samples: any surface may appear, so programs keep the biome stage. */
    private boolean editable;
    private BoardPlanting planting;
    private GpuBoardState boardState = new GpuBoardState();
    /** The ground of the tiles an editor or a preview shows: these have no game history ({@link GpuBoardState}). */
    private BoardGround editorGround;
    /** The shader warm-up's choice of the biome stage and crystal transmission (setLightingStages); null follows the board. */
    private Boolean biomeStage, crystalStage;
    private final GpuPropBatch propBatch = new GpuPropBatch();
    private final GpuFungus fungus = new GpuFungus();
    private final GpuGeysers geysers = new GpuGeysers();
    BoardScene coverScene;
    /** GL-thread cache derived from the immutable source tiles; published with the existing terrain rebuild. */
    private List<BoardScene.Tile> lunarSource, lunarTiles;
    private boolean lunarWeightless;
    /** Derived decorative scatter, rebuilt once per source snapshot or nuclear mask change. */
    private List<BoardScene.Tile> scatterSource, scatterTiles;
    private long scatterScorchRevision = -1;
    private int scatterBoardId;
    private final Vector3 wind = new Vector3(0, 1, 0);
    private final BoardWind.Motion windMotion = new BoardWind.Motion();
    private final Vector3 breeze = new Vector3(0, 1, 0);
    // Pure CPU geometry may follow model lifetime; native meshes always have explicit render-thread owners.
    private final Map<Model, List<Vector3>> featureTriangles = new java.util.WeakHashMap<>();
    /** {@link #featureTriangles} of the larger models bucketed for vertical rays ({@link TriangleGrid}). */
    private final Map<Model, TriangleGrid> featureGrids = new java.util.WeakHashMap<>();
    private final BoundingBox shadowBounds = new BoundingBox();
    private final UnitBounds.Frame frameBounds;
    private List<BoardScene.Tile> tiles;
    private Map<Coords, BoardFlow.Current> currents = Map.of();
    private BoardConcrete coast;
    /** The height-field chunks' morph weights, one buffer a frame (TerrainField). */
    private final TerrainField.Morphs fieldMorphs = new TerrainField.Morphs();
    /** The installed plan's height-field inputs (TerrainField); null with the switch off. */
    private FieldBoard fieldBoard;
    private BoardScene.Light light;
    private BoardAtmosphere.Lighting atmosphere;
    private double elapsedSeconds;
    private float clock;
    /**
     * Trees and kit structures dissolve between detail levels (Stand#detail, Prop#dissolve): set by the live view, whose
     * clock runs every frame. Captures and previews, whose clock stands still between frames, switch at once.
     */
    boolean dissolveLevels;
    /** When the last tree dissolve ends (Stand#detail), 0 if none. */
    private float treesSettle;
    private long shadingPass;
    private float vegetationPhase;
    /** Render-owned flow time, advanced only by animate: gravity changes speed without restarting the pattern. */
    private float magmaClock;
    private float floor;
    private int chunkRows;
    private boolean normalMaps = true;
    private boolean grass = true;
    private float grassHeight = 1;
    private boolean waterEffects = true;
    /** This frame's visual gravity, converted from the scenario's g multiplier to metres per second squared. */
    private float gravity = BoardAtmosphere.STANDARD_GRAVITY;
    private boolean vacuum;
    private float wetness;
    /**
     * This terrain's quality switches, as its view's Display page hands them each frame (setSwitches); a terrain given
     * none has the base set. Passed on to what reads them: its ground cover, lighting, shadows, detail and builds.
     */
    private BoardSwitches switches = BoardSwitches.BASE;
    private float detailPixelsPerUnit = Float.NaN;
    /** The mesh generation of the request that last joined a rebuild still preparing (update): joined once. */
    private long joinedGeneration = -1;
    /** Small placed objects hide when zoomed out ({@link TreeLod#SMALL_OBJECTS}); only tests switch this off. */
    private boolean smallObjects = true;
    /** Derived per camera by updateDetail: this view skips small objects. Presentation only, never game state. */
    private boolean smallHidden;
    /** Editor objects that draw and pick at every zoom: the selection and those hovered in Layers or the side view. */
    private Set<String> pinned = Set.of();
    /**
     * The Tactical View's hexes whose building props are hidden whole, so that none covers a unit's token: those units
     * stand in ({@link #animate}); none in any other view. {@link #drawn} skips them, the GPU-driven lists hide them by
     * key ({@link #syncHidden}), and a structure of a model of its own leaves its packed caches ({@link #byReference}).
     */
    private Set<Coords> hiddenBuildings = Set.of();
    /** Counts changes of {@link #hiddenBuildings}; the one {@link #syncHidden} last hid, and its own count of hides. */
    private int hiddenBuildingsRevision, hiddenBuildingsSynced = -1, hideRevision;
    /** The 3D Graphics the next build is for: the Classic columns, or the 3D relief ({@link #setColumns}). */
    private boolean columns;
    /** Whether the installed chunks are the Classic columns; set when a build commits. */
    private boolean installedColumns;
    /**
     * The Tuning panel's Tessellation switch: the next build puts the relief that curves in parts of its own, which
     * tessellate ({@link #sculptedTriangles}); a switch rebuilds every chunk, as the 3D Graphics do.
     */
    private boolean tessellation;
    /** The switch the installed chunks were built for; set when a build commits. */
    private boolean installedTessellation;
    /** Curving copies of installed sculpted materials, kept so their family programs build with the others. */
    private final List<Material> curvedFamilies = new ArrayList<>();
    /**
     * The graphics the ground and decal atlases are packed for, set when a build packs them: a switch reversed after
     * that has to rebuild every chunk, as a switch does.
     */
    private boolean atlasColumns;
    /** The Tactical View's one draw rule ({@link #setScatterHidden}); it never rebuilds the terrain. */
    private boolean scatterHidden;
    /**
     * What the depth pre-pass draws (renderPrepass): ground relief and solid plant parts with an empty fragment stage,
     * cutout leaves and impostors with their own alpha test. Native measurements take one category at a time.
     */
    /**
     * OBJECTS: building shells' opaque model surfaces (model.frag, GpuModelMaterial.occluder), whose draw order leaves
     * overdraw. CLIFFS: the relief of a chunk whose walls pass cliffWalls; RELIEF: the relief of the other chunks.
     */
    enum Prepass { RELIEF, CLIFFS, FOLIAGE, IMPOSTORS, OBJECTS }

    /**
     * The categories the depth pre-pass draws: the trees' leaves and impostors, whose cutouts hide the most shading,
     * the relief of cliff-heavy chunks, whose walls hide ground behind them, and building shells, which hide each
     * other, the trees and the ground (not while a hex is under TreeLod.PREPASS_OBJECTS pixels).
     * {@code -Dmegamek.gpu.depthPrepass=false} turns it off; {@code =all} adds the other chunks' relief, for measurements
     * only (on an Iris Xe their twins cost what they save). Twins build behind the loading stage for the categories set
     * then; native checks also switch it between frames.
     */
    static Set<Prepass> depthPrepass = switch (System.getProperty("megamek.gpu.depthPrepass", "")) {
        case "false" -> EnumSet.noneOf(Prepass.class);
        case "all" -> EnumSet.allOf(Prepass.class);
        default -> EnumSet.of(Prepass.CLIFFS, Prepass.FOLIAGE, Prepass.IMPOSTORS, Prepass.OBJECTS);
    };
    /**
     * A chunk's relief is cliffs (Prepass.CLIFFS) when its walls, each relief triangle's area as seen from beside it,
     * cover more than this share of its hexes' area (MeshBatch.wallArea): the Box Canyon's and the calibration board's
     * cliff bay's chunks (.46 to 2), not grassland hills or a city (at most .21). Native measurements set it before a
     * build.
     */
    static float cliffWalls = .45f;
    /**
     * The colour pass's depth test for a draw the pre-pass drew; native measurements compare GL_EQUAL. At equal, Iris Xe
     * loses a few isolated pixels of leaves and relief, others each frame, so still frames differ.
     */
    static int prepassDepthFunction = GL20.GL_LEQUAL;
    /**
     * Sculpted ground leaves out the biome stage on a board without biomes that the editor does not change
     * (GpuEnvironmentLighting.biomes). Native checks turn it off to compare frames of the complete programs.
     */
    static boolean pruning = true;
    /**
     * Each generic colour program's depth twin (both libGDX shaders, never shader-manager handles), paired with its warm-up
     * sample behind the loading stage (prepareTerrainMaterials); its family programs use it (shaderGroup). A pair lives
     * until its program or its twin is disposed, as a shader edit replaces them; the warm-up then pairs the replacements.
     */
    private final Map<Shader, Shader> prepassTwins = new IdentityHashMap<>();
    /** Tree species whose stand parts are warm-up samples, so their programs and twins build behind the loading stage. */
    private final Set<String> standSpecies = new HashSet<>();
    /** The pile whose program stands for all rubble's, and whether it was asked for (ChunkBuild#finish). */
    private static final String RUBBLE_PILE = "scenery/rubble/medium";
    private boolean rubblePrepared;
    /** The kits' level models whose programs were asked for (prepareKitLevels); weak, as the assets own them. */
    private final Set<Model> kitLevelsPrepared = Collections.newSetFromMap(new java.util.WeakHashMap<>());
    /** As kitLevelsPrepared: the placed objects' level models whose fall, glass and scar programs were asked for. */
    private final Set<Model> fallLevelsPrepared = Collections.newSetFromMap(new java.util.WeakHashMap<>());
    private final Set<Model> glassLevelsPrepared = Collections.newSetFromMap(new java.util.WeakHashMap<>());
    private final Set<Model> scarLevelsPrepared = Collections.newSetFromMap(new java.util.WeakHashMap<>());
    /** Whether this flush's colour draws follow a depth pre-pass (render, bindMaterial). */
    private boolean prepassed;
    /**
     * Whether a hex is under TreeLod.PREPASS_OBJECTS pixels on screen (updateDetail): objects then draw without their
     * twins (twin), which stay built, so a zoom links nothing. Perspective views keep them.
     */
    private boolean objectsFar;
    /**
     * Whether a hex is under TreeLod.PREPASS_RELIEF pixels on screen (updateDetail): Medium quality's relief then draws
     * its twin, whose depth spares the shading of what lies hidden; closer, little does.
     */
    private boolean reliefFar;
    /**
     * The last pre-pass's twin draws, and the lists it reuses: the twins in their first part's order, each twin's parts
     * in gathered order (the same index in prepassGroups), and the empty lists kept for the next pre-pass.
     */
    private int prepassDraws;
    private final Array<Shader> prepassDrawn = new Array<>();
    private final Array<Array<Renderable>> prepassGroups = new Array<>();
    private final Map<Shader, Array<Renderable>> prepassGroupOf = new IdentityHashMap<>();
    private boolean terrainMaterialsReady;
    private GpuGlsl.Preparation terrainMaterialPreparation;
    /** Sculpt and blend ground switches to programs with constant families once those have compiled. */
    private final GpuFamilyPrograms familyPrograms;
    /** A load, graphics switch or lighting change whose family programs the loading stage still waits for. */
    private boolean familySession = true;
    private final List<Renderable> terrainMaterialSamples = new ArrayList<>();
    /** Fall pieces as the shadow map draws them (#prepareFallShadow), linked behind the loading stage too. */
    private final List<Renderable> fallShadowSamples = new ArrayList<>();
    /**
     * The last warm-up poll's programs (prepareTerrainMaterials), each sample's generic program and depth twin, and
     * how many of them it found linked: the loading stage's shader bar reads them (shaderProgress).
     */
    private int terrainPrograms, terrainProgramsLinked;
    /** The samples and light of the last poll that asked every sample, none cut by the frame budget; null before one. */
    private List<Object> terrainMaterialsAsked;
    private long terrainMaterialEnvironment = -1;
    private int terrainMaterialFlags;
    private boolean terrainMaterialShadows;

    /** The rain noise as a 2D texture, allocated once: what its readers sample is the copy in {@link #surfaceNoise}. */
    private static Texture rainNoise() {
        Pixmap pixels = GpuWaterShader.rainNoisePixels();
        try {
            Texture texture = new Texture(pixels, true);
            texture.setFilter(Texture.TextureFilter.MipMapLinearLinear, Texture.TextureFilter.Linear);
            texture.setWrap(Texture.TextureWrap.Repeat, Texture.TextureWrap.Repeat);
            return texture;
        } finally {
            pixels.dispose();
        }
    }

    /** A custom lit surface's fragment shader: its source with cloud shadows and the shared functions. */
    static String litFragment(String file) {
        String source = GpuShaderSource.read(file);
        // Compose shared lighting first so cloud modulation reaches the actual lighting function, not just main.
        return GpuCloudShadow.fragment(GpuShaderSource.terrainLighting(source));
    }

    private static boolean linearDiffuse(Material material) {
        var diffuse = material.get(TextureAttribute.class, TextureAttribute.Diffuse);
        return diffuse != null && GpuColorTexture.isColor(diffuse.textureDescription.texture);
    }

    /** Whether a sculpted material has a curving copy where its chunk is built for tessellation (sculptedTriangles). */
    private static boolean curvable(Material material) {
        return GpuTessellation.available() && (material.has(Sculpt.TYPE) || material.has(GpuRoads.Mask.TYPE))
              && !material.has(GpuMagmaShader.TYPE)
              && !GpuTessellation.curved(material);
    }

    /**
     * Sculpted relief built as curving (GpuTessellation#curved) draws tessellated, colour and depth twin alike; shadows
     * draw its flat triangles, which the curve only ever rises above (tessellation-evaluation.glsl).
     */
    private static boolean tessellates(Renderable renderable) {
        return GpuTessellation.available() && GpuTessellation.curved(renderable.material)
              && !GpuTreeInstances.instanced(renderable);
    }

    /**
     * Non-mask distinctions shared by live shaders and their warm-up samples. Water modes and magma flow share an
     * attribute mask but use different programs, including on shader reload.
     */
    private static boolean sameMaterialVariant(Material material, int iceMode, boolean linearTexture,
          int ordinaryFamily, GpuWaterShader.Mode waterMode, boolean flowingMagma, boolean ruby) {
        return GpuIceShader.variant(material) == iceMode && linearDiffuse(material) == linearTexture
              && GpuCrystalTransmission.ruby(material) == ruby
              && GpuSurfaceBlend.ordinaryFamily(material) == ordinaryFamily && waterMode(material) == waterMode
              && flowingMagma(material) == flowingMagma;
    }

    private static GpuWaterShader.Mode waterMode(Material material) {
        var water = material.get(GpuWaterShader.class, GpuWaterShader.TYPE);
        return water == null ? null : water.mode;
    }

    private static boolean flowingMagma(Material material) {
        var magma = material.get(GpuMagmaShader.class, GpuMagmaShader.TYPE);
        return magma != null && magma.flowing();
    }

    /** The per-instance attribute layout, which DefaultShader.canRender does not compare; 0 when not instanced. */
    private static long instanceMask(Renderable renderable) {
        VertexAttributes instances = renderable.meshPart.mesh.getInstancedAttributes();
        return instances == null ? 0 : instances.getMaskWithSizePacked();
    }

    GpuTerrain() {
        this((GpuUnitModels) null);
    }

    /** Lets native integration checks exercise the GIF fallback without changing the production constant. */
    GpuTerrain(boolean liquidShaderAnimation) {
        this(liquidShaderAnimation, false);
    }

    /** Native A/B checks share all effects and differ only in the source of the water color. */
    GpuTerrain(boolean liquidShaderAnimation, boolean proceduralWater) {
        this(null, null, liquidShaderAnimation, proceduralWater);
    }

    /** The battle view owns this library; terrain borrows the equipment buffers without disposing them. */
    GpuTerrain(GpuUnitModels unitModels) {
        this(unitModels, null);
    }

    /** Borrow the battle view's bounds only between its post-animation begin and the end of that render frame. */
    GpuTerrain(GpuUnitModels unitModels, UnitBounds.Frame frameBounds) {
        this(unitModels, frameBounds, GpuLiquidShader.USE_SHADER_ANIMATION, GpuWaterShader.USE_PROCEDURAL_WATER);
    }

    /**
     * A second renderer, such as the editor's sample previews, drawing with {@code lender}'s decoded models and
     * textures: it never decodes its own copies on the render thread and never disposes them. Its commits retire only
     * generated models that neither renderer draws nor has taken for an unfinished build ({@link GpuAssets#take}).
     */
    GpuTerrain(GpuTerrain lender) {
        this(null, null, GpuLiquidShader.USE_SHADER_ANIMATION, GpuWaterShader.USE_PROCEDURAL_WATER, lender.assets);
        // Samples and prints take no combat; an editor's samples show any surface.
        combatScars = false;
        editable = lender.editable;
    }

    private GpuTerrain(GpuUnitModels unitModels, UnitBounds.Frame frameBounds, boolean liquidShaderAnimation, boolean proceduralWater) {
        this(unitModels, frameBounds, liquidShaderAnimation, proceduralWater, null);
    }

    private GpuTerrain(GpuUnitModels unitModels, UnitBounds.Frame frameBounds, boolean liquidShaderAnimation, boolean proceduralWater,
          GpuAssets borrowed) {
        this.unitModels = unitModels;
        this.frameBounds = frameBounds;
        this.liquidShaderAnimation = liquidShaderAnimation;
        this.proceduralWater = proceduralWater;
        environmentLighting.set(BoardAtmosphere.lighting(BoardAtmosphere.DEFAULTS));
        environment.set(environmentLighting);
        borrowedAssets = borrowed != null;
        familyPrograms = new GpuFamilyPrograms(!borrowedAssets, Sculpt.TYPE, GpuTerrain::familyVariant);
        // A scene of the window draws with the window's library (GpuHost#assets), which every later scene finds
        // ready; a terrain of its own application (a test's, the shader warm-up's) makes and owns its own.
        GpuAssets window = borrowedAssets ? null : GpuHost.assets();
        ownsAssets = !borrowedAssets && window == null;
        assets = borrowedAssets ? borrowed : window != null ? window : new GpuAssets();
        // The material arrays decode on the common pool while the view is made, before the first terrain draw.
        if (!borrowedAssets) {
            assets.setTerrainAnisotropy(switches.get(BoardSwitch.TERRAIN_ANISOTROPY));
            assets.prepareTerrainArrays(SCULPT_LAYERS);
        }
        lavaLighting = new GpuLavaLighting(assets);
        indirect = GpuIndirectInstances.create();
        // A felled tree keeps its impostor however small: it has no stand to dissolve from.
        destruction = new GpuDestruction(lavaLighting,
              (name, level) -> foliage(assets.lodModel(name, Math.min(level, TreeLod.IMPOSTOR))), indirect);
        falls = new TerrainFalls(this, destruction, assets);
        environmentLighting.lavaLighting = lavaLighting;
        biomes = new GpuBiomeSurface(lavaLighting);
        trees = new GpuTreeInstances(this::standModel, false);
    }

    static final class Prop implements Cloneable {
        private List<RigidGlb.NightLight> nightLights = List.of();
        private List<GpuLavaLighting.Source> drawnLights = List.of();

        private void updateLights(int boardHeight) {
            if (nightLights.isEmpty()) { return; }
            Matrix4 transform = instance().transform;
            float sizeScale = GpuAuthoredBuilding.lightScale(transform);
            int tile = coords().getX() * boardHeight + coords().getY();
            drawnLights = nightLights.stream().map(light -> new GpuLavaLighting.Source(tile,
                  new Vector3(light.position()).mul(transform), light.power(), light.color(), light.size() * sizeScale,
                  light.end() == null ? null : new Vector3(light.end()).mul(transform), 0)).toList();
        }

        private boolean infrastructure;
        final Coords coords;
        private final BoundingBox bounds;
        final String treeAsset;
        /** Authored translucency, independent of temporary building fades. */
        private final boolean translucent;
        /** Whether a material of its model fades (GpuCutoutFade#fades). */
        private final boolean fades;
        /** What picking and placement hit: the near level (LOD0) whatever level draws; null for a kit assembly. */
        private final Model pickingModel;
        /** The triangles picked instead of {@link #pickingModel}'s, for an instance of only some of its nodes; or null. */
        private List<Vector3> pickingTriangles;
        /**
         * Its mesh per level, near mesh first, as the assets hand a model out ({@link GpuAssets#levels}); one mesh for a
         * model without simpler levels, and for a kit assembly, whose levels are its kit's. {@link #detail} chooses among
         * them; a tree in the stand takes the stand's levels instead.
         */
        private final List<Model> levels;
        final float treeDiameter;
        private ModelInstance instance;
        private final boolean hardSurface;
        final GpuBuilding.Assembly building;
        /** A building's, fuel tank's or industrial structure's shell or floor, or a placed object other than a plant. */
        private final boolean structure;
        /** Height-only industrial cover has no occupiable storeys: the Tactical View never hides it. */
        private final boolean industrial;
        /** A generated industrial plant: listed with its chunk's others and drawn from the pools (#plantCache). */
        boolean cachedPlant;
        /** A generated plant's layout: all it keeps; its level draws what a list makes of it (#plantCache). */
        BoardIndustrial.Layout plantLayout;
        /** Cosmetic cover, including instanced fungi; excluded from wireframe fill and lines. */
        private boolean scatter;
        /** A placed object: neither a route's, a plant nor a geyser. Its level counts its height ({@link #detail}). */
        private boolean placed;
        /** A placed object under a quarter hex, which zoomed-out views skip ({@link GpuTerrain#drawn}). */
        private boolean small;
        /**
         * A placed object's id, which editor picking, previews and pinning use in every view; null for one its terrain or
         * rail owns ({@link BoardFeatures#terrainOwned}) and for every other prop.
         */
        private String decorationId;
        private Coords decorationOwner;
        private List<Vector3> supportTriangles;
        /** The near mesh in its own frame; authored slices retain their original object-space envelope. */
        private BoundingBox editorBounds;
        /**
         * A placed object's box in its model's frame as its build measured it (the near level, every part): its
         * installed box and an editor preview's are this box placed, whatever level draws ({@link #detail}).
         */
        private BoundingBox nearBounds;
        private float decorationAnchorZ;
        /**
         * A placed object's feature, owned ones included: in every view its parts draw instanced
         * ({@link Chunk#cacheDecorations}), never in the packed prop caches. Null for every other prop.
         */
        BoardScene.Feature decorationFeature;
        /**
         * The rubble the rules leave where a structure fell (BoardFeatures#features): its hex's fall holds it back until
         * it has risen (TerrainFalls#takeRubble, {@link Chunk#apart}).
         */
        boolean rubble;
        private megamek.common.board.BoardDecoration.Colours buildingColours = megamek.common.board.BoardDecoration.Colours.NONE;
        private BoardScene.Feature previewFeature;
        /** A stand tree's scene feature, by which a blast's felled trees are told apart (GpuTerrain#strike). */
        private BoardScene.Feature plantFeature;
        // Render-thread presentation only. Rebuilds continue borrowing the untouched installed instance/bounds.
        private ModelInstance previewInstance;
        private BoundingBox previewBounds;
        private float previewAnchorZ;
        private Coords previewCoords;
        private Coords previewOwner;
        String receiver;
        /** Its hex's interior floors in a building that stands open, all of them as one prop ({@link #interior}). */
        final boolean floors;
        /** The drawn level of its mesh ({@link #detail}). */
        private int lod;
        /**
         * The instance its chunk's last snapshots drew it with (Chunk#shareProps), that of the level it dissolves from (null
         * if none), and when that dissolve began, in seconds of the terrain's clock ({@link #dissolve}).
         */
        private ModelInstance listed, leaving;
        private float began;
        /** The numbered parts of its model it shows, at every level ({@link BoardGroundCut#showParts}); 0 shows them all. */
        private int parts;

        Prop(Coords coords, ModelInstance instance, List<Model> levels, BoundingBox bounds, String treeAsset,
              boolean hardSurface) {
            this(coords, instance, levels, bounds, treeAsset, hardSurface, null, false, false, false);
        }

        /**
         * {@code instance} draws one of {@code levels}, the near one unless it copies a prop that drew another. What
         * the prop is (translucent, fading, picked) is read from the near level, whichever draws.
         */
        Prop(Coords coords, ModelInstance instance, List<Model> levels, BoundingBox bounds, String treeAsset,
              boolean hardSurface, GpuBuilding.Assembly building, boolean structure, boolean floors, boolean industrial) {
            this.coords = coords;
            this.building = building;
            this.structure = structure;
            this.industrial = industrial;
            this.floors = floors;
            this.instance = instance;
            this.levels = levels;
            this.bounds = bounds;
            this.treeAsset = treeAsset;
            boolean hasBlend = false, hasFade = false;
            for (Material material : levels.getFirst().materials) {
                hasBlend |= blended(material) || GpuCrystalTransmission.ruby(material);
                hasFade |= GpuCutoutFade.fades(material);
            }
            translucent = hasBlend;
            fades = hasFade;
            this.hardSurface = hardSurface;
            pickingModel = building == null ? levels.getFirst() : null;
            treeDiameter = treeAsset == null ? 0 : bounds.getDimensions(new Vector3()).len();
        }

        /**
         * A rebuilt chunk's own copy of an installed prop: everything it is and draws (its level, lights and paint
         * included), with its own instance, whose level then changes apart, and without the editor's preview
         * of the original. Every field is copied, so a new one needs no line here.
         */
        Prop copy() {
            try {
                Prop copy = (Prop) clone();
                copy.instance = GpuTerrain.copy(instance);
                copy.previewFeature = null;
                copy.previewInstance = null;
                copy.previewBounds = null;
                copy.previewCoords = null;
                copy.previewOwner = null;
                copy.previewAnchorZ = 0;
                return copy;
            } catch (CloneNotSupportedException impossible) {
                throw new AssertionError(impossible);
            }
        }

        /** How many mesh levels it has to choose from: its kit's, else its model's. */
        int lodCount() { return building != null ? building.lodCount() : levels.size(); }

        /** An authored building with levels of its own, whose change of level dissolves (Chunk#dissolveObjects). */
        boolean dissolvingObject() {
            return decorationFeature != null && building == null && !translucent && levels.size() > 1
                  && GpuAuthoredBuilding.supports(decorationFeature);
        }

        /** The level of detail it draws at, 0 the nearest. */
        int level() { return lod; }

        /**
         * A structure drawn at {@code level} whatever the zoom asks for: one about to fall keeps the level its pieces
         * were prepared at (TerrainFalls#hold). Whether that changed what it draws.
         */
        boolean hold(int level) {
            lod = Math.min(lodCount() - 1, level);
            if (instance.model == (building != null ? building.model(lod) : levels.get(lod))) { return false; }
            instance = level(lod, instance);
            return true;
        }

        /**
         * The one level rule of every prop outside the tree stands: the larger side of the placed bounds, up to
         * {@link TreeLod#PROPS_SIDE}, on screen against {@link TreeLod#PROPS}, so both camera views choose alike. A kit's hex
         * (one with a building) counts a hex's width instead, so every kit hex switches at one zoom: no building stands
         * half near, half far; so does an industrial plant, whose chunk's plants are one list (GpuTerrain#plantCache).
         * A placed object counts its height too (a sign's plan is a third of its height, a mast's a tenth: by their
         * plan they took their far levels while hundreds of pixels tall), and a small one has a fourth level
         * ({@link TreeLod#SMALL_PROPS}).
         * Picking stays on the near level ({@link #pickingModel}); shadows draw the chosen level
         * from the chunk's next cache. A tree of the stand takes its level there, each by its own size
         * (GpuTreeInstances.Stand#detail).
         */
        boolean detail(float pixelsPerUnit) {
            int count = lodCount();
            if (count < 2 || standTree()) { return false; }
            float side = building != null || cachedPlant ? BoardGeometry.width()
                  : Math.max(Math.max(bounds.getWidth(), bounds.getHeight()), placed ? bounds.getDepth() : 0);
            lod = cachedPlant ? BoardIndustrial.level(pixelsPerUnit, lod)
                  : Math.min(count - 1, TreeLod.prop(side, pixelsPerUnit, lod, small));
            Model next = building != null ? building.model(lod) : levels.get(lod);
            if (instance.model == next) { return false; }
            instance = level(lod, instance);
            return true;
        }

        /**
         * Its level in its chunk's next snapshots, taken at {@code now} (the terrain's clock): one that changed since the
         * last dissolves from the level they drew over {@code duration} seconds (0 switches at once), drawn at both until
         * then (level-dissolve.glsl); one that changes again meanwhile dissolves from the level it was taking, and the
         * older one goes. When its dissolve began, 0 if none.
         */
        float dissolve(float now, float duration) {
            if (listed != null && listed.model != instance.model && duration > 0 && now > 0) {
                leaving = listed;
                began = now;
            } else if (leaving != null && now >= began + duration) {
                leaving = null;
            }
            listed = instance;
            return leaving != null ? began : 0;
        }

        /** Out of its chunk's snapshots (no kit's): it comes back at once. */
        void unlist() {
            listed = null;
            leaving = null;
        }

        /**
         * This placement drawn at mesh {@code level}: {@code source}'s transform, its colours for the shared mesh of each
         * level (RigidGlb#packed) and its material state.
         */
        private ModelInstance level(int level, ModelInstance source) {
            ModelInstance result = building != null ? building.instance(level) : new ModelInstance(levels.get(level));
            BoardGroundCut.showParts(result, parts);
            result.transform.set(source.transform);
            result.userData = source.userData;
            for (Material material : result.materials) {
                Material previous = source.getMaterial(material.id);
                if (building == null && previous != null) {
                    // An object's levels share its file's materials: all of the placement's material state carries over.
                    material.clear();
                    for (Attribute attribute : previous) { material.set(attribute.copy()); }
                    continue;
                }
                // A material the source lacks (an orchard tree's fruit, on its nearer levels only) keeps the level's
                // own blending, with the placement's culling (#culling).
                if (previous == null) {
                    culling(result, material);
                    continue;
                }
                // The placement's culling (a mirrored one's) and its model's own glass survive a visual detail change.
                for (long type : new long[] { BlendingAttribute.Type, DepthTestAttribute.Type, IntAttribute.CullFace }) {
                    Attribute attribute = previous.get(type);
                    if (attribute != null) { material.set(attribute.copy()); }
                }
            }
            GpuBuilding.tint(result, source == previewInstance && previewFeature != null ? previewFeature.colours() : buildingColours);
            return result;
        }

        /** The instance {@link #instanced} last looked over, and what it found. */
        private ModelInstance instancedChecked;
        private boolean instancedParts;

        /** Whether every part it draws now has a placement instances can hold (GpuTreeInstances#instanceable). */
        boolean instanced() {
            ModelInstance drawn = instance();
            if (drawn != instancedChecked) {
                instancedChecked = drawn;
                instancedParts = instanceable(drawn, drawn.nodes);
            }
            return instancedParts;
        }

        private static boolean instanceable(ModelInstance drawn, Iterable<Node> nodes) {
            var placed = new Matrix4();
            for (Node node : nodes) {
                if (node.parts.size > 0
                      && !GpuTreeInstances.instanceable(placed.set(drawn.transform).mul(node.globalTransform))) { return false; }
                if (!instanceable(drawn, node.getChildren())) { return false; }
            }
            return true;
        }

        /** What the editor's side view draws: the near level, whatever level the board's camera chose. */
        ModelInstance near() { return lod == 0 ? instance() : level(0, instance()); }

        Coords coords() { return previewCoords == null ? coords : previewCoords; }
        Coords owner() { return previewOwner == null ? decorationOwner : previewOwner; }
        ModelInstance instance() { return previewInstance == null ? instance : previewInstance; }
        BoundingBox bounds() { return previewInstance == null ? bounds : previewBounds; }
        float anchorZ() { return previewInstance == null ? decorationAnchorZ : previewAnchorZ; }
        boolean tree() { return treeAsset != null; }
        /** What a terrain owns ({@link BoardFeatures#terrainOwned}): drawn as an object, never edited as one. */
        boolean terrainOwned() {
            return decorationFeature != null && decorationFeature.decoration() != null
                  && BoardFeatures.terrainOwned(decorationFeature.decoration());
        }
        /** A tree the chunk's stand draws, at the stand's levels: no crystal, which draws as its own translucent parts. */
        boolean standTree() { return tree() && !translucent; }
        /** A route marker, rail or maglev: its track is cached with its chunk in every view and never fades. */
        boolean route() { return decorationFeature != null && BoardRail.route(decorationFeature); }
        /**
         * A tree drawn by the chunk's instanced stand. Its installed pose was built for the stand; an editor preview
         * the instance data cannot hold (a tilt or mirror) draws as an object part until the rebuild.
         */
        boolean standing() {
            return standTree() && (previewInstance == null || GpuTreeInstances.placeable(previewInstance.transform));
        }

    }
    /** An animated liquid material: its frames, whether it falls, and the current it moves with. */
    record LiquidSurface(Material material, BoardLiquid.Textures source, boolean falling, BoardFlow.Current current) { }

    /**
     * Marks exposed ground and carries its water-film response; negative excludes snow, ice and water. {@code cliffs}
     * marks a cliff-heavy chunk's relief (Prepass.CLIFFS): its draws stay apart from other chunks' in shared pages and
     * batches, and share their programs. {@code beach} holds the nearby shore edges ({@link #beachShore}) or null.
     * Land, still water and the river mouth share the same edges so the deposit crosses their mesh boundaries.
     */
    private static final class Ground extends FloatAttribute {
        static final long TYPE = GpuAttributeTypes.BOARD_GROUND;
        final boolean cliffs;
        final float[] beach;
        final GpuWaterShader.Field field;

        Ground(float response) {
            this(response, false);
        }

        Ground(float response, boolean cliffs) {
            this(response, cliffs, null);
        }

        Ground(float response, boolean cliffs, float[] beach) {
            this(response, cliffs, beach, null);
        }

        Ground(float response, boolean cliffs, float[] beach, GpuWaterShader.Field field) {
            super(TYPE, response);
            this.cliffs = cliffs;
            this.beach = beach;
            this.field = field;
        }

        @Override
        public Ground copy() {
            return new Ground(value, cliffs, beach, field);
        }

        @Override
        public int hashCode() {
            int hash = 31 * (31 * super.hashCode() + (cliffs ? 1 : 0)) + Arrays.hashCode(beach);
            return 31 * hash + System.identityHashCode(field);
        }

        @Override
        public int compareTo(Attribute other) {
            int order = super.compareTo(other);
            if (order != 0 || other.type != type) { return order; }
            Ground ground = (Ground) other;
            if (field != ground.field) {
                return Integer.compare(System.identityHashCode(field), System.identityHashCode(ground.field));
            }
            return cliffs != ground.cliffs ? Boolean.compare(cliffs, ground.cliffs) : Arrays.compare(beach, ground.beach);
        }
    }

    /** Ultra-sublevel caps have no lighting response; their distinct mask isolates the black shader. */
    private static final class Pit extends FloatAttribute {
        static final long TYPE = GpuAttributeTypes.BOARD_PIT;

        Pit() { super(TYPE, 1); }

        @Override
        public Pit copy() { return new Pit(); }
    }

    /**
     * Bridge asphalt uses the road's world UVs, even when its model instance rotates or changes length. The value is
     * the road texture's coverage: its world-space repeat widens with its texture (GpuAssets.coverage).
     */
    private static final class BridgeDeck extends FloatAttribute {
        static final long TYPE = GpuAttributeTypes.BOARD_BRIDGE_DECK;
        BridgeDeck(float coverage) { super(TYPE, coverage); }

        @Override
        public BridgeDeck copy() { return new BridgeDeck(value); }
    }

    /** Foliage shading: solid, canopy, snow or fungal tissue (its fruiting bodies and mycelium). */
    private static final class Foliage extends FloatAttribute {
        static final long TYPE = GpuAttributeTypes.BOARD_FOLIAGE;
        /** Its stand's shade by turn (tree-instances.glsl's instanceTint): the amplitude, 0 for a tree. */
        final float tint;

        Foliage(float part, float tint) {
            super(TYPE, part);
            this.tint = tint;
        }

        @Override
        public Foliage copy() { return new Foliage(value, tint); }

        @Override
        public int hashCode() { return 31 * super.hashCode() + Float.floatToIntBits(tint); }

        @Override
        public int compareTo(Attribute other) {
            int order = super.compareTo(other);
            return order != 0 || other.type != type ? order : Float.compare(tint, ((Foliage) other).tint);
        }
    }

    /**
     * Marks tree impostors: a quad turned toward the camera that shows its plant's frames, whose atlases place each texel's
     * surface, so it is lit and shadowed there (impostor-sample.glsl, terrain-foliage.frag).
     */
    private static final class Impostor extends FloatAttribute {
        static final long TYPE = GpuAttributeTypes.BOARD_IMPOSTOR;

        Impostor() { super(TYPE, 0); }

        @Override
        public Impostor copy() { return new Impostor(); }
    }

    /** Whether a material is a tree impostor's (Impostor), which its passes' programs draw differently. */
    static boolean impostor(Attributes material) { return material.has(Impostor.TYPE); }

    /** Plant material roles are authored in the GLB, so new plant assets need no editor-specific ID mapping. */
    static boolean foliageModel(Model model) {
        for (Material material : model.materials) {
            if (material.id.startsWith("bark") || material.id.startsWith("canopy") || material.id.equals("cactus")
                  || material.id.equals("fungus") || material.id.equals("mycelium") || material.id.equals("coral")) { return true; }
        }
        return false;
    }

    /** Marks a tree model's materials for the foliage shader, once; instances copy the marks. */
    /**
     * A stand species' model at a detail level: a tree's file level, its fourth the impostor; a scatter plant's file level
     * (its last beyond the file's) and none at the last ({@link TreeLod#SCATTER}), which it dissolves into.
     */
    private Model standModel(String name, int level) {
        // Below its last threshold a plant draws nothing: a scatter plant after its far mesh, a tree after its
        // impostor, where the ground takes its crown's colour (GpuCanopy).
        if (level >= TreeLod.pixels(name).length) { return null; }
        if (TreeLod.pixels(name) != TreeLod.SCATTER) { return foliage(assets.lodModel(name, level)); }
        List<Model> levels = assets.levels(name);
        return foliage(levels.get(Math.min(level, levels.size() - 1)), SCATTER_TINT);
    }

    /** A scatter plant's shade by its turn, as the bake shaded each bush: 0.88 to 1.12 (tree-instances.glsl). */
    static final float SCATTER_TINT = .12f;

    private static Model foliage(Model model) { return foliage(model, 0); }

    /** {@code tint}: its stand's shade by turn (Foliage#tint). */
    private static Model foliage(Model model, float tint) {
        for (Material material : model.materials) {
            // A missing model's shared marked box stays a plain prop wherever it stands in (GpuAssets#missing).
            if (material.id.equals(GpuAssets.MISSING) || material.id.startsWith("crystal")) { continue; }
            if (!material.has(Foliage.TYPE)) {
                boolean solid = material.id.startsWith("bark") || material.id.equals("cactus") || material.id.equals("fruit")
                      || material.id.equals("fungus") || material.id.equals("mycelium") || material.id.equals("coral");
                material.set(new Foliage(material.id.equals("fungus") || material.id.equals("mycelium") ? 3
                      : material.id.equals("snow") || material.id.equals("canopy-snow-cutout") ? 2 : solid ? 0 : 1, tint));
            }
            // The impostor's frames are cutouts: their texels outside the plant discard in every pass, shadows included.
            // They draw as opaque (unblended, sorted with the solid trees), so they too hide the ground beneath first.
            if (material.id.equals("impostor") && !material.has(Impostor.TYPE)) {
                if (!material.has(FloatAttribute.AlphaTest)) {
                    material.set(FloatAttribute.createAlphaTest(.5f));
                }
                material.set(new BlendingAttribute(false, GL20.GL_ONE, GL20.GL_ZERO, 1), new Impostor());
            }
        }
        return model;
    }

    static boolean blended(Material material) {
        var blend = material.get(BlendingAttribute.class, BlendingAttribute.Type);
        return blend != null && blend.blended;
    }

    /**
     * A material's solid state. Alpha-tested GLB cards stay cutouts: LibGDX's shaders apply the test only under a
     * blending attribute, here with blending off. Nothing else blends or skips depth writes.
     */
    static void opaque(Material material) {
        if (material.has(FloatAttribute.AlphaTest)) {
            material.set(new BlendingAttribute(false, GL20.GL_ONE, GL20.GL_ZERO, 1));
        } else { material.remove(BlendingAttribute.Type); }
        material.remove(DepthTestAttribute.Type);
    }

    /**
     * Whether the terrain shader ladder ({@code batch}'s createShader) draws this material with the plain or foliage
     * shader, which have instanced variants; pit, ground, sculpt, water, magma, liquid and vegetation shaders do not. The
     * ladder decides by this predicate first, so instancing and shader choice cannot disagree.
     */
    private static boolean instancedShader(Material material) {
        long mask = material.getMask();
        if ((mask & (Pit.TYPE | GpuBackdrop.TYPE | GpuBiomeVegetation.Kind.TYPE | GpuGroundCover.Wind.TYPE)) != 0
              || (mask & GpuMagmaShader.TYPE) != 0 && (mask & Sculpt.TYPE) == 0) { return false; }
        return (mask & Foliage.TYPE) != 0
              || (mask & (Sculpt.TYPE | Ground.TYPE | GpuWaterShader.TYPE | GpuLiquidShader.Frame.TYPE)) == 0;
    }

    /** Canonically sculpted tops and cliffs of one surface family; per-vertex data carries the rest. */
    static final class Sculpt extends FloatAttribute {
        static final long TYPE = GpuAttributeTypes.BOARD_SCULPT;

        Sculpt(float family) { super(TYPE, family); }

        @Override
        public Sculpt copy() { return new Sculpt(value); }
    }

    /**
     * The four materials of each surface family, by ordinal: ground on open tops, debris on rims, cliff feet, talus
     * and slopes, the wall on cliffs and the rock kit, and the mantle that covers low steps of grassland (earth),
     * snowfields (snow) and pavement (cast concrete) and caps their high cliffs. Names refer to
     * {@code textures/terrain/surfaces}.
     */
    private static final String[][] SCULPT_MATERIALS = {
          { "grassland-ground", "temperate-debris", "temperate-cliff", "temperate-bank" },
          { "dirt-ground", "dirt-debris", "temperate-cliff", "temperate-bank" },
          { "sand-ground", "arid-debris", "arid-cliff", "arid-cliff" },
          { "rock-ground", "temperate-debris", "temperate-cliff", "temperate-cliff" },
          { "concrete-ground", "temperate-debris", "temperate-cliff", "concrete-bank" },
          { "snow-ground", "temperate-debris", "temperate-cliff", "snow-ground" },
          { "lunar-ground", "lunar-debris", "lunar-cliff", "lunar-cliff" },
          { "fungus-ground", "fungus-debris", "fungus-cliff", "fungus-bank" },
          { "desert-ground", "arid-debris", "arid-cliff", "desert-cap" },
          { "mars-ground", "mars-ground", "mars-cliff", "mars-cap" },
          { "volcano-ground", "volcano-ground", "volcano-cliff", "volcano-cap" },
          { "tropical-ground", "dirt-ground", "temperate-cliff", "temperate-bank" },
    };

    /** A surface family's ground material, as its open tops are drawn: a name in {@code textures/terrain/surfaces}. */
    static String groundMaterial(BoardScene.Surface family) {
        return SCULPT_MATERIALS[family.ordinal()][0];
    }

    static String debrisMaterial(BoardScene.Surface family) {
        return SCULPT_MATERIALS[family.ordinal()][1];
    }

    static String mantleMaterial(BoardScene.Surface family) {
        return SCULPT_MATERIALS[family.ordinal()][3];
    }

    static String wallMaterial(BoardScene.Surface family) {
        return SCULPT_MATERIALS[family.ordinal()][family == BoardScene.Surface.CONCRETE ? 3 : 2];
    }

    /** Whether sunken ground (level -1 and below) takes its family's floor material from {@link #FLOORS}. */
    static final boolean SUBLEVEL_FLOORS = true;

    /**
     * Whether buildings show their interiors: generated floors, drawn where a building stands open.
     * Off, every building is built and drawn closed (BoardScene.Cover#interiors is NO); the rules' interiors are
     * unchanged, but the pointer can no longer pick an interior floor.
     */
    static final boolean VISIBLE_BUILDING_INTERIORS = true;

    /**
     * Each surface family's floor, by ordinal: what gathers in its hollows, in place of its ground from level -1 down
     * (terrain-materials.glsl floorShare). Null keeps the ground: concrete stays paved, sand stays rippled sand and snow
     * stays snow (their level grade marks the hollow).
     */
    private static final String[] FLOORS = {
          "grassland-floor", "dirt-floor", null, "rock-floor", null, null, "lunar-floor", "fungus-floor", "desert-floor",
          "mars-floor", "volcano-floor", "tropical-floor",
    };

    private static final String BEACH_MATERIAL = "beach-ground";
    private static final List<String> SCULPT_LAYERS = java.util.stream.Stream.of(
          Arrays.stream(SCULPT_MATERIALS).flatMap(Arrays::stream),
          java.util.stream.Stream.of("tundra-crust", "tundra-ground", "tundra-mat", "biome-soil",
                "tundra-ground-variant",
                "concrete-mulch", "ground-scorch", "biome-mud"),
          Arrays.stream(FLOORS).filter(floor -> SUBLEVEL_FLOORS && floor != null),
          java.util.stream.Stream.of(BEACH_MATERIAL))
          .flatMap(names -> names).distinct().toList();
    /**
     * The board materials whose finish the terrain reads from arrays (finish-arrays.glsl): the sculpt layers, at their
     * index, then the road materials, at ROAD_FINISH plus theirs.
     */
    private static final List<String> FINISHES = java.util.stream.Stream.concat(
          SCULPT_LAYERS.stream().map(name -> "terrain/surfaces/" + name), GpuRoads.MATERIALS.stream().map(name -> "roads/" + name))
          .toList();

    /**
     * Every family's colour/height and normal/AO arrays. Stable semantic layer IDs retain the existing
     * even-colour/odd-normal numbering; sampling helpers map them into the two compact arrays.
     */
    private static final class SculptLayers extends Attribute {
        static final long TYPE = GpuAttributeTypes.BOARD_SCULPT_LAYERS;
        final GpuAssets.MaterialArrays texture;
        final float[] layers;

        SculptLayers(GpuAssets.MaterialArrays texture, float... layers) {
            super(TYPE);
            this.texture = texture;
            this.layers = layers.clone();
        }

        @Override
        public SculptLayers copy() { return new SculptLayers(texture, layers); }

        @Override
        public int compareTo(Attribute other) {
            if (type != other.type) { return Long.compare(type, other.type); }
            var maps = (SculptLayers) other;
            int order = Integer.compare(System.identityHashCode(texture), System.identityHashCode(maps.texture));
            return order != 0 ? order : Arrays.compare(layers, maps.layers);
        }

        @Override
        public int hashCode() { return 31 * (31 * super.hashCode() + System.identityHashCode(texture)) + Arrays.hashCode(layers); }
    }

    /** Metres per repeat of the ground, debris, wall and mantle maps. */
    private static final class SculptTiles extends Attribute {
        static final long TYPE = GpuAttributeTypes.BOARD_SCULPT_TILES;
        final float[] metres;

        SculptTiles(float... metres) {
            super(TYPE);
            this.metres = metres.clone();
        }

        @Override
        public SculptTiles copy() { return new SculptTiles(metres); }

        @Override
        public int compareTo(Attribute other) {
            if (type != other.type) { return Long.compare(type, other.type); }
            return Arrays.compare(metres, ((SculptTiles) other).metres);
        }

        @Override
        public int hashCode() { return 31 * super.hashCode() + Arrays.hashCode(metres); }
    }

    /** Index ranges borrow the chunk's meshes; no duplicate geometry or construction-time scene is retained. */
    /** {@code lift}: a Solaris elevator's lift, which a moving platform draws at its own height (Lifts). */
    /**
     * A chunk's geometry layers, in upload order. Each names the chunk's list its models join ({@link Chunk#models}),
     * and each hex's {@link TileRange}s say which layer they lie in.
     */
    /** FAR_GROUND: the field's HEXFAN ground beside a COARSE chunk's own, drawn instead of it at the far level. */
    enum Layer { SOLID, SCATTER, OVERLAY, LIQUID, CLASSIC_SPRITES, PAINT, VEGETATION, FAR_GROUND }

    record TileRange(Layer layer, Mesh mesh, Material material, int offset, int count, boolean route, boolean lift) { }
    private record PaintedDecal(BoardDecals.Stamp stamp, List<BoardSurface.Face> faces, float lift) { }

    static final class TileMesh {
        // The finished support, kept while the chunk is, as engines keep a loaded chunk's collision: picking, draping,
        // and placement read it, and no query rebuilds an installed hex.
        BoardTacticalGeometry.Surface support;
        // Its water geometry, which a rebuild reusing this hex takes over.
        BoardSurface.WaterGeometry water;
        // The game's retained planting, or an editor planting on this tile's support; null when it has none.
        BoardPlants plants;
        BoardBridge.Shape bridgeShape;
        final List<TileRange> ranges = new ArrayList<>();
        final List<Prop> props = new ArrayList<>();
        final List<PaintedDecal> paint = new ArrayList<>();
        /** Its multi-hex building share's glass (BoardMultiHexBuilding#glass), drawn with the transparent features. */
        final List<ModelInstance> glass = new ArrayList<>();
        final BoundingBox bounds = new BoundingBox().inf();
        float scatterDiameter;
    }

    /** One owner for installed ground resources. Object replacement moves this owner at commit. */
    static final class GroundResources implements Disposable {
        final List<ModelInstance> opaque = new ArrayList<>();
        Array<Renderable> terrainRenderables;
        /**
         * The far level's ground (Layer#FAR_GROUND), and the draws with COARSE's field ground and with the far one
         * instead (terrain, depth); null without a far ground. #terrainRenderables and #depthTerrain hold the set the
         * frame draws (GpuTerrain#fieldWeights).
         */
        final List<ModelInstance> far = new ArrayList<>();
        Array<Renderable> nearTerrain, farTerrain;
        GpuTerrainDepth nearDepth, farDepth;
        GpuTerrainDepth depthTerrain;
        final List<ModelInstance> overlays = new ArrayList<>();
        /** The draw buckets' rows of overlays (GpuBucketBridge), and without the roads' lines; null until drawn. */
        GpuBucketBridge.Parts overlayParts, linelessParts;
        /** The draw buckets' rows of #terrainRenderables; null until drawn. */
        GpuBucketBridge.Parts terrainParts;
        final List<ModelInstance> tilesetScenery = new ArrayList<>();
        final List<ModelInstance> water = new ArrayList<>();
        Array<Renderable> waterRenderables;
        final List<LiquidSurface> liquidMaterials = new ArrayList<>();
        /** Shore distance, depth and current of this chunk's open water; null without any. */
        GpuWaterShader.Field waterField;
        /** Lava reuses the same current/bank sampler with its own connectivity and chunk-owned texture. */
        GpuWaterShader.Field lavaField;
        /** Its roads' masks in the board's atlas (GpuRoadMaskAtlas), counted there; null before its build. */
        GpuRoadMaskAtlas.Use roadMasks;

        @Override
        public void dispose() {
            for (var layer : List.of(opaque, overlays, water, tilesetScenery, far)) {
                layer.forEach(instance -> instance.model.dispose());
            }
            if (waterField != null) { waterField.dispose(); }
            if (lavaField != null) { lavaField.dispose(); }
            if (roadMasks != null) { roadMasks.dispose(); }
        }
    }

    static final class Chunk implements Disposable {
        GroundResources ground = new GroundResources();
        /**
         * The field's morph weight this frame (fieldWeights) and the shape the shadow map last drew the chunk at: its
         * detail + 1 - weight, NaN before the map drew it.
         */
        float fieldWeight = 1, shadowShape = Float.NaN;
        /** Whether this frame draws its far ground (GroundResources#far) instead of COARSE's field ground. */
        boolean far;
        /** The models of one geometry layer: the one statement of which list each layer's meshes join. */
        List<ModelInstance> models(Layer layer) {
            return switch (layer) {
                case SOLID -> ground.opaque;
                case SCATTER -> scatter;
                case OVERLAY -> ground.overlays;
                case LIQUID -> ground.water;
                case CLASSIC_SPRITES -> ground.tilesetScenery;
                case PAINT -> authoredPaint;
                case VEGETATION -> vegetation;
                case FAR_GROUND -> ground.far;
            };
        }

        /** The flags among {@link #props}: every frame animates them, and a built chunk's props do not change. */
        private List<Prop> flags;

        List<Prop> flags() {
            if (flags == null) { flags = props.stream().filter(GpuTerrain::isFlag).toList(); }
            return flags;
        }

        TerrainLod lod;
        /** A Classic chunk: its opaque layer holds the tileset columns, its tiles' support is their column. */
        boolean columns;
        /** Built with the Tessellation switch on: at full detail its relief that curves tessellates (sculpt). */
        boolean tessellated;
        boolean paintOnlyUpdate;
        boolean objectsOnlyUpdate;
        final Map<Coords, TileMesh> tileMeshes = new HashMap<>();
        /** Packed and instanced cosmetic cover share one visibility decision in every pass. */
        final List<ModelInstance> scatter = new ArrayList<>();
        /** Captured decorative vegetation, separate from the relief's field stones and shrubs. */
        final List<ModelInstance> vegetation = new ArrayList<>();
        GpuTreeInstances.Stand scatterStand = new GpuTreeInstances.Stand();
        /** Its largest baked scatter (stones, dry grass, the relief's stones), which it draws while a pixel or more. */
        float scatterDiameter;
        boolean scatterVisible = true;
        /** Largest plant for the shadow map. The camera uses the actual runs, including outgoing dissolves. */
        float standDiameter;
        boolean standVisible = true;
        final List<ModelInstance> authoredPaint = new ArrayList<>();
        /** A view of authoredPaint (the ground map, the draw buckets); null until read after the paint changed. */
        Array<Renderable> paintRenderables;
        /** The draw buckets' rows of paintRenderables (GpuBucketBridge); null until drawn after the paint changed. */
        GpuBucketBridge.Parts paintParts;
        final List<Prop> props = new ArrayList<>();
        final List<Prop> cutaways = new ArrayList<>();
        /** Transparent board materials' instances (multi-hex buildings' glass): no depth writes, no shadows, no picking. */
        final List<ModelInstance> glass = new ArrayList<>();
        final GpuTreeInstances.Stand stand = new GpuTreeInstances.Stand();
        /** Whether the last colour pass's camera saw it: trees dissolve between levels only where it did (#detailTrees). */
        boolean viewed;
        /** Which of its trees {@link #stand} leaves out as felled, by their index among its props (#restand). */
        private java.util.BitSet standFelled = new java.util.BitSet();
        final List<GpuFungus.Emitter> spores = new ArrayList<>();
        final List<GpuGeysers.Emitter> geysers = new ArrayList<>();
        final List<GpuLavaLighting.Source> fungalLights = new ArrayList<>();
        /** Its largest tree's bounding diagonal: the shadow map's level for all its trees (renderDepth). */
        float treeDiameter;
        Array<Renderable> scatterRenderables = new Array<>();
        final Array<Renderable> shadowPropRenderables = new Array<>();
        Array<Renderable> sharedProps = new Array<>();
        final Array<Renderable> sharedShadows = new Array<>();
        /** Counts refills of {@link #sharedShadows} and {@link #decorationRenderables}, which keep their arrays. */
        int sharedShadowsRevision, decorationsRevision;
        /**
         * The instanced snapshots (GpuTerrain#indirect): {@link #sharedProps}, {@link #sharedShadows}, and the
         * placed objects, of which each pass chooses those it draws (GpuTerrain#shownDecorations).
         */
        GpuIndirectInstances.Instances indirectShared, indirectShadows, indirectDecorations;
        /**
         * Its tree stand's and its scatter stand's GPU-driven snapshots (GpuTerrain#standList): each tree at its own
         * level (colour and depth), all at the shadow map's level, and their fading parts; and its fading cutouts'
         * parts (GpuTerrain#gatherFades).
         */
        GpuIndirectInstances.Instances standList, scatterList, standShadows, standFades, scatterFades, fadeList;
        /** Each part of {@link #fadeList}'s place among {@link #fadeParts}: its instanced ones. */
        IntArray fadeListParts = new IntArray();
        /**
         * The hex key (GpuTerrain#hexKey) of each part of {@link #sharedProps} and {@link #sharedShadows}, in their
         * order: the lists hide a taken hex's parts by it (GpuIndirectInstances#hide).
         */
        IntArray sharedPropKeys, sharedShadowKeys;
        /**
         * The levels its props dissolve from (#shareProps), and their parts' hex keys; when the last of their dissolves
         * ends, 0 if none (then its snapshots are taken again without them: GpuTerrain#settleLevels); each part's
         * dissolve start, for {@link #sharedProps} and {@link #leavingProps}, null where none dissolves.
         */
        Array<Renderable> leavingProps = new Array<>();
        IntArray leavingKeys;
        float levelsSettle;
        FloatArray sharedPropDissolves, leavingDissolves;
        /** The snapshot of {@link #leavingProps} (GpuTerrain#addLeaving), released once they are none. */
        GpuIndirectInstances.Instances indirectLeaving;
        /** Placed object parts drawn with instancing, like shared building modules (mirror images too). */
        final Array<Renderable> decorationRenderables = new Array<>();
        /** Placed object parts whose pose (tilted, sheared, unevenly stretched) or material the instance data cannot hold. */
        final Array<Renderable> looseDecorations = new Array<>();
        /** The object of each part above, in the same order: every pass asks whether it is drawn. */
        final Array<Prop> decorationOwners = new Array<>(), looseOwners = new Array<>();
        /** What the placed objects' list draws while one dissolves between levels (#cacheDecorations), else null. */
        Dissolving dissolving;

        /**
         * Parts a placed objects' list draws, each with its object, its dissolve start (NaN at rest, Prop#dissolve) and
         * whether only the shadows draw it.
         */
        record Dissolving(Array<Renderable> parts, Array<Prop> owners, FloatArray began, java.util.BitSet shadows) {
            void add(Renderable part, Prop owner, float start, boolean shadow) {
                if (shadow) { shadows.set(parts.size); }
                parts.add(part);
                owners.add(owner);
                began.add(start);
            }
        }
        /**
         * Individual translucent primitives sort with glass, never with species instances; each
         * has an opaque copy for outlines and wireframe (translucentGeometry).
         */
        final Array<Renderable> translucentParts = new Array<>(), translucentSolids = new Array<>();
        final Array<Prop> translucentOwners = new Array<>();
        /** The faded texels of its props that stand in no tree stand, as fences, and whose prop each is. */
        final Array<Renderable> fadeParts = new Array<>();
        final Array<Prop> fadeOwners = new Array<>();
        /** Which of {@link #fadeParts} the GPU-driven path draws: an instanceable placement and program (#addFades). */
        final java.util.BitSet fadeInstanced = new java.util.BitSet();
        /** Each of {@link #fadeParts}' dissolve start (NaN at rest) where a kit's dissolve between levels holds some (#addFades). */
        FloatArray fadeDissolves;
        final Array<Renderable> routeRenderables = new Array<>();
        List<BoardScene.Tile> editorTiles;
        /** Placed objects' props by object id, so an editor preview reads only the objects that changed. */
        final Map<String, List<Prop>> objectProps = new HashMap<>();
        /** Some placed object shows a preview pose until this chunk is replaced. */
        boolean previewed;
        /** Stale generated interiors stay hidden while their authored shell previews a different transform. */
        final Set<Coords> hiddenInteriors = new HashSet<>();
        final RenderableProvider shadowProps = (out, pool) -> supply(shadowPropRenderables, out);
        final RenderableProvider routes = (out, pool) -> supply(routeRenderables, out);
        final BoundingBox bounds = new BoundingBox().inf();
        private static void supply(Array<Renderable> source, Array<Renderable> out) {
            for (Renderable renderable : source) {
                renderable.shader = null;
                renderable.environment = null;
            }
            out.addAll(source);
        }

        /** The falls' revision its prop snapshot left out the falling structures at (GpuTerrain#refall). */
        int fallsRevision = -1;
        /**
         * Its packed props have left the levels its caches hold (GpuTerrain#packLevels); {@link #levelsChanged}: one
         * did since the last frame's check; {@link #levelsFiner}: one of them to a finer level, which shows while it
         * waits; {@link #levelsPacked}: the frame its caches last packed a level change.
         */
        boolean levelsStale, levelsChanged, levelsFiner;
        /**
         * Its props have yet to take the levels of {@link #levelScale} (GpuTerrain#takeLevels), from {@link #levelsNext}
         * on; whether those that did changed a packed prop's or an object's level.
         */
        boolean levelsWaiting, packedLevelsTaken, objectLevelsTaken;
        int levelsNext;
        long levelsPacked = -LEVEL_WAIT - 1;
        /** The scale, pixels a world unit, its props take their levels at; and that of its first waiting finer level. */
        float levelScale, finerScale;

        /**
         * Whether a level change packs now: none was packed within the last {@link #LEVEL_WAIT} frames, or a waiting
         * finer level's prop has grown {@link #LEVEL_GROWTH} on screen since it asked.
         */
        boolean levelsDue(long frame) {
            return frame - levelsPacked > LEVEL_WAIT || levelsFiner && levelScale >= finerScale * LEVEL_GROWTH;
        }
        /** Its props by hex, in their order, gathered on first use (#propsAt). */
        private Map<Coords, List<Prop>> propsByHex;

        /** The props standing on a hex of a game's board, where they keep their hexes; an editor's moves them. */
        List<Prop> propsAt(Coords coords) {
            if (propsByHex == null) {
                propsByHex = new HashMap<>();
                for (Prop prop : props) {
                    propsByHex.computeIfAbsent(prop.coords(), at -> new ArrayList<>(2)).add(prop);
                }
            }
            return propsByHex.getOrDefault(coords, List.of());
        }

        /**
         * Caches the props for drawing and shadows; the structures at {@code falling} hexes fall as pieces instead. A kit
         * structure is drawn by reference to its meshes, never packed: its fall hides it by its hex's key, and its
         * pieces draw from the same pooled geometry its lists do (GpuIndirectInstances). A structure
         * drawn from a model of its own (TerrainFalls#structure) is packed while it stands, which costs an Iris Xe 1.6 ms
         * a frame less on a board of them, and drawn by reference as kits are from the naming of its fall on
         * ({@code named}, which also names the hexes the Tactical View hides: GpuTerrain#byReference): its packed
         * caches are packed again without it then, ahead of its fall, or as it is taken where nothing named it.
         */
        void cacheProps(Predicate<Coords> falling, Predicate<Coords> named, java.util.function.ToIntFunction<Coords> keys,
              float now, float duration) {
            levelsStale = levelsFiner = false;
            if (cutaways.isEmpty()) {
                cacheDecorations();
                return;
            }
            Set<Coords> apart = apart(falling, named);
            if (!apart.equals(unpacked)) {
                unpacked = apart;
                GpuPropBatch.disposeMeshes(shadowPropRenderables);
            }
            if (shadowPropRenderables.isEmpty()) {
                cacheProps(shadowPropRenderables);
                opaqueMaterials(shadowPropRenderables);
            }
            // These snapshots contain transforms and mesh ranges only; module geometry is never merged per building.
            // A taken structure stays in them: its passes hide it by its hex's key, the colour and depth passes from its
            // pieces' coming on, the shadow map from their first move (GpuTerrain#syncHidden).
            List<ModelInstance> shared = new ArrayList<>(), shells = new ArrayList<>();
            // Each shared instance's hex, for its parts' keys.
            List<Coords> sharedAt = new ArrayList<>();
            for (Prop prop : cutaways) {
                if (!shares(prop)) { continue; }
                shared.add(prop.instance);
                sharedAt.add(prop.coords());
                if (prop.building == null) { shells.add(prop.instance); }
            }
            // The ground map reads a structure of its own model among the objects, packed or not.
            shellParts = GpuTerrainDepth.snapshot(shells);
            opaqueMaterials(shellParts);
            sharedShadows.clear();
            sharedShadowsRevision++;
            IntArray owners = new IntArray();
            sharedShadows.addAll(GpuTerrainDepth.snapshot(shared, owners));
            opaqueMaterials(sharedShadows);
            sharedShadowKeys = keys(owners, sharedAt, keys);
            shareProps(keys, now, duration);
            // After the snapshots: a kit structure's fading texels go at the levels they draw (#cacheDecorations).
            cacheDecorations();
        }

        /** Whether its snapshots draw this one of its {@link #cutaways} by reference: a kit's, or one about to fall. */
        private boolean shares(Prop prop) {
            return TerrainFalls.structure(prop) && (prop.building != null || unpacked.contains(prop.coords()));
        }

        /**
         * Whether its placed objects' list dissolves this prop's change of level: an authored building whose level
         * follows the zoom, shown and not previewed (one about to fall holds its level in the snapshots).
         */
        private boolean objectDissolves(Prop prop) {
            return prop.dissolvingObject() && !prop.standing() && !prop.route() && !shares(prop)
                  && prop.previewInstance == null;
        }

        /** Its placed objects' levels for its next lists, taken at {@code now} over {@code duration} (#shareProps). */
        void dissolveObjects(float now, float duration) {
            for (Prop prop : cutaways) {
                if (objectDissolves(prop)) { dissolveObject(prop, now, duration); }
            }
        }

        private void dissolveObject(Prop prop, float now, float duration) {
            float began = prop.dissolve(now, duration);
            if (began != 0) { levelsSettle = Math.max(levelsSettle, began + duration); }
        }

        /**
         * The snapshots its colour pass draws: its shared props at their levels, and the interior floors of the
         * buildings that stand open (sharedProps); and the levels its props dissolve from (leavingProps), which no
         * shadow draws. A prop whose level changed since the last snapshots dissolves from the one they drew over
         * {@code duration} seconds of the clock from {@code now} (Prop#dissolve); meanwhile all its shared parts draw
         * in the dissolve's groups, in their order (GpuIndirectInstances#list). New arrays each time: a list finds a
         * changed snapshot by its identity (GpuTerrain#indirectShared).
         */
        void shareProps(java.util.function.ToIntFunction<Coords> keys, float now, float duration) {
            Listed shared = new Listed(), leaving = new Listed();
            levelsSettle = 0;
            for (Prop prop : cutaways) {
                if (!shares(prop)) {
                    if (objectDissolves(prop)) { dissolveObject(prop, now, duration); } else { prop.unlist(); }
                } else { list(prop, shared, leaving, now, duration); }
            }
            // Every open building's floors draw from their own meshes, a kit's and an authored one's alike: none is
            // packed.
            for (Prop prop : cutaways) {
                if (prop.floors) { list(prop, shared, leaving, now, duration); }
            }
            IntArray owners = new IntArray();
            sharedProps = GpuTerrainDepth.snapshot(shared.instances(), owners);
            // Stable, opaque material keys for the instancing cache.
            opaqueMaterials(sharedProps);
            sharedPropKeys = keys(owners, shared.at(), keys);
            sharedPropDissolves = shared.dissolves(owners);
            leavingProps = GpuTerrainDepth.snapshot(leaving.instances(), owners);
            opaqueMaterials(leavingProps);
            leavingKeys = keys(owners, leaving.at(), keys);
            leavingDissolves = leaving.dissolves(owners);
            if (leavingProps.isEmpty()) {
                GpuIndirectInstances.release(indirectLeaving);
                indirectLeaving = null;
            }
        }

        /**
         * A prop in the snapshots at its level, and at the one it dissolves from, positive and negative (Prop#dissolve). A
         * kit's parts go into the dissolve's groups while any of the chunk's dissolve, so that they keep their mutual draw
         * order; another's (an interior, a shell about to fall: no level to dissolve, no dissolving program prepared)
         * stay at rest (NaN, GpuIndirectInstances#list).
         */
        private void list(Prop prop, Listed shared, Listed leaving, float now, float duration) {
            // Only a kit's level dissolves: another's (a shell about to fall holds its level) would have no program for it.
            float began = prop.dissolve(now, prop.building != null ? duration : 0);
            shared.add(prop.instance, prop.coords(), prop.building != null ? began : Float.NaN);
            if (began == 0) { return; }
            leaving.add(prop.leaving, prop.coords(), -began);
            levelsSettle = Math.max(levelsSettle, began + duration);
        }

        /** Instances a snapshot draws, in order, each with its hex and its dissolve's start (Prop#dissolve). */
        private record Listed(List<ModelInstance> instances, List<Coords> at, FloatArray began) {
            Listed() { this(new ArrayList<>(), new ArrayList<>(), new FloatArray()); }

            void add(ModelInstance instance, Coords coords, float start) {
                instances.add(instance);
                at.add(coords);
                began.add(start);
            }

            /** Each part's dissolve start, by its instance's index ({@code owners}); null where none dissolves. */
            FloatArray dissolves(IntArray owners) {
                boolean any = false;
                for (int i = 0; i < began.size && !any; i++) { any = began.get(i) != 0 && !Float.isNaN(began.get(i)); }
                if (!any) { return null; }
                FloatArray result = new FloatArray(owners.size);
                for (int i = 0; i < owners.size; i++) { result.add(began.get(owners.get(i))); }
                return result;
            }
        }

        /**
         * Fills the plain tree stand from the chunk's standing trees at their drawn poses, so an editor preview moves its
         * trees; its lists are written again from it (GpuTreeInstances#list).
         */
        void restand(Predicate<Matrix4> felled) {
            stand.clear();
            standFelled = felled(felled);
            for (int i = 0; i < props.size(); i++) {
                Prop prop = props.get(i);
                // A blast's felled trees fall from their own stand (GpuDestruction).
                if (!prop.scatter && prop.standing() && !standFelled.get(i)) {
                    stand.add(prop.treeAsset, prop.instance().transform, prop.treeDiameter);
                }
            }
        }

        /**
         * {@link #restand}, where the falls changed which of its trees are felled; else its stand and its lists stay as
         * they are: a strike's commit had every chunk's tree lists written again.
         */
        void refell(Predicate<Matrix4> felled) {
            if (!felled(felled).equals(standFelled)) { restand(felled); }
        }

        /** Its standing trees that are felled, by their index among its props. */
        private java.util.BitSet felled(Predicate<Matrix4> felled) {
            java.util.BitSet result = new java.util.BitSet();
            for (int i = 0; i < props.size(); i++) {
                Prop prop = props.get(i);
                if (!prop.scatter && prop.standing() && felled.test(prop.instance().transform)) { result.set(i); }
            }
            return result;
        }

        /**
         * Placed objects, in every view: their parts borrow the shared asset meshes and draw instanced, so changing a
         * transform never repacks a static terrain mesh and a preview pose only changes this snapshot's transforms, which
         * each pass gathers again. Plants in the stand are drawn there. Route markers are cached with the chunk instead.
         */
        void cacheDecorations() {
            translucentParts.clear();
            translucentSolids.clear();
            translucentOwners.clear();
            fadeParts.clear();
            fadeOwners.clear();
            fadeInstanced.clear();
            decorationRenderables.clear();
            decorationsRevision++;
            looseDecorations.clear();
            decorationOwners.clear();
            looseOwners.clear();
            // Routes commit with their chunk. Dragging another object must not repack them.
            if (routeRenderables.isEmpty() && props.stream().anyMatch(Prop::route)) {
                GpuPropBatch.cache(routeRenderables, builder -> {
                    for (Prop prop : props) {
                        if (prop.route()) { builder.add(prop.instance()); }
                    }
                });
                opaqueMaterials(routeRenderables);
            }
            FloatArray fades = new FloatArray();
            for (Prop prop : props) {
                if (prop.fades && !prop.standing() && !prop.route()) {
                    // A kit structure's at the level its snapshots draw, and at the one it dissolves from (#shareProps):
                    // only those in a dissolve's groups (additive, they need no draw order); NaN keeps the others at rest.
                    boolean listed = prop.previewInstance == null && prop.listed != null;
                    boolean leaving = listed && prop.leaving != null;
                    addFades(prop, listed ? prop.listed : prop.instance(), leaving ? prop.began : Float.NaN, fades);
                    if (leaving) { addFades(prop, prop.leaving, -prop.began, fades); }
                }
                if (!loose(prop) || prop.standing() || prop.route()) { continue; }
                // One snapshot per object: each part keeps its object, whose size class and pin every pass tests.
                Array<Renderable> parts = GpuTerrainDepth.snapshot(List.of(prop.instance()));
                for (Renderable part : parts) {
                    if (prop.translucent && (blended(part.material) || GpuCrystalTransmission.ruby(part.material))) {
                        translucentParts.add(part);
                        translucentOwners.add(prop);
                        var solid = new Renderable().set(part);
                        var one = new Array<Renderable>();
                        one.add(solid);
                        opaqueMaterials(one);
                        translucentSolids.add(solid);
                        continue;
                    }
                    var one = new Array<Renderable>();
                    one.add(part);
                    opaqueMaterials(one);
                    boolean instanced = !isFlag(prop) && GpuTreeInstances.instanceable(part.worldTransform) && instancedShader(part.material);
                    // An instanced mirror image keeps its model's culling: its batch flips the front face instead.
                    if (instanced) { culling(prop.instance().model, part.material, false); }
                    (instanced ? decorationRenderables : looseDecorations).add(part);
                    (instanced ? decorationOwners : looseOwners).add(prop);
                }
            }
            boolean dissolving = false;
            for (int i = 0; i < fades.size && !dissolving; i++) { dissolving = !Float.isNaN(fades.get(i)); }
            fadeDissolves = dissolving ? fades : null;
            // A placed object dissolving between levels (#dissolveObjects) draws both in its list's dissolve groups:
            // the level it takes, beside a copy at rest that only the shadows draw, and the one it leaves, which no
            // shadow draws.
            this.dissolving = null;
            for (Prop prop : cutaways) {
                if (objectDissolves(prop) && prop.leaving != null) {
                    this.dissolving = new Dissolving(new Array<>(), new Array<>(), new FloatArray(),
                          new java.util.BitSet());
                    break;
                }
            }
            if (this.dissolving == null) { return; }
            for (int i = 0; i < decorationRenderables.size; i++) {
                Prop owner = decorationOwners.get(i);
                boolean leaves = objectDissolves(owner) && owner.leaving != null;
                if (leaves) { this.dissolving.add(decorationRenderables.get(i), owner, Float.NaN, true); }
                this.dissolving.add(decorationRenderables.get(i), owner, leaves ? owner.began : Float.NaN, false);
            }
            for (Prop prop : cutaways) {
                if (!objectDissolves(prop) || prop.leaving == null || isFlag(prop)) { continue; }
                for (Renderable part : GpuTerrainDepth.snapshot(List.of(prop.leaving))) {
                    var one = new Array<Renderable>();
                    one.add(part);
                    opaqueMaterials(one);
                    if (!GpuTreeInstances.instanceable(part.worldTransform) || !instancedShader(part.material)) {
                        continue;
                    }
                    culling(prop.leaving.model, part.material, false);
                    this.dissolving.add(part, prop, -prop.began, false);
                }
            }
        }

        /** A prop's fading texels at a level, each with its dissolve's start ({@code began}, Prop#dissolve). */
        private void addFades(Prop prop, ModelInstance level, float began, FloatArray dissolves) {
            for (Renderable part : GpuTerrainDepth.snapshot(List.of(level))) {
                if (!GpuCutoutFade.fades(part.material)) { continue; }
                part.material = GpuCutoutFade.fadeMaterial(part.material);
                if (GpuTreeInstances.instanceable(part.worldTransform) && instancedShader(part.material)) {
                    culling(level.model, part.material, false);
                    fadeInstanced.set(fadeParts.size);
                }
                fadeParts.add(part);
                fadeOwners.add(prop);
                dissolves.add(began);
            }
        }

        /** Each part's key: that of the hex of the instance it came from ({@code owners}, its index among {@code at}). */
        private static IntArray keys(IntArray owners, List<Coords> at, java.util.function.ToIntFunction<Coords> keys) {
            IntArray result = new IntArray(owners.size);
            for (int i = 0; i < owners.size; i++) { result.add(keys.applyAsInt(at.get(owners.get(i)))); }
            return result;
        }

        /**
         * Whether its packed caches hold this one of its {@link #cutaways} (#cacheProps(Array)): not a placed
         * object, glass, rubble under a fall, a kit's part, a floor, nor a structure drawn by reference ahead of its fall.
         */
        boolean packs(Prop prop) {
            return !loose(prop) && prop.building == null && !prop.floors
                  && !(unpacked.contains(prop.coords()) && TerrainFalls.structure(prop)) && !prop.cachedPlant;
        }

        /**
         * Whether its parts draw as an object's, part by part ({@link #cacheDecorations}), never in the packed prop
         * caches: a placed object, glass, and rubble under a fall ({@link #apart}), which its fall hides until it has
         * risen (TerrainFalls#hides).
         */
        boolean loose(Prop prop) {
            return prop.decorationFeature != null || prop.translucent || prop.rubble && unpacked.contains(prop.coords());
        }

        private static void opaqueMaterials(Array<Renderable> renderables) {
            // One copy a drawn material, shared by the parts that draw it, which hashes once: the instanced paths look each
            // part up by its material, and a city's snapshot of 130,000 parts holds a few thousand materials.
            Map<Material, Material> copies = new IdentityHashMap<>();
            for (Renderable renderable : renderables) {
                renderable.material = copies.computeIfAbsent(renderable.material, drawn -> {
                    Material copy = new GpuFixedMaterial(drawn);
                    opaque(copy);
                    return copy;
                });
                // Keep authored culling, including the reversed winding of mirrored native placements.
            }
        }

        /** The hexes whose structures drawn from models of their own, and whose rubble, are not packed ({@link #apart}). */
        private Set<Coords> unpacked = Set.of();

        /**
         * The hexes whose props leave the packed pages: those of the structures of models of their own that are falling,
         * or about to, or hidden ({@code named}); and those of the rubble under a fall, which draws apart
         * ({@link #loose}), and stays apart until the last such fall of the chunk is over: the chunk then packs once
         * for them all.
         */
        private Set<Coords> apart(Predicate<Coords> falling, Predicate<Coords> named) {
            Set<Coords> apart = new HashSet<>();
            boolean rubbleFalling = false;
            for (Prop prop : cutaways) {
                if (prop.building == null && TerrainFalls.structure(prop)
                      && (falling.test(prop.coords()) || named.test(prop.coords()))) { apart.add(prop.coords()); }
                rubbleFalling |= prop.rubble && falling.test(prop.coords());
            }
            if (rubbleFalling) {
                for (Prop prop : cutaways) {
                    if (prop.rubble && (falling.test(prop.coords()) || unpacked.contains(prop.coords()))) {
                        apart.add(prop.coords());
                    }
                }
            }
            return apart;
        }

        /**
         * Whether the falls as they are now change the snapshots {@link #cacheProps} makes, where a taken structure stays
         * in them, hidden by its hex's key: only which structures of models of their own leave the packed pages.
         */
        boolean fallsChange(Predicate<Coords> falling, Predicate<Coords> named) {
            return !apart(falling, named).equals(unpacked);
        }

        /** Those of them standing, among the shared parts (#cacheProps). */
        Array<Renderable> shellParts = new Array<>();
        /** The list of its plants it draws, owned by the terrain (GpuTerrain#plantCaches). */
        PlantCache plantCache;
        /** Only while this chunk is switching lists. Both caches own their geometry until the dissolve ends. */
        PlantDissolve plantDissolve;
        /**
         * Its plants are no longer that list's (other levels, or the list is the version before's), and it waits for
         * theirs (GpuTerrain#takePlants).
         */
        boolean plantsChanged, plantsWaiting;
        /** Its plants: how many (-1 not counted yet), the first (their level is the chunk's), their places' keys (#takePlants). */
        int plantCount = -1;
        Prop firstPlant;
        List<String> plantPlaces;
        /** The key of the pipework job it waits for (GpuTerrain#plantJobs), and its distance from the focus (#nearPipes). */
        List<PlantPlace> plantJob;
        double plantFocus;

        /** Counts its plants once (its cutaways never change). */
        int plants() {
            if (plantCount < 0) {
                plantCount = 0;
                List<String> places = new ArrayList<>();
                for (Prop prop : cutaways) {
                    if (!prop.cachedPlant) { continue; }
                    if (firstPlant == null) { firstPlant = prop; }
                    places.add(Arrays.toString(prop.instance.transform.val));
                    plantCount++;
                }
                plantPlaces = List.copyOf(places);
            }
            return plantCount;
        }

        /** Placed objects are never packed: {@link #cacheDecorations} draws them. Nor are structures about to fall. */
        private void cacheProps(Array<Renderable> destination) {
            GpuPropBatch.cache(destination, builder -> {
                for (Prop prop : cutaways) {
                    if (packs(prop)) { builder.add(prop.instance()); }
                }
            });
        }

        @Override
        public void dispose() {
            GpuPropBatch.disposeMeshes(routeRenderables);
            GpuPropBatch.disposeMeshes(shadowPropRenderables);
            for (List<ModelInstance> layer : List.of(scatter, authoredPaint, vegetation)) {
                layer.forEach(instance -> instance.model.dispose());
            }
            if (ground != null) { ground.dispose(); ground = null; }
            for (GpuIndirectInstances.Instances list : new GpuIndirectInstances.Instances[] { indirectShared, indirectShadows,
                  indirectDecorations, standList, scatterList, standShadows, standFades, scatterFades, fadeList,
                  indirectLeaving }) {
                GpuIndirectInstances.release(list);
            }
        }
    }

    /** Blocking convenience for offline fixtures; uses the same preparation and installation path as the view. */
    void update(BoardScene scene) {
        update(scene, null);
        // Like the loading stage, wait for the load's family programs too: fixtures draw what a game shows.
        while (busy() || familiesPending()) {
            refine(null);
            if (busy() || familiesPending()) { java.util.concurrent.locks.LockSupport.parkNanos(1_000_000); }
        }
    }

    /** Request only the latest rendering snapshot. Game state and commands remain owned by the source. */
    void update(BoardScene scene, Camera camera) {
        update(scene, camera, true);
    }

    void update(BoardScene scene, Camera camera, boolean reveal) {
        revealTerrain = reveal;
        // Part of every program's key: the editor keeps it, as it keeps the biome stage below, or the first crystal in a
        // stroke or a palette card links every program again. Without a crystal its programs read no transmission. A
        // board that had crystals keeps it too (boardChanged): an attack that destroys its last ones links nothing.
        if (crystalTiles != scene.tiles()) {
            crystalTiles = scene.tiles();
            crystals |= scene.tiles().stream().flatMap(tile -> tile.features().stream())
                  .anyMatch(feature -> feature.asset().startsWith("crystal/"));
        }
        environmentLighting.crystals = (crystalStage != null ? crystalStage : editable || crystals) ? crystalTransmission : null;
        if (lifts != null && !lifts.ending) { scene = scene.withTiles(lifts.lowered(scene)); }
        boolean weightless = gravity == 0;
        if (vacuum || weightless) {
            if (lunarSource != scene.tiles() || lunarWeightless != weightless) {
                // A hex whose captured tile is the same instance keeps its airless tile, so every identity shortcut
                // after this (scatter, the game's ground history, chunk reuse) sees an unchanged hex as unchanged.
                List<BoardScene.Tile> source = scene.tiles(), before = lunarSource, kept = lunarTiles;
                boolean reuse = before != null && lunarWeightless == weightless && before.size() == source.size();
                List<BoardScene.Tile> airless = new ArrayList<>(source.size());
                for (int index = 0; index < source.size(); index++) {
                    BoardScene.Tile tile = source.get(index);
                    airless.add(reuse && before.get(index) == tile ? kept.get(index) : tile.lunar(weightless));
                }
                lunarTiles = List.copyOf(airless);
                lunarSource = scene.tiles();
                lunarWeightless = weightless;
            }
            scene = scene.withTiles(lunarTiles);
        } else {
            lunarSource = null;
            lunarTiles = null;
        }
        if (scatterSource != scene.tiles() || scatterBoardId != scene.boardId()
              || scatterScorchRevision != groundDamage.scorchRevision()) {
            // A hex cleared before keeps its cleared tile while its captured tile is the same instance: a blast marks
            // hexes over several frames, and each of those lists must show the others as unchanged.
            List<BoardScene.Tile> source = scene.tiles(), before = scatterSource, kept = scatterTiles;
            boolean reuse = before != null && kept != null && scatterBoardId == scene.boardId()
                  && before.size() == source.size();
            List<BoardScene.Tile> cleared = new ArrayList<>(source.size());
            boolean changed = false;
            for (int index = 0; index < source.size(); index++) {
                BoardScene.Tile tile = source.get(index);
                if (!groundDamage.scorched(scene, tile)) { cleared.add(tile); }
                else if (reuse && before.get(index) == tile && kept.get(index) != tile) { cleared.add(kept.get(index)); }
                else { cleared.add(tile.withoutGroundCover(GpuGroundDamage.authoredScorch(scene, tile))); }
                changed |= cleared.getLast() != tile;
            }
            scatterSource = scene.tiles();
            scatterBoardId = scene.boardId();
            scatterScorchRevision = groundDamage.scorchRevision();
            // Nothing cleared keeps the source's own list: what compares tile lists by identity sees no change.
            scatterTiles = changed ? List.copyOf(cleared) : source;
        }
        scene = scene.withTiles(scatterTiles);
        TerrainSettings settings = TerrainSettings.capture(switches);
        if (editable) {
            planting = null;
            // One ground per tile list, whatever scene object shows it: its fit and grades are computed once.
            editorGround = BoardGround.of(editorGround, scene.tiles());
            scene = scene.withGround(editorGround);
        } else {
            scene = boardState.update(scene, settings);
            planting = boardState.planting();
        }
        BoardScene target = requested == null ? coverScene : requested.scene();
        TerrainSettings targetSettings = requested == null ? installedSettings : requested.settings();
        boolean targetColumns = requested == null ? installedColumns : requested.columns();
        boolean targetTessellated = requested == null ? installedTessellation : requested.tessellated();
        if (target == null || !sameBoard(target, scene) || !sameTerrain(target.tiles(), scene.tiles(), columns)
              || !sameSettings(targetSettings, settings) || targetColumns != columns
              || targetTessellated != tessellation
              || targetSettings.geometry().unitScale() != settings.geometry().unitScale()
                    && scene.tiles().stream().anyMatch(GpuTerrain::hasLimb)) {
            // Coalesce continuous painting into one latest snapshot without starving the build already underway.
            // Board/geometry-setting and graphics changes still cancel work whose result no longer applies.
            // In play, on a board already shown, a change that follows another while its rebuild still prepares (a
            // strike's scorch, a frame after its hexes) joins it: that rebuild, with no chunk built yet, starts over
            // for both, once, instead of two rebuilds and two commits in a row.
            boolean joins = !editable && coverScene != null && rebuild != null && rebuild.plan == null
                  && rebuild.request.generation() == meshGeneration && meshGeneration != joinedGeneration;
            if (requested == null || joins || !sameBoard(target, scene) || !sameSettings(targetSettings, settings)
                  || targetColumns != columns || targetTessellated != tessellation) { meshGeneration++; }
            if (joins) { joinedGeneration = meshGeneration; }
            // These show the loading stage: their family programs build behind it. Edits keep the built ones.
            if (target == null || !sameBoard(target, scene) || !sameSettings(targetSettings, settings)
                  || targetColumns != columns || targetTessellated != tessellation) {
                startFamilySession();
                curvedFamilies.clear();
                // Its models decode on the common pool while the board prepares, before the chunk builds draw them. A new
                // board's report lists what it draws as marked boxes (GpuAssets#takeMissing); a graphics switch adds none.
                if (!borrowedAssets) {
                    assets.prepareModels(featureModels(scene));
                    if (target == null || !sameBoard(target, scene)) { assets.newBoard(scene); }
                }
            }
            requested = new Request(meshGeneration, scene, settings, columns, tessellation);
            // Before anything prepares for it: whether its programs compile the biome stage.
            GpuBiomeSurface.mark(environment, biomeStage(scene));
            GpuEnvironmentLighting.required(environment).cellWalls = cellWallStage(scene);
            GpuEnvironmentLighting.required(environment).canopy = canopyStage(scene);
            retiredChunks.addAll(detailCache.values());
            detailCache.clear();
            // The kept far levels (farCache) wait for this request's plan, which retires those it builds again.
        } else if (requested == null) {
            try (TerrainSettings.Scope ignored = TerrainSettings.use(settings)) {
                tiles = scene.tiles();
                coverScene = scene;
                GpuBiomeSurface.mark(environment, biomeStage(scene));
                GpuEnvironmentLighting.required(environment).cellWalls = cellWallStage(scene);
                GpuEnvironmentLighting.required(environment).canopy = canopyStage(scene);
                installedSettings = settings;
                if (!Objects.equals(light, scene.light())) { updateLight(scene.light()); }
            }
        }
    }

    /** Whether this board's programs compile the biome stage: the warm-up's choice, else the editor's or the board's. */
    private boolean biomeStage(BoardScene scene) {
        return biomeStage != null ? biomeStage : editable || biomesActive(scene);
    }

    /**
     * Whether this board's generic ground programs compile the walls read in cells (GpuEnvironmentLighting.cellWalls):
     * a family that reads so is on the board (no game turns a hex into one), or the editor may paint one. Asked every
     * frame of a list that changes only with the scene.
     */
    private boolean cellWallStage(BoardScene scene) {
        if (editable) { return true; }
        if (cellWallTiles != scene.tiles()) {
            cellWallTiles = scene.tiles();
            cellWallsPresent = false;
            for (BoardScene.Tile tile : cellWallTiles) {
                if (GroundFamilies.cellWalls(tile.surface())) {
                    cellWallsPresent = true;
                    break;
                }
            }
        }
        return cellWallsPresent;
    }

    /**
     * A sculpt program's rule kinds: its families' rows' ({@code rows} -1: a generic program, every family), a generic
     * program's without the walls read in cells where its board has none.
     */
    private int groundKinds(int rows, Renderable renderable) {
        int kinds = GroundFamilies.kinds(rows, FLOORS, finishFamilies());
        var lighting = GpuEnvironmentLighting.of(renderable.environment);
        return rows == -1 && lighting != null && !lighting.cellWalls ? GroundFamilies.withoutWallCells(kinds) : kinds;
    }

    /** GpuBiomeSurface.active for these tiles, asked every frame of a list that changes only with the scene. */
    private boolean biomesActive(BoardScene scene) {
        if (biomeTiles != scene.tiles()) {
            biomeTiles = scene.tiles();
            biomesActive = GpuBiomeSurface.active(scene);
        }
        return biomesActive;
    }

    /**
     * The models {@code scene}'s features may draw (collectFeatures): not scatter (but fungus), boulders, rough ground,
     * shafts or decals.
     */
    private static java.util.Set<String> featureModels(BoardScene scene) {
        java.util.Set<String> names = new java.util.LinkedHashSet<>();
        for (BoardScene.Tile tile : scene.tiles()) {
            // What comes down leaves rubble: the load links its program from this pile (ChunkBuild#finish).
            if (BoardScene.TileTransition.structure(tile)) { names.add(RUBBLE_PILE); }
            for (BoardScene.Feature feature : tile.features()) {
                var kind = feature.kind();
                if (kind == BoardScene.FeatureKind.SCATTER && !BoardFungus.asset(feature.asset())
                      || kind == BoardScene.FeatureKind.BOULDER || kind == BoardScene.FeatureKind.ROUGH
                      || kind == BoardScene.FeatureKind.SHAFT
                      || feature.decoration() != null && feature.decoration().kind().equals("decal")) { continue; }
                names.add(feature.asset());
            }
        }
        return names;
    }

    private boolean materialsReady() { return terrainMaterialsReady && sameMaterialConfiguration(); }

    /**
     * Whether the warm-up last prepared for this lighting configuration: then at most an edit's new materials still link,
     * and the board stays shown (ready).
     */
    private boolean sameMaterialConfiguration() {
        return terrainMaterialEnvironment == environment.getMask()
              && terrainMaterialFlags == environmentLighting.flags()
              && terrainMaterialShadows == (environment.shadowMap != null);
    }

    /**
     * An edit's rebuild is complete but some program its new materials need still links, or a structure it removes is
     * still being cut into the pieces that take its place as it commits: it waits to commit.
     */
    private boolean awaitingLinks() {
        return rebuild != null && rebuild.plan != null && rebuild.remaining.isEmpty()
              && (!familySession && !materialsReady() || falls.cutting());
    }

    /** An edit still builds or waits for its programs: the board shows the terrain from before it. */
    boolean editPending() { return requested != null || rebuild != null; }

    boolean busy() {
        return requested != null || rebuild != null || detailJob != null || !pending.isEmpty() || scanDue
              || coverScene != null && !materialsReady();
    }

    /** The loading stage (ready, buildProgress) waits for a session's family programs; busy does not, nor tests. */
    private void startFamilySession() { familySession = true; }

    /** Whether the load's family programs still build: the loading stage waits for them (ready), busy does not. */
    boolean familiesPending() { return familySession && familyPrograms.pending() > 0; }

    /** Family programs build after the session's chunks and generic programs (refine). */
    private boolean buildingFamilies() {
        return familySession && requested == null && rebuild == null && materialsReady();
    }

    /**
     * The installed terrain shows {@code scene}'s board in the wanted graphics: a switch either way shows the loading
     * stage. Programs that only an edit's or a closer view's new materials need link while the board shows: the edit
     * commits once they are linked (awaitingLinks), a closer view's draws wait for them (GpuShaderProvider).
     */
    boolean ready(BoardScene scene) {
        return (materialsReady() || !familySession && sameMaterialConfiguration()) && coverScene != null
              && sameBoard(coverScene, scene) && installedColumns == columns && atlasColumns == columns
              && installedTessellation == tessellation && !familiesPending();
    }

    /** The models that could not load and draw as marked boxes, not yet reported, each with why (GpuAssets#takeMissing). */
    Map<String, String> takeMissingAssets() { return assets.takeMissing(); }

    int buildProgress() {
        if (requested == null) { return materialsReady() && !familiesPending() ? -1 : 100; }
        if (rebuild == null || rebuild.request != requested || rebuild.plan == null) { return 0; }
        return 100 * rebuild.replacements.size() / Math.max(1, rebuild.remaining.size() + rebuild.replacements.size());
    }

    /**
     * The loading stage's shader bar: the programs linked of those this load needs so far. The generic programs and
     * their depth twins come from the warm-up's last poll; once the family programs build, their ready and pending
     * counts are added (pending includes one the provider already holds, adopted at once). Counting them only then
     * keeps the bar from standing still through the chunk build, when they may all load from the cache.
     */
    TerrainLoadProgress.Shaders shaderProgress() {
        boolean families = buildingFamilies();
        int ready = families ? familyPrograms.ready().size() : 0;
        int pending = families ? familyPrograms.pending() : 0;
        return new TerrainLoadProgress.Shaders(terrainProgramsLinked + ready, terrainPrograms + ready + pending);
    }

    /** Read on the GL thread; each worker contributes one coherent, non-authoritative progress snapshot. */
    List<TerrainLoadProgress.Status> buildDetails() {
        if (requested == null || rebuild == null || rebuild.request.generation() != requested.generation()) {
            return List.of();
        }
        List<DetailJob> jobs = new ArrayList<>(pending);
        if (detailJob != null && detailJob.rebuilding()) { jobs.add(detailJob); }
        if (jobs.isEmpty()) { return List.of(new TerrainLoadProgress.Status(0, 0, rebuild.progress.snapshot())); }
        BoardScene scene = rebuild.request.scene();
        int columns = (scene.width() + CHUNK_SIZE - 1) / CHUNK_SIZE;
        int rows = (scene.height() + CHUNK_SIZE - 1) / CHUNK_SIZE;
        return jobs.stream().filter(job -> job.generation() == requested.generation())
              .map(job -> new TerrainLoadProgress.Status(TerrainLoadProgress.displayIndex(job.index(), columns, rows) + 1,
                    columns * rows, job.progress().snapshot()))
              .sorted(Comparator.comparingInt(TerrainLoadProgress.Status::section)).toList();
    }

    /** Presentation only: derive cell colors from the current request's existing chunk ownership. */
    TerrainLoadProgress.Sections buildSections() {
        BoardScene scene = requested == null ? coverScene : requested.scene();
        if (scene == null) { return TerrainLoadProgress.Sections.EMPTY; }
        int columns = (scene.width() + CHUNK_SIZE - 1) / CHUNK_SIZE;
        int rows = (scene.height() + CHUNK_SIZE - 1) / CHUNK_SIZE;
        boolean current = requested != null && rebuild != null
              && rebuild.request.generation() == requested.generation() && rebuild.plan != null;
        List<TerrainLoadProgress.SectionState> states = new ArrayList<>(columns * rows);
        for (int index = 0; index < columns * rows; index++) {
            var state = TerrainLoadProgress.SectionState.WAITING;
            if (requested == null || current && !rebuild.remaining.contains(index)) {
                state = TerrainLoadProgress.SectionState.READY;
            } else if (current && rebuild.started.contains(index)) {
                state = TerrainLoadProgress.SectionState.LOADING;
            }
            states.add(state);
        }
        return new TerrainLoadProgress.Sections(columns, rows, states);
    }

    /** A different board must not remain selectable while its replacement is being prepared. */
    void boardChanged() {
        surfaceScars.dispose();
        groundDamage.dispose();
        clearCollapses();
        coverScene = null;
        planting = null;
        crystalTiles = null;
        crystals = false;
        canopyTiles = null;
        canopyPresent = false;
        lunarSource = null;
        lunarTiles = null;
        scatterSource = null;
        scatterTiles = null;
        requested = null;
        meshGeneration++;
    }

    /** Only terrain presentation waits for publication; units, commands and the source's game state remain current. */
    BoardScene presentation(BoardScene scene) {
        return ready(scene) ? scene.withTiles(tiles).withGround(coverScene.ground()) : scene;
    }

    TerrainSettings settings() { return installedSettings; }

    GpuGroundDamage groundDamage() { return groundDamage; }
    GpuSurfaceScars surfaceScars() { return surfaceScars; }
    static boolean sculpted(Material material) { return material.has(Sculpt.TYPE); }

    /** Static opaque sculpt scatter can share a page; exclude dynamic masks, ice and liquid additions. */
    static boolean batchableSculpt(Material material) {
        return material.getMask() == (TextureAttribute.Diffuse | IntAttribute.CullFace | Sculpt.TYPE
              | Ground.TYPE | SculptTiles.TYPE | SculptLayers.TYPE);
    }

    /** Ages Ground Zero's glow by these blast seconds (GpuArtilleryBlast#advance). */
    void advanceScorch(float seconds) { groundDamage.advance(seconds); }

    /** A nuclear blast's scorch over its blast area (GpuGroundDamage.scorch). */
    void scorch(BoardScene scene, GpuGroundDamage.Scorch scorch) {
        groundDamage.update(scene);
        groundDamage.scorch(scorch);
    }

    void impact(BoardScene scene, GpuGroundDamage.Impact impact) {
        groundDamage.update(scene);
        surfaceScars.update(scene);
        groundDamage.impact(scene, impact, this::tacticalSurface, surfaceScars::add);
    }

    /**
     * The compact ground's table at its binding, uploaded once a finish table (an asset load): the families' layers and
     * repeats from the sculpt materials, the river bank's and level bedrock's as the evaluator reads them (u_bankMaterials,
     * u_flatRock).
     */
    private void bindGroundFamilies() {
        var finishes = assets.finishArrays(FINISHES, SCULPT_LAYERS.size());
        groundFamilies.bind(finishes, groundFamilies.uploaded(finishes) ? null : GroundFamilies.table(SCULPT_LAYERS,
              SCULPT_MATERIALS, FLOORS, assets::sculptTile, finishes.surface(), "temperate-bank", "dirt-debris",
              "temperate-cliff", "rock-ground"));
    }

    /**
     * Whether combat scars show. On before the board builds (games), it also prepares the plain programs of the objects
     * drawn instanced, with which their scar patches draw (GpuSurfaceScars); a patch on the terrain draws with its
     * receiver's sculpt program. Off where combat cannot happen (the editor, previews).
     */
    void setCombatScars(boolean scars) { combatScars = scars; }

    /** Before the board builds: whether the editor changes it (editable). */
    void setEditable(boolean editing) { editable = editing; }

    void setBoardState(GpuBoardState state) {
        if (state != null && state != boardState) {
            if (coverScene != null) { boardChanged(); }
            boardState = state;
        }
    }

    /**
     * The shader warm-up (GpuShaderWarmup) compiles one sample board with the biome stage and crystal transmission or
     * without them, whatever the board holds, for each lighting configuration a game can have. Null follows the board.
     */
    void setLightingStages(Boolean biomes, Boolean crystals) {
        biomeStage = biomes;
        crystalStage = crystals;
    }

    private static boolean sameBoard(BoardScene a, BoardScene b) {
        return a.boardId() == b.boardId() && a.width() == b.width() && a.height() == b.height();
    }

    static boolean sameSettings(TerrainSettings a, TerrainSettings b) {
        if (a == null) { return false; }
        BoardGeometry.Tuning x = a.geometry(), y = b.geometry();
        return x.hexScale() == y.hexScale() && x.levelHeight() == y.levelHeight() && x.gridShade() == y.gridShade()
              && x.transitions() == y.transitions() && x.padding() == y.padding()
              && a.terrainRevision() == b.terrainRevision();
    }

    private void checkBuild(long generation) {
        if (meshGeneration != generation || Thread.currentThread().isInterrupted()) { throw new CancellationException(); }
    }

    private void checkBuild(long generation, AtomicBoolean stale) {
        if (stale.get()) { throw new CancellationException(); }
        checkBuild(generation);
    }

    private UpdatePlan prepareUpdate(Request request, BoardScene beforeScene, float previousFloor,
          BoardConcrete previousCoast, Map<Coords, BoardFlow.Current> previousCurrents,
          Map<GroundSlot, BoardScene.Pixels> previousColors,
          Map<Coords, BoardScene.Pixels> previousScenery, boolean changedTuning, boolean changedLimbScale,
          BoardScene.Pixels incline, BoardScene.Pixels highIncline,
          TerrainLoadProgress progress, Map<Coords, List<BoardDecals.Stamp>> previousPaint) {
        BoardScene scene = request.scene();
        progress.begin("layout", 1);
        long generation = request.generation();
        Map<GroundSlot, BoardScene.Pixels> terrainPixels = new ConcurrentHashMap<>(scene.tiles().size() * 2);
        Map<Coords, BoardScene.Pixels> sceneryPixels = new ConcurrentHashMap<>(scene.tiles().size());
        float nextFloor = BoardGeometry.floor(scene);
        boolean rebuildAll = changedTuning || beforeScene == null || !sameBoard(beforeScene, scene);
        // The recent road masks' keys tell them apart within one set of settings, not the settings a full rebuild may bring.
        if (rebuildAll) { roadMaskData.forget(); }
        boolean retainGround = !editable && !request.columns() && !rebuildAll && !changedLimbScale;
        Set<Coords> groundChanges = new HashSet<>();
        BoardScene groundScene = scene.groundScene();
        BoardScene beforeGround = beforeScene == null ? null : beforeScene.groundScene();
        if (retainGround) {
            for (var tile : groundScene.tiles()) {
                var was = beforeGround.tile(tile.coords());
                if (was == tile) { continue; }
                // A finish alone (black ice) changes its hex's ground material and no form.
                int reach = BoardGround.sameForm(was, tile) ? 0 : editReach(beforeGround, groundScene, tile.coords());
                for (Coords at : tile.coords().allAtDistanceOrLess(reach)) {
                    if (scene.tile(at) != null) { groundChanges.add(at); }
                }
            }
        }
        boolean changedFlow = rebuildAll;
        Map<Coords, BoardFlow.Current> nextCurrents = previousCurrents;
        // The fitted concrete outline reads ground, water, levels, roads and features. An edit that changes none
        // of them keeps the previous fit, and the corner comparison below then has nothing to find.
        boolean refit = rebuildAll || previousCoast == null
              || beforeScene.ground() != scene.ground() && concreteInputsChanged(beforeGround, groundScene);
        BoardConcrete nextCoast = refit ? BoardConcrete.of(scene) : scene.ground().adopt(previousCoast);
        progress.advance();
        progress.begin("changes", scene.tiles().size());
        Set<Coords> changedTiles = new HashSet<>();
        Map<Coords, List<BoardDecals.Stamp>> paint = rebuildAll ? BoardDecals.index(scene) : BoardDecals.update(beforeScene, scene, previousPaint);
        Set<Coords> changedPaint = BoardDecals.changed(previousPaint, paint);
        for (int index = 0; index < scene.tiles().size(); index++) {
            checkBuild(generation);
            BoardScene.Tile tile = scene.tiles().get(index);
            if (!rebuildAll) {
                // The visual floor closes the outside of the board; interior hexes never reach it.
                Coords at = tile.coords();
                if (nextFloor != previousFloor && (at.getX() == 0 || at.getY() == 0
                      || at.getX() == scene.width() - 1 || at.getY() == scene.height() - 1)) {
                    changedTiles.add(at); groundChanges.add(at);
                }
                if (changedLimbScale && hasLimb(tile)) {
                    changedTiles.add(tile.coords());
                }
                BoardScene.Tile before = beforeScene.tiles().get(index);
                // A capture keeps the tile instance of every hex it did not touch; only its fitted concrete
                // corners, which a neighbour's edit can move, still need checking.
                boolean same = before == tile;
                if (!same && (before.blackIce() != tile.blackIce() || before.bare() != tile.bare()
                      || before.barren() != tile.barren() || before.deckMud() != tile.deckMud()
                      || !before.corridor().equals(tile.corridor()) || !before.deckCorridor().equals(tile.deckCorridor())
                      || before.ultraSublevel() != tile.ultraSublevel()
                      || !before.appearance().equals(tile.appearance()))) { changedTiles.add(tile.coords()); }
                // Artwork is recomposed for dirtied chunks only, so a hex whose decal or tileset artwork changed is
                // dirtied here; the atlas comparison that used to notice it now sees just those chunks.
                if (!same && request.columns() && !sameColumnArt(before, tile)) { changedTiles.add(tile.coords()); }
                // Currents run between liquid hexes only (BoardFlow); dry ground changes level without moving them.
                // An author's current is in the water's appearance (BoardFlow#authored).
                changedFlow |= !same && (!before.coords().equals(tile.coords()) || !before.liquid().equals(tile.liquid())
                      || tile.liquid().present() && (before.elevation() != tile.elevation() || before.frozen() != tile.frozen()
                            || megamek.common.board.HexAppearance.current(before.appearance())
                                  != megamek.common.board.HexAppearance.current(tile.appearance())));
                // A dome is fitted to its whole building: a change to one of its hexes refits every hex of it.
                if (!same && before.coords().equals(tile.coords())) {
                    changedTiles.addAll(BoardMultiHexBuilding.domed(beforeScene, before));
                    changedTiles.addAll(BoardMultiHexBuilding.domed(scene, tile));
                    // A neighbour's dome may name this hex as a collapsed one, or take it in now.
                    for (int direction = 0; direction < 6; direction++) {
                        var next = beforeScene.neighbor(before, direction);
                        if (next != null) {
                            changedTiles.addAll(BoardMultiHexBuilding.domed(beforeScene, next));
                            changedTiles.addAll(BoardMultiHexBuilding.domed(scene, scene.tile(next.coords())));
                        }
                    }
                }
                if (!same && !before.coords().equals(tile.coords())) {
                    rebuildAll = true;
                } else {
                    // A water shore reaches the banks and corners it shapes from further out (BoardSurface.Key);
                    // joined landforms also depend on the neighbours' road approaches, two hexes out.
                    boolean shore = !same && (before.elevation() != tile.elevation() || before.waterDepth() != tile.waterDepth()
                          || !before.liquid().equals(tile.liquid()) || before.wayExits() != tile.wayExits()
                          || before.road() != tile.road() || before.roadCuts() != tile.roadCuts() || BoardRoad.singleLane(before) != BoardRoad.singleLane(tile)
                          || before.cliffTopExits() != tile.cliffTopExits() || before.ultraSublevel() != tile.ultraSublevel()
                          || before.surface() != tile.surface()
                          || before.backdrop() != tile.backdrop())
                          || refit && !nextCoast.sameCorners(previousCoast, tile.coords());
                    if (refit && !nextCoast.sameCorners(previousCoast, tile.coords())) { groundChanges.add(at); }
                    if (shore || !same && (before.frozen() != tile.frozen() || before.biome() != tile.biome()
                          || !before.groundCover().equals(tile.groundCover())
                          || BoardWall.family(before) != BoardWall.family(tile)
                          // A structure's exits pick its own and its neighbours' connection pieces (ConnectedKit#reach).
                          || before.cover().exits() != tile.cover().exits()
                          // A single lane's direction turns its own arrows and its neighbours' ramp markings.
                          || !Objects.equals(megamek.common.board.HexAppearance.inbound(before.appearance(), "road"),
                                megamek.common.board.HexAppearance.inbound(tile.appearance(), "road"))
                          || !Objects.equals(megamek.common.board.HexAppearance.exitFrom(before.appearance(), "road"),
                                megamek.common.board.HexAppearance.exitFrom(tile.appearance(), "road"))
                          || !solidFeatures(before).equals(solidFeatures(tile)))) {
                        int reach = shore ? editReach(beforeScene, scene, at) : 2;
                        // A change by a plant reaches the plants' layouts that far (BoardIndustrial#REACH).
                        if (nearPlant(beforeScene, at) || nearPlant(scene, at)) { reach = Math.max(reach, BoardIndustrial.REACH); }
                        if (TerrainField.ON && shore) { reach = Math.max(reach, FieldRoads.reach(beforeScene, scene, at)); }
                        // An edit within a mouth's scree rebuilds that scree's hexes (BoardTunnel#screeHexes).
                        if (TerrainField.ON && shore) {
                            for (Coords c : BoardTunnel.screeHexes(beforeGround, groundScene, at)) {
                                if (scene.tile(c) != null) { changedTiles.add(c); groundChanges.add(c); }
                            }
                        }
                        for (int x = at.getX() - reach; x <= at.getX() + reach; x++) {
                            for (int y = at.getY() - reach - 1; y <= at.getY() + reach + 1; y++) {
                                if (at.distance(x, y) <= reach && scene.tile(new Coords(x, y)) != null) {
                                    changedTiles.add(new Coords(x, y));
                                    if (shore) { groundChanges.add(new Coords(x, y)); }
                                }
                            }
                        }
                    }
                }
            }
            progress.advance();
        }
        if (changedFlow) {
            progress.begin("currents", 1);
            Map<Coords, BoardFlow.Current> next = GpuWaterShader.surfaceCurrents(scene, BoardFlow.calculate(scene));
            // An outlet edit can reverse a distant flat reach, beyond the edited hex's immediate neighbors.
            Set<Coords> affected = new HashSet<>(previousCurrents.keySet());
            affected.addAll(next.keySet());
            for (Coords coords : affected) {
                if (!Objects.equals(previousCurrents.get(coords), next.get(coords))) {
                    changedTiles.add(coords); groundChanges.add(coords);
                    // The water field blends each current into the neighbouring hexes, possibly across a chunk border.
                    for (int direction = 0; direction < 6; direction++) {
                        Coords neighbor = coords.translated(direction);
                        if (scene.tile(neighbor) != null) { changedTiles.add(neighbor); groundChanges.add(neighbor); }
                    }
                }
            }
            nextCurrents = next;
            progress.advance();
        }
        if (!rebuildAll) {
            // An approach edit can change a span's material or natural form beyond the usual terrain edit radius.
            for (var tile : scene.tiles()) {
                var before = beforeScene.tile(tile.coords());
                if (BoardBridge.feature(tile) == null && BoardBridge.feature(before) == null) { continue; }
                var deck = BoardBridge.deck(scene, tile);
                var oldDeck = BoardBridge.deck(beforeScene, before);
                boolean capArtChanged = request.columns() && !Objects.equals(
                      GpuTilesetTerrain.naturalBridgeArt(scene, tile, deck),
                      GpuTilesetTerrain.naturalBridgeArt(beforeScene, before, oldDeck));
                if (!Objects.equals(deck, oldDeck) || capArtChanged) {
                    changedTiles.add(tile.coords()); groundChanges.add(tile.coords());
                    for (int d = 0; d < 6; d++) {
                        var neighbor = tile.coords().translated(d);
                        if (scene.tile(neighbor) != null) { changedTiles.add(neighbor); groundChanges.add(neighbor); }
                    }
                }
            }
        }
        changedTiles.addAll(groundChanges);
        // Object updates retain the ground and its atlas. Authored paint gets its own replacement overlay meshes.
        Set<Coords> textureChunks = new HashSet<>();
        if (!retainGround) { groundChanges.addAll(changedTiles); }
        groundChanges.forEach(coords -> dirtyChunk(textureChunks, coords));
        Set<Coords> paintOnly = new HashSet<>(changedPaint); paintOnly.removeAll(changedTiles);
        changedTiles.addAll(changedPaint);
        Set<Coords> changedChunks = new HashSet<>();
        changedTiles.forEach(coords -> dirtyChunk(changedChunks, coords));
        boolean all = rebuildAll;
        // The hexes of untouched chunks keep every artwork slot of the previous build, which captured the same
        // pixel objects for them; an edit recomposes only the chunks it dirtied.
        List<BoardScene.Tile> retextured;
        if (all) {
            retextured = scene.tiles();
        } else {
            terrainPixels.putAll(previousColors);
            sceneryPixels.putAll(previousScenery);
            retextured = new ArrayList<>();
            for (Coords chunk : textureChunks) {
                for (int x = chunk.getX() * CHUNK_SIZE; x < Math.min(scene.width(), (chunk.getX() + 1) * CHUNK_SIZE); x++) {
                    for (int y = chunk.getY() * CHUNK_SIZE; y < Math.min(scene.height(), (chunk.getY() + 1) * CHUNK_SIZE); y++) {
                        retextured.add(scene.tile(x, y));
                    }
                }
            }
        }
        progress.begin("textures", retextured.size());
        retextured.parallelStream().forEach(tile -> request.settings().run(() -> {
            checkBuild(generation);
            if (request.columns()) {
                columnTextures(scene, tile, incline, highIncline, terrainPixels, sceneryPixels);
                progress.advance();
                return;
            }
            progress.advance();
        }));
        // A full build retains only the rim compositions it used; an edit keeps those of the hexes it left alone.
        if (all) { rims.retainUsed(); }
        progress.begin("atlases", 2);
        // The height field's inputs for this scene revision (TerrainField), held by the plan, replaced with the next.
        FieldBoard nextField = TerrainField.ON && !request.columns()
              ? FieldBoard.of(scene, request.settings().relief().stepOutline(), rebuildAll ? null : fieldBoard,
                    rebuildAll ? null : changedTiles, nextCoast) : null;
        return new UpdatePlan(nextFloor, nextCoast, nextCurrents, rebuildAll, changedChunks, changedTiles, paintOnly,
              terrainPixels, sceneryPixels, paint, groundChanges, nextField);

    }

    /**
     * A Classic hex's artwork, composed on a terrain worker: its column art with the rims of its drops
     * in its base slot, which a water neighbour's bank borrows, and its terrain sprites.
     */
    private void columnTextures(BoardScene scene, BoardScene.Tile tile, BoardScene.Pixels incline,
          BoardScene.Pixels highIncline, Map<GroundSlot, BoardScene.Pixels> colors, Map<Coords, BoardScene.Pixels> scenery) {
        BoardScene.Pixels art = tile.tileset();
        GroundSlot base = new GroundSlot(tile.coords(), false);
        if (art != null) { colors.put(base, rims.column(scene, tile, art, incline, highIncline)); } else { colors.remove(base); }
        GroundSlot cap = new GroundSlot(tile.coords(), true);
        BoardScene.Pixels capArt = GpuTilesetTerrain.naturalBridgeArt(scene, tile, BoardBridge.deck(scene, tile));
        if (capArt != null) { colors.put(cap, capArt); } else { colors.remove(cap); }
        if (tile.tilesetScenery() != null) { scenery.put(tile.coords(), tile.tilesetScenery()); }
        else { scenery.remove(tile.coords()); }
    }

    /** The art only a Classic build draws: the tileset ground and terrain sprites. */
    private static boolean sameColumnArt(BoardScene.Tile a, BoardScene.Tile b) {
        return Objects.equals(a.tileset(), b.tileset()) && Objects.equals(a.tilesetScenery(), b.tilesetScenery());
    }

    /** Authored paint does not change the solid terrain or its neighbour dependencies. */
    private static List<BoardScene.Feature> solidFeatures(BoardScene.Tile tile) {
        return tile.features().stream().filter(f -> f.decoration() == null || !f.decoration().kind().equals("decal")).toList();
    }

    /**
     * Whether any hex changed what the concrete fit reads: its ground ({@link BoardScene.Tile.Ground}'s own equality),
     * or the structures and placed objects whose footprint decides where they keep their hex
     * ({@link BoardConcrete#fitFeature}, the one predicate); never trees, rocks or scenery rows; and only within the
     * fit's reach of pavement before or after ({@link BoardConcrete#near}).
     */
    private static boolean concreteInputsChanged(BoardScene before, BoardScene after) {
        for (int index = 0; index < after.tiles().size(); index++) {
            BoardScene.Tile was = before.tiles().get(index), is = after.tiles().get(index);
            if (was != is && (!was.ground().equals(is.ground()) || !fitFeatures(was).equals(fitFeatures(is)))
                  && (BoardConcrete.near(before, was.coords()) || BoardConcrete.near(after, is.coords()))) {
                return true;
            }
        }
        return false;
    }

    private static List<BoardScene.Feature> fitFeatures(BoardScene.Tile tile) {
        return tile.features().stream().filter(BoardConcrete::fitFeature).toList();
    }

    /** The installed board's placed objects inside a wall of a Fitted pavement hex ({@link BoardConcrete#cuts}). */
    List<BoardConcrete.Cut> concreteCuts() { return coast == null ? List.of() : coast.cuts(); }

    /** Whether a plant stands at {@code at} or next to it in {@code scene}: a change there reaches BoardIndustrial#REACH. */
    private static boolean nearPlant(BoardScene scene, Coords at) {
        if (scene == null) { return false; }
        for (int direction = -1; direction < 6; direction++) {
            var tile = scene.tile(direction < 0 ? at : at.translated(direction));
            if (tile != null && tile.features().stream().anyMatch(BoardIndustrial::supports)) { return true; }
        }
        return false;
    }

    private static int editReach(BoardScene before, BoardScene after, Coords at) {
        // Smooth steps move their corners on a field like the shore's, read from the levels round them.
        if (BoardRelief.tuning().stepOutline() == BoardRelief.StepOutline.SMOOTH
              && before.tile(at).groundLevel() != after.tile(at).groundLevel()) { return BoardSurface.SHORE_RINGS; }
        if (!shoreNearby(before, after, at)) { return 2; }
        BoardScene.Tile was = before.tile(at), is = after.tile(at);
        if ((was.liquid().present() || is.liquid().present()) && !deepened(was, is)) { return BoardSurface.SHORE_RINGS; }
        // A height edit can change a neighbouring road approach, which in turn pins its shore field.
        List<Coords> local = new ArrayList<>();
        local.add(at);
        for (int direction = 0; direction < 6; direction++) { local.add(at.translated(direction)); }
        for (Coords coords : local) {
            if (after.tile(coords) != null && BoardRelief.shoreClass(before, before.tile(coords))
                  != BoardRelief.shoreClass(after, after.tile(coords))) { return BoardSurface.SHORE_RINGS; }
        }
        // Local levels/materials affect corners, the adjacent land's corner allowance, and its borrowed walls.
        return 3;
    }

    /**
     * A pool that only grew deeper or shallower and stays at least a level deep. Beyond a level the shore field and the
     * river's channels read no depth ({@link BoardRiver} clamps it), so its bed, the beds it meets and the steps down
     * into it change, as with a level edit beside water.
     */
    private static boolean deepened(BoardScene.Tile was, BoardScene.Tile is) {
        return was.waterDepth() != is.waterDepth() && Math.min(was.waterDepth(), is.waterDepth()) >= 1
              && BoardSurface.shape(was, 0).equals(BoardSurface.shape(is, 0));
    }

    /** Dry relief has only local neighbours; the larger dependency radius belongs to shore deformation. */
    private static boolean shoreNearby(BoardScene before, BoardScene after, Coords at) {
        int radius = BoardSurface.SHORE_RINGS;
        for (int x = Math.max(0, at.getX() - radius); x <= Math.min(after.width() - 1, at.getX() + radius); x++) {
            for (int y = Math.max(0, at.getY() - radius - 1); y <= Math.min(after.height() - 1, at.getY() + radius + 1); y++) {
                if (at.distance(x, y) > radius) { continue; }
                Coords coords = new Coords(x, y);
                if (before.tile(coords).liquid().present() || after.tile(coords).liquid().present()) { return true; }
            }
        }
        return false;
    }

    private static void dirtyChunk(Set<Coords> chunks, Coords coords) {
        chunks.add(new Coords(coords.getX() / CHUNK_SIZE, coords.getY() / CHUNK_SIZE));
    }

    private static TerrainLod initialDetail(BoardScene scene, int x, int y, Camera camera, float detailScale) {
        if (camera == null) { return TerrainLod.FULL; }
        BoundingBox bounds = new BoundingBox().inf();
        for (int cx = x; cx < Math.min(scene.width(), x + CHUNK_SIZE); cx++) {
            for (int cy = y; cy < Math.min(scene.height(), y + CHUNK_SIZE); cy++) {
                BoardScene.Tile tile = scene.tile(new Coords(cx, cy));
                Vector3 center = BoardGeometry.center(tile.coords(), tile.elevation());
                bounds.ext(center.x - BoardGeometry.width(), center.y - BoardGeometry.height(),
                      center.z - BoardGeometry.level());
                bounds.ext(center.x + BoardGeometry.width(), center.y + BoardGeometry.height(),
                      center.z + BoardRelief.headroom(tile));
            }
        }
        TerrainLod lod = TerrainLod.select(hexPixels(camera, bounds), null, detailScale);
        // With the field the far level is COARSE's far ground (fieldWeights).
        return TerrainField.ON && lod == TerrainLod.DISTANT ? TerrainLod.COARSE : lod;
    }

    private static float hexPixels(Camera camera, BoundingBox bounds) {
        return BoardGeometry.width() * BoardCamera.pixelsPerUnit(camera, bounds);
    }

    /** A bounded edit pipeline shares two CPU workers; GL collection/upload remains under the frame budget. */
    boolean refine(Camera camera) {
        // A requested board's update plan starts before links, which can hold a first frame for seconds; links wait
        // until its first sections start, so these prepare on the workers while they link.
        if (requested != null && rebuild == null && detailJob == null && pending.isEmpty()) { startRebuild(); }
        boolean starting = rebuild != null && rebuild.started.isEmpty()
              && (rebuild.plan == null || !rebuild.remaining.isEmpty());
        // Launch links while CPU terrain jobs are being prepared, and poll without blocking the loading screen.
        if (!materialsReady() && !starting) {
            if (terrainMaterialPreparation == null && requested != null) { updateLight(requested.scene().light()); }
            prepareTerrainMaterials();
        }
        // Family programs start behind the loading stage, after the generic ones: on Iris Xe a link in this process beside
        // interactive frames once held one frame for 9 s. The link helper's hold none, so those go on (GpuFamilyPrograms).
        if (familyPrograms.configure(environment)) {
            terrainBatch.clear();
            clearBuckets();
            startFamilySession();
        }
        boolean session = buildingFamilies();
        if (session || familyPrograms.adopting()) {
            if (familyPrograms.prepare(terrainMaterialPreparation, batch.getShaderProvider(), environment)) {
                terrainBatch.clear();
                clearBuckets();
            }
            if (session) { familySession = familyPrograms.pending() > 0; }
        }
        // While opening/replacing a board or switching the graphics (both behind the loading stage), use more of the
        // loading frame for uploads instead of stretching each chunk's handoffs over several frames. Actual board
        // changes get the same bounded slice in gameplay and the editor: otherwise a blast leaves prepared chunks
        // waiting seconds for their render-thread collection/upload. Camera-only refinement keeps its small budget.
        long deadline = System.nanoTime() + (coverScene == null ? 16_000_000
              : requested != null || rebuild != null ? 12_000_000
              : installedColumns != columns || atlasColumns != columns ? 8_000_000 : 2_000_000);
        drainRetired(deadline);
        // A settled board still needs the camera scan in advanceBuild to start a new detail job after zooming.
        if (camera == null && requested == null && rebuild == null && detailJob == null && pending.isEmpty()) {
            scanDue = false;
            return false;
        }
        boolean installed = false;
        do {
            // Each finished chunk installs while the budget lasts: many small coarse ones go in one frame.
            if (advanceBuild(camera, deadline)) {
                if (!TerrainField.ON) { return true; }
                installed = true;
                continue;
            }
            // While one chunk's meshes prepare on a worker, another chunk that is ready takes its render-thread turn in
            // this frame (advanceBuild swaps it in), so a rebuild's chunks build side by side, not one a frame.
            if (detailJob != null && !detailJob.ready() && pending.stream().noneMatch(DetailJob::ready)
                  || rebuild != null && (!rebuild.preparation.isDone()
                        || !revealTerrain && rebuild.plan != null && rebuild.remaining.isEmpty())
                  || !busy() || awaitingLinks()) { break; }
        } while (System.nanoTime() < deadline);
        return installed;
    }

    private boolean advanceBuild(Camera camera, long deadline) {
        // One scan marks obsolete jobs and prioritizes both cache hits and new work. After any installations
        // the next step recomputes the neighbour limits against the newly installed levels.
        var started = new java.util.BitSet();
        List<Wanted> wanted = wanted(camera, started);
        if (installCached(wanted, deadline)) { return true; }
        if (!pending.isEmpty() && (detailJob == null || !detailJob.ready())) {
            int ready = 0;
            for (int i = 0; i < pending.size(); i++) {
                if (pending.get(i).ready()) { ready = i; break; }
            }
            DetailJob next = pending.remove(ready);
            if (detailJob != null) { pending.add(detailJob); }
            detailJob = next;
        }
        if (detailJob != null && detailJob.ready()) {
            DetailJob job = detailJob;
            detailJob = null;
            boolean valid = job.generation() == meshGeneration && !job.stale().get();
            if (!job.rebuilding()) { valid &= requested == null && job.source() == chunks.get(job.index()); }
            if (valid) {
                try (TerrainSettings.Scope ignored = TerrainSettings.use(job.settings())) {
                    if (job.build() == null) {
                        int rows = (job.scene().height() + CHUNK_SIZE - 1) / CHUNK_SIZE;
                        // A rebuild's chunks are for its request's switch; camera refinement keeps the installed one.
                        boolean tessellated = job.rebuilding() && rebuild != null ? rebuild.request.tessellated()
                              : installedTessellation;
                        ChunkBuild build = new ChunkBuild(job.scene(), job.index() / rows * CHUNK_SIZE,
                              job.index() % rows * CHUNK_SIZE, job.floor(), job.lod(), job.columns(), tessellated,
                              job.surfaces().join(), job.source(), job.progress());
                        detailJob = new DetailJob(job.generation(), job.index(), job.source(), job.lod(), job.scene(),
                              job.settings(), job.floor(), job.rebuilding(), job.columns(), null, build, null, job.progress(),
                              job.stale());
                    } else if (job.meshes() == null) {
                        detailJob = job;
                        if (job.build().collectUntil(deadline)) {
                            detailJob = new DetailJob(job.generation(), job.index(), job.source(), job.lod(), job.scene(),
                                  job.settings(), job.floor(), job.rebuilding(), job.columns(), null, job.build(),
                                  CompletableFuture.runAsync(() -> job.settings().run(() ->
                                        job.build().prepare(() -> checkBuild(job.generation(), job.stale()))), detailWorker),
                                  job.progress(), job.stale());
                        }
                    } else {
                        job.meshes().join();
                        if (!job.build().uploadUntil(deadline)) { detailJob = job; return false; }
                        Chunk next = job.build().finish();
                        if (job.rebuilding()) {
                            rebuild.replacements.put(job.index(), next);
                            rebuild.remaining.remove(job.index());
                            rebuild.progress.advance();
                            if (rebuild.remaining.isEmpty()) { rebuild.progress.begin("finishing", 1); }
                        } else {
                            replaceDetail(job.index(), next);
                            return true;
                        }
                    }
                }
            } else if (job.build() != null) {
                retiredChunks.add(job.build().chunk);
            }
        }
        if (detailJob != null) {
            if (rebuild != null && rebuild.plan != null && rebuild.request.generation() == meshGeneration) { queueChunks(camera); }
        } else if (!pending.isEmpty()) {
            detailJob = pending.removeFirst();
        }
        if (detailJob != null) {
            refineChunks(wanted, started.cardinality());
            return false;
        }
        if (rebuild != null && rebuild.request.generation() != meshGeneration) {
            if (!rebuild.preparation.isDone()) { return false; }
            retiredChunks.addAll(rebuild.replacements.values());
            rims.clear();
            rebuild = null;
        }
        if (requested != null) {
            if (rebuild == null) {
                startRebuild();
                return false;
            }
            if (!rebuild.preparation.isDone()) { return false; }
            try (TerrainSettings.Scope ignored = TerrainSettings.use(rebuild.request.settings())) {
                BoardScene snapshot = rebuild.request.scene();
                if (rebuild.plan == null) {
                    rebuild.plan = rebuild.preparation.join();
                    prepareAtlases(snapshot, rebuild.plan, rebuild.progress);
                    int rows = (snapshot.height() + CHUNK_SIZE - 1) / CHUNK_SIZE;
                    for (int x = 0; x < snapshot.width(); x += CHUNK_SIZE) {
                        for (int y = 0; y < snapshot.height(); y += CHUNK_SIZE) {
                            Coords at = new Coords(x / CHUNK_SIZE, y / CHUNK_SIZE);
                            if (rebuild.plan.all() || rebuild.plan.changed().contains(at) || atlasChanges.contains(at)) {
                                rebuild.remaining.add(at.getX() * rows + at.getY());
                            }
                        }
                    }
                    // The far levels kept of the chunks this rebuild builds again are no longer the board's.
                    if (rebuild.plan.all()) {
                        retiredChunks.addAll(farCache.values());
                        farCache.clear();
                    } else {
                        for (int index : rebuild.remaining) {
                            Chunk far = farCache.remove(index);
                            if (far != null) { retiredChunks.add(far); }
                        }
                    }
                    rebuild.progress.begin("sections", rebuild.remaining.size());
                    return false;
                }
                // An edit shows once every program its new materials need is linked (ready keeps the board shown).
                if (awaitingLinks()) { return false; }
                if (rebuild.remaining.isEmpty()) {
                    if (revealTerrain) { commitRebuild(); return true; }
                    return false;
                }
                queueChunks(camera);
                return false;
            }
        }
        refineChunks(wanted, started.cardinality());
        return false;
    }

    /** Frees what a job the terrain closes with holds: its chunk under construction. */
    private static void discard(DetailJob job) {
        if (job.build() != null) { job.build().chunk.dispose(); }
    }

    /** A chunk the camera wants at another detail: refinements first, the largest first, then the nearest. */
    private record Wanted(int index, TerrainLod lod, float score, float distance) { }

    /**
     * The view #inView and #chunkPixels last took (#takeView): its frame, its camera's key, each chunk's bounds,
     * whether each chunk lies in its frustum, and each one's hex size where taken.
     */
    private final float[] viewKey = new float[43], viewKept = new float[43];
    private float[] viewBoxes = new float[0], viewPixels = new float[0];
    private final java.util.BitSet viewIn = new java.util.BitSet(), viewSized = new java.util.BitSet();
    private long viewFrame = Long.MIN_VALUE;

    /**
     * The chunks in the frustum whose detail is not the one their projected size wants, none of them in flight. A camera
     * job whose level a zoom has passed turns stale and frees its chunk for the wanted level.
     */
    private List<Wanted> wanted(Camera camera, java.util.BitSet started) {
        // Classic columns have one level of detail: the camera never refines them. Nor does it during a rebuild.
        if (camera == null || coverScene == null || installedColumns || requested != null || rebuild != null) {
            return List.of();
        }
        List<Wanted> wanted = new ArrayList<>();
        Vector3 centre = new Vector3();
        try (TerrainSettings.Scope ignored = TerrainSettings.use(installedSettings)) {
            List<DetailJob> inFlight = new ArrayList<>(pending);
            if (detailJob != null) { inFlight.add(detailJob); }
            java.util.BitSet inView = inView(camera);
            TerrainLod[] targets = targets(camera, inView);
            for (DetailJob job : inFlight) {
                if (!job.rebuilding() && (TerrainField.ON ? targets[job.index()]
                      : TerrainLod.select(hexPixels(camera, job.source().bounds), job.source().lod,
                      switches.get(BoardSwitch.DETAIL_SCALE))) != job.lod()) {
                    job.stale().set(true);
                }
                if (!job.stale().get()) { started.set(job.index()); }
            }
            for (int i = 0; i < chunks.size(); i++) {
                Chunk chunk = chunks.get(i);
                // The field's restriction may move a chunk out of view too (its neighbour's border is in view).
                if (started.get(i) || !TerrainField.ON && !inView.get(i)) { continue; }
                TerrainLod lod = targets[i];
                if (lod == chunk.lod) { continue; }
                float pixels = chunkPixels(camera, i);
                chunk.bounds.getCenter(centre);
                float dx = centre.x - camera.position.x, dy = centre.y - camera.position.y;
                wanted.add(new Wanted(i, lod, lod.ordinal() < chunk.lod.ordinal() ? pixels : -pixels, dx * dx + dy * dy));
            }
        }
        // An orthographic view gives every chunk one size: those nearest the view start first.
        wanted.sort(Comparator.comparingDouble((Wanted want) -> -want.score()).thenComparingDouble(Wanted::distance));
        return wanted;
    }

    /**
     * Each chunk's level to take now: the camera's (TerrainLod#select; a chunk out of view keeps its own); on the height
     * field, neighbours within one level of each other (TerrainLod#restrict) and each within one level of its
     * neighbours' installed levels (TerrainLod#reachable), so no two installed neighbours are ever two levels apart.
     */
    private TerrainLod[] targets(Camera camera, java.util.BitSet inView) {
        TerrainLod[] installed = new TerrainLod[chunks.size()], targets = new TerrainLod[chunks.size()];
        for (int i = 0; i < chunks.size(); i++) {
            Chunk chunk = chunks.get(i);
            installed[i] = chunk.lod;
            targets[i] = !inView.get(i) ? chunk.lod
                  : TerrainLod.select(chunkPixels(camera, i), chunk.lod, switches.get(BoardSwitch.DETAIL_SCALE));
        }
        if (TerrainField.ON) {
            int rows = (coverScene.height() + CHUNK_SIZE - 1) / CHUNK_SIZE;
            TerrainLod.restrict(targets, rows);
            for (int i = 0; i < targets.length; i++) {
                targets[i] = TerrainLod.reachable(targets[i], installed, i, rows);
                // The far level is drawn from a COARSE chunk's far ground (fieldWeights), never built on its own.
                if (targets[i] == TerrainLod.DISTANT) { targets[i] = TerrainLod.COARSE; }
            }
        }
        return targets;
    }

    /**
     * The chunks in {@code camera}'s frustum, as a frame's loops ask of them: tested once a frame, and again within it
     * only where the camera or a chunk's bounds changed since the last ask (#takeView). Valid until the next ask.
     */
    private java.util.BitSet inView(Camera camera) {
        takeView(camera);
        return viewIn;
    }

    /**
     * A chunk's projected hex size (hexPixels) in the view of the last #inView, which {@code camera} asked: taken again
     * only as that test is.
     */
    private float chunkPixels(Camera camera, int index) {
        if (!viewSized.get(index)) {
            viewPixels[index] = hexPixels(camera, chunks.get(index).bounds);
            viewSized.set(index);
        }
        return viewPixels[index];
    }

    /**
     * Brings #inView's tests and #chunkPixels' sizes to {@code camera}: all again in a new frame (an edit's gesture, an
     * install or a scale change lands between frames) or where the camera's matrices, position, direction, near plane,
     * height, pixel scale or the hex size changed; otherwise each chunk whose bounds changed since the last ask.
     */
    private void takeView(Camera camera) {
        long frame = Gdx.graphics == null ? -1 : Gdx.graphics.getFrameId();
        float[] key = viewKey;
        System.arraycopy(camera.projection.val, 0, key, 0, 16);
        System.arraycopy(camera.view.val, 0, key, 16, 16);
        key[32] = camera.position.x; key[33] = camera.position.y; key[34] = camera.position.z;
        key[35] = camera.direction.x; key[36] = camera.direction.y; key[37] = camera.direction.z;
        key[38] = camera.near; key[39] = camera.viewportHeight; key[40] = BoardCamera.scenePixelScale();
        key[41] = BoardCamera.pixelsPerUnit(camera); key[42] = BoardGeometry.width();
        int count = chunks.size();
        boolean same = frame == viewFrame && Arrays.equals(key, viewKept) && viewBoxes.length == count * 6;
        if (!same) {
            viewFrame = frame;
            System.arraycopy(key, 0, viewKept, 0, key.length);
            if (viewBoxes.length != count * 6) { viewBoxes = new float[count * 6]; viewPixels = new float[count]; }
            viewSized.clear();
        }
        for (int i = 0; i < count; i++) {
            BoundingBox box = chunks.get(i).bounds;
            float[] kept = viewBoxes;
            int at = i * 6;
            if (same && box.min.x == kept[at] && box.min.y == kept[at + 1] && box.min.z == kept[at + 2]
                  && box.max.x == kept[at + 3] && box.max.y == kept[at + 4] && box.max.z == kept[at + 5]) {
                continue;
            }
            viewSized.clear(i);
            kept[at] = box.min.x; kept[at + 1] = box.min.y; kept[at + 2] = box.min.z;
            kept[at + 3] = box.max.x; kept[at + 4] = box.max.y; kept[at + 5] = box.max.z;
            // treeLean can move the crown by 3% of its height. Pad only the camera test, keeping the
            // physical bounds and shadow cache fixed while wind changes.
            float sway = chunks.get(i).treeDiameter * .04f;
            viewIn.set(i, sway == 0 ? camera.frustum.boundsInFrustum(box)
                  : camera.frustum.boundsInFrustum(box.getCenterX(), box.getCenterY(), box.getCenterZ(),
                        box.getWidth() * .5f + sway, box.getHeight() * .5f + sway, box.getDepth() * .5f));
        }
    }

    /**
     * Installs the levels the replaced-chunk cache and the kept far levels (farCache) hold for chunks the camera wants
     * (true if any), whatever is in flight: builds taken first evicted the very levels a zoom back out wanted next. One
     * at least, then more until {@code deadline} (System.nanoTime): a zoom out to the whole board wants every chunk's
     * far level, and one a frame took a large board several seconds.
     */
    private boolean installCached(List<Wanted> wanted, long deadline) {
        boolean installed = false;
        for (Wanted want : wanted) {
            Map<Integer, Chunk> held = want.lod() == TerrainLod.FAR ? farCache : detailCache;
            Chunk cached = held.get(want.index());
            if (cached != null && cached.lod == want.lod()) {
                replaceDetail(want.index(), held.remove(want.index()));
                installed = true;
                if (System.nanoTime() >= deadline) { break; }
            }
        }
        return installed;
    }

    /**
     * Camera refinement: the chunks the camera wants at another detail ({@link #wanted}) start while fewer than
     * {@link #REFINE_JOBS} are in flight, after any cached level installs. Each goes straight to its level: medium
     * detail prepares in nearly the time full detail does, so a stop there only delayed the full ground and its grass.
     */
    private void refineChunks(List<Wanted> wanted, int started) {
        scanDue = false;
        if (wanted.isEmpty() || started >= REFINE_JOBS) { return; }
        try (TerrainSettings.Scope ignored = TerrainSettings.use(installedSettings)) {
            for (int i = 0; i < wanted.size() && started + i < REFINE_JOBS; i++) {
                Wanted want = wanted.get(i);
                startChunk(want.index(), chunks.get(want.index()), want.lod(), coverScene, installedSettings, floor,
                      currents, false, fieldBoard);
            }
        }
    }

    /** The requested board's update plan, on a worker, against the installed state it changes. */
    private void startRebuild() {
        Request request = requested;
        BoardScene previous = coverScene;
        float bottom = floor;
        BoardConcrete previousCoast = coast;
        Map<Coords, BoardFlow.Current> flow = currents;
        Map<GroundSlot, BoardScene.Pixels> colors = terrainPixels;
        Map<Coords, BoardScene.Pixels> overlays = sceneryPixels;
        BoardScene.Pixels incline = assets.inclineMask(), highIncline = assets.highInclineMask();
        // A graphics switch rebuilds every chunk, as a new board does; so does one reversed after its atlases.
        boolean changedTuning = installedSettings == null || !sameSettings(installedSettings, request.settings())
              || installedColumns != request.columns() || atlasColumns != request.columns()
              || installedTessellation != request.tessellated();
        boolean changedLimbScale = installedSettings != null
              && installedSettings.geometry().unitScale() != request.settings().geometry().unitScale();
        TerrainLoadProgress progress = new TerrainLoadProgress();
        var previousPaint = installedPaint;
        rebuild = new Rebuild(request, CompletableFuture.supplyAsync(() -> request.settings().call(
              () -> prepareUpdate(request, previous, bottom, previousCoast, flow, colors, overlays,
                    changedTuning, changedLimbScale, incline, highIncline, progress, previousPaint)), detailWorker), progress);
    }

    /** Loading and local edits share the same bounded CPU/GL pipeline, without extra worker threads. */
    private void queueChunks(Camera camera) {
        try (TerrainSettings.Scope ignored = TerrainSettings.use(rebuild.request.settings())) {
            BoardScene snapshot = rebuild.request.scene();
            int columns = (snapshot.width() + CHUNK_SIZE - 1) / CHUNK_SIZE;
            int rows = (snapshot.height() + CHUNK_SIZE - 1) / CHUNK_SIZE;
            boolean loading = !ready(snapshot);
            while (pending.size() + (detailJob == null ? 0 : 1) < BUILD_JOBS) {
                int candidate = -1;
                float priority = -Float.MAX_VALUE;
                for (int index : rebuild.remaining) {
                    if (rebuild.started.contains(index)) { continue; }
                    float x = BoardGeometry.centerX(new Coords(index / rows * CHUNK_SIZE, 0));
                    float y = BoardGeometry.centerY(new Coords(0, index % rows * CHUNK_SIZE));
                    float score = loading ? -TerrainLoadProgress.displayIndex(index, columns, rows)
                          : camera == null ? -index : -camera.position.dst2(x, y, 0);
                    if (!loading && camera != null && camera.frustum.sphereInFrustum(x, y, 0,
                          CHUNK_SIZE * BoardGeometry.width())) { score += 1e20f; }
                    if (score > priority) { priority = score; candidate = index; }
                }
                if (candidate < 0) { break; }
                rebuild.started.add(candidate);
                int x = candidate / rows * CHUNK_SIZE, y = candidate % rows * CHUNK_SIZE;
                Chunk installed = rebuild.plan.all() ? null : chunks.get(candidate);
                // With the field a local edit keeps its chunk's detail, which the field's camera targets chose (refine):
                // only at that detail can the chunk keep the hexes the edit leaves alone (startChunk's reuse).
                TerrainLod lod = rebuild.request.columns() ? TerrainLod.FULL
                      : TerrainField.ON && installed != null && installed.lod != null ? installed.lod
                      : initialDetail(snapshot, x, y, camera,
                            rebuild.request.settings().switches().get(BoardSwitch.DETAIL_SCALE));
                startChunk(candidate, installed, lod, snapshot, rebuild.request.settings(), rebuild.plan.floor(),
                      rebuild.plan.currents(), true, rebuild.plan.field());
            }
        }
    }

    private void startChunk(int index, Chunk source, TerrainLod lod, BoardScene scene, TerrainSettings settings,
          float bottom, Map<Coords, BoardFlow.Current> flow, boolean rebuilding, FieldBoard field) {
        int rows = (scene.height() + CHUNK_SIZE - 1) / CHUNK_SIZE;
        int x = index / rows * CHUNK_SIZE, y = index % rows * CHUNK_SIZE;
        long generation = meshGeneration;
        // Camera refinement never runs on Classic chunks: a job outside a rebuild is an Enhanced one.
        boolean columns = rebuilding && rebuild.request.columns();
        Set<Coords> reuse = new HashSet<>();
        Map<Coords, BoardSurface.WaterGeometry> waterShapes = new HashMap<>();
        Map<Coords, BoardTacticalGeometry.Surface> paintSurfaces = new HashMap<>();
        // A Classic paint edit rebuilds the changed hexes' columns, which are cheap, and plants nothing.
        boolean onlyObjects = rebuilding && source != null && !columns && !editable && !rebuild.plan.all()
              && !atlasChanges.contains(new Coords(x / CHUNK_SIZE, y / CHUNK_SIZE))
              && source.tileMeshes.keySet().stream().noneMatch(rebuild.plan.groundChanges()::contains);
        boolean onlyPaint = !onlyObjects && !columns && rebuilding && source != null && !rebuild.plan.all()
              && !atlasChanges.contains(new Coords(x / CHUNK_SIZE, y / CHUNK_SIZE))
              && source.tileMeshes.keySet().stream().noneMatch(at -> rebuild.plan.changedTiles().contains(at)
                    && !rebuild.plan.paintOnly().contains(at));
        // Project onto the installed surface; camera refinement can change its detail independently later.
        TerrainLod buildLod = onlyPaint || onlyObjects ? source.lod : lod;
        // Only changed hexes need rebuilding: a crater elsewhere in their chunk need not recalculate the others'
        // supports or road paint.
        if (rebuilding && source != null && source.lod == buildLod) {
            for (Coords coords : source.tileMeshes.keySet()) {
                if (atlasTileChanges.contains(coords)) { continue; }
                if (!rebuild.plan.changedTiles().contains(coords)) { reuse.add(coords); }
                else if (rebuild.plan.paintOnly().contains(coords)) {
                    var retained = source.tileMeshes.get(coords).support;
                    // Borrow exact installed support. Without it the hex takes the normal terrain preparation path.
                    if (retained != null) { paintSurfaces.put(coords, retained); reuse.add(coords); }
                }
            }
        }
        if (source != null) {
            for (Coords coords : reuse) {
                var water = source.tileMeshes.get(coords).water;
                if (water != null) { waterShapes.put(coords, water); }
            }
        }
        TerrainLoadProgress progress = new TerrainLoadProgress();
        var paint = rebuilding ? rebuild.plan.paint() : installedPaint;
        Set<Coords> repainted = onlyPaint ? rebuild.plan.paintOnly() : Set.of();
        AtomicBoolean stale = new AtomicBoolean();
        BoardPlanting plants = planting;
        // A game's roots belong to the chunk drawing them: its replacement takes them over, and plants the rest.
        Map<Coords, BoardPlants> keptPlants = new HashMap<>();
        if (plants != null && source != null) {
            source.tileMeshes.forEach((at, mesh) -> { if (mesh.plants != null) { keptPlants.put(at, mesh.plants); } });
        }
        Set<Coords> objectChanges = onlyObjects ? Set.copyOf(rebuild.plan.changedTiles()) : Set.of();
        DetailJob job = new DetailJob(generation, index, source, buildLod, scene, settings, bottom, rebuilding, columns,
              CompletableFuture.supplyAsync(() -> settings.call(
                    () -> encodeMasks(withKits(scene, x, y, onlyObjects ? prepareObjects(scene, source, x, y, bottom, buildLod, paint,
                          objectChanges, () -> checkBuild(generation, stale), settings, plants, field)
                          : columns ? prepareColumns(scene, x, y, bottom, buildLod, flow, settings, reuse, paintSurfaces, paint,
                          () -> checkBuild(generation, stale), progress, roadMaskData)
                          : onlyPaint ? preparePaint(scene, x, y, bottom, buildLod, paintSurfaces, paint, repainted,
                          () -> checkBuild(generation, stale), plants)
                          : prepare(scene, x, y, bottom, buildLod, flow, settings, reuse, waterShapes,
                          () -> checkBuild(generation, stale), progress, roadMaskData, paint, paintSurfaces, plants,
                          keptPlants, field, buildLod)))), detailWorker),
              null, null, progress, stale);
        // The job in a render-thread stage keeps it; this one waits its turn (advanceBuild).
        if (detailJob == null) { detailJob = job; } else { pending.add(job); }
    }

    /** {@code prepared}, once its road masks the board's array does not hold are encoded, on its worker. */
    private Prepared encodeMasks(Prepared prepared) {
        roadMaskAtlas.prepare(Prepared.roadMasks(prepared.roads()).keySet());
        return prepared;
    }

    /** {@code prepared}, once the kits of the buildings its chunk draws anew are read ({@link GpuBuilding#readKits}). */
    private static Prepared withKits(BoardScene scene, int x, int y, Prepared prepared) {
        // A paint update draws no features.
        if (prepared.paintOnly()) { return prepared; }
        for (int column = x; column < Math.min(scene.width(), x + CHUNK_SIZE); column++) {
            for (int row = y; row < Math.min(scene.height(), y + CHUNK_SIZE); row++) {
                Coords at = new Coords(column, row);
                var tile = scene.tile(at);
                if (!prepared.reused().contains(at)) { GpuBuilding.readKits(tile); }
                // A plant's placement and routing, memoised for the scene (BoardIndustrial#placement, #routed), a reused
                // hex's too (an edit's new board starts a new memo): collect only looks the placement up, and the frames
                // that first draw the commit only make the pipework.
                for (var feature : tile.features()) {
                    if (BoardIndustrial.supports(feature)) {
                        BoardIndustrial.placement(scene, tile, feature);
                        BoardIndustrial.routed(scene, at);
                    }
                }
            }
        }
        return prepared;
    }

    /** Only replacement object supports; the installed ground meshes, paint, water and atlas stay owned by the old chunk until commit. */
    private static Prepared prepareObjects(BoardScene scene, Chunk source, int x, int y, float floor, TerrainLod lod,
          Map<Coords, List<BoardDecals.Stamp>> paint, Set<Coords> changed, Runnable check, TerrainSettings settings,
          BoardPlanting planting, FieldBoard field) {
        Map<Coords, BoardSurface> surfaces = new HashMap<>();
        Map<Coords, BoardTacticalGeometry.Surface> support = new HashMap<>();
        Map<Coords, BoardBridge.Shape> bridges = new HashMap<>();
        Set<Coords> reused = new HashSet<>();
        List<BoardScene.Tile> rebuilt = new ArrayList<>();
        for (var entry : source.tileMeshes.entrySet()) {
            check.run();
            Coords at = entry.getKey();
            support.put(at, entry.getValue().support);
            if (entry.getValue().bridgeShape != null) { bridges.put(at, entry.getValue().bridgeShape); }
            if (!changed.contains(at)) { reused.add(at); }
            else {
                var tile = scene.tile(at);
                rebuilt.add(tile);
            }
        }
        List<BoardScene.Tile> planted = rebuilt.stream()
              .filter(tile -> tile.features().stream().anyMatch(GpuTerrain::naturalPlant)).toList();
        return new Prepared(surfaces, null, null, support, Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), bridges,
              Map.of(), reused, paint, false, GpuAuthoredBuilding.prepare(scene, rebuilt),
              plantSupports(scene, planted, lod, surfaces, reused, settings, check, planting, field, floor), true,
              Map.of(), Map.of());
    }

    /**
     * The CPU side of one Classic chunk: each rebuilt hex's tileset column, which its meshes, picking
     * and draped overlays share, with the board's {@code currents} for its liquid and its {@code paint}. Connected routes
     * reuse the shared grade profiles inside nominal hex columns; surrounding terrain remains flat and sharp.
     */
    static Prepared prepareColumns(BoardScene scene, int startX, int startY, float floor,
          Map<Coords, BoardFlow.Current> currents, Set<Coords> reused, Map<Coords, BoardTacticalGeometry.Surface> retained,
          Map<Coords, List<BoardDecals.Stamp>> paint, Runnable check, TerrainLoadProgress progress) {
        TerrainSettings settings = TerrainSettings.current() == null ? TerrainSettings.capture() : TerrainSettings.current();
        return prepareColumns(scene, startX, startY, floor, TerrainLod.FULL, currents, settings, reused, retained,
              paint, check, progress, new GpuRoads.Masks());
    }

    private static Prepared prepareColumns(BoardScene scene, int startX, int startY, float floor, TerrainLod lod,
          Map<Coords, BoardFlow.Current> currents, TerrainSettings settings, Set<Coords> reused,
          Map<Coords, BoardTacticalGeometry.Surface> retained, Map<Coords, List<BoardDecals.Stamp>> paint,
          Runnable check, TerrainLoadProgress progress, GpuRoads.Masks masks) {
        Map<Coords, BoardTacticalGeometry.Surface> columns = new HashMap<>(retained);
        Map<Coords, BoardSurface> surfaces = new java.util.concurrent.ConcurrentHashMap<>();
        List<BoardScene.Tile> chunkTiles = new ArrayList<>();
        int width = Math.min(scene.width(), startX + CHUNK_SIZE) - startX;
        int height = Math.min(scene.height(), startY + CHUNK_SIZE) - startY;
        for (int x = startX; x < startX + width; x++) {
            for (int y = startY; y < startY + height; y++) {
                check.run();
                Coords coords = new Coords(x, y);
                if (!reused.contains(coords)) { chunkTiles.add(scene.tile(coords)); }
            }
        }
        progress.begin("route supports", chunkTiles.size());
        chunkTiles.parallelStream().forEach(tile -> settings.run(() -> {
            check.run();
            if (GpuTilesetTerrain.infrastructure(scene, tile)) {
                surfaces.put(tile.coords(), BoardSurface.columns(scene, tile, lod));
            }
            progress.advance();
        }));
        progress.begin("columns", chunkTiles.size());
        for (var tile : chunkTiles) {
            check.run();
            columns.put(tile.coords(), GpuTilesetTerrain.column(scene, tile, floor, surfaces.get(tile.coords()), surfaces));
            progress.advance();
        }
        Infrastructure infrastructure = prepareInfrastructure(scene, chunkTiles, lod, settings, surfaces, check, progress, masks, true);
        return new Prepared(surfaces, null, null, columns, Map.of(), Map.of(), currents, infrastructure.roads(),
              infrastructure.bridges(), infrastructure.bridgeShapes(), Map.of(), reused, paint, false, infrastructure.authored(),
              Map.of());
    }

    /**
     * A paint edit needs receiving triangles only, and the ground cover of the hexes whose paint changed
     * ({@code repainted}), planted again on their support: no plant grows through paint. It neither constructs nor
     * uploads solid terrain.
     */
    private static Prepared preparePaint(BoardScene scene, int x, int y, float floor, TerrainLod lod,
          Map<Coords, BoardTacticalGeometry.Surface> retained, Map<Coords, List<BoardDecals.Stamp>> paint,
          Set<Coords> repainted, Runnable check, BoardPlanting planting) {
        Map<Coords, BoardTacticalGeometry.Surface> support = new HashMap<>(retained);
        Map<Coords, BoardSurface> sources = new HashMap<>();
        List<BoardScene.Tile> missing = new ArrayList<>();
        for (int cx = x; cx < Math.min(scene.width(), x + CHUNK_SIZE); cx++) {
            for (int cy = y; cy < Math.min(scene.height(), y + CHUNK_SIZE); cy++) {
                Coords at = new Coords(cx, cy);
                if (!support.containsKey(at) && (repainted.contains(at) || !paint.getOrDefault(at, List.of()).isEmpty())) {
                    check.run();
                    var tile = scene.tile(at);
                    missing.add(tile);
                    sources.put(at, new BoardSurface(scene, tile, lod));
                }
            }
        }
        var plantSources = sources;
        // A repainted hex that now grows nothing keeps a null entry: it replaces the installed plants too.
        Map<Coords, BoardPlants> plants = new HashMap<>();
        for (int cx = x; cx < Math.min(scene.width(), x + CHUNK_SIZE); cx++) {
            for (int cy = y; cy < Math.min(scene.height(), y + CHUNK_SIZE); cy++) {
                check.run(); Coords at = new Coords(cx, cy);
                boolean replant = repainted.contains(at);
                if (replant || !paint.getOrDefault(at, List.of()).isEmpty()) {
                    support.computeIfAbsent(at, key -> BoardTacticalGeometry.Surface.of(plantSources.get(key), scene, floor, plantSources));
                }
                // A game's roots are its original ones whatever is painted since; an editor's grow again.
                if (replant && planting == null) {
                    plants.put(at, BoardPlants.plant(scene, scene.tile(at), support.get(at), lod,
                          paint.getOrDefault(at, List.of())));
                }
            }
        }
        return new Prepared(Map.of(), null, null, support, plants, Map.of(), Map.of(), Map.of(),
              Map.of(), Map.of(), Map.of(), Set.of(), paint, true, Map.of(), Map.of());
    }

    private void prepareAtlases(BoardScene scene, UpdatePlan plan, TerrainLoadProgress progress) {
        ground.retainReplacedPages();
        scenery.retainReplacedPages();
        ground.updateRegions(plan.colors()).forEach(slot -> {
            dirtyChunk(atlasChanges, slot.coords());
            atlasTileChanges.add(slot.coords());
            if (!slot.rims()) {
                for (int direction = 0; direction < 6; direction++) {
                    BoardScene.Tile neighbor = scene.tile(slot.coords().translated(direction));
                    if (neighbor != null && neighbor.liquid().present()) {
                        dirtyChunk(atlasChanges, neighbor.coords());
                        atlasTileChanges.add(neighbor.coords());
                    }
                }
            }
        });
        progress.advance();
        scenery.updateRegions(plan.scenery()).forEach(coords -> {
            dirtyChunk(atlasChanges, coords);
            atlasTileChanges.add(coords);
        });
        progress.advance();
        atlasColumns = rebuild.request.columns();
    }

    private void commitRebuild() {
        scarSurfaceRevision++;
        plantCommitFrame = frames;
        for (Chunk chunk : chunks) { finishPlantDissolve(chunk); }
        BoardScene scene = rebuild.request.scene();
        UpdatePlan plan = rebuild.plan;
        if (plan.all()) {
            propBatch.dispose();
            clearBuckets();
            waterPages.dispose();
            retiredChunks.addAll(chunks);
            chunks.clear();
            int count = ((scene.width() + CHUNK_SIZE - 1) / CHUNK_SIZE) * ((scene.height() + CHUNK_SIZE - 1) / CHUNK_SIZE);
            for (int index = 0; index < count; index++) { chunks.add(rebuild.replacements.get(index)); }
            chunks.forEach(chunk -> groundCover.installed(chunk.bounds));
            canopyStale = true;
        } else {
            rebuild.replacements.forEach((index, next) -> {
                groundCover.installed(chunks.get(index).bounds);
                if (next.paintOnlyUpdate) { installPaint(chunks.get(index), next); retiredChunks.add(next); }
                else {
                    groundCover.installed(next.bounds);
                    Chunk old = chunks.set(index, next);
                    if (next.objectsOnlyUpdate) { transferGround(old, next); }
                    retiredChunks.add(old);
                }
            });
        }
        coverScene = scene;
        tiles = scene.tiles();
        // Before the falls and the snapshots below, which find chunks and key their parts by it (#hexKey).
        chunkRows = chunkRows(scene);
        // The road masks' array keeps only the layers its masks fill (a load grew it twofold).
        roadMaskAtlas.trim();
        // The bridge spans this commit removes fall as their pieces from the very frame they go.
        falls.startSpans();
        destruction.committed(at -> {
            var tile = coverScene.tile(at);
            return tile != null && BoardScene.TileTransition.structure(tile);
        }, (at, trees) -> {
            var tile = coverScene.tile(at);
            return tile != null && tile.features().stream().anyMatch(trees::contains);
        });
        falls.takeRubble();
        // A chunk finished before structures came down (or were restored), or while the Tactical View hides buildings,
        // draws them as they are now.
        for (Chunk chunk : chunks) {
            holdFalls(chunk);
            if (chunk.fallsRevision != destruction.revision() || !hiddenBuildings.isEmpty()) { refallChanged(chunk); }
        }
        editorPropsInstalled = true;
        flagScene++;
        lavaLighting.setFungus(chunks.stream().flatMap(chunk -> chunk.fungalLights.stream()).toList());
        updateBuildingLights();
        installedSettings = rebuild.request.settings();
        if (installedColumns != rebuild.request.columns() && rebuild.request.columns()) {
            // The 3D relief's board-wide layers, once, on a switch to Classic; the ocean follows in animate. The
            // per-hex biome texture stays: Classic's ice reads it.
            groundCover.dispose();
            biomeVegetation.dispose();
        }
        installedColumns = rebuild.request.columns();
        installedTessellation = rebuild.request.tessellated();
        // The startup camera no longer builds hidden full-detail chunks just to discover the grass program.
        if (!installedColumns && scene.tiles().stream().anyMatch(GpuGroundCover::grows)) {
            GpuGroundCover.prepareMaterials(this::prepareTerrainMaterial);
        }
        floor = plan.floor();
        coast = plan.coast();
        fieldBoard = plan.field();
        currents = plan.currents();
        terrainPixels = plan.colors();
        sceneryPixels = plan.scenery();
        installedPaint = plan.paint();
        if (requested == rebuild.request) { requested = null; }
        rebuild = null;
        atlasChanges.clear();
        atlasTileChanges.clear();
        ground.publish();
        scenery.publish();
        terrainBatch.clear();
        pickingSurfaces.clear();
        detailPixelsPerUnit = Float.NaN;
        // By identity, each assembly once: an assembly's own hash reads its every placement, and a city's props name
        // the same few hundred assemblies thousands of times.
        Set<GpuBuilding.Assembly> liveBuildings = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
        // Generated models the installed chunks draw: industrial plants, and multi-hex building shares and their glass.
        Set<Model> liveIndustrial = new HashSet<>();
        Set<Model> liveRoutes = new HashSet<>();
        List<Chunk> kept = new ArrayList<>(chunks);
        kept.addAll(detailCache.values());
        kept.addAll(farCache.values());
        retainPlantCaches(kept);
        retainScarModels();
        // The meshes the kept chunks' instanced lists may draw again: their parts stay placed in the pools.
        Set<Mesh> placed = new HashSet<>();
        for (Chunk chunk : kept) {
            if (chunk.plantCache != null) {
                for (Renderable part : chunk.plantCache.parts()) { placed.add(part.meshPart.mesh); }
            }
            for (var layer : List.of(chunk.sharedShadows, chunk.sharedProps, chunk.leavingProps,
                  chunk.decorationRenderables, chunk.fadeParts)) {
                for (Renderable part : layer) { placed.add(part.meshPart.mesh); }
            }
            if (chunk.dissolving != null) {
                for (Renderable part : chunk.dissolving.parts()) { placed.add(part.meshPart.mesh); }
            }
            for (Prop prop : chunk.props) {
                if (isFlag(prop) || prop.decorationFeature != null && BoardRail.route(prop.decorationFeature)) {
                    liveRoutes.add(prop.instance.model);
                }
                if (prop.building != null) { liveBuildings.add(prop.building); }
                if (!prop.tree()) { liveIndustrial.add(prop.instance.model); }
            }
            for (ModelInstance pane : chunk.glass) { liveIndustrial.add(pane.model); }
        }
        // Falling pieces borrow their kits' meshes until they have sunk.
        liveBuildings.addAll(destruction.buildings());
        trees.meshes(placed);
        destruction.treeMeshes(placed);
        indirect.retain(placed);
        endPlantJobs();
        assets.retain(this, liveBuildings, liveIndustrial, liveRoutes);
        updateLight(scene.light());
    }

    /** Commit-time ownership transfer. Cancellation before commit owns and disposes no borrowed ground resources. */
    private static void transferGround(Chunk source, Chunk target) {
        target.ground.dispose();
        target.ground = source.ground;
        source.ground = null;
        target.bounds.ext(source.bounds);
    }

    /**
     * Transfer only the new paint meshes and the repainted hexes' plants (an unchanged hex hands back the same plants,
     * so nothing uploads again); the temporary chunk retires the old meshes through normal disposal.
     */
    private static void installPaint(Chunk target, Chunk replacement) {
        List<ModelInstance> old = new ArrayList<>(target.authoredPaint);
        target.authoredPaint.clear(); target.authoredPaint.addAll(replacement.authoredPaint);
        replacement.authoredPaint.clear(); replacement.authoredPaint.addAll(old);
        target.paintRenderables = null;
        target.paintParts = null;
        replacement.tileMeshes.forEach((coords, next) -> {
            TileMesh tile = target.tileMeshes.get(coords);
            tile.paint.clear(); tile.paint.addAll(next.paint);
            tile.ranges.removeIf(range -> range.layer() == Layer.PAINT); tile.ranges.addAll(next.ranges);
            tile.plants = next.plants;
        });
    }

    /** Retain one layout per program variant discovered in actual chunk materials. */
    void prepareTerrainMaterial(Material material, VertexAttributes attributes) {
        prepareTerrainMaterial(material, attributes, material.has(GpuTreeInstances.Instanced.TYPE)
              ? GpuTreeInstances.instanceAttributes(attributes) : null);
    }

    private void prepareTerrainMaterial(Material material, Mesh mesh) {
        prepareTerrainMaterial(material, mesh.getVertexAttributes(), mesh.getInstancedAttributes());
    }

    private void prepareTerrainMaterial(Material material, VertexAttributes attributes, VertexAttributes instances) {
        // Built for tessellation, a sculpted material's curving copy draws once a chunk refines to full detail: its
        // programs link now, behind the loading stage, so a zoom never links one (GpuTessellation.curvedCopy).
        // The height field draws no curved copies (tessellation is owed for it: TerrainField).
        if (tessellation && curvable(material) && !TerrainField.isField(material)) {
            prepareTerrainMaterial(GpuTessellation.curvedCopy(material),
                  material.has(GpuRoads.Mask.TYPE) ? GpuRoads.TESSELLATED_VERTICES
                        : GpuTessellation.contacts(attributes), instances);
        }
        for (Renderable sample : terrainMaterialSamples) {
            // A cliff chunk's relief takes its own sample, which links the program's depth twin too.
            // One program draws a material with or without the attributes that set only uniforms (drawsLayout).
            if (((sample.material.getMask() ^ material.getMask()) & ~GpuOpaqueSorter.PER_DRAW) == 0
                  && prepass(sample.material) == prepass(material)
                  && GpuTessellation.curved(sample.material) == GpuTessellation.curved(material)
                  && GpuTreeInstances.dissolves(sample.material) == GpuTreeInstances.dissolves(material)
                  && sameMaterialVariant(material, GpuIceShader.variant(sample.material), linearDiffuse(sample.material),
                        GpuSurfaceBlend.ordinaryFamily(sample.material), waterMode(sample.material),
                        flowingMagma(sample.material), GpuCrystalTransmission.ruby(sample.material))
                  && sample.meshPart.mesh.getVertexAttributes().equals(attributes)
                  && Objects.equals(sample.meshPart.mesh.getInstancedAttributes(), instances)) {
                // One sample stands for its programs.
                return;
            }
        }
        Renderable sample = new Renderable();
        sample.material = new Material(material);
        sample.environment = environment;
        Mesh layout = new Mesh(true, 0, 0, attributes);
        if (instances != null) {
            VertexAttribute[] placements = new VertexAttribute[instances.size()];
            for (int i = 0; i < placements.length; i++) { placements[i] = instances.get(i).copy(); }
            layout.enableInstancedRendering(true, 1, placements);
        }
        sample.meshPart.set("terrain-material-warmup", layout, 0, 0, GL20.GL_TRIANGLES);
        terrainMaterialSamples.add(sample);
        terrainMaterialsReady = false;
    }

    /** A fall piece's shadow map sample (fallShadowSamples): its instanced material on its layout, once a kind. */
    private void prepareFallShadow(Material material, VertexAttributes attributes) {
        for (Renderable sample : fallShadowSamples) {
            if (sample.material.getMask() == material.getMask()
                  && sample.meshPart.mesh.getVertexAttributes().equals(attributes)) { return; }
        }
        Renderable sample = new Renderable();
        sample.material = new Material(material);
        Mesh layout = new Mesh(true, 0, 0, attributes);
        VertexAttributes instances = GpuTreeInstances.instanceAttributes(attributes);
        VertexAttribute[] placements = new VertexAttribute[instances.size()];
        for (int i = 0; i < placements.length; i++) { placements[i] = instances.get(i).copy(); }
        layout.enableInstancedRendering(true, 1, placements);
        sample.meshPart.set("fall-shadow-warmup", layout, 0, 0, GL20.GL_TRIANGLES);
        fallShadowSamples.add(sample);
        terrainMaterialsReady = false;
    }

    /** The programs of a chunk's placed objects at their drawn levels: instanced parts as their lists draw them. */
    private void prepareDecorations(Chunk chunk) {
        for (Array<Renderable> layer : List.of(chunk.looseDecorations, chunk.translucentParts)) {
            for (Renderable part : layer) { prepareTerrainMaterial(part.material, part.meshPart.mesh.getVertexAttributes()); }
        }
        prepareInstanced(chunk.decorationRenderables, false);
    }

    /**
     * The programs instanced parts draw with (GpuTreeInstances#instancedMaterial), each material and layout asked once:
     * a chunk's parts share few of them, and every ask compares against every sample. {@code dissolving}: also those of
     * their groups dissolving between levels (GpuTreeInstances#dissolving).
     */
    private void prepareInstanced(Array<Renderable> parts, boolean dissolving) {
        Set<List<Object>> asked = new HashSet<>();
        for (Renderable part : parts) {
            VertexAttributes layout = part.meshPart.mesh.getVertexAttributes();
            if (!asked.add(List.of(part.material, layout))) { continue; }
            Material program = GpuTreeInstances.instancedMaterial(part.material);
            prepareTerrainMaterial(program, layout);
            if (dissolving) { prepareTerrainMaterial(GpuTreeInstances.dissolving(program, true), layout); }
        }
    }

    /**
     * The programs of every level of {@code props}' kits that have more than one, as a dissolve between them draws its
     * levels (Chunk#shareProps): the drawn level's alone would leave the others' to link at their first switch. Each
     * kit's levels once a load ({@link #kitLevelsPrepared}).
     */
    private void prepareKitLevels(List<Prop> props) {
        List<ModelInstance> levels = new ArrayList<>();
        for (Prop prop : props) {
            // Plant props are empty placeholders. The kit itself has all the materials, including the pipework.
            if (prop.cachedPlant) {
                Model kit = assets.industrialKit(0);
                if (kitLevelsPrepared.add(kit)) { levels.add(new ModelInstance(kit)); }
            }
            for (int lod = 0; prop.building != null && prop.lodCount() > 1 && lod < prop.lodCount(); lod++) {
                if (kitLevelsPrepared.add(prop.building.model(lod))) { levels.add(new ModelInstance(prop.building.model(lod))); }
            }
            // An authored building's levels too (Chunk#dissolveObjects).
            for (int lod = 0; prop.dissolvingObject() && lod < prop.lodCount(); lod++) {
                Model model = prop.levels.get(lod);
                if (kitLevelsPrepared.add(model)) { levels.add(new ModelInstance(model)); }
            }
        }
        if (levels.isEmpty()) { return; }
        Array<Renderable> parts = GpuTerrainDepth.snapshot(levels), fades = new Array<>();
        // Their cutouts' fading texels too (Chunk#addFades).
        for (Renderable part : parts) {
            if (!GpuCutoutFade.fades(part.material)) { continue; }
            Renderable fade = new Renderable().set(part);
            fade.material = GpuCutoutFade.fadeMaterial(part.material);
            fades.add(fade);
        }
        Chunk.opaqueMaterials(parts);
        // Their plain model program too, which finishProps prepares for the drawn level only (renderRetainedProps).
        for (Renderable part : parts) { prepareTerrainMaterial(part.material, part.meshPart.mesh.getVertexAttributes()); }
        prepareInstanced(parts, true);
        prepareInstanced(fades, true);
    }

    /** Driver links continue across loading frames. Retained samples are checked again when lighting flags change. */
    private void prepareTerrainMaterials() {
        if (terrainMaterialSamples.isEmpty() && !columns) {
            // Start the common program while CPU workers build the board. Chunk materials queue any mixed,
            // ice or volcanic variants they actually use; a uniform board never needs a hypothetical blend.
            // The Classic columns draw no sculpted material.
            prepareTerrainMaterial(sculptMaterial(BoardScene.Surface.GRASS), MeshBatch.STANDARD);
        }
        if (terrainMaterialPreparation == null) { terrainMaterialPreparation = new GpuGlsl.Preparation(); }
        // Asking for a program whose link runs assembles its sources again, each loading frame for minutes when nothing
        // is cached: ask again once a link finished, or the samples or the light changed. A change this misses waits
        // for the next link to finish.
        List<Object> asked = List.of(terrainMaterialSamples.size(), environment.getMask(), environmentLighting.flags(),
              environment.shadowMap != null, fallShadowSamples.size());
        if (asked.equals(terrainMaterialsAsked) && terrainMaterialPreparation.linking()
              && !terrainMaterialPreparation.finished()) {
            return;
        }
        terrainMaterialsAsked = null;
        boolean everySample = true;
        terrainMaterialEnvironment = environment.getMask();
        terrainMaterialFlags = environmentLighting.flags();
        terrainMaterialShadows = environment.shadowMap != null;
        terrainMaterialsReady = true;
        int programs = 0, linked = 0;
        for (Renderable sample : terrainMaterialSamples) {
            boolean twinned = prepasses(prepass(sample.material));
            programs += twinned ? 2 : 1;
            // Beside interactive frames (an edit, the editor's samples) the rest wait once a frame spent its budget.
            if (GpuGlsl.overBudget()) {
                everySample = false;
                continue;
            }
            long start = System.nanoTime();
            boolean colour = terrainMaterialPreparation.run(() ->
                  sample.shader = batch.getShaderProvider().getShader(sample));
            // Its depth twin links here too, after it, behind the loading stage, never at a first draw.
            boolean twin = colour && twinned && terrainMaterialPreparation.run(() ->
                  prepassTwins.put(shaderGroup(sample.shader), GpuShaderProvider.unwrap(twinOf(sample))));
            GpuGlsl.spent(System.nanoTime() - start);
            linked += (colour ? 1 : 0) + (twin ? 1 : 0);
        }
        // Fall pieces in the shadow map, through the shadow draw's own provider.
        for (Renderable sample : fallShadowSamples) {
            programs++;
            if (GpuGlsl.overBudget()) {
                everySample = false;
                continue;
            }
            if (terrainMaterialPreparation.run(() ->
                  sample.shader = depthBatch.getShaderProvider().getShader(sample))) { linked++; }
        }
        if (linked < programs) { terrainMaterialsReady = false; }
        if (everySample) { terrainMaterialsAsked = asked; }
        terrainPrograms = programs;
        terrainProgramsLinked = linked;
    }

    /** A warm-up sample's depth twin, from the twin provider: never the colour program the sample suggests. */
    private Shader twinOf(Renderable sample) {
        if (prepassShaders == null) {
            prepassShaders = GpuShaderManager.provider("Terrain depth", () -> new TerrainShaders(true));
        }
        Shader colour = sample.shader;
        sample.shader = null;
        try { return prepassShaders.getShader(sample); } finally { sample.shader = colour; }
    }

    private void drainRetired(long deadline) {
        while (!retiredChunks.isEmpty() && System.nanoTime() < deadline) { retiredChunks.removeFirst().dispose(); }
        if (retiredChunks.isEmpty()) {
            ground.releaseRetiredPages();
            scenery.releaseRetiredPages();
        }
    }

    private void replaceDetail(int index, Chunk next) {
        scanDue = true;
        scarSurfaceRevision++;
        flagScene++;
        Chunk old = chunks.set(index, next);
        // A terrain level can change in the middle of a plant's dissolve. Keep the live stand and its GPU
        // lists together when placement is identical. The cached chunk takes the other set to own and release.
        if (old.scatterStand.trees.equals(next.scatterStand.trees)) {
            var stand = next.scatterStand;
            var list = next.scatterList;
            var fades = next.scatterFades;
            next.scatterStand = old.scatterStand;
            next.scatterList = old.scatterList;
            next.scatterFades = old.scatterFades;
            old.scatterStand = stand;
            old.scatterList = list;
            old.scatterFades = fades;
            next.viewed = old.viewed;
        }
        // Only the installed version owns the current pair and its job. A cached terrain version would otherwise
        // pin an obsolete list across a commit and could resume a stale wait in the middle of a dissolve.
        next.plantCache = old.plantCache;
        next.plantDissolve = old.plantDissolve;
        next.plantJob = old.plantJob;
        next.plantsWaiting = old.plantsWaiting;
        next.plantsChanged = true;
        old.plantCache = null;
        old.plantDissolve = null;
        old.plantJob = null;
        old.plantsWaiting = false;
        canopyStale = true;
        groundCover.installed(old.bounds);
        groundCover.installed(next.bounds);
        // A level kept while structures came down or were restored, or while the Tactical View hides buildings, draws
        // them as they are now.
        if (next.fallsRevision != destruction.revision() || !hiddenBuildings.isEmpty()) { refallChanged(next); }
        levelsPending |= next.levelsStale;
        holdFalls(next);
        if (!destruction.isEmpty()) { falls.takeRubble(); }
        editorPropsInstalled = true;
        if (old.lod == TerrainLod.FAR) {
            // The far level stays for the board's life (farCache), beside whatever the cache holds of this chunk.
            Chunk before = farCache.put(index, old);
            if (before != null) { before.dispose(); }
        } else {
            Chunk evicted = detailCache.remove(index);
            if (evicted != null) { evicted.dispose(); }
            detailCache.put(index, old);
            if (detailCache.size() > 8) {
                var oldest = detailCache.entrySet().iterator();
                oldest.next().getValue().dispose();
                oldest.remove();
            }
        }
        terrainBatch.clear();
        pickingSurfaces.clear();
        // It alone takes the view's scale (updateDetail): every chunk again walked the whole board's props for each
        // chunk a pan brought in.
        next.levelScale = Float.NaN;
        scalesDue = true;
        // A refined chunk casts its terrain at finer detail. The cached shadow serves until refinement settles
        // (GpuTerrainShadows.render): drawing every chunk and tree again for each one cost 3-6 ms a time on an Iris Xe.
        shadowMap.refined(next.bounds);
        fitShadowBounds();
    }

    /** Fallen limbs are the only terrain props whose geometry follows the unit scale setting. */
    private static boolean hasLimb(BoardScene.Tile tile) {
        return tile.features().stream().anyMatch(feature -> feature.kind() == BoardScene.FeatureKind.LIMB);
    }

    /** Whether a build from {@code next} would draw the same as {@code tiles}'; {@code columns} for a Classic build. */
    static boolean sameTerrain(List<BoardScene.Tile> tiles, List<BoardScene.Tile> next, boolean columns) {
        if (tiles == next) { return true; }
        if (tiles == null || tiles.size() != next.size()) { return false; }
        for (int i = 0; i < tiles.size(); i++) {
            BoardScene.Tile before = tiles.get(i), after = next.get(i);
            if (!before.sameGeometry(after) || before.blackIce() != after.blackIce()
                  || columns && !sameColumnArt(before, after)) { return false; }
        }
        return true;
    }

    /** Initial CPU build of one chunk. All chunks of a revision share its decal index and road masks. */
    static Prepared prepare(BoardScene scene, int startX, int startY, float floor, TerrainLod lod,
          Map<Coords, BoardFlow.Current> currents, TerrainSettings settings, Map<Coords, List<BoardDecals.Stamp>> paint,
          Runnable check, TerrainLoadProgress progress, GpuRoads.Masks masks) {
        return prepare(scene, startX, startY, floor, lod, currents, settings, Set.of(), Map.of(), check, progress,
              masks, paint, Map.of(), null, Map.of(), null, lod);
    }

    /** One installation serves all zoom levels. Keep the full reed lattice for camera-selected density prefixes. */
    static Prepared preparePersistent(BoardScene scene, int startX, int startY, float floor, TerrainLod lod,
          Map<Coords, BoardFlow.Current> currents, TerrainSettings settings, Map<Coords, List<BoardDecals.Stamp>> paint,
          Runnable check, TerrainLoadProgress progress, GpuRoads.Masks masks, BoardPlanting planting) {
        return prepare(scene, startX, startY, floor, lod, currents, settings, Set.of(), Map.of(), check, progress,
              masks, paint, Map.of(), planting, Map.of(), null, TerrainLod.FULL);
    }

    private static Prepared prepare(BoardScene scene, int startX, int startY, float floor, TerrainLod lod,
          Map<Coords, BoardFlow.Current> currents, TerrainSettings settings, Set<Coords> reused,
          Map<Coords, BoardSurface.WaterGeometry> waterShapes, Runnable check, TerrainLoadProgress progress,
          GpuRoads.Masks masks, Map<Coords, List<BoardDecals.Stamp>> paint,
          Map<Coords, BoardTacticalGeometry.Surface> paintSurfaces, BoardPlanting planting,
          Map<Coords, BoardPlants> keptPlants, FieldBoard fieldBoard, TerrainLod reedLod) {
        var obstacles = new BoardObstacles.Cache(scene.groundScene());
        // The height field's hexes (TerrainField): evaluated here, on this worker, from the scene revision's inputs.
        ChunkField field = fieldBoard == null ? null
              : new ChunkField(fieldBoard, GroundFamilies.ON ? scene : null, lod, floor);
        Map<Coords, ChunkMesh.Hex> fieldMeshes = new java.util.concurrent.ConcurrentHashMap<>();
        check.run();
        // Sculpting is pure CPU work per hex: prepare the chunk's surfaces and cliffs in parallel, then build meshes.
        List<BoardScene.Tile> chunkTiles = new ArrayList<>();
        for (int x = startX; x < Math.min(scene.width(), startX + CHUNK_SIZE); x++) {
            for (int y = startY; y < Math.min(scene.height(), startY + CHUNK_SIZE); y++) {
                Coords coords = new Coords(x, y);
                if (!reused.contains(coords)) { chunkTiles.add(scene.tile(coords)); }
            }
        }
        Map<Coords, BoardSurface> surfaces = new java.util.concurrent.ConcurrentHashMap<>();
        progress.begin("surfaces", chunkTiles.size() + reused.size());
        waterShapes.forEach((coords, shape) -> surfaces.put(coords, shape.surface(scene)));
        // An evicted query snapshot is reconstructed only for an edit that actually needs that water again.
        for (Coords coords : reused) {
            if (scene.tile(coords).liquid().present()) {
                surfaces.computeIfAbsent(coords, key -> new BoardSurface(scene, scene.tile(key), lod));
            }
            progress.advance();
        }
        chunkTiles.parallelStream().forEach(tile -> settings.run(() -> obstacles.run(() -> {
            check.run();
            ChunkField.Block block = field == null ? null : field.block(tile.coords());
            surfaces.put(tile.coords(), block == null ? new BoardSurface(scene, tile, lod) : fieldSurface(scene, tile, lod, block, fieldBoard));
            progress.advance();
        })));
        Map<Coords, int[]> palettes = field == null || !GroundFamilies.ON ? Map.of()
              : fieldPalettes(field, chunkTiles);
        // The far level's ground beside COARSE's (HEXFAN, TerrainLod#DISTANT): a frame draws it instead of COARSE's
        // field ground where the camera asks for the far level (fieldWeights), so that change needs no build.
        ChunkField farField = field != null && lod == TerrainLod.COARSE
              ? new ChunkField(fieldBoard, GroundFamilies.ON ? scene : null, TerrainLod.DISTANT, floor) : null;
        Map<Coords, int[]> farPalettes = farField == null || !GroundFamilies.ON ? Map.of() : fieldPalettes(farField, chunkTiles);
        Map<Coords, ChunkMesh.Hex> farMeshes = new java.util.concurrent.ConcurrentHashMap<>();
        // A hex the field takes beside a chunk hex it does not take lends that hex's walls (BoardSurface#sides) its
        // field surface, not today's whole one.
        if (field != null) {
            for (BoardScene.Tile tile : chunkTiles) {
                if (field.block(tile.coords()) != null) { continue; }
                for (int d = 0; d < 6; d++) {
                    Coords next = tile.coords().translated(d);
                    ChunkField.Block block = surfaces.containsKey(next) ? null : field.block(next);
                    if (block != null) {
                        BoardScene.Tile neighbour = scene.tile(next);
                        surfaces.put(next, settings.call(
                              () -> fieldSurface(scene, neighbour, lod, block, fieldBoard)));
                    }
                }
            }
        }
        // Every neighbour's top is complete before cliff construction borrows it. Each task still owns its walls.
        progress.begin("cliffs", chunkTiles.size());
        chunkTiles.parallelStream().forEach(tile -> settings.run(() -> obstacles.run(() -> {
            check.run();
            BoardSurface surface = surfaces.get(tile.coords());
            if (!surface.farHex() && (surface.relief.sculpted() || BoardGeometry.tuning().stepsBetweenTops())) {
                surface.walls(scene, floor, surfaces);
            }
            progress.advance();
        })));
        Map<Coords, BoardTacticalGeometry.Surface> topography = new java.util.concurrent.ConcurrentHashMap<>();
        topography.putAll(paintSurfaces);
        Map<Coords, BoardPlants> plants = new java.util.concurrent.ConcurrentHashMap<>();
        Map<Coords, SculptPlan> sculpts = new java.util.concurrent.ConcurrentHashMap<>();
        Map<Coords, Map<BoardSurface.Side, List<BoardSurface.Face>>> walls = new java.util.concurrent.ConcurrentHashMap<>();
        progress.begin("topography", chunkTiles.size());
        chunkTiles.parallelStream().forEach(tile -> settings.run(() -> obstacles.run(() -> {
            check.run();
            BoardSurface surface = surfaces.get(tile.coords());
            topography.put(surface.tile.coords(), BoardTacticalGeometry.Surface.of(surface, scene, floor));
            ChunkField.Block block = field == null ? null : field.block(tile.coords());
            if (block != null) {
                // Molten rock wets no ground: its own hex's and its banks' stay dry rock (today's draw in the bank's
                // material, without the water's tint).
                BoardScene.Tile water = tile.liquid().molten() ? null
                      : tile.liquid().present() ? tile : FieldWater.beside(scene, fieldBoard, tile.coords());
                BoardScene.Tile[] untaken = FieldWater.untakenWater(scene, fieldBoard, tile.coords());
                fieldMeshes.put(tile.coords(), ChunkMesh.of(block, water, fieldBoard.shore, palettes.get(tile.coords()), untaken));
                ChunkField.Block far = farField == null ? null : farField.block(tile.coords());
                if (far != null) { farMeshes.put(tile.coords(), ChunkMesh.of(far, water, fieldBoard.shore, farPalettes.get(tile.coords()), untaken)); }
            } else if (surface.relief.sculpted()) {
                sculpts.put(surface.tile.coords(), prepareSculpt(scene, surface.tile, surface, floor, lod, surfaces));
            } else {
                // Side sampling can scan thousands of top faces. Keep it on the terrain worker, like sculpted cliffs.
                walls.put(tile.coords(), prepareWalls(scene, surface, floor, surfaces));
            }
            progress.advance();
        })));
        // A reused hex whose paint changed grows again on its retained support: no plant grows through paint.
        List<BoardScene.Tile> plantingTiles = new ArrayList<>(chunkTiles);
        paintSurfaces.keySet().forEach(at -> plantingTiles.add(scene.tile(at)));
        progress.begin("vegetation", planting == null ? plantingTiles.size() : 1);
        if (planting != null) {
            // A game's original roots: the ones this chunk drew already, the rest planted as at the game's start.
            plants.putAll(planting.roots(plantingTiles, reedLod, surfaces, keptPlants, settings, check, fieldBoard, scene));
            progress.advance();
        } else {
            plantingTiles.parallelStream().forEach(tile -> settings.run(() -> obstacles.run(() -> {
                check.run();
                // Ground cover stands on this finished support and installs with it: it never trails or outlives its ground.
                BoardPlants planted = BoardPlants.plant(scene, tile, topography.get(tile.coords()), reedLod,
                      paint.getOrDefault(tile.coords(), List.of()));
                if (planted != null) { plants.put(tile.coords(), planted); }
                progress.advance();
            })));
        }
        // A bridge's footing borrows its hex and that hex's ring (BoardBridgeFooting#ground), outside the chunk too: there
        // they are the field's surfaces where the field takes them, so landings and piers stand on the field's ground.
        if (field != null) {
            Set<Coords> borrowed = new HashSet<>();
            for (BoardScene.Tile tile : chunkTiles) {
                for (Coords at : tile.coords().allAtDistanceOrLess(1)) {
                    BoardScene.Tile next = scene.tile(at);
                    if (next != null && BoardBridge.feature(next) != null) { borrowed.addAll(at.allAtDistanceOrLess(1)); }
                }
            }
            borrowed.removeIf(at -> scene.tile(at) == null || surfaces.containsKey(at));
            borrowed.parallelStream().forEach(at -> settings.run(() -> {
                ChunkField.Block block = field.block(at);
                if (block != null) { surfaces.putIfAbsent(at, fieldSurface(scene, scene.tile(at), lod, block, fieldBoard)); }
            }));
        }
        Infrastructure infrastructure = prepareInfrastructure(scene, chunkTiles, lod, settings, surfaces, check, progress, masks, false);
        progress.begin("water", 2);
        var water = obstacles.call(() -> GpuWaterShader.Field.prepare(scene, currents, surfaces, false, fieldBoard));
        progress.advance();
        var lava = obstacles.call(() -> GpuWaterShader.Field.prepare(scene, currents, surfaces, true, null));
        progress.advance();
        progress.begin("masks", 3);
        return new Prepared(surfaces, water, lava, topography, plants, sculpts, currents, infrastructure.roads(),
              infrastructure.bridges(), infrastructure.bridgeShapes(), walls, reused, paint, false, infrastructure.authored(),
              plantSupports(scene, chunkTiles, lod, surfaces, reused, settings, check, planting, fieldBoard, floor),
              false, fieldMeshes,
              farMeshes);
    }

    /**
     * The palette of each field hex's draw that has a cover border (FieldCover#draws): the chunk's hexes that are built
     * now, in their fixed order. A reused hex keeps its mesh and with it the palette of its earlier draw. A hex without
     * a border draws in its surface's material, as without the cover weights.
     */
    /** A field hex's surface as a chunk builds it: its block's ground and, for a water hex, its water (FieldWater#fill). */
    static BoardSurface fieldSurface(BoardScene scene, BoardScene.Tile tile, TerrainLod lod, ChunkField.Block block,
          FieldBoard fieldBoard) {
        BoardSurface surface = new BoardSurface(scene, tile, lod, block);
        surface.contained(fieldBoard.wallFaces(tile.coords()));
        if (tile.liquid().present()) { FieldWater.fill(scene, surface, fieldBoard, block); }
        return surface;
    }

    private static Map<Coords, int[]> fieldPalettes(ChunkField field, List<BoardScene.Tile> tiles) {
        List<ChunkField.Block> blocks = new ArrayList<>();
        for (BoardScene.Tile tile : tiles) {
            ChunkField.Block block = field.block(tile.coords());
            if (block != null && block.cover() != null) { blocks.add(block); }
        }
        int[][] entries = new int[blocks.size()][];
        for (int h = 0; h < entries.length; h++) { entries[h] = blocks.get(h).cover().covers(); }
        FieldCover.Draws draws = FieldCover.draws(entries);
        Map<Coords, int[]> palettes = new HashMap<>();
        for (int h = 0; h < entries.length; h++) { palettes.put(blocks.get(h).coords(), draws.palettes()[draws.draw()[h]]); }
        return palettes;
    }

    /**
     * Natural plants stand on full-detail support whatever the chunk's level, so zooming moves none of them and rerolls
     * no colony's collision retries. Made here so that the render thread's collection only reads it. A full-detail
     * chunk's finished surfaces answer those queries identically and are shared.
     */
    private static Map<Coords, BoardSurface> plantSupports(BoardScene scene, List<BoardScene.Tile> chunkTiles, TerrainLod lod,
          Map<Coords, BoardSurface> surfaces, Set<Coords> reused, TerrainSettings settings, Runnable check,
          BoardPlanting planting, FieldBoard field, float floor) {
        Map<Coords, BoardScene.Tile> needed = new HashMap<>();
        for (var tile : chunkTiles) {
            if (planting != null && planting.cleared(tile.coords()) && tile.features().isEmpty()) { continue; }
            // Field scatter is already on the chunk's own surface at each detail. Only changed ground
            // needs the original support reconstructed for it.
            if (planting != null && lod != TerrainLod.FAR && scene.ground().tiles() != planting.scene.tiles()
                  && planting.retainsField(tile.coords())) {
                needed.put(tile.coords(), tile);
            }
            for (var feature : BoardMultiHexBuilding.withTrees(scene, tile, tile.features())) {
                if (!naturalPlant(feature) && (feature.kind() != BoardScene.FeatureKind.SCATTER || tile.liquid().present()
                      || surfaces.get(tile.coords()) == null || surfaces.get(tile.coords()).ramps != 0)) { continue; }
                // A game's tree placed before stands on its saved pose at every detail: its support is not read again.
                if (planting != null && feature.kind() == BoardScene.FeatureKind.TREE
                      && planting.posed(tile.coords(), feature)) { continue; }
                needed.put(tile.coords(), tile);
                // A coral's wide roots rest on the hexes around it as well.
                if (feature.asset().startsWith("mars/")) {
                    for (int direction = 0; direction < 6; direction++) {
                        var next = scene.tile(tile.coords().translated(direction));
                        if (next != null) { needed.put(next.coords(), next); }
                    }
                }
            }
        }
        Map<Coords, BoardSurface> result = new java.util.concurrent.ConcurrentHashMap<>();
        needed.values().parallelStream().forEach(tile -> settings.run(() -> {
            check.run();
            var own = lod == TerrainLod.FULL && !reused.contains(tile.coords()) ? surfaces.get(tile.coords()) : null;
            // A game's plants stand on the original ground: this chunk's own surface while no ground has changed.
            boolean original = planting == null || scene.ground().tiles() == planting.scene.tiles();
            result.put(tile.coords(), own != null && original ? own
                  : planting != null ? planting.support(tile.coords(), field, scene)
                  : fullSupport(scene, tile, field, floor));
        }));
        return result;
    }

    /** Full-detail support without a planting: the field's surface where {@code field} takes the hex, else today's. */
    private static BoardSurface fullSupport(BoardScene scene, BoardScene.Tile tile, FieldBoard field, float floor) {
        ChunkField.Block block = field == null || !field.taken(tile.coords()) ? null
              : new ChunkField(field, GroundFamilies.ON ? scene : null, TerrainLod.FULL, floor).alone(tile.coords());
        return block == null ? new BoardSurface(scene, tile) : fieldSurface(scene, tile, TerrainLod.FULL, block, field);
    }

    static boolean naturalPlant(BoardScene.Feature feature) {
        return feature.kind() == BoardScene.FeatureKind.TREE && !feature.authoredPlacement()
              || feature.kind() == BoardScene.FeatureKind.SCATTER && BoardFungus.asset(feature.asset());
    }

    /**
     * The roads painting a hex's ground: those nearby at its level ({@link BoardRoad#nearby}) and, in Enhanced, a
     * neighbour's at another level whose carriageway reserves part of this hex.
     */
    private static List<BoardRoad> painting(BoardScene scene, BoardScene.Tile tile, boolean columns) {
        // Classic's water column shows its liquid only.
        if (columns && tile.liquid().present()) { return List.of(); }
        var result = new ArrayList<>(columns ? BoardRoad.nearbyDry(scene, tile) : BoardRoad.nearby(scene, tile));
        for (int d = 0; d < 6 && !columns; d++) {
            var source = scene.neighbor(tile, d);
            if (source != null && source.floor() != tile.floor() && BoardRoad.rendered(source)
                  && BoardRoadGrade.reaches(scene, source, tile)) { result.add(BoardRoad.of(scene, source)); }
        }
        return result;
    }

    /** Shared carriageways, paint and rail supports; Classic natural decks use a full hex cap. */
    private record Infrastructure(Map<Coords, List<RoadPatch>> roads, Map<Coords, BoardBridge.Deck> bridges,
          Map<Coords, BoardBridge.Shape> bridgeShapes, Map<GpuAuthoredBuilding.Layout, GpuAuthoredBuilding.Prepared> authored) { }

    /**
     * A road's paint where it lies on its ground, with the key of each coat's mask: the same for every hex it reaches, so a
     * chunk builds it once. Those hexes' workers then only read it.
     */
    private record RoadPaint(BoardRoad road, List<RoadCoat> coats) { }

    private record RoadCoat(GpuRoads.Patch patch, int density, Object maskKey) { }

    private static RoadPaint roadPaint(BoardScene scene, BoardScene.Tile source, BoardRoad shared, TerrainLod lod, boolean columns) {
        // A road ending on a cliff's top wears out to gravel at the rim (Enhanced).
        BoardRoad road = GpuRoads.painted(scene, source, shared, columns);
        List<RoadCoat> coats = new ArrayList<>();
        for (var patch : GpuRoads.patches(scene, source, road, shared, lod)) {
            road.clipPaint(patch.shape());
            // An Area caches its bounds when first asked: settled here, before other workers read it.
            patch.shape().getBounds2D();
            // The paved wear field needs fewer samples (GpuRoads#maskDensity), in both views; paint and the coats' edges
            // keep theirs.
            int density = GpuRoads.maskDensity(patch, lod);
            coats.add(new RoadCoat(patch, density, GpuRoads.maskKey(road, patch, density)));
        }
        return new RoadPaint(road, coats);
    }

    private static Infrastructure prepareInfrastructure(BoardScene scene, List<BoardScene.Tile> chunkTiles,
          TerrainLod lod, TerrainSettings settings, Map<Coords, BoardSurface> surfaces, Runnable check,
          TerrainLoadProgress progress, GpuRoads.Masks masks, boolean columns) {
        Map<Coords, List<RoadPatch>> roads = new java.util.concurrent.ConcurrentHashMap<>();
        Map<Coords, BoardBridge.Deck> bridges = new java.util.concurrent.ConcurrentHashMap<>();
        Map<Coords, BoardBridge.Shape> bridgeShapes = new java.util.concurrent.ConcurrentHashMap<>();
        Map<Coords, RoadPaint> paints = new java.util.concurrent.ConcurrentHashMap<>(2 * chunkTiles.size());
        progress.begin("roads", chunkTiles.size());
        chunkTiles.parallelStream().forEach(tile -> settings.run(() -> {
            check.run();
            BoardSurface surface = surfaces.get(tile.coords());
            List<RoadPatch> patches = new ArrayList<>();
            var mineralGround = columns ? null : GpuMineralGround.prepare(scene, tile, surface);
            if (mineralGround != null) {
                patches.add(new RoadPatch(mineralGround.patch(), masks.share(mineralGround.mask()),
                      mineralGround.triangles(), false, tile));
            }
            for (BoardRoad shared : surface == null ? List.<BoardRoad>of() : painting(scene, surface.tile, columns)) {
                // The far level paints a road on its own hex only: what spills past the hex's edge is under a pixel.
                if (lod == TerrainLod.FAR && !shared.coords().equals(tile.coords())) { continue; }
                var source = scene.tile(shared.coords());
                var paint = paints.computeIfAbsent(source.coords(), at -> roadPaint(scene, source, shared, lod, columns));
                for (var coat : paint.coats()) {
                    check.run();
                    var patch = coat.patch();
                    var triangles = GpuRoads.drape(source, surface, patch);
                    if (!triangles.isEmpty() && !patch.shape().isEmpty()) {
                        var mask = masks.mask(coat.maskKey(), () -> GpuRoads.mask(paint.road(), patch, coat.density()), check);
                        float scale = BoardGeometry.hexScale();
                        mask = new GpuRoads.MaskData(mask.pixels(),
                              mask.x() + (BoardGeometry.centerX(source.coords()) - BoardGeometry.centerX(tile.coords())) / scale,
                              mask.y() + (BoardGeometry.centerY(source.coords()) - BoardGeometry.centerY(tile.coords())) / scale,
                              mask.width(), mask.height());
                        patches.add(new RoadPatch(patch, masks.share(mask), triangles, false, source));
                    }
                }
                // A road into a portal carries its verges and markings on along the tunnel's floor.
                for (var tunnel : columns || source != tile ? List.<BoardTunnel>of() : BoardTunnel.entrances(scene, tile)) {
                    if (tunnel.bridge()) { continue; }
                    BoardRoad through = GpuRoads.through(shared, tunnel);
                    for (var patch : GpuRoads.tunnelPatches(tile, through, tunnel, lod)) {
                        patches.add(new RoadPatch(patch, masks.share(GpuRoads.tunnelMask(tile, through, patch, tunnel)),
                              GpuRoads.tunnelFloor(tunnel, patch), true, tile));
                    }
                }
            }
            for (var feature : tile.features()) {
                if (!feature.asset().equals("bridge")) { continue; }
                var deck = BoardBridge.deck(scene, tile);
                bridges.put(tile.coords(), deck);
                // A fallen rock arch leaves nothing standing.
                if (feature.ruined() && deck.natural()) { continue; }
                // A rock arch has no piers. A built deck's piers join its shape: drawn, shadowed and picked with it in every view.
                // A deck's road is painted on its own sides; a clean deck shows its top (builtBridge, a rock arch's rock).
                if (deck.natural()) {
                    var arch = BoardNaturalBridge.build(scene, tile, deck, lod, surfaces, columns);
                    bridgeShapes.put(tile.coords(), arch);
                    if (deck.kind() == BoardRoad.Kind.NONE) { continue; }
                    // A road on a rock arch lies on its top, as rails do.
                    BoardRoad road = deck.road(tile.coords()).approachMarkings(scene, tile, true)
                          .control(megamek.common.board.HexAppearance.trafficControl(tile.appearance(), "bridgeRoad", deck.roadExits()));
                    for (var patch : GpuRoads.deckPatches(tile, deck, road, lod)) {
                        check.run();
                        if (patch.shape().isEmpty()) { continue; }
                        patches.add(new RoadPatch(patch, masks.share(GpuRoads.mask(road, patch)),
                              GpuRoads.deck(patch, arch, 0), true, tile));
                    }
                    continue;
                }
                var footing = BoardBridgeFooting.build(scene, tile, lod, surfaces, columns);
                // A fallen span's road stays painted on its landings, which still stand (builtShape).
                var shape = builtShape(scene, tile, deck, footing, lod, surfaces, columns);
                if (!shape.facets().isEmpty()) { bridgeShapes.put(tile.coords(), shape); }
                if (deck.kind() == BoardRoad.Kind.NONE) { continue; }
                var painted = footing.paint(deck);
                BoardRoad road = painted.road(deck, tile.coords()).approachMarkings(scene, tile, true)
                      .control(megamek.common.board.HexAppearance.trafficControl(tile.appearance(), "bridgeRoad", deck.roadExits()));
                for (var patch : GpuRoads.deckPatches(tile, deck, road, painted, lod)) {
                    check.run();
                    if (patch.shape().isEmpty()) { continue; }
                    patches.add(new RoadPatch(patch, masks.share(GpuRoads.mask(road, patch)),
                          GpuRoads.deck(tile, feature, patch, painted, surfaces, shape), true, tile));
                }
            }
            if (!patches.isEmpty()) { roads.put(tile.coords(), patches); }
            progress.advance();
        }));
        // A ground rail can ride a ramp owned by a reused bridge or one in the next chunk. Prepare that
        // support on this worker too; route building must not depend on which chunk installs first.
        for (var tile : chunkTiles) {
            for (var feature : tile.features()) {
                for (var next : BoardRail.approaches(scene, tile, feature)) {
                    check.run();
                    bridgeShapes.computeIfAbsent(next.coords(), at -> {
                        var deck = BoardBridge.deck(scene, next);
                        // A fallen rock arch carries nothing; computeIfAbsent keeps no null.
                        if (deck.natural()) {
                            return BoardBridge.feature(next).ruined() ? null
                                  : BoardNaturalBridge.build(scene, next, deck, lod, surfaces, columns);
                        }
                        var shape = builtShape(scene, next, deck, BoardBridgeFooting.build(scene, next, lod, surfaces, columns),
                              lod, surfaces, columns);
                        return shape.facets().isEmpty() ? null : shape;
                    });
                }
            }
        }
        return new Infrastructure(roads, bridges, bridgeShapes, GpuAuthoredBuilding.prepare(scene, chunkTiles));
    }

    /**
     * A built bridge's shape on its {@code footing}: its deck with its piers, or once its span fell what still stands of
     * it, its landings and the piers under its joints ({@link BoardBridgeFooting#ruin}).
     */
    private static BoardBridge.Shape builtShape(BoardScene scene, BoardScene.Tile tile, BoardBridge.Deck deck,
          BoardBridgeFooting footing, TerrainLod lod, Map<Coords, BoardSurface> surfaces, boolean columns) {
        return BoardBridge.feature(tile).ruined() ? footing.ruin(scene, tile, deck, lod, surfaces, columns)
              : footing.withDeck(scene, tile, deck, lod, surfaces, columns);
    }

    /** Natural walls share their completed mesh with picking; unsculpted walls follow their straight sides. */
    static Map<BoardSurface.Side, List<BoardSurface.Face>> prepareWalls(BoardScene scene, BoardSurface surface,
          float floor, Map<Coords, BoardSurface> surfaces) {
        if (surface.farHex()) { return surface.farWalls(scene, floor); }
        Map<BoardSurface.Side, List<BoardSurface.Face>> result = new LinkedHashMap<>();
        Set<Integer> natural = new HashSet<>();
        for (BoardSurface.Side side : surface.sides(scene, floor, surfaces)) {
            if (BoardFeatures.shaft(surface.tile)) {
                result.put(side, surface.straightWalls(List.of(side)));
            } else if (surface.relief.naturalEdge(side.edge())) {
                if (natural.add(side.edge())) {
                    result.put(side, surface.walls(scene, floor, surfaces).stream()
                          .filter(face -> face.landEdge() == side.edge()).toList());
                }
            } else {
                result.put(side, surface.relief.walls(List.of(side), surfaces));
            }
        }
        // Where a far hex may meet it, the DISTANT hex's skirts (BoardSurface#distantSkirts).
        result.putAll(surface.distantSkirts(scene));
        return result;
    }

    /** GpuSurfaceBlend#prepare at its full spacing; the far level's fans keep their triangles (its #spacing). */
    private static Map<GpuSurfaceBlend.Palette, List<GpuSurfaceBlend.Triangle>> blend(TerrainLod lod, BoardScene scene,
          BoardScene.Tile tile, List<BoardSurface.Face> faces, Function<Vector3, MeshPartBuilder.VertexInfo> vertices) {
        return GpuSurfaceBlend.prepare(scene, tile, faces, vertices,
              GpuSurfaceBlend.spacing(lod == TerrainLod.FAR ? lod : TerrainLod.FULL));
    }

    /** Natural sides, retaining walls and far bank bands use the same relief normals and cliff-foot samples. */
    static Map<GpuSurfaceBlend.Palette, List<GpuSurfaceBlend.Triangle>> blendBank(TerrainLod lod, BoardScene scene,
          BoardSurface surface, List<BoardSurface.Face> faces) {
        return blend(lod, scene, scene.tile(surface.tile.coords()), faces,
              p -> sculptVertex(p, surface.relief.shade(p), Float.NaN, surface));
    }

    /** Collect the existing approach faces for concrete and leave the remaining terrain on its native material. */
    static List<BoardSurface.Face> collectBridgeSupports(BoardSurface surface, List<BoardSurface.Face> faces,
          List<BoardSurface.Face> supports) {
        if (surface.ramps == 0) { return faces; }
        var ground = new ArrayList<BoardSurface.Face>();
        for (var face : faces) {
            if (surface.bridgeSupport(face)) { supports.add(face); }
            else { ground.add(face); }
        }
        return ground;
    }

    /**
     * A Classic hex: its tileset column, then the features a Classic build keeps
     * ({@link #columnFeature}) standing and painted on that column.
     */
    private void collectColumn(ChunkBuild build, BoardScene.Tile tile) {
        Coords coords = tile.coords();
        var column = build.prepared.topography().get(coords);
        GpuTilesetTerrain.write(tile, column,
              build.prepared.currents().getOrDefault(coords, BoardFlow.Current.STILL),
              at -> build.scene.tile(at).tileset() == null ? null : ground.region(new GroundSlot(at, false)),
              assets, build.layers.get(Layer.SOLID)::add, build.layers.get(Layer.LIQUID)::add, build.animations,
              build.chunk.bounds);
        if (tile.frozen() && tile.water()) {
            // Enhanced's ice sheet, just above the still water the column shows beneath it.
            float lift = GpuTilesetTerrain.LIQUID_LIFT * BoardGeometry.hexScale();
            build.layers.get(Layer.LIQUID).addTriangles(lakeIce(), meshes -> {
                for (var face : column.top()) {
                    iceTriangle(meshes.get(), new BoardSurface.Face(new Vector3(face.a()).add(0, 0, lift),
                          new Vector3(face.b()).add(0, 0, lift), new Vector3(face.c()).add(0, 0, lift),
                          BoardSurface.Finish.ICE), point -> Color.WHITE);
                }
            });
        }
        roads(build.layers.get(Layer.OVERLAY), build.prepared.roads().getOrDefault(coords, List.of()),
              build.prepared.surfaces().get(coords), build.chunk.ground.roadMasks, build.scene, tile, null);
        collectFeatures(build, tile, build.prepared.surfaces().get(coords), ground(build, coords));
    }

    private void collectTile(ChunkBuild build, BoardScene.Tile tile) {
        // Portals close the cliff cut in every build, including bridges suspended over space or sky.
        collectTunnels(build, tile);
        if (build.chunk.columns) {
            collectColumn(build, tile);
            return;
        }
        BoardScene scene = build.scene;
        Prepared prepared = build.prepared;
        Map<Coords, BoardSurface> surfaces = prepared.surfaces();
        Chunk chunk = build.chunk;
        float floor = build.floor;
        TerrainLod lod = chunk.lod;
        GpuTerrainLayer solid = build.layers.get(Layer.SOLID), scatter = build.layers.get(Layer.SCATTER),
              overlay = build.layers.get(Layer.OVERLAY), liquid = build.layers.get(Layer.LIQUID);
        Map<String, LiquidSurface> animations = build.animations;
        BoardSurface surface = surfaces.get(tile.coords());
        if (tile.backdrop().present()) {
            for (var face : surface.faces) {
                chunk.bounds.ext(face.a()).ext(face.b()).ext(face.c());
                if (tile.backdrop() == BoardBackdrop.SKY) {
                    solid.add(GpuBackdrop.material(tile.backdrop()), mesh -> surface(mesh, tile.coords(), face, null, 0));
                }
            }
            // Space is completely transparent. Its retained CPU surface supports picking and overlays only;
            // the atmosphere's shared skybox shows through without an opaque colour or depth plane.
            // Bridges and explicit structures remain physical objects over the aerospace background.
            roads(overlay, prepared.roads().getOrDefault(tile.coords(), List.of()), surface, chunk.ground.roadMasks, scene, tile, null);
            collectFeatures(build, tile, surface, new GroundView(surface.faces, BoardGeometry.groundZ(tile),
                  prepared.bridgeShapes().get(tile.coords())));
            return;
        }
        List<BoardSurface.Face> smoothTop = new ArrayList<>();
        List<BoardSurface.Face> outcrops = new ArrayList<>();
        List<BoardSurface.Face> banks = new ArrayList<>();
        List<BoardSurface.Face> bridgeSupports = new ArrayList<>();
        boolean sculpted = surface.relief.sculpted();
        Material magma = tile.liquid().volcanic() ? GpuMagmaShader.material(assets,
              tile.liquid().molten() ? GpuMagmaShader.BANK : GpuMagmaShader.CRUST, chunk.ground.lavaField) : null;
        // With the switch off nothing of the field runs here, not even this lookup.
        ChunkMesh.Hex fieldMesh = TerrainField.ON ? prepared.field().get(tile.coords()) : null;
        if (build.beachShore == null) {
            build.beachShore = beachShore(scene, prepared.currents(), build.x, build.y, CHUNK_SIZE);
        }
        // The wet deposit reaches less than half a hex. Dry sand can carry ridges across the rest
        // of the bank, including a neighbouring tile's share of a blended SAND cover.
        float[] beach = null;
        if (build.beachShore.length > 0) {
            boolean nearBeach = tile.groundCover().sand() > 0 || beachHex(scene, tile, prepared.currents());
            for (int direction = 0; direction < 6 && !nearBeach; direction++) {
                BoardScene.Tile next = scene.neighbor(tile, direction);
                nearBeach = next != null && (next.groundCover().sand() > 0 || beachHex(scene, next, prepared.currents()));
            }
            if (nearBeach) { beach = build.beachShore; }
        }
        if (beach != null && beach.length > BEACH_SHORE * 4) {
            // An intricate coast can overflow the shared list. One hex and its six neighbours always fit.
            beach = beachShore(scene, prepared.currents(), tile.coords().getX(), tile.coords().getY(), 1);
            if (beach.length == 0) { beach = null; }
        }
        if (fieldMesh != null) {
            fieldGround(solid, chunk, scene, tile, fieldMesh, surface, surfaces);
            ChunkMesh.Hex farMesh = prepared.far().get(tile.coords());
            if (farMesh != null) { fieldGroundMesh(build.layers.get(Layer.FAR_GROUND), scene, tile, farMesh, surface); }
        } else if (sculpted) {
            sculpt(solid, overlay, chunk, scene, tile, surface, surfaces, prepared.sculpts().get(tile.coords()), magma,
                  beach);
        }
        collectFieldScatter(build, tile, surface);
        if (tile.frozen() && tile.water()) {
            // One shared material in the existing transparent pass reveals the already-rendered bed/units.
            // No per-hex texture, refraction target or additional surface mesh is needed.
            liquid.addTriangles(lakeIce(), meshes -> drawnIce(meshes, surface));
            if (!surface.waterfalls.isEmpty()) {
                Material frozenFall = GpuIceShader.waterfall(material(rainNoise, true));
                frozenFall.set(new Ground(1), IntAttribute.createCullFace(GL20.GL_BACK));
                for (var frozen : surface.frozenFalls()) {
                    var frozenFaces = frozen.faces();
                    var frozenNormals = wallNormals(frozenFaces);
                    liquid.addTriangles(frozenFall, meshes -> {
                        for (int index = 0; index < frozenFaces.size(); index++) {
                            iceTriangle(meshes.get(), frozenFaces.get(index), point -> Color.WHITE, frozenNormals,
                                  frozen.uv(), index * 6);
                        }
                    });
                    for (var face : frozenFaces) { chunk.bounds.ext(face.a()).ext(face.b()).ext(face.c()); }
                }
            }
        }
        for (BoardSurface.Face face : sculpted ? List.<BoardSurface.Face>of() : surface.faces) {
            if (face.scatter()) { continue; }
            // Rough cover and dug ground are drawn by their models.
            if (face.finish() == BoardSurface.Finish.ROUGH || face.finish() == BoardSurface.Finish.DUG) { continue; }
            if (face.finish() == BoardSurface.Finish.ICE) { continue; }
            chunk.bounds.ext(face.a()).ext(face.b()).ext(face.c());
            // A Solaris elevator's platform draws its own top (BoardElevator).
            if (face.finish() == BoardSurface.Finish.TOP && BoardFeatures.shaft(tile)) { continue; }
            if (surface.bridgeSupport(face)) { bridgeSupports.add(face); continue; }
            if (tile.ultraSublevel()) {
                solid.add(pitMaterial(), mesh -> surface(mesh, tile.coords(), face, null, 0));
                continue;
            }
            // Flat road hexes keep their ground path, but their rocks use the same geology as sculpted hexes.
            if (magma == null && face.finish() == BoardSurface.Finish.OUTCROP) { outcrops.add(face); continue; }
            // A far water hex's bed fan and shore band (TerrainLod#FAR) are shaded as today's sculpted beds and shores
            // are: wet, by their depth.
            if (magma == null && surface.farHex()
                  && (face.finish() == BoardSurface.Finish.BED || face.finish() == BoardSurface.Finish.SHORE)) {
                outcrops.add(face);
                continue;
            }
            // A far bank band (BoardSurface#farBanks) is drawn as today's natural walls are.
            if (surface.farHex() && face.finish() == BoardSurface.Finish.CAP) {
                banks.add(face);
                continue;
            }
            // The physical family mapping on the retained road/approach/body geometry; volcanic ground its magma.
            smoothTop.add(face);
        }
        for (var group : byFamily(surface, outcrops).entrySet()) {
            float shore = tile.liquid().present() ? GpuWaterShader.palette(tile.liquid()) : Float.NaN;
            solid.addTriangles(shoreSand(sculptMaterial(group.getKey()), beach),
                  mesh -> sculptedFaces(mesh, surface, group.getValue(), shore, scene, surfaces));
        }
        if (!banks.isEmpty()) {
            blended(solid, blendBank(lod, scene, surface, banks), null, null, chunk.ground.lavaField, beach);
        }
        if (!sculpted && !smoothTop.isEmpty()) {
            Map<Vector3, Vector3> normals = wallNormals(smoothTop);
            blended(solid, blend(lod, scene, tile, smoothTop,
                  p -> vertex(p, normals.get(p), 99, 99,
                        new Color(1, (tile.elevation() + 64) / 255f, 0, 1))), scene, tile, chunk.ground.lavaField, beach);
        }
        if (!sculpted && !surface.retainingWalls.isEmpty()) {
            var walls = collectBridgeSupports(surface, surface.retainingWalls, bridgeSupports);
            blended(solid, blendBank(lod, scene, surface, walls), null, null, chunk.ground.lavaField, beach);
            for (var face : surface.retainingWalls) { chunk.bounds.ext(face.a()).ext(face.b()).ext(face.c()); }
        }
        if (!surface.containmentWalls.isEmpty()) {
            var panels = surface.containmentWalls;
            // Precast retaining walls share the tunnel portals' concrete.
            solid.add(material(assets.material("scenery/tunnel-concrete"), false), mesh -> {
                for (var face : panels) { panel(mesh, face); }
            });
            for (var face : panels) { chunk.bounds.ext(face.a()).ext(face.b()).ext(face.c()); }
        }
        if (!surface.pouredWalls.isEmpty()) {
            var poured = surface.pouredWalls;
            // A road built in concrete is walled in natural ground as in the concrete hex it ramps from.
            solid.addTriangles(sculptMaterial(BoardScene.Surface.CONCRETE),
                  mesh -> sculptedFaces(mesh, surface, poured, Float.NaN, scene, surfaces));
            for (var face : poured) { chunk.bounds.ext(face.a()).ext(face.b()).ext(face.c()); }
        }
        // A height-field hex has no sculpt plan and draws no curved copies (TerrainField): its coats lie flat.
        boolean curving = sculpted && fieldMesh == null && chunk.tessellated && chunk.lod == TerrainLod.FULL
              && GpuTessellation.available();
        roads(overlay, prepared.roads().getOrDefault(tile.coords(), List.of()), surface, chunk.ground.roadMasks, scene, tile,
              curving ? coatSupports(prepared.sculpts().get(tile.coords()), surface, scene, surfaces) : null);
        if (BoardFeatures.shaft(tile)) {
            // A Solaris elevator's platform, and raised, its lift open beneath it, down to the lowest ground beside it;
            // the hex's top and straight walls stay for picking only.
            List<BoardSurface.Face> shaftWalls = new ArrayList<>();
            prepared.walls().getOrDefault(tile.coords(), Map.of()).values().forEach(shaftWalls::addAll);
            var lift = BoardElevator.build(scene, tile.coords(), BoardGeometry.surfaceZ(tile), shaftWalls);
            solid.lift = true;
            addLift(solid, lift);
            solid.lift = false;
            lift.parts().values().forEach(faces -> faces.forEach(face -> chunk.bounds.ext(face.a()).ext(face.b()).ext(face.c())));
        }
        for (var wall : prepared.walls().getOrDefault(tile.coords(), Map.of()).entrySet()) {
            BoardSurface.Side side = wall.getKey();
            if (BoardFeatures.shaft(tile)) { continue; }
            if (magma != null) {
                blended(solid, blendBank(lod, scene, surface, wall.getValue()), null, null,
                      chunk.ground.lavaField, beach);
                for (var face : wall.getValue()) {
                    chunk.bounds.ext(face.a()).ext(face.b()).ext(face.c());
                }
                continue;
            }
            for (var face : wall.getValue()) { chunk.bounds.ext(face.a()).ext(face.b()).ext(face.c()); }
            var wallFaces = collectBridgeSupports(surface, wall.getValue(), bridgeSupports);
            if (wallFaces.isEmpty()) { continue; }
            if (surface.relief.naturalEdge(side.edge())) {
                blended(solid, blendBank(lod, scene, surface, wallFaces), null, null, chunk.ground.lavaField, beach);
                continue;
            }
            solid.addTriangles(shoreSand(sculptMaterial(tile.surface()), beach),
                  mesh -> sculptedFaces(mesh, surface, wallFaces, Float.NaN, scene, surfaces));
        }
        if (!bridgeSupports.isEmpty()) {
            float coverage = assets.coverage("terrain/surfaces/concrete-ground");
            solid.addTriangles(material(assets.material("terrain/surfaces/concrete-ground"), false), meshes -> {
                for (var face : bridgeSupports) {
                    var normal = new Vector3(face.b()).sub(face.a()).crs(new Vector3(face.c()).sub(face.a())).nor();
                    bridgeFace(meshes.get(), face.a(), face.b(), face.c(), normal, Color.WHITE, coverage);
                }
            });
        }
        if (!surface.water.isEmpty() || !surface.waterFaces.isEmpty()) {
            BoardLiquid.Textures source = tile.liquid().textures(tile.waterDepth());
            BoardFlow.Current current = prepared.currents().getOrDefault(tile.coords(), BoardFlow.Current.STILL);
            GpuWaterShader.Field field = tile.liquid().molten() ? chunk.ground.lavaField : chunk.ground.waterField;
            Material water = liquidMaterial(scene, surface, source, false, field);
            boolean animatedFrames = !water.has(GpuMagmaShader.TYPE) && (!proceduralWater || tile.liquid().molten());
            // Authored frames scroll their own texture with the hex's current; procedural water reads the
            // field's blended current instead, so it shares one material with its neighbours.
            if (animatedFrames) {
                water.id += ":" + current;
                animations.put(water.id, new LiquidSurface(water, source, false, current));
            }
            TextureAttribute waterTexture = water.get(TextureAttribute.class, TextureAttribute.Diffuse);
            // Magma maps itself in world space; its sheet keeps texture coordinates that span the hex like artwork.
            TextureRegion waterArt = new TextureRegion(waterTexture == null ? rainNoise : waterTexture.textureDescription.texture);
            // Molten material writes opaque depth; water and hazardous pools reveal their beds and units.
            GpuTerrainLayer destination = tile.liquid().molten() ? solid : liquid;
            List<BoardSurface.Face> waterFaces = proceduralWater && !tile.liquid().molten()
                  ? GpuWaterWaves.faces(surface.waterFaces, lod) : surface.waterFaces;
            Map<Vector3, Vector3> waterNormals = wallNormals(waterFaces);
            if (tile.liquid().molten() && !water.has(GpuMagmaShader.TYPE)) {
                for (BoardSurface.Face face : waterFaces) {
                    destination.add(water, mesh -> surface(mesh, tile.coords(), face, waterArt, 0));
                }
            } else {
                destination.add(water, mesh -> waterSurface(mesh, field, tile.coords(), waterFaces,
                      proceduralWater ? null : waterArt, waterNormals));
            }
            for (BoardSurface.Face face : waterFaces) {
                chunk.bounds.ext(face.a()).ext(face.b()).ext(face.c());
            }
            Material cut = water;
            if (!surface.cutFaces.isEmpty() && !tile.liquid().molten()) {
                cut = GpuWaterPages.cutMaterial(water);
            }
            for (BoardSurface.Face face : surface.cutFaces) {
                if (tile.liquid().molten()) {
                    // A wall of lava, mapped like other walls instead of smeared down from its top.
                    destination.add(water, mesh -> surface(mesh, tile.coords(), face, null, 0));
                } else {
                    destination.add(cut, mesh -> waterCut(mesh, BoardGeometry.waterZ(tile), face));
                }
                chunk.bounds.ext(face.a()).ext(face.b()).ext(face.c());
            }
            if (!tile.frozen() && !surface.waterfalls.isEmpty()) {
                Material fall = liquidMaterial(scene, surface, source, true, field);
                if (animatedFrames) { animations.put(fall.id, new LiquidSurface(fall, source, true, BoardFlow.Current.STILL)); }
                Material back = null, spray = null;
                GpuWaterShader sheet = fall.get(GpuWaterShader.class, GpuWaterShader.TYPE);
                if (!tile.liquid().molten()) {
                    fall.set(IntAttribute.createCullFace(GL20.GL_BACK));
                    // Keep the inward face visible through the upper surface, with half the front's opacity.
                    back = new Material(fall);
                    back.set(new BlendingAttribute(GL20.GL_ONE, GL20.GL_ONE_MINUS_SRC_ALPHA, 0.4f));
                    back.set(IntAttribute.createCullFace(GL20.GL_FRONT));
                }
                if (sheet != null) {
                    // Spray is launched by the water's vertex shader, always at full opacity and from its own
                    // material, so authored frames never swap its shader; every fall's spray shares it.
                    spray = new Material(fall);
                    spray.id = fall.id + ":spray";
                    spray.remove(GpuLiquidShader.Frame.TYPE);
                    spray.set(new BlendingAttribute(GL20.GL_ONE, GL20.GL_ONE_MINUS_SRC_ALPHA, 1),
                          sheet.spray());
                }
                for (BoardSurface.Side drop : surface.waterfalls) {
                    destination.add(fall, mesh -> GpuWaterfall.sheet(mesh, surface, drop, chunk.ground.waterField));
                    if (back != null) {
                        destination.add(back, mesh -> GpuWaterfall.sheet(mesh, surface, drop, chunk.ground.waterField));
                    }
                    if (spray != null) {
                        destination.add(spray, mesh -> GpuWaterfall.spray(mesh, surface, drop));
                    }
                    // The fall lands out in the receiving hex and throws its spray up around there.
                    Vector3[][] grid = GpuWaterfall.grid(surface, drop);
                    float around = spray == null ? 0 : GpuWaterfall.sprayReach();
                    float above = spray == null ? 0 : GpuWaterfall.sprayHeight(BoardGeometry.waterZ(tile) - drop.lowA());
                    for (Vector3[] column : grid) {
                        for (Vector3 p : column) { chunk.bounds.ext(p); }
                        Vector3 landing = column[column.length - 1];
                        chunk.bounds.ext(landing.x - around, landing.y - around, landing.z)
                              .ext(landing.x + around, landing.y + around, landing.z + above);
                    }
                }
            }
        }
        if (tile.surface() == BoardScene.Surface.FUNGUS) {
            List<BoardSurface.Face> cliffs = new ArrayList<>(surface.faces);
            cliffs.addAll(surface.walls(scene, floor, surfaces));
            for (var placement : BoardFungus.cliffs(scene, tile, cliffs)) {
                scatterPlant(chunk, tile.coords(), placement.asset(), placement.transform());
            }
        }
        for (BoardRough.Placement placement : surface.roughModels()) {
            List<Model> levels = assets.levels(placement.asset());
            ModelInstance instance = new ModelInstance(levels.getFirst());
            instance.transform.set(placement.transform());
            BoundingBox bounds = instance.calculateBoundingBox(new BoundingBox()).mul(instance.transform);
            var rough = new Prop(tile.coords(), instance, levels, bounds, null, false);
            chunk.props.add(rough);
            chunk.bounds.ext(bounds);
        }
        collectFeatures(build, tile, surface, new GroundView(surface.faces, BoardGeometry.groundZ(tile),
              prepared.bridgeShapes().get(tile.coords())));
    }

    /** Portals belong to their road in every graphics mode. */
    private void collectTunnels(ChunkBuild build, BoardScene.Tile tile) {
        for (var tunnel : BoardTunnel.entrances(build.scene, tile)) {
            List<Model> levels = assets.levels(tunnel.asset());
            ModelInstance instance = new ModelInstance(levels.getFirst());
            // The road continues inside with the same world UVs, normal/surface maps and weather response as its approach.
            Material tunnelFloor = instance.getMaterial("tunnel-floor");
            String road = GpuRoads.texture(tunnel.kind());
            tunnelFloor.set(roadMaterial(road.substring("roads/".length()), false));
            tunnelFloor.set(new BridgeDeck(assets.roadCoverage(road)));
            instance.transform.set(tunnel.transform());
            BoundingBox bounds = instance.calculateBoundingBox(new BoundingBox()).mul(instance.transform);
            var portal = new Prop(tile.coords(), instance, levels, bounds, null, false);
            build.chunk.props.add(portal);
            build.chunk.bounds.ext(bounds);
        }
    }

    /**
     * A plant of the chunk's scatter stand at {@code transform} (a translation, a turn about z and one scale), drawn at
     * its file's levels as foliage (Chunk#scatterStand).
     */
    private void scatterPlant(Chunk chunk, Coords at, String asset, Matrix4 transform) {
        List<Model> levels = assets.levels(asset);
        float tint = TreeLod.pixels(asset) == TreeLod.SCATTER ? SCATTER_TINT : 0;
        levels.forEach(level -> foliage(level, tint));
        ModelInstance instance = new ModelInstance(levels.getFirst());
        instance.transform.set(transform);
        BoundingBox bounds = instance.calculateBoundingBox(new BoundingBox()).mul(instance.transform);
        var prop = new Prop(at, instance, levels, bounds, asset, false);
        prop.scatter = true;
        chunk.props.add(prop);
        chunk.bounds.ext(bounds);
    }

    /** Original field dressing; scorching removes both plants and decorative stones. */
    private void collectFieldScatter(ChunkBuild build, BoardScene.Tile tile, BoardSurface surface) {
        if (build.chunk.lod == TerrainLod.FAR) { return; }
        if (planting != null ? !planting.retainsField(tile.coords()) : !BoardRelief.fieldAllowed(tile)) { return; }
        if (planting != null) { surface = build.plantSupports.getOrDefault(tile.coords(), surface); }
        // As with grass roots, a terrain replacement inherits the planted shrubs, including empty spots.
        // Only field plants can be scatter props on an originally open hex. FAR has no field to inherit.
        TileMesh previous = build.source != null && build.source.lod != TerrainLod.FAR
              && (planting != null || build.scene == coverScene) ? build.source.tileMeshes.get(tile.coords()) : null;
        if (previous != null) {
            for (Prop prop : previous.props) {
                if (prop.scatter) {
                    build.chunk.props.add(prop.copy());
                    build.chunk.bounds.ext(prop.bounds());
                }
            }
            // A camera-only change between the two levels with stones can keep their exact placement too.
            if (build.scene == coverScene && build.source.lod.dressing && build.chunk.lod.dressing) {
                build.reuseFieldStones(previous);
                build.chunk.scatterDiameter = previous.scatterDiameter;
                build.chunk.bounds.ext(previous.bounds);
                return;
            }
        } else {
            for (var plant : surface.relief.shrubs()) {
                scatterPlant(build.chunk, tile.coords(), plant.asset(), plant.transform());
            }
        }
        // Field stones share the scatter pass, while retaining their canonical picking/support faces.
        if (!build.chunk.lod.dressing || surface.relief.stoneDiameter() == 0) { return; }
        BoardSurface original = surface;
        var fieldScatter = surface.faces.stream().filter(BoardSurface.Face::scatter).toList();
        for (var face : fieldScatter) { build.chunk.bounds.ext(face.a()).ext(face.b()).ext(face.c()); }
        build.chunk.scatterDiameter = Math.max(build.chunk.scatterDiameter, surface.relief.stoneDiameter());
        for (var group : byFamily(surface, fieldScatter).entrySet()) {
            Material material = sculptMaterial(group.getKey());
            if (surface.relief.sculpted() && !tile.liquid().present()) { material = GpuIceShader.ground(material, build.scene, tile); }
            float shore = tile.liquid().present() ? GpuWaterShader.palette(tile.liquid()) : Float.NaN;
            build.layers.get(Layer.SCATTER).addTriangles(material, mesh -> sculptedFaces(mesh, original, group.getValue(), shore,
                  build.scene, build.prepared.surfaces()));
        }
    }

    /** World placement on a sampled support. Kit storeys keep their authored height and trees fit their near mesh. */
    static void placeProp(Matrix4 transform, BoardScene.Feature feature, float px, float py, float base,
          float sourceHeight, float minZ, float coralScale, boolean assembled) {
        boolean coral = feature.asset().startsWith("mars/");
        boolean metal = feature.kind() == BoardScene.FeatureKind.METAL;
        float verticalScale = coral ? coralScale
              : BoardIndustrial.supports(feature) ? feature.modelScale() * BoardGeometry.level() / BoardGeometry.MODEL_LEVEL_HEIGHT
              : assembled ? BoardGeometry.level() / GpuBuilding.LEVEL_HEIGHT
              : feature.height() * BoardGeometry.level() / sourceHeight;
        // Authored colonies and understory retain their proportions when fitted to the foliage height.
        float horizontalScale = feature.kind() == BoardScene.FeatureKind.TREE
              ? BoardTreeCoverage.scale(feature, sourceHeight) * BoardGeometry.hexScale()
              : BoardFungus.asset(feature.asset()) || coral || feature.asset().startsWith("vegetation/foliage-")
                    ? verticalScale : feature.modelScale() * BoardGeometry.hexScale();
        transform.setToTranslation(px, py, base + feature.elevation() * BoardGeometry.level()
                    - (metal ? minZ * verticalScale + .02f * BoardGeometry.level() : 0))
              .rotate(Vector3.Z, feature.rotation())
              .scale(horizontalScale * (float) feature.stretch().x(), horizontalScale * (float) feature.stretch().y(),
                    verticalScale * (float) feature.stretch().z());
    }

    /** The surface, fallback ground height and bridge deck supporting a hex's placements and paint. */
    private record GroundView(List<BoardSurface.Face> faces, float fallback, BoardBridge.Shape deck) {
        float height(float x, float y) { return BoardSurface.sampleHeight(faces, x, y, fallback); }

        /** This ground as it was before scenery dug into it ({@link BoardGroundCut}). */
        GroundView undug() {
            return new GroundView(faces.stream().filter(face -> face.finish() != BoardSurface.Finish.DUG).toList(),
                  fallback, deck);
        }
    }

    /** The {@link GroundView} of {@code coords} in {@code build}: its 3D surface (built if outside the chunk), or column. */
    private static GroundView ground(ChunkBuild build, Coords coords) {
        BoardScene.Tile tile = build.scene.tile(coords);
        if (build.chunk.columns) {
            var column = build.prepared.topography().get(coords);
            if (column == null) {
                var surfaces = build.prepared.surfaces();
                var carrier = GpuTilesetTerrain.infrastructure(build.scene, tile)
                      ? surfaces.computeIfAbsent(coords, at -> BoardSurface.columns(build.scene, tile, build.chunk.lod)) : null;
                column = GpuTilesetTerrain.column(build.scene, tile, build.floor, carrier, surfaces);
            }
            return new GroundView(column.faces(), BoardGeometry.groundZ(tile),
                  build.prepared.bridgeShapes().get(coords));
        }
        if (build.chunk.objectsOnlyUpdate && build.source.tileMeshes.containsKey(coords)) {
            var retained = build.source.tileMeshes.get(coords);
            return new GroundView(retained.support.faces(), BoardGeometry.groundZ(tile), retained.bridgeShape);
        }
        BoardSurface surface = build.prepared.surfaces().computeIfAbsent(coords,
              at -> new BoardSurface(build.scene, tile, build.chunk.lod));
        return new GroundView(surface.faces, BoardGeometry.groundZ(tile), build.prepared.bridgeShapes().get(coords));
    }

    /**
     * What the Classic graphics build of a hex's features: buildings, fuel tanks and industrial
     * plants, generated bridges, rail and maglev routes, placed objects other than plants, a dug-in platoon's trench and
     * cargo set down, which no tileset art draws. The tileset art draws the rest.
     */
    private boolean columnFeature(BoardScene.Feature feature) {
        return feature.asset().equals("bridge") || feature.asset().equals(BoardFeatures.TRENCH)
              || feature.asset().equals(BoardFeatures.CARGO)
              || feature.kind() == BoardScene.FeatureKind.BUILDING || feature.asset().startsWith("buildings/")
              || feature.decoration() != null
              && (BoardRail.route(feature) || !foliageModel(assets.slotted(feature.asset())));
    }

    /**
     * The interior of a building hex that stands open, beside its shell: its floors as one prop, since a hex shows all
     * of them. Its struts draw nowhere.
     */
    private static void interior(Prop shell, Model interior, List<Prop> props) {
        ModelInstance floors = new ModelInstance(interior, "floors");
        var parts = floors.nodes.first().parts;
        for (int part = parts.size - 1; part >= 0; part--) {
            if (parts.get(part).meshPart.size == 0) { parts.removeIndex(part); }
        }
        if (parts.isEmpty()) { return; }
        floors.transform.set(shell.instance.transform);
        // ModelBuilder recorded each part's exact box (MeshBuilder#endpart) under the floors node's identity frame: no
        // vertex scan per placed interior.
        BoundingBox bounds = new BoundingBox().inf();
        for (var part : parts) {
            bounds.ext(new BoundingBox(new Vector3(part.meshPart.center).sub(part.meshPart.halfExtents),
                  new Vector3(part.meshPart.center).add(part.meshPart.halfExtents)));
        }
        bounds.mul(floors.transform);
        Prop prop = new Prop(shell.coords, floors, List.of(floors.model), bounds, null, false, null, true, true, false);
        prop.infrastructure = shell.infrastructure;
        props.add(prop);
    }

    /**
     * A hex's features: its buildings, structures, bridges, trees, scatter and placed objects, and its paint. A Classic
     * build keeps those {@link #columnFeature} names; both use the same road/rail carrier and generated deck shapes.
     */
    private void collectFeatures(ChunkBuild build, BoardScene.Tile tile, BoardSurface surface, GroundView ground) {
        BoardScene scene = build.scene;
        Prepared prepared = build.prepared;
        Map<Coords, BoardSurface> surfaces = prepared.surfaces();
        Chunk chunk = build.chunk;
        TerrainLod lod = chunk.lod;
        GpuTerrainLayer solid = build.layers.get(Layer.SOLID), scatter = build.layers.get(Layer.SCATTER);
        var fitted = BoardFeatures.fittedControls(scene, tile);
        // A biodome's garden trees (BoardMultiHexBuilding#withTrees) draw as trees but are no woods.
        var features = BoardMultiHexBuilding.withTrees(scene, tile, fitted);
        if (features.stream().anyMatch(f -> f.kind() == BoardScene.FeatureKind.SCENERY || f.authoredPlacement() || f.decoration() != null)) {
            // Install solid supports first, regardless of the captured artwork layer order.
            features = features.stream().sorted(Comparator.comparing(f -> f.kind() == BoardScene.FeatureKind.SCENERY
                  || f.authoredPlacement() || f.decoration() != null)).toList();
        }
        List<Prop> supports = new ArrayList<>();
        List<BoardPlantFootprint> colonies = new ArrayList<>();
        var colonyShapes = new HashMap<BoardPlantFootprint.Key, BoardPlantFootprint>();
        var colonyWays = features.stream().anyMatch(f -> BoardFeatures.rigid(f.asset())) ? BoardRoad.nearbyWays(scene, tile) : List.<BoardRoad>of();
        for (BoardScene.Feature feature : features) {
            if (build.chunk.objectsOnlyUpdate && (feature.asset().equals("bridge") || BoardRail.route(feature))) { continue; }
            boolean vegetation = naturalPlant(feature) || feature.kind() == BoardScene.FeatureKind.SCATTER;
            if (planting != null && vegetation && !planting.allows(tile.coords(), feature)) { continue; }
            if (build.preview != null && !routeFeature(tile, feature)) { continue; }
            if (feature.decoration() != null && feature.decoration().kind().equals("decal")) { continue; }
            if (build.chunk.columns && (!columnFeature(feature) || BoardFeatures.submergedControl(tile, feature))) {
                continue;
            }
            // Rough boulders are already part of the shared terrain mesh, shading and picking geometry.
            if (feature.kind() == BoardScene.FeatureKind.BOULDER || feature.kind() == BoardScene.FeatureKind.ROUGH
                  || feature.kind() == BoardScene.FeatureKind.SHAFT) { continue; }
            // Most object updates need only installed support. Resolve construction geometry only for a
            // feature that actually emits scatter/route triangles or settles a wide mineral root.
            if (surface == null && (feature.kind() == BoardScene.FeatureKind.SCATTER || BoardRail.route(feature)
                  || feature.asset().startsWith("mars/") && !naturalPlant(feature))) {
                surface = planting != null && vegetation ? build.plantSupport(tile)
                      : surfaces.computeIfAbsent(tile.coords(), at -> new BoardSurface(scene, tile, lod));
            }
            boolean fungus = BoardFungus.asset(feature.asset());
            boolean fungusScatter = fungus && feature.kind() == BoardScene.FeatureKind.SCATTER;
            if (fungusScatter && (!BoardScatter.allowed(tile) || tile.liquid().present() || surface.ramps != 0)) { continue; }
            if (feature.kind() == BoardScene.FeatureKind.SCATTER && !fungus) {
                // Road approaches can extend into a hex that has no road terrain of its own.
                if (!tile.liquid().present() && surface.ramps == 0) {
                    var plantGround = planting != null && vegetation ? build.plantSupport(tile) : surface;
                    var plantTile = planting != null && vegetation ? planting.scene.tile(tile.coords()) : tile;
                    if (feature.asset().equals("scatter-plant")) {
                        // A bush stands in the scatter stand, at its levels by its size on screen (TreeLod#SCATTER).
                        Matrix4 transform = GpuScatter.bush(plantTile, plantGround, feature);
                        if (transform != null) {
                            scatterPlant(chunk, tile.coords(), BoardScatter.plantAsset(plantTile.surface()), transform);
                        }
                        continue;
                    }
                    if (build.scatterMaterial == null) {
                        build.scatterMaterial = new Material(ColorAttribute.createDiffuse(Color.WHITE),
                              TextureAttribute.createDiffuse(assets.scatter()), new GpuLinearColors());
                    }
                    Material material = build.scatterMaterial;
                    (vegetation ? build.layers.get(Layer.VEGETATION) : scatter).add(material,
                          mesh -> GpuScatter.build(mesh, plantTile, plantGround, feature));
                    chunk.scatterDiameter = Math.max(chunk.scatterDiameter, GpuScatter.diameter(feature));
                    chunk.bounds.ext(BoardGeometry.centerX(tile.coords()), BoardGeometry.centerY(tile.coords()),
                          (tile.elevation() + feature.height()) * BoardGeometry.level());
                }
                continue;
            }
            boolean limb = feature.kind() == BoardScene.FeatureKind.LIMB;
            boolean bridge = feature.asset().equals("bridge");
            var bridgeShape = bridge ? prepared.bridgeShapes().get(tile.coords()) : null;
            if (bridgeShape != null) {
                chunk.tileMeshes.get(tile.coords()).bridgeShape = bridgeShape;
                chunk.bounds.ext(bridgeShape.bounds());
            }
            if (bridge) {
                solid.route = true;
                var deck = prepared.bridges().get(tile.coords());
                if (deck.natural()) {
                    // A fallen rock arch leaves nothing.
                    if (!feature.ruined()) {
                        // A cap has art only where a bank of the span's surface abuts it; else the arch shows its rock.
                        TextureRegion cap = chunk.columns && GpuTilesetTerrain.naturalBridgeArt(scene, tile, deck) != null
                              ? this.ground.region(new GroundSlot(tile.coords(), true)) : null;
                        naturalBridge(solid, bridgeShape, tile.deckMud(), cap != null,
                              !chunk.columns && BoardNaturalBridge.overhang(scene, tile));
                        if (cap != null) { GpuTilesetTerrain.naturalBridgeTop(tile, bridgeShape, cap, solid::add); }
                    }
                } else if (bridgeShape != null) { builtBridge(solid, bridgeShape, deck, scene, tile); }
                solid.route = false;
                continue;
            }
            var authoredLayout = GpuAuthoredBuilding.supports(feature) ? GpuAuthoredBuilding.layout(scene, tile, feature) : null;
            var authoredPrepared = authoredLayout == null ? null : build.prepared.authored().get(authoredLayout);
            if (authoredPrepared != null && authoredPrepared.levels().getFirst().meshes.isEmpty()) { continue; }
            var authored = authoredPrepared == null ? null : assets.authoredBuilding(authoredPrepared);
            boolean generatedIndustrial = BoardIndustrial.supports(feature);
            boolean wallBuilding = BoardWall.building(tile.cover(), feature);
            var wallLayout = BoardWall.supports(feature.asset()) ? BoardWall.layout(scene, tile, feature) : null;
            var multiHexLayout = BoardMultiHexBuilding.supports(feature.asset()) ? BoardMultiHexBuilding.layout(scene, tile, feature) : null;
            GpuBuilding.Assembly building = generatedIndustrial || feature.decoration() != null ? null : assets.building(feature.asset(), Math.round(feature.height()),
                  ConnectedKit.reach(scene, tile, Math.round(feature.height())), GpuBuilding.seed(tile, feature),
                  feature.kind() == BoardScene.FeatureKind.BUILDING && !wallBuilding ? tile.cover().interiors() : BuildingInteriors.NO,
                  HexAppearance.steppedBuilding(tile.appearance()), feature.footprintScale(), ConnectedKit.corners(scene, tile),
                  feature.kind() == BoardScene.FeatureKind.BUILDING ? KitDoors.cuts(scene, tile, feature) : List.of());
            // A placed object draws the same way in every view: one shared mesh per model and level (GpuAssets#slotted),
            // its colours passed per placement, its parts instanced (Chunk#cacheDecorations). Rail and maglev routes keep
            // their own route caching. What a rail owns (its buffer stops) is drawn as an object but never edited as one.
            boolean placedObject = feature.decoration() != null && authored == null;
            boolean editable = (placedObject || authored != null) && !BoardFeatures.terrainOwned(feature.decoration());
            // What it draws, as its mesh per level, near mesh first: the one place a feature's model is chosen, so no
            // kind draws a model file without the file's simpler levels (Prop#detail). A generated mesh has one level, a
            // kit assembly its kit's. Both graphics modes use the same finished rail carrier, including road embedding
            // and bridge grades.
            // A plant keeps its placement alone (no routing here, on the render thread): its pipework's workers route it.
            BoardIndustrial.Layout plantLayout = generatedIndustrial ? BoardIndustrial.placement(scene, tile, feature) : null;
            List<Model> levels = authored != null ? authored.levels()
                  : BoardRail.route(feature) ? List.of(routeModel(build, BoardRail.layout(scene, tile, feature, surface,
                        prepared.bridgeShapes()::get)))
                  : placedObject ? (BoardFlag.ASSET.equals(feature.asset())
                        ? List.of(assets.flag(feature.decoration()))
                        : BoardBillboard.ASSET.equals(feature.asset()) ? assets.billboardLevels(feature.decoration().billboard(),
                              BoardBillboardMesh.legs(feature.decoration(), tile.elevation()))
                        : assets.objectLevels(feature.asset()))
                  : generatedIndustrial ? assets.industrialLevels()
                  : wallLayout != null ? assets.wallLevels(wallLayout)
                  : multiHexLayout != null ? assets.multiHexLevels(multiHexLayout)
                  : building != null ? List.of(building.model(0))
                  : feature.kind() == BoardScene.FeatureKind.TREE ? assets.levels(feature.asset())
                  : assets.levels(feature.asset(), BoardGroundCut.colours(tile, feature), BoardFeatures.label(tile, feature));
            Model model = levels.getFirst();
            assets.take(build.preview == null ? this : build.preview, building, model);
            if (building == null) {
                for (Model level : levels) {
                    if (feature.kind() == BoardScene.FeatureKind.TREE || fungus || foliageModel(level)) { foliage(level); }
                }
            }
            ModelInstance instance = building != null ? building.instance(0) : new ModelInstance(model);
            if (feature.kind() == BoardScene.FeatureKind.BUILDING || authored != null) {
                GpuBuilding.tint(instance, feature.colours());
            }
            boolean metal = feature.kind() == BoardScene.FeatureKind.METAL;
            // A building (its kit modules too) or a fuel tank: a large occluder the depth pre-pass draws (prepass);
            // not a wall, an industrial structure, a placed object or an interior floor.
            boolean shell = wallLayout == null && multiHexLayout == null && !placedObject && !generatedIndustrial
                  && feature.kind() != BoardScene.FeatureKind.INDUSTRIAL
                  && (feature.kind() == BoardScene.FeatureKind.BUILDING || feature.asset().startsWith("buildings/"));
            // Its renderables carry the colours to the instance data and the shader (copy keeps them).
            if (placedObject) { instance.userData = RigidGlb.packed(feature.colours()); }
            for (Material material : instance.materials) {
                GpuTrafficSignal.mark(feature.asset(), material);
                var finish = material.get(GpuModelMaterial.class, GpuModelMaterial.TYPE);
                if (shell && finish != null) { material.set(finish.occluder(true)); }
                if (building == null && !BoardWall.supports(feature.asset()) && material.id.equals("wall")) {
                    material.get(TextureAttribute.class, TextureAttribute.Diffuse).scaleV = feature.height();
                }
                groundScenery(material);
            }
            // Ordinary placements copy the same unchanged model nodes: copy the model's local box (GpuAssets#bounds)
            // before transforming it; an assembled building's, once per assembly. A flag's cloth moves its vertices.
            BoundingBox bounds = building != null ? building.bounds(instance)
                  : BoardFlag.ASSET.equals(feature.asset()) ? instance.calculateBoundingBox(new BoundingBox())
                  : generatedIndustrial ? assets.industrialBounds(plantLayout)
                  : new BoundingBox(assets.bounds(model, instance));
            BoundingBox editorBounds = feature.decoration() == null ? null : new BoundingBox(bounds);
            BoundingBox nearBounds = feature.decoration() == null ? null : new BoundingBox(bounds);
            if (BoardFlag.ASSET.equals(feature.asset())) {
                editorBounds.set(Vector3.Zero, new Vector3(GpuFlag.WIDTH, 0, GpuFlag.HEIGHT));
            }
            if (BoardBillboard.ASSET.equals(feature.asset())) {
                // The footings run on below the support; the outline stops at it.
                editorBounds.min.z = Math.max(editorBounds.min.z, -BoardBillboardMesh.legs(feature.decoration(), tile.elevation()));
                editorBounds.set(editorBounds.min, editorBounds.max);
            }
            boolean coral = feature.asset().startsWith("mars/");
            // Coral colonies have wide, uneven mineral roots. Embed that root layer while preserving cover height.
            float rootInset = coral ? bounds.getDepth() * .06f : 0;
            float coralScale = coral ? feature.height() * BoardGeometry.level() / (bounds.getDepth() - rootInset) : 0;
            boolean crystal = feature.asset().startsWith("crystal/");
            float plantingRadius = coral ? build.coralRootRadii.computeIfAbsent(model,
                  key -> coralRootRadius(key, bounds.min.z + rootInset)) * coralScale
                        * (float) Math.max(feature.stretch().x(), feature.stretch().y())
                  : BoardRelief.metres(BoardRelief.TREE_ROOM);
            boolean packedColony = feature.kind() == BoardScene.FeatureKind.TREE && !feature.authoredPlacement()
                  && feature.decoration() == null && BoardFeatures.rigid(feature.asset());
            var colony = packedColony ? BoardPlantFootprint.of(feature, colonyShapes) : null;
            boolean naturalPlant = naturalPlant(feature);
            boolean plantedModel = naturalPlant || feature.kind() == BoardScene.FeatureKind.TREE || foliageModel(model);
            if (planting != null && plantedModel && !planting.allows(tile.coords(), feature)) { continue; }
            var poses = planting != null && plantedModel ? planting.poses(tile.coords()) : null;
            var savedPose = poses == null ? null : poses.get(feature);
            if (savedPose != null && savedPose.isEmpty()) { continue; }
            // Game anchors keep their original support and pose; only editor changes can place them again.
            var plantingSurface = naturalPlant && savedPose == null ? build.plantSupport(tile) : surface;
            float unit = BoardGeometry.hexScale(), cx = BoardGeometry.centerX(tile.coords()), cy = BoardGeometry.centerY(tile.coords());
            float px = 0, py = 0, base = 0;
            boolean planted = savedPose != null;
            if (savedPose != null && packedColony) {
                Matrix4 pose = savedPose.orElseThrow();
                float z = pose.val[Matrix4.M23] - feature.elevation() * BoardGeometry.level()
                      + (coral ? (bounds.min.z + rootInset) * coralScale : 0)
                      - planting.scene.tile(tile.coords()).elevation() * BoardGeometry.level();
                colonies.add(colony.at((pose.val[Matrix4.M03] - cx) / unit, (pose.val[Matrix4.M13] - cy) / unit, z / unit));
            }
            for (int attempt = 0; savedPose == null && attempt < (packedColony ? 129 : 1); attempt++) {
                px = cx + feature.x() * unit;
                py = cy + feature.y() * unit;
                if (attempt > 0) {
                    float reach = 32 * unit * (float) Math.sqrt(attempt / 128f);
                    double angle = Math.toRadians(feature.rotation()) + attempt * 2.399963;
                    px += reach * (float) Math.cos(angle); py += reach * (float) Math.sin(angle);
                }
                if (naturalPlant) {
                    // A tree stands on its hex's own ground, never over a receding rim or a transition's slope.
                    // Roadside cover keeps its captured route clearance instead of being pulled toward the carriageway.
                    float room = crystal ? 0
                          : coral && tile.road() != BoardRoad.Kind.NONE ? BoardRelief.metres(.8f) : plantingRadius;
                    // A paved tree stands in its planting pit; a colony looking for room elsewhere has left its own.
                    float[] spot = attempt == 0 ? plantingSurface.relief.treeSpot(feature, px, py, room)
                          : plantingSurface.relief.settle(px, py, room);
                    px = spot[0]; py = spot[1];
                }
                base = naturalPlant ? plantingSurface.height(px, py) : ground.height(px, py);
                if (crystal && naturalPlant) {
                    var roots = build.crystalRoots.computeIfAbsent(model,
                          key -> crystalRoots(key, bounds.min.z + bounds.getDepth() * .04f));
                    float scale = BoardTreeCoverage.scale(feature, bounds.getDepth()) * unit;
                    float cosine = (float) Math.cos(Math.toRadians(feature.rotation()));
                    float sine = (float) Math.sin(Math.toRadians(feature.rotation()));
                    boolean supported = true;
                    for (Vector3 root : roots) {
                        float x = root.x * scale * (float) feature.stretch().x();
                        float y = root.y * scale * (float) feature.stretch().y();
                        float rx = px + cosine * x - sine * y, ry = py + sine * x + cosine * y;
                        if (plantingSurface.relief.clearance(rx, ry) < -.001f) { supported = false; break; }
                        base = Math.min(base, plantingSurface.height(rx, ry));
                    }
                    if (!supported) { continue; }
                }
                if (coral) {
                    // Sample the drawn terrain around the roots; a high point must not suspend the rest of the base.
                    for (int sample = 0; sample < 8; sample++) {
                        double angle = sample * Math.PI / 4;
                        float x = px + plantingRadius * (float) Math.cos(angle);
                        float y = py + plantingRadius * (float) Math.sin(angle);
                        var receiving = BoardGeometry.tile(scene, x, y);
                        var support = receiving == null ? plantingSurface : naturalPlant ? build.plantSupport(receiving)
                              : surfaces.getOrDefault(receiving.coords(), surface);
                        base = Math.min(base, support.height(x, y));
                    }
                    base -= (bounds.min.z + rootInset) * coralScale;
                }
                if (packedColony) {
                    // Cliff support can pull separately packed anchors together. Recheck the actual drawn XYZ,
                    // trying nearby supported positions without changing species, dimensions or earlier members.
                    float z = base + (coral ? (bounds.min.z + rootInset) * coralScale : 0)
                          - tile.elevation() * BoardGeometry.level();
                    var body = colony.at((px - cx) / unit, (py - cy) / unit, z / unit);
                    if (!body.inside() || BoardRoad.distance(colonyWays, px, py) < BoardRoad.SHOULDER + 2
                          || colonies.stream().anyMatch(body::overlaps)) { continue; }
                    colonies.add(body);
                }
                planted = true;
                break;
            }
            if (!planted) {
                if (poses != null) { poses.put(feature, java.util.Optional.empty()); }
                continue;
            }
            if (authored != null) {
                instance.transform.setToTranslation(cx, cy, 0).scale(unit, unit, unit);
            } else if (BoardRail.route(feature)) {
                instance.transform.setToTranslation(BoardGeometry.centerX(tile.coords()), BoardGeometry.centerY(tile.coords()),
                            BoardRail.level(tile, feature) * BoardGeometry.level())
                      .scale(BoardGeometry.hexScale(), BoardGeometry.hexScale(), BoardGeometry.hexScale());
            } else if (feature.decoration() != null) {
                var object = feature.decoration();
                float anchorX = BoardGeometry.centerX(tile.coords()) + (float) object.x() * BoardGeometry.width();
                float anchorY = BoardGeometry.centerY(tile.coords()) + (float) object.y() * BoardGeometry.height();
                // A held drag keeps its original owner until release, but already stands on its destination surface.
                var footprint = BoardGeometry.tile(scene, anchorX, anchorY);
                // Terrain-owned deck controls and rail stops stay on their owner's generated overhang.
                boolean ownerDeck = BoardFeatures.terrainOwned(object) && object.placement().receiver() != null
                      && object.placement().receiver().terrain().equals("bridge");
                Coords receiving = ownerDeck || footprint == null ? tile.coords() : footprint.coords();
                GroundView receivingGround = receiving.equals(tile.coords()) ? ground : ground(build, receiving);
                TileMesh receivingMesh = receiving.equals(tile.coords()) ? null : editorTile(receiving);
                var receivingBridge = receivingGround.deck();
                if (receivingBridge == null && receivingMesh != null) { receivingBridge = receivingMesh.bridgeShape; }
                float receiver = decorationHeight(scene, feature, receivingGround.height(anchorX, anchorY), receivingGround.faces(),
                      receivingBridge, receivingMesh == null ? supports : receivingMesh.props, anchorX, anchorY, scene.tile(receiving))
                      + feature.elevation() * BoardGeometry.level();
                if (!Float.isFinite(receiver)) { continue; }
                placeDecoration(instance, tile.coords(), feature, receiver);
            } else if (limb) {
                // Lay the held limb on its side, then ground its actual bounds. No unit/entity is created.
                float scale = feature.scale() * BoardGeometry.unitScale() * BoardGeometry.hexScale();
                instance.transform.setToTranslation(px, py, base).rotate(Vector3.Z, feature.rotation())
                      .rotate(Vector3.Y, 90).scale(scale, scale, scale);
                BoundingBox placed = new BoundingBox(bounds).mul(instance.transform);
                instance.transform.val[Matrix4.M03] += px - placed.getCenterX();
                instance.transform.val[Matrix4.M13] += py - placed.getCenterY();
                instance.transform.val[Matrix4.M23] += base - placed.min.z + .12f * BoardGeometry.hexScale();
            } else if (feature.authoredPlacement()) {
                // As import's receiver: on a bridge hex everything but trees stands on the deck; under a fallen span, as
                // its rubble, on the floor its pieces fell to. An earthwork stands on its hex's ground as it was before it
                // was dug.
                boolean onDeck = BoardBridge.standing(tile) != null;
                base = scenerySupport(BoardGroundCut.digs(feature.asset()) ? ground.undug() : ground,
                      onDeck ? ground.deck() : null, supports,
                      BoardGeometry.centerX(tile.coords()), BoardGeometry.centerY(tile.coords()),
                      feature.kind() != BoardScene.FeatureKind.TREE && onDeck ? BoardBridge.deckZ(tile) : Float.NEGATIVE_INFINITY);
                placeAuthored(instance, px, py, base, BoardGroundCut.fitted(scene, tile, feature));
            } else {
                // Trees and structures retain inspectable proportions; their actual Z extent fits the rules' height.
                // Fuel tanks and industrial structures also use the building catalog, without interiors.
                boolean fitHeight = feature.kind() == BoardScene.FeatureKind.TREE
                      || fungus || metal || feature.kind() == BoardScene.FeatureKind.BUILDING || feature.asset().startsWith("buildings/")
                      || BoardFeatures.mobileGear(feature.asset());
                float sourceHeight = fitHeight ? bounds.getDepth() : 1;
                placeProp(instance.transform, feature, px, py, base, sourceHeight, bounds.min.z, coralScale,
                      building != null || wallLayout != null || multiHexLayout != null);
            }
            if (savedPose != null) { instance.transform.set(savedPose.orElseThrow()); }
            else if (poses != null) { poses.put(feature, java.util.Optional.of(new Matrix4(instance.transform))); }
            bounds.mul(instance.transform);
            if (BoardFlag.ASSET.equals(feature.asset())) { bounds.set(GpuFlag.bounds(instance.transform)); }
            if (metal && !BoardMetalDeposits.accepts(scene, tile, surface, feature)) { continue; }
            GpuGeysers.Emitter geyser = GpuGeysers.emitter(feature.asset(), instance.transform,
                  GpuGeysers.vent(instance.model));
            if (geyser != null) {
                chunk.geysers.add(geyser);
                geyserBounds(bounds, geyser);
            }
            if (fungusScatter && (surface.relief.obstructed(new Vector3(px, py, base),
                  Math.max(bounds.getWidth(), bounds.getHeight()) * .5f, bounds.getDepth())
                  || !surface.relief.visibleScatter(new Vector3(px, py, base), bounds.getDepth()))) { continue; }
            // A placed plant the instance data can hold (no tilt, mirror or uneven stretch) joins the tree stand, still
            // editable. The Tactical View keeps placed objects but plants, as it keeps no other plant.
            var object = feature.decoration();
            boolean standTree = object == null ? feature.kind() == BoardScene.FeatureKind.TREE || fungus
                  : foliageModel(model) && GpuTreeInstances.placeable(instance.transform);
            var prop = new Prop(tile.coords(), instance, levels, bounds, standTree ? feature.asset() : null,
                  feature.kind() == BoardScene.FeatureKind.LIMB || metal, building,
                  object != null && !foliageModel(model) || feature.kind() == BoardScene.FeatureKind.BUILDING
                        || feature.asset().startsWith("buildings/"),
                  false, feature.kind() == BoardScene.FeatureKind.INDUSTRIAL);
            prop.editorBounds = editorBounds;
            prop.cachedPlant = generatedIndustrial;
            prop.plantLayout = plantLayout;
            prop.nearBounds = nearBounds;
            prop.parts = feature.parts();
            BoardGroundCut.showParts(instance, prop.parts);
            if (standTree) { prop.plantFeature = feature; }
            prop.infrastructure = routeFeature(tile, feature);
            if (feature.kind() == BoardScene.FeatureKind.BUILDING || authored != null) {
                prop.buildingColours = feature.colours();
            }
            prop.scatter = feature.kind() == BoardScene.FeatureKind.SCATTER;
            // Placed objects, from either file format, under a quarter hex: zoomed-out views skip them (drawn).
            prop.placed = authored == null && object != null && !BoardRail.route(feature)
                  && !standTree && !foliageModel(model) && geyser == null;
            prop.small = prop.placed
                  && bounds.getDimensions(new Vector3()).len() < TreeLod.SMALL_OBJECT * BoardGeometry.width();
            prop.decorationId = editable ? object.id() : null;
            if (authored != null) {
                prop.decorationOwner = authoredLayout.anchor(); prop.supportTriangles = authored.roof();
                prop.editorBounds = new BoundingBox(authoredPrepared.localBounds());
                prop.nightLights = GpuAuthoredBuilding.nightLights(authoredLayout);
                prop.updateLights(scene.height());
            }
            if (BoardBillboard.ASSET.equals(feature.asset())) {
                prop.nightLights = BoardBillboardMesh.lights(object.billboard());
                prop.updateLights(scene.height());
            }
            if (placedObject || authored != null) { prop.decorationFeature = feature; }
            prop.rubble = feature.rubble() && object == null;
            prop.decorationAnchorZ = instance.transform.val[Matrix4.M23] - feature.elevation() * BoardGeometry.level();
            // A click on a maglev's pier selects its route (batch-10 answer 8): the beam's triangles and its piers'.
            prop.receiver = authored != null && feature.kind() == BoardScene.FeatureKind.BUILDING ? "building" : BoardFeatures.receiver(feature);
            chunk.props.add(prop);
            Model glass = multiHexLayout == null ? null : assets.multiHexGlass(multiHexLayout);
            if (glass != null) {
                var pane = new ModelInstance(glass);
                pane.transform.set(instance.transform);
                chunk.glass.add(pane);
                chunk.bounds.ext(pane.calculateBoundingBox(new BoundingBox()).mul(pane.transform));
            }
            if ((feature.decoration() == null || authored != null && feature.kind() == BoardScene.FeatureKind.BUILDING) && (feature.kind() == BoardScene.FeatureKind.BUILDING
                  || feature.kind() == BoardScene.FeatureKind.INDUSTRIAL || feature.kind() == BoardScene.FeatureKind.FUEL_TANK
                  || feature.kind() == BoardScene.FeatureKind.PROP)) {
                supports.add(prop);
            }
            // Only a building that stands open (a missing or collapsed end) shows its interior: a closed one has none.
            if (feature.kind() == BoardScene.FeatureKind.BUILDING && !wallBuilding && tile.cover().interiors() != BuildingInteriors.NO
                  && (authored != null ? authored.hasInterior() && GpuAuthoredBuilding.open(scene, authoredLayout)
                        : building != null && ConnectedKit.open(scene, tile, Math.round(feature.height())))) {
                interior(prop, authored != null ? authored.interior() : building.interior(), chunk.props);
            }
            chunk.bounds.ext(bounds);
        }
        if (build.preview == null && !build.chunk.objectsOnlyUpdate) {
            placeScenery(build, tile, ground, supports);
            placeDecorationPaint(build, tile, ground.faces(), ground.deck(), supports);
        }
    }

    /**
     * The placement's support rule ({@link megamek.common.board.BoardDecoration.Placement#level}) settled on the drawn
     * meshes: the chosen support beneath the anchor; where that support has no surface there, its height at the
     * {@code owner} hex centre, as the legacy composition's shared plane did; a missing bridge support at its deck
     * plane ({@link BoardBridge#deckZ}); and only then the sampled ground. A rail rider
     * stands on the rail top the owner's track draws there ({@link BoardRail#railTop}); on a guideway, whose shape is
     * its beam, the bridge support is the beam's carrier plane.
     */
    private float decorationHeight(BoardScene scene, BoardScene.Feature feature, float groundHeight,
          List<BoardSurface.Face> ground, BoardBridge.Shape bridge, List<Prop> supports, float x, float y,
          BoardScene.Tile owner) {
        float level = BoardGeometry.level(), scale = BoardGeometry.hexScale();
        float railTop = owner == null ? 0 : BoardRail.railTop(scene, owner, feature,
              (x - BoardGeometry.centerX(owner.coords())) / scale, (y - BoardGeometry.centerY(owner.coords())) / scale) * scale;
        return railTop + (float) (feature.decoration().placement().level(groundHeight / level, receiver -> {
            // A guideway's shape is its beam (BoardRail#guideway), which a maglev car wraps: what it carries stands on
            // the beam's carrier plane, where its route is drawn, as on a deck's top.
            if (receiver.equals("bridge") && BoardBridge.guideway(owner)) {
                return BoardRail.level(owner, BoardBridge.guidewayRoute(owner));
            }
            float height = supportHeight(receiver, ground, bridge, supports, x, y);
            if (!Float.isFinite(height)) {
                height = supportHeight(receiver, ground, bridge, supports,
                      BoardGeometry.centerX(owner.coords()), BoardGeometry.centerY(owner.coords()));
            }
            if (!Float.isFinite(height) && receiver.equals("bridge") && BoardBridge.standing(owner) != null) {
                height = BoardBridge.deckZ(owner);
            }
            return (Float.isFinite(height) ? height : groundHeight) / level;
        }) * level);
    }

    /**
     * The highest surface of a bridge deck, ice sheet, roof, industrial top or fuel tank at (x, y), or negative infinity
     * where it has none.
     */
    private float supportHeight(String receiver, List<BoardSurface.Face> ground, BoardBridge.Shape bridge,
          List<Prop> supports, float x, float y) {
        float height = Float.NEGATIVE_INFINITY;
        if (receiver.equals("bridge")) {
            height = BoardBridge.top(bridge, x, y);
        } else if (receiver.equals("ice")) {
            for (var face : ground) {
                if (face.finish() == BoardSurface.Finish.ICE) { height = Math.max(height, face.height(x, y)); }
            }
        } else {
            var point = new Vector3();
            for (Prop support : supports) {
                if (!receiver.equals(support.receiver)) { continue; }
                var ray = new Ray(new Vector3(x, y, support.bounds.max.z + 1), new Vector3(0, 0, -1));
                if (hitSupport(support, ray, point)) { height = Math.max(height, point.z); }
            }
        }
        return height;
    }

    private static void placeDecoration(ModelInstance instance, Coords coords, BoardScene.Feature feature, float z) {
        instance.transform.set(BoardFeatures.decorationTransform(coords, feature, z));
        // Restore authored culling when unmirroring; reflected winding needs both faces in every pass.
        for (Material material : instance.materials) { culling(instance, material); }
    }

    /**
     * A prop's culling on one of its materials: its model's own, and both faces for a mirrored placement drawn as it is
     * (packed or one by one), whose reflected winding needs them in every pass. An instanced mirror image keeps its
     * model's own culling ({@link Chunk#cacheDecorations}): its batch flips the front face.
     */
    private static void culling(ModelInstance instance, Material material) {
        culling(instance.model, material, GpuTreeInstances.mirrored(instance.transform));
    }

    private static void culling(Model model, Material material, boolean mirrored) {
        Material own = model.getMaterial(material.id);
        Attribute cull = own == null ? null : own.get(IntAttribute.CullFace);
        if (mirrored) { material.set(IntAttribute.createCullFace(GL20.GL_NONE)); }
        else if (cull != null) { material.set(cull.copy()); }
        else { material.remove(IntAttribute.CullFace); }
    }

    /** Include an animated plume in both the installed and temporary placement's culling envelope. */
    private static void geyserBounds(BoundingBox bounds, GpuGeysers.Emitter geyser) {
        float reach = 20 * geyser.scale();
        bounds.ext(geyser.origin().x - reach, geyser.origin().y - reach, geyser.origin().z);
        bounds.ext(geyser.origin().x + reach, geyser.origin().y + reach,
              geyser.origin().z + (geyser.active() ? 40 : 15) * geyser.scale());
    }

    private List<BoardSurface.Face> decorationReceivers(String receiver, List<BoardSurface.Face> ground,
          BoardBridge.Shape bridge, List<Prop> supports, BoardScene scene) {
        if (receiver.equals("ground") || receiver.equals("ice")) {
            boolean ice = receiver.equals("ice");
            return ground.stream().filter(f -> (f.finish() == BoardSurface.Finish.ICE) == ice && BoardDecals.upward(f)).toList();
        }
        List<BoardSurface.Face> faces = new ArrayList<>();
        if (receiver.equals("bridge") && bridge != null) {
            for (var facet : bridge.facets()) {
                if (facet.part() == BoardBridge.Part.TOP) { faces.add(new BoardSurface.Face(facet.a(), facet.b(), facet.c(), BoardSurface.Finish.TOP)); }
            }
        }
        // A flat built deck is its GLB prop, the hex's support with receiver "bridge".
        for (Prop prop : supports) {
            if (!receiver.equals(prop.receiver)) { continue; }
            faces.addAll(receiverFaces(prop, scene));
        }
        return faces;
    }

    private void placeDecorationPaint(ChunkBuild build, BoardScene.Tile tile, List<BoardSurface.Face> ground,
          BoardBridge.Shape bridge, List<Prop> supports) {
        var paint = build.prepared.paint().getOrDefault(tile.coords(), List.of());
        for (var stamp : paint) {
            var object = stamp.object();
            Texture texture = assets.decorationPaint(object.asset());
            if (texture == null) { continue; }
            var faces = paintFaces(stamp.owner(), object, tile.coords(), ground, bridge, supports, build.scene);
            build.chunk.tileMeshes.get(tile.coords()).paint.add(new PaintedDecal(stamp, faces, paintLift()));
            var uv = BoardDecals.paintUv(object);
            // An elevator's platform is painted diamond plate (BoardElevator), as long as the decal lies square on it.
            boolean plate = BoardFeatures.shaft(tile) && !build.chunk.columns && uv.uy() == 0 && uv.vx() == 0;
            Material material = plate ? platePaint(texture, stamp.owner(), object, uv) : material(texture, true);
            // Paint shares a support plane, writes no depth, and blends in explicit painter order.
            material.set(new GpuDecalOrder(stamp, false));
            // A decal's own ground (a car park's asphalt) is the road's material in the road's world mapping, as on
            // a deck or in a tunnel, so its grain and shading are the carriageway's beside it.
            String fill = megamek.common.board.BoardDecalArt.footprint(object.asset()).fill();
            if (fill != null && !plate) {
                Material road = roadMaterial(fill.substring("roads/".length()), true);
                road.set(new BridgeDeck(assets.roadCoverage(fill)));
                road.set(new GpuDecalOrder(stamp, true));
                build.layers.get(Layer.PAINT).addTriangles(road, meshes -> fillTriangles(meshes, faces));
            }
            // Both camera presentations draw this one mesh; Classic terrain sprites have their own layer.
            build.layers.get(Layer.PAINT).addTriangles(material, meshes -> {
                if (plate) { plateTriangles(meshes, object, faces); } else { paintTriangles(meshes, stamp.owner(), object, faces); }
            });
        }
    }

    /**
     * The faces of the decal {@code object} of {@code owner} on {@code recipient}: projected on its receiver's faces there
     * ({@link #decorationReceivers}). The one paint composition of a chunk ({@link #placeDecorationPaint}) and of the
     * editor's ghost ({@link #decalGhost}), both drawn by {@link #paintTriangles}.
     */
    private List<BoardSurface.Face> paintFaces(Coords owner, megamek.common.board.BoardDecoration object,
          Coords recipient, List<BoardSurface.Face> ground, BoardBridge.Shape bridge, List<Prop> supports, BoardScene scene) {
        var receivers = decorationReceivers(object.placement().receiver().terrain(), ground, bridge, supports, scene);
        return BoardDecals.project(owner, recipient, receivers, object);
    }

    /** Paint lies this far above the faces it is projected on, drawn and picked. */
    private static float paintLift() { return (BoardDecals.LIFT + .02f) * BoardGeometry.hexScale(); }

    /** A decal's own ground on its paint {@code faces} ({@link #paintFaces}): mapped from the world by its material. */
    private static void fillTriangles(Supplier<MeshPartBuilder> meshes, List<BoardSurface.Face> faces) {
        float lift = paintLift();
        for (var face : faces) {
            var normal = new Vector3(face.b()).sub(face.a()).crs(new Vector3(face.c()).sub(face.a())).nor();
            meshes.get().triangle(vertex(new Vector3(face.a()).add(0, 0, lift), normal, 0, 0, Color.WHITE),
                  vertex(new Vector3(face.b()).add(0, 0, lift), normal, 0, 0, Color.WHITE),
                  vertex(new Vector3(face.c()).add(0, 0, lift), normal, 0, 0, Color.WHITE));
        }
    }

    /** The triangles of the decal {@code object} of {@code owner} on its paint {@code faces} ({@link #paintFaces}). */
    private static void paintTriangles(Supplier<MeshPartBuilder> meshes, Coords owner,
          megamek.common.board.BoardDecoration object, List<BoardSurface.Face> faces) {
        var uv = BoardDecals.paintUv(object);
        float lift = paintLift();
        for (var face : faces) {
            var normal = new Vector3(face.b()).sub(face.a()).crs(new Vector3(face.c()).sub(face.a())).nor();
            meshes.get().triangle(decorationVertex(face.a(), owner, object, uv, normal, lift),
                  decorationVertex(face.b(), owner, object, uv, normal, lift),
                  decorationVertex(face.c(), owner, object, uv, normal, lift));
        }
    }

    private static MeshPartBuilder.VertexInfo decorationVertex(Vector3 point, Coords coords,
          megamek.common.board.BoardDecoration object, BoardDecals.PaintUv uv, Vector3 normal, float lift) {
        double dx = point.x - BoardGeometry.centerX(coords) - object.x() * BoardGeometry.width();
        double dy = point.y - BoardGeometry.centerY(coords) - object.y() * BoardGeometry.height();
        // The decal's paint colour (slot 0, as lettering is painted) multiplies its image; none keeps the image's own.
        String paint = object.colours().slot(0);
        return vertex(new Vector3(point).add(0, 0, lift), normal, uv.u(dx, dy), uv.v(dx, dy),
              paint == null ? Color.WHITE : Color.valueOf(paint));
    }

    /**
     * A prop's upward faces; a deck receives on its road surface alone, never on its rails' or truss chords' tops.
     * {@code scene}: the board the receiver's chunk is built for (a plant's faces are routed from it).
     */
    private List<BoardSurface.Face> receiverFaces(Prop prop, BoardScene scene) {
        List<BoardSurface.Face> faces = new ArrayList<>();
        // A generated plant's prop holds a shared empty level model: its faces are its near level's (BoardIndustrial#triangles).
        List<Vector3> points = prop.plantLayout != null ? inScope(() -> BoardIndustrial.triangles(routedOr(scene, prop.coords, prop.plantLayout)))
              : triangles(prop.instance().nodes,
              "bridge".equals(prop.receiver) ? part -> part.material.id.equals("bridge-deck") : part -> true);
        for (int i = 0; i < points.size(); i += 3) {
            var face = new BoardSurface.Face(points.get(i).mul(prop.instance().transform),
                  points.get(i + 1).mul(prop.instance().transform), points.get(i + 2).mul(prop.instance().transform),
                  BoardSurface.Finish.TOP);
            if (BoardDecals.upward(face)) { faces.add(face); }
        }
        return faces;
    }

    /** Classic terrain sprites retain their rigid overhang at the highest support beneath their anchor. */
    private void placeScenery(ChunkBuild build, BoardScene.Tile tile, GroundView ground, List<Prop> supports) {
        if (!build.chunk.columns || tile.tilesetScenery() == null) { return; }
        List<BoardSurface.Face> receivers = new ArrayList<>(ground.faces());
        for (Prop prop : supports) { receivers.addAll(receiverFaces(prop, build.scene)); }
        var bridge = ground.deck();
        if (bridge != null) {
            for (var facet : bridge.facets()) {
                if (facet.part() != BoardBridge.Part.TOP) { continue; }
                receivers.add(new BoardSurface.Face(new Vector3(facet.a()), new Vector3(facet.b()), new Vector3(facet.c()),
                      BoardSurface.Finish.TOP));
            }
        }
        Vector3 center = BoardGeometry.center(tile.coords(), 0);
        center.z = Float.NEGATIVE_INFINITY;
        for (var face : receivers) { center.z = Math.max(center.z, face.height(center.x, center.y)); }
        TextureRegion art = scenery.region(tile.coords());
        build.layers.get(Layer.CLASSIC_SPRITES).add(material(art.getTexture(), true), mesh -> {
            for (int edge = 0; edge < 6; edge++) {
                Vector3 a = BoardGeometry.corner(tile.coords(), 0, edge), b = BoardGeometry.corner(tile.coords(), 0, edge + 1);
                a.z = b.z = center.z;
                surface(mesh, tile.coords(), new BoardSurface.Face(center, a, b, BoardSurface.Finish.TOP),
                      art, BoardDecals.LIFT * BoardGeometry.hexScale());
            }
        });
        build.chunk.bounds.ext(center);
    }

    /**
     * Drop onto the highest solid at the anchor. Water is never a support; roofs/decks use their drawn meshes, and where
     * the deck has no facet there (a flat built deck, which its GLB draws), {@code deck}, its deck plane.
     */
    private float scenerySupport(GroundView ground, BoardBridge.Shape bridge, List<Prop> supports, float x, float y,
          float deck) {
        float height = ground.height(x, y);
        for (var face : ground.faces()) {
            if (face.finish() == BoardSurface.Finish.ICE) { height = Math.max(height, face.height(x, y)); }
        }
        var ray = new Ray(new Vector3(x, y, height + 1), new Vector3(0, 0, -1));
        var point = new Vector3();
        float distance = Float.POSITIVE_INFINITY;
        if (bridge != null) {
            ray.origin.z = Math.max(height, bridge.bounds().max.z) + 1;
            distance = bridge.hit(ray);
            if (Float.isFinite(distance)) { height = Math.max(height, ray.origin.z - (float) Math.sqrt(distance)); }
        }
        if (!Float.isFinite(distance)) { height = Math.max(height, deck); }
        for (Prop prop : supports) {
            ray.origin.z = Math.max(height, prop.bounds().max.z) + 1;
            if (hitSupport(prop, ray, point)) { height = Math.max(height, point.z); }
        }
        return height;
    }

    /** The authored root layer determines clearance; upper fans and branches may overhang a narrow terrace. */
    private static float coralRootRadius(Model model, float rootTop) {
        float radiusSquared = 0;
        for (Mesh mesh : model.meshes) {
            int stride = mesh.getVertexSize() / Float.BYTES;
            int position = mesh.getVertexAttribute(VertexAttributes.Usage.Position).offset / Float.BYTES;
            float[] vertices = new float[mesh.getNumVertices() * stride];
            mesh.getVertices(vertices);
            for (int i = position; i < vertices.length; i += stride) {
                if (vertices[i + 2] <= rootTop) {
                    radiusSquared = Math.max(radiusSquared, vertices[i] * vertices[i] + vertices[i + 1] * vertices[i + 1]);
                }
            }
        }
        return (float) Math.sqrt(radiusSquared);
    }

    /** The actual root outline, not its enclosing circle: narrow crystal fans may stand near a hex or cliff edge. */
    private static List<Vector3> crystalRoots(Model model, float rootTop) {
        var result = new ArrayList<Vector3>();
        for (Mesh mesh : model.meshes) {
            int stride = mesh.getVertexSize() / Float.BYTES;
            int position = mesh.getVertexAttribute(VertexAttributes.Usage.Position).offset / Float.BYTES;
            float[] vertices = new float[mesh.getNumVertices() * stride];
            mesh.getVertices(vertices);
            for (int i = position; i < vertices.length; i += stride) {
                if (vertices[i + 2] > rootTop) { continue; }
                var root = new Vector3(vertices[i], vertices[i + 1], 0);
                if (result.stream().noneMatch(p -> p.epsilonEquals(root, .001f))) { result.add(root); }
            }
        }
        return List.copyOf(result);
    }

    private final class ChunkBuild {
        EditorRoutes preview;
        final Chunk chunk = new Chunk();
        final Chunk source;
        final BoundingBox bounds = new BoundingBox().inf();
        float scatterDiameter;
        final BoardScene scene;
        final Prepared prepared;
        final TerrainLoadProgress progress;
        final int x, y, width, height;
        final float floor;
        final Map<Layer, GpuTerrainLayer> layers = new java.util.EnumMap<>(Layer.class);
        { for (Layer layer : Layer.values()) { layers.put(layer, new GpuTerrainLayer()); } }
        Material scatterMaterial;
        // Derived once per model while preparing a chunk; no extra model data survives construction.
        /** The beach shoreline in and beside the chunk ({@link #beachShore}), found with its first hex. */
        float[] beachShore;
        final Map<Model, Float> coralRootRadii = new IdentityHashMap<>();
        final Map<Model, List<Vector3>> crystalRoots = new IdentityHashMap<>();
        final Map<Coords, BoardSurface> plantSupports;
        final Map<String, LiquidSurface> animations = new HashMap<>();
        final Map<Material, Material> reusedMaterials = new java.util.IdentityHashMap<>();
        List<MeshBatch> meshes;
        /** Whether the chunk's relief is cliffs (cliffWalls), measured where its meshes are prepared. */
        boolean cliffs;
        int collected, uploadLayer, uploadBuffer;

        ChunkBuild(BoardScene scene, int x, int y, float floor, TerrainLod lod, boolean columns, boolean tessellated,
              Prepared prepared, Chunk source, TerrainLoadProgress progress) {
            this.scene = scene;
            this.source = source;
            this.x = x;
            this.y = y;
            this.floor = floor;
            this.prepared = prepared;
            plantSupports = new HashMap<>(prepared.plantSupports());
            this.progress = progress;
            width = Math.min(CHUNK_SIZE, scene.width() - x);
            height = Math.min(CHUNK_SIZE, scene.height() - y);
            chunk.lod = lod;
            chunk.columns = columns;
            chunk.tessellated = tessellated;
            chunk.objectsOnlyUpdate = prepared.objectsOnly();
            if (chunk.objectsOnlyUpdate) { progress.begin("objects", width * height); return; }
            chunk.paintOnlyUpdate = prepared.paintOnly();
            if (chunk.paintOnlyUpdate) { progress.begin("paint", width * height); return; }
            Map<BoardScene.Pixels, BoardScene.Pixels> masks = Prepared.roadMasks(prepared.roads());
            if (source != null) {
                for (Coords coords : prepared.reused()) {
                    for (TileRange range : source.tileMeshes.get(coords).ranges) {
                        var mask = range.material().get(GpuRoads.Mask.class, GpuRoads.Mask.TYPE);
                        if (mask != null) { masks.put(mask.data.pixels(), mask.data.pixels()); }
                    }
                }
            }
            try {
                chunk.ground.waterField = prepared.water() == null ? null : prepared.water().upload();
                progress.advance();
                chunk.ground.lavaField = prepared.lava() == null ? null : prepared.lava().upload(false);
                progress.advance();
                // The board's atlas holds each mask once: a rebuild that keeps its roads, and a chunk whose roads are
                // like another's, pack and upload nothing.
                chunk.ground.roadMasks = roadMaskAtlas.use(masks.keySet());
                progress.advance();
            } catch (RuntimeException | Error failure) {
                chunk.dispose();
                throw failure;
            }
            if (source != null) {
                for (LiquidSurface animation : source.ground.liquidMaterials) { animations.put(animation.material().id, animation); }
            }
            progress.begin("models", width * height);
        }

        private void reuseFieldStones(TileMesh previous) {
            for (TileRange range : previous.ranges) {
                if (range.layer() == Layer.SCATTER) { layers.get(Layer.SCATTER).reuse(range, range.material()); }
            }
        }

        boolean collectUntil(long deadline) {
            do {
                Coords coords = new Coords(x + collected / height, y + collected % height);
                layers.values().forEach(layer -> layer.owner = coords);
                TileMesh tile = new TileMesh();
                chunk.tileMeshes.put(coords, tile);
                if (chunk.objectsOnlyUpdate) {
                    TileMesh previous = source.tileMeshes.get(coords);
                    tile.support = previous.support; tile.water = previous.water; tile.bridgeShape = previous.bridgeShape;
                    tile.ranges.addAll(previous.ranges.stream().filter(range -> range.layer() != Layer.SCATTER
                          && range.layer() != Layer.PAINT && range.layer() != Layer.VEGETATION).toList());
                    tile.plants = planting != null && planting.cleared(coords) ? null : previous.plants;
                    tile.bounds.set(previous.bounds); tile.scatterDiameter = previous.scatterDiameter;
                    boolean reused = prepared.reused().contains(coords);
                    if (reused || !scene.tile(coords).barren()) {
                        reuseFieldStones(previous);
                    } else { collectFieldScatter(this, scene.tile(coords), prepared.surfaces().get(coords)); }
                    if (reused) {
                        for (TileRange range : previous.ranges) {
                            if (range.layer() == Layer.VEGETATION) {
                                layers.get(Layer.VEGETATION).reuse(range, range.material());
                            }
                        }
                        for (Prop prop : previous.props) { tile.props.add(prop.copy()); }
                        for (ModelInstance pane : previous.glass) { tile.glass.add(copy(pane)); }
                    } else {
                        int props = chunk.props.size(), glass = chunk.glass.size();
                        collectFeatures(this, scene.tile(coords), prepared.surfaces().get(coords), ground(this, coords));
                        // Its kits' programs link while the chunk's meshes build and upload, not after (finish).
                        prepareKitLevels(chunk.props.subList(props, chunk.props.size()));
                        tile.props.addAll(chunk.props.subList(props, chunk.props.size()));
                        tile.glass.addAll(chunk.glass.subList(glass, chunk.glass.size()));
                        chunk.props.subList(props, chunk.props.size()).clear();
                        chunk.glass.subList(glass, chunk.glass.size()).clear();
                        // Object edits rebuild captured features. The field's shrubs stay with the retained
                        // ground just like its stone ranges, unless this hex itself was cleared.
                        for (Prop prop : previous.props) {
                            if (prop.infrastructure && prop.building == null && !prop.structure
                                  || prop.scatter && planting.retainsField(coords)) { tile.props.add(prop.copy()); }
                        }
                    }
                    for (Prop prop : tile.props) { tile.bounds.ext(prop.bounds); }
                    chunk.props.addAll(tile.props); chunk.glass.addAll(tile.glass);
                    // Cleared rubble adds path paint, and a collapsing roof changes paint receivers. Only this
                    // overlay is rebuilt; its projection borrows the ground that remains installed.
                    placeDecorationPaint(this, scene.tile(coords), tile.support.faces(), tile.bridgeShape, tile.props);
                } else if (chunk.paintOnlyUpdate) {
                    TileMesh previous = source.tileMeshes.get(coords);
                    var support = prepared.topography().get(coords);
                    placeDecorationPaint(this, scene.tile(coords), support == null ? List.of() : support.faces(), previous.bridgeShape, previous.props);
                    // A repainted hex grew again (preparePaint); installPaint hands its plants over with the paint.
                    tile.plants = prepared.plants().containsKey(coords) ? prepared.plants().get(coords) : previous.plants;
                    tile.bounds.set(previous.bounds);
                } else if (prepared.reused().contains(coords)) {
                    TileMesh previous = source.tileMeshes.get(coords);
                    tile.support = previous.support;
                    // A reused hex with prepared support is one whose paint changed: it grew again on that support.
                    tile.plants = prepared.topography().containsKey(coords) ? prepared.plants().get(coords) : previous.plants;
                    tile.bridgeShape = previous.bridgeShape;
                    boolean repaint = !previous.paint.stream().map(PaintedDecal::stamp).toList()
                          .equals(prepared.paint().getOrDefault(coords, List.of()));
                    if (!repaint) { tile.paint.addAll(previous.paint); }
                    for (TileRange range : previous.ranges) {
                        if (repaint && range.material().has(GpuDecalOrder.TYPE)) { continue; }
                        Material material = reusedMaterials.computeIfAbsent(range.material(), original -> {
                            Material copy = new Material(original);
                            GpuWaterShader water = copy.get(GpuWaterShader.class, GpuWaterShader.TYPE);
                            if (water != null) { copy.set(water.withField(chunk.ground.waterField)); }
                            GpuMagmaShader magma = copy.get(GpuMagmaShader.class, GpuMagmaShader.TYPE);
                            if (magma != null) { copy.set(magma.withField(chunk.ground.lavaField)); }
                            var mask = copy.get(GpuRoads.Mask.class, GpuRoads.Mask.TYPE);
                            if (mask != null) { copy.set(mask.withPlace(chunk.ground.roadMasks.place(mask.data.pixels()))); }
                            return copy;
                        });
                        layers.get(range.layer()).reuse(range, material);
                    }
                    // Instances have mutable LoD state, while their authored models remain asset-owned.
                    for (Prop prop : previous.props) {
                        Prop copy = prop.copy();
                        tile.props.add(copy);
                    }
                    for (ModelInstance pane : previous.glass) { tile.glass.add(copy(pane)); }
                    chunk.props.addAll(tile.props);
                    chunk.glass.addAll(tile.glass);
                    if (repaint) {
                        var support = prepared.topography().get(coords);
                        placeDecorationPaint(this, scene.tile(coords), support == null ? List.of() : support.faces(), tile.bridgeShape, tile.props);
                    }
                    tile.water = previous.water;
                    tile.bounds.set(previous.bounds);
                    tile.scatterDiameter = previous.scatterDiameter;
                } else {
                    chunk.bounds.inf();
                    chunk.scatterDiameter = 0;
                    int props = chunk.props.size(), glass = chunk.glass.size();
                    collectTile(this, scene.tile(coords));
                    prepareKitLevels(chunk.props.subList(props, chunk.props.size()));
                    // A Classic hex's support is its column, which has no separate water geometry.
                    tile.support = prepared.topography().get(coords);
                    tile.water = !chunk.columns && scene.tile(coords).liquid().present()
                          ? prepared.surfaces().get(coords).waterGeometry() : null;
                    tile.plants = prepared.plants().get(coords);
                    tile.props.addAll(chunk.props.subList(props, chunk.props.size()));
                    tile.glass.addAll(chunk.glass.subList(glass, chunk.glass.size()));
                    tile.bounds.set(chunk.bounds);
                    tile.scatterDiameter = chunk.scatterDiameter;
                }
                bounds.ext(tile.bounds);
                scatterDiameter = Math.max(scatterDiameter, tile.scatterDiameter);
                collected++;
                progress.advance();
            } while (collected < width * height && System.nanoTime() < deadline);
            if (collected == width * height) {
                progress.begin("meshes", layers.values().stream().mapToInt(layer -> layer.geometry.values().stream()
                      .mapToInt(List::size).sum()).sum());
            }
            return collected == width * height;
        }

        /** Classic's cheap columns, a biodome's garden and a root past what the workers prepared are built on first use. */
        BoardSurface plantSupport(BoardScene.Tile tile) {
            return plantSupports.computeIfAbsent(tile.coords(), at -> planting != null
                  ? planting.support(at, chunk.columns ? null : fieldBoard, scene) : chunk.columns
                  ? BoardSurface.columns(scene, tile, TerrainLod.FULL) : fullSupport(scene, tile, fieldBoard, floor));
        }

        void prepare(Runnable check) {
            meshes = layers.values().stream().map(layer -> layer.prepare(check, progress::advance)).toList();
            // A hex's area: odd-q columns stand three quarters of a hex's width apart.
            cliffs = meshes.getFirst().wallArea(scene.width(), scene.height())
                  > cliffWalls * width * height * .75f * BoardGeometry.width() * BoardGeometry.height();
            progress.begin("upload", meshes.stream().mapToInt(mesh -> mesh.buffers.size()).sum());
        }

        boolean uploadUntil(long deadline) {
            while (uploadLayer < meshes.size()) {
                MeshBatch batch = meshes.get(uploadLayer);
                Layer layer = Layer.values()[uploadLayer];
                while (uploadBuffer < batch.buffers.size()) {
                    batch.upload(batch.buffers.get(uploadBuffer++), chunk.models(layer),
                          layer == Layer.FAR_GROUND ? null : chunk.tileMeshes, layer, geometryPool(layer, chunk.lod));
                    progress.advance();
                    if (System.nanoTime() >= deadline) { return false; }
                }
                uploadBuffer = 0;
                uploadLayer++;
            }
            progress.begin("finishing", 1);
            return true;
        }

        Chunk finish() {
            chunk.bounds.set(bounds);
            chunk.scatterDiameter = scatterDiameter;
            if (chunk.paintOnlyUpdate) { progress.advance(); return chunk; }
            if (chunk.objectsOnlyUpdate) {
                chunk.scatterRenderables = GpuTerrainDepth.snapshot(chunk.scatter);
                chunk.scatterRenderables.addAll(GpuTerrainDepth.snapshot(chunk.vegetation));
                finishProps(); return chunk;
            }
            // ModelInstance copied its materials: a cliff chunk marks its own relief before anything keeps them.
            for (ModelInstance instance : chunk.ground.opaque) {
                for (Material material : instance.materials) {
                    Ground ground = material.get(Ground.class, Ground.TYPE);
                    if (ground == null) { continue; }
                    boolean relief = cliffs && cliffRelief(material);
                    // Borrow the finished chunk's field, including when a tile's meshes were reused.
                    var field = ground.beach == null || !proceduralWater ? null : chunk.ground.waterField;
                    if (relief || field != ground.field) {
                        material.set(new Ground(ground.value, relief || ground.cliffs, ground.beach, field));
                    }
                }
            }
            chunk.ground.terrainRenderables = GpuTerrainDepth.snapshot(chunk.ground.opaque);
            chunk.ground.terrainParts = null;
            chunk.ground.nearTerrain = chunk.ground.terrainRenderables;
            chunk.ground.farTerrain = null;
            if (!chunk.ground.far.isEmpty()) {
                // The far set: everything but COARSE's field ground, then the far ground.
                chunk.ground.farTerrain = new Array<>();
                for (Renderable part : chunk.ground.nearTerrain) {
                    if (!TerrainField.isField(part.material)) { chunk.ground.farTerrain.add(part); }
                }
                chunk.ground.farTerrain.addAll(GpuTerrainDepth.snapshot(chunk.ground.far));
            }
            chunk.scatterRenderables = GpuTerrainDepth.snapshot(chunk.scatter);
            chunk.scatterRenderables.addAll(GpuTerrainDepth.snapshot(chunk.vegetation));
            chunk.ground.waterRenderables = GpuTerrainDepth.snapshot(chunk.ground.water);
            // The far sides of the board-edge sections draw from their water page (GpuWaterPages#renderBeyond):
            // their program links now, with the rest.
            Array<Renderable> beyondRenderables = new Array<>();
            for (Renderable part : chunk.ground.waterRenderables) {
                Material beyond = GpuWaterPages.beyondMaterial(part.material);
                if (beyond == null) { continue; }
                Renderable copy = new Renderable().set(part);
                copy.material = beyond;
                beyondRenderables.add(copy);
            }
            // Ground, water and magma draw these materials as they are. An editor also retains the other actual parts,
            // including grass: palette cards may draw any of them after the loading stage.
            for (Array<Renderable> layer : List.of(chunk.ground.terrainRenderables,
                  chunk.scatterRenderables, chunk.ground.waterRenderables, beyondRenderables,
                  chunk.ground.farTerrain == null ? new Array<Renderable>() : chunk.ground.farTerrain)) {
                for (Renderable part : layer) {
                    if (editable || part.material.has(Sculpt.TYPE) || part.material.has(Pit.TYPE)
                          || part.material.has(GpuBackdrop.TYPE)
                          || part.material.has(GpuIceShader.TYPE) || part.material.has(Ground.TYPE)
                          || part.material.has(GpuWaterShader.TYPE) || part.material.has(GpuMagmaShader.TYPE)) {
                        prepareTerrainMaterial(part.material, part.meshPart.mesh.getVertexAttributes());
                    }
                }
            }
            // Built for tessellation, a road's coat curves with its ground once the chunk refines to full detail: its
            // curving copy links now too (prepareTerrainMaterial), as the editor's overlays do below. A curving coat
            // draws the faces that do not curve with the coat itself: its program links beside the curving one.
            if (tessellation && !editable) {
                for (Renderable part : GpuTerrainDepth.snapshot(chunk.ground.overlays)) {
                    if (part.material.has(GpuRoads.Mask.TYPE)) {
                        prepareTerrainMaterial(part.material, part.meshPart.mesh.getVertexAttributes());
                        if (GpuTessellation.curved(part.material)) {
                            prepareTerrainMaterial(GpuTessellation.flatCopy(part.material), GpuRoads.VERTICES);
                        }
                    }
                }
            }
            // The ground switches to family programs as they become ready; scatter and water keep generic ones.
            Array<Renderable> opaqueParts = new Array<>(chunk.ground.terrainRenderables);
            if (chunk.ground.farTerrain != null) {
                for (Renderable part : chunk.ground.farTerrain) { if (TerrainField.isField(part.material)) { opaqueParts.add(part); } }
            }
            for (Renderable part : opaqueParts) {
                familyPrograms.request(part.material, part.meshPart.size, part.meshPart.mesh.getVertexAttributes());
                // Built for tessellation, the curving copy draws once its chunk refines to full detail: its family
                // program builds in the loading stage's session too, from a copy kept for it, as its other programs
                // link then (prepareTerrainMaterial).
                if (familySession && chunk.tessellated && curvable(part.material)) {
                    // Level tops never curve; where their ground does, it is their material's ordinary copy.
                    Material copy = GpuTessellation.curvedCopy(GpuFamilyPrograms.unflat(part.material));
                    curvedFamilies.add(copy);
                    familyPrograms.request(copy, part.meshPart.size,
                          part.material.has(GpuRoads.Mask.TYPE) ? GpuRoads.TESSELLATED_VERTICES
                                : GpuTessellation.contacts(part.meshPart.mesh.getVertexAttributes()));
                }
            }
            chunk.ground.depthTerrain = chunk.ground.nearDepth = new GpuTerrainDepth(chunk.ground.opaque);
            chunk.ground.farDepth = null;
            if (chunk.ground.farTerrain != null) {
                Array<Renderable> farOpaque = new Array<>();
                for (Renderable part : GpuTerrainDepth.snapshot(chunk.ground.opaque)) {
                    if (!TerrainField.isField(part.material)) { farOpaque.add(part); }
                }
                farOpaque.addAll(GpuTerrainDepth.snapshot(chunk.ground.far));
                chunk.ground.farDepth = new GpuTerrainDepth(farOpaque);
            }
            chunk.far = false;
            if (chunk.ground.waterField != null) { chunk.ground.waterField.finish(); }
            if (chunk.ground.waterField != null) {
                float waveMargin = BoardRelief.metres(4);
                Vector3 low = new Vector3(chunk.bounds.min).sub(waveMargin, waveMargin, waveMargin);
                Vector3 high = new Vector3(chunk.bounds.max).add(waveMargin, waveMargin, waveMargin);
                chunk.bounds.ext(low).ext(high);
            }
            if (chunk.ground.lavaField != null) { chunk.ground.lavaField.finish(); }
            // ModelInstance copies materials; animate those owned by the rendered instances.
            for (List<ModelInstance> layer : List.of(chunk.ground.opaque, chunk.ground.water)) {
                for (ModelInstance instance : layer) {
                    for (Material material : instance.materials) {
                        LiquidSurface animation = animations.get(material.id);
                        if (animation != null) {
                            chunk.ground.liquidMaterials.add(new LiquidSurface(material, animation.source(), animation.falling(), animation.current()));
                        }
                    }
                }
            }
            finishProps();
            return chunk;
        }

        private void finishProps() {
            Map<Coords, BoundingBox> fungalHexes = new LinkedHashMap<>();
            for (Prop prop : chunk.props) {
                if (prop.decorationId != null) { chunk.objectProps.computeIfAbsent(prop.decorationId, id -> new ArrayList<>(1)).add(prop); }
                if (prop.tree()) {
                    chunk.treeDiameter = Math.max(chunk.treeDiameter, prop.treeDiameter);
                    // Plain trees fill the stand below (restand); scatter keeps its own stand.
                    if (prop.scatter) {
                        chunk.standDiameter = Math.max(chunk.standDiameter, prop.treeDiameter);
                        chunk.scatterStand.add(prop.treeAsset, prop.instance().transform, prop.treeDiameter);
                    }
                    var glow = GpuFungus.light(scene.height(), prop.coords(), prop.treeAsset, prop.bounds());
                    if (glow != null) { chunk.fungalLights.add(glow); }
                    chunk.spores.addAll(GpuFungus.emitters(prop.treeAsset, prop.instance().transform));
                    if (BoardFungus.COVER.contains(prop.treeAsset)) {
                        fungalHexes.computeIfAbsent(prop.coords(), at -> new BoundingBox().inf()).ext(prop.bounds());
                    }
                }
                if (!prop.tree() && !prop.translucent) {
                    chunk.cutaways.add(prop);
                }
            }
            fungalHexes.forEach((at, colony) -> chunk.spores.add(GpuFungus.cloud(at, colony)));
            chunk.restand(destruction::felled);
            // With the depth pre-pass, or in the editor, the trees' programs and twins also build behind the loading stage.
            if (editable || depthPrepass.contains(Prepass.FOLIAGE) || depthPrepass.contains(Prepass.IMPOSTORS)) {
                for (GpuTreeInstances.Stand stand : List.of(chunk.stand, chunk.scatterStand)) {
                    for (String species : stand.trees.keySet()) {
                        if (standSpecies.add(species)) {
                            trees.speciesParts(species,
                                  (material, layout) -> prepareTerrainMaterial(GpuTreeInstances.instancedMaterial(material), layout));
                        }
                    }
                }
            }
            // Its new props take the view's levels before their caches pack them: chosen afterwards (updateDetail), a
            // level packs the chunk's props a second time in the frame that installs it.
            if (!Float.isNaN(detailPixelsPerUnit)) {
                for (Prop prop : chunk.props) { prop.detail(detailPixelsPerUnit); }
            }
            // Its parts' keys count the hexes of the board it is built for, which the commit installs (a first load's
            // installed board has none).
            refall(chunk, chunkRows(scene));
            // Building shells' programs and those programs' twins link behind the loading stage (Prepass.OBJECTS).
            for (Renderable part : chunk.shadowPropRenderables) {
                if (prepass(part.material) == Prepass.OBJECTS) {
                    prepareTerrainMaterial(part.material, part.meshPart.mesh.getVertexAttributes());
                }
            }
            // Cover that stands blended (a crystal) falls solid in the fall lists (breakGrove, fallMaterial): that
            // program links behind the loading stage too.
            for (Prop prop : chunk.props) {
                var feature = prop.plantFeature != null ? prop.plantFeature : prop.decorationFeature;
                if (!prop.translucent || prop.standing() || feature == null || !BoardFeatures.cover(feature)) { continue; }
                for (Renderable part : GpuTerrainDepth.snapshot(List.of(prop.instance()))) {
                    if (blended(part.material) || GpuCrystalTransmission.ruby(part.material)) {
                        prepareTerrainMaterial(
                              GpuTreeInstances.instancedMaterial(TerrainFalls.fallMaterial(part.material)),
                              part.meshPart.mesh.getVertexAttributes());
                    }
                }
            }
            // A structure drawn from a model of its own falls instanced in the fall lists, solid, glass and all
            // (TerrainFalls#fallPieces): its programs link behind the loading stage too.
            if (!editable) {
                for (Prop prop : chunk.props) {
                    if (prop.building != null || !TerrainFalls.structure(prop)) { continue; }
                    // At every level, and as the shadow map draws its pieces.
                    for (int lod = 0; lod < prop.lodCount(); lod++) {
                        if (!fallLevelsPrepared.add(prop.levels.get(lod))) { continue; }
                        ModelInstance level = lod == prop.level() ? prop.instance() : prop.level(lod, prop.instance());
                        for (Renderable part : GpuTerrainDepth.snapshot(List.of(level))) {
                            Material fall = GpuTreeInstances.instancedMaterial(
                                  TerrainFalls.fallMaterial(part.material));
                            prepareTerrainMaterial(fall, part.meshPart.mesh.getVertexAttributes());
                            prepareFallShadow(fall, part.meshPart.mesh.getVertexAttributes());
                        }
                    }
                }
            }
            // A structure that comes down leaves rubble (Hex#destroyStructure): scenery the board may not have drawn yet,
            // which rises in its fall's list (TerrainFalls#takeRubble) and then draws loose (Chunk#loose). Both programs
            // link behind the loading stage too, and before an editor's Destroyed shows them; every pile is built of the
            // same materials, so one stands for all. A kit's building leaves one too, wherever it stands.
            if (!rubblePrepared && (chunk.tileMeshes.keySet().stream().map(scene::tile)
                  .anyMatch(tile -> tile != null && BoardScene.TileTransition.structure(tile))
                  || chunk.props.stream().anyMatch(prop -> prop.building != null))) {
                rubblePrepared = true;
                ModelInstance pile = new ModelInstance(assets.model(RUBBLE_PILE));
                for (Material material : pile.materials) { groundScenery(material); }
                for (Renderable part : GpuTerrainDepth.snapshot(List.of(pile))) {
                    prepareTerrainMaterial(GpuTreeInstances.instancedMaterial(risingMaterial(part.material)),
                          part.meshPart.mesh.getVertexAttributes());
                    opaque(part.material);
                    prepareTerrainMaterial(part.material, part.meshPart.mesh.getVertexAttributes());
                    // The pile its fall leaves in the rebuilt chunk draws as a placed model, not as ground scenery.
                    Material loose = new Material(part.material);
                    loose.remove(Ground.TYPE);
                    prepareTerrainMaterial(loose, part.meshPart.mesh.getVertexAttributes());
                }
            }
            // Multi-hex buildings' glass draws blended by its .tres: its program links behind the loading stage too.
            for (Renderable part : GpuTerrainDepth.snapshot(chunk.glass)) {
                prepareTerrainMaterial(part.material, part.meshPart.mesh.getVertexAttributes());
            }
            // In the editor the water's depth pass and the roads', shores', decals', paint's and objects' programs
            // link before a stroke shows them too (advanceBuild): instanced parts as their lists draw them.
            if (editable) {
                for (Renderable part : chunk.ground.waterRenderables) {
                    Material depth = GpuWaterPages.depthMaterial(part.material);
                    if (depth != null) { prepareTerrainMaterial(depth, part.meshPart.mesh.getVertexAttributes()); }
                }
                List<Array<Renderable>> layers = new ArrayList<>(List.of(chunk.shadowPropRenderables, chunk.routeRenderables));
                for (List<ModelInstance> layer : List.of(chunk.ground.overlays, chunk.ground.tilesetScenery, chunk.authoredPaint)) {
                    layers.add(GpuTerrainDepth.snapshot(layer));
                }
                // A section (a theme's card, the side view) draws each object's near level as it is (renderEditorSection).
                for (Prop prop : chunk.props) {
                    if (!prop.floors) { layers.add(GpuTerrainDepth.snapshot(List.of(prop.near()))); }
                }
                for (Array<Renderable> layer : layers) {
                    for (Renderable part : layer) { prepareTerrainMaterial(part.material, part.meshPart.mesh.getVertexAttributes()); }
                }
                prepareDecorations(chunk);
            }
            // The modules' plain model program: a chunk drawn part by part (renderRetainedProps) draws them with it.
            for (Renderable part : chunk.sharedProps) {
                prepareTerrainMaterial(part.material, part.meshPart.mesh.getVertexAttributes());
            }
            // The modules and the placed objects draw instanced, in the GPU-driven path's groups; the editor's objects at
            // every level (prepareDecorations), and the kits' modules at every level, dissolving too.
            prepareInstanced(chunk.sharedProps, false);
            prepareKitLevels(chunk.props);
            if (!editable) { prepareInstanced(chunk.decorationRenderables, false); }
            // A placed object's blended glass draws one by one (#translucent): at every level. The editor prepares its
            // own (prepareDecorations).
            for (Prop prop : chunk.props) {
                for (int lod = 0; !editable && prop.translucent && lod < prop.lodCount(); lod++) {
                    Model model = prop.building != null ? prop.building.model(lod) : prop.levels.get(lod);
                    if (!glassLevelsPrepared.add(model)) { continue; }
                    ModelInstance level = lod == prop.level() ? prop.instance() : prop.level(lod, prop.instance());
                    for (Renderable part : GpuTerrainDepth.snapshot(List.of(level))) {
                        if (blended(part.material) || GpuCrystalTransmission.ruby(part.material)) {
                            prepareTerrainMaterial(part.material, part.meshPart.mesh.getVertexAttributes());
                        }
                    }
                }
            }
            // Combat scars mark the 3D relief and what stands on it; the Classic columns show none. A scar patch draws
            // with its receiver's plain program (GpuSurfaceScars), which an instanced object never draws with itself.
            if (combatScars && !chunk.columns) {
                for (var layer : List.of(chunk.sharedProps, chunk.decorationRenderables)) {
                    for (Renderable part : layer) {
                        if (instancedShader(part.material) && scarReceiver(part)) {
                            prepareTerrainMaterial(part.material, part.meshPart.mesh.getVertexAttributes());
                        }
                    }
                }
                // A placed object's other levels too: a chunk built again while one of them draws asks for its program.
                for (Prop prop : chunk.props) {
                    if (prop.decorationFeature == null || prop.building != null || prop.standing() || prop.route()) {
                        continue;
                    }
                    for (int lod = 0; lod < prop.lodCount(); lod++) {
                        if (lod == prop.level()) { continue; }
                        if (!scarLevelsPrepared.add(prop.levels.get(lod))) { continue; }
                        ModelInstance level = prop.level(lod, prop.instance());
                        Array<Renderable> parts = GpuTerrainDepth.snapshot(List.of(level));
                        Chunk.opaqueMaterials(parts);
                        for (Renderable part : parts) {
                            culling(level.model, part.material, false);
                            if (instancedShader(part.material) && scarReceiver(part)) {
                                prepareTerrainMaterial(part.material, part.meshPart.mesh.getVertexAttributes());
                            }
                        }
                    }
                }
            }
            // Its props show these tiles' placements; an editor preview applies only later changes.
            chunk.editorTiles = scene.tiles();
            progress.advance();
        }
    }

    /**
     * Finished rendering triangles, also used to drape deployment borders and other native overlays: the 3D surface, or
     * the Classic column.
     */
    BoardTacticalGeometry.Surface tacticalSurface(Coords coords) {
        if (coverScene == null || coverScene.tile(coords) == null) { return null; }
        Chunk chunk = chunks.get(coords.getX() / CHUNK_SIZE * chunkRows + coords.getY() / CHUNK_SIZE);
        return installedSettings.call(() -> tacticalSurface(coverScene, chunk, coords, floor));
    }

    /** The hex's installed bridge, whose facets it is drawn from: the deployment tint covers them; null for none. */
    BoardBridge.Shape tacticalBridge(Coords coords) {
        if (coverScene == null || coverScene.tile(coords) == null) { return null; }
        var tile = editorTile(coords);
        return tile == null ? null : tile.bridgeShape;
    }

    /**
     * Plants' near models for their scars' sources, by hex, each with the routed layout it was made from
     * (#scarSources): one model a scarred plant while its layout holds, so GpuSurfaceScars keeps its scar geometry (it
     * keeps a source while its mesh is the same). Only scarred plants are asked for one; a commit drops those whose
     * hex has no plant any more (#retainScarModels), a new layout replaces its model, the terrain's end drops all.
     */
    private final Map<Coords, ScarModel> plantScarModels = new HashMap<>();
    private record ScarModel(BoardIndustrial.Layout layout, Model model) { }
    /** Plants' picking triangles and their grids, by hex (#pickingTriangles): the last PLANTS_KEPT, until the next commit. */
    private final Map<Coords, CompletableFuture<PlantSolid>> plantTriangles = kept();
    private final Map<Coords, List<Vector3>> plantBoxes = kept();
    /** How many plants' picking triangles and boxes stay made: the least recently used go past it. */
    private static final int PLANTS_KEPT = 64;

    private static <T> Map<Coords, T> kept() {
        return new java.util.LinkedHashMap<>(16, .75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<Coords, T> eldest) { return size() > PLANTS_KEPT; }
        };
    }

    /** A plant's picking triangles and, where they are many, their grid for vertical rays (#pickingTriangles). */
    private record PlantSolid(List<Vector3> triangles, TriangleGrid grid) { }

    /** The plants' models and triangles made for scars and picks go (the terrain's end). */
    private void dropScarModels() {
        plantScarModels.values().forEach(kept -> kept.model().dispose());
        plantScarModels.clear();
        plantTriangles.clear();
        plantBoxes.clear();
    }

    /** At a commit: the picks' triangles go (routed from the board before); a scar model stays while its hex holds a plant. */
    private void retainScarModels() {
        plantTriangles.clear();
        plantBoxes.clear();
        plantScarModels.entrySet().removeIf(entry -> {
            var tile = coverScene == null ? null : coverScene.tile(entry.getKey());
            if (tile != null && tile.features().stream().anyMatch(BoardIndustrial::supports)) { return false; }
            entry.getValue().model().dispose();
            return true;
        });
    }

    /** A scarred plant's near model: the one made for its layout, or a new one when it is laid out anew (#plantScarModels). */
    private Model plantScarModel(Prop prop) {
        BoardIndustrial.Layout layout = inScope(() -> routedOr(coverScene, prop.coords, prop.plantLayout));
        ScarModel kept = plantScarModels.get(prop.coords);
        if (kept == null || !kept.layout().equals(layout)) {
            if (kept != null) { kept.model().dispose(); }
            kept = new ScarModel(layout, assets.industrialPipes(inScope(() -> GpuAssets.pipework(new GpuAssets.PlantLevel(layout, 0)))));
            plantScarModels.put(prop.coords, kept);
        }
        return kept.model();
    }

    /** Only nearby installed receivers are read; stamps never scan or rebuild the board's terrain. */
    private List<GpuSurfaceScars.Source> scarSources(Vector3 point, float radius) {
        List<GpuSurfaceScars.Source> result = new ArrayList<>();
        int cx = (int) Math.floor(point.x / (BoardGeometry.width() * .75f));
        int cy = (int) Math.floor(-point.y / BoardGeometry.height());
        int reach = 1 + (int) Math.ceil(radius / Math.min(BoardGeometry.width() * .75f, BoardGeometry.height()));
        for (int x = Math.max(0, cx - reach); x <= Math.min(coverScene.width() - 1, cx + reach); x++) {
            for (int y = Math.max(0, cy - reach); y <= Math.min(coverScene.height() - 1, cy + reach); y++) {
                var coords = new Coords(x, y);
                var tile = chunks.get(x / CHUNK_SIZE * chunkRows + y / CHUNK_SIZE).tileMeshes.get(coords);
                if (tile == null || tile.bounds.max.x < point.x - radius || tile.bounds.min.x > point.x + radius
                      || tile.bounds.max.y < point.y - radius || tile.bounds.min.y > point.y + radius
                      || tile.bounds.max.z < point.z - radius || tile.bounds.min.z > point.z + radius) { continue; }
                result.addAll(scarSources(new GpuSurfaceScars.Receiver(coords, -1, -1, -1)));
                for (int index = 0; index < tile.props.size(); index++) {
                    Prop prop = tile.props.get(index);
                    if (prop.tree() || prop.scatter || prop.bounds().max.x < point.x - radius || prop.bounds().min.x > point.x + radius
                          || prop.bounds().max.y < point.y - radius || prop.bounds().min.y > point.y + radius
                          || prop.bounds().max.z < point.z - radius || prop.bounds().min.z > point.z + radius) { continue; }
                    result.addAll(scarSources(new GpuSurfaceScars.Receiver(coords, -1, index, -1)));
                }
            }
        }
        return result;
    }

    private List<GpuSurfaceScars.Source> scarSources(GpuSurfaceScars.Receiver receiver) {
        List<GpuSurfaceScars.Source> result = new ArrayList<>();
        var coords = receiver.coords();
        if (coverScene == null || coverScene.tile(coords) == null) { return result; }
        var tile = chunks.get(coords.getX() / CHUNK_SIZE * chunkRows + coords.getY() / CHUNK_SIZE).tileMeshes.get(coords);
        if (tile == null) { return result; }
        if (receiver.prop() < 0) {
            for (int index = 0; index < tile.ranges.size(); index++) {
                var range = tile.ranges.get(index);
                if (range.layer() != Layer.SOLID || !range.material().has(Sculpt.TYPE) || !drawsScars(range.material())) {
                    continue;
                }
                var view = new Renderable();
                view.material = range.material();
                view.meshPart.set("scar-receiver", range.mesh(), range.offset(), range.count(), GL20.GL_TRIANGLES);
                result.add(new GpuSurfaceScars.Source(new GpuSurfaceScars.Receiver(coords, index, -1, 0), view));
            }
        } else {
            if (receiver.prop() >= tile.props.size()) { return result; }
            Prop prop = tile.props.get(receiver.prop());
            if (prop.tree() || prop.scatter) { return result; }
            // A generated plant draws from its chunk's list: its scars take a near model of its own (#plantScarModel).
            var parts = GpuTerrainDepth.snapshot(List.of(prop.plantLayout == null ? prop.instance()
                  : new ModelInstance(plantScarModel(prop), prop.instance().transform)));
            for (int index = 0; index < parts.size; index++) {
                var source = scarSource(new GpuSurfaceScars.Receiver(coords, -1, receiver.prop(), index), parts.get(index));
                if (source != null) { result.add(source); }
            }
        }
        return result;
    }

    private static boolean scarReceiver(Renderable view) {
        var blend = view.material.get(BlendingAttribute.class, BlendingAttribute.Type);
        return drawsScars(view.material) && (blend == null || !blend.blended)
              && view.meshPart.primitiveType == GL20.GL_TRIANGLES && view.bones == null;
    }

    /**
     * Whether createShader draws a material with a program that draws its scar patches: the sculpt program or one from
     * model.frag (plain, instanced, liquid). A surface any other program draws receives no patch.
     */
    private static boolean drawsScars(Material material) {
        long mask = material.getMask();
        return (mask & (Foliage.TYPE | Pit.TYPE | GpuBackdrop.TYPE | GpuBiomeVegetation.Kind.TYPE | GpuGroundCover.Wind.TYPE)) == 0
              && ((mask & Sculpt.TYPE) != 0 || (mask & (Ground.TYPE | GpuWaterShader.TYPE | GpuMagmaShader.TYPE)) == 0);
    }

    private static GpuSurfaceScars.Source scarSource(GpuSurfaceScars.Receiver receiver, Renderable view) {
        return scarReceiver(view) ? new GpuSurfaceScars.Source(receiver, view) : null;
    }

    /** The ground under the last view drawn, as ground cover's blades read it. */
    GpuGroundMap groundMap() { return groundCover.map(); }

    /** Installed ground cover: a game's retained planting, or the editor's roots on the latest support. */
    /** The trees' crowns from far above, by species (GpuCanopy). */
    private final GpuCanopy canopy = new GpuCanopy();
    /** Whether the installed trees changed since the canopy's table was last written (#canopyTable). */
    private boolean canopyStale = true;
    /** The table (#canopyHexes) and, by chunk, the version it holds with its trees' count and summed diameters. */
    private float[] canopyValues = new float[0];
    private Chunk[] canopyChunks = new Chunk[0];
    private double[] canopyDiameters = new double[0];
    private int[] canopyTrees = new int[0];
    private List<BoardScene.Tile> canopyTiles;
    private boolean canopyPresent;
    /** The standing trees' mean diameter, in world units (#canopyHexes): the size the tint's fade goes by. */
    private float canopyDiameter;
    /** Whether the mean tree is under the size trees draw at (TreeLod's last threshold, with its hysteresis). */
    private boolean canopySmall;
    /**
     * The canopy's tint comes in as the mean tree nears the size below which trees draw nothing (TreeLod's last
     * threshold): from this many times that size, and whole at it, so a tree dissolves over ground already tinted.
     */
    private static final float CANOPY_START = 2;

    /**
     * Whether this board's sculpted ground compiles the canopy's tint (GpuEnvironmentLighting.canopy): a hex has woods
     * or jungle, or the editor may plant them. Asked every frame of a list that changes only with the scene. A board
     * that had woods keeps it, as it keeps crystals (#boardChanged): a blast or fire that clears its last woods links
     * nothing.
     */
    private boolean canopyStage(BoardScene scene) {
        if (editable) { return true; }
        if (!canopyPresent && canopyTiles != scene.tiles()) {
            canopyTiles = scene.tiles();
            for (BoardScene.Tile tile : canopyTiles) {
                if (tile.cover() != null && tile.cover().woods() > 0) {
                    canopyPresent = true;
                    break;
                }
            }
        }
        return canopyPresent;
    }

    /** The canopy's table after the trees changed, and its fade at this view's scale, for the frame's ground. */
    private void canopyTable(Camera camera) {
        if (!GpuEnvironmentLighting.required(environment).canopy) { return; }
        if (canopyStale) {
            lavaLighting.setCanopy(canopyHexes());
            canopyStale = false;
        }
        float gone = TreeLod.pixels("")[TreeLod.IMPOSTOR];
        float pixels = canopyDiameter * BoardCamera.pixelsPerUnit(camera);
        lavaLighting.setCanopyFade(1 - MathUtils.clamp((pixels - gone) / (gone * (CANOPY_START - 1)), 0, 1));
        // The trees' shadows go and come with them: a map kept across the zoom would leave them on the tinted ground.
        boolean small = pixels < gone * (canopySmall ? 1 + TreeLod.HYSTERESIS : 1 - TreeLod.HYSTERESIS);
        if (small != canopySmall) {
            canopySmall = small;
            refreshShadows();
        }
    }

    /**
     * The board's canopy by hex, four floats each in board order (x + y * width): the crowns' mean colour, linear, and
     * the share of the hex they cover (GpuCanopy.Hex#write); zeros where no tree stands. Scatter plants have no
     * impostor and are left out.
     */
    float[] canopyHexes() {
        if (coverScene == null) { return new float[0]; }
        int width = coverScene.width();
        if (canopyValues.length != width * coverScene.height() * 4 || canopyChunks.length != chunks.size()) {
            canopyValues = new float[width * coverScene.height() * 4];
            canopyChunks = new Chunk[chunks.size()];
            canopyDiameters = new double[chunks.size()];
            canopyTrees = new int[chunks.size()];
        }
        // A regular hexagon: three quarters of its bounding rectangle.
        float hexArea = BoardGeometry.width() * BoardGeometry.height() * .75f;
        double diameters = 0;
        int trees = 0;
        for (int index = 0; index < chunks.size(); index++) {
            Chunk chunk = chunks.get(index);
            // Only the chunks replaced since the table was last written are read again: a pan replaces a detail version
            // every frame or two, and each read every hex of the board (83-90 ms of a pan across Valencia).
            if (canopyChunks[index] != chunk) {
                canopyChunks[index] = chunk;
                canopyDiameters[index] = 0;
                canopyTrees[index] = 0;
                for (var entry : chunk.tileMeshes.entrySet()) {
                    var hex = new GpuCanopy.Hex();
                    for (Prop prop : entry.getValue().props) {
                        if (prop.treeAsset == null || prop.scatter || !prop.standing()) { continue; }
                        // The species' far level: its impostor's quad, whose atlas holds the frames (#foliage).
                        TextureAttribute diffuse = null;
                        for (Material material : assets.lodModel(prop.treeAsset, TreeLod.IMPOSTOR).materials) {
                            if (material.id.equals("impostor")) {
                                diffuse = (TextureAttribute) material.get(TextureAttribute.Diffuse);
                            }
                        }
                        if (diffuse == null) { continue; }
                        Texture atlas = (Texture) diffuse.textureDescription.texture;
                        hex.add(canopy.species(prop.treeAsset, atlas), prop.treeDiameter);
                        canopyDiameters[index] += prop.treeDiameter;
                        canopyTrees[index]++;
                    }
                    int at = (entry.getKey().getX() + entry.getKey().getY() * width) * 4;
                    Arrays.fill(canopyValues, at, at + 4, 0);
                    hex.write(hexArea, canopyValues, at);
                }
            }
            diameters += canopyDiameters[index];
            trees += canopyTrees[index];
        }
        canopyDiameter = trees == 0 ? 0 : (float) (diameters / trees);
        return canopyValues;
    }

    BoardPlants planted(Coords coords) {
        if (coverScene == null || coverScene.tile(coords) == null) { return null; }
        return chunks.get(coords.getX() / CHUNK_SIZE * chunkRows + coords.getY() / CHUNK_SIZE).tileMeshes.get(coords).plants;
    }

    /** Borrow a specific chunk's support, including during construction or while restoring a cached detail level. */
    private BoardTacticalGeometry.Surface tacticalSurface(BoardScene scene, Chunk chunk, Coords coords, float bottom) {
        TileMesh tile = chunk.tileMeshes.get(coords);
        if (tile.support != null) { return tile.support; }
        // Only a hex its preparation gave no support is built here, once.
        if (chunk.columns) {
            BoardScene.Tile source = scene.tile(coords);
            BoardSurface infrastructure = GpuTilesetTerrain.infrastructure(scene, source)
                  ? BoardSurface.columns(scene, source, chunk.lod) : null;
            Map<Coords, BoardSurface> sources = infrastructure == null ? Map.of() : Map.of(coords, infrastructure);
            tile.support = GpuTilesetTerrain.column(scene, source, bottom, infrastructure, sources);
        } else {
            // These readers (picking, draping, placement) take no ground cover support, which would sculpt up to six
            // neighbours too.
            BoardSurface surface = new BoardSurface(scene, scene.tile(coords), chunk.lod);
            tile.support = BoardTacticalGeometry.Surface.of(surface, scene, bottom);
            tile.water = surface.tile.liquid().present() ? surface.waterGeometry() : null;
        }
        return tile.support;
    }

    /** Camera input borrows the installed mesh snapshot, including between receipt and installation of a new board. */
    void moveCamera(Vector3 eye, Vector3 movement, float radius) {
        if (coverScene != null) {
            installedSettings.run(() -> BoardCameraCollision.move(coverScene, this::tacticalSurface, eye, movement, radius));
        }
    }

    /**
     * Sculpted tops, cliffs and rock formations share a material per surface family; {@code ground} are the volcanic
     * tops, which keep their magma material. Shared vertices carry the canonical normal, occlusion and material masks
     * across mesh boundaries. {@code supports} are each blended face's final triangles, after water clipping and
     * material subdivision, as vertex triples (coatSupports).
     */
    record SculptPlan(List<BoardSurface.Face> walls, List<BoardSurface.Face> ground,
          List<BoardSurface.Face> formed, List<BoardSurface.Face> bed,
          Map<Vector3, Vector3> bedNormals,
          Map<GpuSurfaceBlend.Palette, List<GpuSurfaceBlend.Triangle>> blended,
          Map<BoardSurface.Face, List<MeshPartBuilder.VertexInfo>> supports) { }

    static SculptPlan prepareSculpt(BoardScene scene, BoardScene.Tile tile, BoardSurface surface, float floor,
          TerrainLod lod, Map<Coords, BoardSurface> surfaces) {
        List<BoardSurface.Face> walls = surface.walls(scene, floor);
        boolean liquid = tile.liquid().present();
        List<BoardSurface.Face> ground = new ArrayList<>();
        List<BoardSurface.Face> formed = new ArrayList<>(walls);
        List<BoardSurface.Face> bed = new ArrayList<>();
        for (BoardSurface.Face face : surface.faces) {
            // A water hex's banks are sculpted ground whatever its artwork; its ice keeps the artwork.
            if (face.scatter()) { continue; }
            // Rough cover and dug ground are drawn by their models.
            if (face.finish() == BoardSurface.Finish.ROUGH || face.finish() == BoardSurface.Finish.DUG) { continue; }
            if (face.finish() == BoardSurface.Finish.ICE) { continue; }
            boolean volcanic = face.finish() == BoardSurface.Finish.TOP && tile.liquid().volcanic() && !liquid;
            (face.finish() == BoardSurface.Finish.BED ? bed : volcanic ? ground : formed).add(face);
        }
        // Keep canonical lighting across LoDs and material splits, including exposed bars at bank junctions.
        Map<Vector3, Vector3> bedNormals = wallNormals(bed);
        bed = surface.renderBed(bed);
        Map<GpuSurfaceBlend.Palette, List<GpuSurfaceBlend.Triangle>> groups = new LinkedHashMap<>();
        Map<BoardSurface.Face, List<MeshPartBuilder.VertexInfo>> supports = new HashMap<>();
        float spacing = GpuSurfaceBlend.spacing(lod);
        var sampler = new BoardSurfaceBlend.Sampler(scene, tile);
        // Open-water banks belong to their adjacent land. Process them with the shared water field below,
        // before a water hex's authored mixture can consume these faces and repaint the shore with its nominal theme.
        if (openWater(tile) == null && BoardSurfaceBlend.cliffBoundary(scene, tile)) {
            if (tile.liquid().volcanic()) {
                formed.addAll(ground);
                ground.clear();
            }
            List<BoardSurface.Face> blended = new ArrayList<>();
            formed.removeIf(face -> {
                var a = surface.relief.shade(face.a());
                var b = surface.relief.shade(face.b());
                var c = surface.relief.shade(face.c());
                boolean cover = a != null && b != null && c != null
                      && (a.kind() == BoardRelief.Kind.GROUND || a.kind().cliff()
                            || a.kind() == BoardRelief.Kind.SUBMERGED_CLIFF)
                      && a.kind() == b.kind() && a.kind() == c.kind();
                if (cover) { blended.add(face); }
                return cover;
            });
            var waters = GpuWaterCover.coveringWaters(scene, surface, surfaces);
            for (var face : blended) {
                boolean cliff = surface.relief.shade(face.a()).kind() != BoardRelief.Kind.GROUND;
                blendFace(groups, supports, face, pieces -> GpuWaterCover.coveredPolygons(surface, face, waters,
                      polygon -> GpuSurfaceBlend.appendPolygon(pieces, BoardSurfaceBlend.family(tile), polygon,
                            p -> cliff ? sampler.sampleCliff(p.x, p.y, p.z) : sampler.sample(p.x, p.y, p.z), spacing)));
            }
        }
        if (openWater(tile) != null) {
            // Every natural bank and bed triangle queries one shared field. Processing only the sectors facing
            // mixed land leaves radial wedges with the water hex's material, including at water-to-water edges.
            List<BoardSurface.Face> blended = new ArrayList<>();
            formed.removeIf(face -> {
                var land = face.landEdge() < 0 ? null
                      : scene.tile(tile.coords().translated(BoardGeometry.edgeDirection(face.landEdge())));
                if (land != null && !land.liquid().present() && !BoardSurfaceBlend.natural(land)) { return false; }
                var a = surface.relief.shade(face.a());
                var b = surface.relief.shade(face.b());
                var c = surface.relief.shade(face.c());
                boolean cover = a != null && b != null && c != null
                      && (a.kind() == BoardRelief.Kind.GROUND || a.kind() == BoardRelief.Kind.SUBMERGED_CLIFF)
                      && b.kind() == a.kind() && c.kind() == a.kind();
                if (cover) { blended.add(face); }
                return cover;
            });
            var waters = GpuWaterCover.coveringWaters(scene, surface, surfaces);
            for (var face : blended) {
                blendFace(groups, supports, face, pieces -> GpuWaterCover.coveredPolygons(surface, face,
                      waters, polygon -> GpuSurfaceBlend.appendPolygon(pieces, surface.family(face), polygon,
                            p -> sampler.sample(p.x, p.y, p.z), spacing)));
            }
            float shore = surface.bedUnderLevelWater() ? GpuWaterShader.palette(tile.liquid()) : Float.NaN;
            Function<Vector3, MeshPartBuilder.VertexInfo> vertices = p -> bedVertex(p, surface, bedNormals, shore);
            for (var face : bed) {
                Consumer<List<MeshPartBuilder.VertexInfo>> blend = polygon -> {
                    if (tile.waterDepth() == 0) {
                        // An exposed bar still belongs to this shallow pool. Keep its water reference across the
                        // clipping boundary so sediment fades into dry cover instead of stopping at a triangle edge.
                        for (var vertex : polygon) {
                            if (vertex.color.a < .25f) { continue; }
                            var p = vertex.position;
                            vertex.setCol(waterColor(vertex.color.r, surface.waterHeight(p.x, p.y),
                                  shoreTint(GpuWaterShader.palette(tile.liquid()), (vertex.color.a - .3f) / .1f)));
                            vertex.uv.set(vertex.uv.y, shoreRim(vertex.uv.x, tile));
                        }
                    }
                    GpuSurfaceBlend.appendPolygon(groups, surface.family(face), polygon,
                          p -> sampler.sample(p.x, p.y, p.z), spacing);
                };
                // The entire bed shares one water plane. Its surface's internal diagonals add no information
                // here; clipping against them would turn a six-triangle floor into hundreds of slivers. So does a
                // shallow pool's face that only level water at its own height reaches: wet or dry, the stamp
                // above gives its ground that one height.
                var corners = List.of(vertices.apply(face.a()), vertices.apply(face.b()), vertices.apply(face.c()));
                if (!Float.isNaN(shore) || tile.waterDepth() == 0
                      && corners.stream().allMatch(v -> v.color.b < .125f && v.color.a >= .25f)
                      && waters.oneLevel(face, corners, surface)) {
                    blend.accept(corners);
                } else { GpuWaterCover.coveredPolygons(face, waters, Integer.MAX_VALUE, vertices, blend); }
            }
            bed.clear();
        }
        return new SculptPlan(walls, ground, formed, bed, bedNormals, groups, supports);
    }

    /** Appends one face's blended triangles to {@code groups}, keeping their vertices as its {@code supports} too. */
    private static void blendFace(Map<GpuSurfaceBlend.Palette, List<GpuSurfaceBlend.Triangle>> groups,
          Map<BoardSurface.Face, List<MeshPartBuilder.VertexInfo>> supports, BoardSurface.Face face,
          Consumer<Map<GpuSurfaceBlend.Palette, List<GpuSurfaceBlend.Triangle>>> append) {
        Map<GpuSurfaceBlend.Palette, List<GpuSurfaceBlend.Triangle>> pieces = new LinkedHashMap<>();
        append.accept(pieces);
        List<MeshPartBuilder.VertexInfo> triangles = new ArrayList<>();
        pieces.forEach((palette, part) -> {
            groups.computeIfAbsent(palette, key -> new ArrayList<>()).addAll(part);
            for (var t : part) { triangles.addAll(List.of(t.a().vertex(), t.b().vertex(), t.c().vertex())); }
        });
        supports.put(face, triangles);
    }

    /**
     * The ground's final triangles over a face, as vertex triples, where they are not the face itself: material
     * subdivision's and water clipping's (sculptedFaces) pieces; null where the ground draws the face whole. A curving
     * road coat follows them (GpuRoads.write), as a split edge's new point can curve where the whole edge would not.
     */
    static Function<BoardSurface.Face, List<MeshPartBuilder.VertexInfo>> coatSupports(SculptPlan plan,
          BoardSurface surface, BoardScene scene, Map<Coords, BoardSurface> surfaces) {
        Set<BoardSurface.Face> formed = new HashSet<>(plan.formed());
        Map<BoardSurface, GpuWaterCover> coverage = new IdentityHashMap<>();
        return face -> {
            var blended = plan.supports().get(face);
            if (blended != null || !formed.contains(face)) { return blended; }
            BoardSurface water = GpuWaterCover.clippingWater(surface, face, scene, surfaces);
            if (water == null) { return null; }
            List<MeshPartBuilder.VertexInfo> pieces = new ArrayList<>();
            GpuWaterCover waters = coverage.computeIfAbsent(water,
                  own -> GpuWaterCover.coveringWaters(scene, own, surfaces));
            GpuWaterCover.coveredPolygons(surface, face, waters, polygon -> GpuWaterCover.fan(polygon, pieces::addAll));
            return pieces;
        };
    }

    /**
     * The shadow map's programs: a height-field mesh's carries the morph (TerrainField#vertex, its block bound before
     * each draw), as the colour programs and their depth twins do, so it casts the shape it shows; every other mesh's
     * comes from {@code others}. With the field off: {@code others} itself.
     */
    private com.badlogic.gdx.graphics.g3d.utils.ShaderProvider fieldDepth(
          com.badlogic.gdx.graphics.g3d.utils.DepthShaderProvider others) {
        if (!TerrainField.ON) { return others; }
        DepthShader.Config config = others.config;
        return new com.badlogic.gdx.graphics.g3d.utils.BaseShaderProvider() {
            @Override
            public com.badlogic.gdx.graphics.g3d.Shader getShader(Renderable renderable) {
                return TerrainField.isField(renderable.material) ? super.getShader(renderable) : others.getShader(renderable);
            }

            @Override
            protected com.badlogic.gdx.graphics.g3d.Shader createShader(Renderable renderable) {
                String vertex = config.vertexShader != null ? config.vertexShader : GpuShaderSource.read("depth.vert");
                String fragment = config.fragmentShader != null ? config.fragmentShader : GpuShaderSource.read("depth.frag");
                DepthShader result = new DepthShader(renderable, config, GpuGlsl.compile("GPU shadow depth (height field)",
                      DepthShader.createPrefix(renderable, config) + TerrainField.PREFIX + "#define fieldDepthOnly\n",
                      TerrainField.vertex(vertex), fragment)) {
                    private final boolean morph = TerrainField.bindBlock(program.getHandle());

                    // GpuShaderProvider reuses a program for any draw it accepts: this one only the field's.
                    @Override
                    public boolean canRender(Renderable part) {
                        return TerrainField.isField(part.material) && super.canRender(part);
                    }

                    @Override
                    public void render(Renderable part, com.badlogic.gdx.graphics.g3d.Attributes attributes) {
                        if (morph) { fieldMorphs.bind(part.material); }
                        super.render(part, attributes);
                    }
                };
                GpuShadowLight.register(result);
                registerTables(result);
                return result;
            }

            @Override
            public void dispose() {
                super.dispose();
                others.dispose();
            }
        };
    }

    /** A field program's vertex stage carries the morph (TerrainField#vertex); every other program's is unchanged. */
    private static String fieldVertex(Material material, String vertex) {
        return TerrainField.isField(material) ? TerrainField.vertex(vertex) : vertex;
    }

    /**
     * How far a field chunk's shape (its detail + 1 - its morph weight) may move from the one the shadow map drew before
     * the map draws the chunk again: 0.05 of a detail step leaves no stale line along bank rims (work/terrain-cliffs
     * shadow.md; 0.14 shows one).
     */
    private static final float SHADOW_SHAPE = .05f;

    /**
     * Each chunk's morph weight this frame, by its detail and its hexes' size on screen as TerrainLod#select reads it
     * (over the detail scale): 0 where select refines to the detail (1.1 thresholds: a full-detail chunk taken at 70 px
     * a hex draws as medium detail does, and keeps doing so until it coarsens at .9), 1 from 1.6 thresholds or from
     * where the detail is first drawn (.9 of the finer one's threshold), whichever is lower, so no install changes the
     * shape. DISTANT chunks have no coarser parent. With a perspective camera this is the chunk's nearest point's
     * (per-vertex weights are owed). A chunk whose shape moved past SHADOW_SHAPE since the shadow map drew it is drawn
     * again there.
     */
    private void fieldWeights(Camera camera) {
        int rows = coverScene == null ? 0 : (coverScene.height() + CHUNK_SIZE - 1) / CHUNK_SIZE;
        for (int i = 0; rows > 0 && i < chunks.size(); i++) {
            Chunk chunk = chunks.get(i);
            if (chunk == null || chunk.lod == null) { continue; }
            int level = chunk.lod.ordinal();
            float weight = 1;
            if (level < 3) {
                float threshold = TerrainLod.tuning().threshold(level);
                float pixels = TerrainLod.detailPixels(hexPixels(camera, chunk.bounds), switches.get(BoardSwitch.DETAIL_SCALE));
                float start = level == 0 ? 1.6f * threshold
                      : Math.min(1.6f * threshold, .9f * TerrainLod.tuning().threshold(level - 1));
                weight = Math.clamp((pixels - 1.1f * threshold) / (start - 1.1f * threshold), 0, 1);
            }
            chunk.fieldWeight = weight;
            // COARSE with a far ground draws it where the camera asks for the far level (select's hysteresis about the
            // set it draws). At that size COARSE's own weight is 0: its overlays and water edges lie on HEXFAN's shape.
            boolean far = level == 2 && chunk.ground.farTerrain != null && TerrainLod.select(hexPixels(camera, chunk.bounds),
                  chunk.far ? TerrainLod.DISTANT : TerrainLod.COARSE, switches.get(BoardSwitch.DETAIL_SCALE)) == TerrainLod.DISTANT;
            if (far != chunk.far) {
                chunk.far = far;
                chunk.ground.terrainRenderables = far ? chunk.ground.farTerrain : chunk.ground.nearTerrain;
                chunk.ground.terrainParts = null;
                chunk.ground.depthTerrain = far ? chunk.ground.farDepth : chunk.ground.nearDepth;
            }
            // The map casts the ground the view draws (GpuTerrainShadows#invalidate(BoundingBox)).
            if (Math.abs(level + 1 - weight - chunk.shadowShape) > SHADOW_SHAPE) { refreshShadows(chunk.bounds); }
            fieldMorphs.weight(TerrainField.key(i / rows * CHUNK_SIZE, i % rows * CHUNK_SIZE), level, weight);
        }
        fieldMorphs.upload();
    }

    /** A height-field hex's ground (TerrainField): its ChunkMesh groups into the solid layer as finished arrays. */
    private void fieldGround(GpuTerrainLayer solid, Chunk chunk, BoardScene scene, BoardScene.Tile tile, ChunkMesh.Hex mesh,
          BoardSurface surface, Map<Coords, BoardSurface> surfaces) {
        // A water hex's ground is its bed's family (FieldShore), as today's bed is; molten rock's is its bank's. A hex
        // with cover weights draws in its draw's blend material: an entry a slot of today's blend palette. Another
        // draws its cover's (crust and bank included, which today's sculpted tops draw too, where the surface would say
        // rock).
        fieldGroundMesh(solid, scene, tile, mesh, surface);
        float[] b = mesh.bounds();
        chunk.bounds.ext(b[0], b[1], b[2]).ext(b[3], b[4], b[5]);
        // Its rocks, boulders and field stones, which today's passes placed on its faces, drawn as today's.
        List<BoardSurface.Face> features = new ArrayList<>(surface.faces.stream().filter(face -> !face.scatter()
              && (face.finish() == BoardSurface.Finish.OUTCROP || face.finish() == BoardSurface.Finish.DRESSING)).toList());
        // A plate's quay extensions, as today's builder makes them (BoardSurface#quay): the lattice stops at its outline.
        if (FieldPlates.takes(scene, tile)) { features.addAll(surface.quay()); }
        for (var group : byFamily(surface, features).entrySet()) {
            solid.addTriangles(sculptMaterial(group.getKey()),
                  triangles -> sculptedFaces(triangles, surface, group.getValue(), Float.NaN, scene, surfaces));
        }
        for (var face : features) { chunk.bounds.ext(face.a()).ext(face.b()).ext(face.c()); }
    }

    /** A field hex's ground arrays in their materials (fieldGround), into {@code layer}: COARSE's or the far one. */
    private void fieldGroundMesh(GpuTerrainLayer layer, BoardScene scene, BoardScene.Tile tile, ChunkMesh.Hex mesh,
          BoardSurface surface) {
        Material material = TerrainField.material(mesh.palette() != null ? blendMaterial(fieldPalette(mesh.palette()))
                    : tile.liquid().present() && !tile.liquid().molten()
                          ? sculptMaterial(FieldShore.ground(scene, tile, surface.relief.family()))
                    : sculptMaterial(BoardSurfaceBlend.family(tile)),
              TerrainField.key(tile.coords().getX(), tile.coords().getY()));
        // Land ice is a coat over its ground, and dry land beside it draws their shared border, as today's sculpted
        // ground does (GpuIceShader#ground).
        if (!tile.liquid().present()) { material = GpuIceShader.ground(material, scene, tile); }
        Material level = dividesTops(material) ? GpuFamilyPrograms.flat(material) : material;
        layer.addArrays(material, mesh.direct(), mesh.directIndices(), mesh.floats());
        layer.addArrays(level, mesh.levelTops(), mesh.levelTopIndices(), mesh.floats());
    }

    /** Today's blend palette of a field draw's entries (FieldCover): entry i in slot i, a foot share as its cover. */
    private static GpuSurfaceBlend.Palette fieldPalette(int[] entries) {
        int[] families = new int[4];
        for (int i = 0; i < 4; i++) { families[i] = entries[i < entries.length ? i : 0] % FieldCover.FOOT; }
        return new GpuSurfaceBlend.Palette(families[0], families[1], families[2], families[3]);
    }

    private void sculpt(GpuTerrainLayer solid, GpuTerrainLayer overlay, Chunk chunk, BoardScene scene,
          BoardScene.Tile tile, BoardSurface surface, Map<Coords, BoardSurface> surfaces, SculptPlan plan,
          Material magma, float[] beach) {
        List<BoardSurface.Face> walls = plan.walls(), ground = plan.ground(), formed = plan.formed();
        List<BoardSurface.Face> bed = plan.bed();
        // A water hex's ground carries its water's palette, so the shader wets it and tints it below the waterline.
        float shore = tile.liquid().present() ? GpuWaterShader.palette(tile.liquid()) : Float.NaN;
        // Built for tessellation, a full-detail chunk's triangles that curve take a material of their own
        // (sculptedTriangles).
        boolean split = chunk.tessellated && chunk.lod == TerrainLod.FULL && GpuTessellation.available();
        blended(solid, plan.blended(), scene, tile, chunk.ground.lavaField, split, surface, beach);
        for (var group : byFamily(surface, formed).entrySet()) {
            Material formedMaterial = magma != null ? magma : shoreSand(sculptMaterial(group.getKey()), beach);
            // A frozen lake's banks below frozen land carry that land's ice, so one sheet spans the shore.
            boolean frozenLake = tile.frozen() && tile.liquid().present();
            List<BoardSurface.Face> iced = group.getValue().stream()
                  .filter(face -> frozenLake && frozenLand(scene, tile, face)).toList();
            List<BoardSurface.Face> plain = iced.isEmpty() ? group.getValue()
                  : group.getValue().stream().filter(face -> !frozenLand(scene, tile, face)).toList();
            boolean curves = split && magma == null;
            sculptedTriangles(solid, tile.liquid().present() ? formedMaterial
                  : GpuIceShader.ground(formedMaterial, scene, tile), curves, surface, plain, shore, scene, surfaces);
            if (!iced.isEmpty()) {
                sculptedTriangles(solid, GpuIceShader.land(formedMaterial), curves, surface, iced, shore, scene,
                      surfaces);
            }
        }
        for (var group : byFamily(surface, bed).entrySet()) {
            solid.addTriangles(shoreSand(sculptMaterial(group.getKey()), beach),
                  mesh -> bedFaces(mesh, surface, group.getValue(), shore, plan.bedNormals()));
        }
        if (!ground.isEmpty()) {
            // Volcanic tops keep their magma material on the sculpted outline; without its maps, the family's.
            if (magma != null) {
                solid.addTriangles(magma, mesh -> sculptedFaces(mesh, surface, ground, shore, scene, surfaces));
            } else {
                for (var group : byFamily(surface, ground).entrySet()) {
                    sculptedTriangles(solid, sculptMaterial(group.getKey()), split, surface, group.getValue(), shore,
                          scene, surfaces);
                }
            }
        }
        for (BoardSurface.Face face : surface.faces) { chunk.bounds.ext(face.a()).ext(face.b()).ext(face.c()); }
        for (BoardSurface.Face face : walls) { chunk.bounds.ext(face.a()).ext(face.b()).ext(face.c()); }
    }

    /**
     * Sculpted faces in {@code material}; with {@code split}, those that curve in a copy of their own
     * (GpuTessellation#curved), so only they pass through the tessellation stages, and flat ground draws as without.
     */
    private void sculptedTriangles(GpuTerrainLayer solid, Material material, boolean split,
          BoardSurface surface, List<BoardSurface.Face> faces, float shore, BoardScene scene,
          Map<Coords, BoardSurface> surfaces) {
        List<BoardSurface.Face> curved = new ArrayList<>(), plain = split ? new ArrayList<>() : faces;
        if (split) {
            for (var face : faces) {
                boolean curves = GpuTessellation.curves(face.a(), shadeNormal(surface, face.a()), face.b(),
                      shadeNormal(surface, face.b()), face.c(), shadeNormal(surface, face.c()));
                (curves ? curved : plain).add(face);
            }
        }
        sculptedGroups(solid, material, surface, plain, shore, scene, surfaces);
        if (!curved.isEmpty()) {
            solid.addTriangles(GpuTessellation.curvedCopy(material),
                  mesh -> sculptedFaces(mesh, surface, curved, shore, scene, surfaces));
        }
    }

    /** The normal {@link #sculptVertex} gives a point. */
    private static Vector3 shadeNormal(BoardSurface surface, Vector3 point) {
        BoardRelief.Shade shade = surface.relief.shade(point);
        return shade == null ? Vector3.Z : shade.normal();
    }

    /**
     * Use the ordinary terrain materials and chunk batches; the shell has no per-bridge GPU resource. A muddy deck's
     * ({@code mud}) top carries {@link #DECK_MUD_KIND}; mud drains over its rim and down the adjacent rock shell. An
     * overhang's sides ({@code beds}) are shaded as the cliffs' beds.
     */
    private void naturalBridge(GpuTerrainLayer solid, BoardBridge.Shape shape, boolean mud, boolean artTop,
          boolean beds) {
        float metre = BoardRelief.metres(1);
        var mudDepth = mud ? naturalMudDepth(shape) : Map.<Vector3, Float>of();
        var normals = wallNormals(shape.facets().stream().map(face ->
              new BoardSurface.Face(face.a(), face.b(), face.c(), BoardSurface.Finish.WALL, -1)).toList());
        int family = shape.surface().ordinal();
        solid.addTriangles(sculptMaterial(shape.surface()), meshes -> {
            for (var face : shape.facets()) {
                if (artTop && face.part() == BoardBridge.Part.TOP) { continue; }
                var points = new MeshPartBuilder.VertexInfo[3];
                int i = 0;
                for (var p : List.of(face.a(), face.b(), face.c())) {
                    boolean top = face.part() == BoardBridge.Part.TOP;
                    boolean soffit = face.part() == BoardBridge.Part.SOFFIT;
                    boolean draining = mud && (face.part() == BoardBridge.Part.RIM || face.part() == BoardBridge.Part.SIDE);
                    float above = (p.z - shape.bounds().min.z) / metre;
                    float below = Math.max(0, shape.level() * BoardGeometry.level() - p.z) / metre;
                    // This shell otherwise has occlusion 1. Its spare byte carries local drop (0..8 m), leaving
                    // the cliff's existing foot/rim UVs intact; marker 140 restores occlusion in the shader.
                    var data = new Color(draining ? Math.min(1, mudDepth.get(p) / 8) : soffit ? .78f : 1,
                          top || soffit ? (shape.level() + 64) / 255f : 1,
                          top ? mud ? DECK_MUD_KIND : 0 : soffit ? 1
                                : draining ? DECK_MUD_RIM_KIND : .5f,
                          // An overhang's sides take the hardness of the cliffs' bed at each height.
                          top ? .6f : beds && !soffit ? BoardRelief.bed(p, family) : .55f);
                    points[i++] = vertex(p, normals.get(p), top ? Math.max(.02f, 2.5f - below * 6) : above,
                          top ? 99 : below, data);
                }
                meshes.get().triangle(points[0], points[1], points[2]);
            }
        });
    }

    /** Drop below the nearest walking-surface edge, shared by the rim and sides even on a descending span. */
    static Map<Vector3, Float> naturalMudDepth(BoardBridge.Shape shape) {
        Set<Vector3> top = new HashSet<>(), shell = new HashSet<>();
        shape.facets().stream().filter(face -> face.part() == BoardBridge.Part.TOP)
              .forEach(face -> { top.add(face.a()); top.add(face.b()); top.add(face.c()); });
        var edges = new ArrayList<Vector3[]>();
        for (var face : shape.facets()) {
            if (face.part() != BoardBridge.Part.RIM && face.part() != BoardBridge.Part.SIDE) { continue; }
            Vector3[] points = { face.a(), face.b(), face.c() };
            for (int i = 0; i < 3; i++) {
                var a = points[i]; var b = points[(i + 1) % 3];
                shell.add(a);
                if (top.contains(a) && top.contains(b)) { edges.add(new Vector3[] { a, b }); }
            }
        }
        var result = new HashMap<Vector3, Float>();
        for (var point : shell) {
            float nearest = Float.POSITIVE_INFINITY, height = point.z;
            for (var edge : edges) {
                var a = edge[0]; var b = edge[1];
                float dx = b.x - a.x, dy = b.y - a.y, length = dx * dx + dy * dy;
                float t = length == 0 ? 0 : Math.clamp(((point.x - a.x) * dx + (point.y - a.y) * dy) / length, 0, 1);
                float x = point.x - a.x - t * dx, y = point.y - a.y - t * dy;
                float distance = x * x + y * y;
                if (distance < nearest) { nearest = distance; height = a.z + (b.z - a.z) * t; }
            }
            result.put(point, Math.max(0, height - point.z) / BoardRelief.metres(1));
        }
        return result;
    }

    /**
     * Generate GPU batches from the same prepared bridge facets used for placement and picking. A deck road over every
     * exit paints the whole top, which then takes its material; any other top is bare concrete.
     */
    private void builtBridge(GpuTerrainLayer solid, BoardBridge.Shape shape, BoardBridge.Deck bridge,
          BoardScene scene, BoardScene.Tile tile) {
        Material concrete = material(assets.material("terrain/surfaces/concrete-ground"), false);
        if (BoardBridge.guideway(tile)) {
            // The route model draws the beam; these same bridge facets own its picking and its piers.
            var piers = BoardBridge.shape(shape.surface(), shape.level(),
                  shape.facets().stream().filter(f -> f.part() == BoardBridge.Part.PIER).toList());
            if (!piers.facets().isEmpty()) { bridgeFooting(solid, piers, concrete, concrete, null); }
            return;
        }
        Material deck = concrete;
        if (bridge.paved()) {
            String road = GpuRoads.material(tile, true, GpuRoads.texture(bridge.kind()));
            deck = roadMaterial(road, false);
            deck.set(GpuIceShader.road(deck, scene, tile));
            deck.set(new BridgeDeck(assets.roadCoverage("roads/" + road)));
        }
        Material steel = bridge.truss() ? new Material(ColorAttribute.createDiffuse(Color.WHITE), new GpuLinearColors()) : null;
        bridgeFooting(solid, shape, deck, concrete, steel);
    }

    /**
     * A built deck's terrain facets: its top in the road material, a truss's steel ({@code steel}, null for
     * the standard kit and piers) in its facets' recoloured colour, everything else in the structure's concrete.
     */
    private void bridgeFooting(GpuTerrainLayer solid, BoardBridge.Shape shape, Material deck, Material structure,
          Material steel) {
        float coverage = assets.coverage("terrain/surfaces/concrete-ground");
        for (var part : List.of(BoardBridge.Part.TOP, BoardBridge.Part.STRUCTURE, BoardBridge.Part.STEEL)) {
            if (part == BoardBridge.Part.STEEL && (steel == null || shape.facets().stream().noneMatch(f -> f.part() == part))) {
                continue;
            }
            Material material = part == BoardBridge.Part.TOP ? deck : part == BoardBridge.Part.STEEL ? steel : structure;
            if (part == BoardBridge.Part.STEEL) {
                // The generated facets already carry the span's linear steel colour.
                material = material.copy();
                material.set(ColorAttribute.createDiffuse(Color.WHITE), new GpuLinearColors());
            }
            solid.addTriangles(material, meshes -> {
                for (var face : shape.facets()) {
                    var drawn = face.part() == BoardBridge.Part.TOP || face.part() == BoardBridge.Part.STEEL && steel != null
                          ? face.part() : BoardBridge.Part.STRUCTURE;
                    if (drawn != part) { continue; }
                    bridgeFace(meshes.get(), face.a(), face.b(), face.c(), face.normal(),
                          face.colour() == null ? Color.WHITE : face.colour(), coverage);
                }
            });
        }
    }

    /**
     * Decks, terminals and their supports share one world-space concrete texture scale, widened with the concrete
     * texture ({@code coverage}, GpuAssets.coverage).
     */
    private static void bridgeFace(MeshPartBuilder mesh, Vector3 a, Vector3 b, Vector3 c, Vector3 normal, Color colour,
          float coverage) {
        var points = new MeshPartBuilder.VertexInfo[3];
        int i = 0;
        float repeat = BoardGeometry.width() / 5 * coverage;
        for (var p : List.of(a, b, c)) {
            float u = Math.abs(normal.z) > .5f || Math.abs(normal.x) <= .5f ? p.x : p.y;
            float v = Math.abs(normal.z) > .5f ? -p.y : -p.z;
            points[i++] = vertex(p, normal, u / repeat, v / repeat, colour);
        }
        mesh.triangle(points[0], points[1], points[2]);
    }

    /** {@code lava} is the chunk's lava field: cooled banks, the lava's own and those of land beside it, glow at it. */
    private void blended(GpuTerrainLayer solid, Map<GpuSurfaceBlend.Palette, List<GpuSurfaceBlend.Triangle>> groups,
          BoardScene scene, BoardScene.Tile tile, GpuWaterShader.Field lava, float[] beach) {
        blended(solid, groups, scene, tile, lava, false, null, beach);
    }

    /**
     * With {@code split}, the triangles that curve (magma's aside) take a material of their own: sculptedTriangles.
     * {@code beach}: the hex's beach mark ({@link Ground#beach}), or null.
     */
    private void blended(GpuTerrainLayer solid, Map<GpuSurfaceBlend.Palette, List<GpuSurfaceBlend.Triangle>> groups,
          BoardScene scene, BoardScene.Tile tile, GpuWaterShader.Field lava, boolean split, BoardSurface surface,
          float[] beach) {
        for (var group : groups.entrySet()) {
            var palette = group.getKey();
            boolean boundary = palette.first() != palette.base() || palette.second() != palette.base() || palette.third() != palette.base();
            Material material = shoreSand(boundary ? blendMaterial(palette) : sculptMaterial(palette.base()), beach);
            GpuMagmaShader magma = material.get(GpuMagmaShader.class, GpuMagmaShader.TYPE);
            if (lava != null && magma != null) {
                material = new Material(material);
                material.set(magma.withField(lava));
            }
            if (tile != null && !tile.liquid().present()) { material = GpuIceShader.ground(material, scene, tile); }
            List<GpuSurfaceBlend.Triangle> curved = new ArrayList<>();
            List<GpuSurfaceBlend.Triangle> plain = split && magma == null ? new ArrayList<>() : group.getValue();
            if (split && magma == null) {
                for (var triangle : group.getValue()) {
                    var a = triangle.a().vertex();
                    var b = triangle.b().vertex();
                    var c = triangle.c().vertex();
                    boolean curves = GpuTessellation.curves(a.position, a.normal, b.position, b.normal, c.position,
                          c.normal);
                    (curves ? curved : plain).add(triangle);
                }
            }
            boolean divides = dividesTops(material);
            List<GpuSurfaceBlend.Triangle> flat = new ArrayList<>(), other = new ArrayList<>();
            for (var triangle : plain) {
                boolean level = divides && flatVertex(triangle.a().vertex()) && flatVertex(triangle.b().vertex())
                      && flatVertex(triangle.c().vertex());
                (level ? flat : other).add(triangle);
            }
            blendedTriangles(solid, material, palette, boundary, other, null);
            blendedTriangles(solid, GpuFamilyPrograms.flat(material), palette, boundary, flat, null);
            if (!curved.isEmpty()) {
                blendedTriangles(solid, GpuTessellation.curvedCopy(material), palette, boundary, curved, surface);
            }
        }
    }

    private static void blendedTriangles(GpuTerrainLayer solid, Material material, GpuSurfaceBlend.Palette palette,
          boolean boundary, List<GpuSurfaceBlend.Triangle> triangles, BoardSurface surface) {
        if (triangles.isEmpty()) { return; }
        solid.addTriangles(material, meshes -> {
            // Each distinct vertex once a mesh: a face's pieces share their points, and faces their corners.
            var shared = new GpuTessellation.Written();
            for (var triangle : triangles) {
                MeshPartBuilder mesh = meshes.get();
                var written = shared.in(mesh);
                if (boundary) { triangle.write(mesh, palette, surface, written); }
                else {
                    mesh.triangle(GpuTessellation.vertex(mesh, triangle.a().vertex(), surface, written),
                          GpuTessellation.vertex(mesh, triangle.b().vertex(), surface, written),
                          GpuTessellation.vertex(mesh, triangle.c().vertex(), surface, written));
                }
            }
        });
    }

    /** {@code supports}: the ground's final triangles where its coats curve with it (coatSupports), else null. */
    private void roads(GpuTerrainLayer overlay, List<RoadPatch> prepared, BoardSurface surface,
          GpuRoadMaskAtlas.Use masks, BoardScene scene, BoardScene.Tile tile,
          Function<BoardSurface.Face, List<MeshPartBuilder.VertexInfo>> supports) {
        // A hex without coats needs no road arrays: a board without any never builds them.
        if (prepared.isEmpty()) {
            overlay.route = false;
            return;
        }
        var roadMaps = assets.roadArray();
        for (var preparedPatch : prepared) {
            overlay.route = routeCoat(preparedPatch);
            var patch = preparedPatch.patch();
            var mask = new GpuRoads.Mask(masks.place(preparedPatch.mask().pixels()), preparedPatch.mask());
            String road = GpuRoads.material(preparedPatch.source(), preparedPatch.flat(), patch.texture());
            int maps = road != null ? GpuRoads.MATERIALS.indexOf(road)
                  : GpuRoads.MATERIALS.size() + SCULPT_LAYERS.indexOf(patch.texture());
            Material material;
            float coat = Color.WHITE.toFloatBits();
            if (roadMaps != null && maps >= (road != null ? 0 : GpuRoads.MATERIALS.size())) {
                // Every coat of the chunk shares this material; its own maps, finish and response are in its vertices.
                // The mask page stands in as the diffuse texture only to give the coat its texture coordinates.
                material = material(mask.textureDescription.texture, true);
                material.set(new Ground(.65f));
                material.set(new GpuRoads.Coats(roadMaps, terrainLayers()));
                coat = GpuRoads.coat(maps, patch, roadResponse(road));
            } else if (road != null) {
                material = roadMaterial(road, true);
            } else {
                var sculpt = assets.sculpt(patch.texture());
                material = material(sculpt.color(), true);
                material.set(TextureAttribute.createNormal(sculpt.normal()));
                material.set(new Ground(.65f));
            }
            material.set(GpuRoads.attribute(patch));
            material.set(mask);
            material = GpuIceShader.road(material, scene, tile);
            // A coat lies lifted over its ground. Past a crest steeper than the view its underside would show as a dark
            // line above the ground's edge: only the coat's top is ever seen.
            material.set(IntAttribute.createCullFace(GL20.GL_BACK));
            float vertexCoat = coat;
            // The coat's own material sets its repeat, as the catalogue gives it: a road's, or the sculpted material
            // it paints, which so meets its own ground at the same scale.
            float coverage = road != null ? assets.roadCoverage("roads/" + road) : assets.sculptCoverage(patch.texture());
            boolean curves = supports != null && !preparedPatch.flat() && !tile.liquid().volcanic();
            if (curves) { material = GpuTessellation.curvedCopy(material); }
            // On a height-field hex a coat moves with its ground (FieldDrape).
            if (surface.fieldDrape != null) {
                material = TerrainField.draped(material, TerrainField.key(tile.coords().getX(), tile.coords().getY()));
            }
            Material coatMaterial = material;
            overlay.addTriangles(coatMaterial, meshes -> GpuRoads.write(meshes, preparedPatch.triangles(), patch, mask, surface,
                  preparedPatch.source().coords(), preparedPatch.flat(), vertexCoat, coverage, curves, curves ? supports : null));
        }
        overlay.route = false;
    }

    private Material roadMaterial(String name, boolean blended) {
        var maps = assets.road(name);
        Material material = material(maps.color(), blended);
        if (maps.normal() != null) { material.set(TextureAttribute.createNormal(maps.normal())); }
        if (maps.surface() != null) { material.set(new GpuRoads.Maps(maps.surface(), GpuRoads.MATERIALS.indexOf(name))); }
        material.set(new Ground(roadResponse(name)));
        if (name.equals("dirt")) { material.set(new GpuRoads.Soil()); }
        return material;
    }

    private static Map<BoardScene.Surface, List<BoardSurface.Face>> byFamily(BoardSurface surface,
          List<BoardSurface.Face> faces) {
        Map<BoardScene.Surface, List<BoardSurface.Face>> groups = new EnumMap<>(BoardScene.Surface.class);
        for (BoardSurface.Face face : faces) {
            groups.computeIfAbsent(surface.family(face), key -> new ArrayList<>()).add(face);
        }
        return groups;
    }

    /** A water hex's bed, smoothly shaded over shared vertices; shore is its water's palette. */
    private static void bedFaces(Supplier<MeshPartBuilder> triangles, BoardSurface surface,
          List<BoardSurface.Face> bed, float shore, Map<Vector3, Vector3> normals) {
        Map<Vector3, Short> indices = new HashMap<>();
        MeshPartBuilder previous = null;
        Function<Vector3, Short> shared = null;
        for (BoardSurface.Face face : bed) {
            MeshPartBuilder mesh = triangles.get();
            if (mesh != previous) {
                indices.clear();
                shared = p -> indices.computeIfAbsent(p, key -> mesh.vertex(bedVertex(key, surface, normals, shore)));
                previous = mesh;
            }
            mesh.triangle(shared.apply(face.a()), shared.apply(face.b()), shared.apply(face.c()));
        }
    }

    private static MeshPartBuilder.VertexInfo bedVertex(Vector3 p, BoardSurface surface,
          Map<Vector3, Vector3> normals, float shore) {
        BoardRelief.Shade bank = surface.relief.shade(p);
        if (bank != null) { return sculptVertex(p, bank, shore, surface); }
        Color data = Float.isNaN(shore) ? new Color(1, (surface.tile.elevation() + 64) / 255f, 0, .3f)
              : waterColor(1, surface.waterHeight(p.x, p.y), shoreTint(shore, 0));
        return vertex(p, normals.get(p), 99, Float.isNaN(shore) ? 99 : shoreRim(99, surface.tile), data);
    }

    private Material sculptMaterial(BoardScene.Surface family) {
        // The diffuse slot only enables the default vertex shader's UV output; the sculpt maps are bound below.
        Material material = new Material("sculpt-" + family, TextureAttribute.createDiffuse(rainNoise),
              IntAttribute.createCullFace(GL20.GL_BACK));
        material.set(new Sculpt(family.ordinal()), new Ground(family == BoardScene.Surface.SNOW ? -1
              : groundResponse(family)));
        material.set(new SculptTiles(sculptTiles(family)),
              new SculptLayers(terrainLayers(), sculptLayers(family)));
        return material;
    }

    /** Metres per repeat of the family's ground, debris, wall and mantle maps. */
    private float[] sculptTiles(BoardScene.Surface family) {
        float[] tiles = new float[4];
        for (int role = 0; role < 4; role++) { tiles[role] = assets.sculptTile(SCULPT_MATERIALS[family.ordinal()][role]); }
        return tiles;
    }

    /** The colour/height layers of the family's ground, debris, wall and mantle maps in the sculpt array. */
    private static float[] sculptLayers(BoardScene.Surface family) {
        float[] layers = new float[4];
        for (int role = 0; role < 4; role++) { layers[role] = 2 * SCULPT_LAYERS.indexOf(SCULPT_MATERIALS[family.ordinal()][role]); }
        return layers;
    }

    /** A soil bank's two layers and their repeats, as u_bankMaterials takes them. */
    private float[] bankMaterials(String soil, String gravel) {
        return new float[] { 2f * SCULPT_LAYERS.indexOf(soil), assets.sculptTile(soil),
              2f * SCULPT_LAYERS.indexOf(gravel), assets.sculptTile(gravel) };
    }

    /**
     * Whether a hex holds still water: open clear water whose surface current (GpuWaterShader#surfaceCurrents, in hex
     * widths a second) is slower than .05, where the surface's own measure of running water (water-pool.glsl's flowing)
     * crosses one half. Where it is open water too ({@link #openWaters}), its shore is a beach, sand down to a shelf
     * under the water ({@link Ground#beach}); running water, a pond and a small lake keep the soil bank's earth and
     * gravel.
     */
    static boolean stillWater(BoardScene.Tile tile, Map<Coords, BoardFlow.Current> currents) {
        if (openWater(tile) == null || GpuWaterShader.palette(tile.liquid()) != GpuWaterShader.CLEAR) { return false; }
        BoardFlow.Current current = currents.getOrDefault(tile.coords(), BoardFlow.Current.STILL);
        // A river's tail passes through exactly .05 (surfaceCurrents' fade): that hex runs, whatever the rounding.
        return GpuWaterShader.speed(current) < .0499f;
    }

    /** The currents map whose open water is kept, and that water ({@link #openWater}). */
    private Map<Coords, BoardFlow.Current> openWaterCurrents;
    private Set<Coords> openWater = Set.of();

    /**
     * The scene's open water ({@link #openWaters}), kept beside its currents: one flood fill for each currents map.
     * The currents are derived again whenever the scene's water changes (prepareUpdate's changedFlow: a liquid, a
     * water hex's level or ice), and a chunk is built with the currents of its scene.
     */
    private synchronized Set<Coords> openWater(BoardScene scene, Map<Coords, BoardFlow.Current> currents) {
        if (currents != openWaterCurrents) {
            openWater = openWaters(scene);
            openWaterCurrents = currents;
        }
        return openWater;
    }

    /** Open clear water (neither frozen nor molten, the clear palette): what a beach and a body of open water are of. */
    static boolean clearWater(BoardScene.Tile tile) {
        return openWater(tile) != null && GpuWaterShader.palette(tile.liquid()) == GpuWaterShader.CLEAR;
    }

    /**
     * The hexes of open water: every connected body of clear water at one level that holds a hex three or more hex
     * steps from the nearest hex that is not its water (land, another liquid, ice, another level). Beyond the board
     * the water runs on. A sea or a large lake is open water; a river arm, a pond and a small lake are not.
     */
    static Set<Coords> openWaters(BoardScene scene) {
        // Steps to the nearest hex outside the body, breadth first from the hexes beside one.
        Map<Coords, Integer> steps = new HashMap<>();
        ArrayDeque<BoardScene.Tile> queue = new ArrayDeque<>();
        for (BoardScene.Tile tile : scene.tiles()) {
            if (!clearWater(tile)) { continue; }
            for (int direction = 0; direction < 6; direction++) {
                BoardScene.Tile next = scene.tile(tile.coords().translated(direction));
                if (next != null && !(clearWater(next) && next.elevation() == tile.elevation())) {
                    steps.put(tile.coords(), 1);
                    queue.add(tile);
                    break;
                }
            }
        }
        while (!queue.isEmpty()) {
            BoardScene.Tile tile = queue.poll();
            for (int direction = 0; direction < 6; direction++) {
                BoardScene.Tile next = scene.tile(tile.coords().translated(direction));
                if (next != null && clearWater(next) && next.elevation() == tile.elevation()
                      && steps.putIfAbsent(next.coords(), steps.get(tile.coords()) + 1) == null) { queue.add(next); }
            }
        }
        // A body with such a hex is open water, all of it; a hex no bank reaches lies in water that fills the board.
        Set<Coords> open = new HashSet<>();
        for (BoardScene.Tile tile : scene.tiles()) {
            if (clearWater(tile) && steps.getOrDefault(tile.coords(), 3) >= 3 && open.add(tile.coords())) {
                queue.add(tile);
            }
        }
        while (!queue.isEmpty()) {
            BoardScene.Tile tile = queue.poll();
            for (int direction = 0; direction < 6; direction++) {
                BoardScene.Tile next = scene.tile(tile.coords().translated(direction));
                if (next != null && clearWater(next) && next.elevation() == tile.elevation()
                      && open.add(next.coords())) { queue.add(next); }
            }
        }
        return open;
    }

    /** Whether a hex's water has a beach: still ({@link #stillWater}) open water ({@link #openWaters}). */
    private boolean beachHex(BoardScene scene, BoardScene.Tile tile, Map<Coords, BoardFlow.Current> currents) {
        return tile != null && stillWater(tile, currents) && openWater(scene, currents).contains(tile.coords());
    }

    /** The edges of a chunk's beach shoreline the ground's programs take (terrain-beach.glsl's BEACH_SHORE). */
    private static final int BEACH_SHORE = 48;

    /**
     * The beach shoreline for a chunk or single hex ({@link Ground#beach}):
     * Collect from the land side so a dry sand tile sees the far shore of its immediate neighbours
     * across a chunk boundary. A single hex and its first ring have at most 42 candidate edges.
     * Store midpoint XY in metres, water level and the sign of the edge slope. A slope code offset by
     * four only guides existing sand on a river or pond. It cannot deposit beach sand over the gravel.
     */
    private float[] beachShore(BoardScene scene, Map<Coords, BoardFlow.Current> currents, int firstX, int firstY,
          int size) {
        Set<Coords> banks = new java.util.LinkedHashSet<>();
        for (int x = firstX; x < Math.min(scene.width(), firstX + size); x++) {
            for (int y = firstY; y < Math.min(scene.height(), firstY + size); y++) {
                banks.addAll(new Coords(x, y).allAtDistanceOrLess(1));
            }
        }
        float metre = BoardRelief.metres(1);
        FloatArray edges = new FloatArray();
        for (Coords hex : banks) {
            BoardScene.Tile land = scene.tile(hex);
            if (!BoardSurfaceBlend.natural(land)
                  || (land.surface() != BoardScene.Surface.GRASS && land.surface() != BoardScene.Surface.DIRT
                  && land.surface() != BoardScene.Surface.TROPICAL && land.surface() != BoardScene.Surface.DESERT
                  && land.groundCover().sand() == 0)) { continue; }
            for (int edge = 0; edge < 6; edge++) {
                BoardScene.Tile water = scene.neighbor(land, BoardGeometry.edgeDirection(edge));
                if (water == null || !clearWater(water) || land.elevation() < water.elevation()
                      || land.elevation() > water.elevation() + 1) { continue; }
                boolean beach = beachHex(scene, water, currents);
                if (!beach && (land.groundCover().sand() == 0 || land.elevation() != water.elevation())) { continue; }
                Vector3 a = BoardGeometry.corner(hex, 0, edge), b = BoardGeometry.corner(hex, 0, edge + 1);
                edges.add((a.x + b.x) / (2 * metre), (a.y + b.y) / (2 * metre), water.elevation(),
                      Math.signum((b.x - a.x) * (b.y - a.y)) + (beach ? 0 : 4));
            }
        }
        return edges.toArray();
    }

    /** A ground material's beach shoreline ({@link Ground#beach}) for the ground map, or null. */
    static float[] beachShore(Material material) {
        Ground ground = material.get(Ground.class, Ground.TYPE);
        return ground == null ? null : ground.beach;
    }

    /** A hex's own ground material (never a shared one), with the beach's mark where {@code beach} is one. */
    private static Material shoreSand(Material material, float[] beach) {
        Ground ground = material.get(Ground.class, Ground.TYPE);
        if (beach != null && ground != null) { material.set(new Ground(ground.value, ground.cliffs, beach)); }
        return material;
    }

    private Material sculptMaterial(int family) {
        if (family < BoardSurfaceBlend.CRUST) { return sculptMaterial(BoardScene.Surface.values()[family]); }
        Material material = sculptMaterial(BoardScene.Surface.ROCK);
        Material volcanic = GpuMagmaShader.material(assets,
              family == BoardSurfaceBlend.BANK ? GpuMagmaShader.BANK : GpuMagmaShader.CRUST, null);
        for (Attribute attribute : volcanic) { material.set(attribute.copy()); }
        material.set(new Sculpt(family), new Ground(-1));
        return material;
    }

    private Material blendMaterial(GpuSurfaceBlend.Palette palette) {
        Material material = sculptMaterial(palette.base());
        var families = List.of(palette.base(), palette.first(), palette.second(), palette.third());
        float[] ids = new float[4], responses = new float[4];
        float[][] tiles = new float[4][], layers = new float[4][];
        for (int i = 0; i < families.size(); i++) {
            var family = families.get(i);
            ids[i] = family;
            var ordinary = family >= BoardSurfaceBlend.CRUST ? BoardScene.Surface.ROCK : BoardScene.Surface.values()[family];
            responses[i] = family >= BoardSurfaceBlend.CRUST ? -1 : groundResponse(ordinary);
            tiles[i] = sculptTiles(ordinary);
            layers[i] = sculptLayers(ordinary);
        }
        material.set(new GpuSurfaceBlend(terrainLayers(), ids, responses, tiles, layers));
        if (palette.volcanic() && !material.has(GpuMagmaShader.TYPE)) {
            Material volcanic = GpuMagmaShader.material(assets, GpuMagmaShader.CRUST, null);
            for (Attribute attribute : volcanic) { material.set(attribute.copy()); }
        }
        return material;
    }

    /** Faces in {@code material}, the level tops among them in a copy of their own. */
    private void sculptedGroups(GpuTerrainLayer solid, Material material, BoardSurface surface,
          List<BoardSurface.Face> faces, float shore, BoardScene scene, Map<Coords, BoardSurface> surfaces) {
        boolean divides = dividesTops(material);
        List<BoardSurface.Face> flat = new ArrayList<>(), other = new ArrayList<>();
        for (var face : faces) {
            boolean level = divides && flatShade(surface.relief.shade(face.a())) && flatShade(surface.relief.shade(face.b()))
                  && flatShade(surface.relief.shade(face.c()));
            (level ? flat : other).add(face);
        }
        if (!other.isEmpty()) {
            solid.addTriangles(material, mesh -> sculptedFaces(mesh, surface, other, shore, scene, surfaces));
        }
        if (!flat.isEmpty()) {
            solid.addTriangles(GpuFamilyPrograms.flat(material),
                  mesh -> sculptedFaces(mesh, surface, flat, shore, scene, surfaces));
        }
    }

    private boolean dividesTops(Material material) {
        return familyPrograms.splitTops() && GpuFamilyPrograms.divides(material, Sculpt.TYPE);
    }

    /** A vertex a level top may have, as sculptVertex writes it: ground kind, on a gentle slope. */
    private static boolean flatShade(BoardRelief.Shade shade) {
        return shade != null && (shade.kind() == BoardRelief.Kind.GROUND || shade.kind() == BoardRelief.Kind.SUBMERGED_CLIFF)
              && shade.normal().z >= GpuFamilyPrograms.FLAT_Z;
    }

    private static boolean flatVertex(MeshPartBuilder.VertexInfo vertex) {
        return vertex.color.b < .125f && vertex.normal.z >= GpuFamilyPrograms.FLAT_Z;
    }

    /** Sculpted faces over shared vertices; shore, unless NaN, is the palette of the water hex they belong to. */
    static void sculptedFaces(Supplier<MeshPartBuilder> triangles, BoardSurface surface, List<BoardSurface.Face> faces,
          float shore, BoardScene scene, Map<Coords, BoardSurface> surfaces) {
        Map<Vector3, Short> indices = new java.util.IdentityHashMap<>();
        MeshPartBuilder previous = null;
        Function<Vector3, Short> vertex = null;
        Map<BoardSurface, GpuWaterCover> coverage = new java.util.IdentityHashMap<>();
        // The pieces of the faces water cuts share their points, each written once a mesh.
        var pieces = new GpuTessellation.Written();
        for (BoardSurface.Face face : faces) {
            BoardSurface water = GpuWaterCover.clippingWater(surface, face, scene, surfaces);
            if (water != null) {
                GpuWaterCover waters = coverage.computeIfAbsent(water,
                      own -> GpuWaterCover.coveringWaters(scene, own, surfaces));
                GpuWaterCover.coveredFace(triangles, surface, face, waters, pieces);
                continue;
            }
            MeshPartBuilder mesh = triangles.get();
            if (mesh != previous) {
                // Cached indices belong to the old mesh, including when wet polygons caused the split.
                indices.clear();
                vertex = p -> indices.computeIfAbsent(p,
                      key -> GpuTessellation.vertex(mesh, sculptVertex(key, surface.relief.shade(key), shore, surface), surface));
                previous = mesh;
            }
            mesh.triangle(vertex.apply(face.a()), vertex.apply(face.b()), vertex.apply(face.c()));
        }
    }

    static MeshPartBuilder.VertexInfo sculptVertex(Vector3 p, BoardRelief.Shade shade, float shore, BoardSurface surface) {
        if (shade == null) {
            return vertex(p, Vector3.Z, 0, 0, new Color(1, 64 / 255f, 1, 1));
        }
        if (shade.kind() == BoardRelief.Kind.ROCK && openWater(surface.tile) != null && !Float.isNaN(shore)) {
            // Keep the rock projection and pack water optics in its spare kind range (blue bytes 224..254).
            // Alpha carries the water palette; the unused second UV retains pigment variation separately from AO.
            Color data = waterColor(shade.occlusion(),
                  surface.waterHeight(p.x, p.y), shoreTint(shore, 0));
            data.b = (224 + 240 * data.b) / 255f;
            return vertex(p, shade.normal(), shade.rim(), shade.tint(), data);
        }
        boolean submergedCliff = shade.kind() == BoardRelief.Kind.SUBMERGED_CLIFF;
        boolean wet = !Float.isNaN(shore) && (shade.kind() == BoardRelief.Kind.GROUND || submergedCliff);
        float water = !wet ? 0 : submergedCliff ? surface.waterHeight(p.x, p.y) : surface.bankWaterHeight(p);
        Color data = wet ? waterColor(shade.occlusion(), water, shoreTint(shore, (shade.tint() - .3f) / .1f))
              : shadeColor(shade.kind(), shade.occlusion(), shade.level(), shade.tint(), shade.projection());
        // Ordinary ground stores rim/foot distances; the shore shader reads foot/rim, as drowned walls do.
        // Drowned cliffs already carry that wall-oriented order and must not be swapped again.
        boolean wetGround = wet && shade.kind() == BoardRelief.Kind.GROUND;
        float rim = wetGround ? shade.rim() : shade.foot();
        return vertex(p, shade.normal(), wetGround ? shade.foot() : shade.rim(),
              wet ? shoreRim(rim, surface.tile) : rim, data);
    }

    /**
     * A dry vertex's packed data as {@link #sculptVertex} writes it: occlusion; a cliff's rockiness or else the integer
     * game level; the kind; the tint, or a cliff's fixed texture azimuth where it has one.
     */
    static Color shadeColor(BoardRelief.Kind shadeKind, float occlusion, float shadeLevel, float tint, float projection) {
        float kind = switch (shadeKind) {
            case GROUND, SUBMERGED_CLIFF -> 0;
            // .25 is the earlier shrub format; .3/.35 carry authored wood/leaf RGB in UV/alpha.
            case PLANT -> .3f;
            case LEAF -> .35f;
            case CLIFF -> Float.isFinite(projection) ? .45f : .5f;
            case PIT_WALL -> .6f;
            case PIT -> .75f;
            case ROCK -> 1;
        };
        // A cliff carries its rockiness here; everything else its integer game level.
        float level = shadeKind.cliff() ? Math.clamp(shadeLevel, 0, 1) : Math.clamp((Math.round(shadeLevel) + 64) / 255f, 0, 1);
        Color data = new Color(occlusion, level, kind, tint);
        if (shadeKind == BoardRelief.Kind.CLIFF && Float.isFinite(projection)) {
            data.a = .5f + projection / (2 * (float) Math.PI);
        }
        return data;
    }

    /** {@link #shadeColor} packed into one vertex float (ChunkMesh). */
    static float packedShade(BoardRelief.Kind kind, float occlusion, float level, float tint, float projection) {
        return shadeColor(kind, occlusion, level, tint, projection).toFloatBits();
    }

    /** Depth-zero ownership in the sign of an otherwise nonnegative shore distance; no extra vertex channel. */
    static float shoreRim(float distance, BoardScene.Tile water) {
        return water.waterDepth() == 0 ? -1 - distance : distance;
    }

    /** Ground's otherwise unused blue range holds the fractional water level, preserving sloped-bed optics. */
    static Color waterColor(float occlusion, float waterHeight, float tint) {
        float level = (waterHeight + BoardGeometry.hexScale()) / BoardGeometry.level();
        return setWaterLevel(new Color(occlusion, 0, 0, tint), level);
    }

    static Color setWaterLevel(Color data, float level) {
        float whole = (float) Math.floor(level);
        data.g = Math.clamp((whole + 64) / 255f, 0, 1);
        data.b = (level - whole) / 8;
        return data;
    }

    /**
     * The tint of a water hex's ground: below a quarter, which tells the shader to wet it and tint it under the hex's
     * water. It packs the water's palette with the nearest step's height in levels, up to seven, as terrain-sculpt.frag
     * unpacks them; packed colours keep only even alpha bytes.
     */
    static float shoreTint(float palette, float levels) {
        return (16 * palette + 1 + 2 * Math.clamp(levels, 0, 7)) / 255f;
    }

    private static Map<Vector3, Vector3> wallNormals(List<BoardSurface.Face> faces) {
        return BoardSurface.vertexNormals(faces);
    }

    /** The tile itself when it holds open water that can cover a face; frozen, molten and dry tiles do not. */
    static BoardScene.Tile openWater(BoardScene.Tile tile) {
        return tile != null && tile.liquid().present() && !tile.liquid().molten() && !tile.frozen() ? tile : null;
    }

    /**
     * The water surface keeps its bank outline; the chunk's field supplies depth, bank distance and current per
     * pixel, so only the blended rapids ride on the vertices. Authored GIF water maps its artwork as before.
     */
    private static void waterSurface(MeshPartBuilder mesh, GpuWaterShader.Field field, Coords coords,
          List<BoardSurface.Face> faces, TextureRegion art, Map<Vector3, Vector3> normals) {
        Map<Vector3, Short> indices = new HashMap<>();
        for (BoardSurface.Face face : faces) {
            short a = indices.computeIfAbsent(face.a(), p -> mesh.vertex(waterVertex(field, coords, p, normals.get(p), art)));
            short b = indices.computeIfAbsent(face.b(), p -> mesh.vertex(waterVertex(field, coords, p, normals.get(p), art)));
            short c = indices.computeIfAbsent(face.c(), p -> mesh.vertex(waterVertex(field, coords, p, normals.get(p), art)));
            mesh.triangle(a, b, c);
        }
    }

    /**
     * The board-edge section uses the cut-water material. Green stores its depth below the surface over
     * {@link GpuWaterShader#DEPTH_RANGE} levels.
     */
    private static void waterCut(MeshPartBuilder mesh, float top, BoardSurface.Face face) {
        mesh.triangle(cutVertex(face.a(), top), cutVertex(face.b(), top), cutVertex(face.c(), top));
    }

    private static MeshPartBuilder.VertexInfo cutVertex(Vector3 p, float top) {
        float below = Math.clamp((top - p.z) / (GpuWaterShader.DEPTH_RANGE * BoardGeometry.level()), 0, 1);
        return vertex(p, Vector3.Z, p.x / BoardGeometry.width(), -p.y / BoardGeometry.width(), new Color(0, below, 1, 1));
    }

    private static MeshPartBuilder.VertexInfo waterVertex(GpuWaterShader.Field field, Coords coords, Vector3 p, Vector3 normal,
          TextureRegion art) {
        Color agitation = new Color(field.agitation(p), 0, 0, 1);
        return art == null ? vertex(p, normal, p.x / BoardGeometry.width(), -p.y / BoardGeometry.width(), agitation)
              : topVertex(p, coords, art, agitation).setNor(normal);
    }

    static float roadResponse(String road) { return "dirt".equals(road) ? .15f : .65f; }

    /** How much water film a surface's exposed material takes. Negative excludes snow. */
    static float groundResponse(BoardScene.Surface surface) {
        return switch (surface) {
            case SNOW -> -1;
            case SAND -> 0.05f;
            case DESERT, MARS -> 0.12f;
            case DIRT -> 0.15f;
            case GRASS -> 0.25f;
            case ROCK, LUNAR, VOLCANO -> 0.7f;
            case FUNGUS, TROPICAL -> 0.35f;
            case CONCRETE -> 1;
        };
    }

    /** Opaque black, without terrain pigment, specular response or transparency: the pit cannot reveal the sky. */
    static Material pitMaterial() {
        return new Material("pit", new Pit(), ColorAttribute.createDiffuse(Color.BLACK),
              IntAttribute.createCullFace(GL20.GL_NONE));
    }

    static Material material(Texture texture, boolean blend) {
        Material material = new Material("surface", TextureAttribute.createDiffuse(texture),
              IntAttribute.createCullFace(GL20.GL_NONE));
        if (blend) {
            material.set(new BlendingAttribute(GL20.GL_SRC_ALPHA, GL20.GL_ONE_MINUS_SRC_ALPHA));
            material.set(new DepthTestAttribute(GL20.GL_LEQUAL, false));
        }
        return material;
    }

    /** Shows the liquid's current frame, moved on by its current or, falling, down its fall; magma on its own clock. */
    private void animateLiquid(LiquidSurface liquid) {
        GpuAssets.Animation<Texture> frames = assets.liquidAnimation(liquid.source());
        TextureAttribute texture = liquid.material().get(TextureAttribute.class, TextureAttribute.Diffuse);
        TextureAttribute emission = liquid.material().get(TextureAttribute.class, TextureAttribute.Emissive);
        float liquidTime = emission == null ? clock : magmaClock;
        int index = frames.index(liquidTime);
        Texture frame = frames.frames().get(index);
        float offsetU = (liquidTime * liquid.current().u()) % 1;
        float offsetV = liquid.falling() ? (liquidTime * (emission == null ? 1 : 0.25f)) % 1 : (liquidTime * liquid.current().v()) % 1;
        texture.textureDescription.texture = frame;
        texture.offsetU = offsetU;
        texture.offsetV = offsetV;
        GpuLiquidShader.Frame next = liquid.material().get(GpuLiquidShader.Frame.class, GpuLiquidShader.Frame.TYPE);
        if (next != null) {
            next.textureDescription.texture = frames.frames().get((index + 1) % frames.frames().size());
            next.blend = frames.blend(liquidTime, index);
        }
        if (emission != null) {
            emission.textureDescription.texture = frame;
            emission.offsetU = offsetU;
            emission.offsetV = offsetV;
        }
    }

    /** Magma glows in its own frames; hazardous liquid is tinted green. The Tactical View's liquids share this. */
    static void liquidColour(Material material, BoardLiquid liquid, Texture frame) {
        material.set(new GpuLinearColors());
        if (liquid.molten()) {
            material.set(ColorAttribute.createDiffuse(GpuColor.linear(.35f, .35f, .35f)));
            material.set(TextureAttribute.createEmissive(frame),
                  ColorAttribute.createEmissive(GpuColor.linear(.65f, .65f, .65f)));
        } else if (liquid.kind() == BoardLiquid.Kind.HAZARDOUS) {
            material.set(ColorAttribute.createDiffuse(GpuColor.linear(.4f, 1, .12f)));
        }
    }

    private Material liquidMaterial(BoardScene scene, BoardSurface surface, BoardLiquid.Textures source,
          boolean falling, GpuWaterShader.Field field) {
        BoardLiquid liquid = surface.tile.liquid();
        if (liquid.molten()) { return GpuMagmaShader.material(assets, falling ? GpuMagmaShader.FALL : GpuMagmaShader.LAVA, field); }
        boolean procedural = proceduralWater && !liquid.molten();
        Texture texture = procedural ? rainNoise : assets.liquid(source, 0);
        Material material = material(texture, !liquid.molten());
        // Procedural water varies per pixel, not per hex, so every depth and rapids class shares one draw.
        material.id = (falling ? "falls:" : "liquid:") + liquid.kind() + ":"
              + (procedural ? liquid.theme() : source.base() + ":" + source.foam() + ":" + source.tone());
        if (liquidShaderAnimation && !procedural) {
            material.set(new GpuLiquidShader.Frame(texture));
        }
        if (!liquid.molten()) {
            // Premultiplied: the shader adds reflected and scattered light and removes only what the column absorbs.
            material.set(new BlendingAttribute(GL20.GL_ONE, GL20.GL_ONE_MINUS_SRC_ALPHA,
                  procedural ? 1 : falling ? 0.8f : GpuWaterShader.SURFACE_OPACITY));
            GpuWaterShader water = new GpuWaterShader(scene, surface, procedural, falling, field);
            material.set(water);
            if (!water.impacts.isEmpty()) { material.id += ":splash:" + surface.tile.coords(); }
        }
        liquidColour(material, liquid, texture);
        return material;
    }

    private static MeshPartBuilder.VertexInfo vertex(Vector3 p, Vector3 normal, float u, float v, Color color) {
        return new MeshPartBuilder.VertexInfo().setPos(p).setNor(normal).setUV(u, v).setCol(color);
    }

    static MeshPartBuilder.VertexInfo topVertex(Vector3 p, Coords coords, TextureRegion region, Color color) {
        // Sample just inside the artwork's alpha border, without moving the actual geometry.
        float u = 0.5f + (p.x - BoardGeometry.centerX(coords)) / BoardGeometry.width() * BoardRim.GROUND_UV_SCALE;
        float v = 0.5f - (p.y - BoardGeometry.centerY(coords)) / BoardGeometry.height() * BoardRim.GROUND_UV_SCALE;
        return vertex(p, Vector3.Z, region.getU() + u * (region.getU2() - region.getU()),
              region.getV() + v * (region.getV2() - region.getV()), color);
    }

    private static void surface(MeshPartBuilder mesh, Coords coords, BoardSurface.Face face,
          TextureRegion art, float lift) {
        Vector3 normal = new Vector3(face.b()).sub(face.a()).crs(new Vector3(face.c()).sub(face.a())).nor();
        mesh.triangle(surfaceVertex(face.a(), coords, normal, art, lift),
              surfaceVertex(face.b(), coords, normal, art, lift), surfaceVertex(face.c(), coords, normal, art, lift));
    }

    /** One flat face of a precast wall; its concrete repeats every three metres along and up the wall. */
    private static void panel(MeshPartBuilder mesh, BoardSurface.Face face) {
        panel(mesh, face, BoardRelief.metres(3));
    }

    /**
     * A Solaris elevator's platform and lift in the shared finishes; its paint, steel and iron darken with grime where
     * wear gathers.
     */
    private void addLift(GpuTerrainLayer solid, BoardElevator.Lift lift) {
        for (var part : lift.parts().entrySet()) {
            if (part.getValue().isEmpty()) { continue; }
            var faces = part.getValue();
            String finish = switch (part.getKey()) {
                case STEEL -> "structures/common/steel";
                case HAZARD -> "structures/common/hazard-stripes";
                case CHROME -> "structures/common/chrome";
                case PLATE, PIT -> DIAMOND_PLATE;
                case PAINT -> "structures/common/safety-yellow";
                case IRON -> "structures/common/iron";
            };
            float repeat = BoardRelief.metres(switch (part.getKey()) {
                // Bold stripes a third of a metre wide, which read on the platform's band at the board's zoom.
                case STEEL, HAZARD -> 3;
                case PAINT -> 2;
                case PLATE, PIT -> PLATE_METRES;
                case IRON -> 1.5f;
                default -> 1;
            });
            boolean worn = switch (part.getKey()) {
                case PAINT, STEEL, IRON -> true;
                default -> false;
            };
            Color tint = new Color();
            // The whole board material: its normals, finish, occlusion and relief, not its colour alone.
            solid.add(assets.finish(finish, material(assets.material(finish), false)), mesh -> {
                for (var face : faces) {
                    panel(mesh, face, repeat, p -> worn ? tint.set(Color.WHITE).lerp(LIFT_GRIME, lift.wear(p)) : Color.WHITE);
                }
            });
        }
    }

    /** The diamond plate of an elevator's platform and pit, and the walls' decks (data/models/buildings/walls). */
    private static final String DIAMOND_PLATE = "structures/common/diamond-plate";
    /** The plate's repeat in metres, the walls' decks' plate size: lugs that read as diamonds, not rows. */
    private static final float PLATE_METRES = 3.2f;
    /** Paint on the plate is no metal, and duller than the bare plate. */
    private static final float PLATE_PAINT_ROUGHNESS = .65f;

    /**
     * A decal painted on an elevator's platform: its image's colour over the plate's own normals, occlusion and relief,
     * in matte paint, so the plate's lugs stand through it. Its mesh carries the plate's UVs ({@link #plateTriangles}),
     * from which the image maps by {@code uv}, the decal's unturned mapping.
     */
    private Material platePaint(Texture texture, Coords owner, megamek.common.board.BoardDecoration object,
          BoardDecals.PaintUv uv) {
        float repeat = BoardRelief.metres(PLATE_METRES);
        double x = BoardGeometry.centerX(owner) + object.x() * BoardGeometry.width();
        double y = BoardGeometry.centerY(owner) + object.y() * BoardGeometry.height();
        Material material = assets.finish(DIAMOND_PLATE, material(texture, true));
        var image = material.get(TextureAttribute.class, TextureAttribute.Diffuse);
        image.offsetU = (float) (.5 - uv.ux() * x);
        image.offsetV = (float) (.5 - uv.vy() * y);
        image.scaleU = (float) (uv.ux() * repeat);
        image.scaleV = (float) (uv.vy() * repeat);
        var plate = material.get(GpuModelMaterial.class, GpuModelMaterial.TYPE);
        material.set(new GpuModelMaterial(PLATE_PAINT_ROUGHNESS, 0, 0, null, plate.tint, plate.glow, true, plate.relief));
        return material;
    }

    /** The decal's paint {@code faces} on an elevator's platform with the plate's UVs, as {@link #panel} maps the plate. */
    private static void plateTriangles(Supplier<MeshPartBuilder> meshes, megamek.common.board.BoardDecoration object,
          List<BoardSurface.Face> faces) {
        float repeat = BoardRelief.metres(PLATE_METRES), lift = paintLift();
        String paint = object.colours().slot(0);
        Color colour = paint == null ? Color.WHITE : Color.valueOf(paint);
        for (var face : faces) {
            var normal = new Vector3(face.b()).sub(face.a()).crs(new Vector3(face.c()).sub(face.a())).nor();
            MeshPartBuilder.VertexInfo[] corners = new MeshPartBuilder.VertexInfo[3];
            Vector3[] points = { face.a(), face.b(), face.c() };
            for (int i = 0; i < 3; i++) {
                corners[i] = vertex(new Vector3(points[i]).add(0, 0, lift), normal, points[i].x / repeat, points[i].y / repeat,
                      colour);
            }
            meshes.get().triangle(corners[0], corners[1], corners[2]);
        }
    }

    /** The grime a Solaris lift's paint, steel and iron take where wear gathers (BoardElevator.Lift#wear). */
    private static final Color LIFT_GRIME = new Color(.5f, .41f, .32f, 1);

    private static void panel(MeshPartBuilder mesh, BoardSurface.Face face, float repeat) {
        panel(mesh, face, repeat, p -> Color.WHITE);
    }

    /**
     * A face of precast or plated work, its material mapped by the face's axis at {@code repeat} world units, each corner
     * tinted by {@code tint}. A lying face on a hex edge ({@code landEdge}), as a band along a platform's rim, runs its
     * material along that edge.
     */
    private static void panel(MeshPartBuilder mesh, BoardSurface.Face face, float repeat,
          java.util.function.Function<Vector3, Color> tint) {
        Vector3 normal = new Vector3(face.b()).sub(face.a()).crs(new Vector3(face.c()).sub(face.a())).nor();
        boolean lying = Math.abs(normal.z) > .7f;
        Vector3 along = lying && face.landEdge() >= 0 ? BoardGeometry.corner(new Coords(0, 0), 0, face.landEdge() + 1)
              .sub(BoardGeometry.corner(new Coords(0, 0), 0, face.landEdge())).nor() : new Vector3(1, 0, 0);
        MeshPartBuilder.VertexInfo[] corners = new MeshPartBuilder.VertexInfo[3];
        Vector3[] points = { face.a(), face.b(), face.c() };
        for (int i = 0; i < 3; i++) {
            Vector3 p = points[i];
            float u = lying ? p.x * along.x + p.y * along.y : Math.abs(normal.y) > Math.abs(normal.x) ? p.x : p.y;
            float v = lying ? p.y * along.x - p.x * along.y : -p.z;
            corners[i] = vertex(p, normal, u / repeat, v / repeat, tint.apply(p));
        }
        mesh.triangle(corners[0], corners[1], corners[2]);
    }

    private static MeshPartBuilder.VertexInfo surfaceVertex(Vector3 point, Coords coords, Vector3 normal,
          TextureRegion art, float lift) {
        Vector3 raised = new Vector3(point).add(0, 0, lift);
        if (art != null) {
            return topVertex(raised, coords, art, Color.WHITE).setNor(normal);
        }
        float repeat = 96 * BoardGeometry.hexScale();
        float u = Math.abs(normal.z) > 0.7f ? point.x / repeat
              : (Math.abs(normal.y) > Math.abs(normal.x) ? point.x : point.y) / repeat;
        float v = Math.abs(normal.z) > 0.7f ? point.y / repeat : -point.z / repeat;
        return vertex(raised, normal, u, v, Color.WHITE);
    }

    /** Whether a bank face stands above the water below dry, frozen land. Beneath the slab the bank stays bare. */
    private static boolean frozenLand(BoardScene scene, BoardScene.Tile tile, BoardSurface.Face face) {
        if (face.landEdge() < 0 || face.a().z + face.b().z + face.c().z < 3 * BoardGeometry.waterZ(tile)) { return false; }
        BoardScene.Tile land = scene.tile(tile.coords().translated(BoardGeometry.edgeDirection(face.landEdge())));
        return land != null && land.frozen() && !land.liquid().present();
    }

    /** A frozen lake's sheet, in both graphics: translucent, in the transparent pass, over what lies beneath it. */
    private Material lakeIce() {
        // Lake slabs never read the base surface's diffuse (terrain-ice.glsl).
        Material ice = GpuIceShader.lake(material(rainNoise, true));
        ice.set(new Ground(1));
        return ice;
    }

    /**
     * A frozen lake as drawn. Vertex alpha is zero on the broken pieces except where they share the slab's own
     * vertices, so the ragged margin fades into broken ice across its width; red is zero on open leads.
     */

    private static void drawnIce(Supplier<MeshPartBuilder> meshes, BoardSurface surface) {
        Set<Vector3> slab = Collections.newSetFromMap(new IdentityHashMap<>());
        for (var face : surface.iceSlab) {
            slab.addAll(List.of(face.a(), face.b(), face.c()));
            iceTriangle(meshes.get(), face, point -> Color.WHITE);
        }
        Color broken = new Color(1, 1, 1, 0), lead = new Color(0, 1, 1, 0);
        for (var face : surface.iceBroken) {
            iceTriangle(meshes.get(), face, point -> slab.contains(point) ? Color.WHITE : broken);
        }
        for (var face : surface.iceLeads) { iceTriangle(meshes.get(), face, point -> lead); }
    }

    private static void iceTriangle(MeshPartBuilder mesh, BoardSurface.Face face, Function<Vector3, Color> colors) {
        iceTriangle(mesh, face, colors, Map.of());
    }

    private static void iceTriangle(MeshPartBuilder mesh, BoardSurface.Face face, Function<Vector3, Color> colors,
          Map<Vector3, Vector3> normals) {
        iceTriangle(mesh, face, colors, normals, null, 0);
    }

    private static void iceTriangle(MeshPartBuilder mesh, BoardSurface.Face face, Function<Vector3, Color> colors,
          Map<Vector3, Vector3> normals, float[] uv, int offset) {
        Vector3 normal = new Vector3(face.b()).sub(face.a()).crs(new Vector3(face.c()).sub(face.a())).nor();
        float repeat = 96 * BoardGeometry.hexScale();
        MeshPartBuilder.VertexInfo[] corners = new MeshPartBuilder.VertexInfo[3];
        Vector3[] points = { face.a(), face.b(), face.c() };
        for (int i = 0; i < 3; i++) {
            float u = uv == null ? points[i].x / repeat : uv[offset + i * 2];
            float v = uv == null ? points[i].y / repeat : uv[offset + i * 2 + 1];
            corners[i] = vertex(points[i], normals.getOrDefault(points[i], normal), u, v, colors.apply(points[i]));
        }
        mesh.triangle(corners[0], corners[1], corners[2]);
    }

    private BoundingBox unitBounds(ModelInstance unit) {
        if (flagRevisions.containsKey(unit)) { return GpuFlag.bounds(unit.transform); }
        return frameBounds == null ? UnitBounds.world(unit) : frameBounds.get(unit);
    }

    /** Unit instances already contain the shared animation's current position; hidden units never enter this list. */
    void animate(float delta, List<ModelInstance> units) {
        animate(delta, units, false);
    }

    /** Cloth out of the last drawn view holds its pose, as does cloth waiting for its turn; first it takes one at all. */
    private void animateFlag(Prop prop, List<ModelInstance> units, boolean turn) {
        GpuFlag flag = assets.flagCloth(prop.decorationFeature.decoration());
        if (flag == null) { return; }
        ModelInstance cloth = prop.instance();
        BoundingBox reach = GpuFlag.bounds(cloth.transform);
        if (flag.revision == 0 || turn && (flagView == null || flagView.frustum.boundsInFrustum(reach))) {
            var obstacles = new ArrayList<BoundingBox>();
            for (Chunk nearby : chunks) {
                if (!nearby.bounds.intersects(reach)) { continue; }
                for (Prop solid : nearby.props) {
                    if (!isFlag(solid) && solid.bounds().intersects(reach)) { obstacles.add(solid.bounds()); }
                }
            }
            for (ModelInstance unit : units) {
                BoundingBox bounds = unitBounds(unit);
                if (bounds.intersects(reach)) { obstacles.add(bounds); }
            }
            flag.animate(cloth.transform, vegetationPhase, breeze, vacuum, obstacles,
                  flag.ground(cloth.transform, flagScene, this::flagGroundHeight));
        }
        flagRevisions.put(cloth, flag.revision);
    }

    /** Initialise once, then follow the clock only while a chunk with water is in view. */
    private boolean wavesDue() {
        if (ocean.texture() == null || flagView == null) { return true; }
        for (Chunk chunk : chunks) {
            if (chunk.ground.waterField != null && flagView.frustum.boundsInFrustum(chunk.bounds)) { return true; }
        }
        return false;
    }

    /**
     * {@code tactical}: the Tactical View's frame, which hides the buildings units stand in ({@link #hiddenBuildings});
     * every other view hides none.
     */
    void animate(float delta, List<ModelInstance> units, boolean tactical) {
        releaseRetiredPlants();
        // The cuts that finished since the last frame install now, and the falls to come have their lists written: the
        // frame of a fall has only to place its pieces.
        falls.prepareLists();
        hideBuildings(tactical ? occupiedBuildings(units) : Set.of());
        elapsedSeconds += delta;
        clock = (float) elapsedSeconds;
        windMotion.update(wind, clock, breeze);
        frames++;
        // The chunks that wait for their plants' list take this frame's share of uploads in turn (takePlants).
        for (Chunk chunk : chunks) {
            if (chunk.plantDissolve != null && (!dissolveLevels || clock >= chunk.plantDissolve.until())) {
                finishPlantDissolve(chunk);
            }
            if (chunk.plantsWaiting) { takePlants(chunk); }
        }
        magmaClock += delta * (float) Math.sqrt(gravity / BoardAtmosphere.STANDARD_GRAVITY);
        // A shared, continuous gust clock: stronger wind moves faster without rephasing when the slider changes.
        vegetationPhase = (vegetationPhase + delta * BoardAtmosphere.Effects.gustRate(wind.z)) % MathUtils.PI2;
        // The wave simulations run only for fields to show: none on Classic chunks, none in the Tactical View.
        boolean lava = chunks.stream().anyMatch(chunk -> chunk.ground.lavaField != null);
        if (lava) { lavaOcean.update(clock, wind, gravity); }
        else if (!lava && lavaOcean.texture() != null) { lavaOcean.reset(); }
        boolean water = proceduralWater && chunks.stream().anyMatch(chunk -> chunk.ground.waterField != null);
        waterAnimated = water && waterEffects;
        if (waterAnimated) {
            if (wavesDue()) { ocean.update(clock, wind, gravity); }
            waders.update(coverScene, currents, units, units.stream().map(this::unitBounds).toList(), delta);
            waterWake.update(coverScene, currents, waders, wind.z, wind.x, wind.y, clock, delta);
        } else if (!water && ocean.texture() != null) { ocean.reset(); }
        flagRevisions.clear();
        // At a steady frame rate each flag moves on every other frame, half of them each frame.
        boolean everyFrame = delta > 1 / 40f;
        flagFrame++;
        int flagIndex = 0;
        for (Chunk chunk : chunks) {
            chunk.ground.liquidMaterials.forEach(this::animateLiquid);
            for (Prop prop : chunk.flags()) { animateFlag(prop, units, everyFrame || (flagFrame + flagIndex++ & 1) == 0); }
        }
    }

    /**
     * The hexes of the buildings units stand in: where a unit's bounds reach a building's prop (not its floors) in a
     * hex with interiors, its roof's included.
     */
    private Set<Coords> occupiedBuildings(List<ModelInstance> units) {
        Set<Coords> hexes = new HashSet<>();
        for (ModelInstance instance : units) {
            BoundingBox unit = unitBounds(instance);
            for (Chunk chunk : chunks) {
                if (chunk.cutaways.isEmpty() || !chunk.bounds.intersects(unit)) { continue; }
                for (Prop prop : chunk.cutaways) {
                    if (!prop.industrial && !prop.floors && prop.bounds().intersects(unit)
                          && coverScene.tile(prop.coords).cover().interiors() != BuildingInteriors.NO) {
                        hexes.add(prop.coords());
                    }
                }
            }
        }
        return hexes;
    }

    /**
     * Hides the building props of these hexes whole, their shadows too ({@link #hiddenBuildings}): the GPU-driven lists
     * by key from their next draw, and a structure of a model of its own out of its chunk's packed caches.
     */
    private void hideBuildings(Set<Coords> hexes) {
        if (hexes.equals(hiddenBuildings)) { return; }
        Set<Chunk> touched = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
        for (Coords at : hexes) { touched.add(chunkOf(at)); }
        for (Coords at : hiddenBuildings) { touched.add(chunkOf(at)); }
        hiddenBuildings = hexes;
        hiddenBuildingsRevision++;
        shadowMap.invalidate();
        for (Chunk chunk : touched) {
            if (chunk.fallsChange(destruction::taken, this::byReference)) { refall(chunk); }
        }
    }

    /**
     * Whether a hex's structure of a model of its own draws by reference, out of its chunk's packed caches
     * (Chunk#cacheProps): its fall is named (TerrainFalls#named), or the Tactical View hides it
     * ({@link #hiddenBuildings}).
     */
    private boolean byReference(Coords at) {
        return falls.named(at) || hiddenBuildings.contains(at);
    }

    Environment environment() {
        return environment;
    }

    /** A borrowed section view meters the environment actually published by applyLight, including manual light. */
    float lightAdaptation() {
        var ambient = environment.get(ColorAttribute.class, ColorAttribute.AmbientLight);
        Color ground = new Color(ambient == null ? Color.BLACK : ambient.color);
        var directions = environment.get(DirectionalLightsAttribute.class, DirectionalLightsAttribute.Type);
        if (directions != null) {
            for (var source : directions.lights) {
                float incidence = BoardAtmosphere.meteringIncidence(source.direction);
                ground.r += source.color.r * incidence;
                ground.g += source.color.g * incidence;
                ground.b += source.color.b * incidence;
            }
        }
        return BoardAtmosphere.adaptation(ground);
    }

    BoundingBox roofBounds(Coords coords) {
        BoundingBox result = null;
        int index = (coords.getX() / CHUNK_SIZE) * chunkRows + coords.getY() / CHUNK_SIZE;
        if (index < 0 || index >= chunks.size()) {
            return null;
        }
        var tile = chunks.get(index).tileMeshes.get(coords);
        if (tile != null && tile.bridgeShape != null) { result = new BoundingBox(tile.bridgeShape.bounds()); }
        // The hex labels ask for every labelled roof of the board at each change: a walk of the chunk's every prop for
        // each took up to 18 ms on a city.
        for (Prop prop : editable ? chunks.get(index).props : chunks.get(index).propsAt(coords)) {
            if (prop.coords().equals(coords) && tile != null && tile.bridgeShape != null) {
                result.ext(prop.bounds());
            } else if (prop.coords().equals(coords)
                  && (result == null || prop.bounds().max.z > result.max.z)) {
                result = prop.bounds();
            }
        }
        return result;
    }

    /** Pointer picks pass through foliage and industrial cover; occupiable structures retain their authored mesh. */
    Coords pick(BoardScene scene, Ray ray) {
        BoardGeometry.Hit hit = selectionHit(scene, ray);
        return hit == null ? null : hit.coords();
    }

    record DecorationHit(Coords coords, String id, float distance, float anchorZ) { }

    /**
     * A drawn object: its broad-phase world bounds and oriented outline, its anchor's level and world point, its placement (drags included),
     * whether this zoom shows it ({@link #drawn}), and whether it is a decal's paint.
     */
    record EditorObject(String id, BoundingBox bounds, OrientedBoundingBox outline, float anchorLevel, Vector3 anchor,
          megamek.common.board.BoardDecoration.Placement placement, boolean shown, boolean decal) { }

    private record EditorPlacement(Coords coords, BoardScene.Feature feature) { }

    /** A copy of a placement's instance; a placed object's colours (its userData) travel with it. */
    private static ModelInstance copy(ModelInstance source) {
        ModelInstance result = new ModelInstance(source);
        result.userData = source.userData;
        return result;
    }
    /** Borrowed instances that crossed an owner boundary before the replacement chunks finish. */
    private Map<Coords, List<Prop>> editorMovedProps = Map.of();
    /** Installed chunks replaced props since editorMovedProps was derived. */
    private boolean editorPropsInstalled;

    private TileMesh editorTile(Coords coords) {
        if (coords == null || chunkRows == 0) { return null; }
        int index = (coords.getX() / CHUNK_SIZE) * chunkRows + coords.getY() / CHUNK_SIZE;
        return index < 0 || index >= chunks.size() ? null : chunks.get(index).tileMeshes.get(coords);
    }

    private List<Prop> editorProps(Coords coords) {
        TileMesh tile = editorTile(coords);
        if (tile == null) { return List.of(); }
        List<Prop> moved = editorMovedProps.getOrDefault(coords, List.of());
        if (moved.isEmpty() && tile.props.stream().allMatch(prop -> coords.equals(prop.coords()))) { return tile.props; }
        List<Prop> result = new ArrayList<>(moved);
        tile.props.stream().filter(prop -> coords.equals(prop.coords())).forEach(result::add);
        return result;
    }

    /**
     * Show edits to existing model placements as soon as the EDT publishes them. All views, picks and shadow passes
     * borrow these same instances. Their support is the currently drawn terrain; a completed chunk replaces the
     * temporary pose and its vegetation together. Neither the document nor pending build inputs are mutated here.
     */
    void previewEditorObjects(BoardScene scene) {
        if (!ready(scene)) { return; }
        installedSettings.run(() -> {
            // Chunks usually share the tiles they were last shown with: one comparison serves them all.
            Map<List<BoardScene.Tile>, Map<String, EditorPlacement>> changes = new IdentityHashMap<>();
            boolean movedProps = editorPropsInstalled;
            editorPropsInstalled = false;
            for (Chunk chunk : chunks) {
                if (chunk.editorTiles == scene.tiles()) { continue; }
                var placements = changes.computeIfAbsent(chunk.editorTiles, shown -> changedPlacements(shown, scene.tiles()));
                chunk.editorTiles = scene.tiles();
                boolean changed = false, trees = false;
                List<Prop> candidates = new ArrayList<>();
                for (String id : placements.size() < chunk.objectProps.size() ? placements.keySet() : chunk.objectProps.keySet()) {
                    if (placements.containsKey(id)) { candidates.addAll(chunk.objectProps.getOrDefault(id, List.of())); }
                }
                for (Prop prop : candidates) {
                    // Route shape and placement commit together after the adjacent tiles rebuild.
                    if (BoardRail.route(prop.decorationFeature)) { continue; }
                    var placement = placements.get(prop.decorationId);
                    if (GpuAuthoredBuilding.supports(prop.decorationFeature)) {
                        changed |= previewAuthored(chunk, prop, placement);
                        continue;
                    }
                    BoardScene.Feature next = placement == null ? prop.decorationFeature : placement.feature();
                    Coords coords = placement == null ? prop.coords : placement.coords();
                    // Another model, other colours or another billboard need the chunk's rebuild, which installs that model.
                    if (!prop.decorationFeature.asset().equals(next.asset())
                          || !prop.decorationFeature.colours().equals(next.colours())
                          || !prop.decorationFeature.decoration().billboard().equals(next.decoration().billboard())) { continue; }
                    if (next.equals(prop.previewFeature == null ? prop.decorationFeature : prop.previewFeature)
                          && coords.equals(prop.coords())) { continue; }
                    ModelInstance preview = null;
                    float z = 0;
                    if (!next.equals(prop.decorationFeature) || !coords.equals(prop.coords)) {
                        z = editorHeight(coords, next);
                        if (!Float.isFinite(z)) { continue; }
                        preview = copy(prop.instance);
                        placeDecoration(preview, coords, next, z + next.elevation() * BoardGeometry.level());
                    }
                    var oldGeyser = GpuGeysers.emitter(prop.decorationFeature.asset(), prop.instance().transform,
                          GpuGeysers.vent(prop.instance().model));
                    prop.previewFeature = next;
                    prop.previewCoords = coords;
                    prop.previewInstance = preview;
                    // The installed box's rule: the level a small object draws at has its own box (#nearBounds).
                    prop.previewBounds = preview == null ? null
                          : new BoundingBox(prop.nearBounds).mul(preview.transform);
                    if (preview != null && isFlag(prop)) { prop.previewBounds.set(GpuFlag.bounds(preview.transform)); }
                    prop.previewAnchorZ = z;
                    if (oldGeyser != null) {
                        chunk.geysers.remove(oldGeyser);
                        var geyser = GpuGeysers.emitter(next.asset(), prop.instance().transform,
                              GpuGeysers.vent(prop.instance().model));
                        chunk.geysers.add(geyser);
                        if (preview != null) { geyserBounds(prop.previewBounds, geyser); }
                    }
                    // Keep both the installed terrain and the moved object's envelope until the rebuild commits.
                    chunk.bounds.ext(prop.bounds());
                    shadowBounds.ext(prop.bounds());
                    changed = true;
                    trees |= prop.tree();
                }
                if (changed) {
                    scarSurfaceRevision++;
                    if (trees) { chunk.restand(destruction::felled); }
                    chunk.cacheDecorations();
                    refreshShadows();
                    chunk.previewed = true;
                    movedProps = true;
                }
            }
            if (movedProps) {
                Map<Coords, List<Prop>> moved = new HashMap<>();
                for (Chunk chunk : chunks) {
                    if (!chunk.previewed) { continue; }
                    for (Prop prop : chunk.props) {
                        if (!prop.coords.equals(prop.coords())) {
                            moved.computeIfAbsent(prop.coords(), key -> new ArrayList<>()).add(prop);
                        }
                    }
                }
                editorMovedProps = moved;
                updateBuildingLights();
            }
        });
    }

    /** Borrow the shell immediately; hide stale interiors until the worker installs the final cuts after release. */
    private boolean previewAuthored(Chunk chunk, Prop prop, EditorPlacement placement) {
        if (placement == null) { return false; }
        var next = placement.feature();
        var original = prop.decorationFeature;
        if (!original.asset().equals(next.asset()) || original.decoration().levels() != next.decoration().levels()) { return false; }
        if (next.equals(prop.previewFeature == null ? original : prop.previewFeature) && placement.coords().equals(prop.owner())) { return false; }
        float unit = BoardGeometry.hexScale();
        Matrix4 before = new Matrix4().scale(unit, unit, unit).mul(GpuAuthoredBuilding.frame(prop.decorationOwner, original.decoration(), original.elevation()));
        Matrix4 after = new Matrix4().scale(unit, unit, unit).mul(GpuAuthoredBuilding.frame(placement.coords(), next.decoration(), next.elevation()));
        boolean originalPose = java.util.Arrays.equals(before.val, after.val);
        if (originalPose) { chunk.hiddenInteriors.remove(prop.coords); }
        else { chunk.hiddenInteriors.add(prop.coords); }
        Matrix4 delta = after.mul(before.inv());
        prop.previewFeature = next;
        prop.previewOwner = placement.coords();
        prop.previewAnchorZ = next.elevation() * BoardGeometry.level();
        prop.previewInstance = copy(prop.instance);
        GpuBuilding.tint(prop.previewInstance, next.colours());
        prop.previewInstance.transform.set(delta).mul(prop.instance.transform);
        // Like stale interior cuts, lighting waits for the final installed placement after a drag.
        if (originalPose) { prop.updateLights(coverScene.height()); }
        else { prop.drawnLights = List.of(); }
        prop.previewBounds = new BoundingBox(prop.bounds).mul(delta);
        chunk.bounds.ext(prop.bounds()); shadowBounds.ext(prop.bounds());
        return true;
    }

    /** Installed terrain only: collision follows the visible chunk through edits and detail changes. No off-board floor. */
    float flagGroundHeight(Vector3 point) {
        var tile = coverScene == null ? null : BoardGeometry.tile(coverScene, point.x, point.y);
        TileMesh mesh = tile == null ? null : editorTile(tile.coords());
        if (mesh == null) { return Float.NEGATIVE_INFINITY; }
        Chunk receiving = chunks.get(tile.coords().getX() / CHUNK_SIZE * chunkRows + tile.coords().getY() / CHUNK_SIZE);
        var support = tacticalSurface(coverScene, receiving, tile.coords(), floor);
        return BoardSurface.sampleHeight(support.faces(), point.x, point.y, BoardGeometry.groundZ(tile), true);
    }

    /**
     * The height an editor placement of {@code feature} in {@code coords} stands at on the installed terrain, before its
     * elevation: its support beneath its anchor ({@link #decorationHeight}) as the drawn chunks have it; not finite where
     * nothing supports it. The drag preview ({@link #previewEditorObjects}) and the paint preview's ghosts
     * ({@link #editorGhost}) place by it. The caller holds the installed settings.
     */
    private float editorHeight(Coords coords, BoardScene.Feature feature) {
        var object = feature.decoration();
        float x = BoardGeometry.centerX(coords) + (float) object.x() * BoardGeometry.width();
        float y = BoardGeometry.centerY(coords) + (float) object.y() * BoardGeometry.height();
        var footprint = BoardGeometry.tile(coverScene, x, y);
        Coords supportCoords = footprint == null ? coords : footprint.coords();
        Chunk receiving = chunks.get(supportCoords.getX() / CHUNK_SIZE * chunkRows + supportCoords.getY() / CHUNK_SIZE);
        var support = tacticalSurface(coverScene, receiving, supportCoords, floor);
        float groundZ = BoardSurface.sampleHeight(support.faces(), x, y, BoardGeometry.groundZ(coverScene.tile(supportCoords)));
        TileMesh mesh = receiving.tileMeshes.get(supportCoords);
        return decorationHeight(coverScene, feature, groundZ, support.faces(), mesh.bridgeShape, mesh.props, x, y,
              coverScene.tile(supportCoords));
    }

    /**
     * The editor preview's ghost of the placed object {@code feature} of {@code coords} (GpuEditorPreview): its model in
     * its colours, placed as a moved object's drag preview is ({@link #editorHeight}); null off the installed board or
     * where nothing supports it. The model is the assets' own; the instance is the caller's.
     */
    ModelInstance editorGhost(Coords coords, BoardScene.Feature feature) {
        if (editorTile(coords) == null) { return null; }
        return installedSettings.call(() -> {
            float z = editorHeight(coords, feature);
            if (!Float.isFinite(z)) { return null; }
            ModelInstance ghost = new ModelInstance(BoardBillboard.ASSET.equals(feature.asset())
                  ? assets.billboardGhost(feature.decoration().billboard(),
                        BoardBillboardMesh.legs(feature.decoration(), coverScene.tile(coords).elevation()))
                  : assets.decoration(feature.asset(), feature.colours()));
            placeDecoration(ghost, coords, feature, z + feature.elevation() * BoardGeometry.level());
            return ghost;
        });
    }

    /**
     * A ghost of the authored scenery {@code feature} of {@code coords}, such as the sandbags of a hex being fortified
     * (GpuEditorPreview#work): its model placed as the chunk builder places authored scenery, on the installed hex's
     * ground at its centre; null off the installed board. The model is the assets' own; the instance is the caller's.
     */
    ModelInstance sceneryGhost(Coords coords, BoardScene.Feature feature) {
        if (editorTile(coords) == null) { return null; }
        return installedSettings.call(() -> {
            float x = BoardGeometry.centerX(coords), y = BoardGeometry.centerY(coords);
            Chunk receiving = chunks.get(coords.getX() / CHUNK_SIZE * chunkRows + coords.getY() / CHUNK_SIZE);
            var support = tacticalSurface(coverScene, receiving, coords, floor);
            BoardScene.Tile tile = coverScene.tile(coords);
            float base = BoardGroundCut.base(support.faces(), x, y, BoardGeometry.groundZ(tile));
            ModelInstance ghost = new ModelInstance(assets.model(feature.asset(), BoardGroundCut.colours(tile, feature)));
            BoardGroundCut.showParts(ghost, feature.parts());
            placeAuthored(ghost, x + feature.x() * BoardGeometry.hexScale(), y + feature.y() * BoardGeometry.hexScale(),
                  base, BoardGroundCut.fitted(coverScene, tile, feature));
            return ghost;
        });
    }

    /** Components share their composition's supporting plane {@code base} and keep their local origins and offsets. */
    private static void placeAuthored(ModelInstance instance, float x, float y, float base, BoardScene.Feature feature) {
        instance.transform.set(BoardFeatures.authoredTransform(x, y, base, feature));
    }

    /** Infrastructure uses exactly the same feature collection and placement in a preview and a committed chunk. */
    static boolean routeFeature(BoardScene.Tile tile, BoardScene.Feature feature) {
        return feature.asset().equals("bridge") || feature.kind() == BoardScene.FeatureKind.BUILDING || BoardRail.route(feature)
              || GpuAuthoredBuilding.supports(feature)
              || feature.decoration() != null && BoardFeatures.terrainOwned(feature.decoration())
                    && (feature.asset().startsWith("scenery/road/") || feature.asset().startsWith("scenery/rail/"));
    }

    private Model routeModel(ChunkBuild build, BoardRail.Layout layout) {
        if (build.preview == null) { return assets.route(layout); }
        Model model = new Model(BoardRail.model(layout));
        build.preview.owned.add(model);
        return model;
    }

    /**
     * Pending infrastructure of the tiles an editor event changes ({@link #previewRoutes}): each replaced tile's pieces
     * as the committed builders make them in the pending scene, or, where it keeps none, its installed pieces that go.
     * Owns generated meshes and mask textures, borrows authored models, and hides only the installed pieces of the tiles
     * it replaces. No document or chunk is changed. The caller disposes this before replacing the preview.
     */
    final class EditorRoutes implements Disposable {
        final Map<Coords, List<ModelInstance>> ghosts = new LinkedHashMap<>();
        /** The replaced tiles. */
        final Set<Coords> coords = new HashSet<>();
        /** The replaced tiles whose ghosts are the installed pieces that go. */
        final Set<Coords> removed = new HashSet<>();
        final List<Model> owned = new ArrayList<>();
        final List<Chunk> carriers = new ArrayList<>();
        private final Map<BoardScene.Pixels, Texture> masks = new HashMap<>();
        private final Map<Chunk, Hidden> hidden = new IdentityHashMap<>();

        /** A draped triangle extends past its mask. Clamp that mask alone, never into an adjacent atlas slot. */
        Texture mask(BoardScene.Pixels pixels) {
            return masks.computeIfAbsent(pixels, image -> {
                Pixmap pixmap = GpuTextures.pixmap(image, 0);
                try {
                    Texture texture = new Texture(pixmap);
                    texture.setFilter(Texture.TextureFilter.Linear, Texture.TextureFilter.Linear);
                    texture.setWrap(Texture.TextureWrap.ClampToEdge, Texture.TextureWrap.ClampToEdge);
                    return texture;
                } finally { pixmap.dispose(); }
            });
        }

        /** What {@code chunk} draws in place of its caches while this preview replaces some of its tiles. */
        Hidden hidden(Chunk chunk) {
            return hidden.computeIfAbsent(chunk, ignored -> {
                List<TileRange> ranges = new ArrayList<>();
                boolean props = false;
                for (Coords at : coords) {
                    TileMesh mesh = chunk.tileMeshes.get(at);
                    if (mesh == null) { continue; }
                    mesh.ranges.stream().filter(TileRange::route).forEach(ranges::add);
                    props |= mesh.props.stream().anyMatch(prop -> prop.infrastructure);
                }
                return new Hidden(without(chunk, ranges, Layer.SOLID), without(chunk, ranges, Layer.OVERLAY), null, props);
            });
        }

        @Override public void dispose() {
            if (editorRoutes == this) { editorRoutes = null; refreshShadows(); }
            carriers.forEach(Chunk::dispose);
            owned.forEach(Model::dispose);
            masks.values().forEach(Texture::dispose);
            assets.release(this);
            hidden.clear();
        }
    }

    /**
     * A chunk's draws while an editor preview replaces some of its tiles: its opaque and overlay layers without the
     * replaced roads and decks (null where it replaces none in that layer), and whether it replaces any of its props,
     * which it then draws one by one.
     */
    private record Hidden(Array<Renderable> ground, Array<Renderable> overlays, Array<Renderable> paint, boolean props) {
        static final Hidden NONE = new Hidden(null, null, null, false);
    }

    /** An editor board plays no scene changes, so moving lifts and an editor preview never mask one chunk together. */
    private Hidden hidden(Chunk chunk) {
        var hidden = lifts != null ? lifts.hidden(chunk) : editorRoutes == null ? Hidden.NONE : editorRoutes.hidden(chunk);
        // Bypass the cached interior draws immediately, without caching them again on every pointer event.
        return chunk.hiddenInteriors.isEmpty() || hidden.props() ? hidden
              : new Hidden(hidden.ground(), hidden.overlays(), hidden.paint(), true);
    }

    /**
     * Presents the scene change the playback plays ({@link UnitPlayback#transition}) at {@code progress}, each frame
     * before the terrain updates; null while none plays. While it plays, the terrain builds each hex it moves at the
     * lower of its two heights, so that the ground beside it keeps its walls down to there; once it ends, its platforms
     * stay at their end until the terrain has installed its after tiles. Classic columns snap.
     */
    void present(BoardScene.TileTransition transition, float progress) {
        falls.presentCollapses(transition, progress);
        boolean shown = !installedColumns && coverScene != null;
        if (lifts != null && (!shown || (transition != null ? lifts.transition != transition
              : heights(lifts.transition, BoardScene.TileTransition.Change::after)))) {
            lifts.dispose();
            lifts = null;
            refreshShadows();
        }
        if (!shown || (transition == null || transition.changes().isEmpty()) && lifts == null) { return; }
        if (lifts == null) {
            lifts = new Lifts(transition);
            refreshShadows();
        }
        lifts.ending = transition == null;
        lifts.move(lifts.ending ? 1 : progress);
    }

    /**
     * Whether the terrain shows each hex {@code transition} moves at its lower height, from which its platform moves,
     * Classic columns needing nothing, and each structure it brings down has its stored cuts read (TerrainFalls#ready).
     */
    boolean ready(BoardScene.TileTransition transition) {
        return falls.ready(transition) && (installedColumns || heights(transition, Lifts::lower));
    }

    /** The frame's timeline names what the playback is about to bring down or break (TerrainFalls#prepareFalls). */
    void prepareFalls(List<BoardScene.Animation> timeline, Camera camera, boolean playing) {
        falls.prepareFalls(timeline, camera, playing);
    }

    /** Runs the falls' clock on by {@code seconds} of playback under {@code gravity} standard gravities. */
    void advanceFalls(float seconds, float gravity) { falls.advanceFalls(seconds, gravity); }

    /** A strike going off now (TerrainFalls#strike). */
    void strike(BoardScene.Detonation detonation) { falls.strike(detonation); }

    /** A nuclear round's blast going off now where it landed (TerrainFalls#strike). */
    void strike(megamek.common.ResolvedAttack result, Coords landing) { falls.strike(result, landing); }

    /** Splits the models of the cover about to break, ahead of its hit (TerrainFalls#prepareBreak). */
    void prepareBreak(List<BoardScene.Detonation.Felled> broken, boolean trees) { falls.prepareBreak(broken, trees); }

    /** The woods cover an attack took down breaks as its hit lands (TerrainFalls#breakTrees). */
    void breakTrees(List<BoardScene.Detonation.Felled> broken, BoardScene.TileTransition.Hit hit) {
        falls.breakTrees(broken, hit);
    }

    /** The dust of every structure coming down, which the attack effects draw. */
    List<Consumer<GpuExplosionEffects>> dust() { return falls.dust(); }

    /** Ends every collapse at once, as Instant playback does: the terrain shows what replaced them. */
    void clearCollapses() { falls.clearCollapses(); }

    /** Terrain scenery's material (a geyser's, rubble's, a strongpoint's) shares the ground's lighting and weather response. */
    private void groundScenery(Material material) {
        if (!material.id.startsWith("geyser-") && !material.id.startsWith("rubble-")
              && !material.id.startsWith("fortified-")) { return; }
        material.set(new Ground(.15f));
        if (material.id.equals("geyser-lava")) {
            Material lava = GpuMagmaShader.material(assets, GpuMagmaShader.LAVA, null);
            for (Attribute attribute : lava) { material.set(attribute.copy()); }
        }
    }

    /**
     * Rising rubble's copy of its drawn material (TerrainFalls#takeRubble): a falling piece's, without the ground's
     * response ({@link #groundScenery}), which the fall lists' instanced programs do not draw. It rises under its fall's
     * dust, and its chunk draws it as the ground's own once the fall is over.
     */
    static Material risingMaterial(Material drawn) {
        Material plain = new Material(drawn);
        plain.remove(Ground.TYPE);
        return TerrainFalls.fallMaterial(plain);
    }

    /** This frame's live shock fronts, which {@code source} writes (GpuArtilleryBlast#shocks) and counts. */
    void shocks(java.util.function.ToIntFunction<float[]> source) { shockCount = source.applyAsInt(shocks); }

    /**
     * The installed chunks agree with the falls as they now are: called once the chunks holding the hexes that changed
     * have snapshotted again (refall). Chunks kept at another detail level snapshot again when they come back.
     */
    void stampFalls() {
        for (Chunk chunk : chunks) { chunk.fallsRevision = destruction.revision(); }
    }

    /**
     * Falls are over, their piles sunk: a chunk whose snapshots that changes makes them again (the rubble its last fall
     * held apart is packed, Chunk#apart); the others agree with the falls as they now are.
     */
    void fallsOver() {
        for (Chunk chunk : chunks) {
            if (chunk.fallsChange(destruction::taken, this::byReference)) { refall(chunk); }
            else { chunk.fallsRevision = destruction.revision(); }
        }
    }

    /** The chunk holding the hex, null off the board. */
    Chunk chunkOf(Coords at) {
        int index = at.getX() / CHUNK_SIZE * chunkRows + at.getY() / CHUNK_SIZE;
        return at.getX() < 0 || at.getY() < 0 || index >= chunks.size() ? null : chunks.get(index);
    }

    /**
     * The chunk's cover of {@code grove}: its hex's props for its scene features, the trees of its stand
     * ({@link Prop#standing}) and what draws on its own (crystals, a skin's rows).
     */
    static List<Prop> grovesTrees(Chunk chunk, BoardScene.Detonation.Felled grove) {
        Set<BoardScene.Feature> features = Set.copyOf(grove.trees());
        List<Prop> result = new ArrayList<>();
        for (Prop prop : chunk.props) {
            var feature = prop.plantFeature != null ? prop.plantFeature : prop.decorationFeature;
            if (prop.scatter || feature == null || !prop.coords().equals(grove.coords()) || !features.contains(feature)) {
                continue;
            }
            result.add(prop);
        }
        return result;
    }

    /** How many hexes' trees a blast has felled, falling or lying. */
    int felledHexes() { return destruction.groveCount(); }

    /** Whether the hex's structure lies as pieces (falling, resting or sinking) instead of in its chunk. */
    boolean fallTaken(Coords at) { return destruction.taken(at); }

    /** Whether the hex's structure is drawn as its pieces: taken, and not waiting for them (GpuDestruction#shown). */
    boolean fallShown(Coords at) { return destruction.shown(at); }

    /** Counts the changes of which hexes are taken (#fallTaken). */
    int fallsRevision() { return destruction.revision(); }

    /** Whether the hex's structure has begun to give way. */
    boolean fallStarted(Coords at) { return destruction.started(at); }

    /** Whether a cut asked for a fall to come is still under way (KitFragments.Cuts): for tests. */
    boolean fragmentsPending() { return falls.cuts.pending(); }

    /** The native bytes of the fragment meshes that exist (KitFragments.Cuts#bytes): for tests and reports. */
    long fragmentBytes() { return falls.cuts.bytes(); }

    /** How many falling nodes and trees fell whole because their cut was still under way: for tests and reports. */
    int lateCuts() { return falls.cuts.late(); }

    /**
     * Parts placed in the pools for falling pieces so far: a frame that takes a prepared fall places none
     * (GpuDestruction#prepare). For tests; the name is the one the guards and the profile harnesses read.
     */
    int fallBatchesBuilt() { return destruction.batchesBuilt(); }

    /** How many falling parts there are, and how many of them fall in fragments: for tests. */
    int[] fallParts() { return destruction.parts(); }

    /** The prop's model at its finest level within {@code triangles}, else its coarsest. */
    static ModelInstance finest(Prop prop, int triangles) {
        ModelInstance level = prop.near();
        for (int lod = 1; lod < prop.lodCount() && triangles(level) > triangles; lod++) { level = prop.level(lod, prop.instance()); }
        return level;
    }

    private static int triangles(ModelInstance instance) {
        int count = 0;
        for (Renderable part : GpuTerrainDepth.snapshot(List.of(instance))) { count += part.meshPart.size / 3; }
        return count;
    }

    private boolean heights(BoardScene.TileTransition transition, java.util.function.Function<BoardScene.TileTransition.Change,
          BoardScene.Tile> shown) {
        return coverScene == null || transition.changes().stream().allMatch(change -> {
            var tile = coverScene.tile(change.coords());
            return tile == null || tile.elevation() == shown.apply(change).elevation();
        });
    }

    /**
     * How far a unit's height may lie from a roof's for it to stand on that roof, drawn on it ({@link #roofLift}), in
     * levels.
     */
    private static final float ROOF_REACH = .25f;

    /**
     * How far over its game height a unit at {@code position} is drawn so that it stands on the roof under it: on a kit
     * building's roof as drawn, its own surface (GpuBuilding.Assembly#roof: a vault, a raised deck), never its parapets,
     * fittings or lights. Presentation only: the unit plays at its roof's level. 0 off a roof, on a roof that marks no
     * surface, and on an authored building, whose roof for a unit is its volumes' top, the game's height. It fades out
     * as the unit leaves the roof's level (climbing, jumping), so nothing jumps.
     */
    float roofLift(BoardScene scene, Vector3 position) {
        BoardScene.Tile tile = BoardGeometry.tile(scene, position.x, position.y);
        if (tile == null || tile.cover().structure() == 0 || tile.cover().height() <= 0) { return 0; }
        float roof = (tile.elevation() + tile.cover().height()) * BoardGeometry.level();
        float near = 1 - Math.abs(position.z - roof) / (ROOF_REACH * BoardGeometry.level());
        Coords at = tile.coords();
        int index = at.getX() / CHUNK_SIZE * chunkRows + at.getY() / CHUNK_SIZE;
        if (near <= 0 || index >= chunks.size()) { return 0; }
        TileMesh mesh = chunks.get(index).tileMeshes.get(at);
        if (mesh == null) { return 0; }
        var hit = new Vector3();
        float aside = .3f * BoardGeometry.hexScale();
        for (Prop prop : mesh.props) {
            if (prop.building == null || prop.supportTriangles != null || prop.floors) { continue; }
            Matrix4 inverse = new Matrix4(prop.instance().transform).inv();
            // A hair aside where the roof's pieces meet under the unit, as hitProp looks.
            for (float[] offset : SEAM_ASIDE) {
                Ray local = new Ray(new Vector3(position.x + offset[0] * aside, position.y + offset[1] * aside, prop.bounds().max.z + 1)
                      .mul(inverse), new Vector3(0, 0, -1).rot(inverse));
                if (prop.building.roof(local, hit)) {
                    // A roof rises half a level at the most over its game height (BayKit.Vault).
                    return near * MathUtils.clamp(hit.mul(prop.instance().transform).z - roof, 0, BoardGeometry.level() / 2);
                }
            }
        }
        return 0;
    }

    /** How far the moving elevator platform at {@code coords} stands from its after height; 0 where none moves. */
    float liftOffset(Coords coords) { return lifts == null ? 0 : lifts.offset(coords); }

    /**
     * Draws the cut of the units in the water (GpuWaterCut) after #animate found them. {@code draw} draws units for
     * a camera into the bound target (GpuUnitVisibility#renderCut); null for none (the Tactical View's icons have
     * nothing under the water), and the water draws the wake map's waterline.
     */
    void renderWaterCut(BiConsumer<Camera, List<ModelInstance>> draw) {
        if (!waterAnimated || draw == null) {
            waterCut.count = 0;
            return;
        }
        waterCut.render(waders, wind.z, wind.x, wind.y, clock, draw);
    }

    /**
     * Display only: world units a unit afloat at {@code position} rides above its rest on the swell now. Two analytic
     * sines, the residual 8 s swell and the wind sea's peak (GpuOcean#sea), travel with the wind; their height grows
     * from 0.12 m in calm air with the square of the wind (0.28 m in a moderate gale). Afloat means its base lies
     * within 2 m of the drawn water of an open-water tile; ground units on the bottom lie a level or more below and
     * keep still.
     */
    float bob(BoardScene scene, Vector3 position) {
        BoardScene.Tile tile = BoardGeometry.tile(scene, position.x, position.y);
        if (tile == null || !proceduralWater || !waterEffects || !tile.liquid().present() || tile.liquid().molten()
              || tile.frozen() || Math.abs(position.z - BoardGeometry.waterZ(tile)) > BoardRelief.metres(2)) {
            return 0;
        }
        float swell = MathUtils.PI2 / 8, sea = GpuOcean.sea(wind.z, gravity)[0];
        float along = (position.x * wind.x + position.y * wind.y) / BoardRelief.metres(1);
        float height = .12f + wind.z * wind.z;
        return BoardRelief.metres(height * (.6f * MathUtils.sin(swell * swell / gravity * along - swell * clock)
              + .4f * MathUtils.sin(sea * sea / gravity * along - sea * clock + 1.3f)));
    }

    /**
     * The raised Solaris elevators a scene change moves, between the heights of their before and after tiles. Each
     * moving hex's top and lift leave its chunk's draws; its top draws moved to the platform's height, on a lift built
     * at that height. Presentation only: picking and ground support follow the installed tiles, each moving hex at its
     * lower height until the change has played. Owns the lifts it builds; the chunks' meshes stay theirs.
     */
    private final class Lifts implements Disposable {
        private record Top(Chunk chunk, Array<Renderable> ground, Array<Renderable> overlays, Array<Renderable> paint) { }
        final BoardScene.TileTransition transition;
        /** Each moving hex's walls at its higher height, down to the ground beside it. */
        private final Map<Coords, List<BoardSurface.Face>> walls = new HashMap<>();
        /** Each moving platform's height this frame. */
        private final Map<Coords, Float> heights = new HashMap<>();
        private final Map<Coords, Top> tops = new HashMap<>();
        private final Map<Chunk, Hidden> hidden = new IdentityHashMap<>();
        /** The lifts at this frame's heights; they cast shadows like units, over the cached terrain's. */
        final List<ModelInstance> models = new ArrayList<>();
        /** The change has played; its platforms wait at their end for the terrain's after tiles. */
        boolean ending;
        private List<BoardScene.Tile> loweredSource;
        private List<BoardScene.Tile> lowered;

        Lifts(BoardScene.TileTransition transition) {
            this.transition = transition;
            installedSettings.run(() -> {
                for (var change : transition.changes()) {
                    var high = change.before().elevation() > change.after().elevation() ? change.before() : change.after();
                    var surface = new BoardSurface(coverScene, high);
                    walls.put(change.coords(), surface.straightWalls(surface.sides(coverScene, floor)));
                }
            });
        }

        /** The platforms at {@code progress} of the change, eased in and out, and their lifts at those heights. */
        void move(float progress) {
            float eased = progress * progress * (3 - 2 * progress);
            boolean moved = false;
            for (var change : transition.changes()) {
                float top = MathUtils.lerp(BoardGeometry.surfaceZ(change.before()), BoardGeometry.surfaceZ(change.after()), eased);
                Float previous = heights.put(change.coords(), top);
                moved |= previous == null || previous != top;
            }
            if (!moved) { return; }
            disposeModels();
            GpuTerrainLayer layer = new GpuTerrainLayer();
            installedSettings.run(() -> {
                for (var change : transition.changes()) {
                    addLift(layer, BoardElevator.build(coverScene, change.coords(), heights.get(change.coords()),
                          walls.get(change.coords())));
                }
            });
            layer.finish(models);
        }

        static BoardScene.Tile lower(BoardScene.TileTransition.Change change) {
            return change.before().elevation() < change.after().elevation() ? change.before() : change.after();
        }

        /** {@code scene}'s tiles with each moving hex at its lower height; the same list for the same tiles. */
        List<BoardScene.Tile> lowered(BoardScene scene) {
            if (scene.tiles() != loweredSource) {
                List<BoardScene.Tile> tiles = new ArrayList<>(scene.tiles());
                for (var change : transition.changes()) {
                    int index = tiles.indexOf(scene.tile(change.coords()));
                    if (index >= 0) { tiles.set(index, lower(change)); }
                }
                loweredSource = scene.tiles();
                lowered = List.copyOf(tiles);
            }
            return lowered;
        }

        /** {@code chunk}'s draws without the moving hexes' tops and lifts. */
        Hidden hidden(Chunk chunk) {
            return hidden.computeIfAbsent(chunk, ignored -> {
                List<TileRange> ranges = new ArrayList<>();
                for (var change : transition.changes()) {
                    TileMesh mesh = chunk.tileMeshes.get(change.coords());
                    if (mesh != null) { ranges.addAll(mesh.ranges); }
                }
                return ranges.isEmpty() ? Hidden.NONE
                      : new Hidden(without(chunk, ranges, Layer.SOLID), without(chunk, ranges, Layer.OVERLAY),
                            without(chunk, ranges, Layer.PAINT), false);
            });
        }

        /** The moving hexes' tops, as their chunks draw them without their lifts, moved to their platforms' heights. */
        private List<Top> tops() {
            List<Top> result = new ArrayList<>();
            for (var change : transition.changes()) {
                Coords at = change.coords();
                Chunk chunk = chunks.get(at.getX() / CHUNK_SIZE * chunkRows + at.getY() / CHUNK_SIZE);
                Top top = tops.get(at);
                if (top == null || top.chunk() != chunk) {
                    TileMesh mesh = chunk.tileMeshes.get(at);
                    var kept = mesh == null ? List.<TileRange>of() : mesh.ranges.stream().filter(range -> !range.lift()).toList();
                    top = new Top(chunk, within(chunk, kept, Layer.SOLID), within(chunk, kept, Layer.OVERLAY),
                          within(chunk, kept, Layer.PAINT));
                    tops.put(at, top);
                }
                float rise = heights.get(at) - BoardGeometry.surfaceZ(coverScene.tile(at));
                for (Renderable part : top.ground()) { part.worldTransform.setToTranslation(0, 0, rise); }
                for (Renderable part : top.overlays()) { part.worldTransform.setToTranslation(0, 0, rise); }
                for (Renderable part : top.paint()) { part.worldTransform.setToTranslation(0, 0, rise); }
                result.add(top);
            }
            return result;
        }

        void render(ModelBatch target, Environment lighting) {
            for (Top top : tops()) { renderRetained(top.ground(), target, lighting); }
            for (ModelInstance model : models) { target.render(model, lighting); }
        }

        void renderOverlays(ModelBatch target, Environment lighting) {
            for (Top top : tops()) {
                renderRetained(top.overlays(), target, lighting);
                renderRetained(top.paint(), target, lighting);
            }
        }

        float offset(Coords coords) {
            for (var change : transition.changes()) {
                if (change.coords().equals(coords)) { return heights.get(coords) - BoardGeometry.surfaceZ(change.after()); }
            }
            return 0;
        }

        private void disposeModels() {
            models.forEach(model -> model.model.dispose());
            models.clear();
        }

        @Override public void dispose() {
            disposeModels();
            tops.clear();
            hidden.clear();
        }
    }

    /** The draws of the chunk's {@code layer} without {@code removed}'s ranges in it; the meshes and materials stay theirs. */
    private static Array<Renderable> without(Chunk chunk, List<TileRange> removed, Layer layer) {
        var ranges = removed.stream().filter(range -> range.layer() == layer)
              .sorted(Comparator.comparingInt(TileRange::offset)).toList();
        if (ranges.isEmpty()) { return null; }
        Array<Renderable> result = new Array<>();
        for (Renderable source : GpuTerrainDepth.snapshot(chunk.models(layer))) {
            int start = source.meshPart.offset, end = start + source.meshPart.size;
            for (TileRange range : ranges) {
                if (range.mesh() != source.meshPart.mesh || range.offset() >= end || range.offset() + range.count() <= start) { continue; }
                append(result, source, start, Math.max(start, range.offset()));
                start = Math.min(end, range.offset() + range.count());
            }
            append(result, source, start, end);
        }
        return result;
    }

    /** The draws of the chunk's {@code layer} within {@code kept}'s ranges in it; the meshes and materials stay theirs. */
    private static Array<Renderable> within(Chunk chunk, List<TileRange> kept, Layer layer) {
        Array<Renderable> result = new Array<>();
        for (Renderable source : GpuTerrainDepth.snapshot(chunk.models(layer))) {
            int start = source.meshPart.offset, end = start + source.meshPart.size;
            for (TileRange range : kept) {
                if (range.layer() == layer && range.mesh() == source.meshPart.mesh) {
                    append(result, source, Math.max(start, range.offset()), Math.min(end, range.offset() + range.count()));
                }
            }
        }
        return result;
    }

    private static void append(Array<Renderable> result, Renderable source, int start, int end) {
        if (start >= end) { return; }
        Renderable part = new Renderable().set(source);
        part.meshPart.offset = start;
        part.meshPart.size = end - start;
        result.add(part);
    }

    /** A road coat of the route pieces: a road's, a deck's or a tunnel floor's; other coats are the ground's. */
    private static boolean routeCoat(RoadPatch patch) { return patch.flat() || patch.source().road() != BoardRoad.Kind.NONE; }

    /** {@code at}'s road coats in {@code side}, as {@link #roads} draws them. */
    private static List<RoadPatch> coats(RouteSide side, Coords at) {
        return side.infrastructure().roads().getOrDefault(at, List.of()).stream().filter(GpuTerrain::routeCoat).toList();
    }

    /**
     * Whether two road coats of {@code at} are drawn alike ({@link #roads}): the same material, finish and triangles, and
     * the same mask texels under those triangles, which hold the tint and fading. Paint of a shared mask outside them
     * is not drawn there.
     */
    private static boolean sameCoat(Coords at, RoadPatch was, RoadPatch shown) {
        var before = was.patch();
        var after = shown.patch();
        if (was.flat() != shown.flat() || !before.texture().equals(after.texture()) || before.repeat() != after.repeat()
              || !GpuRoads.attribute(before).equals(GpuRoads.attribute(after))
              || !Objects.equals(GpuRoads.material(was.source(), was.flat(), before.texture()),
                    GpuRoads.material(shown.source(), shown.flat(), after.texture()))
              || !was.triangles().equals(shown.triangles())) { return false; }
        return was.mask().equals(shown.mask()) || Objects.equals(GpuRoads.visibleMask(at, was.mask(), was.triangles()),
              GpuRoads.visibleMask(at, shown.mask(), shown.triangles()));
    }

    private static boolean sameBridge(BoardBridge.Shape before, BoardBridge.Shape after) {
        return before == after || before != null && after != null && before.surface() == after.surface()
              && before.level() == after.level() && before.facets().equals(after.facets());
    }

    /** {@code scene}'s surfaces and shared infrastructure of {@code coords}, as a chunk at {@code lod} prepares them. */
    private record RouteSide(BoardScene scene, Map<Coords, BoardSurface> surfaces, Infrastructure infrastructure) {
        static RouteSide of(BoardScene scene, List<Coords> coords, TerrainLod lod, TerrainSettings settings, boolean columns) {
            Map<Coords, BoardSurface> surfaces = new ConcurrentHashMap<>();
            var tiles = coords.stream().map(scene::tile).toList();
            tiles.parallelStream().forEach(tile -> settings.run(() -> surfaces.put(tile.coords(),
                  columns ? BoardSurface.columns(scene, tile, lod) : new BoardSurface(scene, tile, lod))));
            return new RouteSide(scene, surfaces, prepareInfrastructure(scene, tiles, lod, settings, surfaces, () -> { },
                  new TerrainLoadProgress(), new GpuRoads.Masks(), columns));
        }
    }

    /** Whether {@code at} can hold route pieces in {@code scene}: its own, or road coats reaching it from a neighbour. */
    private static boolean routed(BoardScene scene, Coords at) {
        var tile = scene.tile(at);
        if (tile.features().stream().anyMatch(feature -> routeFeature(tile, feature))) { return true; }
        for (int direction = -1; direction < 6; direction++) {
            var source = direction < 0 ? tile : scene.neighbor(tile, direction);
            if (source != null && BoardRoad.rendered(source)) { return true; }
        }
        return false;
    }

    /** Both sides of the route pieces of the routed candidates ({@link #routed}) at {@code lod}, and those that differ. */
    record RouteChange(TerrainLod lod, RouteSide was, RouteSide shown, List<Coords> changed) { }

    /**
     * Of {@code candidates}, those whose route pieces the committed builders make differently in {@code after} than in
     * {@code before} at {@code lod}: walls, rails, bridges, road furniture and the road coats reaching the tile, also
     * where only a neighbour's join changes them. CPU only.
     */
    private static RouteChange compare(BoardScene before, BoardScene after, List<Coords> candidates, TerrainLod lod,
          TerrainSettings settings, boolean columns) {
        var routed = candidates.stream().filter(at -> routed(before, at) || routed(after, at)).toList();
        var was = RouteSide.of(before, routed, lod, settings, columns);
        var shown = RouteSide.of(after, routed, lod, settings, columns);
        return new RouteChange(lod, was, shown,
              settings.call(() -> routed.stream().filter(at -> !sameRoutes(was, shown, at)).toList()));
    }

    /** {@link #compare}'s changed tiles. */
    static List<Coords> changedRoutes(BoardScene before, BoardScene after, List<Coords> candidates, TerrainLod lod,
          TerrainSettings settings, boolean columns) {
        return compare(before, after, candidates, lod, settings, columns).changed();
    }

    /** Whether the committed builders' inputs and results for {@code at}'s route pieces agree on both sides. */
    private static boolean sameRoutes(RouteSide was, RouteSide shown, Coords at) {
        var before = was.scene().tile(at);
        var after = shown.scene().tile(at);
        var oldFeatures = BoardFeatures.fittedControls(was.scene(), before).stream().filter(f -> routeFeature(before, f)).toList();
        var features = BoardFeatures.fittedControls(shown.scene(), after).stream().filter(f -> routeFeature(after, f)).toList();
        var oldCoats = coats(was, at);
        var coats = coats(shown, at);
        if (!oldFeatures.equals(features) || !features.isEmpty() && before.elevation() != after.elevation()
              || !Objects.equals(was.infrastructure().bridges().get(at), shown.infrastructure().bridges().get(at))
              || oldCoats.size() != coats.size()
              // A coat on a water hex carries its water's palette (GpuRoads#underWater).
              || !coats.isEmpty() && !before.liquid().equals(after.liquid())
              || IntStream.range(0, coats.size()).anyMatch(i -> !sameCoat(at, oldCoats.get(i), coats.get(i)))
              || !sameBridge(was.infrastructure().bridgeShapes().get(at), shown.infrastructure().bridgeShapes().get(at))) {
            return false;
        }
        if (features.isEmpty()) { return true; }
        for (var feature : features) {
            // A wall is no kit assembly (GpuAssets#building): its layout, compared below, is all its neighbours change.
            if (feature.kind() == BoardScene.FeatureKind.BUILDING && !BoardWall.supports(feature.asset())
                  && (before.cover().interiors() != after.cover().interiors()
                        || HexAppearance.steppedBuilding(before.appearance()) != HexAppearance.steppedBuilding(after.appearance())
                        || !Arrays.equals(ConnectedKit.reach(was.scene(), before, Math.round(feature.height())),
                              ConnectedKit.reach(shown.scene(), after, Math.round(feature.height())))
                        || !Arrays.equals(ConnectedKit.corners(was.scene(), before), ConnectedKit.corners(shown.scene(), after))
                        || !KitDoors.cuts(was.scene(), before, feature).equals(KitDoors.cuts(shown.scene(), after, feature)))) {
                return false;
            }
            if (BoardRail.route(feature) && !BoardRail.layout(was.scene(), before, feature, was.surfaces().get(at),
                  was.infrastructure().bridgeShapes()::get).equals(BoardRail.layout(shown.scene(), after, feature,
                  shown.surfaces().get(at), shown.infrastructure().bridgeShapes()::get))) { return false; }
            if (BoardWall.building(after.cover(), feature) && BoardWall.supports(feature.asset())
                  && !BoardWall.layout(was.scene(), before, feature).equals(BoardWall.layout(shown.scene(), after, feature))) {
                return false;
            }
        }
        return was.surfaces().get(at).groundFaces().equals(shown.surfaces().get(at).groundFaces());
    }

    /**
     * The CPU half of the editor preview's pending infrastructure, on a worker: of {@code candidates}, the tiles whose
     * route pieces differ between {@code before}, the installed scene, and {@code scene}, the pending one, at each
     * one's terrain level ({@link #compare}). {@link #previewRoutes} installs the result. On the render thread.
     */
    CompletableFuture<List<RouteChange>> compareRoutes(BoardScene before, BoardScene scene, Set<Coords> candidates) {
        Map<TerrainLod, List<Coords>> groups = new EnumMap<>(TerrainLod.class);
        for (Coords at : candidates) {
            if (editorTile(at) == null) { continue; }
            var lod = chunks.get(at.getX() / CHUNK_SIZE * chunkRows + at.getY() / CHUNK_SIZE).lod;
            groups.computeIfAbsent(lod, ignored -> new ArrayList<>()).add(at);
        }
        TerrainSettings settings = installedSettings;
        boolean columns = columns();
        return CompletableFuture.supplyAsync(() -> groups.entrySet().stream()
              .map(group -> compare(before, scene, group.getValue(), group.getKey(), settings, columns)).toList());
    }

    /**
     * The editor preview's pending infrastructure ({@link EditorRoutes}) of {@code changes} ({@link #compareRoutes}): the
     * changed tiles replaced by their pieces in the pending scene, or where they keep none, by their installed pieces
     * that go. Installed until the returned preview is disposed. On the render thread.
     */
    EditorRoutes previewRoutes(List<RouteChange> changes) {
        EditorRoutes result = new EditorRoutes();
        try {
            installedSettings.run(() -> {
                for (var change : changes) {
                    var changed = change.changed();
                    if (changed.isEmpty()) { continue; }
                    result.coords.addAll(changed);
                    var shown = pieces(result, change.shown(), changed, change.lod());
                    var gone = changed.stream().filter(at -> shown.get(at).isEmpty()).toList();
                    var removed = gone.isEmpty() ? Map.<Coords, List<ModelInstance>>of()
                          : pieces(result, change.was(), gone, change.lod());
                    for (Coords at : changed) {
                        boolean goes = shown.get(at).isEmpty();
                        var ghosts = goes ? removed.get(at) : shown.get(at);
                        if (ghosts.isEmpty()) { continue; }
                        if (goes) { result.removed.add(at); }
                        result.ghosts.put(at, List.copyOf(ghosts));
                    }
                }
            });
            editorRoutes = result;
            refreshShadows();
            return result;
        } catch (RuntimeException | Error failure) {
            result.dispose();
            throw failure;
        }
    }

    /** {@code side}'s route pieces of {@code coords}, built as a chunk at {@code lod} builds them, owned by {@code owner}. */
    private Map<Coords, List<ModelInstance>> pieces(EditorRoutes owner, RouteSide side, List<Coords> coords, TerrainLod lod) {
        var infrastructure = side.infrastructure();
        var prepared = new Prepared(side.surfaces(), null, null, Map.of(), Map.of(), Map.of(), Map.of(),
              infrastructure.roads(), infrastructure.bridges(), infrastructure.bridgeShapes(), Map.of(), Set.of(), Map.of(), false, infrastructure.authored(),
              Map.of());
        var build = new ChunkBuild(side.scene(), 0, 0, floor, lod, columns(), false, prepared, null,
              new TerrainLoadProgress());
        build.preview = owner;
        owner.carriers.add(build.chunk);
        Map<Coords, List<ModelInstance>> result = new HashMap<>();
        for (Coords at : coords) {
            var tile = side.scene().tile(at);
            build.chunk.tileMeshes.put(at, new TileMesh());
            int first = build.chunk.props.size();
            collectFeatures(build, tile, side.surfaces().get(at), ground(build, at));
            List<ModelInstance> ghosts = new ArrayList<>();
            build.chunk.props.subList(first, build.chunk.props.size()).forEach(prop -> ghosts.add(prop.instance));
            build.layers.get(Layer.SOLID).finish(ghosts);
            build.layers.get(Layer.SOLID).geometry.clear();
            // Only these emitted bridge meshes are owned; feature models stay in the asset library.
            ghosts.stream().skip(build.chunk.props.size() - first).forEach(ghost -> owner.owned.add(ghost.model));
            previewRoads(build, tile, ghosts);
            result.put(at, ghosts);
        }
        return result;
    }

    /** The committed road triangles and coverage masks, with ordinary UVs for the shared ghost shader. */
    private void previewRoads(ChunkBuild build, BoardScene.Tile tile, List<ModelInstance> ghosts) {
        var layer = new GpuTerrainLayer();
        for (RoadPatch patch : build.prepared.roads().getOrDefault(tile.coords(), List.of())) {
            if (!routeCoat(patch)) { continue; }
            Texture mask = build.preview.mask(patch.mask().pixels());
            Material material = new Material(TextureAttribute.createDiffuse(mask), FloatAttribute.createAlphaTest(.01f),
                  IntAttribute.createCullFace(GL20.GL_BACK));
            layer.addTriangles(material, meshes -> {
                for (var triangle : patch.triangles()) {
                    Vector3 normal = new Vector3(triangle.b()).sub(triangle.a()).crs(new Vector3(triangle.c()).sub(triangle.a())).nor();
                    var points = new MeshPartBuilder.VertexInfo[3];
                    int index = 0;
                    for (Vector3 p : List.of(triangle.a(), triangle.b(), triangle.c())) {
                        points[index++] = vertex(p, normal, GpuRoads.maskU(tile.coords(), patch.mask(), p),
                              GpuRoads.maskV(tile.coords(), patch.mask(), p), Color.WHITE);
                    }
                    meshes.get().triangle(points[0], points[1], points[2]);
                }
            });
        }
        List<ModelInstance> roads = new ArrayList<>();
        layer.finish(roads);
        roads.forEach(road -> build.preview.owned.add(road.model));
        ghosts.addAll(roads);
    }

    private boolean replaced(Prop prop) {
        return editorRoutes != null && prop.infrastructure && editorRoutes.coords.contains(prop.coords());
    }

    private static void renderRetained(Array<Renderable> parts, ModelBatch target, Environment lighting) {
        for (Renderable part : parts) {
            part.shader = null; part.environment = lighting; target.render(part);
        }
    }

    /** A previewed chunk draws its props one by one, so the replaced pieces never show under their ghosts. */
    private void renderRetainedProps(Chunk chunk, ModelBatch target, Environment lighting, boolean shadows) {
        for (Prop prop : chunk.cutaways) {
            // An open building's floors cast no shadow: its shell casts the building's.
            if (drawn(prop, shadows) && !(prop.floors && shadows)) { target.render(prop.instance(), lighting); }
        }
    }

    /**
     * The editor preview's ghost of the decal {@code feature} of {@code owner}: its paint on the drawn receivers of every
     * hex it covers, by a chunk's own paint helpers ({@link #paintFaces}, {@link #paintTriangles}), in {@code material}
     * with the paint's image. Null without its image or anything to paint; the model is the caller's.
     */
    Model decalGhost(Coords owner, BoardScene.Feature feature, Material material) {
        var object = feature.decoration();
        Texture texture = assets.decorationPaint(object.asset());
        if (texture == null || coverScene == null) { return null; }
        material.set(TextureAttribute.createDiffuse(texture));
        return installedSettings.call(() -> {
            var builder = new com.badlogic.gdx.graphics.g3d.utils.ModelBuilder();
            builder.begin();
            MeshPartBuilder paint = builder.part("paint", GL20.GL_TRIANGLES, VertexAttributes.Usage.Position
                  | VertexAttributes.Usage.Normal | VertexAttributes.Usage.ColorPacked | VertexAttributes.Usage.TextureCoordinates,
                  material);
            int triangles = 0;
            for (Coords recipient : BoardDecals.footprint(owner, object, coverScene.width(), coverScene.height())) {
                TileMesh mesh = editorTile(recipient);
                if (mesh == null) { continue; }
                Chunk chunk = chunks.get(recipient.getX() / CHUNK_SIZE * chunkRows + recipient.getY() / CHUNK_SIZE);
                var ground = tacticalSurface(coverScene, chunk, recipient, floor).faces();
                var faces = paintFaces(owner, object, recipient, ground, mesh.bridgeShape, mesh.props, coverScene);
                paintTriangles(() -> paint, owner, object, faces);
                triangles += faces.size();
            }
            Model model = builder.end();
            if (triangles == 0) { model.dispose(); return null; }
            return model;
        });
    }

    /**
     * The placements of the objects on the tiles that differ, by identity, between the tiles a chunk last showed and
     * the next ones: the new placement, or null for an object that left them. The map source keeps unchanged tile
     * objects, so an edit reads only the tiles it changed. Without earlier tiles every tile counts as changed.
     */
    private static Map<String, EditorPlacement> changedPlacements(List<BoardScene.Tile> shown, List<BoardScene.Tile> next) {
        boolean all = shown == null || shown.size() != next.size();
        Map<String, EditorPlacement> result = new HashMap<>();
        for (int index = 0; index < next.size(); index++) {
            var tile = next.get(index);
            if (all || shown.get(index) != tile) {
                if (!all) {
                    for (var feature : shown.get(index).features()) {
                        if (feature.decoration() != null) { result.putIfAbsent(feature.decoration().id(), null); }
                    }
                }
                for (var feature : tile.features()) {
                    if (feature.decoration() != null) {
                        Coords owner = feature.kind() == BoardScene.FeatureKind.BUILDING && GpuAuthoredBuilding.supports(feature)
                              ? tile.cover().reference().anchor() : tile.coords();
                        result.put(feature.decoration().id(), new EditorPlacement(owner, feature));
                    }
                }
            }
        }
        return result;
    }

    /** Derived from installed geometry. These are display data, never document state. */
    List<EditorObject> editorObjects(Coords coords) {
        TileMesh tile = editorTile(coords);
        if (tile == null) { return List.of(); }
        return installedSettings.call(() -> {
            List<EditorObject> result = new ArrayList<>(editorProps(coords).stream().filter(prop -> prop.decorationId != null && prop.decorationOwner == null)
                  .map(prop -> new EditorObject(prop.decorationId, new BoundingBox(prop.bounds()),
                        new OrientedBoundingBox(prop.editorBounds, prop.instance().transform), prop.anchorZ() / BoardGeometry.level(),
                        new Vector3(prop.instance().transform.val[Matrix4.M03], prop.instance().transform.val[Matrix4.M13], prop.anchorZ()),
                        (prop.previewFeature == null ? prop.decorationFeature : prop.previewFeature).decoration().placement(),
                        drawn(prop, false), false))
                  .toList());
            Map<String, List<Prop>> structures = new LinkedHashMap<>();
            for (Chunk chunk : chunks) {
                for (Prop prop : chunk.props) {
                    if (coords.equals(prop.owner())) { structures.computeIfAbsent(prop.decorationId, ignored -> new ArrayList<>()).add(prop); }
                }
            }
            structures.forEach((id, shares) -> {
                Prop first = shares.getFirst();
                var shown = first.previewFeature == null ? first.decorationFeature : first.previewFeature;
                var object = shown.decoration();
                BoundingBox box = new BoundingBox().inf();
                shares.forEach(share -> box.ext(share.bounds()));
                BoundingBox local = new BoundingBox().inf();
                shares.forEach(share -> local.ext(share.editorBounds));
                float unit = BoardGeometry.hexScale();
                var outline = new OrientedBoundingBox(local, new Matrix4().scale(unit, unit, unit)
                      .mul(GpuAuthoredBuilding.frame(coords, object, shown.elevation())));
                float z = shown.elevation();
                Vector3 anchor = new Vector3(BoardGeometry.centerX(coords) + (float) object.x() * BoardGeometry.width(),
                      BoardGeometry.centerY(coords) + (float) object.y() * BoardGeometry.height(), z * BoardGeometry.level());
                result.add(new EditorObject(id, box, outline, z, anchor, object.placement(), shares.stream().anyMatch(share -> drawn(share, false)), false));
            });
            result.addAll(editorDecals(coords, tile));
            return result;
        });
    }

    /**
     * The decals {@code coords} owns as drawn: the box of their paint over every hex it covers (a flat footprint on
     * its support), anchored on that support under their anchor. A terrain's own paint (an elevator's plate) is no
     * object, as {@link #decorationHit} has it. The caller holds the installed settings.
     */
    private List<EditorObject> editorDecals(Coords coords, TileMesh tile) {
        List<EditorObject> result = new ArrayList<>();
        if (coverScene == null) { return result; }
        for (PaintedDecal own : tile.paint) {
            var object = own.stamp().object();
            if (!own.stamp().owner().equals(coords) || BoardFeatures.terrainOwned(object)) { continue; }
            BoundingBox box = new BoundingBox().inf();
            float x = BoardGeometry.centerX(coords) + (float) object.x() * BoardGeometry.width();
            float y = BoardGeometry.centerY(coords) + (float) object.y() * BoardGeometry.height();
            // Use the same projected basis as the paint, including tilt, mirror and stretch. V runs down the image;
            // local Y runs up. The box remains on the receiving surface instead of becoming a floating tilted quad.
            var uv = BoardDecals.paintUv(object);
            Matrix4 toLocal = new Matrix4();
            toLocal.val[Matrix4.M00] = (float) uv.ux(); toLocal.val[Matrix4.M01] = (float) uv.uy();
            toLocal.val[Matrix4.M10] = (float) -uv.vx(); toLocal.val[Matrix4.M11] = (float) -uv.vy();
            toLocal.translate(-x, -y, 0);
            BoundingBox local = new BoundingBox().inf();
            Vector3 localPoint = new Vector3();
            float z = Float.NEGATIVE_INFINITY;
            for (Coords recipient : BoardDecals.footprint(coords, object, coverScene.width(), coverScene.height())) {
                TileMesh mesh = editorTile(recipient);
                if (mesh == null) { continue; }
                for (PaintedDecal paint : mesh.paint) {
                    if (!paint.stamp().owner().equals(coords) || !paint.stamp().object().id().equals(object.id())) { continue; }
                    for (var face : paint.faces()) {
                        for (Vector3 corner : List.of(face.a(), face.b(), face.c())) {
                            box.ext(corner.x, corner.y, corner.z + paint.lift());
                            local.ext(localPoint.set(corner.x, corner.y, corner.z + paint.lift()).mul(toLocal));
                        }
                        z = Math.max(z, face.height(x, y));
                    }
                }
            }
            if (box.min.x > box.max.x) { continue; }
            if (!Float.isFinite(z)) { z = box.min.z; }
            result.add(new EditorObject(object.id(), box, new OrientedBoundingBox(local, toLocal.inv()), z / BoardGeometry.level(), new Vector3(x, y, z), object.placement(),
                  true, true));
        }
        return result;
    }

    /**
     * The cut through the actual ground triangles along the horizontal unit axis ({@code axisX}, {@code axisY}) through
     * the hex centre; internal hexes have no exposed vertical wall of their own. With {@code solid}, a see-through
     * liquid's surface gives way to its bed (molten lava stays opaque).
     */
    List<Vector3> editorGroundProfile(Coords coords, float axisX, float axisY, boolean solid) {
        if (editorTile(coords) == null || coverScene == null) { return List.of(); }
        return installedSettings.call(() -> {
            Chunk chunk = chunks.get(coords.getX() / CHUNK_SIZE * chunkRows + coords.getY() / CHUNK_SIZE);
            var surface = tacticalSurface(coverScene, chunk, coords, floor);
            List<BoardSurface.Face> faces = new ArrayList<>(surface.slopes());
            if (solid && !coverScene.tile(coords).liquid().molten()) {
                Set<BoardSurface.Face> liquid = Collections.newSetFromMap(new IdentityHashMap<>());
                liquid.addAll(surface.water());
                surface.top().stream().filter(face -> !liquid.contains(face)).forEach(faces::add);
                surface.faces().stream().filter(face -> face.finish() == BoardSurface.Finish.BED).forEach(faces::add);
            } else {
                faces.addAll(surface.top());
            }
            List<Vector3> samples = new ArrayList<>();
            for (int i = 0; i <= 48; i++) {
                float position = (i / 48f - .5f) * .998f * BoardGeometry.width();
                float x = BoardGeometry.centerX(coords) + position * axisX;
                float y = BoardGeometry.centerY(coords) + position * axisY;
                float z = Float.NEGATIVE_INFINITY;
                for (var face : faces) { z = Math.max(z, face.height(x, y)); }
                if (Float.isFinite(z)) { samples.add(new Vector3(x, y, z)); }
            }
            return samples;
        });
    }

    /** A second camera borrows the installed hex meshes, transforms, materials and animation clocks. */
    void renderEditorSection(Camera camera, Coords coords, String isolate) {
        TileMesh tile = editorTile(coords);
        if (tile == null) { return; }
        installedSettings.call(() -> {
            shadingPass++;
            // This camera also renders stand-alone palette samples, before any main-board pass. Classic's ice reads the
            // per-hex texture too.
            biomes.update(coverScene);
            List<ModelInstance> objects = new ArrayList<>();
            batch.begin(camera);
            try {
                batch.render((out, pool) -> {
                    for (TileRange range : tile.ranges) {
                        if (range.layer() == Layer.CLASSIC_SPRITES || !isolate.isEmpty()) { continue; }
                        Renderable part = pool.obtain();
                        part.worldTransform.idt(); part.material = range.material();
                        part.meshPart.set("editor-section", range.mesh(), range.offset(), range.count(), GL20.GL_TRIANGLES);
                        if (part.material.has(Sculpt.TYPE) || part.material.has(GpuIceShader.TYPE)) {
                            prepareTerrainMaterial(part.material, range.mesh().getVertexAttributes());
                        }
                        out.add(part);
                    }
                }, environment);
                for (Prop prop : editorProps(coords)) {
                    if (prop.floors || !isolate.isEmpty() && !isolate.equals(prop.decorationId)) { continue; }
                    // A close-up: a building or object with mesh levels draws its near one, whatever the board's zoom.
                    var near = prop.near();
                    batch.render(near, environment);
                    objects.add(near);
                }
            } finally { batch.end(); }
            BoundingBox bounds = chunks.get(coords.getX() / CHUNK_SIZE * chunkRows + coords.getY() / CHUNK_SIZE).bounds;
            sectionFade.renderWithGlass(batch, camera, environment, isolate.isEmpty() ? tile.glass : List.of(),
                  () -> sectionFade.render(batch, camera, environment, objects, bounds));
            return null;
        });
    }

    record EditorSectionHit(String object, String component) { }

    /** Side-view picking borrows the same installed model, bridge and ground triangles as board picking. */
    EditorSectionHit editorSectionHit(Coords coords, Ray ray) {
        return installedSettings.call(() -> editorSectionHitInstalled(coords, ray));
    }

    String editorSectionPick(Coords coords, Ray ray) {
        EditorSectionHit hit = editorSectionHit(coords, ray);
        return hit == null || hit.object().isEmpty() ? null : hit.object();
    }

    private EditorSectionHit editorSectionHitInstalled(Coords coords, Ray ray) {
        TileMesh tile = editorTile(coords);
        if (tile == null) { return null; }
        Vector3 point = new Vector3(); float nearest = Float.POSITIVE_INFINITY; EditorSectionHit result = null;
        if (tile.bridgeShape != null) {
            nearest = tile.bridgeShape.hit(ray);
            if (Float.isFinite(nearest)) { result = new EditorSectionHit("", "bridge"); }
        }
        for (Prop prop : editorProps(coords)) {
            if (prop.floors) { continue; }
            String component = component(prop);
            if ((prop.decorationId != null || !component.isEmpty())
                  && hitProp(prop, ray, point) && ray.origin.dst2(point) < nearest) {
                nearest = ray.origin.dst2(point);
                result = new EditorSectionHit(prop.decorationId == null ? "" : prop.decorationId, component);
            }
        }
        if (coverScene != null) {
            var ground = BoardGeometry.hit(coverScene, ray, List.of(coverScene.tile(coords)), floor, this::tacticalSurface);
            if (ground != null && ground.distance() < nearest) { result = new EditorSectionHit("", "ground"); }
        }
        return result;
    }

    /** The Layers component a drawn prop belongs to, or "" (a placed object, plain scenery). */
    private static String component(Prop prop) {
        return prop.industrial ? "industry" : prop.floors || "building".equals(prop.receiver) ? "building"
              : "bridge".equals(prop.receiver) ? "bridge" : prop.tree() ? "vegetation" : prop.structure ? "fuelTank" : "";
    }

    /** A Select click's hit and the Layers component of what is drawn there. */
    record EditorPick(BoardGeometry.Hit hit, String component) { }

    /**
     * What a Select click takes: the nearest thing drawn under the pointer, trees and industrial cover included, and the
     * Layers component it belongs to. A liquid's surface is Water; what belongs to no component is the Ground of its
     * hex ({@link #decorationHit} picks the placed objects themselves).
     */
    EditorPick editorPick(BoardScene scene, Ray ray) {
        if (!ready(scene)) { return null; }
        return installedSettings.call(() -> {
            Prop[] struck = new Prop[1];
            BoardGeometry.Hit hit = hitInstalled(presentation(scene), ray, true, false, false, Float.POSITIVE_INFINITY, false, struck);
            if (hit == null) { return null; }
            String component = struck[0] != null ? component(struck[0]) : hit.receiver().equals("bridge") ? "bridge"
                  : hit.face() == null ? "water" : "ground";
            return new EditorPick(hit, component.isEmpty() ? "ground" : component);
        });
    }

    /**
     * Native editor selection uses the same installed instances and triangle picker as both board cameras. Water is
     * see-through: an object or a decal beneath its surface stays pickable, down to its bed.
     */
    DecorationHit decorationHit(BoardScene scene, Ray ray) {
        if (!ready(scene)) { return null; }
        return installedSettings.call(() -> {
            BoardGeometry.Hit solid = hitInstalled(presentation(scene), ray, true, false, false, Float.POSITIVE_INFINITY, true);
            float nearest = solid == null ? Float.POSITIVE_INFINITY : solid.distance() + .001f;
            DecorationHit result = null;
            Vector3 point = new Vector3();
            for (Chunk chunk : chunks) {
                if (!Intersector.intersectRayBoundsFast(ray, chunk.bounds)) { continue; }
                for (Prop prop : chunk.props) {
                    // What this view draws: by the stand or as object parts; the Tactical View draws no placed plant.
                    if (prop.decorationId != null && drawn(prop, false) && hitProp(prop, ray, point)
                          && ray.origin.dst2(point) <= nearest) {
                        nearest = ray.origin.dst2(point);
                        // Authored meshes already contain their base height; their instance translates only in XY.
                        float anchorZ = prop.decorationOwner == null ? prop.instance().transform.val[Matrix4.M23]
                              : (prop.previewFeature == null ? prop.decorationFeature : prop.previewFeature).elevation() * BoardGeometry.level();
                        result = new DecorationHit(prop.decorationOwner == null ? prop.coords() : prop.owner(), prop.decorationId, nearest, anchorZ);
                    }
                }
                for (TileMesh tile : chunk.tileMeshes.values()) {
                    for (PaintedDecal paint : tile.paint) {
                        // A terrain's own paint (an elevator's plate) is no object: the hex beneath is picked.
                        if (BoardFeatures.terrainOwned(paint.stamp().object())) { continue; }
                        for (var face : paint.faces()) {
                            if (Intersector.intersectRayTriangle(ray, new Vector3(face.a()).add(0, 0, paint.lift()),
                                  new Vector3(face.b()).add(0, 0, paint.lift()), new Vector3(face.c()).add(0, 0, paint.lift()), point)
                                  && ray.origin.dst2(point) <= nearest) {
                                nearest = ray.origin.dst2(point);
                                result = new DecorationHit(paint.stamp().owner(), paint.stamp().object().id(), nearest, point.z);
                            }
                        }
                    }
                }
            }
            return result;
        });
    }

    /** Hover and clicks use the ground beneath foliage and industrial cover, which have no occupiable floors. */
    BoardGeometry.Hit selectionHit(BoardScene scene, Ray ray) {
        return hit(scene, ray, false);
    }

    /** Placement uses the same triangles, restricted to ground and authored supporting structures. */
    BoardGeometry.Hit placementHit(BoardScene scene, Ray ray) {
        if (!ready(scene)) { return null; }
        return installedSettings.call(() -> hitInstalled(presentation(scene), ray, true, true, false));
    }

    /**
     * The levels a unit can stand on, the one rule for the hover outline in the game and the editor: the ground or a
     * water surface, a bridge deck, or a building's storey or roof. Placed objects, trees, industrial cover and fuel
     * tanks are looked through, whatever their height.
     */
    BoardGeometry.Hit walkableHit(BoardScene scene, Ray ray) {
        if (!ready(scene)) { return null; }
        return installedSettings.call(() -> hitInstalled(presentation(scene), ray, false, false, true));
    }

    /** Physical hits for attack effects still include foliage. */
    BoardGeometry.Hit hit(BoardScene scene, Ray ray) {
        return hit(scene, ray, true);
    }

    /** A flight segment cannot reach chunks beyond its endpoint. */
    BoardGeometry.Hit hit(BoardScene scene, Ray ray, float length) {
        if (!ready(scene)) { return null; }
        return installedSettings.call(() -> hitInstalled(presentation(scene), ray, true, false, false, length));
    }

    private BoardGeometry.Hit hit(BoardScene scene, Ray ray, boolean includeFoliage) {
        if (!ready(scene)) { return null; }
        return installedSettings.call(() -> hitInstalled(presentation(scene), ray, includeFoliage));
    }

    private BoardGeometry.Hit hitInstalled(BoardScene scene, Ray ray, boolean includeFoliage) {
        return hitInstalled(scene, ray, includeFoliage, false, false);
    }

    private BoardGeometry.Hit hitInstalled(BoardScene scene, Ray ray, boolean includeFoliage, boolean placement, boolean walkable) {
        return hitInstalled(scene, ray, includeFoliage, placement, walkable, Float.POSITIVE_INFINITY);
    }

    private BoardGeometry.Hit hitInstalled(BoardScene scene, Ray ray, boolean includeFoliage, boolean placement, boolean walkable,
          float length) {
        return hitInstalled(scene, ray, includeFoliage, placement, walkable, length, false);
    }

    /** With {@code throughWater} a see-through liquid's surface gives way to its bed ({@link BoardGeometry#hit}). */
    private BoardGeometry.Hit hitInstalled(BoardScene scene, Ray ray, boolean includeFoliage, boolean placement, boolean walkable,
          float length, boolean throughWater) {
        return hitInstalled(scene, ray, includeFoliage, placement, walkable, length, throughWater, null);
    }

    /** {@code struck}, when given, receives the prop the returned hit lies on, or null for a bridge shape or the ground. */
    private BoardGeometry.Hit hitInstalled(BoardScene scene, Ray ray, boolean includeFoliage, boolean placement, boolean walkable,
          float length, boolean throughWater, Prop[] struck) {
        // The caller has selected the installed coordinate system. A source snapshot that update has not yet
        // received still uses the authoritative-snapshot fallback, as before.
        boolean finished = tiles == scene.tiles();
        Coords result = null;
        float nearest = length * length;
        boolean hardSurface = false;
        String receiver = "ground";
        List<BoardScene.Tile> candidates = new ArrayList<>();
        Vector3 hit = new Vector3();
        for (int index = 0; index < chunks.size(); index++) {
            Chunk chunk = chunks.get(index);
            if (!Intersector.intersectRayBoundsFast(ray, chunk.bounds)) {
                continue;
            }
            if (Float.isFinite(length) && Intersector.intersectRayBounds(ray, chunk.bounds, hit)
                  && ray.origin.dst2(hit) > nearest) { continue; }
            // Reuse render bounds before invoking the shared surface picker; a pointer event must not
            // inspect six neighbors and allocate geometry bounds for every hex of a 40,000-hex board.
            if (finished) { chunkTiles(scene, index, candidates); }
            // Each graphics mode picks the installed bridge facets that its opaque layer draws.
            for (var entry : chunk.tileMeshes.entrySet()) {
                var bridge = entry.getValue().bridgeShape;
                if (bridge == null) { continue; }
                // No one stands on a pier: the hover outline looks past it to the deck or the ground.
                var span = bridge.pick(scene, entry.getKey(), ray, !walkable, nearest);
                if (span != null) {
                    nearest = span.distance();
                    result = span.coords();
                    hardSurface = span.hardSurface();
                    receiver = span.receiver();
                    if (struck != null) { struck[0] = null; }
                }
            }
            for (Prop prop : chunk.props) {
                if (placement && prop.receiver == null || walkable && !"building".equals(prop.receiver)
                      && !"bridge".equals(prop.receiver) && !prop.floors) { continue; }
                // What the zoom hides is looked through. What the Tactical View hides is still picked (shown).
                if ((prop.tree() || prop.industrial) && !includeFoliage || !shown(prop, false)) { continue; }
                // A structure giving way is no longer there to pick: its pieces fall where the pointer looks through.
                if (prop.building != null && destruction.started(prop.coords())) { continue; }
                if ((placement || walkable ? hitSupport(prop, ray, hit) : hitProp(prop, ray, hit))) {
                    float distance = ray.origin.dst2(hit);
                    if (distance < nearest) {
                        nearest = distance;
                        // What a terrain owns (its rail, a woods' container yard) is terrain: as on a bridge, the
                        // hex under the point is picked, not its owner (under a crane's boom, the hex it reaches over).
                        var footprint = prop.terrainOwned() ? BoardGeometry.tile(scene, hit.x, hit.y) : null;
                        result = footprint == null ? prop.coords() : footprint.coords();
                        hardSurface = prop.hardSurface;
                        receiver = prop.receiver != null ? prop.receiver
                              : prop.floors ? "building" : "ground";
                        if (struck != null) { struck[0] = prop; }
                    }
                }
            }
        }
        pickingSurfaces.columns(columns());
        BoardGeometry.Hit groundHit = finished
              ? BoardGeometry.hit(scene, ray, candidates, floor, null, this::tacticalSurface, throughWater)
              : BoardGeometry.hit(scene, ray, scene.tiles(), BoardGeometry.floor(scene), pickingSurfaces, null, throughWater);
        if (groundHit != null && groundHit.distance() <= nearest) {
            if (struck != null) { struck[0] = null; }
            return groundHit;
        }
        return result == null ? null : new BoardGeometry.Hit(result, nearest, hardSurface, receiver);
    }

    /** Authored helpers supply standing surfaces; visual antennas and dishes cannot become roofs. */
    private boolean hitSupport(Prop prop, Ray ray, Vector3 hit) {
        if (prop.supportTriangles == null) { return hitProp(prop, ray, hit); }
        if (prop.supportTriangles.isEmpty()) { return false; }
        Matrix4 inverse = new Matrix4(prop.instance().transform).inv();
        Ray local = new Ray(new Vector3(ray.origin).mul(inverse), new Vector3(ray.direction).rot(inverse));
        if (!Intersector.intersectRayTriangles(local, prop.supportTriangles, hit)) { return false; }
        hit.mul(prop.instance().transform); return true;
    }

    /** Shared by scenery placement and picking; zoom does not change the supporting solid. */
    private boolean hitProp(Prop prop, Ray ray, Vector3 hit) {
        if (!Intersector.intersectRayBoundsFast(ray, prop.bounds())) { return false; }
        Matrix4 inverse = new Matrix4(prop.instance().transform).inv();
        // A ray down the very seam where pieces meet (a building hex's centre, where its roof pieces' corners lie) can
        // slip between their triangles: a hair aside, it lands.
        float aside = .3f * BoardGeometry.hexScale();
        for (float[] offset : SEAM_ASIDE) {
            // Transform the direction directly: Ray.mul subtracts distant points and loses picking precision.
            Ray local = new Ray(new Vector3(ray.origin).add(offset[0] * aside, offset[1] * aside, 0).mul(inverse),
                  new Vector3(ray.direction).rot(inverse));
            boolean found = prop.building != null ? prop.building.hit(local, hit)
                  : isFlag(prop) ? Intersector.intersectRayTriangles(local, triangles(prop.instance().model), hit)
                  : Intersector.intersectRayTriangles(local, pickingTriangles(prop, local), hit);
            if (found) {
                hit.mul(prop.instance().transform);
                return true;
            }
        }
        return false;
    }

    /**
     * The prop's picking triangles {@code local}, its ray in model space, can meet: for a vertical ray, as falling pieces
     * and placement cast them, only those over its point (TriangleGrid), so an authored building share's thousands are not
     * all tested for every piece, every step.
     */
    private List<Vector3> pickingTriangles(Prop prop, Ray local) {
        if (prop.plantLayout != null) {
            // A generated plant's prop holds a shared empty level model: its solid is its near level's triangles
            // (BoardIndustrial#triangles, routed from the installed board), made on a worker at its first pick with their
            // grid for vertical rays and kept until the next commit (#dropScarModels). Until they land the pick meets
            // its machines' boxes (GpuAssets#industrialBoxes), made here without routing.
            BoardScene board = coverScene;
            TerrainSettings scope = scope();
            java.util.function.Supplier<PlantSolid> solidOf = () -> inScope(scope, () -> {
                var triangles = BoardIndustrial.triangles(routedOr(board, prop.coords, prop.plantLayout));
                return new PlantSolid(triangles, triangles.size() < TriangleGrid.LEAST * 3 ? null : TriangleGrid.of(triangles));
            });
            // Captures and previews (no level dissolves) make them at once, as they make the plants' lists.
            var job = plantTriangles.computeIfAbsent(prop.coords, coords -> dissolveLevels ? CompletableFuture.supplyAsync(solidOf)
                  : completed(solidOf));
            if (!job.isDone()) { return plantBoxes.computeIfAbsent(prop.coords, coords -> assets.industrialBoxes(prop.plantLayout)); }
            if (job.isCompletedExceptionally()) {
                // A failed job is logged once and replaced by the machines' boxes, which later picks meet.
                List<Vector3> boxes = plantBoxes.computeIfAbsent(prop.coords, coords -> assets.industrialBoxes(prop.plantLayout));
                try { job.join(); } catch (java.util.concurrent.CompletionException | java.util.concurrent.CancellationException failed) {
                    LOGGER.error(failed, "Plant picking triangles at {} failed: picks meet its machines' boxes", prop.coords);
                }
                plantTriangles.put(prop.coords, CompletableFuture.completedFuture(new PlantSolid(boxes, null)));
                return boxes;
            }
            PlantSolid solid = job.join();
            if (solid.grid() == null || Math.abs(local.direction.x) > 1e-6f || Math.abs(local.direction.y) > 1e-6f) { return solid.triangles(); }
            return solid.grid().at(local.origin.x, local.origin.y);
        }
        if (prop.pickingTriangles != null) { return prop.pickingTriangles; }
        var triangles = featureTriangles.computeIfAbsent(prop.pickingModel, GpuTerrain::triangles);
        if (triangles.size() < TriangleGrid.LEAST * 3 || Math.abs(local.direction.x) > 1e-6f
              || Math.abs(local.direction.y) > 1e-6f) { return triangles; }
        return featureGrids.computeIfAbsent(prop.pickingModel, model -> TriangleGrid.of(triangles))
              .at(local.origin.x, local.origin.y);
    }

    /**
     * Triangles bucketed by their extent seen from above: a vertical ray at (x, y) meets only those of its cell, in their
     * order, and so finds the same nearest hit as against them all.
     */
    private record TriangleGrid(float minX, float minY, float cell, int columns, int rows, List<List<Vector3>> cells) {
        /** Fewer triangles than this are tested as they are. */
        static final int LEAST = 256;
        /** Cells along the longer side. */
        private static final int SIDE = 24;

        static TriangleGrid of(List<Vector3> triangles) {
            var bounds = new BoundingBox().inf();
            triangles.forEach(bounds::ext);
            float cell = Math.max(Math.max(bounds.getWidth(), bounds.getHeight()) / SIDE, 1e-3f);
            int columns = (int) Math.floor(bounds.getWidth() / cell) + 1, rows = (int) Math.floor(bounds.getHeight() / cell) + 1;
            List<List<Vector3>> cells = new ArrayList<>(columns * rows);
            for (int i = 0; i < columns * rows; i++) { cells.add(new ArrayList<>()); }
            for (int i = 0; i + 2 < triangles.size(); i += 3) {
                Vector3 a = triangles.get(i), b = triangles.get(i + 1), c = triangles.get(i + 2);
                int c0 = (int) Math.floor((Math.min(a.x, Math.min(b.x, c.x)) - bounds.min.x) / cell);
                int c1 = (int) Math.floor((Math.max(a.x, Math.max(b.x, c.x)) - bounds.min.x) / cell);
                int r0 = (int) Math.floor((Math.min(a.y, Math.min(b.y, c.y)) - bounds.min.y) / cell);
                int r1 = (int) Math.floor((Math.max(a.y, Math.max(b.y, c.y)) - bounds.min.y) / cell);
                for (int row = Math.max(0, r0); row <= Math.min(rows - 1, r1); row++) {
                    for (int column = Math.max(0, c0); column <= Math.min(columns - 1, c1); column++) {
                        var list = cells.get(row * columns + column);
                        list.add(a); list.add(b); list.add(c);
                    }
                }
            }
            return new TriangleGrid(bounds.min.x, bounds.min.y, cell, columns, rows, cells);
        }

        List<Vector3> at(float x, float y) {
            int column = (int) Math.floor((x - minX) / cell), row = (int) Math.floor((y - minY) / cell);
            return column < 0 || row < 0 || column >= columns || row >= rows ? List.of() : cells.get(row * columns + column);
        }
    }

    /** Where {@link #hitProp} casts again, in turn, when its ray finds nothing: the ray itself first. */
    private static final float[][] SEAM_ASIDE = { { 0, 0 }, { .6f, .8f }, { -.8f, .6f }, { -.6f, -.8f }, { .8f, -.6f } };

    static List<Vector3> triangles(Model model) { return triangles(model.nodes, part -> true); }

    static List<Vector3> triangles(Node node) { return triangles(List.of(node), part -> true); }

    /** Each root's model-space triangles, reading a shared mesh's buffers once across all roots of a kit. */
    static Map<String, List<Vector3>> nodeTriangles(Iterable<Node> nodes, java.util.function.Predicate<NodePart> parts) {
        Map<String, List<Vector3>> result = new HashMap<>();
        Map<Mesh, float[]> vertices = new HashMap<>();
        Map<Mesh, short[]> indices = new HashMap<>();
        for (Node node : nodes) {
            List<Vector3> points = new ArrayList<>();
            triangles(node, parts, points, vertices, indices);
            result.put(node.id, points);
        }
        return result;
    }

    /** The triangles of {@code nodes}' enabled parts that {@code parts} accepts, in model space. */
    static List<Vector3> triangles(Iterable<Node> nodes, java.util.function.Predicate<NodePart> parts) {
        List<Vector3> result = new ArrayList<>();
        Map<Mesh, float[]> vertices = new HashMap<>();
        Map<Mesh, short[]> indices = new HashMap<>();
        for (Node node : nodes) { triangles(node, parts, result, vertices, indices); }
        return result;
    }

    private static void triangles(Node node, java.util.function.Predicate<NodePart> parts, List<Vector3> result,
          Map<Mesh, float[]> vertexCache, Map<Mesh, short[]> indexCache) {
        for (var part : node.parts) {
            if (!part.enabled || part.meshPart.primitiveType != GL20.GL_TRIANGLES || !parts.test(part)) { continue; }
            Mesh mesh = part.meshPart.mesh;
            int stride = mesh.getVertexSize() / Float.BYTES;
            int offset = mesh.getVertexAttribute(VertexAttributes.Usage.Position).offset / Float.BYTES;
            float[] vertices = vertexCache.computeIfAbsent(mesh,
                  key -> key.getVertices(new float[key.getNumVertices() * stride]));
            short[] indices = indexCache.computeIfAbsent(mesh, key -> {
                short[] values = new short[key.getNumIndices()];
                key.getIndices(values);
                return values;
            });
            Vector3[] corners = new Vector3[3];
            for (int index = part.meshPart.offset; index + 2 < part.meshPart.offset + part.meshPart.size; index += 3) {
                for (int k = 0; k < 3; k++) {
                    int at = (indices.length == 0 ? index + k : Short.toUnsignedInt(indices[index + k])) * stride + offset;
                    corners[k] = new Vector3(vertices[at], vertices[at + 1], vertices[at + 2]).mul(node.globalTransform);
                }
                // A zero-area triangle (a repeated corner) has no plane: Intersector reads it as holding every point and
                // returns the ray's origin, which would beat every real hit.
                if (new Vector3(corners[1]).sub(corners[0]).crs(new Vector3(corners[2]).sub(corners[0])).len2() < 1e-6f) {
                    continue;
                }
                result.add(corners[0]);
                result.add(corners[1]);
                result.add(corners[2]);
            }
        }
        for (Node child : node.getChildren()) { triangles(child, parts, result, vertexCache, indexCache); }
    }

    /**
     * The 3D Graphics: with {@code columns} (Classic) every later build lays each hex as its tileset
     * column ({@link GpuTilesetTerrain}) and keeps only its structures, routes and placed objects: no relief, water or
     * lava field, plant, road or biome. The next {@link #update} after a change rebuilds the whole board, and until it
     * commits {@link #ready} is false, so the view shows its loading stage either way.
     */
    void setColumns(boolean columns) { this.columns = columns; }

    void setTessellation(boolean tessellation) { this.tessellation = tessellation; }

    /** The battle view's scene for the shadow map's size (GpuTerrainShadows.setScene). */
    void setShadowScene(float pixels, boolean high) { shadowMap.setScene(pixels, high); }

    /** The switch, which the installed chunks follow once the terrain is ready (unlike {@link #columns()}). */
    boolean tessellation() { return tessellation; }

    /** Whether the installed chunks are the Classic columns. */
    boolean columns() { return installedColumns; }

    /**
     * The Tactical View's draw rule, with no rebuild: scatter, grass and biome vegetation hide; everything else draws as
     * in every view. Only the shadow map is redrawn.
     */
    void setScatterHidden(boolean hidden) {
        if (scatterHidden == hidden) { return; }
        scatterHidden = hidden;
        shadowMap.invalidate();
    }

    boolean scatterHidden() { return scatterHidden; }

    /** Native checks: the twin draws of the last depth pre-pass. */
    int prepassDraws() { return prepassDraws; }

    /**
     * Native checks: whether a prop page the last frame showed has a merge still to make. A merge changes
     * the draw order, so where surfaces tie in depth, a few pixels change when it lands. Scar and paint overlays are
     * excluded from opaque-scene readiness.
     */
    boolean pagesMerging() {
        return propBatch.merging() || levelsPending;
    }

    /** Loading can spend a full CPU frame preparing the existing visible batches before handing over to play. */
    void prewarmPages() {
        long deadline = System.nanoTime() + 16_000_000;
        propBatch.advance(deadline);
    }

    /** In render's colour stage: whether a depth pre-pass drew, so the scene depth holds its surfaces. */
    boolean prepassed() { return prepassed; }

    /** The opaque batch's render context, for a pass in render's colour stage (GpuAmbientOcclusion). */
    RenderContext renderContext() { return batch.getRenderContext(); }

    /** Native checks: each generic colour program with a depth twin, and the twin. */
    Map<Shader, Shader> prepassTwins() { return Collections.unmodifiableMap(prepassTwins); }

    /**
     * A chunk just installed draws its structures about to fall at the level their falls were prepared at
     * (TerrainFalls#hold), whatever level its build gave them: their cuts and lists stay the ones made.
     */
    private void holdFalls(Chunk chunk) {
        boolean changed = false;
        for (Prop prop : chunk.props) {
            changed |= falls.hold(prop);
            falls.store(prop);
        }
        if (changed) { recacheProps(chunk); }
    }

    private void recacheProps(Chunk chunk) {
        chunk.levelsPacked = levelFrame;
        scarSurfaceRevision++;
        GpuPropBatch.disposeMeshes(chunk.shadowPropRenderables);
        chunk.shadowPropRenderables.clear();
        refall(chunk);
    }

    /**
     * Snapshots the chunk's props without the structures that lie as pieces (GpuDestruction), stamped with the falls'
     * revision: a chunk kept at another detail level is snapshotted again when it comes back (replaceDetail).
     */
    void refall(Chunk chunk) {
        refall(chunk, chunkRows);
    }

    /** {@code rows}: the chunk rows of the board the chunk is built for, whose hexes key its parts (#hexKey). */
    private void refall(Chunk chunk, int rows) {
        chunk.cacheProps(destruction::taken, this::byReference, at -> hexKey(at, rows), clock, levelDissolve());
        // Its stand leaves felled trees out: it is gathered again only when the falls changed since.
        if (chunk.fallsRevision != destruction.revision()) { chunk.refell(destruction::felled); }
        chunk.fallsRevision = destruction.revision();
    }

    /**
     * {@link #refall}, where the falls changed since the chunk's snapshots: its snapshots are made again only where that
     * changes them (Chunk#fallsChange), as a taken structure is hidden by its hex's key, and its stand only where its
     * felled trees changed (Chunk#refell). A strike's commit had every chunk snapshotted and every list written again.
     */
    private void refallChanged(Chunk chunk) {
        if (chunk.fallsChange(destruction::taken, this::byReference)) {
            refall(chunk);
            return;
        }
        chunk.refell(destruction::felled);
        chunk.fallsRevision = destruction.revision();
    }

    /**
     * Structures, their roofs' objects or trees of the chunk were just taken for their pieces (TerrainFalls). A taken
     * hex's building parts are hidden by its key (#syncHidden): the chunk is snapshotted again only where a taken prop
     * stands in its packed caches, and its stand gathered again only where it holds a felled tree.
     */
    void fallen(Chunk chunk) {
        for (Prop prop : chunk.cutaways) {
            // A packed prop leaves its packed caches as it falls.
            if (destruction.shown(prop.coords())
                  && chunk.packs(prop) && (TerrainFalls.structure(prop) || falls.hides(prop, false))) {
                refall(chunk);
                return;
            }
        }
        for (Prop prop : chunk.props) {
            if (!prop.scatter && prop.standing() && destruction.felled(prop.instance().transform)) {
                chunk.refell(destruction::felled);
                break;
            }
        }
        chunk.fallsRevision = destruction.revision();
    }

    /** A hex's key among the instanced lists (GpuIndirectInstances#hide): dense over the board's hexes. */
    private int hexKey(Coords at) { return hexKey(at, chunkRows); }

    /** {@link #hexKey} on a board of {@code rows} chunk rows. */
    private static int hexKey(Coords at, int rows) { return at.getX() * rows * CHUNK_SIZE + at.getY(); }

    /** The chunk rows of a board of this scene's height. */
    private static int chunkRows(BoardScene scene) { return (scene.height() + CHUNK_SIZE - 1) / CHUNK_SIZE; }

    /** The falls' revisions the GPU-driven path last hid the taken and the casting hexes for (#syncHidden). */
    private int hiddenFalls = -1, hiddenCasting = -1;

    /**
     * The GPU-driven path hides the building parts of the hexes whose structures lie as pieces: from their pieces' coming
     * on (GpuDestruction#shown) in the colour and depth passes, where they stand as the structure stood until they give
     * way; from their first
     * moving piece on in the shadow map (GpuDestruction#casting), whose cached map keeps their standing shadow until
     * then. Those the Tactical View hides ({@link #hiddenBuildings}) it hides in all three.
     */
    private void syncHidden() {
        boolean buildings = hiddenBuildingsSynced != hiddenBuildingsRevision;
        hiddenBuildingsSynced = hiddenBuildingsRevision;
        if (buildings || hiddenFalls != destruction.revision()) {
            hiddenFalls = destruction.revision();
            java.util.BitSet keys = keys(destruction.shown());
            indirect.hide(GpuIndirectInstances.Pass.COLOUR, keys, ++hideRevision);
            indirect.hide(GpuIndirectInstances.Pass.DEPTH, keys, hideRevision);
        }
        if (buildings || hiddenCasting != destruction.castingRevision()) {
            hiddenCasting = destruction.castingRevision();
            indirect.hide(GpuIndirectInstances.Pass.SHADOW, keys(destruction.casting()), ++hideRevision);
        }
    }

    /** The keys of these hexes and of those the Tactical View hides ({@link #hiddenBuildings}). */
    private java.util.BitSet keys(Set<Coords> hexes) {
        java.util.BitSet keys = new java.util.BitSet();
        for (Coords at : hexes) { keys.set(hexKey(at)); }
        for (Coords at : hiddenBuildings) { keys.set(hexKey(at)); }
        return keys;
    }

    /** Whether {@code bounds} (a valid box) reaches the XY rectangle. */
    private static boolean reaches(BoundingBox bounds, float minX, float minY, float maxX, float maxY) {
        return bounds.isValid() && bounds.max.x >= minX && bounds.min.x <= maxX && bounds.max.y >= minY
              && bounds.min.y <= maxY;
    }

    /**
     * Whether a program of these families (bits by ordinal, -1 any) reads no authored finish: no emission (map or
     * glow), metallic or scattering. A family's own materials (SCULPT_MATERIALS, FLOORS) count for its programs only;
     * every other sculpt layer counts for all. The shared cliff,
     * bank and meadow materials other programs read are role materials too: a finish on one counts for its owners'
     * programs. The direct shader then discards those channels before live effects (plainSculptFinishFlag); volcanic
     * programs retain their procedural emission. This reads the sculpt arrays already owned by the assets.
     */
    private boolean plainSculptFinish(int families) {
        var finish = assets.finishArrays(FINISHES, SCULPT_LAYERS.size());
        for (int material = 0; material < SCULPT_LAYERS.size(); material++) {
            int owners = ownedBy(SCULPT_LAYERS.get(material));
            if (finished(finish, material) && (owners == 0 || (owners & families) != 0)) { return false; }
        }
        return true;
    }

    /** Whether a sculpt layer declares emission (map or glow), metallic or scattering (nonnegative map means are zero
     *  only where every texel is). */
    private static boolean finished(GpuAssets.FinishArrays finish, int material) {
        return finish.tint()[material * 4 + 3] >= 0 || finish.glow()[material * 3] != 0
              || finish.glow()[material * 3 + 1] != 0 || finish.glow()[material * 3 + 2] != 0
              || finish.surface()[material * 4 + 1] != 0 || finish.surface()[material * 4 + 2] != 0;
    }

    /** The families whose own materials (SCULPT_MATERIALS, FLOORS) a sculpt layer is, bits by ordinal; 0 for none. */
    private static int ownedBy(String layer) {
        int owners = 0;
        for (BoardScene.Surface family : BoardScene.Surface.values()) {
            if (Arrays.asList(SCULPT_MATERIALS[family.ordinal()]).contains(layer) || layer.equals(FLOORS[family.ordinal()])) {
                owners |= 1 << family.ordinal();
            }
        }
        return owners;
    }

    /** The finish arrays {@link #finishMask} was taken from: an asset reload makes new ones. */
    private Object finishingFor;
    /** {@link #finishFamilies}, for {@link #finishingFor}. */
    private int finishMask;

    /**
     * The families whose own materials declare a finish (bits by ordinal): their programs hold the FINISH kind. The
     * render thread's: the prefixes ask it; the worker threads' builds never do.
     */
    private int finishFamilies() {
        var finish = assets.finishArrays(FINISHES, SCULPT_LAYERS.size());
        if (finish != finishingFor) {
            int families = 0;
            for (int material = 0; material < SCULPT_LAYERS.size(); material++) {
                if (finished(finish, material)) { families |= ownedBy(SCULPT_LAYERS.get(material)); }
            }
            finishMask = families;
            finishingFor = finish;
        }
        return finishMask;
    }

    /** The pool a layer's meshes live in at a level (the draw buckets' layers); null: buffers of their own. */
    private GpuGeometryPool geometryPool(Layer layer, TerrainLod lod) {
        boolean far = lod == TerrainLod.FAR;
        return switch (layer) {
            case SOLID -> far ? farGround : detailGround;
            case OVERLAY, PAINT -> far ? farGeometry : detailGeometry;
            default -> null;
        };
    }

    /** Forgets every draw bucket: materials changed in place, or their chunks left (GpuBucketBridge#clear). */
    private void clearBuckets() {
        groundBuckets.clear();
        overlayBuckets.clear();
    }

    /**
     * The chunks near to far along {@code camera}'s direction, by their place on the board: the order a ground
     * bucket draws its rows in, so the ground behind a hill fails the depth test instead of being shaded, also where
     * no depth pre-pass draws. It follows the view's direction alone: panning and zooming keep it.
     */
    private int[] groundOrder(Camera camera) {
        if (groundOrder.length != chunks.size() || groundRows != chunkRows
              || !groundDirection.equals(camera.direction)) {
            groundDirection.set(camera.direction);
            groundRows = chunkRows;
            float[] depth = new float[chunks.size()];
            Integer[] order = new Integer[depth.length];
            Vector3 centre = new Vector3();
            for (int i = 0; i < depth.length; i++) {
                depth[i] = chunks.get(i).bounds.getCenter(centre).dot(camera.direction.x, camera.direction.y, 0);
                order[i] = i;
            }
            // A stable sort: chunks at one depth stay in the board's order.
            Arrays.sort(order, (left, right) -> Float.compare(depth[left], depth[right]));
            groundOrder = Arrays.stream(order).mapToInt(Integer::intValue).toArray();
        }
        return groundOrder;
    }

    /**
     * Shows the opaque ground of the chunks in view to its buckets (#groundOrder), but where hexes of a chunk are
     * hidden (render draws what is left of it). A chunk's rows are made on first show.
     */
    private void showGround(Camera camera, java.util.BitSet inView) {
        for (int chunkIndex : groundOrder(camera)) {
            if (!inView.get(chunkIndex)) { continue; }
            Chunk chunk = chunks.get(chunkIndex);
            if (hidden(chunk).ground() != null) { continue; }
            GroundResources ground = chunk.ground;
            if (!groundBuckets.current(ground.terrainParts)) {
                ground.terrainParts = groundBuckets.parts(ground.terrainRenderables, terrainBatch::eligible);
            }
            groundBuckets.show(ground.terrainParts);
        }
    }

    /** The prop page of a chunk: a fixed square of {@link GpuPropBatch#CHUNKS_PER_PAGE} chunks a side. */
    private int propPage(int chunkIndex) {
        int size = GpuPropBatch.CHUNKS_PER_PAGE, rows = (chunkRows + size - 1) / size;
        return chunkIndex / chunkRows / size * rows + chunkIndex % chunkRows / size;
    }

    /** The opaque world, for another camera than the view's (a print): its tops draw directly. */
    void render(Camera camera) {
        render(camera, null, null, false);
    }

    /**
     * The view's opaque world, with a benchmark's stage boundaries: {@code prepassStage} runs after the frame's
     * preparation and gather, {@code colourStage} after the depth pre-pass, before the colour draws.
     */
    void render(Camera camera, Runnable prepassStage, Runnable colourStage) {
        render(camera, prepassStage, colourStage, true);
    }

    private void updateBuildingLights() {
        lavaLighting.setBuildings(chunks.stream().flatMap(chunk -> chunk.props.stream())
              .flatMap(prop -> prop.drawnLights.stream()).toList());
    }

    private void render(Camera camera, Runnable prepassStage, Runnable colourStage, boolean view) {
        if (view) { flagView = camera; }
        if (TerrainField.ON) { fieldWeights(camera); }
        // A changed lighting configuration returns every surface to its generic program before anything draws.
        if (familyPrograms.configure(environment)) {
            terrainBatch.clear();
            clearBuckets();
            startFamilySession();
        }
        // Cosmetic relief layers are Enhanced-only. Routes belong to both graphics modes.
        boolean terrain = !installedColumns;
        // Upload before the render context tracks bound texture units for this pass; Classic's ice reads the biomes'
        // too.
        biomes.update(coverScene);
        // The ground under the view, which the meadow's blades place themselves on: drawn again only when it changed.
        if (terrain && !scatterHidden) {
            groundCover.prepare(coverScene, camera, grass && switches.get(BoardSwitch.MEADOW_SHARE) > 0, switches,
                  this::gatherGroundMap);
        }
        canopyTable(camera);
        shadingPass++;
        updateDetail(camera);
        packLevels();
        lavaLighting.update(coverScene, terrain, 1 - environmentLighting.daylight());
        if (terrain) {
            groundDamage.update(coverScene);
            surfaceScars.update(coverScene);
            surfaceScars.prepare(this::scarSources, this::scarSources, scarSurfaceRevision);
            groundDamage.upload();
        }
        batch.begin(camera);
        syncHidden();
        indirect.begin(GpuIndirectInstances.Pass.COLOUR);
        indirect.begin(GpuIndirectInstances.Pass.TREE_COLOUR);
        propBatch.begin();
        boolean orthographic = camera.projection.val[Matrix4.M33] != 0;
        groundBuckets.begin();
        java.util.BitSet inView = inView(camera);
        nearPipes(camera);
        for (int chunkIndex = 0; chunkIndex < chunks.size(); chunkIndex++) {
            Chunk chunk = chunks.get(chunkIndex);
            boolean visible = inView.get(chunkIndex);
            chunk.viewed = visible;
            boolean scatterVisible = terrain && !scatterHidden && visible && chunk.scatterVisible;
            boolean standVisible = terrain && !scatterHidden && visible && chunk.standVisible;
            Hidden hidden = hidden(chunk);
            boolean packed = !hidden.props();
            // The 3D relief, or the Classic columns, in the chunk's opaque layer: its buckets' rows (showGround), but
            // where hexes of it are hidden.
            if (visible && hidden.ground() != null) { renderRetained(hidden.ground(), batch, environment); }
            int propPage = propPage(chunkIndex);
            propBatch.add(chunk.shadowPropRenderables, propPage, visible && packed);
            propBatch.add(chunk.scatterRenderables, propPage, scatterVisible);
            propBatch.add(chunk.routeRenderables, propPage, visible && packed);
            // Its modules' list is written only when the chunk replaces its snapshot; panning only culls it.
            if (visible && packed) {
                indirect.add(GpuIndirectInstances.Pass.COLOUR, indirectShared(chunk));
                addPlants(GpuIndirectInstances.Pass.COLOUR, chunk);
                addLeaving(chunk);
            }
            if (visible && !packed) {
                renderRetainedProps(chunk, batch, environment, false);
                // Its plants have no model of their own to draw one by one: their list draws them still.
                addPlants(GpuIndirectInstances.Pass.COLOUR, chunk);
            }
            if (terrain) {
                // By snapshot, each tree at its own level, its dissolve riding in its instance (#standList).
                if (visible) {
                    indirect.add(GpuIndirectInstances.Pass.TREE_COLOUR,
                          chunk.standList = standList(chunk.standList, chunk.stand, -1, false));
                }
                if (standVisible) {
                    indirect.add(GpuIndirectInstances.Pass.TREE_COLOUR,
                          chunk.scatterList = standList(chunk.scatterList, chunk.scatterStand, -1, false));
                }
            }
            if (!visible) {
                continue;
            }
            if (packed) {
                addDecorations(chunk, batch, environment, false, false, GpuIndirectInstances.Pass.COLOUR);
            }
        }
        if (lifts != null) { lifts.render(batch, environment); }
        if (!destruction.isEmpty()) {
            batch.render(destruction.nodeFalls(), environment);
            renderFalls(GpuIndirectInstances.Pass.FALL_COLOUR, batch, environment);
        }
        long pageDeadline = System.nanoTime() + GpuMeshPage.BUILD_NANOS;
        propBatch.advance(pageDeadline);
        long remainingPageNanos = Math.max(0, pageDeadline - System.nanoTime());
        // Trees first: the opaque sorter keeps this order of shaders, so the ground hidden under crowns fails the depth
        // test instead of being shaded and painted over.
        renderIndirect(GpuIndirectInstances.Pass.TREE_COLOUR, batch, environment);
        renderIndirect(GpuIndirectInstances.Pass.COLOUR, batch, environment);
        writeShadowLists();
        // One share of the frame for every page merge: props and scars (GpuMeshPage.BUILD_NANOS).
        propBatch.render(batch, environment);
        showGround(camera, inView);
        groundBuckets.render(batch, environment, orthographic && !TerrainField.ON);
        // The depth pre-pass: hidden colour fragments then fail the depth test before they shade. Not on the Classic columns.
        // The gather, the draw order and both flushes stay as they were.
        if (prepassStage != null) { prepassStage.run(); }
        prepassed = terrain && renderPrepass(camera);
        try {
            if (colourStage != null) { colourStage.run(); }
            // Opaque ground cover first, over the pre-pass's depth: the ground it hides then fails the depth test instead
            // of being shaded and painted over, as under tree crowns.
            if (terrain && !scatterHidden) { renderCover(camera); }
            batch.end();
        } finally {
            // Its last draw may have tested EQUAL: passes that enable depth testing directly find the usual LEQUAL.
            if (prepassed) { Gdx.gl.glDepthFunc(GL20.GL_LEQUAL); }
            prepassed = false;
        }
        batch.begin(camera);
        pageDeadline = System.nanoTime() + remainingPageNanos;
        if (terrain && combatScars) {
            surfaceScars.render(camera, batch, environment, coverScene.height(), this::scarShown, pageDeadline);
        }
        overlayBuckets.begin();
        inView = inView(camera);
        for (int chunkIndex = 0; chunkIndex < chunks.size(); chunkIndex++) {
            if (!inView.get(chunkIndex)) { continue; }
            Chunk chunk = chunks.get(chunkIndex);
            Hidden hidden = hidden(chunk);
            // A chunk's road coats and paint are rows of the board's buckets, but where hexes of it are hidden.
            // The chunks are shown in this loop's order, which is the order a bucket draws them in: where coats
            // of two chunks overlap (a bridge apron across their border), the later chunk's blends over.
            if (hidden.overlays() != null) { renderRetained(hidden.overlays(), batch, environment); }
            else {
                overlayBuckets.show(overlayParts(chunk, GpuRoads.linesShown(chunkPixels(camera, chunkIndex))));
            }
            // Classic terrain sprites use the same transparent pass as placed paint.
            chunk.ground.tilesetScenery.forEach(instance -> batch.render(instance, environment));
            if (hidden.paint() != null) { renderRetained(hidden.paint(), batch, environment); }
            else {
                if (chunk.paintRenderables == null) {
                    chunk.paintRenderables = GpuTerrainDepth.snapshot(chunk.authoredPaint);
                }
                if (!overlayBuckets.current(chunk.paintParts)) {
                    chunk.paintParts = overlayBuckets.parts(chunk.paintRenderables);
                }
                overlayBuckets.show(chunk.paintParts);
            }
        }
        if (lifts != null) { lifts.renderOverlays(batch, environment); }
        if (!destruction.isEmpty()) { destruction.overlays(batch, environment); }
        // A perspective view's programs take values per part (#detail): there the coats and the paint draw one by one.
        overlayBuckets.render(batch, environment, orthographic);
        batch.end();
    }

    /** The rows of the chunk's road coats, with the roads' lines or without (GpuRoads#linesShown). */
    private GpuBucketBridge.Parts overlayParts(Chunk chunk, boolean linesShown) {
        GroundResources ground = chunk.ground;
        if (!overlayBuckets.current(ground.overlayParts)) {
            ground.overlayParts = overlayBuckets.parts(GpuTerrainDepth.snapshot(ground.overlays));
            // Both at once: a zoom past the lines' size, which every chunk passes in one frame, then makes neither.
            List<TileRange> lines = new ArrayList<>();
            for (TileMesh tile : chunk.tileMeshes.values()) {
                for (TileRange range : tile.ranges) { if (GpuRoads.lines(range.material())) { lines.add(range); } }
            }
            Array<Renderable> rest = without(chunk, lines, Layer.OVERLAY);
            ground.linelessParts = rest == null ? ground.overlayParts : overlayBuckets.parts(rest);
        }
        return linesShown ? ground.overlayParts : ground.linelessParts;
    }

    /**
     * The depth pre-pass: each gathered opaque draw with a depth twin (twin) draws it first, with colour writes off and
     * this frame's gather, instance data and render state; the colour draws then test their own depth
     * (prepassDepthFunction) without writing it (bindMaterial). Every other draw is unchanged. Whether a twin drew.
     */
    private boolean renderPrepass(Camera camera) {
        prepassDraws = 0;
        if (depthPrepass.isEmpty() && environmentLighting.ambientOcclusion == null
              && !environmentLighting.has(BoardSwitch.RELIEF_PREPASS)) {
            return false;
        }
        // One walk sorts the parts to their twins.
        for (Renderable part : batch.gathered()) {
            Shader twin = twin(part.shader, part.material);
            if (twin == null) { continue; }
            Array<Renderable> group = prepassGroupOf.get(twin);
            if (group == null) {
                if (prepassGroups.size == prepassDrawn.size) { prepassGroups.add(new Array<>()); }
                group = prepassGroups.get(prepassDrawn.size);
                prepassDrawn.add(twin);
                prepassGroupOf.put(twin, group);
            }
            group.add(part);
        }
        if (prepassDrawn.isEmpty()) { return false; }
        RenderContext context = batch.getRenderContext();
        Gdx.gl.glColorMask(false, false, false, false);
        try {
            // Twin by twin, each in gathered order: few program switches, and depth alone does not depend on order.
            for (int twinIndex = 0; twinIndex < prepassDrawn.size; twinIndex++) {
                Shader twin = prepassDrawn.get(twinIndex);
                Array<Renderable> group = prepassGroups.get(twinIndex);
                twin.begin(camera, context);
                try {
                    for (int i = 0; i < group.size; i++) {
                        twin.render(group.get(i));
                        prepassDraws++;
                    }
                } finally { twin.end(); }
            }
        } finally {
            Gdx.gl.glColorMask(true, true, true, true);
            for (int twinIndex = 0; twinIndex < prepassDrawn.size; twinIndex++) {
                prepassGroups.get(twinIndex).clear();
            }
            prepassDrawn.clear();
            prepassGroupOf.clear();
        }
        return true;
    }

    /** The ground map's draws (GpuGroundMap): the installed chunks reaching the rectangle (world units), layer by layer. */
    private void gatherGroundMap(float minX, float minY, float maxX, float maxY, GpuGroundMap.Draws draws) {
        draws.tables(lavaLighting, biomes.width(), biomes.height(), coverScene.width(), coverScene.height());
        for (Chunk chunk : chunks) {
            if (!reaches(chunk.bounds, minX, minY, maxX, maxY)) { continue; }
            if (chunk.paintRenderables == null) { chunk.paintRenderables = GpuTerrainDepth.snapshot(chunk.authoredPaint); }
            draws.chunk(chunk.bounds, chunk.ground.terrainRenderables,
                  GpuTerrainDepth.snapshot(chunk.ground.overlays), chunk.paintRenderables, chunk.ground.waterRenderables,
                  chunk.shadowPropRenderables, chunk.shellParts, chunk.decorationRenderables, chunk.looseDecorations,
                  chunk.routeRenderables);
        }
    }

    /** Whether the installed scene has fields: their plants stand with or without grass, and further out than it. */
    private boolean fields() {
        // Every frame presents a new scene over the same tiles.
        List<BoardScene.Tile> tiles = coverScene == null ? null : coverScene.tiles();
        if (fieldsTiles != tiles) {
            fieldsTiles = tiles;
            fields = tiles != null && tiles.stream().anyMatch(tile -> BoardBiome.kind(tile) == BoardScene.Biome.FIELD);
        }
        return fields;
    }

    /**
     * Ground cover in its own batch (coverBatch), over the pre-pass's depth and before the terrain's colour: adding grass
     * to the colour batch would end its material/page batching.
     */
    private void renderCover(Camera camera) {
        if (coverScene == null) { return; }
        boolean grassShown = grass && switches.get(BoardSwitch.MEADOW_SHARE) > 0;
        boolean coverVisible = GpuGroundCover.visibleAtScale(camera, grassShown, fields(), switches);
        // At a scale where no cover draws, no hexes are gathered; the empty list still releases the plants' buffers.
        coverChunks.clear();
        if (coverVisible || GpuBiomeVegetation.visibleAtScale(camera)) {
            float margin = BoardGeometry.width() * 2;
            for (int index = 0; index < chunks.size(); index++) {
                coverGuard.set(chunks.get(index).bounds);
                coverGuard.min.add(-margin, -margin, 0);
                coverGuard.max.add(margin, margin, 0);
                coverGuard.update();
                if (camera.frustum.boundsInFrustum(coverGuard)) { coverChunks.set(index); }
            }
        }
        if (coverTiles != coverScene.tiles() || !coverChunks.equals(coverShown)) {
            coverTiles = coverScene.tiles();
            coverShown.clear();
            coverShown.or(coverChunks);
            List<BoardScene.Tile> tiles = new ArrayList<>();
            for (int index = coverChunks.nextSetBit(0); index >= 0; index = coverChunks.nextSetBit(index + 1)) {
                chunkTiles(coverScene, index, tiles);
            }
            coverCandidates = List.copyOf(tiles);
        }
        List<BoardScene.Tile> candidates = coverCandidates;
        coverBatch.begin(camera);
        if (coverVisible) {
            for (ModelInstance instance : groundCover.visible()) {
                coverBatch.render(instance, environment);
            }
        }
        for (ModelInstance instance : biomeVegetation.visible(coverScene, camera, candidates, this::planted)) {
            coverBatch.render(instance, environment);
        }
        coverBatch.end();
    }

    /** Bytes of instanced geometry and instance data held on the GPU (GpuIndirectInstances#bytes). */
    long treeGeometryBytes() {
        return indirect.bytes();
    }

    /** Instanced snapshots written so far (GpuIndirectInstances#writes): an unchanged view writes none. */
    long treeInstanceUploads() {
        return indirect.writes();
    }

    /** Water and translucent features follow units, with depth testing but no depth writes. */
    void renderTransparent(Camera camera) {
        shadingPass++;
        waterDepth.invalidate();
        updateDetail(camera);
        biomes.update(coverScene);
        boolean hasWater = waterVisible() && chunks.stream().anyMatch(chunk -> chunk.ground.waterField != null);
        if (hasWater) { waterExposure.update(coverScene); }
        // The pages take every chunk's water, hidden or not, and are prepared before any water draws. Without open
        // water there is no field atlas or depth prepass, but lake ice still draws: a page's mesh would otherwise keep
        // the chunks of the last wet frame, whose water models a partial rebuild has already disposed.
        waterPages.begin();
        int pageRows = (chunkRows + GpuWaterPages.CHUNKS_PER_PAGE - 1) / GpuWaterPages.CHUNKS_PER_PAGE;
        java.util.BitSet inView = inView(camera);
        for (int index = 0; index < chunks.size(); index++) {
            int page = index / chunkRows / GpuWaterPages.CHUNKS_PER_PAGE * pageRows
                  + index % chunkRows / GpuWaterPages.CHUNKS_PER_PAGE;
            waterPages.add(chunks.get(index).ground.waterRenderables, page, inView.get(index), waterVisible());
        }
        waterPages.prepare();
        if (hasWater) {
            // The water goes on beyond the board: a view through it that leaves the board meets a board-edge section's
            // far side, which covers the sky there before the translucent features and the water blend over it.
            batch.begin(camera);
            waterPages.renderBeyond(batch, environment);
            batch.end();
        }
        batch.begin(camera);
        for (int index = 0; index < chunks.size(); index++) {
            if (inView.get(index)) { translucent(chunks.get(index)); }
        }
        batch.end();
        if (!hasWater) {
            batch.begin(camera);
            waterPages.render(batch, environment, false);
            batch.end();
            waterPages.dispose();
            renderOverWater(camera);
            return;
        }
        // Waves need to hide the water behind them at grazing angles. This cheap pass shares both vertices and
        // displacement with the colour pass, and writes the nearest wave or board-edge section into a depth target of
        // its own: the colour pass tests against it, fog stops at it, and the scene's depth keeps the beds for outlines
        // and overlays.
        int scene = waterDepth.begin();
        try {
            batch.begin(camera);
            waterPages.render(batch, environment, true);
            batch.end();
        } finally { Gdx.gl.glBindFramebuffer(GL20.GL_FRAMEBUFFER, scene); }
        batch.begin(camera);
        waterPages.render(batch, environment, false);
        batch.end();
        renderOverWater(camera);
    }

    /**
     * What lies over the water, which no view ray above the ground reaches before them: cutouts' faded texels and the
     * glass, each in its true order, then the scenery's effects.
     */
    private void renderOverWater(Camera camera) {
        List<ModelInstance> panes = new ArrayList<>();
        java.util.BitSet inView = inView(camera);
        for (int index = 0; index < chunks.size(); index++) {
            Chunk chunk = chunks.get(index);
            if (!chunk.glass.isEmpty() && inView.get(index)) { panes.addAll(chunk.glass); }
        }
        // The faded texels, gathered once: each side of the glass draws them, and with none the glass draws alone.
        gatherFades(camera);
        cutoutFade.renderWithGlass(batch, camera, environment, panes, fadesGathered.isEmpty() ? null : () -> {
            batch.begin(camera);
            for (Renderable fade : fadesGathered) { batch.render(fade); }
            cutoutFade.flush(batch, camera, fadeBounds, fadeArea);
        });
        renderSceneryEffects(camera);
    }

    /**
     * The faded texels of cutouts, plants and fences alike (GpuCutoutFade), as #render draws the solid ones, gathered
     * into fadesGathered with their bounds (fadeBounds) and where in the view they can lie (fadeArea).
     */
    private void gatherFades(Camera camera) {
        boolean terrain = !installedColumns;
        batch.begin(camera);
        indirect.begin(GpuIndirectInstances.Pass.FADE);
        fadeBounds.inf();
        GpuCutoutFade.none(fadeArea);
        java.util.BitSet inView = inView(camera);
        for (int index = 0; index < chunks.size(); index++) {
            Chunk chunk = chunks.get(index);
            boolean visible = inView.get(index);
            boolean standVisible = terrain && !scatterHidden && visible && chunk.standVisible;
            boolean fading = false;
            if (terrain) {
                if (visible) {
                    indirect.add(GpuIndirectInstances.Pass.FADE,
                          chunk.standFades = standList(chunk.standFades, chunk.stand, -1, true));
                    fading = chunk.standFades.count() > 0;
                }
                if (standVisible) {
                    indirect.add(GpuIndirectInstances.Pass.FADE,
                          chunk.scatterFades = standList(chunk.scatterFades, chunk.scatterStand, -1, true));
                    fading |= chunk.scatterFades.count() > 0;
                }
            }
            if (!visible) { continue; }
            // The weights' depth range spans every chunk in view, fading or not.
            fadeBounds.ext(chunk.bounds);
            java.util.BitSet shown = new java.util.BitSet();
            for (int i = 0; i < chunk.fadeParts.size; i++) {
                Prop owner = chunk.fadeOwners.get(i);
                if (!drawn(owner, false) || owner.scatter && !standVisible) { continue; }
                Renderable part = chunk.fadeParts.get(i);
                if (!chunk.fadeInstanced.get(i)) {
                    part.shader = null;
                    part.environment = environment;
                    batch.render(part);
                    fading = true;
                } else {
                    shown.set(i);
                }
            }
            if (!shown.isEmpty()) {
                indirect.add(GpuIndirectInstances.Pass.FADE, fadeList(chunk), fadeSelection(chunk, shown));
                fading = true;
            }
            if (fading) {
                // A plant's lower levels reach past its near level's box, which chunk.bounds holds: a scatter bush's
                // by up to half its size, a tree's by under a tenth. A hex each way holds them.
                float reach = BoardGeometry.width();
                fadeReach.min.set(chunk.bounds.min).sub(reach, reach, reach);
                fadeReach.max.set(chunk.bounds.max).add(reach, reach, reach);
                GpuCutoutFade.cover(fadeArea, camera, fadeReach);
            }
        }
        renderIndirect(GpuIndirectInstances.Pass.FADE, batch, environment);
        // Felled trees keep the faded texels they had standing (GpuDestruction), unculled as they fall.
        if (destruction.groveCount() > 0) {
            indirect.begin(GpuIndirectInstances.Pass.FALL_FADE);
            destruction.addFades();
            renderIndirect(GpuIndirectInstances.Pass.FALL_FADE, batch, environment);
            fadeBounds.ext(destruction.bounds(new BoundingBox()));
            // Their texels fall with them, away from where they stood.
            GpuCutoutFade.whole(fadeArea);
        }
        // Standing trees lean in a blast's wind beyond their chunk's bounds (tree-instances.glsl, swayBegin).
        if (shockCount > 0) { GpuCutoutFade.whole(fadeArea); }
        batch.take(fadesGathered);
        batch.end();
    }

    private void renderSceneryEffects(Camera camera) {
        fungus.begin();
        geysers.begin();
        for (Chunk chunk : chunks) {
            fungus.add(chunk.spores, camera);
            geysers.add(chunk.geysers, camera);
        }
        fungus.render(camera, clock, breeze);
        geysers.render(camera, clock, gravity, breeze, atmosphere == null ? Color.WHITE : atmosphere.groundLight());
    }

    int geyserParticles() { return geysers.particles(); }

    int fungusParticles() { return fungus.particles(); }

    long fungusClouds() {
        return chunks.stream().flatMap(chunk -> chunk.spores.stream()).filter(GpuFungus.Emitter::cloud).count();
    }

    private void updateLight(BoardScene.Light next) {
        light = next;
        shadowMap.invalidate();
        fitShadowBounds();
        applyLight();
    }

    private void fitShadowBounds() {
        shadowBounds.inf();
        chunks.forEach(chunk -> shadowBounds.ext(chunk.bounds));
    }

    void setAtmosphere(BoardAtmosphere.Lighting next) {
        // Color and fog cannot change a shadow's geometry. The light is applied every time: it is cheap, and Color
        // equality rounds to 8 bits, too coarse for night light and wrong above 1.
        if (atmosphere == null || next == null || !atmosphere.direction().equals(next.direction())) {
            shadowMap.invalidate();
        }
        atmosphere = next;
        applyLight();
    }

    /** Live shading preview; changing it needs no geometry, atlas or shadow rebuild. */
    void setNormalMaps(boolean enabled) { normalMaps = enabled; }

    /** The quality switches to draw with, the view's each frame before terrain preparation. */
    void setSwitches(BoardSwitches next) {
        // Detail levels follow the detail scale (TerrainLod.select): a still camera selects again.
        if (switches.get(BoardSwitch.DETAIL_SCALE) != next.get(BoardSwitch.DETAIL_SCALE)) { detailPixelsPerUnit = Float.NaN; }
        switches = next;
        assets.setTerrainAnisotropy(next.get(BoardSwitch.TERRAIN_ANISOTROPY));
    }

    BoardSwitches switches() { return switches; }

    /**
     * Live grass visibility (the Grass blades option): the meadows' grass and their banks' rims, not the fields' plants.
     * Hidden grass skips its buffers and drawing without rebuilding the terrain.
     */
    void setGrass(boolean enabled) {
        grass = enabled;
    }

    /** The Grass height option: a multiple of the height of every blade but a field's plants. */
    void setGrassHeight(float height) {
        grassHeight = height;
    }

    /**
     * Test hook for Object LoD, which the game keeps on: whether objects under a quarter hex hide while a hex is under
     * {@link TreeLod#SMALL_OBJECTS} pixels. A switch redraws the shadows at once; a zoom crossing waits for the next redraw.
     */
    void setSmallObjects(boolean enabled) {
        if (smallObjects == enabled) { return; }
        smallObjects = enabled;
        detailPixelsPerUnit = Float.NaN;
        shadowMap.invalidate();
    }

    /** The editor objects that draw and pick at every zoom; derived from the editor's published selection and hover. */
    void keepShown(Set<String> ids) {
        if (!pinned.equals(ids)) { pinned = Set.copyOf(ids); }
    }

    /**
     * Whether this pass draws this prop: what the zoom shows ({@link #shown}), and none of a building the Tactical View
     * hides ({@link #hiddenWithBuilding}). No packed prop is small: only placed objects are, and they are never packed.
     */
    private boolean drawn(Prop prop, boolean shadows) {
        if (falls.hides(prop, shadows) || hiddenWithBuilding(prop)) { return false; }
        if (prop.floors && chunks.get(prop.coords.getX() / CHUNK_SIZE * chunkRows
              + prop.coords.getY() / CHUNK_SIZE).hiddenInteriors.contains(prop.coords)) { return false; }
        return !replaced(prop) && shown(prop, shadows);
    }

    /**
     * Whether the Tactical View hides this prop with the building of its hex ({@link #hiddenBuildings}): every one
     * there but its trees, routes and industrial structures.
     */
    private boolean hiddenWithBuilding(Prop prop) {
        return !hiddenBuildings.isEmpty() && hiddenBuildings.contains(prop.coords()) && !prop.tree() && !prop.route()
              && !prop.industrial;
    }

    private void translucent(Chunk chunk) {
        for (int i = 0; i < chunk.translucentParts.size; i++) {
            Prop owner = chunk.translucentOwners.get(i);
            if (!drawn(owner, false)) { continue; }
            Renderable part = chunk.translucentParts.get(i);
            if (GpuCrystalTransmission.ruby(part.material)) { continue; }
            part.shader = null;
            part.environment = environment;
            batch.render(part);
        }
    }

    /**
     * Whether the zoom shows this prop, the rule picking follows in every view: small objects hide while zoomed out, but
     * selected and hovered editor objects stay shown, though never in the shadow map.
     */
    private boolean shown(Prop prop, boolean shadows) {
        return !prop.small || !smallHidden
              || !shadows && prop.decorationId != null && !pinned.isEmpty() && pinned.contains(prop.decorationId);
    }

    /** A combat scar on a prop draws only while the prop does; scars on the terrain always draw. */
    private boolean scarShown(GpuSurfaceScars.Receiver receiver) {
        var coords = receiver.coords();
        if (receiver.prop() < 0 || !smallHidden && hiddenBuildings.isEmpty() || coverScene.tile(coords) == null) {
            return true;
        }
        var tile = chunks.get(coords.getX() / CHUNK_SIZE * chunkRows + coords.getY() / CHUNK_SIZE).tileMeshes.get(coords);
        return tile == null || receiver.prop() >= tile.props.size() || drawn(tile.props.get(receiver.prop()), false);
    }

    /**
     * A chunk's placed object parts for this pass, in every view. The parts of an object the zoom or the Tactical View
     * hides are skipped ({@link #drawn}).
     * <p>
     * KEEP IN SYNC with the packed caches of buildings and scenery in the same passes: Chunk#shadowProps (#render,
     * #renderDepth). Only placed objects hide by size.
     */
    private void addDecorations(Chunk chunk, ModelBatch target, Environment environment, boolean shadows,
          boolean sunlight, GpuIndirectInstances.Pass indirectPass) {
        if (shadows) {
            if (!sunlight) { translucentGeometry(chunk, target, true); }
        } else {
            // Cloudy ruby transports light inside its body, but its visible boundary writes solid camera depth.
            // Intergrown crystals cannot be correctly ordered as whole alpha-blended prisms.
            for (int i = 0; i < chunk.translucentParts.size; i++) {
                Renderable part = chunk.translucentParts.get(i);
                if (!GpuCrystalTransmission.ruby(part.material) || !drawn(chunk.translucentOwners.get(i), false)) { continue; }
                part.shader = null;
                part.environment = environment;
                target.render(part);
            }
        }
        indirect.add(indirectPass, indirectDecorations(chunk), shownDecorations(chunk, shadows));
        for (int i = 0; i < chunk.looseDecorations.size; i++) {
            Prop owner = chunk.looseOwners.get(i);
            if (!drawn(owner, shadows) || shadows && isFlag(owner)) { continue; }
            Renderable part = chunk.looseDecorations.get(i);
            part.shader = null;
            part.environment = environment;
            target.render(part);
        }
    }

    /** The chunk's placed objects this pass draws (#addDecorations' rule), as a GPU-driven snapshot. */
    private GpuIndirectInstances.Instances indirectDecorations(Chunk chunk) {
        // Written once a refill of the chunk's objects, for every pass: which of them a pass draws is chosen as it adds
        // them (#shownDecorations).
        Chunk.Dissolving dissolving = chunk.dissolving;
        return chunk.indirectDecorations = indirect.list(chunk.indirectDecorations, chunk.decorationRenderables,
              chunk.decorationsRevision, dissolving == null ? chunk.decorationRenderables : dissolving.parts(), null,
              dissolving == null ? null : dissolving.began());
    }

    /** Which of the chunk's placed objects' parts this pass draws (#addDecorations' rule), by their index: the pass's own. */
    private java.util.BitSet shownDecorations(Chunk chunk, boolean shadows) {
        Chunk.Dissolving dissolving = chunk.dissolving;
        Array<Prop> owners = dissolving == null ? chunk.decorationOwners : dissolving.owners();
        java.util.BitSet shown = new java.util.BitSet(owners.size);
        for (int i = 0; i < owners.size; i++) {
            // While one dissolves, the shadows draw its level at rest alone (Chunk#cacheDecorations).
            if (dissolving != null
                  && (shadows ? !Float.isNaN(dissolving.began().get(i)) : dissolving.shadows().get(i))) { continue; }
            if (drawn(owners.get(i), shadows)) { shown.set(i); }
        }
        return shown;
    }

    /** A tree stand of the terrain's as a GPU-driven snapshot (GpuTreeInstances#list). */
    private GpuIndirectInstances.Instances standList(GpuIndirectInstances.Instances current, GpuTreeInstances.Stand stand,
          int level, boolean fades) {
        return trees.list(indirect, current, stand, level, fades);
    }

    /**
     * The chunk's tree and scatter stands in a depth pass of the GPU-driven path: each tree at its own level
     * ({@code level} -1, as the colour pass draws them), or all at the shadow map's {@code level}. The scatter stand
     * always draws each plant at its own level: its plants cast as the view draws them, a bush that has dissolved to
     * none (TreeLod#SCATTER) no shadow.
     */
    private void addStands(Chunk chunk, GpuIndirectInstances.Pass pass, int level, boolean visible, boolean standVisible) {
        if (visible) {
            indirect.add(pass, level < 0 ? (chunk.standList = standList(chunk.standList, chunk.stand, -1, false))
                  : (chunk.standShadows = standList(chunk.standShadows, chunk.stand, level, false)));
        }
        if (standVisible) {
            indirect.add(pass, chunk.scatterList = standList(chunk.scatterList, chunk.scatterStand, -1, false));
        }
    }

    /** The chunk's fading cutouts' instanced parts (fadeParts) as a GPU-driven snapshot, written with its objects. */
    private GpuIndirectInstances.Instances fadeList(Chunk chunk) {
        if (GpuIndirectInstances.holds(chunk.fadeList, chunk.fadeParts, chunk.decorationsRevision)) { return chunk.fadeList; }
        Array<Renderable> parts = new Array<>();
        chunk.fadeListParts = new IntArray();
        FloatArray dissolves = chunk.fadeDissolves == null ? null : new FloatArray();
        for (int i = 0; i < chunk.fadeParts.size; i++) {
            Renderable part = chunk.fadeParts.get(i);
            if (chunk.fadeInstanced.get(i)) {
                parts.add(part);
                chunk.fadeListParts.add(i);
                if (dissolves != null) { dissolves.add(chunk.fadeDissolves.get(i)); }
            }
        }
        return chunk.fadeList = indirect.list(chunk.fadeList, chunk.fadeParts, chunk.decorationsRevision, parts, null,
              dissolves);
    }

    /** The fade list's parts among {@code shown} (their places among fadeParts), as the list's own selection. */
    private static java.util.BitSet fadeSelection(Chunk chunk, java.util.BitSet shown) {
        java.util.BitSet result = new java.util.BitSet(chunk.fadeListParts.size);
        for (int i = 0; i < chunk.fadeListParts.size; i++) {
            if (shown.get(chunk.fadeListParts.get(i))) { result.set(i); }
        }
        return result;
    }

    /**
     * A chunk's generated industrial plants and their list, without keys: nothing hides them per hex. Their machines
     * and fittings are instances of the plant kit's pieces, which GpuIndirectInstances' pools hold once for every list;
     * each plant's pipework is its own mesh ({@code own}, {@code bytes} of geometry), placed while the list lives and
     * freed when it goes (#dropPlants).
     */
    record PlantCache(List<PlantPlace> key, Array<Renderable> parts, GpuIndirectInstances.Instances list, List<Mesh> own, long bytes) { }

    private record PlantDissolve(PlantCache leaving, GpuIndirectInstances.Instances list, float until) { }

    /** Start on delivery, however long the pipework took. Only the instance records are temporary. */
    private PlantDissolve dissolvePlants(PlantCache leaving, PlantCache arriving) {
        int count = leaving.parts().size + arriving.parts().size;
        Array<Renderable> parts = new Array<>(count);
        parts.addAll(leaving.parts());
        parts.addAll(arriving.parts());
        FloatArray starts = new FloatArray(count);
        for (int i = 0; i < count; i++) { starts.add(i < leaving.parts().size ? -clock : clock); }
        return new PlantDissolve(leaving, indirect.list(null, parts, 0, parts, null, starts), clock + TreeLod.DISSOLVE);
    }

    private void finishPlantDissolve(Chunk chunk) {
        if (chunk.plantDissolve == null) { return; }
        GpuIndirectInstances.release(chunk.plantDissolve.list());
        retiredPlants.add(chunk.plantDissolve.leaving());
        chunk.plantDissolve = null;
    }

    /** A plant of a list: its level's model and transform, the same in a chunk's coarse, fine and rebuilt versions. */
    private record PlantPlace(Model model, String transform) { }

    /** The plant lists, drawn or idle (#idlePlants), by their plants: shared by the versions of a chunk. */
    private final Map<List<PlantPlace>, PlantCache> plantCaches = new HashMap<>();
    /** The chunks' plants' pipework being made on a worker, by their plants (#takePlants). */
    private final Map<List<PlantPlace>, CompletableFuture<List<GpuAssets.Pipework>>> plantJobs = new HashMap<>();
    /**
     * Lists no installed chunk draws, oldest first, kept placed while their pipework stays within
     * BoardIndustrial#NEAR_PIPEWORK_BYTES (#idleBytes): a zoom or pan back to their levels takes them again instead of
     * making and placing them anew (#releaseRetiredPlants).
     */
    private final java.util.LinkedHashMap<List<PlantPlace>, PlantCache> idlePlants = new java.util.LinkedHashMap<>();
    private long idleBytes;

    /** The frame of the last commit (#takePlants). */
    private long plantCommitFrame = -2;

    /**
     * The chunk's plant list to {@code pass}, made (or found) when the chunk first draws it and again once its plants
     * took other levels. A chunk that waits for it draws the list it has, a new chunk none.
     */
    private void addPlants(GpuIndirectInstances.Pass pass, Chunk chunk) {
        if (chunk.plantCache == null && chunk.plants() == 0) { return; }
        // A rapid zoom can request several more levels during a dissolve. Finish the pair, then take the latest.
        if (chunk.plantDissolve == null && (chunk.plantCache == null || chunk.plantsChanged)) { takePlants(chunk); }
        if (chunk.plantDissolve != null && pass != GpuIndirectInstances.Pass.SHADOW) {
            indirect.add(pass, chunk.plantDissolve.list());
        } else if (chunk.plantCache != null && chunk.plantCache.list() != null) {
            indirect.add(pass, chunk.plantCache.list());
        }
    }

    /**
     * The chunk takes the list of its plants at their levels, keyed by them: their machines are instances
     * of the plant kit's shared pieces; their pipework (only their layouts are kept) is made for the levels they take
     * now. A list kept idle under the key is taken again. A live view has a worker make the pipework (it routes the
     * runs) and installs it within PLANT_FRAME_BYTES a frame (#install); the chunk draws the list it has until then
     * (#animate gives waiting chunks their turn); a job, or an install, its chunk no longer waits for is dropped.
     * Captures and previews, and the frames that first draw a commit's terrain, make it at once.
     */
    private void takePlants(Chunk chunk) {
        chunk.plants();
        List<PlantPlace> key = new ArrayList<>(chunk.plantCount + 1);
        List<ModelInstance> instances = new ArrayList<>(chunk.plantCount);
        List<GpuAssets.PlantLevel> levels = new ArrayList<>(chunk.plantCount);
        List<Coords> plantCoords = new ArrayList<>(chunk.plantCount);
        int place = 0;
        for (Prop prop : chunk.cutaways) {
            if (!prop.cachedPlant) { continue; }
            key.add(new PlantPlace(prop.instance.model, chunk.plantPlaces.get(place++)));
            instances.add(prop.instance);
            levels.add(new GpuAssets.PlantLevel(prop.plantLayout, prop.level(), nearPipesFine));
            plantCoords.add(prop.coords);
        }
        // The frames that first draw a commit's terrain make their lists at once, as captures and previews do: the
        // render thread waits for the workers to route them, so no plant shows without its pipework.
        boolean atOnce = !dissolveLevels || instances.isEmpty() || frames <= plantCommitFrame + 1;
        // Inside the near pipework's budget or not (#nearPipes): a near plant outside it keeps the middle strips.
        boolean nearPipes = nearPipeChunks.contains(chunk);
        key.add(new PlantPlace(null, nearPipes ? (nearPipesFine ? "fine near pipework" : "coarse near pipework") : "middle pipework"));
        if (chunk.plantJob != null && !chunk.plantJob.equals(key)) {
            plantJobs.remove(chunk.plantJob);
            dropInstall(chunk.plantJob);
        }
        chunk.plantJob = null;
        PlantCache made = plantCaches.get(key);
        if (made != null && idlePlants.remove(key) != null) { idleBytes -= made.bytes(); }
        if (made == null) {
            CompletableFuture<List<GpuAssets.Pipework>> job = plantJobs.get(key);
            if (job == null) {
                // The workers route each plant from the installed board (BoardIndustrial#routed) under the installed
                // terrain settings, the chunk's plants in parallel: a reused plant's neighbourhood within
                // BoardIndustrial#REACH is the one it was placed in. The farthest level draws no pipes: its placement alone.
                BoardScene board = coverScene;
                TerrainSettings scope = scope();
                java.util.function.Supplier<List<GpuAssets.Pipework>> work = () -> java.util.stream.IntStream.range(0, levels.size())
                      .parallel().mapToObj(i -> inScope(scope, () -> {
                          GpuAssets.PlantLevel level = levels.get(i);
                          if (level.lod() == BoardIndustrial.LODS - 1) { return GpuAssets.pipework(level); }
                          var layout = routedOr(board, plantCoords.get(i), level.layout());
                          return GpuAssets.pipework(new GpuAssets.PlantLevel(layout, level.lod(), level.fine()), nearPipes);
                      })).toList();
                job = atOnce ? completed(work) : CompletableFuture.supplyAsync(work);
                plantJobs.put(key, job);
            }
            if (atOnce || job.isDone()) {
                made = install(key, instances, pipework(job, levels, plantCoords), atOnce);
                if (made != null) { plantJobs.remove(key); }
            }
            if (made == null) {
                chunk.plantsWaiting = true;
                chunk.plantJob = key;
                return;
            }
            plantCaches.put(key, made);
        }
        // The shadow map may have drawn the chunk without its plants: it redraws as for a refined chunk.
        if (chunk.plantsWaiting && chunk.plantCache == null) { shadowMap.refined(chunk.bounds); }
        if (chunk.plantCache != null && chunk.plantCache != made) {
            if (!atOnce && clock > 0 && chunk.plantCache.list() != null && made.list() != null) {
                chunk.plantDissolve = dissolvePlants(chunk.plantCache, made);
            } else { retiredPlants.add(chunk.plantCache); }
        }
        chunk.plantCache = made;
        chunk.plantsChanged = chunk.plantsWaiting = false;
    }

    /**
     * A pipework job's result, or, where it failed, the plants' machines alone with no pipework for that list, logged
     * once with a hex of the chunk (the job is dropped with it).
     */
    private static List<GpuAssets.Pipework> pipework(CompletableFuture<List<GpuAssets.Pipework>> job,
          List<GpuAssets.PlantLevel> levels, List<Coords> coords) {
        try {
            return job.join();
        } catch (java.util.concurrent.CompletionException | java.util.concurrent.CancellationException failed) {
            LOGGER.error(failed, "Plant pipework near {} failed: the chunk's plants draw their machines alone", coords.getFirst());
            List<GpuAssets.Pipework> machines = new ArrayList<>();
            for (GpuAssets.PlantLevel level : levels) {
                BoardIndustrial.Drawn drawn;
                try { drawn = BoardIndustrial.machines(level.layout(), level.lod()); }
                catch (RuntimeException none) { drawn = new BoardIndustrial.Drawn(0); }
                machines.add(new GpuAssets.Pipework(drawn, new BoardIndustrial.Drawn(drawn.lod), null, level.lod()));
            }
            return machines;
        }
    }

    /** A job done here and now: its value, or its failure kept in the future as a worker's would be. */
    private static <T> CompletableFuture<T> completed(java.util.function.Supplier<T> work) {
        try { return CompletableFuture.completedFuture(work.get()); }
        catch (RuntimeException failed) { return CompletableFuture.failedFuture(failed); }
    }

    /** The terrain settings a plant's layout is made under: the build's in its scope, else the installed terrain's. */
    private TerrainSettings scope() {
        TerrainSettings current = TerrainSettings.current();
        return current != null ? current : installedSettings;
    }

    /** {@code work} under {@code scope} (none: the live controls, before any terrain is installed). */
    private static <T> T inScope(TerrainSettings scope, java.util.function.Supplier<T> work) {
        return scope == null ? work.get() : scope.call(work);
    }

    /** {@code work} under the settings of {@link #scope()}. */
    private <T> T inScope(java.util.function.Supplier<T> work) { return inScope(scope(), work); }

    /** The whole layout of the plant on {@code coords} in {@code board} (BoardIndustrial#routed), else {@code placement}. */
    private static BoardIndustrial.Layout routedOr(BoardScene board, Coords coords, BoardIndustrial.Layout placement) {
        var routed = board == null ? null : BoardIndustrial.routed(board, coords);
        return routed == null ? placement : routed;
    }

    /** Plant lists a chunk replaced, looked at the next frame's start (#releaseRetiredPlants). */
    private final List<PlantCache> retiredPlants = new ArrayList<>();

    /**
     * The retired plant lists no installed chunk draws go idle (#idlePlants), the oldest idle ones dropped while their
     * pipework passes the budget; a list a commit dropped already is left.
     */
    private void releaseRetiredPlants() {
        if (retiredPlants.isEmpty()) { return; }
        java.util.Set<PlantCache> live = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
        for (Chunk chunk : chunks) {
            if (chunk.plantCache != null) { live.add(chunk.plantCache); }
            if (chunk.plantDissolve != null) { live.add(chunk.plantDissolve.leaving()); }
        }
        for (PlantCache cache : retiredPlants) {
            if (live.contains(cache) || plantCaches.get(cache.key()) != cache || idlePlants.containsKey(cache.key())) { continue; }
            idlePlants.put(cache.key(), cache);
            idleBytes += cache.bytes();
        }
        retiredPlants.clear();
        for (var it = idlePlants.values().iterator(); it.hasNext() && idleBytes > BoardIndustrial.NEAR_PIPEWORK_BYTES; ) {
            PlantCache cache = it.next();
            it.remove();
            idleBytes -= cache.bytes();
            plantCaches.remove(cache.key());
            dropPlants(cache);
        }
    }

    /** Drop a list's instances and its own pipework geometry. Kit pieces remain shared. */
    private void dropPlants(PlantCache cache) {
        GpuIndirectInstances.release(cache.list());
        indirect.free(cache.own());
    }

    /** The chunks whose near plants draw their near pipework (#nearPipes), and the next frame's (kept to reuse). */
    private java.util.Set<Chunk> nearPipeChunks = java.util.Collections.newSetFromMap(new IdentityHashMap<>()),
          nextNearPipeChunks = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
    /** The chunks with near plants this frame, nearest the focus first (#nearPipes; kept to reuse). */
    private final List<Chunk> nearPlantChunks = new ArrayList<>();
    private final Vector3 nearPipesCentre = new Vector3();
    private static final java.util.Comparator<Chunk> BY_FOCUS = java.util.Comparator.comparingDouble(chunk -> chunk.plantFocus);
    /** A near plant's pipework, bytes, as the lists made so far average it (#plantCache); a first guess before any. */
    private double nearPipeworkBytes = 64 << 10;
    /** Whether near pipework is the fine one this frame (BoardIndustrial#NEAR_FINE, 10% back; #nearPipes). */
    private boolean nearPipesFine;

    /**
     * The chunks whose near plants draw their near pipework this frame (a fixed budget,
     * BoardIndustrial#NEAR_PIPEWORK_BYTES): the chunks nearest the camera's focus on the ground first, while their
     * plants' pipework (at the average so far) fits; a chunk that comes in or goes out lists its plants again. Nothing on
     * a board without plants; nothing allocated a frame.
     */
    private void nearPipes(Camera camera) {
        nearPlantChunks.clear();
        boolean any = false;
        for (Chunk chunk : chunks) {
            if (chunk.plants() == 0) { continue; }
            any = true;
            if (chunk.firstPlant.instance.model == chunk.firstPlant.levels.getFirst()) { nearPlantChunks.add(chunk); }
        }
        if (!any) {
            // A board without plants keeps no chunk of the last one.
            nearPipeChunks.clear();
            nextNearPipeChunks.clear();
            return;
        }
        float pxHex = BoardGeometry.width() * BoardCamera.pixelsPerUnit(camera);
        boolean fine = BoardIndustrial.finePipes(pxHex, nearPipesFine);
        if (fine != nearPipesFine) {
            nearPipesFine = fine;
            for (Chunk chunk : nearPipeChunks) { chunk.plantsChanged = true; }
        }
        float t = camera.direction.z == 0 ? 0 : -camera.position.z / camera.direction.z;
        float fx = camera.position.x + camera.direction.x * t, fy = camera.position.y + camera.direction.y * t;
        for (Chunk chunk : nearPlantChunks) {
            chunk.bounds.getCenter(nearPipesCentre);
            chunk.plantFocus = Math.hypot(nearPipesCentre.x - fx, nearPipesCentre.y - fy);
        }
        nearPlantChunks.sort(BY_FOCUS);
        nextNearPipeChunks.clear();
        double spent = 0;
        for (Chunk chunk : nearPlantChunks) {
            double cost = chunk.plantCount * nearPipeworkBytes;
            if (!nextNearPipeChunks.isEmpty() && spent + cost > BoardIndustrial.NEAR_PIPEWORK_BYTES) { break; }
            nextNearPipeChunks.add(chunk);
            spent += cost;
        }
        for (Chunk chunk : chunks) {
            if (nextNearPipeChunks.contains(chunk) != nearPipeChunks.contains(chunk)) { chunk.plantsChanged = true; }
        }
        var swap = nearPipeChunks;
        nearPipeChunks = nextNearPipeChunks;
        nextNearPipeChunks = swap;
    }

    /**
     * A plant list being installed: its plants' pipework models made and their geometry placed in the pools so far
     * (#install), until the list is written; {@code next} the plant it goes on with.
     */
    private static final class Install {
        int next;
        final Array<Renderable> parts = new Array<>();
        final List<Model> made = new ArrayList<>();
        final List<Mesh> own = new ArrayList<>();
        long bytes;
    }

    /** The lists being installed, by key (#install); a commit or a dropped job lets theirs go (#dropInstall). */
    private final Map<List<PlantPlace>, Install> installs = new HashMap<>();
    /** Bytes of plant pipework a live view places a frame (#install): at least one plant of a list. */
    private static final int PLANT_FRAME_BYTES = 4 << 20;
    private long installFrame = -1;
    private long installedBytes;

    /**
     * The list of {@code plants} with their pipework: each plant's model made and its geometry placed in the pools, a
     * live view's within PLANT_FRAME_BYTES a frame (at least one plant) and the list written once all are in, so a
     * chunk's install spreads over frames as HEAD's merges did; at once for {@code atOnce}. Null until it is complete.
     */
    private PlantCache install(List<PlantPlace> key, List<ModelInstance> plants, List<GpuAssets.Pipework> pipework, boolean atOnce) {
        Install install = installs.computeIfAbsent(key, k -> new Install());
        if (installFrame != frames) {
            installFrame = frames;
            installedBytes = 0;
        }
        for (; install.next < plants.size(); install.next++) {
            GpuAssets.Pipework work = pipework.get(install.next);
            long size = 0;
            if (work.mesh() != null) {
                for (var mesh : work.mesh().meshes) {
                    size += (long) mesh.vertices.length * Float.BYTES;
                    for (var part : mesh.parts) { size += 2L * part.indices.length; }
                }
            }
            if (!atOnce && installedBytes > 0 && installedBytes + size > PLANT_FRAME_BYTES) { return null; }
            Model plant;
            try {
                plant = assets.industrialPipes(work);
            } catch (RuntimeException failed) {
                // A kit piece or material missing: logged once, the plant left out of its list, which still completes.
                LOGGER.error(failed, "A plant at {} could not be drawn and is left out of its chunk's list",
                      plants.get(install.next).transform.getTranslation(new Vector3()));
                continue;
            }
            install.made.add(plant);
            for (Mesh mesh : plant.meshes) { install.own.add(mesh); }
            ModelInstance drawn = new ModelInstance(plant, plants.get(install.next).transform);
            for (Renderable part : GpuTerrainDepth.snapshot(List.of(drawn))) {
                indirect.place(part);
                install.parts.add(part);
            }
            install.bytes += size;
            installedBytes += size;
            // The near pipework's average size, for the budget (#nearPipes).
            if (work.drawn().lod == 0 && work.level() == 0) { nearPipeworkBytes = nearPipeworkBytes * .9 + size * .1; }
        }
        installs.remove(key);
        Array<Renderable> parts = install.parts;
        Chunk.opaqueMaterials(parts);
        GpuIndirectInstances.Instances list = parts.isEmpty() ? null : indirect.list(null, parts, 0, parts, null, null);
        install.made.forEach(Model::dispose);
        return new PlantCache(key, parts, list, List.copyOf(install.own), install.bytes);
    }

    /** An install no chunk waits for any more goes: its placed geometry leaves the pools, its models are disposed. */
    private void dropInstall(List<PlantPlace> key) {
        Install install = installs.remove(key);
        if (install == null) { return; }
        indirect.free(install.own);
        install.made.forEach(Model::dispose);
    }

    /**
     * Waits for the pipework jobs on the workers and drops them, at a commit: a chunk that waited for one asks again.
     */
    private void endPlantJobs() {
        for (CompletableFuture<List<GpuAssets.Pipework>> job : plantJobs.values()) {
            // A failed job is dropped with the rest: its chunk asks again (and logs it, #pipework).
            try { job.join(); } catch (java.util.concurrent.CompletionException | java.util.concurrent.CancellationException failed) { }
        }
        plantJobs.clear();
        for (List<PlantPlace> key : new ArrayList<>(installs.keySet())) { dropInstall(key); }
    }

    /** At a commit: the plant lists no kept chunk draws are dropped, the idle ones with them. */
    private void retainPlantCaches(List<Chunk> kept) {
        java.util.Set<PlantCache> live = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
        for (Chunk chunk : kept) { if (chunk.plantCache != null) { live.add(chunk.plantCache); } }
        idlePlants.clear();
        idleBytes = 0;
        retiredPlants.clear();
        plantCaches.values().removeIf(cache -> {
            if (live.contains(cache)) { return false; }
            dropPlants(cache);
            return true;
        });
    }

    /** The chunk's building parts (sharedProps) as a GPU-driven snapshot. */
    private GpuIndirectInstances.Instances indirectShared(Chunk chunk) {
        return chunk.indirectShared = indirect.list(chunk.indirectShared, chunk.sharedProps, 0,
              chunk.sharedProps, chunk.sharedPropKeys, chunk.sharedPropDissolves);
    }

    /**
     * The levels the chunk's props dissolve from (leavingProps) as a GPU-driven snapshot, added to its colour pass beside
     * {@link #indirectShared}; none once they ended, and none in a shadow.
     */
    private void addLeaving(Chunk chunk) {
        if (chunk.leavingProps.isEmpty()) { return; }
        indirect.add(GpuIndirectInstances.Pass.COLOUR, chunk.indirectLeaving = indirect.list(chunk.indirectLeaving,
              chunk.leavingProps, 0, chunk.leavingProps, chunk.leavingKeys, chunk.leavingDissolves));
    }

    /** Frame time the colour pass gives the shadow map's lists that changed while the map stayed cached. */
    private static final long SHADOW_LIST_NANOS = 2_000_000;

    /**
     * The shadow map's building lists (indirectShadows) whose snapshots changed, written a few a frame within
     * {@link #SHADOW_LIST_NANOS}: the cached map draws them only at its next redraw, often a strike's, which then wrote
     * a whole city's at once (131,628 parts, about 200 ms on an RTX 4070, after the view's levels changed).
     */
    private void writeShadowLists() {
        // Only a shadow map draws these.
        if (environment.shadowMap == null) { return; }
        long deadline = System.nanoTime() + SHADOW_LIST_NANOS;
        for (Chunk chunk : chunks) {
            if (GpuIndirectInstances.holds(chunk.indirectShadows, chunk.sharedShadows, chunk.sharedShadowsRevision)) {
                continue;
            }
            if (System.nanoTime() >= deadline) { return; }
            indirectShadows(chunk);
        }
    }

    /** The shells that cast a building's shadow (sharedShadows) as a GPU-driven snapshot. */
    private GpuIndirectInstances.Instances indirectShadows(Chunk chunk) {
        return chunk.indirectShadows = indirect.list(chunk.indirectShadows, chunk.sharedShadows,
              chunk.sharedShadowsRevision, chunk.sharedShadows, chunk.sharedShadowKeys, null);
    }

    /** The falling structures' pieces and felled trees in this pass (GpuDestruction#addLists). */
    private void renderFalls(GpuIndirectInstances.Pass pass, ModelBatch target, Environment environment) {
        indirect.begin(pass);
        destruction.addLists(pass);
        renderIndirect(pass, target, environment);
    }

    /**
     * The pass's GPU-driven draws: one renderable a program, layout and mirror. The standing passes draw only what
     * their camera can see of them, culled on the GPU; the view's passes only where the camera sees a drawn chunk in
     * part: where it sees every one whole the culling would keep every instance, and drawing from GPU-written counts
     * cost the Iris Xe 3.7 ms more in the city overview than drawing from uploaded ones. The shadow map's always cull:
     * its region redraws need it, and a switch between culled and uploaded counts builds a pass anew. Falling pieces
     * move in the vertex stage, wherever their instances stand: never culled.
     */
    private void renderIndirect(GpuIndirectInstances.Pass pass, ModelBatch target, Environment environment) {
        boolean shadow = pass == GpuIndirectInstances.Pass.SHADOW || pass == GpuIndirectInstances.Pass.TREE_SHADOW;
        Camera camera = pass.standing() && (shadow || !seesWhole(target.getCamera())) ? target.getCamera() : null;
        for (Renderable part : indirect.renderables(pass, camera)) {
            part.shader = null;
            part.environment = environment;
            target.render(part);
        }
    }

    /** Whether every chunk the camera sees lies whole inside its side planes (those the GPU culling tests). */
    private boolean seesWhole(Camera camera) {
        for (Chunk chunk : chunks) {
            if (!camera.frustum.boundsInFrustum(chunk.bounds)) { continue; }
            for (int side = 2; side < 6; side++) {
                // libGDX's frustum: near, far, then left, right, top and bottom, their normals inward.
                com.badlogic.gdx.math.Plane plane = camera.frustum.planes[side];
                for (int corner = 0; corner < 8; corner++) {
                    float x = (corner & 1) == 0 ? chunk.bounds.min.x : chunk.bounds.max.x;
                    float y = (corner & 2) == 0 ? chunk.bounds.min.y : chunk.bounds.max.y;
                    float z = (corner & 4) == 0 ? chunk.bounds.min.z : chunk.bounds.max.z;
                    if (plane.normal.x * x + plane.normal.y * y + plane.normal.z * z + plane.d < 0) { return false; }
                }
            }
        }
        return true;
    }

    /**
     * Actual boundaries for outlines and wireframe. The sun's map takes none: glass lets the sun through, like the
     * multi-hex buildings' glass ({@link BoardMultiHexBuilding#glass}), and ruby transmits it in its own pass.
     */
    private void translucentGeometry(Chunk chunk, ModelBatch target, boolean shadows) {
        for (int i = 0; i < chunk.translucentSolids.size; i++) {
            if (!drawn(chunk.translucentOwners.get(i), shadows)) { continue; }
            Renderable part = chunk.translucentSolids.get(i);
            part.shader = null;
            part.environment = null;
            target.render(part);
        }
    }

    void setWetness(float wetness) {
        this.wetness = wetness;
    }

    /**
     * Scenario or local preview gravity, in g. In vacuum ({@link #setVacuum}) or at zero gravity, update derives the
     * airless lunar terrain ({@link BoardScene.Tile#lunar}) without editing game state: vacuum freezes the water,
     * zero gravity removes the liquids and what lies loose.
     */
    void setGravity(float gravity) {
        this.gravity = gravity * BoardAtmosphere.STANDARD_GRAVITY;
    }

    /** Whether the scenario or local preview air pressure is vacuum ({@code BoardAtmosphere.Settings#pressure}). */
    void setVacuum(boolean vacuum) { this.vacuum = vacuum; }

    boolean waterVisible() { return gravity > 0; }

    /** This frame's nearest water, for fog to stop at; null when the frame drew no water. */
    Texture waterDepth() { return waterVisible() ? waterDepth.nearest() : null; }

    static boolean isFlag(Prop prop) {
        return prop.decorationFeature != null
              && BoardFlag.ASSET.equals(prop.decorationFeature.asset());
    }

    float windSeconds() { return clock; }

    void setWind(BoardAtmosphere.Effects effects) {
        effects.windVector(wind);
        windMotion.update(wind, clock, breeze);
    }

    private void chunkTiles(BoardScene scene, int index, List<BoardScene.Tile> destination) {
        int startX = (index / chunkRows) * CHUNK_SIZE;
        int startY = (index % chunkRows) * CHUNK_SIZE;
        for (int x = startX; x < Math.min(startX + CHUNK_SIZE, scene.width()); x++) {
            for (int y = startY; y < Math.min(startY + CHUNK_SIZE, scene.height()); y++) {
                destination.add(scene.tile(x, y));
            }
        }
    }

    /** Isolate authored frame interpolation from surface deformation in native reference comparisons. */
    void setWaterEffects(boolean enabled) { waterEffects = enabled; }

    private GpuAssets.MaterialArrays terrainLayers() { return assets.sculptArray(SCULPT_LAYERS); }

    /** This frame's fireballs and weapon fire as local lights, binned with the board's own emitters. */
    void setEffectLights(List<GpuLavaLighting.Source> lights) { lavaLighting.setEffects(lights); }

    private void applyLight() {
        // Switches compiled in or choosing programs reach them as a lighting change (BoardSwitch#keyed).
        GpuEnvironmentLighting.applySwitches(environment, switches);
        BoardAtmosphere.Lighting lighting = atmosphere != null ? atmosphere
              : BoardAtmosphere.lighting(BoardAtmosphere.DEFAULTS);
        environmentLighting.set(lighting);
        if (light == null && atmosphere == null) {
            shadowMap.release(environment);
            // Linear light: 0.7 shows albedo as 0.85 would in display space.
            var ambient = ColorAttribute.createAmbientLight(0.7f, 0.7f, 0.7f, 1);
            environment.set(ambient);
            environmentLighting.set(ambient.color);
            return;
        }
        // A zero-color source retains the same shader inputs in moonless/pitch-black presets. Removing the light
        // or shadow binding would rebuild every generic/family surface program despite changing no material.
        // Without an atmosphere, the scene's light direction takes the default atmosphere's light.
        GpuShadowLight shadow = shadowMap.bind(environment);
        if (atmosphere == null) {
            shadow.set(lighting.direct(), light.x() * BoardGeometry.hexScale(), light.y() * BoardGeometry.hexScale(),
                  -BoardGeometry.level());
        } else {
            shadow.set(atmosphere.direct(), atmosphere.direction());
        }
        environment.set(ColorAttribute.createAmbientLight(lighting.ambient()));
    }

    /** The camera's depth of the opaque world and of {@code units}. */
    void renderDepth(Camera camera, List<ModelInstance> units, ModelBatch pass) {
        updateDetail(camera);
        renderDepth(camera, units, pass, false, false);
    }

    /**
     * Wireframe fill and lines share the camera's detail selection, without scatter terrain. No colour pass
     * draws with them, so the chunks that wait for their levels' pack take it here: by the second of a frame's two
     * draws at the latest (packLevels).
     */
    void renderWireframe(Camera camera, ModelBatch pass) {
        updateDetail(camera);
        packLevels();
        renderDepth(camera, List.of(), pass, false, true);
    }

    private void renderDepth(Camera camera, List<ModelInstance> units, ModelBatch pass, boolean shadows,
          boolean wireframe) {
        pass.begin(camera);
        try {
            GpuIndirectInstances.Pass indirectPass = shadows ? GpuIndirectInstances.Pass.SHADOW
                  : GpuIndirectInstances.Pass.DEPTH;
            GpuIndirectInstances.Pass treePass = shadows ? GpuIndirectInstances.Pass.TREE_SHADOW
                  : GpuIndirectInstances.Pass.TREE_DEPTH;
            syncHidden();
            indirect.begin(indirectPass, wireframe);
            indirect.begin(treePass, wireframe);
            // A tree's shadow goes as the tree does: by its size on screen, one tree at a time, not by the map's texel.
            // Under the size it draws at (TreeLod's last threshold) it casts none: the ground takes its crown's colour.
            indirect.minimum(treePass, shadows && shadowPixelsPerUnit > 0
                  ? .5f * TreeLod.pixels("")[TreeLod.IMPOSTOR] / shadowPixelsPerUnit : 0);
            // Trees cast at the coarser of the levels their size on screen and in the map's texels take (TreeLod's
            // thresholds, by a chunk's largest tree): never finer than the view draws them, nor than the map resolves.
            // A whole board's map resolves finer than its pixels, and its trees cast by texels alone took ten times the
            // triangles the view drew of them (Valencia whole at 4K). Scatter only where the map resolves it, as well
            // as where the view shows it. A map whose texel spans half a metre or more cannot resolve leaves: its
            // trees cast the shadow of their second decimated level at most. Alpha-tested foliage drawn into such a map
            // at the near level was fragment-bound, 440-510 ms per refit on an Intel Iris Xe over MesaCity 1's woods.
            float texels = shadows ? shadowMap.resolution() / Math.min(camera.viewportWidth, camera.viewportHeight) : 0;
            int coarsest = shadows && 1 / texels >= BoardRelief.metres(.5f) ? 2 : 0;
            for (Chunk chunk : chunks) {
                boolean visible = camera.frustum.boundsInFrustum(chunk.bounds);
                // In a shadow map its texel decides scatter, not the view's pixels: the near map's texel follows the
                // zoom, and the outer map is kept across views.
                boolean scatterVisible = !wireframe && !scatterHidden && visible
                      && (chunk.scatterVisible || shadows) && (!shadows || chunk.scatterDiameter * texels >= 2);
                boolean standVisible = !wireframe && !scatterHidden && visible && (chunk.standVisible || shadows)
                      && (!shadows || chunk.standDiameter * texels >= 2);
                int onScreen = shadowPixelsPerUnit > 0 ? TreeLod.level(chunk.treeDiameter * shadowPixelsPerUnit, 0) : 0;
                addStands(chunk, treePass, shadows
                      ? Math.max(Math.max(TreeLod.level(chunk.treeDiameter * texels, 0), onScreen), coarsest)
                      : -1, visible, standVisible);
                if (visible) {
                    Hidden hidden = hidden(chunk);
                    if (hidden.ground() != null) { renderRetained(hidden.ground(), pass, null); }
                    else { pass.render(shadows ? chunk.ground.depthTerrain.shadows : chunk.ground.depthTerrain); }
                    if (scatterVisible) {
                        chunk.scatter.forEach(pass::render);
                        chunk.vegetation.forEach(pass::render);
                    }
                    if (hidden.props()) {
                        renderRetainedProps(chunk, pass, null, shadows);
                        addPlants(indirectPass, chunk);
                    } else {
                        pass.render(chunk.shadowProps);
                        addDecorations(chunk, pass, null, shadows, shadows, indirectPass);
                        pass.render(chunk.routes);
                        // By list, written once a snapshot: part by part, a city's modules took most of a shadow
                        // redraw and of every frame's depth pass.
                        indirect.add(indirectPass, shadows ? indirectShadows(chunk) : indirectShared(chunk));
                        addPlants(indirectPass, chunk);
                    }
                    if (wireframe) { translucentGeometry(chunk, pass, false); }
                }
            }
            renderIndirect(treePass, pass, null);
            renderIndirect(indirectPass, pass, null);
            if (!shadows && !wireframe && !destruction.isEmpty()) {
                pass.render(destruction.nodeFalls());
                renderFalls(GpuIndirectInstances.Pass.FALL_DEPTH, pass, null);
            }
            if (lifts != null && !shadows) { lifts.render(pass, null); }
            renderDepthUnits(camera, units, pass);
        } finally { pass.end(); }
    }

    private void renderDepthUnits(Camera camera, List<ModelInstance> units, ModelBatch pass) {
        for (ModelInstance unit : units) {
            if (unit == fallCaster) {
                pass.render(destruction.nodeFalls());
                renderFalls(GpuIndirectInstances.Pass.FALL_SHADOW, pass, null);
            }
            else if (camera.frustum.boundsInFrustum(unitBounds(unit))) { GpuUnitInstance.renderDepth(pass, unit); }
        }
    }

    /**
     * The falling pieces among the shadow map's units: drawn over its cached terrain like a unit, again whenever their
     * clock has moved on (revision), within the bounds their structures stood in, a hex wider all round.
     */
    private final ModelInstance fallCaster = new ModelInstance(new Model());

    void renderShadows(List<ModelInstance> units) {
        renderShadows(null, units);
    }

    /** The view's scene pixels a world unit at its focus, for the shadow pass (renderDepth); NaN without a view. */
    private float shadowPixelsPerUnit = Float.NaN;

    void renderShadows(Camera view, List<ModelInstance> units) {
        if (view != null) { updateDetail(view); }
        shadowPixelsPerUnit = view instanceof BoardProjectionCamera board ? BoardCamera.pixelsPerUnit(board,
              new Vector3(board.position).mulAdd(board.direction, board.pivotDepth)) : Float.NaN;
        if (lifts != null || !flagRevisions.isEmpty() || !destruction.isEmpty()) {
            // Moving lifts and falling pieces cast like units, over the cached terrain's shadow, which leaves them out.
            units = new ArrayList<>(units);
            if (!destruction.isEmpty()) { units.add(fallCaster); }
            if (lifts != null) { units.addAll(lifts.models); }
            for (Chunk chunk : chunks) {
                for (Prop prop : chunk.flags()) {
                    if (drawn(prop, true)) { units.add(prop.instance()); }
                }
            }
        }
        if (detailJob != null || !pending.isEmpty()) { shadowMap.refining(); }
        // Where structures' pieces began to cast since (GpuDestruction#casting): the cached map is redrawn there.
        syncHidden();
        shadowMap.invalidate(destruction.takenSince());
        shadowMap.spread = dissolveLevels;
        shadowMap.render(view, units, shadowBounds, environment.shadowMap != null,
              atmosphere == null || atmosphere.hasDirectLight(), !environmentLighting.has(BoardSwitch.SIMPLE_SHADOWS));
        if (environmentLighting.crystals != null) {
            var parts = new ArrayList<Renderable>();
            for (Chunk chunk : chunks) {
                for (int i = 0; i < chunk.translucentParts.size; i++) {
                    Renderable part = chunk.translucentParts.get(i);
                    if (GpuCrystalTransmission.ruby(part.material) && drawn(chunk.translucentOwners.get(i), true)) { parts.add(part); }
                }
            }
            crystalTransmission.update(environment.shadowMap instanceof GpuShadowLight light
                  && (atmosphere == null || atmosphere.hasDirectLight()) ? light : null, shadowMap.revision(), parts);
        }
    }


    /** All passes use the viewing camera's detail selection; scatter culling never rebuilds a mesh. */
    private void updateDetail(Camera camera) {
        boolean perspective = camera.projection.val[Matrix4.M33] == 0;
        float pixelsPerUnit = perspective ? Float.NaN : BoardCamera.pixelsPerUnit(camera);
        // A perspective view's scale differs by chunk and never equals the last: where levels spread over frames, its
        // chunks take their scales once a frame, so those that took their levels in it stay taken for its pack.
        if (perspective && dissolveLevels && frames == perspectiveFrame) {
            takeLevels(camera);
            return;
        }
        perspectiveFrame = perspective ? frames : -1;
        if (pixelsPerUnit == detailPixelsPerUnit) {
            // The trees drop the levels they dissolved from once the last dissolve has ended.
            if (treesSettle > 0 && (clock >= treesSettle || !dissolveLevels)) {
                treesSettle = 0;
                for (Chunk chunk : chunks) { detailTrees(chunk, pixelsPerUnit); }
            }
            if (scalesDue) {
                scalesDue = false;
                for (Chunk chunk : chunks) {
                    if (Float.isNaN(chunk.levelScale)) { scale(chunk, pixelsPerUnit); }
                }
            }
            takeLevels(camera);
            return;
        }
        detailPixelsPerUnit = pixelsPerUnit;
        scalesDue = false;
        treesSettle = 0;
        // Small placed objects hide while a hex is under TreeLod.SMALL_OBJECTS pixels; perspective views keep them, like
        // grass. A crossing alone does not redraw the shadow map: the objects and their shadows are at most a few
        // pixels, and a forced redraw would drop the cached board-wide shadow on every zoom-out.
        smallHidden = smallObjects && !perspective && TreeLod.level(TreeLod.SMALL_OBJECTS,
              BoardGeometry.width() * pixelsPerUnit, smallHidden ? 1 : 0) == 1;
        // Further out, building shells' twins cost more than the shading they save; the twins stay built.
        objectsFar = !perspective && TreeLod.level(TreeLod.PREPASS_OBJECTS, BoardGeometry.width() * pixelsPerUnit,
              objectsFar ? 1 : 0) == 1;
        reliefFar = perspective || TreeLod.level(TreeLod.PREPASS_RELIEF, BoardGeometry.width() * pixelsPerUnit,
              reliefFar ? 1 : 0) == 1;
        for (Chunk chunk : chunks) {
            if (perspective) { pixelsPerUnit = BoardCamera.pixelsPerUnit(camera, chunk.bounds); }
            scale(chunk, pixelsPerUnit);
        }
        takeLevels(camera);
        // Felled trees take the scale at their own nearest depth, as a chunk's do.
        if (perspective && destruction.groveCount() > 0) {
            pixelsPerUnit = BoardCamera.pixelsPerUnit(camera, destruction.bounds(new BoundingBox()));
        }
        destruction.detail(pixelsPerUnit);
    }

    /** A chunk the camera installed has yet to take the view's scale (its Chunk#levelScale is NaN): {@link #scale}. */
    private boolean scalesDue;

    /** A chunk at a view's scale: whether its scatter and its stands show, its trees' levels, and its props' to take. */
    private void scale(Chunk chunk, float pixelsPerUnit) {
        // Only baked scatter is culled as a batch. A plant leaves through its own last level (detailTrees).
        chunk.scatterVisible = chunk.scatterDiameter * pixelsPerUnit >= (chunk.scatterVisible ? 1 : 1.5f);
        chunk.levelScale = pixelsPerUnit;
        // Its props from the first: those taken at an earlier scale take this one too.
        chunk.levelsWaiting = true;
        chunk.levelsNext = 0;
        detailTrees(chunk, pixelsPerUnit);
    }

    /** Frame time a live view gives its chunks to take their props' new levels ({@link #takeLevels}). */
    private static final long LEVEL_NANOS = 4_000_000;
    /**
     * Frames animated (#animate), and the one the budget below is for, when it ends, and whether a prop that took a new
     * level found it spent: a frame calls updateDetail for the shadow map, the scene and the transparent pass, one budget
     * for all; and the frame a perspective view's chunks last took their scales in (updateDetail).
     */
    private long frames, levelBudgetFrame = -1, levelBudgetEnd, perspectiveFrame = -1;
    private boolean levelBudgetSpent;
    /**
     * The chunks' props take the levels of their chunk's last scale (Chunk#levelScale): all at once where levels switch at
     * once; in a live view, whose dissolves hide when, within {@link #LEVEL_NANOS} a frame (at least one prop that changes),
     * those of the chunks the camera sees first. A whole city's switch built every kit's new level in one frame: 307-758
     * ms zooming out on the NVIDIA machine, 390-653 ms with the Iris Xe, and the dissolve's snapshots on top.
     */
    private void takeLevels(Camera camera) {
        if (frames != levelBudgetFrame) {
            levelBudgetFrame = frames;
            levelBudgetEnd = System.nanoTime() + LEVEL_NANOS;
            levelBudgetSpent = false;
        }
        long deadline = dissolveLevels ? levelBudgetEnd : Long.MAX_VALUE;
        // Those it sees first; then the rest, all of them where it sees none of those waiting.
        for (int pass = 0; pass < 2; pass++) {
            for (Chunk chunk : chunks) {
                if (!chunk.levelsWaiting || pass == 0 && !camera.frustum.boundsInFrustum(chunk.bounds)) { continue; }
                if (!detailProps(chunk, deadline)) { return; }
            }
        }
    }

    /**
     * A chunk's props at the levels of its scale, from Chunk#levelsNext on, until one that changed level finds
     * {@code deadline} (nanoTime) past (the clock is read only then: a prop at its level costs nothing); whether all
     * have. Then packed props (buildings, scenery) that changed repack the chunk's prop caches, which
     * also gather its placed objects again: at once, unless the chunk packed a level change within the last LEVEL_WAIT
     * frames (packLevels). Placed objects alone only gather their instanced parts again. The rebuilt caches serve the
     * next shadow refit; an outline is the same at every level, so the map is not redrawn for the change alone (200-400
     * ms per redraw on an Intel Iris Xe when the fit spans MesaCity 1, and its 233 building hexes change level throughout
     * a tilt).
     */
    private boolean detailProps(Chunk chunk, long deadline) {
        for (; chunk.levelsNext < chunk.props.size(); chunk.levelsNext++) {
            if (levelBudgetSpent) { return false; }
            Prop prop = chunk.props.get(chunk.levelsNext);
            int level = prop.lod;
            if (!falls.holds(prop) && prop.detail(chunk.levelScale)) {
                levelBudgetSpent = System.nanoTime() >= deadline;
                falls.store(prop);
                // Its chunk's plants are listed again at their levels the next time it draws them (addPlants).
                if (prop.cachedPlant) { chunk.plantsChanged = true; }
                else if (chunk.loose(prop)) { chunk.objectLevelsTaken = true; }
                else {
                    chunk.packedLevelsTaken = true;
                    if (prop.lod < level && !chunk.levelsFiner) {
                        chunk.levelsFiner = true;
                        chunk.finerScale = chunk.levelScale;
                    }
                }
            }
        }
        boolean packedLevels = chunk.packedLevelsTaken, objectLevels = chunk.objectLevelsTaken;
        chunk.levelsWaiting = chunk.packedLevelsTaken = chunk.objectLevelsTaken = false;
        chunk.levelsNext = 0;
        if (packedLevels && chunk.levelsDue(levelFrame)) {
            recacheProps(chunk);
        } else if (packedLevels || objectLevels) {
            scarSurfaceRevision++;
            if (objectLevels) { chunk.dissolveObjects(clock, levelDissolve()); }
            chunk.cacheDecorations();
            if (packedLevels) { chunk.levelsStale = chunk.levelsChanged = levelsPending = true; }
        }
        return true;
    }

    /** Seconds a dissolve between levels lasts: 0 where they switch at once ({@link #dissolveLevels}). */
    private float levelDissolve() { return dissolveLevels ? TreeLod.DISSOLVE : 0; }

    /**
     * Once a frame: a chunk whose props' dissolves have all ended takes its snapshots again without the levels they
     * left, and its parts leave the dissolve's groups (Chunk#shareProps); at once where levels stopped dissolving.
     */
    private void settleLevels() {
        for (Chunk chunk : chunks) {
            if (chunk.levelsSettle > 0 && (clock >= chunk.levelsSettle || !dissolveLevels)) {
                // A level held back for its pack (packLevels) begins its dissolve here, its fading texels with it.
                boolean held = chunk.levelsStale;
                chunk.shareProps(this::hexKey, clock, levelDissolve());
                if (chunk.fadeDissolves != null || chunk.dissolving != null || held) {
                    scarSurfaceRevision++;
                    chunk.cacheDecorations();
                }
            }
        }
    }

    /** Frames between a chunk's repacks while its props keep changing level ({@link #packLevels}). */
    private static final int LEVEL_WAIT = 30;
    /**
     * How much a prop that waits for a finer level may grow on screen before its chunk repacks anyway: the coarse mesh
     * shows meanwhile, whatever the zoom's speed or the frame rate. A coarser level only waits with more triangles.
     */
    private static final float LEVEL_GROWTH = 1.25f;
    /** The frames drawn, as {@link #packLevels} counts them. */
    private long levelFrame;
    /** Some chunk's packed props left the levels its caches hold ({@link Chunk#levelsStale}). */
    private boolean levelsPending;

    /**
     * Once a frame, after its detail selection. A chunk repacks its prop caches the moment a packed prop changes level
     * (updateDetail); a pack copies every packed prop of the chunk (24 ms for 64 hexes of rubble, strongpoints and
     * timber on an RTX 4070), and in a zoom that keeps crossing some prop's threshold (props of many sizes) that was
     * every frame. A chunk that packed a level change within the last {@link #LEVEL_WAIT} frames therefore waits
     * here, drawing the levels it packed last: until the first frame its props kept their levels, until those frames
     * have passed, or until a prop waiting for a finer level has grown {@link #LEVEL_GROWTH} on screen
     * ({@link Chunk#levelsDue}); one such chunk a frame.
     */
    private void packLevels() {
        levelFrame++;
        settleLevels();
        if (!levelsPending) { return; }
        levelsPending = false;
        boolean waited = false;
        for (Chunk chunk : chunks) {
            if (!chunk.levelsStale) { continue; }
            // One whose props are still taking their levels repacks once they all have (detailProps).
            if (chunk.levelsWaiting) {
                levelsPending = true;
                continue;
            }
            if (!chunk.levelsChanged || chunk.levelsDue(levelFrame) && !waited) {
                waited |= chunk.levelsChanged;
                recacheProps(chunk);
            } else {
                levelsPending = true;
            }
            chunk.levelsChanged = false;
        }
    }

    /**
     * Each tree takes the level its own size asks, dissolving into it in a live view (Stand#detail): not in a chunk
     * the last view did not show, where there is no picture to dissolve from. The shadow map chooses its own levels
     * from its texel (renderDepth).
     */
    private void detailTrees(Chunk chunk, float pixelsPerUnit) {
        float dissolve = chunk.viewed ? levelDissolve() : 0;
        treesSettle = Math.max(treesSettle, Math.max(chunk.stand.detail(pixelsPerUnit, clock, dissolve),
              chunk.scatterStand.detail(pixelsPerUnit, clock, dissolve)));
        chunk.standVisible = chunk.scatterStand.visible();
    }

    /**
     * For tests: each model file a prop outside the tree stands draws from, and whether one of its props draws the
     * file's near mesh in the last view. Where every prop is small on screen, a file that holds simpler levels and
     * still draws its near mesh is drawn by a path that never takes them.
     */
    Map<java.io.File, Boolean> propFiles() {
        Map<java.io.File, Boolean> files = new HashMap<>();
        for (Chunk chunk : chunks) {
            for (Prop prop : chunk.props) {
                java.io.File file = prop.standTree() ? null : assets.modelFile(prop.levels.getFirst());
                if (file != null) { files.merge(file, prop.instance.model == prop.levels.getFirst(), Boolean::logicalOr); }
            }
        }
        return files;
    }

    /** Whether the board has water, where a falling unit splashes (GpuWaterImpacts). */
    boolean hasWater() { return chunks.stream().anyMatch(chunk -> !chunk.ground.water.isEmpty()); }

    /**
     * Links the spore and geyser programs now (GpuBattleView's warm-up) on a board that has them, not when the first
     * comes into view; in the editor, which a stroke may give them, the geysers' and the wave simulations' always: they
     * link in milliseconds, and a stroke's first water must not hold a frame.
     */
    void prepareEffects() {
        if (chunks.stream().anyMatch(chunk -> !chunk.spores.isEmpty())) { fungus.prepare(); }
        if (editable || chunks.stream().anyMatch(chunk -> !chunk.geysers.isEmpty())) { geysers.prepare(); }
        if (editable) {
            ocean.prepare();
            lavaOcean.prepare();
        }
    }

    @Override
    public void dispose() {
        fieldMorphs.dispose();
        if (lifts != null) { lifts.dispose(); lifts = null; }
        falls.disposeSpans();
        destruction.clear();
        falls.cuts.dispose();
        meshGeneration++;
        // Not shutdownNow: a chunk's parallel streams fork into this pool, and a worker joining a subtask that
        // shutdownNow dropped from the queue waits forever. The bumped generation lets every queued task cancel itself.
        detailWorker.shutdown();
        planting = null;
        // Workers borrow chunk/asset data. Wait for actual termination before freeing those resources, even if
        // closing is interrupted.
        boolean interrupted = false;
        while (!detailWorker.isTerminated()) {
            try { detailWorker.awaitTermination(1, TimeUnit.DAYS); }
            catch (InterruptedException ignored) { interrupted = true; }
        }
        if (interrupted) { Thread.currentThread().interrupt(); }
        familyPrograms.dispose();
        if (terrainMaterialPreparation != null) { terrainMaterialPreparation.dispose(); }
        terrainMaterialSamples.forEach(sample -> sample.meshPart.mesh.dispose());
        terrainMaterialSamples.clear();
        fallShadowSamples.forEach(sample -> sample.meshPart.mesh.dispose());
        fallShadowSamples.clear();
        retiredChunks.forEach(Chunk::dispose);
        retiredChunks.clear();
        if (rebuild != null) { rebuild.replacements.values().forEach(Chunk::dispose); }
        for (DetailJob job : pending) { discard(job); }
        pending.clear();
        rebuild = null;
        requested = null;
        if (detailJob != null) { discard(detailJob); }
        detailJob = null;
        detailCache.values().forEach(Chunk::dispose);
        detailCache.clear();
        farCache.values().forEach(Chunk::dispose);
        farCache.clear();
        terrainBatch.clear();
        groundCover.dispose();
        biomeVegetation.dispose();
        surfaceScars.dispose();
        groundDamage.dispose();
        scatterSource = null;
        scatterTiles = null;
        propBatch.dispose();
        fungus.dispose();
        geysers.dispose();
        groundFamilies.dispose();
        groundBuckets.dispose();
        overlayBuckets.dispose();
        farGeometry.dispose();
        detailGeometry.dispose();
        farGround.dispose();
        detailGround.dispose();
        waterPages.dispose();
        pickingSurfaces.clear();
        chunks.forEach(Chunk::dispose);
        indirect.dispose();
        chunks.clear();
        ground.dispose();
        roadMaskAtlas.dispose();
        rims.clear();
        scenery.dispose();
        batch.dispose();
        if (prepassShaders != null) { prepassShaders.dispose(); }
        environmentLighting.dispose();
        crystalTransmission.dispose();
        lavaLighting.dispose();
        destruction.dispose();
        depthBatch.dispose();
        shadowMap.dispose();
        endPlantJobs();
        dropScarModels();
        if (ownsAssets) { assets.dispose(); } else { assets.release(this); }
        rainNoise.dispose();
        surfaceNoise.dispose();
        waterDepth.dispose();
        cutoutFade.dispose();
        sectionFade.dispose();
        ocean.dispose();
        waterExposure.dispose();
        waterWake.dispose();
        waterCut.dispose();
        lavaOcean.dispose();
        featureTriangles.clear();
        featureGrids.clear();
    }
}
