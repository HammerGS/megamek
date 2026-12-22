/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.stream.Stream;

import megamek.common.Configuration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Board materials in Material Maker's Godot 4 Standard export: reading, cataloguing and packing, without a graphics device. */
class GpuBoardMaterialsTest {
    @TempDir Path directory;
    private File previousData;
    private Path textures;

    @BeforeEach
    void configureAssets() throws Exception {
        previousData = Configuration.dataDir();
        Configuration.setDataDir(directory.toFile());
        textures = Files.createDirectories(directory.resolve("models/board/textures"));
        BoardMaterialFiles.sculpt(textures, "test", image(4, 4, 1), image(4, 4, 2), 7.5f);
    }

    @AfterEach
    void restoreAssets() { Configuration.setDataDir(previousData); }

    /** Check the authored maps used by each family, including the material exposed below level zero. */
    @Test
    void groundMaterialsSupplyTheirSurfaceAndReliefMaps() throws Exception {
        File shipped = new File(previousData, "models/board/textures");
        var roles = new HashSet<String>();
        for (var family : BoardScene.Surface.FAMILIES) {
            roles.addAll(family.layers);
            if (family.floorMaterial != null) { roles.add(family.floorMaterial); }
        }
        assertTrue(roles.size() > 20, "The ground's roles were found: " + roles);
        for (String role : roles) {
            var material = GodotMaterial.read(new File(shipped, "terrain/surfaces/" + role + ".tres"), shipped);
            assertNotNull(material.albedo(), role);
            assertNotNull(material.normal(), role);
            assertNotNull(material.roughnessMap(), role);
            assertNotNull(material.heightmap(), role);
        }
    }

    @Test
    void readsMaterialMakerAndGodotEditorResources() throws Exception {
        var material = GodotMaterial.read(textures.resolve("terrain/surfaces/test.tres").toFile(), textures.toFile());
        assertEquals("test", material.name());
        assertEquals(textures.resolve("terrain/surfaces/test_albedo.png").toFile(), material.albedo());
        assertEquals(textures.resolve("terrain/surfaces/test_orm.png").toFile(), material.roughnessMap());
        assertEquals(material.roughnessMap(), material.occlusion());
        assertEquals(GodotMaterial.GREEN, material.roughnessChannel());
        assertEquals(GodotMaterial.RED, material.occlusionChannel());
        assertNull(material.emission(), "Disabled features have no map");

        Path folder = Files.createDirectories(textures.resolve("vegetation"));
        Files.writeString(folder.resolve("editor.tres"), """
              [gd_resource type="StandardMaterial3D" load_steps=3 format=3 uid="uid://b4x"]

              [ext_resource type="Texture2D" uid="uid://c1" path="res://vegetation/editor_albedo.png" id="1_ab"]
              [ext_resource type="Texture2D" path="editor_height.png" id="2_cd"]

              [sub_resource type="Gradient" id="Gradient_1"]
              offsets = PackedFloat32Array(0, 1)

              [resource]
              ; Godot writes only non-default properties.
              albedo_color = Color(0.5, 0.25, 1, 1)
              albedo_texture = ExtResource("1_ab")
              roughness = 0.4
              heightmap_enabled = true
              heightmap_flip_texture = true
              depth_texture = ExtResource("2_cd")
              emission_energy_multiplier = 3.5
              metadata/tags = [
              "a", "b"
              ]
              """);
        var editor = GodotMaterial.read(folder.resolve("editor.tres").toFile(), textures.toFile());
        assertEquals(folder.resolve("editor_albedo.png").toFile().getCanonicalFile(), editor.albedo().getCanonicalFile());
        assertEquals(folder.resolve("editor_height.png").toFile(), editor.heightmap(), "Material Maker's tessellated alias");
        assertTrue(editor.heightmapFlipped());
        assertArrayEquals(new float[] { .5f, .25f, 1, 1 }, editor.albedoColor());
        assertEquals(.4f, editor.roughness());
        assertEquals(3.5f, editor.emissionEnergy());
        assertEquals(5, editor.heightmapScale(), "Godot's default");
        assertNull(editor.normal());
    }

