#include "gpu_warp.h"
#include "enhance.h"

#ifdef __ANDROID__

#include <EGL/egl.h>
#include <GLES3/gl3.h>
#include <android/log.h>
#include <opencv2/geometry.hpp>
#include <opencv2/imgproc.hpp>

#include <algorithm>
#include <chrono>
#include <mutex>
#include <vector>

namespace {

constexpr const char* TAG = "rediscan_imaging";

constexpr const char* kVertexShaderSrc = R"(#version 300 es
void main() {
    vec2 pos = vec2(
        float((gl_VertexID == 1) ? 3 : -1),
        float((gl_VertexID == 2) ? 3 : -1)
    );
    gl_Position = vec4(pos, 0.0, 1.0);
}
)";

constexpr const char* kEwaFragmentShaderSrc = R"(#version 300 es
precision highp float;
precision highp sampler2D;

uniform sampler2D uSrcTex;
uniform mat3 uInvH;
uniform vec2 uSrcSize;
uniform vec2 uTileOffset;

out vec4 fragColor;

const float PI = 3.14159265358979323846;

vec3 linearToSrgb(vec3 c) {
    vec3 clamped = clamp(c, 0.0, 1.0);
    vec3 low = 12.92 * clamped;
    vec3 high = 1.055 * pow(max(clamped, vec3(0.0031308)), vec3(1.0 / 2.4)) - 0.055;
    return mix(low, high, greaterThan(clamped, vec3(0.0031308)));
}

void main() {
    vec2 dstPos = gl_FragCoord.xy - vec2(0.5) + uTileOffset;
    vec3 h = uInvH * vec3(dstPos, 1.0);
    if (abs(h.z) < 1e-6) {
        fragColor = vec4(0.0, 0.0, 0.0, 1.0);
        return;
    }

    vec2 p = h.xy / h.z;
    float invHz2 = 1.0 / (h.z * h.z);
    vec3 col0 = uInvH[0];
    vec3 col1 = uInvH[1];
    vec2 dpdx = (col0.xy * h.z - h.xy * col0.z) * invHz2;
    vec2 dpdy = (col1.xy * h.z - h.xy * col1.z) * invHz2;

    float a = dpdx.x * dpdx.x + dpdy.x * dpdy.x + 1.0;
    float b = dpdx.x * dpdx.y + dpdy.x * dpdy.y;
    float c = dpdx.y * dpdx.y + dpdy.y * dpdy.y + 1.0;

    float tr = a + c;
    float diff = a - c;
    float disc = sqrt(diff * diff + 4.0 * b * b);
    float l1 = clamp(0.5 * (tr + disc), 1.0, 4.0);
    float l2 = clamp(0.5 * (tr - disc), 1.0, 4.0);

    mat2 invM;
    if (disc < 1e-6) {
        invM = mat2(1.0 / l1, 0.0, 0.0, 1.0 / l2);
    } else {
        vec2 e1 = (abs(b) > 1e-6) ? normalize(vec2(l1 - c, b)) : ((a >= c) ? vec2(1.0, 0.0) : vec2(0.0, 1.0));
        vec2 e2 = vec2(-e1.y, e1.x);
        float il1 = 1.0 / l1;
        float il2 = 1.0 / l2;
        invM = mat2(
            e1.x * e1.x * il1 + e2.x * e2.x * il2,
            e1.x * e1.y * il1 + e2.x * e2.y * il2,
            e1.x * e1.y * il1 + e2.x * e2.y * il2,
            e1.y * e1.y * il1 + e2.y * e2.y * il2
        );
    }

    float rx = min(4.0, 2.0 * sqrt(max(1.0, a)));
    float ry = min(4.0, 2.0 * sqrt(max(1.0, c)));
    int x0 = int(floor(p.x - rx));
    int x1 = int(ceil(p.x + rx));
    int y0 = int(floor(p.y - ry));
    int y1 = int(ceil(p.y + ry));
    ivec2 maxCoord = ivec2(uSrcSize) - ivec2(1);

    vec3 accum = vec3(0.0);
    float weightSum = 0.0;
    for (int iy = y0; iy <= y1; ++iy) {
        int cy = clamp(iy, 0, maxCoord.y);
        for (int ix = x0; ix <= x1; ++ix) {
            vec2 d = vec2(float(ix), float(iy)) - p;
            float r2 = dot(d, invM * d);
            if (r2 < 4.0) {
                float r = sqrt(r2);
                float w = (r < 1e-4) ? 1.0 :
                    (sin(PI * r) / (PI * r)) * (sin(0.5 * PI * r) / (0.5 * PI * r));
                int cx = clamp(ix, 0, maxCoord.x);
                vec3 lin = texelFetch(uSrcTex, ivec2(cx, cy), 0).rgb;
                accum += w * lin;
                weightSum += w;
            }
        }
    }

    ivec2 pFloor = ivec2(floor(p));
    ivec2 c00 = clamp(pFloor, ivec2(0), maxCoord);
    ivec2 c10 = clamp(pFloor + ivec2(1, 0), ivec2(0), maxCoord);
    ivec2 c01 = clamp(pFloor + ivec2(0, 1), ivec2(0), maxCoord);
    ivec2 c11 = clamp(pFloor + ivec2(1, 1), ivec2(0), maxCoord);

    vec3 s00 = texelFetch(uSrcTex, c00, 0).rgb;
    vec3 s10 = texelFetch(uSrcTex, c10, 0).rgb;
    vec3 s01 = texelFetch(uSrcTex, c01, 0).rgb;
    vec3 s11 = texelFetch(uSrcTex, c11, 0).rgb;
    vec3 minC = min(min(s00, s10), min(s01, s11));
    vec3 maxC = max(max(s00, s10), max(s01, s11));

    vec3 outLin = (weightSum > 1e-5) ? clamp(accum / weightSum, minC, maxC) : minC;
    fragColor = vec4(linearToSrgb(outLin), 1.0);
}
)";

// Pass 2 shader for kOriginal (0) and kGrayscale (2) directly in VRAM.
constexpr const char* kEnhanceFragmentShaderSrc = R"(#version 300 es
precision highp float;
precision highp sampler2D;

uniform sampler2D uWarpTex;
uniform ivec2 uTexSize;
uniform int uMode; // 0 = kOriginal, 2 = kGrayscale

out vec4 fragColor;

float luma601(vec3 rgb) {
    return dot(rgb, vec3(0.299, 0.587, 0.114));
}

