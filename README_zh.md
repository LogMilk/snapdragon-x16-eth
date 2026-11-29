# Surface LTE Switch

> [English](README.md) · **中文**

一个**自包含的 LSPosed 模块 + root 工具链**，让 **Surface Go 2（及同模组的 Surface 设备）**
上的 **Qualcomm Snapdragon X16 LTE 调制解调器** 在 **Android-x86 / BlissOS** 上成为
**原生蜂窝移动数据** —— 这类系统没有 RIL（`ro.radio.noril=yes`），Android 电话栈根本不碰这个
调制解调器。

模组会被注册为真正的 `TRANSPORT_CELLULAR` 网络：状态栏原生 LTE 信号格、运营商名称、
数据活动箭头、快捷设置里的移动数据开关都能正常工作；Wi‑Fi 与 LTE 可以共存并自动切换，
还可以在开机后自动拉起移动数据。

> **版本** `1.15-lsp`（versionCode 25，libxposed API 102）· 测试环境：Surface Go 2 LTE + BlissOS
>（Android 13，内核 `6.1.x-gloria-surface`），KernelSU root + LSPosed 2.2.1（Zygisk）。

---

## 功能

### 原生蜂窝网络（需要 LSPosed）

- Hook `system_server` 里的 `android.net.NetworkAgent`，把 LTE 接口改注册为
  `TRANSPORT_CELLULAR`（Score **50**，低于 Wi‑Fi 的 **60**：两者都在线时走 Wi‑Fi，
  Wi‑Fi 断开后毫秒级切回 LTE）。
- 注入虚拟 SIM / 订阅（`subId=1`、slot 0），并转发通过 QMI 读到的**真实**
  IMEI / ICCID / IMSI / 运营商 / PLMN。
- 状态栏显示原生 **LTE 4 格信号图标**、运营商名称（如 `CT`）与数据活动箭头；
  快捷设置里的**移动数据开关**双向联动。
- 没有 LSPosed 时回退为**纯以太网模式**（Android 视作有线网络；此时开启 LTE 会关闭 Wi‑Fi，
  关闭 LTE 会恢复 Wi‑Fi）。

### 应用界面

- **模块状态徽标**：原生蜂窝模式 / 降级以太网模式。
- **SIM 与硬件卡片**：运营商 / PLMN、IMEI、ICCID、IMSI、调制解调器节点；IMEI/ICCID/IMSI
  默认打码，点击该行后才显示。
- **信号卡片**：信号格等级 + 实时 RSRP / RSRQ / RSSI / SNR。
- **数据控制**：启用/关闭移动数据、刷新状态、重启信号与 SIM 同步。
- **设置**：开机自动启用移动数据、APN、连通性校验地址重定向。
- **中英双语界面**（默认英文；非中文系统回退英文）。

### 开机自启

- 开关状态保存在持久化属性 **`persist.lteswitch.boot_start`**（跨重装、root 可直接读取），
  同时镜像到 `SharedPreferences`（`"lte"` / `boot_start`）供界面回显。
- 收到 `BOOT_COMPLETED` 后启动一个**脱离应用进程的 root 任务**（`nohup setsid`）：
  最多等待 120 秒让 USB 调制解调器枚举完成，PDP 失败时自动重新枚举，最多重试 3 次，
  全过程写入 `/data/local/tmp/lte-boot.log`。
- 因为它不在应用进程里跑，系统在开机广播结束后回收应用也不会中断拨号。

### 快捷设置磁贴

- 点按开关 LTE；开启时标题显示实时**信号百分比**，副标题显示 RSRP / RSRQ / SNR / 运营商。

### 自包含

- 内置 `qmicli`、`mbim-proxy`、glibc 加载器与所需库，首次使用自动解包并以 root 运行：
  **不需要 Termux、不需要 proot、不需要 KernelSU 模块**。
- **自动发现**：按 USB VID:PID（`045e:09a5`）找到调制解调器，定位对应的 `/dev/cdc-wdmX`
  与 `cdc_ncm` 数据网卡，并自动选择空闲的 `ethN` 名称。
- **APN 自动获取**：优先用 SIM 运营商在 Android `apns-conf.xml` 里的默认 APN，其次用调制解调器
  已配置的 3GPP profile，最后回退 `ctlte`；手动填写的 APN 优先，且填写后只尝试该值。

---

## 运行要求

