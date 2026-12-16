/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiFunction;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g3d.Material;
import com.badlogic.gdx.graphics.g3d.Model;
import com.badlogic.gdx.graphics.g3d.attributes.BlendingAttribute;
import com.badlogic.gdx.graphics.g3d.attributes.FloatAttribute;
import com.badlogic.gdx.graphics.g3d.attributes.TextureAttribute;
import com.badlogic.gdx.graphics.g3d.model.MeshPart;
import com.badlogic.gdx.graphics.g3d.model.Node;
import com.badlogic.gdx.graphics.g3d.model.NodePart;
import com.badlogic.gdx.graphics.g3d.model.data.ModelData;
import com.badlogic.gdx.graphics.g3d.model.data.ModelNode;
import com.badlogic.gdx.graphics.g3d.model.data.ModelTexture;

/** Models borrow textures from their library's cache; each cache alone owns their disposal. */
final class ModelTextures {
    private ModelTextures() { }

    /**
     * A building kit's far atlas map ({@code structures/buildings/<kit>-far_<map>.png}, the kit README's "Far level"): it
     * draws facades the iso camera sees at a slant, which without anisotropic filtering take a mip level softer than the
     * near level's own edges at the switch.
     */
    private static final Pattern FAR_ATLAS =
          Pattern.compile(".*[\\\\/]structures[\\\\/]buildings[\\\\/][^\\\\/]+-far_[a-z]+\\.png");

    // The same albedo may be used with different cutoffs. Keep the mip policy in the role through cache lookup.
    private static final int CANOPY = -3, PAINT = -4, CONIFER = -5, FROND = -6;

    private static int usage(ModelData data, String material, ModelTexture texture) {
        int usage = texture.usage;
        if (usage != ModelTexture.USAGE_DIFFUSE || !(data instanceof RigidGlb.Data glb)) { return usage; }
        if (glb.paintMasks.contains(material)) { return PAINT; }
        float cutoff = glb.alphaTests.getOrDefault(material, 0f);
        return switch (GpuTextureCompression.Kind.albedo(material, cutoff, glb.images.get(texture.fileName))) {
            case CANOPY -> CANOPY;
            case CONIFER -> CONIFER;
            case FROND -> FROND;
            default -> usage;
        };
    }

    private static int textureUsage(int usage) {
        return usage == CANOPY || usage == CONIFER || usage == FROND || usage == PAINT
              ? ModelTexture.USAGE_DIFFUSE : usage;
    }

    /** An image as one glTF role reads it, with its own mip levels and sampler. */
    private record Role(String key, boolean color, Supplier<Pixmap> pixels, RigidGlb.Image image, int usage, String source) {
        GpuColorTexture.Cutout levels() { return levels(pixels.get()); }

        GpuColorTexture.Cutout levels(Pixmap image) {
            if (usage == CANOPY) { return GpuTextureCompression.Kind.CANOPY.colorLevels(image); }
            if (usage == CONIFER) { return GpuTextureCompression.Kind.CONIFER.colorLevels(image); }
            if (usage == FROND) { return GpuTextureCompression.Kind.FROND.colorLevels(image); }
            return usage == PAINT ? GpuColorTexture.paintLevels(image) : GpuColorTexture.cutoutLevels(image);
        }

        /** Its storage when compressed (GpuTextureCompression), else null; on the GL thread. */
        GpuTextureCompression.Kind compressed() {
            var kind = GpuTextureCompression.kind(textureUsage(usage), usage == PAINT);
            if (kind == null) { return null; }
            return switch (usage) {
                case CANOPY -> GpuTextureCompression.Kind.CANOPY;
                case CONIFER -> GpuTextureCompression.Kind.CONIFER;
                case FROND -> GpuTextureCompression.Kind.FROND;
                default -> kind;
            };
        }

        /** Its texture's cache key: a compressed texture is the model's own, never a board draw's texture. */
        String cacheKey() {
            var kind = compressed();
            return kind == null ? key : "bc:" + kind + ":" + key;
        }
    }

