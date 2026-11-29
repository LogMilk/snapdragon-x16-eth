# Surface LTE Switch

> **English** · [中文](README_zh.md)

A self-contained **LSPosed module + root toolchain** that turns the **Qualcomm Snapdragon X16
LTE modem** on a **Surface Go 2 (and related Surface devices)** into **native cellular data**
on **Android-x86 / BlissOS** — ROMs built without RIL (`ro.radio.noril=yes`), where Android's
telephony stack never touches the modem.

The modem is presented to Android as a real `TRANSPORT_CELLULAR` network: status-bar LTE signal
bars, carrier name, data activity arrows and the Quick Settings mobile-data toggle all work,
Wi‑Fi and LTE coexist and switch automatically, and mobile data can be brought up on boot.

> **Version** `1.15-lsp` (versionCode 25, libxposed API 102) · tested on a Surface Go 2 LTE running
> BlissOS (Android 13, kernel `6.1.x-gloria-surface`), rooted with KernelSU and LSPosed 2.2.1
> (Zygisk).

---

## Features

### Native cellular (requires LSPosed)

- Hooks `android.net.NetworkAgent` in `system_server` and re-registers the LTE interface as
  `TRANSPORT_CELLULAR` (score **50** vs Wi‑Fi **60**, so Wi‑Fi wins while both are up and LTE
  takes over within milliseconds when Wi‑Fi drops).
- Injects a virtual SIM/subscription (`subId=1`, slot 0) and forwards the **real**
  IMEI / ICCID / IMSI / carrier / PLMN read from the modem over QMI.
- Status bar shows the native **LTE 4-bar icon**, carrier name (e.g. `CT`) and data activity;
  the Quick Settings **mobile-data toggle** stays in sync in both directions.
- Without LSPosed the app falls back to **plain-Ethernet mode** (Android sees a wired network;
  enabling LTE then disables Wi‑Fi, and disabling it restores Wi‑Fi).

### App

- **Module status badge** — native cellular mode vs. degraded Ethernet mode.
- **SIM & hardware card** — carrier/PLMN, IMEI, ICCID, IMSI, modem node. IMEI/ICCID/IMSI are
  masked by default and revealed by tapping the row.
- **Signal card** — 4-bar level plus live RSRP / RSRQ / RSSI / SNR.
- **Data control** — enable/disable mobile data, refresh status, restart the signal/SIM sync.
- **Settings** — auto-enable on boot, APN, connectivity-check URL workaround.
- **English / Chinese** UI (English is the default; non-Chinese locales fall back to English).

### Boot auto-start

- The switch state lives in the persistent property **`persist.lteswitch.boot_start`**
  (survives re-installs and is readable by a root shell), mirrored to `SharedPreferences`
  (`"lte"` / `boot_start`) for the UI.
- On `BOOT_COMPLETED` a **detached root job** (`nohup setsid`) waits up to 120 s for the USB
  modem to enumerate, re-enumerates it if the PDP context fails, retries up to three times and
  logs everything to `/data/local/tmp/lte-boot.log`.
- Because it does not run inside the app process, Android cannot kill it when the boot
  broadcast finishes.

### Quick Settings tile

- Tap to toggle; while on, the label shows the live **signal percentage** and the subtitle
  shows RSRP / RSRQ / SNR / operator.

### Self-contained

- Bundles `qmicli`, `mbim-proxy`, a glibc loader and the required libraries, extracts them on
  first use and runs them as root: **no Termux, no proot, no KernelSU module needed**.
- **Auto-discovery** — finds the modem by USB VID:PID (`045e:09a5`), locates the matching
  `/dev/cdc-wdmX` and the `cdc_ncm` data netdev, and picks a free `ethN` name.
- **Automatic APN** — resolved from the SIM operator's entry in Android's `apns-conf.xml`,
  then from the modem's provisioned 3GPP profile, then `ctlte`; a manually entered APN still
  takes precedence (and is the only candidate tried when set).

---

## Requirements

