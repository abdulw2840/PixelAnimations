package app.pixelanimations.module;

import android.util.Log;
import android.view.View;
import android.view.animation.Interpolator;
import android.view.animation.PathInterpolator;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam;
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Set;

public final class PixelAnimationsEntry extends XposedModule {
    private static final String TAG = "PixelAnimations";
    private static final String TRANSITION_MANAGER =
            "com.android.launcher3.QuickstepTransitionManager";
    private static final String ITEM_INFO =
            "com.android.launcher3.model.data.ItemInfo";

    /*
     * A crisp, non-overshooting ease-out curve. This replaces Lawnchair's
     * opening interpolator only; its existing RemoteAnimation runner,
     * surface transactions, crop and floating-icon lifecycle remain in charge.
     */
    private static final Interpolator PIXEL_LAUNCH_INTERPOLATOR =
            new PathInterpolator(0.16f, 0.76f, 0.24f, 1.0f);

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

            log(Log.INFO, TAG, "Supported Lawnchair process recognised: " + packageName);
            installAppLaunchEasingHook(param.getClassLoader());
        } catch (Throwable error) {
            log(Log.ERROR, TAG,
                "Safe initialization failure. Existing launcher animations remain untouched.",
                error);
        }
    }

    private void installAppLaunchEasingHook(ClassLoader appClassLoader) {
        try {
            Class<?> managerClass = Class.forName(
                    TRANSITION_MANAGER, false, appClassLoader);

            Method launchOptionsMethod = null;
            for (Method method : managerClass.getDeclaredMethods()) {
                Class<?>[] parameters = method.getParameterTypes();
                if (method.getName().equals("getActivityLaunchOptions")
                        && parameters.length == 2
                        && parameters[0] == View.class
                        && parameters[1].getName().equals(ITEM_INFO)) {
                    launchOptionsMethod = method;
                    break;
                }
            }

            if (launchOptionsMethod == null) {
                throw new NoSuchMethodException(
                        TRANSITION_MANAGER + ".getActivityLaunchOptions(View, ItemInfo)");
            }

            Field openingInterpolator = managerClass.getDeclaredField("mOpeningInterpolator");
            openingInterpolator.setAccessible(true);
            if (!openingInterpolator.getType().isAssignableFrom(
                    PIXEL_LAUNCH_INTERPOLATOR.getClass())) {
                throw new NoSuchFieldException(
                        "mOpeningInterpolator has unexpected type: "
                                + openingInterpolator.getType().getName());
            }

            hook(launchOptionsMethod)
                    .setId("pixelanimations.icon-launch.easing")
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object manager = chain.getThisObject();
                        if (manager != null) {
                            try {
                                if (openingInterpolator.get(manager)
                                        != PIXEL_LAUNCH_INTERPOLATOR) {
                                    openingInterpolator.set(
                                            manager, PIXEL_LAUNCH_INTERPOLATOR);
                                }
                            } catch (Throwable error) {
                                log(Log.ERROR, TAG,
                                        "Could not apply launch easing; using Lawnchair default.",
                                        error);
                            }
                        }
                        return chain.proceed();
                    });

            log(Log.INFO, TAG,
                    "Installed icon-to-app launch easing hook on "
                            + launchOptionsMethod.toGenericString());
        } catch (Throwable error) {
            log(Log.ERROR, TAG,
                    "Launch easing hook unavailable; Lawnchair's stock animation is preserved.",
                    error);
        }
    }
}