void main() {
    ivec2 coord = clamp(ivec2(gl_FragCoord.xy), ivec2(0), uTexSize - ivec2(1));
    vec3 center = texelFetch(uWarpTex, coord, 0).rgb;
    float centerY = luma601(center);

    if (uMode == 2) {
        // Grayscale with subtle local 5x5 contrast enhancement.
        float sumY = 0.0;
        for (int dy = -2; dy <= 2; ++dy) {
            for (int dx = -2; dx <= 2; ++dx) {
                ivec2 sc = clamp(coord + ivec2(dx, dy), ivec2(0), uTexSize - ivec2(1));
                sumY += luma601(texelFetch(uWarpTex, sc, 0).rgb);
            }
        }
        float meanY = sumY / 25.0;
        float outY = clamp(centerY + 0.35 * (centerY - meanY), 0.0, 1.0);
        fragColor = vec4(vec3(outY), 1.0);
        return;
    }

    // kOriginal: 9x9 Gaussian luminance blur (sigma = 1.2) + edge-preserving coring + 5x5 chroma smooth.
    float gauss[5] = float[5](0.3324, 0.2351, 0.0831, 0.0147, 0.0013);
    float blurY = 0.0;
    float wSum = 0.0;
    for (int dy = -4; dy <= 4; ++dy) {
        float wy = gauss[abs(dy)];
        for (int dx = -4; dx <= 4; ++dx) {
            float w = wy * gauss[abs(dx)];
            ivec2 sc = clamp(coord + ivec2(dx, dy), ivec2(0), uTexSize - ivec2(1));
            blurY += w * luma601(texelFetch(uWarpTex, sc, 0).rgb);
            wSum += w;
        }
    }
    blurY /= wSum;

    float l255 = centerY * 255.0;
    float b255 = blurY * 255.0;
    float diff = l255 - b255;
    float adiff = abs(diff);
    float target255 = l255;
    if (adiff <= 5.0) {
        target255 = b255 + diff * 0.25;
    } else if (adiff < 8.0) {
        float t = (adiff - 5.0) / 3.0;
        float keep = 0.25 + 0.75 * t;
        target255 = b255 + diff * keep;
    } else if (diff > 8.0) {
        target255 = l255 + (diff - 8.0);
    } else if (diff < -8.0) {
        target255 = l255 + (diff + 8.0);
    }
    float outY = clamp(target255 / 255.0, 0.0, 1.0);

    vec2 chromaSum = vec2(0.0);
    for (int dy = -2; dy <= 2; ++dy) {
        for (int dx = -2; dx <= 2; ++dx) {
            ivec2 sc = clamp(coord + ivec2(dx, dy), ivec2(0), uTexSize - ivec2(1));
            vec3 c = texelFetch(uWarpTex, sc, 0).rgb;
            float y = luma601(c);
            chromaSum += vec2(c.r - y, c.b - y);
        }
    }
    vec2 chromaAvg = chromaSum / 25.0;
    float outR = clamp(outY + chromaAvg.x, 0.0, 1.0);
    float outB = clamp(outY + chromaAvg.y, 0.0, 1.0);
    float outG = clamp((outY - 0.299 * outR - 0.114 * outB) / 0.587, 0.0, 1.0);
    fragColor = vec4(outR, outG, outB, 1.0);
}
)";

constexpr const char* kMaskCompositeFragmentShaderSrc = R"(#version 300 es
precision highp float;
precision highp sampler2D;

uniform sampler2D uSrcTex;
uniform sampler2D uMaskTex;
uniform vec2 uDstSize;

out vec4 fragColor;

void main() {
    vec2 uv = gl_FragCoord.xy / uDstSize;
    vec3 srcRgb = texture(uSrcTex, uv).rgb;
    float alpha = texture(uMaskTex, uv).r;
    vec3 outRgb = mix(vec3(1.0), srcRgb, clamp(alpha, 0.0, 1.0));
    fragColor = vec4(outRgb, 1.0);
}
)";

constexpr const char* kFusionFragmentShaderSrc = R"(#version 300 es
precision highp float;
precision highp sampler2D;

uniform sampler2D uRefY;
uniform sampler2D uRefU;
uniform sampler2D uRefV;
uniform sampler2D uExtraY0;
uniform sampler2D uExtraY1;
uniform sampler2D uExtraY2;
uniform sampler2D uExtraU0;
uniform sampler2D uExtraU1;
uniform sampler2D uExtraU2;
uniform sampler2D uExtraV0;
uniform sampler2D uExtraV1;
uniform sampler2D uExtraV2;
uniform sampler2D uMaskTex0;
uniform sampler2D uMaskTex1;
uniform sampler2D uMaskTex2;
uniform mat3 uRefYuvMat;
uniform float uRefYOffset;
uniform mat3 uExtraYuvMat0;
uniform mat3 uExtraYuvMat1;
uniform mat3 uExtraYuvMat2;
uniform float uExtraYOffset0;
uniform float uExtraYOffset1;
uniform float uExtraYOffset2;
uniform mat3 uInvH0;
uniform mat3 uInvH1;
uniform mat3 uInvH2;
uniform float uGain0;
uniform float uGain1;
uniform float uGain2;
uniform int uExtraCount;
uniform int uHdr;
uniform int uToneHdr;
uniform int uRotation;
uniform vec2 uRefSize;

out vec4 fragColor;

vec3 yuvToRgb255(vec3 yuv01, mat3 m, float yOff) {
    vec3 v = yuv01 * 255.0 - vec3(yOff, 128.0, 128.0);
    return clamp(m * v, 0.0, 255.0);
}

vec3 fetchRefRgb255(ivec2 coord, ivec2 refMax, ivec2 chromaMax) {
    ivec2 c = clamp(coord, ivec2(0), refMax);
    ivec2 cc = clamp(c >> 1, ivec2(0), chromaMax);
    float y = texelFetch(uRefY, c, 0).r;
    float u = texelFetch(uRefU, cc, 0).r;
    float v = texelFetch(uRefV, cc, 0).r;
    return yuvToRgb255(vec3(y, u, v), uRefYuvMat, uRefYOffset);
}

vec3 sampleExtraRgb255(int k, vec2 uv) {
    if (k == 0) {
        return yuvToRgb255(vec3(texture(uExtraY0, uv).r, texture(uExtraU0, uv).r, texture(uExtraV0, uv).r),
                           uExtraYuvMat0, uExtraYOffset0);
    } else if (k == 1) {
        return yuvToRgb255(vec3(texture(uExtraY1, uv).r, texture(uExtraU1, uv).r, texture(uExtraV1, uv).r),
                           uExtraYuvMat1, uExtraYOffset1);
    } else {
        return yuvToRgb255(vec3(texture(uExtraY2, uv).r, texture(uExtraU2, uv).r, texture(uExtraV2, uv).r),
                           uExtraYuvMat2, uExtraYOffset2);
    }
}

