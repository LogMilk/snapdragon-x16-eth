#!/system/bin/sh
# Portable LTE control for Surface devices with the Qualcomm Snapdragon X16 modem
# (USB 045e:09a5).  Self-contained: qmicli + glibc runtime + ethcli.jar ship in the
# app and are extracted next to this script.  Runs as root.
# usage: lte-ctl.sh {status|info|signal|modem|prepare|eth-on|eth-off|apply|validate-on|validate-off}
# env:   APN=...        explicit carrier APN; leave empty to auto-detect
#        VALIDATE=1|0   repoint Android connectivity validation to reachable URLs
SD=$(cd "$(dirname "$0")" && pwd)
export PATH="/system/bin:/system/xbin:$PATH"
export XDG_RUNTIME_DIR="$SD"
LD="$SD/ld-linux-x86-64.so.2"
T=/data/local/tmp
IPF="$T/lte-ip.txt"
APN_USER="${APN:-}"
APN=""
VALIDATE="${VALIDATE:-0}"
VID="${VID:-045e}"
PID="${PID:-09a5}"

log(){ echo "$(date '+%m-%d %H:%M:%S') $*"; }

# ---------- device discovery ----------
find_modem(){
  for d in /sys/bus/usb/devices/*/; do
    [ "$(cat "${d}idVendor" 2>/dev/null)" = "$VID" ] || continue
    [ "$(cat "${d}idProduct" 2>/dev/null)" = "$PID" ] || continue
    echo "${d%/}"; return 0
  done
  return 1
}
find_wdm(){ # $1 = modem dir (optional)
  for w in /sys/class/usbmisc/cdc-wdm*/; do
    [ -e "$w" ] || continue
    n=$(basename "$w")
    if [ -n "$1" ]; then
      dev=$(readlink -f "${w}device" 2>/dev/null)
      case "$dev" in *"/$1/"*) echo "$n"; return 0 ;; esac
    fi
  done
  for w in /sys/class/usbmisc/cdc-wdm*/; do [ -e "$w" ] && { basename "$w"; return 0; }; done
}
find_net(){ # $1 = modem dir (optional) -> cdc_ncm netdev belonging to the modem
  for n in /sys/class/net/*; do
    [ -e "$n/cdc_ncm" ] || continue
    if [ -n "$1" ]; then
      dev=$(readlink -f "$n/device" 2>/dev/null)
      case "$dev" in *"/$1/"*) echo "$(basename "$n")"; return 0 ;; esac
    fi
  done
  for n in /sys/class/net/*; do [ -e "$n/cdc_ncm" ] && { basename "$n"; return 0; }; done
}
# our LTE-mode interface (a cdc_ncm netdev renamed to eth*)
cur_eth(){
  for n in /sys/class/net/eth*; do
    [ -e "$n/cdc_ncm" ] && { basename "$n"; return 0; }
  done
  return 1
}
# first free ethN (matching Android's config_ethernet_iface_regex eth\d)
pick_eth(){
  for i in 0 1 2 3 4; do
    [ -e "/sys/class/net/eth$i" ] || { echo "eth$i"; return 0; }
  done
  echo eth0
}

NETF=$T/lte-net
# Re-resolve the modem, its control node and its data netdev.  Needed at boot:
# the USB device may enumerate seconds after this script starts.
refresh_modem(){
  MODEM=$(find_modem 2>/dev/null)
  WDMN=$(find_wdm "$MODEM" 2>/dev/null); WDMN=${WDMN:-cdc-wdm0}
  DEVPATH="/dev/$WDMN"
  _n=$(find_net "$MODEM" 2>/dev/null)
  case "$_n" in
    ""|eth*) ORIG=$(cat "$NETF" 2>/dev/null); ORIG=${ORIG:-wwan0} ;;
    *)       ORIG=$_n; echo "$ORIG" > "$NETF" ;;
  esac
}
refresh_modem
# current data netdev name: ethN when in LTE mode, else the original name
cur_net(){ E=$(cur_eth); if [ -n "$E" ]; then echo "$E"; else echo "$ORIG"; fi; }

# ---------- qmi ----------
qmi(){ "$LD" --library-path "$SD" "$SD/qmicli" -d "$DEVPATH" -p --device-open-mbim "$@" 2>&1; }
proxy_up(){ [ -S "$SD/mbim-proxy" ] || { "$LD" --library-path "$SD" "$SD/mbim-proxy" >/dev/null 2>&1 & sleep 2; }; }

buf_fix(){
  for dev in "$ORIG" "$(cur_eth)"; do
    d=/sys/class/net/$dev/cdc_ncm
    [ -e "$d/rx_max" ] || continue
    for v in 16383 16384; do
      echo $v > "$d/rx_max" 2>/dev/null
      echo $v > "$d/tx_max" 2>/dev/null
    done
  done
}

# ---------- APN resolution ----------
# There is no RIL on this ROM, so Android never provisions an APN for us.  The APN is
# resolved in this order (first candidate that brings the PDP up wins):
#   1. explicit user value (APN env / app setting) - used exclusively if set
#   2. /product|system/etc/apns-conf.xml entry for the SIM's IMSI MCC/MNC (carrier default)
#   3. APN stored in the modem's 3GPP profile list (provisioned by Windows/OEM firmware)
#   4. built-in fallback "ctlte"
valid_apn(){
  case "$1" in ""|*[!A-Za-z0-9._-]*) return 1 ;; esac
  [ ${#1} -le 100 ]
}

# IMSI for MCC/MNC matching: prefer the property published by the sync loop, read the
# USIM if it is not there yet.
imsi_now(){
  _i=$(getprop sys.lteswitch.imsi 2>/dev/null)
  if [ -z "$_i" ]; then
    sync_sim_once >/dev/null 2>&1
    _i=$(getprop sys.lteswitch.imsi 2>/dev/null)
  fi
  printf '%s' "$_i"
}

# APN from Android's carrier database, matched by IMSI.  Prefers entries whose type
# contains "default"; falls back to the first listed APN for that operator.
conf_apn(){
  _imsi=$1
  [ ${#_imsi} -ge 5 ] || return 0
  _mcc=$(printf '%s' "$_imsi" | cut -c1-3)
  _mn2=$(printf '%s' "$_imsi" | cut -c4-5)
  _mn3=$(printf '%s' "$_imsi" | cut -c4-6)
  for _mnc in "$_mn2" "$_mn3"; do
    [ -n "$_mnc" ] || continue
    for _f in /product/etc/apns-conf.xml /system/etc/apns-conf.xml \
              /vendor/etc/apns-conf.xml /system_ext/etc/apns-conf.xml; do
      [ -r "$_f" ] || continue
      _a=$(awk -v mcc="$_mcc" -v mnc="$_mnc" '
        index($0, "<apn ")==0 || index($0, "mcc=\"" mcc "\"")==0 \
          || index($0, "mnc=\"" mnc "\"")==0 { next }
        {
          apn = "";
          if (match($0, /apn="[^"]*"/)) apn = substr($0, RSTART+5, RLENGTH-6);
          if (apn == "") next;
          typ = "";
          if (match($0, /type="[^"]*"/)) typ = substr($0, RSTART+6, RLENGTH-7);
          if (index(typ, "default") > 0) { print apn; found = 1; exit }
          if (any == "") any = apn;
        }
        END { if (!found && any != "") print any }
      ' "$_f" 2>/dev/null | head -1)
      if [ -n "$_a" ]; then printf '%s' "$_a"; return 0; fi
    done
  done
  return 0
}

# APN from the modem's provisioned 3GPP profile list.
modem_apn(){
  [ -e "$DEVPATH" ] || return 0
  proxy_up
  qmi --wds-get-profile-list=3gpp 2>/dev/null \
    | sed -n "s/.*APN: '\([^']*\)'.*/\1/p" \
    | sed '/^[[:space:]]*$/d' | head -1
}

