package com.nothing.mediasheet;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewParent;
import android.view.animation.PathInterpolator;

/**
 * Clean glass seek/volume slider:
 * - MODE_SEEK: dotless rounded bar with subtle thickness/opacity reaction to playback & drag.
 * - MODE_VOLUME: sleek capsule bar with thumb.
 */
final class GlowSeekBarView extends View {
    interface Listener {
        void onProgressChanged(float progress, boolean fromUser);
        void onStartTracking(float progress);
        void onStopTracking(float progress);
    }

    static final int MODE_SEEK = 0;
    static final int MODE_VOLUME = 1;

    private final int mMode;
    private final Paint mTrackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mActivePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mThumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mThumbRingPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private float mProgress;
    private boolean mDragging;
    private boolean mSeekEnabled = true;
    private boolean mDark = true;
    private boolean mPlaying;
    private Listener mListener;

    private float mPlayIntensity;
    private float mDragIntensity;
    private ValueAnimator mPlayAnimator;
    private ValueAnimator mDragAnimator;
    private float mLastHapticProgress = -1f;

    GlowSeekBarView(Context context, int mode) {
        super(context);
        mMode = mode;
        mTrackPaint.setStyle(Paint.Style.FILL);
        mActivePaint.setStyle(Paint.Style.FILL);
        mThumbPaint.setStyle(Paint.Style.FILL);
        mThumbRingPaint.setStyle(Paint.Style.STROKE);
        updateTheme(GlassArtworkHelper.isDark(context));
    }

    void setListener(Listener listener) {
        mListener = listener;
    }

    void setSeekEnabled(boolean enabled) {
        mSeekEnabled = enabled;
    }

    void setPlaying(boolean playing) {
        if (mMode != MODE_SEEK || mPlaying == playing) return;
        mPlaying = playing;
        if (mPlayAnimator != null) mPlayAnimator.cancel();
        float target = playing ? 1f : 0f;
        if (!isAttachedToWindow() || !ValueAnimator.areAnimatorsEnabled()) {
            mPlayIntensity = target;
            invalidate();
            return;
        }
        mPlayAnimator = ValueAnimator.ofFloat(mPlayIntensity, target);
        mPlayAnimator.setDuration(215L);
        mPlayAnimator.setInterpolator(new PathInterpolator(0.22f, 1f, 0.36f, 1f));
        mPlayAnimator.addUpdateListener(va -> {
            mPlayIntensity = (Float) va.getAnimatedValue();
            invalidate();
        });
        mPlayAnimator.start();
    }

    private void animateDrag(boolean dragging) {
        if (mDragAnimator != null) mDragAnimator.cancel();
        float target = dragging ? 1f : 0f;
        if (!isAttachedToWindow() || !ValueAnimator.areAnimatorsEnabled()) {
            mDragIntensity = target;
            invalidate();
            return;
        }
        mDragAnimator = ValueAnimator.ofFloat(mDragIntensity, target);
        mDragAnimator.setDuration(dragging ? 110L : 165L);
        mDragAnimator.setInterpolator(new PathInterpolator(0.22f, 1f, 0.36f, 1f));
        mDragAnimator.addUpdateListener(va -> {
            mDragIntensity = (Float) va.getAnimatedValue();
            invalidate();
        });
        mDragAnimator.start();
    }

