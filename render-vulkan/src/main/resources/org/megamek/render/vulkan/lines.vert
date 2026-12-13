#version 450
layout(location=0) in vec4 point;
layout(push_constant) uniform View { mat4 projection; vec4 color; };
layout(location=0) out vec4 ink;
void main() {
    gl_Position = projection * vec4(point.xyz, 1.0);
    gl_Position.y = -gl_Position.y;
    float alpha = color.a * point.w;
    ink = vec4(color.rgb * alpha, alpha);
}
