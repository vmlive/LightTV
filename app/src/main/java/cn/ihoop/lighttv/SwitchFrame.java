package cn.ihoop.lighttv;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.PixelCopy;
import android.view.SurfaceView;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;

import androidx.annotation.RequiresApi;

final class SwitchFrame {
    private static final long CAPTURE_BUDGET_MS = 90;
    private static final int MAX_DIMENSION = 480;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ImageView image;
    private final Runnable deadline = () -> finish(null);
    private Runnable pendingTune;
    private boolean copying;

    SwitchFrame(FrameLayout screen) {
        image = new ImageView(screen.getContext());
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        image.setBackgroundColor(Color.BLACK);
        image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        image.setVisibility(View.GONE);
        screen.addView(image, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
    }

    boolean isWaiting() {
        return pendingTune != null;
    }

    void beforeTune(View videoSurface, boolean hasFrame, Runnable tune) {
        if (pendingTune != null) {
            // A second remote press supersedes the channel queued during this capture.
            pendingTune = tune;
            return;
        }
        if (!hasFrame || copying || Build.VERSION.SDK_INT < Build.VERSION_CODES.N
                || !(videoSurface instanceof SurfaceView)) {
            tune.run();
            return;
        }
        SurfaceView surface = (SurfaceView) videoSurface;
        int width = surface.getWidth();
        int height = surface.getHeight();
        if (width <= 0 || height <= 0 || !surface.getHolder().getSurface().isValid()) {
            tune.run();
            return;
        }
        float scale = Math.min(1f, MAX_DIMENSION / (float) Math.max(width, height));
        Bitmap bitmap = Bitmap.createBitmap(Math.max(1, Math.round(width * scale)),
                Math.max(1, Math.round(height * scale)), Bitmap.Config.ARGB_8888);
        pendingTune = tune;
        copying = true;
        main.postDelayed(deadline, CAPTURE_BUDGET_MS);
        try {
            Api24.copy(surface, bitmap, main, success -> {
                copying = false;
                finish(success ? bitmap : null);
            });
        } catch (IllegalArgumentException ignored) {
            copying = false;
            finish(null);
        }
    }

    private void finish(Bitmap bitmap) {
        Runnable tune = pendingTune;
        if (tune == null) return;
        pendingTune = null;
        main.removeCallbacks(deadline);
        if (bitmap != null) {
            image.setImageBitmap(bitmap);
            image.setVisibility(View.VISIBLE);
        }
        tune.run();
    }

    void clear() {
        image.setVisibility(View.GONE);
        image.setImageDrawable(null);
    }

    void release() {
        pendingTune = null;
        main.removeCallbacks(deadline);
        clear();
    }

    private interface CopyResult {
        void completed(boolean success);
    }

    @RequiresApi(24)
    private static final class Api24 {
        static void copy(SurfaceView surface, Bitmap bitmap, Handler handler, CopyResult result) {
            PixelCopy.request(surface, bitmap, code -> result.completed(code == PixelCopy.SUCCESS), handler);
        }
    }
}