| | |
|---|---|
| 设备 | 搭载 **Qualcomm Snapdragon X16** 调制解调器的 Surface（Surface Go 2 LTE、Surface Go 1 LTE、Surface Pro 2017 LTE 等） |
| 系统 | **Android-x86 / BlissOS**，**无 RIL**（`ro.radio.noril=yes`），**x86_64**，Android 13 |
| 内核 | 需要 `cdc_mbim` / `cdc_ncm` / `cdc_wdm` 与网络命名空间（netns） |
| Root | **KernelSU**（或等价 root）—— **默认权限配置即可** |
| LSPosed | **原生蜂窝模式必需**：LSPosed **2.0+**（支持 libxposed API 102，实测 2.2.1）。旧版 `de.robv.android.xposed`（API 93）入口已不再支持 |
| SIM | 可用的 SIM 卡 —— 该调制解调器可能默认使用 **eSIM**，请确认目标 SIM 是"当前激活"的那张 |

### LSPosed 作用域

作用域声明在 **`meta/META-INF/xposed/scope.list`**（模块使用 libxposed API 102，元数据不再是
`xposed*` 的 `<meta-data>`）。在 **LSPosed Manager** 中启用模块后，勾选下面三项（`staticScope=true`
会把它作为固定作用域）：

| 作用域 | 作用 |
|---|---|
| `system`（system_server） | NetworkAgent → `TRANSPORT_CELLULAR`、TelephonyRegistry 状态推送、服务商广播 |
| `com.android.phone` | 虚拟 SIM / 订阅、真实 IMEI / ICCID / IMSI 转发 |
| `com.android.systemui` | 原生 LTE 信号图标、运营商名称、快捷设置中的移动数据开关 |

修改作用域或升级 APK 后需要**重启系统**，系统进程才会加载新模块。

### Root / KernelSU

因为所有工具都**打包在 App 内**，KernelSU 的**默认 App Profile 即可运行**，无需额外 capability，
只要给该应用 root 权限即可。

> 若你用了会剥离 capability 的加固配置且出现失败，额外授予下面这些也可以：
> `CAP_DAC_OVERRIDE`、`CAP_DAC_READ_SEARCH`、`CAP_NET_ADMIN`、`CAP_NET_RAW`、
> `CAP_SYS_ADMIN`、`CAP_SETUID`、`CAP_SETGID`、`CAP_CHOWN`、`CAP_FOWNER`、`CAP_KILL`
> （或直接放开"全部能力"）。

---

## 原理

BlissOS/Android-x86 带 `ro.radio.noril=yes`，Android 电话栈完全不碰这个调制解调器。本应用直接驱动它：

1. **QMI over MBIM**：用内置的 `qmicli`（glibc 二进制，经内置 glibc 加载器执行，**无需 proot**）
   访问 `/dev/cdc-wdm0`：
   - `--dms-set-operating-mode=online`（否则调制解调器停在 `shutting-down`），
   - `--wds-start-network=apn=<APN>,ip-type=4` 激活 PDP（APN 自动解析：SIM 运营商在
     `apns-conf.xml` 中的条目 → 调制解调器 3GPP profile → `ctlte`），
   - `--wds-get-current-settings` 读取运营商分配的 IP / 网关 / DNS，
   - `--nas-get-signal-info` / `--nas-get-serving-system` 供信号显示使用。
2. **`cdc_ncm` 缓冲修复**：打开控制通道前先写入驱动 NTB 缓冲大小（`rx_max`/`tx_max` =
   16383 → 16384）；不做这一步，调制解调器的 MBIM 控制口会不应答。
3. **呈现为以太网**：把数据网卡改名为 `eth0`（用网络命名空间往返触发 Android
   `EthernetTracker` 注册为**新**接口），并通过隐藏 API `EthernetManager.setConfiguration()`
   下发静态 `IpConfiguration`（见 `assets/lte/ethcli.jar`）。
4. **变成蜂窝网络**：LSPosed 在 system_server 把这个网络的 capability 改写为
   `TRANSPORT_CELLULAR`，推送匹配的 `TelephonyRegistry` 状态；在 `com.android.phone`
   注入虚拟订阅；在 SystemUI 补全 `isDataCapable`、`NetworkControllerImpl`、
   `DataUsageController`。这才是原生信号格、运营商名称和移动数据开关能工作的原因。
