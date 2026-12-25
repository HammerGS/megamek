// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
layout(location=0) noperspective in vec3 barycentric;
layout(location=5) flat in uint objectID;
layout(location=0) out vec4 outColor;
layout(location=1) out uint outID;
layout(constant_id=0) const bool pane = false;

void main() {
    // Differentiate the three affine coordinates before choosing the nearest edge. The gradient
    // magnitudes are inverse triangle altitudes, giving the same line width at every orientation.
    vec3 dx = dFdx(barycentric), dy = dFdy(barycentric);
    vec3 gradient = sqrt(dx * dx + dy * dy);
    vec3 pixels = barycentric / max(gradient, vec3(1e-8));
    float nearest = min(pixels.x, min(pixels.y, pixels.z));
    // Only the edge of a glass face owns depth. Keep the interior visible and pickable through it.
    if (pane && nearest >= 1.1) { discard; }
    float edge = 1.0 - smoothstep(0.0, 1.1, nearest);

    // When even the incenter lies inside the line, attenuate the mesh continuously. Keep more
    // contrast on long, edge-on triangles at silhouettes than on subpixel details in a dense patch.
    float inradius = 1.0 / max(gradient.x + gradient.y + gradient.z, 1e-8);
    float inverseArea2 = abs(dx.x * dy.y - dy.x * dx.y);
    float longest = max(gradient.x, max(gradient.y, gradient.z)) / max(inverseArea2, 1e-12);
    float thin = mix(0.12, 0.42, smoothstep(2.0, 10.0, longest));
    edge *= mix(thin, 1.0, smoothstep(0.15, 1.6, inradius));

    // Write the interior too. The nearest surface hides all lines behind it and owns the pick.
    outColor = vec4(mix(vec3(0.01, 0.03, 0.02), vec3(0.30, 1.00, 0.45), edge), 1.0);
    outID = objectID;
}
