package android.graphics;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.SurfaceTexture;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLExt;
import android.opengl.EGLSurface;
import android.opengl.GLES11Ext;
import android.opengl.GLES30;
import android.opengl.GLUtils;
import android.os.Handler;
import android.os.HandlerThread;
import android.view.Surface;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.WeakHashMap;

final class RenderEffectRenderer {

    private static final float[] QUAD_VERTICES = {
            -1.0f, -1.0f, 0.0f, 0.0f,
             1.0f, -1.0f, 1.0f, 0.0f,
            -1.0f,  1.0f, 0.0f, 1.0f,
             1.0f,  1.0f, 1.0f, 1.0f
    };

    private static final int[] COLOR_ATTACHMENTS = {GLES30.GL_COLOR_ATTACHMENT0};

    private static final String HEADER_ES3 =
            "#version 300 es\nprecision mediump float;\n";

    private static final String STANDARD_VERTEX_SHADER = HEADER_ES3 +
            "layout(location = 0) in vec4 aPosition;\n" +
            "layout(location = 1) in vec2 aTexCoord;\n" +
            "out vec2 vTexCoord;\n" +
            "void main() { gl_Position = aPosition; vTexCoord = aTexCoord; }\n";

    private static final String EXTERNAL_VERTEX_SHADER =
            "attribute vec4 aPosition;\n" +
            "attribute vec4 aTexCoord;\n" +
            "uniform mat4 uTransformMatrix;\n" +
            "varying vec2 vTexCoord;\n" +
            "void main() { gl_Position = aPosition; vTexCoord = (uTransformMatrix * aTexCoord).xy; }\n";

    private static final String EXTERNAL_FRAGMENT_SHADER =
            "#extension GL_OES_EGL_image_external : require\n" +
            "precision mediump float;\n" +
            "uniform samplerExternalOES uTexture;\n" +
            "varying vec2 vTexCoord;\n" +
            "void main() { gl_FragColor = texture2D(uTexture, vTexCoord); }\n";

    private static final String PASSTHROUGH_FRAGMENT_SHADER = HEADER_ES3 +
            "uniform sampler2D uTexture;\nin vec2 vTexCoord;\nout vec4 fragColor;\n" +
            "void main() { fragColor = texture(uTexture, vTexCoord); }\n";

    private static final String TILE_SAMPLE_HELPER =
            "vec4 sampleTiled(sampler2D tex, vec2 uv, int tileMode) {\n" +
            "    if (tileMode == 1) return texture(tex, fract(uv));\n" +
            "    if (tileMode == 2) return texture(tex, abs(mod(uv - 1.0, 2.0) - 1.0));\n" +
            "    return texture(tex, clamp(uv, 0.0, 1.0));\n" +
            "}\n";

    private static final String KAWASE_DOWNSAMPLE_SHADER = HEADER_ES3 +
            "uniform sampler2D uTexture;\nuniform vec2 uHalfPixel;\nuniform int uTileMode;\n" +
            "in vec2 vTexCoord;\nout vec4 fragColor;\n" + TILE_SAMPLE_HELPER +
            "void main() {\n" +
            "    vec4 sum = sampleTiled(uTexture, vTexCoord, uTileMode) * 4.0\n" +
            "        + sampleTiled(uTexture, vTexCoord - uHalfPixel, uTileMode)\n" +
            "        + sampleTiled(uTexture, vTexCoord + uHalfPixel, uTileMode)\n" +
            "        + sampleTiled(uTexture, vTexCoord + vec2(uHalfPixel.x, -uHalfPixel.y), uTileMode)\n" +
            "        + sampleTiled(uTexture, vTexCoord - vec2(uHalfPixel.x, -uHalfPixel.y), uTileMode);\n" +
            "    fragColor = sum * 0.125;\n" +
            "}\n";

    private static final String KAWASE_UPSAMPLE_SHADER = HEADER_ES3 +
            "uniform sampler2D uTexture;\nuniform vec2 uHalfPixel;\nuniform int uTileMode;\n" +
            "in vec2 vTexCoord;\nout vec4 fragColor;\n" + TILE_SAMPLE_HELPER +
            "void main() {\n" +
            "    vec4 sum = sampleTiled(uTexture, vTexCoord + vec2(-uHalfPixel.x * 2.0, 0.0), uTileMode)\n" +
            "        + sampleTiled(uTexture, vTexCoord + vec2(uHalfPixel.x * 2.0, 0.0), uTileMode)\n" +
            "        + sampleTiled(uTexture, vTexCoord + vec2(0.0, uHalfPixel.y * 2.0), uTileMode)\n" +
            "        + sampleTiled(uTexture, vTexCoord + vec2(0.0, -uHalfPixel.y * 2.0), uTileMode)\n" +
            "        + (sampleTiled(uTexture, vTexCoord + vec2(-uHalfPixel.x, uHalfPixel.y), uTileMode)\n" +
            "         + sampleTiled(uTexture, vTexCoord + vec2(uHalfPixel.x, uHalfPixel.y), uTileMode)\n" +
            "         + sampleTiled(uTexture, vTexCoord + vec2(uHalfPixel.x, -uHalfPixel.y), uTileMode)\n" +
            "         + sampleTiled(uTexture, vTexCoord + vec2(-uHalfPixel.x, -uHalfPixel.y), uTileMode)) * 2.0;\n" +
            "    fragColor = sum / 12.0;\n" +
            "}\n";