float fusionLuma(vec3 rgb) {
    return (77.0 * rgb.r + 150.0 * rgb.g + 29.0 * rgb.b) * (255.0 / 256.0);
}

float exposureWeight(float luma) {
    float d = (luma - 127.5) / 64.0;
    return 0.02 + exp(-0.5 * d * d);
}

float referenceHdrWeight(float luma) {
    float shadow = clamp(luma / 16.0, 0.0, 1.0);
    float highlight = clamp((255.0 - luma) / 24.0, 0.0, 1.0);
    float q = min(shadow * shadow * (3.0 - 2.0 * shadow), highlight * highlight * (3.0 - 2.0 * highlight));
    return max(0.001, exposureWeight(luma) * q);
}

float pixelConfidence(vec3 ref255, vec3 cand255, float gain) {
    float base = fusionLuma(ref255 / 255.0);
    float val = fusionLuma(cand255 / 255.0);
    if (uHdr == 1 && (base >= 247.0 || base <= 8.0)) {
        if (val <= 8.0 || val >= 247.0) return 0.0;
        vec3 pred = clamp(cand255 * gain, 0.0, 255.0);
        vec3 d = abs(pred - ref255);
        return (max(d.r, max(d.g, d.b)) <= 18.0) ? 1.0 : 0.0;
    }
    float lumaDiff = abs(val * gain - base);
    vec3 cd = abs(cand255 * gain - ref255);
    float maxCd = max(cd.r, max(cd.g, cd.b));
    if (lumaDiff > 18.0 || maxCd > 26.0) return 0.0;
    return clamp(1.0 - max(lumaDiff / 18.0, maxCd / 26.0) * 0.5, 0.0, 1.0);
}

vec3 toneMapHdr(vec3 v255) {
    return (v255 * 255.0) / (v255 + 12.0) * (267.0 / 255.0);
}

void main() {
    ivec2 dCoord = ivec2(gl_FragCoord.xy);
    int w = int(uRefSize.x);
    int h = int(uRefSize.y);
    ivec2 refCoord;
    if (uRotation == 90) {
        refCoord = ivec2(dCoord.y, h - 1 - dCoord.x);
    } else if (uRotation == 180) {
        refCoord = ivec2(w - 1 - dCoord.x, h - 1 - dCoord.y);
    } else if (uRotation == 270) {
        refCoord = ivec2(w - 1 - dCoord.y, dCoord.x);
    } else {
        refCoord = dCoord;
    }
    refCoord = clamp(refCoord, ivec2(0), ivec2(w - 1, h - 1));
    ivec2 refMax = ivec2(w - 1, h - 1);
    ivec2 chromaMax = ivec2((w + 1) / 2 - 1, (h + 1) / 2 - 1);
    vec3 orig255 = fetchRefRgb255(refCoord, refMax, chromaMax);
    float baseLuma = fusionLuma(orig255 / 255.0);

    bool preserveEdge = false;
    if (uHdr == 0 || (baseLuma > 12.0 && baseLuma < 240.0)) {
        float lL = fusionLuma(fetchRefRgb255(refCoord + ivec2(-1, 0), refMax, chromaMax) / 255.0);
        float lR = fusionLuma(fetchRefRgb255(refCoord + ivec2(1, 0), refMax, chromaMax) / 255.0);
        float lU = fusionLuma(fetchRefRgb255(refCoord + ivec2(0, -1), refMax, chromaMax) / 255.0);
        float lD = fusionLuma(fetchRefRgb255(refCoord + ivec2(0, 1), refMax, chromaMax) / 255.0);
        float maxDiff = max(max(abs(baseLuma - lL), abs(baseLuma - lR)), max(abs(baseLuma - lU), abs(baseLuma - lD)));
        preserveEdge = maxDiff > 32.0;
    }

    float baseWeight = (uHdr == 1) ? referenceHdrWeight(baseLuma) : 1.0;
    vec3 sum = orig255 * baseWeight;
    float weight = baseWeight;
    vec2 refUv = (vec2(refCoord) + vec2(0.5)) / uRefSize;

    if (!preserveEdge) {
        for (int k = 0; k < 3; ++k) {
            if (k >= uExtraCount) break;
            float maskConf = (k == 0) ? texture(uMaskTex0, refUv).r : ((k == 1) ? texture(uMaskTex1, refUv).r : texture(uMaskTex2, refUv).r);
            if (maskConf <= 0.001) continue;
            mat3 invH = (k == 0) ? uInvH0 : ((k == 1) ? uInvH1 : uInvH2);
            float gain = (k == 0) ? uGain0 : ((k == 1) ? uGain1 : uGain2);
            vec3 p = invH * vec3(vec2(refCoord), 1.0);
            if (abs(p.z) < 1e-6) continue;
            vec2 srcPt = p.xy / p.z;
            if (srcPt.x < 0.0 || srcPt.y < 0.0 || srcPt.x > uRefSize.x - 1.0 || srcPt.y > uRefSize.y - 1.0) continue;
            vec2 srcUv = (srcPt + vec2(0.5)) / uRefSize;
            vec3 cand255 = sampleExtraRgb255(k, srcUv);
            float pConf = pixelConfidence(orig255, cand255, gain);
            float w = ((uHdr == 1) ? exposureWeight(fusionLuma(cand255 / 255.0)) : 1.0) * maskConf * pConf;
            if (w <= 0.001) continue;
            vec3 scaled = (uHdr == 1) ? (cand255 * gain) : clamp(cand255 * gain, 0.0, 255.0);
            sum += scaled * w;
            weight += w;
        }
    }

    vec3 avg255 = sum / weight;
    vec3 final255 = (uToneHdr == 1) ? clamp(toneMapHdr(avg255), 0.0, 255.0) : clamp(avg255, 0.0, 255.0);
    fragColor = vec4(final255 / 255.0, 1.0);
}
)";

struct GpuEwaContext {
    std::mutex mutex;
    bool attempted = false;
    bool ready = false;
    EGLDisplay display = EGL_NO_DISPLAY;
    EGLSurface surface = EGL_NO_SURFACE;
    EGLContext context = EGL_NO_CONTEXT;
    GLuint vao = 0;
    GLint maxTextureSize = 0;

    // EWA Warp program
    GLuint ewaProgram = 0;
    GLint ewaSrcTex = -1, ewaInvH = -1, ewaSrcSize = -1, ewaTileOffset = -1;

