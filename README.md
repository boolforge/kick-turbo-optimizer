# Kick Turbo Optimizer (`com.kick.turbo`)

Módulo Xposed/LSPosed/Vector + script de instalación y optimización integral para **KICK: Live Streaming** (`com.kick.mobile`), diseñado para:

1. **Instalar Kick sin límites de Google Play ni bloqueos de versión de Android** (compatible con **Android 8.0 – Android 17**, incluyendo Android 12/13/14 cuando Play Store marca *"Tu dispositivo no es compatible con esta versión"* o cuando la APK exige un `minSdkVersion` superior).
2. **Hacer que Kick vaya fluido, estable y sin cortes incluso con la CPU/GPU muy limitadas** (por ejemplo, ahorro extremo de batería / `powersave` a ~624 MHz), **sin modificar ni refirmar la APK oficial de Kick** (manteniendo intactos Google Sign-In, Play Billing y Play Integrity).

---

## ¿Por qué Kick se traba / falla en dispositivos limitados o antiguos?

El perfilado en vivo de `com.kick.mobile` (`v40.35.9`) en un dispositivo con CPU throttled (`624–650 MHz`) reveló cuellos de botella críticos que no existen en apps nativas como YouTube:

| Problema medido | Impacto observado | Solución aplicada |
|---|---|---|
| **Datadog RUM + NDK** (543 clases, 4 hilos permanentes + `FrameMetricsAgg` + interceptor OkHttp) | ~10% del tiempo total de CPU + I/O de disco constante incluso en segundo plano | Neutralización completa (`DdSdk`, `DdRum`, `DdLogs`, `DdTrace`, `Rum`, `NdkCrashReports`) resolviendo las `Promise` de React Native al instante + `pm disable DdRumContentProvider` |
| **Sin `android:largeHeap="true"`** | El heap de Java se ahogaba en 49–64 MB provocando pausas de GC de **590 ms – 1.040 ms** (`Skipped 161–269 frames!`) | `VMRuntime.getRuntime().clearGrowthLimit()` en arranque (equivalente a `largeHeap` sin refirmar la APK) |
| **Renderizado UI a resolución QHD+ (1440×3200)** | `RenderThread` ~14% CPU + `SurfaceFlinger` hasta 90% CPU + pico de **1,01 GB RAM** (`TRIM_MEMORY` / `lmkd`) | Escalado de superficie por app (`am compat enable DOWNSCALED` + `DOWNSCALE_70` -> `-51%` de píxeles en UI manteniendo vídeo fluido) |
| **Telemetría de reproductor y marketing** (`MuxDataMonitor`, `Datazoom`, `Insider`, `Firebase Analytics/Crashlytics/Sessions`, `MLKit`) | Sobrecarga al abrir cada directo y más de 160 hilos activos | Neutralización en tiempo de ejecución + desactivación de 17 componentes del manifiesto vía `pm disable` |
| **Timeouts cortos en OkHttp + bloqueos de carga** | Miniaturas, feeds o peticiones de API fallando/incompletas durante picos de CPU/Kasada | Timeouts de OkHttp elevados a `>= 30 s`, `retryOnConnectionFailure=true` y eliminación de interceptores Datadog |
| **Buffer de ExoPlayer reducido** | Microcortes/rebuffering en directos HLS | Ajuste de `VideoPlayerLoadControl` (`targetBuffer 20–45 s`, `bufferForPlayback >= 1,5 s`, `rebuffer >= 3 s`, tope de memoria `20 MB`) |
| **Fresco GIF EXIF + spam de logs** | 34+ excepciones `ExifInterface` (`Invalid byte order: 4749`) por minuto + 1.191 avisos `WrappingUtils` + ~800 logs/min de `CentrifugeSubs` | Saltar lectura EXIF en archivos no JPEG, evitar redondeo sobre `EmptyDrawable` y filtrar spam de `Log.d`/`Log.w` solo dentro de Kick |
| **Restricciones de Play Store / Android antiguo** | *"Tu dispositivo no es compatible con esta versión"*, comprobación de instalador y `minSdkVersion` | Instalación split con `-i com.android.vending`, spoofing de `getInstallerPackageName`/`getInstallSourceInfo`, supresión de muros de `PlayCore` y bypass de `minSdkVersion` en `android` exclusivamente para `com.kick.mobile` |

