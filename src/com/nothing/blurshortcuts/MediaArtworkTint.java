package com.nothing.blurshortcuts;

import android.animation.ValueAnimator;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RuntimeShader;
import android.graphics.SweepGradient;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.animation.PathInterpolator;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.Map;
import java.util.WeakHashMap;

/** Projects the compact album cover's perimeter along rays through the card. */
final class MediaArtworkTint {
    private static final String TAG = "NothingBlurPanels";
    private static final int COVER_SAMPLE_SIZE = 96;
    private static final int RAYS = 256;
    private static final int PLATE_ALPHA = 202;
    private static final PathInterpolator EASE = new PathInterpolator(0.25f, 0f, 0.16f, 1f);
    private static final int[] SAMPLE_PIXELS = new int[COVER_SAMPLE_SIZE * COVER_SAMPLE_SIZE];
    private static final String REVEAL = """
            uniform shader fromRays;
            uniform shader toRays;
            uniform float2 origin;
            uniform float radius;
            uniform float feather;
            uniform float blend;
            layout(color) uniform half4 base;

            half4 main(float2 p) {
                float distance = length(p - origin);
                float coverage = 1.0 - smoothstep(radius - feather, radius + feather, distance);
                half4 neutral = half4(base.rgb * base.a, base.a);
                half4 rays = blend <= 0.0 ? fromRays.eval(p)
                        : (blend >= 1.0 ? toRays.eval(p) : mix(fromRays.eval(p), toRays.eval(p), half(blend)));
                return mix(neutral, rays, half(coverage));
            }
            """;

    private final Method getBackground;
    private final Method getKey;
    private final Method getAction;
    private final Method getState;
    private final Method isFallback;
    private final Class<?> playing;
    private final Class<?> loadedIcon;
    private final Method getDrawable;
    private final Class<?> function;
    private final Method drawBehind;
    private final Method getSize;
    private final Method getDensity;
    private final Method getDirection;
    private final Method getDrawContext;
    private final Method getCanvas;
    private final Object unit;
    private final Method makeState;
    private final Method readState;
    private final Method writeState;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<Drawable, PaletteCache> palettes = new WeakHashMap<>();
    private final Map<Object, PlateTransition> transitions = new WeakHashMap<>();
    private boolean logged;
    private boolean drawFailed;

    private static final class PaletteCache {
        final int[] perimeter;
        int lastSurface;
        int[] lastTinted;

        PaletteCache(int[] perimeter) {
            this.perimeter = perimeter;
        }

        int[] tinted(int surface) {
            if (lastTinted != null && lastSurface == surface) return lastTinted;
            lastSurface = surface;
            lastTinted = tintColors(perimeter, surface);
            return lastTinted;
        }
    }

    MediaArtworkTint(ClassLoader loader, Class<?> modifier, Class<?> card) throws ReflectiveOperationException {
        getBackground = card.getMethod("getBackground");
        getKey = card.getMethod("getKey");
        getAction = card.getMethod("getPlayPauseAction");
        getState = getAction.getReturnType().getMethod("getState");
        isFallback = card.getMethod("isAppIconFallback");
        playing = loader.loadClass(getState.getReturnType().getName() + "$Playing");
        loadedIcon = loader.loadClass("com.android.systemui.common.shared.model.Icon$Loaded");
        getDrawable = loadedIcon.getMethod("getDrawable");
        function = loader.loadClass("kotlin.jvm.functions.Function1");
        drawBehind = loader.loadClass("androidx.compose.ui.draw.DrawModifierKt")
                .getMethod("drawBehind", modifier, function);
        Class<?> drawScope = loader.loadClass("androidx.compose.ui.graphics.drawscope.DrawScope");
        getSize = drawScope.getMethod("getSize-NH-jbRc");
        getDensity = drawScope.getMethod("getDensity");
        getDirection = drawScope.getMethod("getLayoutDirection");
        getDrawContext = drawScope.getMethod("getDrawContext");
        getCanvas = getDrawContext.getReturnType().getMethod("getCanvas");
        unit = loader.loadClass("kotlin.Unit").getField("INSTANCE").get(null);
        Class<?> state = loader.loadClass("androidx.compose.runtime.MutableState");
        Class<?> policy = loader.loadClass("androidx.compose.runtime.SnapshotMutationPolicy");
        makeState = loader.loadClass("androidx.compose.runtime.SnapshotStateKt")
                .getMethod("mutableStateOf$default", Object.class, policy, int.class, Object.class);
        readState = state.getMethod("getValue");
        writeState = state.getMethod("setValue", Object.class);
    }

