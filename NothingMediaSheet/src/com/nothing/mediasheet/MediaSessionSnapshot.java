package com.nothing.mediasheet;

import android.app.PendingIntent;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.media.session.MediaController;
import android.media.session.MediaSession;
import android.util.Log;
import android.view.View;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

final class MediaSessionSnapshot {
    static final class ActionSlot {
        final Drawable icon;
        final Runnable action;
        final CharSequence description;

        ActionSlot(Drawable icon, Runnable action, CharSequence description) {
            this.icon = icon;
            this.action = action;
            this.description = description;
        }
    }

    Context context;
    Object mediaViewModel;
    Object mediaCardViewModel;
    Object mediaExpandable;
    Object interactor;
    Object cardKey;
    Object originalOnClick;

    String packageName;
    String appName;
    String title;
    String subtitle;
    int uid;

    MediaSession.Token token;
    PendingIntent clickIntent;
    MediaController controller;

    Drawable artworkDrawable;
    Bitmap artworkBitmap;
    Drawable appIconDrawable;

    boolean isPlaying;
    boolean canShowSeekbar;
    boolean canBeScrubbed;
    long positionMs;
    long durationMs;

    ActionSlot custom0;
    ActionSlot prev;
    ActionSlot playPause;
    ActionSlot next;
    ActionSlot custom1;

    String outputDeviceName;
    Drawable outputDeviceIcon;
    Object outputChipButtonAction; // Function0<Unit>
    Object outputChipOnClick;      // Function1<Expandable, Unit>
    boolean isOnLockscreen;

    RectF sourceScreenRect;
    float sourceCornerPx;
    boolean morphFromCover;

    private static boolean sReflectionInit;
    private static Field sSessionField;
    private static Field sVmThisField;
    private static Field sDataModelField;
    private static Field sInteractorThisField;
    private static Field sVmContextField;
    private static Field sVmInteractorField;
    private static Field sMediaOutputManagerField;

    private static synchronized void ensureReflection(Object cardVm) {
        if (sReflectionInit || cardVm == null) return;
        try {
            Class<?> cardCls = cardVm.getClass();
            sSessionField = findFieldRecursive(cardCls, "$session");
            sVmThisField = findFieldRecursive(cardCls, "this$0");
            if (sSessionField != null) {
                Object session = sSessionField.get(cardVm);
                if (session != null) {
                    sDataModelField = findFieldRecursive(session.getClass(), "$dataModel");
                    sInteractorThisField = findFieldRecursive(session.getClass(), "this$0");
                }
            }
            if (sVmThisField != null) {
                Object vm = sVmThisField.get(cardVm);
                if (vm != null) {
                    sVmContextField = findFieldRecursive(vm.getClass(), "context");
                    sVmInteractorField = findFieldRecursive(vm.getClass(), "interactor");
                }
            }
            if (sInteractorThisField != null && sSessionField != null) {
                Object session = sSessionField.get(cardVm);
                Object interactor = session != null ? sInteractorThisField.get(session) : null;
                if (interactor != null) {
                    sMediaOutputManagerField = findFieldRecursive(interactor.getClass(), "mediaOutputDialogManager");
                }
            }
            sReflectionInit = true;
        } catch (Throwable t) {
            Log.w(XposedInit.TAG, "MediaCard reflection discovery partial failure", t);
        }
    }

    private static Field findFieldRecursive(Class<?> cls, String name) {
        while (cls != null && cls != Object.class) {
            try {
                Field f = cls.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
                cls = cls.getSuperclass();
            }
        }
        return null;
    }

