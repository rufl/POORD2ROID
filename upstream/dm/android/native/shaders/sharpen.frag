#version 450

// Optimized 3-tap branchless mediump (FP16 on Mali Valhall) CAS-like sharpen + passthrough fragment shader.
// Eliminates duplicate center texture fetch, textureSize(), and per-fragment division.

precision mediump float;
precision highp int;

layout(set = 0, binding = 0) uniform sampler2D u_3d_image;
layout(location = 0) in highp vec2 v_uv;
layout(location = 0) out mediump vec4 out_color;

layout(push_constant) uniform SharpenParams {
    float strength;     // 0.0-1.0, <=0 = 1-tap passthrough
    int   rotation;     // 0=IDENTITY, 1=ROTATE_90, 2=ROTATE_180, 3=ROTATE_270
    float threshold;    // 0.0-0.1, edge threshold
    float _pad;
    vec4  src_uv_rect;  // normalized (u0, v0, u_scale, v_scale)
    vec4  dir_texel;    // precomputed UV step (dir * inv_src_size)
} params;

const mediump vec3 LUMA = vec3(0.2126, 0.7152, 0.0722);

void main() {
    mediump vec3 c = texture(u_3d_image, v_uv).rgb;
    if (params.strength <= 0.0) {
        out_color = vec4(c, 1.0);
        return;
    }
    highp vec2 step_uv = params.dir_texel.xy;
    mediump vec3 s0 = texture(u_3d_image, v_uv + step_uv).rgb;
    mediump vec3 s1 = texture(u_3d_image, v_uv - step_uv).rgb;
    mediump float lc = dot(c, LUMA);
    mediump float d0 = abs(lc - dot(s0, LUMA));
    mediump float d1 = abs(lc - dot(s1, LUMA));
    mediump float thresh = clamp(params.threshold, 0.0, 0.1);
    mediump float w0 = step(thresh, d0) * d0;
    mediump float w1 = step(thresh, d1) * d1;
    mediump vec3 sharp = clamp(c + (s0 - c) * w0 + (s1 - c) * w1, vec3(0.0), vec3(1.0));
    mediump float strength_m = params.strength;
    mediump vec3 result = clamp(mix(c, sharp, strength_m), vec3(0.0), vec3(1.0));
    out_color = vec4(result, 1.0);
}