    private static final String COLOR_MATRIX_SHADER = HEADER_ES3 +
            "uniform sampler2D uTexture;\nuniform float uMatrix[20];\n" +
            "in vec2 vTexCoord;\nout vec4 fragColor;\n" +
            "void main() {\n" +
            "    vec4 c = texture(uTexture, vTexCoord);\n" +
            "    vec4 u = c.a > 0.0 ? vec4(c.rgb / c.a, c.a) : vec4(0.0);\n" +
            "    vec4 res = clamp(vec4(\n" +
            "        uMatrix[0]*u.r + uMatrix[1]*u.g + uMatrix[2]*u.b + uMatrix[3]*u.a + uMatrix[4]/255.0,\n" +
            "        uMatrix[5]*u.r + uMatrix[6]*u.g + uMatrix[7]*u.b + uMatrix[8]*u.a + uMatrix[9]/255.0,\n" +
            "        uMatrix[10]*u.r + uMatrix[11]*u.g + uMatrix[12]*u.b + uMatrix[13]*u.a + uMatrix[14]/255.0,\n" +
            "        uMatrix[15]*u.r + uMatrix[16]*u.g + uMatrix[17]*u.b + uMatrix[18]*u.a + uMatrix[19]/255.0), 0.0, 1.0);\n" +
            "    fragColor = vec4(res.rgb * res.a, res.a);\n" +
            "}\n";

    private static final String OFFSET_SHADER = HEADER_ES3 +
            "uniform sampler2D uTexture;\nuniform vec2 uOffsetUv;\n" +
            "in vec2 vTexCoord;\nout vec4 fragColor;\n" +
            "void main() {\n" +
            "    vec2 uv = vec2(vTexCoord.x - uOffsetUv.x, vTexCoord.y + uOffsetUv.y);\n" +
            "    fragColor = (uv.x < 0.0 || uv.x > 1.0 || uv.y < 0.0 || uv.y > 1.0) ? vec4(0.0) : texture(uTexture, uv);\n" +
            "}\n";

    private static final String BITMAP_RECT_SHADER = HEADER_ES3 +
            "uniform sampler2D uTexture;\nuniform vec4 uSrcNorm;\nuniform vec4 uDstNorm;\n" +
            "in vec2 vTexCoord;\nout vec4 fragColor;\n" +
            "void main() {\n" +
            "    vec2 sc = vec2(vTexCoord.x, 1.0 - vTexCoord.y);\n" +
            "    if (sc.x < uDstNorm.x || sc.x > uDstNorm.z || sc.y < uDstNorm.y || sc.y > uDstNorm.w) { fragColor = vec4(0.0); return; }\n" +
            "    vec2 local = (sc - uDstNorm.xy) / max(uDstNorm.zw - uDstNorm.xy, vec2(0.0001));\n" +
            "    fragColor = texture(uTexture, uSrcNorm.xy + local * (uSrcNorm.zw - uSrcNorm.xy));\n" +
            "}\n";

