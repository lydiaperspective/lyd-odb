# LYD OBD

An Android OBD-II live dashboard and data logger, developed for the owner's **2014 Hyundai Tucson GLS, 2.0 L gasoline, front-wheel drive, six-speed manual**. Written in Kotlin with Jetpack Compose.

## First version (0.1.0)

- Connect to a paired Bluetooth Classic serial-port (SPP) ELM327-compatible adapter; automatic OBD protocol selection.
- Discover SAE Mode 01 PIDs reported by the connected ECU, including additional PID pages.
- Live dashboard: independently add, change, remove and reorder numeric cards and arc dials. Layout is saved locally.
- Select which signals are recorded and the target sampling interval (250 ms–5 s). Only selected logging columns are saved; live display signals and calculation dependencies may also be queried.
- Start/stop a recording manually; background connection via a foreground service, with a partial wake lock only while recording. CSV files are local and can be exported or deleted from Logs.
- Metric units (km/h, °C, L/h, L/100 km); unknown and unsupported values are not fabricated.

## Setup and use

1. Install the signed APK from [GitHub Releases](https://github.com/lydiaperspective/lyd-odb/releases) using Obtainium once signing is configured. For development only, use the `lyd-odb-debug` artifact from the **Android build** workflow or build locally below.
2. Plug the adapter into the vehicle's OBD-II port. Pair it in Android's Bluetooth settings.
3. With the car parked and ignition on, open LYD OBD, tap **Connect**, grant Nearby devices permission, and choose the paired adapter. Notification permission is recommended for connection/recording status.
4. Use **Edit layout** or **+ Add display** to create your dashboard. In **Settings**, choose the fields to log. Start a recording, then stop it before exporting from **Logs**.
5. Disconnect the app and remove the adapter when not in use, especially if it remains powered with the ignition off.

Use or adjust the app only when safely parked. No internet access is required or requested by the app.

## Available signals

Engine RPM, vehicle speed, coolant temperature, engine load, throttle position, intake air temperature, manifold pressure, mass air flow, short/long-term fuel trim (bank 1), fuel level, control module voltage, ignition timing advance, oil temperature, ECU fuel rate, combined fuel rate and instant fuel economy. Actual availability depends on ECU support; the vehicle profile is descriptive, not proof of proprietary Hyundai diagnostic coverage.

Fuel-rate calculations prefer the ECU's standard PID 5E. When that is missing and MAF is available, the app estimates gasoline fuel flow using a 14.7:1 air-fuel ratio and 0.745 kg/L density. The estimate can be inaccurate during enrichment, deceleration fuel cut or varying fuel blends. Some engines do not expose MAF or direct fuel rate; economy is then unavailable. L/100 km is calculated only for a positive measured speed. A stationary car can still display L/h.

CSV logs contain a UTC sweep-completion timestamp and a value/quality pair for each selected signal. Quality is measured, calculated, or estimated; unavailable values and quality are blank. A single timestamp covers an entire sequential sweep and readings are not simultaneous. Actual frequency depends on adapter throughput and the number of selected signals; the displayed sweep duration helps determine suitable intervals.

## Development

JDK 17, Android SDK 35, Gradle 8.10.2. Open the repository in Android Studio or run:

```sh
gradle testDebugUnitTest assembleDebug
```

APK: `app/build/outputs/apk/debug/app-debug.apk`. CI executes the decoder tests and produces the debug APK automatically on main. Signed GitHub Releases are automated once the repository signing secrets are configured.

## Diagnostics roadmap

The first release intentionally sends only standard read-only Mode 01 queries (plus adapter setup commands). The separate transport and protocol layers are designed for later diagnostic features:

1. Read stored, pending and permanent emission-related trouble codes (Modes 03, 07, 0A), freeze-frame data, and readiness monitor status.
2. Add code descriptions, report exports and historical comparisons. Explicit confirmation before any future code clearing (which can reset readiness data).
3. Research Hyundai-specific modules, supported diagnostic services and adapter requirements using verified vehicle/ECU documentation; add read-only ABS, SRS and other modules where support is verified.
4. Consider controlled service tests and actuator commands only after identifying the exact ECU and adapter capabilities, documenting preconditions, and validating with a real vehicle. No generic unverified command terminal or ECU programming.

Standard ELM327 Bluetooth Classic is the initial transport. BLE-only and Wi-Fi adapters are not supported yet. Manufacturer-specific diagnostics often require different protocols or more capable adapters. Do not assume a cheap OBD reader can perform all functions of a professional scan tool.

## Testing status

The project includes JVM tests covering PID decoding, capability bitmaps, missing data, fuel calculations, and polling dependencies. Device/vehicle testing with the actual adapter is still required.

## Obtainium and release signing

The **Publish signed Android release** workflow runs on main pushes and manual dispatch. It assigns a monotonically increasing version code (10000 + release workflow run number), version name `0.1.<run number>`, and release tag `v0.1.<run number>`. It runs the release unit tests, builds the signed universal APK, verifies the signature, and publishes it as a normal GitHub Release. Automatic runs skip publication until signing secrets are present.

Create an app-specific release keystore once (keep a secure offline backup of it and its password). For example, on Linux/macOS with JDK 17 installed:

```sh
keytool -genkeypair -v -keystore lyd-odb-release.jks -storetype PKCS12 \
  -alias lyd-odb -keyalg RSA -keysize 2048 -validity 10000
base64 -w0 lyd-odb-release.jks > lyd-odb-release.base64
```

On macOS use `base64 < lyd-odb-release.jks | tr -d '\n' > lyd-odb-release.base64` instead if `-w0` is unsupported. PKCS12 uses the same key and store password in most JDK tools.

Add these **repository secrets** under [Settings → Secrets and variables → Actions](https://github.com/lydiaperspective/lyd-odb/settings/secrets/actions):

| Secret | Value |
| --- | --- |
| `ANDROID_KEYSTORE_BASE64` | Base64 text of keystore |
| `ANDROID_KEYSTORE_PASSWORD` | Keystore password |
| `ANDROID_KEY_ALIAS` | `lyd-odb` (or your existing alias) |
| `ANDROID_KEY_PASSWORD` | Key password (same as store password for the PKCS12 example) |

Never commit the keystore, secret values, or generated base64 file. After adding secrets, run [Publish signed Android release](https://github.com/lydiaperspective/lyd-odb/actions/workflows/release.yml) manually once. In Obtainium, add the repository URL:

```
https://github.com/lydiaperspective/lyd-odb
```

Choose the normal GitHub release source and the sole APK named `lyd-odb-<version>.apk` if prompted. Future releases update the same application ID, `com.lyd.odb`. Keep the same signing key for every release. If you previously installed the debug APK, export your logs first and uninstall it before installing the signed release; its signature is different and uninstalling erases local app data.
