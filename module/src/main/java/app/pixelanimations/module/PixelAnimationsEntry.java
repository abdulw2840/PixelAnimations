package app.pixelanimations.module;

import android.util.Log;

import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam;
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam;

import java.util.Set;

public final class PixelAnimationsEntry extends XposedModule {
    private static final String TAG = "PixelAnimations";
    private static final Set<String> ALLOWED_PACKAGES = Set.of(
        "app.lawnchair",
        "app.lawnchair.debug",
        "app.lawnchair.nightly",
        "app.lawnchair.nightly.debug",
        "app.lawnchair.play",
        "app.lawnchair.play.debug"
    );

    private String processName;

    @Override
    public void onModuleLoaded(ModuleLoadedParam param) {
        processName = param.getProcessName();
        log(Log.INFO, TAG, "Module loaded into process: " + processName);
    }

    @Override
    public void onPackageReady(PackageReadyParam param) {
        try {
            String packageName = param.getPackageName();
            if (processName == null || !param.isFirstPackage()) return;
            if (!ALLOWED_PACKAGES.contains(packageName)) return;
            if (!processName.equals(packageName)) return;

            log(Log.INFO, TAG,
                "Supported Lawnchair process recognised. No hooks installed in this build.");
        } catch (Throwable error) {
            log(Log.ERROR, TAG,
                "Safe initialization failure. No animation hooks were installed.", error);
        }
    }
}
