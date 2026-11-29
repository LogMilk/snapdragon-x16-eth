package com.logmilk.lteswitch.xposed;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.os.Binder;
import android.telephony.TelephonyManager;

import com.logmilk.lteswitch.xposed.bridge.HookParam;
import com.logmilk.lteswitch.xposed.bridge.Hooks;
import com.logmilk.lteswitch.xposed.bridge.MethodHook;
import com.logmilk.lteswitch.xposed.bridge.Reflect;
import com.logmilk.lteswitch.xposed.bridge.XLog;

import java.lang.reflect.Constructor;
import java.util.Collections;
import java.util.List;

import io.github.libxposed.api.XposedModule;

/**
 * Hooks com.android.phone (SubscriptionController & PhoneInterfaceManager)
 * so Android sees an active SIM subscription (subId=1, slot=0) and forwards
 * native mobile-data toggle calls to lteswitch.
 *
 * <p>Ported to libxposed API 102: entry is {@code onPackageLoaded} for {@code com.android.phone},
 * which supplies the package class loader.</p>
 */
public final class PhoneHook {
    private static final int FAKE_SUB_ID = 1;
    private static final int FAKE_SLOT = 0;
    private static final String PROP_ACTIVE = "sys.lteswitch.active";
    private static final String PROP_OP = "sys.lteswitch.operator";
    private static final String PROP_PLMN = "sys.lteswitch.plmn";
    private static final String PROP_IMEI = "sys.lteswitch.imei";
    private static final String PROP_ICCID = "sys.lteswitch.iccid";
    private static final String PROP_IMSI = "sys.lteswitch.imsi";

    private static XposedModule module;
    private static ClassLoader phoneCl;

    private PhoneHook() {}

    public static void init(XposedModule m, ClassLoader cl) {
        module = m;
        phoneCl = cl;
        hookSubscriptionController(cl);
        hookPhoneInterfaceManager(cl);
        XLog.i("PhoneHook initialized");
    }

