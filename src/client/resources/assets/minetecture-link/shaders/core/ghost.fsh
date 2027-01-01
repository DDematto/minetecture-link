#version 330
#extension GL_ARB_separate_shader_objects : require

#include <minecraft:dynamictransforms.glsl>
#include <minecraft:fog.glsl>

#ifdef TEXTURED
uniform sampler2D Sampler0;
#endif

layout(location = 0) in vec4 vertexColor;
layout(location = 1) in vec2 texCoord0;
layout(location = 2) in float sphericalVertexDistance;
layout(location = 3) in float cylindricalVertexDistance;
layout(location = 4) in vec3 cameraPos;
layout(location = 5) in vec3 blockPos;

layout(location = 0) out vec4 fragColor;

void main() {
    // The face's direction comes from how the position changes across the screen, turned
    // toward the camera, so it works for every mesh without normals.
    vec3 normal = normalize(cross(dFdx(cameraPos), dFdy(cameraPos)));
    if (dot(normal, cameraPos) > 0.0) normal = -normal;
    vec3 squared = normal * normal;
#ifndef FAR_VIEW
    // How far this pixel is from the nearest edge of its block, not across the face, and a pixel's size.
    vec3 within = fract(blockPos);
    vec3 toEdge = min(within, 1.0 - within) + step(0.5, squared) * 10.0;
    float nearest = min(toEdge.x, min(toEdge.y, toEdge.z));
    vec3 across = fwidth(blockPos);
    float pixel = max(across.x, max(across.y, across.z));
#endif
#if !defined(TEXTURED) && !defined(FAR_VIEW)
    // Red and purple boxes, and the boxes around blocks in the wrong state, get a strong edge: a
    // see-through color alone is lost on a block of about the same color.
    bool edgeOnly = vertexColor.a < 0.02; // GhostRenderer.edgeOnly
    bool edged = edgeOnly || vertexColor.g < 0.4;
    bool onEdge = edged && nearest < clamp(1.5 * pixel, 0.045, 0.2); // Stays visible from afar.
    if (edgeOnly && !onEdge) discard;
#endif
#ifdef TEXTURED
    // The corner's alpha says what the ghost needs (GhostRenderer.textureTint).
    vec4 color = texture(Sampler0, texCoord0) * vec4(vertexColor.rgb, 1.0);
    vec4 wash = vertexColor.a > 0.5 ? vec4(0.35, 0.72, 1.0, 0.15) // missing: blue
            : vec4(1.0, 0.58, 0.15, 0.60);                        // wrong state: orange
    color.rgb = mix(color.rgb, wash.rgb, wash.a);
#else
    vec4 color = vertexColor;
#ifdef FAR_VIEW
    color.rgb = mix(color.rgb, vec3(0.35, 0.72, 1.0), 0.15); // The same blue as the missing blocks nearby.
#endif
#endif
    if (color.a == 0.0) {
        discard;
    }
#if defined(TEXTURED) || defined(FAR_VIEW)
    // More solid than the slider says, or the world behind would drown the block's own colors.
    color.a *= sqrt(ColorModulator.a);
#else
    color *= ColorModulator;
#endif
#ifdef TEXTURED
    // A thin outline says that the block is still missing, so its texture can keep its colors.
    if (vertexColor.a > 0.5) {
        float edge = 1.0 - smoothstep(0.02, 0.02 + pixel, nearest);
        color = mix(color, vec4(0.45, 0.80, 1.0, 1.0), edge * 0.6 * clamp(1.0 - pixel * 8.0, 0.0, 1.0)); // Fades far away.
    }
#endif
#if !defined(TEXTURED) && !defined(FAR_VIEW)
    if (onEdge) color.a = min(1.0, ColorModulator.a * 3.0);
    else if (edged) color.a *= 0.6; // The real block stays easy to recognize.
#endif

    // Shade each face the way Minecraft shades blocks: tops bright, bottoms dark,
    // north and south a little darker than up, east and west more.
    float shade = min(squared.x * 0.6 + squared.z * 0.8 + squared.y * (normal.y > 0.0 ? 1.0 : 0.5), 1.0);
    color.rgb *= shade;

#ifdef FAR_VIEW
    // The far view reaches past the render distance on purpose, so it skips the
    // render-distance fog. It still takes short fog, such as underwater or blindness.
    float fogValue = FogEnvironmentalEnd < FogRenderDistanceStart
            ? linear_fog_value(sphericalVertexDistance, FogEnvironmentalStart, FogEnvironmentalEnd)
            : 0.0;
#else
    float fogValue = total_fog_value(sphericalVertexDistance, cylindricalVertexDistance,
            FogEnvironmentalStart, FogEnvironmentalEnd, FogRenderDistanceStart, FogRenderDistanceEnd);
#endif
    if (fogValue >= 1.0) {
        discard; // Fully in fog: the real world there is fog color too.
    }
    fragColor = vec4(mix(color.rgb, FogColor.rgb, fogValue * FogColor.a), color.a);
}