    static Model create(ModelData data, Map<String, Texture> cache, BiFunction<String, Boolean, Texture> external) {
        File textures = GpuMaterialMaps.boardTextures();
        Map<String, RigidGlb.Image> images = data instanceof RigidGlb.Data glb ? glb.images : Map.of();
        var usages = new HashMap<String, Integer>();
        List<Map.Entry<String, Integer>> reads = new ArrayList<>();
        for (var material : data.materials) {
            if (material.textures == null) { continue; }
            for (var texture : material.textures) {
                int role = usage(data, material.id, texture);
                usages.putIfAbsent(texture.fileName, role);
                reads.add(Map.entry(texture.fileName, role));
            }
        }
        if (data instanceof RigidGlb.Data glb) {
            glb.surfaces.values().stream().map(RigidGlb.Surface::map).filter(java.util.Objects::nonNull)
                  .forEach(key -> reads.add(Map.entry(key, GpuMaterialMaps.METALLIC_ROUGHNESS_USAGE)));
            glb.surfaces.values().stream().map(RigidGlb.Surface::relief).filter(java.util.Objects::nonNull)
                  .forEach(relief -> reads.add(Map.entry(relief.map(), GpuMaterialMaps.HEIGHT_USAGE)));
        }
        // A glTF role (a ModelTexture usage, or GpuMaterialMaps.METALLIC_ROUGHNESS_USAGE or HEIGHT_USAGE) decides a board
        // material map's layout. Each image's roles resolve once, together on the common pool: a board map's lookup
        // reads its files.
        Map<String, CompletableFuture<Role>> roles = new HashMap<>();
        for (var read : reads) {
            var image = images.get(read.getKey());
            if (image != null) {
                roles.computeIfAbsent(read.getValue() + ":" + read.getKey(),
                      ignored -> GpuAssets.pooled(() -> role(image, read.getKey(), read.getValue(), textures)));
            }
        }
        BiFunction<String, Integer, Role> role = (key, usage) -> {
            var image = images.get(key);
            return image == null ? null : GpuAssets.joined(roles.computeIfAbsent(usage + ":" + key,
                  ignored -> CompletableFuture.completedFuture(role(image, key, usage, textures))));
        };
        // The pixels of the images not cached yet decode together on the common pool, a colour image's mip levels with
        // them (GpuColorTexture#cutoutLevels: averaged by alpha where it has transparent texels, so a distant leaf keeps
        // its colour instead of taking the filler's around it). A texture takes its own at its upload; a managed texture's
        // next one (a context restore) decodes them again.
        Map<String, CompletableFuture<Pixmap>> ahead = new HashMap<>();
        Map<String, CompletableFuture<GpuColorTexture.Cutout>> aheadColours = new HashMap<>();
        Map<String, CompletableFuture<GpuTextureCompression.Prepared>> aheadCompressed = new HashMap<>();
        BiFunction<String, Integer, Texture> load = (key, usage) -> {
            var read = role.apply(key, usage);
            if (read == null) { return external.apply(key, color(usage)); }
            return cache.computeIfAbsent(read.cacheKey(), ignored -> {
                Texture texture = read.compressed() != null ? compressed(read, aheadCompressed.remove(read.cacheKey()))
                      : read.color() ? GpuColorTexture.cutout(() -> {
                    var started = aheadColours.remove(read.key());
                    return started != null ? GpuAssets.joined(started) : read.levels();
                }) : GpuColorTexture.create(() -> {
                    var started = ahead.remove(read.key());
                    return started != null ? GpuAssets.joined(started) : read.pixels().get();
                }, true, false);
                texture.setFilter(filter(read.image().minFilter()), filter(read.image().magFilter()));
                texture.setWrap(wrap(read.image().wrapS()), wrap(read.image().wrapT()));
                if (read.image().file() != null && FAR_ATLAS.matcher(read.image().file()).matches()) {
                    texture.setAnisotropicFilter(8);
                }
                return texture;
            });
        };
        // Decode first, so an invalid image cannot strand meshes inside a partially constructed Model.
        try {
            for (var read : reads) {
                var image = role.apply(read.getKey(), read.getValue());
                if (image == null || cache.containsKey(image.cacheKey())) { continue; }
                var kind = image.compressed();
                if (kind != null) {
                    aheadCompressed.computeIfAbsent(image.cacheKey(), ignored -> GpuAssets.pooled(
                          () -> GpuTextureCompression.prepareModel(image.source(), kind, image.pixels())));
                } else if (image.color()) {
                    aheadColours.computeIfAbsent(image.key(), ignored -> GpuAssets.pooled(image::levels));
                } else {
                    ahead.computeIfAbsent(image.key(), ignored -> GpuAssets.pooled(image.pixels()));
                }
            }
            reads.forEach(read -> load.apply(read.getKey(), read.getValue()));
        } finally {
            // Pixels a failure left untaken, before or during a texture's construction.
            ahead.values().forEach(pixels -> pixels.thenAccept(Pixmap::dispose));
            ahead.clear();
            aheadColours.values().forEach(levels -> levels.thenAccept(untaken -> untaken.image().dispose()));
            aheadColours.clear();
            aheadCompressed.values().forEach(prepared -> prepared.thenAccept(untaken -> {
                if (untaken.image() != null) { untaken.image().dispose(); }
            }));
            aheadCompressed.clear();
        }
        Model model = new Model(data, key -> load.apply(key, usages.getOrDefault(key, ModelTexture.USAGE_UNKNOWN))) {
            private Map<String, MeshPart> partsById;
            private Map<String, Material> materialsById;

            @Override
            protected void loadNodes(Iterable<ModelNode> nodes) {
                // Generated city kits contain thousands of parts. Model.loadNode scans the entire mesh-part array
                // for each reference; index it once while retaining the library's transforms, hierarchy and bones.
                partsById = new HashMap<>();
                materialsById = new HashMap<>();
                for (var part : meshParts) { partsById.putIfAbsent(part.id, part); }
                for (var material : materials) { materialsById.putIfAbsent(material.id, material); }
                try { super.loadNodes(nodes); }
                finally { partsById = null; materialsById = null; }
            }

            @Override
            protected Node loadNode(ModelNode source) {
                if (source.parts != null) {
                    for (var reference : source.parts) {
                        // Skeletal models retain Model's private bone-reference bookkeeping.
                        if (reference.bones != null) { return super.loadNode(source); }
                    }
                }
                ModelNode hierarchy = new ModelNode();
                hierarchy.id = source.id;
                hierarchy.translation = source.translation;
                hierarchy.rotation = source.rotation;
                hierarchy.scale = source.scale;
                hierarchy.children = source.children;
                Node node = super.loadNode(hierarchy);
                if (source.parts != null) {
                    for (var reference : source.parts) {
                        var mesh = reference.meshPartId == null ? null : partsById.get(reference.meshPartId);
                        var material = reference.materialId == null ? null : materialsById.get(reference.materialId);
                        if (mesh == null || material == null) {
                            throw new com.badlogic.gdx.utils.GdxRuntimeException("Invalid node: " + source.id);
                        }
                        NodePart part = new NodePart(mesh, material);
                        node.parts.add(part);
                    }
                }
                return node;
            }
        };
        // glTF permits one source image in both a color and a data role. Each role needs its own GPU storage.
        for (var source : data.materials) {
            if (source.textures == null) { continue; }
            var material = model.getMaterial(source.id);
            for (var texture : source.textures) {
                long type = switch (texture.usage) {
                    case ModelTexture.USAGE_DIFFUSE -> TextureAttribute.Diffuse;
                    case ModelTexture.USAGE_EMISSIVE -> TextureAttribute.Emissive;
                    case ModelTexture.USAGE_SPECULAR -> TextureAttribute.Specular;
                    case ModelTexture.USAGE_NORMAL -> TextureAttribute.Normal;
                    case ModelTexture.USAGE_AMBIENT -> TextureAttribute.Ambient;
                    case ModelTexture.USAGE_BUMP -> TextureAttribute.Bump;
                    case ModelTexture.USAGE_REFLECTION -> TextureAttribute.Reflection;
                    default -> 0;
                };
                var attribute = material.get(TextureAttribute.class, type);
                if (attribute != null) {
                    attribute.textureDescription.texture = load.apply(texture.fileName, usage(data, source.id, texture));
                }
            }
        }
        if (data instanceof RigidGlb.Data glb) {
            model.materials.forEach(material -> material.set(new GpuLinearColors()));
            model.materials.forEach(material -> {
                if (glb.buildingPaint.contains(material.id)) {
                    material.set(new GpuBuildingPaint(com.badlogic.gdx.graphics.Color.WHITE));
                }
                switch (glb.emissions.getOrDefault(material.id, RigidGlb.Emission.ALWAYS)) {
                    case OFF -> material.set(new GpuModelLight(0, 0, 1));
                    case NIGHT -> material.set(new GpuModelLight(1, 0, 1, true));
                    // About 40 flashes a minute, the lens dark between them.
                    case BLINK -> material.set(new GpuModelLight(1, 1.5f, .3f));
                    case ALWAYS -> { }
                }
            });
            glb.surfaces.forEach((id, surface) -> {
                var material = model.getMaterial(id);
                var relief = surface.relief();
                material.set(new GpuModelMaterial(surface.roughness(), surface.metallic(), surface.scatter(),
                      surface.map() == null ? null : load.apply(surface.map(), GpuMaterialMaps.METALLIC_ROUGHNESS_USAGE),
                      surface.tint(), surface.glow(), surface.board(), relief == null ? new float[4]
                            : new float[] { relief.depthU(), relief.depthV(), relief.minimumLayers(), relief.maximumLayers() },
                      glb.paintMasks.contains(id), glb.boardUVs.getOrDefault(id, 0f)));
                // The heightmap is the material's bump texture (GpuModelMaterial).
                if (relief != null) {
                    material.set(TextureAttribute.createBump(load.apply(relief.map(), GpuMaterialMaps.HEIGHT_USAGE)));
                }
            });
            glb.alphaTests.forEach((id, cutoff) -> model.getMaterial(id).set(
                  new BlendingAttribute(false, GL20.GL_ONE, GL20.GL_ZERO, 1),
                  new FloatAttribute(FloatAttribute.AlphaTest, cutoff)));
            glb.fades.forEach(id -> {
                var material = model.getMaterial(id);
                var surface = material.get(GpuModelMaterial.class, GpuModelMaterial.TYPE);
                if (surface != null) { material.set(surface.fading()); }
            });
            // Godot's alpha blending: the colour map's alpha is the opacity; nothing behind is hidden by depth. Its
            // premultiplied mode fades only the diffuse share (model.frag), so glass keeps its whole reflection.
            glb.blends.forEach((id, mode) -> {
                var material = model.getMaterial(id);
                boolean premultiplied = mode == 4;
                material.set(new BlendingAttribute(premultiplied ? GL20.GL_ONE : GL20.GL_SRC_ALPHA,
                            GL20.GL_ONE_MINUS_SRC_ALPHA, 1),
                      new com.badlogic.gdx.graphics.g3d.attributes.DepthTestAttribute(GL20.GL_LEQUAL, false));
                var surface = material.get(GpuModelMaterial.class, GpuModelMaterial.TYPE);
                if (premultiplied && surface != null) { material.set(surface.premultiplied()); }
            });
        }
        var owned = model.getManagedDisposables().iterator();
        while (owned.hasNext()) {
            if (owned.next() instanceof Texture) { owned.remove(); }
        }
        return model;
    }