    void stopAnimations() {
        if (mPlayAnimator != null) {
            mPlayAnimator.cancel();
            mPlayAnimator = null;
        }
        if (mDragAnimator != null) {
            mDragAnimator.cancel();
            mDragAnimator = null;
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        stopAnimations();
        super.onDetachedFromWindow();
    }

    void updateTheme(boolean dark) {
        mDark = dark;
        if (dark) {
            mTrackPaint.setColor(0x36ffffff);
            mActivePaint.setColor(0xffffffff);
            mThumbPaint.setColor(0xffffffff);
            mThumbRingPaint.setColor(0x45000000);
        } else {
            mTrackPaint.setColor(0x20000000);
            mActivePaint.setColor(0xff1a1a1d);
            mThumbPaint.setColor(0xff1a1a1d);
            mThumbRingPaint.setColor(0x30ffffff);
        }
        invalidate();
    }

    void setProgress(float progress) {
        if (mDragging) return;
        float clamped = clamp01(progress);
        if (Math.abs(clamped - mProgress) > 0.0005f) {
            mProgress = clamped;
            invalidate();
        }
    }

    float getProgress() {
        return mProgress;
    }

    boolean isDragging() {
        return mDragging;
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int h = GlassArtworkHelper.dpInt(getContext(), mMode == MODE_SEEK ? 32f : 30f);
        int w = resolveSize(GlassArtworkHelper.dpInt(getContext(), 240f), widthMeasureSpec);
        setMeasuredDimension(w, resolveSize(h, heightMeasureSpec));
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!mSeekEnabled || !isEnabled()) return false;
        int action = event.getActionMasked();
        switch (action) {
            case MotionEvent.ACTION_DOWN: {
                ViewParent parent = getParent();
                if (parent != null) parent.requestDisallowInterceptTouchEvent(true);
                mDragging = true;
                animateDrag(true);
                mProgress = xToProgress(event.getX());
                mLastHapticProgress = mProgress;
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                if (mListener != null) {
                    mListener.onStartTracking(mProgress);
                    mListener.onProgressChanged(mProgress, true);
                }
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                if (!mDragging) return false;
                float next = xToProgress(event.getX());
                if (mMode == MODE_SEEK) {
                    if ((next == 0f && mProgress > 0f) || (next == 1f && mProgress < 1f)) {
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                        mLastHapticProgress = next;
                    } else if (Math.abs(next - mLastHapticProgress) >= 0.05f) {
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                        mLastHapticProgress = next;
                    }
                }
                mProgress = next;
                if (mListener != null) {
                    mListener.onProgressChanged(mProgress, true);
                }
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                if (!mDragging) return false;
                mProgress = xToProgress(event.getX());
                mDragging = false;
                animateDrag(false);
                if (action == MotionEvent.ACTION_UP && mMode == MODE_SEEK) {
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                }
                if (mListener != null) {
                    mListener.onProgressChanged(mProgress, true);
                    mListener.onStopTracking(mProgress);
                }
                invalidate();
                return true;
            }
            default:
                return super.onTouchEvent(event);
        }
    }

    private float xToProgress(float x) {
        float pad = getHorizontalInset();
        float usable = Math.max(1f, getWidth() - pad * 2f);
        return clamp01((x - pad) / usable);
    }

    private float getHorizontalInset() {
        return GlassArtworkHelper.dp(getContext(), mMode == MODE_SEEK ? 6f : 8f);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        float pad = getHorizontalInset();
        float left = pad;
        float right = w - pad;
        if (right <= left) return;

        float cy = h * 0.5f;
        float trackH;
        if (mMode == MODE_SEEK) {
            float baseH = 5.0f + 0.6f * mPlayIntensity + 2.2f * mDragIntensity;
            trackH = GlassArtworkHelper.dp(getContext(), baseH);
        } else {
            trackH = GlassArtworkHelper.dp(getContext(), 4.5f + 1.5f * mDragIntensity);
        }
        float r = trackH * 0.5f;
        float activeX = left + (right - left) * mProgress;

        canvas.drawRoundRect(left, cy - r, right, cy + r, r, r, mTrackPaint);

        if (mMode == MODE_SEEK) {
            if (activeX > left + 0.5f) {
                int baseAlpha = mDark
                        ? Math.round(188 + 67 * Math.max(mPlayIntensity, mDragIntensity))
                        : Math.round(170 + 70 * Math.max(mPlayIntensity, mDragIntensity));
                int rgb = mDark ? 0xffffff : 0x1a1a1d;
                mActivePaint.setColor((Math.min(255, baseAlpha) << 24) | rgb);
                float endX = Math.max(left + trackH, activeX);
                canvas.drawRoundRect(left, cy - r, endX, cy + r, r, r, mActivePaint);
            }
            return;
        }

        // Volume mode: active bar + tactile circular thumb
        mActivePaint.setColor(mDark ? 0xf2ffffff : 0xe81a1a1d);
        if (activeX > left + 0.5f) {
            canvas.drawRoundRect(left, cy - r, activeX, cy + r, r, r, mActivePaint);
        }
        float thumbR = GlassArtworkHelper.dp(getContext(), 6.0f + 1.4f * mDragIntensity);
        canvas.drawCircle(activeX, cy, thumbR, mThumbPaint);
        mThumbRingPaint.setStrokeWidth(GlassArtworkHelper.dp(getContext(), 1.0f));
        canvas.drawCircle(activeX, cy, thumbR, mThumbRingPaint);
    }

    private static float clamp01(float v) {
        if (Float.isNaN(v)) return 0f;
        return Math.max(0f, Math.min(1f, v));
    }
}
