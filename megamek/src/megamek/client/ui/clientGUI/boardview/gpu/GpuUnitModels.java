/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Function;

import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.Mesh;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g3d.Model;
import com.badlogic.gdx.graphics.g3d.ModelInstance;
import com.badlogic.gdx.graphics.g3d.attributes.TextureAttribute;
import com.badlogic.gdx.graphics.g3d.model.MeshPart;
import com.badlogic.gdx.graphics.g3d.model.Node;
import com.badlogic.gdx.graphics.g3d.model.NodePart;
import com.badlogic.gdx.graphics.g3d.model.data.ModelData;
import com.badlogic.gdx.graphics.g3d.model.data.ModelMesh;
import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.utils.Disposable;
import com.badlogic.gdx.utils.JsonReader;
import com.badlogic.gdx.utils.JsonValue;
import megamek.common.Configuration;
import megamek.logging.MMLogger;

/**
 * View-owned unit assets. Failed or absent assets fall back without breaking the board. While the
 * board shows (setDisplayMode's deferred) a unit's assembly waits for its assets, which the common pool decodes into
 * plain data; {@link #pump} makes their Models and assembles the waiting units in a budget a frame, the unit's meeple
 * standing meanwhile ({@link #pending}).
 */
final class GpuUnitModels implements Disposable {
    /** Enable authored unit meshes in both GPU camera views. */
    static final boolean ENABLED = true;
    /** Render-thread time a shown frame gives {@link #pump}, as GpuMeshPage.BUILD_NANOS gives a page. */
    private static final long FRAME_NANOS = 2_000_000;

    private static final MMLogger LOGGER = MMLogger.create(GpuUnitModels.class);
    private final Path root;
    private final boolean cpuOnly;
    /** Recipes and catalogs, parsed on the pool (a unit's hint) or here; read from both. */
    private final Map<Path, CompletableFuture<JsonValue>> descriptors = new ConcurrentHashMap<>();
    private final Map<Path, ModularAsset> modular = new HashMap<>();
    /** Each asset's decode on the pool, until its Models are made; in request order. */
    private final Map<Path, CompletableFuture<Decoded>> decoding = new LinkedHashMap<>();
    /** The units whose assembly waits for assets, in request order. */
    private final Map<AssemblyKey, Waiting> waiting = new LinkedHashMap<>();
    /** The paths an assembly attempt found unready ({@link #pump}), and whether one is running. */
    private final Set<Path> requested = new HashSet<>();
    private boolean attempting;
    private boolean deferred;
    /** When this frame's {@link #pump} began, and whether the frame did an item of the budget's work yet. */
    private long frameStart;
    private boolean frameWorked;
    /** The warm-up's units (prefetch) and their assets' guesses, until pump requests them. */
    private final Set<BoardScene.UnitModel> prefetched = new HashSet<>();
    private final List<CompletableFuture<List<Path>>> prefetches = new java.util.ArrayList<>();
    /** Each unit's assembly, and each drawn part's of a large unit drawn in parts (an armed building hex by hex). */
    private final Map<AssemblyKey, Assembly> assemblies = new HashMap<>();

    private record AssemblyKey(int unit, int part) { }
    private final Set<Path> failed = new HashSet<>();
    private final Map<String, Texture> modelTextures = new HashMap<>();
    private Texture bark;
    // Asset previews use authored models. The board supplies its window's selection before each frame.
    private UnitDisplayMode displayMode = UnitDisplayMode.MODELS;
    private boolean tactical;

    /** @param tactical whether the window shows the Tactical View, where every unit is its artwork token */
    void setDisplayMode(UnitDisplayMode mode, boolean tactical) {
        setDisplayMode(mode, tactical, false);
    }

    /** @param deferred whether the board shows: assemblies wait for {@link #pump} instead of loading at once */
    void setDisplayMode(UnitDisplayMode mode, boolean tactical, boolean deferred) {
        displayMode = mode;
        this.tactical = tactical;
        this.deferred = deferred;
    }

    /**
     * Starts decoding, on the pool, the assets of this unit's authored model (once a unit; null does nothing), so that
     * {@link #model} finds them made: the loading stage's warm-up (its units: GpuBattleView#warmUnits).
     */
    void prefetch(BoardScene.UnitModel selection) {
        if (selection != null && selection.state() != null && prefetched.add(selection)) {
            prefetches.add(GpuAssets.pooled(() -> hint(selection, false)));
        }
    }

