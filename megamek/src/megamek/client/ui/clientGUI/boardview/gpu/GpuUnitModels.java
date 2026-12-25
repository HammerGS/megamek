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

import com.fasterxml.jackson.databind.JsonNode;
import megamek.common.Configuration;
import megamek.logging.MMLogger;
import org.megamek.render.math.MathUtils;
import org.megamek.render.math.Vector3;

/**
 * Workers decode each asset into shared meshes and a ready-to-copy hierarchy. While streaming, {@link #pump}
 * budgets assembly across frames and the unit keeps its meeple until the model is ready.
 */
final class GpuUnitModels {
    /** Enable authored unit meshes in both GPU camera views. */
    static final boolean ENABLED = true;
    /** Render-thread time a shown frame gives {@link #pump}. */
    private static final long FRAME_NANOS = 2_000_000;

    private static final MMLogger LOGGER = MMLogger.create(GpuUnitModels.class);
    private final Path root;
    /** Recipes and catalogs, parsed on the pool (a unit's hint) or here; read from both. */
    private final Map<Path, CompletableFuture<JsonNode>> descriptors = new ConcurrentHashMap<>();
    private final Map<Path, ModularAsset> modular = new HashMap<>();
    /** Each asset's decode on the pool, in request order. */
    private final Map<Path, CompletableFuture<ModularAsset>> decoding = new LinkedHashMap<>();
    /** The units whose assembly waits for assets, in request order. */
    private final Map<AssemblyKey, Waiting> waiting = new LinkedHashMap<>();
    /** The paths an assembly attempt found unready ({@link #pump}), and whether one is running. */
    private final Set<Path> requested = new HashSet<>();
    private boolean attempting;
    private boolean deferred;
    /** When this frame's {@link #pump} began, and whether the frame did an item of the budget's work yet. */
    private long frameStart;
    private boolean frameWorked;
    /** Each unit's assembly, and each drawn part's of a large unit drawn in parts (an armed building hex by hex). */
    private final Map<AssemblyKey, Assembly> assemblies = new HashMap<>();

    // The Vulkan renderer retains the articulated batch while showing artwork. Keep its other display choice too.
    private record AssemblyKey(int unit, int part, boolean meeple) { }
    private final Set<Path> failed = new HashSet<>();
    // Asset previews use authored models. The board supplies its window's selection before each frame.
    private UnitDisplayMode displayMode = UnitDisplayMode.MODELS;

    /** While streaming, assemblies wait for {@link #pump} instead of loading at once. */
    void setDisplayMode(UnitDisplayMode mode, boolean deferred) {
        displayMode = mode;
        this.deferred = deferred;
    }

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

    /** An attempt met an asset still decoding: it waits without a stack trace. */
    static final class Pending extends RuntimeException {
        private Pending() { super(null, null, false, false); }
    }

    GpuUnitModels() {
        this(Configuration.dataDir().toPath().resolve("models"));
    }

    /** Review tests may use a separate asset root; the game always uses its deployed models directory. */
    GpuUnitModels(Path root) {
        this.root = root.toAbsolutePath().normalize();
    }

    /** Imported poses share immutable geometry with every assembled rig. */
    record ModularAsset(UnitModelDescriptor descriptor, List<UnitPose> levels, List<Integer> triangleCounts) {
        UnitPose model() { return levels.getFirst(); }
        UnitPose model(int level) { return levels.get(level); }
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
    }

    JsonNode descriptor(String asset) {
        Path file = root.resolve(asset).normalize();
        var parsed = descriptors.computeIfAbsent(file, path -> GpuAssets.pooled(() -> parse(path, asset)));
        if (attempting && !parsed.isDone()) {
            requested.add(file);
            throw new Pending();
        }
        return GpuAssets.joined(parsed);
    }

