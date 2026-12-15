// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// A packet is identified by its position along the lip and the time it left it. Integer frequencies
// agree across joined mouths. The different travel rates redistribute the flow without a global pulse.
float waterDischarge(float across, float time, float thickness) {
    float u = across * 6.2831853;
    float bend = sin(u - 1.73 * time);
    float ribs = .17 * sin(2.0 * u + 1.64 * time + 1.35 * bend)
               + .13 * cos(5.0 * u - 2.57 * time + 1.4 * bend)
               + .08 * sin(9.0 * u + 4.61 * time);
    return smoothstep(.25, .97, thickness + ribs);
}

// Track the parcel back to the lip, including the outward travel through the receiving pool.
float waterImpactTime(float delay, float distanceInRadii) {
    return delay - u_fallTime + .36 * distanceInRadii;
}

// A pool keeps some entrained air between surges.
float waterBoil(float across, float delay, float rate, float distanceInRadii) {
    float arrival = waterImpactTime(delay, distanceInRadii);
    float volume = waterDischarge(across, arrival, .5 + .5 * rate);
    return mix(.45, 1.0, volume) * (.65 + .35 * rate);
}