| | |
|---|---|
| Device | Surface with the **Qualcomm Snapdragon X16** LTE modem (Surface Go 2 LTE, Surface Go 1 LTE, Surface Pro 2017 LTE, …) |
| OS | **Android-x86 / BlissOS** built **without RIL** (`ro.radio.noril=yes`), **x86_64**, Android 13 |
| Kernel | must provide `cdc_mbim` / `cdc_ncm` / `cdc_wdm` and network namespaces |
| Root | **KernelSU** (or compatible root) — the **default permission profile is enough** |
| LSPosed | **required for native cellular mode**: **LSPosed 2.0+** (libxposed API 102; tested with 2.2.1). The legacy `de.robv.android.xposed` (API 93) entry is no longer supported |
| SIM | a working SIM — the modem may default to the **eSIM**; make sure the SIM you want is the active one |

### LSPosed scope

The scope is declared in **`meta/META-INF/xposed/scope.list`** (libxposed API 102 modules carry
their metadata in `META-INF/xposed/`, not in `xposed*` `<meta-data>`). Enable the module in
**LSPosed Manager** and check all three scopes (`staticScope=true` keeps the list fixed):

| Scope | What it does |
|---|---|
| `system` (system_server) | NetworkAgent → `TRANSPORT_CELLULAR`, TelephonyRegistry state pushes, service-provider broadcast |
| `com.android.phone` | virtual SIM/subscription, real IMEI/ICCID/IMSI forwarding |
| `com.android.systemui` | native LTE signal icon, carrier name, mobile-data toggle in Quick Settings |

After changing the scope or updating the APK, **reboot** so system processes pick it up.

### Root / KernelSU

Because every tool is **bundled inside the app**, KernelSU's **default App Profile works as‑is**
— no extra capabilities are needed. Just allow the app root access.

> If you use a hardened profile that drops capabilities and something fails, granting the list
> below also works:
> `CAP_DAC_OVERRIDE`, `CAP_DAC_READ_SEARCH`, `CAP_NET_ADMIN`, `CAP_NET_RAW`,
> `CAP_SYS_ADMIN`, `CAP_SETUID`, `CAP_SETGID`, `CAP_CHOWN`, `CAP_FOWNER`, `CAP_KILL`
> (or simply allow all capabilities).

---

## How it works

BlissOS/Android-x86 ships with `ro.radio.noril=yes`, so Android's telephony stack never
touches the modem. This app drives it directly:

1. **QMI over MBIM** — talks to `/dev/cdc-wdm0` using a bundled `qmicli` (a glibc binary
   executed through a bundled glibc loader, no proot required):
   - `--dms-set-operating-mode=online` (the modem otherwise sits in `shutting-down`),
   - `--wds-start-network=apn=<APN>,ip-type=4` to activate the PDP context (the APN is resolved
     automatically: SIM carrier entry in `apns-conf.xml` → modem 3GPP profile → `ctlte`),
   - `--wds-get-current-settings` to read the carrier IP / gateway / DNS,
   - `--nas-get-signal-info` / `--nas-get-serving-system` for the signal display.
2. **`cdc_ncm` buffer quirk** — before opening the control channel the driver's NTB buffer
   sizes are written (`rx_max`/`tx_max` = 16383 → 16384); without this the modem's MBIM
   control interface refuses to answer.
