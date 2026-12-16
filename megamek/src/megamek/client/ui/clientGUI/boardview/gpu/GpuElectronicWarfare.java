/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.Camera;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g3d.Material;
import com.badlogic.gdx.graphics.g3d.ModelBatch;
import com.badlogic.gdx.graphics.g3d.Renderable;
import com.badlogic.gdx.graphics.g3d.Shader;
import com.badlogic.gdx.graphics.g3d.attributes.BlendingAttribute;
import com.badlogic.gdx.graphics.g3d.utils.RenderContext;
import com.badlogic.gdx.graphics.glutils.ShaderProgram;
import com.badlogic.gdx.utils.Disposable;
import jakarta.annotation.Nullable;
import megamek.client.ui.clientGUI.boardview.BoardElectronicWarfare;
import megamek.client.ui.gdx.UiTheme;
import megamek.common.board.Coords;
import megamek.common.board.HexTile;
import megamek.common.units.Entity;

/**
 * The board's E(C)CM, one pass for both views (b11 design section 5). The 3D view shows faint ticks at the middle of
 * each field's edges; hovering or selecting an emitter opens its field: its outline, the hatch where it jams the
 * player's units, and a glow wave from the unit to the field's border that lights only the hexes no other field covers.
 * The Tactical View draws every outline (solid ECM, dashed ECCM) and the hatch on every jammed hex, as its Overlays
 * panel's Fields and Jamming settings choose; with Fields off it shows the 3D view's ticks and opens a field as the 3D
 * view does. Lines are mint for own and allied fields, coral for the enemy's.
 * <p>
 * It drapes over the terrain carriers of {@link GpuHexSurface}, one draw per covered chunk, and reads one texel per hex,
 * uploaded only when the snapshot or the open field changes; each frame sets uniforms only. The bits come from
 * {@link BoardElectronicWarfare}: it decides no rule. GL thread only; owned by GpuTactical.
 */
final class GpuElectronicWarfare implements Disposable {
    /** Whether the open field pulses; the Tuning panel switches it while the board runs. */
    static final boolean PULSE = true;
    /** The pulse's brightness; 0 shows none. */
    static final float PULSE_INTENSITY = 1;
    /** Seconds of the one pulse a field sends when it opens: the wave crosses the field in 78 % of it, then flashes. */
    static final float PULSE_DURATION = 1.85f;
    /** The pulse glows in the side colour with this much more chroma: the pastel side colours vanish on pavement. */
    private static final float PULSE_CHROMA = 1.6f;
    static final Color OWN_PULSE = chroma(UiTheme.MINT, PULSE_CHROMA);
    static final Color ENEMY_PULSE = chroma(UiTheme.CORAL, PULSE_CHROMA);

    // The values in use: render-thread state that GpuBoardTuning's controls edit and its Defaults restores.
    static boolean pulse = PULSE;
    static float pulseIntensity = PULSE_INTENSITY;
    static float pulseDuration = PULSE_DURATION;

    /** The field shown in full, and whether the pointer opened it or the selection did. */
    record Open(BoardElectronicWarfare.Source source, boolean hovered) { }

    private final GpuHexSurface.Cache carriers = new GpuHexSurface.Cache();
    private final Material material = new Material(new BlendingAttribute(GL20.GL_SRC_ALPHA, GL20.GL_ONE_MINUS_SRC_ALPHA));
    private BoardScene scene;
    private State state = new State();
    private Texture cells;
    private Set<Coords> chunks = Set.of();
    private int tuning = -1;
    private boolean tacticalView;
    private boolean fieldsAll;
    private boolean hatchAll;
    private boolean fillAll;
    private FieldShader shader;