    // Enhance pass program
    GLuint enhProgram = 0;
    GLint enhWarpTex = -1, enhTexSize = -1, enhMode = -1;

    // Mask composite program
    GLuint maskProgram = 0;
    GLint maskSrcTex = -1, maskTex = -1, maskDstSize = -1;

    // Burst fusion program
    GLuint fuseProgram = 0;
    GLint fuseRefY = -1, fuseRefU = -1, fuseRefV = -1;
    GLint fuseExtraY[3] = {-1, -1, -1};
    GLint fuseExtraU[3] = {-1, -1, -1};
    GLint fuseExtraV[3] = {-1, -1, -1};
    GLint fuseMaskTex[3] = {-1, -1, -1};
    GLint fuseRefYuvMat = -1, fuseRefYOffset = -1;
    GLint fuseExtraYuvMat[3] = {-1, -1, -1};
    GLint fuseExtraYOffset[3] = {-1, -1, -1};
    GLint fuseInvH[3] = {-1, -1, -1};
    GLint fuseGain[3] = {-1, -1, -1};
    GLint fuseExtraCount = -1, fuseHdr = -1, fuseToneHdr = -1, fuseRotation = -1, fuseRefSize = -1;
};

GpuEwaContext gGpuCtx;

GLuint compileShader(GLenum type, const char* source) {
    GLuint shader = glCreateShader(type);
    if (!shader) return 0;
    glShaderSource(shader, 1, &source, nullptr);
    glCompileShader(shader);
    GLint compiled = 0;
    glGetShaderiv(shader, GL_COMPILE_STATUS, &compiled);
    if (!compiled) {
        char log[512] = {};
        glGetShaderInfoLog(shader, sizeof(log), nullptr, log);
        __android_log_print(ANDROID_LOG_WARN, TAG, "GPU shader compile failed: %s", log);
        glDeleteShader(shader);
        return 0;
    }
    return shader;
}

GLuint linkProgram(GLuint vs, const char* fsSrc) {
    GLuint fs = compileShader(GL_FRAGMENT_SHADER, fsSrc);
    if (!fs) return 0;
    GLuint prog = glCreateProgram();
    if (prog) {
        glAttachShader(prog, vs);
        glAttachShader(prog, fs);
        glLinkProgram(prog);
        GLint linked = 0;
        glGetProgramiv(prog, GL_LINK_STATUS, &linked);
        if (!linked) {
            char log[512] = {};
            glGetProgramInfoLog(prog, sizeof(log), nullptr, log);
            __android_log_print(ANDROID_LOG_WARN, TAG, "GPU program link failed: %s", log);
            glDeleteProgram(prog);
            prog = 0;
        }
    }
    glDeleteShader(fs);
    return prog;
}