    /** As Godot reads them: parameters the resource omits take the shader's defaults; undeclared ones do not exist. */
    @Test
    void readsShaderMaterialsAsGodotDoes() throws Exception {
        Path folder = Files.createDirectories(textures.resolve("terrain/ice"));
        Files.writeString(folder.resolve("ice-sheet.gdshader"), """
              // Comments, groups, global and instance uniforms are not material parameters.
              shader_type spatial;
              /* uniform float commented = 1.0; */
              global uniform float board_wind;
              instance uniform float variation = 0.5;
              group_uniforms surface;
              uniform vec4 albedo : source_color = vec4(0.5);
              uniform sampler2D texture_albedo : source_color, filter_linear_mipmap, repeat_enable;
              uniform sampler2D texture_orm : hint_roughness_g;
              uniform float roughness : hint_range(0.0, 1.0) = 0.25; // A default the resource omits.
              uniform highp float metallic;
              uniform float heightmap_scale = 12.5;
              uniform sampler2D texture_cracks : hint_default_black;
              void fragment() { ALBEDO = albedo.rgb; }
              """);
        // As Godot saves it: res:// paths, generated ids, values in any order.
        Files.writeString(folder.resolve("ice-sheet.tres"), """
              [gd_resource type="ShaderMaterial" load_steps=4 format=3 uid="uid://ice"]

              [ext_resource type="Shader" path="res://terrain/ice/ice-sheet.gdshader" id="1_enbsj"]
              [ext_resource type="Texture2D" path="res://terrain/ice/ice-sheet_cracks.png" id="2_d0eaq"]
              [ext_resource type="Texture2D" path="ice-sheet_albedo.png" id="3_hfjrh"]
              [ext_resource type="Texture2D" path="ice-sheet_orm.png" id="4_5ap6k"]

              [resource]
              render_priority = 0
              shader = ExtResource("1_enbsj")
              shader_parameter/normal_scale = 3.0
              shader_parameter/texture_cracks = ExtResource("2_d0eaq")
              shader_parameter/texture_albedo = ExtResource("3_hfjrh")
              shader_parameter/texture_orm = ExtResource("4_5ap6k")
              shader_parameter/heightmap_scale = 0.509804
              """);
        var ice = GpuMaterialMaps.read(folder.resolve("ice-sheet.tres").toFile(), textures.toFile());
        assertEquals(GodotMaterial.Kind.SHADER, ice.kind);
        assertEquals(folder.resolve("ice-sheet_albedo.png").toFile(), ice.albedo());
        File orm = folder.resolve("ice-sheet_orm.png").toFile();
        assertEquals(orm, ice.occlusion());
        assertEquals(orm, ice.roughnessMap());
        assertEquals(orm, ice.metallicMap());
        assertEquals(GodotMaterial.RED, ice.occlusionChannel());
        assertEquals(GodotMaterial.GREEN, ice.roughnessChannel());
        assertEquals(GodotMaterial.BLUE, ice.metallicChannel());
        assertEquals(.25f, ice.roughness(), "The shader's default, which Godot does not save");
        assertEquals(0, ice.metallic(), "Declared without a default: Godot's zero");
        assertEquals(1, ice.normalScale(), "An undeclared parameter has no effect, whatever the resource says");
        assertEquals(.509804f, ice.heightmapScale());
        assertArrayEquals(new float[] { .5f, .5f, .5f, .5f }, ice.albedoColor());
        assertEquals(folder.resolve("ice-sheet_cracks.png").toFile().getCanonicalFile(), ice.extra("cracks").getCanonicalFile());
        assertNull(ice.normal());
        assertNull(ice.emission());
        assertFalse(ice.heightmapFlipped());
        assertFalse(ice.declares("variation"));
        assertFalse(ice.declares("board_wind"));
        assertFalse(ice.declares("commented"));
        var error = assertThrows(IllegalArgumentException.class, () -> ice.extra("coverage"));
        assertTrue(error.getMessage().contains("shader_parameter/texture_coverage"), error.getMessage());

        Path shader = folder.resolve("ice-sheet.gdshader");
        var modified = Files.getLastModifiedTime(shader);
        Files.writeString(shader, Files.readString(shader).replace("0.25", "0.75"));
        Files.setLastModifiedTime(shader, modified);
        assertEquals(.75f, GpuMaterialMaps.read(ice.file, textures.toFile()).roughness(),
              "An edited shader changes the default even when its timestamp and length are unchanged");

        // An editor export replaces the ShaderMaterial with Material Maker's StandardMaterial3D: refuse it.
        Files.writeString(folder.resolve("ice-sheet.tres"), """
              [gd_resource type="StandardMaterial3D" format=2]
              [ext_resource path="ice-sheet_albedo.png" type="Texture" id=1]
              [resource]
              albedo_texture = ExtResource( 1 )
              """);
        error = assertThrows(IllegalArgumentException.class,
              () -> GodotMaterial.read(folder.resolve("ice-sheet.tres").toFile(), textures.toFile()));
        assertTrue(error.getMessage().contains("Godot 4 ShaderMaterial target"), error.getMessage());
    }

    @Test
    void rejectsResourcesTheBoardCannotRender() throws Exception {
        Path folder = Files.createDirectories(textures.resolve("scenery"));
        rejected(folder, "[gd_resource type=\"ORMMaterial3D\" format=3]\n[resource]\n", "StandardMaterial3D");
        rejected(folder, "[gd_resource type=\"StandardMaterial3D\" format=3]\n[resource]\nalbedo_texture = ExtResource(\"9\")\n",
              "Unknown ext_resource");
        rejected(folder, "[gd_resource type=\"StandardMaterial3D\" format=3]\n[resource]\nalbedo_texture = SubResource(\"1\")\n",
              "ext_resource image");
        rejected(folder, "[gd_resource type=\"StandardMaterial3D\" format=3]\n[ext_resource path=\"../../../escape.png\" "
              + "type=\"Texture\" id=1]\n[resource]\n", "textures folder");
        rejected(folder, "[gd_resource type=\"StandardMaterial3D\" format=3]\n[resource]\nroughness = rough\n", "finite");
        rejected(folder, "[gd_resource type=\"StandardMaterial3D\" format=3]\n[resource]\n", "albedo_texture");
        rejected(folder, "[gd_resource type=\"ShaderMaterial\" format=3]\n[resource]\n", "needs its shader");
        rejected(folder, "[gd_resource type=\"ShaderMaterial\" format=3]\n[ext_resource type=\"Shader\" path=\"absent.gdshader\" "
              + "id=\"1\"]\n[resource]\nshader = ExtResource(\"1\")\n", "Missing required board material shader");
    }

    private void rejected(Path folder, String text, String reason) throws Exception {
        Files.writeString(folder.resolve("bad.tres"), text);
        var error = assertThrows(IllegalArgumentException.class, () -> {
            var material = GodotMaterial.read(folder.resolve("bad.tres").toFile(), textures.toFile());
            material.roughness();
            material.albedo();
        });
        assertTrue(error.getMessage().contains(reason), error.getMessage());
    }

