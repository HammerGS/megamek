// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// The crops (BoardFields): wheat and maize. Their plants (terrain-grass.glsl) and the ground they fade into
// (terrain-biome.glsl) take their colours from here. Colours are linear; a tone picks within each part's range.
// GpuBiomeVegetation.cropSource defines the plants' mean height in levels, CROP_HEIGHT; a hex's width in metres,
// CROP_HEX_METRES; and the projected pixels per hex below which their plants thin out, CROP_KEEP, wheat's in x and
// maize's in y, and over which they fade into the ground, CROP_FADE.

// Where a wheat stalk's ear begins and ends up the stalk.
const vec2 WHEAT_EAR = vec2(.81, .97);

vec3 cropStalk(bool maize, float tone) {
    return maize ? mix(toLinear(vec3(.40, .48, .22)), toLinear(vec3(.50, .56, .28)), tone)
          : mix(toLinear(vec3(.52, .44, .26)), toLinear(vec3(.64, .55, .33)), tone);
}

// A maize leaf, yellowing toward its tip (0 at its node, 1 at its tip).
vec3 cropLeaf(float tone, float tip) {
    return mix(mix(toLinear(vec3(.33, .45, .17)), toLinear(vec3(.46, .55, .25)), tone), toLinear(vec3(.62, .58, .28)),
          smoothstep(.7, 1.0, tip) * .6);
}

// Wheat's ear; maize's tassel.
vec3 cropHead(bool maize, float tone) {
    return maize ? mix(toLinear(vec3(.58, .48, .30)), toLinear(vec3(.70, .58, .36)), tone)
          : mix(toLinear(vec3(.66, .55, .32)), toLinear(vec3(.80, .68, .42)), tone);
}

// The tilled earth between a field's plants (terrain-biome.glsl).
vec3 cropEarth(float tone) { return mix(toLinear(vec3(.20, .14, .075)), toLinear(vec3(.33, .255, .14)), tone); }

// A stand's mean colour from above once its plants are a pixel or less (terrain-biome.glsl): maize's leaves, darker
// between the rows, with a few specks of tassel; wheat's ears over its stalks and the shadowed earth between them, which
// shows less as the view leaves the vertical.
vec3 cropCanopy(bool maize, float tone, float tilt) {
    return maize ? mix(cropLeaf(tone, .3) * .86, cropHead(true, tone), .04)
          : mix(mix(toLinear(vec3(.15, .11, .06)), cropStalk(false, tone) * .62, mix(.3, .6, tilt)), cropHead(false, tone),
                .27);
}

// The share of a field's plants standing at this projected size: all of them above CROP_KEEP, fewer as they shrink,
// each survivor widening by as much (terrain-grass.glsl) so that the stand keeps its cover.
float cropShare(bool maize, float pixels) { return clamp(pixels / (maize ? CROP_KEEP.y : CROP_KEEP.x), .001, 1.0); }

// The terrain's detail scale (BoardSwitch.DETAIL_SCALE, at least 1): it takes each detail level at this many times the
// hex's size. A program whose owner sets none reads 0, which counts as 1.
#ifndef VK_BOARD
uniform float u_detailScale;
#endif

// How many of a field's plants stand as they fade into the ground's crop colour (terrain-biome.glsl).
float cropPlants(float pixels) {
    pixels /= max(u_detailScale, 1.0); // They stand on the detail levels it takes at larger hexes (TerrainLod.select).
    return smoothstep(CROP_FADE.x, CROP_FADE.y, pixels);
}

// BoardFields in GLSL: the field code of the parcel at p (metres), and the metres from p to that parcel's nearest edge.
float fieldStripEdge(int strip) { return 90.0 * (float(strip) + .5 * (biomeHash(ivec2(strip * 7 + 3, 41)) - .5)); }
float fieldCutEdge(int strip, int cut, float spacing) {
    return spacing * (float(cut) + .5 * (biomeHash(ivec2(strip * 5 + 2, cut * 3 - 7)) - .5));
}
int fieldParcel(vec2 p, out float edge) {
    int strip = int(floor(p.x / 90.0));
    if (p.x < fieldStripEdge(strip)) strip--;
    else if (p.x >= fieldStripEdge(strip + 1)) strip++;
    float normalX = biomeHash(ivec2(strip * 5 - 2, 17)) < .5 ? -.5 : .5;
    float spacing = 75.0 * (.75 + .5 * biomeHash(ivec2(strip * 3 - 1, 9)));
    float c = p.x * normalX + p.y * .8660254;
    int cut = int(floor(c / spacing));
    if (c < fieldCutEdge(strip, cut, spacing)) cut--;
    else if (c >= fieldCutEdge(strip, cut + 1, spacing)) cut++;
    edge = min(min(p.x - fieldStripEdge(strip), fieldStripEdge(strip + 1) - p.x),
          min(c - fieldCutEdge(strip, cut, spacing), fieldCutEdge(strip, cut + 1, spacing) - c));
    float pick = biomeHash(ivec2(strip * 13 + 1, cut * 7 - 3));
    int crop = pick < .5 ? 0 : 1;
    return crop | (biomeHash(ivec2(strip * 3 + 11, cut * 5 + 1)) < .5 ? 0 : normalX > 0.0 ? 1 : 2) << 1;
}