    private static final String BLEND_SHADER = HEADER_ES3 +
            "uniform sampler2D uDestinationTexture;\nuniform sampler2D uSourceTexture;\nuniform int uBlendMode;\n" +
            "in vec2 vTexCoord;\nout vec4 fragColor;\n" +
            "float lum(vec3 c) { return dot(c, vec3(0.3, 0.59, 0.11)); }\n" +
            "float sat(vec3 c) { return max(max(c.r, c.g), c.b) - min(min(c.r, c.g), c.b); }\n" +
            "vec3 setSat(vec3 c, float s) {\n" +
            "    float mn = min(min(c.r, c.g), c.b), mx = max(max(c.r, c.g), c.b);\n" +
            "    return mx > mn ? (c - mn) * (s / (mx - mn)) : vec3(0.0);\n" +
            "}\n" +
            "vec3 setLum(vec3 c, float l) {\n" +
            "    vec3 r = c + (l - lum(c));\n" +
            "    float mn = min(min(r.r, r.g), r.b), mx = max(max(r.r, r.g), r.b);\n" +
            "    if (mn < 0.0) r = l + (r - l) * (l / max(l - mn, 0.0001));\n" +
            "    if (mx > 1.0) r = l + (r - l) * ((1.0 - l) / max(mx - l, 0.0001));\n" +
            "    return r;\n" +
            "}\n" +
            "vec3 softLight(vec3 s, vec3 d) {\n" +
            "    vec3 dStep = mix(sqrt(max(d, 0.0)), ((16.0 * d - 12.0) * d + 4.0) * d, step(d, vec3(0.25)));\n" +
            "    return mix(d + (2.0 * s - 1.0) * (dStep - d), d - (1.0 - 2.0 * s) * d * (1.0 - d), step(s, vec3(0.5)));\n" +
            "}\n" +
            "void main() {\n" +
            "    vec4 dst = texture(uDestinationTexture, vTexCoord), src = texture(uSourceTexture, vTexCoord);\n" +
            "    if (uBlendMode <= 14) {\n" +
            "        switch (uBlendMode) {\n" +
            "            case 0: fragColor = vec4(0.0); return;\n" +
            "            case 1: fragColor = src; return;\n" +
            "            case 2: fragColor = dst; return;\n" +
            "            case 3: fragColor = src + dst * (1.0 - src.a); return;\n" +
            "            case 4: fragColor = dst + src * (1.0 - dst.a); return;\n" +
            "            case 5: fragColor = src * dst.a; return;\n" +
            "            case 6: fragColor = dst * src.a; return;\n" +
            "            case 7: fragColor = src * (1.0 - dst.a); return;\n" +
            "            case 8: fragColor = dst * (1.0 - src.a); return;\n" +
            "            case 9: fragColor = src * dst.a + dst * (1.0 - src.a); return;\n" +
            "            case 10: fragColor = dst * src.a + src * (1.0 - dst.a); return;\n" +
            "            case 11: fragColor = src * (1.0 - dst.a) + dst * (1.0 - src.a); return;\n" +
            "            case 12: fragColor = clamp(src + dst, 0.0, 1.0); return;\n" +
            "            case 13: fragColor = src * dst; return;\n" +
            "            default: fragColor = src + dst - src * dst; return;\n" +
            "        }\n" +
            "    }\n" +
            "    vec3 s = src.a > 0.0 ? src.rgb / src.a : vec3(0.0);\n" +
            "    vec3 d = dst.a > 0.0 ? dst.rgb / dst.a : vec3(0.0);\n" +
            "    vec3 b;\n" +
            "    switch (uBlendMode) {\n" +
            "        case 15: b = mix(1.0 - 2.0 * (1.0 - s) * (1.0 - d), 2.0 * s * d, step(d, vec3(0.5))); break;\n" +
            "        case 16: b = min(s, d); break;\n" +
            "        case 17: b = max(s, d); break;\n" +
            "        case 18: b = mix(min(vec3(1.0), d / max(1.0 - s, vec3(0.0001))), vec3(0.0), step(d, vec3(0.0))); break;\n" +
            "        case 19: b = mix(1.0 - min(vec3(1.0), (1.0 - d) / max(s, vec3(0.0001))), vec3(1.0), step(vec3(1.0), d)); break;\n" +
            "        case 20: b = mix(1.0 - 2.0 * (1.0 - s) * (1.0 - d), 2.0 * s * d, step(s, vec3(0.5))); break;\n" +
            "        case 21: b = softLight(s, d); break;\n" +
            "        case 22: b = abs(d - s); break;\n" +
            "        case 23: b = d + s - 2.0 * d * s; break;\n" +
            "        case 24: b = s * d; break;\n" +
            "        case 25: b = setLum(setSat(s, sat(d)), lum(d)); break;\n" +
            "        case 26: b = setLum(setSat(d, sat(s)), lum(d)); break;\n" +
            "        case 27: b = setLum(s, lum(d)); break;\n" +
            "        default: b = setLum(d, lum(s)); break;\n" +
            "    }\n" +
            "    float outAlpha = src.a + dst.a - src.a * dst.a;\n" +
            "    fragColor = vec4(src.a * dst.a * b + src.rgb * (1.0 - dst.a) + dst.rgb * (1.0 - src.a), outAlpha);\n" +
            "}\n";

    private static final class RenderTarget {
        int framebufferId, textureId, width, height;
        boolean inUse;
    }

    private static final class CachedShaderTexture {
        int textureId, width, height;
    }

    private final HandlerThread renderThread;
    private final Handler renderHandler;
    private final float[] externalTransformMatrix = new float[16];
    private final List<RenderTarget> renderTargetPool = new ArrayList<>();
    private final WeakHashMap<Bitmap, Integer> uploadedBitmapTextures = new WeakHashMap<>();
    private final WeakHashMap<Shader, CachedShaderTexture> uploadedShaderTextures = new WeakHashMap<>();
    private final WeakHashMap<ColorFilter, float[]> probedColorMatrices = new WeakHashMap<>();

