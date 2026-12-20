/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan.tools;

import static org.lwjgl.util.shaderc.Shaderc.*;

import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Bake a directory of scene programs. Both stages share one explicit std140 block. Its byte offsets and the sampler
 * bindings are written alongside the SPIR-V so a window never needs to parse GLSL, compile or reflect a shader.
 */
public final class SceneCompiler {
    private static final Pattern INCLUDE = Pattern.compile("(?m)^#include \"([\\w.-]+)\"\\h*$");
    private static final Pattern UNIFORM = Pattern.compile(
          "(?m)^uniform (\\w+) (\\w+)(?:\\[(\\d+)])?;\\h*(?://.*)?$");
    private final Map<String, String> fields = new LinkedHashMap<>();
    private final Map<String, Integer> offsets = new LinkedHashMap<>();
    private final Map<String, String> images = new LinkedHashMap<>();

    private final Path common;

    private SceneCompiler(Path common) { this.common = common; }

    public static void main(String[] args) throws IOException {
        var input = Path.of(args[0]);
        var output = Path.of(args[1]);
        Path common = args.length > 2 ? Path.of(args[2]) : input;
        try (var compiler = new SpirvCompiler(args[1]); var files = Files.list(input)) {
            for (var path : files.sorted().toList()) {
                String file = path.getFileName().toString();
                if (file.endsWith(".vert") || file.endsWith(".comp")) {
                    new SceneCompiler(common).bake(compiler, input, output, file.substring(0, file.length() - 5),
                          file.endsWith(".comp"));
                }
            }
            compiler.finish();
        }
    }

    private String expand(Path path) throws IOException {
        var includes = INCLUDE.matcher(Files.readString(path).replace("\r", ""));
        var result = new StringBuilder();
        while (includes.find()) {
            String name = includes.group(1);
            Path local = path.resolveSibling(name);
            String text = expand(Files.isRegularFile(local) ? local : common.resolve(name));
            includes.appendReplacement(result, Matcher.quoteReplacement(text));
        }
        return includes.appendTail(result).toString();
    }

    private String read(Path file) throws IOException {
        var match = UNIFORM.matcher(expand(file));
        while (match.find()) {
            String type = match.group(1), name = match.group(2);
            String spec = type + (match.group(3) == null ? "" : "[" + match.group(3) + "]");
            var map = type.contains("sampler") ? images : fields;
            var earlier = map.putIfAbsent(name, spec);
            if (earlier != null && !spec.equals(earlier)) {
                throw new IllegalArgumentException(file + " conflicting declaration for " + name);
            }
        }
        return match.replaceAll("");
    }

    private void bake(SpirvCompiler compiler, Path input, Path output, String name, boolean compute) throws IOException {
        String first = name + (compute ? ".comp" : ".vert");
        String source = read(input.resolve(first));
        String fragment = compute ? "" : read(input.resolve(name + ".frag"));
        var block = new StringBuilder("#version 450\n");
        int size = pack(block);
        int binding = 1;
        for (var image : images.entrySet()) {
            block.append("layout(binding = ").append(binding++).append(") uniform ").append(image.getValue())
                  .append(' ').append(image.getKey()).append(";\n");
        }
        if (compute) {
            block.append("#define RESULT_BINDING ").append(binding).append('\n');
            compiler.compile(first, shaderc_compute_shader, block + source);
        } else {
            compiler.compile(first, shaderc_vertex_shader, block + source);
            compiler.compile(name + ".frag", shaderc_fragment_shader, block + fragment);
        }
        try (var out = new DataOutputStream(Files.newOutputStream(output.resolve(name + ".layout")))) {
            out.writeInt(size);
            out.writeInt(offsets.size());
            for (var field : offsets.entrySet()) {
                out.writeUTF(field.getKey());
                out.writeInt(field.getValue());
            }
            out.writeInt(images.size());
            for (String image : images.keySet()) { out.writeUTF(image); }
        }
    }

    private int pack(StringBuilder block) {
        if (fields.isEmpty()) { return 16; }
        block.append("layout(std140, binding = 0) uniform Parameters {\n");
        int size = 0;
        for (var field : fields.entrySet()) {
            String name = field.getKey(), spec = field.getValue();
            int bracket = spec.indexOf('[');
            String type = bracket < 0 ? spec : spec.substring(0, bracket);
            int bytes = switch (type) {
                case "float", "int" -> 4;
                case "vec2", "ivec2" -> 8;
                case "vec3" -> 12;
                case "vec4" -> 16;
                case "mat3" -> 48;
                case "mat4" -> 64;
                default -> throw new IllegalArgumentException("Unsupported scene parameter " + type);
            };
            int alignment = bracket < 0 && bytes <= 8 ? bytes : 16;
            size = (size + alignment - 1) & -alignment;
            block.append("    layout(offset = ").append(size).append(") ").append(type).append(' ').append(name);
            if (bracket < 0) {
                offsets.put(name, size);
                size += bytes;
            } else {
                int count = Integer.parseInt(spec.substring(bracket + 1, spec.length() - 1));
                block.append('[').append(count).append(']');
                for (int i = 0; i < count; i++) {
                    offsets.put(name + "[" + i + "]", size);
                    size += (bytes + 15) & -16;
                }
            }
            block.append(";\n");
        }
        block.append("};\n");
        return (size + 15) & -16;
    }
}