3. **Expose as Ethernet** — the data netdev is renamed to `eth0` (via a network-namespace
   round-trip so Android's `EthernetTracker` registers a *new* interface) and a static
   `IpConfiguration` is pushed through the hidden `EthernetManager.setConfiguration()` API
   (see `assets/lte/ethcli.jar`).
4. **Make it cellular** — LSPosed hooks rewrite the network's capabilities to
   `TRANSPORT_CELLULAR` in system_server, push matching `TelephonyRegistry` state, inject a
   virtual subscription in `com.android.phone`, and complete the picture in SystemUI
   (`isDataCapable`, `NetworkControllerImpl`, `DataUsageController`). That is what produces
   native signal bars, carrier name and the working mobile-data toggle.
5. **Keep telephony alive** — a small root loop re-reads signal/SIM values every 8 s and
   publishes them as `sys.lteswitch.*` properties, which the Xposed hooks consume.

The app extracts its bundled tools from `assets/` into its private directory on first use and
runs them as root.

---

## Install

1. Download the APK from the **Releases** page and install it.
2. In **KernelSU → Superuser**, allow root for **LTE Switch** (`com.logmilk.lteswitch`).
3. In **LSPosed Manager**, enable the module and check the scopes `system`,
   `com.android.phone` and `com.android.systemui` (shown as the recommended scope), then **reboot**.
4. Open **Settings → Quick Settings → Edit** and add the **LTE** tile.
5. Open the **LTE Switch** app once to review status, optionally set an **APN** override and
   enable **auto-enable mobile data on boot**.

## Usage

- **Tile** — tap to toggle. When on, the label shows `LTE 78%` (percentage derived from RSRP;
  −140 dBm = 0 %, −70 dBm = 100 %) and the subtitle shows the current metrics.
- **App**
  - **Enable Mobile Data** — turns LTE on/off. With LSPosed active it coexists with Wi‑Fi;
    in fallback Ethernet mode it disables Wi‑Fi while on.
  - **Refresh Status** — reloads every card.
  - **Restart Sync** — restarts the background signal/SIM sync loop (single instance).
  - **Auto-enable mobile data on boot** — persists to `persist.lteswitch.boot_start`.
  - **APN** — leave empty to auto-detect (the effective APN is shown in the *Network* card);
    type one only to override the detected value.
  - *Repoint system connectivity-check URLs* — makes Android's validation use a
    China-reachable endpoint (avoids a false “no internet” badge when Google is blocked).

---

## Building from source

The project builds with the Android SDK build-tools directly (no Gradle):

Requires **JDK 17** (the libxposed API 102 jar is Java 17 bytecode, so the hook classes compile
with `--release 17`; the rest of the app still uses `--release 8`) and Android SDK build-tools.
`build.bat` locates the project from its own path and auto-detects the SDK/JDK; override with
`ANDROID_HOME`, `JAVA_HOME`, `BUILD_TOOLS` or `ANDROID_JAR`.

```
build.bat        # aapt2 → javac(app) → javac(xposed) → d8 → zipalign → apksigner → lteswitch.apk
```

> **Always bump `android:versionCode`** in `AndroidManifest.xml` when you change anything under
> `assets/` or `res/`. `Extract.ensure()` only re-extracts the bundled script/tools when the
> installed versionCode differs, so otherwise devices keep running the old script.

Layout:

```
AndroidManifest.xml
libs/
  api-102.0.0-classes.jar   # libxposed API 102 (compileOnly; provided at runtime by LSPosed)
  api-102.0.0.aar / .pom    # upstream artifact, for provenance / re-extraction
meta/META-INF/xposed/
  module.prop               # minApiVersion/targetApiVersion=102, staticScope, exceptionMode
  scope.list                # system / com.android.phone / com.android.systemui
  java_init.list            # → com.logmilk.lteswitch.xposed.HookEntry
assets/
  lte/lte-ctl.sh             # root control script (QMI/MBIM, sync loop, boot)
  lte/ethcli.jar             # root helper calling hidden EthernetManager
  qmi/                       # ld-linux + qmicli + mbim-proxy + libs
res/values/strings.xml       # English (default)
res/values-zh[-rCN]/…        # Chinese
src/com/logmilk/lteswitch/
  MainActivity.java  LteTile.java  LteReceiver.java  Extract.java
  xposed/{HookEntry,SystemServerHook,PhoneHook,SystemUiHook,TelephonyStateBuilder}.java
  xposed/bridge/{Hooks,MethodHook,HookParam,Reflect,XLog}.java
```

`assets/qmi/` is populated from a Debian rootfs: copy `ld-linux-x86-64.so.2`,
`libqmi-glib`, `libmbim-glib`, `libglib-2.0`, `libgio-2.0`, `libgobject-2.0`,
`libgmodule-2.0`, `libqrtr-glib`, `libc`, `libpcre2-8`, `libz`, `libm`, `libmount`,
`libselinux`, `libffi`, `libblkid`, `qmicli` and `mbim-proxy` out of the `libqmi-utils` /
`libmbim-utils` packages.

---

## Troubleshooting

**Auto-start does not bring LTE up after a reboot**
Check, in order:

```sh
getprop persist.lteswitch.boot_start        # 1 = enabled
cat /data/local/tmp/lte-boot.log            # [boot] lines with timestamps
logcat -d -s LteSwitch | tail               # did the BOOT_COMPLETED handler run?
getprop sys.lteswitch.active                # 1 = LTE interface is up
```

If the boot log is missing, the receiver never ran: verify root access, that the app is not
force-stopped, and `dumpsys package com.logmilk.lteswitch | grep LteReceiver`.
Note that some ROMs/LSPosed builds redirect module-app preferences to
`/data/misc/apexdata/…/prefs/<pkg>/lte.xml` — this is why the persistent property, not
SharedPreferences, is the authoritative boot flag.

**Status bar shows no signal bars / “no service”**
The LSPosed scopes are missing or the module was not re-enabled after an update. Check
`getprop sys.lteswitch.hook` (should be `1` when the system hook is active), enable the
`system`, `com.android.phone` and `com.android.systemui` scopes in LSPosed Manager and reboot.

**Where are the module logs?**
With libxposed API 102, `module.log()` goes to LSPosed's own log instead of logcat:

```sh
su -c 'grep LteSwitchHook /data/adb/lspd/log/verbose_*.log | tail'
```

A healthy boot shows `module loaded: process=… api=102 framework=LSPosed …` followed by one
`hooked …` line per method; if those lines are absent the module was not injected into that
process.

**Tile shows “Extract failed” / nothing happens**
Make sure the app has root, then reopen the tile (the first tap also extracts ~13 MB).

**`ERR: no IPv4 from modem` / LTE has no internet**
The QMI session was stale or wedged. The script re-enumerates the modem and retries; if it
still fails, toggle LTE off/on again. A stale session (IP present but no data) is detected via
a ping and re-established automatically.

**Android shows “no internet” although data works**
The network is only *partially* validated because Google's probe endpoints are blocked.
Enable *Repoint system connectivity-check URLs* in the app.

**Turning LTE on drops Wi‑Fi**
Only in fallback Ethernet mode (LSPosed inactive). With the module active, Wi‑Fi and LTE
coexist; if Wi‑Fi still drops, the hook is not running — see the scope check above.

---

## Limitations

- Only for devices with this **Qualcomm Snapdragon X16** modem and an **x86_64**
  Android‑x86/BlissOS build (no RIL). Other ROMs/ABIs need porting.
- Requires **root** (KernelSU); native cellular mode additionally requires **LSPosed 2.0+**
  (libxposed API 102).
- The bundled `qmicli` / `mbim-proxy` are **x86_64 glibc** binaries run through a shipped
  glibc loader.
- `LOCKED_BOOT_COMPLETED` (pre-unlock boot) is not supported yet: the receiver is not
  `directBootAware`, so auto-start happens after the user unlock (`BOOT_COMPLETED`).

---

## Credits & References

- [linux-surface – Surface Go 2 wiki](https://github.com/linux-surface/linux-surface/wiki/Surface-Go-2)
- [linux-surface issue #306 – LTE/4G/mobile support](https://github.com/jakeday/linux-surface/issues/306)
  (the `cdc_ncm` buffer-size fix)
- [kepi.cz – Surface Go 2 and LTE modem](https://kepi.cz/surface-go-2-lte-modem)

## License

The app's own source is released under the **MIT License** (see `LICENSE`).

> **Note on bundled binaries:** `assets/qmi/` contains `qmicli`, `mbim-proxy` and their
> dependencies from **libqmi** and **libmbim** (LGPL‑2.1+ / GPL‑2.0+), plus a glibc loader
> and runtime libraries from **glibc** (LGPL‑2.1+). If you redistribute the APK you must
> comply with those licenses (include the texts / offer sources as required).
