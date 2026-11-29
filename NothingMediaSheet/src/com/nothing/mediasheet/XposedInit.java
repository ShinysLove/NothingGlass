package com.nothing.mediasheet;

import android.app.Application;
import android.util.Log;

import java.util.Set;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public final class XposedInit implements IXposedHookLoadPackage {
    static final String TAG = "NothingMediaSheet";
    private static volatile boolean sInitialized;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (lpparam == null || !"com.android.systemui".equals(lpparam.packageName)) {
            return;
        }
        Log.i(TAG, "Loaded into com.android.systemui");
        initSystemUI(lpparam.classLoader);

        if (!sInitialized) {
            try {
                final Set<XC_MethodHook.Unhook>[] unhooks = new Set[1];
                unhooks[0] = XposedBridge.hookAllMethods(Application.class, "onCreate", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (!(param.thisObject instanceof Application)) return;
                        Application app = (Application) param.thisObject;
                        if (!"com.android.systemui".equals(app.getPackageName())) return;
                        initSystemUI(app.getClassLoader());
                        if (sInitialized && unhooks[0] != null) {
                            for (XC_MethodHook.Unhook u : unhooks[0]) {
                                try {
                                    u.unhook();
                                } catch (Throwable ignored) {}
                            }
                        }
                    }
                });
            } catch (Throwable t) {
                Log.w(TAG, "Fallback Application.onCreate hook skipped", t);
            }
        }
    }

    private static synchronized void initSystemUI(ClassLoader cl) {
        if (cl == null || sInitialized) return;
        try {
            cl.loadClass("com.android.systemui.media.remedia.ui.compose.MediaKt");
        } catch (Throwable ignored) {
            return;
        }
        sInitialized = true;
        MediaSheetHooks.install(cl);
    }
}