    static MediaSessionSnapshot fromCardViewModel(Object cardVm, Object expandable, boolean isCompactCard) {
        if (cardVm == null) return null;
        ensureReflection(cardVm);

        MediaSessionSnapshot snap = new MediaSessionSnapshot();
        snap.mediaCardViewModel = cardVm;
        snap.mediaExpandable = expandable;

        try {
            if (sVmThisField != null) {
                snap.mediaViewModel = sVmThisField.get(cardVm);
            }
            if (snap.mediaViewModel != null) {
                if (sVmContextField != null) {
                    Object c = sVmContextField.get(snap.mediaViewModel);
                    if (c instanceof Context) snap.context = (Context) c;
                }
                if (sVmInteractorField != null) {
                    snap.interactor = sVmInteractorField.get(snap.mediaViewModel);
                }
                try {
                    Object onLs = snap.mediaViewModel.getClass().getMethod("isOnLockscreen").invoke(snap.mediaViewModel);
                    snap.isOnLockscreen = Boolean.TRUE.equals(onLs);
                } catch (Throwable ignored) {}
            }

            Object session = sSessionField != null ? sSessionField.get(cardVm) : null;
            Object dataModel = (session != null && sDataModelField != null) ? sDataModelField.get(session) : null;
            if (snap.interactor == null && session != null && sInteractorThisField != null) {
                snap.interactor = sInteractorThisField.get(session);
            }
            if (snap.context == null && snap.interactor != null) {
                Object c = snap.interactor.getClass().getMethod("getApplicationContext").invoke(snap.interactor);
                if (c instanceof Context) snap.context = (Context) c;
            }

            snap.cardKey = invokeNoArg(cardVm, "getKey");
            snap.title = asString(invokeNoArg(cardVm, "getTitle"));
            snap.subtitle = asString(invokeNoArg(cardVm, "getSubtitle"));
            snap.originalOnClick = invokeNoArg(cardVm, "getOnClick");

            if (session != null) {
                snap.packageName = asString(invokeNoArg(session, "getPackageName"));
                snap.appName = asString(invokeNoArg(session, "getAppName"));
                Object u = invokeNoArg(session, "getUid");
                if (u instanceof Integer) snap.uid = (Integer) u;
                Object pos = invokeNoArg(session, "getPositionMs");
                if (pos instanceof Long) snap.positionMs = (Long) pos;
                Object dur = invokeNoArg(session, "getDurationMs");
                if (dur instanceof Long) snap.durationMs = (Long) dur;
                snap.canShowSeekbar = Boolean.TRUE.equals(invokeNoArg(session, "getCanShowSeekbar"));
                snap.canBeScrubbed = Boolean.TRUE.equals(invokeNoArg(session, "getCanBeScrubbed"));
                Object state = invokeNoArg(session, "getState");
                if (state != null) {
                    snap.isPlaying = state.getClass().getName().endsWith("$Playing");
                }
            }

            Object bgIcon = invokeNoArg(cardVm, "getBackground");
            snap.artworkDrawable = GlassArtworkHelper.resolveSystemUiIcon(snap.context, bgIcon);
            if (snap.artworkDrawable != null && !Boolean.TRUE.equals(invokeNoArg(cardVm, "isAppIconFallback"))) {
                snap.artworkBitmap = GlassArtworkHelper.drawableToBitmap(snap.artworkDrawable, 600);
            }

            Object cardIcon = invokeNoArg(cardVm, "getIcon");
            snap.appIconDrawable = GlassArtworkHelper.resolveSystemUiIcon(snap.context, cardIcon);

            if (dataModel != null) {
                Object tok = invokeNoArg(dataModel, "getToken");
                if (tok instanceof MediaSession.Token) {
                    snap.token = (MediaSession.Token) tok;
                }
                Object ci = invokeNoArg(dataModel, "getClickIntent");
                if (ci instanceof PendingIntent) {
                    snap.clickIntent = (PendingIntent) ci;
                }
                Object appIconObj = invokeNoArg(dataModel, "getAppIcon");
                Drawable resolvedAppIcon = GlassArtworkHelper.resolveSystemUiIcon(snap.context, appIconObj);
                if (resolvedAppIcon != null) {
                    snap.appIconDrawable = resolvedAppIcon;
                }
                Object mediaButton = invokeNoArg(dataModel, "getPlaybackStateActions");
                if (mediaButton != null) {
                    snap.custom0 = extractMediaAction(invokeNoArg(mediaButton, "getCustom0"));
                    snap.prev = extractMediaAction(invokeNoArg(mediaButton, "getPrevOrCustom"));
                    snap.playPause = extractMediaAction(invokeNoArg(mediaButton, "getPlayOrPause"));
                    snap.next = extractMediaAction(invokeNoArg(mediaButton, "getNextOrCustom"));
                    snap.custom1 = extractMediaAction(invokeNoArg(mediaButton, "getCustom1"));
                }
                Object outDev = invokeNoArg(dataModel, "getOutputDevice");
                if (outDev != null) {
                    Object dName = invokeNoArg(outDev, "getName");
                    if (dName != null) snap.outputDeviceName = dName.toString();
                    Object dIcon = invokeNoArg(outDev, "getIcon");
                    if (dIcon instanceof Drawable) {
                        snap.outputDeviceIcon = ((Drawable) dIcon).mutate();
                    }
                }
            }

            if (snap.appIconDrawable == null && snap.packageName != null && snap.context != null) {
                try {
                    snap.appIconDrawable = snap.context.getPackageManager().getApplicationIcon(snap.packageName);
                } catch (Throwable ignored) {}
            }

            Object chipBtn = invokeNoArg(cardVm, "getOutputSwitcherChipButton");
            if (chipBtn != null) {
                snap.outputChipButtonAction = invokeNoArg(chipBtn, "getOnClick");
                if (snap.outputDeviceIcon == null) {
                    snap.outputDeviceIcon = GlassArtworkHelper.resolveSystemUiIcon(
                            snap.context, invokeNoArg(chipBtn, "getIcon"));
                }
            }
            Object chip = invokeNoArg(cardVm, "getOutputSwitcherChip");
            if (chip != null) {
                snap.outputChipOnClick = invokeNoArg(chip, "getOnClick");
                if (snap.outputDeviceName == null) {
                    Object txt = invokeNoArg(chip, "getText");
                    if (txt != null) snap.outputDeviceName = txt.toString();
                }
                if (snap.outputDeviceIcon == null) {
                    snap.outputDeviceIcon = GlassArtworkHelper.resolveSystemUiIcon(
                            snap.context, invokeNoArg(chip, "getIcon"));
                }
            }

            if (snap.token != null && snap.context != null) {
                try {
                    snap.controller = new MediaController(snap.context, snap.token);
                } catch (Throwable t) {
                    Log.w(XposedInit.TAG, "Failed to bind MediaController", t);
                }
            }

            extractExpandableBounds(expandable, snap, isCompactCard);
            return snap;
        } catch (Throwable t) {
            Log.e(XposedInit.TAG, "Failed to extract MediaSessionSnapshot", t);
            return null;
        }
    }