    /**
     * Follows the scene's snapshot and the pointer. {@code finished} is the terrain's surface function when the terrain
     * changed (or on the first update), else null; {@code hover} and {@code hoveredUnit} are the pointed hex and unit.
     * A field pulses once when it opens, whether the pointer or the selection opened it; hovering and selecting the
     * same unit keeps the one pulse. A field stays open until its pulse completes, unless the pointer or a new
     * selection opens another.
     */
    void update(BoardScene next, @Nullable Function<Coords, BoardTacticalGeometry.Surface> finished,
          @Nullable Coords hover, int hoveredUnit) {
        boolean changed = state.update(Gdx.gl30 == null ? BoardElectronicWarfare.EMPTY : State.shown(next),
              next.selectedId(), hover, hoveredUnit);
        boolean reset = scene == null || scene.boardId() != next.boardId() || scene.width() != next.width()
              || scene.height() != next.height() || tuning != BoardGeometry.revision();
        if (reset) { carriers.clear(); }
        if (reset || finished != null) {
            carriers.update(next, finished != null ? finished : BoardTacticalGeometry.surfaces(next), null);
        }
        scene = next;
        tuning = BoardGeometry.revision();
        if (changed || reset) { upload(); }
    }

    /**
     * The open field: the hovered unit's, else the one emitted from the hovered hex, else the selected unit's. Fields
     * without a unit (chaff, mines) and fields TacOps ECCM negated never open.
     */
    static @Nullable Open open(BoardElectronicWarfare warfare, int hoveredUnit, @Nullable Coords hover, int selectedUnit) {
        BoardElectronicWarfare.Source onHex = null, chosen = null;
        for (BoardElectronicWarfare.Source source : warfare.sources()) {
            if (source.entityId() == Entity.NONE || source.suppressed()) { continue; }
            if (source.entityId() == hoveredUnit) { return new Open(source, true); }
            if (onHex == null && source.position().equals(hover)) { onHex = source; }
            if (chosen == null && source.entityId() == selectedUnit) { chosen = source; }
        }
        return onHex != null ? new Open(onHex, true) : chosen == null ? null : new Open(chosen, false);
    }

    /**
     * One RGBA texel per hex, in column order: the coverage bits, the number of sources (the pulse lights only 1),
     * and whether the hex lies in the open field.
     */
    static int[] texels(BoardElectronicWarfare warfare, @Nullable BoardElectronicWarfare.Source open) {
        int[] texels = new int[warfare.hexes().size()];
        for (int x = 0; x < warfare.width(); x++) {
            for (int y = 0; y < warfare.height(); y++) {
                int hex = warfare.hexes().get(x * warfare.height() + y);
                boolean inside = open != null && open.hexes().contains(new Coords(x, y));
                texels[x * warfare.height() + y] = (hex & 63) << 24
                      | Math.min(255, BoardElectronicWarfare.count(hex)) << 16 | (inside ? 255 : 0) << 8 | 255;
            }
        }
        return texels;
    }

    /** Seconds into the open field's pulse, or -1 when nothing pulses or the pulse completed. */
    float pulseTime() {
        return state.pulseTime();
    }

    @Nullable Open opened() {
        return state.opened();
    }

    /**
     * The snapshot shown, the field open in full and its pulse clock: what both boards draw. Render thread only.
     */
    static final class State {
        private static final Coords ORIGIN = new Coords(0, 0);
        private BoardElectronicWarfare shown = BoardElectronicWarfare.EMPTY;
        private Open open;
        private float border;
        private int selected = Entity.NONE;
        private float pulseClock;

        /** The scene's snapshot, or none when it does not match the board (a board switch in flight). */
        static BoardElectronicWarfare shown(BoardScene scene) {
            BoardElectronicWarfare warfare = scene.electronicWarfare();
            return warfare.width() != scene.width() || warfare.height() != scene.height()
                  ? BoardElectronicWarfare.EMPTY : warfare;
        }

