#!/usr/bin/env bash
# Installs official KICK (com.kick.mobile) bypassing Google Play compatibility limits
# (Android 8 - 14+ with LSPosed/Vector minSdk bypass or Android 12L+ stock) and applies
# full per-app performance, memory, rendering, AOT, and anti-bloat optimizations.
#
# Usage (via root shell, Magisk su, or Shizuku rish):
#   bash scripts/install-and-optimize-kick.sh [--skip-download] [--xapk /path/to/kick.xapk] [--downscale 70]
set -euo pipefail

PKG="com.kick.mobile"
SKIP_DOWNLOAD=0
XAPK_PATH=""
DOWNSCALE="70"
WORKDIR="${TMPDIR:-/data/local/tmp}/kick_turbo_setup"
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
MODULE_APK="${MODULE_APK:-$SCRIPT_DIR/../build/kick-turbo-v1.1.0.apk}"

while [ $# -gt 0 ]; do
  case "$1" in
    --skip-download) SKIP_DOWNLOAD=1; shift ;;
    --xapk) XAPK_PATH="$2"; shift 2 ;;
    --downscale) DOWNSCALE="$2"; shift 2 ;;
    *) echo "Unknown arg: $1"; exit 1 ;;
  esac
done

run_priv() {
  if [ "$(id -u)" = "0" ]; then
    sh -c "$1"
  elif command -v rish >/dev/null 2>&1; then
    rish -c "$1"
  elif command -v su >/dev/null 2>&1; then
    su -c "$1"
  else
    echo "Error: requires root (su) or Shizuku (rish)." >&2
    exit 1
  fi
}

echo "=== [1/7] Installing Kick Turbo Optimizer Xposed/LSPosed module (if built) ==="
if [ -f "$MODULE_APK" ]; then
  run_priv "pm install -r '$MODULE_APK'"
  echo "Installed $MODULE_APK (enable in LSPosed/Vector Manager for com.kick.mobile + android)."
else
  echo "Module APK not found at $MODULE_APK (run 'bash build.sh' first if you want the Xposed hooks)."
fi

