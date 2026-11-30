package com.nothing.blurshortcuts;

import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RenderEffect;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.util.Log;

import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

final class QuickSettingsEdgeBlur {
    private static final String TAG = "NothingBlurPanels";
    private static final String SHADE = "com.android.systemui.shade.ui.composable.";
    private static final String SCENE = "com.android.compose.animation.scene.";
    private static final String MECHANICS = "com.android.mechanics.behavior.";
    private static final float BAND_DP = 160f;
    private static final Map<Object, SpecBinding> specBindings =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static volatile WeakReference<Object> qsLayoutState = new WeakReference<>(null);
    private static volatile WeakReference<Object> notifLayoutState = new WeakReference<>(null);
    private static volatile Object sQsOverlay;
    private static volatile Object sNotifOverlay;
    private static volatile Method sGetTransitionState;
    private static volatile Method sGetCurrentOverlays;
    private static volatile Class<?> sTransitionClass;
    private static volatile Method sGetFromContent;
    private static volatile Method sGetToContent;
    private static volatile Method sGetProgress;
    private static volatile float sNotifPanelBottomRootY = Float.NaN;
    private static volatile float sNotifRemainingScrollPx = -1f;
    private static volatile boolean sNotifScrollViewportActive;

    private static final String SHADER = """
            uniform shader panel;
            uniform float2 viewport;
            uniform float band;
            uniform float density;
            uniform float strength;
            uniform float edgeInset;
            uniform float blurScale;
            uniform float darken;
            uniform float fadeDist;

            half4 samplePanel(float2 p) {
                return panel.eval(clamp(p, float2(0.5), viewport - float2(0.5)));
            }

            half4 axis4(float2 p, float d) {
                return samplePanel(p + float2(d, 0.0)) + samplePanel(p - float2(d, 0.0))
                        + samplePanel(p + float2(0.0, d)) + samplePanel(p - float2(0.0, d));
            }

            half4 diag4(float2 p, float d) {
                return samplePanel(p + float2(d, d)) + samplePanel(p + float2(d, -d))
                        + samplePanel(p + float2(-d, d)) + samplePanel(p + float2(-d, -d));
            }

            half4 knight8(float2 p, float a, float b) {
                return samplePanel(p + float2(a, b)) + samplePanel(p + float2(a, -b))
                        + samplePanel(p + float2(-a, b)) + samplePanel(p + float2(-a, -b))
                        + samplePanel(p + float2(b, a)) + samplePanel(p + float2(b, -a))
                        + samplePanel(p + float2(-b, a)) + samplePanel(p + float2(-b, -a));
            }

            half4 main(float2 p) {
                if (p.x < 0.0 || p.y < 0.0 || p.x >= viewport.x || p.y >= viewport.y) return half4(0.0);
                float distance = max(0.0, viewport.y - p.y);
                half4 original = panel.eval(p);
                if (distance >= band) return original;

                float edge = 1.0 - smoothstep(0.0, band, distance);
                float weight = edge * strength * blurScale;
                half4 result = original;
                if (weight >= 0.01) {
                    // Sample across a wider radius (~6.6px max) with precomputed Gaussian weights.
                    float s1 = min(2.2, 0.95 * density);
                    float s2 = s1 * 2.0;
                    float s3 = s1 * 3.0;
                    half4 blurred = original * half(0.073268830)
                            + axis4(p, s1) * half(0.058669093)
                            + diag4(p, s1) * half(0.046978537)
                            + axis4(p, s2) * half(0.030121717)
                            + knight8(p, s2, s1) * half(0.024119585)
                            + diag4(p, s2) * half(0.012383408)
                            + axis4(p, s3) * half(0.009915858)
                            + knight8(p, s3, s1) * half(0.007939998)
                            + knight8(p, s3, s2) * half(0.004076531)
                            + diag4(p, s3) * half(0.001341965);
                    result = mix(original, blurred, half(weight));
                }
                result.rgb *= half(1.0 - clamp(darken * edge * strength, 0.0, 0.85));
                float visible = smoothstep(edgeInset, edgeInset + max(1.0, fadeDist), distance);
                return result * half(mix(1.0, visible, strength));
            }
            """;

    private static final String TOP_SHADER = """
            uniform shader content;
            uniform float2 viewport;
            uniform float density;
            uniform float strength;

            half4 tap(float2 p) {
                return content.eval(clamp(p, float2(0.5), viewport - float2(0.5)));
            }

            half4 main(float2 p) {
                if (p.x < 0.0 || p.y < 0.0 || p.x >= viewport.x || p.y >= viewport.y) return half4(0.0);
                half4 original = content.eval(p);
                if (p.y >= 17.0 * density) return original;
                float feather = 1.0 - smoothstep(0.0, 17.0 * density, p.y);
                float2 step = float2(0.0, min(1.2, 0.55 * density));
                half4 soft = original * 0.375 + (tap(p + step) + tap(p - step)) * 0.25
                        + (tap(p + step * 2.0) + tap(p - step * 2.0)) * 0.0625;
                float opacity = smoothstep(0.0, 11.0 * density, p.y);
                return mix(original, soft, half(feather * strength))
                        * half(mix(1.0, opacity, strength));
            }
            """;

