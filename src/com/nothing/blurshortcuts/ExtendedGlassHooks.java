package com.nothing.blurshortcuts;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * Unifies remaining QS, volume, and Modes dialog surfaces with Nothing Glass:
 * replaces volume slider dots with a max-volume capsule outline, applies glass + 0.75dp border
 * to QS brightness slider, Modes dialog controls, and expanded Media Player cards.
 */
final class ExtendedGlassHooks {
    private static final String TAG = "NothingBlurPanels";
    private static final float OUTLINE_DP = 0.75f;
    private static final float EXPANDED_MEDIA_OPACITY = 0.65f;
    private static final float DEFAULT_BRIGHTNESS_CORNER_DP = 28.0f;
    private static final float DEFAULT_MEDIA_CORNER_DP = 16.0f;
    private static final int MODE_TILE_DARK_FILL = 0x26ffffff;
    private static final int MODE_TILE_LIGHT_FILL = 0x55ffffff;
    private static final int MODE_TILE_DARK_BORDER = 0x40ffffff;
    private static final int MODE_TILE_LIGHT_BORDER = 0x8cffffff;
    private static final int MODE_BTN_DARK_FILL = 0x1effffff;
    private static final int MODE_BTN_LIGHT_FILL = 0x40ffffff;
    private static final int VOLUME_TRACK_DARK_FILL = 0x22000000;
    private static final int VOLUME_TRACK_LIGHT_FILL = 0x12000000;
    private static final int VOLUME_TRACK_DARK_BORDER = 0x66ffffff;
    private static final int VOLUME_TRACK_LIGHT_BORDER = 0x4d000000;

    private static final ThreadLocal<Object> sBrightnessShape = new ThreadLocal<>();
    private static final ThreadLocal<Boolean> sInExpandedMediaBg = new ThreadLocal<>();
    private static final ThreadLocal<Boolean> sInModesSettingsBtn = new ThreadLocal<>();
    private static final ThreadLocal<Boolean> sInModeTile = new ThreadLocal<>();

    private ExtendedGlassHooks() {}

    static void install(ClassLoader loader) {
        try {
            hookVolumeDots(loader);
        } catch (Throwable t) {
            Log.w(TAG, "Volume dots removal unavailable", t);
        }

        try {
            hookBrightnessAndMedia(loader);
        } catch (Throwable t) {
            Log.w(TAG, "Brightness/expanded media glass unavailable", t);
        }

        try {
            hookModesDialog(loader);
        } catch (Throwable t) {
            Log.w(TAG, "Modes dialog glass hooks unavailable", t);
        }
    }

