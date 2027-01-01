#version 330
#extension GL_ARB_separate_shader_objects : require

// Minetecture ghost blocks. Like vanilla position_color and position_tex_color,
// plus the distances that fog needs. ModelOffset moves the corners so they are
// relative to the camera, and ModelViewMat only turns them.

#include <minecraft:dynamictransforms.glsl>
#include <minecraft:projection.glsl>
#include <minecraft:fog.glsl>

layout(location = 0) in vec3 Position;
#ifdef TEXTURED
layout(location = 1) in vec2 UV0;
layout(location = 2) in vec4 Color;
#else
layout(location = 1) in vec4 Color;
#endif

layout(location = 0) out vec4 vertexColor;
layout(location = 1) out vec2 texCoord0;
layout(location = 2) out float sphericalVertexDistance;
layout(location = 3) out float cylindricalVertexDistance;
layout(location = 4) out vec3 cameraPos;
layout(location = 5) out vec3 blockPos;

void main() {
    vec3 pos = Position + ModelOffset;
    gl_Position = ProjMat * ModelViewMat * vec4(pos, 1.0);

    vertexColor = Color;
#ifdef TEXTURED
    texCoord0 = UV0;
#else
    texCoord0 = vec2(0.0);
#endif
    sphericalVertexDistance = fog_spherical_distance(pos);
    cylindricalVertexDistance = fog_cylindrical_distance(pos);
    cameraPos = pos;
    blockPos = Position; // Counted from the build's corner, so whole numbers are block edges.
}
