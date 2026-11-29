package com.logmilk.lteswitch;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.InputType;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.HashMap;
import java.util.Map;

/**
 * Modern management screen for Surface Snapdragon X16 LTE.
 * Displays native cellular integration status, SIM & hardware IDs,
 * real-time cellular signal metrics, and data/boot options.
 */
public class MainActivity extends Activity {
    /** Shared tag for logcat diagnostics (adb/ssh: logcat -s LteSwitch). */
    public static final String TAG = "LteSwitch";

    private final Map<String, TextView> rows = new HashMap<String, TextView>();

    /** IMEI / ICCID / IMSI are masked until the row (or the value) is tapped. */
    private static final String[] SENSITIVE_KEYS = {"imei", "iccid", "imsi"};
    private static final String MASK = "\u2022\u2022\u2022\u2022\u2022\u2022\u2022\u2022\u2022\u2022\u2022\u2022";
    private final Map<String, Boolean> revealed = new HashMap<String, Boolean>();
    private final Map<String, String> rawValues = new HashMap<String, String>();

    private EditText etApn;
    private Switch swBoot, swValidate, swLte;
    private TextView tvTitle, tvHookBadge, tvHookDesc, tvSignalLevel, tvLteSub;
    private LinearLayout cardHook;
    private SharedPreferences prefs;
    private volatile boolean busy = false;
    /** Guards programmatic setChecked() so it does not re-enter the listeners. */
    private boolean suppressChecks = false;