    /** {@code file} ({@code asset}) read once, its path checked then; on the worker or calling thread. */
    private JsonNode parse(Path file, String asset) {
        try {
            return UnitModelDescriptor.RECIPES.readValue(UnitModelDescriptor.contained(root, file).toFile());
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
        return publish(descriptor, decoded);
    }

    /** Publish the worker result to the render-thread library, or use the fallback when it failed. */
    private ModularAsset publish(Path descriptor, CompletableFuture<ModularAsset> decoded) {
        try {
            var asset = GpuAssets.joined(decoded);
            modular.put(descriptor, asset);
            return asset;
        } catch (RuntimeException error) {
            failed.add(descriptor);
            LOGGER.warn("Cannot load modular unit asset {}; using its fallback: {}", descriptor, error.getMessage());
            return null;
        }
    }

    /** Decode and measure the entire asset on the worker. Repeated levels share one rig and its geometry. */
    private ModularAsset decode(Path descriptor) {
        try {
            UnitModelDescriptor.contained(root, descriptor);
            var value = UnitModelDescriptor.read(descriptor);
            Path mesh = UnitModelDescriptor.contained(root, descriptor.getParent().resolve(value.mesh()));
            // The descriptor only accepts GLB meshes, whose levels are named groups.
            var data = RigidGlb.loadLods(mesh.toFile(), root);
            List<UnitPose> levels = new java.util.ArrayList<>();
            List<Integer> counts = new java.util.ArrayList<>();
            for (int level = 0; level < 3; level++) {
                var geometry = data.get(Math.min(level, data.size() - 1));
                int previous = data.indexOf(geometry);
                counts.add(previous < level ? counts.get(previous) : value.validate(geometry, level));
                levels.add(previous < level ? levels.get(previous) : rig(geometry));
            }
            return new ModularAsset(value, List.copyOf(levels), List.copyOf(counts));
        } catch (IOException error) {
            throw new UncheckedIOException(error.getMessage(), error);
        }
    }

    /** Named triangle ranges and linear finishes are shared across all uses of a GLB. */
    private static UnitPose rig(ModelData geometry) {
        if (!(geometry instanceof RigidGlb.Data data) || !data.alphaTests.isEmpty() || !data.blends.isEmpty()) {
            throw new IllegalArgumentException("Expected an opaque unit mesh");
        }
        Map<String, UnitGeometry.Material> materials = new HashMap<>();
        for (var material : data.materials) {
            var surface = data.surfaces.get(material.id);
            if ((!material.textures.isEmpty() || surface.map() != null)
                  && (surface.board() == null || data.paintMasks.contains(material.id))) {
                throw new IllegalArgumentException("Unsupported unit texture on " + material.id);
            }
            var base = material.diffuse;
            var glow = material.emissive;
            var finish = new UnitGeometry.Finish(base.r, base.g, base.b, base.a,
                  glow == null ? 0 : UnitGeometry.Finish.rgb(glow.r, glow.g, glow.b),
                  surface.roughness(), surface.metallic(), surface.board());
            materials.put(material.id, new UnitGeometry.Material(material.id, finish));
        }
        Map<String, UnitGeometry.Range> ranges = new HashMap<>();
        for (var source : data.meshes) {
            var groups = new short[source.parts.length][];
            for (int i = 0; i < groups.length; i++) { groups[i] = source.parts[i].indices; }
            var mesh = new UnitGeometry(source.vertices, UnitGeometry.pack(groups), RigidGlb.STRIDE, 0, 3, 10, 6);
            int first = 0;
            for (var part : source.parts) {
                ranges.put(part.id, new UnitGeometry.Range(mesh, first, part.indices.length));
                first += part.indices.length;
            }
        }
        var pose = new UnitPose();
        for (var root : data.nodes) { pose.roots.add(joint(root, ranges, materials)); }
        pose.index();
        pose.calculateTransforms();
        return pose;
    }

    private static UnitPose.Joint joint(ModelNode source, Map<String, UnitGeometry.Range> ranges,
          Map<String, UnitGeometry.Material> materials) {
        var joint = new UnitPose.Joint(source.id);
        joint.translation.set(source.translation);
        joint.rotation.set(source.rotation);
        joint.scale.set(source.scale);
        for (var part : source.parts) {
            joint.parts.add(new UnitPose.Part(ranges.get(part.meshPartId), materials.get(part.materialId)));
        }
        for (var child : source.children) { joint.addChild(joint(child, ranges, materials)); }
        return joint;
    }

    /** The formation's actual transport rigs give its movement boarding and unloading stages. */
    boolean hasInfantryTransports(BoardScene.Unit unit) {
        if (unit == null || unit.sensorContact()) { return false; }
        var model = get(unit.model(), unit.id(), unit.part());
        return model != null && model.rigs().stream().anyMatch(UnitRig::transport);
    }

    /** Effects may use a displayed assembly, but must never rebuild a past loadout during recovery after a refit. */
    GpuUnitModel loaded(BoardScene.UnitModel selection, int unitId, int part) {
        var assembly = matchingAssembly(selection, unitId, part);
        return assembly == null ? null : assembly.model();
    }

    /** A cached decision to use artwork is valid until the assembly changes, too. */
    boolean assembled(BoardScene.UnitModel selection, int unitId, int part) {
        return matchingAssembly(selection, unitId, part) != null;
    }

    private Assembly matchingAssembly(BoardScene.UnitModel selection, int unitId, int part) {
        var assembly = assemblies.get(new AssemblyKey(unitId, part, displayMode.meeple(selection)));
        return selection != null && selection.state() != null
              && assembly != null && assembly.matches(selection, displayMode.meeple(selection)) ? assembly : null;
    }

    /** @return the unit's assembly, or {@code null} for its artwork token or sprite */
    GpuUnitModel get(BoardScene.UnitModel selection, int unitId) {
        return get(selection, unitId, -1);
    }

    /** @return the assembly of the unit, or of its drawn part {@code part} (-1 for all of it) */
    GpuUnitModel get(BoardScene.UnitModel selection, int unitId, int part) {
        if (selection == null) {
            return null;
        }
        boolean meeple = displayMode.meeple(selection);
        var key = new AssemblyKey(unitId, part, meeple);
        Assembly cached = assemblies.get(key);
        if (selection.state() != null && cached != null && cached.matches(selection, meeple)) {
            return cached.model();
        }
        if (deferred && selection.state() != null) {
            // The board shows: assembled at once while the frame has time and every asset is made (a second switch);
            // otherwise it waits for pump, its meeple standing meanwhile. A unit already shown as an assembly of the
            // same kind (a squad's losses, a refit) is assembled at once whatever the budget when its assets are made:
            // a formation's lost figures fall as casualties only where one assembly replaces the other
            //, never through a meeple standing between them.
            boolean again = cached != null && cached.meeple() == meeple;
            var unit = waiting.get(key);
            if (unit == null || !unit.wanted.matches(selection, meeple)) {
                assemblies.remove(key);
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
     * Shown frames' share of the work: publish newly decoded assets, in request order, then the waiting
     * units' assemblies, for 2 ms after the first item (unlimited while the loading stage hides the board). Render
     * thread only, once per frame.
     */
    void pump() {
        frameStart = System.nanoTime();
        frameWorked = false;
        for (var iterator = decoding.entrySet().iterator(); iterator.hasNext(); ) {
            var entry = iterator.next();
            if (!entry.getValue().isDone()) { continue; }
            if (spent()) { return; }
            iterator.remove();
            publish(entry.getKey(), entry.getValue());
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
            JsonNode recipe = GpuAssets.joined(descriptors.computeIfAbsent(root.resolve(selection.asset()).normalize(),
                  path -> GpuAssets.pooled(() -> parse(path, selection.asset()))));
            for (String key : new String[] { "body", "bodyLod1", "farBody", "trooper", "trooperLod1", "farTrooper" }) {
                String asset = recipe.path(key).asText(null);
                if (asset != null) { assets.add(root.resolve(asset).normalize()); }
            }
            String catalog = recipe.path("equipment").asText(null);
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
            String component = descriptor(catalog).path(state.structure().iconKey()).asText(null);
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
        JsonNode value;
        try {
            value = descriptor(asset);
            // Only modular (schema 2) descriptors exist; the older pre-built variant format is no longer read.
            if (value.path("schema").asInt() != 2) {
                throw new IllegalArgumentException("Unsupported unit-model schema " + value.path("schema").asInt());
            }
        } catch (Pending pending) {
            throw pending;
        } catch (RuntimeException error) {
            failed.add(descriptor);
            LOGGER.warn("Cannot load 3D unit asset {}; using its fallback: {}", descriptor, error.getMessage());
            return null;
        }
        // A turret always shows its weapons, whatever the display mode.
        if (meeple && !"building-turret".equals(value.path("kind").asText(null))) {
            // Troops stand as their recipe's meeple formation; every other unit is its artwork token.
            String figures = value.path("meeple").asText(null);
            return figures == null ? null : load(figures, selection, false);
        }
        if (selection.state() == null) {
            return null;
        }
        try {
            String compatibility = value.path("compatibility").asText(null);
            if (compatibility != null && !compatibility.equals(selection.variant())) {
                return null;
            }
            var structure = selection.state().structure();
            return switch (value.required("kind").asText()) {
                case "mek" -> MekVisual.assemble(this, value, structure);
                case "building-turret" -> BuildingTurretVisual.assemble(this, value, structure);
                case "family" -> FamilyVisual.assemble(this, value, structure);
                case "squadron" -> SquadronVisual.assemble(this, value, structure);
                case "formation" -> {
                    String family = value.required("family").asText();
                    var parts = switch (family) {
                        case "infantry" -> InfantryVisual.parts(structure, value, selection.figures());
                        case "battle-armor" -> BattleArmorVisual.parts(structure, value);
                        default -> throw new IllegalArgumentException("Unknown formation family");
                    };
                    yield formation(parts, lod1Suits(value), UnitFamilyScale.forFamily(family));
                }
                default -> throw new IllegalArgumentException("Unknown assembly kind");
            };
        } catch (Pending pending) {
            throw pending;
        } catch (RuntimeException error) {
            // A bad custom loadout must not poison a shared descriptor for every other unit.
            LOGGER.warn("Cannot load 3D unit asset {}; using its fallback: {}", descriptor, error.getMessage());
            return null;
        }
    }

    /** A formation's optional LOD1 suit, keyed by its LOD0 trooper. Older custom field names remain readable. */
    private static Map<String, String> lod1Suits(JsonNode descriptor) {
        String trooper = descriptor.path("trooper").asText(null);
        String trooperLod1 = descriptor.path("trooperLod1").asText(descriptor.path("farTrooper").asText(null));
        return (trooper == null || trooperLod1 == null) ? Map.of() : Map.of(trooper, trooperLod1);
    }

    /**
     * @param lod1Suits simpler suits, keyed by the trooper asset they stand in for, attached to the same joints and
     *                 hidden until {@link GpuUnitInstance} shows them for a squad small on screen
     */
    private GpuUnitModel formation(List<InfantryVisual.Part> parts, Map<String, String> lod1Suits,
          UnitFamilyScale familyScale) {
        UnitPose assembled = new UnitPose();
        List<UnitRig> rigs = new java.util.ArrayList<>();
        List<Set<UnitGeometry>> meshes = List.of(new HashSet<>(), new HashSet<>(), new HashSet<>());
        int bodyTriangles = 0;
        for (var part : parts) {
            ModularAsset asset = modular(part.asset());
            if (asset == null) {
                throw new IllegalArgumentException("Missing formation component: " + part.asset());
            }
            if (!"equipment".equals(asset.descriptor().kind())) {
                bodyTriangles += asset.triangles();
            }
            UnitPose member = new UnitPose(asset.model());
            String lod1Suit = lod1Suits.get(part.asset());
            List<UnitPose> models = new java.util.ArrayList<>(asset.levels());
            if (models.get(1) == models.getFirst() && lod1Suit != null) {
                var far = modular(lod1Suit);
                if (far != null) {
                    models.set(1, far.model());
                    if (asset.model(2) == asset.model(1)) { models.set(2, far.model()); }
                }
            }
            var memberLevels = attachDetailLevels(models, member::joint, node -> { }, part.asset());
            for (int level = 0; level < 3; level++) { meshes.get(level).addAll(memberLevels.get(level)); }
            UnitPose.Joint placement = new UnitPose.Joint(part.id());
            placement.translation.set(part.x(), part.y(), 0);
            placement.rotation.set(Vector3.Z, part.heading() * MathUtils.radiansToDegrees);
            placement.scale.set(part.scale(), part.scale(), part.scale());
            for (UnitPose.Joint node : member.roots) {
                placement.addChild(node);
            }
            assembled.roots.add(placement);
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
    }

    /** Attach each distinct mesh once to the original rig, retaining the loader's per-component fallback. */
    static List<Set<UnitGeometry>> attachDetailLevels(List<UnitPose> models, Function<String, UnitPose.Joint> fullNodes,
          Consumer<UnitPose.Joint> prepare, String asset) {
        List<Set<UnitGeometry>> result = new java.util.ArrayList<>();
        for (int level = 0; level < models.size(); level++) {
            UnitPose model = models.get(level);
            int previous = models.indexOf(model);
            if (previous < level) {
                result.add(new HashSet<>(result.get(previous)));
                continue;
            }
            Set<UnitGeometry> meshes = new HashSet<>();
            if (level == 0) {
                for (var node : model.joints()) {
                    for (var part : node.parts) { meshes.add(part.geometry()); }
                }
            } else {
                var nodes = model.copyRoots();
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
    private static void attachDetailParts(Iterable<UnitPose.Joint> farNodes, Function<String, UnitPose.Joint> fullNodes, String logPrefix,
          Set<UnitGeometry> meshes) {
        List<UnitPose.Joint> nodes = new java.util.ArrayList<>();
        collectNodes(farNodes, nodes);
        for (UnitPose.Joint farNode : nodes) {
            if (farNode.parts.isEmpty()) {
                continue;
            }
            UnitPose.Joint joint = fullNodes.apply(farNode.id);
            if (joint == null) {
                LOGGER.warn("{} has node {}, which the full model lacks; its parts are left out", logPrefix, farNode.id);
                continue;
            }
            for (UnitPose.Part farPart : farNode.parts) {
                farPart.enabled(false);
                joint.parts.add(farPart);
                meshes.add(farPart.geometry());
            }
        }
    }

    private static void collectNodes(Iterable<UnitPose.Joint> nodes, List<UnitPose.Joint> into) {
        for (UnitPose.Joint node : nodes) {
            into.add(node);
            collectNodes(node.children, into);
        }
    }

    void retainAssemblies(Set<Integer> visibleIds) {
        waiting.keySet().removeIf(key -> !visibleIds.contains(key.unit()));
        assemblies.keySet().removeIf(key -> !visibleIds.contains(key.unit()));
    }

    void dispose() {
        assemblies.clear();
        modular.clear();
        descriptors.clear();
        failed.clear();
        // Decodes still running end in plain data, which no one takes.
        decoding.clear();
        waiting.clear();
    }
}
