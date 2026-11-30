package com.nothing.blurshortcuts;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;

import java.io.PrintWriter;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * Adds a compact, smooth, touch-transparent SurfaceFlinger backdrop blur under the unlocked
 * StatusBar window while it is showing over apps and launcher, hiding automatically for
 * fullscreen apps, opaque bars, lockscreen, AOD, bouncer, and open shades.
 */
final class StatusBarBlurHooks {
    private static final String TAG = "NothingBlurPanels";
    private static final String BLUR_VIEW_TAG = "NothingGlassStatusBarBlur";
    private static final float BLUR_RADIUS_DP = 15f;
    private static final float SOLID_HEIGHT_FRACTION = 0.62f;
    private static final float EXTRA_FADE_DP = 4f;
    private static final float RAMP_CORNER = 0.18f;
    private static final int FEATHER_STRIPS = 16;
    private static final int TOTAL_STRIPS = 1 + FEATHER_STRIPS;
    private static final long FADE_IN_MS = 140L;
    private static final long FADE_OUT_MS = 95L;

    private static final int MODE_TRANSPARENT = 0;
    private static final int MODE_SEMI_TRANSPARENT = 1;
    private static final int MODE_TRANSLUCENT = 2;
    private static final int MODE_LIGHTS_OUT_TRANSPARENT = 6;

    private static volatile boolean sWindowShowing = true;
    private static volatile boolean sLaunchAnimRunning;
    private static volatile boolean sDarkIcons;
    private static volatile int sBarMode = MODE_TRANSPARENT;
    private static volatile float sDozeAmount;
    private static volatile float sShadeExpansion;
    private static volatile float sLastShadeFade = 1f;
    private static volatile int sBarHeightPx;
    private static volatile int sFadeExtraPx;

    private static volatile ViewGroup sStatusBarWindowView;
    private static volatile BlurStripView sBlurView;
    private static volatile View sPhoneStatusBarView;
    private static volatile int sLastPhoneBarVis = -1;
    private static volatile float sAnimatedVisibility;
    private static volatile float sTargetVisibility;
    private static ValueAnimator sVisibilityAnimator;
    private static Handler sMainHandler;

    private static Method sGetViewRootImpl;
    private static Method sCreateBackgroundBlurDrawable;
    private static Method sSetBlurRadius;
    private static Method sSetCornerRadius;
    private static Field sParamsForRotation;
    private static boolean sBlurReflectionReady;

    private StatusBarBlurHooks() {}

    static void install(ClassLoader loader) {
        initBlurReflection(loader);
        try {
            hookStatusBarWindowController(loader);
            hookStatusBarWindowView(loader);
            hookStatusBarWindowState(loader);
            hookPhoneStatusBarView(loader);
            hookHomeStatusBarVisibility(loader);
            hookBarAppearanceAndMode(loader);
            hookDozeAmount(loader);
            hookDumpState(loader);
            Log.i(TAG, "Status bar blur hooks installed");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            Log.w(TAG, "Status bar blur hooks unavailable", e);
        }
    }

    static void onStateChanged() {
        refreshVisibility();
    }

    static void onShadeExpansionChanged(float maxExpansion) {
        float clamped = Math.max(0f, Math.min(1f, maxExpansion));
        sShadeExpansion = clamped;
        float shadeFade = computeShadeFade(clamped);
        if (Math.abs(shadeFade - sLastShadeFade) < 0.004f
                && !(shadeFade == 1f && sLastShadeFade != 1f)
                && !(shadeFade == 0f && sLastShadeFade != 0f)) {
            return;
        }
        sLastShadeFade = shadeFade;
        runOnMain(() -> {
            BlurStripView view = sBlurView;
            if (view == null) return;
            float wanted = shouldShowBlur(view.getContext()) ? 1f : 0f;
            if (Math.abs(wanted - sTargetVisibility) >= 0.001f) {
                refreshVisibility();
                return;
            }
            if (sAnimatedVisibility <= 0.004f) return;
            syncViewVisibilityState(view, false);
            if (view.getVisibility() == View.VISIBLE) {
                view.invalidate();
            }
        });
    }

