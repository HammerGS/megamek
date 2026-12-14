/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.Mesh;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.glutils.FrameBuffer;
import com.badlogic.gdx.graphics.glutils.ShaderProgram;
import com.badlogic.gdx.utils.Disposable;

/** One wind-advected transmission atlas for surface shadows and atmospheric shafts. GL-thread owned. */
final class GpuClouds implements Disposable {
    /** Maximum opacity of a cloud patch, interpolated from sparse cover to full overcast. */
    static final float MIN_SHADOW_STRENGTH = 0.45f;
    static final float MAX_SHADOW_STRENGTH = 0.75f;

    private ShaderProgram shadowShader;
    private final Texture noise;
    private final FrameBuffer shadow;
    private final Mesh quad;
    private final BoardClouds layer = new BoardClouds();
    private final GpuCloudShadow attribute;

    GpuClouds(Mesh quad) {
        this.quad = quad;
        shadowShader = GpuShaderManager.program(() -> GpuAtmosphere.shader("cloud-transmission.frag"), next -> shadowShader = next);
        try {
            noise = GpuAtmosphere.noise();
        } catch (RuntimeException failure) {
            GpuShaderManager.dispose(shadowShader);
            throw failure;
        }
        try {
            shadow = GpuAtmosphere.buffer(BoardClouds.SIZE, BoardClouds.SIZE, false);
        } catch (RuntimeException failure) {
            noise.dispose();
            GpuShaderManager.dispose(shadowShader);
            throw failure;
        }
        shadow.getColorBufferTexture().setFilter(Texture.TextureFilter.MipMapLinearLinear, Texture.TextureFilter.Linear);
        // Its levels exist from the start: under a clear sky nothing draws it (#update), and a texture that asks for
        // levels it lacks cannot be sampled, which macOS's driver reports of every unit it sits on.
        Gdx.gl.glGenerateMipmap(GL20.GL_TEXTURE_2D);
        attribute = new GpuCloudShadow(shadow.getColorBufferTexture(), layer.projection);
    }

    void update(BoardAtmosphere.Settings settings, BoardAtmosphere.Lighting lighting, BoardScene board, float delta,
          float strength) {
        update(settings, lighting, board, delta, strength, 0);
    }

    void update(BoardAtmosphere.Settings settings, BoardAtmosphere.Lighting lighting, BoardScene board, float delta,
          float strength, float seconds) {
        layer.configure(settings, lighting, board, strength);
        layer.advance(settings.effects(), delta, seconds);
        shadow.begin();
        GpuAtmosphere.screenState();
        shadowShader.bind();
        noise.bind(0);
        shadowShader.setUniformi("u_cloudNoise", 0);
        float[] p = layer.parameters;
        shadowShader.setUniformf("u_cloudBounds", p[0], p[1], p[2], p[3]);
        shadowShader.setUniformf("u_cloudWeather", p[4], p[5], p[6], p[7]);
        shadowShader.setUniformf("u_cloudLayer", p[8], p[9]);
        shadowShader.setUniformf("u_shadowStrength", p[10]);
        shadowShader.setUniformf("u_cloudOffset", p[12], p[13], p[14]);
        shadowShader.setUniformf("u_sunDirection", p[16], p[17], p[18]);
        quad.render(shadowShader, GL20.GL_TRIANGLES);
        shadow.end();
        shadow.getColorBufferTexture().bind(0);
        // Only reflection uses these levels; shadowTransmission explicitly samples the unchanged red LOD0.
        Gdx.gl.glGenerateMipmap(GL20.GL_TEXTURE_2D);
        Gdx.gl.glActiveTexture(GL20.GL_TEXTURE0);
    }

    GpuCloudShadow shadow() {
        return attribute;
    }

    float base() {
        return layer.parameters[8];
    }

    void bindShadow(ShaderProgram shader, int unit) {
        shader.setUniformf("u_cloudEnabled", attribute.enabled ? 1 : 0);
        attribute.texture.bind(unit);
        shader.setUniformi("u_cloudShadow", unit);
        shader.setUniformMatrix("u_cloudProjection", layer.projection);
    }


    @Override
    public void dispose() {
        shadow.dispose();
        noise.dispose();
        GpuShaderManager.dispose(shadowShader);
    }
}
