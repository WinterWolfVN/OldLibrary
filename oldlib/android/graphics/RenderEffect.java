package android.graphics;

import android.graphics.Bitmap;
import android.graphics.ColorFilter;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Rect;
import android.graphics.Shader;
import android.os.Build;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.FrameLayout;

public final class RenderEffect {

    final RenderEffectNode rootNode;

    private RenderEffect(RenderEffectNode rootNode) {
        this.rootNode = rootNode;
    }

    public static RenderEffect createOffsetEffect(float offsetX, float offsetY) {
        return createOffsetEffect(offsetX, offsetY, null);
    }

    public static RenderEffect createOffsetEffect(float offsetX, float offsetY, RenderEffect input) {
        return new RenderEffect(new OffsetNode(offsetX, offsetY, input != null ? input.rootNode : null));
    }

    public static RenderEffect createBlurEffect(float radiusX, float radiusY, RenderEffect inputEffect, Shader.TileMode edgeTreatment) {
        if (radiusX < 0.0f || radiusY < 0.0f) {
            throw new IllegalArgumentException("Blur radii must be non-negative");
        }
        Shader.TileMode safeMode = edgeTreatment != null ? edgeTreatment : Shader.TileMode.CLAMP;
        return new RenderEffect(new BlurNode(radiusX, radiusY, inputEffect != null ? inputEffect.rootNode : null, safeMode));
    }

    public static RenderEffect createBlurEffect(float radiusX, float radiusY, Shader.TileMode edgeTreatment) {
        return createBlurEffect(radiusX, radiusY, null, edgeTreatment);
    }

    public static RenderEffect createColorFilterEffect(ColorFilter colorFilter, RenderEffect renderEffect) {
        if (colorFilter == null) {
            throw new NullPointerException("ColorFilter must not be null");
        }
        return new RenderEffect(new ColorFilterNode(colorFilter, renderEffect != null ? renderEffect.rootNode : null));
    }

    public static RenderEffect createColorFilterEffect(ColorFilter colorFilter) {
        return createColorFilterEffect(colorFilter, null);
    }

    public static RenderEffect createChainEffect(RenderEffect outer, RenderEffect inner) {
        if (outer == null || inner == null) {
            throw new NullPointerException("Outer and inner RenderEffect must not be null");
        }
        return new RenderEffect(new ChainNode(outer.rootNode, inner.rootNode));
    }

    public static RenderEffect createBlendModeEffect(RenderEffect dst, RenderEffect src, BlendMode blendMode) {
        if (dst == null || src == null || blendMode == null) {
            throw new NullPointerException("Blend inputs and BlendMode must not be null");
        }
        return new RenderEffect(new BlendNode(dst.rootNode, src.rootNode, blendMode));
    }

    public static RenderEffect createBitmapEffect(Bitmap bitmap) {
        if (bitmap == null) {
            throw new NullPointerException("Bitmap must not be null");
        }
        Rect fullBounds = new Rect(0, 0, bitmap.getWidth(), bitmap.getHeight());
        return new RenderEffect(new BitmapNode(bitmap, fullBounds, fullBounds));
    }

    public static RenderEffect createBitmapEffect(Bitmap bitmap, Rect src, Rect dst) {
        if (bitmap == null) {
            throw new NullPointerException("Bitmap must not be null");
        }
        Rect safeSource = src != null ? new Rect(src) : new Rect(0, 0, bitmap.getWidth(), bitmap.getHeight());
        Rect safeDestination = dst != null ? new Rect(dst) : new Rect(0, 0, bitmap.getWidth(), bitmap.getHeight());
        return new RenderEffect(new BitmapNode(bitmap, safeSource, safeDestination));
    }

    public static RenderEffect createShaderEffect(Shader shader) {
        if (shader == null) {
            throw new NullPointerException("Shader must not be null");
        }
        return new RenderEffect(new ShaderNode(shader));
    }