    private static void hookVolumeDots(ClassLoader loader) throws ReflectiveOperationException {
        boolean hookedAny = false;
        try {
            Class<?> volSliderBinder = loader.loadClass(
                    "com.android.systemui.volume.dialog.sliders.ui.VolumeDialogSliderViewBinderKt");
            PanelGlassHooks.deoptimize(volSliderBinder,
                    "VolumeDialogSlider",
                    "VolumeDialogSlider$lambda$28",
                    "dotLineOverlay-ObhTXyI");

            XposedBridge.hookAllMethods(volSliderBinder, "dotLineOverlay-ObhTXyI", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.args != null && param.args.length > 0) {
                        param.setResult(param.args[0]);
                    }
                }
            });

            Object unit = loader.loadClass("kotlin.Unit").getField("INSTANCE").get(null);
            XposedBridge.hookAllMethods(volSliderBinder, "dotLineOverlay_ObhTXyI$lambda$31", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    param.setResult(unit);
                }
            });
            hookedAny = true;
        } catch (Throwable t) {
            Log.w(TAG, "Compose volume dotLineOverlay hook skipped", t);
        }

        try {
            Class<?> ntDotLine = loader.loadClass("com.nothing.systemui.settings.NTDotLineView");
            XposedBridge.hookMethod(ntDotLine.getDeclaredMethod("onDraw", Canvas.class), new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    param.setResult(null);
                }
            });
            hookedAny = true;
        } catch (Throwable ignored) {}

        try {
            hookVolumeSliderOutline(loader);
            hookedAny = true;
        } catch (Throwable t) {
            Log.w(TAG, "Volume max-volume outline hook skipped", t);
        }

        if (hookedAny) {
            Log.i(TAG, "Volume slider dots suppressed and max-volume outline enabled");
        }
    }

    private static void hookVolumeSliderOutline(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> volTrackKt = loader.loadClass(
                "com.android.systemui.volume.dialog.sliders.ui.compose.VolumeDialogSliderTrackKt");
        Class<?> drawScopeCls = loader.loadClass("androidx.compose.ui.graphics.drawscope.DrawScope");
        Class<?> stateCls = loader.loadClass("androidx.compose.runtime.State");

        PanelGlassHooks.deoptimize(volTrackKt, "SliderTrack-5ik4pI4", "NTSliderTrackFill-2uiy76o");

        Method isSteplessTemp = null;
        try {
            isSteplessTemp = volTrackKt.getDeclaredMethod("isSupportSteplessVolume");
            isSteplessTemp.setAccessible(true);
        } catch (NoSuchMethodException ignored) {}
        final Method isSteplessMethod = isSteplessTemp;

        Method drawTrack = volTrackKt.getDeclaredMethod("NTSliderTrackFill_2uiy76o$lambda$11$lambda$10",
                float.class, float.class, float.class, float.class, float.class,
                long.class, float.class, float.class, stateCls, drawScopeCls);
        Method getSize = drawScopeCls.getMethod("getSize-NH-jbRc");
        Method getDensity = drawScopeCls.getMethod("getDensity");
        Method getDrawContext = drawScopeCls.getMethod("getDrawContext");
        Method getCanvas = getDrawContext.getReturnType().getMethod("getCanvas");

        Paint trackFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        trackFillPaint.setStyle(Paint.Style.FILL);
        Paint trackOutlinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        trackOutlinePaint.setStyle(Paint.Style.STROKE);

        XposedBridge.hookMethod(drawTrack, new XC_MethodHook() {
            private boolean loggedOutline;

            @Override
            protected void beforeHookedMethod(MethodHookParam param) throws ReflectiveOperationException {
                Context ctx = PanelGlassHooks.getShadeContext();
                if (!PanelGlassHooks.isSystemBlurEnabled(ctx)) return;
                Object drawScope = param.args[9];
                if (drawScope == null) return;
                long size = (Long) getSize.invoke(drawScope);
                float width = Float.intBitsToFloat((int) (size >>> 32));
                float height = Float.intBitsToFloat((int) size);
                if (width <= 1f || height <= 1f) return;

                Canvas canvas = XposedInit.getNativeCanvas(getCanvas.invoke(getDrawContext.invoke(drawScope)));
                if (canvas == null) return;
                float density = (Float) getDensity.invoke(drawScope);

                boolean stepless = true;
                if (isSteplessMethod != null) {
                    try {
                        Object res = isSteplessMethod.invoke(null);
                        if (res instanceof Boolean) stepless = (Boolean) res;
                    } catch (Throwable ignored) {}
                }

                float trackWidth = width;
                if (!stepless) {
                    float minPx = Math.max(0f, (Float) param.args[1]) * density;
                    float drag = Math.max(0f, Math.min(1f, (Float) param.args[2]));
                    trackWidth = minPx + (width - minPx) * drag;
                }
                if (trackWidth < 2f) trackWidth = width;

                float strokePx = Math.max(1.5f, OUTLINE_DP * density);
                float halfStroke = strokePx * 0.5f;
                float left;
                float top;
                float right;
                float bottom;
                float corner;
                if (height >= width) {
                    float centerX = width * 0.5f;
                    float halfW = trackWidth * 0.5f;
                    left = centerX - halfW + halfStroke;
                    right = centerX + halfW - halfStroke;
                    top = halfStroke;
                    bottom = height - halfStroke;
                    corner = Math.max(0f, halfW - halfStroke);
                } else {
                    float centerY = height * 0.5f;
                    float halfH = Math.min(height * 0.5f, trackWidth * 0.5f);
                    left = halfStroke;
                    right = width - halfStroke;
                    top = centerY - halfH + halfStroke;
                    bottom = centerY + halfH - halfStroke;
                    corner = Math.max(0f, halfH - halfStroke);
                }
                if (right <= left || bottom <= top) return;

                boolean dark = PanelControlGlass.isDark(ctx);
                trackFillPaint.setColor(dark ? VOLUME_TRACK_DARK_FILL : VOLUME_TRACK_LIGHT_FILL);
                trackOutlinePaint.setColor(dark ? VOLUME_TRACK_DARK_BORDER : VOLUME_TRACK_LIGHT_BORDER);
                trackOutlinePaint.setStrokeWidth(strokePx);
                canvas.drawRoundRect(left, top, right, bottom, corner, corner, trackFillPaint);
                canvas.drawRoundRect(left, top, right, bottom, corner, corner, trackOutlinePaint);
                if (!loggedOutline) {
                    loggedOutline = true;
                    Log.i(TAG, "Volume slider max-volume capsule outline drawn");
                }
            }
        });
    }

    private static void hookBrightnessAndMedia(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> modifierCls = loader.loadClass("androidx.compose.ui.Modifier");
        Class<?> shapeCls = loader.loadClass("androidx.compose.ui.graphics.Shape");
        Class<?> roundedShapeCls = loader.loadClass("androidx.compose.foundation.shape.RoundedCornerShapeKt");
        Method makeRoundedShape = roundedShapeCls.getDeclaredMethod("RoundedCornerShape-0680j_4", float.class);
        Method borderMethod = loader.loadClass("androidx.compose.foundation.BorderKt").getDeclaredMethod(
                "border-xT4_qwU", modifierCls, float.class, long.class, shapeCls);
        Method setBackground = loader.loadClass("androidx.compose.foundation.BackgroundKt").getDeclaredMethod(
                "background-bw27NRU$default", modifierCls, long.class, shapeCls, int.class, Object.class);
        Method alphaMethod = loader.loadClass("androidx.compose.ui.draw.AlphaKt").getDeclaredMethod(
                "alpha", modifierCls, float.class);

        hookBrightnessCapsule(loader, makeRoundedShape);
        Object expandedMediaCardShape = hookExpandedMedia(loader, makeRoundedShape, borderMethod, alphaMethod);

        XposedBridge.hookMethod(setBackground, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                Object briShape = sBrightnessShape.get();
                if (briShape != null) {
                    sBrightnessShape.remove();
                    boolean dark = PanelControlGlass.isDark(PanelGlassHooks.getShadeContext());
                    param.args[1] = PanelControlGlass.packColor(
                            dark ? PanelControlGlass.DARK_FILL : PanelControlGlass.LIGHT_FILL);
                    param.setObjectExtra("briBorderShape", briShape);
                    param.setObjectExtra("briBorderColor", PanelControlGlass.packColor(
                            dark ? PanelControlGlass.DARK_BORDER : PanelControlGlass.LIGHT_BORDER));
                    return;
                }

                Boolean inMediaBg = sInExpandedMediaBg.get();
                if (inMediaBg != null && inMediaBg) {
                    long color = (Long) param.args[1];
                    long alpha = Math.round((color >>> 56) * EXPANDED_MEDIA_OPACITY);
                    param.args[1] = (color & 0x00ffffffffffffffL) | (alpha << 56);
                }
            }

            @Override
            protected void afterHookedMethod(MethodHookParam param) throws ReflectiveOperationException {
                Object briShape = param.getObjectExtra("briBorderShape");
                if (briShape == null || param.getThrowable() != null) return;
                long borderColor = (Long) param.getObjectExtra("briBorderColor");
                param.setResult(borderMethod.invoke(null, param.getResult(), OUTLINE_DP, borderColor, briShape));
            }
        });

        Log.i(TAG, "QS brightness slider and expanded media card glass hooks installed (mediaShape="
                + (expandedMediaCardShape != null) + ")");
    }

    private static void hookBrightnessCapsule(ClassLoader loader, Method makeRoundedShape)
            throws ReflectiveOperationException {
        Class<?> capsuleCls = loader.loadClass("com.nothing.systemui.brightness.ui.compose.NTBrightnessCapsuleKt");
        Class<?> sliderCls = loader.loadClass("com.android.systemui.brightness.ui.compose.BrightnessSliderKt");
        Class<?> dimsCls = loader.loadClass("com.nothing.systemui.brightness.ui.compose.NTBrightnessCapsuleDimensions");
        Method getCorner = dimsCls.getDeclaredMethod("getCapsuleCorner-D9Ej5fM");
        Object defaultShape = makeRoundedShape.invoke(null, DEFAULT_BRIGHTNESS_CORNER_DP);

        PanelGlassHooks.deoptimize(sliderCls, "BrightnessSliderContainer");
        PanelGlassHooks.deoptimize(capsuleCls, "NTBrightnessCapsule");

        XposedBridge.hookAllMethods(capsuleCls, "NTBrightnessCapsule", new XC_MethodHook() {
            private float cachedCorner = DEFAULT_BRIGHTNESS_CORNER_DP;
            private Object cachedShape = defaultShape;

            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                param.setObjectExtra("prevBriShape", sBrightnessShape.get());
                if (!PanelGlassHooks.isSystemBlurEnabled(PanelGlassHooks.getShadeContext())) {
                    sBrightnessShape.remove();
                    return;
                }
                Object shape = defaultShape;
                if (param.args != null && param.args.length > 13 && dimsCls.isInstance(param.args[13])) {
                    try {
                        float corner = (Float) getCorner.invoke(param.args[13]);
                        if (corner > 0f) {
                            if (corner != cachedCorner) {
                                cachedCorner = corner;
                                cachedShape = makeRoundedShape.invoke(null, corner);
                            }
                            shape = cachedShape;
                        }
                    } catch (Throwable ignored) {}
                }
                sBrightnessShape.set(shape);
            }

            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                Object prev = param.getObjectExtra("prevBriShape");
                if (prev == null) sBrightnessShape.remove();
                else sBrightnessShape.set(prev);
            }
        });
    }

    private static Object hookExpandedMedia(
            ClassLoader loader, Method makeRoundedShape, Method borderMethod, Method alphaMethod)
            throws ReflectiveOperationException {
        Class<?> mediaCls = loader.loadClass("com.android.systemui.media.remedia.ui.compose.MediaKt");
        Class<?> iconCls = loader.loadClass("com.android.systemui.common.shared.model.Icon");
        Class<?> schemeCls = loader.loadClass("com.android.systemui.media.remedia.ui.compose.AnimatedColorScheme");
        Class<?> modifierCls = loader.loadClass("androidx.compose.ui.Modifier");
        Class<?> composerCls = loader.loadClass("androidx.compose.runtime.Composer");

        float cornerDp = DEFAULT_MEDIA_CORNER_DP;
        try {
            Field cornerField = mediaCls.getDeclaredField("COMPACT_CARD_CORNER_RADIUS_DUAL_SHADE");
            cornerField.setAccessible(true);
            float val = cornerField.getFloat(null);
            if (val > 0f && !Float.isNaN(val)) {
                cornerDp = val;
            }
        } catch (Throwable ignored) {}
        final Object cardShape = makeRoundedShape.invoke(null, cornerDp);

        Method cardBackground = mediaCls.getDeclaredMethod("CardBackground",
                iconCls, schemeCls, modifierCls, composerCls, int.class, int.class);
        PanelGlassHooks.deoptimize(mediaCls, "Card", "CardBackground$lambda$127");

        XposedBridge.hookMethod(cardBackground, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) throws ReflectiveOperationException {
                param.setObjectExtra("prevExpandedMediaBg", sInExpandedMediaBg.get());
                if (!PanelGlassHooks.isSystemBlurEnabled(PanelGlassHooks.getShadeContext())) {
                    sInExpandedMediaBg.remove();
                    return;
                }
                sInExpandedMediaBg.set(Boolean.TRUE);
                boolean dark = PanelControlGlass.isDark(PanelGlassHooks.getShadeContext());
                long borderColor = PanelControlGlass.packColor(
                        dark ? PanelControlGlass.DARK_BORDER : PanelControlGlass.LIGHT_BORDER);
                param.args[2] = borderMethod.invoke(null, param.args[2], OUTLINE_DP, borderColor, cardShape);
            }

            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                Object prev = param.getObjectExtra("prevExpandedMediaBg");
                if (prev == null) sInExpandedMediaBg.remove();
                else sInExpandedMediaBg.set((Boolean) prev);
            }
        });

        Class<?> imageCls = loader.loadClass("androidx.compose.foundation.ImageKt");
        Class<?> bitmapCls = loader.loadClass("androidx.compose.ui.graphics.ImageBitmap");
        Class<?> alignmentCls = loader.loadClass("androidx.compose.ui.Alignment");
        Class<?> contentScaleCls = loader.loadClass("androidx.compose.ui.layout.ContentScale");
        Class<?> colorFilterCls = loader.loadClass("androidx.compose.ui.graphics.ColorFilter");
        Method imageMethod = imageCls.getDeclaredMethod("Image-5h-nEew",
                bitmapCls, String.class, modifierCls, alignmentCls, contentScaleCls,
                float.class, colorFilterCls, int.class, composerCls, int.class, int.class);

        XposedBridge.hookMethod(imageMethod, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) throws ReflectiveOperationException {
                Boolean inMediaBg = sInExpandedMediaBg.get();
                if (inMediaBg == null || !inMediaBg) return;
                param.args[2] = alphaMethod.invoke(null, param.args[2], EXPANDED_MEDIA_OPACITY);
            }
        });

        return cardShape;
    }

    private static void hookModesDialog(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> modesDelegateCls = loader.loadClass(
                "com.android.systemui.statusbar.policy.ui.dialog.ModesDialogDelegate");
        Class<?> modeTileKtCls = loader.loadClass(
                "com.android.systemui.statusbar.policy.ui.dialog.composable.ModeTileKt");
        Class<?> platformBtnsCls = loader.loadClass("com.android.compose.PlatformButtonsKt");
        Class<?> btnDefaultsCls = loader.loadClass("androidx.compose.material3.ButtonDefaults");
        Class<?> surfaceKtCls = loader.loadClass("androidx.compose.material3.SurfaceKt");
        Class<?> modifierCls = loader.loadClass("androidx.compose.ui.Modifier");
        Class<?> shapeCls = loader.loadClass("androidx.compose.ui.graphics.Shape");
        Class<?> borderCls = loader.loadClass("androidx.compose.foundation.BorderStroke");
        Class<?> function2Cls = loader.loadClass("kotlin.jvm.functions.Function2");
        Class<?> composerCls = loader.loadClass("androidx.compose.runtime.Composer");

        Method makeBorder = loader.loadClass("androidx.compose.foundation.BorderStrokeKt")
                .getDeclaredMethod("BorderStroke-cXLIe8U", float.class, long.class);
        Object darkTileBorder = makeBorder.invoke(null, OUTLINE_DP,
                PanelControlGlass.packColor(MODE_TILE_DARK_BORDER));
        Object lightTileBorder = makeBorder.invoke(null, OUTLINE_DP,
                PanelControlGlass.packColor(MODE_TILE_LIGHT_BORDER));

        PanelGlassHooks.deoptimize(modesDelegateCls, "ModesDialogContent", "ModesDialogContent$lambda$10");
        PanelGlassHooks.deoptimize(platformBtnsCls, "PlatformOutlinedButton", "outlineButtonColors");
        PanelGlassHooks.deoptimize(modeTileKtCls, "ModeTile", "ModeTile$lambda$9");

        XposedBridge.hookAllMethods(modesDelegateCls, "ModesDialogContent$lambda$10",
                scopedFlag(sInModesSettingsBtn, "prevModesSettingsBtn"));
        Method outlinedColors = btnDefaultsCls.getDeclaredMethod("outlinedButtonColors-ro_MJ88",
                long.class, long.class, long.class, long.class, composerCls, int.class, int.class);
        XposedBridge.hookMethod(outlinedColors, new XC_MethodHook() {
            private boolean logged;

            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (!Boolean.TRUE.equals(sInModesSettingsBtn.get())) return;
                Context ctx = PanelGlassHooks.getShadeContext();
                if (!PanelGlassHooks.isSystemBlurEnabled(ctx)) return;
                boolean dark = PanelControlGlass.isDark(ctx);
                long fill = PanelControlGlass.packColor(
                        dark ? MODE_BTN_DARK_FILL : MODE_BTN_LIGHT_FILL);
                param.args[0] = fill;
                param.args[2] = fill;
                param.args[6] = ((Integer) param.args[6]) & ~(1 | (1 << 2));
                if (!logged) {
                    logged = true;
                    Log.i(TAG, "Modes Settings button darkening applied");
                }
            }
        });

        XposedBridge.hookAllMethods(modeTileKtCls, "ModeTile$lambda$9",
                scopedFlag(sInModeTile, "prevInModeTile"));
        Method surfaceMethod = surfaceKtCls.getDeclaredMethod("Surface-T9BRK9s",
                modifierCls, shapeCls, long.class, long.class, float.class, float.class,
                borderCls, function2Cls, composerCls, int.class, int.class);
        XposedBridge.hookMethod(surfaceMethod, new XC_MethodHook() {
            private boolean logged;

            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (!Boolean.TRUE.equals(sInModeTile.get())) return;
                sInModeTile.remove();
                Context ctx = PanelGlassHooks.getShadeContext();
                if (!PanelGlassHooks.isSystemBlurEnabled(ctx)) return;
                boolean dark = PanelControlGlass.isDark(ctx);
                int origArgb = (int) (((Long) param.args[2]) >>> 32);
                float luma = relativeLuma(origArgb);
                boolean activeHighlight = dark ? (luma >= 0.45f) : (luma < 0.45f);
                int fillArgb = activeHighlight
                        ? ((origArgb & 0x00ffffff) | (0xc8 << 24))
                        : (dark ? MODE_TILE_DARK_FILL : MODE_TILE_LIGHT_FILL);
                param.args[2] = PanelControlGlass.packColor(fillArgb);
                param.args[6] = dark ? darkTileBorder : lightTileBorder;
                param.args[10] = ((Integer) param.args[10]) & ~((1 << 2) | (1 << 6));
                if (!logged) {
                    logged = true;
                    Log.i(TAG, "Modes tile glass, darkening, and white border applied");
                }
            }
        });

        Log.i(TAG, "Modes dialog glass hooks installed");
    }

    private static XC_MethodHook scopedFlag(ThreadLocal<Boolean> flag, String extraKey) {
        return new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                param.setObjectExtra(extraKey, flag.get());
                flag.set(Boolean.TRUE);
            }

            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                Object prev = param.getObjectExtra(extraKey);
                if (Boolean.TRUE.equals(prev)) flag.set(Boolean.TRUE);
                else flag.remove();
            }
        };
    }

    private static float relativeLuma(int argb) {
        float r = Color.red(argb);
        float g = Color.green(argb);
        float b = Color.blue(argb);
        return (0.299f * r + 0.587f * g + 0.114f * b) / 255.0f;
    }
}
