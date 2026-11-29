package com.nothing.mediasheet;

import android.content.Context;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.PorterDuff;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.RuntimeShader;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.util.Log;
import android.view.WindowManager;
import android.widget.ImageView;

import java.lang.reflect.Method;

final class GlassArtworkHelper {
    static final int DARK_FILL = 0xc8141417;
    static final int LIGHT_FILL = 0xd6f2f2f6;
    static final int DARK_FALLBACK_FILL = 0xec141417;
    static final int LIGHT_FALLBACK_FILL = 0xecf2f2f6;
    static final int DARK_BORDER = 0x58ffffff;
    static final int LIGHT_BORDER = 0xa6ffffff;
    static final int DARK_PILL_FILL = 0x26ffffff;
    static final int LIGHT_PILL_FILL = 0x1a000000;
    static final int DARK_PILL_BORDER = 0x45ffffff;
    static final int LIGHT_PILL_BORDER = 0x30000000;
    static final float CARD_CORNER_DP = 30f;
    static final float STROKE_DP = 0.75f;

    private static final String LIVING_GLASS_AGSL = """
            uniform float2 uSize;
            uniform float2 uOrigin;
            uniform float uTime;
            uniform float uOpen;
            layout(color) uniform half4 uBase;
            layout(color) uniform half4 uColor1;
            layout(color) uniform half4 uColor2;
            layout(color) uniform half4 uColor3;

            half4 main(float2 p) {
                float2 uv = (p - uOrigin) / max(uSize, float2(1.0));
                float2 c1 = float2(0.22 + 0.14 * sin(uTime * 0.78), 0.56 + 0.12 * cos(uTime * 0.61));
                float2 c2 = float2(0.78 + 0.14 * cos(uTime * 0.66), 0.66 + 0.13 * sin(uTime * 0.52));
                float2 c3 = float2(0.50 + 0.18 * sin(uTime * 0.49 + 1.9), 0.88 + 0.08 * cos(uTime * 0.71));

                float d1 = smoothstep(0.68, 0.04, length((uv - c1) * float2(1.0, 1.15)));
                float d2 = smoothstep(0.66, 0.05, length((uv - c2) * float2(1.0, 1.14)));
                float d3 = smoothstep(0.62, 0.04, length((uv - c3) * float2(0.95, 1.24)));

                float regionMask = smoothstep(0.24, 0.58, uv.y) * uOpen;

                half3 rgb = uBase.rgb;
                rgb = mix(rgb, uColor1.rgb, half(d1 * 0.56 * regionMask));
                rgb = mix(rgb, uColor2.rgb, half(d2 * 0.50 * regionMask));
                rgb = mix(rgb, uColor3.rgb, half(d3 * 0.46 * regionMask));

                // Subtle darkening focus under the center Play button & controls for stronger legibility
                float playSpot = smoothstep(0.45, 0.0, length((uv - float2(0.5, 0.72)) * float2(0.85, 1.35)));
                rgb = mix(rgb, uBase.rgb * half(0.72), half(playSpot * 0.34 * uOpen));

                float rim = smoothstep(0.05, 0.0, uv.y) * 0.06;
                rgb += half3(rim);

                return half4(rgb * uBase.a, uBase.a);
            }
            """;

    private GlassArtworkHelper() {}