    private EGLDisplay eglDisplay = EGL14.EGL_NO_DISPLAY;
    private EGLContext eglContext = EGL14.EGL_NO_CONTEXT;
    private EGLSurface eglOutputSurface = EGL14.EGL_NO_SURFACE;

    private int quadVaoId, quadVboId, externalTextureId;
    private SurfaceTexture inputSurfaceTexture;
    private volatile Surface inputSurface;
    private int viewportWidth, viewportHeight;
    private volatile RenderEffect pendingEffect;

    private int externalProgram, passthroughProgram, kawaseDownsampleProgram, kawaseUpsampleProgram;
    private int colorMatrixProgram, offsetProgram, blendProgram, bitmapRectProgram;

    interface ReadyCallback {
        void onRendererReady();
    }

    RenderEffectRenderer() {
        renderThread = new HandlerThread("RenderEffectGL3Thread");
        renderThread.start();
        renderHandler = new Handler(renderThread.getLooper());
    }

    Surface getInputSurface() {
        return inputSurface;
    }

    void setEffect(RenderEffect effect) {
        pendingEffect = effect;
    }

    void initializeOutput(final SurfaceTexture outputTexture, final int width, final int height, final ReadyCallback readyCallback) {
        renderHandler.post(new Runnable() {
            @Override
            public void run() {
                viewportWidth = Math.max(1, width);
                viewportHeight = Math.max(1, height);
                setupEgl(outputTexture);
                setupQuadGeometry();
                setupPrograms();
                setupInputSurface();
                if (readyCallback != null) {
                    readyCallback.onRendererReady();
                }
            }
        });
    }

    void updateSize(final int width, final int height) {
        renderHandler.post(new Runnable() {
            @Override
            public void run() {
                viewportWidth = Math.max(1, width);
                viewportHeight = Math.max(1, height);
                if (inputSurfaceTexture != null) {
                    inputSurfaceTexture.setDefaultBufferSize(viewportWidth, viewportHeight);
                }
            }
        });
    }

    void release() {
        renderHandler.post(new Runnable() {
            @Override
            public void run() {
                releaseResources();
                renderThread.quitSafely();
            }
        });
    }

    private void setupEgl(SurfaceTexture outputTexture) {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        int[] version = new int[2];
        EGL14.eglInitialize(eglDisplay, version, 0, version, 1);

        int[] configAttr = {
                EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8, EGL14.EGL_NONE
        };
        EGLConfig[] configs = new EGLConfig[1];
        EGL14.eglChooseConfig(eglDisplay, configAttr, 0, configs, 0, 1, new int[1], 0);
        int[] contextAttr = {EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE};
        eglContext = EGL14.eglCreateContext(eglDisplay, configs[0], EGL14.EGL_NO_CONTEXT, contextAttr, 0);
        eglOutputSurface = EGL14.eglCreateWindowSurface(eglDisplay, configs[0], outputTexture, new int[]{EGL14.EGL_NONE}, 0);
        EGL14.eglMakeCurrent(eglDisplay, eglOutputSurface, eglOutputSurface, eglContext);
    }

