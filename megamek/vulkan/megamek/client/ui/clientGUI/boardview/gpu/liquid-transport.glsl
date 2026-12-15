// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// One backward characteristic per cell. Only the opposite layer is sampled during a step.
layout(local_size_x=8, local_size_y=8) in;
layout(binding=0) uniform sampler2DArray currentMap;
layout(binding=1) uniform sampler2DArray previous;
layout(binding=2, rgba8) writeonly uniform image2DArray state;
layout(push_constant) uniform Step {
    vec2 scale; // field UV per hex width
    float seconds;
    float dt;
    int layer;
    int mode;
};

vec4 flowAt(vec2 uv) { return textureLod(currentMap, vec3(uv, 0.0), 0.0); }

vec2 velocity(vec4 field, bool molten) {
    return molten ? magmaCurrent(field) * MAGMA_CURRENT_SPEED : waterSurfaceCurrent(field);
}

vec4 advect(vec2 uv) {
    bool molten = (mode & 1) != 0;
    bool start = (mode & 2) != 0;
    vec4 field = flowAt(uv);
    vec2 flow = velocity(field, molten);
    float speed = length(flow);
    // Water stores bubbles, silt, signed turn and signed surface height in metres. A dry
    // cell must interpolate toward still water at the bank. Lava keeps its own packing.
    vec4 carried = molten ? vec4(0.0) : vec4(0.0, 0.0, vec2(128.0 / 255.0));
    if (field.r < .5 || speed < .002) return carried;
    vec2 along = flow / speed;
    vec2 across = vec2(-along.y, along.x);
    if (!start) {
        vec4 halfway = flowAt(uv - .5 * dt * flow * scale);
        vec2 mid = velocity(halfway, molten);
        if (!molten) mid = waterDeflection(mid, waterSigned(textureLod(previous, vec3(uv, 1 - layer), 0.0).ba).x);
        vec2 from = uv - mid * scale * dt;
        if (halfway.r >= .5 && flowAt(from).r >= .5) {
            carried = textureLod(previous, vec3(from, 1 - layer), 0.0);
        }
    }

    // Probe the head and shoulders of the same streamline. A rock or a projecting bank
    // has a sheltered downstream side, unlike a straight wall parallel to the current.
    vec4 head = flowAt(uv - along * scale * .19);
    vec4 left = flowAt(uv + across * scale * .085);
    vec4 right = flowAt(uv - across * scale * .085);
    float inflow = length(velocity(head, molten));
    float strain = clamp((speed - inflow) / max(.045, inflow), -1.0, 1.0);
    vec2 leftFlow = velocity(left, molten), rightFlow = velocity(right, molten);
    float shear = clamp((length(rightFlow) - length(leftFlow)) / max(.06, speed), -1.0, 1.0);
    float bank = 1.0 - smoothstep(.5, .72, field.r);
    vec2 p = uv / scale;
    float pulse = sin(dot(p, vec2(12.5, -7.2)) + seconds * 1.91
          + 1.45 * sin(dot(p, vec2(4.2, 17.3)) - seconds * 1.26));

    if (molten) {
        // Compression survives into the next bend. Pulling a raft apart shows fresh interior
        // and resets its cooling age. The margins lose heat faster than the moving core.
        float folding = smoothstep(.06, .48, -strain);
        float split = smoothstep(.08, .72, strain) * (.82 + .18 * pulse);
        float age = start ? .25 + .31 * bank : carried.r;
        float heatLoss = (.042 + .10 * bank + .07 * folding) * (1.0 - age);
        float renew = (.026 + .68 * split + .11 * abs(shear)) * age;
        float fold = max(folding, carried.g * exp(-dt / 4.0) - .5 / 255.0) * (1.0 - split);
        float crack = max(split, carried.b * exp(-dt / 2.5) - .5 / 255.0);
        return vec4(age + dt * (heatLoss - renew), fold, crack, 0.0);
    }

    float obstruction = (1.0 - smoothstep(.49, .57, head.r)) * smoothstep(.5, .64, field.r);
    float collision = smoothstep(.035, .18, head.r - field.r) * bank;
    // The same speed breaks more readily in a thin film. Scale entrainment only, keeping bottom drag.
    float shoal = 1.0 + 1.8 * (1.0 - smoothstep(.015, .075, field.g));
    float activeFlow = smoothstep(.015, .12, speed * shoal);
    float breaking = max(obstruction, max(collision, max(-strain, 0.0) * 1.4));
    float churn = clamp(breaking + abs(shear) * bank * .55, 0.0, 1.0) * activeFlow;
    // Two streams of equal speed can be running in opposite directions. Air collects between
    // the returning eddy and the passing jet, even where the speed difference alone is zero.
    float leftAlong = dot(leftFlow, along), rightAlong = dot(rightFlow, along);
    // A slow return can shear against a fast stream. Seed wisps along that seam and leave
    // the nearly stationary centre of the eddy clear.
    float roll = smoothstep(.002, .035, -min(leftAlong, rightAlong) * shoal)
          * smoothstep(.003, .028, speed * shoal)
          * (1.0 - smoothstep(.69, .96, field.r));
    churn = max(churn, .61 * roll);
    float foam = churn * (.55 + .45 * pulse);
    // Fine material settles more slowly than entrained air escapes. Strong shear lifts
    // it primarily over shallow beds, keeping deep channels clear.
    float sediment = churn * (1.0 - smoothstep(.06, .4, field.g));
    // Half a code point keeps the UNORM histories from rounding back up to permanent residue.
    float bubbles = start ? foam : mix(max(0.0, carried.r * exp(-dt / 3.6) - .5 / 255.0), 1.0, foam * dt * 2.2);
    float silt = start ? .5 * sediment : mix(max(0.0, carried.g * exp(-dt / 8.5) - .5 / 255.0), 1.0, sediment * dt * .53);
    // Convert lost velocity head to a bow wave. A faster throat draws down the free
    // surface. Liquid time already scales velocity by sqrt(gravity), cancelling g here.
    // Reject probes through a rock and bound the response of white water and thin films.
    float pressure = (inflow * inflow - speed * speed) * (HEX_METRES * HEX_METRES / (2.0 * 9.81));
    pressure *= smoothstep(.012, .08, inflow) * smoothstep(.5, .56, head.r);
    float cap = pressure > 0.0 ? .48 : .32;
    float lift = pressure * inversesqrt(1.0 + pressure * pressure / (cap * cap));
    lift *= smoothstep(.0, .055, field.g);

    float eddy = clamp(shear * bank + obstruction * pulse, -1.0, 1.0) * activeFlow;
    eddy = mix(eddy, clamp((rightAlong - leftAlong) * 5.0 + .64 * pulse, -1.0, 1.0), roll);
    float turn = start ? eddy : mix(waterSigned(carried.ba).x, eddy, .26);
    return vec4(bubbles, silt, (128.0 + 127.0 * vec2(turn, lift)) / 255.0);
}

void main() {
    ivec2 cell = ivec2(gl_GlobalInvocationID.xy);
    ivec2 size = imageSize(state).xy;
    if (any(greaterThanEqual(cell, size))) return;
    vec2 uv = (vec2(cell) + .5) / vec2(size);
    imageStore(state, ivec3(cell, layer), advect(uv));
}
