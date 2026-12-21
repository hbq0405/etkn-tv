package xyz.etkn.tv;

import android.graphics.Bitmap;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLES20;
import android.opengl.GLUtils;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * TV 端实时照片美化渲染器：
 * 优先在独立 GL 线程使用硬件 OpenGL ES 2.0（EGL 离屏 FBO + 与 Web 端同源的单遍片元着色器，
 * 支持自适应曝光、白平衡、暗部/高光、肤色保护自然鲜活、边缘保护轻度柔肤与微反差清晰度）；
 * 若电视芯片离屏 EGL 不可用或出错，自动无缝回落至纯 Java 快速 CPU 管线。
 */
final class PhotoBeautifier {
    private static final int ANALYSIS_SIZE = 96;

    // GLUtils.texImage2D 将 Bitmap 第 0 行写入纹理 v=0，glReadPixels 从 FBO 底部 y=0 读出给 Bitmap 第 0 行，
    // 因此不翻转 v_uv.y 即可直接输出正向 Bitmap，零额外垂直翻转开销。
    private static final String VERT_SHADER =
            "attribute vec2 a_pos;\n"
            + "varying vec2 v_uv;\n"
            + "void main() {\n"
            + "  v_uv = a_pos * 0.5 + 0.5;\n"
            + "  gl_Position = vec4(a_pos, 0.0, 1.0);\n"
            + "}\n";