    private void setupQuadGeometry() {
        FloatBuffer vertexData = ByteBuffer.allocateDirect(QUAD_VERTICES.length * 4)
                .order(ByteOrder.nativeOrder()).asFloatBuffer().put(QUAD_VERTICES);
        vertexData.position(0);

        int[] ids = new int[1];
        GLES30.glGenVertexArrays(1, ids, 0);
        quadVaoId = ids[0];
        GLES30.glGenBuffers(1, ids, 0);
        quadVboId = ids[0];

        GLES30.glBindVertexArray(quadVaoId);
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, quadVboId);
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, QUAD_VERTICES.length * 4, vertexData, GLES30.GL_STATIC_DRAW);
        GLES30.glEnableVertexAttribArray(0);
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 16, 0);
        GLES30.glEnableVertexAttribArray(1);
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 16, 8);
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0);
        GLES30.glBindVertexArray(0);
    }

    private void setupPrograms() {
        externalProgram = createProgram(EXTERNAL_VERTEX_SHADER, EXTERNAL_FRAGMENT_SHADER);
        passthroughProgram = createProgram(STANDARD_VERTEX_SHADER, PASSTHROUGH_FRAGMENT_SHADER);
        kawaseDownsampleProgram = createProgram(STANDARD_VERTEX_SHADER, KAWASE_DOWNSAMPLE_SHADER);
        kawaseUpsampleProgram = createProgram(STANDARD_VERTEX_SHADER, KAWASE_UPSAMPLE_SHADER);
        colorMatrixProgram = createProgram(STANDARD_VERTEX_SHADER, COLOR_MATRIX_SHADER);
        offsetProgram = createProgram(STANDARD_VERTEX_SHADER, OFFSET_SHADER);
        blendProgram = createProgram(STANDARD_VERTEX_SHADER, BLEND_SHADER);
        bitmapRectProgram = createProgram(STANDARD_VERTEX_SHADER, BITMAP_RECT_SHADER);
    }

    private void setupInputSurface() {
        externalTextureId = createLinearTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES);
        inputSurfaceTexture = new SurfaceTexture(externalTextureId);
        inputSurfaceTexture.setDefaultBufferSize(viewportWidth, viewportHeight);
        inputSurfaceTexture.setOnFrameAvailableListener(new SurfaceTexture.OnFrameAvailableListener() {
            @Override
            public void onFrameAvailable(SurfaceTexture surfaceTexture) {
                renderCurrentFrame();
            }
        }, renderHandler);
        inputSurface = new Surface(inputSurfaceTexture);
    }

    private void renderCurrentFrame() {
        if (eglDisplay == EGL14.EGL_NO_DISPLAY || inputSurfaceTexture == null) {
            return;
        }
        EGL14.eglMakeCurrent(eglDisplay, eglOutputSurface, eglOutputSurface, eglContext);
        inputSurfaceTexture.updateTexImage();
        inputSurfaceTexture.getTransformMatrix(externalTransformMatrix);

        GLES30.glBindVertexArray(quadVaoId);
        RenderTarget viewBaseTarget = captureExternalTextureToTarget();
        RenderEffect effect = pendingEffect;
        RenderTarget finalTarget = effect != null ? evaluateNode(effect.rootNode, viewBaseTarget) : viewBaseTarget;

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0);
        GLES30.glViewport(0, 0, viewportWidth, viewportHeight);
        GLES30.glClearColor(0.0f, 0.0f, 0.0f, 0.0f);
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT);
        drawTexturedQuad(passthroughProgram, finalTarget.textureId);

        GLES30.glBindVertexArray(0);
        EGL14.eglSwapBuffers(eglDisplay, eglOutputSurface);
        for (int index = 0; index < renderTargetPool.size(); index++) {
            renderTargetPool.get(index).inUse = false;
        }
    }

    private RenderTarget captureExternalTextureToTarget() {
        RenderTarget target = acquireTarget(viewportWidth, viewportHeight);
        bindTargetFramebuffer(target);
        GLES30.glUseProgram(externalProgram);
        GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(externalProgram, "uTransformMatrix"), 1, false, externalTransformMatrix, 0);
        bindTextureUnit(0, GLES11Ext.GL_TEXTURE_EXTERNAL_OES, externalTextureId, externalProgram, "uTexture");
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4);
        return target;
    }

    private RenderTarget evaluateNode(RenderEffect.RenderEffectNode node, RenderTarget viewBaseTarget) {
        if (node == null) return viewBaseTarget;
        if (node instanceof RenderEffect.BlurNode) return evaluateDualKawaseBlur((RenderEffect.BlurNode) node, viewBaseTarget);
        if (node instanceof RenderEffect.ColorFilterNode) return evaluateColorFilter((RenderEffect.ColorFilterNode) node, viewBaseTarget);
        if (node instanceof RenderEffect.OffsetNode) return evaluateOffset((RenderEffect.OffsetNode) node, viewBaseTarget);
        if (node instanceof RenderEffect.ChainNode) {
            RenderEffect.ChainNode chain = (RenderEffect.ChainNode) node;
            return evaluateNode(chain.outer, evaluateNode(chain.inner, viewBaseTarget));
        }
        if (node instanceof RenderEffect.BlendNode) return evaluateBlend((RenderEffect.BlendNode) node, viewBaseTarget);
        if (node instanceof RenderEffect.BitmapNode) return evaluateBitmap((RenderEffect.BitmapNode) node);
        if (node instanceof RenderEffect.ShaderNode) return evaluateShader((RenderEffect.ShaderNode) node);
        return viewBaseTarget;
    }

    private RenderTarget evaluateDualKawaseBlur(RenderEffect.BlurNode blur, RenderTarget viewBaseTarget) {
        RenderTarget source = evaluateNode(blur.input, viewBaseTarget);
        float maxRadius = Math.max(blur.radiusX, blur.radiusY);
        if (maxRadius <= 0.001f) return source;

        int tileMode = blur.tileMode == Shader.TileMode.REPEAT ? 1 : (blur.tileMode == Shader.TileMode.MIRROR ? 2 : 0);
        int passes = Math.max(1, Math.min(5, (int) Math.ceil(Math.log(Math.max(2.0, maxRadius)) / Math.log(2.0))));
        float stepScale = Math.max(0.35f, maxRadius / (float) (1 << passes));
        float axisScaleX = blur.radiusX / maxRadius;
        float axisScaleY = blur.radiusY / maxRadius;

        RenderTarget[] pyramid = new RenderTarget[passes + 1];
        pyramid[0] = source;
        for (int level = 1; level <= passes; level++) {
            RenderTarget prev = pyramid[level - 1];
            int nextW = blur.radiusX > 0.25f ? Math.max(1, prev.width / 2) : prev.width;
            int nextH = blur.radiusY > 0.25f ? Math.max(1, prev.height / 2) : prev.height;
            pyramid[level] = acquireTarget(nextW, nextH);
            runKawasePass(kawaseDownsampleProgram, pyramid[level], prev, (stepScale * axisScaleX) / prev.width, (stepScale * axisScaleY) / prev.height, tileMode);
        }

        RenderTarget current = pyramid[passes];
        for (int level = passes - 1; level >= 0; level--) {
            RenderTarget ref = pyramid[level];
            RenderTarget up = acquireTarget(ref.width, ref.height);
            runKawasePass(kawaseUpsampleProgram, up, current, (stepScale * axisScaleX) / ref.width, (stepScale * axisScaleY) / ref.height, tileMode);
            current = up;
        }
        return current;
    }

    private void runKawasePass(int programId, RenderTarget output, RenderTarget input, float halfX, float halfY, int tileMode) {
        bindTargetFramebuffer(output);
        GLES30.glUseProgram(programId);
        GLES30.glUniform2f(GLES30.glGetUniformLocation(programId, "uHalfPixel"), halfX, halfY);
        GLES30.glUniform1i(GLES30.glGetUniformLocation(programId, "uTileMode"), tileMode);
        bindTextureUnit(0, GLES30.GL_TEXTURE_2D, input.textureId, programId, "uTexture");
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4);
    }

    private RenderTarget evaluateColorFilter(RenderEffect.ColorFilterNode filterNode, RenderTarget viewBaseTarget) {
        RenderTarget source = evaluateNode(filterNode.input, viewBaseTarget);
        float[] matrix = filterNode.matrixValues;
        if (matrix == null) {
            matrix = probedColorMatrices.get(filterNode.colorFilter);
            if (matrix == null) {
                matrix = probeColorFilterMatrix(filterNode.colorFilter);
                probedColorMatrices.put(filterNode.colorFilter, matrix);
            }
        }
        RenderTarget output = acquireTarget(source.width, source.height);
        bindTargetFramebuffer(output);
        GLES30.glUseProgram(colorMatrixProgram);
        GLES30.glUniform1fv(GLES30.glGetUniformLocation(colorMatrixProgram, "uMatrix"), 20, matrix, 0);
        bindTextureUnit(0, GLES30.GL_TEXTURE_2D, source.textureId, colorMatrixProgram, "uTexture");
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4);
        return output;
    }

    private float[] probeColorFilterMatrix(ColorFilter filter) {
        Bitmap probeBitmap = Bitmap.createBitmap(5, 1, Bitmap.Config.ARGB_8888);
        Canvas probeCanvas = new Canvas(probeBitmap);
        Paint probePaint = new Paint();
        probePaint.setColorFilter(filter);
        probePaint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.SRC));

        int[] inputColors = {0xFF404040, 0xFF804040, 0xFF408040, 0xFF404080, 0x80404040};
        for (int i = 0; i < 5; i++) {
            probePaint.setColor(inputColors[i]);
            probeCanvas.drawRect(i, 0, i + 1, 1, probePaint);
        }

        float[][] out = new float[5][4];
        for (int i = 0; i < 5; i++) {
            int p = probeBitmap.getPixel(i, 0);
            out[i][0] = Color.red(p);
            out[i][1] = Color.green(p);
            out[i][2] = Color.blue(p);
            out[i][3] = Color.alpha(p);
        }
        probeBitmap.recycle();

        float[] matrix = new float[20];
        for (int row = 0; row < 4; row++) {
            float c0 = (out[1][row] - out[0][row]) / 64.0f;
            float c1 = (out[2][row] - out[0][row]) / 64.0f;
            float c2 = (out[3][row] - out[0][row]) / 64.0f;
            float c3 = (out[0][row] - out[4][row]) / 127.0f;
            matrix[row * 5] = c0;
            matrix[row * 5 + 1] = c1;
            matrix[row * 5 + 2] = c2;
            matrix[row * 5 + 3] = c3;
            matrix[row * 5 + 4] = out[0][row] - 64.0f * (c0 + c1 + c2) - 255.0f * c3;
        }
        return matrix;
    }

    private RenderTarget evaluateOffset(RenderEffect.OffsetNode offset, RenderTarget viewBaseTarget) {
        RenderTarget source = evaluateNode(offset.input, viewBaseTarget);
        RenderTarget output = acquireTarget(source.width, source.height);
        bindTargetFramebuffer(output);
        GLES30.glUseProgram(offsetProgram);
        GLES30.glUniform2f(GLES30.glGetUniformLocation(offsetProgram, "uOffsetUv"), offset.offsetX / source.width, offset.offsetY / source.height);
        bindTextureUnit(0, GLES30.GL_TEXTURE_2D, source.textureId, offsetProgram, "uTexture");
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4);
        return output;
    }

    private RenderTarget evaluateBlend(RenderEffect.BlendNode blend, RenderTarget viewBaseTarget) {
        RenderTarget destination = evaluateNode(blend.dst, viewBaseTarget);
        RenderTarget source = evaluateNode(blend.src, viewBaseTarget);
        RenderTarget output = acquireTarget(viewportWidth, viewportHeight);
        bindTargetFramebuffer(output);
        GLES30.glUseProgram(blendProgram);
        bindTextureUnit(0, GLES30.GL_TEXTURE_2D, destination.textureId, blendProgram, "uDestinationTexture");
        bindTextureUnit(1, GLES30.GL_TEXTURE_2D, source.textureId, blendProgram, "uSourceTexture");
        GLES30.glUniform1i(GLES30.glGetUniformLocation(blendProgram, "uBlendMode"), blend.blendMode.shaderId);
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4);
        return output;
    }

    private RenderTarget evaluateBitmap(RenderEffect.BitmapNode bitmapNode) {
        Bitmap bitmap = bitmapNode.bitmap;
        Integer textureId = uploadedBitmapTextures.get(bitmap);
        if (textureId == null) {
            textureId = uploadBitmapTexture(bitmap);
            uploadedBitmapTextures.put(bitmap, textureId);
        }
        float bw = Math.max(1.0f, bitmap.getWidth());
        float bh = Math.max(1.0f, bitmap.getHeight());
        Rect src = bitmapNode.src, dst = bitmapNode.dst;
        return drawBitmapRect(textureId,
                src.left / bw, src.top / bh, src.right / bw, src.bottom / bh,
                dst.left / (float) viewportWidth, dst.top / (float) viewportHeight,
                dst.right / (float) viewportWidth, dst.bottom / (float) viewportHeight);
    }

    private RenderTarget evaluateShader(RenderEffect.ShaderNode shaderNode) {
        CachedShaderTexture cached = uploadedShaderTextures.get(shaderNode.shader);
        if (cached == null || cached.width != viewportWidth || cached.height != viewportHeight) {
            if (cached != null) deleteGlObject(false, cached.textureId);
            Bitmap shaderBitmap = Bitmap.createBitmap(viewportWidth, viewportHeight, Bitmap.Config.ARGB_8888);
            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            paint.setShader(shaderNode.shader);
            new Canvas(shaderBitmap).drawRect(0, 0, viewportWidth, viewportHeight, paint);

            cached = new CachedShaderTexture();
            cached.textureId = uploadBitmapTexture(shaderBitmap);
            cached.width = viewportWidth;
            cached.height = viewportHeight;
            shaderBitmap.recycle();
            uploadedShaderTextures.put(shaderNode.shader, cached);
        }
        return drawBitmapRect(cached.textureId, 0.0f, 0.0f, 1.0f, 1.0f, 0.0f, 0.0f, 1.0f, 1.0f);
    }

    private RenderTarget drawBitmapRect(int textureId, float sL, float sT, float sR, float sB, float dL, float dT, float dR, float dB) {
        RenderTarget output = acquireTarget(viewportWidth, viewportHeight);
        bindTargetFramebuffer(output);
        GLES30.glUseProgram(bitmapRectProgram);
        GLES30.glUniform4f(GLES30.glGetUniformLocation(bitmapRectProgram, "uSrcNorm"), sL, sT, sR, sB);
        GLES30.glUniform4f(GLES30.glGetUniformLocation(bitmapRectProgram, "uDstNorm"), dL, dT, dR, dB);
        bindTextureUnit(0, GLES30.GL_TEXTURE_2D, textureId, bitmapRectProgram, "uTexture");
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4);
        return output;
    }

    private void bindTargetFramebuffer(RenderTarget target) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, target.framebufferId);
        GLES30.glViewport(0, 0, target.width, target.height);
        GLES30.glInvalidateFramebuffer(GLES30.GL_FRAMEBUFFER, 1, COLOR_ATTACHMENTS, 0);
    }

    private void drawTexturedQuad(int programId, int textureId) {
        GLES30.glUseProgram(programId);
        bindTextureUnit(0, GLES30.GL_TEXTURE_2D, textureId, programId, "uTexture");
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4);
    }

    private void bindTextureUnit(int unit, int glTarget, int textureId, int programId, String uniformName) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit);
        GLES30.glBindTexture(glTarget, textureId);
        GLES30.glUniform1i(GLES30.glGetUniformLocation(programId, uniformName), unit);
    }

    private int createLinearTexture(int glTarget) {
        int[] ids = new int[1];
        GLES30.glGenTextures(1, ids, 0);
        GLES30.glBindTexture(glTarget, ids[0]);
        GLES30.glTexParameteri(glTarget, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR);
        GLES30.glTexParameteri(glTarget, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR);
        GLES30.glTexParameteri(glTarget, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE);
        GLES30.glTexParameteri(glTarget, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE);
        return ids[0];
    }

    private int uploadBitmapTexture(Bitmap bitmap) {
        int textureId = createLinearTexture(GLES30.GL_TEXTURE_2D);
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bitmap, 0);
        return textureId;
    }

    private RenderTarget acquireTarget(int width, int height) {
        for (int index = 0; index < renderTargetPool.size(); index++) {
            RenderTarget candidate = renderTargetPool.get(index);
            if (!candidate.inUse && candidate.width == width && candidate.height == height) {
                candidate.inUse = true;
                return candidate;
            }
        }
        RenderTarget created = new RenderTarget();
        created.width = width;
        created.height = height;
        created.inUse = true;
        created.textureId = createLinearTexture(GLES30.GL_TEXTURE_2D);
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, GLES30.GL_RGBA8, width, height);

        int[] fboIds = new int[1];
        GLES30.glGenFramebuffers(1, fboIds, 0);
        created.framebufferId = fboIds[0];
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, created.framebufferId);
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, created.textureId, 0);
        renderTargetPool.add(created);
        return created;
    }

    private int createProgram(String vertexSource, String fragmentSource) {
        int vs = compileShader(GLES30.GL_VERTEX_SHADER, vertexSource);
        int fs = compileShader(GLES30.GL_FRAGMENT_SHADER, fragmentSource);
        int program = GLES30.glCreateProgram();
        GLES30.glAttachShader(program, vs);
        GLES30.glAttachShader(program, fs);
        GLES30.glBindAttribLocation(program, 0, "aPosition");
        GLES30.glBindAttribLocation(program, 1, "aTexCoord");
        GLES30.glLinkProgram(program);
        GLES30.glDeleteShader(vs);
        GLES30.glDeleteShader(fs);
        return program;
    }

    private int compileShader(int type, String source) {
        int shader = GLES30.glCreateShader(type);
        GLES30.glShaderSource(shader, source);
        GLES30.glCompileShader(shader);
        return shader;
    }

    private void deleteGlObject(boolean isFramebuffer, int id) {
        if (id == 0) return;
        int[] ids = {id};
        if (isFramebuffer) GLES30.glDeleteFramebuffers(1, ids, 0);
        else GLES30.glDeleteTextures(1, ids, 0);
    }

    private void releaseResources() {
        if (inputSurface != null) { inputSurface.release(); inputSurface = null; }
        if (inputSurfaceTexture != null) { inputSurfaceTexture.release(); inputSurfaceTexture = null; }
        if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
            for (RenderTarget t : renderTargetPool) {
                deleteGlObject(true, t.framebufferId);
                deleteGlObject(false, t.textureId);
            }
            renderTargetPool.clear();
            for (Integer id : uploadedBitmapTextures.values()) deleteGlObject(false, id);
            uploadedBitmapTextures.clear();
            for (CachedShaderTexture c : uploadedShaderTextures.values()) deleteGlObject(false, c.textureId);
            uploadedShaderTextures.clear();
            deleteGlObject(false, externalTextureId);
            externalTextureId = 0;
            if (quadVaoId != 0) { GLES30.glDeleteVertexArrays(1, new int[]{quadVaoId}, 0); quadVaoId = 0; }
            if (quadVboId != 0) { GLES30.glDeleteBuffers(1, new int[]{quadVboId}, 0); quadVboId = 0; }
            if (eglOutputSurface != EGL14.EGL_NO_SURFACE) { EGL14.eglDestroySurface(eglDisplay, eglOutputSurface); eglOutputSurface = EGL14.EGL_NO_SURFACE; }
            if (eglContext != EGL14.EGL_NO_CONTEXT) { EGL14.eglDestroyContext(eglDisplay, eglContext); eglContext = EGL14.EGL_NO_CONTEXT; }
            EGL14.eglTerminate(eglDisplay);
            eglDisplay = EGL14.EGL_NO_DISPLAY;
        }
    }
}