        /**
         * Follows the snapshot, the selection and the pointer, as {@link GpuElectronicWarfare#update} describes;
         * true when the shown snapshot or the open field changed.
         */
        boolean update(BoardElectronicWarfare warfare, int selectedUnit, @Nullable Coords hover, int hoveredUnit) {
            boolean selectionChanged = selectedUnit != selected;
            selected = selectedUnit;
            Open opened = open(warfare, hoveredUnit, hover, selected);
            if (pulseTime() >= 0 && (opened == null || !opened.hovered() && !selectionChanged)
                  && warfare.sources().contains(open.source())) {
                opened = open;
            }
            if (opened != null && (open == null || !open.source().equals(opened.source()))) {
                pulseClock = 0;
            }
            if (warfare == shown && Objects.equals(opened, open)) { return false; }
            shown = warfare;
            open = opened;
            border = open == null ? 0 : open.source().hexes().stream()
                  .mapToInt(coords -> coords.distance(open.source().position())).max().orElse(0) + .5f;
            return true;
        }

        void advance(float deltaSeconds) {
            pulseClock += Math.min(Math.max(deltaSeconds, 0), .1f);
        }

        float pulseTime() {
            return open == null || !pulse || pulseIntensity <= 0 || pulseClock >= pulseDuration ? -1 : pulseClock;
        }

        @Nullable Open opened() {
            return open;
        }

        BoardElectronicWarfare shown() {
            return shown;
        }

        int[] texels() {
            return GpuElectronicWarfare.texels(shown, open == null ? null : open.source());
        }

        /** The open field's edge, in hexes from its source. */
        float border() {
            return border;
        }

        /** The kinds the open field draws in full: its side's ECM and ECCM bits. */
        int openKinds() {
            if (open == null) { return 0; }
            var source = open.source();
            int ecm = source.own() ? BoardElectronicWarfare.OWN_ECM : BoardElectronicWarfare.ENEMY_ECM;
            int eccm = source.own() ? BoardElectronicWarfare.OWN_ECCM : BoardElectronicWarfare.ENEMY_ECCM;
            return (source.ecm() ? ecm : 0) | (source.eccm() ? eccm : 0);
        }

        /** The pulse's origin: the open source's hex centre, in board pixels (y down), or the origin's when none. */
        float centreX() {
            return HexTile.centerX(open == null ? ORIGIN : open.source().position(), BoardGeometry.TILE_WIDTH);
        }

        float centreY() {
            return -HexTile.centerY(open == null ? ORIGIN : open.source().position(), BoardGeometry.TILE_HEIGHT);
        }

        /** Whether the open field is the player's or an ally's, whose pulse glows mint rather than coral. */
        boolean ownPulse() {
            return open != null && open.source().own();
        }
    }

    private void upload() {
        if (cells != null) { cells.dispose(); }
        cells = null;
        chunks = Set.of();
        BoardElectronicWarfare shown = state.shown();
        if (shown.hexes().isEmpty()) {
            carriers.retain(chunks);
            return;
        }
        int[] texels = state.texels();
        Pixmap pixels = new Pixmap(shown.width(), shown.height(), Pixmap.Format.RGBA8888);
        Set<Coords> covered = new LinkedHashSet<>();
        try {
            pixels.setBlending(Pixmap.Blending.None);
            for (int x = 0; x < shown.width(); x++) {
                for (int y = 0; y < shown.height(); y++) {
                    int texel = texels[x * shown.height() + y];
                    pixels.drawPixel(x, y, texel);
                    if (texel >>> 24 != 0) {
                        covered.add(new Coords(x / GpuTerrain.CHUNK_SIZE, y / GpuTerrain.CHUNK_SIZE));
                    }
                }
            }
            carriers.retain(covered);
            if (covered.isEmpty()) { return; }
            cells = new Texture(pixels);
            cells.setFilter(Texture.TextureFilter.Nearest, Texture.TextureFilter.Nearest);
            chunks = covered;
        } finally {
            pixels.dispose();
        }
    }

    /**
     * Advances the pulse clock and submits the covered chunks in view. {@code fields} outlines every field, in either
     * view; in the Tactical View ({@code tactical}) {@code hatch} hatches every jammed hex, not only the open field's.
     * {@code fill} (deployment's ECM overlay) also tints every covered hex in its side's colour and hatches every
     * jammed hex in either view, so the fields read at a glance.
     */
    void submit(ModelBatch batch, Camera camera, float deltaSeconds, boolean tactical, boolean fields, boolean hatch,
          boolean fill) {
        state.advance(deltaSeconds);
        fillAll = fill;
        if (cells == null) { return; }
        prepare();
        tacticalView = tactical;
        fieldsAll = fields;
        hatchAll = hatch;
        carriers.submit(batch, camera, shader, material, this, chunks);
    }