bool ensureContextLocked() {
    if (gGpuCtx.attempted) return gGpuCtx.ready;
    gGpuCtx.attempted = true;

    EGLDisplay display = eglGetDisplay(EGL_DEFAULT_DISPLAY);
    if (display == EGL_NO_DISPLAY || !eglInitialize(display, nullptr, nullptr)) return false;

    const EGLint configAttribs[] = {
        EGL_SURFACE_TYPE, EGL_PBUFFER_BIT,
        EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT,
        EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8, EGL_ALPHA_SIZE, 8,
        EGL_NONE,
    };
    EGLConfig config = nullptr;
    EGLint numConfigs = 0;
    if (!eglChooseConfig(display, configAttribs, &config, 1, &numConfigs) || numConfigs < 1) return false;

    const EGLint pbufferAttribs[] = {EGL_WIDTH, 1, EGL_HEIGHT, 1, EGL_NONE};
    EGLSurface surface = eglCreatePbufferSurface(display, config, pbufferAttribs);
    if (surface == EGL_NO_SURFACE) return false;

    const EGLint ctxAttribs[] = {EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE};
    EGLContext context = eglCreateContext(display, config, EGL_NO_CONTEXT, ctxAttribs);
    if (context == EGL_NO_CONTEXT) {
        eglDestroySurface(display, surface);
        return false;
    }

    if (!eglMakeCurrent(display, surface, surface, context)) {
        eglDestroyContext(display, context);
        eglDestroySurface(display, surface);
        return false;
    }

    GLuint vs = compileShader(GL_VERTEX_SHADER, kVertexShaderSrc);
    GLuint ewaProg = vs ? linkProgram(vs, kEwaFragmentShaderSrc) : 0;
    GLuint enhProg = vs ? linkProgram(vs, kEnhanceFragmentShaderSrc) : 0;
    GLuint maskProg = vs ? linkProgram(vs, kMaskCompositeFragmentShaderSrc) : 0;
    GLuint fuseProg = vs ? linkProgram(vs, kFusionFragmentShaderSrc) : 0;
    if (vs) glDeleteShader(vs);

    if (!ewaProg || !enhProg || !maskProg || !fuseProg) {
        if (ewaProg) glDeleteProgram(ewaProg);
        if (enhProg) glDeleteProgram(enhProg);
        if (maskProg) glDeleteProgram(maskProg);
        if (fuseProg) glDeleteProgram(fuseProg);
        eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
        eglDestroyContext(display, context);
        eglDestroySurface(display, surface);
        return false;
    }

    GLuint vao = 0;
    glGenVertexArrays(1, &vao);
    GLint maxTex = 0;
    glGetIntegerv(GL_MAX_TEXTURE_SIZE, &maxTex);

    gGpuCtx.display = display;
    gGpuCtx.surface = surface;
    gGpuCtx.context = context;
    gGpuCtx.vao = vao;
    gGpuCtx.maxTextureSize = maxTex;

    gGpuCtx.ewaProgram = ewaProg;
    gGpuCtx.ewaSrcTex = glGetUniformLocation(ewaProg, "uSrcTex");
    gGpuCtx.ewaInvH = glGetUniformLocation(ewaProg, "uInvH");
    gGpuCtx.ewaSrcSize = glGetUniformLocation(ewaProg, "uSrcSize");
    gGpuCtx.ewaTileOffset = glGetUniformLocation(ewaProg, "uTileOffset");

    gGpuCtx.enhProgram = enhProg;
    gGpuCtx.enhWarpTex = glGetUniformLocation(enhProg, "uWarpTex");
    gGpuCtx.enhTexSize = glGetUniformLocation(enhProg, "uTexSize");
    gGpuCtx.enhMode = glGetUniformLocation(enhProg, "uMode");

    gGpuCtx.maskProgram = maskProg;
    gGpuCtx.maskSrcTex = glGetUniformLocation(maskProg, "uSrcTex");
    gGpuCtx.maskTex = glGetUniformLocation(maskProg, "uMaskTex");
    gGpuCtx.maskDstSize = glGetUniformLocation(maskProg, "uDstSize");

    gGpuCtx.fuseProgram = fuseProg;
    gGpuCtx.fuseRefY = glGetUniformLocation(fuseProg, "uRefY");
    gGpuCtx.fuseRefU = glGetUniformLocation(fuseProg, "uRefU");
    gGpuCtx.fuseRefV = glGetUniformLocation(fuseProg, "uRefV");
    gGpuCtx.fuseExtraY[0] = glGetUniformLocation(fuseProg, "uExtraY0");
    gGpuCtx.fuseExtraY[1] = glGetUniformLocation(fuseProg, "uExtraY1");
    gGpuCtx.fuseExtraY[2] = glGetUniformLocation(fuseProg, "uExtraY2");
    gGpuCtx.fuseExtraU[0] = glGetUniformLocation(fuseProg, "uExtraU0");
    gGpuCtx.fuseExtraU[1] = glGetUniformLocation(fuseProg, "uExtraU1");
    gGpuCtx.fuseExtraU[2] = glGetUniformLocation(fuseProg, "uExtraU2");
    gGpuCtx.fuseExtraV[0] = glGetUniformLocation(fuseProg, "uExtraV0");
    gGpuCtx.fuseExtraV[1] = glGetUniformLocation(fuseProg, "uExtraV1");
    gGpuCtx.fuseExtraV[2] = glGetUniformLocation(fuseProg, "uExtraV2");
    gGpuCtx.fuseMaskTex[0] = glGetUniformLocation(fuseProg, "uMaskTex0");
    gGpuCtx.fuseMaskTex[1] = glGetUniformLocation(fuseProg, "uMaskTex1");
    gGpuCtx.fuseMaskTex[2] = glGetUniformLocation(fuseProg, "uMaskTex2");
    gGpuCtx.fuseRefYuvMat = glGetUniformLocation(fuseProg, "uRefYuvMat");
    gGpuCtx.fuseRefYOffset = glGetUniformLocation(fuseProg, "uRefYOffset");
    gGpuCtx.fuseExtraYuvMat[0] = glGetUniformLocation(fuseProg, "uExtraYuvMat0");
    gGpuCtx.fuseExtraYuvMat[1] = glGetUniformLocation(fuseProg, "uExtraYuvMat1");
    gGpuCtx.fuseExtraYuvMat[2] = glGetUniformLocation(fuseProg, "uExtraYuvMat2");
    gGpuCtx.fuseExtraYOffset[0] = glGetUniformLocation(fuseProg, "uExtraYOffset0");
    gGpuCtx.fuseExtraYOffset[1] = glGetUniformLocation(fuseProg, "uExtraYOffset1");
    gGpuCtx.fuseExtraYOffset[2] = glGetUniformLocation(fuseProg, "uExtraYOffset2");
    gGpuCtx.fuseInvH[0] = glGetUniformLocation(fuseProg, "uInvH0");
    gGpuCtx.fuseInvH[1] = glGetUniformLocation(fuseProg, "uInvH1");
    gGpuCtx.fuseInvH[2] = glGetUniformLocation(fuseProg, "uInvH2");
    gGpuCtx.fuseGain[0] = glGetUniformLocation(fuseProg, "uGain0");
    gGpuCtx.fuseGain[1] = glGetUniformLocation(fuseProg, "uGain1");
    gGpuCtx.fuseGain[2] = glGetUniformLocation(fuseProg, "uGain2");
    gGpuCtx.fuseExtraCount = glGetUniformLocation(fuseProg, "uExtraCount");
    gGpuCtx.fuseHdr = glGetUniformLocation(fuseProg, "uHdr");
    gGpuCtx.fuseToneHdr = glGetUniformLocation(fuseProg, "uToneHdr");
    gGpuCtx.fuseRotation = glGetUniformLocation(fuseProg, "uRotation");
    gGpuCtx.fuseRefSize = glGetUniformLocation(fuseProg, "uRefSize");

    gGpuCtx.ready = maxTex >= 512;
    eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
    return gGpuCtx.ready;
}

GLuint createRgbaTex(int w, int h, GLint internalFormat, GLenum filter, const void* data) {
    GLuint tex = 0;
    glGenTextures(1, &tex);
    glBindTexture(GL_TEXTURE_2D, tex);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, filter);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, filter);
    glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
    glTexImage2D(GL_TEXTURE_2D, 0, internalFormat, w, h, 0, GL_RGBA, GL_UNSIGNED_BYTE, data);
    return tex;
}

