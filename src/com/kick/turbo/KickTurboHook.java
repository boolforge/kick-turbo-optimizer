package com.kick.turbo;

import android.os.Build;
import android.util.Log;
import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

import java.io.File;
import java.io.FileInputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.Iterator;
import java.util.List;

/**
 * Kick Turbo Optimizer v1.1.0 — LSPosed / Vector / EdXposed module for KICK (com.kick.mobile).
 *
 * Scopes:
 *  1. "com.kick.mobile" (Required):
 *     - Enables ART largeHeap (clearGrowthLimit) to eliminate 500ms-1040ms GC pauses.
 *     - Neutralizes Datadog RUM/Logs/Trace/NDK (~10% CPU, 4 permanent threads, OkHttp interceptor).
 *     - Neutralizes Insider marketing SDK, Mux Data, and Datazoom video analytics.
 *     - Tunes ExoPlayer VideoPlayerLoadControl buffers & caps buffer RAM (<= 20 MB).
 *     - Hardens OkHttp timeouts (>= 30s) & retries so images/feeds/streams load cleanly on slow CPUs.
 *     - Fixes Fresco GIF ExifInterface IOException spam & WrappingUtils EmptyDrawable spam.
 *     - Optimizes RNCWebView settings & silences high-frequency logcat IPC spam.
 *     - Spoofs Google Play Store installer ("com.android.vending") & suppresses Play Core forced
 *       update/incompatibility walls on older Android versions (Android 8 - 14+).
 *
 *  2. "android" (Optional, for Android 8 - 14+ install compatibility):
 *     - Clamps minSdkVersion to the device's Build.VERSION.SDK_INT exclusively while parsing
 *       com.kick.mobile / com.kick.streaming APKs, allowing installation on older Android versions
 *       without modifying or re-signing Kick's official Play Store APK.
 */
public final class KickTurboHook implements IXposedHookLoadPackage {
    private static final String TAG = "KickTurbo";
    private static final String KICK_PKG = "com.kick.mobile";
    private static final String KICK_STREAM_PKG = "com.kick.streaming";
    private static final String PLAY_STORE_PKG = "com.android.vending";

    private static final ThreadLocal<Boolean> PARSING_KICK = new ThreadLocal<Boolean>();

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if ("android".equals(lpparam.packageName)) {
            hookSystemMinSdkBypass(lpparam.classLoader);
            return;
        }
        if (!KICK_PKG.equals(lpparam.packageName)) {
            return;
        }
        Log.i(TAG, "Activating Kick Turbo Optimizer v1.1.0 (SDK " + Build.VERSION.SDK_INT
                + ") for " + lpparam.processName);
        ClassLoader cl = lpparam.classLoader;

