package com.nothing.blurshortcuts;

import android.graphics.RenderEffect;
import android.graphics.RuntimeShader;
import android.util.Log;
import android.view.View;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.WeakHashMap;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

final class NotificationShadeMotion {
    private static final String TAG = "NothingBlurPanels";
    private static final String NOTIFICATIONS = "com.android.systemui.notifications.ui.composable.NotificationsShadeOverlay";
    private static final String QUICK_SETTINGS = "com.android.systemui.qs.ui.composable.QuickSettingsShadeOverlay";
    private static final String EDGE = """
            uniform shader stack;
            uniform float top;
            uniform float density;

            half4 main(float2 p) {
                half4 original = stack.eval(p);
                float distance = p.y - top;
                if (distance >= 28.0 * density) return original;
                if (distance <= 0.0) return half4(0.0);
                float2 step = float2(0.0, min(1.2, 0.55 * density));
                half4 soft = original * 0.375
                        + (stack.eval(p + step) + stack.eval(p - step)) * 0.25
                        + (stack.eval(p + step * 2.0) + stack.eval(p - step * 2.0)) * 0.0625;
                float blur = 1.0 - smoothstep(0.0, 28.0 * density, distance);
                return mix(original, soft, half(blur)) * half(smoothstep(0.0, 19.0 * density, distance));
            }
            """;

    private NotificationShadeMotion() {}

    static void install(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> notifications = loader.loadClass(NOTIFICATIONS);
        Class<?> quickSettings = loader.loadClass(QUICK_SETTINGS);
        Class<?> contentScope = loader.loadClass("com.android.compose.animation.scene.ContentScope");
        Class<?> graphics = loader.loadClass("androidx.compose.ui.graphics.GraphicsLayerScope");
        Class<?> state = loader.loadClass("androidx.compose.runtime.State");
        Method getValue = state.getMethod("getValue");
        Method getLayout = contentScope.getMethod("getLayoutState");
        Method getTransition = getLayout.getReturnType().getMethod("getCurrentTransition");
        Class<?> transition = getTransition.getReturnType();
        Method getFrom = transition.getMethod("getFromContent");
        Method getTo = transition.getMethod("getToContent");
        Method getProgress = transition.getMethod("getProgress");
        Method setAlpha = graphics.getMethod("setAlpha", float.class);
        Class<?> overlays = loader.loadClass("com.android.systemui.scene.shared.model.Overlays");
        Object notifKey = XposedHelpers.getStaticObjectField(overlays, "NotificationsShade");
        Object qsKey = XposedHelpers.getStaticObjectField(overlays, "QuickSettingsShade");

        installNotificationEdge(loader);
        installBackdrop(notifications.getDeclaredMethod("Content$lambda$82$lambda$26$lambda$25",
                contentScope, graphics), notifKey, qsKey, getLayout, getTransition, getFrom, getTo,
                getProgress, setAlpha, getValue, false);
        installBackdrop(quickSettings.getDeclaredMethod("ntContentBody$lambda$58$lambda$57$lambda$27$lambda$26",
                contentScope, state, graphics), qsKey, notifKey, getLayout, getTransition, getFrom, getTo,
                getProgress, setAlpha, getValue, true);
        Log.i(TAG, "Shade backdrop and notification edge motion hooks installed");
    }

    private static void installBackdrop(Method render, Object key, Object otherShade, Method getLayout,
            Method getTransition, Method getFrom, Method getTo, Method getProgress, Method setAlpha,
            Method getValue, boolean quickSettings) {
        XposedBridge.deoptimizeMethod(render);
        XposedBridge.hookMethod(render, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) throws ReflectiveOperationException {
                Object current = getTransition.invoke(getLayout.invoke(param.args[0]));
                if (current == null) return;
                Object from = getFrom.invoke(current);
                Object to = getTo.invoke(current);
                if (otherShade.equals(from) || otherShade.equals(to)) return;
                boolean opening = key.equals(to);
                if (!opening && !key.equals(from)) return;
                float progress = (Float) getProgress.invoke(current);
                float openness = opening ? progress : 1f - progress;
                float t = Math.max(0f, Math.min(1f, (openness - 0.35f) / 0.65f));
                float alpha = 0.5f + 0.5f * t * t * (3f - 2f * t);
                if (quickSettings) alpha *= ((Number) getValue.invoke(param.args[1])).floatValue();
                setAlpha.invoke(param.args[quickSettings ? 2 : 1], alpha);
            }
        });
    }

    private static void installNotificationEdge(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> stack = loader.loadClass("com.android.systemui.statusbar.notification.stack.NotificationStackScrollLayout");
        Field dualShade = field(stack, "mNtIsDualShade");
        Field expanded = field(stack, "mIsExpanded");
        Field status = field(stack, "mStatusBarState");
        Field roundedClip = field(stack, "mShouldUseRoundedRectClipping");
        Field clipTop = field(stack, "mRoundedRectClippingTop");
        Field launching = field(stack, "mLaunchingNotification");
        Map<View, StackEdge> edges = new WeakHashMap<>();

        Method beforeDraw = stack.getDeclaredMethod("onJustBeforeDraw");
        XposedBridge.deoptimizeMethod(stack.getDeclaredMethod("onDraw", android.graphics.Canvas.class));
        Method clipping = stack.getDeclaredMethod("setClippingShape", loader.loadClass(
                "com.android.systemui.statusbar.notification.stack.shared.model.ShadeScrimShape"));
        XC_MethodHook refresh = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) throws ReflectiveOperationException {
                View view = (View) param.thisObject;
                int statusBarState = status.getInt(view);
                int top = clipTop.getInt(view);
                boolean active = dualShade.getBoolean(view) && expanded.getBoolean(view)
                        && statusBarState == 0 && roundedClip.getBoolean(view)
                        && !launching.getBoolean(view) && top >= 0 && top < view.getHeight();
                StackEdge edge = edges.get(view);
                if (active) {
                    if (edge == null) {
                        edge = new StackEdge();
                        edges.put(view, edge);
                    }
                    edge.update(view, top);
                } else if (edge != null) {
                    edge.clear(view);
                }
            }
        };
        XposedBridge.hookMethod(beforeDraw, refresh);
        XposedBridge.hookMethod(clipping, refresh);
        Log.i(TAG, "Notification stack edge hooks installed");
    }

    private static Field field(Class<?> owner, String name) throws ReflectiveOperationException {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static final class StackEdge {
        private RuntimeShader shader;
        private int top;
        private float density;
        private boolean applied;
        private boolean failed;
        private boolean logged;

        void update(View view, int cutoff) {
            float scale = view.getResources().getDisplayMetrics().density;
            if (failed || (applied && cutoff == top && scale == density)) return;
            try {
                if (shader == null) shader = new RuntimeShader(EDGE);
                shader.setFloatUniform("density", scale);
                shader.setFloatUniform("top", cutoff);
                view.setRenderEffect(RenderEffect.createRuntimeShaderEffect(shader, "stack"));
                top = cutoff;
                density = scale;
                applied = true;
                if (!logged) {
                    logged = true;
                    Log.i(TAG, "Notification top edge blur rendered at " + cutoff + "px");
                }
            } catch (RuntimeException | LinkageError exception) {
                failed = true;
                Log.w(TAG, "Notification top edge blur failed", exception);
            }
        }

        void clear(View view) {
            if (applied) {
                applied = false;
                view.setRenderEffect(null);
            }
        }
    }
}