    /**
     * The unit's authored model, assembled now whatever the display, for the caller to own and dispose: the loading
     * stage's warm-up poses and prepares it, so the first switch to 3D Models runs code already loaded.
     */
    GpuUnitModel model(BoardScene.UnitModel selection) {
        return selection == null || selection.state() == null ? null : assemble(selection, false);
    }

    /** Whether the unit stands as its meeple until its assembly is ready. */
    boolean pending(int unitId, int part) {
        return waiting.containsKey(new AssemblyKey(unitId, part));
    }

    /** A modular asset as the pool decodes it: plain data, no GL and no libGDX scene object. */
    private record Decoded(UnitModelDescriptor descriptor, List<ModelData> levels, List<Integer> triangles) { }

    /** A unit's assembly waiting for assets: {@code needs} the paths to resolve, first its recipe's guess (hint). */
    private static final class Waiting {
        final Assembly wanted;
        final BoardScene.UnitModel selection;
        final Set<Path> needs = new HashSet<>();
        CompletableFuture<List<Path>> hint;
        boolean hinted;

        Waiting(Assembly wanted, BoardScene.UnitModel selection) {
            this.wanted = wanted;
            this.selection = selection;
        }
    }

    /** An attempt met an asset still decoding: it waits ({@link GpuGlsl.Pending}'s way, without a stack trace). */
    static final class Pending extends RuntimeException {
        private Pending() { super(null, null, false, false); }
    }

    /** Same module cache and assembly as the GL view, with CPU meshes for picking and upload by another renderer. */
    static GpuUnitModels cpu() {
        return new GpuUnitModels(Configuration.dataDir().toPath().resolve("models"), true);
    }

    GpuUnitModels() {
        this(Configuration.dataDir().toPath().resolve("models"));
    }

    /** Review tests may use a separate asset root; the game always uses its deployed models directory. */
    GpuUnitModels(Path root) {
        this(root, false);
    }

    private GpuUnitModels(Path root, boolean cpuOnly) {
        this.root = root.toAbsolutePath().normalize();
        this.cpuOnly = cpuOnly;
    }

    /** The library owns Model disposal. Callers create independent ModelInstances, which share its buffers. */
    record ModularAsset(UnitModelDescriptor descriptor, List<Model> levels, List<Integer> triangleCounts) {
        Model model() { return levels.getFirst(); }
        Model model(int level) { return levels.get(level); }
        int triangles() { return triangleCounts.getFirst(); }
        int triangles(int level) { return triangleCounts.get(level); }
    }

    private record Assembly(String asset, String fallback, String variant, int figures, boolean meeple,
          UnitModelState.Structure structure, GpuUnitModel model) {
        boolean matches(BoardScene.UnitModel selection, boolean meeple) {
            return this.meeple == meeple && java.util.Objects.equals(asset, selection.asset())
                  && java.util.Objects.equals(fallback, selection.fallback())
                  && java.util.Objects.equals(variant, selection.variant()) && figures == selection.figures()
                  && structure.equals(selection.state().structure());
        }

        void dispose() {
            if (model != null && model.modularCoordinates()) {
                model.dispose();
            }
        }
    }

    JsonValue descriptor(String asset) {
        Path file = root.resolve(asset).normalize();
        var parsed = descriptors.computeIfAbsent(file, path -> GpuAssets.pooled(() -> parse(path, asset)));
        if (attempting && !parsed.isDone()) {
            requested.add(file);
            throw new Pending();
        }
        return GpuAssets.joined(parsed);
    }

    /** {@code file} ({@code asset}) read once, its path checked then; GL-free, on the pool or here. */
    private JsonValue parse(Path file, String asset) {
        try {
            UnitModelDescriptor.contained(root, file);
            return new JsonReader().parse(new FileHandle(file.toFile()));
        } catch (IOException error) {
            throw new IllegalArgumentException("Cannot read model descriptor: " + asset, error);
        }
    }

    ModularAsset modular(String asset) {
        Path descriptor = root.resolve(asset).normalize();
        if (!descriptor.startsWith(root) || failed.contains(descriptor)) {
            return null;
        }
        if (modular.containsKey(descriptor)) {
            return modular.get(descriptor);
        }
        var decoded = decoding.computeIfAbsent(descriptor, path -> GpuAssets.pooled(() -> decode(path)));
        if (attempting && !decoded.isDone()) {
            requested.add(descriptor);
            throw new Pending();
        }
        decoding.remove(descriptor);
        return create(descriptor, decoded);
    }