bool warpGpuInternal(const cv::Mat& src, const cv::Point2f srcCorners[4], cv::Mat& dst, int enhanceMode) {
    if (src.empty() || dst.empty() || src.type() != CV_8UC4 || dst.type() != CV_8UC4) return false;
    const bool chainEnhanceOnGpu = (enhanceMode == 0 || enhanceMode == 2);

    const auto startTime = std::chrono::steady_clock::now();
    std::lock_guard<std::mutex> lock(gGpuCtx.mutex);

    if (!ensureContextLocked()) return false;
    if (src.cols > gGpuCtx.maxTextureSize || src.rows > gGpuCtx.maxTextureSize) return false;
    if (!eglMakeCurrent(gGpuCtx.display, gGpuCtx.surface, gGpuCtx.surface, gGpuCtx.context)) return false;

    while (glGetError() != GL_NO_ERROR) {}
    const cv::Mat contiguousSrc = src.isContinuous() ? src : src.clone();

    glActiveTexture(GL_TEXTURE0);
    GLuint srcTex = createRgbaTex(contiguousSrc.cols, contiguousSrc.rows, GL_SRGB8_ALPHA8, GL_LINEAR, contiguousSrc.data);

    const int tileMax = std::min(gGpuCtx.maxTextureSize, 2048);
    const int fboW = std::min(dst.cols, tileMax);
    const int fboH = std::min(dst.rows, tileMax);

    GLuint warpTex = chainEnhanceOnGpu ? createRgbaTex(fboW, fboH, GL_RGBA8, GL_NEAREST, nullptr) : 0;
    GLuint dstTex = createRgbaTex(fboW, fboH, GL_RGBA8, GL_NEAREST, nullptr);

    GLuint fboWarp = 0, fboDst = 0;
    glGenFramebuffers(1, &fboDst);
    glBindFramebuffer(GL_FRAMEBUFFER, fboDst);
    glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, dstTex, 0);
    bool ok = glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE;

    if (ok && chainEnhanceOnGpu) {
        glGenFramebuffers(1, &fboWarp);
        glBindFramebuffer(GL_FRAMEBUFFER, fboWarp);
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, warpTex, 0);
        ok = glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE;
    }

    if (ok && glGetError() == GL_NO_ERROR) {
        const cv::Point2f dstCorners[4] = {
            {0.f, 0.f},
            {static_cast<float>(dst.cols - 1), 0.f},
            {static_cast<float>(dst.cols - 1), static_cast<float>(dst.rows - 1)},
            {0.f, static_cast<float>(dst.rows - 1)},
        };
        const cv::Mat invH64 = cv::getPerspectiveTransform(dstCorners, srcCorners);
        float invHColMajor[9];
        for (int c = 0; c < 3; ++c)
            for (int r = 0; r < 3; ++r)
                invHColMajor[c * 3 + r] = static_cast<float>(invH64.at<double>(r, c));

        glBindVertexArray(gGpuCtx.vao);
        glPixelStorei(GL_PACK_ALIGNMENT, 1);

        cv::Mat tileBuf;
        for (int ty = 0; ty < dst.rows && ok; ty += fboH) {
            const int th = std::min(fboH, dst.rows - ty);
            for (int tx = 0; tx < dst.cols && ok; tx += fboW) {
                const int tw = std::min(fboW, dst.cols - tx);
                glViewport(0, 0, tw, th);

                glBindFramebuffer(GL_FRAMEBUFFER, chainEnhanceOnGpu ? fboWarp : fboDst);
                glUseProgram(gGpuCtx.ewaProgram);
                glActiveTexture(GL_TEXTURE0);
                glBindTexture(GL_TEXTURE_2D, srcTex);
                glUniform1i(gGpuCtx.ewaSrcTex, 0);
                glUniformMatrix3fv(gGpuCtx.ewaInvH, 1, GL_FALSE, invHColMajor);
                glUniform2f(gGpuCtx.ewaSrcSize, static_cast<float>(src.cols), static_cast<float>(src.rows));
                glUniform2f(gGpuCtx.ewaTileOffset, static_cast<float>(tx), static_cast<float>(ty));
                glDrawArrays(GL_TRIANGLES, 0, 3);

                if (chainEnhanceOnGpu) {
                    glBindFramebuffer(GL_FRAMEBUFFER, fboDst);
                    glUseProgram(gGpuCtx.enhProgram);
                    glActiveTexture(GL_TEXTURE0);
                    glBindTexture(GL_TEXTURE_2D, warpTex);
                    glUniform1i(gGpuCtx.enhWarpTex, 0);
                    glUniform2i(gGpuCtx.enhTexSize, tw, th);
                    glUniform1i(gGpuCtx.enhMode, enhanceMode);
                    glDrawArrays(GL_TRIANGLES, 0, 3);
                }

                if (tx == 0 && tw == dst.cols && dst.isContinuous()) {
                    glReadPixels(0, 0, tw, th, GL_RGBA, GL_UNSIGNED_BYTE, dst.ptr(ty));
                } else {
                    if (tileBuf.rows != th || tileBuf.cols != tw || tileBuf.type() != CV_8UC4) {
                        tileBuf.create(th, tw, CV_8UC4);
                    }
                    glReadPixels(0, 0, tw, th, GL_RGBA, GL_UNSIGNED_BYTE, tileBuf.data);
                    tileBuf.copyTo(dst(cv::Rect(tx, ty, tw, th)));
                }
                if (glGetError() != GL_NO_ERROR) ok = false;
            }
        }
        glBindVertexArray(0);
        glUseProgram(0);
    } else {
        ok = false;
    }

    glBindFramebuffer(GL_FRAMEBUFFER, 0);
    if (fboWarp) glDeleteFramebuffers(1, &fboWarp);
    glDeleteFramebuffers(1, &fboDst);
    if (warpTex) glDeleteTextures(1, &warpTex);
    glDeleteTextures(1, &dstTex);
    glDeleteTextures(1, &srcTex);
    eglMakeCurrent(gGpuCtx.display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);

    const double elapsedMs = std::chrono::duration<double, std::milli>(
        std::chrono::steady_clock::now() - startTime).count();
    if (ok) {
        __android_log_print(
            ANDROID_LOG_INFO, TAG,
            "GPU EWA%s %dx%d -> %dx%d in %.2f ms",
            chainEnhanceOnGpu ? "+Enhance" : "",
            src.cols, src.rows, dst.cols, dst.rows, elapsedMs);
    }
    return ok;
}

} // namespace

bool warpDocumentGpuEwa(const cv::Mat& src, const cv::Point2f srcCorners[4], cv::Mat& dst) {
    return warpGpuInternal(src, srcCorners, dst, -1);
}

bool warpAndEnhanceDocumentGpuEwa(
    const cv::Mat& src, const cv::Point2f srcCorners[4], cv::Mat& dst, int enhanceMode) {
    if (enhanceMode == 0 || enhanceMode == 2) {
        return warpGpuInternal(src, srcCorners, dst, enhanceMode);
    }
    if (!warpGpuInternal(src, srcCorners, dst, -1)) {
        return false;
    }
    cv::Mat enhanced;
    if (!applyEnhance(dst, enhanced, static_cast<EnhanceMode>(enhanceMode))) {
        return false;
    }
    enhanced.copyTo(dst);
    return true;
}

