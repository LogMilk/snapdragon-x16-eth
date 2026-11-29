package com.logmilk.lteswitch.xposed;

import android.telephony.CellSignalStrengthLte;
import android.telephony.ServiceState;
import android.telephony.TelephonyManager;

import com.logmilk.lteswitch.xposed.bridge.Reflect;

import java.util.Collections;
import java.util.List;

/** Shared builder for ServiceState, SignalStrength, and CellInfoLte from sys.lteswitch.* props. */
public final class TelephonyStateBuilder {
    public static final String PROP_ACTIVE = "sys.lteswitch.active";
    public static final String PROP_RSSI = "sys.lteswitch.rssi";
    public static final String PROP_RSRP = "sys.lteswitch.rsrp";
    public static final String PROP_RSRQ = "sys.lteswitch.rsrq";
    public static final String PROP_SNR = "sys.lteswitch.snr";
    public static final String PROP_OP = "sys.lteswitch.operator";
    public static final String PROP_PLMN = "sys.lteswitch.plmn";

    private TelephonyStateBuilder() {}

    public static String getProp(ClassLoader cl, String key, String def) {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties", false, cl);
            String v = (String) Reflect.callStaticMethod(sp, "get", key, def);
            return v != null ? v : def;
        } catch (Throwable ignored) {
            return def;
        }
    }

    public static int parseIntOr(String s, int def) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Throwable ignored) {
            return def;
        }
    }

    public static ServiceState buildServiceState(ClassLoader cl) {
        return buildServiceState(cl, true);
    }

    public static ServiceState buildServiceState(ClassLoader cl, boolean dataConnected) {
        String op = getProp(cl, PROP_OP, "LTE");
        if (op.isEmpty()) op = "LTE";
        String plmn = getProp(cl, PROP_PLMN, "46011");
        ServiceState ss = new ServiceState();
        ss.setState(ServiceState.STATE_IN_SERVICE);
        ss.setOperatorName(op, op, plmn);
        // Also set Raw fields — SystemUI reads these when non-null
        try { Reflect.setObjectField(ss, "mOperatorAlphaLongRaw", op); } catch (Throwable ignored) {}
        try { Reflect.setObjectField(ss, "mOperatorAlphaShortRaw", op); } catch (Throwable ignored) {}
        try { Reflect.callMethod(ss, "setDataRegState", ServiceState.STATE_IN_SERVICE); } catch (Throwable ignored) {}
        try { Reflect.callMethod(ss, "setRilVoiceRadioTechnology", 14); } catch (Throwable ignored) {}
        try { Reflect.callMethod(ss, "setRilDataRadioTechnology", 14); } catch (Throwable ignored) {}
        try {
            Class<?> nriBCls = Class.forName("android.telephony.NetworkRegistrationInfo$Builder", false, cl);
            java.util.ArrayList<Object> registrations = new java.util.ArrayList<>();
            for (int domain : new int[]{1, 2}) { // DOMAIN_CS=1, DOMAIN_PS=2
                Object nb = Reflect.newInstance(nriBCls);
                Reflect.callMethod(nb, "setDomain", domain);
                Reflect.callMethod(nb, "setTransportType", 1); // AccessNetworkConstants.TRANSPORT_TYPE_WWAN
                Reflect.callMethod(nb, "setRegistrationState", 1); // REGISTRATION_STATE_HOME
                Reflect.callMethod(nb, "setAccessNetworkTechnology", TelephonyManager.NETWORK_TYPE_LTE);
                Object nri = Reflect.callMethod(nb, "build");
                Reflect.setIntField(nri, "mRegistrationState", 1);
                Reflect.setIntField(nri, "mInitialRegistrationState", 1);
                Reflect.setIntField(nri, "mTransportType", 1);
                Reflect.setIntField(nri, "mDomain", domain);
                registrations.add(nri);
            }
            Reflect.setObjectField(ss, "mNetworkRegistrationInfos", registrations);
            // Keep the names populated after replacing the registration list; SystemUI reads these fields.
            Reflect.setObjectField(ss, "mOperatorAlphaLong", op);
            Reflect.setObjectField(ss, "mOperatorAlphaShort", op);
            Reflect.setObjectField(ss, "mOperatorNumeric", plmn);
            Reflect.setObjectField(ss, "mOperatorAlphaLongRaw", op);
            Reflect.setObjectField(ss, "mOperatorAlphaShortRaw", op);
        } catch (Throwable t) {
            android.util.Log.e("LteSwitchHook", "Failed to set WWAN registration list", t);
        }
        return ss;
    }

    public static Object buildLteCellSignal(ClassLoader cl) throws Exception {
        int rsrp = clamp(parseIntOr(getProp(cl, PROP_RSRP, "-95"), -95), -140, -43);
        int rsrq = clamp(parseIntOr(getProp(cl, PROP_RSRQ, "-10"), -10), -34, 3);
        // Modem SNR is in dB; older sync_props wrote 0.1dB (e.g. 140), normalize >30 back to dB
        int rawSnr = parseIntOr(getProp(cl, PROP_SNR, "10"), 10);
        if (rawSnr > 30 || rawSnr < -20) rawSnr = rawSnr / 10;
        int rssnr = clamp(rawSnr, -20, 30);
        int rssi = parseIntOr(getProp(cl, PROP_RSSI, ""), Integer.MAX_VALUE);
        if (rssi == Integer.MAX_VALUE) {
            rssi = clamp(rsrp + 20, -113, -51);
        } else {
            rssi = clamp(rssi, -113, -51);
        }
        Class<?> lteCls = Class.forName("android.telephony.CellSignalStrengthLte", false, cl);
        return Reflect.newInstance(lteCls, rssi, rsrp, rsrq, rssnr, Integer.MAX_VALUE, Integer.MAX_VALUE);
    }

    private static int clamp(int val, int min, int max) {
        return Math.max(min, Math.min(max, val));
    }

    public static Object buildSignalStrength(ClassLoader cl) throws Exception {
        Object lteSig = buildLteCellSignal(cl);
        Class<?> cdmaCls = Class.forName("android.telephony.CellSignalStrengthCdma", false, cl);
        Class<?> gsmCls = Class.forName("android.telephony.CellSignalStrengthGsm", false, cl);
        Class<?> wcdmaCls = Class.forName("android.telephony.CellSignalStrengthWcdma", false, cl);
        Class<?> tdCls = Class.forName("android.telephony.CellSignalStrengthTdscdma", false, cl);
        Class<?> nrCls = Class.forName("android.telephony.CellSignalStrengthNr", false, cl);
        Class<?> ssCls = Class.forName("android.telephony.SignalStrength", false, cl);
        return Reflect.newInstance(ssCls,
                Reflect.newInstance(cdmaCls),
                Reflect.newInstance(gsmCls),
                Reflect.newInstance(wcdmaCls),
                Reflect.newInstance(tdCls),
                lteSig,
                Reflect.newInstance(nrCls));
    }

    public static List<Object> buildCellInfoList(ClassLoader cl) {
        try {
            String op = getProp(cl, PROP_OP, "LTE");
            if (op.isEmpty()) op = "LTE";
            String plmn = getProp(cl, PROP_PLMN, "46011");
            String mcc = plmn.length() >= 3 ? plmn.substring(0, 3) : "460";
            String mnc = plmn.length() > 3 ? plmn.substring(3) : "11";

            Class<?> idCls = Class.forName("android.telephony.CellIdentityLte", false, cl);
            Object id = Reflect.newInstance(idCls);
            try { Reflect.setIntField(id, "mCi", 1); } catch (Throwable ignored) {}
            try { Reflect.setIntField(id, "mPci", 1); } catch (Throwable ignored) {}
            try { Reflect.setIntField(id, "mTac", 1); } catch (Throwable ignored) {}
            try { Reflect.setIntField(id, "mEarfcn", 1850); } catch (Throwable ignored) {}
            try { Reflect.setIntField(id, "mBandwidth", 20000); } catch (Throwable ignored) {}
            try { Reflect.setObjectField(id, "mMccStr", mcc); } catch (Throwable ignored) {}
            try { Reflect.setObjectField(id, "mMncStr", mnc); } catch (Throwable ignored) {}
            try { Reflect.setObjectField(id, "mAlphaLong", op); } catch (Throwable ignored) {}
            try { Reflect.setObjectField(id, "mAlphaShort", op); } catch (Throwable ignored) {}

            CellSignalStrengthLte sig = (CellSignalStrengthLte) buildLteCellSignal(cl);
            Class<?> ciCls = Class.forName("android.telephony.CellInfoLte", false, cl);
            Object ci = Reflect.newInstance(ciCls);
            Reflect.callMethod(ci, "setRegistered", true);
            Reflect.callMethod(ci, "setCellIdentity", id);
            Reflect.callMethod(ci, "setCellSignalStrength", sig);
            return Collections.singletonList(ci);
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
    }
}
