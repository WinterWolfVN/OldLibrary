package oldlib.android.app;

import android.graphics.Rect;
import android.util.Rational;

// Support Android 5-9
public class PictureInPictureParams {
    private final Rational aspectRatio;
    private final Rect sourceRectHint;
    private final boolean autoEnterEnabled;
    private final boolean seamlessResizeEnabled;

    private PictureInPictureParams(Builder builder) {
        this.aspectRatio = builder.aspectRatio;
        this.sourceRectHint = builder.sourceRectHint;
        this.autoEnterEnabled = builder.autoEnterEnabled;
        this.seamlessResizeEnabled = builder.seamlessResizeEnabled;
    }

    public Rational getAspectRatio() {
        return aspectRatio;
    }

    public Rect getSourceRectHint() {
        return sourceRectHint;
    }

    public boolean isAutoEnterEnabled() {
        return autoEnterEnabled;
    }

    public boolean isSeamlessResizeEnabled() {
        return seamlessResizeEnabled;
    }

    public static class Builder {
        private Rational aspectRatio = new Rational(16, 9);
        private Rect sourceRectHint;
        private boolean autoEnterEnabled = false;
        private boolean seamlessResizeEnabled = true;

        public Builder setAspectRatio(Rational aspectRatio) {
            this.aspectRatio = aspectRatio;
            return this;
        }

        public Builder setSourceRectHint(Rect sourceRectHint) {
            this.sourceRectHint = sourceRectHint;
            return this;
        }

        public Builder setAutoEnterEnabled(boolean autoEnterEnabled) {
            this.autoEnterEnabled = autoEnterEnabled;
            return this;
        }

        public Builder setSeamlessResizeEnabled(boolean seamlessResizeEnabled) {
            this.seamlessResizeEnabled = seamlessResizeEnabled;
            return this;
        }

        public PictureInPictureParams build() {
            return new PictureInPictureParams(this);
        }
    }
}