    /** The asset's Models from its finished (or here finished) decode, or null for the fallback when it failed. */
    private ModularAsset create(Path descriptor, CompletableFuture<Decoded> decoded) {
        try {
            var asset = create(GpuAssets.joined(decoded));
            modular.put(descriptor, asset);
            return asset;
        } catch (RuntimeException error) {
            failed.add(descriptor);
            LOGGER.warn("Cannot load modular unit asset {}; using its fallback: {}", descriptor, error.getMessage());
            return null;
        }
    }

    /** The descriptor and its mesh's levels, checked: GL-free, on the pool or here. */
    private Decoded decode(Path descriptor) {
        try {
            UnitModelDescriptor.contained(root, descriptor);
            var value = UnitModelDescriptor.read(descriptor);
            Path mesh = UnitModelDescriptor.contained(root, descriptor.getParent().resolve(value.mesh()));
            // The descriptor only accepts GLB meshes, whose levels are named groups.
            var data = RigidGlb.loadLods(new FileHandle(mesh.toFile()), root);
            List<ModelData> levels = new java.util.ArrayList<>();
            List<Integer> counts = new java.util.ArrayList<>();
            Map<String, float[]> finishes = cpuOnly ? new HashMap<>() : Map.of();
            for (int level = 0; level < 3; level++) {
                var geometry = data.get(Math.min(level, data.size() - 1));
                int previous = data.indexOf(geometry);
                levels.add(geometry);
                counts.add(previous < level ? counts.get(previous) : value.validate(geometry, level));
                if (cpuOnly && previous == level && geometry instanceof RigidGlb.Data rigid && !rigid.images.isEmpty()) {
                    cpuPaint(rigid, finishes);
                }
            }
            return new Decoded(value, List.copyOf(levels), List.copyOf(counts));
        } catch (IOException error) {
            throw new UncheckedIOException(error.getMessage(), error);
        }
    }

    /** The CPU renderer applies its own livery and uses the plate's mean finish across all levels. */
    private static void cpuPaint(RigidGlb.Data data, Map<String, float[]> finishes) {
        for (var material : data.materials) {
            var surface = data.surfaces.get(material.id);
            if (material.textures == null && surface.map() == null) {
                continue;
            }
            if (!"paint".equals(material.id) || surface.board() == null || data.paintMasks.contains(material.id)) {
                throw new IllegalArgumentException("Unsupported CPU unit texture on " + material.id);
            }
            material.textures = null;
            if (surface.map() != null) {
                float[] mean = finishes.computeIfAbsent(surface.board(), GpuMaterialMaps::meanFinish);
                data.surfaces.put(material.id, new RigidGlb.Surface(mean[0], mean[1], null));
            }
        }
        data.images.clear();
    }

    /** Keep libGDX's node, material and transform loading. Only the mesh storage differs from a GL model. */
    private static final class CpuModel extends Model {
        CpuModel(ModelData geometry) {
            if (!(geometry instanceof RigidGlb.Data data) || !data.images.isEmpty()
                  || !data.alphaTests.isEmpty() || !data.blends.isEmpty()) {
                throw new IllegalArgumentException("Expected an opaque, untextured unit mesh");
            }
            try {
                load(data, file -> { throw new IllegalArgumentException("Unsupported unit texture " + file); });
                for (var material : materials) {
                    if ("bark".equals(material.id)) {
                        throw new IllegalArgumentException("Bark requires a board texture");
                    }
                    var surface = data.surfaces.get(material.id);
                    material.set(new GpuLinearColors(), new GpuModelMaterial(surface.roughness(), surface.metallic(), null));
                }
            } catch (RuntimeException | Error failure) {
                dispose();
                throw failure;
            }
        }

        @Override
        protected void convertMesh(ModelMesh source) {
            int count = 0;
            for (var part : source.parts) { count = Math.addExact(count, part.indices.length); }
            var mesh = new Mesh(Mesh.VertexDataType.VertexArray, true, source.vertices.length / RigidGlb.STRIDE,
                  count, source.attributes);
            manageDisposable(mesh);
            meshes.add(mesh);
            mesh.setVertices(source.vertices);
            var indices = mesh.getIndicesBuffer(true).clear();
            for (var part : source.parts) {
                meshParts.add(new MeshPart(part.id, mesh, indices.position(), part.indices.length, part.primitiveType));
                indices.put(part.indices);
            }
            indices.flip();
            for (var part : meshParts) {
                if (part.mesh == mesh) { part.update(); }
            }
        }
    }

