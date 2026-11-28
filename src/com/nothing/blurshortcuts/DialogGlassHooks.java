package com.nothing.blurshortcuts;

import android.app.Dialog;
import android.content.Context;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.DrawableWrapper;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * Applies unified frosted glass (translucent fill + 0.75dp outline) and window blur-behind
 * to SystemUI dialogs (Bluetooth, Internet, Media Output, Power Menu, and SystemUIDialogs).
 */
final class DialogGlassHooks {
    private static final String TAG = "NothingBlurPanels";
    private static final float BLUR_BEHIND_DP = 34.0f;
    private static final float MAX_DIM_AMOUNT = 0.34f;
    private static final long BLUR_ENTER_DURATION_MS = 360L;
    private static final long BLUR_EXIT_DURATION_MS = 180L;
    private static final float STROKE_DP = 0.75f;
    private static final float DEFAULT_CORNER_DP = 28.0f;
    private static final float DEFAULT_ITEM_CORNER_DP = 20.0f;
    private static final int ITEM_DARK_FILL = 0x26ffffff;
    private static final int ITEM_LIGHT_FILL = 0x55ffffff;
    static final int ACTION_DARK_FILL = 0x55000000;
    private static final int ACTION_LIGHT_FILL = 0x1a000000;
    private static final int ACTION_DARK_BORDER = 0x59ffffff;
    private static final int ACTION_LIGHT_BORDER = 0x45000000;
    private static final int POWER_BTN_DARK_FILL = 0x26ffffff;
    private static final int POWER_BTN_DARK_FOCUSED_FILL = 0x42ffffff;
    private static final int POWER_BTN_LIGHT_FILL = 0x55ffffff;
    private static final int POWER_BTN_LIGHT_FOCUSED_FILL = 0x78ffffff;
    private static final int POWER_EMERGENCY_DARK_FILL = 0x8cf55e57;
    private static final int POWER_EMERGENCY_DARK_FOCUSED_FILL = 0xb0f55e57;
    private static final int POWER_EMERGENCY_LIGHT_FILL = 0x99d8372d;
    private static final int POWER_EMERGENCY_LIGHT_FOCUSED_FILL = 0xb8d8372d;
    private static final int POWER_EMERGENCY_DARK_BORDER = 0x66ffffff;

    private static final Set<Dialog> sStyledDialogs =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private static final java.util.Map<Dialog, BlurAnimState> sBlurStates =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final java.util.Map<View, Boolean> sPowerEmergencyIcons =
            Collections.synchronizedMap(new WeakHashMap<>());

    private static volatile boolean sIdsResolved;
    private static int sMediaOutputDialogId;
    private static int sDialogFooterId;
    private static int sGlobalActionsContainerId;
    private static int sBluetoothToggleId;
    private static int sShareWifiButtonId;
    private static int sEthernetLayoutId;
    private static int sMobileNetworkLayoutId;
    private static int sSimOneMobileLayoutId;
    private static int sSimTwoMobileLayoutId;
    private static int sTurnOnWifiLayoutId;
    private static int[] sItemCardIds = new int[0];

    private static final class BlurAnimState {
        android.animation.ValueAnimator animator;
        float progress;
        int targetBlurPx;
        float baseDim;
        boolean enterScheduled;
        boolean started;
        boolean closing;
        boolean isGlobalActions;
    }

    private static Method sGetViewWithBackground;

    private DialogGlassHooks() {}

