package android.graphics;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.PorterDuff;
import android.graphics.Rect;
import android.graphics.SurfaceTexture;
import android.util.AttributeSet;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.ViewParent;
import android.widget.FrameLayout;

public class RenderEffectLayout extends FrameLayout implements TextureView.SurfaceTextureListener {

    private final TextureView outputTextureView;
    private final RenderEffectRenderer renderer;
    private RenderEffect activeEffect;

    public RenderEffectLayout(Context context) {
        this(context, null);
    }

    public RenderEffectLayout(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public RenderEffectLayout(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        renderer = new RenderEffectRenderer();
        outputTextureView = new TextureView(context);
        outputTextureView.setOpaque(false);
        outputTextureView.setClickable(false);
        outputTextureView.setFocusable(false);
        outputTextureView.setSurfaceTextureListener(this);
        outputTextureView.setVisibility(GONE);
        addView(outputTextureView, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
    }

    public void setRenderEffect(RenderEffect effect) {
        activeEffect = effect;
        renderer.setEffect(effect);
        outputTextureView.setVisibility(effect != null ? VISIBLE : GONE);
        outputTextureView.bringToFront();
        invalidate();
    }

    public RenderEffect getRenderEffect() {
        return activeEffect;
    }

    @Override
    protected void dispatchDraw(Canvas canvas) {
        Surface inputSurface = renderer.getInputSurface();
        if (activeEffect == null || inputSurface == null || getWidth() <= 0 || getHeight() <= 0) {
            int childCount = getChildCount();
            long drawingTime = getDrawingTime();
            for (int index = 0; index < childCount; index++) {
                View child = getChildAt(index);
                if (child != outputTextureView && child.getVisibility() == VISIBLE) {
                    drawChild(canvas, child, drawingTime);
                }
            }
            return;
        }

        Canvas hardwareCanvas = inputSurface.lockHardwareCanvas();
        try {
            hardwareCanvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR);
            int childCount = getChildCount();
            long drawingTime = getDrawingTime();
            for (int index = 0; index < childCount; index++) {
                View child = getChildAt(index);
                if (child != outputTextureView && child.getVisibility() == VISIBLE) {
                    drawChild(hardwareCanvas, child, drawingTime);
                }
            }
        } finally {
            inputSurface.unlockCanvasAndPost(hardwareCanvas);
        }

        drawChild(canvas, outputTextureView, getDrawingTime());
    }

    @Override
    public ViewParent invalidateChildInParent(int[] location, Rect dirty) {
        invalidate();
        return super.invalidateChildInParent(location, dirty);
    }

    @Override
    public void onSurfaceTextureAvailable(SurfaceTexture surface, int width, int height) {
        renderer.initializeOutput(surface, width, height, new RenderEffectRenderer.ReadyCallback() {
            @Override
            public void onRendererReady() {
                postInvalidate();
            }
        });
    }

    @Override
    public void onSurfaceTextureSizeChanged(SurfaceTexture surface, int width, int height) {
        renderer.updateSize(width, height);
        invalidate();
    }

    @Override
    public boolean onSurfaceTextureDestroyed(SurfaceTexture surface) {
        renderer.release();
        return true;
    }

    @Override
    public void onSurfaceTextureUpdated(SurfaceTexture surface) {
    }
}
