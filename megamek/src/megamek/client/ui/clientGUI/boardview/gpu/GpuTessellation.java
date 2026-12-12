/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.nio.IntBuffer;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.VertexAttribute;
import com.badlogic.gdx.graphics.VertexAttributes;
import com.badlogic.gdx.graphics.g3d.Attributes;
import com.badlogic.gdx.graphics.g3d.Material;
import com.badlogic.gdx.graphics.g3d.Renderable;
import com.badlogic.gdx.graphics.g3d.model.MeshPart;
import com.badlogic.gdx.graphics.g3d.shaders.BaseShader;
import com.badlogic.gdx.graphics.g3d.utils.MeshPartBuilder;
import com.badlogic.gdx.graphics.glutils.ShaderProgram;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.utils.BufferUtils;
import org.lwjgl.opengl.GL40;

/**
 * Tessellation of the sculpted relief where the context offers it (OpenGL 4.0 and later: every Mac's 4.1, current
 * Windows and Linux drivers' 4.6). The relief's facets, 1 to 2 m on a bank or cliff, become Phong-tessellated patches
 * (Boubekeur and Alexa 2008) that follow the smooth normals its shading already uses, so its rims and silhouettes round
 * as its shading does. A program's vertex stage becomes three: a vertex stage that passes the mesh's inputs on, a
 * control stage that splits each edge from the camera, and an evaluation stage that runs the original vertex stage on
 * every point of the patch, so every output the fragment stage reads stays the same. The stages travel in one vertex
 * source, apart at {@link #CONTROL} and {@link #EVALUATION} lines (GpuGlsl splits them). The colour pass and its depth
 * pre-pass twin tessellate the relief alike; the shadow map draws its flat triangles, which the curve only ever rises
 * above, so nothing shades itself. The Tuning panel's
 * Tessellation switch (GpuTerrain#setTessellation, off by default) rebuilds the board; built with it on, only the
 * full-detail triangles that curve ({@link #curves}) go in patches. Render thread.
 */
final class GpuTessellation {
    /**
     * Metres an edge's Phong curve must bulge from it at its middle before it is split (the control stage's TESS_BULGE):
     * less is under half a pixel at the closest view.
     */
    static final float BULGE_METRES = .03f;
    /** The id suffix of a material whose triangles curve ({@link #curved(Material)}). */
    private static final String CURVED = "#curved";
    static final String CONTROL = "#pragma stage(tess_control)";
    static final String EVALUATION = "#pragma stage(tess_evaluation)";
    /** A vertex stage's mesh input (model.vert spells libGDX's attributes so). */
    private static final Pattern INPUT = Pattern.compile("[\\t ]*in[\\t ]+(float|vec[234])[\\t ]+(\\w+)[\\t ]*;[\\t ]*");
    private static final Pattern DIRECTIVE = Pattern.compile("[\\t ]*#[\\t ]*(if|ifdef|ifndef|elif|else|endif|define|undef)\\b.*");
    private static final Set<ShaderProgram> PROGRAMS = Collections.newSetFromMap(new WeakHashMap<>());
    private static final Matrix4 VIEW = new Matrix4();
    private static final IntBuffer VIEWPORT = BufferUtils.newIntBuffer(16);

    private GpuTessellation() { }

    /** Whether the context offers tessellation stages: OpenGL 4.0 and later. */
    static boolean available() {
        return GpuGlsl.glsl() >= 400;
    }

    /**
     * A copy of {@code material} for the triangles that curve ({@link #curves}): only parts of such a material pass
     * through the stages, so flat ground and far chunks draw as they would without tessellation.
     */
    static Material curvedCopy(Material material) {
        Material copy = new Material(material);
        copy.id = material.id + CURVED;
        return copy;
    }

    static boolean curved(Material material) { return material.id.endsWith(CURVED); }

    /** The material a curved copy ({@link #curvedCopy}) was made from: what draws its chunk's faces that stay flat. */
    static Material flatCopy(Material curved) {
        Material copy = new Material(curved);
        copy.id = curved.id.substring(0, curved.id.length() - CURVED.length());
        return copy;
    }

    /**
     * A curved relief's layout with whether each vertex stays where its mesh puts it (a_tessFixed, from
     * BoardSurface#fixedTessellation): the one input for the rigid contacts its colour and texture coordinates do not
     * hold.
     */
    static VertexAttributes contacts(VertexAttributes source) {
        if (hasContacts(source)) { return source; }
        VertexAttribute[] attributes = new VertexAttribute[source.size() + 1];
        for (int i = 0; i < source.size(); i++) { attributes[i] = source.get(i).copy(); }
        attributes[source.size()] = new VertexAttribute(VertexAttributes.Usage.Generic, 1, "a_tessFixed", 3);
        return new VertexAttributes(attributes);
    }

