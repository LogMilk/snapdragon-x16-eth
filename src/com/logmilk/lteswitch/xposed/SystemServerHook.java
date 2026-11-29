package com.logmilk.lteswitch.xposed;

import android.content.Context;
import android.content.Intent;
import android.net.LinkProperties;
import android.net.NetworkCapabilities;
import android.net.NetworkSpecifier;
import android.os.Binder;
import android.os.UserHandle;
import android.telephony.ServiceState;
import android.telephony.SubscriptionManager;
import android.telephony.TelephonyManager;
import android.telephony.data.ApnSetting;
import android.util.Log;

import com.logmilk.lteswitch.xposed.bridge.HookParam;
import com.logmilk.lteswitch.xposed.bridge.Hooks;
import com.logmilk.lteswitch.xposed.bridge.MethodHook;
import com.logmilk.lteswitch.xposed.bridge.Reflect;
import com.logmilk.lteswitch.xposed.bridge.XLog;

import java.io.File;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import io.github.libxposed.api.XposedModule;

/**
 * Hooks ConnectivityService / EthernetNetworkFactory in system_server so that
 * the Snapdragon X16 cdc_ncm interface is registered as TRANSPORT_CELLULAR
 * (metered, score 50 < Wi-Fi 60) instead of TRANSPORT_ETHERNET.
 *
 * <p>Ported to libxposed API 102: entry is {@code onSystemServerStarting}, which supplies the
 * system server class loader.</p>
 */
public final class SystemServerHook {
    private static final String PROP_IFACE = "sys.lteswitch.iface";
    private static final String PROP_HOOK = "sys.lteswitch.hook";
    private static final String PROP_ACTIVE = "sys.lteswitch.active";
    private static final String PROP_RSRP = "sys.lteswitch.rsrp";
    private static final String PROP_RSRQ = "sys.lteswitch.rsrq";
    private static final String PROP_SNR = "sys.lteswitch.snr";
    private static final String PROP_OP = "sys.lteswitch.operator";
    private static final String PROP_PLMN = "sys.lteswitch.plmn";
    private static final int CELLULAR_SCORE = 50;
    private static final int FAKE_PHONE_ID = 0;
    private static final int FAKE_SUB_ID = 1;