    boolean active() {
        return cells != null;
    }

    /** The colour with its chroma scaled about its luminance, clamped. */
    static Color chroma(Color color, float factor) {
        float luma = .2126f * color.r + .7152f * color.g + .0722f * color.b;
        return new Color(Math.min(1, Math.max(0, luma + (color.r - luma) * factor)),
              Math.min(1, Math.max(0, luma + (color.g - luma) * factor)),
              Math.min(1, Math.max(0, luma + (color.b - luma) * factor)), 1);
    }

    /** Uses the same transparent sorting and GL-state owner as the hex masks and tactical pages. */
    private final class FieldShader implements Shader {
        private ShaderProgram program;

        FieldShader() {
            program = GpuShaderManager.program(() -> GpuGlsl.compile("GPU electronic warfare",
                  GpuShaderSource.read("ecm-field.vert"), GpuShaderSource.read("ecm-field.frag")), next -> program = next);
        }

        @Override
        public void init() { }

        @Override
        public void begin(Camera camera, RenderContext context) {
            program.bind();
            program.setUniformMatrix("u_projTrans", camera.combined);
            program.setUniformf("u_board", scene.width(), scene.height(), BoardGeometry.TILE_WIDTH, BoardGeometry.TILE_HEIGHT);
            program.setUniformf("u_hexScale", BoardGeometry.hexScale());
            program.setUniformi("u_cells", context.textureBinder.bind(cells));
            program.setUniformi("u_tactical", tacticalView ? 1 : 0);
            program.setUniformi("u_fieldsAll", fieldsAll ? 1 : 0);
            program.setUniformi("u_hatchAll", hatchAll ? 1 : 0);
            program.setUniformi("u_fill", fillAll ? 1 : 0);
            program.setUniformi("u_openKinds", state.openKinds());
            program.setUniformf("u_strength", state.shown().strength() / 128f);
            program.setUniformf("u_pulseCentre", state.centreX(), state.centreY());
            program.setUniformf("u_pulseBorder", state.border());
            program.setUniformf("u_pulseTime", state.pulseTime());
            program.setUniformf("u_pulseDuration", pulseDuration);
            Color glow = state.ownPulse() ? OWN_PULSE : ENEMY_PULSE;
            program.setUniformf("u_pulseColour", glow.r, glow.g, glow.b, pulseIntensity);
            program.setUniformf("u_own", UiTheme.MINT.r, UiTheme.MINT.g, UiTheme.MINT.b);
            program.setUniformf("u_enemy", UiTheme.CORAL.r, UiTheme.CORAL.g, UiTheme.CORAL.b);
            context.setDepthTest(GL20.GL_LEQUAL, 0, GpuTactical.COPLANAR_DEPTH_FAR);
            context.setDepthMask(false);
            context.setCullFace(GL20.GL_NONE);
            context.setBlending(true, GL20.GL_SRC_ALPHA, GL20.GL_ONE_MINUS_SRC_ALPHA);
        }

        @Override
        public void render(Renderable renderable) {
            renderable.meshPart.render(program);
        }

        @Override
        public void end() { }

        @Override
        public boolean canRender(Renderable renderable) { return renderable.shader == this; }

        @Override
        public int compareTo(Shader other) { return 0; }

        @Override
        public void dispose() { GpuShaderManager.dispose(program); }
    }

    void prepare() {
        if (shader == null) { shader = new FieldShader(); }
    }

    @Override
    public void dispose() {
        if (cells != null) { cells.dispose(); }
        cells = null;
        chunks = Set.of();
        carriers.dispose();
        if (shader != null) { shader.dispose(); }
        shader = null;
        scene = null;
        state = new State();
    }
}