bool compositeMaskOnWhiteGpu(
    const cv::Mat& src, const uint8_t* maskBytes, int maskWidth, int maskHeight, cv::Mat& dst) {
    if (src.empty() || dst.empty() || !maskBytes || maskWidth <= 0 || maskHeight <= 0 ||
        src.type() != CV_8UC4 || dst.type() != CV_8UC4 || src.size() != dst.size()) {
        return false;
    }

    const auto startTime = std::chrono::steady_clock::now();
    std::lock_guard<std::mutex> lock(gGpuCtx.mutex);
    if (!ensureContextLocked()) return false;
    if (src.cols > gGpuCtx.maxTextureSize || src.rows > gGpuCtx.maxTextureSize ||
        maskWidth > gGpuCtx.maxTextureSize || maskHeight > gGpuCtx.maxTextureSize) {
        return false;
    }
    if (!eglMakeCurrent(gGpuCtx.display, gGpuCtx.surface, gGpuCtx.surface, gGpuCtx.context)) return false;

    while (glGetError() != GL_NO_ERROR) {}
    const cv::Mat contiguousSrc = src.isContinuous() ? src : src.clone();

    glActiveTexture(GL_TEXTURE0);
    GLuint srcTex = createRgbaTex(contiguousSrc.cols, contiguousSrc.rows, GL_RGBA8, GL_NEAREST, contiguousSrc.data);

    glActiveTexture(GL_TEXTURE1);
    GLuint maskTex = 0;
    glGenTextures(1, &maskTex);
    glBindTexture(GL_TEXTURE_2D, maskTex);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
    glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
    glTexImage2D(GL_TEXTURE_2D, 0, GL_R8, maskWidth, maskHeight, 0, GL_RED, GL_UNSIGNED_BYTE, maskBytes);

    GLuint dstTex = createRgbaTex(dst.cols, dst.rows, GL_RGBA8, GL_NEAREST, nullptr);
    GLuint fbo = 0;
    glGenFramebuffers(1, &fbo);
    glBindFramebuffer(GL_FRAMEBUFFER, fbo);
    glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, dstTex, 0);

    bool ok = glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE && glGetError() == GL_NO_ERROR;
    if (ok) {
        glViewport(0, 0, dst.cols, dst.rows);
        glUseProgram(gGpuCtx.maskProgram);
        glBindVertexArray(gGpuCtx.vao);
        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_2D, srcTex);
        glUniform1i(gGpuCtx.maskSrcTex, 0);
        glActiveTexture(GL_TEXTURE1);
        glBindTexture(GL_TEXTURE_2D, maskTex);
        glUniform1i(gGpuCtx.maskTex, 1);
        glUniform2f(gGpuCtx.maskDstSize, static_cast<float>(dst.cols), static_cast<float>(dst.rows));
        glDrawArrays(GL_TRIANGLES, 0, 3);

        glPixelStorei(GL_PACK_ALIGNMENT, 1);
        if (dst.isContinuous()) {
            glReadPixels(0, 0, dst.cols, dst.rows, GL_RGBA, GL_UNSIGNED_BYTE, dst.data);
        } else {
            cv::Mat packed(dst.rows, dst.cols, CV_8UC4);
            glReadPixels(0, 0, dst.cols, dst.rows, GL_RGBA, GL_UNSIGNED_BYTE, packed.data);
            packed.copyTo(dst);
        }
        if (glGetError() != GL_NO_ERROR) ok = false;
        glBindVertexArray(0);
        glUseProgram(0);
    }

    glBindFramebuffer(GL_FRAMEBUFFER, 0);
    glDeleteFramebuffers(1, &fbo);
    glDeleteTextures(1, &dstTex);
    glDeleteTextures(1, &maskTex);
    glDeleteTextures(1, &srcTex);
    eglMakeCurrent(gGpuCtx.display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);

    if (ok) {
        const double ms = std::chrono::duration<double, std::milli>(
            std::chrono::steady_clock::now() - startTime).count();
        __android_log_print(ANDROID_LOG_INFO, TAG, "GPU mask composite %dx%d in %.2f ms", dst.cols, dst.rows, ms);
    }
    return ok;
}

GLuint createR8Tex(int w, int h, const uint8_t* data) {
    GLuint tex = 0;
    glGenTextures(1, &tex);
    glBindTexture(GL_TEXTURE_2D, tex);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
    glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
    glTexImage2D(GL_TEXTURE_2D, 0, GL_R8, w, h, 0, GL_RED, GL_UNSIGNED_BYTE, data);
    return tex;
}

void buildYuvMat(const YuvRgbCoefficients& c, float mat[9]) {
    const float ys = static_cast<float>(c.yScale) / 256.0f;
    // Column-major 3x3 for mat3 * vec3(y - yOff, cb, cr)
    mat[0] = ys; mat[1] = ys; mat[2] = ys;
    mat[3] = 0.0f; mat[4] = -static_cast<float>(c.greenU) / 256.0f; mat[5] = static_cast<float>(c.blueU) / 256.0f;
    mat[6] = static_cast<float>(c.redV) / 256.0f; mat[7] = -static_cast<float>(c.greenV) / 256.0f; mat[8] = 0.0f;
}