    public static void setRenderEffect(View view, RenderEffect renderEffect) {
        if (view == null) {
            return;
        }
        if (view instanceof RenderEffectLayout) {
            ((RenderEffectLayout) view).setRenderEffect(renderEffect);
            return;
        }
        ViewParent parent = view.getParent();
        if (parent instanceof RenderEffectLayout) {
            ((RenderEffectLayout) parent).setRenderEffect(renderEffect);
            return;
        }
        if (renderEffect == null) {
            return;
        }
        if (!(parent instanceof ViewGroup)) {
            throw new IllegalStateException("View must be attached to a ViewGroup before calling setRenderEffect");
        }
        ViewGroup parentGroup = (ViewGroup) parent;
        int childIndex = parentGroup.indexOfChild(view);
        ViewGroup.LayoutParams originalParams = view.getLayoutParams();
        parentGroup.removeViewAt(childIndex);

        RenderEffectLayout wrapper = new RenderEffectLayout(view.getContext());
        FrameLayout.LayoutParams childParams = new FrameLayout.LayoutParams(
                originalParams.width == ViewGroup.LayoutParams.WRAP_CONTENT ? ViewGroup.LayoutParams.WRAP_CONTENT : ViewGroup.LayoutParams.MATCH_PARENT,
                originalParams.height == ViewGroup.LayoutParams.WRAP_CONTENT ? ViewGroup.LayoutParams.WRAP_CONTENT : ViewGroup.LayoutParams.MATCH_PARENT
        );
        wrapper.addView(view, childParams);
        parentGroup.addView(wrapper, childIndex, originalParams);
        wrapper.setRenderEffect(renderEffect);
    }

    static abstract class RenderEffectNode {
    }

    static final class BlurNode extends RenderEffectNode {
        final float radiusX;
        final float radiusY;
        final RenderEffectNode input;
        final Shader.TileMode tileMode;

        BlurNode(float radiusX, float radiusY, RenderEffectNode input, Shader.TileMode tileMode) {
            this.radiusX = radiusX;
            this.radiusY = radiusY;
            this.input = input;
            this.tileMode = tileMode;
        }
    }

    static final class OffsetNode extends RenderEffectNode {
        final float offsetX;
        final float offsetY;
        final RenderEffectNode input;

        OffsetNode(float offsetX, float offsetY, RenderEffectNode input) {
            this.offsetX = offsetX;
            this.offsetY = offsetY;
            this.input = input;
        }
    }

    static final class ColorFilterNode extends RenderEffectNode {
        final ColorFilter colorFilter;
        final float[] matrixValues;
        final RenderEffectNode input;

        ColorFilterNode(ColorFilter colorFilter, RenderEffectNode input) {
            this.colorFilter = colorFilter;
            this.matrixValues = extractMatrixIfPossible(colorFilter);
            this.input = input;
        }

        private static float[] extractMatrixIfPossible(ColorFilter filter) {
            if (Build.VERSION.SDK_INT >= 26 && filter instanceof ColorMatrixColorFilter) {
                ColorMatrix matrix = new ColorMatrix();
                ((ColorMatrixColorFilter) filter).getColorMatrix(matrix);
                return matrix.getArray().clone();
            }
            return null;
        }
    }

    static final class ChainNode extends RenderEffectNode {
        final RenderEffectNode outer;
        final RenderEffectNode inner;

        ChainNode(RenderEffectNode outer, RenderEffectNode inner) {
            this.outer = outer;
            this.inner = inner;
        }
    }

    static final class BlendNode extends RenderEffectNode {
        final RenderEffectNode dst;
        final RenderEffectNode src;
        final BlendMode blendMode;

        BlendNode(RenderEffectNode dst, RenderEffectNode src, BlendMode blendMode) {
            this.dst = dst;
            this.src = src;
            this.blendMode = blendMode;
        }
    }

    static final class BitmapNode extends RenderEffectNode {
        final Bitmap bitmap;
        final Rect src;
        final Rect dst;

        BitmapNode(Bitmap bitmap, Rect src, Rect dst) {
            this.bitmap = bitmap;
            this.src = src;
            this.dst = dst;
        }
    }

    static final class ShaderNode extends RenderEffectNode {
        final Shader shader;

        ShaderNode(Shader shader) {
            this.shader = shader;
        }
    }
}