    private static void hookSubscriptionController(ClassLoader cl) {
        Class<?> scCls = Reflect.findClassIfExists(
                "com.android.internal.telephony.SubscriptionController", cl);
        if (scCls == null) {
            XLog.i("SubscriptionController not found");
            return;
        }

        Hooks.hookAllMethods(module, scCls, "getActiveSubscriptionInfoList", new MethodHook() {
            @Override
            protected void after(HookParam param) {
                Object res = param.getResult();
                if (res == null || (res instanceof List && ((List<?>) res).isEmpty())) {
                    Object fake = buildFakeSubInfo();
                    if (fake != null) {
                        param.setResult(Collections.singletonList(fake));
                    }
                }
            }
        });

        Hooks.hookAllMethods(module, scCls, "getActiveSubscriptionInfo", new MethodHook() {
            @Override
            protected void after(HookParam param) {
                if (param.getResult() == null && param.args != null && param.args.length >= 1
                        && Integer.valueOf(FAKE_SUB_ID).equals(param.args[0])) {
                    param.setResult(buildFakeSubInfo());
                }
            }
        });

        Hooks.hookAllMethods(module, scCls, "getActiveSubscriptionInfoForSimSlotIndex", new MethodHook() {
            @Override
            protected void after(HookParam param) {
                if (param.getResult() == null && param.args != null && param.args.length >= 1
                        && Integer.valueOf(FAKE_SLOT).equals(param.args[0])) {
                    param.setResult(buildFakeSubInfo());
                }
            }
        });

        Hooks.hookAllMethods(module, scCls, "getActiveSubIdList", new MethodHook() {
            @Override
            protected void after(HookParam param) {
                Object res = param.getResult();
                if (res == null || (res instanceof int[] && ((int[]) res).length == 0)) {
                    param.setResult(new int[]{FAKE_SUB_ID});
                }
            }
        });

        MethodHook defaultSubHook = new MethodHook() {
            @Override
            protected void after(HookParam param) {
                Object res = param.getResult();
                if (res instanceof Integer && ((Integer) res) < 0) {
                    param.setResult(FAKE_SUB_ID);
                }
            }
        };
        Hooks.hookAllMethods(module, scCls, "getDefaultDataSubId", defaultSubHook);
        Hooks.hookAllMethods(module, scCls, "getDefaultSubId", defaultSubHook);

        Hooks.hookAllMethods(module, scCls, "getSlotIndex", new MethodHook() {
            @Override
            protected void after(HookParam param) {
                if (param.args != null && param.args.length >= 1
                        && Integer.valueOf(FAKE_SUB_ID).equals(param.args[0])) {
                    Object res = param.getResult();
                    if (res instanceof Integer && ((Integer) res) < 0) {
                        param.setResult(FAKE_SLOT);
                    }
                }
            }
        });

        Hooks.hookAllMethods(module, scCls, "getPhoneId", new MethodHook() {
            @Override
            protected void after(HookParam param) {
                if (param.args != null && param.args.length >= 1
                        && Integer.valueOf(FAKE_SUB_ID).equals(param.args[0])) {
                    Object res = param.getResult();
                    if (res instanceof Integer && ((Integer) res) < 0) {
                        param.setResult(FAKE_SLOT);
                    }
                }
            }
        });

        Hooks.hookAllMethods(module, scCls, "getSubId", new MethodHook() {
            @Override
            protected void after(HookParam param) {
                if (param.args != null && param.args.length >= 1
                        && Integer.valueOf(FAKE_SLOT).equals(param.args[0])) {
                    Object res = param.getResult();
                    if (res == null || (res instanceof int[] && ((int[]) res).length == 0)) {
                        param.setResult(new int[]{FAKE_SUB_ID});
                    }
                }
            }
        });

        Hooks.hookAllMethods(module, scCls, "isActiveSubId", new MethodHook() {
            @Override
            protected void after(HookParam param) {
                if (param.args != null && param.args.length >= 1
                        && Integer.valueOf(FAKE_SUB_ID).equals(param.args[0])) {
                    param.setResult(true);
                }
            }
        });

        Hooks.hookAllMethods(module, scCls, "getActiveSubInfoCount", new MethodHook() {
            @Override
            protected void after(HookParam param) {
                Object res = param.getResult();
                if (res instanceof Integer && ((Integer) res) <= 0) {
                    param.setResult(1);
                }
            }
        });
    }

