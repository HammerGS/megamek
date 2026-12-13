/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.util.shaderc.Shaderc.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

import org.megamek.render.InstancePass;

/** Build-time compiler. Use the shipped placement source, independent of any local editor overrides. */
public final class VulkanShaders {
    private VulkanShaders() { }

    static String placement() throws IOException {
        return read("instance-place.glsl");
    }

    private static String read(String name) throws IOException {
        try (var in = Objects.requireNonNull(VulkanShaders.class.getResourceAsStream(name), name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    static String mesh(String file, boolean vulkan, boolean shadow) throws IOException {
        String prefix = vulkan
              ? "#version 450\n#define VK_BOARD\n"
                    + "layout(push_constant) uniform Camera { mat4 u_view; vec3 u_eye; float u_levelClock; vec4 u_light[3]; };\n"
              : "#version 410 core\nuniform mat4 u_view;\nuniform vec3 u_eye;\nuniform vec4 u_light[3];\n";
        if (shadow) { prefix += "#define SHADOW_PASS\n"; }
        boolean impostor = file.equals("impostor.frag");
        String source = read(impostor ? "mesh.frag" : file);
        if (file.equals("unit.vert")) {
            return prefix + "#define ICON_DEPTH " + MeepleVisual.ICON_DEPTH + "\n" + source;
        }
        if (file.endsWith(".vert")) {
            if (file.equals("impostor.vert") || file.equals("eid.vert")) {
                source = source.replace("// IMPOSTOR_POSITION",
                      read("impostor-frames.glsl") + "\n" + read("impostor-position.glsl"));
            }
            return prefix + source.replace("INSTANCE_PLACE", placement());
        }
        if (file.equals("eid.frag")) { return prefix + source; }
        String lighting = "";
        if (!shadow) {
            // Retain the full direct GGX lobe. The analytic environment fit needs no lookup texture.
            lighting = read("color-space.glsl") + "\n" + read("tone-curve.glsl") + "\n" + read("light-model.glsl")
                  + "\n#define analyticSkyFlag\n" + read("environment-lighting.glsl") + "\n" + read("visibility.glsl")
                  + "\n" + read("board-lighting.glsl");
            if (file.equals("unit.frag")) {
                return prefix + source.replace("// UNIT_LIGHTING", lighting + "\n" + read("unit-thermal.glsl"));
            }
            lighting += "\n" + read("model-frame.glsl");
            if (impostor) {
                prefix += "#define IMPOSTOR_PASS\n";
                lighting += "\n" + read("impostor-sample.glsl")
                      .replace("// IMPOSTOR_FRAMES", read("impostor-frames.glsl"))
                      .replace("in vec3 v_impostorPoint;", "layout(location=2) in vec3 v_impostorPoint;")
                      .replace("flat in vec3 v_impostorFrame;", "layout(location=6) flat in vec3 v_impostorFrame;")
                      .replace("flat in vec4 v_impostorTree;", "layout(location=8) flat in vec4 v_impostorTree;");
            } else if (file.equals("water.frag")) {
                lighting += "\n#define WATER_GRAVITY " + BoardAtmosphere.STANDARD_GRAVITY + "\n";
                lighting += "\n#define WATER_RADIUS " + VulkanWater.REFRACTION_PIXELS + ".0\n";
                lighting += """

                      #define WATER_WIDTH u_boardScale.x
                      #define WATER_LEVEL u_boardScale.y
                      """ + read("liquid-flow.glsl") + "\n"
                      + read("water-column.glsl") + "\n" + read("water-current.glsl");
            } else {
                lighting += "\nfloat pixelMetres;\n" + read("material-weights.glsl");
            }
            String dissolve = read("level-dissolve.glsl")
                  .replace("flat in float v_levelDissolve;", "layout(location=7) flat in float v_levelDissolve;");
            if (vulkan) {
                dissolve = dissolve.replace("uniform float u_levelClock;", "");
            } else {
                // Use Vulkan's top-left pattern origin in the diagnostic GL context only.
                prefix += "layout(origin_upper_left) in vec4 gl_FragCoord;\n";
            }
            lighting += "\n#define levelDissolveFlag\n#define LEVEL_DISSOLVE " + TreeLod.DISSOLVE + "\n" + dissolve;
        }
        return prefix + source.replace("MODEL_LIGHTING", lighting);
    }

    public static void main(String[] args) throws IOException {
        Path output = Files.createDirectories(Path.of(args[0]));
        long compiler = shaderc_compiler_initialize();
        if (compiler == 0) { throw new IllegalStateException("Cannot initialize shaderc"); }
        try {
            long options = shaderc_compile_options_initialize();
            if (options == 0) { throw new IllegalStateException("Cannot initialize shaderc options"); }
            try {
                shaderc_compile_options_set_target_env(options, shaderc_target_env_vulkan, shaderc_env_version_vulkan_1_1);
                // The compute path also targets portability devices that expose Vulkan 1.1.
                shaderc_compile_options_set_target_spirv(options, shaderc_spirv_version_1_3);
                shaderc_compile_options_set_optimization_level(options, shaderc_optimization_level_performance);
                shaderc_compile_options_set_warnings_as_errors(options);
                compile(compiler, options, output, "compact", shaderc_compute_shader, InstancePass.compact(InstancePass.Target.VULKAN));
                compile(compiler, options, output, "cull", shaderc_compute_shader,
                      InstancePass.cull(InstancePass.Target.VULKAN, placement()));
                String ui = "/org/megamek/render/vulkan/ui.";
                compile(compiler, options, output, "ui.vert", shaderc_vertex_shader, read(ui + "vert"));
                compile(compiler, options, output, "ui.frag", shaderc_fragment_shader, read(ui + "frag"));
                for (boolean shadow : new boolean[] { false, true }) {
                    String name = shadow ? "shadow" : "mesh";
                    compile(compiler, options, output, name + ".vert", shaderc_vertex_shader, mesh("mesh.vert", true, shadow));
                    compile(compiler, options, output, name + ".frag", shaderc_fragment_shader, mesh("mesh.frag", true, shadow));
                }
                compile(compiler, options, output, "impostor.vert", shaderc_vertex_shader, mesh("impostor.vert", true, false));
                compile(compiler, options, output, "impostor.frag", shaderc_fragment_shader, mesh("impostor.frag", true, false));
                compile(compiler, options, output, "water.frag", shaderc_fragment_shader, mesh("water.frag", true, false));
                compile(compiler, options, output, "eid.vert", shaderc_vertex_shader, mesh("eid.vert", true, false));
                compile(compiler, options, output, "eid.frag", shaderc_fragment_shader, mesh("eid.frag", true, false));
                compile(compiler, options, output, "unit.vert", shaderc_vertex_shader, mesh("unit.vert", true, false));
                compile(compiler, options, output, "unit-shadow.vert", shaderc_vertex_shader, mesh("unit.vert", true, true));
                compile(compiler, options, output, "unit.frag", shaderc_fragment_shader, mesh("unit.frag", true, false));
            } finally {
                shaderc_compile_options_release(options);
            }
        } finally {
            shaderc_compiler_release(compiler);
        }
    }

    private static void compile(long compiler, long options, Path output, String name, int stage, String source)
          throws IOException {
        long result = shaderc_compile_into_spv(compiler, source, stage, name, "main", options);
        if (result == 0) { throw new IllegalStateException("No compiler result for " + name); }
        try {
            if (shaderc_result_get_compilation_status(result) != shaderc_compilation_status_success) {
                throw new IllegalStateException(name + " shader failed\n" + shaderc_result_get_error_message(result));
            }
            var binary = Objects.requireNonNull(shaderc_result_get_bytes(result));
            byte[] bytes = new byte[binary.remaining()];
            binary.get(bytes);
            Files.write(output.resolve(name + ".spv"), bytes);
            System.out.println(name + " SPIR-V " + bytes.length + " bytes");
        } finally {
            shaderc_result_release(result);
        }
    }
}