    private static void initBlurReflection(ClassLoader loader) {
        if (sBlurReflectionReady) return;
        try {
            sGetViewRootImpl = View.class.getMethod("getViewRootImpl");
            sGetViewRootImpl.setAccessible(true);
            Class<?> vri = loader.loadClass("android.view.ViewRootImpl");
            sCreateBackgroundBlurDrawable = vri.getMethod("createBackgroundBlurDrawable");
            sCreateBackgroundBlurDrawable.setAccessible(true);
            Class<?> bbd = loader.loadClass("com.android.internal.graphics.drawable.BackgroundBlurDrawable");
            sSetBlurRadius = bbd.getMethod("setBlurRadius", int.class);
            sSetBlurRadius.setAccessible(true);
            sSetCornerRadius = bbd.getMethod("setCornerRadius", float.class);
            sSetCornerRadius.setAccessible(true);
            try {
                sParamsForRotation = WindowManager.LayoutParams.class.getField("paramsForRotation");
                sParamsForRotation.setAccessible(true);
            } catch (Throwable ignored) {}
            sBlurReflectionReady = true;
        } catch (Throwable t) {
            Log.w(TAG, "Status bar BackgroundBlurDrawable reflection unavailable", t);
        }
    }

    private static void hookStatusBarWindowController(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> controller = loader.loadClass("com.android.systemui.statusbar.window.StatusBarWindowControllerImpl");
        Field displayIdField = controller.getDeclaredField("mDisplayId");
        displayIdField.setAccessible(true);
        Field contextField = controller.getDeclaredField("mContext");
        contextField.setAccessible(true);
        Field barHeightField = controller.getDeclaredField("mBarHeight");
        barHeightField.setAccessible(true);
        Field lpChangedField = controller.getDeclaredField("mLpChanged");
        lpChangedField.setAccessible(true);

        Class<?> stateCls = loader.loadClass("com.android.systemui.statusbar.window.StatusBarWindowControllerImpl$State");
        Field launchAnimField = stateCls.getDeclaredField("mIsLaunchAnimationRunning");
        launchAnimField.setAccessible(true);

        XposedBridge.hookAllMethods(controller, "getBarLayoutParamsForRotation", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) throws ReflectiveOperationException {
                if (displayIdField.getInt(param.thisObject) != 0) return;
                Object res = param.getResult();
                if (!(res instanceof WindowManager.LayoutParams)) return;
                Context ctx = (Context) contextField.get(param.thisObject);
                int extra = computeExtraFadePx(ctx);
                sFadeExtraPx = extra;
                WindowManager.LayoutParams lp = (WindowManager.LayoutParams) res;
                if (lp.height > 0) {
                    lp.height += extra;
                }
            }
        });

        XposedBridge.hookAllMethods(controller, "applyHeight", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) throws ReflectiveOperationException {
                if (displayIdField.getInt(param.thisObject) != 0) return;
                Object state = param.args.length > 0 ? param.args[0] : null;
                boolean launchRunning = state != null && launchAnimField.getBoolean(state);
                boolean launchChanged = (launchRunning != sLaunchAnimRunning);
                sLaunchAnimRunning = launchRunning;

                Context ctx = (Context) contextField.get(param.thisObject);
                int barHeight = barHeightField.getInt(param.thisObject);
                boolean heightChanged = barHeight > 0 && barHeight != sBarHeightPx;
                if (barHeight > 0) sBarHeightPx = barHeight;
                int extra = computeExtraFadePx(ctx);
                if (extra != sFadeExtraPx) {
                    sFadeExtraPx = extra;
                    heightChanged = true;
                }

                if (launchRunning) {
                    if (launchChanged) {
                        snapHidden();
                    }
                    return;
                }

                WindowManager.LayoutParams lpChanged = (WindowManager.LayoutParams) lpChangedField.get(param.thisObject);
                if (lpChanged != null) {
                    if (lpChanged.height > 0) {
                        lpChanged.height += extra;
                    }
                    if (sParamsForRotation != null) {
                        Object rotArray = sParamsForRotation.get(lpChanged);
                        if (rotArray instanceof WindowManager.LayoutParams[]) {
                            for (WindowManager.LayoutParams rotLp : (WindowManager.LayoutParams[]) rotArray) {
                                if (rotLp != null && rotLp.height > 0) {
                                    rotLp.height += extra;
                                }
                            }
                        }
                    }
                }
                if (heightChanged) {
                    syncBlurViewHeight(ctx);
                }
                if (launchChanged) {
                    refreshVisibility();
                }
            }
        });
    }

    private static void hookStatusBarWindowView(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> windowViewCls = loader.loadClass("com.android.systemui.statusbar.window.StatusBarWindowView");

        XposedBridge.hookAllMethods(windowViewCls, "onAttachedToWindow", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                ViewGroup root = (ViewGroup) param.thisObject;
                if (!isDefaultDisplay(root.getContext())) return;
                sStatusBarWindowView = root;
                ensureBlurView(root);
                refreshVisibility();
            }
        });

        XposedBridge.hookAllMethods(windowViewCls, "onDetachedFromWindow", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                ViewGroup root = (ViewGroup) param.thisObject;
                if (root == sStatusBarWindowView) {
                    if (sVisibilityAnimator != null) {
                        sVisibilityAnimator.cancel();
                        sVisibilityAnimator = null;
                    }
                    if (sBlurView != null) {
                        sBlurView.clearAllBlurs();
                    }
                    sStatusBarWindowView = null;
                    sBlurView = null;
                }
            }
        });

        XposedBridge.hookAllMethods(windowViewCls, "applyMargins", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                ViewGroup root = (ViewGroup) param.thisObject;
                if (root != sStatusBarWindowView || sBlurView == null) return;
                ViewGroup.LayoutParams lp = sBlurView.getLayoutParams();
                if (lp instanceof FrameLayout.LayoutParams) {
                    FrameLayout.LayoutParams flp = (FrameLayout.LayoutParams) lp;
                    if (flp.leftMargin != 0 || flp.topMargin != 0 || flp.rightMargin != 0 || flp.bottomMargin != 0) {
                        flp.setMargins(0, 0, 0, 0);
                        sBlurView.requestLayout();
                    }
                }
            }
        });

        XposedBridge.hookAllMethods(windowViewCls, "onConfigurationChanged", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                ViewGroup root = (ViewGroup) param.thisObject;
                if (root != sStatusBarWindowView) return;
                sFadeExtraPx = computeExtraFadePx(root.getContext());
                syncBlurViewHeight(root.getContext());
                if (sBlurView != null) {
                    sBlurView.onGeometryChanged();
                }
            }
        });
    }

    private static void hookStatusBarWindowState(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> stateCtrl = loader.loadClass("com.android.systemui.statusbar.window.StatusBarWindowStateController");
        Field displayIdField = stateCtrl.getDeclaredField("thisDisplayId");
        displayIdField.setAccessible(true);
        Method isShowing = stateCtrl.getDeclaredMethod("windowIsShowing");
        isShowing.setAccessible(true);

        XC_MethodHook syncShowing = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) throws ReflectiveOperationException {
                if (displayIdField.getInt(param.thisObject) != 0) return;
                boolean showing = Boolean.TRUE.equals(isShowing.invoke(param.thisObject));
                if (showing != sWindowShowing) {
                    sWindowShowing = showing;
                    refreshVisibility();
                }
            }
        };
        XposedBridge.hookAllConstructors(stateCtrl, syncShowing);
        XposedBridge.hookAllMethods(stateCtrl, "setWindowState", syncShowing);
    }

    private static void hookPhoneStatusBarView(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> psbv = loader.loadClass("com.android.systemui.statusbar.phone.PhoneStatusBarView");
        Field heightField = psbv.getDeclaredField("mStatusBarHeight");
        heightField.setAccessible(true);

        XposedBridge.hookAllMethods(psbv, "onAttachedToWindow", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) throws ReflectiveOperationException {
                View view = (View) param.thisObject;
                if (!isDefaultDisplay(view.getContext())) return;
                sPhoneStatusBarView = view;
                sLastPhoneBarVis = view.getVisibility();
                int h = heightField.getInt(view);
                if (h > 0) sBarHeightPx = h;
                attachVisibilityObserver(view);
                syncBlurViewHeight(view.getContext());
                refreshVisibility();
            }
        });

        XposedBridge.hookAllMethods(psbv, "onDetachedFromWindow", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (param.thisObject == sPhoneStatusBarView) {
                    sPhoneStatusBarView = null;
                    sLastPhoneBarVis = -1;
                }
            }
        });

        XposedBridge.hookAllMethods(psbv, "updateStatusBarHeight", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) throws ReflectiveOperationException {
                View view = (View) param.thisObject;
                if (!isDefaultDisplay(view.getContext())) return;
                int h = heightField.getInt(view);
                if (h > 0 && h != sBarHeightPx) {
                    sBarHeightPx = h;
                    syncBlurViewHeight(view.getContext());
                    if (sBlurView != null) {
                        sBlurView.onGeometryChanged();
                    }
                }
            }
        });
    }

    private static void attachVisibilityObserver(View phoneBar) {
        ViewTreeObserver vto = phoneBar.getViewTreeObserver();
        if (vto == null || !vto.isAlive()) return;
        vto.addOnGlobalLayoutListener(() -> {
            if (sPhoneStatusBarView != phoneBar) return;
            int vis = phoneBar.getVisibility();
            if (vis != sLastPhoneBarVis) {
                sLastPhoneBarVis = vis;
                refreshVisibility();
            }
        });
    }

    private static void hookHomeStatusBarVisibility(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> binder = loader.loadClass("com.android.systemui.statusbar.pipeline.shared.ui.binder.HomeStatusBarViewBinderImpl");
        PanelGlassHooks.deoptimize(binder, "bind", "adjustVisibility", "access$adjustVisibility");
        try {
            Class<?> sub = loader.loadClass(
                    "com.android.systemui.statusbar.pipeline.shared.ui.binder.HomeStatusBarViewBinderImpl$bind$1$1$9$1");
            for (Method m : sub.getDeclaredMethods()) {
                XposedBridge.deoptimizeMethod(m);
            }
        } catch (Throwable ignored) {}

        XC_MethodHook visibilityHook = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (param.args.length > 0 && param.args[0] instanceof View) {
                    View v = (View) param.args[0];
                    if (isDefaultDisplay(v.getContext())) {
                        sLastPhoneBarVis = v.getVisibility();
                        refreshVisibility();
                    }
                }
            }
        };
        XposedBridge.hookAllMethods(binder, "show", visibilityHook);
        XposedBridge.hookAllMethods(binder, "hide", visibilityHook);
        XposedBridge.hookAllMethods(binder, "hideInitially", visibilityHook);
        XposedBridge.hookAllMethods(binder, "adjustVisibility", visibilityHook);
    }

    private static void hookBarAppearanceAndMode(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> transitions = loader.loadClass("com.android.systemui.statusbar.phone.PhoneStatusBarTransitions");
        Method getMode = transitions.getMethod("getMode");
        XposedBridge.hookAllConstructors(transitions, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                try {
                    Object modeObj = getMode.invoke(param.thisObject);
                    if (modeObj instanceof Integer) {
                        int mode = (Integer) modeObj;
                        if (mode != sBarMode) {
                            sBarMode = mode;
                            refreshVisibility();
                        }
                    }
                } catch (Throwable ignored) {}
            }
        });
        XposedBridge.hookAllMethods(transitions, "onTransition", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (param.args.length >= 2 && param.args[1] instanceof Integer) {
                    int mode = (Integer) param.args[1];
                    if (mode != sBarMode) {
                        sBarMode = mode;
                        refreshVisibility();
                    }
                }
            }
        });

        Class<?> lightBar = loader.loadClass("com.android.systemui.statusbar.phone.LightBarControllerImpl");
        Field modeField = lightBar.getDeclaredField("mStatusBarMode");
        modeField.setAccessible(true);
        Method isLightMethod = lightBar.getDeclaredMethod("isLight", int.class, int.class, int.class);
        isLightMethod.setAccessible(true);
        Class<?> appearanceRegionCls = loader.loadClass("com.android.internal.view.AppearanceRegion");
        Method getAppearance = appearanceRegionCls.getMethod("getAppearance");

        XposedBridge.hookAllMethods(lightBar, "updateStatus", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (param.args.length == 0 || param.args[0] == null) return;
                try {
                    Object[] regions = (Object[]) param.args[0];
                    int mode = modeField.getInt(param.thisObject);
                    boolean anyLight = false;
                    for (Object region : regions) {
                        if (region == null) continue;
                        int app = (Integer) getAppearance.invoke(region);
                        if (Boolean.TRUE.equals(isLightMethod.invoke(null, app, mode, 8))) {
                            anyLight = true;
                            break;
                        }
                    }
                    if (sDarkIcons != anyLight) {
                        sDarkIcons = anyLight;
                        if (sBlurView != null) {
                            sBlurView.onScrimThemeChanged();
                        }
                    }
                } catch (Throwable ignored) {}
            }
        });
    }

    private static void hookDozeAmount(ClassLoader loader) {
        try {
            Class<?> ssc = loader.loadClass("com.android.systemui.statusbar.StatusBarStateControllerImpl");
            XposedBridge.hookAllMethods(ssc, "setDozeAmountInternal", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (param.args.length > 0 && param.args[0] instanceof Float) {
                        float prev = sDozeAmount;
                        sDozeAmount = (Float) param.args[0];
                        if ((prev <= 0.02f) != (sDozeAmount <= 0.02f)) {
                            refreshVisibility();
                        }
                    }
                }
            });
        } catch (Throwable ignored) {}
    }

    private static void hookDumpState(ClassLoader loader) {
        try {
            Class<?> ex = loader.loadClass("com.nothing.systemui.statusbar.StatusBarWindowControllerEx");
            XposedBridge.hookAllMethods(ex, "dump", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (param.args.length > 0 && param.args[0] instanceof PrintWriter) {
                        PrintWriter pw = (PrintWriter) param.args[0];
                        BlurStripView bv = sBlurView;
                        View pb = sPhoneStatusBarView;
                        pw.println("  NothingGlassStatusBarBlur: should="
                                + (bv != null && shouldShowBlur(bv.getContext()))
                                + " winShow=" + sWindowShowing
                                + " unlocked=" + XposedInit.isStatusBarUnlockedAwake()
                                + " doze=" + sDozeAmount
                                + " shade=" + sShadeExpansion
                                + " mode=" + sBarMode
                                + " launch=" + sLaunchAnimRunning
                                + " psbvVis=" + (pb != null ? pb.getVisibility() : -1)
                                + " animVis=" + sAnimatedVisibility
                                + " targetVis=" + sTargetVisibility
                                + " view=" + (bv != null ? (bv.getVisibility() + " " + bv.getWidth() + "x" + bv.getHeight()
                                + " init=" + bv.drawablesInitialized + " draws=" + bv.drawCount) : "null"));
                    }
                }
            });
        } catch (Throwable ignored) {}
    }

    private static void ensureBlurView(ViewGroup root) {
        View existing = root.findViewWithTag(BLUR_VIEW_TAG);
        if (existing instanceof BlurStripView) {
            sBlurView = (BlurStripView) existing;
            syncBlurViewHeight(root.getContext());
            return;
        }
        BlurStripView blurView = new BlurStripView(root.getContext());
        blurView.setTag(BLUR_VIEW_TAG);
        blurView.setClickable(false);
        blurView.setFocusable(false);
        blurView.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        blurView.setVisibility(View.GONE);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                computeBlurViewHeightPx(root.getContext()),
                Gravity.TOP);
        root.addView(blurView, 0, lp);
        sBlurView = blurView;
    }

    private static void syncBlurViewHeight(Context ctx) {
        BlurStripView view = sBlurView;
        if (view == null || ctx == null) return;
        int targetH = computeBlurViewHeightPx(ctx);
        ViewGroup.LayoutParams lp = view.getLayoutParams();
        if (lp != null && lp.height != targetH) {
            lp.height = targetH;
            view.setLayoutParams(lp);
        }
    }

    private static int computeBlurViewHeightPx(Context ctx) {
        int extra = sFadeExtraPx > 0 ? sFadeExtraPx : computeExtraFadePx(ctx);
        int barH = sBarHeightPx;
        if (barH <= 0 && ctx != null) {
            int resId = ctx.getResources().getIdentifier("status_bar_height", "dimen", "android");
            if (resId > 0) {
                barH = ctx.getResources().getDimensionPixelSize(resId);
            }
        }
        if (barH <= 0 && ctx != null) {
            barH = Math.round(48f * ctx.getResources().getDisplayMetrics().density);
        }
        return Math.max(1, barH + extra);
    }

    private static boolean shouldShowBlur(Context ctx) {
        if (!sBlurReflectionReady || ctx == null) return false;
        if (!PanelGlassHooks.isSystemBlurEnabled(ctx)) return false;
        if (!XposedInit.isStatusBarUnlockedAwake()) return false;
        if (sDozeAmount > 0.02f) return false;
        if (!sWindowShowing || sLaunchAnimRunning) return false;
        if (sPhoneStatusBarView != null && sPhoneStatusBarView.getVisibility() != View.VISIBLE) return false;
        return sBarMode == MODE_TRANSPARENT
                || sBarMode == MODE_SEMI_TRANSPARENT
                || sBarMode == MODE_TRANSLUCENT
                || sBarMode == MODE_LIGHTS_OUT_TRANSPARENT;
    }

    private static void snapHidden() {
        runOnMain(() -> {
            if (sVisibilityAnimator != null) {
                sVisibilityAnimator.cancel();
                sVisibilityAnimator = null;
            }
            sAnimatedVisibility = 0f;
            sTargetVisibility = 0f;
            BlurStripView view = sBlurView;
            if (view != null) {
                view.clearAllBlurs();
                view.setVisibility(View.GONE);
            }
        });
    }

    private static void refreshVisibility() {
        runOnMain(() -> {
            BlurStripView view = sBlurView;
            if (view == null) return;
            float target = shouldShowBlur(view.getContext()) ? 1f : 0f;
            if (Math.abs(target - sTargetVisibility) < 0.001f) {
                syncViewVisibilityState(view, target > 0f);
                if (view.getVisibility() == View.VISIBLE) {
                    view.invalidate();
                }
                return;
            }
            sTargetVisibility = target;
            if (sVisibilityAnimator != null) {
                sVisibilityAnimator.cancel();
                sVisibilityAnimator = null;
            }
            float start = sAnimatedVisibility;
            if (Math.abs(start - target) < 0.01f || computeShadeFade(sShadeExpansion) <= 0.004f) {
                sAnimatedVisibility = target;
                syncViewVisibilityState(view, target > 0f);
                if (view.getVisibility() == View.VISIBLE) {
                    view.invalidate();
                }
                return;
            }
            boolean keepVisible = target > 0f && computeShadeFade(sShadeExpansion) > 0.004f;
            if (keepVisible && view.getVisibility() != View.VISIBLE) {
                view.setVisibility(View.VISIBLE);
            }
            ValueAnimator anim = ValueAnimator.ofFloat(start, target);
            anim.setDuration(target > start ? FADE_IN_MS : FADE_OUT_MS);
            anim.setInterpolator(new DecelerateInterpolator());
            anim.addUpdateListener(a -> {
                sAnimatedVisibility = (Float) a.getAnimatedValue();
                BlurStripView current = sBlurView;
                if (current != null) {
                    syncViewVisibilityState(current, sTargetVisibility > 0f);
                    if (current.getVisibility() == View.VISIBLE) {
                        current.invalidate();
                    }
                }
            });
            anim.addListener(new AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(Animator animation) {
                    if (sVisibilityAnimator == animation) {
                        sVisibilityAnimator = null;
                    }
                    BlurStripView current = sBlurView;
                    if (current != null) {
                        syncViewVisibilityState(current, false);
                    }
                }
            });
            sVisibilityAnimator = anim;
            anim.start();
        });
    }

    private static void syncViewVisibilityState(BlurStripView view, boolean showingTransition) {
        float shadeFade = computeShadeFade(sShadeExpansion);
        if (shadeFade <= 0.004f || (!showingTransition && effectiveVisibility() <= 0.004f)) {
            view.clearAllBlurs();
            if (view.getVisibility() != View.GONE) {
                view.setVisibility(View.GONE);
            }
        } else if (view.getVisibility() != View.VISIBLE) {
            view.setVisibility(View.VISIBLE);
        }
    }

    private static void runOnMain(Runnable action) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            action.run();
        } else {
            if (sMainHandler == null) {
                sMainHandler = new Handler(Looper.getMainLooper());
            }
            sMainHandler.post(action);
        }
    }

    private static boolean isDefaultDisplay(Context ctx) {
        if (ctx == null) return false;
        try {
            Display display = ctx.getDisplay();
            return display == null || display.getDisplayId() == 0;
        } catch (Throwable t) {
            return true;
        }
    }

    private static int computeExtraFadePx(Context ctx) {
        if (ctx == null) return 0;
        return Math.round(EXTRA_FADE_DP * ctx.getResources().getDisplayMetrics().density);
    }

    private static float computeShadeFade(float shadeExpansion) {
        return 1f - Math.max(0f, Math.min(1f, shadeExpansion / 0.12f));
    }

    private static float effectiveVisibility() {
        return Math.max(0f, Math.min(1f, sAnimatedVisibility * computeShadeFade(sShadeExpansion)));
    }

    private static float smoothRampWeight(float t) {
        float slope = 1f / (1f - RAMP_CORNER);
        float progress;
        if (t < RAMP_CORNER) {
            progress = 0.5f * slope * t * t / RAMP_CORNER;
        } else if (t <= 1f - RAMP_CORNER) {
            progress = slope * (t - 0.5f * RAMP_CORNER);
        } else {
            float u = 1f - t;
            progress = 1f - 0.5f * slope * u * u / RAMP_CORNER;
        }
        return (float) Math.pow(Math.max(0f, Math.min(1f, 1f - progress)), 0.85);
    }

    private static final class BlurStripView extends View {
        private final Drawable[] strips = new Drawable[TOTAL_STRIPS];
        private final int[] lastAlpha = new int[TOTAL_STRIPS];
        private final boolean[] lastVisible = new boolean[TOTAL_STRIPS];
        private final int[] lastTop = new int[TOTAL_STRIPS];
        private final int[] lastBottom = new int[TOTAL_STRIPS];
        private final int[] lastRadius = new int[TOTAL_STRIPS];
        private final float[] stripWeights = new float[TOTAL_STRIPS];
        private final Paint scrimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        private int lastWidth = -1;
        private int lastHeight = -1;
        private int lastBarHeight = -1;
        private boolean lastDarkIcons;
        private boolean shaderReady;
        volatile boolean drawablesInitialized;
        volatile int drawCount;
        private boolean loggedOnce;

        BlurStripView(Context context) {
            super(context);
            stripWeights[0] = 1f;
            for (int i = 0; i < FEATHER_STRIPS; i++) {
                stripWeights[1 + i] = smoothRampWeight((i + 0.5f) / FEATHER_STRIPS);
            }
            for (int i = 0; i < TOTAL_STRIPS; i++) {
                lastAlpha[i] = -1;
                lastTop[i] = -1;
                lastBottom[i] = -1;
                lastRadius[i] = -1;
            }
        }

        @Override
        public boolean hasOverlappingRendering() {
            return false;
        }

        void onGeometryChanged() {
            shaderReady = false;
            invalidate();
        }

        void onScrimThemeChanged() {
            shaderReady = false;
            if (getVisibility() == View.VISIBLE) {
                invalidate();
            }
        }

        void clearAllBlurs() {
            for (int i = 0; i < TOTAL_STRIPS; i++) {
                Drawable d = strips[i];
                if (d == null) continue;
                if (lastRadius[i] != 0) {
                    try { sSetBlurRadius.invoke(d, 0); } catch (Throwable ignored) {}
                    lastRadius[i] = 0;
                }
                if (lastAlpha[i] != 0) {
                    d.setAlpha(0);
                    lastAlpha[i] = 0;
                }
                if (lastVisible[i]) {
                    d.setVisible(false, false);
                    lastVisible[i] = false;
                }
            }
        }

        private void ensureDrawables() {
            if (drawablesInitialized || !sBlurReflectionReady) return;
            try {
                Object vri = sGetViewRootImpl.invoke(this);
                if (vri == null) return;
                for (int i = 0; i < TOTAL_STRIPS; i++) {
                    Drawable d = (Drawable) sCreateBackgroundBlurDrawable.invoke(vri);
                    if (d != null) {
                        try { sSetCornerRadius.invoke(d, 0f); } catch (Throwable ignored) {}
                        strips[i] = d;
                    }
                }
                drawablesInitialized = true;
            } catch (Throwable t) {
                Log.w(TAG, "Failed creating status bar blur drawables", t);
            }
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            ensureDrawables();
        }

        @Override
        protected void onDetachedFromWindow() {
            clearAllBlurs();
            super.onDetachedFromWindow();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int width = getWidth();
            int height = getHeight();
            if (width <= 0 || height <= 0) return;

            float visibility = effectiveVisibility();
            if (visibility <= 0.004f) {
                clearAllBlurs();
                return;
            }

            ensureDrawables();
            if (!drawablesInitialized) return;

            float density = getResources().getDisplayMetrics().density;
            int barHeight = sBarHeightPx > 0 ? sBarHeightPx : Math.max(1, height - sFadeExtraPx);
            barHeight = Math.min(height, barHeight);
            int fadeStart = Math.max(0, Math.min(height - 1, Math.round(barHeight * SOLID_HEIGHT_FRACTION)));
            int featherSpan = Math.max(1, height - fadeStart);
            int targetRadius = Math.max(6, Math.round(BLUR_RADIUS_DP * density));

            boolean sizeChanged = (width != lastWidth || height != lastHeight || barHeight != lastBarHeight);
            for (int i = 0; i < TOTAL_STRIPS; i++) {
                Drawable d = strips[i];
                if (d == null) continue;

                int top = (i == 0) ? 0 : fadeStart + Math.round(featherSpan * ((i - 1) / (float) FEATHER_STRIPS));
                int bottom = (i == 0) ? fadeStart : fadeStart + Math.round(featherSpan * (i / (float) FEATHER_STRIPS));
                int alpha255 = Math.max(0, Math.min(255, Math.round(255f * visibility * stripWeights[i])));

                if (bottom <= top || alpha255 <= 0) {
                    if (lastAlpha[i] != 0) {
                        d.setAlpha(0);
                        lastAlpha[i] = 0;
                    }
                    if (lastVisible[i]) {
                        d.setVisible(false, false);
                        lastVisible[i] = false;
                    }
                    continue;
                }

                if (lastRadius[i] != targetRadius) {
                    try { sSetBlurRadius.invoke(d, targetRadius); } catch (Throwable ignored) {}
                    lastRadius[i] = targetRadius;
                }
                if (sizeChanged || lastTop[i] != top || lastBottom[i] != bottom) {
                    d.setBounds(0, top, width, bottom);
                    lastTop[i] = top;
                    lastBottom[i] = bottom;
                }
                if (lastAlpha[i] != alpha255) {
                    d.setAlpha(alpha255);
                    lastAlpha[i] = alpha255;
                }
                if (!lastVisible[i]) {
                    d.setVisible(true, false);
                    lastVisible[i] = true;
                }
                d.draw(canvas);
            }

            if (!shaderReady || sizeChanged || lastDarkIcons != sDarkIcons) {
                int c0 = sDarkIcons ? 0x12ffffff : 0x1a000000;
                int c1 = sDarkIcons ? 0x0effffff : 0x15000000;
                int c2 = sDarkIcons ? 0x08ffffff : 0x0c000000;
                int c3 = sDarkIcons ? 0x03ffffff : 0x04000000;
                float p1 = fadeStart / (float) height;
                float span = 1f - p1;
                scrimPaint.setShader(new LinearGradient(
                        0f, 0f, 0f, height,
                        new int[] { c0, c1, c2, c3, 0x00000000 },
                        new float[] { 0f, p1, p1 + 0.35f * span, p1 + 0.72f * span, 1f },
                        Shader.TileMode.CLAMP));
                lastWidth = width;
                lastHeight = height;
                lastBarHeight = barHeight;
                lastDarkIcons = sDarkIcons;
                shaderReady = true;
            }
            scrimPaint.setAlpha(Math.round(255f * visibility));
            canvas.drawRect(0f, 0f, width, height, scrimPaint);
            drawCount++;

            if (!loggedOnce) {
                loggedOnce = true;
                Log.i(TAG, "Status bar blur rendered: " + width + "x" + height
                        + " (bar=" + barHeight + "px, fadeStart=" + fadeStart + "px, radius="
                        + targetRadius + "px, strips=" + TOTAL_STRIPS + ")");
            }
        }
    }
}