bool fuseFramesGpu(
    const GpuYuvFrame& referenceYuv,
    const std::vector<GpuAlignedFrame>& aligned,
    bool hdr,
    bool toneHdr,
    int rotation,
    uint8_t* output,
    size_t outputStride) {
    if (!referenceYuv.y || !referenceYuv.u || !referenceYuv.v ||
        referenceYuv.width <= 0 || referenceYuv.height <= 0 ||
        aligned.empty() || aligned.size() > 3) {
        return false;
    }

    const int w = referenceYuv.width;
    const int h = referenceYuv.height;
    const int cw = (w + 1) / 2;
    const int ch = (h + 1) / 2;
    const int outW = (rotation == 90 || rotation == 270) ? h : w;
    const int outH = (rotation == 90 || rotation == 270) ? w : h;

    const auto startTime = std::chrono::steady_clock::now();
    std::lock_guard<std::mutex> lock(gGpuCtx.mutex);
    if (!ensureContextLocked()) return false;
    if (w > gGpuCtx.maxTextureSize || h > gGpuCtx.maxTextureSize ||
        outW > gGpuCtx.maxTextureSize || outH > gGpuCtx.maxTextureSize) {
        return false;
    }
    if (!eglMakeCurrent(gGpuCtx.display, gGpuCtx.surface, gGpuCtx.surface, gGpuCtx.context)) return false;

    while (glGetError() != GL_NO_ERROR) {}
    glActiveTexture(GL_TEXTURE0);
    GLuint refYTex = createR8Tex(w, h, referenceYuv.y);
    glActiveTexture(GL_TEXTURE1);
    GLuint refUTex = createR8Tex(cw, ch, referenceYuv.u);
    glActiveTexture(GL_TEXTURE2);
    GLuint refVTex = createR8Tex(cw, ch, referenceYuv.v);

    GLuint extraYTex[3] = {0, 0, 0};
    GLuint extraUTex[3] = {0, 0, 0};
    GLuint extraVTex[3] = {0, 0, 0};
    GLuint maskTex[3] = {0, 0, 0};
    const int count = static_cast<int>(aligned.size());
    for (int i = 0; i < count; ++i) {
        const auto& yf = aligned[i].yuv;
        glActiveTexture(GL_TEXTURE3 + i);
        extraYTex[i] = createR8Tex(yf.width, yf.height, yf.y);
        glActiveTexture(GL_TEXTURE6 + i);
        extraUTex[i] = createR8Tex((yf.width + 1) / 2, (yf.height + 1) / 2, yf.u);
        glActiveTexture(GL_TEXTURE9 + i);
        extraVTex[i] = createR8Tex((yf.width + 1) / 2, (yf.height + 1) / 2, yf.v);

        glActiveTexture(GL_TEXTURE12 + i);
        cv::Mat mask8;
        aligned[i].motionMask.convertTo(mask8, CV_8U, 255.0);
        const cv::Mat mCont = mask8.isContinuous() ? mask8 : mask8.clone();
        maskTex[i] = createR8Tex(mCont.cols, mCont.rows, mCont.data);
    }

    GLuint dstTex = createRgbaTex(outW, outH, GL_RGBA8, GL_NEAREST, nullptr);
    GLuint fbo = 0;
    glGenFramebuffers(1, &fbo);
    glBindFramebuffer(GL_FRAMEBUFFER, fbo);
    glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, dstTex, 0);

    bool ok = glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE && glGetError() == GL_NO_ERROR;
    if (ok) {
        glViewport(0, 0, outW, outH);
        glUseProgram(gGpuCtx.fuseProgram);
        glBindVertexArray(gGpuCtx.vao);

        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_2D, refYTex);
        glUniform1i(gGpuCtx.fuseRefY, 0);
        glActiveTexture(GL_TEXTURE1);
        glBindTexture(GL_TEXTURE_2D, refUTex);
        glUniform1i(gGpuCtx.fuseRefU, 1);
        glActiveTexture(GL_TEXTURE2);
        glBindTexture(GL_TEXTURE_2D, refVTex);
        glUniform1i(gGpuCtx.fuseRefV, 2);

        float refMat[9];
        buildYuvMat(referenceYuv.colour, refMat);
        glUniformMatrix3fv(gGpuCtx.fuseRefYuvMat, 1, GL_FALSE, refMat);
        glUniform1f(gGpuCtx.fuseRefYOffset, static_cast<float>(referenceYuv.colour.yOffset));

        for (int i = 0; i < 3; ++i) {
            glActiveTexture(GL_TEXTURE3 + i);
            glBindTexture(GL_TEXTURE_2D, (i < count) ? extraYTex[i] : refYTex);
            glUniform1i(gGpuCtx.fuseExtraY[i], 3 + i);

            glActiveTexture(GL_TEXTURE6 + i);
            glBindTexture(GL_TEXTURE_2D, (i < count) ? extraUTex[i] : refUTex);
            glUniform1i(gGpuCtx.fuseExtraU[i], 6 + i);

            glActiveTexture(GL_TEXTURE9 + i);
            glBindTexture(GL_TEXTURE_2D, (i < count) ? extraVTex[i] : refVTex);
            glUniform1i(gGpuCtx.fuseExtraV[i], 9 + i);

            glActiveTexture(GL_TEXTURE12 + i);
            glBindTexture(GL_TEXTURE_2D, (i < count) ? maskTex[i] : refYTex);
            glUniform1i(gGpuCtx.fuseMaskTex[i], 12 + i);

            if (i < count) {
                float exMat[9];
                buildYuvMat(aligned[i].yuv.colour, exMat);
                glUniformMatrix3fv(gGpuCtx.fuseExtraYuvMat[i], 1, GL_FALSE, exMat);
                glUniform1f(gGpuCtx.fuseExtraYOffset[i], static_cast<float>(aligned[i].yuv.colour.yOffset));
                glUniformMatrix3fv(gGpuCtx.fuseInvH[i], 1, GL_FALSE, aligned[i].invH);
                glUniform1f(gGpuCtx.fuseGain[i], aligned[i].gain);
            }
        }
        glUniform1i(gGpuCtx.fuseExtraCount, count);
        glUniform1i(gGpuCtx.fuseHdr, hdr ? 1 : 0);
        glUniform1i(gGpuCtx.fuseToneHdr, toneHdr ? 1 : 0);
        glUniform1i(gGpuCtx.fuseRotation, rotation);
        glUniform2f(gGpuCtx.fuseRefSize, static_cast<float>(w), static_cast<float>(h));

        glDrawArrays(GL_TRIANGLES, 0, 3);
        glPixelStorei(GL_PACK_ALIGNMENT, 1);

        if (outputStride == static_cast<size_t>(outW) * 4) {
            glReadPixels(0, 0, outW, outH, GL_RGBA, GL_UNSIGNED_BYTE, output);
        } else {
            cv::Mat packed(outH, outW, CV_8UC4);
            glReadPixels(0, 0, outW, outH, GL_RGBA, GL_UNSIGNED_BYTE, packed.data);
            for (int y = 0; y < outH; ++y) {
                std::memcpy(output + static_cast<size_t>(y) * outputStride, packed.ptr(y), static_cast<size_t>(outW) * 4);
            }
        }
        if (glGetError() != GL_NO_ERROR) ok = false;
        glBindVertexArray(0);
        glUseProgram(0);
    }

    glBindFramebuffer(GL_FRAMEBUFFER, 0);
    glDeleteFramebuffers(1, &fbo);
    glDeleteTextures(1, &dstTex);
    for (int i = 0; i < count; ++i) {
        if (extraYTex[i]) glDeleteTextures(1, &extraYTex[i]);
        if (extraUTex[i]) glDeleteTextures(1, &extraUTex[i]);
        if (extraVTex[i]) glDeleteTextures(1, &extraVTex[i]);
        if (maskTex[i]) glDeleteTextures(1, &maskTex[i]);
    }
    glDeleteTextures(1, &refVTex);
    glDeleteTextures(1, &refUTex);
    glDeleteTextures(1, &refYTex);
    eglMakeCurrent(gGpuCtx.display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);

    if (ok) {
        const double ms = std::chrono::duration<double, std::milli>(
            std::chrono::steady_clock::now() - startTime).count();
        __android_log_print(ANDROID_LOG_INFO, TAG, "GPU YUV burst fusion (%d frames) %dx%d in %.2f ms", count + 1, outW, outH, ms);
    }
    return ok;
}

#else

bool warpDocumentGpuEwa(const cv::Mat&, const cv::Point2f[4], cv::Mat&) {
    return false;
}

bool warpAndEnhanceDocumentGpuEwa(const cv::Mat&, const cv::Point2f[4], cv::Mat&, int) {
    return false;
}

bool compositeMaskOnWhiteGpu(const cv::Mat&, const uint8_t*, int, int, cv::Mat&) {
    return false;
}

bool fuseFramesGpu(
    const GpuYuvFrame&, const std::vector<GpuAlignedFrame>&, bool, bool, int, uint8_t*, size_t) {
    return false;
}

#endif
