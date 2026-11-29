package com.logmilk.lteswitch;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.util.Log;

import java.io.BufferedReader;
import java.io.InputStreamReader;

/**
 * Receives mobile-data toggle broadcasts from PhoneHook and system boot events.
 * Runs lte-ctl.sh as root with user APN and connectivity settings.
 *
 * Boot handling notes:
 *  - The auto-start flag is stored both in SharedPreferences ("boot_start") and in the
 *    root-owned persist property persist.lteswitch.boot_start. The property is the
 *    authoritative source because it survives re-installs and is readable even if the
 *    app data directory is not ready yet.
 *  - The boot job is detached from the broadcast / app process (nohup + setsid) because
 *    bringing the modem up can take tens of seconds, far longer than the BOOT_COMPLETED
 *    broadcast timeout. Output goes to /data/local/tmp/lte-boot.log.
 */
public class LteReceiver extends BroadcastReceiver {
    public static final String ACTION_SET_DATA = "com.logmilk.lteswitch.ACTION_SET_DATA";
    public static final String EXTRA_ENABLED = "enabled";

    public static final String BOOT_PROP = "persist.lteswitch.boot_start";
    public static final String BOOT_LOG = "/data/local/tmp/lte-boot.log";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        final Context appCtx = context.getApplicationContext();
        SharedPreferences prefs = appCtx.getSharedPreferences("lte", Context.MODE_PRIVATE);

        if (ACTION_SET_DATA.equals(action)) {
            boolean enabled = intent.getBooleanExtra(EXTRA_ENABLED, false);
            Log.i(MainActivity.TAG, "ACTION_SET_DATA enabled=" + enabled);
            runAsync(appCtx, enabled ? "eth-on" : "eth-off");
        } else if (Intent.ACTION_BOOT_COMPLETED.equals(action)
                || Intent.ACTION_LOCKED_BOOT_COMPLETED.equals(action)) {
            boolean bootStart = bootStartEnabled(prefs);
            Log.i(MainActivity.TAG, "boot broadcast " + action + " auto_start=" + bootStart);
            runBoot(appCtx, bootStart);
        }
    }

    /** persist.lteswitch.boot_start wins; SharedPreferences is only a fallback when unset. */
    private static boolean bootStartEnabled(SharedPreferences prefs) {
        String prop = getprop(BOOT_PROP);
        if ("1".equals(prop)) return true;
        if ("0".equals(prop)) return false;
        return prefs.getBoolean("boot_start", false);
    }

    /** Fire-and-forget: extraction + root script execution in a detached root process. */
    private void runBoot(final Context appCtx, final boolean bootStart) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    if (!Extract.ensure(appCtx)) {
                        Log.e(MainActivity.TAG, "boot: asset extraction failed");
                        return;
                    }
                    String cmd = buildBootCmd(appCtx, bootStart);
                    Log.i(MainActivity.TAG, "boot: " + cmd);
                    // setsid/nohup detach the job so it survives the broadcast and this process.
                    Runtime.getRuntime().exec(new String[]{"/system/bin/su", "-c", cmd});
                } catch (Throwable t) {
                    Log.e(MainActivity.TAG, "boot: failed", t);
                }
            }
        }).start();
    }

    private void runAsync(final Context appCtx, final String subCmd) {
        final PendingResult pr = goAsync();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    if (Extract.ensure(appCtx)) {
                        String cmd = buildCmd(appCtx, subCmd);
                        Process p = Runtime.getRuntime().exec(new String[]{"/system/bin/su", "-c", cmd});
                        p.waitFor();
                    }
                } catch (Throwable t) {
                    Log.e(MainActivity.TAG, "run " + subCmd + " failed", t);
                } finally {
                    pr.finish();
                }
            }
        }).start();
    }

    /** Detached boot command: waits for the modem inside the script, logs to BOOT_LOG. */
    private static String buildBootCmd(Context context, boolean bootStart) {
        return env(context) + "BOOT_START=" + (bootStart ? "1" : "0")
                + " nohup setsid sh " + Extract.ctl(context) + " boot >> " + BOOT_LOG + " 2>&1 </dev/null &";
    }

    public static String buildCmd(Context context, String subCmd) {
        return env(context) + "sh " + Extract.ctl(context) + " " + subCmd;
    }

    private static String env(Context context) {
        SharedPreferences prefs = context.getSharedPreferences("lte", Context.MODE_PRIVATE);
        // Empty = let lte-ctl.sh auto-detect the APN (carrier DB -> modem profile -> ctlte).
        String apn = prefs.getString("apn", "");
        if (apn == null) apn = "";
        apn = apn.trim();
        if (!apn.isEmpty() && !apn.matches("[A-Za-z0-9._-]{1,100}")) apn = "";
        String val = prefs.getBoolean("validate", false) ? "1" : "0";
        return (apn.isEmpty() ? "" : "APN=" + apn + " ") + "VALIDATE=" + val + " ";
    }

    private static String getprop(String name) {
        try {
            Process p = Runtime.getRuntime().exec(new String[]{"/system/bin/getprop", name});
            BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()));
            StringBuilder sb = new StringBuilder();
            String l;
            while ((l = r.readLine()) != null) sb.append(l);
            p.waitFor();
            return sb.toString().trim();
        } catch (Throwable t) {
            return "";
        }
    }
}
