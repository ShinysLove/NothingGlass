package com.nothing.blurshortcuts;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;
import android.util.Log;
import android.view.WindowManager;

import java.lang.reflect.Field;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.WeakHashMap;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/** Styles both shade layouts while SystemUI owns their background blur and transitions. */
final class PanelGlassHooks {
    private static final String TAG = "NothingBlurPanels";
    private static final ThreadLocal<Object> tileBorder = new ThreadLocal<>();
    private static volatile Context shadeContext;
    private static volatile boolean notificationTransparencyEnabled;
    private static volatile Boolean crossWindowBlurEnabled;
    private static volatile WindowManager cachedWindowManager;
    private static volatile boolean blurListenerRegistered;
    private static boolean shadeAvailable;

    private PanelGlassHooks() {}

    static void install(ClassLoader loader) {
        try {
            loader.loadClass("com.android.systemui.shade.ui.ShadeColors");
        } catch (ClassNotFoundException exception) {
            Log.i(TAG, "Nothing OS shade colors unavailable");
            return;
        }
        shadeAvailable = true;

        try {
            ShadeDepthHooks.install(loader);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError exception) {
            Log.w(TAG, "Shade depth hooks unavailable", exception);
        }

        try {
            enableNativeShadeBlur(loader);
            Class<?> colors = loader.loadClass("com.android.systemui.shade.ui.ShadeColors");
            hookPanelTint(colors.getDeclaredMethod("shadePanel", Context.class, boolean.class, boolean.class), 110, 128);
            hookPanelTint(colors.getDeclaredMethod("notificationScrim", Context.class, boolean.class), 106, 137);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError exception) {
            Log.w(TAG, "Shared shade tint hooks unavailable", exception);
        }

        try {
            installUnifiedShadeHooks(loader);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError exception) {
            Log.w(TAG, "Unified shade hooks unavailable", exception);
        }

        try {
            hookTransparency(loader.loadClass(
                    "com.android.systemui.notifications.ui.viewmodel.NotificationsShadeOverlayContentViewModel"), true);
            hookTransparency(loader.loadClass(
                    "com.android.systemui.qs.ui.viewmodel.QuickSettingsShadeOverlayContentViewModel"), false);
            Class<?> overlayColors = loader.loadClass("com.android.systemui.shade.ui.composable.OverlayShade$Colors");
            Class<?> composer = loader.loadClass("androidx.compose.runtime.Composer");
            Class<?> overlay = loader.loadClass("com.android.systemui.shade.ui.composable.OverlayShadeKt");
            for (Method method : overlay.getDeclaredMethods()) {
                if (method.getName().equals("OverlayShadeBackdrop") || method.getName().equals("Panel")) {
                    XposedBridge.deoptimizeMethod(method);
                }
            }
            Class<?> scrim = loader.loadClass("com.android.systemui.shade.ui.composable.OverlayScrimKt");
            for (Method method : scrim.getDeclaredMethods()) {
                if (method.getName().equals("OverlayScrim")) XposedBridge.deoptimizeMethod(method);
            }
            hookComposeBackground(overlayColors.getDeclaredMethod("getScrimBackground",
                    composer, int.class), 28, 36);
            hookComposeBackground(overlayColors.getDeclaredMethod("panelBackground-XeAY9LY",
                    boolean.class, composer, int.class), 94, 105);
            hookComposeBackground(overlayColors.getDeclaredMethod("panelBackgroundOpaque-XeAY9LY",
                    boolean.class, composer, int.class), 38, 44);
            Log.i(TAG, "Separate shade panel tint hooks installed");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError exception) {
            Log.w(TAG, "Separate shade panel tint hooks unavailable", exception);
        }

        try {
            installTileGlass(loader);
            Log.i(TAG, "Quick Settings Compose tile hooks installed");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError exception) {
            Log.w(TAG, "Compose tile hooks unavailable", exception);
        }

        PanelControlGlass.install(loader);
        WidgetGlassHooks.install(loader);
        ExtendedGlassHooks.install(loader);
        DialogGlassHooks.install(loader);
        try {
            QuickSettingsEdgeBlur.install(loader);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError exception) {
            Log.w(TAG, "Quick Settings edge blur unavailable", exception);
        }
        try {
            QuickSettingsEdgeBlur.installTopEdge(loader);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError exception) {
            Log.w(TAG, "Quick Settings top edge blur unavailable", exception);
        }
        try {
            NotificationShadeMotion.install(loader);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError exception) {
            Log.w(TAG, "Notification shade motion unavailable", exception);
        }
        ShadeEntranceAnimations.install(loader);
        StatusBarBlurHooks.install(loader);
    }

