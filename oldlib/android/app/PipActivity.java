package oldlib.android.app;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.PorterDuff;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.util.Rational;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;

public abstract class PipActivity extends Activity {
    private PictureInPictureParams mPictureInPictureParams;
    private WindowManager mWindowManager;
    private SurfaceView mPipSurfaceView;
    private SurfaceRenderThread mRenderThread;
    private boolean mIsInPipMode = false;
    private boolean mIsStashed = false;
    private View mSourceView;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        mWindowManager = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
    }

    public void setPictureInPictureParams(PictureInPictureParams params) {
        this.mPictureInPictureParams = params;
    }

    public boolean enterPictureInPictureMode(PictureInPictureParams params) {
        this.mPictureInPictureParams = params;
        return startPipSession();
    }

    public void enterPictureInPictureMode() {
        if (mPictureInPictureParams == null) {
            mPictureInPictureParams = new PictureInPictureParams.Builder().build();
        }
        startPipSession();
    }

    public boolean isInPictureInPictureMode() {
        return mIsInPipMode;
    }

    public void onPictureInPictureModeChanged(boolean isInPictureInPictureMode, Configuration newConfig) {
    }

    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        if (mPictureInPictureParams != null && mPictureInPictureParams.isAutoEnterEnabled() && !mIsInPipMode) {
            enterPictureInPictureMode(mPictureInPictureParams);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (mIsInPipMode) {
            dismissPipWindow();
        }
    }

    private boolean checkOverlayPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            if (!Settings.canDrawOverlays(this)) {
                Intent intent = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName()));
                startActivity(intent);
                return false;
            }
        }
        return true;
    }

    private boolean startPipSession() {
        if (!checkOverlayPermission()) {
            return false;
        }
        if (mIsInPipMode) {
            dismissPipWindow();
        }

        mSourceView = findTargetSourceView();
        final int screenWidth = getResources().getDisplayMetrics().widthPixels;
        final Rational ratio = mPictureInPictureParams.getAspectRatio() != null ? mPictureInPictureParams.getAspectRatio() : new Rational(16, 9);
        final int pipWidth = (int) (screenWidth * 0.60f);
        final int pipHeight = (int) (pipWidth * ((float) ratio.getDenominator() / ratio.getNumerator()));

        int windowType;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            windowType = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
        } else {
            windowType = WindowManager.LayoutParams.TYPE_PHONE;
        }
        final WindowManager.LayoutParams layoutParams = new WindowManager.LayoutParams(pipWidth, pipHeight, windowType, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS, PixelFormat.TRANSLUCENT);
        layoutParams.gravity = Gravity.TOP | Gravity.START;
        Rect sourceHint = mPictureInPictureParams.getSourceRectHint();
        if (sourceHint != null) {
            layoutParams.x = sourceHint.left;
            layoutParams.y = sourceHint.top;
            layoutParams.width = sourceHint.width();
            layoutParams.height = sourceHint.height();
        } else {
            layoutParams.x = screenWidth - pipWidth - 32;
            layoutParams.y = 120;
        }

        mPipSurfaceView = new SurfaceView(this);
        mPipSurfaceView.setZOrderOnTop(true);
        mPipSurfaceView.getHolder().setFormat(PixelFormat.TRANSLUCENT);
        mPipSurfaceView.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override
            public void surfaceCreated(SurfaceHolder holder) {
                mRenderThread = new SurfaceRenderThread(holder, mSourceView);
                mRenderThread.startRunning();
            }

            @Override
            public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
            }

            @Override
            public void surfaceDestroyed(SurfaceHolder holder) {
                if (mRenderThread != null) {
                    mRenderThread.stopRunning();
                    mRenderThread = null;
                }
            }
        });
        setupPipGestures(mPipSurfaceView, layoutParams, ratio, screenWidth);
        mWindowManager.addView(mPipSurfaceView, layoutParams);
        mIsInPipMode = true;

        if (sourceHint != null) {
            ValueAnimator anim = ValueAnimator.ofFloat(0.0f, 1.0f);
            anim.setDuration(260);
            anim.setInterpolator(new DecelerateInterpolator());
            final int startX = layoutParams.x;
            final int startY = layoutParams.y;
            final int startW = layoutParams.width;
            final int startH = layoutParams.height;
            final int targetX = screenWidth - pipWidth - 32;
            final int targetY = 120;

            anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override
                public void onAnimationUpdate(ValueAnimator animation) {
                    float f = animation.getAnimatedFraction();
                    layoutParams.x = (int) (startX + (targetX - startX) * f);
                    layoutParams.y = (int) (startY + (targetY - startY) * f);
                    layoutParams.width = (int) (startW + (pipWidth - startW) * f);
                    layoutParams.height = (int) (startH + (pipHeight - startH) * f);
                    if (mPipSurfaceView != null && mPipSurfaceView.getWindowToken() != null) {
                        mWindowManager.updateViewLayout(mPipSurfaceView, layoutParams);
                    }
                }
            });
            anim.start();
        }
        onPictureInPictureModeChanged(true, getResources().getConfiguration());
        moveTaskToBack(true);
        return true;
    }

    private View findTargetSourceView() {
        Rect hint = mPictureInPictureParams.getSourceRectHint();
        if (hint != null) {
            View view = findViewMatchingRect(getWindow().getDecorView(), hint);
            if (view != null) return view;
        }
        return getWindow().getDecorView();
    }

    private View findViewMatchingRect(View root, Rect rect) {
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                View child = group.getChildAt(i);
                Rect out = new Rect();
                child.getGlobalVisibleRect(out);
                if (out.equals(rect)) return child;
                View deeper = findViewMatchingRect(child, rect);
                if (deeper != null) return deeper;
            }
        }
        return null;
    }

    private void setupPipGestures(final View view, final WindowManager.LayoutParams lp, final Rational ratio, final int screenWidth) {
        final ScaleGestureDetector scaleDetector = new ScaleGestureDetector(this, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScale(ScaleGestureDetector detector) {
                float scale = detector.getScaleFactor();
                int newWidth = (int) (lp.width * scale);
                int minW = (int) (screenWidth * 0.35f);
                int maxW = (int) (screenWidth * 0.95f);
                if (newWidth >= minW && newWidth <= maxW) {
                    lp.width = newWidth;
                    lp.height = (int) (newWidth * ((float) ratio.getDenominator() / ratio.getNumerator()));
                    if (view.getWindowToken() != null) {
                        mWindowManager.updateViewLayout(view, lp);
                    }
                }
                return true;
            }
        });

        view.setOnTouchListener(new View.OnTouchListener() {
            private int initialX;
            private int initialY;
            private float rawTouchX;
            private float rawTouchY;
            private boolean isClick;

            @Override
            public boolean onTouch(View v, MotionEvent event) {
                scaleDetector.onTouchEvent(event);
                if (scaleDetector.isInProgress()) return true;

                switch (event.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        initialX = lp.x;
                        initialY = lp.y;
                        rawTouchX = event.getRawX();
                        rawTouchY = event.getRawY();
                        isClick = true;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        float dx = event.getRawX() - rawTouchX;
                        float dy = event.getRawY() - rawTouchY;
                        if (Math.abs(dx) > 10 || Math.abs(dy) > 10) isClick = false;
                        if (mIsStashed) {
                            mIsStashed = false;
                            view.setAlpha(1.0f);
                        }
                        lp.x = initialX + (int) dx;
                        lp.y = initialY + (int) dy;
                        if (view.getWindowToken() != null) {
                            mWindowManager.updateViewLayout(v, lp);
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                        if (isClick) {
                            if (mIsStashed) {
                                triggerUnstashAnimation(view, lp, screenWidth);
                            } else {
                                dismissPipWindow();
                                Intent intent = new Intent(PipActivity.this, PipActivity.this.getClass());
                                intent.setFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                                startActivity(intent);
                            }
                        } else {
                            verifyEdgeStash(view, lp, screenWidth);
                        }
                        return true;
                }
                return false;
            }
        });
    }

    private void verifyEdgeStash(View view, WindowManager.LayoutParams lp, int screenWidth) {
        int threshold = 60;
        if (lp.x < threshold) {
            triggerStashAnimation(view, lp, -(int) (lp.width * 0.70f));
        } else if (lp.x > screenWidth - lp.width - threshold) {
            triggerStashAnimation(view, lp, screenWidth - (int) (lp.width * 0.30f));
        }
    }

    private void triggerStashAnimation(final View view, final WindowManager.LayoutParams lp, int targetX) {
        ValueAnimator anim = ValueAnimator.ofInt(lp.x, targetX);
        anim.setDuration(200);
        anim.setInterpolator(new DecelerateInterpolator());
        anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator animation) {
                lp.x = (Integer) animation.getAnimatedValue();
                if (view.getWindowToken() != null) {
                    mWindowManager.updateViewLayout(view, lp);
                }
            }
        });
        anim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                mIsStashed = true;
                view.setAlpha(0.65f);
            }
        });
        anim.start();
    }

    private void triggerUnstashAnimation(final View view, final WindowManager.LayoutParams lp, int screenWidth) {
        int targetX = lp.x < 0 ? 32 : screenWidth - lp.width - 32;
        ValueAnimator anim = ValueAnimator.ofInt(lp.x, targetX);
        anim.setDuration(200);
        anim.setInterpolator(new DecelerateInterpolator());
        anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator animation) {
                lp.x = (Integer) animation.getAnimatedValue();
                if (view.getWindowToken() != null) {
                    mWindowManager.updateViewLayout(view, lp);
                }
            }
        });
        anim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                mIsStashed = false;
                view.setAlpha(1.0f);
            }
        });
        anim.start();
    }

    private void dismissPipWindow() {
        if (mPipSurfaceView != null && mWindowManager != null) {
            try {
                if (mRenderThread != null) {
                    mRenderThread.stopRunning();
                    mRenderThread = null;
                }
                mPipSurfaceView.setOnTouchListener(null);
                if (mPipSurfaceView.getWindowToken() != null) {
                    mWindowManager.removeView(mPipSurfaceView);
                }
            } catch (Exception ignored) {
            } finally {
                mPipSurfaceView = null;
                mIsInPipMode = false;
                mIsStashed = false;
                onPictureInPictureModeChanged(false, getResources().getConfiguration());
            }
        }
    }

    private static class SurfaceRenderThread extends Thread {
        private final SurfaceHolder mHolder;
        private final View mTargetView;
        private volatile boolean mRunning = false;

        public SurfaceRenderThread(SurfaceHolder holder, View targetView) {
            this.mHolder = holder;
            this.mTargetView = targetView;
        }

        public void startRunning() {
            mRunning = true;
            start();
        }

        public void stopRunning() {
            mRunning = false;
            try {
                join(300);
            } catch (InterruptedException ignored) {}
        }

        @Override
        public void run() {
            while (mRunning) {
                Canvas canvas = null;
                try {
                    canvas = mHolder.lockCanvas();
                    if (canvas != null) {
                        canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR);
                        int canvasWidth = canvas.getWidth();
                        int canvasHeight = canvas.getHeight();
                        int targetWidth = mTargetView.getWidth();
                        int targetHeight = mTargetView.getHeight();
                        if (targetWidth > 0 && targetHeight > 0) {
                            float scaleX = (float) canvasWidth / targetWidth;
                            float scaleY = (float) canvasHeight / targetHeight;
                            float scale = Math.min(scaleX, scaleY);
                            canvas.save();
                            canvas.scale(scale, scale);
                            mTargetView.draw(canvas);
                            canvas.restore();
                        }
                    }
                } catch (Exception ignored) {
                } finally {
                    if (canvas != null) {
                        try {
                            mHolder.unlockCanvasAndPost(canvas);
                        } catch (Exception ignored) {}
                    }
                }
                try {
                    Thread.sleep(16);
                } catch (InterruptedException e) {
                    break;
                }
            }
        }
    }
}