    private static void hookPhoneInterfaceManager(ClassLoader cl) {
        Class<?> pimCls = Reflect.findClassIfExists(
                "com.android.phone.PhoneInterfaceManager", cl);
        if (pimCls == null) {
            XLog.i("PhoneInterfaceManager not found");
            return;
        }

        MethodHook dataEnabledHook = new MethodHook() {
            @Override
            protected void before(HookParam param) {
                param.setResult("1".equals(getProp(PROP_ACTIVE, "0")));
            }
        };
        Hooks.hookAllMethods(module, pimCls, "isUserDataEnabled", dataEnabledHook);
        Hooks.hookAllMethods(module, pimCls, "isDataEnabledForReason", dataEnabledHook);

        Hooks.hookAllMethods(module, pimCls, "setDataEnabledForReason", new MethodHook() {
            @Override
            protected void before(HookParam param) {
                if (param.args == null || param.args.length < 3) return;
                boolean enabled = Boolean.TRUE.equals(param.args[2]);
                try {
                    Object app = Reflect.getObjectField(param.thisObject, "mApp");
                    if (app instanceof Context) {
                        long token = Binder.clearCallingIdentity();
                        try {
                            Intent i = new Intent("com.logmilk.lteswitch.ACTION_SET_DATA");
                            i.setClassName("com.logmilk.lteswitch", "com.logmilk.lteswitch.LteReceiver");
                            i.putExtra("enabled", enabled);
                            ((Context) app).sendBroadcast(i);
                            XLog.i("forwarded setDataEnabled=" + enabled);
                        } finally {
                            Binder.restoreCallingIdentity(token);
                        }
                    }
                } catch (Throwable t) {
                    XLog.e("setDataEnabled forward err: " + t, t);
                }
                param.setResult(null);
            }
        });

        MethodHook lteTypeHook = new MethodHook() {
            @Override
            protected void after(HookParam param) {
                Object res = param.getResult();
                if (res instanceof Integer && ((Integer) res) == TelephonyManager.NETWORK_TYPE_UNKNOWN) {
                    param.setResult(TelephonyManager.NETWORK_TYPE_LTE);
                }
            }
        };
        Hooks.hookAllMethods(module, pimCls, "getDataNetworkType", lteTypeHook);
        Hooks.hookAllMethods(module, pimCls, "getNetworkType", lteTypeHook);

        Hooks.hookAllMethods(module, pimCls, "getDataState", new MethodHook() {
            @Override
            protected void before(HookParam param) {
                boolean active = "1".equals(getProp(PROP_ACTIVE, "0"));
                param.setResult(active ? TelephonyManager.DATA_CONNECTED : TelephonyManager.DATA_DISCONNECTED);
            }
        });

        MethodHook gsmPhoneTypeHook = new MethodHook() {
            @Override
            protected void after(HookParam param) {
                Object res = param.getResult();
                if (res instanceof Integer && ((Integer) res) == TelephonyManager.PHONE_TYPE_NONE) {
                    param.setResult(TelephonyManager.PHONE_TYPE_GSM);
                }
            }
        };
        Hooks.hookAllMethods(module, pimCls, "getActivePhoneTypeForSlot", gsmPhoneTypeHook);
        Hooks.hookAllMethods(module, pimCls, "getActivePhoneType", gsmPhoneTypeHook);

        Hooks.hookAllMethods(module, pimCls, "getSignalStrength", new MethodHook() {
            @Override
            protected void after(HookParam param) {
                Object res = param.getResult();
                boolean needReplace = (res == null || param.getThrowable() != null);
                if (!needReplace) {
                    try {
                        int dbm = (Integer) Reflect.callMethod(res, "getDbm");
                        if (dbm == Integer.MAX_VALUE || dbm >= 0 || dbm < -140) {
                            needReplace = true;
                        }
                    } catch (Throwable ignored) {
                        needReplace = true;
                    }
                }
                if (needReplace) {
                    try {
                        param.setResult(TelephonyStateBuilder.buildSignalStrength(phoneCl));
                    } catch (Throwable ignored) {
                    }
                }
            }
        });

        Hooks.hookAllMethods(module, pimCls, "getServiceStateForSubscriber", new MethodHook() {
            @Override
            protected void after(HookParam param) {
                Object res = param.getResult();
                boolean needReplace = (res == null || param.getThrowable() != null);
                if (!needReplace) {
                    try {
                        int state = (Integer) Reflect.callMethod(res, "getState");
                        if (state != android.telephony.ServiceState.STATE_IN_SERVICE) {
                            needReplace = true;
                        }
                    } catch (Throwable ignored) {
                    }
                }
                if (needReplace) {
                    param.setResult(TelephonyStateBuilder.buildServiceState(phoneCl));
                }
            }
        });

        Hooks.hookAllMethods(module, pimCls, "getAllCellInfo", new MethodHook() {
            @Override
            protected void after(HookParam param) {
                Object res = param.getResult();
                if (res == null || (res instanceof List && ((List<?>) res).isEmpty())) {
                    List<Object> cells = TelephonyStateBuilder.buildCellInfoList(phoneCl);
                    if (!cells.isEmpty()) {
                        param.setResult(cells);
                    }
                }
            }
        });

        // Forward real SIM/modem identity (IMEI, ICCID, IMSI, SIM state, ICC card presence)
        MethodHook imeiHook = new MethodHook() {
            @Override
            protected void after(HookParam param) {
                Object res = param.getResult();
                if (res == null || (res instanceof String && ((String) res).isEmpty())) {
                    String imei = getProp(PROP_IMEI, "");
                    if (!imei.isEmpty()) param.setResult(imei);
                }
            }
        };
        Hooks.hookAllMethods(module, pimCls, "getImeiForSlot", imeiHook);
        Hooks.hookAllMethods(module, pimCls, "getDeviceId", imeiHook);
        Hooks.hookAllMethods(module, pimCls, "getDeviceIdWithFeature", imeiHook);

        MethodHook iccidHook = new MethodHook() {
            @Override
            protected void after(HookParam param) {
                Object res = param.getResult();
                if (res == null || (res instanceof String && ((String) res).isEmpty())) {
                    String iccid = getProp(PROP_ICCID, "");
                    if (!iccid.isEmpty()) param.setResult(iccid);
                }
            }
        };
        Hooks.hookAllMethods(module, pimCls, "getIccSerialNumberForSubscriber", iccidHook);
        Hooks.hookAllMethods(module, pimCls, "getSimSerialNumber", iccidHook);

        MethodHook imsiHook = new MethodHook() {
            @Override
            protected void after(HookParam param) {
                Object res = param.getResult();
                if (res == null || (res instanceof String && ((String) res).isEmpty())) {
                    String imsi = getProp(PROP_IMSI, "");
                    if (!imsi.isEmpty()) param.setResult(imsi);
                }
            }
        };
        Hooks.hookAllMethods(module, pimCls, "getSubscriberIdForSubscriber", imsiHook);
        Hooks.hookAllMethods(module, pimCls, "getSubscriberId", imsiHook);

        MethodHook simReadyHook = new MethodHook() {
            @Override
            protected void after(HookParam param) {
                Object res = param.getResult();
                if (res instanceof Integer && ((Integer) res) <= TelephonyManager.SIM_STATE_ABSENT) {
                    param.setResult(TelephonyManager.SIM_STATE_READY);
                }
            }
        };
        Hooks.hookAllMethods(module, pimCls, "getSimStateForSlotIndex", simReadyHook);
        Hooks.hookAllMethods(module, pimCls, "getSimState", simReadyHook);

        MethodHook hasIccHook = new MethodHook() {
            @Override
            protected void after(HookParam param) {
                Object res = param.getResult();
                if (res instanceof Boolean && !((Boolean) res)) {
                    param.setResult(true);
                }
            }
        };
        Hooks.hookAllMethods(module, pimCls, "hasIccCard", hasIccHook);
        Hooks.hookAllMethods(module, pimCls, "hasIccCardUsingSlotIndex", hasIccHook);
    }

