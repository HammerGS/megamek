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

float spinAt(vec2 uv) { return waterSigned(textureLod(previous, vec3(uv, 1 - layer), 0.0).ba).x; }

vec4 advect(vec2 uv) {
    bool molten = (mode & 1) != 0;
    bool start = (mode & 2) != 0;
    vec4 field = flowAt(uv);
    vec2 flow = velocity(field, molten);
    float speed = length(flow);
    // Water stores bubbles, silt, signed circulation and signed surface height in metres. A dry
    // cell must interpolate toward still water at the bank. Lava keeps its own packing.
    vec4 carried = molten ? vec4(0.0) : vec4(0.0, 0.0, vec2(128.0 / 255.0));
    if (field.r < .5 || speed < .002) return carried;
    vec2 along = flow / speed;
    vec2 across = vec2(-along.y, along.x);
    if (!start) {
        vec4 halfway = flowAt(uv - .5 * dt * flow * scale);
        vec2 mid = velocity(halfway, molten);
        if (!molten) {
            vec2 d = scale * (WATER_PROBE_METRES / HEX_METRES);
            vec2 spin = vec2(spinAt(uv + vec2(d.x, 0.0)) - spinAt(uv - vec2(d.x, 0.0)),
                  spinAt(uv + vec2(0.0, d.y)) - spinAt(uv - vec2(0.0, d.y)));
            mid += waterSwirl(spin) * length(mid);
        }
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
    vec2 incoming = velocity(head, molten);
    float inflow = length(incoming);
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

    // The surface adjusts to the bed here. Only entrained air travels on with the water.
    // Use lengths in metres. Liquid time scales speeds by sqrt(gravity), cancelling g in v²/g.
    const float kinetic = HEX_METRES * HEX_METRES / 9.81;
    const float column = 4.0 * 6.0; // four levels in field.g, six metres per level
    vec4 ahead = flowAt(uv + along * scale * .15);
    vec2 outgoing = waterSurfaceCurrent(ahead);
    float headWet = smoothstep(.5, .56, head.r);
    vec2 approach = incoming / max(.025, inflow);
    vec2 departure = outgoing / max(.025, length(outgoing));
    float through = headWet * smoothstep(.50, .56, min(field.r, ahead.r))
          * smoothstep(.0, .65, dot(approach, along));
    float energy = speed * speed * kinetic;
    float upstream = inflow * inflow * kinetic;
    float froude2 = energy / max(.15, field.g * column);
    float incoming2 = upstream / max(.15, head.g * column);
    // Fast shallow water running into a slower, deeper pool piles up into a short roller.
    // Test both sides of critical flow so a uniform rapid cannot turn white everywhere.
    float jump = through * smoothstep(.67, 1.38, incoming2) * (1.0 - smoothstep(.62, 1.23, froude2))
          * smoothstep(.08, .42, -strain);
    // A submerged ledge pushes a standing wave up its leading face. Clear a gap at
    // dry piers, where the separate bow and wake already account for the obstacle.
    float rise = (head.g - ahead.g) / max(.035, head.g + ahead.g);
    float shelf = through * smoothstep(.09, .52, rise) * smoothstep(.12, .82, froude2)
          * smoothstep(.01, .06, ahead.g);
    float breaker = max(jump, .68 * shelf);

    float obstruction = (1.0 - smoothstep(.49, .57, head.r)) * smoothstep(.5, .64, field.r);
    float collision = smoothstep(.035, .18, head.r - field.r) * bank;
    // A thin film breaks and separates more readily. Keep bottom drag in the actual velocity.
    float shallow = 1.0 - smoothstep(.015, .075, field.g);
    float shoal = 1.0 + 1.8 * shallow;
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

    // The two sides of an obstruction shed opposite spins in turn. Require a
    // receding bank or a return flow, so a straight wall cannot emit a row of eddies.
    float lee = smoothstep(.013, .14, field.r - head.r) * (1.0 - smoothstep(.59, .79, head.r));
    float side = leftAlong - rightAlong;
    float source = smoothstep(.025, .102, abs(side) * shoal)
          * smoothstep(.025, .102, max(leftAlong, rightAlong) * shoal)
          * smoothstep(.002, .042, speed * shoal) * max(lee, .75 * roll);
    float shed = 0.0;
    if (source > 0.0) {
        // Blend two phases so a depth gradient cannot tear them apart over a long game.
        float phase = dot(p, vec2(1.84, -1.37)) + .42 * sin(.53 * seconds + dot(p, vec2(-1.72, 1.11)));
        float beat = mix(sin(phase + seconds * 1.22), sin(phase + seconds * .48), shallow);
        shed = source * smoothstep(.03, .9, sign(side) * beat);
    }
    // Once released, the core travels with the same backtrace as foam. Half a code
    // point of damping also clears the last signed byte in still parts of the wake.
    float spin = waterSigned(carried.ba).x;
    spin = sign(spin) * max(0.0, abs(spin) * exp(-dt / 4.6) - .5 / 127.0);
    spin = start ? shed * sign(side) : mix(spin, sign(side), 1.0 - exp(-8.0 * dt * shed));
    churn = max(churn * (1.0 - .48 * source), .81 * shed);
    // At a shallow upstream face, it is the arriving water that supplies the air.
    float bow = shallow * collision * smoothstep(.011, .036, inflow);
    float foam = max(churn, .37 * bow) * (.55 + .45 * pulse);
    foam = max(foam, breaker * (.84 + .16 * pulse));
    // Fine material settles more slowly than entrained air escapes. Strong shear lifts
    // it primarily over shallow beds, keeping deep channels clear.
    float sediment = churn * (1.0 - smoothstep(.06, .4, field.g));
    float bubbles = start ? foam : mix(max(0.0, carried.r * exp(-dt / 3.6) - .5 / 255.0), 1.0, foam * dt * 2.2);
    float silt = start ? .5 * sediment : mix(max(0.0, carried.g * exp(-dt / 8.5) - .5 / 255.0), 1.0, sediment * dt * .53);
    // Convert lost velocity head to a bow wave. A faster throat draws down the free
    // surface. Reject probes through a rock and bound the response in thin films.
    float pressure = .5 * (upstream - energy) * smoothstep(.004, .024, inflow) * headWet;
    float cap = pressure > 0.0 ? .48 : .32;
    float lift = pressure * inversesqrt(1.0 + pressure * pressure / (cap * cap));
    // Cross-stream slope v²/(gR). The change in direction over the two probes gives
    // curvature. The nearer bank determines which side rises, even for reversed flow.
    float turn = dot(departure - approach, across) * smoothstep(.0, .75, dot(departure, along));
    float outside = clamp((left.r - right.r) * 5.0, -1.0, 1.0);
    float bankLift = energy * turn * outside * (.12 / .34);
    lift += through * .22 * bankLift * inversesqrt(.22 * .22 + bankLift * bankLift);
    // Hold the toe in place. Roughen the lip where streams converge, with a smaller
    // surface sag just upstream of the transition into slower water.
    float trough = smoothstep(.85, 1.6, froude2) * smoothstep(.10, .48, 1.0 - dot(outgoing, along) / speed);
    lift = mix(lift, max(lift, .24), shelf) + jump * .17 + breaker * .065 * pulse - through * .12 * trough;
    lift *= smoothstep(.0, .012, field.g);

    return vec4(bubbles, silt, (128.0 + 127.0 * vec2(spin, lift)) / 255.0);
}

void main() {
    ivec2 cell = ivec2(gl_GlobalInvocationID.xy);
    ivec2 size = imageSize(state).xy;
    if (any(greaterThanEqual(cell, size))) return;
    vec2 uv = (vec2(cell) + .5) / vec2(size);
    imageStore(state, ivec3(cell, layer), advect(uv));
}