5. **保持电话状态刷新**：一个小的 root 循环每 8 秒重读信号 / SIM 信息，写入
   `sys.lteswitch.*` 属性，供 Xposed Hook 使用。

App 首次使用时把内置工具从 `assets/` 解包到私有目录，再以 root 运行。

---

## 安装

1. 从本仓库的 **Releases** 页面下载 APK 并安装。
2. 在 **KernelSU → 超级用户** 中允许 **LTE Switch**（`com.logmilk.lteswitch`）获取 root。
3. 在 **LSPosed Manager** 中启用本模块，勾选 `system`、`com.android.phone`、
   `com.android.systemui` 三个作用域（Manager 里显示为「推荐作用域」），然后**重启系统**。
4. **设置 → 快捷设置 → 编辑**，把 **LTE** 磁贴拖入面板。
5. 打开一次 **LTE Switch** 查看状态；需要时再填 **APN** 覆盖自动值，并打开**开机自动启用移动数据**。

## 使用

- **磁贴**：点按开关。开启时标题显示 `LTE 78%`（由 RSRP 换算；−140 dBm = 0%，−70 dBm = 100%），
  副标题显示当前指标。
- **App**
  - **启用移动数据**：开/关 LTE。LSPosed 生效时与 Wi‑Fi 共存；回退以太网模式下开启会关闭 Wi‑Fi。
  - **刷新状态**：刷新所有卡片。
  - **重启信号同步**：重启后台信号 / SIM 同步循环（保证单实例）。
  - **开机自动启用移动数据**：写入 `persist.lteswitch.boot_start`。
  - **APN**：留空即自动获取（实际使用的 APN 显示在「网络与接口」卡片里）；只有需要覆盖时才填写。
  - *把系统校验地址改为国内可达*：让 Android 的连通性校验走国内可达端点
    （避免 Google 被墙时出现"无网络"误报）。

---

## 从源码构建

直接用 Android SDK build‑tools 构建（不需要 Gradle）：

需要 **JDK 17**（libxposed API 102 的 jar 是 Java 17 字节码，Hook 类用 `--release 17` 编译；
其余代码仍是 `--release 8`）与 Android SDK build-tools。`build.bat` 以自身所在目录定位项目，并自动探测
SDK / JDK；可用 `ANDROID_HOME`、`JAVA_HOME`、`BUILD_TOOLS`、`ANDROID_JAR` 覆盖。

```
build.bat        # aapt2 → javac(app) → javac(xposed) → d8 → zipalign → apksigner → lteswitch.apk
```

> **改动 `assets/` 或 `res/` 后一定要提升 `AndroidManifest.xml` 里的 `android:versionCode`**。
> `Extract.ensure()` 只在已安装的 versionCode 变化时才重新解包脚本与工具，否则设备上跑的还是旧脚本。

目录结构：

```
AndroidManifest.xml
libs/
  api-102.0.0-classes.jar   # libxposed API 102（compileOnly，运行时由 LSPosed 提供）
  api-102.0.0.aar / .pom    # 原始产物，便于追溯/重新生成
meta/META-INF/xposed/
  module.prop               # minApiVersion/targetApiVersion=102、staticScope、exceptionMode
  scope.list                # system / com.android.phone / com.android.systemui
  java_init.list            # → com.logmilk.lteswitch.xposed.HookEntry
assets/
  lte/lte-ctl.sh            # root 控制脚本（QMI/MBIM、同步循环、开机流程）
  lte/ethcli.jar            # 调用隐藏 EthernetManager 的 root 辅助
  qmi/                      # ld-linux + qmicli + mbim-proxy + 依赖库
res/values/strings.xml      # 英文（默认）
res/values-zh[-rCN]/…       # 中文
src/com/logmilk/lteswitch/
  MainActivity.java  LteTile.java  LteReceiver.java  Extract.java
  xposed/{HookEntry,SystemServerHook,PhoneHook,SystemUiHook,TelephonyStateBuilder}.java
  xposed/bridge/{Hooks,MethodHook,HookParam,Reflect,XLog}.java
```

`assets/qmi/` 取自一个 Debian rootfs：从 `libqmi-utils` / `libmbim-utils` 包里取出
`ld-linux-x86-64.so.2`、`libqmi-glib`、`libmbim-glib`、`libglib-2.0`、`libgio-2.0`、
`libgobject-2.0`、`libgmodule-2.0`、`libqrtr-glib`、`libc`、`libpcre2-8`、`libz`、`libm`、
`libmount`、`libselinux`、`libffi`、`libblkid`、`qmicli`、`mbim-proxy`。

