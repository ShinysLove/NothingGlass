package com.nothing.mediasheet;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

final class MediaSheetHooks {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ThreadLocal<Boolean> BYPASS_INTERCEPT = new ThreadLocal<>();
    private static WeakReference<MediaSheetDialog> sActiveDialog = new WeakReference<>(null);
    private static Object sUnitInstance;
    private static long sLastOpenMs;

    private MediaSheetHooks() {}

    static void install(ClassLoader loader) {
        try {
            sUnitInstance = loader.loadClass("kotlin.Unit").getField("INSTANCE").get(null);
        } catch (Throwable t) {
            Log.e(XposedInit.TAG, "Failed to resolve kotlin.Unit", t);
            return;
        }

        try {
            Class<?> mediaKt = loader.loadClass("com.android.systemui.media.remedia.ui.compose.MediaKt");
            deoptimize(mediaKt,
                    "CompactCardForeground",
                    "CompactCardForeground$lambda$119",
                    "CardForegroundContent",
                    "CardForeground",
                    "Card");

            Class<?> cardVmCls = loader.loadClass("com.android.systemui.media.remedia.ui.viewmodel.MediaCardViewModel");
            Class<?> expandableCls = loader.loadClass("com.android.systemui.animation.Expandable");

            int hooked = 0;
            hooked += hookClickLambda(mediaKt, "CompactCardForeground$lambda$111$lambda$110", cardVmCls, expandableCls, false, true);
            hooked += hookClickLambda(mediaKt, "CardForegroundContent$lambda$73$lambda$72", cardVmCls, expandableCls, true, false);

            if (hooked == 0) {
                Log.w(XposedInit.TAG, "No exact media click lambdas matched, falling back to name scan");
                for (Method m : mediaKt.getDeclaredMethods()) {
                    String n = m.getName();
                    if (n.contains("CompactCardForeground$lambda$") || n.contains("CardForegroundContent$lambda$")) {
                        Class<?>[] pts = m.getParameterTypes();
                        if (pts.length == 2 && pts[0].equals(cardVmCls) && pts[1].equals(expandableCls)) {
                            boolean checkLock = n.contains("CardForegroundContent");
                            boolean isCompact = n.contains("CompactCardForeground");
                            hookMethodSafe(m, checkLock, isCompact);
                            hooked++;
                        }
                    }
                }
            }

            Log.i(XposedInit.TAG, "Media click hooks installed: " + hooked);
        } catch (Throwable t) {
            Log.e(XposedInit.TAG, "Failed to install media sheet hooks", t);
        }
    }

    private static int hookClickLambda(Class<?> mediaKt, String name, Class<?> cardVmCls,
            Class<?> expandableCls, boolean skipOnLockscreen, boolean isCompactCard) {
        try {
            Method m = mediaKt.getDeclaredMethod(name, cardVmCls, expandableCls);
            hookMethodSafe(m, skipOnLockscreen, isCompactCard);
            return 1;
        } catch (NoSuchMethodException e) {
            return 0;
        }
    }

    private static void hookMethodSafe(Method method, boolean skipOnLockscreen, boolean isCompactCard) {
        XposedBridge.hookMethod(method, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (Boolean.TRUE.equals(BYPASS_INTERCEPT.get())) return;
                if (param.args == null || param.args.length < 2 || param.args[0] == null) return;
                long now = android.os.SystemClock.uptimeMillis();
                if (now - sLastOpenMs < 220L) {
                    param.setResult(sUnitInstance);
                    return;
                }

                MediaSessionSnapshot snap = MediaSessionSnapshot.fromCardViewModel(
                        param.args[0], param.args[1], isCompactCard);
                if (snap == null || snap.context == null) return;
                if (skipOnLockscreen && snap.isOnLockscreen) return;

                sLastOpenMs = now;
                param.setResult(sUnitInstance);
                MAIN.post(() -> showDialog(snap));
            }
        });
    }

    private static void showDialog(MediaSessionSnapshot snap) {
        try {
            MediaSheetDialog existing = sActiveDialog.get();
            if (existing != null && existing.isShowing()) {
                existing.dismissImmediate();
            }
            Context uiCtx = snap.context;
            MediaSheetDialog dialog = new MediaSheetDialog(uiCtx, snap);
            sActiveDialog = new WeakReference<>(dialog);
            dialog.show();
        } catch (Throwable t) {
            Log.e(XposedInit.TAG, "Failed to present MediaSheetDialog, falling back to app launch", t);
            snap.openTargetApp();
        }
    }

    static void runBypassingIntercept(Runnable r) {
        Boolean prev = BYPASS_INTERCEPT.get();
        BYPASS_INTERCEPT.set(Boolean.TRUE);
        try {
            r.run();
        } finally {
            if (prev == null) BYPASS_INTERCEPT.remove();
            else BYPASS_INTERCEPT.set(prev);
        }
    }

    private static void deoptimize(Class<?> cls, String... names) {
        for (Method m : cls.getDeclaredMethods()) {
            for (String n : names) {
                if (m.getName().equals(n)) {
                    try {
                        XposedBridge.deoptimizeMethod(m);
                    } catch (Throwable ignored) {}
                    break;
                }
            }
        }
    }
}