    private static void extractExpandableBounds(Object expandable, MediaSessionSnapshot snap, boolean isCompactCard) {
        if (expandable == null || snap.context == null) return;
        float defaultCorner = GlassArtworkHelper.dp(snap.context, 20f);
        try {
            Object controller = findExpandableController(expandable, 0);
            if (controller != null) {
                Object composeRect = invokeNoArg(controller, "getBoundsInComposeViewRoot");
                Object viewRootObj = invokeNoArg(controller, "getComposeViewRoot");
                if (composeRect != null && viewRootObj instanceof View) {
                    View viewRoot = (View) viewRootObj;
                    float l = ((Number) composeRect.getClass().getMethod("getLeft").invoke(composeRect)).floatValue();
                    float t = ((Number) composeRect.getClass().getMethod("getTop").invoke(composeRect)).floatValue();
                    float r = ((Number) composeRect.getClass().getMethod("getRight").invoke(composeRect)).floatValue();
                    float b = ((Number) composeRect.getClass().getMethod("getBottom").invoke(composeRect)).floatValue();
                    int[] loc = new int[2];
                    viewRoot.getLocationOnScreen(loc);
                    float w = r - l;
                    float h = b - t;
                    if (w > 40f && h > 30f) {
                        RectF cardRect = new RectF(loc[0] + l, loc[1] + t, loc[0] + r, loc[1] + b);
                        boolean isRtl = viewRoot.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
                        applySourceBounds(snap, cardRect, defaultCorner, isCompactCard, isRtl);
                        return;
                    }
                }
            }
        } catch (Throwable t) {
            Log.w(XposedInit.TAG, "ExpandableControllerImpl bounds lookup failed", t);
        }

        // Fallback via dialogTransitionController().createTransitionController().createAnimatorState()
        try {
            Class<?> cujCls = expandable.getClass().getClassLoader()
                    .loadClass("com.android.systemui.animation.DialogCuj");
            Method getDlgCtrl = expandable.getClass().getMethod("dialogTransitionController", cujCls);
            Object dlgCtrl = getDlgCtrl.invoke(expandable, new Object[] { null });
            if (dlgCtrl != null) {
                Object transCtrl = invokeNoArg(dlgCtrl, "createTransitionController");
                if (transCtrl != null) {
                    Object state = invokeNoArg(transCtrl, "createAnimatorState");
                    if (state != null) {
                        int l = (Integer) state.getClass().getMethod("getLeft").invoke(state);
                        int t = (Integer) state.getClass().getMethod("getTop").invoke(state);
                        int r = (Integer) state.getClass().getMethod("getRight").invoke(state);
                        int b = (Integer) state.getClass().getMethod("getBottom").invoke(state);
                        float cr = (Float) state.getClass().getMethod("getTopCornerRadius").invoke(state);
                        if (r - l > 40 && b - t > 30) {
                            RectF cardRect = new RectF(l, t, r, b);
                            boolean isRtl = snap.context.getResources().getConfiguration().getLayoutDirection()
                                    == View.LAYOUT_DIRECTION_RTL;
                            applySourceBounds(snap, cardRect, cr > 0f ? cr : defaultCorner, isCompactCard, isRtl);
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
    }

    private static void applySourceBounds(MediaSessionSnapshot snap, RectF cardRect, float defaultCorner,
            boolean isCompactCard, boolean isRtl) {
        Context ctx = snap.context;
        if (isCompactCard && ctx != null) {
            // Match CompactCardForeground + CompactAlbumCover metrics in Media.kt (Dual Shade vs Standard)
            boolean dualShade = cardRect.height() <= GlassArtworkHelper.dp(ctx, 103f);
            float albumPx = GlassArtworkHelper.dp(ctx, dualShade ? 78f : 80f);
            float cornerPx = GlassArtworkHelper.dp(ctx, dualShade ? 12f : 8f);
            float padPx = Math.max(GlassArtworkHelper.dp(ctx, 4f), (cardRect.height() - albumPx) * 0.5f);
            albumPx = Math.max(GlassArtworkHelper.dp(ctx, 24f),
                    Math.min(albumPx, Math.min(cardRect.width(), cardRect.height()) - 2f * padPx));
            float coverTop = cardRect.centerY() - albumPx * 0.5f;
            float coverLeft = isRtl ? (cardRect.right - padPx - albumPx) : (cardRect.left + padPx);
            snap.sourceScreenRect = new RectF(coverLeft, coverTop, coverLeft + albumPx, coverTop + albumPx);
            snap.sourceCornerPx = Math.min(cornerPx, albumPx * 0.5f);
            snap.morphFromCover = true;
        } else {
            snap.sourceScreenRect = cardRect;
            snap.sourceCornerPx = Math.min(defaultCorner, Math.min(cardRect.width(), cardRect.height()) * 0.5f);
            snap.morphFromCover = false;
        }
        Log.d(XposedInit.TAG, "Morph source=" + snap.sourceScreenRect
                + " corner=" + snap.sourceCornerPx + " fromCover=" + snap.morphFromCover);
    }

    private static Object findExpandableController(Object obj, int depth) {
        if (obj == null || depth > 3) return null;
        String name = obj.getClass().getName();
        if (name.endsWith(".ExpandableControllerImpl")) {
            return obj;
        }
        Class<?> cls = obj.getClass();
        while (cls != null && cls != Object.class) {
            for (Field f : cls.getDeclaredFields()) {
                try {
                    f.setAccessible(true);
                    Object val = f.get(obj);
                    if (val == null || val == obj) continue;
                    String fn = val.getClass().getName();
                    if (fn.contains("ExpandableController") || fn.contains("Expandable")) {
                        Object found = findExpandableController(val, depth + 1);
                        if (found != null) return found;
                    }
                } catch (Throwable ignored) {}
            }
            cls = cls.getSuperclass();
        }
        return null;
    }

    boolean openTargetApp() {
        if (interactor != null && clickIntent != null) {
            try {
                Method m = interactor.getClass().getMethod("startClickIntent",
                        interactor.getClass().getClassLoader().loadClass("com.android.systemui.animation.Expandable"),
                        PendingIntent.class, boolean.class);
                m.invoke(interactor, null, clickIntent, true);
                return true;
            } catch (Throwable ignored) {}
        }
        if (originalOnClick != null) {
            try {
                MediaSheetHooks.runBypassingIntercept(() -> {
                    try {
                        Method invoke = originalOnClick.getClass().getMethod("invoke", Object.class);
                        invoke.invoke(originalOnClick, mediaExpandable);
                    } catch (Throwable ignored) {}
                });
                return true;
            } catch (Throwable ignored) {}
        }
        if (clickIntent != null && context != null) {
            try {
                clickIntent.send();
                return true;
            } catch (Throwable ignored) {}
        }
        return false;
    }

    boolean openMediaOutput() {
        if (outputChipButtonAction != null) {
            try {
                Method invoke = outputChipButtonAction.getClass().getMethod("invoke");
                invoke.invoke(outputChipButtonAction);
                return true;
            } catch (Throwable t) {
                Log.w(XposedInit.TAG, "outputChipButtonAction invoke failed", t);
            }
        }
        if (outputChipOnClick != null) {
            try {
                Method invoke = outputChipOnClick.getClass().getMethod("invoke", Object.class);
                invoke.invoke(outputChipOnClick, mediaExpandable);
                return true;
            } catch (Throwable t) {
                Log.w(XposedInit.TAG, "outputChipOnClick invoke failed", t);
            }
        }
        if (interactor != null && sMediaOutputManagerField != null) {
            try {
                Object mgr = sMediaOutputManagerField.get(interactor);
                if (mgr != null && packageName != null) {
                    Method createAndShow = mgr.getClass().getMethod("createAndShow",
                            String.class, boolean.class, View.class,
                            android.os.UserHandle.class, MediaSession.Token.class, boolean.class);
                    createAndShow.invoke(mgr, packageName, true, null,
                            android.os.Process.myUserHandle(), token, true);
                    return true;
                }
            } catch (Throwable t) {
                Log.w(XposedInit.TAG, "MediaOutputDialogManager fallback failed", t);
            }
        }
        return false;
    }

    void seekTo(long posMs) {
        if (controller != null) {
            try {
                controller.getTransportControls().seekTo(posMs);
                return;
            } catch (Throwable ignored) {}
        }
        if (interactor != null && cardKey != null) {
            try {
                Method seek = interactor.getClass().getMethod("seek", cardKey.getClass(), long.class);
                seek.invoke(interactor, cardKey, posMs);
            } catch (Throwable ignored) {}
        }
    }

    private static ActionSlot extractMediaAction(Object mediaAction) {
        if (mediaAction == null) return null;
        try {
            Object iconObj = invokeNoArg(mediaAction, "getIcon");
            Object runnableObj = invokeNoArg(mediaAction, "getAction");
            Object descObj = invokeNoArg(mediaAction, "getContentDescription");
            Drawable icon = iconObj instanceof Drawable ? ((Drawable) iconObj).mutate() : null;
            Runnable action = runnableObj instanceof Runnable ? (Runnable) runnableObj : null;
            CharSequence desc = descObj instanceof CharSequence ? (CharSequence) descObj : null;
            if (icon == null && action == null) return null;
            return new ActionSlot(icon, action, desc);
        } catch (Throwable ignored) {
            return null;
        }
    }

    static Object invokeNoArg(Object target, String name) {
        if (target == null) return null;
        try {
            Method m = target.getClass().getMethod(name);
            m.setAccessible(true);
            return m.invoke(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String asString(Object o) {
        return o == null ? "" : o.toString();
    }
}