    static boolean hasContacts(VertexAttributes attributes) {
        // Chunk workers share layouts; libGDX's cached iterator is not safe across those workers.
        for (int i = 0; i < attributes.size(); i++) {
            if (attributes.get(i).alias.equals("a_tessFixed")) { return true; }
        }
        return false;
    }

    /** Resolve contacts after water clipping and material subdivision, without altering normals or material data. */
    static short vertex(MeshPartBuilder mesh, MeshPartBuilder.VertexInfo vertex, BoardSurface surface) {
        if (!hasContacts(mesh.getAttributes())) { return mesh.vertex(vertex); }
        // MeshBuilder's standard layout puts packed colour before normals; the blended layout writes its own order.
        return vertex(mesh, surface != null && surface.fixedTessellation(vertex.position), vertex.position.x,
              vertex.position.y, vertex.position.z, vertex.color.toFloatBits(), vertex.normal.x, vertex.normal.y,
              vertex.normal.z, vertex.uv.x, vertex.uv.y);
    }

    static short vertex(MeshPartBuilder mesh, boolean fixed, float... values) {
        if (hasContacts(mesh.getAttributes())) {
            values = Arrays.copyOf(values, values.length + 1);
            values[values.length - 1] = fixed ? 1 : 0;
        }
        return mesh.vertex(values);
    }

    /**
     * A vertex's values as the key of the vertices one mesh holds ({@code written} below): equal when every float has
     * the same bits (any NaN alike). An index means nothing in the next mesh: its map starts empty.
     */
    record Values(float[] floats) {
        @Override
        public boolean equals(Object other) {
            return other instanceof Values values && Arrays.equals(floats, values.floats);
        }

        @Override
        public int hashCode() { return Arrays.hashCode(floats); }
    }

    /** The vertices a run of triangles has written to the mesh it writes now: a new mesh starts with none. */
    static final class Written {
        private final Map<Values, Short> indices = new HashMap<>();
        private MeshPartBuilder mesh;

        Map<Values, Short> in(MeshPartBuilder current) {
            if (current != mesh) {
                indices.clear();
                mesh = current;
            }
            return indices;
        }
    }

    /** {@link #vertex(MeshPartBuilder, MeshPartBuilder.VertexInfo, BoardSurface)}, written once in this mesh. */
    static short vertex(MeshPartBuilder mesh, MeshPartBuilder.VertexInfo vertex, BoardSurface surface,
          Map<Values, Short> written) {
        boolean fixed = hasContacts(mesh.getAttributes()) && surface != null
              && surface.fixedTessellation(vertex.position);
        float[] key = { vertex.position.x, vertex.position.y, vertex.position.z, vertex.color.toFloatBits(),
              vertex.normal.x, vertex.normal.y, vertex.normal.z, vertex.uv.x, vertex.uv.y, fixed ? 1 : 0 };
        return written.computeIfAbsent(new Values(key), absent -> vertex(mesh, vertex, surface));
    }

    /** {@link #vertex(MeshPartBuilder, boolean, float...)}, written once in this mesh. */
    static short vertex(MeshPartBuilder mesh, boolean fixed, Map<Values, Short> written, float... values) {
        float[] key = Arrays.copyOf(values, values.length + 1);
        key[values.length] = fixed && hasContacts(mesh.getAttributes()) ? 1 : 0;
        return written.computeIfAbsent(new Values(key), absent -> vertex(mesh, fixed, values));
    }

    /**
     * Whether a triangle with these corners and vertex normals curves: one of its edges bulges outward more than nine
     * tenths of {@link #BULGE_METRES}. Every other edge keeps one segment, straight (tessellation-control.glsl), so the triangles
     * that do not curve meet those that do without a crack; the margin keeps the stage's own test, whose shape only
     * lessens the bulge, from splitting an edge built as straight.
     */
    static boolean curves(Vector3 a, Vector3 na, Vector3 b, Vector3 nb, Vector3 c, Vector3 nc) {
        float least = .9f * BoardRelief.metres(BULGE_METRES);
        return bulge(a, na, b, nb) > least || bulge(b, nb, c, nc) > least || bulge(c, nc, a, na) > least;
    }

