package oldlib.android.graphics;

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

    private static final int[] COLOR_ATTACHMENT_ARRAY = {GLES30.GL_COLOR_ATTACHMENT0};

    private static final String STANDARD_VERTEX_SHADER =
            "#version 300 es\n" +
            "layout(location = 0) in vec4 aPosition;\n" +
            "layout(location = 1) in vec2 aTexCoord;\n" +
            "out vec2 vTexCoord;\n" +
            "void main() {\n" +
            "    gl_Position = aPosition;\n" +
            "    vTexCoord = aTexCoord;\n" +
            "}\n";

    private static final String EXTERNAL_VERTEX_SHADER_ES3 =
            "#version 300 es\n" +
            "layout(location = 0) in vec4 aPosition;\n" +
            "layout(location = 1) in vec4 aTexCoord;\n" +
            "uniform mat4 uTransformMatrix;\n" +
            "out vec2 vTexCoord;\n" +
            "void main() {\n" +
            "    gl_Position = aPosition;\n" +
            "    vTexCoord = (uTransformMatrix * aTexCoord).xy;\n" +
            "}\n";

    private static final String EXTERNAL_FRAGMENT_SHADER_ES3 =
            "#version 300 es\n" +
            "#extension GL_OES_EGL_image_external_essl3 : require\n" +
            "precision mediump float;\n" +
            "uniform samplerExternalOES uTexture;\n" +
            "in vec2 vTexCoord;\n" +
            "out vec4 fragColor;\n" +
            "void main() {\n" +
            "    fragColor = texture(uTexture, vTexCoord);\n" +
            "}\n";

    private static final String EXTERNAL_VERTEX_SHADER_FALLBACK =
            "attribute vec4 aPosition;\n" +
            "attribute vec4 aTexCoord;\n" +
            "uniform mat4 uTransformMatrix;\n" +
            "varying vec2 vTexCoord;\n" +
            "void main() {\n" +
            "    gl_Position = aPosition;\n" +
            "    vTexCoord = (uTransformMatrix * aTexCoord).xy;\n" +
            "}\n";

    private static final String EXTERNAL_FRAGMENT_SHADER_FALLBACK =
            "#extension GL_OES_EGL_image_external : require\n" +
            "precision mediump float;\n" +
            "uniform samplerExternalOES uTexture;\n" +
            "varying vec2 vTexCoord;\n" +
            "void main() {\n" +
            "    gl_FragColor = texture2D(uTexture, vTexCoord);\n" +
            "}\n";

    private static final String PASSTHROUGH_FRAGMENT_SHADER =
            "#version 300 es\n" +
            "precision mediump float;\n" +
            "uniform sampler2D uTexture;\n" +
            "in vec2 vTexCoord;\n" +
            "out vec4 fragColor;\n" +
            "void main() {\n" +
            "    fragColor = texture(uTexture, vTexCoord);\n" +
            "}\n";

    private static final String TILE_SAMPLE_FUNCTION =
            "vec4 sampleTiled(sampler2D tex, vec2 uv, int tileMode) {\n" +
            "    if (tileMode == 0) {\n" +
            "        return texture(tex, clamp(uv, 0.0, 1.0));\n" +
            "    } else if (tileMode == 1) {\n" +
            "        return texture(tex, fract(uv));\n" +
            "    } else if (tileMode == 2) {\n" +
            "        vec2 mirrored = abs(mod(uv - 1.0, 2.0) - 1.0);\n" +
            "        return texture(tex, mirrored);\n" +
            "    }\n" +
            "    return texture(tex, clamp(uv, 0.0, 1.0));\n" +
            "}\n";

    private static final String KAWASE_DOWNSAMPLE_FRAGMENT_SHADER =
            "#version 300 es\n" +
            "precision mediump float;\n" +
            "uniform sampler2D uTexture;\n" +
            "uniform vec2 uHalfPixel;\n" +
            "uniform int uTileMode;\n" +
            "in vec2 vTexCoord;\n" +
            "out vec4 fragColor;\n" +
            TILE_SAMPLE_FUNCTION +
            "void main() {\n" +
            "    vec4 sum = sampleTiled(uTexture, vTexCoord, uTileMode) * 4.0;\n" +
            "    sum += sampleTiled(uTexture, vTexCoord - uHalfPixel, uTileMode);\n" +
            "    sum += sampleTiled(uTexture, vTexCoord + uHalfPixel, uTileMode);\n" +
            "    sum += sampleTiled(uTexture, vTexCoord + vec2(uHalfPixel.x, -uHalfPixel.y), uTileMode);\n" +
            "    sum += sampleTiled(uTexture, vTexCoord - vec2(uHalfPixel.x, -uHalfPixel.y), uTileMode);\n" +
            "    fragColor = sum * 0.125;\n" +
            "}\n";

    private static final String KAWASE_UPSAMPLE_FRAGMENT_SHADER =
            "#version 300 es\n" +
            "precision mediump float;\n" +
            "uniform sampler2D uTexture;\n" +
            "uniform vec2 uHalfPixel;\n" +
            "uniform int uTileMode;\n" +
            "in vec2 vTexCoord;\n" +
            "out vec4 fragColor;\n" +
            TILE_SAMPLE_FUNCTION +
            "void main() {\n" +
            "    vec4 sum = sampleTiled(uTexture, vTexCoord + vec2(-uHalfPixel.x * 2.0, 0.0), uTileMode);\n" +
            "    sum += sampleTiled(uTexture, vTexCoord + vec2(-uHalfPixel.x, uHalfPixel.y), uTileMode) * 2.0;\n" +
            "    sum += sampleTiled(uTexture, vTexCoord + vec2(0.0, uHalfPixel.y * 2.0), uTileMode);\n" +
            "    sum += sampleTiled(uTexture, vTexCoord + vec2(uHalfPixel.x, uHalfPixel.y), uTileMode) * 2.0;\n" +
            "    sum += sampleTiled(uTexture, vTexCoord + vec2(uHalfPixel.x * 2.0, 0.0), uTileMode);\n" +
            "    sum += sampleTiled(uTexture, vTexCoord + vec2(uHalfPixel.x, -uHalfPixel.y), uTileMode) * 2.0;\n" +
            "    sum += sampleTiled(uTexture, vTexCoord + vec2(0.0, -uHalfPixel.y * 2.0), uTileMode);\n" +
            "    sum += sampleTiled(uTexture, vTexCoord + vec2(-uHalfPixel.x, -uHalfPixel.y), uTileMode) * 2.0;\n" +
            "    fragColor = sum / 12.0;\n" +
            "}\n";

    private static final String COLOR_MATRIX_FRAGMENT_SHADER =
            "#version 300 es\n" +
            "precision mediump float;\n" +
            "uniform sampler2D uTexture;\n" +
            "uniform float uMatrix[20];\n" +
            "in vec2 vTexCoord;\n" +
            "out vec4 fragColor;\n" +
            "void main() {\n" +
            "    vec4 color = texture(uTexture, vTexCoord);\n" +
            "    vec4 unpremul = color.a > 0.0 ? vec4(color.rgb / color.a, color.a) : vec4(0.0);\n" +
            "    float r = uMatrix[0] * unpremul.r + uMatrix[1] * unpremul.g + uMatrix[2] * unpremul.b + uMatrix[3] * unpremul.a + (uMatrix[4] / 255.0);\n" +
            "    float g = uMatrix[5] * unpremul.r + uMatrix[6] * unpremul.g + uMatrix[7] * unpremul.b + uMatrix[8] * unpremul.a + (uMatrix[9] / 255.0);\n" +
            "    float b = uMatrix[10] * unpremul.r + uMatrix[11] * unpremul.g + uMatrix[12] * unpremul.b + uMatrix[13] * unpremul.a + (uMatrix[14] / 255.0);\n" +
            "    float a = uMatrix[15] * unpremul.r + uMatrix[16] * unpremul.g + uMatrix[17] * unpremul.b + uMatrix[18] * unpremul.a + (uMatrix[19] / 255.0);\n" +
            "    vec4 result = clamp(vec4(r, g, b, a), 0.0, 1.0);\n" +
            "    fragColor = vec4(result.rgb * result.a, result.a);\n" +
            "}\n";

    private static final String OFFSET_FRAGMENT_SHADER =
            "#version 300 es\n" +
            "precision mediump float;\n" +
            "uniform sampler2D uTexture;\n" +
            "uniform vec2 uOffsetUv;\n" +
            "in vec2 vTexCoord;\n" +
            "out vec4 fragColor;\n" +
            "void main() {\n" +
            "    vec2 shifted = vec2(vTexCoord.x - uOffsetUv.x, vTexCoord.y + uOffsetUv.y);\n" +
            "    if (shifted.x < 0.0 || shifted.x > 1.0 || shifted.y < 0.0 || shifted.y > 1.0) {\n" +
            "        fragColor = vec4(0.0);\n" +
            "        return;\n" +
            "    }\n" +
            "    fragColor = texture(uTexture, shifted);\n" +
            "}\n";

    private static final String BLEND_FRAGMENT_SHADER =
            "#version 300 es\n" +
            "precision mediump float;\n" +
            "uniform sampler2D uDestinationTexture;\n" +
            "uniform sampler2D uSourceTexture;\n" +
            "uniform int uBlendMode;\n" +
            "in vec2 vTexCoord;\n" +
            "out vec4 fragColor;\n" +
            "float blendOverlayChannel(float s, float d, float sa, float da) {\n" +
            "    if (2.0 * d <= da) {\n" +
            "        return 2.0 * s * d;\n" +
            "    }\n" +
            "    return sa * da - 2.0 * (da - d) * (sa - s);\n" +
            "}\n" +
            "float blendHardLightChannel(float s, float d, float sa, float da) {\n" +
            "    return blendOverlayChannel(d, s, da, sa);\n" +
            "}\n" +
            "float blendDodgeChannel(float s, float d, float sa, float da) {\n" +
            "    if (d <= 0.0) return 0.0;\n" +
            "    if (s >= sa) return sa * da;\n" +
            "    return sa * min(da, d * sa / max(sa - s, 0.0001));\n" +
            "}\n" +
            "float blendBurnChannel(float s, float d, float sa, float da) {\n" +
            "    if (d >= da) return sa * da;\n" +
            "    if (s <= 0.0) return 0.0;\n" +
            "    return sa * max(0.0, da - (da - d) * sa / max(s, 0.0001));\n" +
            "}\n" +
            "void main() {\n" +
            "    vec4 dst = texture(uDestinationTexture, vTexCoord);\n" +
            "    vec4 src = texture(uSourceTexture, vTexCoord);\n" +
            "    float outAlpha = src.a + dst.a - src.a * dst.a;\n" +
            "    vec3 edgeTerms = src.rgb * (1.0 - dst.a) + dst.rgb * (1.0 - src.a);\n" +
            "    switch (uBlendMode) {\n" +
            "        case 0: fragColor = vec4(0.0); break;\n" +
            "        case 1: fragColor = src; break;\n" +
            "        case 2: fragColor = dst; break;\n" +
            "        case 3: fragColor = src + dst * (1.0 - src.a); break;\n" +
            "        case 4: fragColor = dst + src * (1.0 - dst.a); break;\n" +
            "        case 5: fragColor = src * dst.a; break;\n" +
            "        case 6: fragColor = dst * src.a; break;\n" +
            "        case 7: fragColor = src * (1.0 - dst.a); break;\n" +
            "        case 8: fragColor = dst * (1.0 - src.a); break;\n" +
            "        case 9: fragColor = src * dst.a + dst * (1.0 - src.a); break;\n" +
            "        case 10: fragColor = dst * src.a + src * (1.0 - dst.a); break;\n" +
            "        case 11: fragColor = src * (1.0 - dst.a) + dst * (1.0 - src.a); break;\n" +
            "        case 12: fragColor = clamp(src + dst, 0.0, 1.0); break;\n" +
            "        case 13: fragColor = src * dst; break;\n" +
            "        case 14: fragColor = src + dst - src * dst; break;\n" +
            "        case 15:\n" +
            "            fragColor = vec4(\n" +
            "                blendOverlayChannel(src.r, dst.r, src.a, dst.a) + edgeTerms.r,\n" +
            "                blendOverlayChannel(src.g, dst.g, src.a, dst.a) + edgeTerms.g,\n" +
            "                blendOverlayChannel(src.b, dst.b, src.a, dst.a) + edgeTerms.b,\n" +
            "                outAlpha);\n" +
            "            break;\n" +
            "        case 16:\n" +
            "            fragColor = vec4(min(src.rgb * dst.a, dst.rgb * src.a) + edgeTerms, outAlpha);\n" +
            "            break;\n" +
            "        case 17:\n" +
            "            fragColor = vec4(max(src.rgb * dst.a, dst.rgb * src.a) + edgeTerms, outAlpha);\n" +
            "            break;\n" +
            "        case 18:\n" +
            "            fragColor = vec4(\n" +
            "                blendDodgeChannel(src.r, dst.r, src.a, dst.a) + edgeTerms.r,\n" +
            "                blendDodgeChannel(src.g, dst.g, src.a, dst.a) + edgeTerms.g,\n" +
            "                blendDodgeChannel(src.b, dst.b, src.a, dst.a) + edgeTerms.b,\n" +
            "                outAlpha);\n" +
            "            break;\n" +
            "        case 19:\n" +
            "            fragColor = vec4(\n" +
            "                blendBurnChannel(src.r, dst.r, src.a, dst.a) + edgeTerms.r,\n" +
            "                blendBurnChannel(src.g, dst.g, src.a, dst.a) + edgeTerms.g,\n" +
            "                blendBurnChannel(src.b, dst.b, src.a, dst.a) + edgeTerms.b,\n" +
            "                outAlpha);\n" +
            "            break;\n" +
            "        case 20:\n" +
            "            fragColor = vec4(\n" +
            "                blendHardLightChannel(src.r, dst.r, src.a, dst.a) + edgeTerms.r,\n" +
            "                blendHardLightChannel(src.g, dst.g, src.a, dst.a) + edgeTerms.g,\n" +
            "                blendHardLightChannel(src.b, dst.b, src.a, dst.a) + edgeTerms.b,\n" +
            "                outAlpha);\n" +
            "            break;\n" +
            "        case 22:\n" +
            "            fragColor = vec4(src.rgb + dst.rgb - 2.0 * min(src.rgb * dst.a, dst.rgb * src.a), outAlpha);\n" +
            "            break;\n" +
            "        case 23:\n" +
            "            fragColor = vec4(src.rgb + dst.rgb - 2.0 * src.rgb * dst.rgb, outAlpha);\n" +
            "            break;\n" +
            "        case 24:\n" +
            "            fragColor = vec4(src.rgb * dst.rgb + edgeTerms, outAlpha);\n" +
            "            break;\n" +
            "        default:\n" +
            "            fragColor = src + dst * (1.0 - src.a);\n" +
            "            break;\n" +
            "    }\n" +
            "}\n";

    private static final String BITMAP_RECT_FRAGMENT_SHADER =
            "#version 300 es\n" +
            "precision mediump float;\n" +
            "uniform sampler2D uTexture;\n" +
            "uniform vec4 uSrcNorm;\n" +
            "uniform vec4 uDstNorm;\n" +
            "in vec2 vTexCoord;\n" +
            "out vec4 fragColor;\n" +
            "void main() {\n" +
            "    vec2 screenCoord = vec2(vTexCoord.x, 1.0 - vTexCoord.y);\n" +
            "    if (screenCoord.x < uDstNorm.x || screenCoord.x > uDstNorm.z || screenCoord.y < uDstNorm.y || screenCoord.y > uDstNorm.w) {\n" +
            "        fragColor = vec4(0.0);\n" +
            "        return;\n" +
            "    }\n" +
            "    vec2 local = (screenCoord - uDstNorm.xy) / max(uDstNorm.zw - uDstNorm.xy, vec2(0.0001));\n" +
            "    vec2 sampleCoord = uSrcNorm.xy + local * (uSrcNorm.zw - uSrcNorm.xy);\n" +
            "    fragColor = texture(uTexture, sampleCoord);\n" +
            "}\n";

    private static final class RenderTarget {
        int framebufferId;
        int textureId;
        int width;
        int height;
        boolean inUse;
    }

    private static final class CachedShaderTexture {
        int textureId;
        int width;
        int height;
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

    private int quadVaoId;
    private int quadVboId;
    private int externalTextureId;
    private SurfaceTexture inputSurfaceTexture;
    private volatile Surface inputSurface;

    private int viewportWidth;
    private int viewportHeight;
    private volatile RenderEffect pendingEffect;

    private int externalProgram;
    private int passthroughProgram;
    private int kawaseDownsampleProgram;
    private int kawaseUpsampleProgram;
    private int colorMatrixProgram;
    private int offsetProgram;
    private int blendProgram;
    private int bitmapRectProgram;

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

        int[] configAttributes = {
                EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_NONE
        };
        EGLConfig[] configs = new EGLConfig[1];
        int[] configCount = new int[1];
        EGL14.eglChooseConfig(eglDisplay, configAttributes, 0, configs, 0, 1, configCount, 0);

        int[] contextAttributes = {
                EGL14.EGL_CONTEXT_CLIENT_VERSION, 3,
                EGL14.EGL_NONE
        };
        eglContext = EGL14.eglCreateContext(eglDisplay, configs[0], EGL14.EGL_NO_CONTEXT, contextAttributes, 0);
        int[] surfaceAttributes = {EGL14.EGL_NONE};
        eglOutputSurface = EGL14.eglCreateWindowSurface(eglDisplay, configs[0], outputTexture, surfaceAttributes, 0);
        EGL14.eglMakeCurrent(eglDisplay, eglOutputSurface, eglOutputSurface, eglContext);
    }

    private void setupQuadGeometry() {
        FloatBuffer vertexData = ByteBuffer.allocateDirect(QUAD_VERTICES.length * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer();
        vertexData.put(QUAD_VERTICES);
        vertexData.position(0);

        int[] vaos = new int[1];
        int[] vbos = new int[1];
        GLES30.glGenVertexArrays(1, vaos, 0);
        GLES30.glGenBuffers(1, vbos, 0);
        quadVaoId = vaos[0];
        quadVboId = vbos[0];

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

    private boolean supportsExternalImageEssl3() {
        int[] extensionCount = new int[1];
        GLES30.glGetIntegerv(GLES30.GL_NUM_EXTENSIONS, extensionCount, 0);
        for (int index = 0; index < extensionCount[0]; index++) {
            String extension = GLES30.glGetStringi(GLES30.GL_EXTENSIONS, index);
            if ("GL_OES_EGL_image_external_essl3".equals(extension)) {
                return true;
            }
        }
        return false;
    }

    private void setupPrograms() {
        if (supportsExternalImageEssl3()) {
            externalProgram = createProgram(EXTERNAL_VERTEX_SHADER_ES3, EXTERNAL_FRAGMENT_SHADER_ES3);
        } else {
            externalProgram = createProgram(EXTERNAL_VERTEX_SHADER_FALLBACK, EXTERNAL_FRAGMENT_SHADER_FALLBACK);
        }
        passthroughProgram = createProgram(STANDARD_VERTEX_SHADER, PASSTHROUGH_FRAGMENT_SHADER);
        kawaseDownsampleProgram = createProgram(STANDARD_VERTEX_SHADER, KAWASE_DOWNSAMPLE_FRAGMENT_SHADER);
        kawaseUpsampleProgram = createProgram(STANDARD_VERTEX_SHADER, KAWASE_UPSAMPLE_FRAGMENT_SHADER);
        colorMatrixProgram = createProgram(STANDARD_VERTEX_SHADER, COLOR_MATRIX_FRAGMENT_SHADER);
        offsetProgram = createProgram(STANDARD_VERTEX_SHADER, OFFSET_FRAGMENT_SHADER);
        blendProgram = createProgram(STANDARD_VERTEX_SHADER, BLEND_FRAGMENT_SHADER);
        bitmapRectProgram = createProgram(STANDARD_VERTEX_SHADER, BITMAP_RECT_FRAGMENT_SHADER);
    }

    private void setupInputSurface() {
        int[] textureIds = new int[1];
        GLES30.glGenTextures(1, textureIds, 0);
        externalTextureId = textureIds[0];
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, externalTextureId);
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR);
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR);
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE);
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE);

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
        releaseAllTargets();
    }

    private RenderTarget captureExternalTextureToTarget() {
        RenderTarget target = acquireTarget(viewportWidth, viewportHeight);
        bindTargetFramebuffer(target);
        GLES30.glUseProgram(externalProgram);

        GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(externalProgram, "uTransformMatrix"), 1, false, externalTransformMatrix, 0);
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0);
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, externalTextureId);
        GLES30.glUniform1i(GLES30.glGetUniformLocation(externalProgram, "uTexture"), 0);

        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4);
        return target;
    }

    private RenderTarget evaluateNode(RenderEffect.RenderEffectNode node, RenderTarget viewBaseTarget) {
        if (node == null) {
            return viewBaseTarget;
        }
        if (node instanceof RenderEffect.BlurNode) {
            return evaluateDualKawaseBlur((RenderEffect.BlurNode) node, viewBaseTarget);
        }
        if (node instanceof RenderEffect.ColorFilterNode) {
            return evaluateColorFilter((RenderEffect.ColorFilterNode) node, viewBaseTarget);
        }
        if (node instanceof RenderEffect.OffsetNode) {
            return evaluateOffset((RenderEffect.OffsetNode) node, viewBaseTarget);
        }
        if (node instanceof RenderEffect.ChainNode) {
            RenderEffect.ChainNode chain = (RenderEffect.ChainNode) node;
            RenderTarget innerResult = evaluateNode(chain.inner, viewBaseTarget);
            return evaluateNode(chain.outer, innerResult);
        }
        if (node instanceof RenderEffect.BlendNode) {
            return evaluateBlend((RenderEffect.BlendNode) node, viewBaseTarget);
        }
        if (node instanceof RenderEffect.BitmapNode) {
            return evaluateBitmap((RenderEffect.BitmapNode) node);
        }
        if (node instanceof RenderEffect.ShaderNode) {
            return evaluateShader((RenderEffect.ShaderNode) node);
        }
        return viewBaseTarget;
    }

    private RenderTarget evaluateDualKawaseBlur(RenderEffect.BlurNode blur, RenderTarget viewBaseTarget) {
        RenderTarget source = evaluateNode(blur.input, viewBaseTarget);
        float maxRadius = Math.max(blur.radiusX, blur.radiusY);
        if (maxRadius <= 0.001f) {
            return source;
        }

        int tileMode = mapTileMode(blur.tileMode);
        int passes = Math.max(1, Math.min(5, (int) Math.ceil(Math.log(Math.max(2.0, maxRadius)) / Math.log(2.0))));
        float stepScale = maxRadius / (float) (1 << passes);
        if (stepScale < 0.35f) {
            stepScale = 0.35f;
        }
        float axisScaleX = blur.radiusX / maxRadius;
        float axisScaleY = blur.radiusY / maxRadius;
        boolean blurHorizontally = blur.radiusX > 0.25f;
        boolean blurVertically = blur.radiusY > 0.25f;

        RenderTarget[] pyramidTargets = new RenderTarget[passes + 1];
        pyramidTargets[0] = source;

        for (int level = 1; level <= passes; level++) {
            RenderTarget previous = pyramidTargets[level - 1];
            int nextWidth = blurHorizontally ? Math.max(1, previous.width / 2) : previous.width;
            int nextHeight = blurVertically ? Math.max(1, previous.height / 2) : previous.height;
            RenderTarget downTarget = acquireTarget(nextWidth, nextHeight);

            float halfPixelX = (1.0f / previous.width) * stepScale * axisScaleX;
            float halfPixelY = (1.0f / previous.height) * stepScale * axisScaleY;
            runKawasePass(kawaseDownsampleProgram, downTarget, previous, halfPixelX, halfPixelY, tileMode);
            pyramidTargets[level] = downTarget;
        }

        RenderTarget current = pyramidTargets[passes];
        for (int level = passes - 1; level >= 0; level--) {
            RenderTarget reference = pyramidTargets[level];
            RenderTarget upTarget = acquireTarget(reference.width, reference.height);

            float halfPixelX = (1.0f / reference.width) * stepScale * axisScaleX;
            float halfPixelY = (1.0f / reference.height) * stepScale * axisScaleY;
            runKawasePass(kawaseUpsampleProgram, upTarget, current, halfPixelX, halfPixelY, tileMode);
            current = upTarget;
        }
        return current;
    }

    private void runKawasePass(int programId, RenderTarget output, RenderTarget input, float halfPixelX, float halfPixelY, int tileMode) {
        bindTargetFramebuffer(output);
        GLES30.glUseProgram(programId);

        GLES30.glUniform2f(GLES30.glGetUniformLocation(programId, "uHalfPixel"), halfPixelX, halfPixelY);
        GLES30.glUniform1i(GLES30.glGetUniformLocation(programId, "uTileMode"), tileMode);

        GLES30.glActiveTexture(GLES30.GL_TEXTURE0);
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, input.textureId);
        GLES30.glUniform1i(GLES30.glGetUniformLocation(programId, "uTexture"), 0);

        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4);
    }

    private static int mapTileMode(Shader.TileMode mode) {
        if (mode == Shader.TileMode.REPEAT) {
            return 1;
        }
        if (mode == Shader.TileMode.MIRROR) {
            return 2;
        }
        return 0;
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
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0);
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, source.textureId);
        GLES30.glUniform1i(GLES30.glGetUniformLocation(colorMatrixProgram, "uTexture"), 0);

        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4);
        return output;
    }

    private float[] probeColorFilterMatrix(ColorFilter filter) {
        Bitmap probeBitmap = Bitmap.createBitmap(5, 1, Bitmap.Config.ARGB_8888);
        Canvas probeCanvas = new Canvas(probeBitmap);
        Paint probePaint = new Paint();
        probePaint.setColorFilter(filter);
        probePaint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.SRC));

        int[] inputColors = {
                Color.argb(255, 64, 64, 64),
                Color.argb(255, 128, 64, 64),
                Color.argb(255, 64, 128, 64),
                Color.argb(255, 64, 64, 128),
                Color.argb(128, 64, 64, 64)
        };
        for (int index = 0; index < 5; index++) {
            probePaint.setColor(inputColors[index]);
            probeCanvas.drawRect(index, 0, index + 1, 1, probePaint);
        }

        float[][] outChannels = new float[5][4];
        for (int index = 0; index < 5; index++) {
            int pixel = probeBitmap.getPixel(index, 0);
            outChannels[index][0] = Color.red(pixel);
            outChannels[index][1] = Color.green(pixel);
            outChannels[index][2] = Color.blue(pixel);
            outChannels[index][3] = Color.alpha(pixel);
        }
        probeBitmap.recycle();

        float[] matrix = new float[20];
        for (int row = 0; row < 4; row++) {
            float col0 = (outChannels[1][row] - outChannels[0][row]) / 64.0f;
            float col1 = (outChannels[2][row] - outChannels[0][row]) / 64.0f;
            float col2 = (outChannels[3][row] - outChannels[0][row]) / 64.0f;
            float col3 = (outChannels[0][row] - outChannels[4][row]) / 127.0f;
            float offset = outChannels[0][row] - 64.0f * (col0 + col1 + col2) - 255.0f * col3;
            matrix[row * 5] = col0;
            matrix[row * 5 + 1] = col1;
            matrix[row * 5 + 2] = col2;
            matrix[row * 5 + 3] = col3;
            matrix[row * 5 + 4] = offset;
        }
        return matrix;
    }

    private RenderTarget evaluateOffset(RenderEffect.OffsetNode offset, RenderTarget viewBaseTarget) {
        RenderTarget source = evaluateNode(offset.input, viewBaseTarget);
        RenderTarget output = acquireTarget(source.width, source.height);

        bindTargetFramebuffer(output);
        GLES30.glUseProgram(offsetProgram);

        GLES30.glUniform2f(
                GLES30.glGetUniformLocation(offsetProgram, "uOffsetUv"),
                offset.offsetX / source.width,
                offset.offsetY / source.height
        );
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0);
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, source.textureId);
        GLES30.glUniform1i(GLES30.glGetUniformLocation(offsetProgram, "uTexture"), 0);

        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4);
        return output;
    }

    private RenderTarget evaluateBlend(RenderEffect.BlendNode blend, RenderTarget viewBaseTarget) {
        RenderTarget destination = evaluateNode(blend.dst, viewBaseTarget);
        RenderTarget source = evaluateNode(blend.src, viewBaseTarget);
        RenderTarget output = acquireTarget(viewportWidth, viewportHeight);

        bindTargetFramebuffer(output);
        GLES30.glUseProgram(blendProgram);

        GLES30.glActiveTexture(GLES30.GL_TEXTURE0);
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, destination.textureId);
        GLES30.glUniform1i(GLES30.glGetUniformLocation(blendProgram, "uDestinationTexture"), 0);

        GLES30.glActiveTexture(GLES30.GL_TEXTURE1);
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, source.textureId);
        GLES30.glUniform1i(GLES30.glGetUniformLocation(blendProgram, "uSourceTexture"), 1);

        GLES30.glUniform1i(GLES30.glGetUniformLocation(blendProgram, "uBlendMode"), blend.blendMode.shaderId);

        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4);
        return output;
    }

    private RenderTarget evaluateBitmap(RenderEffect.BitmapNode bitmapNode) {
        Bitmap bitmap = bitmapNode.bitmap;
        Integer textureId = uploadedBitmapTextures.get(bitmap);
        if (textureId == null) {
            int[] ids = new int[1];
            GLES30.glGenTextures(1, ids, 0);
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, ids[0]);
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR);
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR);
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE);
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE);
            GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bitmap, 0);
            textureId = ids[0];
            uploadedBitmapTextures.put(bitmap, textureId);
        }

        RenderTarget output = acquireTarget(viewportWidth, viewportHeight);
        bindTargetFramebuffer(output);
        GLES30.glUseProgram(bitmapRectProgram);

        float bitmapWidth = Math.max(1.0f, bitmap.getWidth());
        float bitmapHeight = Math.max(1.0f, bitmap.getHeight());
        Rect src = bitmapNode.src;
        Rect dst = bitmapNode.dst;

        GLES30.glUniform4f(
                GLES30.glGetUniformLocation(bitmapRectProgram, "uSrcNorm"),
                src.left / bitmapWidth,
                src.top / bitmapHeight,
                src.right / bitmapWidth,
                src.bottom / bitmapHeight
        );
        GLES30.glUniform4f(
                GLES30.glGetUniformLocation(bitmapRectProgram, "uDstNorm"),
                dst.left / (float) viewportWidth,
                dst.top / (float) viewportHeight,
                dst.right / (float) viewportWidth,
                dst.bottom / (float) viewportHeight
        );

        GLES30.glActiveTexture(GLES30.GL_TEXTURE0);
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textureId);
        GLES30.glUniform1i(GLES30.glGetUniformLocation(bitmapRectProgram, "uTexture"), 0);

        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4);
        return output;
    }

    private RenderTarget evaluateShader(RenderEffect.ShaderNode shaderNode) {
        CachedShaderTexture cached = uploadedShaderTextures.get(shaderNode.shader);
        if (cached == null || cached.width != viewportWidth || cached.height != viewportHeight) {
            if (cached != null) {
                GLES30.glDeleteTextures(1, new int[]{cached.textureId}, 0);
            }
            Bitmap shaderBitmap = Bitmap.createBitmap(viewportWidth, viewportHeight, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(shaderBitmap);
            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            paint.setShader(shaderNode.shader);
            canvas.drawRect(0, 0, viewportWidth, viewportHeight, paint);

            int[] ids = new int[1];
            GLES30.glGenTextures(1, ids, 0);
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, ids[0]);
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR);
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR);
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE);
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE);
            GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, shaderBitmap, 0);
            shaderBitmap.recycle();

            cached = new CachedShaderTexture();
            cached.textureId = ids[0];
            cached.width = viewportWidth;
            cached.height = viewportHeight;
            uploadedShaderTextures.put(shaderNode.shader, cached);
        }

        RenderTarget output = acquireTarget(viewportWidth, viewportHeight);
        bindTargetFramebuffer(output);
        GLES30.glUseProgram(bitmapRectProgram);

        GLES30.glUniform4f(GLES30.glGetUniformLocation(bitmapRectProgram, "uSrcNorm"), 0.0f, 0.0f, 1.0f, 1.0f);
        GLES30.glUniform4f(GLES30.glGetUniformLocation(bitmapRectProgram, "uDstNorm"), 0.0f, 0.0f, 1.0f, 1.0f);
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0);
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, cached.textureId);
        GLES30.glUniform1i(GLES30.glGetUniformLocation(bitmapRectProgram, "uTexture"), 0);

        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4);
        return output;
    }

    private void bindTargetFramebuffer(RenderTarget target) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, target.framebufferId);
        GLES30.glViewport(0, 0, target.width, target.height);
        GLES30.glInvalidateFramebuffer(GLES30.GL_FRAMEBUFFER, 1, COLOR_ATTACHMENT_ARRAY, 0);
    }

    private void drawTexturedQuad(int programId, int textureId) {
        GLES30.glUseProgram(programId);
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0);
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textureId);
        GLES30.glUniform1i(GLES30.glGetUniformLocation(programId, "uTexture"), 0);
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4);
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

        int[] textureIds = new int[1];
        GLES30.glGenTextures(1, textureIds, 0);
        created.textureId = textureIds[0];
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, created.textureId);
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, GLES30.GL_RGBA8, width, height);
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR);
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR);
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE);
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE);

        int[] framebufferIds = new int[1];
        GLES30.glGenFramebuffers(1, framebufferIds, 0);
        created.framebufferId = framebufferIds[0];
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, created.framebufferId);
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, created.textureId, 0);

        renderTargetPool.add(created);
        return created;
    }

    private void releaseAllTargets() {
        for (int index = 0; index < renderTargetPool.size(); index++) {
            renderTargetPool.get(index).inUse = false;
        }
    }

    private int createProgram(String vertexSource, String fragmentSource) {
        int vertexShader = compileShader(GLES30.GL_VERTEX_SHADER, vertexSource);
        int fragmentShader = compileShader(GLES30.GL_FRAGMENT_SHADER, fragmentSource);
        int program = GLES30.glCreateProgram();
        GLES30.glAttachShader(program, vertexShader);
        GLES30.glAttachShader(program, fragmentShader);
        GLES30.glBindAttribLocation(program, 0, "aPosition");
        GLES30.glBindAttribLocation(program, 1, "aTexCoord");
        GLES30.glLinkProgram(program);
        GLES30.glDeleteShader(vertexShader);
        GLES30.glDeleteShader(fragmentShader);
        return program;
    }

    private int compileShader(int type, String source) {
        int shader = GLES30.glCreateShader(type);
        GLES30.glShaderSource(shader, source);
        GLES30.glCompileShader(shader);
        return shader;
    }

    private void releaseResources() {
        if (inputSurface != null) {
            inputSurface.release();
            inputSurface = null;
        }
        if (inputSurfaceTexture != null) {
            inputSurfaceTexture.release();
            inputSurfaceTexture = null;
        }
        if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
            for (RenderTarget target : renderTargetPool) {
                GLES30.glDeleteFramebuffers(1, new int[]{target.framebufferId}, 0);
                GLES30.glDeleteTextures(1, new int[]{target.textureId}, 0);
            }
            renderTargetPool.clear();
            for (Integer textureId : uploadedBitmapTextures.values()) {
                GLES30.glDeleteTextures(1, new int[]{textureId}, 0);
            }
            uploadedBitmapTextures.clear();
            for (CachedShaderTexture cached : uploadedShaderTextures.values()) {
                GLES30.glDeleteTextures(1, new int[]{cached.textureId}, 0);
            }
            uploadedShaderTextures.clear();
            if (externalTextureId != 0) {
                GLES30.glDeleteTextures(1, new int[]{externalTextureId}, 0);
                externalTextureId = 0;
            }
            if (quadVaoId != 0) {
                GLES30.glDeleteVertexArrays(1, new int[]{quadVaoId}, 0);
                quadVaoId = 0;
            }
            if (quadVboId != 0) {
                GLES30.glDeleteBuffers(1, new int[]{quadVboId}, 0);
                quadVboId = 0;
            }
            if (eglOutputSurface != EGL14.EGL_NO_SURFACE) {
                EGL14.eglDestroySurface(eglDisplay, eglOutputSurface);
                eglOutputSurface = EGL14.EGL_NO_SURFACE;
            }
            if (eglContext != EGL14.EGL_NO_CONTEXT) {
                EGL14.eglDestroyContext(eglDisplay, eglContext);
                eglContext = EGL14.EGL_NO_CONTEXT;
            }
            EGL14.eglTerminate(eglDisplay);
            eglDisplay = EGL14.EGL_NO_DISPLAY;
        }
    }
}
