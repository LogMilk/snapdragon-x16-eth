package com.logmilk.lteswitch.xposed;

import com.logmilk.lteswitch.xposed.bridge.XLog;

import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam;
import io.github.libxposed.api.XposedModuleInterface.PackageLoadedParam;
import io.github.libxposed.api.XposedModuleInterface.SystemServerStartingParam;

/**
 * LSPosed entry point for native cellular integration (libxposed API 102).
 *
 * <p>Entry class is declared in {@code META-INF/xposed/java_init.list}; the scope comes from
 * {@code META-INF/xposed/scope.list}. Compared with the legacy API there is no
 * {@code IXposedHookLoadPackage}: the framework instantiates this class and calls
 * {@link #onSystemServerStarting} for system_server and {@link #onPackageLoaded} for each regular
 * process of the scoped packages.</p>
 */
public final class HookEntry extends XposedModule {

    public HookEntry() {
    }

    @Override
    public void onModuleLoaded(ModuleLoadedParam param) {
        XLog.attach(this);
        XLog.i("module loaded: process=" + param.getProcessName()
                + " systemServer=" + param.isSystemServer()
                + " api=" + getApiVersion()
                + " framework=" + getFrameworkName() + " " + getFrameworkVersion());
    }

    @Override
    public void onSystemServerStarting(SystemServerStartingParam param) {
        try {
            XLog.i("loaded in system_server");
            SystemServerHook.init(this, param.getClassLoader());
        } catch (Throwable t) {
            XLog.e("system_server hook init failed", t);
        }
    }

    @Override
    public void onPackageLoaded(PackageLoadedParam param) {
        if (!param.isFirstPackage()) return;
        String pkg = param.getPackageName();
        ClassLoader cl = param.getDefaultClassLoader();
        try {
            if ("com.android.phone".equals(pkg)) {
                XLog.i("loaded in com.android.phone");
                PhoneHook.init(this, cl);
            } else if ("com.android.systemui".equals(pkg)) {
                XLog.i("loaded in SystemUI");
                SystemUiHook.init(this, cl);
            }
        } catch (Throwable t) {
            XLog.e("package hook init failed for " + pkg, t);
        }
    }
}