---

## 常见问题

**重启后开机自启没有把 LTE 拉起来**
按顺序检查：

```sh
getprop persist.lteswitch.boot_start        # 1 = 已开启
cat /data/local/tmp/lte-boot.log            # 带时间戳的 [boot] 日志
logcat -d -s LteSwitch | tail               # BOOT_COMPLETED 处理器是否执行
getprop sys.lteswitch.active                # 1 = LTE 接口已启用
```

若开机日志不存在，说明广播接收器没跑：确认 root 授权、应用没有被强行停止，并检查
`dumpsys package com.logmilk.lteswitch | grep LteReceiver`。
另外某些 LSPosed 版本会把模块应用的 SharedPreferences 重定向 —— 这就是开机标志使用持久化属性
而不是 SharedPreferences 的原因。

**状态栏没有信号格 / 显示"无服务"**
LSPosed 作用域没勾全，或升级后模块没有重新启用。检查 `getprop sys.lteswitch.hook`
（系统 Hook 生效时应为 `1`），在 LSPosed Manager 里勾选 `system` / `com.android.phone` /
`com.android.systemui` 三个作用域后重启。

**模块日志在哪**
libxposed API 102 的 `module.log()` 不再写 `logcat`，而是进 LSPosed 自己的日志：

```sh
su -c 'tail -f /data/adb/lspd/log/verbose_*.log'
su -c 'grep LteSwitchHook /data/adb/lspd/log/verbose_*.log | tail'
```

开机时能看到 `module loaded: process=… api=102 framework=LSPosed 2.2.1` 与逐条
`hooked …` 记录；没有这些行就说明模块没被注入该进程。

**磁贴显示"解包失败"/点了没反应**
确认 App 已获得 root，然后重开一次磁贴（首次点按会解包约 13 MB）。

**`ERR: no IPv4 from modem` / LTE 没有网络**
QMI 会话失效或卡死。脚本会自动重枚举调制解调器并重试；仍失败就关/开一次 LTE。
若出现"有 IP 但没数据"的失效会话，脚本会用 ping 检测并自动重建。

**数据可用但 Android 仍显示"无网络"**
因为 Google 的探测端点被墙，网络只被判为 *partial*。在 App 里打开
*把系统校验地址改为国内可达* 即可。

**开启 LTE 后 Wi‑Fi 断了**
只会在回退以太网模式（LSPosed 未生效）下出现。模块生效时 Wi‑Fi 与 LTE 共存；
若仍断开，说明 Hook 没运行，请参考上面的作用域检查。

---

## 限制

- 仅适用于搭载该 **Qualcomm Snapdragon X16** 调制解调器、且为 **x86_64** 的 Android‑x86/BlissOS
  （无 RIL）系统。其它 ROM/ABI 需要移植。
- 需要 **root**（KernelSU）；原生蜂窝模式还需要 **LSPosed 2.0+**（libxposed API 102）。
- 内置的 `qmicli` / `mbim-proxy` 是 **x86_64 glibc** 二进制，通过随附的 glibc 加载器运行。
- 暂不支持 `LOCKED_BOOT_COMPLETED`（解锁前启动）：接收器未开启 `directBootAware`，
  自启发生在用户解锁后的 `BOOT_COMPLETED`。

---

## 致谢与参考

- [linux-surface – Surface Go 2 wiki](https://github.com/linux-surface/linux-surface/wiki/Surface-Go-2)
- [linux-surface issue #306 – LTE/4G/mobile support](https://github.com/jakeday/linux-surface/issues/306)
  （`cdc_ncm` 缓冲大小修复）
- [kepi.cz – Surface Go 2 and LTE modem](https://kepi.cz/surface-go-2-lte-modem)

## 许可

本应用自身源码采用 **MIT License** 发布（见 `LICENSE`）。

> **关于内置二进制**：`assets/qmi/` 包含来自 **libqmi** 与 **libmbim** 的 `qmicli`、`mbim-proxy`
> 及其依赖（LGPL‑2.1+ / GPL‑2.0+），以及 **glibc** 的加载器与运行库（LGPL‑2.1+）。
> 分发 APK 时请遵守相应许可（附上协议文本 / 按要求提供源码）。
