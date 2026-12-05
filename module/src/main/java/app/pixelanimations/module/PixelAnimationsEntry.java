package app.pixelanimations.module;

import android.graphics.RectF;
import android.util.Log;
import android.view.View;
import android.view.animation.Interpolator;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam;
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam;
import io.github.libxposed.api.XposedModuleInterface.SystemServerStartingParam;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

public final class PixelAnimationsEntry extends XposedModule {
    // Build 21: read-only inspection of framework registration objects; no transition mutation.
    private static final String TAG = "VectorContext"; // Vector 2.2 allowlisted module-log tag.
    private static final String PIXEL_LAUNCHER = "com.google.android.apps.nexuslauncher";
    private static final String TRANSITION_MANAGER =
            "com.android.launcher3.QuickstepTransitionManager";
    private static final String LAUNCHER_ANIMATION_RUNNER =
            "com.android.launcher3.LauncherAnimationRunner";
    private static final String BACK_ANIMATION_CONTROLLER =
            "com.android.quickstep.LauncherBackAnimationController";

    private static final Set<String> ALLOWED_PACKAGES = Set.of(
        PIXEL_LAUNCHER,
        "app.lawnchair",
        "app.lawnchair.debug",
        "app.lawnchair.nightly",
        "app.lawnchair.nightly.debug",
        "app.lawnchair.play",
        "app.lawnchair.play.debug",
        "com.android.systemui"
    );

    /*
     * Frame hooks execute on the animation thread. Weak keys avoid retaining completed
     * animation listener objects. We only reflect/log when progress crosses a 10% bucket.
     */
    private static final Map<Object, Integer> OPEN_FRAME_BUCKETS =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<Object, Integer> CLOSE_FRAME_BUCKETS =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<Object, Integer> BACK_FRAME_BUCKETS =
            Collections.synchronizedMap(new WeakHashMap<>());

    private static final String[] OPEN_FLOAT_PROPERTIES = {
        "mDx", "mDy", "mIconScaleToFitScreen", "mWindowRadius", "mIconAlpha",
        "mCropRectCenterX", "mCropRectCenterY", "mCropRectWidth", "mCropRectHeight",
        "mShadowRadius", "mBlurRadius", "mBlurScrimAlpha", "mNavFadeIn", "mNavFadeOut"
    };

    private String processName;
    private final AtomicBoolean systemServerProbeInstalled = new AtomicBoolean(false);
    private final AtomicBoolean systemUiTracingInstalled = new AtomicBoolean(false);

    @Override
    public void onModuleLoaded(ModuleLoadedParam param) {
        processName = param.getProcessName();
        String message = "BUILD_ID=28 VERSION=0.2.9 module=PixelAnimations"
                + " process=" + processName
                + " isSystemServer=" + param.isSystemServer();
        // Direct Android logging is a fallback alongside the Vector/Xposed log channel.
        Log.i(TAG, message);
        log(Log.INFO, TAG, message);
    }

    @Override
    public void onSystemServerStarting(SystemServerStartingParam param) {
        processName = "system_server";
        Log.i(TAG, "SYSTEM_SERVER lifecycle callback received; installing diagnostics.");
        log(Log.INFO, TAG, "SYSTEM_SERVER lifecycle callback received; installing diagnostics.");
        if (systemServerProbeInstalled.compareAndSet(false, true)) {
            installSystemServerTransitionDiagnostics(param.getClassLoader());
        }
    }

    @Override
    public void onPackageReady(PackageReadyParam param) {
        try {
            String packageName = param.getPackageName();
            String currentProcess = processName;
            boolean firstPackage = param.isFirstPackage();
            String lifecycleMessage = "LIFECYCLE_PACKAGE_READY package=" + packageName
                    + " process=" + currentProcess + " firstPackage=" + firstPackage;
            // This line remains visible even if Vector's module log channel is muted.
            Log.i(TAG, lifecycleMessage);
            log(Log.INFO, TAG, lifecycleMessage);

            if (currentProcess == null) {
                Log.w(TAG, "LIFECYCLE_SKIP reason=processName-null package=" + packageName);
                return;
            }

            // system_server uses Vector's virtual "system" scope name.
            if ("system_server".equals(currentProcess) || "system".equals(currentProcess)) {
                if (systemServerProbeInstalled.compareAndSet(false, true)) {
                    String message = "SYSTEM_SERVER package callback: package=" + packageName
                            + " process=" + currentProcess + " firstPackage=" + firstPackage;
                    Log.i(TAG, message);
                    log(Log.INFO, TAG, message);
                    installSystemServerTransitionDiagnostics(param.getClassLoader());
                }
                return;
            }

            /*
             * Vector can dispatch the main SystemUI process with packageName="android"
             * (and other packages such as the dialer) while processName remains
             * "com.android.systemui". Therefore identify the receiver by PROCESS NAME,
             * not PackageReadyParam.getPackageName() or isFirstPackage().
             *
             * The screenshot process is a separate process and must not be instrumented.
             */
            if ("com.android.systemui".equals(currentProcess)) {
                if (systemUiTracingInstalled.compareAndSet(false, true)) {
                    String message = "SystemUI main process recognised. Installing read-only "
                            + "Shell transition receiver tracing. callbackPackage=" + packageName
                            + " firstPackage=" + firstPackage;
                    Log.i(TAG, message);
                    log(Log.INFO, TAG, message);
                    installSystemUiShellTransitionTracing(param.getClassLoader());
                } else {
                    Log.i(TAG, "SYSTEMUI_SKIP tracing already installed process=" + currentProcess
                            + " callbackPackage=" + packageName);
                }
                return;
            }

            if (currentProcess.startsWith("com.android.systemui:")) {
                Log.i(TAG, "SYSTEMUI_SKIP secondary process=" + currentProcess
                        + " callbackPackage=" + packageName);
                return;
            }

            // Remaining app-specific tracing is only installed for the first package callback.
            if (!firstPackage) {
                Log.i(TAG, "LIFECYCLE_SKIP reason=not-first-package package=" + packageName);
                return;
            }
            if (!ALLOWED_PACKAGES.contains(packageName)) {
                Log.i(TAG, "LIFECYCLE_SKIP reason=package-not-allowed package=" + packageName);
                return;
            }
            if (!currentProcess.equals(packageName)) {
                Log.i(TAG, "LIFECYCLE_SKIP reason=process-package-mismatch package=" + packageName
                        + " process=" + currentProcess);
                return;
            }

            if (PIXEL_LAUNCHER.equals(packageName)) {
                log(Log.INFO, TAG,
                        "Pixel Launcher reference process recognised. Installing read-only tracing.");
                installPixelReferenceTracing(param.getClassLoader());
            } else {
                log(Log.INFO, TAG,
                        "Lawnchair process recognised: " + packageName
                                + ". No animation overrides are installed; Pixel reference tracing only.");
            }
        } catch (Throwable error) {
            Log.e(TAG, "Safe initialization failure. No launcher animation was modified.", error);
            log(Log.ERROR, TAG,
                    "Safe initialization failure. No launcher animation was modified.", error);
        }
    }