    @Test
    void looseMaterialsCoverMoreGroundWhenTheirTextureIsWider() throws Exception {
        var assets = new GpuAssets();
        assertEquals(7.5f, assets.sculptTile("test"));
        assertEquals(1, assets.coverage("terrain/surfaces/test"));
        // The artist exports twice the width at the same texel density: the repeat doubles, the catalogue is unchanged.
        String catalog = Files.readString(textures.resolve("materials.json"));
        BoardMaterialFiles.sculpt(textures, "test", image(8, 8, 3), image(8, 8, 4), 99);
        Files.writeString(textures.resolve("materials.json"), catalog);
        assertEquals(7.5f, assets.sculptTile("test"), "The live owner keeps its snapshot until asset reload");
        var reloaded = new GpuAssets();
        assertEquals(15, reloaded.sculptTile("test"));
        assertEquals(2, reloaded.coverage("terrain/surfaces/test"));

        BoardMaterialFiles.sculpt(textures, "test", image(8, 4, 3), image(8, 4, 4), 7.5f);
        var error = assertThrows(IllegalArgumentException.class, () -> new GpuAssets().sculptTile("test"));
        assertTrue(error.getMessage().contains("square"), error.getMessage());
        BoardMaterialFiles.constrained(textures, "terrain/surfaces/test");
        error = assertThrows(IllegalArgumentException.class, () -> new GpuAssets().sculptTile("test"));
        assertTrue(error.getMessage().contains("not a loose material"), error.getMessage());
    }

    @Test
    void roadsCoverTheirCataloguedMetres() throws Exception {
        BoardMaterialFiles.plain(textures, "roads/test", image(8, 8, 1));
        // Without metres, a road texture at its catalogued width spans the road repeat (6 m).
        BoardMaterialFiles.loose(textures, "roads/test", 8, Float.NaN);
        assertEquals(1, new GpuAssets().roadCoverage("roads/test"));
        // Twelve metres at its width: two road repeats. Catalogued at half its width, it covers twice that.
        BoardMaterialFiles.loose(textures, "roads/test", 8, 12);
        assertEquals(2, new GpuAssets().roadCoverage("roads/test"));
        BoardMaterialFiles.loose(textures, "roads/test", 4, 12);
        assertEquals(4, new GpuAssets().roadCoverage("roads/test"));
    }

    @Test
    void incompleteMaterialsReportTheMissingFileBeforeAnyUpload() throws Exception {
        missing("absent.tres", () -> new GpuAssets().sculptTile("absent"));
        for (String file : List.of("test_normal.png", "test_heightmap.png", "test.tres")) {
            BoardMaterialFiles.sculpt(textures, "test", image(4, 4, 1), image(4, 4, 2), 7.5f);
            Files.delete(textures.resolve("terrain/surfaces/" + file));
            missing(file, () -> {
                var material = new GpuAssets().definition("terrain/surfaces/test");
                GpuMaterialMaps.packPixels(material, GpuMaterialMaps.Layout.COLOR_HEIGHT);
                GpuMaterialMaps.packPixels(material, GpuMaterialMaps.Layout.NORMAL_OCCLUSION);
            });
        }
        BoardMaterialFiles.sculpt(textures, "test", image(4, 4, 1), image(4, 4, 2), 7.5f);
        Files.delete(textures.resolve("materials.json"));
        missing("materials.json", () -> new GpuAssets().sculptTile("test"));
    }

    private static void missing(String name, org.junit.jupiter.api.function.Executable load) {
        var error = assertThrows(RuntimeException.class, load);
        assertTrue(error.getMessage().contains("Missing required"), error.getMessage());
        assertTrue(error.getMessage().contains(name), error.getMessage());
    }

