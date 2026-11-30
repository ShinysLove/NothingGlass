package com.nothing.blurshortcuts;

import android.animation.ValueAnimator;
import android.content.res.Resources;
import android.graphics.Camera;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.RenderEffect;
import android.graphics.RuntimeShader;
import android.util.Log;
import android.view.Choreographer;
import android.view.View;
import android.view.ViewGroup;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * Adds a tilted Y+X progressive scale/fade entrance for Quick Settings tiles,
 * QS/Notification media widgets, and Notification stack rows.
 */
final class ShadeEntranceAnimations {
    private static final String TAG = "NothingBlurPanels";
    private static final int SPRING_SLOTS = 24;
    private static final float OPEN_STIFFNESS = 420f;
    private static final float CLOSE_STIFFNESS = 1400f;
    private static final float OPEN_DAMPING_RATIO = 0.70f;
    private static final float CLOSE_DAMPING_RATIO = 0.94f;
    private static final float CAMERA_DISTANCE = 18f;
    private static final long ORIGIN_TOP_ANCHOR =
            ((long) Float.floatToRawIntBits(0.5f) << 32)
            | (Float.floatToRawIntBits(0.15f) & 0xffffffffL);

    private static final SpringBank qsSpring = new SpringBank(false);
    private static final SpringBank notifSpring = new SpringBank(true);

    private static volatile Object qsFrameTickState;
    private static volatile Object notifFrameTickState;
    private static volatile MethodHandle getFloatStateHandle;
    private static volatile MethodHandle setFloatStateHandle;
    private static volatile WeakReference<View> activeNssl = new WeakReference<>(null);
    private static volatile boolean notifMediaVisible;
    private static volatile float shadeMediaPlacedTopY = Float.NaN;
    private static volatile int shadeMediaPlacedH;
    private static volatile float cachedDensity = 2.75f;

    private ShadeEntranceAnimations() {}

    static void install(ClassLoader loader) {
        try {
            cachedDensity = Resources.getSystem().getDisplayMetrics().density;
        } catch (Throwable ignored) {}

        try {
            initSnapshotTick(loader);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError exception) {
            Log.w(TAG, "Shade entrance animation state unavailable", exception);
            return;
        }

        try {
            installQuickSettingsTiles(loader);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError exception) {
            Log.w(TAG, "QS tile entrance animation unavailable", exception);
        }

        try {
            installMediaCards(loader);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError exception) {
            Log.w(TAG, "Media widget entrance animation unavailable", exception);
        }

        try {
            installBrightnessSlider(loader);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError exception) {
            Log.w(TAG, "QS brightness entrance animation unavailable", exception);
        }

        try {
            installNotificationStack(loader);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError exception) {
            Log.w(TAG, "Notification stack entrance animation unavailable", exception);
        }
    }

    static void onShadeObserved(boolean notifications) {
        if (!ValueAnimator.areAnimatorsEnabled()) return;
        if (notifications) notifSpring.syncAndSchedule();
        else qsSpring.syncAndSchedule();
    }

    private static void initSnapshotTick(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> snapKt = loader.loadClass("androidx.compose.runtime.PrimitiveSnapshotStateKt");
        Class<?> mutableFloat = loader.loadClass("androidx.compose.runtime.MutableFloatState");
        MethodHandles.Lookup lookup = MethodHandles.publicLookup();
        getFloatStateHandle = lookup.unreflect(mutableFloat.getMethod("getFloatValue"));
        setFloatStateHandle = lookup.unreflect(mutableFloat.getMethod("setFloatValue", float.class));
        Method makeFloat = snapKt.getMethod("mutableFloatStateOf", float.class);
        qsFrameTickState = makeFloat.invoke(null, 0f);
        notifFrameTickState = makeFloat.invoke(null, 0f);
    }

