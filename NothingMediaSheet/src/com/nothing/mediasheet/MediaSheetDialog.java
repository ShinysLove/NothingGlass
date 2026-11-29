package com.nothing.mediasheet;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ArgbEvaluator;
import android.animation.ValueAnimator;
import android.app.Dialog;
import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.LinearInterpolator;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Locale;

/**
 * Floating ColorOS 17-inspired media player sheet styled with Nothing Glass:
 * - Animated AGSL 3-color artwork mesh glass background
 * - Container-morph transition directly out of / back into the QS or notification widget
 * - Strong backdrop blur (58dp) + deep dim (0.56) behind the sheet & Play button
 * - Immediate dismissal when the screen locks / turns off
 */
final class MediaSheetDialog extends Dialog {
    private static final float WINDOW_BLUR_BEHIND_DP = 40f;
    private static final float MAX_DIM_AMOUNT = 0.60f;
    private static final long ENTER_DURATION_MS = 350L;
    private static final long EXIT_DURATION_MS = 215L;
    private static final long TRACK_CHANGE_DURATION_MS = 250L;
    private static final long MESH_FRAME_INTERVAL_MS = 28L;
    private static final long BLUR_STEP_INTERVAL_MS = 45L;
    private static final String VOLUME_CHANGED_ACTION = "android.media.VOLUME_CHANGED_ACTION";

    private final MediaSessionSnapshot mSnap;
    private final AudioManager mAudioManager;
    private final KeyguardManager mKeyguardManager;
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private final boolean mDark;
    private final boolean mBlurEnabled;

    private FrameLayout mBackdropRoot;
    private View mDimScrimView;
    private SwipeDismissFrameLayout mCardContainer;
    private LinearLayout mContentColumn;
    private GlassArtworkHelper.LivingGlassDrawable mCardGlassBg;
    private ArtworkFadeView mArtworkView;
    private ImageView mFallbackArtIcon;
    private View mBadgeContainer;
    private ImageView mBadgeBlurView;
    private ImageView mAppBadgeView;
    private LinearLayout mMetaCol;
    private LinearLayout mControlsCol;
    private TextView mTitleView;
    private TextView mSubtitleView;
    private GlowSeekBarView mSeekBar;
    private TextView mElapsedView;
    private TextView mDurationView;
    private ImageView mCustom0Btn;
    private ImageView mPrevBtn;
    private FrameLayout mPlayPauseCircle;
    private GradientDrawable mPlayPauseBg;
    private ImageView mPlayPauseIcon;
    private ImageView mNextBtn;
    private ImageView mCustom1Btn;
    private GlowSeekBarView mVolumeBar;
    private LinearLayout mOutputPill;
    private ImageView mOutputIconView;
    private TextView mOutputTextView;

    private ValueAnimator mWindowAnim;
    private ValueAnimator mPaletteAnim;
    private ValueAnimator mMeshFlowAnim;
    private boolean mClosing;
    private boolean mDragDismissing;
    private boolean mEnterPending;
    private int mTouchSlop;
    private int mMaxBlurBehindPx;
    private int mLastAppliedBlurPx = -1;
    private long mLastBlurStepMs;
    private long mLastMeshFrameMs;
    private int mHeroArtHeightPx;
    private int mCardWidthPx;
    private int mBadgeLeftPx;
    private int mBadgeTopPx;
    private int mBadgeSizePx;
    private boolean mMorphLayersActive;
    private String mLastElapsedText = "";
    private String mLastDurationText = "";
    private int[] mCurrentPalette;
    private long mLiveDurationMs;
    private long mLivePositionMs;
    private boolean mLivePlaying;
    private boolean mLastRenderedPlaying;
    private boolean mHasRenderedPlaying;
    private boolean mTickerRunning;
    private Bitmap mCurrentArtBitmap;
    private String mLastTrackKey;
    private boolean mInitialBound;

    private boolean mMorphActive;
    private final RectF mMorphLocalRect = new RectF();
    private float mMorphCornerPx;
    private float mMorphStrokePx;

    private final Runnable mTickRunnable = new Runnable() {
        @Override
        public void run() {
            if (!isShowing() || mClosing) {
                mTickerRunning = false;
                return;
            }
            updateProgressFromController();
            if (mLivePlaying) {
                mHandler.postDelayed(this, 250L);
            } else {
                mTickerRunning = false;
            }
        }
    };

    private final MediaController.Callback mMediaCallback = new MediaController.Callback() {
        @Override
        public void onPlaybackStateChanged(PlaybackState state) {
            if (!isShowing() || mClosing) return;
            syncFromController();
        }

        @Override
        public void onMetadataChanged(MediaMetadata metadata) {
            if (!isShowing() || mClosing) return;
            syncFromController();
        }

        @Override
        public void onSessionDestroyed() {
            if (isShowing() && !mClosing) {
                dismissWithAnimation(EXIT_DURATION_MS, null);
            }
        }
    };

