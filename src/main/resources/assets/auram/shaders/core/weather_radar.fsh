#version 150

uniform sampler2D Sampler0;
uniform vec4 ColorModulator;
uniform float BlocksPerSample;

in vec2 texCoord0;

out vec4 fragColor;

void main() {
    // The radar origin is chunk-aligned. Weather uses chunks, while flux uses half-chunk samples.
    // Keep linear interpolation between weather samples, but sample once per map pixel.
    vec2 mapSize = vec2(textureSize(Sampler0, 0)) * BlocksPerSample;
    vec2 mapPixel = (floor(texCoord0 * mapSize) + 0.5) / mapSize;
    fragColor = texture(Sampler0, mapPixel) * ColorModulator;
}