---

## Compatibilidad de versiones de Android

- **Módulo `com.kick.turbo`:** `minSdkVersion = 26` (**Android 8.0+**) hasta `targetSdkVersion = 35` (Android 15/16/17).
- **Frameworks soportados:** LSPosed, LSPosed-IT/JingMatrix, Vector (`zygisk_vector`), EdXposed.
- **Scopes del módulo:**
  - `com.kick.mobile` *(obligatorio)* — optimizaciones de rendimiento, memoria, vídeo, red, spoofing de Play Store y guardas de compatibilidad.
  - `android` *(recomendado en Android 8–14)* — permite instalar APKs de `com.kick.mobile` / `com.kick.streaming` aunque su `minSdkVersion` supere la versión de Android del dispositivo (sin afectar a ninguna otra app).

---

## Instalación rápida

### Opción 1: Descargar la APK precompilada (Releases)
1. Descarga `kick-turbo-v1.1.0.apk` desde la sección **Releases** de este repositorio e instálala.
2. Abre **LSPosed / Vector Manager** -> **Módulos** -> activa **Kick Turbo Optimizer** y marca el alcance:
   - `KICK` (`com.kick.mobile`)
   - `Marco de Android` (`android`) *(necesario si tu Android tiene una API inferior al `minSdk` de Kick; requiere reinicio del sistema para el hook de `android`, mientras que el de `com.kick.mobile` aplica al instante al reiniciar Kick)*.
3. *(Opcional pero muy recomendado)* Ejecuta el script complementario para instalar Kick oficial saltando Play Store y aplicar las optimizaciones del sistema (AOT `speed`, `DOWNSCALE_70`, desactivación de componentes de telemetría, Doze whitelist y TrickyStore):
   ```bash
   bash scripts/install-and-optimize-kick.sh
   ```
   Si ya tienes Kick instalado y solo quieres aplicar las optimizaciones de sistema:
   ```bash
   bash scripts/install-and-optimize-kick.sh --skip-download
   ```

### Opción 2: Compilar desde el código fuente (en Android o Linux, sin Gradle)
Requiere `javac`, `d8`, `aapt`, `apksigner`, `keytool` y `python3`:
```bash
bash build.sh
# Genera: build/kick-turbo-v1.1.0.apk
```
En Linux/PC, indica la ruta a un `android.jar` del SDK:
```bash
ANDROID_RES=/path/to/android-34/android.jar bash build.sh
```

---

## Cómo revertir los cambios (si alguna vez lo deseas)

```bash
# Quitar escalado de superficie
/system/bin/am compat reset-all com.kick.mobile

# Reactivar cualquier componente de Kick si hace falta
pm enable com.kick.mobile/com.google.mlkit.common.internal.MlKitInitProvider

# Desinstalar el módulo optimizador
pm uninstall com.kick.turbo
```

---

## Estructura del repositorio

```text
kick-turbo-optimizer/
├── AndroidManifest.xml                  # Manifiesto Xposed (minSdk 26 / Android 8.0+)
├── assets/xposed_init                   # Punto de entrada del hook
├── res/values/arrays.xml                # Alcance recomendado (com.kick.mobile + android)
├── src/com/kick/turbo/KickTurboHook.java # Código completo de optimización y compatibilidad
├── stubs/                               # Stubs mínimos de compilación (sin dependencias pesadas)
├── build.sh                             # Compilación y firma reproducible en 1 comando
├── scripts/install-and-optimize-kick.sh # Instalador sin límites + optimizador de sistema
└── README.md
```