        enableLargeHeap();
        hookMainApplication(cl);
        hookLegacyAndroidCompat(cl);
        hookPlayStoreInstallerSpoof(cl);
        hookPlayCoreUpdateBypass(cl);
        hookDatadog(cl);
        hookInsider(cl);
        hookPlayerTelemetry(cl);
        hookVideoBufferStability(cl);
        hookOkHttpReliability(cl);
        hookFrescoFixes(cl);
        hookWebViewOptimization(cl);
        hookLogSpamFilter();
    }

    // -------------------------------------------------------------------------
    // 1. System Framework Scope ("android"): minSdkVersion bypass for Kick APKs
    // -------------------------------------------------------------------------

    private void hookSystemMinSdkBypass(ClassLoader cl) {
        Log.i(TAG, "Installing system minSdk bypass for " + KICK_PKG + " (device SDK " + Build.VERSION.SDK_INT + ")");

        // Track when PackageManager is parsing Kick's manifest (Android 11 - 16)
        String[] parserUtilsClasses = {
            "com.android.server.pm.pkg.parsing.ParsingPackageUtils", // Android 13 - 16
            "android.content.pm.parsing.ParsingPackageUtils"         // Android 11 - 12
        };
        for (String clsName : parserUtilsClasses) {
            try {
                Class<?> cls = XposedHelpers.findClassIfExists(clsName, cl);
                if (cls == null) continue;
                XposedBridge.hookAllMethods(cls, "parseUsesSdk", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (isParsingKickPackage(param.args)) {
                            PARSING_KICK.set(Boolean.TRUE);
                        }
                    }

                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        PARSING_KICK.remove();
                    }
                });
            } catch (Throwable t) {
                Log.w(TAG, "parseUsesSdk hook skipped for " + clsName + ": " + t.getMessage());
            }
        }

        // Legacy Android 8 - 10 PackageParser
        try {
            Class<?> ppCls = XposedHelpers.findClassIfExists("android.content.pm.PackageParser", cl);
            if (ppCls != null) {
                XposedBridge.hookAllMethods(ppCls, "parseBaseApkCommon", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (isParsingKickPackage(param.args)) {
                            PARSING_KICK.set(Boolean.TRUE);
                        }
                    }

                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        PARSING_KICK.remove();
                    }
                });
            }
        } catch (Throwable ignored) {}

        // Clamp minSdkVersion to platformSdkVersion strictly while parsing Kick
        String[] minSdkComputeClasses = {
            "android.content.pm.parsing.FrameworkParsingPackageUtils", // Android 12 - 16
            "android.content.pm.parsing.ParsingPackageUtils",          // Android 11 - 12
            "android.content.pm.PackageParser"                         // Android 8 - 14
        };
        XC_MethodHook clampMinSdk = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (!Boolean.TRUE.equals(PARSING_KICK.get())) return;
                if (param.args == null || param.args.length < 3) return;
                if (param.args[0] instanceof Integer && param.args[2] instanceof Integer) {
                    int minVers = (Integer) param.args[0];
                    int platformSdk = (Integer) param.args[2];
                    if (minVers > platformSdk) {
                        Log.i(TAG, "Clamping Kick minSdkVersion " + minVers + " -> " + platformSdk);
                        param.args[0] = platformSdk;
                        param.args[1] = null; // clear codename requirement if any
                    }
                }
            }
        };
        for (String clsName : minSdkComputeClasses) {
            try {
                Class<?> cls = XposedHelpers.findClassIfExists(clsName, cl);
                if (cls != null) {
                    XposedBridge.hookAllMethods(cls, "computeMinSdkVersion", clampMinSdk);
                }
            } catch (Throwable t) {
                Log.w(TAG, "computeMinSdkVersion hook skipped for " + clsName + ": " + t.getMessage());
            }
        }
    }

    private static boolean isParsingKickPackage(Object[] args) {
        if (args == null) return false;
        for (Object arg : args) {
            if (arg == null) continue;
            try {
                Object pkgName = XposedHelpers.callMethod(arg, "getPackageName");
                if (KICK_PKG.equals(pkgName) || KICK_STREAM_PKG.equals(pkgName)) {
                    return true;
                }
            } catch (Throwable ignored) {}
            try {
                Object pkgName = XposedHelpers.getObjectField(arg, "packageName");
                if (KICK_PKG.equals(pkgName) || KICK_STREAM_PKG.equals(pkgName)) {
                    return true;
                }
            } catch (Throwable ignored) {}
        }
        return false;
    }

    // -------------------------------------------------------------------------
    // 2. Older Android Runtime Compatibility + Play Store Spoofing (com.kick.mobile)
    // -------------------------------------------------------------------------

    /**
     * Guards newer Android 14/15/16/17 APIs when running modern Kick builds (targetSdk=37)
     * on older Android versions (Android 8 - 14).
     */
    private void hookLegacyAndroidCompat(ClassLoader cl) {
        // On Android < 14 (API 34), Activity.registerScreenCaptureCallback does not exist,
        // and some SDKs check DETECT_SCREEN_RECORDING permission.
        if (Build.VERSION.SDK_INT < 34) {
            try {
                Class<?> actCls = XposedHelpers.findClassIfExists("android.app.Activity", cl);
                if (actCls != null) {
                    XposedBridge.hookAllMethods(actCls, "registerScreenCaptureCallback", new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            param.setResult(null);
                        }
                    });
                }
            } catch (Throwable ignored) {}
        }
    }

    /**
     * Ensures Kick always sees Google Play Store ("com.android.vending") as its installer,
     * even when sideloaded on older/unsupported Android versions.
     */
    private void hookPlayStoreInstallerSpoof(ClassLoader cl) {
        try {
            Class<?> apmCls = XposedHelpers.findClassIfExists("android.app.ApplicationPackageManager", cl);
            if (apmCls == null) return;

            XposedBridge.hookAllMethods(apmCls, "getInstallerPackageName", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (param.args != null && param.args.length > 0 && KICK_PKG.equals(param.args[0])) {
                        param.setResult(PLAY_STORE_PKG);
                    }
                }
            });

            if (Build.VERSION.SDK_INT >= 30) {
                final Class<?> infoCls = XposedHelpers.findClassIfExists("android.content.pm.InstallSourceInfo", cl);
                XposedBridge.hookAllMethods(apmCls, "getInstallSourceInfo", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.args == null || param.args.length == 0 || !KICK_PKG.equals(param.args[0])) {
                            return;
                        }
                        Object res = param.getResult();
                        if (res == null || infoCls == null) return;
                        try {
                            Object cur = XposedHelpers.callMethod(res, "getInstallingPackageName");
                            if (PLAY_STORE_PKG.equals(cur)) return;
                            Object spoofed = buildSpoofedInstallSourceInfo(infoCls);
                            if (spoofed != null) {
                                param.setResult(spoofed);
                            }
                        } catch (Throwable ignored) {}
                    }
                });
            }
            Log.i(TAG, "Play Store installer spoofing active");
        } catch (Throwable t) {
            Log.w(TAG, "Installer spoof hook skipped: " + t.getMessage());
        }
    }

    private static Object buildSpoofedInstallSourceInfo(Class<?> infoCls) {
        try {
            for (Constructor<?> ctor : infoCls.getDeclaredConstructors()) {
                Class<?>[] pt = ctor.getParameterTypes();
                ctor.setAccessible(true);
                // Match Android 11-12 (4 args), Android 13 (5 args), Android 14+ (6-7 args)
                Object[] initArgs = new Object[pt.length];
                int strIdx = 0;
                for (int i = 0; i < pt.length; i++) {
                    if (pt[i] == String.class) {
                        // initiatingPackageName, originatingPackageName, installingPackageName, updateOwner
                        initArgs[i] = (strIdx == 1) ? null : PLAY_STORE_PKG;
                        strIdx++;
                    } else if (pt[i] == int.class) {
                        initArgs[i] = 2; // PACKAGE_SOURCE_STORE
                    } else {
                        initArgs[i] = null;
                    }
                }
                try {
                    return ctor.newInstance(initArgs);
                } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {}
        return null;
    }

    /**
     * Prevents Google Play Core in-app update checks from trapping older Android devices
     * on an incompatible Play Store listing.
     */
    private void hookPlayCoreUpdateBypass(ClassLoader cl) {
        try {
            Class<?> infoCls = XposedHelpers.findClassIfExists(
                "com.google.android.play.core.appupdate.AppUpdateInfo", cl);
            if (infoCls != null) {
                XposedBridge.hookAllMethods(infoCls, "updateAvailability", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        param.setResult(1); // UpdateAvailability.UPDATE_NOT_AVAILABLE
                    }
                });
                Log.i(TAG, "Play Core update wall suppressed");
            }
        } catch (Throwable t) {
            Log.w(TAG, "PlayCore hook skipped: " + t.getMessage());
        }
    }

    // -------------------------------------------------------------------------
    // 3. Performance, Memory, Video & Network Optimizations (com.kick.mobile)
    // -------------------------------------------------------------------------

    private void enableLargeHeap() {
        try {
            Class<?> vmCls = Class.forName("dalvik.system.VMRuntime");
            Object rt = vmCls.getMethod("getRuntime").invoke(null);
            vmCls.getMethod("clearGrowthLimit").invoke(rt);
            Log.i(TAG, "ART largeHeap growth limit cleared");
        } catch (Throwable t) {
            Log.w(TAG, "clearGrowthLimit skipped: " + t.getMessage());
        }
    }

    private void hookMainApplication(ClassLoader cl) {
        try {
            Class<?> appCls = XposedHelpers.findClassIfExists("com.kick.mobile.MainApplication", cl);
            if (appCls != null) {
                XposedBridge.hookAllMethods(appCls, "onCreate", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        enableLargeHeap();
                    }
                });
            }
        } catch (Throwable t) {
            Log.w(TAG, "MainApplication hook error: " + t);
        }
    }

    private static void resolvePromiseIfPresent(Object[] args, Object value) {
        if (args == null || args.length == 0) return;
        Object last = args[args.length - 1];
        if (last == null) return;
        if (last.getClass().getName().contains("Promise")) {
            try {
                XposedHelpers.callMethod(last, "resolve", value);
            } catch (Throwable ignored) {}
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private void hookDatadog(ClassLoader cl) {
        String[] ddRnClasses = {
            "com.datadog.reactnative.DdSdk",
            "com.datadog.reactnative.DdRum",
            "com.datadog.reactnative.DdLogs",
            "com.datadog.reactnative.DdTrace"
        };
        for (String clsName : ddRnClasses) {
            try {
                Class<?> cls = XposedHelpers.findClassIfExists(clsName, cl);
                if (cls == null) continue;
                for (Method m : cls.getDeclaredMethods()) {
                    String name = m.getName();
                    if (name.equals("getName") || name.equals("getReactApplicationContext")
                            || name.equals("addListener") || name.equals("removeListeners")
                            || name.startsWith("access$") || name.contains("$lambda")) {
                        continue;
                    }
                    final Object resolveVal = (name.equals("startSpan") || name.equals("getCurrentSessionId")) ? "" : null;
                    XposedBridge.hookAllMethods(cls, name, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            resolvePromiseIfPresent(param.args, resolveVal);
                            param.setResult(null);
                        }
                    });
                }
            } catch (Throwable t) {
                Log.w(TAG, "Datadog RN hook error for " + clsName + ": " + t);
            }
        }

        hookNoOp(cl, "com.datadog.android.rum.Rum", new String[]{"enable", "enable$default"});
        hookNoOp(cl, "com.datadog.android.ndk.NdkCrashReports", new String[]{"enable", "enable$default"});

        try {
            Class<?> ddCls = XposedHelpers.findClassIfExists("com.datadog.android.Datadog", cl);
            Class<?> consentCls = XposedHelpers.findClassIfExists("com.datadog.android.privacy.TrackingConsent", cl);
            if (ddCls != null && consentCls != null) {
                final Object notGranted = Enum.valueOf((Class<Enum>) consentCls, "NOT_GRANTED");
                XposedBridge.hookAllMethods(ddCls, "initialize", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (param.args != null) {
                            for (int i = 0; i < param.args.length; i++) {
                                if (consentCls.isInstance(param.args[i])) {
                                    param.args[i] = notGranted;
                                }
                            }
                        }
                    }
                });
            }
        } catch (Throwable t) {
            Log.w(TAG, "Datadog consent hook skipped: " + t.getMessage());
        }
        Log.i(TAG, "Datadog RUM/Logs/Trace/NDK neutralized");
    }

    private void hookInsider(ClassLoader cl) {
        hookNoOp(cl, "com.useinsider.insider.Insider", new String[]{
            "init", "initMethod", "initialize", "completeDeferredInit",
            "flushData", "buildEvent", "enableLocationCollection",
            "enableIpCollection", "enableCarrierCollection"
        });
        Log.i(TAG, "Insider SDK neutralized");
    }

    private void hookPlayerTelemetry(ClassLoader cl) {
        hookNoOp(cl, "com.kick.mobile.playerv3.mux.MuxDataMonitor", new String[]{
            "setOptions", "sync", "attachPlayerView", "orientationChanged",
            "playbackModeChanged", "videoChanged"
        });
        hookNoOp(cl, "com.kick.mobile.playerv3.datazoom.DatazoomMonitor", new String[]{
            "initializeSdkIfNeeded"
        });
        hookNoOp(cl, "io.datazoom.sdk.Datazoom", new String[]{
            "init", "generateEvent", "sendMessage"
        });
        Log.i(TAG, "Mux & Datazoom player telemetry neutralized");
    }

    private void hookVideoBufferStability(ClassLoader cl) {
        try {
            Class<?> lcCls = XposedHelpers.findClassIfExists("com.kick.mobile.playerv3.player.VideoPlayerLoadControl", cl);
            if (lcCls != null) {
                XposedBridge.hookAllMethods(lcCls, "setTargetBufferMs", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (param.args != null && param.args.length == 1 && param.args[0] instanceof Long) {
                            long v = (Long) param.args[0];
                            if (v < 20000L) param.args[0] = 20000L;
                            else if (v > 45000L) param.args[0] = 45000L;
                        }
                    }
                });
                XposedBridge.hookAllMethods(lcCls, "setBufferForPlaybackMs", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (param.args != null && param.args.length == 1 && param.args[0] instanceof Long) {
                            long v = (Long) param.args[0];
                            if (v < 1500L) param.args[0] = 1500L;
                        }
                    }
                });
                XposedBridge.hookAllMethods(lcCls, "setBufferForPlaybackAfterRebufferMs", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (param.args != null && param.args.length == 1 && param.args[0] instanceof Long) {
                            long v = (Long) param.args[0];
                            if (v < 3000L) param.args[0] = 3000L;
                        }
                    }
                });
                XposedBridge.hookAllMethods(lcCls, "applyBufferOptions", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            Object self = param.thisObject;
                            long target = (Long) XposedHelpers.callMethod(self, "getTargetBufferMs");
                            if (target < 20000L) XposedHelpers.callMethod(self, "setTargetBufferMs", 20000L);
                            long play = (Long) XposedHelpers.callMethod(self, "getBufferForPlaybackMs");
                            if (play < 1500L) XposedHelpers.callMethod(self, "setBufferForPlaybackMs", 1500L);
                            long rebuf = (Long) XposedHelpers.callMethod(self, "getBufferForPlaybackAfterRebufferMs");
                            if (rebuf < 3000L) XposedHelpers.callMethod(self, "setBufferForPlaybackAfterRebufferMs", 3000L);
                        } catch (Throwable ignored) {}
                    }
                });
                Log.i(TAG, "ExoPlayer VideoPlayerLoadControl buffer tuned");
            }
            Class<?> bufOptCls = XposedHelpers.findClassIfExists("com.kick.mobile.playerv3.records.BufferOptions", cl);
            if (bufOptCls != null) {
                final long MAX_BYTES = 20L * 1024L * 1024L;
                XposedBridge.hookAllMethods(bufOptCls, "setMaxBufferBytes", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (param.args != null && param.args.length == 1 && param.args[0] instanceof Long) {
                            long v = (Long) param.args[0];
                            if (v <= 0L || v > MAX_BYTES) param.args[0] = MAX_BYTES;
                        }
                    }
                });
            }
        } catch (Throwable t) {
            Log.w(TAG, "VideoPlayerLoadControl hook error: " + t);
        }
    }

    private void hookOkHttpReliability(ClassLoader cl) {
        try {
            Class<?> builderCls = XposedHelpers.findClassIfExists("okhttp3.OkHttpClient$Builder", cl);
            if (builderCls == null) return;
            XposedBridge.hookAllMethods(builderCls, "build", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    Object b = param.thisObject;
                    if (b == null) return;
                    try {
                        int ct = XposedHelpers.getIntField(b, "connectTimeout");
                        if (ct > 0 && ct < 30000) XposedHelpers.setIntField(b, "connectTimeout", 30000);
                    } catch (Throwable ignored) {}
                    try {
                        int rt = XposedHelpers.getIntField(b, "readTimeout");
                        if (rt > 0 && rt < 30000) XposedHelpers.setIntField(b, "readTimeout", 30000);
                    } catch (Throwable ignored) {}
                    try {
                        int wt = XposedHelpers.getIntField(b, "writeTimeout");
                        if (wt > 0 && wt < 30000) XposedHelpers.setIntField(b, "writeTimeout", 30000);
                    } catch (Throwable ignored) {}
                    try {
                        XposedHelpers.setBooleanField(b, "retryOnConnectionFailure", true);
                    } catch (Throwable ignored) {}
                    stripDatadogInterceptors(b, "interceptors");
                    stripDatadogInterceptors(b, "networkInterceptors");
                }
            });
            Log.i(TAG, "OkHttp timeout/retry hardening active");
        } catch (Throwable t) {
            Log.w(TAG, "OkHttp hook error: " + t);
        }
    }

    private static void stripDatadogInterceptors(Object builder, String fieldName) {
        try {
            Object obj = XposedHelpers.getObjectField(builder, fieldName);
            if (obj instanceof List) {
                Iterator<?> it = ((List<?>) obj).iterator();
                while (it.hasNext()) {
                    Object item = it.next();
                    if (item != null && item.getClass().getName().startsWith("com.datadog.")) {
                        it.remove();
                    }
                }
            }
        } catch (Throwable ignored) {}
    }

    private void hookFrescoFixes(ClassLoader cl) {
        try {
            Class<?> exifProd = XposedHelpers.findClassIfExists(
                "com.facebook.imagepipeline.producers.LocalExifThumbnailProducer", cl);
            if (exifProd != null) {
                XposedBridge.hookAllMethods(exifProd, "getExifInterface", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (param.args == null || param.args.length == 0 || param.args[0] == null) return;
                        try {
                            String path = (String) XposedHelpers.callMethod(param.args[0], "getPath");
                            if (path == null) return;
                            File f = new File(path);
                            if (!f.isFile() || f.length() < 2) return;
                            FileInputStream fis = new FileInputStream(f);
                            try {
                                int b0 = fis.read();
                                int b1 = fis.read();
                                if (b0 != 0xFF || b1 != 0xD8) {
                                    param.setResult(null);
                                }
                            } finally {
                                fis.close();
                            }
                        } catch (Throwable ignored) {}
                    }
                });
            }
        } catch (Throwable t) {
            Log.w(TAG, "LocalExifThumbnailProducer hook error: " + t);
        }

        try {
            Class<?> wrapCls = XposedHelpers.findClassIfExists(
                "com.facebook.drawee.generic.WrappingUtils", cl);
            if (wrapCls != null) {
                XposedBridge.hookAllMethods(wrapCls, "applyLeafRounding", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (param.args != null && param.args.length > 0 && param.args[0] != null) {
                            if (param.args[0].getClass().getName().contains("EmptyDrawable")) {
                                param.setResult(param.args[0]);
                            }
                        }
                    }
                });
            }
        } catch (Throwable t) {
            Log.w(TAG, "WrappingUtils hook error: " + t);
        }
        Log.i(TAG, "Fresco GIF EXIF & WrappingUtils fixes active");
    }

    private void hookWebViewOptimization(ClassLoader cl) {
        try {
            Class<?> wvCls = XposedHelpers.findClassIfExists("com.reactnativecommunity.webview.RNCWebView", cl);
            if (wvCls != null) {
                XposedBridge.hookAllConstructors(wvCls, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            Object settings = XposedHelpers.callMethod(param.thisObject, "getSettings");
                            if (settings != null) {
                                XposedHelpers.callMethod(settings, "setGeolocationEnabled", false);
                                XposedHelpers.callMethod(settings, "setCacheMode", -1); // LOAD_DEFAULT
                                XposedHelpers.callMethod(settings, "setNeedInitialFocus", false);
                            }
                        } catch (Throwable ignored) {}
                    }
                });
            }
        } catch (Throwable t) {
            Log.w(TAG, "RNCWebView hook error: " + t);
        }
    }

    private void hookLogSpamFilter() {
        try {
            XC_MethodHook filterD = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.args != null && param.args.length > 0 && param.args[0] instanceof String) {
                        String tag = (String) param.args[0];
                        if ("CentrifugeSubs".equals(tag) || "CentrifugeClient".equals(tag)
                                || "dev.expo.updates".equals(tag) || "CCodecConfig".equals(tag)
                                || "CCodecBuffers".equals(tag)) {
                            param.setResult(0);
                        }
                    }
                }
            };
            XposedBridge.hookAllMethods(Log.class, "d", filterD);
            XposedBridge.hookAllMethods(Log.class, "v", filterD);

            XC_MethodHook filterW = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.args != null && param.args.length > 0 && param.args[0] instanceof String) {
                        String tag = (String) param.args[0];
                        if ("PesReader".equals(tag) || "unknown:WrappingUtils".equals(tag)
                                || "unknown:ViewManagerPropertyUpdater".equals(tag)
                                || "KickPlayerV3Mux".equals(tag)) {
                            param.setResult(0);
                        }
                    }
                }
            };
            XposedBridge.hookAllMethods(Log.class, "w", filterW);
        } catch (Throwable ignored) {}
    }

    private void hookNoOp(ClassLoader cl, String className, String[] methods) {
        try {
            Class<?> cls = XposedHelpers.findClassIfExists(className, cl);
            if (cls == null) return;
            for (String m : methods) {
                XposedBridge.hookAllMethods(cls, m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        param.setResult(null);
                    }
                });
            }
        } catch (Throwable t) {
            Log.w(TAG, "NoOp hook error for " + className + ": " + t);
        }
    }
}