# Candidate APNs in preference order.  An explicit user APN is tried alone (no silent
# fallback, so a typo shows up as "no IPv4" instead of picking a different network).
apn_candidates(){
  if [ -n "$APN_USER" ]; then
    valid_apn "$APN_USER" && printf '%s\n' "$APN_USER"
    return 0
  fi
  _c=$(conf_apn "$(imsi_now)")
  if valid_apn "$_c"; then
    printf '%s\n' "$_c"
  else
    _m=$(modem_apn)
    valid_apn "$_m" && printf '%s\n' "$_m"
  fi
  printf '%s\n' ctlte
}

# Effective APN for display (status/info): explicit > last connected > resolved > auto
apn_show(){
  if [ -n "$APN_USER" ]; then printf '%s' "$APN_USER"; return 0; fi
  _a=$(getprop sys.lteswitch.apn 2>/dev/null)
  [ -n "$_a" ] || _a="$APN"
  [ -n "$_a" ] || _a="auto"
  printf '%s' "$_a"
}

qmi_settings(){
  proxy_up
  qmi --dms-set-operating-mode=online >/dev/null 2>&1
  _last=""
  _tried=""
  for _a in $(apn_candidates); do
    case " $_tried " in *" $_a "*) continue ;; esac
    _tried="$_tried $_a"
    APN="$_a"
    qmi --wds-start-network=apn=$APN,ip-type=4 --client-no-release-cid >/dev/null 2>&1
    sleep 2
    _last=$(qmi --wds-get-current-settings)
    if printf '%s\n' "$_last" | grep -q 'IPv4 address'; then
      setprop sys.lteswitch.apn "$APN" 2>/dev/null
      # Progress goes to stderr: stdout carries the settings back to prepare().
      [ -n "$APN_USER" ] || log "APN auto-detected: $APN" >&2
      printf '%s\n' "$_last"
      return 0
    fi
    log "no IPv4 with APN=$APN, trying next" >&2
  done
  printf '%s\n' "$_last"
  return 1
}