    private int c(String name, int fb) {
        int id = getResources().getIdentifier(name, "attr", "android");
        if (id == 0) return fb;
        TypedValue tv = new TypedValue();
        if (getTheme().resolveAttribute(id, tv, true)) {
            if (tv.type >= TypedValue.TYPE_FIRST_COLOR_INT && tv.type <= TypedValue.TYPE_LAST_COLOR_INT) return tv.data;
            if (tv.resourceId != 0) { try { return getColor(tv.resourceId); } catch (Exception ignored) { } }
        }
        return fb;
    }
    private int surface()   { return c("colorSurface", c("colorBackground", 0xFF121318)); }
    private int onSurface() { return c("colorOnSurface", c("colorForeground", 0xFFE6E8EE)); }
    private int onSurfaceV(){ return c("colorOnSurfaceVariant", 0xFF8B93A7); }
    private int outline()   { return c("colorOutline", 0xFF3A3F4B); }
    private int tonal()     { return c("colorSecondaryContainer", 0xFF2A2F3A); }
    private int onTonal()   { return c("colorOnSecondaryContainer", onSurface()); }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences("lte", Context.MODE_PRIVATE);
        setContentView(build());
        refresh();
    }

    private View build() {
        ScrollView sc = new ScrollView(this);
        sc.setBackgroundColor(surface());
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int p = dp(20);
        root.setPadding(p, dp(24), p, dp(32));
        sc.addView(root);

        // App Title & Subtitle
        tvTitle = new TextView(this);
        tvTitle.setText(R.string.title_idle);
        tvTitle.setTextSize(24);
        tvTitle.setTextColor(onSurface());
        tvTitle.setTypeface(null, Typeface.BOLD);
        root.addView(tvTitle);

        TextView sub = new TextView(this);
        sub.setText(R.string.subtitle);
        sub.setTextSize(13);
        sub.setTextColor(onSurfaceV());
        sub.setPadding(0, dp(2), 0, dp(14));
        root.addView(sub);

        // 1. LSPosed Module Status Card
        cardHook = card();
        tvHookBadge = new TextView(this);
        tvHookBadge.setTextSize(15);
        tvHookBadge.setTypeface(null, Typeface.BOLD);
        tvHookBadge.setText(R.string.hook_inactive);
        cardHook.addView(tvHookBadge);

        tvHookDesc = new TextView(this);
        tvHookDesc.setTextSize(12);
        tvHookDesc.setTextColor(onSurfaceV());
        tvHookDesc.setText(R.string.hook_inactive_desc);
        tvHookDesc.setPadding(0, dp(4), 0, 0);
        cardHook.addView(tvHookDesc);
        root.addView(cardHook);

        // 2. SIM & Hardware Identity Card
        LinearLayout simCard = card();
        simCard.addView(header(R.string.sec_sim));
        row(simCard, "carrier", R.string.f_carrier);
        row(simCard, "plmn", R.string.f_plmn);
        row(simCard, "imei", R.string.f_imei);
        row(simCard, "iccid", R.string.f_iccid);
        row(simCard, "imsi", R.string.f_imsi);
        row(simCard, "modem_node", R.string.f_modem_node);
        root.addView(simCard);

        // 3. Cellular Signal Card
        LinearLayout sigCard = card();
        sigCard.addView(header(R.string.sec_signal));

        tvSignalLevel = new TextView(this);
        tvSignalLevel.setTextSize(16);
        tvSignalLevel.setTypeface(null, Typeface.BOLD);
        tvSignalLevel.setTextColor(onSurface());
        tvSignalLevel.setText(R.string.signal_reading);
        tvSignalLevel.setPadding(0, 0, 0, dp(8));
        sigCard.addView(tvSignalLevel);

        row(sigCard, "rsrp", R.string.f_rsrp);
        row(sigCard, "rsrq", R.string.f_rsrq);
        row(sigCard, "rssi", R.string.f_rssi);
        row(sigCard, "snr", R.string.f_snr);
        row(sigCard, "sig_reg", R.string.f_reg);
        root.addView(sigCard);

        // 4. Data Control Card
        LinearLayout ctrlCard = card();
        ctrlCard.addView(header(R.string.sec_control));

        swLte = new Switch(this);
        swLte.setText(R.string.lte_toggle);
        swLte.setTextSize(15);
        swLte.setTextColor(onSurface());
        swLte.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton v, boolean on) {
                if (busy) return;
                act(on ? "eth-on" : "eth-off", getString(on ? R.string.busy_on : R.string.busy_off));
            }
        });
        ctrlCard.addView(swLte);

        tvLteSub = new TextView(this);
        tvLteSub.setTextSize(12);
        tvLteSub.setTextColor(onSurfaceV());
        tvLteSub.setText(R.string.lte_toggle_sub_hook);
        tvLteSub.setPadding(0, dp(2), 0, dp(12));
        ctrlCard.addView(tvLteSub);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);

        Button bRefresh = button(getString(R.string.refresh), tonal(), onTonal());
        LinearLayout.LayoutParams lpBtn1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lpBtn1.rightMargin = dp(6);
        bRefresh.setLayoutParams(lpBtn1);
        bRefresh.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) { refresh(); }
        });
        btnRow.addView(bRefresh);

        Button bRestartSync = button(getString(R.string.restart_sync), tonal(), onTonal());
        LinearLayout.LayoutParams lpBtn2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lpBtn2.leftMargin = dp(6);
        bRestartSync.setLayoutParams(lpBtn2);
        bRestartSync.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        su("sh " + Extract.ctl(MainActivity.this) + " restart-sync");
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                toast(getString(R.string.sync_restarted));
                                refresh();
                            }
                        });
                    }
                }).start();
            }
        });
        btnRow.addView(bRestartSync);

        ctrlCard.addView(btnRow);
        root.addView(ctrlCard);

        // 5. Settings Card
        LinearLayout setCard = card();
        setCard.addView(header(R.string.sec_settings));

        // Boot auto-start switch
        swBoot = new Switch(this);
        swBoot.setText(R.string.boot_start);
        swBoot.setTextSize(15);
        swBoot.setTextColor(onSurface());
        swBoot.setChecked(bootStartEnabled());
        swBoot.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton v, boolean on) {
                if (suppressChecks) return;
                persistBootStart(on);
            }
        });
        setCard.addView(swBoot);

        TextView tvBootDesc = new TextView(this);
        tvBootDesc.setText(R.string.boot_start_desc);
        tvBootDesc.setTextSize(12);
        tvBootDesc.setTextColor(onSurfaceV());
        tvBootDesc.setPadding(0, dp(2), 0, dp(14));
        setCard.addView(tvBootDesc);

        // APN Input & Save
        TextView tvApnLabel = new TextView(this);
        tvApnLabel.setText(R.string.f_apn);
        tvApnLabel.setTextSize(13);
        tvApnLabel.setTextColor(onSurfaceV());
        setCard.addView(tvApnLabel);

        LinearLayout apnRow = new LinearLayout(this);
        apnRow.setOrientation(LinearLayout.HORIZONTAL);
        apnRow.setGravity(Gravity.CENTER_VERTICAL);

        etApn = new EditText(this);
        etApn.setHint(R.string.apn_auto_hint);
        etApn.setText(prefs.getString("apn", ""));
        etApn.setInputType(InputType.TYPE_CLASS_TEXT);
        etApn.setTextColor(onSurface());
        etApn.setTextSize(14);
        LinearLayout.LayoutParams lpApn = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lpApn.rightMargin = dp(8);
        etApn.setLayoutParams(lpApn);
        apnRow.addView(etApn);

        Button saveApn = button(getString(R.string.save_apn), tonal(), onTonal());
        saveApn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String apn = etApn.getText().toString().trim();
                if (!apn.isEmpty() && !apn.matches("[A-Za-z0-9._-]{1,100}")) {
                    etApn.setError(getString(R.string.apn_auto_hint));
                    return;
                }
                if (apn.isEmpty()) {
                    // Empty = auto-detect (SIM operator APN -> modem profile -> ctlte).
                    prefs.edit().remove("apn").commit();
                    toast(getString(R.string.apn_auto_saved));
                } else {
                    prefs.edit().putString("apn", apn).commit();
                    toast(getString(R.string.apn_saved));
                }
            }
        });
        apnRow.addView(saveApn);
        setCard.addView(apnRow);

        // Connectivity validation switch
        swValidate = new Switch(this);
        swValidate.setText(R.string.validate);
        swValidate.setTextSize(14);
        swValidate.setTextColor(onSurface());
        swValidate.setChecked(prefs.getBoolean("validate", false));
        swValidate.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton v, boolean on) {
                if (suppressChecks) return;
                boolean ok = prefs.edit().putBoolean("validate", on).commit();
                Log.i(TAG, "pref validate=" + on + " commit=" + ok);
            }
        });
        setCard.addView(swValidate, lp(dp(12), dp(4)));

        root.addView(setCard);

        // 6. Network & Interfaces Technical Card
        LinearLayout netCard = card();
        netCard.addView(header(R.string.sec_network));
        row(netCard, "root", R.string.f_root);
        row(netCard, "modem", R.string.f_modem);
        row(netCard, "wdm", R.string.f_wdm);
        row(netCard, "net", R.string.f_net);
        row(netCard, "eth", R.string.f_eth);
        row(netCard, "wifi", R.string.f_wifi);
        row(netCard, "default", R.string.f_default);
        row(netCard, "wlan_ip", R.string.f_wlan_ip);
        row(netCard, "wwan_ip", R.string.f_wwan_ip);
        row(netCard, "apn", R.string.f_apn);
        root.addView(netCard);

        return sc;
    }

    private TextView header(int res) {
        TextView h = new TextView(this);
        h.setText(res);
        h.setTextSize(15);
        h.setTextColor(onSurface());
        h.setTypeface(null, Typeface.BOLD);
        h.setPadding(0, 0, 0, dp(8));
        return h;
    }

    private void act(final String cmd, final String msg) {
        if (busy) return;
        busy = true;
        tvTitle.setText(msg);
        new Thread(new Runnable() {
            @Override
            public void run() {
                Extract.ensure(MainActivity.this);
                String fullCmd = LteReceiver.buildCmd(MainActivity.this, cmd);
                su(fullCmd);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        busy = false;
                        tvTitle.setText(R.string.title_idle);
                        refresh();
                    }
                });
            }
        }).start();
    }

    private void refresh() {
        new Thread(new Runnable() {
            @Override
            public void run() {
                Extract.ensure(MainActivity.this);
                final String rootOut = su("id");
                final boolean granted = rootOut.contains("uid=0");

                // Query info and props in one su batch
                String batchCmd = "sh " + Extract.ctl(MainActivity.this) + " info"
                        + "\necho '---PROPS---'"
                        + "\ngetprop sys.lteswitch.hook"
                        + "\ngetprop sys.lteswitch.imei"
                        + "\ngetprop sys.lteswitch.iccid"
                        + "\ngetprop sys.lteswitch.imsi"
                        + "\ngetprop sys.lteswitch.operator"
                        + "\ngetprop sys.lteswitch.plmn"
                        + "\ngetprop sys.lteswitch.rsrp"
                        + "\ngetprop sys.lteswitch.rsrq"
                        + "\ngetprop sys.lteswitch.snr"
                        + "\ngetprop sys.lteswitch.rssi"
                        + "\ngetprop sys.lteswitch.active"
                        + "\ngetprop persist.lteswitch.boot_start";

                String combinedOut = su(batchCmd);
                final Map<String, String> info = new HashMap<String, String>();
                final Map<String, String> props = new HashMap<String, String>();

                String[] parts = combinedOut.split("---PROPS---");
                if (parts.length > 0) {
                    for (String l : parts[0].split("\n")) {
                        int i = l.indexOf('=');
                        if (i > 0) info.put(l.substring(0, i).trim(), l.substring(i + 1).trim());
                    }
                }
                if (parts.length > 1) {
                    String[] propLines = parts[1].trim().split("\n");
                    if (propLines.length > 0) props.put("hook", propLines[0].trim());
                    if (propLines.length > 1) props.put("imei", propLines[1].trim());
                    if (propLines.length > 2) props.put("iccid", propLines[2].trim());
                    if (propLines.length > 3) props.put("imsi", propLines[3].trim());
                    if (propLines.length > 4) props.put("operator", propLines[4].trim());
                    if (propLines.length > 5) props.put("plmn", propLines[5].trim());
                    if (propLines.length > 6) props.put("rsrp", propLines[6].trim());
                    if (propLines.length > 7) props.put("rsrq", propLines[7].trim());
                    if (propLines.length > 8) props.put("snr", propLines[8].trim());
                    if (propLines.length > 9) props.put("rssi", propLines[9].trim());
                    if (propLines.length > 10) props.put("active", propLines[10].trim());
                    if (propLines.length > 11) props.put("boot_prop", propLines[11].trim());
                }

                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        // 1. Root & Hook status
                        set("root", granted ? getString(R.string.root_granted) : getString(R.string.root_denied, trim(rootOut)));

                        boolean isHookActive = "1".equals(props.get("hook"));
                        updateHookBadge(isHookActive);
                        tvLteSub.setText(isHookActive ? R.string.lte_toggle_sub_hook : R.string.lte_toggle_sub_legacy);

                        // 2. SIM & Hardware info
                        String op = props.get("operator");
                        String plmn = props.get("plmn");
                        String carrierDisplay = (op != null && !op.isEmpty()) ? op : "-";
                        if (plmn != null && !plmn.isEmpty()) {
                            carrierDisplay = carrierDisplay.equals("-") ? plmn : (carrierDisplay + " (" + plmn + ")");
                        }
                        set("carrier", carrierDisplay);
                        set("plmn", plmn);
                        set("imei", props.get("imei"));
                        set("iccid", props.get("iccid"));
                        set("imsi", props.get("imsi"));

                        String wdmNode = info.get("wdm");
                        String modemNode = (wdmNode != null && !wdmNode.isEmpty()) ? ("045e:09a5 (" + wdmNode + ")") : "045e:09a5";
                        set("modem_node", modemNode);

                        // 3. Signal Card
                        updateSignal(props);

                        // 4. Network interface info
                        for (Map.Entry<String, String> e : info.entrySet()) {
                            if ("wifi".equals(e.getKey())) {
                                boolean on = "connected".equals(e.getValue());
                                set("wifi", getString(on ? R.string.st_connected : R.string.st_disconnected));
                            } else {
                                set(e.getKey(), e.getValue());
                            }
                        }

                        // Switch state
                        String eth = info.get("eth");
                        boolean active = "1".equals(props.get("active")) || (eth != null && !eth.isEmpty());
                        busy = true;
                        swLte.setChecked(active);
                        busy = false;

                        // Boot auto-start switch: persist prop is authoritative, prefs is the fallback
                        String bootProp = props.get("boot_prop");
                        boolean bootOn = "1".equals(bootProp);
                        if (bootProp == null || bootProp.isEmpty()) {
                            bootOn = prefs.getBoolean("boot_start", false);
                        }
                        suppressChecks = true;
                        swBoot.setChecked(bootOn);
                        suppressChecks = false;
                    }
                });
            }
        }).start();
    }

    /** Reads the boot flag; the persisted prop wins over SharedPreferences when set. */
    private boolean bootStartEnabled() {
        return prefs.getBoolean("boot_start", false);
    }

    /**
     * Persists the boot Auto-Start toggle twice:
     *  1. SharedPreferences with commit() (so failures are detectable, unlike apply()).
     *  2. persist.lteswitch.boot_start via root, which survives reboots and is readable by
     *     the boot receiver's root shell even if app data is not ready yet.
     */
    private void persistBootStart(final boolean on) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                boolean ok = prefs.edit().putBoolean("boot_start", on).commit();
                String out = su("setprop persist.lteswitch.boot_start " + (on ? "1" : "0")
                        + "; getprop persist.lteswitch.boot_start");
                final String prop = trim(out);
                Log.i(TAG, "boot_start=" + on + " prefsCommit=" + ok + " prop=" + prop);
                final boolean saved = "1".equals(prop) || "0".equals(prop);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (!saved) {
                            toast(getString(R.string.boot_save_failed));
                        } else {
                            toast(getString(on ? R.string.boot_saved_on : R.string.boot_saved_off));
                        }
                    }
                });
            }
        }).start();
    }

    private void updateHookBadge(boolean active) {
        GradientDrawable gd = new GradientDrawable();
        gd.setCornerRadius(dp(16));
        if (active) {
            gd.setColor(0xFF132B1A); // Dark green container
            gd.setStroke(dp(1), 0xFF2E7D32); // Green border
            cardHook.setBackground(gd);
            tvHookBadge.setText(R.string.hook_active);
            tvHookBadge.setTextColor(0xFF4CAF50); // Bright green
            tvHookDesc.setText(R.string.hook_active_desc);
        } else {
            gd.setColor(0xFF2B2213); // Dark amber container
            gd.setStroke(dp(1), 0xFFF57C00); // Amber border
            cardHook.setBackground(gd);
            tvHookBadge.setText(R.string.hook_inactive);
            tvHookBadge.setTextColor(0xFFFFA726); // Bright amber
            tvHookDesc.setText(R.string.hook_inactive_desc);
        }
    }

    private void updateSignal(Map<String, String> props) {
        String rsrpStr = props.get("rsrp");
        String rsrqStr = props.get("rsrq");
        String rssiStr = props.get("rssi");
        String snrStr = props.get("snr");

        int rsrp = -999;
        try {
            if (rsrpStr != null && !rsrpStr.isEmpty()) rsrp = Integer.parseInt(rsrpStr.trim());
        } catch (Exception ignored) { }

        if (rsrp == -999 || rsrp == 0) {
            tvSignalLevel.setText(R.string.sig_level_0);
            tvSignalLevel.setTextColor(onSurfaceV());
            set("rsrp", "-");
            set("rsrq", "-");
            set("rssi", "-");
            set("snr", "-");
            set("sig_reg", "-");
            return;
        }

        // Android LTE RSRP Level Mapping
        int levelTextRes;
        int levelColor;
        if (rsrp >= -95) {
            levelTextRes = R.string.sig_level_4;
            levelColor = 0xFF4CAF50; // Green
        } else if (rsrp >= -105) {
            levelTextRes = R.string.sig_level_3;
            levelColor = 0xFF8BC34A; // Light green
        } else if (rsrp >= -115) {
            levelTextRes = R.string.sig_level_2;
            levelColor = 0xFFFFC107; // Yellow
        } else if (rsrp >= -128) {
            levelTextRes = R.string.sig_level_1;
            levelColor = 0xFFFF9800; // Orange
        } else {
            levelTextRes = R.string.sig_level_0;
            levelColor = 0xFFF44336; // Red
        }

        tvSignalLevel.setText(levelTextRes);
        tvSignalLevel.setTextColor(levelColor);

        set("rsrp", rsrpStr + " dBm");
        set("rsrq", (rsrqStr != null && !rsrqStr.isEmpty()) ? (rsrqStr + " dB") : "-");
        set("rssi", (rssiStr != null && !rssiStr.isEmpty()) ? (rssiStr + " dBm") : "-");
        set("snr", (snrStr != null && !snrStr.isEmpty()) ? (snrStr + " dB") : "-");
        set("sig_reg", getString(R.string.st_connected));
    }

    private void set(String key, String val) {
        TextView t = rows.get(key);
        if (t == null) return;
        String v = (val == null || val.isEmpty()) ? "-" : val;
        if (isSensitive(key)) {
            rawValues.put(key, v);
            boolean show = Boolean.TRUE.equals(revealed.get(key));
            boolean hasValue = !"-".equals(v);
            t.setText(show || !hasValue ? v : MASK);
            t.setContentDescription(show || !hasValue ? null : getString(R.string.reveal_hint));
        } else {
            t.setText(v);
        }
    }

    private static boolean isSensitive(String key) {
        for (String k : SENSITIVE_KEYS) {
            if (k.equals(key)) return true;
        }
        return false;
    }

    private String trim(String s) {
        s = s == null ? "" : s.replace("\n", " ").trim();
        return s.length() > 40 ? s.substring(0, 40) : s;
    }

    private void row(LinearLayout parent, String key, int labelRes) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setPadding(0, dp(5), 0, dp(5));

        TextView k = new TextView(this);
        k.setText(labelRes);
        k.setTextSize(14);
        k.setTextColor(onSurfaceV());
        k.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        r.addView(k);

        TextView v = new TextView(this);
        v.setText("-");
        v.setTextSize(14);
        v.setTextColor(onSurface());
        v.setGravity(Gravity.END);
        r.addView(v);

        if (isSensitive(key)) {
            v.setTypeface(Typeface.MONOSPACE);
            v.setPadding(dp(6), dp(2), dp(6), dp(2));
            View.OnClickListener reveal = new View.OnClickListener() {
                @Override
                public void onClick(View clicked) {
                    boolean show = !Boolean.TRUE.equals(revealed.get(key));
                    revealed.put(key, show);
                    String raw = rawValues.get(key);
                    set(key, raw == null ? "-" : raw);
                }
            };
            v.setOnClickListener(reveal);
            r.setOnClickListener(reveal);
        }

        rows.put(key, v);
        parent.addView(r);
    }

    private LinearLayout card() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(tonal());
        bg.setCornerRadius(dp(18));
        bg.setStroke(dp(1), outline());
        l.setBackground(bg);
        l.setPadding(dp(16), dp(14), dp(16), dp(14));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(14);
        l.setLayoutParams(lp);
        return l;
    }

    private Button button(String text, int bg, int fg) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(fg);
        b.setTextSize(13);
        b.setAllCaps(false);
        GradientDrawable g = new GradientDrawable();
        g.setColor(bg);
        g.setCornerRadius(dp(20));
        b.setBackground(g);
        return b;
    }

    private LinearLayout.LayoutParams lp(int top, int bottom) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = top;
        lp.bottomMargin = bottom;
        return lp;
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    private String su(String cmd) {
        try {
            Process pr = Runtime.getRuntime().exec(new String[]{"/system/bin/su", "-c", cmd + " 2>&1"});
            BufferedReader r = new BufferedReader(new InputStreamReader(pr.getInputStream()));
            StringBuilder sb = new StringBuilder();
            String l;
            while ((l = r.readLine()) != null) sb.append(l).append('\n');
            pr.waitFor();
            return sb.toString();
        } catch (Exception e) {
            return "err:" + e;
        }
    }
}