if [ "$SKIP_DOWNLOAD" -eq 0 ]; then
  echo "=== [2/7] Downloading & installing official KICK split bundle (Play Store bypass) ==="
  mkdir -p "$WORKDIR/extracted"
  if [ -z "$XAPK_PATH" ]; then
    XAPK_PATH="$WORKDIR/kick.xapk"
    curl -fL --progress-bar \
      -A "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Mobile Safari/537.36" \
      -o "$XAPK_PATH" \
      "https://d.apkpure.net/b/XAPK/com.kick.mobile?version=latest"
  fi
  unzip -o -q "$XAPK_PATH" -d "$WORKDIR/extracted"

  # Detect device ABI so arm64-v8a or armeabi-v7a split is matched automatically
  ABI="$(getprop ro.product.cpu.abi 2>/dev/null || echo arm64-v8a)"
  echo "Device ABI: $ABI | Android SDK: $(getprop ro.build.version.sdk 2>/dev/null || echo unknown)"

  run_priv "
    DIR='$WORKDIR/extracted'
    APKS=''
    TOTAL=0
    for f in \"\$DIR\"/*.apk; do
      [ -f \"\$f\" ] || continue
      base=\$(basename \"\$f\")
      # Skip mismatched ABI splits if multiple exist
      case \"\$base\" in
        *armeabi_v7a*) [ '$ABI' = 'arm64-v8a' ] && [ -f \"\$DIR/config.arm64_v8a.apk\" ] && continue ;;
        *x86*) continue ;;
      esac
      sz=\$(stat -c %s \"\$f\")
      TOTAL=\$((TOTAL + sz))
      APKS=\"\$APKS \$f\"
    done
    OUT=\$(pm install-create -r -i com.android.vending --bypass-low-target-sdk-block -S \"\$TOTAL\" 2>/dev/null || pm install-create -r -i com.android.vending -S \"\$TOTAL\")
    echo \"\$OUT\"
    SID=\$(echo \"\$OUT\" | grep -oE '[0-9]+')
    for f in \$APKS; do
      sz=\$(stat -c %s \"\$f\")
      bn=\$(basename \"\$f\")
      pm install-write -S \"\$sz\" \"\$SID\" \"\$bn\" \"\$f\"
    done
    pm install-commit \"\$SID\"
  "
  rm -rf "$WORKDIR"
fi

echo "=== [3/7] Disabling telemetry, tracker, and analytics manifest components ==="
run_priv '
for comp in \
  com.kick.mobile/com.datadog.android.rum.DdRumContentProvider \
  com.kick.mobile/io.invertase.firebase.crashlytics.ReactNativeFirebaseCrashlyticsInitProvider \
  com.kick.mobile/com.google.android.gms.measurement.AppMeasurementService \
  com.kick.mobile/com.google.android.gms.measurement.AppMeasurementJobService \
  com.kick.mobile/com.google.android.gms.measurement.AppMeasurementReceiver \
  com.kick.mobile/com.google.firebase.sessions.SessionLifecycleService \
  com.kick.mobile/com.google.android.datatransport.runtime.backends.TransportBackendDiscovery \
  com.kick.mobile/com.google.android.datatransport.runtime.scheduling.jobscheduling.JobInfoSchedulerService \
  com.kick.mobile/com.google.android.datatransport.runtime.scheduling.jobscheduling.AlarmManagerSchedulerBroadcastReceiver \
  com.kick.mobile/com.useinsider.insider.SessionPayloadJobService \
  com.kick.mobile/com.useinsider.insider.InsiderAmplificationService \
  com.kick.mobile/com.useinsider.insider.InsiderFirebaseMessagingService \
  com.kick.mobile/com.useinsider.insider.InsiderGeofenceReceiver \
  com.kick.mobile/com.useinsider.insider.InteractiveDirectionReceiver \
  com.kick.mobile/com.useinsider.insider.DeleteInteractiveReceiver \
  com.kick.mobile/com.google.mlkit.common.internal.MlKitInitProvider \
  com.kick.mobile/com.google.mlkit.common.internal.MlKitComponentDiscoveryService; do
  pm disable "$comp" >/dev/null 2>&1 || true
done
'

echo "=== [4/7] Enabling per-app surface downscaling (${DOWNSCALE}%) on Android 12+ ==="
if [ "$DOWNSCALE" != "100" ] && [ "$DOWNSCALE" != "off" ]; then
  run_priv "
    /system/bin/am compat enable DOWNSCALED $PKG 2>/dev/null || true
    /system/bin/am compat enable DOWNSCALE_${DOWNSCALE} $PKG 2>/dev/null || true
  "
fi

echo "=== [5/7] Whitelisting Doze, adding TrickyStore target, and tuning Kasada telemetry flags ==="
run_priv "
  dumpsys deviceidle whitelist +$PKG >/dev/null 2>&1 || true
  if [ -f /data/adb/tricky_store/target.txt ] && ! grep -qx '$PKG' /data/adb/tricky_store/target.txt; then
    printf '\n$PKG\n' >> /data/adb/tricky_store/target.txt
    sed -i '/^[[:space:]]*$/d' /data/adb/tricky_store/target.txt
  fi
  F='/data/data/$PKG/shared_prefs/flagsAndConfigSP.xml'
  if [ -f \"\$F\" ]; then
    sed -i 's/name=\"sentinel.android.performance-metrics\" value=\"true\"/name=\"sentinel.android.performance-metrics\" value=\"false\"/g' \"\$F\"
    sed -i 's/name=\"sentinel.android.remote-logging\" value=\"true\"/name=\"sentinel.android.remote-logging\" value=\"false\"/g' \"\$F\"
  fi
"

echo "=== [6/7] Running full AOT compilation (dex2oat -m speed) ==="
run_priv "cmd package compile -m speed -f $PKG"

echo "=== [7/7] Restarting $PKG cleanly ==="
run_priv "/system/bin/am force-stop $PKG"
echo "Done! Kick ($PKG) is installed and optimized."
