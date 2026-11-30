package com.nothing.blurshortcuts;

import android.graphics.RenderEffect;
import android.graphics.RuntimeShader;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;

import java.lang.ref.WeakReference;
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
    private static final float BOTTOM_BAND_DP = 160f;
    private static volatile int sBottomMode;
    private static volatile WeakReference<View> sNsslRef = new WeakReference<>(null);

    static void invalidateStack() {
        View view = sNsslRef.get();
        if (view != null) view.postInvalidateOnAnimation();
    }

    private static final String EDGE = """
            uniform shader stack;
            uniform float2 viewport;
            uniform float top;
            uniform float topStrength;
            uniform float bottom;
            uniform float bottomBand;
            uniform float bottomStrength;
            uniform float bottomBlurScale;
            uniform float bottomDarken;
            uniform float bottomFadeDist;
            uniform float density;

            half4 tapBounded(float2 p, float2 minB, float2 maxB) {
                return stack.eval(clamp(p, minB, maxB));
            }

            half4 gaussian(float2 p, half4 center, float2 minB, float2 maxB, float s1) {
                float s2 = s1 * 2.0;
                float s3 = s1 * 3.0;
                return center * half(0.073268830)
                        + (tapBounded(p + float2(s1, 0.0), minB, maxB) + tapBounded(p - float2(s1, 0.0), minB, maxB)
                           + tapBounded(p + float2(0.0, s1), minB, maxB) + tapBounded(p - float2(0.0, s1), minB, maxB)) * half(0.058669093)
                        + (tapBounded(p + float2(s1, s1), minB, maxB) + tapBounded(p + float2(s1, -s1), minB, maxB)
                           + tapBounded(p + float2(-s1, s1), minB, maxB) + tapBounded(p + float2(-s1, -s1), minB, maxB)) * half(0.046978537)
                        + (tapBounded(p + float2(s2, 0.0), minB, maxB) + tapBounded(p - float2(s2, 0.0), minB, maxB)
                           + tapBounded(p + float2(0.0, s2), minB, maxB) + tapBounded(p - float2(0.0, s2), minB, maxB)) * half(0.030121717)
                        + (tapBounded(p + float2(s2, s1), minB, maxB) + tapBounded(p + float2(s2, -s1), minB, maxB)
                           + tapBounded(p + float2(-s2, s1), minB, maxB) + tapBounded(p + float2(-s2, -s1), minB, maxB)
                           + tapBounded(p + float2(s1, s2), minB, maxB) + tapBounded(p + float2(s1, -s2), minB, maxB)
                           + tapBounded(p + float2(-s1, s2), minB, maxB) + tapBounded(p + float2(-s1, -s2), minB, maxB)) * half(0.024119585)
                        + (tapBounded(p + float2(s2, s2), minB, maxB) + tapBounded(p + float2(s2, -s2), minB, maxB)
                           + tapBounded(p + float2(-s2, s2), minB, maxB) + tapBounded(p + float2(-s2, -s2), minB, maxB)) * half(0.012383408)
                        + (tapBounded(p + float2(s3, 0.0), minB, maxB) + tapBounded(p - float2(s3, 0.0), minB, maxB)
                           + tapBounded(p + float2(0.0, s3), minB, maxB) + tapBounded(p - float2(0.0, s3), minB, maxB)) * half(0.009915858)
                        + (tapBounded(p + float2(s3, s1), minB, maxB) + tapBounded(p + float2(s3, -s1), minB, maxB)
                           + tapBounded(p + float2(-s3, s1), minB, maxB) + tapBounded(p + float2(-s3, -s1), minB, maxB)
                           + tapBounded(p + float2(s1, s3), minB, maxB) + tapBounded(p + float2(s1, -s3), minB, maxB)
                           + tapBounded(p + float2(-s1, s3), minB, maxB) + tapBounded(p + float2(-s1, -s3), minB, maxB)) * half(0.007939998)
                        + (tapBounded(p + float2(s3, s2), minB, maxB) + tapBounded(p + float2(s3, -s2), minB, maxB)
                           + tapBounded(p + float2(-s3, s2), minB, maxB) + tapBounded(p + float2(-s3, -s2), minB, maxB)
                           + tapBounded(p + float2(s2, s3), minB, maxB) + tapBounded(p + float2(s2, -s3), minB, maxB)
                           + tapBounded(p + float2(-s2, s3), minB, maxB) + tapBounded(p + float2(-s2, -s3), minB, maxB)) * half(0.004076531)
                        + (tapBounded(p + float2(s3, s3), minB, maxB) + tapBounded(p + float2(s3, -s3), minB, maxB)
                           + tapBounded(p + float2(-s3, s3), minB, maxB) + tapBounded(p + float2(-s3, -s3), minB, maxB)) * half(0.001341965);
            }

            half4 main(float2 p) {
                if (p.x < 0.0 || p.y < 0.0 || p.x >= viewport.x || p.y >= viewport.y) {
                    return half4(0.0);
                }
                float2 fullMin = float2(0.5);
                float2 fullMax = viewport - float2(0.5);
                half4 result = stack.eval(p);
                if (topStrength > 0.01) {
                    float topDist = p.y - top;
                    if (topDist <= 0.0) return half4(0.0);
                    if (topDist < 28.0 * density) {
                        float2 step = float2(0.0, min(1.2, 0.55 * density));
                        half4 soft = result * 0.375
                                + (tapBounded(p + step, fullMin, fullMax) + tapBounded(p - step, fullMin, fullMax)) * 0.25
                                + (tapBounded(p + step * 2.0, fullMin, fullMax) + tapBounded(p - step * 2.0, fullMin, fullMax)) * 0.0625;
                        float blur = (1.0 - smoothstep(0.0, 28.0 * density, topDist)) * topStrength;
                        float opacity = smoothstep(0.0, 19.0 * density, topDist);
                        result = mix(result, soft, half(blur)) * half(mix(1.0, opacity, topStrength));
                    }
                }
                if (bottomStrength > 0.01) {
                    if (p.y >= bottom) return half4(0.0);
                    float bottomDist = max(0.0, bottom - p.y);
                    if (bottomDist < bottomBand) {
                        float edge = 1.0 - smoothstep(0.0, bottomBand, bottomDist);
                        float weight = edge * bottomStrength * bottomBlurScale;
                        if (weight >= 0.01) {
                            float s1 = min(2.4, 1.05 * density);
                            half4 blurred = gaussian(p, result, fullMin, fullMax, s1);
                            result = mix(result, blurred, half(weight));
                        }
                        result.rgb *= half(1.0 - clamp(bottomDarken * edge * bottomStrength, 0.0, 0.88));
                        float visible = smoothstep(0.0, max(1.0, bottomFadeDist), bottomDist);
                        result *= half(mix(1.0, visible, bottomStrength));
                    }
                }
                return result;
            }
            """;

    private static final String SHELF_FADE_SHADER = """
            uniform shader shelf;
            uniform float2 size;
            uniform float alpha;
            uniform float density;

            half4 tap(float2 p) {
                return shelf.eval(clamp(p, float2(0.5), size - float2(0.5)));
            }

            half4 main(float2 p) {
                if (p.x < 0.0 || p.y < 0.0 || p.x >= size.x || p.y >= size.y || alpha <= 0.004) {
                    return half4(0.0);
                }
                float shift = (1.0 - alpha) * 18.0 * density;
                if (p.y < shift) return half4(0.0);
                float2 src = float2(p.x, p.y - shift);
                half4 c = tap(src);
                float blur = clamp((1.0 - alpha) * 1.4, 0.0, 1.0);
                if (blur > 0.02) {
                    float d = min(2.4, 1.10 * density) * blur;
                    half4 b = c * half(0.28)
                            + (tap(src + float2(d, 0.0)) + tap(src - float2(d, 0.0))
                               + tap(src + float2(0.0, d)) + tap(src - float2(0.0, d))) * half(0.12)
                            + (tap(src + float2(d, d)) + tap(src + float2(d, -d))
                               + tap(src + float2(-d, d)) + tap(src + float2(-d, -d))) * half(0.06);
                    c = mix(c, b, half(blur));
                }
                c.rgb *= half(0.38 + 0.62 * alpha);
                return c * half(alpha);
            }
            """;

    static final String GENIE_ROW_SHADER = """
            uniform shader row;
            uniform float2 rowSize;
            uniform float clipTop;
            uniform float cutY;
            uniform float destLeft;
            uniform float destRight;
            uniform float funnelH;
            uniform float strength;
            uniform float density;

            half4 tapRow(float2 p, float minY, float maxY) {
                return row.eval(clamp(p, float2(1.0, minY), float2(rowSize.x - 1.0, maxY)));
            }

            half4 gaussianRow(float2 p, half4 center, float minY, float maxY, float s1) {
                float s2 = s1 * 2.0;
                float s3 = s1 * 3.0;
                return center * half(0.073268830)
                        + (tapRow(p + float2(s1, 0.0), minY, maxY) + tapRow(p - float2(s1, 0.0), minY, maxY)
                           + tapRow(p + float2(0.0, s1), minY, maxY) + tapRow(p - float2(0.0, s1), minY, maxY)) * half(0.058669093)
                        + (tapRow(p + float2(s1, s1), minY, maxY) + tapRow(p + float2(s1, -s1), minY, maxY)
                           + tapRow(p + float2(-s1, s1), minY, maxY) + tapRow(p + float2(-s1, -s1), minY, maxY)) * half(0.046978537)
                        + (tapRow(p + float2(s2, 0.0), minY, maxY) + tapRow(p - float2(s2, 0.0), minY, maxY)
                           + tapRow(p + float2(0.0, s2), minY, maxY) + tapRow(p - float2(0.0, s2), minY, maxY)) * half(0.030121717)
                        + (tapRow(p + float2(s2, s1), minY, maxY) + tapRow(p + float2(s2, -s1), minY, maxY)
                           + tapRow(p + float2(-s2, s1), minY, maxY) + tapRow(p + float2(-s2, -s1), minY, maxY)
                           + tapRow(p + float2(s1, s2), minY, maxY) + tapRow(p + float2(s1, -s2), minY, maxY)
                           + tapRow(p + float2(-s1, s2), minY, maxY) + tapRow(p + float2(-s1, -s2), minY, maxY)) * half(0.024119585)
                        + (tapRow(p + float2(s2, s2), minY, maxY) + tapRow(p + float2(s2, -s2), minY, maxY)
                           + tapRow(p + float2(-s2, s2), minY, maxY) + tapRow(p + float2(-s2, -s2), minY, maxY)) * half(0.012383408)
                        + (tapRow(p + float2(s3, 0.0), minY, maxY) + tapRow(p - float2(s3, 0.0), minY, maxY)
                           + tapRow(p + float2(0.0, s3), minY, maxY) + tapRow(p - float2(0.0, s3), minY, maxY)) * half(0.009915858)
                        + (tapRow(p + float2(s3, s1), minY, maxY) + tapRow(p + float2(s3, -s1), minY, maxY)
                           + tapRow(p + float2(-s3, s1), minY, maxY) + tapRow(p + float2(-s3, -s1), minY, maxY)
                           + tapRow(p + float2(s1, s3), minY, maxY) + tapRow(p + float2(s1, -s3), minY, maxY)
                           + tapRow(p + float2(-s1, s3), minY, maxY) + tapRow(p + float2(-s1, -s3), minY, maxY)) * half(0.007939998)
                        + (tapRow(p + float2(s3, s2), minY, maxY) + tapRow(p + float2(s3, -s2), minY, maxY)
                           + tapRow(p + float2(-s3, s2), minY, maxY) + tapRow(p + float2(-s3, -s2), minY, maxY)
                           + tapRow(p + float2(s2, s3), minY, maxY) + tapRow(p + float2(s2, -s3), minY, maxY)
                           + tapRow(p + float2(-s2, s3), minY, maxY) + tapRow(p + float2(-s2, -s3), minY, maxY)) * half(0.004076531)
                        + (tapRow(p + float2(s3, s3), minY, maxY) + tapRow(p + float2(s3, -s3), minY, maxY)
                           + tapRow(p + float2(-s3, s3), minY, maxY) + tapRow(p + float2(-s3, -s3), minY, maxY)) * half(0.001341965);
            }

            half4 main(float2 p) {
                float remainH = cutY - clipTop;
                float minRemain = 12.0 * density;
                if (p.x < 0.0 || p.y < 0.0 || p.x >= rowSize.x || p.y >= cutY || remainH <= minRemain) {
                    return half4(0.0);
                }

                float remainFade = smoothstep(minRemain, 34.0 * density, remainH);
                float dist = cutY - p.y;
                if (dist >= funnelH || strength <= 0.01) {
                    return row.eval(p) * half(remainFade);
                }

                float u = clamp(1.0 - dist / max(1.0, funnelH), 0.0, 1.0);
                float waist = u * u * (3.0 - 2.0 * u);

                float curLeft = mix(0.0, destLeft, waist * strength);
                float curRight = mix(rowSize.x, destRight, waist * strength);
                float edgeAa = mix(1.0, 2.5, waist * strength) * density;
                float inBounds = smoothstep(curLeft - edgeAa, curLeft + edgeAa, p.x)
                        * (1.0 - smoothstep(curRight - edgeAa, curRight + edgeAa, p.x));
                if (inBounds <= 0.004) return half4(0.0);

                float curW = max(2.0, curRight - curLeft);
                float srcX = ((p.x - curLeft) / curW) * rowSize.x;

                float maxY = max(clipTop + 1.0, cutY - 0.5);
                float minAllowedY = min(p.y, clipTop + 1.5 * density);
                float2 src = float2(srcX, clamp(p.y, minAllowedY, maxY));

                half4 sample0 = tapRow(src, minAllowedY, maxY);
                float vanishZone = min(48.0 * density, max(22.0 * density, funnelH * 0.72));
                float vanishT = 1.0 - smoothstep(0.0, vanishZone, dist);
                float blurAmt = clamp(max(waist * 0.70, pow(vanishT, 0.85) * 1.15) * strength, 0.0, 1.0);
                if (blurAmt > 0.02) {
                    float s1 = min(2.6, 1.15 * density) * blurAmt;
                    half4 blurred = gaussianRow(src, sample0, minAllowedY, maxY, s1);
                    sample0 = mix(sample0, blurred, half(blurAmt));
                }

                float darken = mix(1.0, 0.25, vanishT * vanishT * strength);
                sample0.rgb *= half(darken);

                float fadeDist = min(24.0 * density, max(8.0 * density, remainH * 0.44));
                float mouthFade = smoothstep(0.0, fadeDist, dist);
                return sample0 * half(inBounds * mix(1.0, mouthFade, strength) * remainFade);
            }
            """;

    private NotificationShadeMotion() {}

    static int getNotificationBottomMode() {
        return sBottomMode;
    }

    static boolean isNotificationBottomScrollable() {
        return sBottomMode == 2;
    }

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
        XposedBridge.hookMethod(render, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) throws ReflectiveOperationException {
                Object layoutState = getLayout.invoke(param.args[0]);
                QuickSettingsEdgeBlur.recordLayoutState(!quickSettings, layoutState);
                ShadeEntranceAnimations.onShadeObserved(!quickSettings);
                Object current = getTransition.invoke(layoutState);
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
        Field clipBottom = field(stack, "mRoundedRectClippingBottom");
        Field clipYTrans = field(stack, "mRoundedRectClippingYTranslation");
        Field launching = field(stack, "mLaunchingNotification");
        Field contentHeight = field(stack, "mContentHeight");
        Field ownScrollY = field(stack, "mOwnScrollY");
        Field shelfField = field(stack, "mShelf");
        Field footerField = field(stack, "mFooterView");
        Class<?> shelfCls = loader.loadClass("com.android.systemui.statusbar.NotificationShelf");
        Field hideBgField = field(shelfCls, "mHideBackground");
        Field showShelfField = field(shelfCls, "mShowNotificationShelf");
        Field hasItemsField = field(shelfCls, "mHasItemsInStableShelf");
        Field shelfBgField = field(shelfCls, "mBackgroundNormal");
        Field shelfActualWField = field(shelfCls, "mActualWidth");
        Field shelfIconsField = field(shelfCls, "mShelfIcons");
        Class<?> bgCls = loader.loadClass("com.android.systemui.statusbar.notification.row.NotificationBackgroundView");
        Field bgActualWField = field(bgCls, "mActualWidth");
        Field bgActualHField = field(bgCls, "mActualHeight");
        Method bgIsAlignedRight = bgCls.getDeclaredMethod("isAlignedToRight");
        bgIsAlignedRight.setAccessible(true);
        Method iconsActualWidth = shelfIconsField.getType().getMethod("getActualWidth");
        Class<?> rowCls = loader.loadClass("com.android.systemui.statusbar.notification.row.ExpandableNotificationRow");
        Method getActualHeight = rowCls.getMethod("getActualHeight");
        Method getClipTopAmount = rowCls.getMethod("getClipTopAmount");
        Method getClipBottomAmount = rowCls.getMethod("getClipBottomAmount");
        Method getTopOverlap = rowCls.getMethod("getTopOverlap");
        Method isChildInGroup = rowCls.getMethod("isChildInGroup");
        Map<View, StackEdge> edges = new WeakHashMap<>();
        Map<View, ShelfSmoothEffect> shelfSmooths = new WeakHashMap<>();
        Map<View, GenieRowEffect> genieEffects = new WeakHashMap<>();
        float[] overlayState = new float[3];

        Method beforeDraw = stack.getDeclaredMethod("onJustBeforeDraw");
        XposedBridge.deoptimizeMethod(stack.getDeclaredMethod("onDraw", android.graphics.Canvas.class));
        Method clipping = stack.getDeclaredMethod("setClippingShape", loader.loadClass(
                "com.android.systemui.statusbar.notification.stack.shared.model.ShadeScrimShape"));
        XC_MethodHook refresh = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) throws ReflectiveOperationException {
                ViewGroup view = (ViewGroup) param.thisObject;
                sNsslRef = new WeakReference<>(view);
                int statusBarState = status.getInt(view);
                int width = view.getWidth();
                int height = view.getHeight();
                boolean baseActive = dualShade.getBoolean(view) && expanded.getBoolean(view)
                        && statusBarState == 0 && roundedClip.getBoolean(view)
                        && !launching.getBoolean(view) && width > 0 && height > 0;
                StackEdge edge = edges.get(view);
                View shelf = (View) shelfField.get(view);
                ShelfSmoothEffect shelfSmooth = shelf != null ? shelfSmooths.get(shelf) : null;
                if (!baseActive) {
                    sBottomMode = 0;
                    if (edge != null) edge.clear(view);
                    if (shelfSmooth != null && shelf != null) shelfSmooth.reset(shelf);
                    clearAllGenie(view, genieEffects);
                    return;
                }

                float density = view.getResources().getDisplayMetrics().density;
                int top = clipTop.getInt(view);
                int bottom = clipBottom.getInt(view) + clipYTrans.getInt(view);
                boolean topActive = top > 0 && top < height;
                int visibleContentBottom = contentHeight.getInt(view) - ownScrollY.getInt(view);
                boolean scrollableBottom = view.canScrollVertically(1)
                        || (bottom > 0 && bottom < height - 2 && visibleContentBottom > bottom + 4);
                boolean shelfReady = shelf != null && shelf.getVisibility() == View.VISIBLE
                        && shelf.getAlpha() > 0.05f
                        && !hideBgField.getBoolean(shelf)
                        && showShelfField.getBoolean(shelf);
                boolean shelfHasItems = shelfReady && hasItemsField.getBoolean(shelf);
                boolean nearBottom = bottom > 0 && visibleContentBottom >= bottom - 80f * density;
                int bottomMode = scrollableBottom ? 2 : ((shelfHasItems || nearBottom) ? 1 : 0);
                sBottomMode = bottomMode;

                float bottomStrength = 0f;
                if (bottom > 0 && bottom <= height) {
                    boolean hasState = QuickSettingsEdgeBlur.queryOverlayState(true, overlayState);
                    float openness = hasState ? overlayState[0] : 1f;
                    boolean transitioning = hasState && overlayState[1] > 0.5f;
                    boolean opening = !hasState || overlayState[2] > 0.5f;
                    if (transitioning) {
                        if (opening) {
                            float rampIn = Math.min(1f, openness / 0.08f);
                            if (bottomMode >= 1) {
                                bottomStrength = rampIn;
                            } else {
                                float fadeOut = Math.max(0f, Math.min(1f, (1f - openness) / 0.14f));
                                bottomStrength = rampIn * fadeOut;
                            }
                        } else {
                            float startFade = Math.min(1f, (1f - openness) / 0.06f);
                            float endFade = Math.min(1f, openness / 0.08f);
                            bottomStrength = startFade * endFade;
                        }
                    } else if (bottomMode >= 1 && openness > 0.99f) {
                        bottomStrength = 1f;
                    }
                }

                float targetBlurScale = bottomMode == 1 ? 0.78f : 1.0f;
                float targetDarken = bottomMode == 1 ? 0.50f : 0.45f;
                float targetFadeDist = (bottomMode == 1 ? 24f : 50f) * density;
                if (QuickSettingsEdgeBlur.isNotifScrollViewportActive()) {
                    if (edge != null) edge.clear(view);
                } else {
                    if (edge == null && (topActive || bottomStrength > 0.01f)) {
                        edge = new StackEdge();
                        edges.put(view, edge);
                    }
                    if (edge != null) {
                        edge.update(view, width, height, top, topActive ? 1f : 0f,
                                bottom, bottomStrength, targetBlurScale, targetDarken, targetFadeDist);
                    }
                }

                // Smooth FooterView entrance/exit scale when scrolling to the bottom.
                View footer = (View) footerField.get(view);
                if (footer != null) {
                    float fa = footer.getVisibility() == View.VISIBLE ? footer.getAlpha() : 0f;
                    if (fa > 0.01f && fa < 0.99f) {
                        float fs = 0.92f + 0.08f * fa;
                        footer.setPivotX(footer.getWidth() * 0.5f);
                        footer.setPivotY(footer.getHeight() * 0.5f);
                        footer.setScaleX(fs);
                        footer.setScaleY(fs);
                    } else if (footer.getScaleX() != 1f || footer.getScaleY() != 1f) {
                        footer.setScaleX(1f);
                        footer.setScaleY(1f);
                    }
                }

                // Smooth NotificationShelf appear/disappear + Genie funnel for rows crossing shelfTop.
                boolean shelfAlive = shelf != null && shelf.getVisibility() == View.VISIBLE
                        && showShelfField.getBoolean(shelf);
                float shelfTop = shelf != null ? (shelf.getTop() + shelf.getTranslationY()) : 0f;
                boolean shelfBoundsOk = shelfAlive && shelfTop > top && shelfTop < height;
                if (!shelfBoundsOk) {
                    if (shelfSmooth != null && shelf != null) shelfSmooth.reset(shelf);
                    clearAllGenie(view, genieEffects);
                    return;
                }

                // Resolve exact drawn pill bounds [pillLeft .. pillRight] regardless of shelf width/alignment.
                View shelfBg = (View) shelfBgField.get(shelf);
                int bgW = shelfBg != null ? shelfBg.getWidth() : shelf.getWidth();
                int pillW = 0;
                int bgActualH = shelf.getHeight();
                boolean alignedRight = shelf.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
                if (shelfBg != null) {
                    int wField = bgActualWField.getInt(shelfBg);
                    if (wField > 0 && wField < bgW) pillW = wField;
                    int hField = bgActualHField.getInt(shelfBg);
                    if (hField > 0) bgActualH = hField;
                    alignedRight = (Boolean) bgIsAlignedRight.invoke(shelfBg);
                }
                if (pillW <= 0 || pillW >= bgW) {
                    float sw = shelfActualWField.getFloat(shelf);
                    if (sw > 0f && sw < bgW) pillW = (int) sw;
                }
                if (pillW <= 0 || pillW >= bgW) {
                    Object icons = shelfIconsField.get(shelf);
                    if (icons != null) {
                        int iw = (Integer) iconsActualWidth.invoke(icons);
                        if (iw > 0 && iw < bgW) pillW = iw;
                    }
                }
                if (pillW <= 0) pillW = bgW;
                if (bgW <= 0 || pillW <= 0) {
                    if (shelfSmooth != null) shelfSmooth.reset(shelf);
                    clearAllGenie(view, genieEffects);
                    return;
                }

                boolean anyCrossing = false;
                if (!hideBgField.getBoolean(shelf)) {
                    int cc = view.getChildCount();
                    for (int i = 0; i < cc; i++) {
                        View c = view.getChildAt(i);
                        if (!rowCls.isInstance(c) || c.getVisibility() != View.VISIBLE || c.getAlpha() <= 0.05f
                                || (Boolean) isChildInGroup.invoke(c)) continue;
                        int rh = (Integer) getActualHeight.invoke(c);
                        float rTop = c.getTop() + c.getTranslationY();
                        if (rh > 0 && (rTop + rh) > shelfTop && (shelfTop - rTop) > 0f) {
                            anyCrossing = true;
                            break;
                        }
                    }
                }

                boolean hideBg = hideBgField.getBoolean(shelf);
                float clearanceFade = 1f;
                if (bottom > top) {
                    float clearance = bottom - shelfTop;
                    float vanishEnd = Math.max(24f * density, bgActualH * 0.65f);
                    if (clearance < vanishEnd) {
                        clearanceFade = Math.max(0f, Math.min(1f,
                                (clearance - 6f * density) / Math.max(1f, vanishEnd - 6f * density)));
                    }
                }
                float remainingScroll = QuickSettingsEdgeBlur.getNotifRemainingScrollPx();
                float scrollShelfFade = 1f;
                if (remainingScroll >= 0f) {
                    float t = Math.max(0f, Math.min(1f, (remainingScroll - 16f * density) / (105f * density)));
                    scrollShelfFade = t * t * (3f - 2f * t);
                }
                float targetShelf = (!hideBg && (hasItemsField.getBoolean(shelf) || anyCrossing))
                        ? Math.min(clearanceFade, scrollShelfFade)
                        : 0f;
                if (shelfSmooth == null) {
                    shelfSmooth = new ShelfSmoothEffect();
                    shelfSmooths.put(shelf, shelfSmooth);
                }
                float smoothShelfFactor = shelfSmooth.update(view, shelf, targetShelf, density);
                if ((hideBg || shelf.getAlpha() <= 0.02f) && smoothShelfFactor <= 0.01f) {
                    clearAllGenie(view, genieEffects);
                    return;
                }

                float bgLeftInStack = shelf.getLeft() + shelf.getTranslationX()
                        + (shelfBg != null ? shelfBg.getLeft() : 0f);
                float pillLeft = alignedRight ? (bgLeftInStack + (bgW - pillW)) : bgLeftInStack;
                float pillRight = alignedRight ? (bgLeftInStack + bgW) : (bgLeftInStack + pillW);
                float pillCapInset = Math.min(pillW * 0.25f, Math.max(20f, bgActualH * 0.40f));
                float mouthAbsLeft = pillLeft + pillCapInset;
                float mouthAbsRight = Math.max(mouthAbsLeft + 8f, pillRight - pillCapInset);
                float shelfAlpha = shelf.getAlpha() * smoothShelfFactor;

                int childCount = view.getChildCount();
                for (int i = 0; i < childCount; i++) {
                    View child = view.getChildAt(i);
                    if (!rowCls.isInstance(child)) continue;
                    GenieRowEffect genie = genieEffects.get(child);
                    int rw = child.getWidth();
                    if (child.getVisibility() != View.VISIBLE || child.getAlpha() <= 0.05f || rw <= 0
                            || (Boolean) isChildInGroup.invoke(child)) {
                        if (genie != null) genie.clear(child);
                        continue;
                    }
                    int rh = (Integer) getActualHeight.invoke(child);
                    int rowClipTop = Math.max((Integer) getClipTopAmount.invoke(child),
                            (Integer) getTopOverlap.invoke(child));
                    int rowClipBottom = (Integer) getClipBottomAmount.invoke(child);
                    float cardBottom = rh - rowClipBottom;
                    float rTop = child.getTop() + child.getTranslationY();
                    float intoPx = (rTop + rh) - shelfTop;
                    float cutY = Math.min(cardBottom, shelfTop - rTop);
                    if (rh <= 0 || intoPx <= 0f || cutY < rowClipTop - 2f * density
                            || rowClipTop + rowClipBottom >= rh - 1) {
                        if (genie != null) genie.clear(child);
                        continue;
                    }

                    float absTx = Math.abs(child.getTranslationX());
                    float swipeFade = Math.max(0f, Math.min(1f, 1f - absTx / (rw * 0.35f)));
                    float scaleFade = Math.max(0f, Math.min(1f, (child.getScaleY() - 0.72f) / 0.25f));
                    float envFade = shelfAlpha * swipeFade * scaleFade;
                    if (envFade <= 0.01f) {
                        if (genie != null) genie.clear(child);
                        continue;
                    }

                    float st = Math.max(0f, Math.min(1f, intoPx / (14f * density)));
                    float strength = st * st * (3f - 2f * st) * envFade;
                    float intoFrac = Math.max(0f, Math.min(1f, intoPx / Math.max(1f, rh * 0.85f)));

                    float rLeft = child.getLeft() + child.getTranslationX();
                    float openLeft = Math.max(0f, Math.min(rw - 12f * density, mouthAbsLeft - rLeft));
                    float openRight = Math.min(rw, Math.max(openLeft + 12f * density, mouthAbsRight - rLeft));
                    float openMid = (openLeft + openRight) * 0.5f;
                    float openHalf = (openRight - openLeft) * 0.5f;
                    float destHalf = openHalf + (Math.max(18f * density, openHalf * 0.62f) - openHalf) * intoFrac;
                    float destLeft = Math.max(openLeft, openMid - destHalf);
                    float destRight = Math.min(openRight, openMid + destHalf);

                    float remainH = Math.max(1f, cutY - rowClipTop);
                    float funnelH = Math.min(remainH, Math.max(32f * density, Math.min(115f * density, rh * 0.68f)));
                    if (genie == null) {
                        genie = new GenieRowEffect();
                        genieEffects.put(child, genie);
                    }
                    genie.update(child, rw, rh, rowClipTop, cutY, destLeft, destRight,
                            funnelH, strength, density);
                }
            }
        };
        XposedBridge.hookMethod(beforeDraw, refresh);
        XposedBridge.hookMethod(clipping, refresh);
        Log.i(TAG, "Notification stack edge & genie hooks installed");
    }

    private static void clearAllGenie(ViewGroup stack, Map<View, GenieRowEffect> genieEffects) {
        if (genieEffects.isEmpty()) return;
        int count = stack.getChildCount();
        for (int i = 0; i < count; i++) {
            View child = stack.getChildAt(i);
            GenieRowEffect genie = genieEffects.get(child);
            if (genie != null) genie.clear(child);
        }
    }

    private static Field field(Class<?> owner, String name) throws ReflectiveOperationException {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static final class StackEdge {
        private RuntimeShader shader;
        private int width;
        private int height;
        private int top;
        private int topStep;
        private int bottom;
        private int bottomStep;
        private int blurStep;
        private int darkStep;
        private int fadeQ;
        private float density;
        private boolean applied;
        private boolean failed;
        private boolean loggedTop;
        private boolean loggedBottom;
        private boolean initialized;
        private long lastNanos;
        private float curTop;
        private float curBottom;
        private float curBlurScale;
        private float curDarken;
        private float curFadeDist;

        void update(View view, int w, int h, int topCutoff, float targetTopStrength,
                int bottomCutoff, float targetBottomStrength,
                float targetBlurScale, float targetDarken, float targetFadeDist) {
            long now = System.nanoTime();
            if (!initialized) {
                initialized = true;
                lastNanos = now;
                curTop = targetTopStrength;
                curBottom = targetBottomStrength;
                curBlurScale = targetBlurScale;
                curDarken = targetDarken;
                curFadeDist = targetFadeDist;
            } else {
                float dt = Math.max(0.001f, Math.min(0.04f, (now - lastNanos) * 1e-9f));
                lastNanos = now;
                float k = 1f - (float) Math.exp(-15.0 * dt);
                curTop = step(curTop, targetTopStrength, k);
                curBottom = step(curBottom, targetBottomStrength, k);
                curBlurScale = step(curBlurScale, targetBlurScale, k);
                curDarken = step(curDarken, targetDarken, k);
                curFadeDist = step(curFadeDist, targetFadeDist, k);
            }
            if (Math.abs(curTop - targetTopStrength) > 0.005f
                    || Math.abs(curBottom - targetBottomStrength) > 0.005f
                    || Math.abs(curDarken - targetDarken) > 0.005f
                    || Math.abs(curFadeDist - targetFadeDist) > 1f) {
                view.postInvalidateOnAnimation();
            }

            if (curTop <= 0.01f && curBottom <= 0.01f) {
                clear(view);
                return;
            }

            float scale = view.getResources().getDisplayMetrics().density;
            int nextTopStep = Math.round(curTop * 16f);
            int nextBottomStep = Math.round(curBottom * 16f);
            int nextBlurStep = Math.round(curBlurScale * 16f);
            int nextDarkStep = Math.round(curDarken * 20f);
            int nextFadeQ = Math.round(curFadeDist);
            if (failed || (applied && w == width && h == height && scale == density
                    && topCutoff == top && nextTopStep == topStep
                    && bottomCutoff == bottom && nextBottomStep == bottomStep
                    && nextBlurStep == blurStep && nextDarkStep == darkStep && nextFadeQ == fadeQ)) {
                return;
            }
            try {
                if (shader == null) shader = new RuntimeShader(EDGE);
                shader.setFloatUniform("viewport", w, h);
                shader.setFloatUniform("density", scale);
                shader.setFloatUniform("top", topCutoff);
                shader.setFloatUniform("topStrength", nextTopStep / 16f);
                shader.setFloatUniform("bottom", bottomCutoff);
                shader.setFloatUniform("bottomBand", Math.min(h, BOTTOM_BAND_DP * scale));
                shader.setFloatUniform("bottomStrength", nextBottomStep / 16f);
                shader.setFloatUniform("bottomBlurScale", nextBlurStep / 16f);
                shader.setFloatUniform("bottomDarken", nextDarkStep / 20f);
                shader.setFloatUniform("bottomFadeDist", nextFadeQ);
                view.setRenderEffect(RenderEffect.createRuntimeShaderEffect(shader, "stack"));
                width = w;
                height = h;
                top = topCutoff;
                topStep = nextTopStep;
                bottom = bottomCutoff;
                bottomStep = nextBottomStep;
                blurStep = nextBlurStep;
                darkStep = nextDarkStep;
                fadeQ = nextFadeQ;
                density = scale;
                applied = true;
                if (nextTopStep > 0 && !loggedTop) {
                    loggedTop = true;
                    Log.i(TAG, "Notification top edge blur rendered at " + topCutoff + "px");
                }
                if (nextBottomStep > 0 && !loggedBottom) {
                    loggedBottom = true;
                    Log.i(TAG, "Notification bottom edge blur rendered at " + bottomCutoff + "px");
                }
            } catch (RuntimeException | LinkageError exception) {
                failed = true;
                Log.w(TAG, "Notification edge blur failed", exception);
            }
        }

        private static float step(float current, float target, float factor) {
            float next = current + (target - current) * factor;
            return Math.abs(target - next) < 0.005f ? target : next;
        }

        void clear(View view) {
            if (applied) {
                applied = false;
                view.setRenderEffect(null);
            }
        }
    }

    private static final class ShelfSmoothEffect {
        private RuntimeShader shader;
        private boolean initialized;
        private long lastNanos;
        private float curFactor = 1f;
        private int lastW;
        private int lastH;
        private int lastAlphaStep = 20;
        private boolean applied;
        private boolean failed;

        float update(View stack, View shelf, float targetFactor, float density) {
            long now = System.nanoTime();
            if (!initialized) {
                initialized = true;
                lastNanos = now;
                curFactor = targetFactor;
            } else {
                float dt = Math.max(0.001f, Math.min(0.04f, (now - lastNanos) * 1e-9f));
                lastNanos = now;
                float speed = targetFactor > curFactor ? 15f : 11f;
                float k = 1f - (float) Math.exp(-speed * dt);
                curFactor += (targetFactor - curFactor) * k;
                if (Math.abs(targetFactor - curFactor) < 0.006f) {
                    curFactor = targetFactor;
                } else {
                    stack.postInvalidateOnAnimation();
                    shelf.postInvalidateOnAnimation();
                }
            }

            if (curFactor >= 0.994f) {
                reset(shelf);
                return 1f;
            }

            int w = shelf.getWidth();
            int h = shelf.getHeight();
            if (w <= 0 || h <= 0 || failed) return curFactor;

            float sx = 0.92f + 0.08f * curFactor;
            float sy = 0.88f + 0.12f * curFactor;
            shelf.setPivotX(w * 0.5f);
            shelf.setPivotY(h * 0.5f);
            shelf.setScaleX(sx);
            shelf.setScaleY(sy);

            int alphaStep = Math.max(0, Math.min(20, Math.round(curFactor * 20f)));
            if (applied && w == lastW && h == lastH && alphaStep == lastAlphaStep) {
                return curFactor;
            }
            try {
                if (shader == null) shader = new RuntimeShader(SHELF_FADE_SHADER);
                shader.setFloatUniform("size", w, h);
                shader.setFloatUniform("alpha", alphaStep / 20f);
                shader.setFloatUniform("density", density);
                shelf.setRenderEffect(RenderEffect.createRuntimeShaderEffect(shader, "shelf"));
                lastW = w;
                lastH = h;
                lastAlphaStep = alphaStep;
                applied = true;
            } catch (RuntimeException | LinkageError e) {
                failed = true;
                Log.w(TAG, "Shelf smooth transition shader failed", e);
            }
            return curFactor;
        }

        void reset(View shelf) {
            if (applied) {
                applied = false;
                shelf.setRenderEffect(null);
            }
            if (shelf.getScaleX() != 1f || shelf.getScaleY() != 1f) {
                shelf.setScaleX(1f);
                shelf.setScaleY(1f);
            }
        }
    }

    private static final class GenieRowEffect {
        private RuntimeShader shader;
        private int width;
        private int height;
        private int clipTopQ;
        private int cutYQ;
        private int destLeftQ;
        private int destRightQ;
        private int funnelQ;
        private int strengthStep;
        private boolean applied;
        private boolean failed;
        private boolean logged;

        void update(View row, int w, int h, int rowClipTop, float cutY,
                float destLeft, float destRight, float funnelH, float strength, float density) {
            if (failed) return;
            int cyQ = Math.round(cutY);
            int dlQ = Math.round(destLeft);
            int drQ = Math.round(destRight);
            int fQ = Math.round(funnelH);
            int sQ = Math.max(0, Math.min(20, Math.round(strength * 20f)));
            if (applied && w == width && h == height && rowClipTop == clipTopQ && cyQ == cutYQ
                    && dlQ == destLeftQ && drQ == destRightQ
                    && fQ == funnelQ && sQ == strengthStep) {
                return;
            }
            try {
                if (shader == null) shader = new RuntimeShader(GENIE_ROW_SHADER);
                shader.setFloatUniform("rowSize", w, h);
                shader.setFloatUniform("clipTop", rowClipTop);
                shader.setFloatUniform("cutY", cutY);
                shader.setFloatUniform("destLeft", destLeft);
                shader.setFloatUniform("destRight", destRight);
                shader.setFloatUniform("funnelH", funnelH);
                shader.setFloatUniform("strength", sQ / 20f);
                shader.setFloatUniform("density", density);
                row.setRenderEffect(RenderEffect.createRuntimeShaderEffect(shader, "row"));
                width = w;
                height = h;
                clipTopQ = rowClipTop;
                cutYQ = cyQ;
                destLeftQ = dlQ;
                destRightQ = drQ;
                funnelQ = fQ;
                strengthStep = sQ;
                applied = true;
                if (!logged) {
                    logged = true;
                    Log.i(TAG, "Notification shelf genie effect rendered");
                }
            } catch (RuntimeException | LinkageError exception) {
                failed = true;
                Log.w(TAG, "Notification shelf genie effect failed", exception);
            }
        }

        void clear(View row) {
            if (applied) {
                applied = false;
                row.setRenderEffect(null);
            }
        }
    }
}