    static boolean isDark(Context context) {
        if (context != null) {
            Context app = context.getApplicationContext();
            Context check = app != null ? app : context;
            return (check.getResources().getConfiguration().uiMode
                    & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        }
        return (Resources.getSystem().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }

    static boolean isSystemBlurEnabled(Context context) {
        if (context == null) return false;
        try {
            WindowManager wm = context.getSystemService(WindowManager.class);
            return wm != null && wm.isCrossWindowBlurEnabled();
        } catch (Throwable ignored) {
            return false;
        }
    }

    static float dp(Context context, float dp) {
        return dp * context.getResources().getDisplayMetrics().density;
    }

    static int dpInt(Context context, float dp) {
        return Math.round(dp(context, dp));
    }

    static Drawable resolveSystemUiIcon(Context context, Object iconObj) {
        if (iconObj == null) return null;
        if (iconObj instanceof Drawable) {
            return cloneDrawable(context, (Drawable) iconObj);
        }
        try {
            String name = iconObj.getClass().getName();
            if (name.endsWith("Icon$Loaded")) {
                Method getDrawable = iconObj.getClass().getMethod("getDrawable");
                Object d = getDrawable.invoke(iconObj);
                if (d instanceof Drawable) {
                    return cloneDrawable(context, (Drawable) d);
                }
            } else if (name.endsWith("Icon$Resource") && context != null) {
                Method getResId = iconObj.getClass().getMethod("getResId");
                Object id = getResId.invoke(iconObj);
                if (id instanceof Integer && ((Integer) id) != 0) {
                    Drawable d = context.getDrawable((Integer) id);
                    return d != null ? cloneDrawable(context, d) : null;
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    static Drawable cloneDrawable(Context context, Drawable d) {
        if (d == null) return null;
        try {
            Drawable.ConstantState cs = d.getConstantState();
            if (cs != null) {
                Drawable copy = context != null
                        ? cs.newDrawable(context.getResources())
                        : cs.newDrawable();
                return copy.mutate();
            }
        } catch (Throwable ignored) {}
        return d.mutate();
    }

    static void applyMonochromeIcon(ImageView view, Drawable raw, int tintColor) {
        if (view == null) return;
        if (raw == null) {
            view.setImageDrawable(null);
            view.clearColorFilter();
            return;
        }
        Drawable d = cloneDrawable(view.getContext(), raw);
        d.clearColorFilter();
        d.setTintList(null);
        d.setTint(tintColor);
        view.setImageDrawable(d);
        view.setColorFilter(tintColor, PorterDuff.Mode.SRC_IN);
    }

    static Bitmap drawableToBitmap(Drawable drawable, int maxDimension) {
        if (drawable == null) return null;
        if (drawable instanceof BitmapDrawable) {
            Bitmap bmp = ((BitmapDrawable) drawable).getBitmap();
            if (bmp != null && !bmp.isRecycled()) {
                return bmp;
            }
        }
        int w = drawable.getIntrinsicWidth();
        int h = drawable.getIntrinsicHeight();
        if (w <= 0 || h <= 0) {
            w = maxDimension;
            h = maxDimension;
        } else if (Math.max(w, h) > maxDimension) {
            float scale = (float) maxDimension / Math.max(w, h);
            w = Math.max(1, Math.round(w * scale));
            h = Math.max(1, Math.round(h * scale));
        }
        try {
            Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(out);
            Rect prev = new Rect(drawable.getBounds());
            drawable.setBounds(0, 0, w, h);
            drawable.draw(canvas);
            drawable.setBounds(prev);
            return out;
        } catch (Throwable t) {
            return null;
        }
    }

    static Bitmap downscaleBitmapIfNeeded(Bitmap src, int maxDimension) {
        if (src == null || src.isRecycled()) return null;
        int w = src.getWidth();
        int h = src.getHeight();
        if (w <= maxDimension && h <= maxDimension) {
            return src;
        }
        float scale = (float) maxDimension / Math.max(w, h);
        int dw = Math.max(1, Math.round(w * scale));
        int dh = Math.max(1, Math.round(h * scale));
        try {
            return Bitmap.createScaledBitmap(src, dw, dh, true);
        } catch (Throwable ignored) {
            return src;
        }
    }

    /**
     * Captures and Gaussian-blurs the expanded artwork region directly behind the app icon badge,
     * then crops the clean center circle patch so edges show neighboring artwork colors with zero border artifacts.
     */
    static Bitmap buildBadgeBlurBitmap(Bitmap artwork, int cardW, int artH,
            float badgeLeft, float badgeTop, float badgeSize) {
        if (artwork == null || artwork.isRecycled() || cardW <= 0 || artH <= 0 || badgeSize <= 0f) {
            return null;
        }
        int bw = artwork.getWidth();
        int bh = artwork.getHeight();
        if (bw <= 0 || bh <= 0) return null;

        float scale = Math.max((float) cardW / bw, (float) artH / bh);
        float dx = (cardW - bw * scale) * 0.5f;
        float dy = (artH - bh * scale) * 0.5f;

        float margin = badgeSize * 0.50f;
        float heroL = badgeLeft - margin;
        float heroT = badgeTop - margin;
        float heroR = badgeLeft + badgeSize + margin;
        float heroB = badgeTop + badgeSize + margin;

        RectF dstRect = new RectF(dx - heroL, dy - heroT, dx + bw * scale - heroL, dy + bh * scale - heroT);
        final int patchSize = 88;
        float patchScale = patchSize / Math.max(1f, heroR - heroL);

        try {
            Bitmap patch = Bitmap.createBitmap(patchSize, patchSize, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(patch);
            RectF scaledDst = new RectF(
                    dstRect.left * patchScale,
                    dstRect.top * patchScale,
                    dstRect.right * patchScale,
                    dstRect.bottom * patchScale);
            Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
            c.drawBitmap(artwork, null, scaledDst, p);

            int[] pixels = new int[patchSize * patchSize];
            int[] tmp = new int[patchSize * patchSize];
            patch.getPixels(pixels, 0, patchSize, 0, 0, patchSize, patchSize);
            boxBlurPass(pixels, tmp, patchSize, patchSize, 10);
            boxBlurPass(pixels, tmp, patchSize, patchSize, 8);
            patch.setPixels(pixels, 0, patchSize, 0, 0, patchSize, patchSize);

            int cropOffset = Math.round(margin * patchScale);
            int cropSize = Math.max(8, patchSize - cropOffset * 2);
            return Bitmap.createBitmap(patch, cropOffset, cropOffset, cropSize, cropSize);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void boxBlurPass(int[] pixels, int[] tmp, int w, int h, int radius) {
        int div = radius * 2 + 1;
        // Horizontal
        for (int y = 0; y < h; y++) {
            int rowOff = y * w;
            int rSum = 0, gSum = 0, bSum = 0;
            for (int i = -radius; i <= radius; i++) {
                int cx = Math.max(0, Math.min(w - 1, i));
                int px = pixels[rowOff + cx];
                rSum += (px >> 16) & 0xff;
                gSum += (px >> 8) & 0xff;
                bSum += px & 0xff;
            }
            for (int x = 0; x < w; x++) {
                tmp[rowOff + x] = 0xff000000
                        | ((rSum / div) << 16)
                        | ((gSum / div) << 8)
                        | (bSum / div);
                int addX = Math.min(w - 1, x + 1 + radius);
                int remX = Math.max(0, x - radius);
                int pAdd = pixels[rowOff + addX];
                int pRem = pixels[rowOff + remX];
                rSum += ((pAdd >> 16) & 0xff) - ((pRem >> 16) & 0xff);
                gSum += ((pAdd >> 8) & 0xff) - ((pRem >> 8) & 0xff);
                bSum += (pAdd & 0xff) - (pRem & 0xff);
            }
        }
        // Vertical
        for (int x = 0; x < w; x++) {
            int rSum = 0, gSum = 0, bSum = 0;
            for (int i = -radius; i <= radius; i++) {
                int cy = Math.max(0, Math.min(h - 1, i));
                int px = tmp[cy * w + x];
                rSum += (px >> 16) & 0xff;
                gSum += (px >> 8) & 0xff;
                bSum += px & 0xff;
            }
            for (int y = 0; y < h; y++) {
                pixels[y * w + x] = 0xff000000
                        | ((rSum / div) << 16)
                        | ((gSum / div) << 8)
                        | (bSum / div);
                int addY = Math.min(h - 1, y + 1 + radius);
                int remY = Math.max(0, y - radius);
                int pAdd = tmp[addY * w + x];
                int pRem = tmp[remY * w + x];
                rSum += ((pAdd >> 16) & 0xff) - ((pRem >> 16) & 0xff);
                gSum += ((pAdd >> 8) & 0xff) - ((pRem >> 8) & 0xff);
                bSum += (pAdd & 0xff) - (pRem & 0xff);
            }
        }
    }

    /**
     * Extracts [baseFill, accent1, accent2, accent3] from the album cover for the animated glass shader.
     */
    static int[] extractArtworkPalette(Bitmap bitmap, boolean dark, boolean blurEnabled) {
        int base = dark
                ? (blurEnabled ? DARK_FILL : DARK_FALLBACK_FILL)
                : (blurEnabled ? LIGHT_FILL : LIGHT_FALLBACK_FILL);
        int def1 = dark ? 0xff2b3342 : 0xffd5deee;
        int def2 = dark ? 0xff3b2c3d : 0xffe4d8ea;
        int def3 = dark ? 0xff25353a : 0xffd4e4e6;
        if (bitmap == null || bitmap.isRecycled()) {
            return new int[] { base, def1, def2, def3 };
        }

        int w = bitmap.getWidth();
        int h = bitmap.getHeight();
        if (w <= 0 || h <= 0) {
            return new int[] { base, def1, def2, def3 };
        }

        int grid = 6;
        int[] samples = new int[grid * grid];
        float[] sat = new float[grid * grid];
        int count = 0;
        long rSum = 0, gSum = 0, bSum = 0;
        float[] hsv = new float[3];

        for (int gy = 0; gy < grid; gy++) {
            int y = Math.min(h - 1, Math.round((gy + 0.5f) * h / grid));
            for (int gx = 0; gx < grid; gx++) {
                int x = Math.min(w - 1, Math.round((gx + 0.5f) * w / grid));
                int c = bitmap.getPixel(x, y);
                if (Color.alpha(c) < 32) continue;
                Color.colorToHSV(c, hsv);
                samples[count] = c;
                sat[count] = hsv[1] * (0.4f + 0.6f * hsv[2]);
                if (gy >= 3) {
                    rSum += Color.red(c);
                    gSum += Color.green(c);
                    bSum += Color.blue(c);
                }
                count++;
            }
        }
        if (count == 0) {
            return new int[] { base, def1, def2, def3 };
        }

        // Base fill gently tinted toward lower artwork average
        int avgColor = (rSum + gSum + bSum) > 0
                ? Color.rgb((int) (rSum / Math.max(1, count / 2)),
                            (int) (gSum / Math.max(1, count / 2)),
                            (int) (bSum / Math.max(1, count / 2)))
                : samples[0];
        int baseFill = clampGlassBase(base, avgColor, dark);

        // Pick color 1: most vibrant sample across the cover
        int idx1 = 0;
        for (int i = 1; i < count; i++) {
            if (sat[i] > sat[idx1]) idx1 = i;
        }
        int raw1 = samples[idx1];

        // Pick color 2: sample with highest combined vibrancy + RGB distance from color 1
        int idx2 = idx1;
        double bestScore2 = -1.0;
        for (int i = 0; i < count; i++) {
            double dist = colorDist(samples[i], raw1);
            double score = dist * (0.45 + sat[i]);
            if (score > bestScore2) {
                bestScore2 = score;
                idx2 = i;
            }
        }
        int raw2 = samples[idx2];

        // Pick color 3: biased toward lower-half / contrasting from both 1 and 2
        int idx3 = idx2;
        double bestScore3 = -1.0;
        for (int i = 0; i < count; i++) {
            double d1 = colorDist(samples[i], raw1);
            double d2 = colorDist(samples[i], raw2);
            double lowerBonus = i >= (count / 2) ? 1.25 : 0.85;
            double score = Math.min(d1, d2) * lowerBonus * (0.4 + sat[i]);
            if (score > bestScore3) {
                bestScore3 = score;
                idx3 = i;
            }
        }
        int raw3 = samples[idx3];

        return new int[] {
                baseFill,
                tuneBlobColor(raw1, baseFill, dark, 0f),
                tuneBlobColor(raw2, baseFill, dark, 22f),
                tuneBlobColor(raw3, baseFill, dark, -18f)
        };
    }

    private static int clampGlassBase(int base, int avgColor, boolean dark) {
        float w = dark ? 0.24f : 0.14f;
        int r = mix(Color.red(base), Color.red(avgColor), w);
        int g = mix(Color.green(base), Color.green(avgColor), w);
        int b = mix(Color.blue(base), Color.blue(avgColor), w);
        if (dark) {
            float luma = Color.luminance(Color.rgb(r, g, b));
            while (luma > 0.085f) {
                r = mix(r, 16, 0.24f);
                g = mix(g, 16, 0.24f);
                b = mix(b, 19, 0.24f);
                luma = Color.luminance(Color.rgb(r, g, b));
            }
        } else {
            float luma = Color.luminance(Color.rgb(r, g, b));
            while (luma < 0.76f) {
                r = mix(r, 245, 0.24f);
                g = mix(g, 245, 0.24f);
                b = mix(b, 248, 0.24f);
                luma = Color.luminance(Color.rgb(r, g, b));
            }
        }
        return Color.argb(Color.alpha(base), r, g, b);
    }

    private static int tuneBlobColor(int raw, int baseFill, boolean dark, float fallbackHueShift) {
        float[] hsv = new float[3];
        Color.colorToHSV(raw, hsv);
        if (hsv[1] < 0.14f) {
            Color.colorToHSV(baseFill, hsv);
            hsv[0] = (hsv[0] + fallbackHueShift + 360f) % 360f;
            hsv[1] = 0.26f;
        } else {
            hsv[1] = Math.min(0.82f, Math.max(0.32f, hsv[1] * 1.15f));
        }
        if (dark) {
            hsv[2] = Math.max(0.28f, Math.min(0.56f, hsv[2] < 0.28f ? 0.38f : hsv[2] * 0.78f));
        } else {
            hsv[2] = Math.max(0.76f, Math.min(0.94f, hsv[2]));
            hsv[1] = Math.min(0.45f, hsv[1]);
        }
        return Color.HSVToColor(255, hsv);
    }

    private static double colorDist(int a, int b) {
        int dr = Color.red(a) - Color.red(b);
        int dg = Color.green(a) - Color.green(b);
        int db = Color.blue(a) - Color.blue(b);
        return Math.sqrt(dr * dr + dg * dg + db * db);
    }

    private static int mix(int from, int to, float amount) {
        return Math.max(0, Math.min(255, Math.round(from + (to - from) * amount)));
    }

    /**
     * Renders the card's animated multi-color AGSL mesh glass background + 0.75dp glass border,
     * supporting dynamic morph bounds for container expansion from the QS/notification widget.
     */
    static final class LivingGlassDrawable extends Drawable {
        private final Paint mFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mBorderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF mDrawRect = new RectF();
        private final RectF mMorphRect = new RectF();
        private boolean mUseMorphRect;
        private float mCornerPx;
        private float mStrokePx;
        private int mBorderColor;
        private int[] mPalette;
        private float mTimeSec;
        private float mOpenAmount = 1f;
        private RuntimeShader mShader;
        private boolean mShaderFailed;

        LivingGlassDrawable(int[] palette, int borderColor, float cornerPx, float strokePx) {
            mPalette = palette.clone();
            mBorderColor = borderColor;
            mCornerPx = cornerPx;
            mStrokePx = strokePx;
            mBorderPaint.setStyle(Paint.Style.STROKE);
            mBorderPaint.setStrokeWidth(strokePx);
            mBorderPaint.setColor(borderColor);
            try {
                mShader = new RuntimeShader(LIVING_GLASS_AGSL);
            } catch (Throwable t) {
                mShaderFailed = true;
                Log.w(XposedInit.TAG, "AGSL shader unavailable, using solid glass fallback", t);
            }
        }

        void setPalette(int[] palette, int borderColor) {
            mPalette = palette.clone();
            mBorderColor = borderColor;
            mBorderPaint.setColor(borderColor);
            invalidateSelf();
        }

        void setTime(float timeSec) {
            mTimeSec = timeSec;
            invalidateSelf();
        }

        void setOpenAmount(float openAmount) {
            mOpenAmount = Math.max(0f, Math.min(1f, openAmount));
            invalidateSelf();
        }

        void setMorphState(boolean active, float left, float top, float right, float bottom,
                float cornerPx, float strokePx) {
            mUseMorphRect = active;
            if (active) {
                mMorphRect.set(left, top, right, bottom);
            }
            mCornerPx = cornerPx;
            mStrokePx = strokePx;
            mBorderPaint.setStrokeWidth(strokePx);
            invalidateSelf();
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            if (b.isEmpty()) return;
            if (mUseMorphRect) {
                mDrawRect.set(mMorphRect);
            } else {
                mDrawRect.set(b);
            }
            if (mDrawRect.width() <= 1f || mDrawRect.height() <= 1f) return;

            if (mShader != null && !mShaderFailed) {
                try {
                    mShader.setFloatUniform("uSize", mDrawRect.width(), mDrawRect.height());
                    mShader.setFloatUniform("uOrigin", mDrawRect.left, mDrawRect.top);
                    mShader.setFloatUniform("uTime", mTimeSec);
                    mShader.setFloatUniform("uOpen", mOpenAmount);
                    mShader.setColorUniform("uBase", mPalette[0]);
                    mShader.setColorUniform("uColor1", mPalette[1]);
                    mShader.setColorUniform("uColor2", mPalette[2]);
                    mShader.setColorUniform("uColor3", mPalette[3]);
                    mFillPaint.setShader(mShader);
                    mFillPaint.setColor(Color.WHITE);
                } catch (Throwable t) {
                    mShaderFailed = true;
                    mFillPaint.setShader(null);
                    mFillPaint.setColor(mPalette[0]);
                }
            } else {
                mFillPaint.setShader(null);
                mFillPaint.setColor(mPalette[0]);
            }

            canvas.drawRoundRect(mDrawRect, mCornerPx, mCornerPx, mFillPaint);

            float inset = mStrokePx * 0.5f;
            float strokeRadius = Math.max(0f, mCornerPx - inset);
            canvas.drawRoundRect(
                    mDrawRect.left + inset,
                    mDrawRect.top + inset,
                    mDrawRect.right - inset,
                    mDrawRect.bottom - inset,
                    strokeRadius, strokeRadius, mBorderPaint);
        }

        @Override
        public void setAlpha(int alpha) {
            mFillPaint.setAlpha(alpha);
            mBorderPaint.setAlpha(Math.round(Color.alpha(mBorderColor) * (alpha / 255f)));
            invalidateSelf();
        }

        @Override
        public void setColorFilter(ColorFilter colorFilter) {
            mFillPaint.setColorFilter(colorFilter);
            invalidateSelf();
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    // ---- Crisp geometric Canvas icons ----

    static Drawable makePlayIcon(int color) {
        return new PathIconDrawable(color) {
            @Override
            void drawIcon(Canvas c, float s, Paint p) {
                p.setStyle(Paint.Style.FILL);
                p.setStrokeJoin(Paint.Join.ROUND);
                Path path = new Path();
                path.moveTo(s * 0.30f, s * 0.20f);
                path.lineTo(s * 0.80f, s * 0.50f);
                path.lineTo(s * 0.30f, s * 0.80f);
                path.close();
                c.drawPath(path, p);
            }
        };
    }

    static Drawable makePauseIcon(int color) {
        return new PathIconDrawable(color) {
            @Override
            void drawIcon(Canvas c, float s, Paint p) {
                p.setStyle(Paint.Style.FILL);
                float r = s * 0.06f;
                c.drawRoundRect(s * 0.27f, s * 0.21f, s * 0.43f, s * 0.79f, r, r, p);
                c.drawRoundRect(s * 0.57f, s * 0.21f, s * 0.73f, s * 0.79f, r, r, p);
            }
        };
    }

    static Drawable makePrevIcon(int color) {
        return new PathIconDrawable(color) {
            @Override
            void drawIcon(Canvas c, float s, Paint p) {
                p.setStyle(Paint.Style.FILL);
                float r = s * 0.04f;
                c.drawRoundRect(s * 0.20f, s * 0.24f, s * 0.29f, s * 0.76f, r, r, p);
                Path tri = new Path();
                tri.moveTo(s * 0.78f, s * 0.23f);
                tri.lineTo(s * 0.34f, s * 0.50f);
                tri.lineTo(s * 0.78f, s * 0.77f);
                tri.close();
                c.drawPath(tri, p);
            }
        };
    }

    static Drawable makeNextIcon(int color) {
        return new PathIconDrawable(color) {
            @Override
            void drawIcon(Canvas c, float s, Paint p) {
                p.setStyle(Paint.Style.FILL);
                float r = s * 0.04f;
                c.drawRoundRect(s * 0.71f, s * 0.24f, s * 0.80f, s * 0.76f, r, r, p);
                Path tri = new Path();
                tri.moveTo(s * 0.22f, s * 0.23f);
                tri.lineTo(s * 0.66f, s * 0.50f);
                tri.lineTo(s * 0.22f, s * 0.77f);
                tri.close();
                c.drawPath(tri, p);
            }
        };
    }

    static Drawable makeSpeakerLowIcon(int color) {
        return new PathIconDrawable(color) {
            @Override
            void drawIcon(Canvas c, float s, Paint p) {
                p.setStyle(Paint.Style.FILL);
                Path body = new Path();
                body.moveTo(s * 0.20f, s * 0.38f);
                body.lineTo(s * 0.36f, s * 0.38f);
                body.lineTo(s * 0.56f, s * 0.22f);
                body.lineTo(s * 0.56f, s * 0.78f);
                body.lineTo(s * 0.36f, s * 0.62f);
                body.lineTo(s * 0.20f, s * 0.62f);
                body.close();
                c.drawPath(body, p);

                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(s * 0.085f);
                p.setStrokeCap(Paint.Cap.ROUND);
                c.drawArc(s * 0.52f, s * 0.33f, s * 0.76f, s * 0.67f, -45f, 90f, false, p);
            }
        };
    }

    static Drawable makeSpeakerHighIcon(int color) {
        return new PathIconDrawable(color) {
            @Override
            void drawIcon(Canvas c, float s, Paint p) {
                p.setStyle(Paint.Style.FILL);
                Path body = new Path();
                body.moveTo(s * 0.14f, s * 0.38f);
                body.lineTo(s * 0.30f, s * 0.38f);
                body.lineTo(s * 0.50f, s * 0.22f);
                body.lineTo(s * 0.50f, s * 0.78f);
                body.lineTo(s * 0.30f, s * 0.62f);
                body.lineTo(s * 0.14f, s * 0.62f);
                body.close();
                c.drawPath(body, p);

                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(s * 0.08f);
                p.setStrokeCap(Paint.Cap.ROUND);
                c.drawArc(s * 0.46f, s * 0.34f, s * 0.70f, s * 0.66f, -45f, 90f, false, p);
                c.drawArc(s * 0.52f, s * 0.22f, s * 0.86f, s * 0.78f, -48f, 96f, false, p);
            }
        };
    }

    static Drawable makeOutputIcon(int color) {
        return new PathIconDrawable(color) {
            @Override
            void drawIcon(Canvas c, float s, Paint p) {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(s * 0.09f);
                p.setStrokeCap(Paint.Cap.ROUND);
                c.drawArc(s * 0.18f, s * 0.20f, s * 0.82f, s * 0.84f, 180f, 180f, false, p);
                p.setStyle(Paint.Style.FILL);
                float r = s * 0.08f;
                c.drawRoundRect(s * 0.14f, s * 0.48f, s * 0.32f, s * 0.78f, r, r, p);
                c.drawRoundRect(s * 0.68f, s * 0.48f, s * 0.86f, s * 0.78f, r, r, p);
            }
        };
    }

    static Drawable makeMusicNoteIcon(int color) {
        return new PathIconDrawable(color) {
            @Override
            void drawIcon(Canvas c, float s, Paint p) {
                p.setStyle(Paint.Style.FILL);
                c.drawCircle(s * 0.34f, s * 0.72f, s * 0.11f, p);
                c.drawCircle(s * 0.68f, s * 0.64f, s * 0.11f, p);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(s * 0.085f);
                p.setStrokeCap(Paint.Cap.ROUND);
                p.setStrokeJoin(Paint.Join.ROUND);
                Path stem = new Path();
                stem.moveTo(s * 0.43f, s * 0.71f);
                stem.lineTo(s * 0.43f, s * 0.27f);
                stem.lineTo(s * 0.77f, s * 0.20f);
                stem.lineTo(s * 0.77f, s * 0.63f);
                c.drawPath(stem, p);
            }
        };
    }

    private abstract static class PathIconDrawable extends Drawable {
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int mAlpha = 255;
        private int mColor;

        PathIconDrawable(int color) {
            mColor = color;
            mPaint.setColor(color);
        }

        abstract void drawIcon(Canvas c, float size, Paint paint);

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            if (b.isEmpty()) return;
            int size = Math.min(b.width(), b.height());
            if (size <= 0) return;
            canvas.save();
            canvas.translate(b.left + (b.width() - size) * 0.5f, b.top + (b.height() - size) * 0.5f);
            mPaint.setColor(mColor);
            mPaint.setAlpha(Math.round(Color.alpha(mColor) * (mAlpha / 255f)));
            drawIcon(canvas, size, mPaint);
            canvas.restore();
        }

        @Override
        public void setAlpha(int alpha) {
            mAlpha = alpha;
            invalidateSelf();
        }

        @Override
        public void setColorFilter(ColorFilter colorFilter) {
            mPaint.setColorFilter(colorFilter);
            invalidateSelf();
        }

        @Override
        public void setTint(int tintColor) {
            mColor = tintColor;
            invalidateSelf();
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}