    private static void enableNativeShadeBlur(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> flags = loader.loadClass("com.android.systemui.Flags");
        // SystemUI still checks hardware support, blur availability and lockscreen transitions.
        XposedBridge.hookMethod(flags.getDeclaredMethod("notificationShadeBlur"), new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                param.setResult(true);
            }
        });
    }

    private static void installUnifiedShadeHooks(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> colors = loader.loadClass("com.android.systemui.shade.ui.ShadeColors");
        hookPanelTint(colors.getDeclaredMethod("classicShadeNotificationScrimBg",
                Context.class, boolean.class, boolean.class), 83, 108);

        Class<?> blurInteractor = loader.loadClass(
                "com.android.systemui.window.domain.interactor.WindowRootViewBlurInteractor");
        hookSceneTransparency(loader.loadClass("com.android.systemui.shade.ui.viewmodel.ShadeSceneContentViewModel"),
                blurInteractor);
        hookSceneTransparency(loader.loadClass("com.android.systemui.qs.ui.viewmodel.QuickSettingsSceneContentViewModel"),
                blurInteractor);

        // These Compose renderers can otherwise retain inlined copies of the stock colors and getter.
        deoptimize(loader.loadClass("com.android.systemui.shade.ui.composable.ShadeSceneKt"),
                "ShadeScene", "SingleShade", "SplitShade");
        deoptimize(loader.loadClass("com.android.systemui.qs.ui.composable.QuickSettingsSceneKt"), "QuickSettingsScene");
        deoptimize(loader.loadClass("com.android.systemui.shade.ui.composable.ShadePanelScrimKt"),
                "ShadePanelScrim", "scrimColor");
        Log.i(TAG, "Unified shade translucency hooks installed");
    }

    private static void hookSceneTransparency(Class<?> model, Class<?> blurInteractor)
            throws ReflectiveOperationException {
        Method blurState = blurInteractor.getMethod("isBlurCurrentlySupported");
        Method stateValue = blurState.getReturnType().getMethod("getValue");
        Map<Object, Object> blurSupport = new WeakHashMap<>();
        for (Constructor<?> constructor : model.getDeclaredConstructors()) {
            Class<?>[] parameters = constructor.getParameterTypes();
            for (int index = 0; index < parameters.length; index++) {
                if (parameters[index] != blurInteractor) continue;
                int interactorArg = index;
                XposedBridge.hookMethod(constructor, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws ReflectiveOperationException {
                        if (param.getThrowable() != null) return;
                        Object state = blurState.invoke(param.args[interactorArg]);
                        synchronized (blurSupport) {
                            blurSupport.put(param.thisObject, state);
                        }
                    }
                });
                break;
            }
        }
        XposedBridge.hookMethod(model.getDeclaredMethod("isTransparencyEnabled"), new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) throws ReflectiveOperationException {
                if (!(param.getResult() instanceof Boolean)) return;
                Object state;
                synchronized (blurSupport) {
                    state = blurSupport.get(param.thisObject);
                }
                if (state == null) return;
                boolean supported = Boolean.TRUE.equals(stateValue.invoke(state));
                notificationTransparencyEnabled = supported;
                if (supported) param.setResult(true);
            }
        });
    }

    static void deoptimize(Class<?> type, String... names) {
        for (Method method : type.getDeclaredMethods()) {
            for (String name : names) {
                if (method.getName().equals(name)) {
                    XposedBridge.deoptimizeMethod(method);
                    break;
                }
            }
        }
    }

    private static void hookTransparency(Class<?> viewModel, boolean notifications) throws ReflectiveOperationException {
        Field blurInteractor = viewModel.getDeclaredField("windowRootViewBlurInteractor");
        blurInteractor.setAccessible(true);
        Method blurState = blurInteractor.getType().getMethod("isBlurCurrentlySupported");
        Method stateValue = blurState.getReturnType().getMethod("getValue");
        XposedBridge.hookMethod(viewModel.getDeclaredMethod("isTransparencyEnabled"), new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) throws ReflectiveOperationException {
                if (!(param.getResult() instanceof Boolean)) return;
                Object interactor = blurInteractor.get(param.thisObject);
                Object state = blurState.invoke(interactor);
                boolean supported = Boolean.TRUE.equals(stateValue.invoke(state));
                if (notifications) notificationTransparencyEnabled = supported;
                if (supported) param.setResult(true);
            }
        });
    }

    private static void hookComposeBackground(Method method, int darkAlpha, int lightAlpha) {
        XposedBridge.hookMethod(method, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (!(param.getResult() instanceof Long) || !isSystemBlurEnabled(shadeContext)) return;
                long packed = (Long) param.getResult();
                if ((packed & 0xffffffffL) != 0L) return;
                boolean dark = isDark(shadeContext);
                long alpha = Math.min(packed >>> 56, dark ? darkAlpha : lightAlpha);
                param.setResult((packed & 0x00ffffffffffffffL) | (alpha << 56));
            }
        });
    }

    private static void hookPanelTint(Method method, int darkAlpha, int lightAlpha) {
        XposedBridge.hookMethod(method, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (!(param.getResult() instanceof Integer)) return;
                Context context = (Context) param.args[0];
                boolean transparency = Boolean.TRUE.equals(param.args[1]);
                shadeContext = context.getApplicationContext();
                if (!transparency || !isSystemBlurEnabled(context)) return;

                int color = (Integer) param.getResult();
                boolean dark = isDark(context);
                int maxAlpha = dark ? darkAlpha : lightAlpha;
                param.setResult((color & 0x00ffffff) | (Math.min(Color.alpha(color), maxAlpha) << 24));
            }
        });
    }

    private static boolean isDark(Context context) {
        return (context.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }

    static boolean isNotificationBackdropEnabled(Context context) {
        return notificationTransparencyEnabled && isSystemBlurEnabled(context);
    }

    static Context getShadeContext() {
        return shadeContext;
    }

    static boolean isSystemBlurEnabled(Context context) {
        if (!shadeAvailable || context == null) return false;
        Boolean cached = crossWindowBlurEnabled;
        if (cached != null) return cached;
        WindowManager windows = cachedWindowManager;
        if (windows == null) {
            Context app = context.getApplicationContext();
            windows = (app != null ? app : context).getSystemService(WindowManager.class);
            if (windows == null) return false;
            cachedWindowManager = windows;
        }
        if (!blurListenerRegistered) {
            synchronized (PanelGlassHooks.class) {
                if (!blurListenerRegistered) {
                    blurListenerRegistered = true;
                    try {
                        Context app = context.getApplicationContext();
                        Context listenerCtx = app != null ? app : context;
                        windows.addCrossWindowBlurEnabledListener(listenerCtx.getMainExecutor(),
                                enabled -> crossWindowBlurEnabled = enabled);
                        boolean current = windows.isCrossWindowBlurEnabled();
                        crossWindowBlurEnabled = current;
                        return current;
                    } catch (Throwable ignored) {
                        // Fall back to querying WindowManager directly if listener registration fails.
                    }
                }
            }
        }
        return windows.isCrossWindowBlurEnabled();
    }

    private static void installTileGlass(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> tile = loader.loadClass("com.nothing.systemui.qs.workspace.workspace.QSTileOuterShellKt");
        Class<?> controller = loader.loadClass("com.android.compose.animation.ExpandableControllerKt");
        Class<?> borderFactory = loader.loadClass("androidx.compose.foundation.BorderStrokeKt");
        Class<?> modifier = loader.loadClass("androidx.compose.ui.Modifier");
        Class<?> composer = loader.loadClass("androidx.compose.runtime.Composer");
        Class<?> function0 = loader.loadClass("kotlin.jvm.functions.Function0");
        Class<?> function1 = loader.loadClass("kotlin.jvm.functions.Function1");
        Class<?> function5 = loader.loadClass("kotlin.jvm.functions.Function5");
        Class<?> tileSize = loader.loadClass("com.nothing.systemui.qs.workspace.workspace.TileSize");
        Class<?> shape = loader.loadClass("androidx.compose.ui.graphics.Shape");
        Class<?> borderStroke = loader.loadClass("androidx.compose.foundation.BorderStroke");
        Class<?> factory = loader.loadClass("com.android.systemui.animation.ComposableControllerFactory");

        Method renderTile = tile.getDeclaredMethod("QSTileOuterShell_nPbWocQ$lambda$29",
                float.class, long.class, modifier, String.class, String.class, Boolean.class,
                boolean.class, function0, function1, function1, float.class, float.class,
                tileSize, function5, composer, int.class);
        Method rememberController = controller.getDeclaredMethod("rememberExpandableController-T042LqI",
                function0, shape, long.class, borderStroke, factory, composer, int.class, int.class);
        Method makeBorder = borderFactory.getDeclaredMethod("BorderStroke-cXLIe8U", float.class, long.class);
        Object borderOnDark = makeBorder.invoke(null, 0.75f, 0x35ffffff00000000L);
        Object borderOnLight = makeBorder.invoke(null, 0.75f, 0x69ffffff00000000L);

        XposedBridge.hookMethod(rememberController, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                Object border = tileBorder.get();
                if (border != null && param.args[3] == null) {
                    param.args[3] = border;
                    // The Kotlin default mask would otherwise replace the supplied border with null.
                    param.args[7] = (Integer) param.args[7] & ~(1 << 3);
                }
            }
        });

        XposedBridge.hookMethod(renderTile, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                param.setObjectExtra("previousTileBorder", tileBorder.get());
                if (!isSystemBlurEnabled(shadeContext)) return;

                long packed = (Long) param.args[1];
                // Compose packs sRGB as ARGB in the upper half of its 64-bit color.
                if ((packed & 0xffffffffL) != 0L) return;
                int color = (int) (packed >>> 32);
                int alpha = Color.alpha(color);
                if (alpha == 0) return;

                boolean light = Color.luminance(color) >= 0.35f;
                int newAlpha = Math.min(alpha, light ? 206 : 166);
                param.args[1] = (packed & 0x00ffffffffffffffL) | ((long) newAlpha << 56);
                tileBorder.set(light ? borderOnLight : borderOnDark);
            }

            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                Object previous = param.getObjectExtra("previousTileBorder");
                if (previous == null) {
                    tileBorder.remove();
                } else {
                    tileBorder.set(previous);
                }
            }
        });
    }
}