    Object addTo(Object modifier, Object card, boolean dual, int surface) throws ReflectiveOperationException {
        if (drawFailed) return null;
        Object key = getKey.invoke(card);
        if (key == null) return null;
        int flat = (surface & 0x00ffffff) | (Math.round(Color.alpha(surface) * 0.65f) << 24);
        Object action = getAction.invoke(card);
        int[] colors = null;
        if (action != null && playing.isInstance(getState.invoke(action)) && !(Boolean) isFallback.invoke(card)) {
            Object artwork = getBackground.invoke(card);
            if (loadedIcon.isInstance(artwork)) {
                Drawable drawable = (Drawable) getDrawable.invoke(artwork);
                if (drawable != null) {
                    PaletteCache cache = palettes.get(drawable);
                    if (cache == null) {
                        cache = new PaletteCache(samplePerimeter(drawable));
                        palettes.put(drawable, cache);
                    }
                    colors = cache.tinted(surface);
                }
            }
        }
        PlateTransition transition = transitions.get(key);
        if (transition == null && colors == null) return null;
        if (transition == null) {
            transition = new PlateTransition(flat);
            transitions.put(key, transition);
        }
        transition.retarget(colors, flat);
        return drawBehind.invoke(null, modifier, transition.block(dual));
    }

    private static int[] tintColors(int[] palette, int surface) {
        int[] colors = new int[palette.length];
        int contrast = Color.luminance(surface) < 0.4f ? 0 : 255;
        for (int i = 0; i < colors.length; i++) {
            int sample = palette[i];
            float tint = 0.58f * Color.alpha(sample) / 255f;
            int red = mix(Color.red(surface), Color.red(sample), tint);
            int green = mix(Color.green(surface), Color.green(sample), tint);
            int blue = mix(Color.blue(surface), Color.blue(sample), tint);
            // Retain the hue while keeping the foreground controls legible in either theme.
            float luminance = Color.luminance(Color.rgb(red, green, blue));
            int color = Color.rgb(red, green, blue);
            while (contrast == 0 ? luminance > 0.135f : luminance < 0.53f) {
                red = mix(red, contrast, 0.15f);
                green = mix(green, contrast, 0.15f);
                blue = mix(blue, contrast, 0.15f);
                color = Color.rgb(red, green, blue);
                luminance = Color.luminance(color);
            }
            colors[i] = (color & 0x00ffffff) | (PLATE_ALPHA << 24);
        }
        return colors;
    }

    private final class PlateTransition {
        private final Object signal;
        private Object dualBlock;
        private Object regularBlock;
        private ValueAnimator animator;
        private int revision;
        private int request;
        private int base;
        private int lastGoalSurface;
        private float lastGoalReveal;
        private int[] lastGoalColors;
        private int[] fromColors;
        private int[] toColors;
        private boolean crossfadeColors;
        private int colorsVersion;
        private float blend = 1f;
        private float reveal;
        private float fromReveal;
        private float targetReveal;

        PlateTransition(int flat) throws ReflectiveOperationException {
            base = flat;
            lastGoalSurface = flat;
            signal = makeState.invoke(null, 0, null, 2, null);
        }

        void retarget(int[] colors, int flat) {
            float goal = colors == null ? 0f : 1f;
            if (flat == lastGoalSurface && goal == lastGoalReveal
                    && (colors == null || colors == lastGoalColors || Arrays.equals(lastGoalColors, colors))) {
                return;
            }
            lastGoalSurface = flat;
            lastGoalReveal = goal;
            if (colors != null) lastGoalColors = colors;
            base = flat;
            int id = ++request;
            main.post(() -> {
                if (id != request) return;
                if (animator != null) animator.cancel();
                base = flat;
                if (colors == null) {
                    if (reveal > 0f && crossfadeColors && fromColors != null && toColors != null && blend < 1f) {
                        int[] snap = snapshotColors(fromColors, toColors, blend);
                        fromColors = snap;
                        toColors = snap;
                        colorsVersion++;
                    }
                    crossfadeColors = false;
                    blend = 1f;
                } else if (reveal == 0f || toColors == null) {
                    fromColors = colors;
                    toColors = colors;
                    crossfadeColors = false;
                    blend = 1f;
                    colorsVersion++;
                } else {
                    int[] snap = (crossfadeColors && fromColors != null && blend < 1f)
                            ? snapshotColors(fromColors, toColors, blend)
                            : toColors;
                    if (snap == colors || Arrays.equals(snap, colors)) {
                        fromColors = colors;
                        toColors = colors;
                        crossfadeColors = false;
                        blend = 1f;
                    } else {
                        fromColors = snap;
                        toColors = colors;
                        crossfadeColors = true;
                        blend = 0f;
                    }
                    colorsVersion++;
                }
                fromReveal = reveal;
                targetReveal = goal;
                if (!ValueAnimator.areAnimatorsEnabled()) {
                    update(1f);
                    return;
                }
                animator = ValueAnimator.ofFloat(0f, 1f);
                animator.setDuration(targetReveal > 0f ? 390 : 300);
                animator.setInterpolator(EASE);
                animator.addUpdateListener(value -> update((Float) value.getAnimatedValue()));
                animator.start();
            });
        }