    private static final String NOTIF_SCROLL_EDGE_SHADER = """
            uniform shader content;
            uniform float2 viewport;
            uniform float density;
            uniform float topStrength;
            uniform float bottomStrength;
            uniform float bottomBlurScale;
            uniform float bottomDarken;
            uniform float bottomFadeDist;

            half4 tapBounded(float2 p) {
                return content.eval(clamp(p, float2(0.5), viewport - float2(0.5)));
            }

            half4 gaussianScroll(float2 p, half4 center, float s1) {
                float s2 = s1 * 2.0;
                float s3 = s1 * 3.0;
                return center * half(0.073268830)
                        + (tapBounded(p + float2(s1, 0.0)) + tapBounded(p - float2(s1, 0.0))
                           + tapBounded(p + float2(0.0, s1)) + tapBounded(p - float2(0.0, s1))) * half(0.058669093)
                        + (tapBounded(p + float2(s1, s1)) + tapBounded(p + float2(s1, -s1))
                           + tapBounded(p + float2(-s1, s1)) + tapBounded(p + float2(-s1, -s1))) * half(0.046978537)
                        + (tapBounded(p + float2(s2, 0.0)) + tapBounded(p - float2(s2, 0.0))
                           + tapBounded(p + float2(0.0, s2)) + tapBounded(p - float2(0.0, s2))) * half(0.030121717)
                        + (tapBounded(p + float2(s2, s1)) + tapBounded(p + float2(s2, -s1))
                           + tapBounded(p + float2(-s2, s1)) + tapBounded(p + float2(-s2, -s1))
                           + tapBounded(p + float2(s1, s2)) + tapBounded(p + float2(s1, -s2))
                           + tapBounded(p + float2(-s1, s2)) + tapBounded(p + float2(-s1, -s2))) * half(0.024119585)
                        + (tapBounded(p + float2(s2, s2)) + tapBounded(p + float2(s2, -s2))
                           + tapBounded(p + float2(-s2, s2)) + tapBounded(p + float2(-s2, -s2))) * half(0.012383408)
                        + (tapBounded(p + float2(s3, 0.0)) + tapBounded(p - float2(s3, 0.0))
                           + tapBounded(p + float2(0.0, s3)) + tapBounded(p - float2(0.0, s3))) * half(0.009915858)
                        + (tapBounded(p + float2(s3, s1)) + tapBounded(p + float2(s3, -s1))
                           + tapBounded(p + float2(-s3, s1)) + tapBounded(p + float2(-s3, -s1))
                           + tapBounded(p + float2(s1, s3)) + tapBounded(p + float2(s1, -s3))
                           + tapBounded(p + float2(-s1, s3)) + tapBounded(p + float2(-s1, -s3))) * half(0.007939998)
                        + (tapBounded(p + float2(s3, s2)) + tapBounded(p + float2(s3, -s2))
                           + tapBounded(p + float2(-s3, s2)) + tapBounded(p + float2(-s3, -s2))
                           + tapBounded(p + float2(s2, s3)) + tapBounded(p + float2(s2, -s3))
                           + tapBounded(p + float2(-s2, s3)) + tapBounded(p + float2(-s2, -s3))) * half(0.004076531)
                        + (tapBounded(p + float2(s3, s3)) + tapBounded(p + float2(s3, -s3))
                           + tapBounded(p + float2(-s3, s3)) + tapBounded(p + float2(-s3, -s3))) * half(0.001341965);
            }

            half4 main(float2 p) {
                if (p.x < 0.0 || p.y < 0.0 || p.x >= viewport.x || p.y >= viewport.y) return half4(0.0);
                half4 result = content.eval(p);
                float topBand = min(viewport.y * 0.45, 62.0 * density);
                float bottomBand = min(viewport.y * 0.72, 155.0 * density);
                float topDist = p.y;
                float bottomDist = max(0.0, viewport.y - p.y);

                float topEdge = (topStrength > 0.01 && topDist < topBand)
                        ? (1.0 - smoothstep(0.0, topBand, topDist)) * topStrength : 0.0;
                float bottomEdge = (bottomStrength > 0.01 && bottomDist < bottomBand)
                        ? (1.0 - smoothstep(0.0, bottomBand, bottomDist)) * bottomStrength : 0.0;

                float blurWeight = clamp(max(topEdge * 0.92, bottomEdge * bottomBlurScale), 0.0, 1.0);
                if (blurWeight >= 0.01) {
                    float s1 = min(2.5, 1.10 * density);
                    half4 blurred = gaussianScroll(p, result, s1);
                    result = mix(result, blurred, half(blurWeight));
                }
                if (topEdge > 0.005) {
                    result.rgb *= half(1.0 - 0.56 * topEdge * topEdge);
                    float topVis = smoothstep(0.0, min(topBand * 0.6, 26.0 * density), topDist);
                    result *= half(mix(1.0, topVis, topStrength));
                }
                if (bottomEdge > 0.005) {
                    result.rgb *= half(1.0 - clamp(bottomDarken * pow(bottomEdge, 0.82), 0.0, 0.85));
                    float botVis = smoothstep(0.0, max(1.0, bottomFadeDist), bottomDist);
                    result *= half(mix(1.0, botVis, bottomStrength));
                }
                return result;
            }
            """;

    private QuickSettingsEdgeBlur() {}

    static float getNotifRemainingScrollPx() {
        return sNotifRemainingScrollPx;
    }

    static boolean isNotifScrollViewportActive() {
        return sNotifScrollViewportActive;
    }

