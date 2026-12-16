#version 450
layout(location=0) in vec3 point;
layout(location=1) in vec4 pigment;
layout(push_constant) uniform View { mat4 projection; vec4 color; };
layout(location=0) out vec4 ink;
void main() {
    gl_Position = projection * vec4(point, 1.0);
    gl_Position.y = -gl_Position.y;
    // Triangles supply linear RGBA8. Lines supply just the original float alpha in the first channel.
    vec4 tint = color.a < 0.0 ? vec4(pigment.rgb, -color.a * pigment.a) : vec4(color.rgb, color.a * pigment.r);
    // A negative red push value selects additive light for triangles without another pipeline.
    ink = vec4(tint.rgb * tint.a, color.r < 0.0 ? 0.0 : tint.a);
}
