#version 450

layout(binding=0) uniform sampler2DArray maskAtlas;
layout(location=0) in vec2 uv;
layout(location=1) flat in vec4 ink;
layout(location=2) flat in float dark;
layout(location=0) out vec4 color;

void main() {
    // Preserve thin strokes under minification. Linear blending needs more coverage for dark ink on light paper.
    float coverage = textureGrad(maskAtlas, vec3(uv, 0.0), dFdx(uv) * 0.72, dFdy(uv) * 0.72).r;
    color = ink * (coverage + dark * coverage * (1.0 - coverage));
}
