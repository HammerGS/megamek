#version 450

layout(binding=0) uniform sampler2D maskAtlas;
layout(location=0) in vec2 uv;
layout(location=1) flat in vec4 ink;
layout(location=0) out vec4 color;

void main() {
    color = ink * texture(maskAtlas, uv).r;
}
