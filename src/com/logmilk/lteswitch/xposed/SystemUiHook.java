package com.logmilk.lteswitch.xposed;

import android.telephony.TelephonyManager;

import com.logmilk.lteswitch.xposed.bridge.HookParam;
import com.logmilk.lteswitch.xposed.bridge.Hooks;
import com.logmilk.lteswitch.xposed.bridge.MethodHook;
import com.logmilk.lteswitch.xposed.bridge.Reflect;
import com.logmilk.lteswitch.xposed.bridge.XLog;

import io.github.libxposed.api.XposedModule;

/**
 * Hooks BlissSystemUI (NetworkControllerImpl, TelephonyManager, DataUsageController)
 * so mobile signal icons and the native mobile-data toggle appear even when
 * ro.radio.noril=yes and FEATURE_TELEPHONY is absent.
 *
 * <p>Ported to libxposed API 102: entry is {@code onPackageLoaded} for
 * {@code com.android.systemui}.</p>
 */
public final class SystemUiHook {
    private static XposedModule module;

    private SystemUiHook() {}

    public static void init(XposedModule m, ClassLoader cl) {
        module = m;
        Hooks.hookAllMethods(module, TelephonyManager.class, "isDataCapable", new MethodHook() {
            @Override
            protected void after(HookParam param) {
                param.setResult(true);
            }
        });

        Class<?> ducCls = Reflect.findClassIfExists(
                "com.android.settingslib.net.DataUsageController", cl);
        if (ducCls != null) {
            Hooks.hookAllMethods(module, ducCls, "isMobileDataSupported", new MethodHook() {
                @Override
                protected void after(HookParam param) {
                    param.setResult(true);
                }
            });
        }

        Class<?> ncCls = Reflect.findClassIfExists(
                "com.android.systemui.statusbar.connectivity.NetworkControllerImpl", cl);
        if (ncCls == null) {
            XLog.i("NetworkControllerImpl not found");
            return;
        }

        Hooks.hookAllMethods(module, ncCls, "hasMobileDataFeature", new MethodHook() {
            @Override
            protected void after(HookParam param) {
                param.setResult(true);
            }
        });

        Hooks.hookAllConstructors(module, ncCls, new MethodHook() {
            @Override
            protected void after(HookParam param) {
                try {
                    Reflect.setBooleanField(param.thisObject, "mHasMobileDataFeature", true);
                    Reflect.callMethod(param.thisObject, "updateMobileControllers");
                    XLog.i("SystemUI mHasMobileDataFeature enabled");
                } catch (Throwable t) {
                    XLog.e("SystemUI init err: " + t, t);
                }
            }
        });

        Class<?> mobileController = Reflect.findClassIfExists(
                "com.android.systemui.statusbar.connectivity.MobileSignalController", cl);
        if (mobileController != null) {
            Hooks.hookAllMethods(module, mobileController, "notifyListenersIfNecessary", new MethodHook() {
                @Override
                protected void before(HookParam param) {
                    fixMobileState(cl, param.thisObject);
                }
            });
            MethodHook afterFix = new MethodHook() {
                @Override
                protected void after(HookParam param) {
                    fixMobileState(cl, param.thisObject);
                }
            };
            Hooks.hookAllMethods(module, mobileController, "updateNetworkName", afterFix);
            Hooks.hookAllMethods(module, mobileController, "updateTelephony", afterFix);
        }
    }

    private static void fixMobileState(ClassLoader cl, Object msc) {
        try {
            if (getSubId(msc) != 1) return;
            String operator = TelephonyStateBuilder.getProp(
                    cl, TelephonyStateBuilder.PROP_OP, "CT");
            if (operator == null || operator.isEmpty()) operator = "CT";
            Object state = Reflect.getObjectField(msc, "mCurrentState");
            if (state != null) {
                Reflect.setObjectField(state, "networkName", operator);
                Reflect.setObjectField(state, "networkNameData", operator);
                int rsrp = TelephonyStateBuilder.parseIntOr(
                        TelephonyStateBuilder.getProp(cl, TelephonyStateBuilder.PROP_RSRP, "-95"), -95);
                try { Reflect.setIntField(state, "rssi", rsrp); } catch (Throwable ignored) {}
                try {
                    Object ss = Reflect.getObjectField(state, "serviceState");
                    if (ss != null) {
                        Reflect.setObjectField(ss, "mOperatorAlphaLong", operator);
                        Reflect.setObjectField(ss, "mOperatorAlphaShort", operator);
                        Reflect.setObjectField(ss, "mOperatorAlphaLongRaw", operator);
                        Reflect.setObjectField(ss, "mOperatorAlphaShortRaw", operator);
                    }
                } catch (Throwable ignored) {}
            }
        } catch (Throwable t) {
            XLog.e("SystemUI network-name fix failed: " + t, t);
        }
    }

    private static int getSubId(Object msc) {
        try {
            Object subInfo = Reflect.getObjectField(msc, "mSubscriptionInfo");
            if (subInfo != null) {
                return (Integer) Reflect.callMethod(subInfo, "getSubscriptionId");
            }
        } catch (Throwable ignored) {}
        try {
            return Reflect.getIntField(msc, "mSubId");
        } catch (Throwable ignored) {}
        return -1;
    }
}