    // 使用高兼容 GLSL ES 1.00（规避 Mali/Adreno 上 pow(负数/0, y) 产生 NaN 的驱动坑）。
    private static final String FRAG_SHADER =
            "precision mediump float;\n"
            + "uniform sampler2D u_tex;\n"
            + "uniform vec2 u_texel;\n"
            + "uniform vec3 u_wbGain;\n"
            + "uniform float u_exposure;\n"
            + "uniform float u_shadowLift;\n"
            + "uniform float u_highlightCompress;\n"
            + "uniform float u_blackPoint;\n"
            + "uniform float u_whitePoint;\n"
            + "uniform float u_contrast;\n"
            + "uniform float u_vibrance;\n"
            + "uniform float u_warmth;\n"
            + "uniform float u_clarity;\n"
            + "uniform float u_skinLift;\n"
            + "uniform float u_skinSmooth;\n"
            + "uniform float u_filmMood;\n"
            + "uniform float u_strength;\n"
            + "varying vec2 v_uv;\n"
            + "\n"
            + "float getLuma(vec3 c) {\n"
            + "  return dot(c, vec3(0.2126, 0.7152, 0.0722));\n"
            + "}\n"
            + "\n"
            + "float skinMaskOf(vec3 rgb) {\n"
            + "  float y  =  0.299 * rgb.r + 0.587 * rgb.g + 0.114 * rgb.b;\n"
            + "  float cb = -0.168736 * rgb.r - 0.331264 * rgb.g + 0.5 * rgb.b + 0.5;\n"
            + "  float cr =  0.5 * rgb.r - 0.418688 * rgb.g - 0.081312 * rgb.b + 0.5;\n"
            + "  float yOk  = smoothstep(0.14, 0.32, y) * (1.0 - smoothstep(0.86, 0.98, y));\n"
            + "  float cbOk = smoothstep(0.28, 0.36, cb) * (1.0 - smoothstep(0.47, 0.54, cb));\n"
            + "  float crOk = smoothstep(0.51, 0.56, cr) * (1.0 - smoothstep(0.66, 0.73, cr));\n"
            + "  return yOk * cbOk * crOk;\n"
            + "}\n"
            + "\n"
            + "void main() {\n"
            + "  vec4 origSample = texture2D(u_tex, v_uv);\n"
            + "  vec3 orig = origSample.rgb;\n"
            + "  if (u_strength <= 0.001) {\n"
            + "    gl_FragColor = vec4(orig, 1.0);\n"
            + "    return;\n"
            + "  }\n"
            + "\n"
            + "  vec2 d = u_texel * 1.35;\n"
            + "  vec3 n0 = texture2D(u_tex, v_uv + vec2(-d.x, -d.y)).rgb;\n"
            + "  vec3 n1 = texture2D(u_tex, v_uv + vec2( 0.0, -d.y)).rgb;\n"
            + "  vec3 n2 = texture2D(u_tex, v_uv + vec2( d.x, -d.y)).rgb;\n"
            + "  vec3 n3 = texture2D(u_tex, v_uv + vec2(-d.x,  0.0)).rgb;\n"
            + "  vec3 n4 = texture2D(u_tex, v_uv + vec2( d.x,  0.0)).rgb;\n"
            + "  vec3 n5 = texture2D(u_tex, v_uv + vec2(-d.x,  d.y)).rgb;\n"
            + "  vec3 n6 = texture2D(u_tex, v_uv + vec2( 0.0,  d.y)).rgb;\n"
            + "  vec3 n7 = texture2D(u_tex, v_uv + vec2( d.x,  d.y)).rgb;\n"
            + "\n"
            + "  float skin = skinMaskOf(orig);\n"
            + "  vec3 col = orig;\n"
            + "\n"
            + "  if (u_skinSmooth > 0.01 && skin > 0.02) {\n"
            + "    float cL = getLuma(orig);\n"
            + "    float invSigma2 = 217.0139;\n"
            + "    vec3 acc = orig * 1.5;\n"
            + "    float wSum = 1.5;\n"
            + "    float dl; float w;\n"
            + "    dl = getLuma(n0) - cL; w = exp(-(dl * dl) * invSigma2); acc += n0 * w; wSum += w;\n"
            + "    dl = getLuma(n1) - cL; w = exp(-(dl * dl) * invSigma2); acc += n1 * w; wSum += w;\n"
            + "    dl = getLuma(n2) - cL; w = exp(-(dl * dl) * invSigma2); acc += n2 * w; wSum += w;\n"
            + "    dl = getLuma(n3) - cL; w = exp(-(dl * dl) * invSigma2); acc += n3 * w; wSum += w;\n"
            + "    dl = getLuma(n4) - cL; w = exp(-(dl * dl) * invSigma2); acc += n4 * w; wSum += w;\n"
            + "    dl = getLuma(n5) - cL; w = exp(-(dl * dl) * invSigma2); acc += n5 * w; wSum += w;\n"
            + "    dl = getLuma(n6) - cL; w = exp(-(dl * dl) * invSigma2); acc += n6 * w; wSum += w;\n"
            + "    dl = getLuma(n7) - cL; w = exp(-(dl * dl) * invSigma2); acc += n7 * w; wSum += w;\n"
            + "    col = mix(col, acc / wSum, skin * u_skinSmooth);\n"
            + "  }\n"
            + "\n"
            + "  if (u_clarity > 0.01) {\n"
            + "    vec3 blur = (n0 + n2 + n5 + n7 + (n1 + n3 + n4 + n6) * 2.0 + orig * 4.0) / 16.0;\n"
            + "    vec3 detail = col - blur;\n"
            + "    float clarityAmt = u_clarity * (1.0 - skin * 0.65);\n"
            + "    col = clamp(col + detail * clarityAmt * 1.25, 0.0, 1.0);\n"
            + "  }\n"
            + "\n"
            + "  col *= u_wbGain * exp2(u_exposure);\n"
            + "  col = clamp(col, 0.0, 1.45);\n"
            + "\n"
            + "  float span = max(0.25, u_whitePoint - u_blackPoint);\n"
            + "  col = clamp((col - u_blackPoint) / span, 0.0, 1.4);\n"
            + "\n"
            + "  float luma = max(0.0001, getLuma(col));\n"
            + "  float smBase = 1.0 - smoothstep(0.0, 0.62, luma);\n"
            + "  float shadowMask = smBase > 0.0001 ? pow(smBase, 1.65) * smoothstep(0.006, 0.075, luma) : 0.0;\n"
            + "  float targetLuma = luma + u_shadowLift * shadowMask * 0.36;\n"
            + "\n"
            + "  if (targetLuma > 0.68 && u_highlightCompress > 0.001) {\n"
            + "    float over = targetLuma - 0.68;\n"
            + "    float comp = over / (1.0 + over * (1.8 + u_highlightCompress * 3.2));\n"
            + "    targetLuma = 0.68 + mix(over, comp, u_highlightCompress);\n"
            + "  }\n"
            + "\n"
            + "  if (u_skinLift > 0.001 && skin > 0.01) {\n"
            + "    float faceDark = 1.0 - smoothstep(0.55, 0.88, targetLuma);\n"
            + "    targetLuma += skin * u_skinLift * faceDark * 0.18;\n"
            + "  }\n"
            + "\n"
            + "  float lumaRatio = clamp(targetLuma / luma, 0.55, 2.25);\n"
            + "  col = clamp(col * lumaRatio, 0.0, 1.0);\n"
            + "\n"
            + "  if (abs(u_contrast) > 0.001) {\n"
            + "    vec3 sCurve = col * col * (3.0 - 2.0 * col);\n"
            + "    col = mix(col, sCurve, clamp(u_contrast * 1.35, -0.3, 0.45));\n"
            + "  }\n"
            + "\n"
            + "  if (abs(u_warmth) > 0.001) {\n"
            + "    col.r = clamp(col.r + u_warmth * 0.14 * (1.0 - col.r * 0.4), 0.0, 1.0);\n"
            + "    col.b = clamp(col.b - u_warmth * 0.12 * (1.0 - col.b * 0.3), 0.0, 1.0);\n"
            + "  }\n"
            + "  if (u_filmMood > 0.01) {\n"
            + "    float fl = getLuma(col);\n"
            + "    vec3 filmShadow = vec3(0.014, 0.020, 0.028) * (1.0 - smoothstep(0.0, 0.42, fl));\n"
            + "    vec3 filmHi = vec3(0.028, 0.014, -0.012) * smoothstep(0.48, 0.95, fl);\n"
            + "    col = clamp(col * 0.96 + 0.02 + filmShadow + filmHi, 0.0, 1.0);\n"
            + "  }\n"
            + "\n"
            + "  if (abs(u_vibrance) > 0.001) {\n"
            + "    float mx = max(col.r, max(col.g, col.b));\n"
            + "    float mn = min(col.r, min(col.g, col.b));\n"
            + "    float sat = mx - mn;\n"
            + "    float vibAmt = u_vibrance * (1.0 - sat) * (1.0 - skin * 0.58);\n"
            + "    float gray = getLuma(col);\n"
            + "    col = clamp(mix(vec3(gray), col, 1.0 + vibAmt), 0.0, 1.0);\n"
            + "  }\n"
            + "\n"
            + "  vec3 finalRgb = mix(orig, col, clamp(u_strength, 0.0, 1.0));\n"
            + "  gl_FragColor = vec4(clamp(finalRgb, 0.0, 1.0), 1.0);\n"
            + "}\n";

