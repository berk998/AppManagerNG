// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.muntashirakon.AppManager.plugin;

import android.content.Context;
import android.os.Environment;
import android.util.Log;

import androidx.annotation.NonNull;

import java.io.File;
import java.io.IOException;

import dalvik.system.DexClassLoader;

import io.github.muntashirakon.AppManager.utils.ContextUtils;

/**
 * Loads a small, code-only patch DEX at runtime so a single class can be edited and reloaded
 * without rebuilding or reinstalling the whole APK. The patch is loaded from app-private storage;
 * the on-device build script writes it to Download and the app copies it in on reload.
 */
public final class PluginManager {
    private static final String TAG = "PluginManager";
    public static final String PATCH_CLASS = "io.github.verz097.patch.FmRootPatchImpl";
    private static final String PATCH_NAME = "patch.dex";

    /** Hook used by the file-manager tree: return true to hide a storage root. */
    public interface FmRootPatch {
        boolean dropRoot(String key);
    }

    @SuppressWarnings("rawtypes")
    private static ClassLoader sLoader;
    private static Object sPatch;
    private static boolean sLoaded;

    private PluginManager() {
    }

    public static void reload() {
        Context context = ContextUtils.getContext();
        if (context == null) return;
        File privateDir = new File(context.getCodeCacheDir(), "plugins");
        if (!privateDir.isDirectory() && !privateDir.mkdirs()) return;
        File patch = new File(privateDir, PATCH_NAME);
        File downloaded = new File(Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_DOWNLOADS), "AppManagerNG-plugins/" + PATCH_NAME);
        try {
            if (downloaded.isFile()) {
                java.nio.file.Files.copy(downloaded.toPath(), patch.toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Exception e) {
            Log.w(TAG, "Could not refresh patch DEX", e);
        }
        sLoader = null;
        sPatch = null;
        sLoaded = true;
        if (!patch.isFile()) return;
        try {
            ClassLoader parent = context.getClassLoader();
            DexClassLoader loader = new DexClassLoader(patch.getAbsolutePath(),
                    new File(privateDir, "dexopt").getAbsolutePath(), null, parent);
            Class<?> cls = loader.loadClass(PATCH_CLASS);
            sPatch = cls.getDeclaredConstructor().newInstance();
            sLoader = loader;
            Log.i(TAG, "Loaded patch from " + patch);
        } catch (Exception e) {
            Log.w(TAG, "Could not load patch " + PATCH_CLASS, e);
        }
    }

    public static boolean dropFmRoot(@NonNull String key) {
        if (!sLoaded) reload();
        Object patch = sPatch;
        return patch instanceof FmRootPatch && ((FmRootPatch) patch).dropRoot(key);
    }
}
