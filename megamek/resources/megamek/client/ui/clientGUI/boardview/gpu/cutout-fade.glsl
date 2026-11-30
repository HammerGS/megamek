// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// Cutouts that follow their albedo's alpha (GpuModelMaterial#fade): the texels solid here draw first and hide what lies
// behind them; the faded ones then blend over the finished scene (GpuCutoutFade), in any order.
#if defined(blendedFlag) && defined(alphaTestFlag) && defined(modelSurfaceFlag) && defined(diffuseTextureFlag)
#define cutoutFadeFlag
uniform float u_modelFade;        // 0 a plain cutout, 1 its solid texels, 2 its faded texels
uniform vec2 u_modelFadeDepth;    // the nearest depth in view, and the weight lost per unit of depth beyond it
uniform float u_modelFadeSide;    // 1 while glass in view splits the faded texels (GpuCutoutFade#split); else 0
uniform sampler2D u_modelFadeGlass;
layout(location = 1) out float fadeOpticalDepth;
// While glass splits them, the sums of the faded texels in front of the nearest glass, laid over the scene after it.
layout(location = 2) out vec4 fadeFrontColour;
layout(location = 3) out float fadeFrontOpticalDepth;

// Up close only what the texture holds as solid hides what's behind. Minified, filtering leaves few texels fully opaque,
// so the file's own cutoff decides, or crowns would lose all occlusion.
float cutoutFadeCut(float cutoff, vec2 uv) {
    if (u_modelFade < .5 || u_modelFade > 1.5) { return cutoff; }
    vec2 texels = vec2(textureSize(u_diffuseTexture, 0));
    vec2 acrossX = dFdx(uv) * texels, acrossY = dFdy(uv) * texels;
    float mip = .5 * log2(max(max(dot(acrossX, acrossX), dot(acrossY, acrossY)), 1e-6));
    return mix(.98, cutoff, smoothstep(1.0, 4.0, mip));
}

// A faded texel's share of the pixel's sums. What lets the background through multiplies, so its logarithm adds: each layer
// makes the pixel more opaque, whatever the order. Colours average by alpha, nearer layers counting more.
void cutoutFadeWrite(inout vec4 colour) {
    if (u_modelFade < 1.5) { return; }
    float alpha = min(colour.a, .999);
    float behind = clamp((gl_FragCoord.z - u_modelFadeDepth.x) * u_modelFadeDepth.y, 0.0, 20.0);
    float weight = alpha * exp(8.0 - behind);
    fadeOpticalDepth = -log(1.0 - alpha);
    colour = vec4(colour.rgb * weight, weight);
}

// While glass splits them, a faded texel in front of the nearest glass leaves the sums for those of its own; each adds
// an exact zero to the other. Called on the finished colour, in the scene's storage units (GpuSceneRadiance#fragment).
void cutoutFadeSplit(inout vec4 colour) {
    if (u_modelFade < 1.5 || u_modelFadeSide == 0.0) { return; }
    bool front = !(gl_FragCoord.z > texelFetch(u_modelFadeGlass, ivec2(gl_FragCoord.xy), 0).r);
    fadeFrontColour = front ? colour : vec4(0.0);
    fadeFrontOpticalDepth = front ? fadeOpticalDepth : 0.0;
    colour = front ? vec4(0.0) : colour;
    fadeOpticalDepth = front ? 0.0 : fadeOpticalDepth;
}
#endif
