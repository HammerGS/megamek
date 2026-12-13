/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import com.badlogic.gdx.graphics.Camera;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.glutils.ShaderProgram;
import com.badlogic.gdx.utils.Disposable;
import megamek.client.ui.clientGUI.boardview.BoardFieldOfView;

/** One texel per hex, containing shared visibility results rather than painted board artwork. */
final class GpuFieldOfView implements Disposable {
    enum Style {
        DIMMED("Dimmed"), GRAYSCALE("Grayscale"), FOG_OF_WAR("Fog of war");

        final String label;

        Style(String label) {
            this.label = label;
        }
    }

    /** Outside visual LOS, unless a known sensor range also excludes the hex. */
    static final Style FOV_STYLE = Style.DIMMED;
    static final float FOV_DARKNESS = 0.65f;
    /** Artwork desaturation before shading: 0 keeps the original colors, 1 uses their luminance. */
    static final float DIMMED_DESATURATION = 0.25f;

    /** Outside both visual LOS and sensor coverage. */
    static final Style SENSOR_STYLE = Style.FOG_OF_WAR;
    static final float SENSOR_DARKNESS = 0.25f;

    private Style fovStyle = FOV_STYLE;
    private float fovDarkness = FOV_DARKNESS;
    /** The least opacity of the shading outside LOS, while an overlay asks for it to stand out; 0 otherwise. */
    private float fovFloor;
    private Style sensorStyle = SENSOR_STYLE;
    private float sensorDarkness = SENSOR_DARKNESS;
    private BoardFieldOfView previous = BoardFieldOfView.EMPTY;
    private final float[] uniformValues = new float[3];
    private Texture mask;
    private boolean active;
    private long uploads;

    /** Render-thread opacity multipliers and styles; changes reuse the current visibility mask. */
    void configure(Style fovStyle, float fovDarkness, Style sensorStyle, float sensorDarkness) {
        this.fovStyle = fovStyle;
        this.fovDarkness = fovDarkness;
        this.sensorStyle = sensorStyle;
        this.sensorDarkness = sensorDarkness;
    }

    /** Raises the shading outside LOS to at least {@code floor} opacity (deployment's LOS overlay); 0 leaves it. */
    void emphasize(float floor) {
        fovFloor = floor;
    }

    static float emphasis(GpuHud hud) {
        return hud.deploymentOverlay() == GpuHudState.DeployOverlay.DAMAGE ? .8f : 0;
    }

    static boolean sameMask(BoardFieldOfView a, BoardFieldOfView b) {
        return a.width() == b.width() && a.height() == b.height() && a.hexes().equals(b.hexes());
    }

    /** Low bits classify LOS, bit 3 marks a distance-ring tint and bit 4 is outside sensor range. */
    static int rgba(BoardFieldOfView.Hex hex) {
        int state = hex.visibility().ordinal();
        if (hex.visibility() == BoardFieldOfView.Visibility.VISIBLE && (hex.tint() >>> 24) != 0) { state |= 8; }
        if (hex.outsideSensorRange()) { state |= 16; }
        return (hex.tint() << 8) | state;
    }

    void update(BoardFieldOfView next) {
        if (previous == next) {
            return;
        }
        boolean unchanged = sameMask(previous, next);
        previous = next;
        // Preference changes update uniforms, without allocating pixels or uploading an identical mask.
        if (unchanged) {
            return;
        }
        active = next.active();
        if (!active) {
            return;
        }
        Pixmap pixels = new Pixmap(next.width(), next.height(), Pixmap.Format.RGBA8888);
        try {
            pixels.setBlending(Pixmap.Blending.None);
            for (int x = 0; x < next.width(); x++) {
                for (int y = 0; y < next.height(); y++) {
                    pixels.drawPixel(x, y, rgba(next.hexes().get(x * next.height() + y)));
                }
            }
            if (mask == null || mask.getWidth() != next.width() || mask.getHeight() != next.height()) {
                if (mask != null) {
                    mask.dispose();
                }
                mask = new Texture(pixels);
                mask.setFilter(Texture.TextureFilter.Nearest, Texture.TextureFilter.Nearest);
                mask.setWrap(Texture.TextureWrap.ClampToEdge, Texture.TextureWrap.ClampToEdge);
            } else {
                mask.draw(pixels, 0, 0);
            }
            uploads++;
        } finally {
            pixels.dispose();
        }
    }

    boolean active() {
        return active;
    }

    long uploads() {
        return uploads;
    }

    void bind(ShaderProgram shader, Camera camera) {
        bindMask(shader, camera);
        shader.setUniformf("u_fovOptions", previous.highlightAlpha() / 255f, previous.spotting() ? 1 : 0);
        shader.setUniformf("u_dimmedDesaturation", DIMMED_DESATURATION);
        shader.setUniformf("u_fovEdge", edge(camera));
    }

    static float edge(Camera camera) {
        float pixel = BoardCamera.worldUnitsPerPixel(camera) / BoardGeometry.height();
        return Math.max(0.004f, Math.min(0.04f, pixel * 1.5f));
    }

    /** Source opacity for camera glow uses the same visibility mask without tactical border/tint uniforms. */
    void bindMask(ShaderProgram shader, Camera camera) {
        mask.bind(3);
        shader.setUniformi("u_fov", 3);
        shader.setUniformf("u_fovSize", previous.width(), previous.height());
        shader.setUniformf("u_fovHexSize", BoardGeometry.width(), BoardGeometry.height());
        shader.setUniformMatrix("u_fovInverseView", camera.invProjectionView);
        bindEffect(shader, "u_fovEffect", fovStyle, fovDarkness, fovFloor);
        bindEffect(shader, "u_sensorEffect", sensorStyle, sensorDarkness, 0);
    }

    private void bindEffect(ShaderProgram shader, String uniform, Style style, float darkness, float floor) {
        effect(uniformValues, 0, previous, style, darkness, floor);
        shader.setUniformf(uniform, uniformValues[0], uniformValues[1], uniformValues[2]);
    }

    static void effect(float[] result, int offset, BoardFieldOfView field, Style style, float darkness, float floor) {
        result[offset] = field.darken() ? Math.max(floor, field.darkenAlpha() / 255f * darkness) : 0;
        // GPU styles are explicit: the grayscale preference must not override Dimmed. An emphasized
        // shading (deployment's LOS overlay) also drains the colour, so the hexes in sight stand apart.
        result[offset + 1] = (style == Style.GRAYSCALE || floor > 0) && field.darken() ? 1 : 0;
        result[offset + 2] = style == Style.FOG_OF_WAR ? 1 : 0;
    }

    @Override
    public void dispose() {
        if (mask != null) {
            mask.dispose();
            mask = null;
        }
        previous = BoardFieldOfView.EMPTY;
        active = false;
    }
}
