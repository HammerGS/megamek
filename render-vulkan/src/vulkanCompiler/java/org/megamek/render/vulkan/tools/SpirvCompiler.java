/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan.tools;

import static org.lwjgl.util.shaderc.Shaderc.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

/** Build-time compiler shared by the library and its consumers. No native compiler is shipped at runtime. */
public final class SpirvCompiler implements AutoCloseable {
    private final Path output;
    private final Set<Path> stages = new HashSet<>();
    private final byte[] toolchain;
    private int reused;
    private final long compiler, options;

    public SpirvCompiler(String directory) throws IOException {
        output = Files.createDirectories(Path.of(directory));
        toolchain = toolchainKey();
        compiler = shaderc_compiler_initialize();
        if (compiler == 0) { throw new IllegalStateException("Cannot initialize shaderc"); }
        options = shaderc_compile_options_initialize();
        if (options == 0) {
            shaderc_compiler_release(compiler);
            throw new IllegalStateException("Cannot initialize shaderc options");
        }
        shaderc_compile_options_set_target_env(options, shaderc_target_env_vulkan, shaderc_env_version_vulkan_1_1);
        shaderc_compile_options_set_target_spirv(options, shaderc_spirv_version_1_3);
        shaderc_compile_options_set_optimization_level(options, shaderc_optimization_level_performance);
        shaderc_compile_options_set_warnings_as_errors(options);
    }

    public static void main(String[] args) throws IOException {
        try (var compiler = new SpirvCompiler(args[0])) {
            for (String name : new String[] { "ui", "lines", "sprites" }) {
                compiler.compile(name + ".vert", shaderc_vertex_shader, read(name + ".vert"));
                compiler.compile(name + ".frag", shaderc_fragment_shader, read(name + ".frag"));
            }
            compiler.finish();
        }
    }

    private static String read(String name) throws IOException {
        try (var in = Objects.requireNonNull(SpirvCompiler.class.getResourceAsStream("/org/megamek/render/vulkan/" + name))) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static MessageDigest hash() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException ex) {
            throw new AssertionError(ex);
        }
    }

    // Include the actual compiler and the code setting target, optimization and diagnostic options.
    private static byte[] toolchainKey() throws IOException {
        String library = getLibrary().getPath();
        if (library == null || !Files.isReadable(Path.of(library))) { return null; }
        var digest = hash();
        try (var in = Objects.requireNonNull(SpirvCompiler.class.getResourceAsStream("SpirvCompiler.class"))) {
            digest.update(in.readAllBytes());
        }
        return digest.digest(Files.readAllBytes(Path.of(library)));
    }

    public void compile(String name, int stage, String source) throws IOException {
        Path file = output.resolve(name + ".spv");
        if (!stages.add(file)) { throw new IllegalArgumentException("Duplicate shader " + name); }
        // The fully expanded source includes injected constants and only the dependencies this stage uses.
        // Bind its key to the binary as well, so a truncated or externally modified output is never reused.
        Path stamp = output.resolve(name + ".spv.sha256");
        var digest = hash();
        if (toolchain != null) { digest.update(toolchain); }
        digest.update((name + "\0" + stage + "\0").getBytes(StandardCharsets.UTF_8));
        byte[] key = digest.digest(source.getBytes(StandardCharsets.UTF_8));
        if (toolchain != null && Files.isRegularFile(file) && Files.isRegularFile(stamp)) {
            digest.update(key);
            if (MessageDigest.isEqual(digest.digest(Files.readAllBytes(file)), Files.readAllBytes(stamp))) {
                reused++;
                return;
            }
        }
        // Expanded sources can exceed LWJGL's thread stack. Only the short names belong there.
        long result;
        var code = MemoryUtil.memUTF8(source, false);
        try (var stack = MemoryStack.stackPush()) {
            result = shaderc_compile_into_spv(compiler, code, stage, stack.UTF8(name), stack.UTF8("main"), options);
        } finally {
            MemoryUtil.memFree(code);
        }
        if (result == 0) { throw new IllegalStateException("No compiler result for " + name); }
        try {
            if (shaderc_result_get_compilation_status(result) != shaderc_compilation_status_success) {
                throw new IllegalStateException(name + " shader failed\n" + shaderc_result_get_error_message(result));
            }
            var binary = Objects.requireNonNull(shaderc_result_get_bytes(result));
            byte[] bytes = new byte[binary.remaining()];
            binary.get(bytes);
            Files.write(file, bytes);
            digest.update(key);
            Files.write(stamp, digest.digest(bytes));
            System.out.println(name + " SPIR-V " + bytes.length + " bytes");
        } finally {
            shaderc_result_release(result);
        }
    }

    /** Only retire removed stages after every requested stage succeeded. */
    public void finish() throws IOException {
        try (var binaries = Files.newDirectoryStream(output, "*.spv")) {
            for (Path file : binaries) {
                if (!stages.contains(file)) {
                    Files.delete(file);
                    Files.deleteIfExists(file.resolveSibling(file.getFileName() + ".sha256"));
                }
            }
        }
        System.out.printf("SPIR-V compiled %d, reused %d%n", stages.size() - reused, reused);
    }

    @Override
    public void close() {
        shaderc_compile_options_release(options);
        shaderc_compiler_release(compiler);
    }
}
