// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// Molten pools, rivers and falls. The current carries the rafts while the FFT supplies local convection.
#ifndef VK_BOARD
uniform float u_metre;
uniform float u_magmaTime; // gravity-scaled flow time, advanced once by the board's shared animation
uniform sampler2D u_magmaOcean; // shared inverse FFT: RG slope, BA horizontal displacement in metres
uniform float u_magmaOceanScale;
uniform vec3 u_magmaCrustLayers; // basalt colour, normal and relief in the same full-size arrays
#else
#define u_metre u_boardScale.z
#endif
// The molten pattern spans larger, readable rafts. Solid crust retains its authored 12 m repeat.
float magmaRepeatMetres() { return 24.0; }
// BoardFlow already slows lava to a quarter of water's speed. This keeps its ordinary reach near 2.4 m/s at 1g.
const float MAGMA_CURRENT_SPEED = 3.2;

vec2 magmaRelief(vec2 uv, vec2 dx, vec2 dy, vec4 surface, vec2 parallax) {
    return uv - parallax * (surface.r - .5);
}

// XY is the skin's slip relative to the melt, Z the amount of bank cooling. The hot layer keeps its
// authored spectrum. Raised slabs obscure that light, with the hottest seams visible in broken rock.
Volcanic magmaLayer(vec2 uv, vec2 dx, vec2 dy, vec3 eye, vec2 travel, vec3 skin) {
    uv -= travel / magmaTileMetres();
    Volcanic melt = magmaSample(uv, dx, dy, eye, true);
    vec2 cap = uv + skin.xy;
    // A broader, turned sample of the same relief groups the small fragments into drifting rafts.
    // Relative height leaves a uniform material unchanged. The basalt's own clefts split each raft.
    const mat2 plates = mat2(.385, .312, -.312, .385);
    float height = magmaTexel(MAGMA_SURFACE, plates * cap, plates * dx, plates * dy).r;
    const float scale = 1.82;
    vec2 p = cap * scale, du = dx * scale, dv = dy * scale;
    vec4 rock = magmaTexel(u_magmaCrustLayers.z, p, du, dv);
    float ridge = height - melt.surface.r;
    float thickness = max(ridge, 0.0) + .19 * skin.z - 1.05 * max(.80 - rock.r, 0.0);
    float solid = smoothstep(.018, .14, thickness);
    float cold = max(solid, .79 * smoothstep(.035, .21, -ridge));

    vec3 basalt = textureGrad(u_fullSizeColor, vec3(p, u_magmaCrustLayers.x), du, dv).rgb;
    melt.albedo *= 1.0 - smoothstep(.28, .56, melt.heat.x);
    melt.albedo = mix(melt.albedo, basalt * mix(.38, .86, skin.z), cold);
    if (u_normalMaps > .5) {
        vec3 grain = (magmaTexel(u_magmaCrustLayers.y, p, du, dv).rgb * 255.0 - 128.0) / 127.0;
        grain.xy *= scale;
        melt.normal = mix(melt.normal, grain, cold);
    }
    // A thin cooling film glows red before becoming opaque. Coverage never multiplies the source a second time.
    melt.emission *= mix(vec3(1.0), vec3(.28, .028, .026), smoothstep(0.0, .11, thickness)) * (1.0 - solid);
    melt.heat.x *= 1.0 - solid;
    melt.surface.r = max(height, melt.surface.r);
    melt.surface.b = mix(melt.surface.b, rock.b, cold);
    return melt;
}

// The field stores signed XY in sixteenths of a hex per second (GpuWaterShader.Field).
vec2 magmaCurrent(vec4 field) { return (field.ba * 255.0 - 128.0) / (127.0 * 16.0); }

mat3 magmaDomain(inout vec3 position) {
    // Two successive shears bend the source's long cooling rafts into irregular currents.
    // Their different wavelengths break up the visible tile grid. Each shear is invertible,
    // even at this strength: the texture bends without folding or adding material samples.
    vec2 phaseX = position.y * vec2(1.63, .57) + position.z * vec2(.41, 1.21) + vec2(.1, 2.7);
    vec2 slopeX = vec2(.30, .12) * cos(phaseX);
    position.x += dot(vec2(.30, .12), sin(phaseX));
    mat3 shearX = mat3(vec3(1.0, 0.0, 0.0), vec3(dot(slopeX, vec2(1.63, .57)), 1.0, 0.0),
          vec3(dot(slopeX, vec2(.41, 1.21)), 0.0, 1.0));
    vec2 phaseY = position.x * vec2(1.37, .63) + position.z * vec2(-.53, 1.07) + vec2(1.3, 3.1);
    vec2 slopeY = vec2(.25, .10) * cos(phaseY);
    position.y += dot(vec2(.25, .10), sin(phaseY));
    mat3 shearY = mat3(vec3(1.0, dot(slopeY, vec2(1.37, .63)), 0.0), vec3(0.0, 1.0, 0.0),
          vec3(0.0, dot(slopeY, vec2(-.53, 1.07)), 1.0));
    return shearY * shearX;
}