parse_settings(){
  IP=$(printf '%s\n' "$1" | sed -n 's/.*IPv4 address: *//p'         | head -1 | tr -d '\r')
  MASK=$(printf '%s\n' "$1" | sed -n 's/.*IPv4 subnet mask: *//p'   | head -1 | tr -d '\r')
  GW=$(printf '%s\n' "$1" | sed -n 's/.*IPv4 gateway address: *//p' | head -1 | tr -d '\r')
  DNS1=$(printf '%s\n' "$1" | sed -n 's/.*IPv4 primary DNS: *//p'   | head -1 | tr -d '\r')
  DNS2=$(printf '%s\n' "$1" | sed -n 's/.*IPv4 secondary DNS: *//p' | head -1 | tr -d '\r')
  PREFIXLEN=29
  case "$MASK" in
    255.255.255.252) PREFIXLEN=30 ;;
    255.255.255.248) PREFIXLEN=29 ;;
    255.255.255.240) PREFIXLEN=28 ;;
    255.255.255.0)   PREFIXLEN=24 ;;
  esac
}

prepare(){
  buf_fix
  S=$(qmi_settings)
  if ! echo "$S" | grep -q 'IPv4 address'; then
    if [ -n "$MODEM" ] && [ -e "$MODEM/authorized" ]; then
      log "retry: re-enumerating modem"
      echo 0 > "$MODEM/authorized" 2>/dev/null
      sleep 2
      echo 1 > "$MODEM/authorized" 2>/dev/null
      sleep 8
      refresh_modem
      buf_fix
      S=$(qmi_settings)
    fi
  fi
  if ! echo "$S" | grep -q 'IPv4 address'; then
    log "ERR: no IPv4 from modem; qmi output:"; echo "$S" | head -20 | sed 's/^/[qmi] /'
    return 1
  fi
  parse_settings "$S"
  { echo "iface=eth"; echo "ip=$IP"; echo "prefix=$PREFIXLEN"; echo "gw=$GW"; echo "dns1=$DNS1"; echo "dns2=$DNS2"; } > "$IPF"
  log "ready: $IP/$PREFIXLEN gw $GW dns $DNS1,$DNS2"
}

