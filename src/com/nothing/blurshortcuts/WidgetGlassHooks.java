package com.nothing.blurshortcuts;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.Log;

import java.lang.reflect.Method;
import java.util.List;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

final class WidgetGlassHooks {
    private static final String TAG = "NothingBlurPanels";
    private static final float PLATE_OPACITY = 0.65f;
    private static final int OUTLINE_COLOR = 0x55ffffff;
    private static final float OUTLINE_DP = 0.75f;

    private WidgetGlassHooks() {}

    static void install(ClassLoader loader) {
        try {
            hookBluetoothPlate(loader);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError exception) {
            Log.w(TAG, "Bluetooth widget glass unavailable", exception);
        }
        try {
            hookMediaPlate(loader);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError exception) {
            Log.w(TAG, "Media widget glass unavailable", exception);
        }
    }

    private static void hookBluetoothPlate(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> bluetooth = loader.loadClass(
                "com.nothing.systemui.qs.panels.ui.compose.infinitegrid.NTBluetoothTileCellKt");
        Class<?> drawScope = loader.loadClass("androidx.compose.ui.graphics.drawscope.DrawScope");
        Class<?> drawStyle = loader.loadClass("androidx.compose.ui.graphics.drawscope.DrawStyle");
        Class<?> filter = loader.loadClass("androidx.compose.ui.graphics.ColorFilter");
        Method drawPlate = bluetooth.getDeclaredMethod(
                "BluetoothLargeContent_lKyj8is$lambda$127$lambda$116$lambda$115$lambda$114",
                loader.loadClass("androidx.compose.foundation.pager.PagerState"), List.class,
                loader.loadClass("kotlin.jvm.functions.Function1"), drawScope);
        Method drawRect = drawScope.getDeclaredMethod("drawRect-n-J9OG0$default",
                drawScope, long.class, long.class, long.class, float.class,
                drawStyle, filter, int.class, int.class, Object.class);
        Method getSize = drawScope.getMethod("getSize-NH-jbRc");
        Method getDensity = drawScope.getMethod("getDensity");
        Method getDrawContext = drawScope.getMethod("getDrawContext");
        Method getCanvas = getDrawContext.getReturnType().getMethod("getCanvas");
        Paint outline = new Paint(Paint.ANTI_ALIAS_FLAG);
        outline.setStyle(Paint.Style.STROKE);
        outline.setColor(OUTLINE_COLOR);
        final int[] cachedRadiusId = { -1 };
        final float[] cachedRadiusState = { -1f, 0f }; // [density, radius]

        ThreadLocal<Object> activeScope = new ThreadLocal<>();
        XposedBridge.deoptimizeMethod(drawPlate);
        XposedBridge.hookMethod(drawPlate, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                param.setObjectExtra("previousBluetoothScope", activeScope.get());
                if (PanelGlassHooks.isSystemBlurEnabled(PanelGlassHooks.getShadeContext())) {
                    activeScope.set(param.args[3]);
                }
            }

            @Override
            protected void afterHookedMethod(MethodHookParam param) throws ReflectiveOperationException {
                Object scope = activeScope.get();
                Object previous = param.getObjectExtra("previousBluetoothScope");
                if (previous == null) activeScope.remove();
                else activeScope.set(previous);
                if (scope != param.args[3] || param.getThrowable() != null) return;

                Context context = PanelGlassHooks.getShadeContext();
                if (context == null) return;
                int radiusId = cachedRadiusId[0];
                if (radiusId < 0) {
                    radiusId = context.getResources().getIdentifier(
                            "qs_large_corner_radius", "dimen", context.getPackageName());
                    cachedRadiusId[0] = radiusId;
                }
                Canvas canvas = XposedInit.getNativeCanvas(getCanvas.invoke(getDrawContext.invoke(scope)));
                if (canvas == null) return;
                long size = (Long) getSize.invoke(scope);
                float width = Float.intBitsToFloat((int) (size >>> 32));
                float height = Float.intBitsToFloat((int) size);
                float density = (Float) getDensity.invoke(scope);
                float inset = OUTLINE_DP * density / 2f;
                float radius;
                if (cachedRadiusState[0] == density) {
                    radius = cachedRadiusState[1];
                } else {
                    radius = radiusId == 0 ? 20f * density : context.getResources().getDimension(radiusId);
                    cachedRadiusState[0] = density;
                    cachedRadiusState[1] = radius;
                }
                radius = Math.max(0f, radius - inset);
                outline.setStrokeWidth(inset * 2f);
                canvas.drawRoundRect(inset, inset, width - inset, height - inset, radius, radius, outline);
            }
        });
        XposedBridge.hookMethod(drawRect, new XC_MethodHook() {
            private boolean logged;

            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (param.args[0] != activeScope.get()) return;
                param.args[4] = PLATE_OPACITY;
                // Bit 3 supplies the default opacity in the Kotlin bridge.
                param.args[8] = (Integer) param.args[8] & ~(1 << 3);
                if (!logged) {
                    logged = true;
                    Log.i(TAG, "Bluetooth device card glass applied");
                }
            }
        });
    }

    private static void hookMediaPlate(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> media = loader.loadClass("com.android.systemui.media.remedia.ui.compose.MediaKt");
        Class<?> modifier = loader.loadClass("androidx.compose.ui.Modifier");
        Class<?> shape = loader.loadClass("androidx.compose.ui.graphics.Shape");
        Class<?> composer = loader.loadClass("androidx.compose.runtime.Composer");
        Class<?> compositionLocal = loader.loadClass("androidx.compose.runtime.CompositionLocal");
        Object landscapeNotification = media.getMethod("getLocalDs1LandscapeNotifMedia").invoke(null);
        Object dualShadeCompact = media.getMethod("getLocalDualShadeCompactMedia").invoke(null);
        Method consume = composer.getMethod("consume", compositionLocal);
        Class<?> card = loader.loadClass("com.android.systemui.media.remedia.ui.viewmodel.MediaCardViewModel");
        Method renderPlate = media.getDeclaredMethod("CompactCardForeground",
                loader.loadClass("com.android.compose.animation.scene.ContentScope"),
                loader.loadClass("com.android.systemui.animation.Expandable"),
                card, modifier, composer, int.class, int.class);
        Class<?> background = loader.loadClass("androidx.compose.foundation.BackgroundKt");
        Method setBackground = background.getDeclaredMethod("background-bw27NRU$default",
                modifier, long.class, shape, int.class, Object.class);
        Method border = loader.loadClass("androidx.compose.foundation.BorderKt")
                .getDeclaredMethod("border-xT4_qwU", modifier, float.class, long.class, shape);
        Method rounded = loader.loadClass("androidx.compose.foundation.shape.RoundedCornerShapeKt")
                .getDeclaredMethod("RoundedCornerShape-0680j_4", float.class);
        Object regularShape = rounded.invoke(null, 16f);
        Object dualShape = rounded.invoke(null, 20f);
        long outlineColor = Integer.toUnsignedLong(OUTLINE_COLOR) << 32;
        MediaArtworkTint artworkTint;
        try {
            artworkTint = new MediaArtworkTint(loader, modifier, card);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError exception) {
            Log.w(TAG, "Compact media artwork tint unavailable", exception);
            artworkTint = null;
        }
        MediaArtworkTint tint = artworkTint;
        ThreadLocal<MediaPlate> pendingPlate = new ThreadLocal<>();

        XposedBridge.deoptimizeMethod(renderPlate);
        PanelGlassHooks.deoptimize(media, "Card$lambda$57$lambda$55$lambda$54$lambda$53$lambda$47",
                "CompactCardForeground$lambda$119");
        XposedBridge.hookMethod(renderPlate, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) throws ReflectiveOperationException {
                param.setObjectExtra("previousMediaPlate", pendingPlate.get());
                if (PanelGlassHooks.isSystemBlurEnabled(PanelGlassHooks.getShadeContext())
                        && !Boolean.TRUE.equals(consume.invoke(param.args[4], landscapeNotification))) {
                    boolean dual = Boolean.TRUE.equals(consume.invoke(param.args[4], dualShadeCompact));
                    pendingPlate.set(new MediaPlate(param.args[2], dual, dual ? dualShape : regularShape));
                } else {
                    pendingPlate.remove();
                }
            }

            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                MediaPlate previous = (MediaPlate) param.getObjectExtra("previousMediaPlate");
                if (previous == null) pendingPlate.remove();
                else pendingPlate.set(previous);
            }
        });
        XposedBridge.hookMethod(setBackground, new XC_MethodHook() {
            private boolean logged;
            private boolean tintFailed;

            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                MediaPlate plate = pendingPlate.get();
                if (plate == null) return;
                // The plate is the first background in CompactCardForeground, before the cover and controls.
                pendingPlate.remove();
                param.setObjectExtra("mediaOutlineShape", plate.shape());
                long color = (Long) param.args[1];
                if ((color & 0xffffffffL) != 0L) return;
                long alpha = Math.round((color >>> 56) * PLATE_OPACITY);
                if (tint != null && !tintFailed) {
                    try {
                        Object tinted = tint.addTo(param.args[0], plate.card(), plate.dual(), (int) (color >>> 32));
                        if (tinted != null) {
                            param.args[0] = tinted;
                            alpha = 0;
                        }
                    } catch (ReflectiveOperationException | RuntimeException | LinkageError exception) {
                        tintFailed = true;
                        Log.w(TAG, "Compact media artwork tint unavailable", exception);
                    }
                }
                param.args[1] = (color & 0x00ffffffffffffffL) | (alpha << 56);
            }

            @Override
            protected void afterHookedMethod(MethodHookParam param) throws ReflectiveOperationException {
                Object outlineShape = param.getObjectExtra("mediaOutlineShape");
                if (outlineShape == null || param.getThrowable() != null) return;
                param.setResult(border.invoke(null, param.getResult(), OUTLINE_DP, outlineColor, outlineShape));
                if (!logged) {
                    logged = true;
                    Log.i(TAG, "Compact media card glass and outline applied");
                }
            }
        });
    }

    private record MediaPlate(Object card, boolean dual, Object shape) {}
}
