package dev.klee.driverinjector.bootstrap;

import android.app.Activity;
import android.app.AppComponentFactory;
import android.app.Application;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.ContentProvider;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Parcel;
import android.os.Parcelable;
import android.util.Base64;
import android.util.Log;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.security.PublicKey;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Enumeration;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Injected AppComponentFactory that loads custom Vulkan drivers (PanVK / Turnip / AdrenoTools)
 * and optionally spoofs the original developer APK signature in-process (PMS PackageInfo hook)
 * before the target application creates its Application object or loads native Vulkan libraries.
 *
 * Hybrid Root + No-Root support:
 * 1. Root mode: reads dynamic config.json & driver .so from files/klee_adrenotools/ (instant switch).
 * 2. No-Root mode: reads embedded assets/klee_adrenotools/config.json from the APK itself (sourceDir)
 *    and extracts assets/klee_adrenotools/driver/*.so into the app's own private files dir with native
 *    UID and Android 16 SELinux MCS context automatically — zero root required!
 * 3. Original Signature Spoofing: reads assets/klee_adrenotools/orig_sig.json and hooks
 *    PackageInfo.CREATOR via JNI so runtime getPackageInfo signature checks see the saved original cert.
 */
public class KleeVulkanAppComponentFactory extends AppComponentFactory {

    private static final String TAG = "KLEE-Bootstrap";
    private static final String META_ORIG_FACTORY = "dev.klee.driverinjector.ORIGINAL_APP_COMPONENT_FACTORY";
    private static final String EMBEDDED_CONFIG_ENTRY = "assets/klee_adrenotools/config.json";
    private static final String EMBEDDED_SIG_ENTRY = "assets/klee_adrenotools/orig_sig.json";
    private static final String EMBEDDED_DRIVER_PREFIX = "assets/klee_adrenotools/driver/";

    private static final AtomicBoolean sInitAttempted = new AtomicBoolean(false);
    private static final AtomicBoolean sToastShown = new AtomicBoolean(false);
    private static final AtomicBoolean sCrashGuardCleared = new AtomicBoolean(false);
    private static final AtomicBoolean sSigHookInstalled = new AtomicBoolean(false);

    private static volatile boolean sNativeLoaded = false;
    private static volatile boolean sHookActive = false;
    private static volatile String sActiveDriverTitle = "";
    private static volatile String sPkgDataDir = "";

    private AppComponentFactory mOriginalFactory = null;

    private static native boolean nativeSetEnv(String key, String value);

    private static native boolean nativeReplaceStaticObjectField(
        Class<?> targetClass,
        String fieldName,
        String fieldSig,
        Object newValue
    );

    private static native boolean nativeReplaceObjectField(
        Object targetObj,
        String fieldName,
        String fieldSig,
        Object newValue
    );

    private static native boolean nativeInit(
        String pkgDataDir,
        String pkgCodeDir,
        String tempDir,
        String hookLibDir,
        String customDriverDir,
        String customDriverName,
        String fileRedirectDir
    );

    private static native void nativeRefreshHooks();

    private static native void nativeClearCrashGuard(String pkgDataDir);

    private static void trace(File traceFile, String msg) {
        Log.i(TAG, msg);
        if (traceFile == null) return;
        try (FileOutputStream fos = new FileOutputStream(traceFile, true)) {
            fos.write(("[KLEE-Bootstrap] " + msg + "\n").getBytes(StandardCharsets.UTF_8));
        } catch (Throwable ignored) {
        }
    }

    private static boolean ensureBridgeLoaded(String hookLibDir, File traceFile) {
        if (sNativeLoaded) return true;
        try {
            File bridgeSo = new File(hookLibDir, "libklee_vk_bridge.so");
            if (bridgeSo.exists()) {
                System.load(bridgeSo.getAbsolutePath());
            } else {
                System.loadLibrary("klee_vk_bridge");
            }
            sNativeLoaded = true;
            return true;
        } catch (Throwable t) {
            trace(traceFile, "WARN: failed loading libklee_vk_bridge.so: " + t.getMessage());
            return false;
        }
    }