apply_static(){ # $1 = interface name
  IF="$1"; [ -n "$IF" ] || IF=$(cur_eth)
  g(){ sed -n "s/^$1=//p" "$IPF" | head -1 | tr -d '\r'; }
  CLASSPATH="$SD/ethcli.jar" app_process /system/bin com.ltegopher.EthCli "$IF" \
      "$(g ip)" "$(g prefix)" "$(g gw)" "$(g dns1)" "$(g dns2)"
}

validate_on(){
  settings put global captive_portal_http_url            http://connect.rom.miui.com/generate_204
  settings put global captive_portal_https_url           https://connect.rom.miui.com/generate_204
  settings put global captive_portal_fallback_url        http://connect.rom.miui.com/generate_204
  settings put global captive_portal_other_fallback_urls http://connect.rom.miui.com/generate_204
  settings put global captive_portal_use_https           1
}
validate_off(){
  settings delete global captive_portal_http_url 2>/dev/null
  settings delete global captive_portal_https_url 2>/dev/null
  settings delete global captive_portal_fallback_url 2>/dev/null
  settings delete global captive_portal_other_fallback_urls 2>/dev/null
  settings delete global captive_portal_use_https 2>/dev/null
}

eth_on(){
  E=$(cur_eth)
  if [ -n "$E" ]; then [ -f "$IPF" ] && apply_static "$E"; log "already in LTE mode"; return 0; fi
  N=$(cur_net)
  EX=$(ip -o -4 addr show "$N" 2>/dev/null | sed -n 's/.*inet \([0-9.]*\/[0-9]*\).*/\1/p' | head -1)
  ALIVE=0
  if [ -n "$EX" ]; then
    DT=$(sed -n 's/^dns1=//p' "$IPF" 2>/dev/null | head -1)
    [ -n "$DT" ] && ping -I "$N" -c 1 -W 2 "$DT" >/dev/null 2>&1 && ALIVE=1
  fi
  if [ "$ALIVE" = 1 ]; then log "reuse live session $EX"; else log "session not alive - establishing"; prepare || return 1; fi
  ETHT=$(pick_eth)
  setprop sys.lteswitch.iface "$ETHT" 2>/dev/null
  ip link set "$ORIG" down 2>/dev/null
  ip netns del ltemv 2>/dev/null
  ip netns add ltemv 2>/dev/null
  ip link set "$ORIG" netns ltemv 2>/dev/null
  ip netns exec ltemv ip link set "$ORIG" name "$ETHT" 2>/dev/null
  ip netns exec ltemv ip link set "$ETHT" netns 1 2>/dev/null
  ip link set "$ETHT" up 2>/dev/null
  sleep 3
  apply_static "$ETHT"
  [ "$VALIDATE" = 1 ] && validate_on
  setprop sys.lteswitch.active 1 2>/dev/null
  start_sync_loop
  if [ "$(getprop sys.lteswitch.hook 2>/dev/null)" = "1" ]; then
    log "LTE mode ON ($ETHT up, native cellular coexistence)"
  else
    cmd wifi set-wifi-enabled disabled 2>/dev/null
    svc wifi disable 2>/dev/null
    log "LTE mode ON ($ETHT up, wifi disabled)"
  fi
}

eth_off(){
  E=$(cur_eth)
  setprop sys.lteswitch.active 0 2>/dev/null
  setprop sys.lteswitch.iface "" 2>/dev/null
  if [ -n "$E" ]; then
    ip link set "$E" down 2>/dev/null
    ip link set "$E" name "$ORIG" 2>/dev/null
  fi
  ip link set "$ORIG" up 2>/dev/null
  start_sync_loop
  if [ "$(getprop sys.lteswitch.hook 2>/dev/null)" = "1" ]; then
    log "LTE mode OFF ($ORIG restored)"
  else
    cmd wifi set-wifi-enabled enabled 2>/dev/null
    svc wifi enable 2>/dev/null
    log "Ethernet disconnected; $ORIG restored; wifi enabled"
  fi
}