    @Test
    void packingReproducesTheRenderersLayoutsExactly() throws Exception {
        var color = image(16, 16, 5);
        var normal = image(16, 16, 6);
        BoardMaterialFiles.sculpt(textures, "test", color, normal, 7.5f);
        var sculpt = new GpuAssets().definition("terrain/surfaces/test");
        assertPixels(color, GpuMaterialMaps.packPixels(sculpt, GpuMaterialMaps.Layout.COLOR_HEIGHT), "colour and height");
        assertPixels(normal, GpuMaterialMaps.packPixels(sculpt, GpuMaterialMaps.Layout.NORMAL_OCCLUSION), "normal and occlusion");

        var surface = image(16, 16, 7);
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) { surface.setRGB(x, y, surface.getRGB(x, y) & 0xffffff | 36 << 24); }
        }
        var opaque = BoardMaterialFiles.channels(image(16, 16, 8), 0, 1, 2, -1);
        var opaqueNormal = BoardMaterialFiles.channels(image(16, 16, 9), 0, 1, 2, -1);
        BoardMaterialFiles.relief(textures, "roads/gravel", opaque, opaqueNormal, surface);
        var gravel = new GpuAssets().definition("roads/gravel");
        assertPixels(opaque, GpuMaterialMaps.packPixels(gravel, GpuMaterialMaps.Layout.COLOR), "colour");
        assertPixels(opaqueNormal, GpuMaterialMaps.packPixels(gravel, GpuMaterialMaps.Layout.NORMAL), "normal");
        assertPixels(surface, GpuMaterialMaps.packPixels(gravel, GpuMaterialMaps.Layout.RELIEF), "relief surface");

        var heat = image(16, 16, 10);
        BoardMaterialFiles.relief(textures, "terrain/lava/lava-flow", opaque, opaqueNormal, surface);
        BoardMaterialFiles.heat(textures, "terrain/lava/lava-flow", heat, 5);
        assertPixels(heat, GpuMaterialMaps.packPixels(new GpuAssets().definition("terrain/lava/lava-flow"),
              GpuMaterialMaps.Layout.MOLTEN_HEAT), "molten heat");

        // Mud keeps roughness in its normal's blue channel; the file's normal is complete.
        BoardMaterialFiles.sculpt(textures, "biome-mud", color, normal, 64);
        Path mud = textures.resolve("terrain/surfaces");
        BoardMaterialFiles.write(mud, "biome-mud_orm.png", BoardMaterialFiles.channels(normal, 3, 2, -2, -3));
        assertPixels(normal, GpuMaterialMaps.packPixels(new GpuAssets().definition("terrain/surfaces/biome-mud"),
              GpuMaterialMaps.Layout.NORMAL_ROUGHNESS), "mud's packed roughness");
    }

    @Test
    void fileAndEmbeddedTexturesKeepStraightAlphaAndTopRowFirst() throws Exception {
        var image = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0, 0, 0x00112233);
        image.setRGB(1, 0, 0x7f101112);
        image.setRGB(0, 1, 0xff345678);
        image.setRGB(1, 1, 0x01020304);
        BoardMaterialFiles.write(textures, "rgba.png", image);
        Path path = textures.resolve("rgba.png");
        byte[] expected = { 17, 34, 51, 0, 16, 17, 18, 127, 52, 86, 120, -1, 2, 3, 4, 1 };
        assertArrayEquals(expected, MaterialPixels.read(path.toFile(), 0).bytes());
        assertArrayEquals(expected, MaterialPixels.decode(Files.readAllBytes(path), 4).bytes());
    }

    @Test
    void singleChannelFilesAreOpaqueLuminanceWhenPacked() throws Exception {
        var gray = new BufferedImage(3, 1, BufferedImage.TYPE_BYTE_GRAY);
        gray.getRaster().setSamples(0, 0, 3, 1, 0, new int[] { 0, 91, 255 });
        BoardMaterialFiles.plain(textures, "sample/gray", gray);
        File file = textures.resolve("sample/gray_albedo.png").toFile();
        assertEquals(1, MaterialPixels.read(file, 0).channels());
        assertArrayEquals(new byte[] { 0, 0, 0, -1, 91, 91, 91, -1, -1, -1, -1, -1 },
              MaterialPixels.read(file, 4).bytes());
        var source = MaterialPixels.read(file, 0);
        for (int i = 0; i < 3; i++) {
            assertEquals(source.bytes()[i] & 255, source.value(i, GodotMaterial.GRAYSCALE));
            assertEquals(255, source.value(i, GodotMaterial.ALPHA));
        }
        var color = GpuMaterialMaps.packPixels(GpuMaterialMaps.board("sample/gray"), GpuMaterialMaps.Layout.COLOR);
        assertArrayEquals(MaterialPixels.read(file, 4).bytes(), color.bytes());
    }

    @Test
    void godotFactorsApplyWhilePacking() throws Exception {
        Path folder = textures.resolve("terrain/surfaces");
        var flat = new BufferedImage(2, 1, BufferedImage.TYPE_INT_ARGB);
        flat.setRGB(0, 0, 0xff808080);
        flat.setRGB(1, 0, 0xffc8a0ff);
        BoardMaterialFiles.sculpt(textures, "test", image(2, 1, 1), flat, 1);
        String tres = Files.readString(folder.resolve("test.tres"));
        Files.writeString(folder.resolve("test.tres"), tres.replace("roughness = 1.0", "roughness = 0.5")
              .replace("normal_scale = 1.0", "normal_scale = 0.0")
              .replace("albedo_color = Color(1.0, 1.0, 1.0, 1.0)", "albedo_color = Color(1.0, 1.0, 1.0, 0.5)"));
        var material = new GpuAssets().definition("terrain/surfaces/test");
        var normal = GpuMaterialMaps.packPixels(material, GpuMaterialMaps.Layout.NORMAL);
        var surface = GpuMaterialMaps.packPixels(material, GpuMaterialMaps.Layout.METALLIC_ROUGHNESS);
        var color = GpuMaterialMaps.packPixels(material, GpuMaterialMaps.Layout.COLOR);
        assertEquals(0x8080ffff, java.nio.ByteBuffer.wrap(normal.bytes()).getInt(4), "A zero normal scale flattens the map");
        assertEquals(128, surface.value(0, 1), "Roughness is the factor times the map");
        assertEquals(128, color.value(0, 3), "Albedo alpha takes the albedo colour's alpha");
        // Above 1, Godot's normalize(mix(N, mapped, scale)) steepens the texel without flattening it onto the surface.
        Files.writeString(folder.resolve("test.tres"), tres.replace("normal_scale = 1.0", "normal_scale = 2.0"));
        var steep = GpuMaterialMaps.packPixels(new GpuAssets().definition("terrain/surfaces/test"),
              GpuMaterialMaps.Layout.NORMAL);
        float x = steep.value(1, 0) / 255f * 2 - 1, y = steep.value(1, 1) / 255f * 2 - 1;
        float z = steep.value(1, 2) / 255f * 2 - 1;
        // The fixture's texel in the board's convention (+V down the image), as the packer writes it.
        float mx = 200 / 255f * 2 - 1, my = 160 / 255f * 2 - 1;
        float mz = (float) Math.sqrt(1 - mx * mx - my * my);
        float[] godot = { 2 * mx, 2 * my, 1 + 2 * (mz - 1) };
        float length = (float) Math.sqrt(godot[0] * godot[0] + godot[1] * godot[1] + godot[2] * godot[2]);
        assertArrayEquals(new float[] { godot[0] / length, godot[1] / length, godot[2] / length },
              new float[] { x, y, z }, .01f, "normal_scale 2 takes Godot's mix of the flat and mapped normals");
        assertTrue(z > .3f, "A steepened texel keeps its height");
    }

    @Test
    void plantCardsRotateBeforeSelectingTheSprigAndKeepEachMeshCutoff() throws Exception {
        var leaf = material(textures.resolve("terrain/surfaces"), new int[2], new int[2],
              "uv1_offset=Vector3(0.05, 0.15, 0)", "uv1_scale=Vector3(0.8, 0.6, 1)",
              "metadata/mmQuarterTurns=3", "metadata/mmMeshCutoffs=Vector3(0.48, 0.55, 0.45)");
        var card = leaf.card();
        float[] uv = { 1, .25f, .5f, 2, 0, 1 };
        card.apply(uv, 1, uv.length, 3);
        assertArrayEquals(new float[] { 1, .45f, .6f, 2, .85f, .75f }, uv, .0001f);
        assertEquals(.48f, card.cutoff(0, .5f));
        assertEquals(.55f, card.cutoff(1, .5f));
        assertEquals(.45f, card.cutoff(2, .5f));
        assertEquals(.5f, card.cutoff(TreeLod.IMPOSTOR, .5f));
    }

    @Test
    void dryDustRetainsMappedVariationAndLeavesMetalAlone() throws Exception {
        var ground = material(textures.resolve("terrain/surfaces"), new int[] { 40, 200 }, new int[] { 12, 52 },
              "roughness=0.5", "metallic=1", "metallic_texture=ExtResource( 2 )",
              "metallic_texture_channel=2", "metadata/mmDryness=0.5");
        var surface = GpuMaterialMaps.packPixels(ground, GpuMaterialMaps.Layout.METALLIC_ROUGHNESS);
        assertEquals(138, surface.value(0, GodotMaterial.GREEN));
        assertEquals(178, surface.value(1, GodotMaterial.GREEN));
        assertEquals(12, surface.value(0, GodotMaterial.BLUE));
        assertArrayEquals(new float[] { 157.5f / 255, 32f / 255, 0 }, GpuMaterialMaps.meanSurface(ground), 1e-6f);
    }

    @Test
    void authoredRoughnessFollowsGodotsFactorAndMap() throws Exception {
        Path folder = textures.resolve("terrain/surfaces");
        // As in Godot, a white channel at factor 1 is fully rough; nothing falls back to an estimate.
        var rough = finish(folder, new int[] { 255, 255 }, new int[] { 0, 0 });
        assertArrayEquals(new float[] { 1, 0, 0 }, rough);
        assertEquals(.92f, finish(folder, new int[] { 255, 255 }, new int[] { 0, 0 }, "roughness=0.92")[0],
              1e-6, "A factor over a white map is a scalar");
        assertEquals(128 / 255f, finish(folder, new int[] { 128, 128 }, new int[] { 0, 0 })[0], 1e-6,
              "A uniform map is a scalar");
        var map = finish(folder, new int[] { 40, 200 }, new int[] { 0, 0 });
        assertEquals(120 / 255f, map[0], 1e-6, "A map carries its mean");
        assertArrayEquals(new byte[] { 0, 40, 0, -1, 0, (byte) 200, 0, -1 },
              GpuMaterialMaps.packPixels(material(folder, new int[] { 40, 200 }, new int[] { 0, 0 }),
                    GpuMaterialMaps.Layout.METALLIC_ROUGHNESS).bytes());
        var scaled = finish(folder, new int[] { 40, 200 }, new int[] { 0, 0 }, "roughness=0.5");
        assertEquals(60 / 255f, scaled[0], 1e-6);
    }

    @Test
    void authoredMetallicAndScatteringFollowGodotsFactorsAndMaps() throws Exception {
        Path folder = textures.resolve("terrain/surfaces");
        int[] uniform = { 255, 255 }, metal = { 0, 200 };
        assertEquals(.6f, finish(folder, uniform, metal, "metallic=0.6")[1], 1e-6,
              "Without a map Godot multiplies white: the factor alone");
        var mapped = finish(folder, uniform, metal, "metallic=0.5", "metallic_texture=ExtResource( 2 )",
              "metallic_texture_channel=2");
        assertEquals(50 / 255f, mapped[1], 1e-6);
        var dielectric = finish(folder, uniform, metal, "metallic_texture=ExtResource( 2 )", "metallic_texture_channel=2");
        assertEquals(0, dielectric[1]);
        var scattering = finish(folder, uniform, new int[] { 0, 0 }, "subsurf_scatter_enabled=true",
              "subsurf_scatter_strength=0.5", "subsurf_scatter_texture=ExtResource( 2 )");
        // The scattering map's red channel is the ORM's occlusion here: 255 everywhere, so only the strength remains.
        assertEquals(.5f, scattering[2], 1e-6);
        assertEquals(0, finish(folder, uniform, new int[] { 0, 0 }, "subsurf_scatter_strength=0.5")[2],
              "Scattering is off unless it is enabled");
    }

    @Test
    void authoredEmissionFollowsGodotsOperators() throws Exception {
        Path folder = textures.resolve("terrain/surfaces");
        int[] uniform = { 255, 255 };
        var glowing = new BufferedImage(2, 1, BufferedImage.TYPE_INT_RGB);
        glowing.setRGB(0, 0, 0xff8000);
        glowing.setRGB(1, 0, 0x000000);
        BoardMaterialFiles.write(folder, "test_emission.png", glowing);
        String[] enabled = { "emission_enabled=true", "emission=Color(1, 0.5, 0, 1)", "emission_energy_multiplier=2.0",
              "emission_texture=ExtResource( 5 )" };
        float half = GpuColor.linear(.5f);
        var added = emission(folder, uniform, uniform, enabled);
        assertArrayEquals(new float[] { 2, 2 * half, 0 }, added.glow(), 1e-6f, "Add: the colour times the energy glows");
        assertArrayEquals(new float[] { 2, 2, 2 }, added.tint(), "Add: the map times the energy adds to it");
        assertEquals(folder.resolve("test_emission.png").toFile(), added.map());
        var multiplied = emission(folder, uniform, uniform, append(enabled, "emission_operator=1"));
        assertArrayEquals(new float[] { 0, 0, 0 }, multiplied.glow(), "Multiply: nothing glows without the map");
        assertArrayEquals(new float[] { 2, 2 * half, 0 }, multiplied.tint(), 1e-6f, "Multiply: the colour tints the map");
        assertArrayEquals(new float[3], emission(folder, uniform, uniform, enabled[1], enabled[2], enabled[3]).glow(),
              "Emission is off unless it is enabled");
        assertNull(emission(folder, uniform, uniform, enabled[1], enabled[2], enabled[3]).map());
        glowing.setRGB(1, 0, 0xff8000);
        BoardMaterialFiles.write(folder, "test_emission.png", glowing);
        var flat = emission(folder, uniform, uniform, enabled);
        assertNull(flat.map(), "A uniform map is a constant glow");
        assertArrayEquals(new float[] { 4, 2 * half + 2 * GpuColor.linear(128 / 255f), 0 }, flat.glow(), 1e-5f);
    }


    @Test
    void mipsAverageLevelZeroAndWidenRoughnessByTheNormalsSpread() {
        // Opposed 45 degree normals average to (0, 0, .7071): their spread is (1 - .5) / (2 .7071 (3 - .5)) = .1414 of
        // alpha^2. The roughness texels 0 and 1 average to alpha^2 .5. Metallic, scattering and occlusion keep plain means.
        int tilt = (int) Math.round(.70710678 * 127.5 + 127.5), against = 255 - tilt;
        var normal = rgba(tilt, 128, tilt, 40, against, 128, tilt, 200, tilt, 128, tilt, 40, against, 128, tilt, 200);
        var finish = rgba(0, 10, 0, 255, 255, 30, 0, 255, 0, 10, 0, 255, 255, 30, 0, 255);
        var level = GpuAssets.mipmaps(List.of(normal, finish), 2, 2, new int[] { -1, 0 }, 0);
        assertEquals(1, level.get(0).size(), "A 2x2 layer has one level below 0");
        assertTexel(level.get(0).get(0), 128, 128, (int) Math.round(.70710678 * 127.5 + 127.5), 120,
              "The normal keeps the unnormalised mean of its unit normals");
        double alpha2 = Math.min(1, .5 + GpuAssets.spreadAlpha2(.70710678f));
        assertTexel(level.get(1).get(0), (int) Math.round(Math.pow(alpha2, .25) * 255), 20, 0, 255,
              "Roughness is the mean alpha^2 plus the normals' spread");
        assertEquals(.1414, GpuAssets.spreadAlpha2(.70710678f), .0001);
        // An odd side shares its middle texel: 5 texels average to their mean, not to the first four's.
        var odd = GpuAssets.mipmaps(List.of(rgba(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 255, 255, 255, 255)), 5, 1,
              new int[] { -1 }, 0).get(0);
        assertEquals(2, odd.size(), "5x1 has 2x1 and 1x1 below it");
        assertTexel(odd.get(1), 51, 51, 51, 51, "The last level is the mean of all five texels");
        // Up to the close view's level the mips shade as the close view does: the mean direction, the plain mean roughness.
        var close = GpuAssets.mipmaps(List.of(normal, finish), 2, 2, new int[] { -1, 0 }, 1);
        assertTexel(close.get(0).get(0), 128, 128, 255, 120, "At the close level the normal is renormalised");
        assertTexel(close.get(1).get(0), 128, 20, 0, 255, "At the close level roughness is its plain mean");
        // The same normals as X and Y alone (roughness 0 in B) keep their direction renormalised: straight up.
        var packed = GpuAssets.mipmaps(List.of(rgba(tilt, 128, 0, 40, against, 128, 0, 200, tilt, 128, 0, 40,
              against, 128, 0, 200)), 2, 2, new int[] { 2 }, 0);
        assertTexel(packed.get(0).get(0), 128, 128, (int) Math.round(Math.pow(GpuAssets.spreadAlpha2(.70710678f), .25) * 255),
              120, "A packed normal keeps its mean direction and widens its own roughness");
        // Every level averages level 0's unit normals, not the renormalised level above it.
        var random = new Random(7);
        int[] texels = new int[16 * 4];
        double[] sum = new double[3];
        for (int texel = 0; texel < 16; texel++) {
            double x = random.nextGaussian() * .5, y = random.nextGaussian() * .5, z = 1, length = Math.sqrt(x * x + y * y + 1);
            double[] unit = { x / length, y / length, z / length };
            for (int axis = 0; axis < 3; axis++) {
                texels[texel * 4 + axis] = (int) Math.round(unit[axis] * 127.5 + 127.5);
                sum[axis] += texels[texel * 4 + axis] / 127.5 - 1;
            }
            texels[texel * 4 + 3] = 255;
        }
        var smooth = new int[16 * 4];
        java.util.Arrays.fill(smooth, 255);
        var deep = GpuAssets.mipmaps(List.of(rgba(texels), rgba(smooth)), 4, 4, new int[] { -1, 0 }, 0).get(0);
        assertEquals(2, deep.size());
        assertTexel(deep.get(1), (int) Math.round(sum[0] / 16 * 127.5 + 127.5), (int) Math.round(sum[1] / 16 * 127.5 + 127.5),
              (int) Math.round(sum[2] / 16 * 127.5 + 127.5), 255, "The last level averages all 16 texels of level 0");
    }

    private static java.nio.ByteBuffer rgba(int... values) {
        var buffer = java.nio.ByteBuffer.allocate(values.length);
        for (int value : values) { buffer.put((byte) value); }
        return buffer.flip();
    }

    private static void assertTexel(java.nio.ByteBuffer level, int r, int g, int b, int a, String message) {
        int[] expected = { r, g, b, a };
        for (int channel = 0; channel < 4; channel++) {
            assertEquals(expected[channel], level.get(channel) & 255, 1, message + ", channel " + channel);
        }
    }

    private float[] finish(Path folder, int[] roughness, int[] metal, String... features) throws Exception {
        return GpuMaterialMaps.meanSurface(material(folder, roughness, metal, features));
    }

    private GpuMaterialMaps.Emission emission(Path folder, int[] roughness, int[] metal, String... features)
          throws Exception {
        return GpuMaterialMaps.emission(material(folder, roughness, metal, features));
    }

    /** A 2x1 sculpt material whose ORM holds the given roughness (G) and metal (B) texels; features are tres lines. */
    private GodotMaterial material(Path folder, int[] roughness, int[] metal, String... features)
          throws Exception {
        var normal = new BufferedImage(2, 1, BufferedImage.TYPE_INT_ARGB);
        normal.setRGB(0, 0, 0xff8080ff);
        normal.setRGB(1, 0, 0xff8080ff);
        BoardMaterialFiles.sculpt(textures, "test", image(2, 1, 1), normal, 1);
        var orm = new BufferedImage(2, 1, BufferedImage.TYPE_INT_RGB);
        orm.setRGB(0, 0, 0xff0000 | roughness[0] << 8 | metal[0]);
        orm.setRGB(1, 0, 0xff0000 | roughness[1] << 8 | metal[1]);
        BoardMaterialFiles.write(folder, "test_orm.png", orm);
        var tres = new StringBuilder(Files.readString(folder.resolve("test.tres")));
        tres.insert(tres.indexOf("[resource]"), "[ext_resource path=\"test_emission.png\" type=\"Texture\" id=5]\n");
        for (String feature : features) { tres.append(feature.replaceFirst("=", " = ")).append('\n'); }
        Files.writeString(folder.resolve("test.tres"), tres);
        return new GpuAssets().definition("terrain/surfaces/test");
    }

    private static String[] append(String[] lines, String line) {
        String[] result = java.util.Arrays.copyOf(lines, lines.length + 1);
        result[lines.length] = line;
        return result;
    }

    @Test
    void lavaEmissionUsesTheEmissionMapAndEnergy() throws Exception {
        var heat = new BufferedImage(2, 1, BufferedImage.TYPE_INT_ARGB);
        heat.setRGB(0, 0, 0x00ff0000); // Emitted RGB is independent of the coverage mask.
        heat.setRGB(1, 0, 0xff008040);
        var opaque = BoardMaterialFiles.channels(image(2, 1, 1), 0, 1, 2, -1);
        BoardMaterialFiles.relief(textures, "terrain/lava/lava-flow", opaque, opaque, opaque);
        BoardMaterialFiles.heat(textures, "terrain/lava/lava-flow", heat, 2);
        var emission = new GpuAssets().lavaEmission();
        assertEquals(2, emission.scale());
        assertEquals(1, emission.red(), 1e-7);
        assertEquals(128f / 255, emission.green(), 1e-7);
        assertEquals(64f / 255, emission.blue(), 1e-7);
        Path tres = textures.resolve("terrain/lava/lava-flow.tres");
        Files.writeString(tres, Files.readString(tres).replace("shader_parameter/emission_energy = 2.0",
              "shader_parameter/emission_energy = -1.0"));
        assertThrows(IllegalArgumentException.class, () -> new GpuAssets().lavaEmission());
        Files.writeString(tres, Files.readString(tres).replace("shader_parameter/texture_emission", "; texture_emission"));
        assertThrows(IllegalArgumentException.class, () -> new GpuAssets().lavaEmission());
    }

    @Test
    void lavaTintChangesSurfaceAndLightWithoutChangingTheCoverageCurve() throws Exception {
        String name = "terrain/lava/lava-flow";
        var heat = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
        heat.setRGB(0, 0, 0x8080ff40);
        var opaque = BoardMaterialFiles.channels(heat, 0, 1, 2, -1);
        BoardMaterialFiles.relief(textures, name, opaque, opaque, opaque);
        BoardMaterialFiles.heat(textures, name, heat, 2);
        Path shader = textures.resolve(name + ".gdshader");
        Files.writeString(shader, Files.readString(shader).replace("void fragment()", """
              uniform vec4 emission_tint : source_color = vec4(1.0);
              uniform float emission_power = 1.0;
              uniform float mask_power = 1.0;
              void fragment()"""));
        Path resource = textures.resolve(name + ".tres");
        Files.writeString(resource, Files.readString(resource) + """
              shader_parameter/emission_tint = Color(0.5, 1.5, 0, 1)
              shader_parameter/emission_power = 2
              shader_parameter/mask_power = 0.5
              """);
        var assets = new GpuAssets();
        var pixels = GpuMaterialMaps.packPixels(assets.definition(name), GpuMaterialMaps.Layout.MOLTEN_HEAT);
        assertEquals(14, pixels.value(0, 0)); // (128 / 255)^2 * linear(0.5)
        assertEquals(255, pixels.value(0, 1));
        assertEquals(0, pixels.value(0, 2));
        assertEquals(181, pixels.value(0, 3));
        var light = assets.lavaEmission();
        assertEquals(28f / 255, light.red(), 1e-7);
        assertEquals(2, light.green());
        assertEquals(0, light.blue());
    }

    @Test
    void solidCrustUsesOneHeightMapForHotCracksAndTheirWiderGlow() throws Exception {
        String name = "terrain/lava/lava-crust";
        var plates = new BufferedImage(4, 4, BufferedImage.TYPE_INT_ARGB);
        for (int x = 0; x < 4; x++) { plates.setRGB(x, 0, 0xff000000 | 32 * x << 16); }
        BoardMaterialFiles.relief(textures, name, plates, plates, plates);
        BoardMaterialFiles.heat(textures, name, plates, 1);
        Path shader = textures.resolve(name + ".gdshader");
        Files.writeString(shader, Files.readString(shader).replace("void fragment()", """
              uniform float heat_height = 0.25;
              uniform float glow_height = 0.5;
              void fragment()"""));
        Path resource = textures.resolve(name + ".tres");
        Files.writeString(resource, Files.readString(resource)
              .replace("ExtResource(\"emission\")", "ExtResource(\"heightmap\")")
              .replace("ExtResource(\"glow\")", "ExtResource(\"heightmap\")"));
        var pixels = GpuMaterialMaps.packPixels(new GpuAssets().definition(name), GpuMaterialMaps.Layout.CRUST_HEAT);
        for (int x = 0; x < 4; x++) {
            assertEquals(Math.max(0, 255 - 128 * x), pixels.value(x, 0));
            assertEquals(255 - 64 * x, pixels.value(x, 3));
        }
    }

    @Test
    void modelsTakeEachMapInTheBoardsLayoutForItsGltfRole() throws Exception {
        File folder = textures.resolve("terrain/surfaces").toFile();
        File root = textures.toFile();
        var color = GpuMaterialMaps.modelMap(new File(folder, "test_albedo.png"), ModelTexture.USAGE_DIFFUSE, root);
        assertNotNull(color);
        assertEquals(GpuMaterialMaps.Layout.COLOR_HEIGHT, color.layout());
        assertNotNull(GpuMaterialMaps.modelMap(new File(folder, "test_normal.png"), ModelTexture.USAGE_NORMAL, root));
        assertEquals(GpuMaterialMaps.Layout.OCCLUSION,
              GpuMaterialMaps.modelMap(new File(folder, "test_orm.png"), ModelTexture.USAGE_AMBIENT, root).layout());
        assertNull(GpuMaterialMaps.modelMap(new File(folder, "test_albedo.png"), ModelTexture.USAGE_NORMAL, root),
              "A map named in another role loads as it is");
        assertNull(GpuMaterialMaps.modelMap(directory.resolve("elsewhere_albedo.png").toFile(), ModelTexture.USAGE_DIFFUSE,
              root), "Images outside the board's materials load as they are");
    }

    /** The shipped data: every material reads, names existing maps and is catalogued exactly once. */
    @Test
    void shippedMaterialsAreCompleteAndCatalogued() throws Exception {
        File shipped = new File(previousData, "models/board/textures");
        org.junit.jupiter.api.Assumptions.assumeTrue(new File(shipped, "materials.json").isFile(), "Staged board data");
        var catalog = GpuMaterialCatalog.read(new File(shipped, "materials.json"));
        Set<String> names = new HashSet<>();
        try (Stream<Path> files = Files.walk(shipped.toPath())) {
            for (Path file : files.filter(path -> path.toString().endsWith(".tres")).toList()) {
                var material = GodotMaterial.read(file.toFile(), shipped);
                String name = GpuMaterialMaps.name(material, shipped);
                names.add(name);
                for (File map : Stream.of(material.albedo(), material.normal(), material.roughnessMap(), material.occlusion(),
                      material.heightmap(), material.emission(), material.opacity(), material.subsurface(),
                      material.metallicMap()).filter(java.util.Objects::nonNull).toList()) {
                    assertTrue(map.isFile(), map.toString());
                    GpuMaterialMaps.size(map);
                }
                assertTrue(catalog.isLoose(name) != catalog.constrainedNames().contains(name), "Catalogued once: " + name);
                File shader = new File(file.getParent().toFile(), material.name() + ".gdshader");
                assertEquals(shader.isFile(), material.kind == GodotMaterial.Kind.SHADER, "A shader beside it: " + name);
                if (shader.isFile()) { shaderMaterialIsComplete(material, shader); }
                if (catalog.isLoose(name)) {
                    int[] size = GpuMaterialMaps.size(material.albedo());
                    // Any width is valid (a wider export covers more ground); the maps must be square.
                    assertTrue(catalog.coverage(name, size[0], size[1]) > 0, name);
                    // Sculpted surfaces and roads give the ground they cover; the other renderers own their repeat.
                    assertEquals(GpuMaterialMaps.sculpted(name) || name.startsWith("roads/"),
                          !Float.isNaN(catalog.loose(name).metres()), name);
                }
            }
        }
        var catalogued = new HashSet<>(catalog.looseNames());
        catalogued.addAll(catalog.constrainedNames());
        assertEquals(catalogued, names, "Every catalogued material exists");
        assertFalse(names.isEmpty());
        // The maps StandardMaterial3D has no slot for (docs/gpu-board-materials.md).
        for (String[] extra : new String[][] { { "terrain/lava/lava-flow", "coverage" }, { "terrain/lava/lava-crust", "glow" },
              { "terrain/ice/ice-sheet", "cracks" } }) {
            var material = GodotMaterial.read(new File(shipped, extra[0] + ".tres"), shipped);
            assertTrue(material.extra(extra[1]).isFile(), extra[0]);
        }
    }

    /** The ShaderMaterial of its own shader: every map the shader declares is assigned, every value is declared. */
    private static void shaderMaterialIsComplete(GodotMaterial material, File shader) throws Exception {
        assertEquals(shader.getCanonicalFile(), material.texture("shader").getCanonicalFile(), material.file.toString());
        var code = Files.readString(shader.toPath());
        var maps = java.util.regex.Pattern.compile("uniform\\s+sampler2D\\s+(\\w+)").matcher(code);
        while (maps.find()) {
            File map = material.texture("shader_parameter/" + maps.group(1));
            assertNotNull(map, material.file + " assigns " + maps.group(1));
            assertTrue(map.isFile(), map.toString());
        }
        for (String line : Files.readAllLines(material.file.toPath())) {
            if (line.startsWith("shader_parameter/")) {
                String parameter = line.substring("shader_parameter/".length(), line.indexOf('=')).strip();
                assertTrue(material.declares(parameter), material.file + ": " + shader.getName() + " declares " + parameter);
            }
        }
    }

    /** Reproducible noise in every channel, including alpha. */
    private static BufferedImage image(int width, int height, long seed) {
        var random = new Random(seed);
        var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) { image.setRGB(x, y, random.nextInt()); }
        }
        return image;
    }

    private static void assertPixels(BufferedImage expected, MaterialPixels actual, String what) {
        assertEquals(expected.getWidth(), actual.width(), what);
        assertEquals(expected.getHeight(), actual.height(), what);
        var pixels = java.nio.ByteBuffer.wrap(actual.bytes());
        for (int y = 0; y < expected.getHeight(); y++) {
            for (int x = 0; x < expected.getWidth(); x++) {
                int argb = expected.getRGB(x, y);
                assertEquals(argb << 8 | argb >>> 24, pixels.getInt(), what + " at " + x + "," + y);
            }
        }
    }
}