    /** A decoded asset's Models, created once on the owning render thread. */
    private ModularAsset create(Decoded decoded) {
        List<Model> levels = new java.util.ArrayList<>();
        try {
            for (int level = 0; level < decoded.levels().size(); level++) {
                var geometry = decoded.levels().get(level);
                int previous = decoded.levels().indexOf(geometry);
                if (previous < level) {
                    levels.add(levels.get(previous));
                    continue;
                }
                if (cpuOnly) {
                    levels.add(new CpuModel(geometry));
                    continue;
                }
                Model model = ModelTextures.create(geometry, modelTextures, (filename, color) ->
                      modelTextures.computeIfAbsent((color ? "color:" : "data:") + filename, key -> color
                            ? GpuColorTexture.create(new FileHandle(filename), true)
                            : GpuColorTexture.createData(new FileHandle(filename), true)));
                levels.add(model);
                for (var material : model.materials) {
                    if ("bark".equals(material.id) && !material.has(TextureAttribute.Diffuse)) {
                        if (bark == null) {
                            bark = GpuColorTexture.create(() -> GpuMaterialMaps.color("vegetation/bark"), true, true);
                            bark.setWrap(Texture.TextureWrap.Repeat, Texture.TextureWrap.Repeat);
                            bark.setFilter(Texture.TextureFilter.MipMapLinearLinear, Texture.TextureFilter.Linear);
                        }
                        material.set(TextureAttribute.createDiffuse(bark));
                    }
                }
            }
            return new ModularAsset(decoded.descriptor(), List.copyOf(levels), decoded.triangles());
        } catch (RuntimeException | Error error) {
            new HashSet<>(levels).forEach(Model::dispose);
            throw error;
        }
    }

    /** Ground props borrow the same module buffers as equipment held by a Mek. */
    ModularAsset equipment(String internalName) {
        String catalog = "units/modular/equipment.json";
        Path path = root.resolve(catalog);
        if (failed.contains(path)) {
            return null;
        }
        try {
            String asset = new UnitEquipmentModels(descriptor(catalog)).asset(internalName);
            return asset == null ? null : modular(asset);
        } catch (Pending pending) {
            throw pending;
        } catch (RuntimeException error) {
            failed.add(path);
            LOGGER.warn("Cannot read equipment catalog {}; keeping flat ground markers: {}", path, error.getMessage());
            return null;
        }
    }

    GpuUnitModel get(BoardScene.UnitModel selection) {
        return get(selection, Integer.MIN_VALUE);
    }

    /** Effects may use a displayed assembly, but must never rebuild a past loadout during recovery after a refit. */
    GpuUnitModel loaded(BoardScene.UnitModel selection, int unitId) {
        return loaded(selection, unitId, -1);
    }

    GpuUnitModel loaded(BoardScene.UnitModel selection, int unitId, int part) {
        var assembly = matchingAssembly(selection, unitId, part);
        return assembly == null ? null : assembly.model();
    }

    /** A cached decision to use artwork is valid until the assembly changes, too. */
    boolean assembled(BoardScene.UnitModel selection, int unitId, int part) {
        return matchingAssembly(selection, unitId, part) != null;
    }

    private Assembly matchingAssembly(BoardScene.UnitModel selection, int unitId, int part) {
        var assembly = assemblies.get(new AssemblyKey(unitId, part));
        return selection != null && !tactical && selection.state() != null
              && assembly != null && assembly.matches(selection, displayMode.meeple(selection)) ? assembly : null;
    }

    /** @return the unit's assembly, or {@code null} for its artwork token or sprite */
    GpuUnitModel get(BoardScene.UnitModel selection, int unitId) {
        return get(selection, unitId, -1);
    }