        private void update(float progress) {
            reveal = fromReveal + (targetReveal - fromReveal) * progress;
            blend = crossfadeColors ? progress : 1f;
            try {
                writeState.invoke(signal, ++revision);
            } catch (ReflectiveOperationException exception) {
                Log.w(TAG, "Compact media tint invalidation failed", exception);
                if (animator != null) animator.cancel();
            }
        }

        Object block(boolean dual) {
            Object block = dual ? dualBlock : regularBlock;
            if (block == null) {
                block = makeBlock(dual ? 47f : 56f);
                if (dual) dualBlock = block;
                else regularBlock = block;
            }
            return block;
        }

        private Object makeBlock(float coverCenterDp) {
            return Proxy.newProxyInstance(function.getClassLoader(), new Class<?>[] { function },
                new java.lang.reflect.InvocationHandler() {
                    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
                    private float lastX = Float.NaN;
                    private float lastY = Float.NaN;
                    private float lastWidth;
                    private int lastColorsVersion = -1;
                    private int lastRevision = -1;
                    private SweepGradient cachedFrom;
                    private SweepGradient cachedTo;
                    private final RuntimeShader shader = new RuntimeShader(REVEAL);

                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) {
                        switch (method.getName()) {
                            case "hashCode": return System.identityHashCode(proxy);
                            case "equals": return proxy == args[0];
                            case "toString": return "Compact media artwork tint";
                            case "invoke": break;
                            default: return unit;
                        }
                        if (!drawFailed) {
                            try {
                                draw(args[0]);
                            } catch (ReflectiveOperationException | RuntimeException | LinkageError exception) {
                                drawFailed = true;
                                Log.w(TAG, "Compact media artwork tint failed", exception);
                            }
                        }
                        return unit;
                    }

                    private void draw(Object scope) throws ReflectiveOperationException {
                        Canvas canvas = XposedInit.getNativeCanvas(getCanvas.invoke(getDrawContext.invoke(scope)));
                        if (canvas == null) return;
                        long size = (Long) getSize.invoke(scope);
                        float width = Float.intBitsToFloat((int) (size >>> 32));
                        float height = Float.intBitsToFloat((int) size);
                        if (!(width > 0f && height > 0f) || !Float.isFinite(width) || !Float.isFinite(height)) return;
                        float density = (Float) getDensity.invoke(scope);
                        float x = Math.min(width / 2f, coverCenterDp * density);
                        if ("Rtl".equals(((Enum<?>) getDirection.invoke(scope)).name())) x = width - x;
                        float y = height / 2f;
                        int currentRevision = (Integer) readState.invoke(signal);
                        int[] activeTo = toColors;
                        if (reveal <= 0f || activeTo == null) {
                            paint.setShader(null);
                            paint.setColor(base);
                            lastRevision = -1;
                        } else {
                            boolean originOrColorsChanged = x != lastX || y != lastY || colorsVersion != lastColorsVersion;
                            if (originOrColorsChanged) {
                                cachedTo = new SweepGradient(x, y, activeTo, null);
                                int[] activeFrom = fromColors;
                                cachedFrom = (crossfadeColors && activeFrom != null && activeFrom != activeTo)
                                        ? new SweepGradient(x, y, activeFrom, null)
                                        : cachedTo;
                                shader.setInputShader("fromRays", cachedFrom);
                                shader.setInputShader("toRays", cachedTo);
                                shader.setFloatUniform("origin", x, y);
                                lastColorsVersion = colorsVersion;
                            }
                            if (originOrColorsChanged || width != lastWidth || currentRevision != lastRevision) {
                                float farthest = (float) Math.hypot(Math.max(x, width - x), y);
                                float feather = 28f * density;
                                shader.setFloatUniform("radius", -feather + (farthest + 2f * feather) * reveal);
                                shader.setFloatUniform("feather", feather);
                                shader.setFloatUniform("blend", crossfadeColors ? blend : 1f);
                                shader.setColorUniform("base", base);
                                if (paint.getShader() != shader) {
                                    paint.setColor(Color.WHITE);
                                    paint.setShader(shader);
                                }
                                lastX = x;
                                lastY = y;
                                lastWidth = width;
                                lastRevision = currentRevision;
                            }
                        }
                        canvas.drawRect(0, 0, width, height, paint);
                        if (!logged && reveal > 0f) {
                            logged = true;
                            Log.i(TAG, "Compact media artwork rays rendered");
                        }
                    }
                });
        }
    }

    private static int[] snapshotColors(int[] from, int[] to, float progress) {
        int[] out = new int[to.length];
        for (int i = 0; i < out.length; i++) {
            int a = from[i];
            int b = to[i];
            out[i] = Color.argb(mix(Color.alpha(a), Color.alpha(b), progress),
                    mix(Color.red(a), Color.red(b), progress),
                    mix(Color.green(a), Color.green(b), progress),
                    mix(Color.blue(a), Color.blue(b), progress));
        }
        return out;
    }

    private static int[] samplePerimeter(Drawable artwork) {
        Bitmap bitmap = Bitmap.createBitmap(COVER_SAMPLE_SIZE, COVER_SAMPLE_SIZE, Bitmap.Config.ARGB_8888);
        Drawable.ConstantState state = artwork.getConstantState();
        Drawable source = state == null ? artwork : state.newDrawable().mutate();
        Rect original = new Rect(source.getBounds());
        int width = Math.max(1, source.getIntrinsicWidth());
        int height = Math.max(1, source.getIntrinsicHeight());
        float scale = (float) COVER_SAMPLE_SIZE / Math.min(width, height);
        int halfWidth = Math.round(width * scale / 2f);
        int halfHeight = Math.round(height * scale / 2f);
        int center = COVER_SAMPLE_SIZE / 2;
        try {
            source.setBounds(center - halfWidth, center - halfHeight, center + halfWidth, center + halfHeight);
            source.draw(new Canvas(bitmap));
        } finally {
            source.setBounds(original);
        }
        int[] samples = new int[RAYS + 1];
        synchronized (SAMPLE_PIXELS) {
            bitmap.getPixels(SAMPLE_PIXELS, 0, COVER_SAMPLE_SIZE, 0, 0, COVER_SAMPLE_SIZE, COVER_SAMPLE_SIZE);
            bitmap.recycle();
            for (int ray = 0; ray < RAYS; ray++) {
                double angle = ray * 2.0 * Math.PI / RAYS;
                double x = Math.cos(angle);
                double y = Math.sin(angle);
                double edge = (COVER_SAMPLE_SIZE / 2.0 - 1.5) / Math.max(Math.abs(x), Math.abs(y));
                int px = Math.max(0, Math.min(COVER_SAMPLE_SIZE - 1, (int) Math.round(center - 0.5 + x * edge)));
                int py = Math.max(0, Math.min(COVER_SAMPLE_SIZE - 1, (int) Math.round(center - 0.5 + y * edge)));
                samples[ray] = SAMPLE_PIXELS[py * COVER_SAMPLE_SIZE + px];
            }
        }
        int[] smoothed = new int[samples.length];
        for (int ray = 0; ray < RAYS; ray++) {
            int before = samples[(ray + RAYS - 1) % RAYS];
            int current = samples[ray];
            int after = samples[(ray + 1) % RAYS];
            smoothed[ray] = Color.argb(smooth(Color.alpha(before), Color.alpha(current), Color.alpha(after)),
                    smooth(Color.red(before), Color.red(current), Color.red(after)),
                    smooth(Color.green(before), Color.green(current), Color.green(after)),
                    smooth(Color.blue(before), Color.blue(current), Color.blue(after)));
        }
        smoothed[RAYS] = smoothed[0];
        return smoothed;
    }

    private static int smooth(int before, int current, int after) {
        return (before + current * 2 + after + 2) / 4;
    }

    private static int mix(int from, int to, float amount) {
        return Math.round(from + (to - from) * amount);
    }
}
