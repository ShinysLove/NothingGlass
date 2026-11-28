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
    private static final float BAND_DP = 96f;
    private static WeakReference<Object> shadeSpec = new WeakReference<>(null);
    private static WeakReference<Object> shadeLayout = new WeakReference<>(null);

    private static final String SHADER = """
            uniform shader panel;
            uniform float2 viewport;
            uniform float band;
            uniform float density;
            uniform float strength;
            uniform float edgeInset;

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
                if (p.y >= viewport.y) return half4(0.0);
                float distance = max(0.0, viewport.y - p.y);
                half4 original = samplePanel(p);
                if (distance >= band) return original;

                float edge = 1.0 - smoothstep(0.0, band, distance);
                float weight = edge * strength;
                if (weight < 0.01) return original;

                // Sample at roughly one-pixel intervals with precomputed Gaussian weights.
                float s1 = min(1.25, 0.55 * density);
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
                half4 result = mix(original, blurred, half(weight));
                result.rgb *= half(1.0 - 0.20 * weight * edge);
                float visible = smoothstep(edgeInset, edgeInset + 34.0 * density, distance);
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
                half4 original = tap(p);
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

    private QuickSettingsEdgeBlur() {}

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
        Method getMode = workspace.getMethod("getOperationMode");
        Method isDual = workspace.getMethod("isDualShadeEnabled");
        Object unit = loader.loadClass("kotlin.Unit").getField("INSTANCE").get(null);
        Method renderGrid = namedMethod(grid, "InfiniteScrollWorkspace$lambda$129$lambda$128");
        Method verticalScroll = scrollKt.getDeclaredMethod("verticalScroll$default",
                modifier, scrollState, loader.loadClass("androidx.compose.foundation.OverscrollEffect"),
                boolean.class, loader.loadClass("androidx.compose.foundation.gestures.FlingBehavior"),
                boolean.class, int.class, Object.class);
        ThreadLocal<Object> activeScroll = new ThreadLocal<>();
        Map<Object, Object> layerBlocks = new WeakHashMap<>();

        XposedBridge.deoptimizeMethod(renderGrid);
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
        XposedBridge.hookMethod(verticalScroll, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) throws ReflectiveOperationException {
                Object state = param.args[1];
                if (state == null || state != activeScroll.get()) return;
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
            }
        });
    }

    static void install(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> overlay = loader.loadClass(SHADE + "OverlayShade");
        Class<?> overlayKt = loader.loadClass(SHADE + "OverlayShadeKt");
        Class<?> panelElements = loader.loadClass("com.android.systemui.qs.ui.composable.QuickSettingsShade$Elements");
        Object qsPanel = panelElements.getMethod("getPanel").invoke(panelElements.getField("INSTANCE").get(null));
        Class<?> overlays = loader.loadClass("com.android.systemui.scene.shared.model.Overlays");
        Object qsOverlay = XposedHelpers.getStaticObjectField(overlays, "QuickSettingsShade");
        Class<?> scope = loader.loadClass(SCENE + "BaseContentScope");
        Method getLayoutState = scope.getMethod("getLayoutState");
        Method getTransition = getLayoutState.getReturnType().getMethod("getTransitionState");
        Method getOverlays = getTransition.getReturnType().getMethod("getCurrentOverlays");
        Class<?> transition = loader.loadClass(SCENE + "content.state.TransitionState$Transition");
        Method getFrom = transition.getMethod("getFromContent");
        Method getTo = transition.getMethod("getToContent");
        Method getProgress = transition.getMethod("getProgress");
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
        ThreadLocal<Object> layoutState = new ThreadLocal<>();
        Map<Object, EdgeEffect> layerEffects = new WeakHashMap<>();
        try {
            installNavigationShade(loader, layoutState);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError exception) {
            Log.w(TAG, "Quick Settings navigation shade unavailable", exception);
        }

        XposedBridge.deoptimizeMethod(renderOverlay);
        XposedBridge.hookMethod(renderOverlay, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) throws ReflectiveOperationException {
                param.setObjectExtra("previousQsLayoutState", layoutState.get());
                if (qsPanel.equals(param.args[1])) {
                    layoutState.set(getLayoutState.invoke(param.args[0]));
                } else {
                    layoutState.remove();
                }
            }

            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                Object previous = param.getObjectExtra("previousQsLayoutState");
                if (previous == null) layoutState.remove();
                else layoutState.set(previous);
            }
        });
        XposedBridge.hookMethod(rememberSpec, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                Object spec = param.getResult();
                Object state = layoutState.get();
                if (spec != null && state != null && (shadeSpec.get() != spec || shadeLayout.get() != state)) {
                    shadeSpec = new WeakReference<>(spec);
                    shadeLayout = new WeakReference<>(state);
                }
            }
        });
        XposedBridge.hookMethod(drawEdge, new XC_MethodHook() {
            private boolean logged;
            private boolean failed;

            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (failed) return;
                try {
                    Object layer = nodeLayer.get(param.thisObject);
                    if (layer == null) return;
                    Object spec = nodeSpec.get(param.thisObject);
                    Object state = shadeSpec.get() == spec ? shadeLayout.get() : null;
                    EdgeEffect effect = layerEffects.get(layer);
                    float strength = 0f;
                    float openEdge = 0f;
                    if (state != null) {
                        Object current = getTransition.invoke(state);
                        if (transition.isInstance(current)
                                && (qsOverlay.equals(getFrom.invoke(current)) || qsOverlay.equals(getTo.invoke(current)))) {
                            float progress = (Float) getProgress.invoke(current);
                            float openness = qsOverlay.equals(getTo.invoke(current)) ? progress : 1f - progress;
                            float settled = Math.max(0f, Math.min(1f, (openness - 0.77f) / 0.23f));
                            openEdge = settled * settled * (3f - 2f * settled);
                            strength = Math.max(0f, Math.min(1f, Math.min(progress, 1f - progress) / 0.13f));
                            strength = Math.max(strength, openEdge);
                        } else if (current != null && ((Set<?>) getOverlays.invoke(current)).contains(qsOverlay)) {
                            openEdge = 1f;
                            strength = 1f;
                        }
                    }
                    if (strength <= 0f) {
                        if (effect != null && effect.enabled) {
                            setEffect.invoke(layer, (Object) null);
                            effect.enabled = false;
                        }
                        return;
                    }

                    Object drawing = param.args[0];
                    long size = (Long) getSize.invoke(drawing);
                    float width = Float.intBitsToFloat((int) (size >>> 32));
                    float height = Float.intBitsToFloat((int) size);
                    if (width < 1f || height < 1f || !Float.isFinite(width) || !Float.isFinite(height)) return;
                    if (effect == null) {
                        effect = new EdgeEffect();
                        layerEffects.put(layer, effect);
                    }
                    float density = (Float) getDensity.invoke(drawing);
                    float band = Math.min(height, BAND_DP * density);
                    int alphaStep = Math.max(1, Math.round(strength * 16f));
                    int inset = Math.round(openEdge * 8f * density);
                    if (effect.enabled && effect.size == size && effect.density == density
                            && effect.alphaStep == alphaStep && effect.inset == inset) return;
                    effect.shader.setFloatUniform("viewport", width, height);
                    effect.shader.setFloatUniform("band", band);
                    effect.shader.setFloatUniform("density", density);
                    effect.shader.setFloatUniform("strength", alphaStep / 16f);
                    effect.shader.setFloatUniform("edgeInset", inset);
                    Object renderEffect = wrapEffect.newInstance(RenderEffect.createRuntimeShaderEffect(effect.shader, "panel"));
                    setEffect.invoke(layer, renderEffect);
                    effect.enabled = true;
                    effect.size = size;
                    effect.density = density;
                    effect.alphaStep = alphaStep;
                    effect.inset = inset;
                    if (!logged) {
                        logged = true;
                        Log.i(TAG, "Quick Settings edge blur rendered with " + (int) BAND_DP + "dp band");
                    }
                } catch (ReflectiveOperationException | RuntimeException | LinkageError exception) {
                    failed = true;
                    Log.w(TAG, "Quick Settings edge blur failed", exception);
                }
            }
        });
        Log.i(TAG, "Quick Settings edge blur hooks installed");
    }

    private static void installNavigationShade(ClassLoader loader, ThreadLocal<Object> layoutState)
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
                if (layoutState.get() == null) return;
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

    private static final class EdgeEffect {
        final RuntimeShader shader = new RuntimeShader(SHADER);
        boolean enabled;
        long size;
        float density;
        int alphaStep;
        int inset;
    }
}