    /** @return the assembly of the unit, or of its drawn part {@code part} (-1 for all of it) */
    GpuUnitModel get(BoardScene.UnitModel selection, int unitId, int part) {
        if (selection == null || tactical) {
            return null;
        }
        boolean meeple = displayMode.meeple(selection);
        var key = new AssemblyKey(unitId, part);
        Assembly cached = assemblies.get(key);
        if (selection.state() != null && cached != null && cached.matches(selection, meeple)) {
            return cached.model();
        }
        if (deferred && selection.state() != null) {
            // The board shows: assembled at once while the frame has time and every asset is made (a second switch);
            // otherwise it waits for pump, its meeple standing meanwhile. A unit already shown as an assembly of the
            // same kind (a squad's losses, a refit) is assembled at once whatever the budget when its assets are made:
            // a formation's lost figures fall as casualties only where one assembly replaces the other
            // (GpuBattleView's update), never through a meeple standing between them.
            boolean again = cached != null && cached.meeple() == meeple;
            var unit = waiting.get(key);
            if (unit == null || !unit.wanted.matches(selection, meeple)) {
                if (cached != null) {
                    cached.dispose();
                    assemblies.remove(key);
                }
                unit = new Waiting(assembly(selection, meeple, null), selection);
                if ((again || !spent()) && attempt(key, unit)) {
                    waiting.remove(key);
                    return assemblies.get(key).model();
                }
                unit.hint = GpuAssets.pooled(() -> hint(selection, meeple));
                waiting.put(key, unit);
            }
            return null;
        }
        GpuUnitModel model = assemble(selection, meeple);
        if (selection.state() != null) {
            if (cached != null) {
                cached.dispose();
            }
            assemblies.put(key, assembly(selection, meeple, model));
        }
        return model;
    }

    private static Assembly assembly(BoardScene.UnitModel selection, boolean meeple, GpuUnitModel model) {
        return new Assembly(selection.asset(), selection.fallback(), selection.variant(), selection.figures(), meeple,
              selection.state().structure(), model);
    }

    private GpuUnitModel assemble(BoardScene.UnitModel selection, boolean meeple) {
        GpuUnitModel model = meeple ? singleMeeple(selection) : null;
        if (model == null) { model = load(selection.asset(), selection, meeple); }
        if (model == null && !java.util.Objects.equals(selection.asset(), selection.fallback())) {
            model = load(selection.fallback(), selection, meeple);
        }
        return model;
    }

    /**
     * Shown frames' share of the work: the Models of the assets decoded since, in request order, then the waiting
     * units' assemblies, for 2 ms after the first item (unlimited while the loading stage hides the board). Render
     * thread only; GpuBattleView calls it once a frame.
     */
    void pump() {
        frameStart = System.nanoTime();
        frameWorked = false;
        prefetches.removeIf(guess -> {
            if (guess.isDone()) { request(GpuAssets.joined(guess)); }
            return guess.isDone();
        });
        for (var iterator = decoding.entrySet().iterator(); iterator.hasNext(); ) {
            var entry = iterator.next();
            if (!entry.getValue().isDone()) { continue; }
            if (spent()) { return; }
            iterator.remove();
            create(entry.getKey(), entry.getValue());
            frameWorked = true;
        }
        for (var iterator = waiting.entrySet().iterator(); iterator.hasNext(); ) {
            var entry = iterator.next();
            var unit = entry.getValue();
            if (!unit.hinted && unit.hint.isDone()) {
                unit.hinted = true;
                // Only the guess's assets decode: what an attempt found unready (needs) may be a recipe, parsing.
                var guess = GpuAssets.joined(unit.hint);
                unit.needs.addAll(guess);
                request(guess);
            }
            if (!unit.hinted || unit.needs.stream().anyMatch(this::unresolved)) { continue; }
            if (spent()) { return; }
            if (attempt(entry.getKey(), unit)) { iterator.remove(); }
        }
    }

    /** Whether this shown frame's budget is spent, after at least one item ({@link #pump}). */
    private boolean spent() {
        return deferred && frameWorked && System.nanoTime() - frameStart >= FRAME_NANOS;
    }

    /** Assembles the unit if every asset it needs is made; otherwise it keeps the ones it found unready (Pending). */
    private boolean attempt(AssemblyKey key, Waiting unit) {
        frameWorked = true;
        requested.clear();
        attempting = true;
        try {
            var model = assemble(unit.selection, unit.wanted.meeple());
            assemblies.put(key, assembly(unit.selection, unit.wanted.meeple(), model));
            return true;
        } catch (Pending pending) {
            unit.needs.addAll(requested);
            return false;
        } finally {
            attempting = false;
        }
    }