    /*
     * Read-only system_server instrumentation. This stage deliberately does not
     * grant permissions or alter transition registration. It establishes which
     * Android 17 framework entry points Lawnchair reaches before we add a narrow,
     * UID-scoped permission bridge.
     */
    private void installSystemServerTransitionDiagnostics(ClassLoader classLoader) {
        int installed = 0;
        String[] frameworkClasses = {
            "com.android.server.wm.ActivityTaskManagerService",
            "com.android.server.wm.ActivityClientController",
            "com.android.server.wm.SafeActivityOptions",
            "com.android.server.am.ActivityManagerService",
            "com.android.server.pm.permission.PermissionManagerService",
            "com.android.server.pm.permission.PermissionManagerServiceImpl"
        };

        for (String className : frameworkClasses) {
            try {
                Class<?> type = Class.forName(className, false, classLoader);
                StringBuilder inventory = new StringBuilder();
                for (Method method : type.getDeclaredMethods()) {
                    String name = method.getName().toLowerCase(Locale.ROOT);
                    if (name.contains("permission")
                            || name.contains("remoteanimation")
                            || name.contains("remotetransition")) {
                        if (inventory.length() > 0) inventory.append(" | ");
                        inventory.append(method.toGenericString());
                    }
                }
                log(Log.INFO, TAG, "SYSTEM_SERVER API_INVENTORY class=" + className
                        + " methods=[" + inventory + "]");
            } catch (Throwable error) {
                log(Log.WARN, TAG, "SYSTEM_SERVER class unavailable: " + className
                        + " error=" + error.getClass().getSimpleName() + ":"
                        + error.getMessage());
            }
        }

        try {
            Class<?> atms = Class.forName(
                    "com.android.server.wm.ActivityTaskManagerService", false, classLoader);
            for (Method method : atms.getDeclaredMethods()) {
                if ("checkPermission".equals(method.getName())
                        && method.getParameterCount() == 3
                        && method.getParameterTypes()[0] == String.class
                        && method.getParameterTypes()[1] == int.class
                        && method.getParameterTypes()[2] == int.class) {
                    method.setAccessible(true);
                    hook(method)
                            .setId("pixelanimations.system.atms-check-permission")
                            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                            .intercept(chain -> {
                                Object result = chain.proceed();
                                Object permission = chain.getArg(0);
                                if ("android.permission.CONTROL_REMOTE_APP_TRANSITION_ANIMATIONS"
                                        .equals(permission)) {
                                    log(Log.INFO, TAG, "SYSTEM_SERVER PERMISSION_CHECK permission="
                                            + permission + " pid=" + chain.getArg(1)
                                            + " uid=" + chain.getArg(2) + " result=" + result);
                                }
                                return result;
                            });
                    installed++;
                }
                String name = method.getName();
                if (name.startsWith("registerRemoteAnimation")
                        || "registerRemoteAnimations".equals(name)
                        || "setRunningRemoteTransition".equals(name)) {
                    method.setAccessible(true);
                    String hookId = "pixelanimations.system.atms-" + name + "-"
                            + method.getParameterCount() + "-"
                            + Integer.toHexString(method.toGenericString().hashCode());
                    hook(method)
                            .setId(hookId)
                            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                            .intercept(chain -> {
                                log(Log.INFO, TAG, "SYSTEM_SERVER TRANSITION_API_CALL method="
                                        + method.toGenericString() + " args="
                                        + describeArguments(chain.getArgs()));
                                return chain.proceed();
                            });
                    installed++;
                }
            }
        } catch (Throwable error) {
            log(Log.ERROR, TAG, "SYSTEM_SERVER ActivityTaskManagerService probe setup failed",
                    error);
        }

        /*
         * Android's activity-scoped remote-animation Binder entry points live on
         * ActivityClientController on newer framework revisions. Hooking ATMS alone
         * misses this path even though ATMS still owns other registration methods.
         */
        try {
            Class<?> controller = Class.forName(
                    "com.android.server.wm.ActivityClientController", false, classLoader);
            int controllerHooks = 0;
            for (Method method : controller.getDeclaredMethods()) {
                String name = method.getName();
                if (!"registerRemoteAnimations".equals(name)
                        && !"unregisterRemoteAnimations".equals(name)) {
                    continue;
                }

                method.setAccessible(true);
                String hookId = "pixelanimations.system.activity-client-controller-"
                        + name + "-" + method.getParameterCount() + "-"
                        + Integer.toHexString(method.toGenericString().hashCode());
                hook(method)
                        .setId(hookId)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            int callerPid = android.os.Binder.getCallingPid();
                            int callerUid = android.os.Binder.getCallingUid();
                            log(Log.INFO, TAG,
                                    "SYSTEM_SERVER ACTIVITY_CLIENT_CONTROLLER_CALL method="
                                            + method.toGenericString()
                                            + " callerPid=" + callerPid
                                            + " callerUid=" + callerUid
                                            + " args=" + describeArguments(chain.getArgs()));
                            if ("registerRemoteAnimations".equals(name)
                                    && chain.getArgs().size() > 1) {
                                inspectRemoteAnimationDefinition(
                                        chain.getArg(1), callerPid, callerUid);
                            }
                            return chain.proceed();
                        });
                installed++;
                controllerHooks++;
            }
            log(Log.INFO, TAG,
                    "SYSTEM_SERVER ActivityClientController hooks installed=" + controllerHooks);
        } catch (Throwable error) {
            log(Log.WARN, TAG,
                    "SYSTEM_SERVER ActivityClientController probe unavailable: "
                            + error.getClass().getSimpleName() + ":" + error.getMessage());
        }

        log(Log.INFO, TAG, "SYSTEM_SERVER read-only diagnostics installed hooks=" + installed
                + ". No permission result or transition behavior was modified.");
    }

    private static String describeArguments(java.util.List<Object> args) {
        StringBuilder result = new StringBuilder("[");
        for (int i = 0; i < args.size(); i++) {
            if (i > 0) result.append(", ");
            Object arg = args.get(i);
            result.append(i).append(":");
            result.append(arg == null ? "null" : arg.getClass().getName());
        }
        return result.append("]").toString();
    }

    private void installPixelReferenceTracing(ClassLoader classLoader) {
        int installed = 0;
        try {
            Class<?> managerClass = Class.forName(TRANSITION_MANAGER, false, classLoader);
            Class<?> itemInfoClass = Class.forName(
                    "com.android.launcher3.model.data.ItemInfo", false, classLoader);

            Method launchOptions = managerClass.getDeclaredMethod(
                    "getActivityLaunchOptions", View.class, itemInfoClass);
            launchOptions.setAccessible(true);
            hook(launchOptions)
                    .setId("pixelanimations.pixel.reference.launch-options")
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object manager = chain.getThisObject();
                        Object view = chain.getArg(0);
                        Object item = chain.getArg(1);
                        logLaunchRequest(manager, view, item);
                        return chain.proceed();
                    });
            installed++;
            log(Log.INFO, TAG,
                    "PIXEL_REF hook installed: QuickstepTransitionManager.getActivityLaunchOptions(View, ItemInfo)");

            Class<?> appLaunchRunnerClass = Class.forName(
                    TRANSITION_MANAGER + "$AppLaunchAnimationRunner", false, classLoader);
            Method appLaunchStart = findMethod(
                    appLaunchRunnerClass, "onAnimationStart", 5);
            hook(appLaunchStart)
                    .setId("pixelanimations.pixel.reference.app-launch-start")
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        logRemoteAnimationStart(chain.getThisObject(), chain.getArgs());
                        return chain.proceed();
                    });
            installed++;
            log(Log.INFO, TAG,
                    "PIXEL_REF hook installed: QuickstepTransitionManager$AppLaunchAnimationRunner.onAnimationStart");

            Class<?> iconOpenFrameClass = Class.forName(
                    TRANSITION_MANAGER + "$7", false, classLoader);
            Method iconOpenFrame = iconOpenFrameClass.getDeclaredMethod(
                    "onUpdate", float.class, boolean.class);
            iconOpenFrame.setAccessible(true);
            hook(iconOpenFrame)
                    .setId("pixelanimations.pixel.reference.icon-open-frames")
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object result = chain.proceed();
                        logIconOpenFrame(
                                chain.getThisObject(),
                                ((Number) chain.getArg(0)).floatValue(),
                                (Boolean) chain.getArg(1));
                        return result;
                    });
            installed++;
            log(Log.INFO, TAG,
                    "PIXEL_REF hook installed: QuickstepTransitionManager$7.onUpdate(float, boolean)");

            Class<?> iconCloseFrameClass = Class.forName(
                    TRANSITION_MANAGER + "$10", false, classLoader);
            Method iconCloseFrame = iconCloseFrameClass.getDeclaredMethod(
                    "onUpdate", RectF.class, float.class);
            iconCloseFrame.setAccessible(true);
            hook(iconCloseFrame)
                    .setId("pixelanimations.pixel.reference.icon-close-frames")
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object result = chain.proceed();
                        logIconCloseFrame(
                                chain.getThisObject(),
                                (RectF) chain.getArg(0),
                                ((Number) chain.getArg(1)).floatValue());
                        return result;
                    });
            installed++;
            log(Log.INFO, TAG,
                    "PIXEL_REF hook installed: QuickstepTransitionManager$10.onUpdate(RectF, float)");

            Class<?> backControllerClass = Class.forName(
                    BACK_ANIMATION_CONTROLLER, false, classLoader);
            Method backProgress = findMethod(backControllerClass, "updateBackProgress", 2);
            hook(backProgress)
                    .setId("pixelanimations.pixel.reference.back-progress")
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object result = chain.proceed();
                        logBackProgress(
                                chain.getThisObject(),
                                ((Number) chain.getArg(0)).floatValue());
                        return result;
                    });
            installed++;
            log(Log.INFO, TAG,
                    "PIXEL_REF hook installed: LauncherBackAnimationController.updateBackProgress");

        } catch (Throwable error) {
            log(Log.ERROR, TAG,
                    "Pixel reference tracing setup stopped after " + installed
                            + " hooks. Existing Pixel Launcher animations were not changed.",
                    error);
        }

        log(Log.INFO, TAG,
                "PIXEL_REF tracing setup complete. Installed hooks: " + installed
                        + ". All hooks call the original method and do not replace animation values.");

        installPixelRegistrationTracing(classLoader);
    }

    /*
     * Build 25: inspect the actual Shell classes loaded by this Android build and
     * install observers on concrete remote-transition methods throughout the class
     * hierarchy. This remains read-only: originals are always invoked unchanged.
     */
    /*
     * Build 26: inspect the real runtime surface, including obfuscated method names,
     * interface ancestry, binder transaction dispatch, and methods whose signatures
     * carry RemoteTransition / TransitionFilter types. All hooks are observational.
     */
    private void installSystemUiShellTransitionTracing(ClassLoader classLoader) {
        int installed = 0;

        try {
            Class<?> binderClass = Class.forName(
                    "com.android.wm.shell.transition.Transitions$IShellTransitionsImpl",
                    false, classLoader);
            logSystemUiClassSurface("IShellTransitionsImpl", binderClass, true);
            installed += installSystemUiRegistrationCandidates(
                    "shell-binder", binderClass);
            installed += installShellBinderTransactionTracing(binderClass);
        } catch (Throwable error) {
            Log.w(TAG, "SYSTEMUI Shell binder surface unavailable: "
                    + error.getClass().getSimpleName() + ":" + error.getMessage());
            log(Log.WARN, TAG, "SYSTEMUI Shell binder surface unavailable: "
                    + error.getClass().getSimpleName() + ":" + error.getMessage());
        }

        try {
            Class<?> handlerClass = Class.forName(
                    "com.android.wm.shell.transition.RemoteTransitionHandler",
                    false, classLoader);
            logSystemUiClassSurface("RemoteTransitionHandler", handlerClass, true);
            installed += installSystemUiRegistrationCandidates(
                    "remote-handler", handlerClass);
        } catch (Throwable error) {
            Log.w(TAG, "SYSTEMUI RemoteTransitionHandler surface unavailable: "
                    + error.getClass().getSimpleName() + ":" + error.getMessage());
            log(Log.WARN, TAG, "SYSTEMUI RemoteTransitionHandler surface unavailable: "
                    + error.getClass().getSimpleName() + ":" + error.getMessage());
        }

        try {
            Class<?> transitionsClass = Class.forName(
                    "com.android.wm.shell.transition.Transitions", false, classLoader);
            logSystemUiClassSurface("Transitions", transitionsClass, false);
            installed += installSystemUiRegistrationCandidates(
                    "transitions-controller", transitionsClass);
        } catch (Throwable error) {
            Log.w(TAG, "SYSTEMUI Transitions controller surface unavailable: "
                    + error.getClass().getSimpleName() + ":" + error.getMessage());
            log(Log.WARN, TAG, "SYSTEMUI Transitions controller surface unavailable: "
                    + error.getClass().getSimpleName() + ":" + error.getMessage());
        }

        log(Log.INFO, TAG, "SYSTEMUI Shell receiver tracing ready. Installed hooks="
                + installed + ". Hooks only observe calls; originals always run unchanged.");
    }

    private int installSystemUiRegistrationCandidates(String label, Class<?> root) {
        int installed = 0;
        for (Method method : collectHierarchyMethods(root)) {
            if (!isShellRegistrationCandidate(method)
                    || java.lang.reflect.Modifier.isAbstract(method.getModifiers())) {
                continue;
            }

            try {
                method.setAccessible(true);
                String hookId = "pixelanimations.systemui." + label + "-"
                        + method.getName() + "-" + method.getParameterCount() + "-"
                        + Integer.toHexString(method.toGenericString().hashCode());
                hook(method)
                        .setId(hookId)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            java.util.List<Object> args = chain.getArgs();
                            int callerPid = android.os.Binder.getCallingPid();
                            int callerUid = android.os.Binder.getCallingUid();
                            log(Log.INFO, TAG,
                                    "SYSTEMUI REGISTRATION_CANDIDATE_CALL source=" + label
                                            + " method=" + method.toGenericString()
                                            + " callerPid=" + callerPid
                                            + " callerUid=" + callerUid
                                            + " args=" + describeArguments(args));

                            for (Object arg : args) {
                                if (arg == null) continue;
                                String argType = arg.getClass().getName();
                                if (argType.contains("TransitionFilter")) {
                                    logTransitionFilter(arg, method.getName());
                                }
                                if (argType.contains("RemoteTransition")
                                        || argType.contains("IRemoteTransition")) {
                                    inspectRemoteTransition(arg, label + "." + method.getName());
                                }
                            }

                            Object result = chain.proceed();
                            log(Log.INFO, TAG,
                                    "SYSTEMUI REGISTRATION_CANDIDATE_RETURN source=" + label
                                            + " method=" + method.getName()
                                            + " resultClass=" + className(result));
                            if ("remote-handler".equals(label)) {
                                Object normal = safeField(chain.getThisObject(), "mFilters");
                                Object takeover = safeField(chain.getThisObject(), "mTakeoverFilters");
                                log(Log.INFO, TAG, "SYSTEMUI REMOTE_HANDLER_STATE method="
                                        + method.getName()
                                        + " normalFilterCount=" + collectionSize(normal)
                                        + " takeoverFilterCount=" + collectionSize(takeover));
                            }
                            return result;
                        });
                installed++;
                Log.i(TAG, "SYSTEMUI candidate hook installed source=" + label
                        + " method=" + method.toGenericString());
                log(Log.INFO, TAG, "SYSTEMUI candidate hook installed source=" + label
                        + " method=" + method.toGenericString());
                log(Log.INFO, TAG, "SYSTEMUI_HOOK_INSTALL_RESULT source=" + label
                        + " method=" + method.getName()
                        + " signature=" + method.toGenericString()
                        + " status=INSTALLED");
            } catch (Throwable error) {
                Log.w(TAG, "SYSTEMUI candidate hook failed source=" + label
                        + " method=" + method.toGenericString()
                        + " error=" + error.getClass().getSimpleName());
                log(Log.WARN, TAG, "SYSTEMUI candidate hook failed source=" + label
                        + " method=" + method.toGenericString()
                        + " error=" + error.getClass().getSimpleName());
                log(Log.ERROR, TAG, "SYSTEMUI_HOOK_INSTALL_RESULT source=" + label
                        + " method=" + method.getName()
                        + " signature=" + method.toGenericString()
                        + " status=FAILED error=" + error.getClass().getName()
                        + ":" + error.getMessage());
            }
        }

        log(Log.INFO, TAG, "SYSTEMUI registration candidate hooks installed source="
                + label + " count=" + installed);
        return installed;
    }

    private int installShellBinderTransactionTracing(Class<?> root) {
        int installed = 0;
        for (Method method : collectHierarchyMethods(root)) {
            if (!"onTransact".equals(method.getName())
                    || !method.getDeclaringClass().getName().contains("IShellTransitions")
                    || java.lang.reflect.Modifier.isAbstract(method.getModifiers())) {
                continue;
            }

            try {
                method.setAccessible(true);
                hook(method)
                        .setId("pixelanimations.systemui.shell-binder-on-transact-"
                                + method.getParameterCount())
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            java.util.List<Object> args = chain.getArgs();
                            Object data = args.size() > 1 ? args.get(1) : null;
                            Object code = args.size() > 0 ? args.get(0) : null;
                            Object flags = args.size() > 3 ? args.get(3) : null;
                            String descriptor = peekParcelInterfaceToken(data);
                            int transactionCode = code instanceof Number
                                    ? ((Number) code).intValue() : -1;
                            String transactionName = resolveBinderTransactionName(
                                    chain.getThisObject(), transactionCode);
                            int callerPid = android.os.Binder.getCallingPid();
                            int callerUid = android.os.Binder.getCallingUid();
                            Log.i(TAG, "SYSTEMUI SHELL_BINDER_TRANSACTION code=" + value(code)
                                    + " transactionName=" + transactionName
                                    + " flags=" + value(flags)
                                    + " descriptor=" + descriptor
                                    + " callerPid=" + callerPid
                                    + " callerUid=" + callerUid
                                    + " owner=" + method.getDeclaringClass().getName());
                            log(Log.INFO, TAG,
                                    "SYSTEMUI SHELL_BINDER_TRANSACTION code=" + value(code)
                                            + " transactionName=" + transactionName
                                            + " flags=" + value(flags)
                                            + " descriptor=" + descriptor
                                            + " callerPid=" + callerPid
                                            + " callerUid=" + callerUid
                                            + " owner=" + method.getDeclaringClass().getName());
                            return chain.proceed();
                        });
                installed++;
                log(Log.INFO, TAG, "SYSTEMUI binder transaction hook installed: "
                        + method.toGenericString());
                log(Log.INFO, TAG, "SYSTEMUI_HOOK_INSTALL_RESULT source=shell-binder"
                        + " method=onTransact signature=" + method.toGenericString()
                        + " status=INSTALLED");
            } catch (Throwable error) {
                log(Log.WARN, TAG, "SYSTEMUI binder transaction hook failed: "
                        + error.getClass().getSimpleName() + ":" + error.getMessage());
                log(Log.ERROR, TAG, "SYSTEMUI_HOOK_INSTALL_RESULT source=shell-binder"
                        + " method=onTransact signature=" + method.toGenericString()
                        + " status=FAILED error=" + error.getClass().getName()
                        + ":" + error.getMessage());
            }
        }
        log(Log.INFO, TAG,
                "SYSTEMUI binder transaction hooks installed=" + installed);
        return installed;
    }

    /*
     * Resolve Binder transaction names from the loaded SystemUI implementation.
     * Prefer the instance getTransactionName(int) override, then generated
     * getDefaultTransactionName(int), then reflected TRANSACTION_* constants.
     * No Parcel contents are consumed and no transition behavior is changed.
     */
    private static String resolveBinderTransactionName(Object binder, int code) {
        if (binder == null || code < 0) return "UNKNOWN";

        java.util.LinkedHashSet<Class<?>> candidateTypes = new java.util.LinkedHashSet<>();
        collectBinderTransactionTypes(
                binder.getClass(), candidateTypes, new java.util.HashSet<>(), 0);

        for (Class<?> type : candidateTypes) {
            for (Method candidate : type.getDeclaredMethods()) {
                if (!"getTransactionName".equals(candidate.getName())
                        || candidate.getParameterCount() != 1
                        || candidate.getParameterTypes()[0] != int.class) {
                    continue;
                }
                try {
                    candidate.setAccessible(true);
                    Object resolved;
                    if (java.lang.reflect.Modifier.isStatic(candidate.getModifiers())) {
                        resolved = candidate.invoke(null, code);
                    } else if (candidate.getDeclaringClass().isInstance(binder)) {
                        resolved = candidate.invoke(binder, code);
                    } else {
                        continue;
                    }
                    if (resolved instanceof String && !((String) resolved).isEmpty()) {
                        return (String) resolved;
                    }
                } catch (Throwable ignored) {
                    // Continue to generated Stub helpers/constants if hidden.
                }
            }
        }

        for (Class<?> type : candidateTypes) {
            for (Method candidate : type.getDeclaredMethods()) {
                if (!"getDefaultTransactionName".equals(candidate.getName())
                        || candidate.getParameterCount() != 1
                        || candidate.getParameterTypes()[0] != int.class
                        || !java.lang.reflect.Modifier.isStatic(candidate.getModifiers())) {
                    continue;
                }
                try {
                    candidate.setAccessible(true);
                    Object resolved = candidate.invoke(null, code);
                    if (resolved instanceof String && !((String) resolved).isEmpty()) {
                        return (String) resolved;
                    }
                } catch (Throwable ignored) {
                    // Continue to reflected transaction constants.
                }
            }
        }

        for (Class<?> type : candidateTypes) {
            for (Field field : type.getDeclaredFields()) {
                if (!field.getName().startsWith("TRANSACTION_")
                        || field.getType() != int.class
                        || !java.lang.reflect.Modifier.isStatic(field.getModifiers())) {
                    continue;
                }
                try {
                    field.setAccessible(true);
                    if (field.getInt(null) == code) {
                        return field.getName().substring("TRANSACTION_".length());
                    }
                } catch (Throwable ignored) {
                    // Keep searching other interface and Stub types.
                }
            }
        }
        return "UNKNOWN";
    }

    private static void collectBinderTransactionTypes(
            Class<?> type,
            java.util.Set<Class<?>> output,
            java.util.Set<Class<?>> visited,
            int depth) {
        if (type == null || depth > 6 || !visited.add(type)) return;
        output.add(type);

        collectBinderTransactionTypes(type.getSuperclass(), output, visited, depth + 1);
        for (Class<?> iface : type.getInterfaces()) {
            collectBinderTransactionTypes(iface, output, visited, depth + 1);
        }

        Class<?> enclosing = type.getEnclosingClass();
        if (enclosing != null) {
            collectBinderTransactionTypes(enclosing, output, visited, depth + 1);
            for (Class<?> nested : enclosing.getDeclaredClasses()) {
                String nestedName = nested.getName();
                if (nestedName.contains("Stub") || nestedName.contains("IShellTransitions")) {
                    collectBinderTransactionTypes(nested, output, visited, depth + 1);
                }
            }
        }
    }

    private static String peekParcelInterfaceToken(Object value) {
        if (!(value instanceof android.os.Parcel)) return "not-parcel";
        android.os.Parcel parcel = (android.os.Parcel) value;
        int position = -1;
        try {
            position = parcel.dataPosition();
            String token = parcel.readString();
            return token == null ? "null" : token;
        } catch (Throwable error) {
            return "unreadable:" + error.getClass().getSimpleName();
        } finally {
            if (position >= 0) {
                try {
                    parcel.setDataPosition(position);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static boolean isShellRegistrationCandidate(Method method) {
        String name = method.getName().toLowerCase(Locale.ROOT);
        if ((name.contains("register") || name.contains("unregister"))
                && name.contains("remote")) {
            return true;
        }

        for (Class<?> parameter : method.getParameterTypes()) {
            String type = parameter.getName();
            if (type.contains("RemoteTransition")
                    || type.contains("IRemoteTransition")
                    || type.contains("TransitionFilter")) {
                return true;
            }
        }
        String result = method.getReturnType().getName();
        return result.contains("RemoteTransition")
                || result.contains("IRemoteTransition")
                || result.contains("TransitionFilter");
    }

    private void logSystemUiClassSurface(
            String label, Class<?> root, boolean includeAllShellMethods) {
        StringBuilder hierarchy = new StringBuilder();
        StringBuilder interfaces = new StringBuilder();
        StringBuilder methodsText = new StringBuilder();
        StringBuilder fieldsText = new StringBuilder();
        java.util.Set<Class<?>> seenInterfaces = new java.util.HashSet<>();
        int methodCount = 0;
        int fieldCount = 0;

        for (Class<?> type = root; type != null; type = type.getSuperclass()) {
            if (hierarchy.length() > 0) hierarchy.append(" -> ");
            hierarchy.append(type.getName());
            appendInterfaceTree(type, seenInterfaces, interfaces);

            for (Field field : type.getDeclaredFields()) {
                String fieldName = field.getName();
                String fieldType = field.getType().getName();
                String lower = (fieldName + " " + fieldType).toLowerCase(Locale.ROOT);
                if (!lower.contains("remote") && !lower.contains("transition")
                        && !lower.contains("filter") && !fieldName.startsWith("TRANSACTION_")
                        && !"DESCRIPTOR".equals(fieldName)) {
                    continue;
                }
                if (fieldsText.length() > 0) fieldsText.append(" | ");
                fieldsText.append(type.getName()).append("#")
                        .append(fieldName).append(":").append(fieldType);
                if (java.lang.reflect.Modifier.isStatic(field.getModifiers())
                        && (fieldName.startsWith("TRANSACTION_")
                                || "DESCRIPTOR".equals(fieldName))) {
                    try {
                        field.setAccessible(true);
                        fieldsText.append("=").append(value(field.get(null)));
                    } catch (Throwable ignored) {
                    }
                }
                fieldCount++;
                if (fieldsText.length() > 6500) {
                    fieldsText.append(" | ...truncated");
                    break;
                }
            }
        }

        for (Method method : collectHierarchyMethods(root)) {
            String owner = method.getDeclaringClass().getName();
            boolean shellOwner = owner.startsWith("com.android.wm.shell.transition")
                    || owner.contains("IShellTransitions");
            if (!isShellRegistrationCandidate(method)
                    && !(includeAllShellMethods && shellOwner)) {
                continue;
            }
            if (methodsText.length() > 0) methodsText.append(" | ");
            methodsText.append(method.toGenericString());
            methodCount++;
            if (methodsText.length() > 8500 || methodCount >= 100) {
                methodsText.append(" | ...truncated");
                break;
            }
        }

        String message = "SYSTEMUI DEEP_SURFACE label=" + label
                + " root=" + root.getName()
                + " loader=" + String.valueOf(root.getClassLoader())
                + " hierarchy=[" + hierarchy + "]"
                + " interfaces=[" + interfaces + "]"
                + " relevantMethods(" + methodCount + ")=[" + methodsText + "]"
                + " relevantFields(" + fieldCount + ")=[" + fieldsText + "]";
        Log.i(TAG, message);
        log(Log.INFO, TAG, message);
    }

    private static void appendInterfaceTree(
            Class<?> type, java.util.Set<Class<?>> seen, StringBuilder output) {
        for (Class<?> iface : type.getInterfaces()) {
            if (!seen.add(iface)) continue;
            if (output.length() > 0) output.append(" | ");
            output.append(iface.getName());
            appendInterfaceTree(iface, seen, output);
        }
    }

    private static java.util.List<Method> collectHierarchyMethods(Class<?> root) {
        java.util.LinkedHashMap<String, Method> methods = new java.util.LinkedHashMap<>();
        java.util.Set<Class<?>> visitedInterfaces = new java.util.HashSet<>();
        for (Class<?> type = root; type != null; type = type.getSuperclass()) {
            for (Method method : type.getDeclaredMethods()) {
                putMethod(methods, method);
            }
            collectInterfaceMethods(type.getInterfaces(), visitedInterfaces, methods);
        }
        // Include public inherited methods that may be supplied by interface or base classes.
        for (Method method : root.getMethods()) {
            putMethod(methods, method);
        }
        return new java.util.ArrayList<>(methods.values());
    }

    private static void collectInterfaceMethods(
            Class<?>[] interfaces,
            java.util.Set<Class<?>> visited,
            java.util.Map<String, Method> output) {
        for (Class<?> iface : interfaces) {
            if (!visited.add(iface)) continue;
            for (Method method : iface.getDeclaredMethods()) {
                putMethod(output, method);
            }
            collectInterfaceMethods(iface.getInterfaces(), visited, output);
        }
    }

    private static void putMethod(
            java.util.Map<String, Method> output, Method method) {
        StringBuilder key = new StringBuilder(method.getName()).append('(');
        for (Class<?> parameter : method.getParameterTypes()) {
            key.append(parameter.getName()).append(';');
        }
        key.append(')').append(method.getReturnType().getName());
        output.putIfAbsent(key.toString(), method);
    }

    private void logSystemUiMethodInventory(
            String label, Class<?> root, java.util.List<Method> methods) {
        StringBuilder inventory = new StringBuilder();
        for (Method method : methods) {
            String name = method.getName().toLowerCase(Locale.ROOT);
            if (!name.contains("remote") && !name.contains("transition")
                    && !name.contains("filter")) continue;
            if (inventory.length() > 0) inventory.append(" | ");
            inventory.append(method.toGenericString());
            if (inventory.length() > 7000) {
                inventory.append(" | ...truncated");
                break;
            }
        }
        String message = "SYSTEMUI CLASS_INVENTORY label=" + label
                + " class=" + root.getName()
                + " loader=" + String.valueOf(root.getClassLoader())
                + " methods=[" + inventory + "]";
        Log.i(TAG, message);
        log(Log.INFO, TAG, message);
    }

    private void logTransitionFilter(Object filter, String operation) {
        if (filter == null) {
            log(Log.INFO, TAG, "SYSTEMUI TRANSITION_FILTER operation=" + operation + " value=null");
            return;
        }
        Object requirements = safeField(filter, "mRequirements");
        log(Log.INFO, TAG, "SYSTEMUI TRANSITION_FILTER operation=" + operation
                + " class=" + filter.getClass().getName()
                + " fields={" + describeSimpleFields(filter, 16) + "}"
                + " requirements=" + describeCollectionItems(requirements, 8));
    }

    private static String describeSimpleFields(Object owner, int limit) {
        if (owner == null) return "null";
        StringBuilder out = new StringBuilder();
        int count = 0;
        for (Class<?> type = owner.getClass(); type != null && count < limit;
                type = type.getSuperclass()) {
            for (Field field : type.getDeclaredFields()) {
                if (count >= limit || field.isSynthetic()) continue;
                try {
                    field.setAccessible(true);
                    Object v = field.get(owner);
                    if (v == null || v instanceof String || v instanceof Number
                            || v instanceof Boolean || v instanceof Character
                            || v.getClass().isEnum()) {
                        if (out.length() > 0) out.append(", ");
                        out.append(field.getName()).append('=').append(value(v));
                        count++;
                    } else if (v.getClass().isArray()) {
                        if (out.length() > 0) out.append(", ");
                        out.append(field.getName()).append("=array(")
                                .append(Array.getLength(v)).append(")");
                        count++;
                    } else if (v instanceof java.util.Collection) {
                        if (out.length() > 0) out.append(", ");
                        out.append(field.getName()).append("=collection(")
                                .append(((java.util.Collection<?>) v).size()).append(")");
                        count++;
                    } else if (v instanceof Map) {
                        if (out.length() > 0) out.append(", ");
                        out.append(field.getName()).append("=map(")
                                .append(((Map<?, ?>) v).size()).append(")");
                        count++;
                    } else {
                        if (out.length() > 0) out.append(", ");
                        out.append(field.getName()).append("=").append(className(v));
                        count++;
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        return out.toString();
    }

    private static String describeCollectionItems(Object collection, int limit) {
        if (collection == null) return "null";
        if (!(collection instanceof Iterable)) {
            return className(collection) + "(" + collectionSize(collection) + ")";
        }
        StringBuilder out = new StringBuilder("[");
        int count = 0;
        for (Object item : (Iterable<?>) collection) {
            if (count >= limit) {
                out.append(", ...");
                break;
            }
            if (count > 0) out.append("; ");
            out.append(className(item)).append("{")
                    .append(describeSimpleFields(item, 12)).append("}");
            count++;
        }
        return out.append("]").toString();
    }

    private static int collectionSize(Object collection) {
        if (collection instanceof java.util.Collection) {
            return ((java.util.Collection<?>) collection).size();
        }
        if (collection instanceof Map) return ((Map<?, ?>) collection).size();
        return -1;
    }

    /*
     * Pixel Launcher gates its transition registration on
     * CONTROL_REMOTE_APP_TRANSITION_ANIMATIONS and uses two distinct mechanisms:
     * Activity remote animations and Shell remote transitions via SystemUiProxy.
     * Trace the launcher-side call sites so a permission check is never mistaken
     * for a successful registration.
     */
    private void installPixelRegistrationTracing(ClassLoader classLoader) {
        int installed = 0;
        try {
            Class<?> managerClass = Class.forName(
                    TRANSITION_MANAGER, false, classLoader);
            String[] managerMethods = {
                "hasControlRemoteAppTransitionPermission",
                "registerRemoteAnimations",
                "unregisterRemoteAnimations",
                "registerRemoteTransitions",
                "unregisterRemoteTransitions"
            };

            for (Method method : managerClass.getDeclaredMethods()) {
                boolean watched = false;
                for (String name : managerMethods) {
                    if (name.equals(method.getName())) {
                        watched = true;
                        break;
                    }
                }
                if (!watched) continue;

                method.setAccessible(true);
                String methodName = method.getName();
                String hookId = "pixelanimations.pixel.registration.manager-"
                        + methodName + "-" + method.getParameterCount() + "-"
                        + Integer.toHexString(method.toGenericString().hashCode());
                hook(method)
                        .setId(hookId)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            log(Log.INFO, TAG,
                                    "PIXEL_REF REGISTRATION_API_CALL owner="
                                            + method.getDeclaringClass().getName()
                                            + " method=" + method.toGenericString()
                                            + " args=" + describeArguments(chain.getArgs()));
                            Object result = chain.proceed();
                            if ("hasControlRemoteAppTransitionPermission".equals(methodName)) {
                                log(Log.INFO, TAG,
                                        "PIXEL_REF REGISTRATION_PERMISSION_GATE result="
                                                + value(result));
                            }
                            return result;
                        });
                installed++;
                log(Log.INFO, TAG,
                        "PIXEL_REF registration hook installed: "
                                + method.toGenericString());
            }
        } catch (Throwable error) {
            log(Log.ERROR, TAG,
                    "PIXEL_REF registration manager hooks failed", error);
        }

        try {
            Class<?> systemUiProxyClass = Class.forName(
                    "com.android.quickstep.SystemUiProxy", false, classLoader);
            for (Method method : systemUiProxyClass.getDeclaredMethods()) {
                String name = method.getName();
                if (!"registerRemoteTransition".equals(name)
                        && !"unregisterRemoteTransition".equals(name)) {
                    continue;
                }

                method.setAccessible(true);
                String hookId = "pixelanimations.pixel.registration.systemui-proxy-"
                        + name + "-" + method.getParameterCount() + "-"
                        + Integer.toHexString(method.toGenericString().hashCode());
                hook(method)
                        .setId(hookId)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            log(Log.INFO, TAG,
                                    "PIXEL_REF SYSTEM_UI_PROXY_CALL method="
                                            + method.toGenericString()
                                            + " args=" + describeArguments(chain.getArgs())
                                            + " shellTransitionsFieldPresent="
                                            + (safeField(chain.getThisObject(),
                                                    "mShellTransitions") != null));
                            if (chain.getArgs().size() > 0) {
                                inspectRemoteTransition(chain.getArg(0),
                                        "SystemUiProxy." + name);
                            }
                            return chain.proceed();
                        });
                installed++;
                log(Log.INFO, TAG,
                        "PIXEL_REF SystemUiProxy hook installed: "
                                + method.toGenericString());
            }
        } catch (Throwable error) {
            log(Log.WARN, TAG,
                    "PIXEL_REF SystemUiProxy tracing unavailable: "
                            + error.getClass().getSimpleName() + ":"
                            + error.getMessage());
        }

        log(Log.INFO, TAG,
                "PIXEL_REF registration tracing ready. Installed hooks=" + installed
                        + ". Registration behavior remains unchanged.");
    }

    /*
     * Build 21 registration-object inspection. These routines are deliberately
     * observational: they read framework fields/getters and log class/primitive
     * metadata only. They never call animation callbacks or mutate registration data.
     */
    private void inspectRemoteAnimationDefinition(
            Object definition, int callerPid, int callerUid) {
        if (definition == null) {
            log(Log.INFO, TAG, "REG_OBJECT LEGACY_DEFINITION null callerPid="
                    + callerPid + " callerUid=" + callerUid);
            return;
        }
        Object map = safeField(definition, "mTransitionAnimationMap");
        log(Log.INFO, TAG, "REG_OBJECT LEGACY_DEFINITION class="
                + definition.getClass().getName()
                + " mapClass=" + className(map)
                + " callerPid=" + callerPid + " callerUid=" + callerUid);
        if (map == null) return;
        try {
            Method sizeMethod = map.getClass().getMethod("size");
            Method keyAtMethod = map.getClass().getMethod("keyAt", int.class);
            Method valueAtMethod = map.getClass().getMethod("valueAt", int.class);
            int size = ((Number) sizeMethod.invoke(map)).intValue();
            for (int i = 0; i < size; i++) {
                Object key = keyAtMethod.invoke(map, i);
                Object entry = valueAtMethod.invoke(map, i);
                Object adapter = safeField(entry, "adapter");
                Object filter = safeField(entry, "activityTypeFilter");
                Object runner = invokeNoArg(adapter, "getRunner");
                Object duration = invokeNoArg(adapter, "getDuration");
                Object delay = invokeNoArg(adapter, "getStatusBarTransitionDelay");
                if (duration == null) duration = safeField(adapter, "mDuration");
                if (delay == null) delay = safeField(adapter, "mStatusBarTransitionDelay");
                if (runner == null) runner = safeField(adapter, "mRunner");
                log(Log.INFO, TAG, "REG_OBJECT LEGACY_ENTRY index=" + i
                        + " transitionId=" + value(key)
                        + " activityTypeFilter=" + value(filter)
                        + " adapterClass=" + className(adapter)
                        + " runnerClass=" + className(runner)
                        + " durationMs=" + value(duration)
                        + " statusBarDelayMs=" + value(delay));
            }
        } catch (Throwable error) {
            log(Log.WARN, TAG, "REG_OBJECT LEGACY_MAP_INSPECTION_FAILED mapClass="
                    + map.getClass().getName() + " error="
                    + error.getClass().getSimpleName() + ":" + error.getMessage());
        }
    }

    private void inspectRemoteTransition(Object transition, String source) {
        if (transition == null) {
            log(Log.INFO, TAG, "REG_OBJECT REMOTE_TRANSITION source=" + source + " value=null");
            return;
        }
        Class<?> type = transition.getClass();
        StringBuilder fields = new StringBuilder();
        String[] interesting = {
            "mRemoteTransition", "mAppThread", "mDebugName",
            "mIsDeathHandlerSet", "mRemoteTransitionWrapper"
        };
        for (String fieldName : interesting) {
            Object fieldValue = safeField(transition, fieldName);
            if (fields.length() > 0) fields.append(' ');
            fields.append(fieldName).append('=');
            if (fieldValue == null) {
                fields.append("null");
            } else if (fieldValue instanceof String || fieldValue instanceof Number
                    || fieldValue instanceof Boolean) {
                fields.append(value(fieldValue));
            } else {
                fields.append(className(fieldValue));
            }
        }
        log(Log.INFO, TAG, "REG_OBJECT REMOTE_TRANSITION source=" + source
                + " class=" + type.getName() + " fields=[" + fields + "]");
    }

    private static Object invokeNoArg(Object owner, String methodName) {
        if (owner == null) return null;
        try {
            Method method = owner.getClass().getMethod(methodName);
            method.setAccessible(true);
            return method.invoke(owner);
        } catch (Throwable ignored) {
            try {
                Class<?> type = owner.getClass();
                while (type != null) {
                    try {
                        Method method = type.getDeclaredMethod(methodName);
                        method.setAccessible(true);
                        return method.invoke(owner);
                    } catch (NoSuchMethodException missing) {
                        type = type.getSuperclass();
                    }
                }
            } catch (Throwable ignoredAgain) {
            }
        }
        return null;
    }

    private static String className(Object object) {
        return object == null ? "null" : object.getClass().getName();
    }

    private void logLaunchRequest(Object manager, Object view, Object item) {
        String viewName = view == null ? "null" : view.getClass().getName();
        String tagName = "null";
        String size = "unknown";
        if (view instanceof View) {
            View launchView = (View) view;
            Object tag = launchView.getTag();
            tagName = tag == null ? "null" : tag.getClass().getName();
            size = launchView.getWidth() + "x" + launchView.getHeight();
        }
        String itemName = item == null ? "null" : item.getClass().getName();
        Object itemType = safeField(item, "itemType");
        Object animationType = safeField(item, "animationType");

        log(Log.INFO, TAG,
                "PIXEL_REF LAUNCH_REQUEST view=" + viewName
                        + " viewSize=" + size
                        + " viewTag=" + tagName
                        + " item=" + itemName
                        + " itemType=" + value(itemType)
                        + " animationType=" + value(animationType));

        logInterpolator(manager, "mOpeningInterpolator");
        logInterpolator(manager, "mOpeningXInterpolator");
        logScalarManagerField(manager, "mIsAppLaunchBlurEnabled");
        logScalarManagerField(manager, "mMaxBlurRadius");
        logScalarManagerField(manager, "mMaxShadowRadius");
    }

    private void logInterpolator(Object owner, String fieldName) {
        Object value = safeField(owner, fieldName);
        if (!(value instanceof Interpolator)) {
            log(Log.INFO, TAG, "PIXEL_REF INTERPOLATOR " + fieldName
                    + " class=" + (value == null ? "null" : value.getClass().getName()));
            return;
        }

        Interpolator interpolator = (Interpolator) value;
        float[] samples = {0f, 0.1f, 0.2f, 0.3f, 0.4f, 0.5f,
                0.6f, 0.7f, 0.8f, 0.9f, 1f};
        StringBuilder trace = new StringBuilder();
        for (float x : samples) {
            if (trace.length() > 0) trace.append(' ');
            try {
                trace.append(String.format(Locale.US, "%.1f:%.4f",
                        x, interpolator.getInterpolation(x)));
            } catch (Throwable error) {
                trace.append(String.format(Locale.US, "%.1f:error", x));
            }
        }
        log(Log.INFO, TAG,
                "PIXEL_REF INTERPOLATOR " + fieldName
                        + " class=" + interpolator.getClass().getName()
                        + " samples=[" + trace + "]");
    }

    private void logScalarManagerField(Object manager, String fieldName) {
        Object value = safeField(manager, fieldName);
        if (value != null) {
            log(Log.INFO, TAG, "PIXEL_REF MANAGER " + fieldName + "=" + value);
        }
    }

    private void logRemoteAnimationStart(Object runner, java.util.List<Object> args) {
        Object view = safeField(runner, "mV");
        Object manager = safeField(runner, "this$0");
        String viewClass = view == null ? "null" : view.getClass().getName();
        Object transit = args.size() > 0 ? args.get(0) : null;

        log(Log.INFO, TAG,
                "PIXEL_REF APP_LAUNCH_ANIMATION_START transit=" + value(transit)
                        + " sourceView=" + viewClass
                        + " sourceTag=" + value(view instanceof View
                                ? (((View) view).getTag() == null
                                    ? null : ((View) view).getTag().getClass().getName())
                                : null));
        if (args.size() > 1) logTargets("opening", args.get(1));
        if (args.size() > 2) logTargets("wallpaper", args.get(2));
        if (args.size() > 3) logTargets("nonApp", args.get(3));
        logScalarManagerField(manager, "mIsAppLaunchBlurEnabled");
    }

    private void logTargets(String label, Object targets) {
        if (targets == null || !targets.getClass().isArray()) {
            log(Log.INFO, TAG, "PIXEL_REF TARGETS " + label + "=none");
            return;
        }

        int length = Array.getLength(targets);
        StringBuilder result = new StringBuilder();
        result.append("PIXEL_REF TARGETS ").append(label).append(" count=").append(length);
        for (int i = 0; i < length; i++) {
            Object target = Array.get(targets, i);
            Object mode = safeField(target, "mode");
            Object taskId = safeField(target, "taskId");
            Object taskInfo = safeField(target, "taskInfo");
            Object topActivity = safeField(taskInfo, "topActivity");
            Object baseActivity = safeField(taskInfo, "baseActivity");
            Object bounds = safeField(target, "screenSpaceBounds");
            result.append(" [").append(i)
                    .append(" mode=").append(value(mode))
                    .append(" taskId=").append(value(taskId))
                    .append(" top=").append(value(topActivity))
                    .append(" base=").append(value(baseActivity))
                    .append(" bounds=").append(value(bounds))
                    .append(']');
        }
        log(Log.INFO, TAG, result.toString());
    }

    private void logIconOpenFrame(Object listener, float progress, boolean initOnly) {
        int bucket = progressBucket(progress);
        if (!shouldSample(OPEN_FRAME_BUCKETS, listener, bucket)) return;

        StringBuilder values = new StringBuilder();
        for (String property : OPEN_FLOAT_PROPERTIES) {
            Object current = safeField(safeField(listener, property), "value");
            if (current instanceof Number) {
                if (values.length() > 0) values.append(' ');
                values.append(property).append('=')
                        .append(String.format(Locale.US, "%.3f",
                                ((Number) current).floatValue()));
            }
        }
        log(Log.INFO, TAG,
                "PIXEL_REF ICON_OPEN_FRAME p=" + format(progress)
                        + " initOnly=" + initOnly + " " + values);
    }

    private void logIconCloseFrame(Object listener, RectF rect, float progress) {
        int bucket = progressBucket(progress);
        if (!shouldSample(CLOSE_FRAME_BUCKETS, listener, bucket)) return;

        Object radius = safeField(listener, "windowCornerRadius");
        Object alphaEnd = safeField(listener, "alphaEndProgress");
        log(Log.INFO, TAG,
                "PIXEL_REF ICON_CLOSE_FRAME p=" + format(progress)
                        + " rect=" + rect
                        + " cornerRadius=" + value(radius)
                        + " alphaEndProgress=" + value(alphaEnd));
    }

    private void logBackProgress(Object controller, float progress) {
        int bucket = progressBucket(progress);
        if (!shouldSample(BACK_FRAME_BUCKETS, controller, bucket)) return;

        Object rect = safeField(controller, "mCurrentRect");
        Object blur = safeField(controller, "mLastBlurRadius");
        Object scrim = safeField(controller, "mScrimAlpha");
        Object startRadius = safeField(controller, "mWindowScaleStartCornerRadius");
        Object endRadius = safeField(controller, "mWindowScaleEndCornerRadius");
        log(Log.INFO, TAG,
                "PIXEL_REF BACK_GESTURE_FRAME p=" + format(progress)
                        + " rect=" + value(rect)
                        + " blur=" + value(blur)
                        + " scrim=" + value(scrim)
                        + " startRadius=" + value(startRadius)
                        + " endRadius=" + value(endRadius));
    }

    private static int progressBucket(float progress) {
        if (Float.isNaN(progress) || Float.isInfinite(progress)) return -1;
        return Math.max(0, Math.min(10, (int) (progress * 10f)));
    }

    private static boolean shouldSample(
            Map<Object, Integer> buckets, Object owner, int bucket) {
        if (owner == null || bucket < 0) return false;
        synchronized (buckets) {
            Integer previous = buckets.get(owner);
            if (previous != null && previous == bucket) return false;
            buckets.put(owner, bucket);
            return true;
        }
    }

    private static String format(float value) {
        return String.format(Locale.US, "%.3f", value);
    }

    private static String value(Object value) {
        return value == null ? "null" : String.valueOf(value);
    }

    private static Object safeField(Object owner, String name) {
        if (owner == null) return null;
        try {
            Class<?> type = owner.getClass();
            while (type != null) {
                try {
                    Field field = type.getDeclaredField(name);
                    field.setAccessible(true);
                    return field.get(owner);
                } catch (NoSuchFieldException ignored) {
                    type = type.getSuperclass();
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static Method findMethod(Class<?> owner, String name, int parameterCount)
            throws NoSuchMethodException {
        for (Method method : owner.getDeclaredMethods()) {
            if (method.getName().equals(name)
                    && method.getParameterTypes().length == parameterCount) {
                method.setAccessible(true);
                return method;
            }
        }
        throw new NoSuchMethodException(
                owner.getName() + "." + name + " with " + parameterCount + " parameters");
    }
}