    /**
     * {@code read}'s compressed texture ({@code started}: its preparation on the pool, else null), or today's where its
     * image stays as it is (GpuTextureCompression#prepare).
     */
    private static Texture compressed(Role read, CompletableFuture<GpuTextureCompression.Prepared> started) {
        var kind = read.compressed();
        var prepared = started != null ? GpuAssets.joined(started)
              : GpuTextureCompression.prepareModel(read.source(), kind, read.pixels());
        if (prepared.levels() != null) {
            return GpuTextureCompression.texture(prepared.levels(),
                  () -> GpuTextureCompression.levels(read.source(), kind, read.pixels()), read.color());
        }
        // The first upload takes the decoded image; a context restore decodes it again.
        Pixmap[] first = { prepared.image() };
        Supplier<Pixmap> pixels = () -> {
            Pixmap image = first[0];
            first[0] = null;
            return image != null ? image : read.pixels().get();
        };
        return read.color() ? GpuColorTexture.cutout(() -> read.levels(pixels.get())) : GpuColorTexture.create(pixels, true, false);
    }

    /** Resolve the image for this material role without a GL context. */
    private static Role role(RigidGlb.Image image, String key, int usage, File textures) {
        boolean color = color(usage);
        var map = image.encoded() == null ? GpuMaterialMaps.modelMap(new File(image.file()), textureUsage(usage), textures) : null;
        Supplier<Pixmap> pixels = map != null ? map.pixels()
              : image.encoded() == null ? () -> GpuColorTexture.decode(new FileHandle(image.file()))
              : () -> GpuColorTexture.decode(image.encoded());
        String source = image.encoded() != null ? null
              : (map == null ? "file:" : map.layout() + ":") + new File(image.file()).getAbsolutePath();
        String prefix = switch (usage) {
            case CANOPY -> "canopy:";
            case CONIFER -> "conifer:";
            case FROND -> "frond:";
            case PAINT -> "paint:";
            default -> color ? "color:" : "data:";
        };
        return new Role(prefix + key + (map == null ? "" : map.suffix()), color, pixels, image, usage, source);
    }

    private static boolean color(int usage) {
        return textureUsage(usage) == ModelTexture.USAGE_DIFFUSE || usage == ModelTexture.USAGE_EMISSIVE
              || usage == ModelTexture.USAGE_SPECULAR || usage == ModelTexture.USAGE_REFLECTION;
    }

    private static Texture.TextureFilter filter(int value) {
        for (var filter : Texture.TextureFilter.values()) {
            if (filter.getGLEnum() == value) { return filter; }
        }
        throw new IllegalArgumentException("Unknown texture filter: " + value);
    }

    private static Texture.TextureWrap wrap(int value) {
        for (var wrap : Texture.TextureWrap.values()) {
            if (wrap.getGLEnum() == value) { return wrap; }
        }
        throw new IllegalArgumentException("Unknown texture wrap: " + value);
    }

}