    /** Starts the decodes of these assets that are neither made, failed nor decoding yet. */
    private void request(java.util.Collection<Path> assets) {
        for (Path asset : assets) {
            if (asset.startsWith(root) && !modular.containsKey(asset) && !failed.contains(asset)) {
                decoding.computeIfAbsent(asset, path -> GpuAssets.pooled(() -> decode(path)));
            }
        }
    }

    /** Whether an asset or descriptor a waiting unit needs is still decoding or parsing. */
    private boolean unresolved(Path path) {
        var parsed = descriptors.get(path);
        return decoding.containsKey(path) || (parsed != null && !parsed.isDone());
    }

    /**
     * A guess at the assets a unit needs, so that their decodes start together: its recipe's body and troopers, and
     * each mount's model in its equipment catalog (UnitEquipmentModels#asset). The assembly finds what it misses
     * (Pending). On the pool; reads plain data only.
     */
    private List<Path> hint(BoardScene.UnitModel selection, boolean meeple) {
        List<Path> assets = new java.util.ArrayList<>();
        try {
            if (meeple || selection.asset() == null) { return assets; }
            JsonValue recipe = GpuAssets.joined(descriptors.computeIfAbsent(root.resolve(selection.asset()).normalize(),
                  path -> GpuAssets.pooled(() -> parse(path, selection.asset()))));
            for (String key : new String[] { "body", "bodyLod1", "farBody", "trooper", "trooperLod1", "farTrooper" }) {
                String asset = recipe.getString(key, null);
                if (asset != null) { assets.add(root.resolve(asset).normalize()); }
            }
            String catalog = recipe.getString("equipment", null);
            if (catalog != null) {
                var equipment = new UnitEquipmentModels(GpuAssets.joined(descriptors.computeIfAbsent(
                      root.resolve(catalog).normalize(), path -> GpuAssets.pooled(() -> parse(path, catalog)))));
                for (var mount : selection.state().structure().equipment()) {
                    String asset = equipment.asset(mount.internalName());
                    if (asset != null) { assets.add(root.resolve(asset).normalize()); }
                }
            }
        } catch (RuntimeException guess) {
            // Only a guess: the assembly reports what is wrong with the recipe.
        }
        return assets;
    }

    /** A rider and motorcycle form one vehicle, regardless of the infantry transport/compression recipe. */
    private GpuUnitModel singleMeeple(BoardScene.UnitModel selection) {
        var state = selection.state();
        if (state == null || state.structure().iconKey() == null) { return null; }
        String catalog = "units/modular/meeples/single-units.json";
        Path path = root.resolve(catalog);
        if (failed.contains(path) || !Files.isRegularFile(path)) { return null; }
        try {
            String component = descriptor(catalog).getString(state.structure().iconKey(), null);
            if (component == null) { return null; }
            List<InfantryVisual.Part> parts = selection.figures() == 0 ? List.of()
                  : List.of(new InfantryVisual.Part("vehicle-0", component, 0, 0, 0, 1));
            // The rider shares the human reference scale used by the other authored meeples.
            return formation(parts, Map.of(), UnitFamilyScale.INFANTRY);
        } catch (Pending pending) {
            throw pending;
        } catch (RuntimeException error) {
            failed.add(path);
            LOGGER.warn("Cannot load single-unit meeple {}; using its normal model: {}", catalog, error.getMessage());
            return null;
        }
    }