    private static void installQuickSettingsTiles(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> draggable = loader.loadClass("com.nothing.systemui.qs.workspace.workspace.DraggableTileItemKt");
        Class<?> workspaceGrid = loader.loadClass("com.nothing.systemui.qs.workspace.workspace.InfiniteScrollWorkspaceKt");
        Class<?> itemInfoCls = loader.loadClass("com.nothing.systemui.qs.workspace.model.ItemInfo");
        Class<?> workspaceStateCls = loader.loadClass("com.nothing.systemui.qs.workspace.workspace.WorkspaceState");
        Class<?> dragCtrlCls = loader.loadClass("com.nothing.systemui.qs.workspace.drag.DragController");
        Class<?> modifierCls = loader.loadClass("androidx.compose.ui.Modifier");
        Class<?> composerCls = loader.loadClass("androidx.compose.runtime.Composer");
        Class<?> function1Cls = loader.loadClass("kotlin.jvm.functions.Function1");
        Class<?> function3Cls = loader.loadClass("kotlin.jvm.functions.Function3");
        Class<?> layerCls = loader.loadClass("androidx.compose.ui.graphics.GraphicsLayerScope");
        Method layerModifier = loader.loadClass("androidx.compose.ui.graphics.GraphicsLayerModifierKt")
                .getMethod("graphicsLayer", modifierCls, function1Cls);
        Method thenMethod = modifierCls.getMethod("then", modifierCls);
        Object emptyModifier = modifierCls.getField("Companion").get(null);
        Object unit = loader.loadClass("kotlin.Unit").getField("INSTANCE").get(null);

        MethodHandles.Lookup lookup = MethodHandles.publicLookup();
        MethodHandle getId = lookup.unreflect(itemInfoCls.getMethod("getId"));
        MethodHandle getCellX = lookup.unreflect(itemInfoCls.getMethod("getCellX"));
        MethodHandle getCellY = lookup.unreflect(itemInfoCls.getMethod("getCellY"));
        MethodHandle getMode = lookup.unreflect(workspaceStateCls.getMethod("getOperationMode"));
        MethodHandle isDragEnabled = lookup.unreflect(workspaceStateCls.getMethod("isDragEnabled"));

        LayerAccess layerAccess = new LayerAccess(layerCls, null);

        Method caller = workspaceGrid.getDeclaredMethod(
                "InfiniteScrollWorkspace$lambda$129$lambda$128$lambda$127$lambda$126$lambda$125$lambda$124",
                loader.loadClass("androidx.compose.runtime.State"), float.class, float.class, float.class, float.class,
                workspaceStateCls, dragCtrlCls, function3Cls, function1Cls, function1Cls, function1Cls,
                loader.loadClass("androidx.compose.runtime.State"), composerCls, int.class);
        XposedBridge.deoptimizeMethod(caller);

        Method renderTile = draggable.getDeclaredMethod("DraggableTileItem-mVzcFno",
                itemInfoCls, float.class, float.class, float.class, float.class,
                workspaceStateCls, int.class, dragCtrlCls, boolean.class, function3Cls,
                modifierCls, function1Cls, function1Cls, boolean.class,
                composerCls, int.class, int.class, int.class);

        Map<Integer, TileAnimHolder> holders = new ConcurrentHashMap<>();

        XposedBridge.hookMethod(renderTile, new XC_MethodHook() {
            private boolean logged;

            @Override
            protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                if (!ValueAnimator.areAnimatorsEnabled()) return;
                Object itemInfo = param.args[0];
                Object wsState = param.args[5];
                if (itemInfo == null || wsState == null) return;
                boolean qsMode = "QS".equals(((Enum<?>) getMode.invoke(wsState)).name());
                boolean dragging = Boolean.TRUE.equals(param.args[8])
                        || Boolean.TRUE.equals(param.args[13])
                        || (boolean) isDragEnabled.invoke(wsState);
                int id = (int) getId.invoke(itemInfo);
                int cellX = (int) getCellX.invoke(itemInfo);
                int cellY = (int) getCellY.invoke(itemInfo);

                TileAnimHolder holder = holders.get(id);
                if (holder == null) {
                    holder = new TileAnimHolder();
                    final TileAnimHolder target = holder;
                    Object block = Proxy.newProxyInstance(loader, new Class<?>[] { function1Cls },
                            new InvocationHandler() {
                                private boolean wasApplied;

                                @Override
                                public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
                                    if (!"invoke".equals(method.getName())) {
                                        return handleObjectMethod(proxy, method, args, "QsTileEntranceLayer", unit);
                                    }
                                    getFloatStateHandle.invoke(qsFrameTickState);
                                    Object scope = args[0];
                                    if (target.bypass || !ValueAnimator.areAnimatorsEnabled() || qsSpring.isIdleOpen()) {
                                        if (wasApplied) {
                                            wasApplied = false;
                                            layerAccess.reset(scope);
                                        }
                                        return unit;
                                    }
                                    float s = qsSpring.getSlot(target.slot);
                                    boolean closing = qsSpring.isClosing();
                                    float scale = closing ? (0.40f + 0.60f * s) : (0.62f + 0.38f * s);
                                    float alpha = closing
                                            ? Math.max(0f, Math.min(1f, s * 1.15f))
                                            : Math.max(0f, Math.min(1f, 0.18f + s * 1.30f));
                                    float ty = (closing ? -34f : -16f) * cachedDensity * (1f - s);
                                    float rx = (closing ? -18f : -6f) * (1f - s);
                                    layerAccess.apply(scope, scale, alpha, ty, rx, !wasApplied);
                                    wasApplied = true;
                                    return unit;
                                }
                            });
                    holder.modifier = layerModifier.invoke(null, emptyModifier, block);
                    holders.put(id, holder);
                }
                // Sloped diagonal coordinate: top rows reach 1.0 early, lower & corner tiles scale smaller.
                float diag = Math.max(0.12f, Math.min(1f, 0.12f + cellY * 0.16f + cellX * 0.045f));
                holder.slot = SpringBank.toSlot(diag);
                holder.bypass = !qsMode || dragging;

                Object orig = param.args[10];
                param.args[10] = orig == null ? holder.modifier : thenMethod.invoke(orig, holder.modifier);
                param.args[17] = (Integer) param.args[17] & ~(1 << 10);
                if (!logged) {
                    logged = true;
                    Log.i(TAG, "QS tile entrance animation attached");
                }
            }
        });
    }

    private static void installMediaCards(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> mediaKt = loader.loadClass("com.android.systemui.media.remedia.ui.compose.MediaKt");
        Class<?> qsLayoutKt = loader.loadClass("com.android.systemui.qs.ui.composable.QuickSettingsShadeOverlayKt");
        Class<?> notifOverlay = loader.loadClass("com.android.systemui.notifications.ui.composable.NotificationsShadeOverlay");
        Class<?> locationCls = loader.loadClass("com.android.systemui.media.remedia.ui.compose.Media$Location");
        Class<?> modifierCls = loader.loadClass("androidx.compose.ui.Modifier");
        Class<?> function1Cls = loader.loadClass("kotlin.jvm.functions.Function1");
        Class<?> layerCls = loader.loadClass("androidx.compose.ui.graphics.GraphicsLayerScope");
        Class<?> composeEffectCls = loader.loadClass("androidx.compose.ui.graphics.RenderEffect");
        Constructor<?> wrapEffect = loader.loadClass("androidx.compose.ui.graphics.AndroidRenderEffect")
                .getConstructor(RenderEffect.class);
        Method layerModifier = loader.loadClass("androidx.compose.ui.graphics.GraphicsLayerModifierKt")
                .getMethod("graphicsLayer", modifierCls, function1Cls);
        Method onPlacedModifier = loader.loadClass("androidx.compose.ui.layout.OnGloballyPositionedModifierKt")
                .getMethod("onGloballyPositioned", modifierCls, function1Cls);
        Class<?> coordsCls = loader.loadClass("androidx.compose.ui.layout.LayoutCoordinates");
        Method getCoordSize = coordsCls.getMethod("getSize-YbymL2g");
        Method localToRoot = coordsCls.getMethod("localToRoot-MK-Hz9U", long.class);
        Method thenMethod = modifierCls.getMethod("then", modifierCls);
        Object emptyModifier = modifierCls.getField("Companion").get(null);
        Object unit = loader.loadClass("kotlin.Unit").getField("INSTANCE").get(null);
        Object locQs = Enum.valueOf((Class<Enum>) locationCls, "QS");
        Object locShade = Enum.valueOf((Class<Enum>) locationCls, "SHADE");
        LayerAccess layerAccess = new LayerAccess(layerCls, composeEffectCls);

        PanelGlassHooks.deoptimize(qsLayoutKt,
                "QuickSettingsLayout$lambda$185$lambda$184$lambda$162$lambda$161$lambda$160$lambda$159");
        PanelGlassHooks.deoptimize(notifOverlay,
                "Content$lambda$82$lambda$81$lambda$80$lambda$52$lambda$51");

        Object qsMediaLayer = createMediaLayerModifier(loader, layerModifier, emptyModifier,
                function1Cls, unit, layerAccess, wrapEffect, false);
        Object shadePlacedTracker = onPlacedModifier.invoke(null, emptyModifier,
                Proxy.newProxyInstance(loader, new Class<?>[] { function1Cls }, (proxy, method, args) -> {
                    if (!"invoke".equals(method.getName())) {
                        return handleObjectMethod(proxy, method, args, "ShadeMediaCoordsTracker", unit);
                    }
                    try {
                        Object coords = args[0];
                        long rootPt = (Long) localToRoot.invoke(coords, 0L);
                        long sz = (Long) getCoordSize.invoke(coords);
                        shadeMediaPlacedTopY = Float.intBitsToFloat((int) (rootPt & 0xffffffffL));
                        shadeMediaPlacedH = (int) sz;
                    } catch (Throwable ignored) {}
                    return unit;
                }));
        Object shadeMediaLayer = thenMethod.invoke(shadePlacedTracker, createMediaLayerModifier(loader,
                layerModifier, emptyModifier, function1Cls, unit, layerAccess, wrapEffect, true));

        Method mediaEntry = mediaKt.getDeclaredMethod("Media-fwlkeO0",
                loader.loadClass("com.android.systemui.media.remedia.ui.viewmodel.MediaViewModel$Factory"),
                loader.loadClass("com.android.systemui.media.remedia.ui.compose.MediaPresentationStyle"),
                loader.loadClass("com.android.systemui.media.remedia.ui.compose.MediaUiBehavior"),
                loader.loadClass("kotlin.jvm.functions.Function0"),
                modifierCls,
                loader.loadClass("kotlin.jvm.functions.Function0"),
                loader.loadClass("kotlin.jvm.functions.Function0"),
                locationCls,
                loader.loadClass("kotlin.jvm.functions.Function0"),
                boolean.class,
                loader.loadClass("com.android.systemui.media.remedia.ui.compose.MediaIndicatorPlacement"),
                float.class,
                loader.loadClass("androidx.compose.runtime.Composer"),
                int.class, int.class, int.class);

        XposedBridge.hookMethod(mediaEntry, new XC_MethodHook() {
            private boolean loggedQs;

            @Override
            protected void beforeHookedMethod(MethodHookParam param) throws ReflectiveOperationException {
                if (!ValueAnimator.areAnimatorsEnabled()) return;
                Object loc = param.args[7];
                if (locQs.equals(loc)) {
                    Object orig = param.args[4];
                    param.args[4] = orig == null ? qsMediaLayer : thenMethod.invoke(orig, qsMediaLayer);
                    param.args[15] = (Integer) param.args[15] & ~(1 << 4);
                    if (!loggedQs) {
                        loggedQs = true;
                        Log.i(TAG, "QS media widget entrance animation attached");
                    }
                } else if (locShade.equals(loc)) {
                    notifMediaVisible = true;
                    Object orig = param.args[4];
                    param.args[4] = orig == null ? shadeMediaLayer : thenMethod.invoke(orig, shadeMediaLayer);
                    param.args[15] = (Integer) param.args[15] & ~(1 << 4);
                }
            }
        });
    }

    private static Object createMediaLayerModifier(ClassLoader loader, Method layerModifier, Object emptyModifier,
            Class<?> function1Cls, Object unit, LayerAccess layerAccess, Constructor<?> wrapEffect,
            boolean notifications) throws ReflectiveOperationException {
        final SpringBank bank = notifications ? notifSpring : qsSpring;
        return layerModifier.invoke(null, emptyModifier,
                Proxy.newProxyInstance(loader, new Class<?>[] { function1Cls }, new InvocationHandler() {
                    private boolean wasApplied;
                    private boolean genieApplied;
                    private RuntimeShader genieShader;
                    private boolean genieFailed;
                    private int lastW;
                    private int lastH;
                    private int lastCutQ;
                    private int lastLeftQ;
                    private int lastRightQ;
                    private int lastFunnelQ;
                    private int lastStrengthQ;

                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
                        if (!"invoke".equals(method.getName())) {
                            return handleObjectMethod(proxy, method, args, "MediaEntranceLayer", unit);
                        }
                        getFloatStateHandle.invoke(notifications ? notifFrameTickState : qsFrameTickState);
                        Object scope = args[0];
                        boolean idleOpen = !ValueAnimator.areAnimatorsEnabled() || bank.isIdleOpen();
                        float scale = 1f;
                        float ty = 0f;
                        if (idleOpen) {
                            if (wasApplied) {
                                wasApplied = false;
                                layerAccess.reset(scope);
                            }
                        } else {
                            float s = bank.getSlot(0);
                            boolean closing = bank.isClosing();
                            float minScale = closing ? 0.44f : (notifications ? 0.66f : 0.72f);
                            scale = minScale + (1f - minScale) * s;
                            float alpha = closing
                                    ? Math.max(0f, Math.min(1f, s * 1.15f))
                                    : Math.max(0f, Math.min(1f, 0.20f + s * 1.35f));
                            ty = (closing ? -34f : (notifications ? -22f : -12f)) * cachedDensity * (1f - s);
                            float rx = (closing ? -14f : (notifications ? -7f : -5f)) * (1f - s);
                            layerAccess.apply(scope, scale, alpha, ty, rx, !wasApplied);
                            wasApplied = true;
                        }
                        if (notifications && !genieFailed) {
                            updateMediaGenie(scope, scale, ty);
                        }
                        return unit;
                    }

                    private void updateMediaGenie(Object scope, float scale, float ty) throws Throwable {
                        float panelBottomY = QuickSettingsEdgeBlur.getNotifPanelBottomRootY();
                        float placedTopY = shadeMediaPlacedTopY;
                        int placedH = shadeMediaPlacedH;
                        if (!Float.isFinite(panelBottomY) || !Float.isFinite(placedTopY) || placedH <= 0) {
                            clearGenie(scope);
                            return;
                        }
                        long size = layerAccess.getSize(scope);
                        float w = Float.intBitsToFloat((int) (size >>> 32));
                        float h = Float.intBitsToFloat((int) size);
                        if (w <= 4f || h <= 4f || !Float.isFinite(w) || !Float.isFinite(h)) {
                            clearGenie(scope);
                            return;
                        }
                        float density = cachedDensity;
                        float pivotY = placedTopY + 0.15f * h;
                        float curTopY = pivotY + (placedTopY - pivotY) * scale + ty;
                        float curBotY = pivotY + (placedTopY + h - pivotY) * scale + ty;
                        float targetBottomY = panelBottomY - 10f * density;
                        if (curBotY <= targetBottomY) {
                            clearGenie(scope);
                            return;
                        }
                        float span = Math.max(1f, curBotY - curTopY);
                        float cutY = Math.max(0f, ((targetBottomY - curTopY) / span) * h);
                        float intoPx = Math.max(0f, h - cutY);
                        if (intoPx <= 1f) {
                            clearGenie(scope);
                            return;
                        }
                        float st = Math.max(0f, Math.min(1f, intoPx / (14f * density)));
                        float strength = st * st * (3f - 2f * st);
                        float intoFrac = Math.max(0f, Math.min(1f, intoPx / Math.max(1f, h * 0.78f)));
                        float halfOpen = w * 0.45f * (1f - 0.36f * intoFrac);
                        float destLeft = w * 0.5f - halfOpen;
                        float destRight = w * 0.5f + halfOpen;
                        float funnelH = Math.min(Math.max(1f, cutY),
                                Math.max(36f * density, Math.min(125f * density, h * 0.68f)));

                        int wi = Math.round(w);
                        int hi = Math.round(h);
                        int cutQ = Math.round(cutY);
                        int leftQ = Math.round(destLeft);
                        int rightQ = Math.round(destRight);
                        int funnelQ = Math.round(funnelH);
                        int strQ = Math.max(0, Math.min(20, Math.round(strength * 20f)));
                        if (genieApplied && wi == lastW && hi == lastH && cutQ == lastCutQ
                                && leftQ == lastLeftQ && rightQ == lastRightQ
                                && funnelQ == lastFunnelQ && strQ == lastStrengthQ) {
                            return;
                        }
                        try {
                            if (genieShader == null) {
                                genieShader = new RuntimeShader(NotificationShadeMotion.GENIE_ROW_SHADER);
                            }
                            genieShader.setFloatUniform("rowSize", w, h);
                            genieShader.setFloatUniform("clipTop", 0f);
                            genieShader.setFloatUniform("cutY", cutY);
                            genieShader.setFloatUniform("destLeft", destLeft);
                            genieShader.setFloatUniform("destRight", destRight);
                            genieShader.setFloatUniform("funnelH", funnelH);
                            genieShader.setFloatUniform("strength", strQ / 20f);
                            genieShader.setFloatUniform("density", density);
                            Object composeEffect = wrapEffect.newInstance(
                                    RenderEffect.createRuntimeShaderEffect(genieShader, "row"));
                            layerAccess.setRenderEffect(scope, composeEffect);
                            lastW = wi;
                            lastH = hi;
                            lastCutQ = cutQ;
                            lastLeftQ = leftQ;
                            lastRightQ = rightQ;
                            lastFunnelQ = funnelQ;
                            lastStrengthQ = strQ;
                            genieApplied = true;
                        } catch (RuntimeException | LinkageError | ReflectiveOperationException e) {
                            genieFailed = true;
                            Log.w(TAG, "Media genie effect failed", e);
                        }
                    }

                    private void clearGenie(Object scope) throws Throwable {
                        if (genieApplied) {
                            genieApplied = false;
                            layerAccess.setRenderEffect(scope, null);
                        }
                    }
                }));
    }

    private static void installBrightnessSlider(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> brightnessKt = loader.loadClass("com.android.systemui.brightness.ui.compose.BrightnessSliderKt");
        Class<?> qsOverlayKt = loader.loadClass("com.android.systemui.qs.ui.composable.QuickSettingsShadeOverlayKt");
        Class<?> modifierCls = loader.loadClass("androidx.compose.ui.Modifier");
        Class<?> function1Cls = loader.loadClass("kotlin.jvm.functions.Function1");
        Class<?> layerCls = loader.loadClass("androidx.compose.ui.graphics.GraphicsLayerScope");
        Method layerModifier = loader.loadClass("androidx.compose.ui.graphics.GraphicsLayerModifierKt")
                .getMethod("graphicsLayer", modifierCls, function1Cls);
        Method thenMethod = modifierCls.getMethod("then", modifierCls);
        Object emptyModifier = modifierCls.getField("Companion").get(null);
        Object unit = loader.loadClass("kotlin.Unit").getField("INSTANCE").get(null);
        LayerAccess layerAccess = new LayerAccess(layerCls, null);

        PanelGlassHooks.deoptimize(qsOverlayKt, "QuickSettingsLayout");
        Method slider = brightnessKt.getDeclaredMethod("BrightnessSliderContainer",
                loader.loadClass("com.android.systemui.brightness.ui.viewmodel.BrightnessSliderViewModel"),
                modifierCls,
                loader.loadClass("com.android.systemui.brightness.ui.compose.ContainerColors"),
                loader.loadClass("com.android.systemui.brightness.ui.compose.BrightnessSliderDimensions"),
                loader.loadClass("androidx.compose.runtime.Composer"),
                int.class, int.class);

        Object sliderLayer = layerModifier.invoke(null, emptyModifier,
                Proxy.newProxyInstance(loader, new Class<?>[] { function1Cls }, new InvocationHandler() {
                    private boolean wasApplied;

                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
                        if (!"invoke".equals(method.getName())) {
                            return handleObjectMethod(proxy, method, args, "QsBrightnessEntranceLayer", unit);
                        }
                        getFloatStateHandle.invoke(qsFrameTickState);
                        Object scope = args[0];
                        if (!ValueAnimator.areAnimatorsEnabled() || qsSpring.isIdleOpen()
                                || !qsSpring.isPanelActive()) {
                            if (wasApplied) {
                                wasApplied = false;
                                layerAccess.reset(scope);
                            }
                            return unit;
                        }
                        float s = qsSpring.getSlot(1);
                        boolean closing = qsSpring.isClosing();
                        float scale = (closing ? 0.52f : 0.72f) + (closing ? 0.48f : 0.28f) * s;
                        float alpha = closing
                                ? Math.max(0f, Math.min(1f, s * 1.25f))
                                : Math.max(0f, Math.min(1f, 0.20f + s * 1.35f));
                        float ty = (closing ? -20f : -12f) * cachedDensity * (1f - s);
                        float rx = (closing ? -10f : -5f) * (1f - s);
                        layerAccess.apply(scope, scale, alpha, ty, rx, !wasApplied);
                        wasApplied = true;
                        return unit;
                    }
                }));

        XposedBridge.hookMethod(slider, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) throws ReflectiveOperationException {
                if (!ValueAnimator.areAnimatorsEnabled()) return;
                Object orig = param.args[1];
                param.args[1] = orig == null ? sliderLayer : thenMethod.invoke(orig, sliderLayer);
                param.args[6] = (Integer) param.args[6] & ~(1 << 1);
            }
        });
    }

    private static void installNotificationStack(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> stack = loader.loadClass("com.android.systemui.statusbar.notification.stack.NotificationStackScrollLayout");
        Class<?> expandableView = loader.loadClass("com.android.systemui.statusbar.notification.row.ExpandableView");
        MethodHandle getActualHeight = MethodHandles.publicLookup().unreflect(
                expandableView.getMethod("getActualHeight"));

        Field dualShade = field(stack, "mNtIsDualShade");
        Field expanded = field(stack, "mIsExpanded");
        Field status = field(stack, "mStatusBarState");
        Field launching = field(stack, "mLaunchingNotification");
        Field pinnedHun = field(stack, "mInHeadsUpPinnedMode");

        Method dispatchDraw = stack.getDeclaredMethod("dispatchDraw", Canvas.class);
        Method drawChild = stack.getDeclaredMethod("drawChild", Canvas.class, View.class, long.class);

        final int maxTracked = 32;
        final View[] trackedViews = new View[maxTracked];
        final int[] trackedSlots = new int[maxTracked];
        final float[] trackedHeights = new float[maxTracked];
        final int[] trackedCount = new int[1];
        final Camera drawCamera = new Camera();
        drawCamera.setLocation(0f, 0f, -CAMERA_DISTANCE);
        final Matrix drawMatrix = new Matrix();

        XposedBridge.hookMethod(dispatchDraw, new XC_MethodHook() {
            private boolean logged;

            @Override
            protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                ViewGroup nssl = (ViewGroup) param.thisObject;
                activeNssl = new WeakReference<>(nssl);
                trackedCount[0] = 0;
                if (!ValueAnimator.areAnimatorsEnabled()) return;

                boolean baseEnabled = dualShade.getBoolean(nssl) && status.getInt(nssl) == 0
                        && !launching.getBoolean(nssl) && !pinnedHun.getBoolean(nssl);
                if (!baseEnabled) return;

                notifSpring.syncAndSchedule();
                if ((!expanded.getBoolean(nssl) && !notifSpring.isPanelActive()) || notifSpring.isIdleOpen()) return;

                int n = nssl.getChildCount();
                int count = 0;
                float maxBottom = 0f;
                for (int i = 0; i < n && count < maxTracked; i++) {
                    View child = nssl.getChildAt(i);
                    if (child == null || child.getVisibility() != View.VISIBLE || child.getAlpha() <= 0.01f) continue;
                    int h = expandableView.isInstance(child) ? (int) getActualHeight.invoke(child) : child.getHeight();
                    if (h <= 0) continue;
                    float yMid = child.getTop() + child.getTranslationY() + h * 0.5f;
                    float bottom = child.getTop() + child.getTranslationY() + h;
                    if (bottom > maxBottom) maxBottom = bottom;
                    trackedViews[count] = child;
                    trackedHeights[count] = h;
                    trackedSlots[count] = Float.floatToRawIntBits(yMid);
                    count++;
                }

                float refHeight = Math.max(nssl.getHeight() * 0.78f, maxBottom);
                if (refHeight < 1f) refHeight = 1f;
                float baseDiag = notifMediaVisible ? 0.14f : 0.04f;
                for (int i = 0; i < count; i++) {
                    float yMid = Float.intBitsToFloat(trackedSlots[i]);
                    float yRatio = Math.max(0f, Math.min(1f, yMid / refHeight));
                    float diag = Math.max(baseDiag, Math.min(1f, baseDiag + yRatio * (1f - baseDiag)));
                    trackedSlots[i] = SpringBank.toSlot(diag);
                }
                trackedCount[0] = count;
                if (!logged && count > 0) {
                    logged = true;
                    Log.i(TAG, "Notification Y-gradient entrance animation active");
                }
            }
        });

        XposedBridge.hookMethod(drawChild, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                int count = trackedCount[0];
                if (count == 0) return;
                View child = (View) param.args[1];
                int slot = -1;
                float h = 0f;
                for (int i = 0; i < count; i++) {
                    if (trackedViews[i] == child) {
                        slot = trackedSlots[i];
                        h = trackedHeights[i];
                        break;
                    }
                }
                if (slot < 0) return;
                float s = notifSpring.getSlot(slot);
                if (s >= 0.999f && Math.abs(notifSpring.getVelocity(slot)) < 0.002f) return;

                Canvas canvas = (Canvas) param.args[0];
                float density = cachedDensity;
                boolean closing = notifSpring.isClosing();
                float scale = (closing ? 0.44f : 0.64f) + (closing ? 0.56f : 0.36f) * s;
                float alpha = closing
                        ? Math.max(0f, Math.min(1f, s * 1.25f))
                        : Math.max(0f, Math.min(1f, 0.20f + s * 1.35f));
                float ty = (closing ? -32f : -22f) * density * (1f - s);
                float rx = (closing ? -16f : -9f) * (1f - s);

                float left = child.getLeft() + child.getTranslationX();
                float top = child.getTop() + child.getTranslationY();
                float w = child.getWidth();
                float cx = left + w * 0.5f;
                float cy = top + h * 0.18f;

                int save;
                if (alpha < 0.995f) {
                    float pad = 16f * density;
                    save = canvas.saveLayerAlpha(left - pad, top - pad, left + w + pad, top + h + pad,
                            Math.round(alpha * 255f));
                } else {
                    save = canvas.save();
                }
                canvas.translate(0f, ty);
                if (Math.abs(rx) > 0.05f) {
                    drawCamera.save();
                    drawCamera.rotateX(-rx);
                    drawCamera.getMatrix(drawMatrix);
                    drawCamera.restore();
                    drawMatrix.preTranslate(-cx, -cy);
                    drawMatrix.postTranslate(cx, cy);
                    canvas.concat(drawMatrix);
                }
                canvas.scale(scale, scale, cx, cy);
                param.setObjectExtra("notifEntranceSave", save);
            }

            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                Object saved = param.getObjectExtra("notifEntranceSave");
                if (saved instanceof Integer) {
                    ((Canvas) param.args[0]).restoreToCount((Integer) saved);
                }
            }
        });
        Log.i(TAG, "Shade entrance animation hooks installed");
    }

    private static Object handleObjectMethod(Object proxy, Method method, Object[] args,
            String name, Object unit) {
        switch (method.getName()) {
            case "hashCode": return System.identityHashCode(proxy);
            case "equals": return proxy == args[0];
            case "toString": return name;
            default: return unit;
        }
    }

    private static Field field(Class<?> owner, String name) throws ReflectiveOperationException {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static final class TileAnimHolder {
        int slot;
        boolean bypass;
        Object modifier;
    }

    private static final class LayerAccess {
        private final MethodHandle setScaleX;
        private final MethodHandle setScaleY;
        private final MethodHandle setAlpha;
        private final MethodHandle setTranslationY;
        private final MethodHandle setRotationX;
        private final MethodHandle setCameraDistance;
        private final MethodHandle setTransformOrigin;

        LayerAccess(Class<?> layerCls) throws ReflectiveOperationException {
            this(layerCls, null);
        }

        LayerAccess(Class<?> layerCls, Class<?> composeEffectCls) throws ReflectiveOperationException {
            MethodHandles.Lookup lookup = MethodHandles.publicLookup();
            setScaleX = lookup.unreflect(layerCls.getMethod("setScaleX", float.class));
            setScaleY = lookup.unreflect(layerCls.getMethod("setScaleY", float.class));
            setAlpha = lookup.unreflect(layerCls.getMethod("setAlpha", float.class));
            setTranslationY = lookup.unreflect(layerCls.getMethod("setTranslationY", float.class));
            setRotationX = lookup.unreflect(layerCls.getMethod("setRotationX", float.class));
            setCameraDistance = lookup.unreflect(layerCls.getMethod("setCameraDistance", float.class));
            setTransformOrigin = lookup.unreflect(layerCls.getMethod("setTransformOrigin-__ExYCQ", long.class));
            getSize = lookup.unreflect(layerCls.getMethod("getSize-NH-jbRc"));
            setRenderEffect = composeEffectCls != null
                    ? lookup.unreflect(layerCls.getMethod("setRenderEffect", composeEffectCls))
                    : null;
        }

        private final MethodHandle getSize;
        private final MethodHandle setRenderEffect;

        long getSize(Object scope) throws Throwable {
            return (long) getSize.invoke(scope);
        }

        void setRenderEffect(Object scope, Object effect) throws Throwable {
            if (setRenderEffect != null) {
                setRenderEffect.invoke(scope, effect);
            }
        }

        void apply(Object scope, float scale, float alpha, float translationY, float rotationX, boolean setOrigin)
                throws Throwable {
            if (setOrigin) {
                setTransformOrigin.invoke(scope, ORIGIN_TOP_ANCHOR);
                setCameraDistance.invoke(scope, CAMERA_DISTANCE);
            }
            setScaleX.invoke(scope, scale);
            setScaleY.invoke(scope, scale);
            setAlpha.invoke(scope, alpha);
            setTranslationY.invoke(scope, translationY);
            setRotationX.invoke(scope, rotationX);
        }

        void reset(Object scope) throws Throwable {
            setScaleX.invoke(scope, 1f);
            setScaleY.invoke(scope, 1f);
            setAlpha.invoke(scope, 1f);
            setTranslationY.invoke(scope, 0f);
            setRotationX.invoke(scope, 0f);
        }
    }

    private static final class SpringBank implements Choreographer.FrameCallback {
        private final boolean notifications;
        private final float[] x = new float[SPRING_SLOTS];
        private final float[] v = new float[SPRING_SLOTS];
        private final float[] overlayState = new float[3];
        private boolean running;
        private boolean wasClosed = true;
        private boolean panelActive;
        private boolean closing;
        private long lastFrameNs;
        private float tick;

        SpringBank(boolean notifications) {
            this.notifications = notifications;
        }

        static int toSlot(float diag) {
            int idx = Math.round(diag * (SPRING_SLOTS - 1));
            return Math.max(0, Math.min(SPRING_SLOTS - 1, idx));
        }

        boolean isIdleOpen() {
            return !running && !wasClosed && x[SPRING_SLOTS - 1] >= 0.999f;
        }

        boolean isPanelActive() {
            return panelActive;
        }

        boolean isClosing() {
            return closing;
        }

        float getSlot(int slot) {
            return x[slot];
        }

        float getVelocity(int slot) {
            return v[slot];
        }

        void syncAndSchedule() {
            if (!QuickSettingsEdgeBlur.queryOverlayState(notifications, overlayState)) return;
            float openness = overlayState[0];
            boolean transitioning = overlayState[1] > 0.5f;
            boolean opening = overlayState[2] > 0.5f;
            panelActive = transitioning || openness > 0.01f;
            closing = transitioning && !opening;

            if (!transitioning && openness <= 0.001f) {
                if (!wasClosed) {
                    wasClosed = true;
                    closing = false;
                    for (int i = 0; i < SPRING_SLOTS; i++) {
                        x[i] = 0f;
                        v[i] = 0f;
                    }
                    stop();
                }
                return;
            }

            if (wasClosed && (opening || openness > 0.01f)) {
                wasClosed = false;
                for (int i = 0; i < SPRING_SLOTS; i++) {
                    float d = i / (float) (SPRING_SLOTS - 1);
                    x[i] = computeTarget(openness, d, closing);
                    v[i] = 0f;
                }
                schedule();
                return;
            }

            if (transitioning || !isSettled(openness >= 0.999f ? 1f : 0f)) {
                schedule();
            }
        }

        private static float computeTarget(float openness, float d, boolean closeWave) {
            // Opening: top (d=0) reaches 1.0 by 0.34, corner (d=1) at 1.0.
            // Closing: shrink earlier (0.85..1.00 -> 0.22..0.58) so items visibly collapse above the rising clip edge.
            float start = closeWave ? (0.22f + d * 0.36f) : (d * 0.42f);
            float end = closeWave ? (0.85f + d * 0.15f) : (0.34f + d * 0.66f);
            float t = Math.max(0f, Math.min(1f, (openness - start) / (end - start)));
            return t * t * (3f - 2f * t);
        }

        private boolean isSettled(float goal) {
            for (int i = 0; i < SPRING_SLOTS; i++) {
                if (Math.abs(x[i] - goal) > 0.0015f || Math.abs(v[i]) > 0.003f) return false;
            }
            return true;
        }

        private void schedule() {
            if (running) return;
            running = true;
            lastFrameNs = System.nanoTime();
            Choreographer.getInstance().postFrameCallback(this);
        }

        private void stop() {
            if (!running) return;
            running = false;
            Choreographer.getInstance().removeFrameCallback(this);
        }

        @Override
        public void doFrame(long frameTimeNanos) {
            if (!running) return;
            float dt = (frameTimeNanos - lastFrameNs) / 1_000_000_000f;
            lastFrameNs = frameTimeNanos;
            if (dt <= 0f || dt > 0.05f) dt = 1f / 120f;

            QuickSettingsEdgeBlur.queryOverlayState(notifications, overlayState);
            float openness = overlayState[0];
            boolean transitioning = overlayState[1] > 0.5f;
            boolean opening = overlayState[2] > 0.5f;
            panelActive = transitioning || openness > 0.01f;
            closing = transitioning && !opening;

            if (!transitioning && openness <= 0.001f) {
                wasClosed = true;
                closing = false;
                for (int i = 0; i < SPRING_SLOTS; i++) {
                    x[i] = 0f;
                    v[i] = 0f;
                }
                running = false;
                publishFrame();
                return;
            }

            float stiffness = closing ? CLOSE_STIFFNESS : OPEN_STIFFNESS;
            float dampingRatio = closing ? CLOSE_DAMPING_RATIO : OPEN_DAMPING_RATIO;
            float damping = 2f * dampingRatio * (float) Math.sqrt(stiffness);
            float halfDt = dt * 0.5f;

            boolean allDone = !transitioning;
            for (int i = 0; i < SPRING_SLOTS; i++) {
                float d = i / (float) (SPRING_SLOTS - 1);
                float target = (!transitioning && openness >= 0.999f)
                        ? 1f : computeTarget(openness, d, closing);

                for (int step = 0; step < 2; step++) {
                    float force = -stiffness * (x[i] - target) - damping * v[i];
                    v[i] += force * halfDt;
                    x[i] += v[i] * halfDt;
                    if (x[i] < 0f) {
                        x[i] = 0f;
                        if (v[i] < 0f) v[i] = 0f;
                    }
                }

                float goal = (!transitioning && openness >= 0.999f) ? 1f : target;
                if (Math.abs(x[i] - goal) > 0.0012f || Math.abs(v[i]) > 0.0025f) {
                    allDone = false;
                }
            }

            if (allDone && !transitioning && openness >= 0.999f) {
                closing = false;
                for (int i = 0; i < SPRING_SLOTS; i++) {
                    x[i] = 1f;
                    v[i] = 0f;
                }
                running = false;
                publishFrame();
                return;
            }

            publishFrame();
            Choreographer.getInstance().postFrameCallback(this);
        }

        private void publishFrame() {
            tick += 1f;
            if (tick > 10000f) tick = 1f;
            try {
                if (setFloatStateHandle != null) {
                    Object targetState = notifications ? notifFrameTickState : qsFrameTickState;
                    if (targetState != null) setFloatStateHandle.invoke(targetState, tick);
                }
            } catch (Throwable ignored) {}
            if (notifications) {
                View nssl = activeNssl.get();
                if (nssl != null) nssl.invalidate();
            }
        }
    }
}