    static void installTopEdge(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> grid = loader.loadClass("com.nothing.systemui.qs.workspace.workspace.InfiniteScrollWorkspaceKt");
        Class<?> workspace = loader.loadClass("com.nothing.systemui.qs.workspace.workspace.WorkspaceState");
        Class<?> scrollState = loader.loadClass("androidx.compose.foundation.ScrollState");
        Class<?> scrollKt = loader.loadClass("androidx.compose.foundation.ScrollKt");
        Class<?> modifier = loader.loadClass("androidx.compose.ui.Modifier");
        Class<?> function = loader.loadClass("kotlin.jvm.functions.Function1");
        Class<?> layer = loader.loadClass("androidx.compose.ui.graphics.GraphicsLayerScope");
        Method layerModifier = loader.loadClass("androidx.compose.ui.graphics.GraphicsLayerModifierKt")
                .getMethod("graphicsLayer", modifier, function);
        Method getSize = layer.getMethod("getSize-NH-jbRc");
        Method getDensity = layer.getMethod("getDensity");
        Method setEffect = layer.getMethod("setRenderEffect", loader.loadClass("androidx.compose.ui.graphics.RenderEffect"));
        Constructor<?> wrapEffect = loader.loadClass("androidx.compose.ui.graphics.AndroidRenderEffect")
                .getConstructor(RenderEffect.class);
        Method getScroll = scrollState.getMethod("getValue");
        Method getMaxScroll = scrollState.getMethod("getMaxValue");
        Method getCanScrollForward = scrollState.getMethod("getCanScrollForward");
        Method getMode = workspace.getMethod("getOperationMode");
        Method isDual = workspace.getMethod("isDualShadeEnabled");
        Object unit = loader.loadClass("kotlin.Unit").getField("INSTANCE").get(null);
        Method renderGrid = namedMethod(grid, "InfiniteScrollWorkspace$lambda$129$lambda$128");
        Class<?> notificationsKt = loader.loadClass("com.android.systemui.notifications.ui.composable.NotificationsKt");
        Method renderNotifScroll = namedMethod(notificationsKt, "NestedScrollingNotificationPanel_9p7zbzI$lambda$108");
        Method verticalScroll = scrollKt.getDeclaredMethod("verticalScroll$default",
                modifier, scrollState, loader.loadClass("androidx.compose.foundation.OverscrollEffect"),
                boolean.class, loader.loadClass("androidx.compose.foundation.gestures.FlingBehavior"),
                boolean.class, int.class, Object.class);
        ThreadLocal<Object> activeScroll = new ThreadLocal<>();
        ThreadLocal<Object> activeNotifScroll = new ThreadLocal<>();
        Map<Object, Object> layerBlocks = new WeakHashMap<>();
        Map<Object, Object> notifLayerBlocks = new WeakHashMap<>();

        XposedBridge.deoptimizeMethod(renderGrid);
        XposedBridge.deoptimizeMethod(renderNotifScroll);
        XposedBridge.hookMethod(renderGrid, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) throws ReflectiveOperationException {
                param.setObjectExtra("previousScroll", activeScroll.get());
                Object state = param.args[2];
                if ((Boolean) isDual.invoke(state) && "QS".equals(((Enum<?>) getMode.invoke(state)).name())) {
                    activeScroll.set(param.args[14]);
                } else {
                    activeScroll.remove();
                }
            }

            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                Object previous = param.getObjectExtra("previousScroll");
                if (previous == null) activeScroll.remove();
                else activeScroll.set(previous);
            }
        });
        XposedBridge.hookMethod(renderNotifScroll, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                param.setObjectExtra("previousNotifScroll", activeNotifScroll.get());
                Object state = param.args[4];
                if (state != null) {
                    activeNotifScroll.set(state);
                } else {
                    activeNotifScroll.remove();
                }
            }

            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                Object previous = param.getObjectExtra("previousNotifScroll");
                if (previous == null) activeNotifScroll.remove();
                else activeNotifScroll.set(previous);
            }
        });
        XposedBridge.hookMethod(verticalScroll, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) throws ReflectiveOperationException {
                Object state = param.args[1];
                if (state == null) return;
                if (state == activeScroll.get()) {
                    Object block = layerBlocks.get(state);
                    if (block == null) {
                        WeakReference<Object> reference = new WeakReference<>(state);
                        block = Proxy.newProxyInstance(loader, new Class<?>[] { function },
                                new java.lang.reflect.InvocationHandler() {
                                    private RuntimeShader shader;
                                    private Object effect;
                                    private long lastSize;
                                    private float lastDensity;
                                    private int lastStep;
                                    private boolean logged;
                                    private boolean failed;

                                    @Override
                                    public Object invoke(Object proxy, Method method, Object[] args) {
                                        switch (method.getName()) {
                                            case "hashCode": return System.identityHashCode(proxy);
                                            case "equals": return proxy == args[0];
                                            case "toString": return "Quick Settings top edge blur";
                                            case "invoke": break;
                                            default: return unit;
                                        }
                                        if (failed) return unit;
                                        try {
                                            apply(args[0]);
                                        } catch (ReflectiveOperationException | RuntimeException | LinkageError exception) {
                                            failed = true;
                                            Log.w(TAG, "Quick Settings top edge blur failed", exception);
                                        }
                                        return unit;
                                    }

                                    private void apply(Object scope) throws ReflectiveOperationException {
                                        Object current = reference.get();
                                        if (current == null) {
                                            setEffect.invoke(scope, (Object) null);
                                            return;
                                        }
                                        float density = (Float) getDensity.invoke(scope);
                                        int scroll = (Integer) getScroll.invoke(current);
                                        int step = Math.min(12, Math.max(0, Math.round((scroll / density - 3f) / 1.5f)));
                                        long size = (Long) getSize.invoke(scope);
                                        float width = Float.intBitsToFloat((int) (size >>> 32));
                                        float height = Float.intBitsToFloat((int) size);
                                        if (step == 0 || !Float.isFinite(width) || !Float.isFinite(height)
                                                || width < 1f || height < 1f) {
                                            setEffect.invoke(scope, (Object) null);
                                            return;
                                        }
                                        if (effect == null || size != lastSize || density != lastDensity || step != lastStep) {
                                            if (shader == null) shader = new RuntimeShader(TOP_SHADER);
                                            shader.setFloatUniform("viewport", width, height);
                                            shader.setFloatUniform("density", density);
                                            shader.setFloatUniform("strength", step / 12f);
                                            effect = wrapEffect.newInstance(RenderEffect.createRuntimeShaderEffect(shader, "content"));
                                            lastSize = size;
                                            lastDensity = density;
                                            lastStep = step;
                                        }
                                        setEffect.invoke(scope, effect);
                                        if (!logged) {
                                            logged = true;
                                            Log.i(TAG, "Quick Settings top edge blur applied");
                                        }
                                    }
                                });
                        layerBlocks.put(state, block);
                    }
                    // The layer sits outside scrolling content and shares the viewport's top clip.
                    param.args[0] = layerModifier.invoke(null, param.args[0], block);
                } else if (state == activeNotifScroll.get()) {
                    sNotifScrollViewportActive = true;
                    Object block = notifLayerBlocks.get(state);
                    if (block == null) {
                        WeakReference<Object> reference = new WeakReference<>(state);
                        block = Proxy.newProxyInstance(loader, new Class<?>[] { function },
                                new java.lang.reflect.InvocationHandler() {
                                    private RuntimeShader shader;
                                    private Object effect;
                                    private long lastSize;
                                    private float lastDensity;
                                    private int lastTopStep;
                                    private int lastBotStep;
                                    private int lastBlurStep;
                                    private int lastDarkStep;
                                    private int lastFadePx;
                                    private int lastScroll = Integer.MIN_VALUE;
                                    private int lastMax = Integer.MIN_VALUE;
                                    private boolean logged;
                                    private boolean failed;

                                    @Override
                                    public Object invoke(Object proxy, Method method, Object[] args) {
                                        switch (method.getName()) {
                                            case "hashCode": return System.identityHashCode(proxy);
                                            case "equals": return proxy == args[0];
                                            case "toString": return "Notifications scroll edge blur";
                                            case "invoke": break;
                                            default: return unit;
                                        }
                                        if (failed) return unit;
                                        try {
                                            apply(args[0]);
                                        } catch (ReflectiveOperationException | RuntimeException | LinkageError exception) {
                                            failed = true;
                                            Log.w(TAG, "Notifications scroll edge blur failed", exception);
                                        }
                                        return unit;
                                    }

                                    private void apply(Object scope) throws ReflectiveOperationException {
                                        Object current = reference.get();
                                        if (current == null) {
                                            sNotifRemainingScrollPx = -1f;
                                            setEffect.invoke(scope, (Object) null);
                                            return;
                                        }
                                        float density = (Float) getDensity.invoke(scope);
                                        int scroll = (Integer) getScroll.invoke(current);
                                        int maxScroll = (Integer) getMaxScroll.invoke(current);
                                        boolean canScrollFwd = (Boolean) getCanScrollForward.invoke(current)
                                                || (maxScroll > 0 && maxScroll - scroll > Math.round(2f * density));
                                        int remaining = maxScroll > 0 ? Math.max(0, maxScroll - scroll) : -1;
                                        sNotifRemainingScrollPx = remaining;
                                        if (scroll != lastScroll || maxScroll != lastMax) {
                                            lastScroll = scroll;
                                            lastMax = maxScroll;
                                            if (remaining >= 0 && remaining <= Math.round(160f * density)) {
                                                NotificationShadeMotion.invalidateStack();
                                            }
                                        }

                                        float topStrength = Math.max(0f, Math.min(1f, (scroll / density - 2f) / 12f));
                                        int bottomMode = NotificationShadeMotion.getNotificationBottomMode();
                                        boolean hasBottom = canScrollFwd || bottomMode >= 1 || maxScroll > 0;
                                        float bottomStrength = hasBottom
                                                ? ((canScrollFwd || bottomMode >= 1) ? 1f : 0.85f)
                                                : 0f;
                                        float blurScale = canScrollFwd ? 0.96f : (bottomMode >= 1 ? 0.78f : 0.55f);
                                        float darken = canScrollFwd ? 0.60f : (bottomMode >= 1 ? 0.62f : 0.45f);
                                        float fadeDist = (canScrollFwd ? 44f : (bottomMode >= 1 ? 20f : 14f)) * density;

                                        long size = (Long) getSize.invoke(scope);
                                        float width = Float.intBitsToFloat((int) (size >>> 32));
                                        float height = Float.intBitsToFloat((int) size);
                                        int topStep = Math.round(topStrength * 16f);
                                        int botStep = Math.round(bottomStrength * 16f);
                                        int blurStep = Math.round(blurScale * 16f);
                                        int darkStep = Math.round(darken * 20f);
                                        int fadePx = Math.round(fadeDist);
                                        if ((topStep == 0 && botStep == 0)
                                                || !Float.isFinite(width) || !Float.isFinite(height)
                                                || width < 1f || height < 1f) {
                                            setEffect.invoke(scope, (Object) null);
                                            return;
                                        }
                                        if (effect == null || size != lastSize || density != lastDensity
                                                || topStep != lastTopStep || botStep != lastBotStep
                                                || blurStep != lastBlurStep || darkStep != lastDarkStep
                                                || fadePx != lastFadePx) {
                                            if (shader == null) shader = new RuntimeShader(NOTIF_SCROLL_EDGE_SHADER);
                                            shader.setFloatUniform("viewport", width, height);
                                            shader.setFloatUniform("density", density);
                                            shader.setFloatUniform("topStrength", topStep / 16f);
                                            shader.setFloatUniform("bottomStrength", botStep / 16f);
                                            shader.setFloatUniform("bottomBlurScale", blurStep / 16f);
                                            shader.setFloatUniform("bottomDarken", darkStep / 20f);
                                            shader.setFloatUniform("bottomFadeDist", fadePx);
                                            effect = wrapEffect.newInstance(
                                                    RenderEffect.createRuntimeShaderEffect(shader, "content"));
                                            lastSize = size;
                                            lastDensity = density;
                                            lastTopStep = topStep;
                                            lastBotStep = botStep;
                                            lastBlurStep = blurStep;
                                            lastDarkStep = darkStep;
                                            lastFadePx = fadePx;
                                        }
                                        setEffect.invoke(scope, effect);
                                        if (!logged) {
                                            logged = true;
                                            Log.i(TAG, "Notification scroll viewport top+bottom blur & darken applied");
                                        }
                                    }
                                });
                        notifLayerBlocks.put(state, block);
                    }
                    param.args[0] = layerModifier.invoke(null, param.args[0], block);
                }
            }
        });
    }

    static void install(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> overlay = loader.loadClass(SHADE + "OverlayShade");
        Class<?> overlayKt = loader.loadClass(SHADE + "OverlayShadeKt");
        Class<?> qsElements = loader.loadClass("com.android.systemui.qs.ui.composable.QuickSettingsShade$Elements");
        Object qsPanel = qsElements.getMethod("getPanel").invoke(qsElements.getField("INSTANCE").get(null));
        Object notifPanel = null;
        try {
            Class<?> notifElements = loader.loadClass(
                    "com.android.systemui.notifications.ui.composable.NotificationsShade$Elements");
            notifPanel = notifElements.getMethod("getPanel").invoke(notifElements.getField("INSTANCE").get(null));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError exception) {
            Log.w(TAG, "Notifications shade panel element unavailable", exception);
        }
        final Object notificationsPanel = notifPanel;

        Class<?> overlays = loader.loadClass("com.android.systemui.scene.shared.model.Overlays");
        Object qsOverlay = XposedHelpers.getStaticObjectField(overlays, "QuickSettingsShade");
        Object notifOverlay = null;
        try {
            notifOverlay = XposedHelpers.getStaticObjectField(overlays, "NotificationsShade");
        } catch (Throwable ignored) {}
        final Object notificationsOverlay = notifOverlay;

        Class<?> scope = loader.loadClass(SCENE + "BaseContentScope");
        Method getLayoutState = scope.getMethod("getLayoutState");
        Method getTransition = getLayoutState.getReturnType().getMethod("getTransitionState");
        Method getOverlays = getTransition.getReturnType().getMethod("getCurrentOverlays");
        Class<?> transition = loader.loadClass(SCENE + "content.state.TransitionState$Transition");
        Method getFrom = transition.getMethod("getFromContent");
        Method getTo = transition.getMethod("getToContent");
        Method getProgress = transition.getMethod("getProgress");

        sQsOverlay = qsOverlay;
        sNotifOverlay = notificationsOverlay;
        sGetTransitionState = getTransition;
        sGetCurrentOverlays = getOverlays;
        sTransitionClass = transition;
        sGetFromContent = getFrom;
        sGetToContent = getTo;
        sGetProgress = getProgress;

        Class<?> composer = loader.loadClass("androidx.compose.runtime.Composer");
        Method rememberSpec = overlay.getDeclaredMethod("rememberShadeExpansionMotion-ziNgDLE",
                boolean.class, float.class, composer, int.class);
        Method renderOverlay = namedMethod(overlayKt, "OverlayShade");

        Class<?> edgeNode = loader.loadClass(MECHANICS + "EdgeContainerExpansionBackgroundNode");
        Field nodeSpec = edgeNode.getDeclaredField("spec");
        Field nodeLayer = edgeNode.getDeclaredField("graphicsLayer");
        nodeSpec.setAccessible(true);
        nodeLayer.setAccessible(true);
        Class<?> drawScope = loader.loadClass("androidx.compose.ui.graphics.drawscope.ContentDrawScope");
        Method getSize = drawScope.getMethod("getSize-NH-jbRc");
        Method getDensity = drawScope.getMethod("getDensity");
        Class<?> composeEffect = loader.loadClass("androidx.compose.ui.graphics.RenderEffect");
        Constructor<?> wrapEffect = loader.loadClass("androidx.compose.ui.graphics.AndroidRenderEffect")
                .getConstructor(RenderEffect.class);
        Method setEffect = nodeLayer.getType().getMethod("setRenderEffect", composeEffect);
        Method drawEdge = edgeNode.getDeclaredMethod("draw", drawScope);
        Class<?> delegatableNodeCls = loader.loadClass("androidx.compose.ui.node.DelegatableNode");
        Method requireLayoutCoords = loader.loadClass("androidx.compose.ui.node.DelegatableNodeKt")
                .getMethod("requireLayoutCoordinates", delegatableNodeCls);
        Method localToRoot = loader.loadClass("androidx.compose.ui.layout.LayoutCoordinates")
                .getMethod("localToRoot-MK-Hz9U", long.class);
        ThreadLocal<SpecBinding> currentBinding = new ThreadLocal<>();
        Map<Object, EdgeEffect> layerEffects = new WeakHashMap<>();
        try {
            installNavigationShade(loader, currentBinding);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError exception) {
            Log.w(TAG, "Quick Settings navigation shade unavailable", exception);
        }

        XposedBridge.deoptimizeMethod(renderOverlay);
        final SpecBinding[] cachedBindings = new SpecBinding[2];
        XposedBridge.hookMethod(renderOverlay, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) throws ReflectiveOperationException {
                param.setObjectExtra("previousShadeBinding", currentBinding.get());
                Object panel = param.args[1];
                if (qsPanel.equals(panel)) {
                    Object state = getLayoutState.invoke(param.args[0]);
                    qsLayoutState = new WeakReference<>(state);
                    SpecBinding b = cachedBindings[0];
                    if (b == null || b.layoutState.get() != state) {
                        b = new SpecBinding(state, false);
                        cachedBindings[0] = b;
                    }
                    currentBinding.set(b);
                    ShadeEntranceAnimations.onShadeObserved(false);
                } else if (notificationsPanel != null && notificationsPanel.equals(panel)) {
                    Object state = getLayoutState.invoke(param.args[0]);
                    notifLayoutState = new WeakReference<>(state);
                    SpecBinding b = cachedBindings[1];
                    if (b == null || b.layoutState.get() != state) {
                        b = new SpecBinding(state, true);
                        cachedBindings[1] = b;
                    }
                    currentBinding.set(b);
                    ShadeEntranceAnimations.onShadeObserved(true);
                } else {
                    currentBinding.remove();
                }
            }

            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                Object previous = param.getObjectExtra("previousShadeBinding");
                if (previous == null) currentBinding.remove();
                else currentBinding.set((SpecBinding) previous);
            }
        });
        XposedBridge.hookMethod(rememberSpec, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                Object spec = param.getResult();
                SpecBinding binding = currentBinding.get();
                if (spec != null && binding != null && specBindings.get(spec) != binding) {
                    specBindings.put(spec, binding);
                }
            }
        });
        XposedBridge.hookMethod(drawEdge, new XC_MethodHook() {
            private boolean loggedQs;
            private boolean loggedNotif;
            private boolean failed;

            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (failed) return;
                try {
                    Object layer = nodeLayer.get(param.thisObject);
                    if (layer == null) return;
                    Object spec = nodeSpec.get(param.thisObject);
                    SpecBinding binding = specBindings.get(spec);
                    Object state = binding != null ? binding.layoutState.get() : null;
                    EdgeEffect effect = layerEffects.get(layer);
                    Object drawing = param.args[0];
                    long size = (Long) getSize.invoke(drawing);
                    float width = Float.intBitsToFloat((int) (size >>> 32));
                    float height = Float.intBitsToFloat((int) size);

                    float strength = 0f;
                    float openEdge = 0f;
                    float blurScale = 1f;
                    float darken = 0.22f;
                    float fadeDp = 60f;
                    boolean trackNotifBottom = false;
                    if (state != null) {
                        boolean isNotif = binding.notifications;
                        ShadeEntranceAnimations.onShadeObserved(isNotif);
                        Object overlayKey = isNotif ? notificationsOverlay : qsOverlay;
                        if (overlayKey != null) {
                            Object current = getTransition.invoke(state);
                            if (transition.isInstance(current)
                                    && (overlayKey.equals(getFrom.invoke(current))
                                    || overlayKey.equals(getTo.invoke(current)))) {
                                float progress = (Float) getProgress.invoke(current);
                                float openness = overlayKey.equals(getTo.invoke(current)) ? progress : 1f - progress;
                                if (!isNotif) {
                                    float settled = Math.max(0f, Math.min(1f, (openness - 0.77f) / 0.23f));
                                    openEdge = settled * settled * (3f - 2f * settled);
                                    strength = Math.max(0f, Math.min(1f, Math.min(progress, 1f - progress) / 0.13f));
                                    strength = Math.max(strength, openEdge);
                                } else {
                                    trackNotifBottom = true;
                                    int mode = NotificationShadeMotion.getNotificationBottomMode();
                                    boolean opening = overlayKey.equals(getTo.invoke(current));
                                    if (opening) {
                                        float rampIn = Math.min(1f, openness / 0.08f);
                                        if (mode >= 2) {
                                            float settled = Math.max(0f, Math.min(1f, (openness - 0.77f) / 0.23f));
                                            openEdge = settled * settled * (3f - 2f * settled);
                                            strength = Math.max(rampIn, openEdge);
                                            darken = 0.30f;
                                            fadeDp = 48f;
                                        } else if (mode == 1) {
                                            float settled = Math.max(0f, Math.min(1f, (openness - 0.77f) / 0.23f));
                                            openEdge = settled * settled * (3f - 2f * settled);
                                            strength = Math.max(rampIn * 0.75f, openEdge);
                                            blurScale = 0.72f;
                                            darken = 0.38f;
                                            fadeDp = 18f;
                                        } else {
                                            float fadeOut = Math.max(0f, Math.min(1f, (1f - openness) / 0.14f));
                                            strength = rampIn * fadeOut;
                                            darken = 0.28f;
                                            fadeDp = 42f;
                                        }
                                    } else {
                                        // Closing: bring up blur & darken smoothly as bottom edge sweeps upward.
                                        float startFade = Math.min(1f, (1f - openness) / 0.06f);
                                        float endFade = Math.min(1f, openness / 0.08f);
                                        strength = startFade * endFade;
                                        darken = 0.32f;
                                        fadeDp = 48f;
                                    }
                                }
                            } else if (current != null && ((Set<?>) getOverlays.invoke(current)).contains(overlayKey)) {
                                if (!isNotif) {
                                    openEdge = 1f;
                                    strength = 1f;
                                } else {
                                    trackNotifBottom = true;
                                    int mode = NotificationShadeMotion.getNotificationBottomMode();
                                    if (mode >= 2) {
                                        openEdge = 1f;
                                        strength = 1f;
                                        darken = 0.30f;
                                        fadeDp = 48f;
                                    } else if (mode == 1) {
                                        openEdge = 1f;
                                        strength = 1f;
                                        blurScale = 0.72f;
                                        darken = 0.38f;
                                        fadeDp = 18f;
                                    }
                                }
                            }
                        }
                        if (isNotif) {
                            if (trackNotifBottom && Float.isFinite(height) && height > 0f) {
                                try {
                                    Object coords = requireLayoutCoords.invoke(null, param.thisObject);
                                    long bottomOffset = Float.floatToRawIntBits(height) & 0xffffffffL;
                                    long rootPt = (Long) localToRoot.invoke(coords, bottomOffset);
                                    sNotifPanelBottomRootY = Float.intBitsToFloat((int) (rootPt & 0xffffffffL));
                                } catch (Throwable ignored) {
                                    sNotifPanelBottomRootY = Float.NaN;
                                }
                            } else {
                                sNotifPanelBottomRootY = Float.NaN;
                            }
                        }
                    }
                    if (strength <= 0f) {
                        if (effect != null && effect.enabled) {
                            setEffect.invoke(layer, (Object) null);
                            effect.enabled = false;
                        }
                        return;
                    }

                    if (width < 1f || height < 1f || !Float.isFinite(width) || !Float.isFinite(height)) return;
                    if (effect == null) {
                        effect = new EdgeEffect();
                        layerEffects.put(layer, effect);
                    }
                    float density = (Float) getDensity.invoke(drawing);
                    float band = Math.min(height, BAND_DP * density);
                    int alphaStep = Math.max(1, Math.round(strength * 16f));
                    int inset = Math.round(openEdge * (fadeDp <= 20f ? 2f : 8f) * density);
                    int blurStep = Math.round(blurScale * 16f);
                    int darkStep = Math.round(darken * 20f);
                    int fadePx = Math.round(fadeDp * density);
                    if (effect.enabled && effect.size == size && effect.density == density
                            && effect.alphaStep == alphaStep && effect.inset == inset
                            && effect.blurStep == blurStep && effect.darkStep == darkStep
                            && effect.fadePx == fadePx) return;
                    effect.shader.setFloatUniform("viewport", width, height);
                    effect.shader.setFloatUniform("band", band);
                    effect.shader.setFloatUniform("density", density);
                    effect.shader.setFloatUniform("strength", alphaStep / 16f);
                    effect.shader.setFloatUniform("edgeInset", inset);
                    effect.shader.setFloatUniform("blurScale", blurStep / 16f);
                    effect.shader.setFloatUniform("darken", darkStep / 20f);
                    effect.shader.setFloatUniform("fadeDist", fadePx);
                    Object renderEffect = wrapEffect.newInstance(RenderEffect.createRuntimeShaderEffect(effect.shader, "panel"));
                    setEffect.invoke(layer, renderEffect);
                    effect.enabled = true;
                    effect.size = size;
                    effect.density = density;
                    effect.alphaStep = alphaStep;
                    effect.inset = inset;
                    effect.blurStep = blurStep;
                    effect.darkStep = darkStep;
                    effect.fadePx = fadePx;
                    if (binding.notifications && !loggedNotif) {
                        loggedNotif = true;
                        Log.i(TAG, "Notification panel edge blur rendered with " + (int) BAND_DP + "dp band");
                    } else if (!binding.notifications && !loggedQs) {
                        loggedQs = true;
                        Log.i(TAG, "Quick Settings edge blur rendered with " + (int) BAND_DP + "dp band");
                    }
                } catch (ReflectiveOperationException | RuntimeException | LinkageError exception) {
                    failed = true;
                    Log.w(TAG, "Shade edge blur failed", exception);
                }
            }
        });
        Log.i(TAG, "Shade edge blur hooks installed");
    }

    static float getNotifPanelBottomRootY() {
        return sNotifPanelBottomRootY;
    }

    static boolean queryOverlayState(boolean notifications, float[] outState) {
        if (outState == null || outState.length < 3) return false;
        outState[0] = 0f;
        outState[1] = 0f;
        outState[2] = 0f;
        Object state = notifications ? notifLayoutState.get() : qsLayoutState.get();
        Object overlayKey = notifications ? sNotifOverlay : sQsOverlay;
        if (state == null || overlayKey == null || sGetTransitionState == null) return false;
        try {
            Object current = sGetTransitionState.invoke(state);
            if (sTransitionClass.isInstance(current)
                    && (overlayKey.equals(sGetFromContent.invoke(current))
                    || overlayKey.equals(sGetToContent.invoke(current)))) {
                float progress = (Float) sGetProgress.invoke(current);
                boolean opening = overlayKey.equals(sGetToContent.invoke(current));
                outState[0] = opening ? progress : 1f - progress;
                outState[1] = 1f;
                outState[2] = opening ? 1f : 0f;
                return true;
            }
            if (current != null && ((Set<?>) sGetCurrentOverlays.invoke(current)).contains(overlayKey)) {
                outState[0] = 1f;
                outState[1] = 0f;
                outState[2] = 1f;
                return true;
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    static void recordLayoutState(boolean notifications, Object state) {
        if (state == null) return;
        if (notifications) notifLayoutState = new WeakReference<>(state);
        else qsLayoutState = new WeakReference<>(state);
    }

    private static void installNavigationShade(ClassLoader loader, ThreadLocal<SpecBinding> currentBinding)
            throws ReflectiveOperationException {
        Class<?> modifier = loader.loadClass("androidx.compose.ui.Modifier");
        Class<?> function = loader.loadClass("kotlin.jvm.functions.Function1");
        Class<?> drawScope = loader.loadClass("androidx.compose.ui.graphics.drawscope.DrawScope");
        Method getSize = drawScope.getMethod("getSize-NH-jbRc");
        Method getDensity = drawScope.getMethod("getDensity");
        Method getContext = drawScope.getMethod("getDrawContext");
        Method getCanvas = getContext.getReturnType().getMethod("getCanvas");
        Method drawBehind = loader.loadClass("androidx.compose.ui.draw.DrawModifierKt")
                .getMethod("drawBehind", modifier, function);
        Object empty = modifier.getField("Companion").get(null);
        Object unit = loader.loadClass("kotlin.Unit").getField("INSTANCE").get(null);
        Object draw = Proxy.newProxyInstance(loader, new Class<?>[] { function },
                new java.lang.reflect.InvocationHandler() {
                    private final Paint paint = new Paint();
                    private float lastHeight;
                    private float lastBand;
                    private boolean logged;
                    private boolean failed;

                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) {
                        switch (method.getName()) {
                            case "hashCode": return System.identityHashCode(proxy);
                            case "equals": return proxy == args[0];
                            case "toString": return "Quick Settings navigation scrim";
                            case "invoke": break;
                            default: return unit;
                        }
                        if (failed) return unit;
                        try {
                            Object scope = args[0];
                            Canvas canvas = XposedInit.getNativeCanvas(getCanvas.invoke(getContext.invoke(scope)));
                            if (canvas == null) return unit;
                            long size = (Long) getSize.invoke(scope);
                            float width = Float.intBitsToFloat((int) (size >>> 32));
                            float height = Float.intBitsToFloat((int) size);
                            float band = Math.min(height, 68f * (Float) getDensity.invoke(scope));
                            if (!Float.isFinite(height) || band < 1f) return unit;
                            if (height != lastHeight || band != lastBand) {
                                paint.setShader(new LinearGradient(0, height - band, 0, height,
                                        new int[] {0x00000000, 0x18000000, 0x48000000},
                                        new float[] {0f, 0.54f, 1f}, Shader.TileMode.CLAMP));
                                lastHeight = height;
                                lastBand = band;
                            }
                            canvas.drawRect(0, height - band, width, height, paint);
                            if (!logged) {
                                logged = true;
                                Log.i(TAG, "Quick Settings navigation shade rendered");
                            }
                        } catch (ReflectiveOperationException | RuntimeException | LinkageError exception) {
                            failed = true;
                            Log.w(TAG, "Quick Settings navigation shade failed", exception);
                        }
                        return unit;
                    }
                });
        Method then = modifier.getMethod("then", modifier);
        Object gradient = drawBehind.invoke(null, empty, draw);
        Method scrim = namedMethod(loader.loadClass(SHADE + "OverlayScrimKt"), "OverlayScrim");
        XposedBridge.hookMethod(scrim, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) throws ReflectiveOperationException {
                if (currentBinding.get() == null) return;
                Object original = param.args[3];
                param.args[3] = original == null ? gradient : then.invoke(original, gradient);
                param.args[6] = (Integer) param.args[6] & ~(1 << 2);
                param.args[5] = (Integer) param.args[5] & ~(0xe << 9);
            }
        });
    }

    private static Method namedMethod(Class<?> type, String name) throws NoSuchMethodException {
        for (Method method : type.getDeclaredMethods()) {
            if (method.getName().equals(name)) return method;
        }
        throw new NoSuchMethodException(name);
    }

    private static final class SpecBinding {
        final WeakReference<Object> layoutState;
        final boolean notifications;

        SpecBinding(Object layoutState, boolean notifications) {
            this.layoutState = new WeakReference<>(layoutState);
            this.notifications = notifications;
        }
    }

    private static final class EdgeEffect {
        final RuntimeShader shader = new RuntimeShader(SHADER);
        boolean enabled;
        long size;
        float density;
        int alphaStep;
        int inset;
        int blurStep;
        int darkStep;
        int fadePx;
    }
}