    private static final float[] QUAD_COORDS = {-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f};

    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "etkn-photo-beautify");
        t.setDaemon(true);
        return t;
    });

    private volatile boolean released = false;

    // 以下字段仅在 executor 单线程上访问，保证 EGL 上下文线程亲和。
    private boolean glReady = false;
    private boolean glDisabled = false;
    private EGLDisplay eglDisplay = EGL14.EGL_NO_DISPLAY;
    private EGLContext eglContext = EGL14.EGL_NO_CONTEXT;
    private EGLSurface eglSurface = EGL14.EGL_NO_SURFACE;
    private int program = 0;
    private int srcTex = 0;
    private int dstTex = 0;
    private int fbo = 0;
    private int fboW = 0;
    private int fboH = 0;
    private int maxTexSize = 2048;
    private FloatBuffer quadBuf;
    private ByteBuffer readBuf;
    private final int[] analysisPixels = new int[ANALYSIS_SIZE * ANALYSIS_SIZE];

    private int locPos = -1;
    private int locTex = -1;
    private int locTexel = -1;
    private int locWbGain = -1;
    private int locExposure = -1;
    private int locShadowLift = -1;
    private int locHighlightCompress = -1;
    private int locBlackPoint = -1;
    private int locWhitePoint = -1;
    private int locContrast = -1;
    private int locVibrance = -1;
    private int locWarmth = -1;
    private int locClarity = -1;
    private int locSkinLift = -1;
    private int locSkinSmooth = -1;
    private int locFilmMood = -1;
    private int locStrength = -1;

    void beautifyAsync(Bitmap src, String presetId, int strengthPct, Consumer<Bitmap> callback) {
        if (callback == null) return;
        if (released || src == null || src.isRecycled()) {
            callback.accept(src);
            return;
        }
        String preset = PhotoBeautifyMath.normalizePreset(presetId);
        int clampedPct = PhotoBeautifyMath.clampStrength(strengthPct);
        if (PhotoBeautifyMath.PRESET_OFF.equals(preset) || clampedPct <= 0) {
            callback.accept(src);
            return;
        }
        try {
            executor.execute(() -> {
                if (released || src.isRecycled()) {
                    callback.accept(src);
                    return;
                }
                Bitmap result = beautifyOnWorker(src, preset, clampedPct / 100f);
                callback.accept(result != null ? result : src);
            });
        } catch (Exception rejected) {
            callback.accept(src);
        }
    }

    void release() {
        if (released) return;
        released = true;
        try {
            executor.execute(this::destroyGl);
        } catch (Exception ignored) {
        }
        executor.shutdown();
    }

    private Bitmap beautifyOnWorker(Bitmap src, String preset, float strength) {
        if (src == null || src.isRecycled()) return src;
        int w = src.getWidth();
        int h = src.getHeight();
        if (w <= 0 || h <= 0) return src;

        PhotoBeautifyMath.Stats stats = analyzeBitmap(src);
        PhotoBeautifyMath.Adjustments adj = PhotoBeautifyMath.computeAdjustments(stats, preset);

        if (!glDisabled) {
            Bitmap gpuOut = renderWithGl(src, adj, strength);
            if (gpuOut != null) return gpuOut;
        }
        return renderWithCpu(src, adj, strength);
    }

    private PhotoBeautifyMath.Stats analyzeBitmap(Bitmap src) {
        Bitmap small = null;
        try {
            small = Bitmap.createScaledBitmap(src, ANALYSIS_SIZE, ANALYSIS_SIZE, true);
            small.getPixels(analysisPixels, 0, ANALYSIS_SIZE, 0, 0, ANALYSIS_SIZE, ANALYSIS_SIZE);
            return PhotoBeautifyMath.analyzeArgbStats(analysisPixels, ANALYSIS_SIZE, ANALYSIS_SIZE);
        } catch (Throwable ignored) {
            return PhotoBeautifyMath.defaultStats();
        } finally {
            if (small != null && small != src && !small.isRecycled()) {
                small.recycle();
            }
        }
    }

    private boolean ensureGl() {
        if (glReady) return true;
        if (glDisabled) return false;
        try {
            eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
            if (eglDisplay == EGL14.EGL_NO_DISPLAY) {
                disableGl();
                return false;
            }
            int[] version = new int[2];
            if (!EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) {
                disableGl();
                return false;
            }
            int[] configAttribs = {
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_NONE
            };
            EGLConfig[] configs = new EGLConfig[1];
            int[] numConfigs = new int[1];
            if (!EGL14.eglChooseConfig(eglDisplay, configAttribs, 0, configs, 0, 1, numConfigs, 0)
                    || numConfigs[0] <= 0 || configs[0] == null) {
                disableGl();
                return false;
            }
            int[] pbufferAttribs = {
                EGL14.EGL_WIDTH, 1,
                EGL14.EGL_HEIGHT, 1,
                EGL14.EGL_NONE
            };
            eglSurface = EGL14.eglCreatePbufferSurface(eglDisplay, configs[0], pbufferAttribs, 0);
            if (eglSurface == EGL14.EGL_NO_SURFACE) {
                disableGl();
                return false;
            }
            int[] ctxAttribs = {
                EGL14.EGL_CONTEXT_CLIENT_VERSION, 2,
                EGL14.EGL_NONE
            };
            eglContext = EGL14.eglCreateContext(eglDisplay, configs[0], EGL14.EGL_NO_CONTEXT, ctxAttribs, 0);
            if (eglContext == EGL14.EGL_NO_CONTEXT) {
                disableGl();
                return false;
            }
            if (!EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) {
                disableGl();
                return false;
            }

            int[] maxTex = new int[1];
            GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_SIZE, maxTex, 0);
            if (maxTex[0] > 0) maxTexSize = maxTex[0];

            program = buildProgram(VERT_SHADER, FRAG_SHADER);
            if (program == 0) {
                disableGl();
                return false;
            }
            locPos = GLES20.glGetAttribLocation(program, "a_pos");
            locTex = GLES20.glGetUniformLocation(program, "u_tex");
            locTexel = GLES20.glGetUniformLocation(program, "u_texel");
            locWbGain = GLES20.glGetUniformLocation(program, "u_wbGain");
            locExposure = GLES20.glGetUniformLocation(program, "u_exposure");
            locShadowLift = GLES20.glGetUniformLocation(program, "u_shadowLift");
            locHighlightCompress = GLES20.glGetUniformLocation(program, "u_highlightCompress");
            locBlackPoint = GLES20.glGetUniformLocation(program, "u_blackPoint");
            locWhitePoint = GLES20.glGetUniformLocation(program, "u_whitePoint");
            locContrast = GLES20.glGetUniformLocation(program, "u_contrast");
            locVibrance = GLES20.glGetUniformLocation(program, "u_vibrance");
            locWarmth = GLES20.glGetUniformLocation(program, "u_warmth");
            locClarity = GLES20.glGetUniformLocation(program, "u_clarity");
            locSkinLift = GLES20.glGetUniformLocation(program, "u_skinLift");
            locSkinSmooth = GLES20.glGetUniformLocation(program, "u_skinSmooth");
            locFilmMood = GLES20.glGetUniformLocation(program, "u_filmMood");
            locStrength = GLES20.glGetUniformLocation(program, "u_strength");

            int[] textures = new int[2];
            GLES20.glGenTextures(2, textures, 0);
            srcTex = textures[0];
            dstTex = textures[1];
            configureTexture(srcTex);
            configureTexture(dstTex);

            int[] fbos = new int[1];
            GLES20.glGenFramebuffers(1, fbos, 0);
            fbo = fbos[0];

            quadBuf = ByteBuffer.allocateDirect(QUAD_COORDS.length * 4)
                    .order(ByteOrder.nativeOrder())
                    .asFloatBuffer();
            quadBuf.put(QUAD_COORDS);
            quadBuf.position(0);

            if (GLES20.glGetError() != GLES20.GL_NO_ERROR) {
                disableGl();
                return false;
            }
            glReady = true;
            return true;
        } catch (Throwable ignored) {
            disableGl();
            return false;
        }
    }

    private static void configureTexture(int texId) {
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
    }

    private static int buildProgram(String vsSrc, String fsSrc) {
        int vs = compileShader(GLES20.GL_VERTEX_SHADER, vsSrc);
        if (vs == 0) return 0;
        int fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fsSrc);
        if (fs == 0) {
            GLES20.glDeleteShader(vs);
            return 0;
        }
        int prog = GLES20.glCreateProgram();
        GLES20.glAttachShader(prog, vs);
        GLES20.glAttachShader(prog, fs);
        GLES20.glLinkProgram(prog);
        GLES20.glDeleteShader(vs);
        GLES20.glDeleteShader(fs);
        int[] linkStatus = new int[1];
        GLES20.glGetProgramiv(prog, GLES20.GL_LINK_STATUS, linkStatus, 0);
        if (linkStatus[0] == 0) {
            GLES20.glDeleteProgram(prog);
            return 0;
        }
        return prog;
    }

    private static int compileShader(int type, String src) {
        int shader = GLES20.glCreateShader(type);
        if (shader == 0) return 0;
        GLES20.glShaderSource(shader, src);
        GLES20.glCompileShader(shader);
        int[] status = new int[1];
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0);
        if (status[0] == 0) {
            GLES20.glDeleteShader(shader);
            return 0;
        }
        return shader;
    }

    private Bitmap renderWithGl(Bitmap src, PhotoBeautifyMath.Adjustments adj, float strength) {
        if (!ensureGl()) return null;
        int w = src.getWidth();
        int h = src.getHeight();
        if (w > maxTexSize || h > maxTexSize) return null;

        Bitmap upload = src;
        boolean ownsUpload = false;
        try {
            if (src.getConfig() != Bitmap.Config.ARGB_8888) {
                upload = src.copy(Bitmap.Config.ARGB_8888, false);
                if (upload == null) return null;
                ownsUpload = true;
            }

            if (fboW != w || fboH != h) {
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, dstTex);
                GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0,
                        GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null);
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo);
                GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
                        GLES20.GL_TEXTURE_2D, dstTex, 0);
                int fbStatus = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER);
                if (fbStatus != GLES20.GL_FRAMEBUFFER_COMPLETE) {
                    disableGl();
                    return null;
                }
                fboW = w;
                fboH = h;
            } else {
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo);
            }

            GLES20.glViewport(0, 0, w, h);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, srcTex);
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, upload, 0);

            GLES20.glUseProgram(program);
            GLES20.glUniform1i(locTex, 0);
            GLES20.glUniform2f(locTexel, 1f / w, 1f / h);
            GLES20.glUniform3f(locWbGain, adj.wbR, adj.wbG, adj.wbB);
            GLES20.glUniform1f(locExposure, adj.exposure);
            GLES20.glUniform1f(locShadowLift, adj.shadowLift);
            GLES20.glUniform1f(locHighlightCompress, adj.highlightCompress);
            GLES20.glUniform1f(locBlackPoint, adj.blackPoint);
            GLES20.glUniform1f(locWhitePoint, adj.whitePoint);
            GLES20.glUniform1f(locContrast, adj.contrast);
            GLES20.glUniform1f(locVibrance, adj.vibrance);
            GLES20.glUniform1f(locWarmth, adj.warmth);
            GLES20.glUniform1f(locClarity, adj.clarity);
            GLES20.glUniform1f(locSkinLift, adj.skinLift);
            GLES20.glUniform1f(locSkinSmooth, adj.skinSmooth);
            GLES20.glUniform1f(locFilmMood, adj.filmMood);
            GLES20.glUniform1f(locStrength, PhotoBeautifyMath.clamp(strength, 0f, 1f));

            quadBuf.position(0);
            GLES20.glEnableVertexAttribArray(locPos);
            GLES20.glVertexAttribPointer(locPos, 2, GLES20.GL_FLOAT, false, 0, quadBuf);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
            GLES20.glDisableVertexAttribArray(locPos);

            int needed = w * h * 4;
            if (readBuf == null || readBuf.capacity() < needed) {
                readBuf = ByteBuffer.allocateDirect(needed).order(ByteOrder.nativeOrder());
            }
            readBuf.clear();
            readBuf.limit(needed);
            GLES20.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, readBuf);
            if (GLES20.glGetError() != GLES20.GL_NO_ERROR) {
                disableGl();
                return null;
            }
            readBuf.rewind();

            Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            out.copyPixelsFromBuffer(readBuf);
            return out;
        } catch (Throwable ignored) {
            disableGl();
            return null;
        } finally {
            if (ownsUpload && !upload.isRecycled()) {
                upload.recycle();
            }
        }
    }

    private Bitmap renderWithCpu(Bitmap src, PhotoBeautifyMath.Adjustments adj, float strength) {
        try {
            int w = src.getWidth();
            int h = src.getHeight();
            int len = w * h;
            int[] pixels = new int[len];
            src.getPixels(pixels, 0, w, 0, 0, w, h);
            PhotoBeautifyMath.beautifyArgbCpu(pixels, pixels, len, adj, strength);
            Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            out.setPixels(pixels, 0, w, 0, 0, w, h);
            return out;
        } catch (Throwable ignored) {
            return src;
        }
    }

    private void disableGl() {
        glDisabled = true;
        destroyGl();
    }

    private void destroyGl() {
        glReady = false;
        fboW = 0;
        fboH = 0;
        readBuf = null;
        if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
            try {
                if (eglContext != EGL14.EGL_NO_CONTEXT && eglSurface != EGL14.EGL_NO_SURFACE) {
                    EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext);
                    if (fbo != 0) {
                        GLES20.glDeleteFramebuffers(1, new int[]{fbo}, 0);
                        fbo = 0;
                    }
                    if (srcTex != 0 || dstTex != 0) {
                        GLES20.glDeleteTextures(2, new int[]{srcTex, dstTex}, 0);
                        srcTex = 0;
                        dstTex = 0;
                    }
                    if (program != 0) {
                        GLES20.glDeleteProgram(program);
                        program = 0;
                    }
                }
                EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
                if (eglSurface != EGL14.EGL_NO_SURFACE) {
                    EGL14.eglDestroySurface(eglDisplay, eglSurface);
                    eglSurface = EGL14.EGL_NO_SURFACE;
                }
                if (eglContext != EGL14.EGL_NO_CONTEXT) {
                    EGL14.eglDestroyContext(eglDisplay, eglContext);
                    eglContext = EGL14.EGL_NO_CONTEXT;
                }
                EGL14.eglTerminate(eglDisplay);
            } catch (Throwable ignored) {
            }
            eglDisplay = EGL14.EGL_NO_DISPLAY;
        }
    }
}
