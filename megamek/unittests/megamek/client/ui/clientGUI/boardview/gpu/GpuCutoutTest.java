/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.util.Random;

import org.junit.jupiter.api.Test;
import org.megamek.render.math.Color;
import org.megamek.render.math.Intersector;
import org.megamek.render.math.Ray;
import org.megamek.render.math.Vector3;

/** Pigment, closed silhouette geometry and lighting normals shared by tokens and raised features. */
class GpuCutoutTest {
    @Test
    void sideColorAveragesLinearLight() {
        BufferedImage image = new BufferedImage(2, 1, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0, 0, 0xff008080);
        image.setRGB(1, 0, 0xffff8080);
        Color color = GpuCutout.averageColor(new BoardScene.Pixels(image));
        assertEquals(.5f, color.r, .000001f, "Black and white contribute equal linear radiance");
        assertEquals(.2158605f, color.g, .000001f, "Authored gray decodes before the weighted average");
        assertEquals(.2158605f, color.b, .000001f);
        assertEquals(1, color.a);
    }

    @Test
    void sideColorIgnoresTransparentPixelsAndWeightsPartialAlpha() {
        BufferedImage image = new BufferedImage(3, 1, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0, 0, 0xffff0000);
        image.setRGB(1, 0, 0x800000ff);
        image.setRGB(2, 0, 0x0000ff00);
        Color color = GpuCutout.averageColor(new BoardScene.Pixels(image));
        assertEquals(255f / 383, color.r, 0.0001f);
        assertEquals(0, color.g);
        assertEquals(128f / 383, color.b, 0.0001f);
        assertEquals(1, color.a);
    }