status(){
  E=$(cur_eth); MODE=wifi; [ -n "$E" ] && MODE=eth
  if ip -o link show wlan0 2>/dev/null | grep -q "state UP" && ip -o -4 addr show wlan0 2>/dev/null | grep -q "inet "; then
    WIFI=connected
  else
    WIFI=disconnected
  fi
  IFC=$(cur_net)
  ADD=$(ip -o -4 addr show "$IFC" 2>/dev/null | sed -n 's/.*inet \([0-9.]*\/[0-9]*\).*/\1/p' | head -1)
  DEFIF=$(ip route get 1.1.1.1 2>/dev/null | sed -n 's/.* dev \([^ ]*\).*/\1/p' | head -1)
  [ -n "$ADD" ] || ADD="-"; [ -n "$DEFIF" ] || DEFIF="-"
  printf '{"mode":"%s","wifi":"%s","default":"%s","iface":"%s","addr":"%s","apn":"%s"}\n' \
     "$MODE" "$WIFI" "$DEFIF" "$IFC" "$ADD" "$(apn_show)"
}

# human-readable basic info for the app UI
info(){
  echo "modem=${MODEM:-none}"
  echo "wdm=$DEVPATH"
  echo "net=$(cur_net)"
  echo "orig=$ORIG"
  echo "eth=$(cur_eth)"
  echo "apn=$(apn_show)"
  echo "wifi=$( (ip -o -4 addr show wlan0 2>/dev/null | grep -q 'inet ') && echo connected || echo disconnected )"
  echo "default=$(ip route get 1.1.1.1 2>/dev/null | sed -n 's/.* dev \([^ ]*\).*/\1/p' | head -1)"
  echo "wlan_ip=$(ip -o -4 addr show wlan0 2>/dev/null | sed -n 's/.*inet \([0-9.]*\/[0-9]*\).*/\1/p' | head -1)"
  echo "wwan_ip=$(ip -o -4 addr show "$(cur_net)" 2>/dev/null | sed -n 's/.*inet \([0-9.]*\/[0-9]*\).*/\1/p' | head -1)"
}