    private static void tryInstallOriginalSignatureSpoof(
        String pkgName,
        String codeDir,
        String hookLibDir,
        File privateBase,
        File traceFile
    ) {
        if (pkgName == null || pkgName.isEmpty() || !sSigHookInstalled.compareAndSet(false, true)) {
            return;
        }
        try {
            String sigJsonText = null;
            File dynSig = new File(privateBase, "orig_sig.json");
            if (dynSig.exists() && dynSig.canRead()) {
                sigJsonText = readFileText(dynSig);
            }
            if ((sigJsonText == null || sigJsonText.trim().isEmpty()) && codeDir != null && !codeDir.isEmpty()) {
                sigJsonText = readEmbeddedAssetText(codeDir, EMBEDDED_SIG_ENTRY);
            }
            if (sigJsonText == null || sigJsonText.trim().isEmpty()) {
                return;
            }

            JSONObject obj = new JSONObject(sigJsonText);
            JSONArray certsArr = obj.optJSONArray("certs");
            if (certsArr == null || certsArr.length() == 0) {
                return;
            }

            List<Signature> sigList = new ArrayList<>();
            List<PublicKey> pubKeys = new ArrayList<>();
            CertificateFactory cf = null;
            try {
                cf = CertificateFactory.getInstance("X.509");
            } catch (Throwable ignored) {
            }

            for (int i = 0; i < certsArr.length(); i++) {
                String b64 = certsArr.optString(i, "").trim();
                if (b64.isEmpty()) continue;
                byte[] der = Base64.decode(b64, Base64.DEFAULT);
                if (der == null || der.length == 0) continue;
                sigList.add(new Signature(der));
                if (cf != null) {
                    try {
                        Certificate cert = cf.generateCertificate(new ByteArrayInputStream(der));
                        if (cert != null && cert.getPublicKey() != null) {
                            pubKeys.add(cert.getPublicKey());
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
            if (sigList.isEmpty()) return;

            final Signature[] spoofedSignatures = sigList.toArray(new Signature[0]);
            final SigningInfo prebuiltSigningInfo = tryBuildSigningInfo(sigList, pubKeys);
            final Parcelable.Creator<PackageInfo> origCreator = PackageInfo.CREATOR;
            if (origCreator == null) return;

            if (!ensureBridgeLoaded(hookLibDir, traceFile)) {
                return;
            }

            final String targetPkg = pkgName;
            Parcelable.Creator<PackageInfo> proxyCreator = new Parcelable.Creator<PackageInfo>() {
                @Override
                public PackageInfo createFromParcel(Parcel source) {
                    PackageInfo info = origCreator.createFromParcel(source);
                    if (info != null && targetPkg.equals(info.packageName)) {
                        try {
                            if (info.signatures != null && info.signatures.length > 0) {
                                info.signatures = spoofedSignatures.clone();
                            }
                            if (info.signingInfo != null) {
                                if (prebuiltSigningInfo != null) {
                                    info.signingInfo = prebuiltSigningInfo;
                                } else {
                                    patchSigningInfoLegacy(info.signingInfo, spoofedSignatures);
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                    return info;
                }

                @Override
                public PackageInfo[] newArray(int size) {
                    return origCreator.newArray(size);
                }
            };

            boolean replaced = nativeReplaceStaticObjectField(
                PackageInfo.class,
                "CREATOR",
                "Landroid/os/Parcelable$Creator;",
                proxyCreator
            );
            String sha = obj.optString("sha256", "");
            String shaShort = sha.length() > 23 ? sha.substring(0, 23) + "..." : sha;
            if (replaced) {
                trace(traceFile, "Original signature spoof ACTIVE (certs=" + spoofedSignatures.length + ", sha256=" + shaShort + ")");
            } else {
                trace(traceFile, "WARN: PackageInfo.CREATOR spoof hook failed to install");
            }
        } catch (Throwable t) {
            trace(traceFile, "WARN: signature spoof setup skipped: " + t.getMessage());
        }
    }

    private static SigningInfo tryBuildSigningInfo(List<Signature> sigs, List<PublicKey> pubKeys) {
        if (Build.VERSION.SDK_INT >= 35) {
            try {
                // Public API on Android 15+ (SDK 35): SigningInfo(int, Collection, Collection, Collection)
                Constructor<SigningInfo> ctor = SigningInfo.class.getConstructor(
                    int.class,
                    Collection.class,
                    Collection.class,
                    Collection.class
                );
                return ctor.newInstance(3, sigs, pubKeys, sigs);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static void patchSigningInfoLegacy(SigningInfo signingInfo, Signature[] spoofedSignatures) {
        try {
            Field detailsField = SigningInfo.class.getDeclaredField("mSigningDetails");
            detailsField.setAccessible(true);
            Object details = detailsField.get(signingInfo);
            if (details == null) return;
            if (!nativeReplaceObjectField(details, "mSignatures", "[Landroid/content/pm/Signature;", spoofedSignatures.clone())) {
                nativeReplaceObjectField(details, "signatures", "[Landroid/content/pm/Signature;", spoofedSignatures.clone());
            }
            if (!nativeReplaceObjectField(details, "mPastSigningCertificates", "[Landroid/content/pm/Signature;", spoofedSignatures.clone())) {
                nativeReplaceObjectField(details, "pastSigningCertificates", "[Landroid/content/pm/Signature;", spoofedSignatures.clone());
            }
        } catch (Throwable ignored) {
        }
    }

    private AppComponentFactory resolveOriginalFactory(ClassLoader cl, ApplicationInfo aInfo) {
        if (mOriginalFactory != null) {
            return mOriginalFactory;
        }
        if (aInfo == null || aInfo.metaData == null) {
            return null;
        }
        String origName = aInfo.metaData.getString(META_ORIG_FACTORY);
        if (origName == null || origName.trim().isEmpty()) {
            return null;
        }
        origName = origName.trim();
        if (KleeVulkanAppComponentFactory.class.getName().equals(origName)) {
            return null;
        }
        try {
            Class<?> cls = cl.loadClass(origName);
            Object instance = cls.getDeclaredConstructor().newInstance();
            if (instance instanceof AppComponentFactory) {
                mOriginalFactory = (AppComponentFactory) instance;
                Log.i(TAG, "Chaining to original AppComponentFactory: " + origName);
            }
        } catch (Throwable t) {
            Log.w(TAG, "Failed to instantiate original AppComponentFactory " + origName + ": " + t.getMessage());
        }
        return mOriginalFactory;
    }

    private void ensureInitialized(ApplicationInfo aInfo) {
        if (aInfo == null || !sInitAttempted.compareAndSet(false, true)) {
            return;
        }

        File traceFile = null;
        try {
            sPkgDataDir = aInfo.dataDir != null ? aInfo.dataDir : "";
            String pkgName = aInfo.packageName != null ? aInfo.packageName : "";
            String hookLibDir = aInfo.nativeLibraryDir != null ? aInfo.nativeLibraryDir : "";
            String codeDir = aInfo.sourceDir != null ? aInfo.sourceDir : "";

            File privateBase = new File(sPkgDataDir, "files/klee_adrenotools");
            privateBase.mkdirs();
            traceFile = new File(privateBase, "boot_trace.txt");
            try (FileOutputStream reset = new FileOutputStream(traceFile, false)) {
                reset.write(("[KLEE-Bootstrap] === Process Start pkg=" + pkgName + " pid=" + android.os.Process.myPid() + " uid=" + android.os.Process.myUid() + " ===\n").getBytes(StandardCharsets.UTF_8));
            } catch (Throwable ignored) {
            }

            trace(traceFile, "nativeLibDir=" + hookLibDir + " dataDir=" + sPkgDataDir);

            // 0. Install original signature PMS spoof early (before Application.onCreate) if orig_sig.json is present
            tryInstallOriginalSignatureSpoof(pkgName, codeDir, hookLibDir, privateBase, traceFile);

            File driverDir = new File(privateBase, "driver");
            File appCache = new File(sPkgDataDir, "cache");
            File tempDir = new File(appCache, "klee_vk_temp");
            File redirectDir = new File(appCache, "klee_vk_redirect");
            driverDir.mkdirs();
            tempDir.mkdirs();
            redirectDir.mkdirs();

            // 1. Read BOTH dynamic config (Root) and embedded config (No-Root APK) and choose the newest!
            String dynamicJson = null;
            File configFile = new File(privateBase, "config.json");
            if (!configFile.exists() && !pkgName.isEmpty()) {
                File tmpConfig = new File("/data/local/tmp/klee_adrenotools/" + pkgName + "/config.json");
                if (tmpConfig.exists() && tmpConfig.canRead()) {
                    configFile = tmpConfig;
                }
            }
            if (configFile.exists() && configFile.canRead()) {
                dynamicJson = readFileText(configFile);
            }

            String embeddedJson = !codeDir.isEmpty()
                ? readEmbeddedAssetText(codeDir, EMBEDDED_CONFIG_ENTRY)
                : null;

            String jsonText = null;
            boolean fromEmbedded = false;
            if (embeddedJson != null && !embeddedJson.trim().isEmpty()) {
                if (dynamicJson == null || dynamicJson.trim().isEmpty()) {
                    jsonText = embeddedJson;
                    fromEmbedded = true;
                } else {
                    long embBuiltAt = 0L;
                    long dynStagedAt = 0L;
                    try { embBuiltAt = new JSONObject(embeddedJson).optLong("builtAt", 0L); } catch (Throwable ignored) {}
                    try { dynStagedAt = new JSONObject(dynamicJson).optLong("stagedAt", 0L); } catch (Throwable ignored) {}
                    if (embBuiltAt >= dynStagedAt) {
                        jsonText = embeddedJson;
                        fromEmbedded = true;
                        trace(traceFile, "No-Root embedded config newer than stale dynamic config (builtAt=" + embBuiltAt + " >= stagedAt=" + dynStagedAt + ")");
                    } else {
                        jsonText = dynamicJson;
                        fromEmbedded = false;
                    }
                }
                if (fromEmbedded) {
                    trace(traceFile, "No-Root Mode: loaded embedded driver config from APK");
                }
            } else if (dynamicJson != null && !dynamicJson.trim().isEmpty()) {
                jsonText = dynamicJson;
                fromEmbedded = false;
            }

            if (jsonText == null || jsonText.trim().isEmpty()) {
                trace(traceFile, "No readable config.json (dynamic or embedded) -> stock Vulkan");
                return;
            }

            JSONObject cfg = new JSONObject(jsonText);
            String mode = cfg.optString("mode", "SYSTEM");
            if (!"CUSTOM".equalsIgnoreCase(mode)) {
                trace(traceFile, "Config mode=" + mode + " -> stock Vulkan");
                return;
            }

            String driverLib = cfg.optString("driverLib", "").trim();
            String driverTitle = cfg.optString("driverTitle", driverLib).trim();
            if (driverLib.isEmpty()) {
                trace(traceFile, "Config missing driverLib -> stock Vulkan");
                return;
            }

            File targetDriverFile = new File(driverDir, driverLib);

            // In No-Root mode, re-extract embedded driver .so files whenever the installed APK changes
            if (fromEmbedded && !codeDir.isEmpty()) {
                extractEmbeddedDriversIfNeeded(codeDir, driverDir, traceFile);
            }

            if (!targetDriverFile.exists() || !targetDriverFile.canRead()) {
                trace(traceFile, "ERROR: driver missing/unreadable: " + targetDriverFile.getAbsolutePath());
                return;
            }

            trace(traceFile, "Driver ready: " + targetDriverFile.getAbsolutePath() + " (" + targetDriverFile.length() + " bytes, embedded=" + fromEmbedded + ")");

            if (!ensureBridgeLoaded(hookLibDir, traceFile)) {
                return;
            }

            // Apply custom Mesa / PanVK / Turnip environment variables BEFORE loading the Vulkan ICD!
            int appliedEnvCount = 0;
            JSONObject envObj = cfg.optJSONObject("env");
            if (envObj != null && envObj.length() > 0) {
                java.util.Iterator<String> keys = envObj.keys();
                while (keys.hasNext()) {
                    String k = keys.next();
                    if (k == null || k.trim().isEmpty()) continue;
                    String v = envObj.optString(k, "");
                    if (nativeSetEnv(k.trim(), v)) {
                        appliedEnvCount++;
                        trace(traceFile, "ENV applied: " + k.trim() + "=" + v);
                    }
                }
                trace(traceFile, "Applied " + appliedEnvCount + " custom env var(s) prior to nativeInit");
            }

            trace(traceFile, "libklee_vk_bridge.so loaded; invoking nativeInit...");

            boolean ok = nativeInit(
                sPkgDataDir,
                codeDir,
                tempDir.getAbsolutePath(),
                hookLibDir,
                driverDir.getAbsolutePath(),
                driverLib,
                redirectDir.getAbsolutePath()
            );

            if (ok) {
                sHookActive = true;
                StringBuilder toastTitle = new StringBuilder(driverTitle);
                if (appliedEnvCount > 0) toastTitle.append(" · ").append(appliedEnvCount).append(" env");
                sActiveDriverTitle = toastTitle.toString();
                trace(traceFile, "KLEE AdrenoTools ACTIVE: " + sActiveDriverTitle + " (" + driverLib + ")");
            } else {
                trace(traceFile, "WARN: nativeInit returned false -> stock Vulkan fallback active");
            }
        } catch (Throwable t) {
            trace(traceFile, "EXCEPTION: " + t.getClass().getSimpleName() + ": " + t.getMessage());
            Log.e(TAG, "KLEE Bootstrap error (falling back to stock driver): " + t.getMessage(), t);
        }
    }

    private static String readEmbeddedAssetText(String apkPath, String entryName) {
        try (ZipFile zip = new ZipFile(apkPath)) {
            ZipEntry entry = zip.getEntry(entryName);
            if (entry == null) return null;
            try (InputStream in = zip.getInputStream(entry);
                 BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = br.readLine()) != null) {
                    sb.append(line).append('\n');
                }
                return sb.toString();
            }
        } catch (Throwable t) {
            Log.w(TAG, "Failed reading embedded asset " + entryName + ": " + t.getMessage());
            return null;
        }
    }

    private static void extractEmbeddedDriversIfNeeded(String apkPath, File dstDir, File traceFile) {
        try (ZipFile zip = new ZipFile(apkPath)) {
            File apkFile = new File(apkPath);
            String apkStamp = apkPath + ":" + apkFile.lastModified() + ":" + apkFile.length();
            File stampFile = new File(dstDir, ".apk_stamp");
            String existingStamp = stampFile.exists() ? readFileText(stampFile) : null;
            boolean forceRefresh = existingStamp == null || !apkStamp.equals(existingStamp.trim());

            if (forceRefresh) {
                File[] oldFiles = dstDir.listFiles();
                if (oldFiles != null) {
                    for (File old : oldFiles) {
                        if (old.isFile() && old.getName().endsWith(".so")) {
                            old.delete();
                        }
                    }
                }
            }

            byte[] buf = new byte[32768];
            Enumeration<? extends ZipEntry> entries = zip.entries();
            int extracted = 0;
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (entry.isDirectory()) continue;
                String name = entry.getName();
                if (!name.startsWith(EMBEDDED_DRIVER_PREFIX) || !name.endsWith(".so")) continue;
                String base = name.substring(EMBEDDED_DRIVER_PREFIX.length());
                if (base.isEmpty() || base.contains("/") || base.contains("..")) continue;

                File dst = new File(dstDir, base);
                long expectedSize = entry.getSize();
                if (!forceRefresh && dst.exists() && expectedSize > 0 && dst.length() == expectedSize) {
                    dst.setReadable(true, false);
                    dst.setExecutable(true, false);
                    continue;
                }

                try (InputStream in = zip.getInputStream(entry);
                     FileOutputStream out = new FileOutputStream(dst)) {
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        out.write(buf, 0, n);
                    }
                }
                dst.setReadable(true, false);
                dst.setExecutable(true, false);
                extracted++;
            }
            if (forceRefresh || extracted > 0) {
                try (FileOutputStream sf = new FileOutputStream(stampFile, false)) {
                    sf.write(apkStamp.getBytes(StandardCharsets.UTF_8));
                } catch (Throwable ignored) {}
                trace(traceFile, "Extracted " + extracted + " embedded driver .so file(s) (refresh=" + forceRefresh + ") to " + dstDir.getAbsolutePath());
            }
        } catch (Throwable t) {
            trace(traceFile, "WARN: extractEmbeddedDriversIfNeeded failed: " + t.getMessage());
        }
    }

    private static String readFileText(File f) {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line).append('\n');
            }
            return sb.toString();
        } catch (Throwable t) {
            Log.w(TAG, "Failed reading " + f.getAbsolutePath() + ": " + t.getMessage());
            return null;
        }
    }

    private static void safeRefreshHooks() {
        if (sNativeLoaded && sHookActive) {
            try {
                nativeRefreshHooks();
            } catch (Throwable ignored) {
            }
        }
    }

    @Override
    public ClassLoader instantiateClassLoader(ClassLoader cl, ApplicationInfo aInfo) {
        ensureInitialized(aInfo);
        AppComponentFactory orig = resolveOriginalFactory(cl, aInfo);
        if (orig != null) {
            return orig.instantiateClassLoader(cl, aInfo);
        }
        return super.instantiateClassLoader(cl, aInfo);
    }

    @Override
    public Application instantiateApplication(ClassLoader cl, String className)
        throws InstantiationException, IllegalAccessException, ClassNotFoundException {
        safeRefreshHooks();
        Application app = (mOriginalFactory != null)
            ? mOriginalFactory.instantiateApplication(cl, className)
            : super.instantiateApplication(cl, className);

        if (app != null) {
            app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
                @Override
                public void onActivityCreated(Activity activity, Bundle savedInstanceState) {
                    if (!sInitAttempted.get() && activity.getApplicationInfo() != null) {
                        ensureInitialized(activity.getApplicationInfo());
                    }
                    safeRefreshHooks();
                    if (sNativeLoaded && sHookActive && sCrashGuardCleared.compareAndSet(false, true)) {
                        try {
                            nativeClearCrashGuard(sPkgDataDir);
                        } catch (Throwable ignored) {
                        }
                    }
                }

                @Override
                public void onActivityStarted(Activity activity) {
                    safeRefreshHooks();
                    if (sHookActive && sToastShown.compareAndSet(false, true)) {
                        final String label = sActiveDriverTitle;
                        final Application targetApp = app;
                        new Handler(Looper.getMainLooper()).post(() -> {
                            try {
                                Toast.makeText(
                                    targetApp,
                                    "KLEE Driver: " + label,
                                    Toast.LENGTH_SHORT
                                ).show();
                            } catch (Throwable ignored) {
                            }
                        });
                    }
                }

                @Override public void onActivityResumed(Activity activity) {}
                @Override public void onActivityPaused(Activity activity) {}
                @Override public void onActivityStopped(Activity activity) {}
                @Override public void onActivitySaveInstanceState(Activity activity, Bundle outState) {}
                @Override public void onActivityDestroyed(Activity activity) {}
            });
        }
        return app;
    }

    @Override
    public Activity instantiateActivity(ClassLoader cl, String className, Intent intent)
        throws InstantiationException, IllegalAccessException, ClassNotFoundException {
        safeRefreshHooks();
        if (mOriginalFactory != null) {
            return mOriginalFactory.instantiateActivity(cl, className, intent);
        }
        return super.instantiateActivity(cl, className, intent);
    }

    @Override
    public BroadcastReceiver instantiateReceiver(ClassLoader cl, String className, Intent intent)
        throws InstantiationException, IllegalAccessException, ClassNotFoundException {
        if (mOriginalFactory != null) {
            return mOriginalFactory.instantiateReceiver(cl, className, intent);
        }
        return super.instantiateReceiver(cl, className, intent);
    }

    @Override
    public Service instantiateService(ClassLoader cl, String className, Intent intent)
        throws InstantiationException, IllegalAccessException, ClassNotFoundException {
        safeRefreshHooks();
        if (mOriginalFactory != null) {
            return mOriginalFactory.instantiateService(cl, className, intent);
        }
        return super.instantiateService(cl, className, intent);
    }

    @Override
    public ContentProvider instantiateProvider(ClassLoader cl, String className)
        throws InstantiationException, IllegalAccessException, ClassNotFoundException {
        if (mOriginalFactory != null) {
            return mOriginalFactory.instantiateProvider(cl, className);
        }
        return super.instantiateProvider(cl, className);
    }
}