    /**
     * How far the Phong curve of the edge from a to b rises from it at its middle (tessellation-control.glsl); 0 where it
     * would sink, which the evaluation stage keeps flat.
     */
    private static float bulge(Vector3 a, Vector3 na, Vector3 b, Vector3 nb) {
        float la = na.len(), lb = nb.len();
        if (la == 0 || lb == 0) { return 0; }
        float hx = (b.x - a.x) / 2, hy = (b.y - a.y) / 2, hz = (b.z - a.z) / 2;
        float da = (hx * na.x + hy * na.y + hz * na.z) / (la * la), db = (hx * nb.x + hy * nb.y + hz * nb.z) / (lb * lb);
        // The bulge is half of minus this, outward where it leans along the two normals.
        float x = da * na.x - db * nb.x, y = da * na.y - db * nb.y, z = da * na.z - db * nb.z;
        float along = x * (na.x / la + nb.x / lb) + y * (na.y / la + nb.y / lb) + z * (na.z / la + nb.z / lb);
        return along < 0 ? .5f * (float) Math.sqrt(x * x + y * y + z * z) : 0;
    }

    /**
     * The three stages for {@code source}, a vertex stage whose mesh inputs are plain {@code in} declarations, which may
     * stand inside preprocessor conditions. Every stage keeps those conditions, so an input exists in each exactly when
     * the original declares it.
     */
    static String vertex(String source) {
        source = "#ifdef terrainContactFlag\nin float a_tessFixed;\n#endif\n" + source;
        Map<String, String> inputs = new LinkedHashMap<>();
        StringBuilder pass = new StringBuilder(), control = new StringBuilder(), evaluation = new StringBuilder();
        boolean renamed = false;
        for (String line : source.split("\\R", -1)) {
            Matcher input = INPUT.matcher(line);
            if (input.matches()) {
                String type = input.group(1), name = input.group(2);
                String define = "#define TESS_" + name + "\n";
                if (!carried(name)) {
                    inputs.putIfAbsent(name, type);
                    pass.append("in ").append(type).append(' ').append(name).append(";\nout ").append(type)
                          .append(" vs_").append(name).append(";\n").append(define);
                    control.append("in ").append(type).append(" vs_").append(name).append("[];\nout ").append(type)
                          .append(" tc_").append(name).append("[];\n").append(define);
                    evaluation.append("in ").append(type).append(" tc_").append(name).append("[];\n");
                }
                // The original stage reads its inputs as before: as globals the evaluation stage fills in.
                evaluation.append(type).append(' ').append(name).append(";\n").append(define);
            } else if (DIRECTIVE.matcher(line).matches()) {
                pass.append(line).append('\n');
                control.append(line).append('\n');
                evaluation.append(line).append('\n');
            } else {
                if (!renamed && line.contains("void main()")) {
                    line = line.replace("void main()", "void tessVertex()");
                    renamed = true;
                }
                evaluation.append(line).append('\n');
            }
        }
        if (!renamed) { throw new IllegalArgumentException("Tessellation needs the vertex stage's main"); }
        StringBuilder copies = new StringBuilder(), interpolation = new StringBuilder();
        for (var entry : inputs.entrySet()) {
            String name = entry.getKey();
            copies.append("#ifdef TESS_").append(name).append("\n    OUT_").append(name).append(" = IN_").append(name)
                  .append(";\n#endif\n");
            interpolation.append("#ifdef TESS_").append(name).append("\n    ").append(name)
                  .append(" = gl_TessCoord.x * tc_").append(name).append("[0] + gl_TessCoord.y * tc_").append(name)
                  .append("[1] + gl_TessCoord.z * tc_").append(name).append("[2];\n#endif\n");
        }
        String shape = GpuShaderSource.read("tessellation-shape.glsl");
        String passCopies = copies.toString().replaceAll("OUT_(\\w+)", "vs_$1").replaceAll("IN_(\\w+)", "$1");
        String controlCopies = copies.toString().replaceAll("OUT_(\\w+)", "tc_$1[gl_InvocationID]")
              .replaceAll("IN_(\\w+)", "vs_$1[gl_InvocationID]");
        return """
              in vec3 a_position;
              in vec3 a_normal;
              in vec4 a_color;
              out vec3 vs_position;
              out vec3 vs_normal;
              out vec4 vs_color;
              out float vs_shape;
              """ + pass + shape + """
              void main() {
                  vs_position = a_position;
                  // A zero normal stays zero: its edges keep one segment and their chords (tessellation-*.glsl).
                  vs_normal = dot(a_normal, a_normal) > 0.0 ? normalize(a_normal) : vec3(0.0);
                  vs_color = a_color;
              #ifdef TESS_a_tessColor
                  vs_shape = tessShape(a_tessColor, a_tessUV);
              #elif defined(TESS_a_texCoord0)
                  vs_shape = tessShape(a_color, a_texCoord0);
              #else
                  vs_shape = 0.0;
              #endif
              #ifdef TESS_a_tessFixed
                  vs_shape *= 1.0 - a_tessFixed;
              #endif
              """ + passCopies + "}\n"
              + CONTROL + "\n" + """
              layout(vertices = 3) out;
              in vec3 vs_position[];
              in vec3 vs_normal[];
              in vec4 vs_color[];
              in float vs_shape[];
              out vec3 tc_position[];
              out vec3 tc_normal[];
              out vec4 tc_color[];
              out float tc_shape[];
              """ + control + "const float TESS_BULGE = " + BoardRelief.metres(BULGE_METRES) + ";\n"
              + GpuShaderSource.read("tessellation-control.glsl") + """
              void main() {
                  tc_position[gl_InvocationID] = vs_position[gl_InvocationID];
                  tc_normal[gl_InvocationID] = vs_normal[gl_InvocationID];
                  tc_color[gl_InvocationID] = vs_color[gl_InvocationID];
                  tc_shape[gl_InvocationID] = vs_shape[gl_InvocationID];
              """ + controlCopies + """
                  if (gl_InvocationID == 0) { tessellationLevels(); }
              }
              """
              + EVALUATION + "\n" + """
              layout(triangles, equal_spacing, ccw) in;
              in vec3 tc_position[];
              in vec3 tc_normal[];
              in vec4 tc_color[];
              in float tc_shape[];
              """ + evaluation + GpuShaderSource.read("tessellation-evaluation.glsl") + """
              void main() {
                  vec3 surface = phongPoint();
              #ifdef TESS_a_position
                  a_position = surface;
              #endif
              #ifdef TESS_a_normal
                  a_normal = phongNormal();
              #endif
              #ifdef TESS_a_color
                  a_color = gl_TessCoord.x * tc_color[0] + gl_TessCoord.y * tc_color[1] + gl_TessCoord.z * tc_color[2];
              #endif
              """ + interpolation + """
              #ifdef TESS_a_tessLift
                  a_position.z += a_tessLift;
              #endif
                  tessVertex();
              }
              """;
    }

