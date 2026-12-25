/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * The Windows relaunch keeps the executable, JVM arguments, class path and application command.
 */
class GpuRelaunchTest {
    @Test
    void theCommandIsTheOneThatStartedThisJava() throws IOException {
        assumeTrue(GpuGraphicsCard.supported(), "only Windows relaunches");
        List<String> command = GpuRelaunch.command();
        assertNotNull(command);
        assertEquals(ProcessHandle.current().info().command().orElseThrow(), command.getFirst());
        String application = System.getProperty("sun.java.command");
        int main = command.indexOf(application.split(" ", 2)[0]);
        assertTrue(main > 0, "Missing application entry point");
        assertEquals(application, String.join(" ", command.subList(main, command.size())));

        var options = command.subList(1, main);
        String expected = System.getProperty("java.class.path");
        int classPath = Math.max(options.indexOf("-cp"), options.indexOf("-classpath"));
        if (classPath >= 0) {
            assertEquals(expected, options.get(classPath + 1));
        } else {
            // Gradle supplies the class path in a Java argument file, followed by more VM options.
            String file = options.stream().filter(arg -> arg.startsWith("@")).findFirst().orElseThrow();
            String contents = Files.readString(Path.of(file.substring(1)));
            assertTrue(contents.contains(expected), "Class path missing from " + file);
        }
        for (String option : ManagementFactory.getRuntimeMXBean().getInputArguments()) {
            if (option.startsWith("-X") || option.startsWith("-D")) {
                assertTrue(options.contains(option), option + " before the main class");
            }
        }
    }
}