    private final BroadcastReceiver mVolumeReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || mVolumeBar == null || mVolumeBar.isDragging()) return;
            syncVolumeSlider();
        }
    };

    private final BroadcastReceiver mScreenOffReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (isShowing()) {
                dismissImmediate();
            }
        }
    };

    private KeyguardManager.KeyguardLockedStateListener mKeyguardListener;

    MediaSheetDialog(Context context, MediaSessionSnapshot snap) {
        super(context, android.R.style.Theme_DeviceDefault_Dialog_NoActionBar);
        mSnap = snap;
        mAudioManager = context.getSystemService(AudioManager.class);
        mKeyguardManager = context.getSystemService(KeyguardManager.class);
        mDark = GlassArtworkHelper.isDark(context);
        mBlurEnabled = GlassArtworkHelper.isSystemBlurEnabled(context);
        mTouchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);

        Context ctx = getContext();
        DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
        int cardWidth = Math.min(GlassArtworkHelper.dpInt(ctx, 368f),
                dm.widthPixels - GlassArtworkHelper.dpInt(ctx, 28f));
        mCardWidthPx = cardWidth;

        mBackdropRoot = new FrameLayout(ctx);
        mBackdropRoot.setBackgroundColor(Color.TRANSPARENT);
        mBackdropRoot.setOnClickListener(v -> {
            if (!mClosing) {
                dismissWithAnimation(EXIT_DURATION_MS, null);
            }
        });

        mDimScrimView = new View(ctx);
        mDimScrimView.setBackgroundColor(Color.BLACK);
        mDimScrimView.setAlpha(0f);
        mBackdropRoot.addView(mDimScrimView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        mCardContainer = buildCardView(ctx, cardWidth);
        FrameLayout.LayoutParams cardLp = new FrameLayout.LayoutParams(
                cardWidth, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        mBackdropRoot.addView(mCardContainer, cardLp);

        setContentView(mBackdropRoot);
        configureWindow();
        setCanceledOnTouchOutside(true);
        setCancelable(true);

        bindInitialState();
        mInitialBound = true;
        syncFromController();
        syncVolumeSlider();
    }

    private void configureWindow() {
        Window window = getWindow();
        if (window == null) return;
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.setType(2017); // WindowManager.LayoutParams.TYPE_STATUS_BAR_SUB_PANEL
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false);
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_BLUR_BEHIND);
        WindowManager.LayoutParams lp = window.getAttributes();
        lp.width = WindowManager.LayoutParams.MATCH_PARENT;
        lp.height = WindowManager.LayoutParams.MATCH_PARENT;
        lp.gravity = Gravity.CENTER;
        lp.dimAmount = 0f;
        lp.setBlurBehindRadius(0);
        lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        try {
            Field pf = WindowManager.LayoutParams.class.getField("privateFlags");
            pf.setInt(lp, pf.getInt(lp) | 0x10); // SYSTEM_FLAG_SHOW_FOR_ALL_USERS
        } catch (Throwable ignored) {}
        window.setAttributes(lp);
        mLastAppliedBlurPx = 0;
        mLastBlurStepMs = 0L;
        mMaxBlurBehindPx = mBlurEnabled ? GlassArtworkHelper.dpInt(getContext(), WINDOW_BLUR_BEHIND_DP) : 0;
    }

    private SwipeDismissFrameLayout buildCardView(Context ctx, int cardWidth) {
        float cornerPx = GlassArtworkHelper.dp(ctx, GlassArtworkHelper.CARD_CORNER_DP);
        float strokePx = Math.max(1f, GlassArtworkHelper.dp(ctx, GlassArtworkHelper.STROKE_DP));

        SwipeDismissFrameLayout card = new SwipeDismissFrameLayout(ctx);
        card.setClickable(true); // prevent backdrop tap-outside from firing when tapping card background
        card.setClipToOutline(true);
        card.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                if (mMorphActive && mMorphLocalRect.width() > 1f && mMorphLocalRect.height() > 1f) {
                    outline.setRoundRect(
                            Math.round(mMorphLocalRect.left),
                            Math.round(mMorphLocalRect.top),
                            Math.round(mMorphLocalRect.right),
                            Math.round(mMorphLocalRect.bottom),
                            mMorphCornerPx);
                } else {
                    outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), cornerPx);
                }
            }
        });
        card.setElevation(0f);

        mCurrentPalette = GlassArtworkHelper.extractArtworkPalette(mSnap.artworkBitmap, mDark, mBlurEnabled);
        int borderColor = mDark ? GlassArtworkHelper.DARK_BORDER : GlassArtworkHelper.LIGHT_BORDER;
        mCardGlassBg = new GlassArtworkHelper.LivingGlassDrawable(mCurrentPalette, borderColor, cornerPx, strokePx);
        card.setBackground(mCardGlassBg);

        mContentColumn = new LinearLayout(ctx);
        mContentColumn.setOrientation(LinearLayout.VERTICAL);
        card.addView(mContentColumn, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 1. Hero Artwork (tall flagship proportion, bottom dissolves seamlessly into animated card glass)
        int artHeight = Math.round(cardWidth * 0.86f);
        mHeroArtHeightPx = artHeight;
        FrameLayout heroFrame = new FrameLayout(ctx);
        mContentColumn.addView(heroFrame, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, artHeight));

        mArtworkView = new ArtworkFadeView(ctx);
        heroFrame.addView(mArtworkView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        mFallbackArtIcon = new ImageView(ctx);
        mFallbackArtIcon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        FrameLayout.LayoutParams fallbackLp = new FrameLayout.LayoutParams(
                GlassArtworkHelper.dpInt(ctx, 84f), GlassArtworkHelper.dpInt(ctx, 84f), Gravity.CENTER);
        fallbackLp.bottomMargin = GlassArtworkHelper.dpInt(ctx, 20f);
        heroFrame.addView(mFallbackArtIcon, fallbackLp);

        // App badge (top-right inside artwork) with frosted Gaussian blur of underlying cover
        int badgeSize = GlassArtworkHelper.dpInt(ctx, 34f);
        int badgeMargin = GlassArtworkHelper.dpInt(ctx, 16f);
        boolean isRtl = ctx.getResources().getConfiguration().getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
        mBadgeSizePx = badgeSize;
        mBadgeTopPx = badgeMargin;
        mBadgeLeftPx = isRtl ? badgeMargin : (cardWidth - badgeMargin - badgeSize);

        FrameLayout badgeContainer = new FrameLayout(ctx);
        mBadgeContainer = badgeContainer;
        badgeContainer.setClipToOutline(true);
        badgeContainer.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, Outline outline) {
                outline.setOval(0, 0, v.getWidth(), v.getHeight());
            }
        });

        mBadgeBlurView = new ImageView(ctx);
        mBadgeBlurView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        badgeContainer.addView(mBadgeBlurView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        View badgeTintOverlay = new View(ctx);
        GradientDrawable badgeTintBg = new GradientDrawable();
        badgeTintBg.setShape(GradientDrawable.OVAL);
        badgeTintBg.setColor(mDark ? 0x46141418 : 0x58ffffff);
        badgeTintOverlay.setBackground(badgeTintBg);
        badgeContainer.addView(badgeTintOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        mAppBadgeView = new ImageView(ctx);
        mAppBadgeView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        mAppBadgeView.setClipToOutline(true);
        mAppBadgeView.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, Outline outline) {
                outline.setOval(0, 0, v.getWidth(), v.getHeight());
            }
        });
        int badgeIconInset = GlassArtworkHelper.dpInt(ctx, 5f);
        FrameLayout.LayoutParams badgeIconLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        badgeIconLp.setMargins(badgeIconInset, badgeIconInset, badgeIconInset, badgeIconInset);
        badgeContainer.addView(mAppBadgeView, badgeIconLp);

        GradientDrawable badgeRim = new GradientDrawable();
        badgeRim.setShape(GradientDrawable.OVAL);
        badgeRim.setColor(Color.TRANSPARENT);
        badgeRim.setStroke(Math.round(strokePx), mDark ? 0x64ffffff : 0xb2ffffff);
        badgeContainer.setForeground(badgeRim);

        FrameLayout.LayoutParams badgeLp = new FrameLayout.LayoutParams(badgeSize, badgeSize, Gravity.TOP | Gravity.END);
        badgeLp.topMargin = badgeMargin;
        badgeLp.setMarginEnd(badgeMargin);
        heroFrame.addView(badgeContainer, badgeLp);

        // Title + Artist overlapping the dissolved bottom edge of artwork
        mMetaCol = new LinearLayout(ctx);
        mMetaCol.setOrientation(LinearLayout.VERTICAL);
        mMetaCol.setPadding(GlassArtworkHelper.dpInt(ctx, 24f), 0,
                GlassArtworkHelper.dpInt(ctx, 24f), GlassArtworkHelper.dpInt(ctx, 12f));
        FrameLayout.LayoutParams metaLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        heroFrame.addView(mMetaCol, metaLp);

        int primaryText = mDark ? 0xffffffff : 0xff161618;
        int secondaryText = mDark ? 0xb8ffffff : 0xa6161618;

        mTitleView = new TextView(ctx);
        mTitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 23f);
        mTitleView.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        mTitleView.setTextColor(primaryText);
        mTitleView.setSingleLine(true);
        mTitleView.setEllipsize(TextUtils.TruncateAt.MARQUEE);
        mTitleView.setMarqueeRepeatLimit(-1);
        mTitleView.setHorizontalFadingEdgeEnabled(true);
        mTitleView.setFadingEdgeLength(GlassArtworkHelper.dpInt(ctx, 22f));
        mTitleView.setSelected(true);
        if (mDark) {
            mTitleView.setShadowLayer(GlassArtworkHelper.dp(ctx, 5f), 0f,
                    GlassArtworkHelper.dp(ctx, 1f), 0x55000000);
        }
        mMetaCol.addView(mTitleView);

        mSubtitleView = new TextView(ctx);
        mSubtitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        mSubtitleView.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        mSubtitleView.setTextColor(secondaryText);
        mSubtitleView.setSingleLine(true);
        mSubtitleView.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = GlassArtworkHelper.dpInt(ctx, 3f);
        mMetaCol.addView(mSubtitleView, subLp);

        heroFrame.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK);
            dismissWithAnimation(95L, mSnap::openTargetApp);
        });

        // 2. Controls body
        LinearLayout controlsCol = new LinearLayout(ctx);
        mControlsCol = controlsCol;
        controlsCol.setOrientation(LinearLayout.VERTICAL);
        controlsCol.setPadding(
                GlassArtworkHelper.dpInt(ctx, 22f),
                GlassArtworkHelper.dpInt(ctx, 8f),
                GlassArtworkHelper.dpInt(ctx, 22f),
                GlassArtworkHelper.dpInt(ctx, 24f));
        mContentColumn.addView(controlsCol, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Seekbar + timestamps
        mSeekBar = new GlowSeekBarView(ctx, GlowSeekBarView.MODE_SEEK);
        mSeekBar.setListener(new GlowSeekBarView.Listener() {
            @Override
            public void onProgressChanged(float progress, boolean fromUser) {
                if (fromUser && mLiveDurationMs > 0) {
                    long targetMs = Math.round(mLiveDurationMs * progress);
                    String el = formatTime(targetMs);
                    mLastElapsedText = el;
                    mElapsedView.setText(el);
                }
            }

            @Override
            public void onStartTracking(float progress) {}

            @Override
            public void onStopTracking(float progress) {
                if (mLiveDurationMs > 0) {
                    long targetMs = Math.round(mLiveDurationMs * progress);
                    mLivePositionMs = targetMs;
                    mSnap.seekTo(targetMs);
                }
            }
        });
        controlsCol.addView(mSeekBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, GlassArtworkHelper.dpInt(ctx, 32f)));

        LinearLayout timeRow = new LinearLayout(ctx);
        timeRow.setOrientation(LinearLayout.HORIZONTAL);
        timeRow.setPadding(GlassArtworkHelper.dpInt(ctx, 4f), 0, GlassArtworkHelper.dpInt(ctx, 4f), 0);
        mElapsedView = makeTimeTextView(ctx, secondaryText);
        mDurationView = makeTimeTextView(ctx, secondaryText);
        mDurationView.setGravity(Gravity.END);
        timeRow.addView(mElapsedView, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        timeRow.addView(mDurationView, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        controlsCol.addView(timeRow);

        // 3. 5-slot transport controls row
        LinearLayout transportRow = new LinearLayout(ctx);
        transportRow.setOrientation(LinearLayout.HORIZONTAL);
        transportRow.setGravity(Gravity.CENTER_VERTICAL | Gravity.CENTER_HORIZONTAL);
        LinearLayout.LayoutParams transLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        transLp.topMargin = GlassArtworkHelper.dpInt(ctx, 18f);
        controlsCol.addView(transportRow, transLp);

        int outerBtnSize = GlassArtworkHelper.dpInt(ctx, 44f);
        int innerBtnSize = GlassArtworkHelper.dpInt(ctx, 52f);
        int playBtnSize = GlassArtworkHelper.dpInt(ctx, 68f);

        mCustom0Btn = makeActionIconButton(ctx, GlassArtworkHelper.dpInt(ctx, 10f));
        mPrevBtn = makeActionIconButton(ctx, GlassArtworkHelper.dpInt(ctx, 12f));
        GlassArtworkHelper.applyMonochromeIcon(mPrevBtn, GlassArtworkHelper.makePrevIcon(primaryText), primaryText);

        mPlayPauseCircle = new FrameLayout(ctx);
        mPlayPauseBg = new GradientDrawable();
        mPlayPauseBg.setShape(GradientDrawable.OVAL);
        mPlayPauseBg.setColor(mDark ? 0x300a0a0d : 0x20000000);
        mPlayPauseBg.setStroke(Math.round(strokePx), mDark ? 0x56ffffff : 0x38000000);
        mPlayPauseCircle.setBackground(mPlayPauseBg);
        mPlayPauseIcon = new ImageView(ctx);
        mPlayPauseIcon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        int playIconSize = GlassArtworkHelper.dpInt(ctx, 32f);
        mPlayPauseCircle.addView(mPlayPauseIcon, new FrameLayout.LayoutParams(
                playIconSize, playIconSize, Gravity.CENTER));
        installPressScale(mPlayPauseCircle);

        mNextBtn = makeActionIconButton(ctx, GlassArtworkHelper.dpInt(ctx, 12f));
        GlassArtworkHelper.applyMonochromeIcon(mNextBtn, GlassArtworkHelper.makeNextIcon(primaryText), primaryText);
        mCustom1Btn = makeActionIconButton(ctx, GlassArtworkHelper.dpInt(ctx, 10f));

        int gapSide = GlassArtworkHelper.dpInt(ctx, 12f);
        int gapCenter = GlassArtworkHelper.dpInt(ctx, 16f);

        transportRow.addView(mCustom0Btn, makeWeightOrFixedLp(outerBtnSize, 0, gapSide));
        transportRow.addView(mPrevBtn, makeWeightOrFixedLp(innerBtnSize, 0, gapCenter));
        transportRow.addView(mPlayPauseCircle, new LinearLayout.LayoutParams(playBtnSize, playBtnSize));
        transportRow.addView(mNextBtn, makeWeightOrFixedLp(innerBtnSize, gapCenter, 0));
        transportRow.addView(mCustom1Btn, makeWeightOrFixedLp(outerBtnSize, gapSide, 0));

        // 4. Volume row
        LinearLayout volumeRow = new LinearLayout(ctx);
        volumeRow.setOrientation(LinearLayout.HORIZONTAL);
        volumeRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams volRowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        volRowLp.topMargin = GlassArtworkHelper.dpInt(ctx, 18f);
        controlsCol.addView(volumeRow, volRowLp);

        int spkSize = GlassArtworkHelper.dpInt(ctx, 22f);
        ImageView volLow = new ImageView(ctx);
        GlassArtworkHelper.applyMonochromeIcon(volLow, GlassArtworkHelper.makeSpeakerLowIcon(secondaryText), secondaryText);
        volLow.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            adjustVolumeStep(-1);
        });
        volumeRow.addView(volLow, new LinearLayout.LayoutParams(spkSize, spkSize));

        mVolumeBar = new GlowSeekBarView(ctx, GlowSeekBarView.MODE_VOLUME);
        mVolumeBar.setListener(new GlowSeekBarView.Listener() {
            private int mLastSetVol = -1;

            @Override
            public void onProgressChanged(float progress, boolean fromUser) {
                if (!fromUser || mAudioManager == null) return;
                int min = Build.VERSION.SDK_INT >= 28
                        ? mAudioManager.getStreamMinVolume(AudioManager.STREAM_MUSIC) : 0;
                int max = mAudioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                int target = min + Math.round((max - min) * progress);
                if (target != mLastSetVol) {
                    if (mLastSetVol != -1) {
                        mVolumeBar.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    }
                    mLastSetVol = target;
                    try {
                        mAudioManager.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0);
                    } catch (Throwable ignored) {}
                }
            }

            @Override
            public void onStartTracking(float progress) {
                mLastSetVol = -1;
            }

            @Override
            public void onStopTracking(float progress) {}
        });
        LinearLayout.LayoutParams volBarLp = new LinearLayout.LayoutParams(
                0, GlassArtworkHelper.dpInt(ctx, 30f), 1f);
        volBarLp.setMarginStart(GlassArtworkHelper.dpInt(ctx, 12f));
        volBarLp.setMarginEnd(GlassArtworkHelper.dpInt(ctx, 12f));
        volumeRow.addView(mVolumeBar, volBarLp);

        ImageView volHigh = new ImageView(ctx);
        GlassArtworkHelper.applyMonochromeIcon(volHigh, GlassArtworkHelper.makeSpeakerHighIcon(secondaryText), secondaryText);
        volHigh.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            adjustVolumeStep(1);
        });
        volumeRow.addView(volHigh, new LinearLayout.LayoutParams(spkSize, spkSize));

        // 5. Media Output pill button
        mOutputPill = new LinearLayout(ctx);
        mOutputPill.setOrientation(LinearLayout.HORIZONTAL);
        mOutputPill.setGravity(Gravity.CENTER);
        int pillHeight = GlassArtworkHelper.dpInt(ctx, 44f);
        GradientDrawable pillBg = new GradientDrawable();
        pillBg.setShape(GradientDrawable.RECTANGLE);
        pillBg.setCornerRadius(pillHeight * 0.5f);
        pillBg.setColor(mDark ? GlassArtworkHelper.DARK_PILL_FILL : GlassArtworkHelper.LIGHT_PILL_FILL);
        pillBg.setStroke(Math.round(strokePx), mDark ? GlassArtworkHelper.DARK_PILL_BORDER : GlassArtworkHelper.LIGHT_PILL_BORDER);
        mOutputPill.setBackground(pillBg);
        mOutputPill.setPadding(
                GlassArtworkHelper.dpInt(ctx, 20f), 0,
                GlassArtworkHelper.dpInt(ctx, 20f), 0);
        installPressScale(mOutputPill);

        mOutputIconView = new ImageView(ctx);
        mOutputIconView.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        int outIconSize = GlassArtworkHelper.dpInt(ctx, 20f);
        LinearLayout.LayoutParams outIconLp = new LinearLayout.LayoutParams(outIconSize, outIconSize);
        outIconLp.setMarginEnd(GlassArtworkHelper.dpInt(ctx, 9f));
        mOutputPill.addView(mOutputIconView, outIconLp);

        mOutputTextView = new TextView(ctx);
        mOutputTextView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        mOutputTextView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        mOutputTextView.setTextColor(primaryText);
        mOutputTextView.setSingleLine(true);
        mOutputTextView.setEllipsize(TextUtils.TruncateAt.END);
        mOutputPill.addView(mOutputTextView);

        LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, pillHeight);
        pillLp.gravity = Gravity.CENTER_HORIZONTAL;
        pillLp.topMargin = GlassArtworkHelper.dpInt(ctx, 20f);
        controlsCol.addView(mOutputPill, pillLp);

        mOutputPill.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK);
            dismissWithAnimation(85L, mSnap::openMediaOutput);
        });
        return card;
    }

    private void bindInitialState() {
        updateTitleAndSubtitle(mSnap.title, mSnap.subtitle, false);
        updateArtwork(mSnap.artworkBitmap, mSnap.artworkDrawable, false);

        if (mSnap.appIconDrawable != null) {
            mAppBadgeView.setImageDrawable(mSnap.appIconDrawable);
            ((View) mAppBadgeView.getParent()).setVisibility(View.VISIBLE);
        } else {
            ((View) mAppBadgeView.getParent()).setVisibility(View.GONE);
        }

        mLivePlaying = mSnap.isPlaying;
        mLivePositionMs = mSnap.positionMs;
        mLiveDurationMs = mSnap.durationMs;
        applyPlayingState(mLivePlaying, false);
        updateProgressUi();
        bindTransportActions();

        int primaryText = mDark ? 0xffffffff : 0xff161618;
        Drawable outDrawable = mSnap.outputDeviceIcon != null
                ? mSnap.outputDeviceIcon
                : GlassArtworkHelper.makeOutputIcon(primaryText);
        GlassArtworkHelper.applyMonochromeIcon(mOutputIconView, outDrawable, primaryText);

        boolean ru = "ru".equalsIgnoreCase(Locale.getDefault().getLanguage());
        String label = (mSnap.outputDeviceName != null && !mSnap.outputDeviceName.trim().isEmpty())
                ? mSnap.outputDeviceName
                : (ru ? "Вывод медиа" : "Media output");
        mOutputTextView.setText(label);
    }

    private void syncFromController() {
        MediaController controller = mSnap.controller;
        if (controller == null) return;

        MediaMetadata meta = controller.getMetadata();
        if (meta != null) {
            String title = meta.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE);
            if (title == null || title.isEmpty()) {
                title = meta.getString(MediaMetadata.METADATA_KEY_TITLE);
            }
            String subtitle = meta.getString(MediaMetadata.METADATA_KEY_ARTIST);
            if (subtitle == null || subtitle.isEmpty()) {
                subtitle = meta.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE);
            }
            if ((title != null && !title.isEmpty()) || (subtitle != null && !subtitle.isEmpty())) {
                updateTitleAndSubtitle(
                        title != null ? title : mSnap.title,
                        subtitle != null ? subtitle : mSnap.subtitle,
                        mInitialBound);
            }
            long dur = meta.getLong(MediaMetadata.METADATA_KEY_DURATION);
            if (dur > 0) mLiveDurationMs = dur;

            Bitmap art = meta.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
            if (art == null) art = meta.getBitmap(MediaMetadata.METADATA_KEY_ART);
            if (art == null) art = meta.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON);
            if (art != null && !art.isRecycled()) {
                updateArtwork(art, null, mInitialBound);
            }
        }

        PlaybackState pb = controller.getPlaybackState();
        if (pb != null) {
            int st = pb.getState();
            mLivePlaying = (st == PlaybackState.STATE_PLAYING || st == PlaybackState.STATE_BUFFERING);
            applyPlayingState(mLivePlaying, mInitialBound);
            updateProgressFromController();
            updateCustomActionsFromPlaybackState(pb);
            long actions = pb.getActions();
            boolean hasPrev = mSnap.prev != null || (actions & PlaybackState.ACTION_SKIP_TO_PREVIOUS) != 0;
            boolean hasNext = mSnap.next != null || (actions & PlaybackState.ACTION_SKIP_TO_NEXT) != 0;
            mPrevBtn.setAlpha(hasPrev ? 1f : 0.35f);
            mNextBtn.setAlpha(hasNext ? 1f : 0.35f);
        }
        ensureTickerState();
    }

    private void applyPlayingState(boolean playing, boolean animate) {
        if (!mHasRenderedPlaying || mLastRenderedPlaying != playing) {
            mHasRenderedPlaying = true;
            mLastRenderedPlaying = playing;
            updatePlayPauseVisual(playing, animate);
            if (mArtworkView != null) {
                mArtworkView.setPlaying(playing, animate);
            }
            if (mSeekBar != null) {
                mSeekBar.setPlaying(playing);
            }
        }
    }

    private void updateProgressFromController() {
        MediaController controller = mSnap.controller;
        if (controller != null) {
            PlaybackState pb = controller.getPlaybackState();
            if (pb != null) {
                long pos = pb.getPosition();
                if (pb.getState() == PlaybackState.STATE_PLAYING && pb.getLastPositionUpdateTime() > 0) {
                    long delta = SystemClock.elapsedRealtime() - pb.getLastPositionUpdateTime();
                    if (delta > 0) {
                        pos += Math.round(delta * pb.getPlaybackSpeed());
                    }
                }
                if (mLiveDurationMs > 0) {
                    pos = Math.max(0L, Math.min(mLiveDurationMs, pos));
                } else {
                    pos = Math.max(0L, pos);
                }
                mLivePositionMs = pos;
            }
        }
        updateProgressUi();
    }

    private void updateProgressUi() {
        if (mLiveDurationMs > 0) {
            mSeekBar.setSeekEnabled(true);
            mSeekBar.setProgress((float) mLivePositionMs / (float) mLiveDurationMs);
            if (!mSeekBar.isDragging()) {
                String el = formatTime(mLivePositionMs);
                if (!el.equals(mLastElapsedText)) {
                    mLastElapsedText = el;
                    mElapsedView.setText(el);
                }
            }
            String dur = formatTime(mLiveDurationMs);
            if (!dur.equals(mLastDurationText)) {
                mLastDurationText = dur;
                mDurationView.setText(dur);
            }
        } else {
            mSeekBar.setSeekEnabled(false);
            mSeekBar.setProgress(0f);
            if (!"--:--".equals(mLastElapsedText)) {
                mLastElapsedText = "--:--";
                mElapsedView.setText("--:--");
            }
            if (!"--:--".equals(mLastDurationText)) {
                mLastDurationText = "--:--";
                mDurationView.setText("--:--");
            }
        }
    }

    private void updateTitleAndSubtitle(String title, String subtitle, boolean animate) {
        String safeTitle = (title != null && !title.isEmpty())
                ? title
                : (mSnap.appName != null ? mSnap.appName : "");
        String safeSub = subtitle != null ? subtitle : "";
        String key = safeTitle + "\u0000" + safeSub;
        if (key.equals(mLastTrackKey)) return;
        boolean changed = mLastTrackKey != null;
        mLastTrackKey = key;

        if (!animate || !changed || mMetaCol == null || !ValueAnimator.areAnimatorsEnabled()) {
            applyMetaTexts(safeTitle, safeSub);
            return;
        }

        mMetaCol.animate().cancel();
        mMetaCol.animate()
                .alpha(0f)
                .setDuration(85L)
                .setInterpolator(new DecelerateInterpolator(1.2f))
                .withEndAction(() -> {
                    if (mClosing) return;
                    applyMetaTexts(safeTitle, safeSub);
                    mMetaCol.setTranslationY(GlassArtworkHelper.dp(getContext(), 4f));
                    mMetaCol.animate()
                            .alpha(1f)
                            .translationY(0f)
                            .setDuration(150L)
                            .setInterpolator(new PathInterpolator(0.22f, 1f, 0.36f, 1f))
                            .start();
                })
                .start();
    }

    private void applyMetaTexts(String safeTitle, String safeSub) {
        mTitleView.setText(safeTitle);
        mTitleView.setSelected(true);
        if (!safeSub.isEmpty()) {
            mSubtitleView.setText(safeSub);
            mSubtitleView.setVisibility(View.VISIBLE);
        } else {
            mSubtitleView.setVisibility(View.GONE);
        }
    }

    private void updateArtwork(Bitmap bmp, Drawable fallbackDrawable, boolean animate) {
        Bitmap resolved = bmp;
        if ((resolved == null || resolved.isRecycled()) && fallbackDrawable != null) {
            resolved = GlassArtworkHelper.drawableToBitmap(fallbackDrawable, 600);
        }
        resolved = GlassArtworkHelper.downscaleBitmapIfNeeded(resolved, 640);

        if (resolved != null && mCurrentArtBitmap != null && !mCurrentArtBitmap.isRecycled()
                && !resolved.isRecycled()) {
            if (resolved == mCurrentArtBitmap) return;
            try {
                if (resolved.getWidth() == mCurrentArtBitmap.getWidth()
                        && resolved.getHeight() == mCurrentArtBitmap.getHeight()
                        && resolved.sameAs(mCurrentArtBitmap)) {
                    return;
                }
            } catch (Throwable ignored) {}
        }

        boolean hadPrevious = mCurrentArtBitmap != null || mFallbackArtIcon.getVisibility() == View.VISIBLE;
        mCurrentArtBitmap = resolved;

        int[] targetPalette;
        if (resolved != null && !resolved.isRecycled()) {
            mArtworkView.setBitmap(resolved, animate && hadPrevious);
            mArtworkView.setVisibility(View.VISIBLE);
            mFallbackArtIcon.setVisibility(View.GONE);
            targetPalette = GlassArtworkHelper.extractArtworkPalette(resolved, mDark, mBlurEnabled);
            if (mBadgeBlurView != null) {
                Bitmap badgeBlur = GlassArtworkHelper.buildBadgeBlurBitmap(
                        resolved, mCardWidthPx, mHeroArtHeightPx,
                        mBadgeLeftPx, mBadgeTopPx, mBadgeSizePx);
                mBadgeBlurView.setImageBitmap(badgeBlur);
                mBadgeBlurView.setVisibility(badgeBlur != null ? View.VISIBLE : View.GONE);
                if (badgeBlur != null && animate && hadPrevious && ValueAnimator.areAnimatorsEnabled()) {
                    mBadgeBlurView.animate().cancel();
                    mBadgeBlurView.setAlpha(0.45f);
                    mBadgeBlurView.animate().alpha(1f).setDuration(185L).start();
                } else if (badgeBlur != null) {
                    mBadgeBlurView.setAlpha(1f);
                }
            }
        } else {
            mArtworkView.setBitmap(null, false);
            mArtworkView.setVisibility(View.GONE);
            mFallbackArtIcon.setImageDrawable(GlassArtworkHelper.makeMusicNoteIcon(mDark ? 0x66ffffff : 0x55000000));
            mFallbackArtIcon.setVisibility(View.VISIBLE);
            if (mBadgeBlurView != null) {
                mBadgeBlurView.setImageBitmap(null);
                mBadgeBlurView.setVisibility(View.GONE);
            }
            targetPalette = GlassArtworkHelper.extractArtworkPalette(null, mDark, mBlurEnabled);
        }

        if (animate && hadPrevious && ValueAnimator.areAnimatorsEnabled()) {
            animateGlassPalette(mCurrentPalette, targetPalette);
        } else {
            applyGlassPalette(targetPalette);
        }
    }

    private void animateGlassPalette(int[] fromPalette, int[] toPalette) {
        if (mPaletteAnim != null) {
            mPaletteAnim.cancel();
            mPaletteAnim = null;
        }
        int[] start = fromPalette.clone();
        int[] end = toPalette.clone();
        ArgbEvaluator eval = new ArgbEvaluator();
        ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(TRACK_CHANGE_DURATION_MS);
        anim.setInterpolator(new PathInterpolator(0.25f, 0.1f, 0.25f, 1f));
        anim.addUpdateListener(va -> {
            float f = (Float) va.getAnimatedValue();
            int[] mixed = new int[4];
            for (int i = 0; i < 4; i++) {
                mixed[i] = (Integer) eval.evaluate(f, start[i], end[i]);
            }
            applyGlassPalette(mixed);
        });
        anim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (mPaletteAnim == anim) mPaletteAnim = null;
            }
        });
        mPaletteAnim = anim;
        anim.start();
    }

    private void applyGlassPalette(int[] palette) {
        mCurrentPalette = palette.clone();
        int borderColor = mDark ? GlassArtworkHelper.DARK_BORDER : GlassArtworkHelper.LIGHT_BORDER;
        if (mCardGlassBg != null) {
            mCardGlassBg.setPalette(mCurrentPalette, borderColor);
        }
    }

    private void updatePlayPauseVisual(boolean playing, boolean animate) {
        int primaryText = mDark ? 0xffffffff : 0xff161618;
        Drawable d = playing
                ? GlassArtworkHelper.makePauseIcon(primaryText)
                : GlassArtworkHelper.makePlayIcon(primaryText);
        if (mPlayPauseBg != null) {
            int bgColor = mDark
                    ? (playing ? 0x3cffffff : 0x520a0a0d)
                    : (playing ? 0x28000000 : 0x1a000000);
            mPlayPauseBg.setColor(bgColor);
        }
        if (!animate || !ValueAnimator.areAnimatorsEnabled()) {
            GlassArtworkHelper.applyMonochromeIcon(mPlayPauseIcon, d, primaryText);
            return;
        }
        mPlayPauseIcon.animate().cancel();
        mPlayPauseIcon.animate()
                .scaleX(0.68f)
                .scaleY(0.68f)
                .alpha(0f)
                .setDuration(70L)
                .withEndAction(() -> {
                    if (mClosing) return;
                    GlassArtworkHelper.applyMonochromeIcon(mPlayPauseIcon, d, primaryText);
                    mPlayPauseIcon.setScaleX(0.72f);
                    mPlayPauseIcon.setScaleY(0.72f);
                    mPlayPauseIcon.animate()
                            .scaleX(1f)
                            .scaleY(1f)
                            .alpha(1f)
                            .setDuration(125L)
                            .setInterpolator(new PathInterpolator(0.22f, 1f, 0.36f, 1f))
                            .start();
                })
                .start();
    }

    private void bindTransportActions() {
        mPlayPauseCircle.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.CONFIRM);
            if (mSnap.controller != null) {
                try {
                    if (mLivePlaying) mSnap.controller.getTransportControls().pause();
                    else mSnap.controller.getTransportControls().play();
                    mLivePlaying = !mLivePlaying;
                    applyPlayingState(mLivePlaying, true);
                    return;
                } catch (Throwable ignored) {}
            }
            if (mSnap.playPause != null && mSnap.playPause.action != null) {
                mSnap.playPause.action.run();
            }
        });

        mPrevBtn.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK);
            if (mSnap.prev != null && mSnap.prev.action != null) {
                mSnap.prev.action.run();
            } else if (mSnap.controller != null) {
                try { mSnap.controller.getTransportControls().skipToPrevious(); } catch (Throwable ignored) {}
            }
        });

        mNextBtn.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK);
            if (mSnap.next != null && mSnap.next.action != null) {
                mSnap.next.action.run();
            } else if (mSnap.controller != null) {
                try { mSnap.controller.getTransportControls().skipToNext(); } catch (Throwable ignored) {}
            }
        });

        bindCustomButton(mCustom0Btn, mSnap.custom0);
        bindCustomButton(mCustom1Btn, mSnap.custom1);
        syncOuterSlotVisibility();
    }

    private void updateCustomActionsFromPlaybackState(PlaybackState pb) {
        if (pb == null || mSnap.packageName == null) return;
        List<PlaybackState.CustomAction> actions = pb.getCustomActions();
        if (actions == null || actions.isEmpty()) {
            if (mSnap.custom0 == null) mCustom0Btn.setVisibility(View.GONE);
            if (mSnap.custom1 == null) mCustom1Btn.setVisibility(View.GONE);
            syncOuterSlotVisibility();
            return;
        }
        if (actions.size() >= 1) {
            bindCustomPlaybackAction(mCustom0Btn, actions.get(0));
        }
        if (actions.size() >= 2) {
            bindCustomPlaybackAction(mCustom1Btn, actions.get(1));
        }
        syncOuterSlotVisibility();
    }

    private void bindCustomPlaybackAction(ImageView btn, PlaybackState.CustomAction ca) {
        if (ca == null) {
            btn.setVisibility(View.GONE);
            return;
        }
        Drawable icon = loadPackageDrawable(mSnap.packageName, ca.getIcon());
        if (icon != null) {
            int tint = mDark ? 0xffffffff : 0xff161618;
            GlassArtworkHelper.applyMonochromeIcon(btn, icon, tint);
            btn.setContentDescription(ca.getName());
            btn.setVisibility(View.VISIBLE);
            btn.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK);
                if (mSnap.controller != null) {
                    try {
                        mSnap.controller.getTransportControls().sendCustomAction(ca, ca.getExtras());
                    } catch (Throwable ignored) {}
                }
            });
        }
    }

    private void bindCustomButton(ImageView btn, MediaSessionSnapshot.ActionSlot slot) {
        if (slot == null || slot.icon == null || slot.action == null) {
            btn.setVisibility(View.GONE);
            return;
        }
        int tint = mDark ? 0xffffffff : 0xff161618;
        GlassArtworkHelper.applyMonochromeIcon(btn, slot.icon, tint);
        btn.setContentDescription(slot.description);
        btn.setVisibility(View.VISIBLE);
        btn.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK);
            slot.action.run();
        });
    }

    private void syncOuterSlotVisibility() {
        boolean has0 = mCustom0Btn.getVisibility() == View.VISIBLE;
        boolean has1 = mCustom1Btn.getVisibility() == View.VISIBLE;
        if (!has0 && !has1) {
            mCustom0Btn.setVisibility(View.GONE);
            mCustom1Btn.setVisibility(View.GONE);
        } else {
            if (!has0) mCustom0Btn.setVisibility(View.INVISIBLE);
            if (!has1) mCustom1Btn.setVisibility(View.INVISIBLE);
        }
    }

    private Drawable loadPackageDrawable(String pkg, int resId) {
        if (pkg == null || resId == 0) return null;
        try {
            return android.graphics.drawable.Icon.createWithResource(pkg, resId).loadDrawable(getContext());
        } catch (Throwable ignored) {}
        try {
            Context pkgCtx = getContext().createPackageContext(pkg, Context.CONTEXT_IGNORE_SECURITY);
            return pkgCtx.getDrawable(resId);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private void syncVolumeSlider() {
        if (mAudioManager == null || mVolumeBar == null) return;
        try {
            int min = Build.VERSION.SDK_INT >= 28
                    ? mAudioManager.getStreamMinVolume(AudioManager.STREAM_MUSIC) : 0;
            int max = mAudioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            int cur = mAudioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
            int span = Math.max(1, max - min);
            mVolumeBar.setProgress((float) (cur - min) / (float) span);
        } catch (Throwable ignored) {}
    }

    private void adjustVolumeStep(int delta) {
        if (mAudioManager == null) return;
        try {
            int min = Build.VERSION.SDK_INT >= 28
                    ? mAudioManager.getStreamMinVolume(AudioManager.STREAM_MUSIC) : 0;
            int max = mAudioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            int cur = mAudioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
            int next = Math.max(min, Math.min(max, cur + delta));
            mAudioManager.setStreamVolume(AudioManager.STREAM_MUSIC, next, 0);
            syncVolumeSlider();
        } catch (Throwable ignored) {}
    }

    private void ensureTickerState() {
        if (mLivePlaying && !mTickerRunning && isShowing() && !mClosing) {
            mTickerRunning = true;
            mHandler.postDelayed(mTickRunnable, 250L);
        } else if (!mLivePlaying && mTickerRunning) {
            mTickerRunning = false;
            mHandler.removeCallbacks(mTickRunnable);
        }
    }

    private void startMeshFlow() {
        if (mCardGlassBg == null || !ValueAnimator.areAnimatorsEnabled() || mClosing || !isShowing()) return;
        if (mMeshFlowAnim != null && mMeshFlowAnim.isRunning()) return;
        mLastMeshFrameMs = 0L;
        ValueAnimator flow = ValueAnimator.ofFloat(0f, 1000f);
        flow.setDuration(1000_000L);
        flow.setRepeatCount(ValueAnimator.INFINITE);
        flow.setInterpolator(new LinearInterpolator());
        flow.addUpdateListener(va -> {
            if (mCardGlassBg == null || !isShowing() || mClosing) return;
            if (mMorphActive || mDragDismissing || mWindowAnim != null) return;
            if ((mSeekBar != null && mSeekBar.isDragging())
                    || (mVolumeBar != null && mVolumeBar.isDragging())) {
                return;
            }
            long now = SystemClock.uptimeMillis();
            if (now - mLastMeshFrameMs < MESH_FRAME_INTERVAL_MS) return;
            mLastMeshFrameMs = now;
            mCardGlassBg.setTime((Float) va.getAnimatedValue());
        });
        mMeshFlowAnim = flow;
        flow.start();
    }

    private void stopMeshFlow() {
        if (mMeshFlowAnim != null) {
            mMeshFlowAnim.cancel();
            mMeshFlowAnim = null;
        }
    }

    private void setMorphHardwareLayers(boolean enable) {
        if (mMorphLayersActive == enable) return;
        mMorphLayersActive = enable;
        int type = enable ? View.LAYER_TYPE_HARDWARE : View.LAYER_TYPE_NONE;
        if (mControlsCol != null) mControlsCol.setLayerType(type, null);
        if (mMetaCol != null) mMetaCol.setLayerType(type, null);
        if (mBadgeContainer != null) mBadgeContainer.setLayerType(type, null);
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (mSnap.controller != null) {
            try { mSnap.controller.registerCallback(mMediaCallback, mHandler); } catch (Throwable ignored) {}
        }
        try {
            getContext().registerReceiver(mVolumeReceiver,
                    new IntentFilter(VOLUME_CHANGED_ACTION), Context.RECEIVER_EXPORTED);
        } catch (Throwable ignored) {}
        try {
            IntentFilter lockFilter = new IntentFilter(Intent.ACTION_SCREEN_OFF);
            lockFilter.addAction(Intent.ACTION_CLOSE_SYSTEM_DIALOGS);
            getContext().registerReceiver(mScreenOffReceiver, lockFilter, Context.RECEIVER_EXPORTED);
        } catch (Throwable ignored) {}
        if (Build.VERSION.SDK_INT >= 34 && mKeyguardManager != null) {
            try {
                mKeyguardListener = locked -> {
                    if (locked && isShowing()) {
                        mHandler.post(this::dismissImmediate);
                    }
                };
                mKeyguardManager.addKeyguardLockedStateListener(
                        getContext().getMainExecutor(), mKeyguardListener);
            } catch (Throwable ignored) {}
        }

        ensureTickerState();

        mEnterPending = true;
        mCardContainer.setAlpha(0f);
        mCardContainer.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int l, int t, int r, int b,
                    int ol, int ot, int or, int ob) {
                if (!mEnterPending || (r - l) <= 0 || (b - t) <= 0) return;
                mEnterPending = false;
                v.removeOnLayoutChangeListener(this);
                animateWindow(true, ENTER_DURATION_MS, null);
            }
        });
        mCardContainer.post(() -> {
            if (mEnterPending && mCardContainer.getWidth() > 0 && mCardContainer.getHeight() > 0) {
                mEnterPending = false;
                animateWindow(true, ENTER_DURATION_MS, null);
            }
        });
    }

    @Override
    protected void onStop() {
        mTickerRunning = false;
        mHandler.removeCallbacks(mTickRunnable);
        if (mSeekBar != null) mSeekBar.stopAnimations();
        if (mArtworkView != null) mArtworkView.stopAnimations();
        if (mPaletteAnim != null) {
            mPaletteAnim.cancel();
            mPaletteAnim = null;
        }
        stopMeshFlow();
        setMorphHardwareLayers(false);
        if (mSnap.controller != null) {
            try { mSnap.controller.unregisterCallback(mMediaCallback); } catch (Throwable ignored) {}
        }
        try { getContext().unregisterReceiver(mVolumeReceiver); } catch (Throwable ignored) {}
        try { getContext().unregisterReceiver(mScreenOffReceiver); } catch (Throwable ignored) {}
        if (Build.VERSION.SDK_INT >= 34 && mKeyguardManager != null && mKeyguardListener != null) {
            try { mKeyguardManager.removeKeyguardLockedStateListener(mKeyguardListener); } catch (Throwable ignored) {}
            mKeyguardListener = null;
        }
        clearWindowBlurImmediate();
        super.onStop();
    }

    @Override
    public void dismiss() {
        if (mClosing) {
            super.dismiss();
            return;
        }
        dismissWithAnimation(EXIT_DURATION_MS, null);
    }

    @Override
    public void cancel() {
        dismissWithAnimation(EXIT_DURATION_MS, null);
    }

    void dismissImmediate() {
        mClosing = true;
        if (mWindowAnim != null) {
            mWindowAnim.cancel();
            mWindowAnim = null;
        }
        stopMeshFlow();
        setMorphHardwareLayers(false);
        clearWindowBlurImmediate();
        try {
            super.dismiss();
        } catch (Throwable ignored) {}
    }

    private void dismissWithAnimation(long durationMs, Runnable afterDismiss) {
        if (mClosing) return;
        animateWindow(false, durationMs, () -> finishDismissAfterBlurClear(afterDismiss));
    }

    private void finishDismissAfterBlurClear(Runnable afterDismiss) {
        mClosing = true;
        setMorphHardwareLayers(false);
        if (mDimScrimView != null) {
            mDimScrimView.setAlpha(0f);
        }
        if (mCardContainer != null) {
            mCardContainer.setAlpha(0f);
            mCardContainer.setVisibility(View.INVISIBLE);
        }
        clearWindowBlurImmediate();
        Runnable remove = () -> {
            try {
                super.dismiss();
            } catch (Throwable ignored) {}
            if (afterDismiss != null) {
                afterDismiss.run();
            }
        };
        if (mCardContainer != null && mCardContainer.isAttachedToWindow()) {
            mCardContainer.postOnAnimation(remove);
        } else {
            remove.run();
        }
    }

    private void animateWindow(boolean enter, long durationMs, Runnable onEnd) {
        if (mWindowAnim != null) {
            mWindowAnim.cancel();
            mWindowAnim = null;
        }
        stopMeshFlow();
        if (enter) {
            mClosing = false;
        } else {
            mClosing = true;
        }
        if (!ValueAnimator.areAnimatorsEnabled() || mCardContainer == null) {
            applyAnimFrame(enter ? 1f : 0f, false);
            if (enter) {
                updateWindowBlurThrottled(1f, true);
                startMeshFlow();
            }
            if (onEnd != null) onEnd.run();
            return;
        }
        setMorphHardwareLayers(true);
        float start = enter ? 0f : 1f;
        float end = enter ? 1f : 0f;
        if (enter) {
            applyAnimFrame(0f, false);
        }
        ValueAnimator anim = ValueAnimator.ofFloat(start, end);
        anim.setDuration(durationMs);
        anim.setInterpolator(new LinearInterpolator());
        anim.addUpdateListener(va -> applyAnimFrame((Float) va.getAnimatedValue(), false));
        anim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (mWindowAnim == anim) mWindowAnim = null;
                if (enter && !mClosing) {
                    resetMorphState();
                    updateWindowBlurThrottled(1f, true);
                    startMeshFlow();
                } else {
                    setMorphHardwareLayers(false);
                }
                if (onEnd != null) onEnd.run();
            }
        });
        mWindowAnim = anim;
        anim.start();
    }

    private void resetMorphState() {
        mMorphActive = false;
        setMorphHardwareLayers(false);
        if (mDimScrimView != null) {
            mDimScrimView.setAlpha(MAX_DIM_AMOUNT);
        }
        if (mCardContainer != null) {
            mCardContainer.setPivotX(mCardContainer.getWidth() * 0.5f);
            mCardContainer.setPivotY(mCardContainer.getHeight() * 0.5f);
            mCardContainer.setScaleX(1f);
            mCardContainer.setScaleY(1f);
            mCardContainer.setTranslationX(0f);
            mCardContainer.setTranslationY(0f);
            mCardContainer.setAlpha(1f);
            mCardContainer.invalidateOutline();
        }
        if (mContentColumn != null) {
            mContentColumn.setAlpha(1f);
        }
        if (mMetaCol != null) {
            mMetaCol.setAlpha(1f);
            mMetaCol.setTranslationY(0f);
        }
        if (mBadgeContainer != null) {
            mBadgeContainer.setAlpha(1f);
        }
        if (mControlsCol != null) {
            mControlsCol.setAlpha(1f);
            mControlsCol.setTranslationY(0f);
        }
        if (mArtworkView != null) {
            mArtworkView.setMorphDissolve(1f);
        }
        if (mCardGlassBg != null) {
            float cornerPx = GlassArtworkHelper.dp(getContext(), GlassArtworkHelper.CARD_CORNER_DP);
            float strokePx = Math.max(1f, GlassArtworkHelper.dp(getContext(), GlassArtworkHelper.STROKE_DP));
            mCardGlassBg.setMorphState(false, 0f, 0f, 0f, 0f, cornerPx, strokePx);
            mCardGlassBg.setOpenAmount(1f);
        }
    }

    private void applyAnimFrame(float t, boolean swipeMode) {
        float dimFactor;
        if (mCardContainer != null && !swipeMode && !mDragDismissing) {
            int w = mCardContainer.getWidth();
            int h = mCardContainer.getHeight();
            RectF src = mSnap.sourceScreenRect;

            // Non-linear curves per property so the sheet sweeps on a curved arc with spring settle
            float pPosX;
            float pPosY;
            float pW;
            float pH;
            float pCorner;
            if (!mClosing) {
                pPosX = easeOutPow(t, 4.2f);
                pPosY = easeOutPow(t, 2.7f);
                pW = springEase(t);
                pH = easeOutPow(clamp01((t - 0.03f) / 0.97f), 3.1f);
                pCorner = easeOutPow(t, 2.8f);
                dimFactor = easeOutPow(t, 2.2f);
            } else {
                float u = 1f - clamp01(t);
                pPosX = 1f - easeOutPow(u, 2.2f);
                pPosY = 1f - easeOutPow(u, 3.2f);
                pW = 1f - easeOutPow(u, 2.4f);
                pH = 1f - easeOutPow(u, 3.4f);
                pCorner = 1f - easeOutPow(u, 2.4f);
                dimFactor = 1f - easeOutPow(u, 2.0f);
            }

            if (src != null && w > 0 && h > 0 && (t > 0.0005f || mClosing) && t < 0.999f) {
                int[] loc = new int[2];
                mBackdropRoot.getLocationOnScreen(loc);
                float targetCorner = GlassArtworkHelper.dp(getContext(), GlassArtworkHelper.CARD_CORNER_DP);
                float baseStroke = Math.max(1f, GlassArtworkHelper.dp(getContext(), GlassArtworkHelper.STROKE_DP));

                if (mSnap.morphFromCover) {
                    float targetLeft = loc[0] + mCardContainer.getLeft();
                    float targetTop = loc[1] + mCardContainer.getTop();
                    float targetCx = targetLeft + w * 0.5f;
                    float targetCy = targetTop + h * 0.5f;

                    float curCx = src.centerX() + (targetCx - src.centerX()) * pPosX;
                    float curCy = src.centerY() + (targetCy - src.centerY()) * pPosY;
                    float curW = Math.max(4f, src.width() + (w - src.width()) * pW);
                    float curH = Math.max(4f, src.height() + (h - src.height()) * pH);
                    float curLeft = curCx - curW * 0.5f;
                    float curTop = curCy - curH * 0.5f;

                    float artH = mHeroArtHeightPx > 0 ? (float) mHeroArtHeightPx : (float) h;
                    float startScale = Math.min(1f, Math.max(src.width() / (float) w, src.height() / artH));
                    float baseScale = startScale + (1f - startScale) * pW;
                    float uScale = Math.max(curW / (float) w, Math.max(curH / (float) h, baseScale));

                    float localW = Math.min(w, Math.max(4f, curW / uScale));
                    float localH = Math.min(h, Math.max(4f, curH / uScale));
                    float localLeft = (w - localW) * 0.5f;

                    mMorphActive = true;
                    mMorphLocalRect.set(localLeft, 0f, localLeft + localW, localH);
                    mMorphCornerPx = (mSnap.sourceCornerPx + (targetCorner - mSnap.sourceCornerPx) * pCorner) / uScale;
                    mMorphStrokePx = baseStroke / uScale;

                    mCardContainer.setPivotX(0f);
                    mCardContainer.setPivotY(0f);
                    mCardContainer.setScaleX(uScale);
                    mCardContainer.setScaleY(uScale);
                    mCardContainer.setTranslationX((curLeft - targetLeft) - localLeft * uScale);
                    mCardContainer.setTranslationY(curTop - targetTop);

                    float cardAlpha = mClosing ? clamp01(t / 0.26f) : clamp01(0.25f + t / 0.12f);
                    mCardContainer.setAlpha(cardAlpha);
                    mCardContainer.invalidateOutline();

                    if (mContentColumn != null) {
                        mContentColumn.setAlpha(1f);
                    }
                    float metaP = mClosing
                            ? clamp01((t - 0.42f) / 0.38f)
                            : easeOutPow(clamp01((t - 0.14f) / 0.38f), 2.2f);
                    float ctrlP = mClosing
                            ? clamp01((t - 0.50f) / 0.38f)
                            : easeOutPow(clamp01((t - 0.22f) / 0.44f), 2.4f);
                    if (mMetaCol != null) {
                        mMetaCol.setAlpha(metaP);
                        mMetaCol.setTranslationY(mClosing ? 0f : (1f - metaP) * GlassArtworkHelper.dp(getContext(), 8f));
                    }
                    if (mBadgeContainer != null) {
                        mBadgeContainer.setAlpha(metaP);
                    }
                    if (mControlsCol != null) {
                        mControlsCol.setAlpha(ctrlP);
                        mControlsCol.setTranslationY(mClosing ? 0f : (1f - ctrlP) * GlassArtworkHelper.dp(getContext(), 14f));
                    }
                    if (mArtworkView != null) {
                        float dissolve = mClosing
                                ? clamp01((t - 0.24f) / 0.48f)
                                : clamp01((t - 0.10f) / 0.44f);
                        mArtworkView.setMorphDissolve(dissolve);
                    }
                } else {
                    float targetCx = loc[0] + mCardContainer.getLeft() + w * 0.5f;
                    float targetCy = loc[1] + mCardContainer.getTop() + h * 0.5f;
                    float startScale = Math.max(0.45f, Math.min(1.12f, src.width() / (float) w));
                    float uScale = startScale + (1f - startScale) * pW;

                    float curW = Math.max(4f, src.width() + (w - src.width()) * pW);
                    float curH = Math.max(4f, src.height() + (h - src.height()) * pH);
                    float curCx = src.centerX() + (targetCx - src.centerX()) * pPosX;
                    float curCy = src.centerY() + (targetCy - src.centerY()) * pPosY;
                    float curCorner = mSnap.sourceCornerPx + (targetCorner - mSnap.sourceCornerPx) * pCorner;

                    float localW = Math.min(w, curW / uScale);
                    float localH = Math.min(h, curH / uScale);
                    float left = (w - localW) * 0.5f;
                    float top = (h - localH) * 0.5f;

                    mMorphActive = true;
                    mMorphLocalRect.set(left, top, left + localW, top + localH);
                    mMorphCornerPx = curCorner / uScale;
                    mMorphStrokePx = baseStroke / uScale;

                    mCardContainer.setPivotX(w * 0.5f);
                    mCardContainer.setPivotY(h * 0.5f);
                    mCardContainer.setScaleX(uScale);
                    mCardContainer.setScaleY(uScale);
                    mCardContainer.setTranslationX(curCx - targetCx);
                    mCardContainer.setTranslationY(curCy - targetCy);

                    float cardAlpha = mClosing ? clamp01(t / 0.40f) : clamp01(t / 0.16f);
                    mCardContainer.setAlpha(cardAlpha);
                    mCardContainer.invalidateOutline();

                    if (mContentColumn != null) {
                        float contentAlpha = mClosing
                                ? clamp01((t - 0.35f) / 0.50f)
                                : easeOutPow(clamp01((t - 0.14f) / 0.46f), 2.2f);
                        mContentColumn.setAlpha(contentAlpha);
                    }
                }
                if (mCardGlassBg != null) {
                    mCardGlassBg.setMorphState(true, mMorphLocalRect.left, mMorphLocalRect.top,
                            mMorphLocalRect.right, mMorphLocalRect.bottom, mMorphCornerPx, mMorphStrokePx);
                    mCardGlassBg.setOpenAmount(clamp01(pH));
                }
            } else if (src != null && w > 0 && h > 0 && t <= 0.0005f && !mClosing) {
                // Frame 0 on enter: keep cover ready at source coordinates cleanly
                int[] loc = new int[2];
                mBackdropRoot.getLocationOnScreen(loc);
                if (mSnap.morphFromCover) {
                    float targetLeft = loc[0] + mCardContainer.getLeft();
                    float targetTop = loc[1] + mCardContainer.getTop();
                    float artH = mHeroArtHeightPx > 0 ? (float) mHeroArtHeightPx : (float) h;
                    float uScale = Math.min(1f, Math.max(src.width() / (float) w, src.height() / artH));
                    float localW = Math.min(w, Math.max(4f, src.width() / uScale));
                    float localH = Math.min(h, Math.max(4f, src.height() / uScale));
                    float localLeft = (w - localW) * 0.5f;
                    mMorphActive = true;
                    mMorphLocalRect.set(localLeft, 0f, localLeft + localW, localH);
                    mMorphCornerPx = mSnap.sourceCornerPx / uScale;
                    mMorphStrokePx = Math.max(1f, GlassArtworkHelper.dp(getContext(), GlassArtworkHelper.STROKE_DP)) / uScale;
                    mCardContainer.setPivotX(0f);
                    mCardContainer.setPivotY(0f);
                    mCardContainer.setScaleX(uScale);
                    mCardContainer.setScaleY(uScale);
                    mCardContainer.setTranslationX((src.left - targetLeft) - localLeft * uScale);
                    mCardContainer.setTranslationY(src.top - targetTop);
                    mCardContainer.setAlpha(0.25f);
                    mCardContainer.invalidateOutline();
                    if (mMetaCol != null) mMetaCol.setAlpha(0f);
                    if (mBadgeContainer != null) mBadgeContainer.setAlpha(0f);
                    if (mControlsCol != null) mControlsCol.setAlpha(0f);
                    if (mArtworkView != null) mArtworkView.setMorphDissolve(0f);
                }
            } else if (w > 0 && h > 0) {
                if (mMorphActive) {
                    resetMorphState();
                } else {
                    float scale = 0.88f + 0.12f * pW;
                    mCardContainer.setScaleX(scale);
                    mCardContainer.setScaleY(scale);
                    mCardContainer.setAlpha(clamp01(pPosY));
                    if (mContentColumn != null) mContentColumn.setAlpha(1f);
                    if (mCardGlassBg != null) mCardGlassBg.setOpenAmount(clamp01(pPosY));
                }
            }
        } else {
            dimFactor = clamp01(t);
            if (mCardContainer != null) {
                mCardContainer.setAlpha(dimFactor);
            }
        }

        if (mDimScrimView != null) {
            mDimScrimView.setAlpha(MAX_DIM_AMOUNT * dimFactor);
        }
        updateWindowBlurThrottled(dimFactor, t <= 0.001f || t >= 0.999f);
    }

    private void updateWindowBlurThrottled(float factor, boolean force) {
        if (mMaxBlurBehindPx <= 0) return;
        Window window = getWindow();
        if (window == null) return;
        int blur = Math.max(0, Math.round(mMaxBlurBehindPx * clamp01(factor)));
        if (blur == mLastAppliedBlurPx) return;

        long now = SystemClock.uptimeMillis();
        if (!force && blur > 0 && blur < mMaxBlurBehindPx) {
            if (now - mLastBlurStepMs < BLUR_STEP_INTERVAL_MS
                    || Math.abs(blur - mLastAppliedBlurPx) < 16) {
                return;
            }
        }

        WindowManager.LayoutParams lp = window.getAttributes();
        if (lp == null) return;
        mLastAppliedBlurPx = blur;
        mLastBlurStepMs = now;
        lp.setBlurBehindRadius(blur);
        try {
            window.setAttributes(lp);
        } catch (Throwable ignored) {}
    }

    private void clearWindowBlurImmediate() {
        mLastAppliedBlurPx = 0;
        if (mDimScrimView != null) {
            mDimScrimView.setAlpha(0f);
        }
        Window window = getWindow();
        if (window == null) return;
        try {
            WindowManager.LayoutParams lp = window.getAttributes();
            if (lp != null) {
                lp.setBlurBehindRadius(0);
                lp.dimAmount = 0f;
                window.clearFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND
                        | WindowManager.LayoutParams.FLAG_DIM_BEHIND);
                window.setAttributes(lp);
            }
        } catch (Throwable ignored) {}
    }

    private static float easeOutPow(float t, float power) {
        float c = clamp01(t);
        return 1f - (float) Math.pow(1f - c, power);
    }

    private static float springEase(float t) {
        if (t <= 0f) return 0f;
        if (t >= 1f) return 1f;
        final double zeta = 0.80;
        final double omega = 11.5;
        final double sq = Math.sqrt(1.0 - zeta * zeta);
        final double wd = omega * sq;
        double endVal = 1.0 - Math.exp(-zeta * omega)
                * (Math.cos(wd) + (zeta / sq) * Math.sin(wd));
        double val = 1.0 - Math.exp(-zeta * omega * t)
                * (Math.cos(wd * t) + (zeta / sq) * Math.sin(wd * t));
        return (float) (val / endVal);
    }

    private TextView makeTimeTextView(Context ctx, int color) {
        TextView tv = new TextView(ctx);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tv.setTextColor(color);
        tv.setFontFeatureSettings("tnum");
        return tv;
    }

    private ImageView makeActionIconButton(Context ctx, int padPx) {
        ImageView iv = new ImageView(ctx);
        iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        iv.setPadding(padPx, padPx, padPx, padPx);
        installPressScale(iv);
        return iv;
    }

    private static LinearLayout.LayoutParams makeWeightOrFixedLp(int sizePx, int marginStart, int marginEnd) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(sizePx, sizePx);
        lp.setMarginStart(marginStart);
        lp.setMarginEnd(marginEnd);
        return lp;
    }

    private static void installPressScale(View v) {
        v.setOnTouchListener((view, ev) -> {
            int act = ev.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN) {
                view.animate().scaleX(0.88f).scaleY(0.88f).setDuration(90L).start();
            } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                view.animate().scaleX(1f).scaleY(1f).setDuration(140L).start();
            }
            return false;
        });
    }

    private static float clamp01(float v) {
        return Math.max(0f, Math.min(1f, v));
    }

    private static String formatTime(long ms) {
        long totalSec = Math.max(0L, ms / 1000L);
        long hours = totalSec / 3600L;
        long mins = (totalSec % 3600L) / 60L;
        long secs = totalSec % 60L;
        if (hours > 0) {
            return String.format(Locale.US, "%d:%02d:%02d", hours, mins, secs);
        }
        return String.format(Locale.US, "%02d:%02d", mins, secs);
    }

    /**
     * Renders the album cover center-cropped with:
     * - Smooth pure crossfade on track change (zero shake/slide)
     * - Subtle internal scale + brightness breath on play/pause (always flush with card corners)
     * - Seamless bottom alpha dissolve into the animated card glass
     */
    private final class ArtworkFadeView extends View {
        private final Paint mBitmapPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Matrix mMatrix = new Matrix();
        private final ColorMatrix mBrightMatrix = new ColorMatrix();
        private Bitmap mBitmap;
        private Bitmap mPrevBitmap;
        private Bitmap mPreparedBitmap;
        private Bitmap mPrevPreparedBitmap;
        private int mPreparedW = -1;
        private int mPreparedH = -1;
        private float mCrossfade = 1f;
        private float mPlayScale = 1f;
        private float mPlayBrightness = 1f;
        private float mLastAppliedBrightness = -1f;
        private float mDissolveAmount = 1f;
        private ValueAnimator mCrossfadeAnim;
        private ValueAnimator mPlayPauseAnim;

        ArtworkFadeView(Context ctx) {
            super(ctx);
        }

        void setMorphDissolve(float amount) {
            float clamped = clamp01(amount);
            if (Math.abs(clamped - mDissolveAmount) > 0.004f) {
                mDissolveAmount = clamped;
                invalidate();
            }
        }

        void setBitmap(Bitmap bmp, boolean animate) {
            if (mCrossfadeAnim != null) {
                mCrossfadeAnim.cancel();
                mCrossfadeAnim = null;
            }
            if (animate && bmp != null && !bmp.isRecycled() && mBitmap != null && !mBitmap.isRecycled()
                    && ValueAnimator.areAnimatorsEnabled()) {
                mPrevBitmap = mBitmap;
                mPrevPreparedBitmap = mPreparedBitmap;
                mBitmap = bmp;
                mCrossfade = 0f;
                ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
                anim.setDuration(TRACK_CHANGE_DURATION_MS);
                anim.setInterpolator(new PathInterpolator(0.22f, 1f, 0.36f, 1f));
                anim.addUpdateListener(va -> {
                    mCrossfade = (Float) va.getAnimatedValue();
                    invalidate();
                });
                anim.addListener(new AnimatorListenerAdapter() {
                    @Override
                    public void onAnimationEnd(Animator animation) {
                        if (mCrossfadeAnim == anim) mCrossfadeAnim = null;
                        mPrevBitmap = null;
                        mPrevPreparedBitmap = null;
                        mCrossfade = 1f;
                        invalidate();
                    }
                });
                mCrossfadeAnim = anim;
                anim.start();
            } else {
                mPrevBitmap = null;
                mPrevPreparedBitmap = null;
                mBitmap = bmp;
                mCrossfade = 1f;
            }
            if (bmp != null && mCardWidthPx > 0 && mHeroArtHeightPx > 0) {
                mPreparedW = mCardWidthPx;
                mPreparedH = mHeroArtHeightPx;
                mPreparedBitmap = bakePreparedBitmap(bmp, mCardWidthPx, mHeroArtHeightPx);
            } else {
                mPreparedBitmap = null;
                mPreparedW = -1;
                mPreparedH = -1;
            }
            invalidate();
        }

        void setPlaying(boolean playing, boolean animate) {
            if (mPlayPauseAnim != null) {
                mPlayPauseAnim.cancel();
                mPlayPauseAnim = null;
            }
            float targetScale = playing ? 1.032f : 1.0f;
            float targetBright = playing ? 1.0f : 0.78f;
            if (!animate || !isAttachedToWindow() || !ValueAnimator.areAnimatorsEnabled()) {
                mPlayScale = targetScale;
                mPlayBrightness = targetBright;
                invalidate();
                return;
            }
            float startScale = mPlayScale;
            float startBright = mPlayBrightness;
            ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
            anim.setDuration(265L);
            anim.setInterpolator(new PathInterpolator(0.22f, 1f, 0.36f, 1f));
            anim.addUpdateListener(va -> {
                float f = (Float) va.getAnimatedValue();
                mPlayScale = startScale + (targetScale - startScale) * f;
                mPlayBrightness = startBright + (targetBright - startBright) * f;
                invalidate();
            });
            anim.addListener(new AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(Animator animation) {
                    if (mPlayPauseAnim == anim) mPlayPauseAnim = null;
                }
            });
            mPlayPauseAnim = anim;
            anim.start();
        }

        void stopAnimations() {
            if (mCrossfadeAnim != null) {
                mCrossfadeAnim.cancel();
                mCrossfadeAnim = null;
            }
            if (mPlayPauseAnim != null) {
                mPlayPauseAnim.cancel();
                mPlayPauseAnim = null;
            }
            mPrevBitmap = null;
            mPrevPreparedBitmap = null;
            mCrossfade = 1f;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            if (mBitmap == null || mBitmap.isRecycled()) return;
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) return;

            if (mPreparedBitmap == null || mPreparedW != w || mPreparedH != h) {
                mPreparedW = w;
                mPreparedH = h;
                mPreparedBitmap = bakePreparedBitmap(mBitmap, w, h);
                if (mPrevBitmap != null && !mPrevBitmap.isRecycled() && mCrossfade < 1f) {
                    mPrevPreparedBitmap = bakePreparedBitmap(mPrevBitmap, w, h);
                }
            }

            if (Math.abs(mPlayBrightness - mLastAppliedBrightness) > 0.002f) {
                mLastAppliedBrightness = mPlayBrightness;
                mBrightMatrix.setScale(mPlayBrightness, mPlayBrightness, mPlayBrightness, 1f);
                mBitmapPaint.setColorFilter(new ColorMatrixColorFilter(mBrightMatrix));
            }

            if (mDissolveAmount < 0.99f) {
                int solidAlpha = Math.round(255f * (1f - mDissolveAmount));
                if (solidAlpha > 0) {
                    canvas.save();
                    canvas.clipRect(0f, h * 0.44f, w, h);
                    drawCroppedBitmap(canvas, mBitmap, w, h, mPlayScale, solidAlpha);
                    canvas.restore();
                }
            }

            if (mPrevPreparedBitmap != null && !mPrevPreparedBitmap.isRecycled() && mCrossfade < 1f) {
                drawCroppedBitmap(canvas, mPrevPreparedBitmap, w, h, mPlayScale,
                        Math.round(255f * (1f - mCrossfade)));
            }
            Bitmap top = (mPreparedBitmap != null && !mPreparedBitmap.isRecycled()) ? mPreparedBitmap : mBitmap;
            drawCroppedBitmap(canvas, top, w, h, mPlayScale,
                    mPrevPreparedBitmap != null ? Math.round(255f * mCrossfade) : 255);
        }

        private Bitmap bakePreparedBitmap(Bitmap src, int viewW, int viewH) {
            if (src == null || src.isRecycled() || viewW <= 0 || viewH <= 0) return null;
            int targetW = Math.min(viewW, 600);
            int targetH = Math.max(1, Math.round((float) targetW * viewH / viewW));
            try {
                Bitmap out = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888);
                Canvas c = new Canvas(out);
                Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
                float bw = src.getWidth();
                float bh = src.getHeight();
                float scale = Math.max(targetW / bw, targetH / bh);
                float dx = (targetW - bw * scale) * 0.5f;
                float dy = (targetH - bh * scale) * 0.5f;
                Matrix m = new Matrix();
                m.setScale(scale, scale);
                m.postTranslate(dx, dy);
                c.drawBitmap(src, m, p);

                int scrimMax = mDark ? 0x82000000 : 0x55ffffff;
                int scrimMid = mDark ? 0x38000000 : 0x22ffffff;
                Paint scrim = new Paint(Paint.ANTI_ALIAS_FLAG);
                scrim.setShader(new LinearGradient(
                        0f, targetH * 0.45f, 0f, targetH,
                        new int[] { Color.TRANSPARENT, scrimMid, scrimMax },
                        new float[] { 0f, 0.55f, 1f },
                        Shader.TileMode.CLAMP));
                c.drawRect(0f, targetH * 0.45f, targetW, targetH, scrim);

                Paint mask = new Paint(Paint.ANTI_ALIAS_FLAG);
                mask.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
                mask.setShader(new LinearGradient(
                        0f, targetH * 0.56f, 0f, targetH,
                        new int[] { 0xffffffff, 0xd8ffffff, 0x44ffffff, 0x00ffffff },
                        new float[] { 0f, 0.36f, 0.74f, 1f },
                        Shader.TileMode.CLAMP));
                c.drawRect(0f, targetH * 0.56f, targetW, targetH, mask);
                return out;
            } catch (Throwable ignored) {
                return null;
            }
        }

        private void drawCroppedBitmap(
                Canvas canvas, Bitmap bmp, int w, int h, float extraScale, int alpha) {
            if (alpha <= 0) return;
            float bw = bmp.getWidth();
            float bh = bmp.getHeight();
            float scale = Math.max(w / bw, h / bh) * extraScale;
            float dx = (w - bw * scale) * 0.5f;
            float dy = (h - bh * scale) * 0.5f;
            mMatrix.setScale(scale, scale);
            mMatrix.postTranslate(dx, dy);
            mBitmapPaint.setAlpha(alpha);
            canvas.drawBitmap(bmp, mMatrix, mBitmapPaint);
        }
    }

    /** Intercepts vertical downward drags anywhere outside sliders to dismiss the sheet cleanly. */
    private final class SwipeDismissFrameLayout extends FrameLayout {
        private float mStartX;
        private float mStartY;
        private boolean mDragging;
        private boolean mDisallow;
        private boolean mCrossedThreshold;

        SwipeDismissFrameLayout(Context context) {
            super(context);
        }

        @Override
        public void requestDisallowInterceptTouchEvent(boolean disallowIntercept) {
            mDisallow = disallowIntercept;
            super.requestDisallowInterceptTouchEvent(disallowIntercept);
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent ev) {
            if (mMorphActive) return false;
            int action = ev.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                mDisallow = false;
                mDragging = false;
                mCrossedThreshold = false;
                mStartX = ev.getRawX();
                mStartY = ev.getRawY();
                return false;
            }
            if (mDisallow) return false;
            if (action == MotionEvent.ACTION_MOVE) {
                float dy = ev.getRawY() - mStartY;
                float dx = Math.abs(ev.getRawX() - mStartX);
                if (dy > mTouchSlop && dy > dx * 1.3f) {
                    mDragging = true;
                    mDragDismissing = true;
                    stopMeshFlow();
                    setMorphHardwareLayers(true);
                    return true;
                }
            }
            return false;
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            if (!mDragging && !mMorphActive && ev.getActionMasked() == MotionEvent.ACTION_MOVE && !mDisallow) {
                float dy = ev.getRawY() - mStartY;
                float dx = Math.abs(ev.getRawX() - mStartX);
                if (dy > mTouchSlop && dy > dx * 1.3f) {
                    mDragging = true;
                    mDragDismissing = true;
                    stopMeshFlow();
                    setMorphHardwareLayers(true);
                }
            }
            if (!mDragging) return super.onTouchEvent(ev);

            float dismissThreshold = GlassArtworkHelper.dp(getContext(), 90f);
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_MOVE: {
                    float drag = Math.max(0f, ev.getRawY() - mStartY);
                    setTranslationY(drag);
                    boolean over = drag >= dismissThreshold;
                    if (over != mCrossedThreshold) {
                        mCrossedThreshold = over;
                        performHapticFeedback(over
                                ? HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE
                                : HapticFeedbackConstants.GESTURE_THRESHOLD_DEACTIVATE);
                    }
                    float progress = Math.max(0.15f, 1f - (drag / (dismissThreshold * 2.4f)));
                    applyAnimFrame(progress, true);
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    mDragging = false;
                    float drag = getTranslationY();
                    if (drag >= dismissThreshold) {
                        float startY = drag;
                        float endY = drag + GlassArtworkHelper.dp(getContext(), 90f);
                        float startP = Math.max(0.15f, 1f - (drag / (dismissThreshold * 2.4f)));
                        if (mWindowAnim != null) {
                            mWindowAnim.cancel();
                            mWindowAnim = null;
                        }
                        mClosing = true;
                        ValueAnimator swipeAnim = ValueAnimator.ofFloat(1f, 0f);
                        swipeAnim.setDuration(145L);
                        swipeAnim.setInterpolator(new DecelerateInterpolator(1.3f));
                        swipeAnim.addUpdateListener(va -> {
                            float f = (Float) va.getAnimatedValue();
                            setTranslationY(endY - (endY - startY) * f);
                            applyAnimFrame(startP * f, true);
                        });
                        swipeAnim.addListener(new AnimatorListenerAdapter() {
                            @Override
                            public void onAnimationEnd(Animator animation) {
                                if (mWindowAnim == swipeAnim) mWindowAnim = null;
                                finishDismissAfterBlurClear(null);
                            }
                        });
                        mWindowAnim = swipeAnim;
                        swipeAnim.start();
                    } else {
                        mDragDismissing = false;
                        animate()
                                .translationY(0f)
                                .alpha(1f)
                                .setDuration(185L)
                                .setInterpolator(new PathInterpolator(0.22f, 1f, 0.36f, 1f))
                                .withEndAction(() -> {
                                    setMorphHardwareLayers(false);
                                    startMeshFlow();
                                })
                                .start();
                        if (mDimScrimView != null) {
                            mDimScrimView.animate().alpha(MAX_DIM_AMOUNT).setDuration(185L).start();
                        }
                        updateWindowBlurThrottled(1f, true);
                    }
                    return true;
                }
                default:
                    return true;
            }
        }
    }
}