    static void install(ClassLoader loader) {
        try {
            Class<?> sysDialogCls = loader.loadClass("com.android.systemui.statusbar.phone.SystemUIDialog");
            try {
                sGetViewWithBackground = sysDialogCls.getDeclaredMethod("getViewWithBackground", Dialog.class);
                sGetViewWithBackground.setAccessible(true);
            } catch (Throwable ignored) {}

            XC_MethodHook dialogHook = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (param.thisObject instanceof Dialog) {
                        styleSystemDialog((Dialog) param.thisObject);
                    }
                }
            };
            XposedBridge.hookAllMethods(sysDialogCls, "onCreate", dialogHook);
            XposedBridge.hookAllMethods(sysDialogCls, "onStart", dialogHook);
            XposedBridge.hookAllMethods(sysDialogCls, "onConfigurationChanged", dialogHook);
            XposedBridge.hookAllMethods(sysDialogCls, "refreshBackground", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (param.thisObject instanceof Dialog) {
                        styleSystemDialog((Dialog) param.thisObject);
                    }
                }
            });

            try {
                Class<?> dialogKtCls = loader.loadClass("com.android.systemui.util.DialogKt");
                XposedBridge.hookAllMethods(dialogKtCls, "maybeForceFullscreen", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.args != null && param.args.length > 0 && param.args[0] instanceof Dialog) {
                            styleSystemDialog((Dialog) param.args[0]);
                        }
                    }
                });
            } catch (Throwable ignored) {}

            hookMediaOutputDialog(loader);
            hookGlobalActionsDialog(loader);
            hookInternetDialog(loader);
            hookBluetoothDialog(loader);
            hookDialogDismissUnblur(loader);

            Log.i(TAG, "SystemUI dialog glass and blur-behind hooks installed");
        } catch (Throwable t) {
            Log.w(TAG, "SystemUI dialog hooks unavailable", t);
        }
    }

    private static void hookDialogDismissUnblur(ClassLoader loader) {
        XC_MethodHook clearBlurHook = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (param.thisObject instanceof Dialog) {
                    cleanupDialogBlur((Dialog) param.thisObject);
                }
            }
        };
        try { XposedBridge.hookAllMethods(Dialog.class, "dismiss", clearBlurHook); } catch (Throwable ignored) {}
        try { XposedBridge.hookAllMethods(Dialog.class, "cancel", clearBlurHook); } catch (Throwable ignored) {}

        try {
            Class<?> animDialogCls = loader.loadClass("com.android.systemui.animation.AnimatedDialog");
            Field animDialogField = animDialogCls.getDeclaredField("dialog");
            animDialogField.setAccessible(true);
            XposedBridge.hookAllMethods(animDialogCls, "hideDialogIntoView", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        Object dlg = animDialogField.get(param.thisObject);
                        if (dlg instanceof Dialog) {
                            animateBlurOut((Dialog) dlg);
                        }
                    } catch (Throwable ignored) {}
                }
            });
            XposedBridge.hookAllMethods(animDialogCls, "maybeStartLaunchAnimation", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        Object dlg = animDialogField.get(param.thisObject);
                        if (dlg instanceof Dialog && sStyledDialogs.contains(dlg)) {
                            Dialog dialog = (Dialog) dlg;
                            Window window = dialog.getWindow();
                            BlurAnimState state = sBlurStates.get(dialog);
                            if (window != null && state != null && !state.closing && !state.started) {
                                startBlurAnimator(dialog, window, state, true);
                            }
                        }
                    } catch (Throwable ignored) {}
                }
            });
        } catch (Throwable t) {
            Log.w(TAG, "AnimatedDialog blur transition hook skipped", t);
        }
    }

    private static void hookMediaOutputDialog(ClassLoader loader) {
        try {
            Class<?> mediaOutCls = loader.loadClass("com.android.systemui.media.dialog.MediaOutputDialogDelegate");
            final Field dialogViewField = mediaOutCls.getDeclaredField("mDialogView");
            dialogViewField.setAccessible(true);
            final Field listLayoutField = mediaOutCls.getDeclaredField("mDeviceListLayout");
            listLayoutField.setAccessible(true);
            final Field currentDialogField = mediaOutCls.getDeclaredField("currentDialog");
            currentDialogField.setAccessible(true);

            XposedBridge.hookAllMethods(mediaOutCls, "updateDialogBackgroundColor", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        Object dlgObj = currentDialogField.get(param.thisObject);
                        Context ctx = (dlgObj instanceof Dialog) ? ((Dialog) dlgObj).getContext() : null;
                        if (ctx == null || !PanelGlassHooks.isSystemBlurEnabled(ctx)) return;
                        Object listObj = listLayoutField.get(param.thisObject);
                        if (listObj instanceof View) {
                            ((View) listObj).setBackgroundColor(Color.TRANSPARENT);
                        }
                        Object dialogViewObj = dialogViewField.get(param.thisObject);
                        if (dialogViewObj instanceof View) {
                            View root = (View) dialogViewObj;
                            applyGlassCardBackground(root, ctx, true);
                            styleFooterTransparent(root, ctx);
                        }
                    } catch (Throwable ignored) {}
                }
            });
        } catch (Throwable t) {
            Log.w(TAG, "MediaOutputDialogDelegate hook skipped", t);
        }
    }

    private static void hookGlobalActionsDialog(ClassLoader loader) {
        try {
            Class<?> gaDelegateCls = loader.loadClass(
                    "com.android.systemui.globalactions.GlobalActionsDialogLite$ActionsDialogLiteDelegate");
            XposedBridge.hookAllMethods(gaDelegateCls, "initializeLayout", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (param.args != null && param.args.length > 0 && param.args[0] instanceof Dialog) {
                        Dialog dialog = (Dialog) param.args[0];
                        styleSystemDialog(dialog);
                        Window window = dialog.getWindow();
                        if (window != null && dialog.getContext() != null) {
                            stylePowerMenuButtons(window.getDecorView(), dialog.getContext());
                        }
                    }
                }
            });
            XposedBridge.hookAllMethods(gaDelegateCls, "startAnimation", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.args == null || param.args.length < 2 || !(param.args[0] instanceof Dialog)) return;
                    Dialog dialog = (Dialog) param.args[0];
                    if (!sStyledDialogs.contains(dialog)) return;
                    boolean isEnter = Boolean.TRUE.equals(param.args[1]);
                    if (isEnter) {
                        Window window = dialog.getWindow();
                        BlurAnimState state = sBlurStates.get(dialog);
                        if (window != null && state != null && !state.closing && !state.started) {
                            startBlurAnimator(dialog, window, state, true);
                        }
                    } else {
                        animateBlurOut(dialog);
                    }
                }
            });
        } catch (Throwable t) {
            Log.w(TAG, "GlobalActionsDialogLite delegate hook skipped", t);
        }

        try {
            Class<?> adapterCls = loader.loadClass(
                    "com.android.systemui.globalactions.GlobalActionsDialogLite$MyAdapter");
            Class<?> emergencyCls = loader.loadClass(
                    "com.android.systemui.globalactions.GlobalActionsDialogLite$EmergencyAction");
            java.lang.reflect.Method getItemMethod = adapterCls.getMethod("getItem", int.class);
            XposedBridge.hookAllMethods(adapterCls, "getView", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    Object res = param.getResult();
                    if (!(res instanceof View)) return;
                    View itemView = (View) res;
                    Context ctx = itemView.getContext();
                    if (ctx == null || !PanelGlassHooks.isSystemBlurEnabled(ctx)) return;
                    boolean isEmergency = false;
                    try {
                        Object action = getItemMethod.invoke(param.thisObject, param.args[0]);
                        isEmergency = emergencyCls.isInstance(action);
                    } catch (Throwable ignored) {}
                    stylePowerMenuItem(itemView, isEmergency, ctx);
                }
            });
        } catch (Throwable t) {
            Log.w(TAG, "GlobalActionsDialogLite MyAdapter hook skipped", t);
        }
    }

    private static void hookInternetDialog(ClassLoader loader) {
        try {
            Class<?> inetExCls = loader.loadClass("com.nothing.systemui.qs.dialog.InternetDialogEx");
            XposedBridge.hookAllMethods(inetExCls, "initInternetDialog", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (param.args != null && param.args.length > 1 && param.args[1] instanceof View) {
                        View root = (View) param.args[1];
                        Context ctx = root.getContext();
                        if (PanelGlassHooks.isSystemBlurEnabled(ctx)) {
                            styleInnerItemCards(root, ctx);
                        }
                    }
                }
            });
        } catch (Throwable ignored) {}
    }

    private static void hookBluetoothDialog(ClassLoader loader) {
        try {
            Class<?> btCls = loader.loadClass("com.android.systemui.bluetooth.qsdialog.BluetoothTileDialogDelegate");
            XposedBridge.hookAllMethods(btCls, "onCreate", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (param.args != null && param.args.length > 0 && param.args[0] instanceof Dialog) {
                        styleSystemDialog((Dialog) param.args[0]);
                    }
                }
            });
        } catch (Throwable ignored) {}
    }

    private static void ensureIds(Context ctx) {
        if (sIdsResolved || ctx == null) return;
        Resources res = ctx.getResources();
        String pkg = ctx.getPackageName();
        sMediaOutputDialogId = res.getIdentifier("media_output_dialog", "id", pkg);
        sDialogFooterId = res.getIdentifier("dialog_footer", "id", pkg);
        sGlobalActionsContainerId = res.getIdentifier("global_actions_container", "id", pkg);
        sBluetoothToggleId = res.getIdentifier("bluetooth_toggle_lay", "id", pkg);
        sShareWifiButtonId = res.getIdentifier("share_wifi_button", "id", pkg);
        sEthernetLayoutId = res.getIdentifier("ethernet_layout", "id", pkg);
        sMobileNetworkLayoutId = res.getIdentifier("mobile_network_layout", "id", pkg);
        sSimOneMobileLayoutId = res.getIdentifier("sim_one_mobile_network_layout", "id", pkg);
        sSimTwoMobileLayoutId = res.getIdentifier("sim_two_mobile_network_layout", "id", pkg);
        sTurnOnWifiLayoutId = res.getIdentifier("turn_on_wifi_layout", "id", pkg);
        sItemCardIds = new int[] {
                sBluetoothToggleId,
                sShareWifiButtonId,
                res.getIdentifier("see_all_button", "id", pkg),
                res.getIdentifier("pair_new_device_button", "id", pkg),
                sEthernetLayoutId,
                sMobileNetworkLayoutId,
                sSimOneMobileLayoutId,
                sSimTwoMobileLayoutId,
                sTurnOnWifiLayoutId
        };
        sIdsResolved = true;
    }

    private static void styleSystemDialog(Dialog dialog) {
        if (dialog == null) return;
        Context ctx = dialog.getContext();
        if (ctx == null || !PanelGlassHooks.isSystemBlurEnabled(ctx)) return;
        ensureIds(ctx);

        Window window = dialog.getWindow();
        if (window == null) return;

        applyWindowBlurBehind(dialog, window, ctx);

        View decor = window.getDecorView();
        if (decor == null) return;

        View card = findDialogCardView(dialog, window, decor);
        if (card != null) {
            applyGlassCardBackground(card, ctx, true);
        }
        styleFooterTransparent(decor, ctx);
        styleInnerItemCards(decor, ctx);
        stylePowerMenuButtons(decor, ctx);
    }

    private static boolean isGlobalActionsDecor(View decor) {
        return decor != null && sGlobalActionsContainerId != 0
                && decor.findViewById(sGlobalActionsContainerId) != null;
    }

    private static void applyWindowBlurBehind(Dialog dialog, Window window, Context ctx) {
        if (dialog == null || window == null || ctx == null) return;
        sStyledDialogs.add(dialog);
        WindowManager.LayoutParams lp = window.getAttributes();
        if (lp == null) return;

        float density = ctx.getResources().getDisplayMetrics().density;
        int blurPx = Math.round(BLUR_BEHIND_DP * density);
        View decor = window.getDecorView();
        boolean isGlobalActions = isGlobalActionsDecor(decor);

        if (!android.animation.ValueAnimator.areAnimatorsEnabled()) {
            applyBlurValuesImmediate(window, lp, blurPx, isGlobalActions);
            return;
        }

        BlurAnimState state = sBlurStates.get(dialog);
        if (state == null) {
            state = new BlurAnimState();
            state.baseDim = (lp.dimAmount > 0f) ? Math.min(lp.dimAmount, MAX_DIM_AMOUNT) : MAX_DIM_AMOUNT;
            state.targetBlurPx = blurPx;
            state.isGlobalActions = isGlobalActions;
            sBlurStates.put(dialog, state);
        } else {
            state.targetBlurPx = blurPx;
            if (isGlobalActions) state.isGlobalActions = true;
        }

        if (state.closing) return;

        if (state.animator != null && state.animator.isRunning()) {
            if ((lp.flags & WindowManager.LayoutParams.FLAG_BLUR_BEHIND) == 0) {
                window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND);
            }
            return;
        }

        if (state.started && state.progress >= 1.0f) {
            applyBlurValuesImmediate(window, lp, blurPx, state.isGlobalActions);
            return;
        }

        boolean changed = false;
        if ((lp.flags & WindowManager.LayoutParams.FLAG_BLUR_BEHIND) == 0) {
            window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND);
            lp = window.getAttributes();
        }
        if (lp.getBlurBehindRadius() != 0) {
            lp.setBlurBehindRadius(0);
            changed = true;
        }
        if (!state.isGlobalActions) {
            if (lp.dimAmount > 0f && !state.enterScheduled) {
                state.baseDim = Math.min(lp.dimAmount, MAX_DIM_AMOUNT);
            }
            if (lp.dimAmount != 0f) {
                lp.dimAmount = 0f;
                changed = true;
            }
        } else if ((lp.flags & WindowManager.LayoutParams.FLAG_DIM_BEHIND) != 0
                && lp.dimAmount > MAX_DIM_AMOUNT) {
            lp.dimAmount = MAX_DIM_AMOUNT;
            changed = true;
        }
        if (changed) {
            window.setAttributes(lp);
        }

        scheduleBlurEnter(dialog, window, decor, state);
    }

    private static void applyBlurValuesImmediate(Window window, WindowManager.LayoutParams lp,
            int blurPx, boolean isGlobalActions) {
        boolean changed = false;
        if ((lp.flags & WindowManager.LayoutParams.FLAG_BLUR_BEHIND) == 0) {
            window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND);
            lp = window.getAttributes();
        }
        if (lp.getBlurBehindRadius() != blurPx) {
            lp.setBlurBehindRadius(blurPx);
            changed = true;
        }
        if ((lp.flags & WindowManager.LayoutParams.FLAG_DIM_BEHIND) != 0 && lp.dimAmount > MAX_DIM_AMOUNT) {
            lp.dimAmount = MAX_DIM_AMOUNT;
            changed = true;
        }
        if (changed) {
            window.setAttributes(lp);
        }
    }

    private static void scheduleBlurEnter(Dialog dialog, Window window, View decor, BlurAnimState state) {
        if (state.started || state.closing) return;
        if (decor != null && decor.isAttachedToWindow()) {
            startBlurAnimator(dialog, window, state, true);
            return;
        }
        if (decor == null || state.enterScheduled) return;
        state.enterScheduled = true;
        decor.post(() -> {
            if (state.closing || state.started || sBlurStates.get(dialog) != state || !dialog.isShowing()) {
                return;
            }
            Window w = dialog.getWindow();
            if (w != null) {
                startBlurAnimator(dialog, w, state, true);
            }
        });
    }

    private static void startBlurAnimator(Dialog dialog, Window window, BlurAnimState state, boolean enter) {
        if (state.animator != null) {
            state.animator.cancel();
            state.animator = null;
        }
        if (!enter) {
            state.closing = true;
        } else {
            if (state.closing || state.started) return;
            state.started = true;
        }

        float start = state.progress;
        float end = enter ? 1.0f : 0.0f;
        if (!android.animation.ValueAnimator.areAnimatorsEnabled()
                || Math.abs(end - start) < 0.001f) {
            state.progress = end;
            if (enter) {
                applyBlurFrame(dialog, window, state, 1.0f);
            } else {
                cleanupDialogBlur(dialog);
            }
            return;
        }

        android.animation.ValueAnimator anim = android.animation.ValueAnimator.ofFloat(start, end);
        long baseDur = enter ? BLUR_ENTER_DURATION_MS : BLUR_EXIT_DURATION_MS;
        anim.setDuration(Math.max(50L, Math.round(baseDur * Math.abs(end - start))));
        anim.setInterpolator(enter
                ? new android.view.animation.PathInterpolator(0.42f, 0.0f, 0.25f, 1.0f)
                : new android.view.animation.DecelerateInterpolator(1.2f));
        anim.addUpdateListener(va -> {
            if (sBlurStates.get(dialog) != state || !dialog.isShowing()) {
                va.cancel();
                return;
            }
            float p = (Float) va.getAnimatedValue();
            state.progress = p;
            applyBlurFrame(dialog, window, state, p);
        });
        anim.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(android.animation.Animator animation) {
                if (state.animator == anim) {
                    state.animator = null;
                }
                if (!enter && sBlurStates.get(dialog) == state) {
                    cleanupDialogBlur(dialog);
                }
            }
        });
        state.animator = anim;
        anim.start();
    }

    private static void applyBlurFrame(Dialog dialog, Window window, BlurAnimState state, float progress) {
        try {
            if (window == null || !dialog.isShowing()) return;
            WindowManager.LayoutParams lp = window.getAttributes();
            if (lp == null) return;
            int targetRadius = Math.max(0, Math.round(state.targetBlurPx * progress));
            boolean changed = false;
            if ((lp.flags & WindowManager.LayoutParams.FLAG_BLUR_BEHIND) == 0 && targetRadius > 0) {
                window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND);
                lp = window.getAttributes();
            }
            if (lp.getBlurBehindRadius() != targetRadius) {
                lp.setBlurBehindRadius(targetRadius);
                changed = true;
            }
            if ((lp.flags & WindowManager.LayoutParams.FLAG_DIM_BEHIND) != 0) {
                if (!state.isGlobalActions) {
                    float dim = state.baseDim * progress;
                    if (Math.abs(lp.dimAmount - dim) > 0.002f) {
                        lp.dimAmount = dim;
                        changed = true;
                    }
                } else if (lp.dimAmount > MAX_DIM_AMOUNT) {
                    lp.dimAmount = MAX_DIM_AMOUNT;
                    changed = true;
                }
            }
            if (changed) {
                window.setAttributes(lp);
            }
        } catch (Throwable ignored) {}
    }

    private static void animateBlurOut(Dialog dialog) {
        if (dialog == null) return;
        BlurAnimState state = sBlurStates.get(dialog);
        if (state == null || state.closing) return;
        Window window = dialog.getWindow();
        if (window == null) {
            cleanupDialogBlur(dialog);
            return;
        }
        startBlurAnimator(dialog, window, state, false);
    }

    private static void cleanupDialogBlur(Dialog dialog) {
        if (dialog == null) return;
        BlurAnimState state = sBlurStates.remove(dialog);
        if (state != null) {
            state.closing = true;
            if (state.animator != null) {
                state.animator.cancel();
                state.animator = null;
            }
        }
        if (sStyledDialogs.remove(dialog)) {
            clearWindowBlurBehind(dialog);
        }
    }

    private static void clearWindowBlurBehind(Dialog dialog) {
        if (dialog == null) return;
        Window window = dialog.getWindow();
        if (window == null) return;
        WindowManager.LayoutParams lp = window.getAttributes();
        if (lp == null) return;
        boolean changed = false;
        if ((lp.flags & WindowManager.LayoutParams.FLAG_BLUR_BEHIND) != 0) {
            window.clearFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND);
            lp = window.getAttributes();
            changed = true;
        }
        if (lp != null && lp.getBlurBehindRadius() != 0) {
            lp.setBlurBehindRadius(0);
            changed = true;
        }
        if (changed && lp != null) {
            window.setAttributes(lp);
        }
    }

    private static View findDialogCardView(Dialog dialog, Window window, View decor) {
        if (sMediaOutputDialogId != 0) {
            View mediaOut = decor.findViewById(sMediaOutputDialogId);
            if (mediaOut != null) {
                return mediaOut;
            }
        }
        if (sGlobalActionsContainerId != 0 && decor.findViewById(sGlobalActionsContainerId) != null) {
            return decor.findViewById(android.R.id.list);
        }
        if (sGetViewWithBackground != null) {
            try {
                Object tagged = sGetViewWithBackground.invoke(null, dialog);
                if (tagged instanceof View && tagged != decor) {
                    return (View) tagged;
                }
            } catch (Throwable ignored) {}
        }

        WindowManager.LayoutParams lp = window.getAttributes();
        boolean fullscreenWindow = lp != null
                && lp.width == ViewGroup.LayoutParams.MATCH_PARENT
                && lp.height == ViewGroup.LayoutParams.MATCH_PARENT;
        Drawable bg = decor.getBackground();
        if (!fullscreenWindow && bg != null && !isScrimOrTransparent(bg)) {
            return decor;
        }
        return null;
    }

    private static boolean isScrimOrTransparent(Drawable bg) {
        if (bg == null) return true;
        if (bg.getClass().getName().endsWith("ScrimDrawable")) return true;
        return (bg instanceof ColorDrawable) && (((ColorDrawable) bg).getColor() >>> 24) == 0;
    }

    private static void applyGlassCardBackground(View view, Context ctx, boolean withStroke) {
        if (view == null) return;
        boolean dark = PanelControlGlass.isDark(ctx);
        int fill = dark ? PanelControlGlass.DARK_FILL : PanelControlGlass.LIGHT_FILL;
        int border = dark ? PanelControlGlass.DARK_BORDER : PanelControlGlass.LIGHT_BORDER;
        float density = ctx.getResources().getDisplayMetrics().density;
        int strokePx = withStroke ? Math.max(1, Math.round(STROKE_DP * density)) : 0;
        float fallbackCorner = (withStroke ? DEFAULT_CORNER_DP : DEFAULT_ITEM_CORNER_DP) * density;

        Drawable bg = view.getBackground();
        if (bg != null) {
            bg = bg.mutate();
            GradientDrawable gd = findGradientDrawable(bg);
            if (gd != null) {
                if (gd.getCornerRadius() <= 0f && safeGetCornerRadii(gd) == null) {
                    gd.setCornerRadius(fallbackCorner);
                }
                gd.setColor(fill);
                if (withStroke) {
                    gd.setStroke(strokePx, border);
                }
                view.invalidate();
                return;
            }
        }

        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.RECTANGLE);
        gd.setCornerRadius(fallbackCorner);
        gd.setColor(fill);
        if (withStroke) {
            gd.setStroke(strokePx, border);
        }
        view.setBackground(gd);
    }

    private static void styleInnerItemCards(View root, Context ctx) {
        if (root == null || sItemCardIds.length == 0) return;
        boolean dark = PanelControlGlass.isDark(ctx);
        int itemFill = dark ? ITEM_DARK_FILL : ITEM_LIGHT_FILL;
        int itemBorder = dark ? PanelControlGlass.DARK_BORDER : PanelControlGlass.LIGHT_BORDER;
        int actionFill = dark ? ACTION_DARK_FILL : ACTION_LIGHT_FILL;
        int actionBorder = dark ? ACTION_DARK_BORDER : ACTION_LIGHT_BORDER;
        float density = ctx.getResources().getDisplayMetrics().density;
        int strokePx = Math.max(1, Math.round(STROKE_DP * density));
        float fallbackCorner = DEFAULT_ITEM_CORNER_DP * density;

        for (int id : sItemCardIds) {
            if (id == 0) continue;
            View v = root.findViewById(id);
            if (v == null) continue;
            View target = v;
            if (v.getBackground() == null && v instanceof ViewGroup && ((ViewGroup) v).getChildCount() > 0) {
                View first = ((ViewGroup) v).getChildAt(0);
                if (first instanceof Button && first.getBackground() != null) {
                    target = first;
                }
            }
            Drawable bg = target.getBackground();
            if (bg == null) continue;
            bg = bg.mutate();
            GradientDrawable gd = findGradientDrawable(bg);
            if (gd != null) {
                if (gd.getCornerRadius() <= 0f && safeGetCornerRadii(gd) == null) {
                    gd.setCornerRadius(fallbackCorner);
                }
                boolean isActionBtn = (id == sShareWifiButtonId);
                boolean withStroke = isActionBtn
                        || (id == sBluetoothToggleId)
                        || (id == sEthernetLayoutId)
                        || (id == sMobileNetworkLayoutId)
                        || (id == sSimOneMobileLayoutId)
                        || (id == sSimTwoMobileLayoutId)
                        || (id == sTurnOnWifiLayoutId);
                gd.setColor(isActionBtn ? actionFill : itemFill);
                if (withStroke) {
                    gd.setStroke(strokePx, isActionBtn ? actionBorder : itemBorder);
                }
                target.invalidate();
            }
        }
    }

    private static void stylePowerMenuButtons(View root, Context ctx) {
        if (!isGlobalActionsDecor(root)) return;
        View list = root.findViewById(android.R.id.list);
        if (list != null) {
            stylePowerMenuTree(list, ctx);
        }
    }

    private static void stylePowerMenuTree(View view, Context ctx) {
        if (view == null) return;
        View icon = view.findViewById(android.R.id.icon);
        View msg = view.findViewById(android.R.id.message);
        if (icon instanceof android.widget.ImageView && msg != null) {
            boolean isEmergency = Boolean.TRUE.equals(sPowerEmergencyIcons.get(icon))
                    || icon.getBackgroundTintList() != null;
            stylePowerMenuItem(view, isEmergency, ctx);
            return;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                stylePowerMenuTree(group.getChildAt(i), ctx);
            }
        }
    }

    private static GradientDrawable createGlassOvalDrawable(int fill, int strokePx, int border) {
        GradientDrawable oval = new GradientDrawable();
        oval.setShape(GradientDrawable.OVAL);
        oval.setColor(fill);
        oval.setStroke(strokePx, border);
        return oval;
    }

    private static void stylePowerMenuItem(View itemView, boolean isEmergency, Context ctx) {
        if (itemView == null || ctx == null) return;
        View iconObj = itemView.findViewById(android.R.id.icon);
        if (!(iconObj instanceof android.widget.ImageView)) return;
        android.widget.ImageView iconView = (android.widget.ImageView) iconObj;

        sPowerEmergencyIcons.put(iconView, isEmergency);
        itemView.setBackgroundTintList(null);
        iconView.setBackgroundTintList(null);

        boolean dark = PanelControlGlass.isDark(ctx);
        float density = ctx.getResources().getDisplayMetrics().density;
        int strokePx = Math.max(1, Math.round(STROKE_DP * density));

        int fill;
        int focusedFill;
        int border;
        if (isEmergency) {
            fill = dark ? POWER_EMERGENCY_DARK_FILL : POWER_EMERGENCY_LIGHT_FILL;
            focusedFill = dark ? POWER_EMERGENCY_DARK_FOCUSED_FILL : POWER_EMERGENCY_LIGHT_FOCUSED_FILL;
            border = dark ? POWER_EMERGENCY_DARK_BORDER : PanelControlGlass.LIGHT_BORDER;
            Drawable ic = iconView.getDrawable();
            if (ic != null) {
                ic = ic.mutate();
                ic.setTint(0xffffffff);
                iconView.setImageDrawable(ic);
            }
        } else {
            fill = dark ? POWER_BTN_DARK_FILL : POWER_BTN_LIGHT_FILL;
            focusedFill = dark ? POWER_BTN_DARK_FOCUSED_FILL : POWER_BTN_LIGHT_FOCUSED_FILL;
            border = dark ? PanelControlGlass.DARK_BORDER : PanelControlGlass.LIGHT_BORDER;
        }

        android.graphics.drawable.StateListDrawable sld = new android.graphics.drawable.StateListDrawable();
        sld.addState(new int[] { android.R.attr.state_pressed },
                createGlassOvalDrawable(focusedFill, strokePx, border));
        sld.addState(new int[] { android.R.attr.state_focused },
                createGlassOvalDrawable(focusedFill, strokePx, border));
        sld.addState(new int[0], createGlassOvalDrawable(fill, strokePx, border));

        iconView.setBackground(sld);
        iconView.invalidate();
    }

    private static void styleFooterTransparent(View root, Context ctx) {
        if (sDialogFooterId == 0 || root == null) return;
        View footer = root.findViewById(sDialogFooterId);
        if (footer != null && footer.getBackground() != null) {
            Drawable bg = footer.getBackground().mutate();
            GradientDrawable gd = findGradientDrawable(bg);
            if (gd != null) {
                gd.setColor(Color.TRANSPARENT);
                footer.invalidate();
            } else {
                footer.setBackgroundColor(Color.TRANSPARENT);
            }
        }
    }

    private static GradientDrawable findGradientDrawable(Drawable d) {
        if (d instanceof GradientDrawable) {
            return (GradientDrawable) d;
        }
        if (d instanceof DrawableWrapper) {
            return findGradientDrawable(((DrawableWrapper) d).getDrawable());
        }
        if (d instanceof RippleDrawable) {
            RippleDrawable rd = (RippleDrawable) d;
            for (int i = 0; i < rd.getNumberOfLayers(); i++) {
                GradientDrawable found = findGradientDrawable(rd.getDrawable(i));
                if (found != null) return found;
            }
        } else if (d instanceof LayerDrawable) {
            LayerDrawable ld = (LayerDrawable) d;
            for (int i = 0; i < ld.getNumberOfLayers(); i++) {
                GradientDrawable found = findGradientDrawable(ld.getDrawable(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    private static float[] safeGetCornerRadii(GradientDrawable gd) {
        try {
            return gd.getCornerRadii();
        } catch (Throwable ignored) {
            return null;
        }
    }
}