    private GpuUnitModel load(String asset, BoardScene.UnitModel selection, boolean meeple) {
        if (asset == null) {
            return null;
        }
        Path descriptor = root.resolve(asset).normalize();
        if (!descriptor.startsWith(root) || failed.contains(descriptor)) {
            return null;
        }
        JsonValue value;
        try {
            value = descriptor(asset);
            // Only modular (schema 2) descriptors exist; the older pre-built variant format is no longer read.
            if (value.getInt("schema", 0) != 2) {
                throw new IllegalArgumentException("Unsupported unit-model schema " + value.getInt("schema", 0));
            }
        } catch (Pending pending) {
            throw pending;
        } catch (RuntimeException error) {
            failed.add(descriptor);
            LOGGER.warn("Cannot load 3D unit asset {}; using its fallback: {}", descriptor, error.getMessage());
            return null;
        }
        // A turret always shows its weapons, whatever the display mode.
        if (meeple && !"building-turret".equals(value.getString("kind", null))) {
            // Troops stand as their recipe's meeple formation; every other unit is its artwork token.
            String figures = value.getString("meeple", null);
            return figures == null ? null : load(figures, selection, false);
        }
        if (selection.state() == null) {
            return null;
        }
        try {
            String compatibility = value.getString("compatibility", null);
            if (compatibility != null && !compatibility.equals(selection.variant())) {
                return null;
            }
            if ("mek".equals(value.getString("kind"))) {
                return MekVisual.assemble(this, value, selection.state().structure());
            }
            if ("building-turret".equals(value.getString("kind"))) {
                return BuildingTurretVisual.assemble(this, value, selection.state().structure());
            }
            if ("family".equals(value.getString("kind"))) {
                return FamilyVisual.assemble(this, value, selection.state().structure());
            }
            if ("squadron".equals(value.getString("kind"))) {
                return SquadronVisual.assemble(this, value, selection.state().structure());
            }
            if (!"formation".equals(value.getString("kind"))) {
                throw new IllegalArgumentException("Unknown assembly kind");
            }
            List<InfantryVisual.Part> parts = switch (value.getString("family")) {
                case "infantry" -> InfantryVisual.parts(selection.state().structure(), value, selection.figures());
                case "battle-armor" -> BattleArmorVisual.parts(selection.state().structure(), value);
                default -> throw new IllegalArgumentException("Unknown formation family");
            };
            return formation(parts, lod1Suits(value), UnitFamilyScale.forFamily(value.getString("family")));
        } catch (Pending pending) {
            throw pending;
        } catch (RuntimeException error) {
            // A bad custom loadout must not poison a shared descriptor for every other unit.
            LOGGER.warn("Cannot load 3D unit asset {}; using its fallback: {}", descriptor, error.getMessage());
            return null;
        }
    }

    /** A formation's optional LOD1 suit, keyed by its LOD0 trooper. Older custom field names remain readable. */
    private static Map<String, String> lod1Suits(JsonValue descriptor) {
        String trooper = descriptor.getString("trooper", null);
        String trooperLod1 = descriptor.getString("trooperLod1", descriptor.getString("farTrooper", null));
        return (trooper == null || trooperLod1 == null) ? Map.of() : Map.of(trooper, trooperLod1);
    }

    /**
     * @param lod1Suits simpler suits, keyed by the trooper asset they stand in for, attached to the same joints and
     *                 hidden until {@link GpuUnitInstance} shows them for a squad small on screen
     */
    private GpuUnitModel formation(List<InfantryVisual.Part> parts, Map<String, String> lod1Suits,
          UnitFamilyScale familyScale) {
        // This Model owns only the assembly tree. NodeParts borrow mesh buffers from the shared asset library.
        Model assembled = new Model();
        List<UnitRig> rigs = new java.util.ArrayList<>();
        List<Set<Mesh>> meshes = List.of(new HashSet<>(), new HashSet<>(), new HashSet<>());
        try {
            int bodyTriangles = 0;
            for (var part : parts) {
                ModularAsset asset = modular(part.asset());
                if (asset == null) {
                    throw new IllegalArgumentException("Missing formation component: " + part.asset());
                }
                if (!"equipment".equals(asset.descriptor().kind())) {
                    bodyTriangles += asset.triangles();
                }
                ModelInstance member = new ModelInstance(asset.model());
                String lod1Suit = lod1Suits.get(part.asset());
                List<Model> models = new java.util.ArrayList<>(asset.levels());
                if (models.get(1) == models.getFirst() && lod1Suit != null) {
                    var far = modular(lod1Suit);
                    if (far != null) {
                        models.set(1, far.model());
                        if (asset.model(2) == asset.model(1)) { models.set(2, far.model()); }
                    }
                }
                var memberLevels = attachDetailLevels(models, id -> member.getNode(id, true), node -> { }, part.asset());
                for (int level = 0; level < 3; level++) { meshes.get(level).addAll(memberLevels.get(level)); }
                Node placement = new Node();
                placement.id = part.id();
                placement.translation.set(part.x(), part.y(), 0);
                placement.rotation.set(Vector3.Z, part.heading() * MathUtils.radiansToDegrees);
                placement.scale.set(part.scale(), part.scale(), part.scale());
                for (Node node : member.nodes) {
                    placement.addChild(node);
                }
                assembled.nodes.add(placement);
                rigs.add(new UnitRig(asset.descriptor()).inside(part.id(), ""));
            }
            if (bodyTriangles > UnitModelDescriptor.MAX_TRIANGLES) {
                throw new IllegalArgumentException("Bare formation exceeds the " + UnitModelDescriptor.MAX_TRIANGLES
                      + " triangle ceiling: " + bodyTriangles);
            }
            assembled.calculateTransforms();
            // Troops and transports are authored at canonical size in the Mek standard, like every other body.
            var levels = new GpuUnitModel.DetailLevels(meshes.get(0), meshes.get(1), meshes.get(2),
                  FormationLod.LOD1_PIXELS, FormationLod.LOD2_PIXELS);
            return new GpuUnitModel(assembled, null, true, List.of(), null, rigs, familyScale).detailLevels(levels);
        } catch (RuntimeException error) {
            assembled.dispose();
            throw error;
        }
    }