    /** The inputs every stage carries itself: the patch's shape reads them (tessellation-*.glsl). */
    private static boolean carried(String name) {
        return name.equals("a_position") || name.equals("a_normal") || name.equals("a_color");
    }

    /** The vertex, control and evaluation stages of {@code source}; only the vertex stage when it has no others. */
    static String[] stages(String source) {
        int control = source.indexOf(CONTROL);
        if (control < 0) { return new String[] { source }; }
        int evaluation = source.indexOf(EVALUATION, control);
        if (evaluation < 0) { throw new IllegalArgumentException("A tessellation control stage without its evaluation stage"); }
        return new String[] { source.substring(0, control), source.substring(control + CONTROL.length(), evaluation),
              source.substring(evaluation + EVALUATION.length()) };
    }

    /** Remembers a linked program as tessellated: its draws are patches. */
    static void tessellated(ShaderProgram program) { PROGRAMS.add(program); }

    private static boolean tessellates(ShaderProgram program) { return PROGRAMS.contains(program); }

    /** Draws a part with a program, as patches when it tessellates. */
    static void render(MeshPart part, ShaderProgram program) {
        if (tessellates(program)) { part.mesh.render(program, GL40.GL_PATCHES, part.offset, part.size); }
        else { part.render(program); }
    }

    /** Draws a renderable through {@code draw} (its shader's render) as patches. */
    static void render(Renderable renderable, Runnable draw) {
        int primitive = renderable.meshPart.primitiveType;
        renderable.meshPart.primitiveType = GL40.GL_PATCHES;
        try { draw.run(); }
        finally { renderable.meshPart.primitiveType = primitive; }
    }

    /**
     * The control stage's inputs: the pass's camera with the part's placement, and its target's size in pixels, so the
     * colour pass and its depth twin split by what the view resolves.
     */
    static void register(BaseShader shader) {
        shader.register("u_tessView", new BaseShader.LocalSetter() {
            @Override
            public void set(BaseShader target, int id, Renderable renderable, Attributes attributes) {
                target.set(id, VIEW.set(target.camera.combined).mul(renderable.worldTransform));
            }
        });
        shader.register("u_tessViewport", new BaseShader.GlobalSetter() {
            @Override
            public void set(BaseShader target, int id, Renderable renderable, Attributes attributes) {
                VIEWPORT.clear();
                Gdx.gl.glGetIntegerv(GL20.GL_VIEWPORT, VIEWPORT);
                target.set(id, (float) VIEWPORT.get(2), (float) VIEWPORT.get(3));
            }
        });
    }
}