sync_sim_once(){
  _imei=$(getprop sys.lteswitch.imei 2>/dev/null)
  _iccid=$(getprop sys.lteswitch.iccid 2>/dev/null)
  _imsi=$(getprop sys.lteswitch.imsi 2>/dev/null)
  if [ -z "$_imei" ]; then
    _ids=$(qmi --dms-get-ids)
    _imei=$(printf '%s\n' "$_ids" | sed -n "s/.*IMEI: *'\([0-9]*\)'.*/\1/p" | head -1)
    [ -n "$_imei" ] && setprop sys.lteswitch.imei "$_imei" 2>/dev/null
  fi
  if [ -z "$_iccid" ]; then
    _raw=$(qmi --uim-read-transparent=0x3F00,0x2FE2 | sed -n '/Read result:/{n;p;q;}')
    _iccid=""
    _oldifs=$IFS; IFS=:
    for _b in $_raw; do
      _b=$(printf '%s' "$_b" | tr -d ' \t\r\n')
      [ ${#_b} -eq 2 ] && _iccid="${_iccid}${_b#?}${_b%?}"
    done
    IFS=$_oldifs
    _iccid=$(printf '%s' "$_iccid" | sed 's/[fF]*$//')
    [ -n "$_iccid" ] && setprop sys.lteswitch.iccid "$_iccid" 2>/dev/null
  fi
  if [ -z "$_imsi" ]; then
    _raw=$(qmi --uim-read-transparent=0x3F00,0x7FFF,0x6F07 | sed -n '/Read result:/{n;p;q;}')
    _imsi=""; _idx=0
    _oldifs=$IFS; IFS=:
    for _b in $_raw; do
      _b=$(printf '%s' "$_b" | tr -d ' \t\r\n')
      _idx=$((_idx + 1))
      if [ $_idx -eq 2 ] && [ ${#_b} -eq 2 ]; then
        _imsi="${_b%?}"
      elif [ $_idx -ge 3 ] && [ ${#_b} -eq 2 ]; then
        _imsi="${_imsi}${_b#?}${_b%?}"
      fi
    done
    IFS=$_oldifs
    _imsi=$(printf '%s' "$_imsi" | sed 's/[fF]*$//')
    [ -n "$_imsi" ] && setprop sys.lteswitch.imsi "$_imsi" 2>/dev/null
  fi
}

sync_props(){
  proxy_up
  sync_sim_once
  _sig=$(qmi --nas-get-signal-info)
  _rssi=$(printf '%s\n' "$_sig" | sed -n "s/.*RSSI: *'\([-0-9]*\).*/\1/p" | head -1)
  _rsrp=$(printf '%s\n' "$_sig" | sed -n "s/.*RSRP: *'\([-0-9]*\).*/\1/p" | head -1)
  _rsrq=$(printf '%s\n' "$_sig" | sed -n "s/.*RSRQ: *'\([-0-9]*\).*/\1/p" | head -1)
  _snr=$(printf '%s\n' "$_sig" | sed -n "s/.*SNR: *'\([-0-9]*\).*/\1/p" | head -1)
  [ -n "$_rssi" ] && setprop sys.lteswitch.rssi "$_rssi" 2>/dev/null
  [ -n "$_rsrp" ] && setprop sys.lteswitch.rsrp "$_rsrp" 2>/dev/null
  [ -n "$_rsrq" ] && setprop sys.lteswitch.rsrq "$_rsrq" 2>/dev/null
  [ -n "$_snr" ]  && setprop sys.lteswitch.snr "$_snr" 2>/dev/null
  _srv=$(qmi --nas-get-serving-system)
  _op=$(printf '%s\n' "$_srv" | sed -n "s/.*Description: *'\([^']*\)'.*/\1/p" | head -1)
  _mcc=$(printf '%s\n' "$_srv" | sed -n "s/.*MCC: *'\([0-9]*\).*/\1/p" | head -1)
  _mnc=$(printf '%s\n' "$_srv" | sed -n "s/.*MNC: *'\([0-9]*\).*/\1/p" | head -1)
  if [ -n "$_op" ]; then
    setprop sys.lteswitch.operator "$_op" 2>/dev/null
    setprop gsm.operator.alpha "$_op" 2>/dev/null
    setprop gsm.sim.operator.alpha "$_op" 2>/dev/null
  fi
  if [ -n "$_mcc" ] && [ -n "$_mnc" ]; then
    _plmn="${_mcc}${_mnc}"
    setprop sys.lteswitch.plmn "$_plmn" 2>/dev/null
    setprop gsm.operator.numeric "$_plmn" 2>/dev/null
    setprop gsm.sim.operator.numeric "$_plmn" 2>/dev/null
  fi
  setprop gsm.sim.state "READY" 2>/dev/null
  setprop gsm.network.type "LTE" 2>/dev/null
  setprop gsm.current.phone-type "1" 2>/dev/null
}

start_sync_loop(){
  PIDF="$T/lte-sync.pid"
  if [ -f "$PIDF" ]; then
    _old=$(cat "$PIDF" 2>/dev/null)
    # A stale pid from the previous boot may now belong to an unrelated process, so also
    # require the command line to be this script.
    if [ -n "$_old" ] && kill -0 "$_old" 2>/dev/null \
        && tr '\0' ' ' < "/proc/$_old/cmdline" 2>/dev/null | grep -q 'lte-ctl.sh'; then
      return 0
    fi
  fi
  # Run the loop in its own shell so the pid file holds the loop's real pid ($$ inside a
  # subshell is the parent's pid, which used to make every restart spawn another loop).
  nohup sh "$SD/lte-ctl.sh" __sync_loop__ </dev/null >/dev/null 2>&1 &
}

restart_sync_loop(){
  PIDF="$T/lte-sync.pid"
  _old=$(cat "$PIDF" 2>/dev/null)
  if [ -n "$_old" ] && kill -0 "$_old" 2>/dev/null \
      && tr '\0' ' ' < "/proc/$_old/cmdline" 2>/dev/null | grep -q 'lte-ctl.sh'; then
    log "stopping sync loop pid $_old"
    kill -9 "$_old" 2>/dev/null
    _w=0
    while kill -0 "$_old" 2>/dev/null && [ $_w -lt 10 ]; do
      sleep 0.2; _w=$((_w+1))
    done
  fi
  # Guarantee a single loop even if an older duplicate is still around
  for p in $(ps -A -o PID,ARGS 2>/dev/null | grep '[_]_sync_loop__' | awk '{print $1}'); do
    [ "$p" = "$$" ] || kill -9 "$p" 2>/dev/null
  done
  rm -f "$PIDF"
  sleep 1
  start_sync_loop
  sleep 1
  log "sync loop started pid $(cat "$PIDF" 2>/dev/null)"
}

# Boot entry point: wait for the USB modem (it enumerates asynchronously after kernel boot),
# then either bring mobile data up (BOOT_START=1) or only keep the telephony sync alive.
boot(){
  # The persist property is authoritative: LSPosed redirects module-app SharedPreferences,
  # so what the app sees early in boot can differ from what the UI saved.  Root reading the
  # property is immune to that.  Fall back to BOOT_START passed by the receiver.
  _p=$(getprop persist.lteswitch.boot_start 2>/dev/null)
  case "$_p" in 1|0) BOOT_START=$_p ;; esac
  _i=0
  while [ $_i -lt 60 ]; do
    refresh_modem
    [ -n "$MODEM" ] && [ -e /dev/cdc-wdm0 ] && break
    sleep 2; _i=$((_i+1))
  done
  log "[boot] modem=${MODEM:-none} wdm=$DEVPATH net=$ORIG waited=$((_i*2))s auto_start=${BOOT_START:-0} prop=${_p:-unset}"
  if [ "${BOOT_START:-0}" = "1" ]; then
    _try=1; _rc=1
    while [ $_try -le 3 ]; do
      if eth_on; then _rc=0; break; fi
      _rc=$?
      log "[boot] eth_on attempt $_try failed (rc=$_rc)"
      [ $_try -lt 3 ] && sleep 10
      _try=$((_try+1))
    done
    log "[boot] eth_on rc=$_rc active=$(getprop sys.lteswitch.active) iface=$(cur_eth)"
    return $_rc
  fi
  start_sync_loop
  log "[boot] auto-start disabled; signal/SIM sync loop started (pid $(cat "$T/lte-sync.pid" 2>/dev/null))"
  return 0
}

signal(){
  proxy_up
  i=0; OUT=""
  while [ $i -lt 3 ]; do
    OUT=$(qmi --nas-get-signal-info)
    echo "$OUT" | grep -q "RSRP:" && break
    i=$((i+1)); sleep 2
  done
  echo "$OUT"
  qmi --nas-get-serving-system | sed -n '1,14p'
}

modem(){
  proxy_up
  echo "== operating mode =="; qmi --dms-get-operating-mode
  echo "== serving system =="; qmi --nas-get-serving-system | sed -n '1,14p'
  echo "== signal ==";         qmi --nas-get-signal-info
}

case "$1" in
  status)   status ;;
  info)     info ;;
  signal)   signal ;;
  modem)    modem ;;
  prepare)  prepare ;;
  eth-on)   eth_on ;;
  eth-off)  eth_off ;;
  apply)    apply_static "$2" ;;
  validate-on)  validate_on ;;
  validate-off) validate_off ;;
  sync-loop)    start_sync_loop ;;
  restart-sync) restart_sync_loop ;;
  boot)         boot ;;
  __sync_loop__)
    echo $$ > "$T/lte-sync.pid"
    while true; do
      sync_props >/dev/null 2>&1
      sleep 8
    done
    ;;
  *) echo "usage: $0 {status|info|signal|modem|prepare|eth-on|eth-off|apply|validate-on|validate-off|sync-loop|restart-sync|boot}" ;;
esac
