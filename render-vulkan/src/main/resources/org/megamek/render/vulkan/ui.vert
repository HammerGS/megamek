#version 450

layout(location=0) in vec4 rect;
layout(location=1) in vec4 bounds;
layout(location=2) in uint argb;
layout(location=3) in float elevation;
layout(push_constant) uniform View { mat4 projection; };
layout(location=0) out vec2 uv;
layout(location=1) flat out vec4 ink;
layout(location=2) flat out float dark;

void main() {
    vec2 corner = vec2(gl_VertexIndex & 1, gl_VertexIndex >> 1);
    vec2 point;
    if (bounds.x < 0.0) {
        float taper = mix(1.0, -bounds.x, corner.x);
        point = rect.xy + corner.x * rect.zw + (corner.y - .5) * taper * bounds.yz;
        uv = vec2(bounds.w);
    } else {
        point = rect.xy + corner * rect.zw;
        uv = mix(bounds.xy, bounds.zw, corner);
    }
    gl_Position = projection * vec4(point, elevation, 1.0);
    vec4 tint = unpackUnorm4x8(argb).bgra;
    vec3 linear = mix(pow((tint.rgb + 0.055) / 1.055, vec3(2.4)), tint.rgb / 12.92,
                      lessThanEqual(tint.rgb, vec3(0.04045)));
    ink = vec4(linear * tint.a, tint.a);
    dark = 1.0 - max(max(tint.r, tint.g), tint.b);
}