vec3 magmaDrift(vec3 face, vec2 current, float bank) {
    // The same bank/current field as water carries branches and bends in world XY. Keep that direction on
    // level reaches; gravity takes over on steep falls. Projection works on either side of a liquid sheet.
    vec3 velocity = vec3(current * (30.0 * MAGMA_CURRENT_SPEED), 0.0);
    velocity = (velocity - face * dot(velocity, face)) * bank;
    // Limit the slope acceleration in the board field before applying gravity on steep sheets.
    velocity *= min(1.0, 3.6 / max(length(velocity), .001));
    vec3 down = vec3(0.0, 0.0, -1.0) + face * face.z;
    return mix(velocity, down * 4.8, smoothstep(.05, .7, length(down)));
}

MagmaProjection magmaProjectionFor(vec3 world);
Volcanic magmaSurface(MagmaProjection projection, vec3 face, vec3 eye, vec3 travel, float bank, vec4 waves);

// One midpoint step follows a parcel around the bend. This reads the same static field as the surface
// and works in either time direction. The vertical component follows the sheet's tangent.
Volcanic magmaParcel(MagmaProjection projection, vec3 position, vec3 face, vec3 eye, vec3 velocity,
      float bank, vec4 waves, float source, float age) {
    if (u_magmaFieldMap.x > 0.0) {
        vec2 halfway = position.xy - .5 * age * velocity.xy;
        vec4 field = magmaField(halfway * u_metre);
        velocity = magmaDrift(face, magmaCurrent(field), bank);
    }
    // Each reference time starts with fresh material. The offset is constant over the whole river.
    projection.position += fract(source * vec3(.414214, .754878, .569840));
    return magmaSurface(projection, face, eye, velocity * age, bank, waves);
}

Volcanic magmaFlowSurface(vec3 position, vec3 face, vec3 eye, vec2 current, vec4 waves,
      inout float shore, out float bank) {
    // A fast reach feeding a drop can touch the edge of the level field. Keep that lip hot and flowing.
    float feed = max(smoothstep(.012, .047, length(current)), smoothstep(.06, .6, length(face.xy)));
    shore = mix(shore, max(shore, .16), feed);
    bank = smoothstep(-.01, .08, shore);

    // The displacement field supplies both spreading and circulation. Bound their combined reach to
    // under two metres and pin it to the shore. The cooler floating skin follows less of the spreading.
    vec2 shift = 1.35 * waves.zw + 1.38 * vec2(-waves.w, waves.z);
    float mobility = smoothstep(0.0, .18, shore) * inversesqrt(1.0 + .28 * dot(shift, shift));
    position.xy -= shift * mobility;
    waves.zw *= mobility;
    MagmaProjection projection = magmaProjectionFor(position);
    vec3 velocity = magmaDrift(face, current, bank);
    float speed = length(velocity);
    if (speed < .0001) return magmaSurface(projection, face, eye, vec3(0.0), bank, waves);

    // Trace from nearby reference times to bound shear. Vary the replacement time across the surface,
    // keeping the actual travel times independent of that variation. Both samples follow the same current.
    const float span = 3.6;
    float clock = u_magmaTime / span;
    float stagger = .255 * sin(dot(position, vec3(.17, .29, .19)))
                  + .225 * sin(dot(position, vec3(-.24, .11, .16)));
    // Overlap 70% of the interval, centred on the two reference times' midpoint. The height bias
    // saturates even for plates a full height unit apart before the earlier sample drops out.
    float phase = clock + stagger + .15;
    float source = floor(phase);
    float fade = fract(phase);
    float age = (clock - source) * span;
    Volcanic melt = magmaParcel(projection, position, face, eye, velocity, bank, waves, source, age);
    if (fade > .30) {
        Volcanic fresh = magmaParcel(projection, position, face, eye, velocity, bank, waves, source + 1.0, age - span);
        float contact = fresh.surface.r - melt.surface.r + 4.0 * (fade - .65);
        melt = magmaMix(melt, fresh, smoothstep(-.4, .4, contact));
    }
    if (speed < .6) {
        Volcanic pool = magmaSurface(projection, face, eye, vec3(0.0), bank, waves);
        melt = magmaMix(pool, melt, smoothstep(0.0, .6, speed));
    }
    return melt;
}

Volcanic magmaChill(Volcanic material, float shore) {
    float core = smoothstep(.01, .22, shore);
    material.emission *= mix(vec3(.28, .028, .035), vec3(1.0), core);
    material.surface.g = max(material.surface.g, .92);
    return material;
}

vec3 magmaRadiance(Volcanic material, float bank, float strength) {
    return material.emission * (mix(.72, 1.0, bank) * strength);
}