    private static XposedModule module;
    private static ClassLoader sysClassLoader;
    private static volatile Object telephonyRegistry;
    private static volatile boolean pollerStarted = false;
    private static String lastStateKey = "";
    private static final Set<ClassLoader> hookedLoaders =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));

    private SystemServerHook() {}

    public static void init(XposedModule m, ClassLoader sysCl) {
        module = m;
        sysClassLoader = sysCl;
        try {
            Class<?> sp = Reflect.findClassIfExists("android.os.SystemProperties", sysCl);
            if (sp != null) {
                Reflect.callStaticMethod(sp, "set", PROP_HOOK, "1");
            }
        } catch (Throwable t) {
            XLog.e("setprop failed", t);
        }

        hookNetworkAgent(sysCl);
        hookTelephonyRegistry(sysCl);

        Class<?> ssm = Reflect.findClassIfExists("com.android.server.SystemServiceManager", sysCl);
        if (ssm == null) {
            XLog.i("SystemServiceManager not found");
            return;
        }

        Hooks.hookAllMethods(module, ssm, "startService", new MethodHook() {
            @Override
            protected void after(HookParam param) {
                if (param.args == null || param.args.length == 0 || !(param.args[0] instanceof Class<?>)) {
                    return;
                }
                Class<?> svcClass = (Class<?>) param.args[0];
                ClassLoader svcCl = svcClass.getClassLoader();
                if (svcCl == null || hookedLoaders.contains(svcCl)) return;
                if (Reflect.findClassIfExists(
                        "com.android.server.ethernet.EthernetNetworkFactory$NetworkInterfaceState", svcCl) != null) {
                    if (hookedLoaders.add(svcCl)) {
                        XLog.i("found Ethernet ClassLoader via " + svcClass.getName());
                        hookEthernet(svcCl);
                    }
                }
            }
        });
    }

    private static void hookNetworkAgent(ClassLoader cl) {
        Class<?> naClass = Reflect.findClassIfExists("android.net.NetworkAgent", cl);
        if (naClass == null) {
            XLog.i("android.net.NetworkAgent not found");
            return;
        }
        Hooks.hookAllConstructors(module, naClass, new MethodHook() {
            @Override
            protected void before(HookParam param) {
                if (param.args == null || param.args.length < 6) return;
                if (!"EthernetNetworkAgent".equals(param.args[2])) return;
                if (!(param.args[3] instanceof NetworkCapabilities)
                        || !(param.args[4] instanceof LinkProperties)) {
                    return;
                }
                NetworkCapabilities nc = (NetworkCapabilities) param.args[3];
                if (nc.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) return;
                LinkProperties lp = (LinkProperties) param.args[4];
                String iface = lp.getInterfaceName();
                if (isLteIface(iface)) {
                    try {
                        param.args[3] = toCellularCapabilities(nc);
                        param.args[5] = buildCellularScore(naClass.getClassLoader());
                        XLog.i("NetworkAgent.<init> -> CELLULAR for " + iface);
                    } catch (Throwable t) {
                        XLog.e("NetworkAgent hook err: " + Log.getStackTraceString(t), t);
                    }
                }
            }
        });
        XLog.i("hooked android.net.NetworkAgent.<init>");
    }

    private static Object buildCellularScore(ClassLoader cl) throws Exception {
        Class<?> sbCls = Reflect.findClass("android.net.NetworkScore$Builder", cl);
        Object sb = Reflect.newInstance(sbCls);
        Reflect.callMethod(sb, "setLegacyInt", CELLULAR_SCORE);
        return Reflect.callMethod(sb, "build");
    }

    private static void hookEthernet(ClassLoader cl) {
        Class<?> nisClass = Reflect.findClassIfExists(
                "com.android.server.ethernet.EthernetNetworkFactory$NetworkInterfaceState", cl);
        if (nisClass == null) {
            XLog.i("NetworkInterfaceState not found");
            return;
        }

        Hooks.hookAllConstructors(module, nisClass, new MethodHook() {
            @Override
            protected void before(HookParam param) {
                if (param.args != null && param.args.length >= 6
                        && param.args[0] instanceof String
                        && param.args[5] instanceof NetworkCapabilities) {
                    String iface = (String) param.args[0];
                    if (isLteIface(iface)) {
                        try {
                            param.args[5] = toCellularCapabilities((NetworkCapabilities) param.args[5]);
                            XLog.i("NetworkInterfaceState.<init> -> CELLULAR for " + iface);
                        } catch (Throwable t) {
                            XLog.e("NetworkInterfaceState.<init> err: " + t, t);
                        }
                    }
                }
            }
        });

        Hooks.hookAllMethods(module, nisClass, "setCapabilities", new MethodHook() {
            @Override
            protected void before(HookParam param) {
                if (param.args != null && param.args.length >= 1
                        && param.args[0] instanceof NetworkCapabilities) {
                    String iface = getIfaceName(param.thisObject);
                    if (isLteIface(iface)) {
                        try {
                            param.args[0] = toCellularCapabilities((NetworkCapabilities) param.args[0]);
                            XLog.i("setCapabilities -> CELLULAR for " + iface);
                        } catch (Throwable t) {
                            XLog.e("setCapabilities err: " + t, t);
                        }
                    }
                }
            }
        });

        Hooks.hookAllMethods(module, nisClass, "updateInterface", new MethodHook() {
            @Override
            protected void before(HookParam param) {
                if (param.args != null && param.args.length >= 2
                        && param.args[1] instanceof NetworkCapabilities) {
                    String iface = getIfaceName(param.thisObject);
                    if (isLteIface(iface)) {
                        try {
                            param.args[1] = toCellularCapabilities((NetworkCapabilities) param.args[1]);
                            XLog.i("updateInterface -> CELLULAR for " + iface);
                        } catch (Throwable t) {
                            XLog.e("updateInterface err: " + t, t);
                        }
                    }
                }
            }
        });

        Class<?> agentClass = Reflect.findClassIfExists(
                "com.android.server.ethernet.EthernetNetworkAgent", cl);
        if (agentClass != null) {
            Hooks.hookAllConstructors(module, agentClass, new MethodHook() {
                @Override
                protected void after(HookParam param) {
                    if (param.args != null && param.args.length >= 3
                            && param.args[2] instanceof NetworkCapabilities) {
                        NetworkCapabilities nc = (NetworkCapabilities) param.args[2];
                        if (nc.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) {
                            try {
                                Class<?> sbCls = Reflect.findClass(
                                        "android.net.NetworkScore$Builder",
                                        param.thisObject.getClass().getClassLoader());
                                Object sb = Reflect.newInstance(sbCls);
                                Reflect.callMethod(sb, "setLegacyInt", CELLULAR_SCORE);
                                Object score = Reflect.callMethod(sb, "build");
                                Reflect.callMethod(param.thisObject, "sendNetworkScore", score);
                                XLog.i("EthernetNetworkAgent score set to " + CELLULAR_SCORE);
                            } catch (Throwable t) {
                                XLog.e("sendNetworkScore failed: " + t, t);
                            }
                        }
                    }
                }
            });
        }
    }

    private static String getIfaceName(Object nis) {
        try {
            return (String) Reflect.getObjectField(nis, "name");
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean isLteIface(String iface) {
        if (iface == null || iface.isEmpty()) return false;
        String prop = "";
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties", false, sysClassLoader);
            prop = (String) Reflect.callStaticMethod(sp, "get", PROP_IFACE, "");
            if (iface.equals(prop)) return true;
        } catch (Throwable t) {
            XLog.e("isLteIface SystemProperties err: " + t, t);
        }
        boolean hasCdc = false;
        try {
            hasCdc = iface.startsWith("eth") && new File("/sys/class/net/" + iface + "/cdc_ncm").exists();
        } catch (Throwable ignored) {
        }
        XLog.i("isLteIface(" + iface + ") prop='" + prop + "' hasCdc=" + hasCdc);
        return hasCdc;
    }

    private static NetworkCapabilities toCellularCapabilities(NetworkCapabilities orig) throws Exception {
        Class<?> bCls = Reflect.findClass(
                "android.net.NetworkCapabilities$Builder", orig.getClass().getClassLoader());
        Object b = Reflect.newInstance(bCls, orig);
        Method setSpec = bCls.getMethod("setNetworkSpecifier", NetworkSpecifier.class);
        setSpec.invoke(b, (Object) null);
        Reflect.callMethod(b, "removeTransportType", NetworkCapabilities.TRANSPORT_ETHERNET);
        Reflect.callMethod(b, "addTransportType", NetworkCapabilities.TRANSPORT_CELLULAR);
        Reflect.callMethod(b, "removeCapability", NetworkCapabilities.NET_CAPABILITY_NOT_METERED);
        return (NetworkCapabilities) Reflect.callMethod(b, "build");
    }

    private static void hookTelephonyRegistry(ClassLoader cl) {
        Class<?> trCls = Reflect.findClassIfExists("com.android.server.TelephonyRegistry", cl);
        if (trCls == null) {
            XLog.i("TelephonyRegistry not found");
            return;
        }
        Hooks.hookAllConstructors(module, trCls, new MethodHook() {
            @Override
            protected void after(HookParam param) {
                telephonyRegistry = param.thisObject;
                XLog.i("captured TelephonyRegistry instance");
                startTelephonyPoller();
            }
        });
    }

    private static void startTelephonyPoller() {
        if (pollerStarted) return;
        pollerStarted = true;
        Executors.newSingleThreadScheduledExecutor().scheduleAtFixedRate(new Runnable() {
            @Override
            public void run() {
                try {
                    syncTelephonyState();
                } catch (Throwable t) {
                    XLog.e("syncTelephonyState err: " + t, t);
                }
            }
        }, 3, 3, TimeUnit.SECONDS);
    }

    private static void syncTelephonyState() throws Exception {
        Object reg = telephonyRegistry;
        if (reg == null) return;

        String active = TelephonyStateBuilder.getProp(sysClassLoader, TelephonyStateBuilder.PROP_ACTIVE, "0");
        String rssiStr = TelephonyStateBuilder.getProp(sysClassLoader, TelephonyStateBuilder.PROP_RSSI, "");
        String rsrpStr = TelephonyStateBuilder.getProp(sysClassLoader, TelephonyStateBuilder.PROP_RSRP, "-95");
        String rsrqStr = TelephonyStateBuilder.getProp(sysClassLoader, TelephonyStateBuilder.PROP_RSRQ, "-10");
        String snrStr = TelephonyStateBuilder.getProp(sysClassLoader, TelephonyStateBuilder.PROP_SNR, "10");
        String op = TelephonyStateBuilder.getProp(sysClassLoader, TelephonyStateBuilder.PROP_OP, "LTE");
        if (op.isEmpty()) op = "LTE";
        String plmn = TelephonyStateBuilder.getProp(sysClassLoader, TelephonyStateBuilder.PROP_PLMN, "46011");

        String key = active + "|" + rssiStr + "|" + rsrpStr + "|" + rsrqStr + "|" + snrStr + "|" + op + "|" + plmn;
        if (key.equals(lastStateKey)) return;
        lastStateKey = key;

        boolean isConn = "1".equals(active);

        long token = Binder.clearCallingIdentity();
        try {
            try { Reflect.setIntField(reg, "mDefaultPhoneId", FAKE_PHONE_ID); } catch (Throwable ignored) {}
            try { Reflect.setIntField(reg, "mDefaultSubId", FAKE_SUB_ID); } catch (Throwable ignored) {}
            try { Reflect.callMethod(reg, "notifyActiveDataSubIdChanged", FAKE_SUB_ID); } catch (Throwable ignored) {}

            ServiceState ss = TelephonyStateBuilder.buildServiceState(sysClassLoader, isConn);
            Object sig = TelephonyStateBuilder.buildSignalStrength(sysClassLoader);

            Class<?> dispCls = Class.forName("android.telephony.TelephonyDisplayInfo", false, sysClassLoader);
            Object disp = Reflect.newInstance(dispCls, TelephonyManager.NETWORK_TYPE_LTE, 0);

            // Build ApnSetting
            ApnSetting apn = new ApnSetting.Builder()
                    .setOperatorNumeric(plmn)
                    .setEntryName("LTE")
                    .setApnName("ctlte")
                    .setApnTypeBitmask(ApnSetting.TYPE_DEFAULT | ApnSetting.TYPE_HIPRI)
                    .build();

            // Build PreciseDataConnectionState via reflection
            // Constructor args vary by version; use field injection to be safe
            Class<?> pdcsCls = Class.forName("android.telephony.PreciseDataConnectionState", false, sysClassLoader);
            int dataState = isConn ? TelephonyManager.DATA_CONNECTED : TelephonyManager.DATA_DISCONNECTED;
            // Try newer Builder pattern first
            Object pdcs = null;
            try {
                Class<?> pdcsBuilder = Class.forName("android.telephony.PreciseDataConnectionState$Builder", false, sysClassLoader);
                Object pb = Reflect.newInstance(pdcsBuilder);
                Reflect.callMethod(pb, "setApnSetting", apn);
                Reflect.callMethod(pb, "setState", dataState);
                Reflect.callMethod(pb, "setNetworkType", TelephonyManager.NETWORK_TYPE_LTE);
                // AccessNetworkConstants.TRANSPORT_TYPE_WWAN = 1
                try { Reflect.callMethod(pb, "setTransportType", 1); } catch (Throwable ignored) {}
                pdcs = Reflect.callMethod(pb, "build");
            } catch (Throwable ignored) {}

            // Fallback: direct constructor then field injection
            if (pdcs == null) {
                try {
                    // (apnType, transportType, state, apnName, linkProperties, failCause)
                    pdcs = Reflect.newInstance(pdcsCls, 2, 1 /*WWAN*/, dataState, "ctlte", null, 0);
                } catch (Throwable t1) {
                    try {
                        pdcs = Reflect.newInstance(pdcsCls);
                    } catch (Throwable t2) {
                        XLog.e("PDCS create failed: " + t2, t2);
                    }
                }
            }
            if (pdcs != null) {
                try { Reflect.setIntField(pdcs, "mState", dataState); } catch (Throwable ignored) {}
                try { Reflect.setIntField(pdcs, "mNetworkType", TelephonyManager.NETWORK_TYPE_LTE); } catch (Throwable ignored) {}
                try { Reflect.setIntField(pdcs, "mTransportType", 1); } catch (Throwable ignored) {} // WWAN=1
                try { Reflect.setObjectField(pdcs, "mApnSetting", apn); } catch (Throwable ignored) {}
                try { Reflect.setObjectField(pdcs, "mApnType", "default"); } catch (Throwable ignored) {}
            }

            Reflect.callMethod(reg, "notifyServiceStateForPhoneId", FAKE_PHONE_ID, FAKE_SUB_ID, ss);
            Reflect.callMethod(reg, "notifySignalStrengthForPhoneId", FAKE_PHONE_ID, FAKE_SUB_ID, sig);
            Reflect.callMethod(reg, "notifyDisplayInfoChanged", FAKE_PHONE_ID, FAKE_SUB_ID, disp);
            if (pdcs != null) {
                Reflect.callMethod(reg, "notifyDataConnectionForSubscriber", FAKE_PHONE_ID, FAKE_SUB_ID, pdcs);
            }
            try { Reflect.callMethod(reg, "notifyUserMobileDataStateChangedForPhoneId", FAKE_PHONE_ID, FAKE_SUB_ID, isConn); } catch (Throwable ignored) {}
            sendServiceProvidersBroadcast(op);
            XLog.i("pushed TelephonyRegistry state (" + key + ")");
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }

    private static void sendServiceProvidersBroadcast(String op) {
        try {
            Class<?> atCls = Class.forName("android.app.ActivityThread", false, sysClassLoader);
            Object at = Reflect.callStaticMethod(atCls, "currentActivityThread");
            if (at == null) return;
            Context ctx = (Context) Reflect.callMethod(at, "getSystemContext");
            if (ctx == null) return;
            Intent intent = new Intent("android.telephony.action.SERVICE_PROVIDERS_UPDATED");
            intent.putExtra("showSpn", false);
            intent.putExtra("spn", "");
            intent.putExtra("showPlmn", true);
            intent.putExtra("plmn", op);
            intent.putExtra(SubscriptionManager.EXTRA_SUBSCRIPTION_INDEX, FAKE_SUB_ID);
            intent.putExtra("phone", FAKE_PHONE_ID);
            intent.putExtra("slot", FAKE_PHONE_ID);
            Object allUsers = UserHandle.class.getField("ALL").get(null);
            Reflect.callMethod(ctx, "sendStickyBroadcastAsUser", intent, allUsers);
        } catch (Throwable t) {
            XLog.e("sendServiceProvidersBroadcast err: " + t, t);
        }
    }
}
