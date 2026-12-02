#version 450

// Fullscreen triangle vertex shader for present/sharpening pass.
// Supports hardware preTransform rotation (0/90/180/270 deg) at zero fragment cost
// and linearly interpolates source UVs so the fragment shader needs no textureSize() or division.

layout(push_constant) uniform SharpenParams {
    float strength;     // 0.0-1.0, <=0 = 1-tap linear passthrough
    int   rotation;     // 0=IDENTITY, 1=ROTATE_90, 2=ROTATE_180, 3=ROTATE_270
    float threshold;    // 0.0-0.1, edge threshold
    float _pad;
    vec4  src_uv_rect;  // normalized (u0, v0, u_scale, v_scale)
    vec4  dir_texel;    // (dir_u, dir_v, 0, 0) precomputed in UV space
} params;

layout(location = 0) out vec2 v_uv;

void main() {
    vec2 positions[3] = vec2[](
        vec2(-1.0, -1.0),
        vec2( 3.0, -1.0),
        vec2(-1.0,  3.0)
    );
    vec2 uvs[3] = vec2[](
        vec2(0.0, 0.0),
        vec2(2.0, 0.0),
        vec2(0.0, 2.0)
    );
    vec2 p = positions[gl_VertexIndex];
    // Rotate NDC position into physical swapchain orientation for HWC direct scanout.
    if (params.rotation == 1) {
        p = vec2(-p.y, p.x);   // ROTATE_90
    } else if (params.rotation == 2) {
        p = vec2(-p.x, -p.y);  // ROTATE_180
    } else if (params.rotation == 3) {
        p = vec2(p.y, -p.x);   // ROTATE_270
    }
    gl_Position = vec4(p, 0.0, 1.0);
    v_uv = params.src_uv_rect.xy + uvs[gl_VertexIndex] * params.src_uv_rect.zw;
}