    /** Attach each distinct mesh once to the original rig, retaining the loader's per-component fallback. */
    static List<Set<Mesh>> attachDetailLevels(List<Model> models, Function<String, Node> fullNodes,
          Consumer<Node> prepare, String asset) {
        List<Set<Mesh>> result = new java.util.ArrayList<>();
        for (int level = 0; level < models.size(); level++) {
            Model model = models.get(level);
            int previous = models.indexOf(model);
            if (previous < level) {
                result.add(new HashSet<>(result.get(previous)));
                continue;
            }
            Set<Mesh> meshes = new HashSet<>();
            if (level == 0) {
                model.meshes.forEach(meshes::add);
            } else {
                var nodes = new ModelInstance(model).nodes;
                nodes.forEach(prepare);
                attachDetailParts(nodes, fullNodes, "[UnitLod] " + asset + " LOD" + level, meshes);
                if (meshes.isEmpty()) { meshes.addAll(result.get(level - 1)); }
            }
            result.add(meshes);
        }
        return result;
    }

    /**
     * Copies every part of a far model, switched off, onto the node of the same name in the full model. Both are built
     * on one rig, so the far parts ride every joint the full model animates and only the drawn detail changes.
     *
     * @param farNodes  the far model's top nodes, already trimmed to the arm forms this unit uses
     * @param fullNodes finds a node of the full model by its name, or gives {@code null} when it has none
     * @param logPrefix the feature tag and model named in a warning
     * @param meshes collects the far parts' meshes, so the instance can tell them from the full ones
     */
    private static void attachDetailParts(Iterable<Node> farNodes, Function<String, Node> fullNodes, String logPrefix,
          Set<Mesh> meshes) {
        List<Node> nodes = new java.util.ArrayList<>();
        collectNodes(farNodes, nodes);
        for (Node farNode : nodes) {
            if (farNode.parts.isEmpty()) {
                continue;
            }
            Node joint = fullNodes.apply(farNode.id);
            if (joint == null) {
                LOGGER.warn("{} has node {}, which the full model lacks; its parts are left out", logPrefix, farNode.id);
                continue;
            }
            for (NodePart farPart : farNode.parts) {
                NodePart hidden = farPart.copy();
                hidden.enabled = false;
                joint.parts.add(hidden);
                meshes.add(hidden.meshPart.mesh);
            }
        }
    }

    private static void collectNodes(Iterable<Node> nodes, List<Node> into) {
        for (Node node : nodes) {
            into.add(node);
            collectNodes(node.getChildren(), into);
        }
    }

    void retainAssemblies(Set<Integer> visibleIds) {
        waiting.keySet().removeIf(key -> !visibleIds.contains(key.unit()));
        assemblies.entrySet().removeIf(entry -> {
            if (visibleIds.contains(entry.getKey().unit())) {
                return false;
            }
            entry.getValue().dispose();
            return true;
        });
    }

    @Override
    public void dispose() {
        assemblies.values().forEach(Assembly::dispose);
        assemblies.clear();
        modular.values().forEach(asset -> new HashSet<>(asset.levels()).forEach(Model::dispose));
        modular.clear();
        modelTextures.values().forEach(Texture::dispose);
        modelTextures.clear();
        if (bark != null) {
            bark.dispose();
            bark = null;
        }
        descriptors.clear();
        failed.clear();
        // Decodes still running end in plain data, which no one takes.
        decoding.clear();
        waiting.clear();
        prefetches.clear();
        prefetched.clear();
    }
}