    private static Object buildFakeSubInfo() {
        try {
            Class<?> subCls = Class.forName("android.telephony.SubscriptionInfo", false, phoneCl);
            Class<?> accessRuleArrCls = Class.forName("[Landroid.telephony.UiccAccessRule;", false, phoneCl);
            Constructor<?> ctor = subCls.getConstructor(
                    int.class, String.class, int.class, CharSequence.class, CharSequence.class,
                    int.class, int.class, String.class, int.class, Bitmap.class,
                    String.class, String.class, String.class, boolean.class, accessRuleArrCls, String.class);
            String op = getProp(PROP_OP, "LTE");
            if (op.isEmpty()) op = "LTE";
            String plmn = getProp(PROP_PLMN, "46011");
            String mcc = plmn.length() >= 3 ? plmn.substring(0, 3) : "460";
            String mnc = plmn.length() > 3 ? plmn.substring(3) : "11";
            String iccid = getProp(PROP_ICCID, "89860000000000000001");
            if (iccid.isEmpty()) iccid = "89860000000000000001";
            return ctor.newInstance(
                    FAKE_SUB_ID,
                    iccid,
                    FAKE_SLOT,
                    op,
                    op,
                    0, // NAME_SOURCE_CARRIER_ID
                    0xFF1976D2,
                    "",
                    0, // DATA_ROAMING_DISABLE
                    null,
                    mcc,
                    mnc,
                    "cn",
                    false,
                    null,
                    "");
        } catch (Throwable t) {
            XLog.e("buildFakeSubInfo err: " + t, t);
            return null;
        }
    }

    private static String getProp(String key, String def) {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties", false, phoneCl);
            String v = (String) Reflect.callStaticMethod(sp, "get", key, def);
            return v != null ? v : def;
        } catch (Throwable ignored) {
            return def;
        }
    }
}