    @Test
    void emptySpriteHasFiniteOpaqueSideColor() {
        assertEquals(Color.BLACK, GpuCutout.averageColor(new BoardScene.Pixels(
              new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB))));
    }

    @Test
    void pixelStairsBecomePanelsWithOutwardNormalsAndMatchingCaps() {
        var image = new BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB);
        for (int y = 4; y < 60; y++) {
            for (int x = 8 + y / 2; x < 60; x++) { image.setRGB(x, y, 0xff338844); }
        }
        var mesh = extrude(image, true);
        assertTrue(mesh.sides().size() < 80, "A diagonal raster edge must not produce hundreds of walls");
        checkNormals(mesh.caps());
        checkNormals(mesh.sides());
        checkCapArea(mesh);
        checkUvs(mesh.caps(), image);
        assertTrue(hit(mesh.caps(), 0, 0, 100, 0, 0, -1));
        assertTrue(hit(mesh.sides(), 100, 0, 16, -1, 0, 0));
    }

    @Test
    void standeeKeepsSeparateCapsAndTheSameWallIndicesAsTheMarker() {
        var image = new BufferedImage(24, 16, BufferedImage.TYPE_INT_ARGB);
        assertNull(GpuStandee.build(image, 32));
        for (int y = 1; y < 14; y++) {
            for (int x = 2; x < 20; x++) {
                if (x < 5 || y < 8) { image.setRGB(x, y, 0xff338844); }
            }
        }
        var shape = GpuStandee.build(image, 32);
        var marker = extrude(image, false);
        assertSamePart(marker.caps(), shape.front());
        assertSamePart(marker.sides(), shape.walls());
        float[] front = shape.front().vertices(), back = shape.back().vertices();
        assertEquals(front.length, back.length);
        for (int i = 0; i < front.length; i += GpuStandee.STRIDE) {
            assertEquals(32, front[i + 2]);
            assertEquals(0, back[i + 2]);
            assertEquals(1, front[i + 5]);
            assertEquals(-1, back[i + 5]);
            assertEquals(front[i] / 24 + .5f, front[i + 6], .00001f);
            assertEquals(.5f - front[i + 1] / 16, front[i + 7], .00001f);
        }
    }

    @Test
    void capsPreserveHolesAndDisconnectedIslands() {
        var image = new BufferedImage(32, 24, BufferedImage.TYPE_INT_ARGB);
        for (int y = 2; y < 22; y++) {
            for (int x = 2; x < 22; x++) {
                if (x < 8 || x >= 16 || y < 8 || y >= 16) { image.setRGB(x, y, 0xffffffff); }
            }
        }
        for (int y = 6; y < 18; y++) {
            for (int x = 26; x < 30; x++) { image.setRGB(x, y, 0xffffffff); }
        }
        var mesh = extrude(image, true);
        assertFalse(hit(mesh.caps(), -4, 0, 100, 0, 0, -1), "Hole is open through both caps");
        assertFalse(hit(mesh.caps(), 8, 0, 100, 0, 0, -1), "Islands are not bridged");
        assertTrue(hit(mesh.caps(), -12, 0, 100, 0, 0, -1));
        assertTrue(hit(mesh.caps(), 12, 0, 100, 0, 0, -1));
        assertTrue(hit(mesh.sides(), -4, 0, 16, 1, 0, 0), "Hole walls remain pickable");
        checkNormals(mesh.caps());
        checkNormals(mesh.sides());
        checkCapArea(mesh);
    }

    @Test
    void roundedWallsShareNormalsButCapAndPanelCreasesStaySharp() {
        var circle = new BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 64; y++) {
            for (int x = 0; x < 64; x++) {
                float coverage = Math.max(0, Math.min(1, 25.5f - (float) Math.hypot(x - 31.5f, y - 31.5f)));
                circle.setRGB(x, y, Math.round(coverage * 255) << 24 | 0x338844);
            }
        }
        var mesh = extrude(circle, true);
        float[] sides = mesh.sides().vertices.toArray();
        int count = mesh.sides().size();
        for (int i = 0; i < count; i += 4) {
            // A wall starts at its end point; the following wall ends at that same contour point.
            int next = (i + 5) % count;
            assertTrue(vector(sides, i, 0).epsilonEquals(vector(sides, next, 0), .00001f));
            assertTrue(vector(sides, i, 3).epsilonEquals(vector(sides, next, 3), .00001f),
                  "Smooth contours have continuous lighting across panel boundaries");
            assertEquals(0, vector(sides, i, 3).z, .00001f, "Walls never average their normals with the caps");
        }
        checkNormals(mesh.caps());
        checkNormals(mesh.sides());
        checkCapArea(mesh);

        var square = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
        for (int y = 2; y < 14; y++) {
            for (int x = 2; x < 14; x++) { square.setRGB(x, y, 0xffffffff); }
        }
        var squareMesh = extrude(square, false);
        float[] squareSides = squareMesh.sides().vertices.toArray();
        boolean crease = false;
        int squareCount = squareMesh.sides().size();
        for (int i = 0; i < squareCount; i += 4) {
            crease |= vector(squareSides, i, 3).dot(vector(squareSides, (i + 5) % squareCount, 3)) < .5f;
        }
        assertTrue(crease, "Structural corners retain distinct normals");
        float[] caps = squareMesh.caps().vertices.toArray();
        for (int i = 0; i < squareMesh.caps().size(); i++) { assertEquals(32, vector(caps, i, 0).z); }
    }

    @Test
    void alphaThresholdBorderPixelsAndDiagonalSaddlesRemainClosed() {
        // All marching-square cases, including exact 128 alpha, border contact, diagonal islands and empty art.
        for (int alpha : new int[] { 128, 255 }) {
            for (int mask = 0; mask < 16; mask++) {
                var image = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB);
                for (int i = 0; i < 4; i++) {
                    if ((mask & (1 << i)) != 0) { image.setRGB(i % 2, i / 2, alpha << 24 | 0xffffff); }
                }
                var mesh = extrude(image, true);
                assertEquals(mask == 0, mesh.sides().size() == 0);
                checkNormals(mesh.caps());
                checkNormals(mesh.sides());
                checkCapArea(mesh);
            }
        }
    }

    @Test
    void narrowAntialiasedFeaturesKeepTheirCapCoverage() {
        var random = new Random(3107);
        int[] alpha = { 0, 127, 128, 255 };
        for (int sample = 0; sample < 64; sample++) {
            var image = new BufferedImage(8, 8, BufferedImage.TYPE_INT_ARGB);
            for (int y = 0; y < 8; y++) {
                for (int x = 0; x < 8; x++) {
                    image.setRGB(x, y, alpha[random.nextInt(alpha.length)] << 24 | 0xffffff);
                }
            }
            var mesh = extrude(image, true);
            checkNormals(mesh.caps());
            checkNormals(mesh.sides());
            checkCapArea(mesh);
        }
    }

    private record Extrusion(VulkanMeshWriter caps, VulkanMeshWriter sides) { }

    /** Front and back may share one draw or use separate materials. */
    private static Extrusion extrude(BufferedImage image, boolean bottom) {
        var caps = new VulkanMeshWriter(GpuStandee.STRIDE);
        var sides = new VulkanMeshWriter(GpuStandee.STRIDE);
        var under = new VulkanMeshWriter(GpuStandee.STRIDE);
        int count = GpuCutout.extrude(new BoardScene.Pixels(image), 32, caps, sides, bottom ? caps : under);
        assertEquals(caps.size() + sides.size() + under.size(), count);
        return new Extrusion(caps, sides);
    }

    private static void assertSamePart(VulkanMeshWriter mesh, GpuStandee.Part part) {
        assertArrayEquals(mesh.vertices.toArray(), part.vertices());
        assertEquals(mesh.indices.size, part.indices().length);
        for (int i = 0; i < mesh.indices.size; i++) {
            assertEquals(mesh.indices.get(i), Short.toUnsignedInt(part.indices()[i]));
        }
    }

    private static Vector3 vector(float[] vertices, int index, int offset) {
        int start = index * GpuStandee.STRIDE + offset;
        return new Vector3(vertices[start], vertices[start + 1], vertices[start + 2]);
    }

    private static void checkNormals(VulkanMeshWriter mesh) {
        float[] vertices = mesh.vertices.toArray();
        int[] indices = mesh.indices.toArray();
        for (int i = 0; i < indices.length; i += 3) {
            var a = vector(vertices, indices[i], 0);
            var b = vector(vertices, indices[i + 1], 0);
            var c = vector(vertices, indices[i + 2], 0);
            var geometric = b.sub(a).crs(c.sub(a)).nor();
            assertTrue(geometric.len2() > .99f, "No degenerate triangles");
            for (int corner = 0; corner < 3; corner++) {
                var normal = vector(vertices, indices[i + corner], 3);
                assertEquals(1, normal.len2(), .00001f);
                assertTrue(geometric.dot(normal) > .5f, "Winding agrees with the lighting normal");
            }
        }
    }

    private static void checkCapArea(Extrusion mesh) {
        float[] sides = mesh.sides().vertices.toArray(), caps = mesh.caps().vertices.toArray();
        double outlineArea = 0, capArea = 0;
        for (int i = 0; i < mesh.sides().size(); i += 4) {
            Vector3 a = vector(sides, i, 0), b = vector(sides, i + 1, 0);
            outlineArea += a.x * b.y - b.x * a.y;
        }
        int[] indices = mesh.caps().indices.toArray();
        for (int i = 0; i < indices.length; i += 3) {
            Vector3 a = vector(caps, indices[i], 0);
            if (a.z == 0) { continue; }
            Vector3 b = vector(caps, indices[i + 1], 0);
            Vector3 c = vector(caps, indices[i + 2], 0);
            capArea += b.sub(a).crs(c.sub(a)).z;
        }
        assertEquals(outlineArea, capArea, .001, "Caps cover exactly the wall outline, subtracting holes");
    }

    private static void checkUvs(VulkanMeshWriter mesh, BufferedImage image) {
        float[] vertices = mesh.vertices.toArray();
        for (int i = 0; i < mesh.size(); i++) {
            Vector3 position = vector(vertices, i, 0);
            assertEquals(position.x / image.getWidth() + .5f, vertices[i * GpuStandee.STRIDE + 6], .00001f);
            assertEquals(.5f - position.y / image.getHeight(), vertices[i * GpuStandee.STRIDE + 7], .00001f);
        }
    }

    /**
     * A cut through rubble: what closed outlines wrap fills once even where they overlap, and a chain that never
     * closes, the cut through a shell open at one side, closes across its chord.
     */
    @Test
    void overlappingOutlinesFillTheirUnionAndOpenChainsCloseAcrossTheirChord() {
        var edges = new java.util.ArrayList<GpuCutout.Edge>();
        square(edges, 0, 0);
        square(edges, 1, 1);
        // Three sides of a 2 x 2 square at (5, 5), its fourth side missing.
        edges.add(new GpuCutout.Edge(new Vector3(5, 5, 0), new Vector3(7, 5, 0)));
        edges.add(new GpuCutout.Edge(new Vector3(7, 5, 0), new Vector3(7, 7, 0)));
        edges.add(new GpuCutout.Edge(new Vector3(7, 7, 0), new Vector3(5, 7, 0)));
        assertEquals(2, GpuCutout.outlines(edges, 1e-4f, false).size(), "Without chains, the two squares alone");
        var outlines = GpuCutout.outlines(edges, 1e-4f, true);
        assertEquals(3, outlines.size(), "Two squares, and the open one closed");
        var closed = new java.util.ArrayList<GpuCutout.Edge>();
        for (var outline : outlines) {
            for (int corner = 0; corner < outline.size(); corner++) {
                closed.add(new GpuCutout.Edge(outline.get(corner), outline.get((corner + 1) % outline.size())));
            }
        }
        assertEquals(7 + 4, area(GpuCutout.fillNonZero(closed)), 1e-4f, "The squares' union, 4 + 4 - 1, and the closed one");
        assertEquals(6 + 4, area(GpuCutout.fill(closed)), 1e-4f, "Even/odd leaves the overlap open");
    }

    /** A 2 x 2 square from (x, y), wound counter-clockwise. */
    private static void square(java.util.List<GpuCutout.Edge> edges, float x, float y) {
        Vector3[] corners = { new Vector3(x, y, 0), new Vector3(x + 2, y, 0), new Vector3(x + 2, y + 2, 0), new Vector3(x, y + 2, 0) };
        for (int corner = 0; corner < 4; corner++) { edges.add(new GpuCutout.Edge(corners[corner], corners[(corner + 1) % 4])); }
    }

    private static float area(java.util.List<Vector3[]> spans) {
        float area = 0;
        for (Vector3[] span : spans) {
            area += ((span[1].x - span[0].x) + (span[2].x - span[3].x)) * .5f * (span[2].y - span[1].y);
        }
        return area;
    }

    private static boolean hit(VulkanMeshWriter mesh, float x, float y, float z, float dx, float dy, float dz) {
        var ray = new Ray(new Vector3(x, y, z), new Vector3(dx, dy, dz));
        float[] vertices = mesh.vertices.toArray();
        int[] indices = mesh.indices.toArray();
        for (int i = 0; i < indices.length; i += 3) {
            if (Intersector.intersectRayTriangle(ray, vector(vertices, indices[i], 0),
                  vector(vertices, indices[i + 1], 0),
                  vector(vertices, indices[i + 2], 0), null)) { return true; }
        }
        return false;
    }
}
