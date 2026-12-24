# LYD OBD

An Android OBD-II live dashboard and data logger, developed for the owner's **2014 Hyundai Tucson GLS, 2.0 L gasoline, front-wheel drive, six-speed manual**. Written in Kotlin with Jetpack Compose.

## Features

- Connect to a paired Bluetooth Classic serial-port (SPP) ELM327-compatible adapter; automatic OBD protocol selection.
- Discover SAE Mode 01 PIDs reported by the connected ECU, including additional PID pages; missing continuation replies remain inconclusive.
- Settings → Adapter capabilities: run a read-only capability test, save the adapter/vehicle report, retest and share results. Confirmed unavailable signals are automatically unchecked and excluded from recording/polling for that profile.
- Live dashboard: independently add, change, remove and reorder numeric cards and arc dials. Layout is saved locally.
- Select which signals are recorded and the target sampling interval (250 ms–5 s). Only selected logging columns are saved; live display signals and calculation dependencies may also be queried.
- Start/stop a recording manually; background connection via a foreground service, with a partial wake lock only while recording. CSV files are local and can be exported or deleted from Logs.
- Metric units (km/h, °C, L/h, L/100 km); unknown and unsupported values are not fabricated.
- Generic OBD-II diagnostic fault codes: stored/confirmed (03), pending (07) and permanent (0A), MIL status and reported stored-code count (0101).
- Saved, timestamped fault scans linked to the active drive log, common offline descriptions, individual/history CSV export, and separately configurable automatic scans on connect and during recordings.
- Confirmed Mode 04 clearing with engine-off/stationary checks, a saved pre-clear record, acknowledgement detection and automatic post-clear scan.

## Setup and use

1. Install the signed APK from [GitHub Releases](https://github.com/lydiaperspective/lyd-odb/releases) using Obtainium once signing is configured. For development only, use the `lyd-odb-debug` artifact from the **Android build** workflow or build locally below.
2. Plug the adapter into the vehicle's OBD-II port. Pair it in Android's Bluetooth settings.
3. With the car parked and ignition on, open LYD OBD, tap **Connect**, grant Nearby devices permission, and choose the paired adapter. Notification permission is recommended for connection/recording status.
4. Use **Edit layout** or **+ Add display** to create your dashboard. In **Settings**, choose the fields to log. Start a recording, then stop it before exporting from **Logs**.
5. Open **Faults** to inspect the latest scan, scan manually, view previous scans or export a fault-code CSV. In Settings, disable automatic fault scans independently for connection and recording if desired.
6. Disconnect the app and remove the adapter when not in use, especially if it remains powered with the ignition off.

Use or adjust the app only when safely parked. No internet access is required or requested by the app.

## Adapter capability testing

With the car safely parked, ignition ON (preferably engine OFF), connect to the Bluetooth reader, stop recording if active, then open **Settings → Adapter capabilities → Test adapter capabilities**.

The test reads the adapter's reported identification, protocol, voltage and CAN-header visibility; requests the standard PID support pages and attempts each live-data signal; checks the response to stored/pending/permanent DTC requests, MIL/readiness status, freeze-frame support, CAN onboard monitor support, VIN and calibration information. This is a read-only discovery operation: no code clearing, actuator control, ECU programming or probing of arbitrary proprietary requests. A response to standard diagnostics or CAN headers does not establish Hyundai-specific bidirectional support.

Result categories:
- **Verified:** a valid reading was received (or the required inputs for a calculated signal were verified).
- **Advertised:** the ECU advertises this PID, but no successful sample has been verified.
- **Unavailable:** a valid supported-PID bitmap indicates the PID is not present and no successful sample overrode it; excluded from polling/CSV and unchecked/disabled in logging settings.
- **Inconclusive:** the ECU or adapter could not establish support, e.g. an advertised continuation bitmap is missing or no freeze frame is stored. These data sources remain selectable so a temporary missing response does not permanently disable them.

The report is stored locally per Bluetooth adapter and vehicle identity, if a valid unambiguous VIN is available. Only a VIN hash and its final six characters are stored; the full VIN and Bluetooth address are omitted from the shareable text report. If the VIN cannot be confirmed, the report remains historical after disconnect and fresh ECU discovery is used on reconnect. Saved profiles are reused only when the adapter and VIN match; fresh advertised support overrides an older negative. User selection preferences are retained globally, so a source that becomes available again can be restored automatically. Existing gauges are preserved and marked unavailable when appropriate. Retesting replaces the matching profile. The saved report's date is visible and a disconnected report is explicitly historical.

The test pauses normal live polling and cannot run during a drive recording. If the transport breaks mid-test, a partial probe does not replace the previous saved result.

### Diagnostic dump for development

Choose **Settings → Adapter capabilities → Detailed test & capture diagnostic dump** for a broader read-only discovery. It follows advertised Mode 01 PID pages through E0 and samples additional offered PIDs, follows available frame-0 freeze-frame and CAN onboard test-result bitmaps, and repeats selected queries with CAN headers to identify responding ECU addresses. It does not perform proprietary ECU scans or actuator tests. Slow adapters may take several minutes. Both regular and detailed tests capture the actual command/response transcript (including negative replies, elapsed times, and transport failures).

The latest capture is kept separately per vehicle and included in ZIP backups. Even an interrupted capture is saved, while the previous successful capability report is retained. Tap **Save file** to write a timestamped `.txt` document or **Share file** to send it to another app, then attach the file when requesting support. Every new test replaces the latest capture for that vehicle. Raw VIN responses, VIN hash/suffix, configured profile name and Bluetooth address are deliberately omitted; raw calibration and other ECU/adapter replies may still include identifying information. Review the file before sharing. Large responses are bounded and the dump explicitly marks truncation.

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

## Fault-code diagnostics

The **Faults** tab reads the standard emissions-related trouble-code services (SAE J1979 Modes 03, 07, 0A) and the malfunction indicator lamp (MIL) status and reported stored count via PID 01. It decodes P/C/B/U code families, legacy reply padding, CAN code counts, multi-frame CAN messages and ECU identifiers when returned. Multiple ECU replies are kept separate when identifiers are available. Unsupported, malformed and absent responses are distinguished from genuine zero-code responses. Common generic code descriptions are bundled, but this is not an exhaustive or manufacturer-specific lookup.

By default a scan is saved on connection and at the start of each recording, then approximately every 60 seconds during recording. These two automatic options are independently configurable in Settings. A scan temporarily pauses live polling; the CSV timestamps reflect the gap. Fault scans are separate from the telemetry CSV, can be exported individually or together, and include the matching drive filename when recorded during a drive. Exports include timestamp, scan reason, diagnostic category, status, ECU (when provided), fault code, description, clear outcome and raw reply.

### Clearing fault codes

Only clear codes after addressing the underlying issue. Safely park with the parking brake engaged, ignition ON and engine OFF; stop recording first. Tap **Clear codes** in Faults and explicitly confirm. The app checks fresh RPM and vehicle speed, saves a pre-clear snapshot, checks RPM and speed again, records the clear attempt, then sends the standard Mode 04 request once. A missing speed/RPM reading, a running or moving vehicle, an incomplete stored-code scan, or a storage error prevents the clear request. No automatic clearing or automatic retry. The prior scan remains in history, and an after-clear scan is saved if the connection remains available. A missing acknowledgement is reported as unconfirmed, not as a successful clear.

Mode 04 may also erase freeze-frame/test results and reset emissions readiness; it does not repair the underlying issue. Permanent codes are not directly cleared by a scan tool. See [ELM327 reference, trouble code reading and resetting](https://www.elmelectronics.com/wp-content/uploads/2017/04/ELM327L_DSB.pdf) and [Permanent Diagnostic Trouble Codes](https://www.bar.ca.gov/arsc/newsletters/newsletter/fall-2019/permanent-diagnostic-trouble-codes).

### Diagnostics roadmap

1. Add freeze-frame data, individual readiness monitors, mode 06 test results and an expanded code-description index.
2. Research Hyundai-specific modules, supported diagnostic services and adapter requirements using verified vehicle/ECU documentation; add read-only ABS, SRS and other modules where support is verified.
3. Consider controlled service tests and actuator commands only after identifying the exact ECU and adapter capabilities, documenting preconditions, and validating with a real vehicle. No generic unverified command terminal or ECU programming.

Standard ELM327 Bluetooth Classic is the initial transport. BLE-only and Wi-Fi adapters are not supported yet. Manufacturer-specific diagnostics often require different protocols or more capable adapters. Do not assume a cheap OBD reader can perform all functions of a professional scan tool.

## Dashboard profiles and screens

Open **Dashboard → Profiles** to create an empty named profile, duplicate the active profile, select a saved profile, rename it or delete it. Each profile has its own independently saved layout. Open **Screens → Add screen** to add a named page; swipe horizontally, use the arrows or choose a page from the Screens menu. Add and edit displays per screen. The previous single dashboard is automatically migrated into the Default profile's Main screen. All edits and the active profile are saved locally; logging preferences and recordings are independent. Only the active profile's display signals (across its pages) are added to normal polling.

The Add/Edit display picker lists only verified live data sources. When disconnected it uses the last saved adapter capability report; if no source has been verified, connect and run the capability test. Existing displays are retained across capability changes; an unavailable display will show no reading rather than being silently deleted.

## Advisory warnings

The Warnings tab continuously screens known supported standard live data during an active connection, separately from the selected CSV columns, using periodic sweeps (target about five seconds, adapter speed permitting). Warnings record observed evidence, time and the active drive log if any. Android notifications are available when permitted. Dismiss hides the current occurrence (it is eligible again after sustained recovery); **Ignore type** suppresses the rule until restored from the Ignored menu. History and ignores are stored locally, and monitoring can be disabled in Settings.

Initial illustrative screening rules (not Hyundai-specific service limits):

| Pattern | Trigger condition | Minimum duration |
| --- | --- | --- |
| Coolant temperature high | ≥115 °C, engine running | 10 s |
| Oil temperature high | ≥140 °C, engine running | 30 s |
| Control-module voltage low | ≤11.8 V, engine running | 60 s |
| Control-module voltage high | ≥15.5 V, engine running | 30 s |
| Positive bank 1 fuel correction | STFT + LTFT ≥25 percentage points; warm, closed-loop, moderate operating conditions | 45 s |
| Negative bank 1 fuel correction | STFT + LTFT ≤−25 percentage points; same preconditions | 45 s |

At least three valid samples are required; missing/estimated readings and long gaps reset the evidence window. Recovery requires a sustained return toward normal with hysteresis. Disconnecting ends monitoring, not proof of recovery. The checks are advisory, not confirmed DTCs, predictions or substitutes for the vehicle's warning systems and service procedures. Real vehicle testing is required to validate and refine them. Extra polling and diagnostic operations can reduce dashboard/log sample rate; missing sensors prevent dependent rules from running. No additional control or programming commands are used.

## Vehicle profiles

Tap the active vehicle name in the main header to open **Vehicle profiles** from any tab, including the dashboard. Switch vehicles, add a new profile or edit the active profile directly. The same controls remain available in Settings → **Vehicle profiles**. The existing Tucson and all original data remain the default vehicle. Each additional vehicle has separate dashboard profiles, logging preferences, last adapter and capability reports, drive CSVs, diagnostic scans, warning history/ignored types and maintenance records. Disconnect before switching or adding a vehicle. Vehicle profiles are intentionally not deletable in this first version to prevent accidental loss of their service history. The app does not automatically infer which physical vehicle is attached; select the correct profile before connecting.

## Maintenance tracker

Open the **Maint.** tab, or select **Add to maintenance** on a saved fault code or warning. A prefilled order retains a snapshot of the original evidence. This is a planning record, not confirmation that any particular part needs replacement.

- Create manual orders, add/edit/remove parts with quantities, optional HTTP(S) product links and unit prices, plus labour and other costs (tax, shipping, fees). Prices are entered manually in a single currency per record (CAD default); no currency conversion or automatic price fetching. Unpriced parts are clearly excluded from the known total.
- Orders remain pending until Mark done & archive. Enter the actual service date and odometer in km to complete the order; its costs, source and photos remain in Archived.
- Service logs record completed work such as oil changes with date, odometer, notes, optional costs/parts and photos. Archived orders are also retained independently.
- Save an order or service log before attaching images via Android's document picker. Images are copied into private storage as JPEGs, resized to a maximum of 2560 pixels on the long edge (not byte-for-byte originals). View and remove them in the record. Records and photos stay on the device unless exported.

## Full backup and restore

Settings → **Backup & restore** exports a ZIP with all vehicle profiles, settings, dashboard layouts, saved adapter reports, drive and fault CSVs, diagnostic history, warning history/ignore lists, maintenance records and photos. It includes the active vehicle selection. Android Bluetooth pairings, permissions and external files are not part of the backup.

Import replaces all local data with the backup after explicit confirmation; it is not a merge. Disconnect first and export your current data before restoring. The app stages the archive, checks the version, entry paths, sizes and per-file SHA-256 checksums, validates the data and referenced images, creates a local rollback snapshot and journals the replacement to recover an interrupted restore on next app startup. Backups are limited to 2 GiB of uncompressed payload and fewer than 10,000 entries; restoration needs additional free storage for staging and rollback. ZIP files are **not encrypted**, and may contain sensitive vehicle and repair details. Store them privately. Import only backups you trust.

## Background and automatic recording

A top-of-screen permission banner lists missing Bluetooth or notification access, and missing companion authorization when the active vehicle has auto-start enabled. Items disappear after access is granted or the feature is turned off. Use App settings if Android no longer shows a permission prompt. The document picker needs no broad storage permission.

Recording runs in a connected-device foreground service (a persistent connection notification, with Start/Stop recording and Disconnect controls). A partial wake lock is held while logging, including when the screen is off. The warning channel can alert while the service is active; grant notification permission on Android 13+.

Settings → **Automatic recording** is opt-in and stored per vehicle. Pair your OBD reader and a unique Bluetooth trigger (for example the car's stereo) in Android first. Configure the trigger and the Bluetooth Classic OBD adapter, choose whether to start CSV recording and whether to disconnect on trigger loss. The app matches an actual paired-device ACL connection, selects that vehicle only when idle, and starts logging using that profile's existing selected signals and interval after the OBD handshake. A device that is merely nearby or powered does not trigger recording, and a typical OBD reader may not establish an ACL connection without the app connecting to it; a stereo is usually the better trigger. Disable automatic recording when moving a shared adapter between vehicles without distinct triggers.

On Android 12+ use **Authorize background start** to grant a companion-device association through Android's consent dialog. If not authorized or if Android rejects a background service start, the app offers a notification to connect/record with a tap (notification permission required). No repeated automatic retries are made, no connection starts merely because a profile is enabled or restored, and active sessions are never interrupted by a trigger. Automatic stop applies only to that automatically started session. Force-stop, system restrictions, battery settings, unavailable adapters and reconnect timing can prevent background starts; this needs on-device validation. Android association and Bluetooth pairing permissions are not restored by a backup.

References: [Android background foreground-service restrictions](https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start), [companion device pairing](https://developer.android.com/develop/connectivity/bluetooth/companion-device-pairing), [Bluetooth broadcast exceptions](https://developer.android.com/develop/background-work/background-tasks/broadcasts/broadcast-exceptions).

## Testing status

The project includes JVM tests covering PID decoding, capability bitmaps, missing data, fuel calculations, polling dependencies, CAN and legacy DTC decoding, malformed data, ECU identities, complete and incomplete scans, clear acknowledgements, engine-off gating, and pre-clear storage failures, capability bitmap discovery, missing pages, verified sample overrides, calculated-source availability, VIN parsing, read-only probe sequencing, warning timing, context and suppression, and dashboard profile migration, copying, deletion and source filtering, maintenance costs/completion, vehicle namespace isolation, ZIP round-trip, path validation and integrity checks, unique automatic vehicle triggers and disabled or ambiguous matches. Device/vehicle testing with the actual adapter is still required.

## Obtainium and release signing

The **Publish signed Android release** workflow runs on main pushes and manual dispatch. It assigns a monotonically increasing version code (10000 + release workflow run number), version name `0.1.<run number>`, and release tag `v0.1.<run number>`. It runs release unit tests, builds and verifies the signed universal APK, uploads the verified APK as a run-specific artifact, and publishes it as a normal GitHub Release. Debug and signed builds from different commits may run concurrently, subject to GitHub runner limits. Only the publication job is serialized; it checks the newest published version number and skips a stale release if a newer successful version has already been published. Automatic runs skip publication until signing secrets are present.

Create an app-specific release keystore once (keep a secure offline backup of it and its password). For example, on Linux/macOS with JDK 17 installed:

```sh
keytool -genkeypair -v -keystore lyd-odb-release.jks -storetype PKCS12 \
  -alias lyd-dev -keyalg RSA -keysize 2048 -validity 10000
base64 -w0 lyd-odb-release.jks > lyd-odb-release.base64
```

On macOS use `base64 < lyd-odb-release.jks | tr -d '\n' > lyd-odb-release.base64` instead if `-w0` is unsupported. PKCS12 uses the same key and store password in most JDK tools.

Add these **repository secrets** under [Settings → Secrets and variables → Actions](https://github.com/lydiaperspective/lyd-odb/settings/secrets/actions):

| Secret | Value |
| --- | --- |
| `ANDROID_KEYSTORE_BASE64` | Base64 text of keystore |
| `ANDROID_KEYSTORE_PASSWORD` | Keystore password |
| `ANDROID_KEY_ALIAS` | `lyd-dev` |
| `ANDROID_KEY_PASSWORD` | Key password (same as store password for the PKCS12 example) |

Never commit the keystore, secret values, or generated base64 file. After adding secrets, run [Publish signed Android release](https://github.com/lydiaperspective/lyd-odb/actions/workflows/release.yml) manually once. In Obtainium, add the repository URL:

```
https://github.com/lydiaperspective/lyd-odb
```

Choose the normal GitHub release source and the sole APK named `lyd-odb-<version>.apk` if prompted. Future releases update the same application ID, `com.lyd.odb`. Keep the same signing key for every release. If you previously installed the debug APK, export your logs first and uninstall it before installing the signed release; its signature is different and uninstalling erases local app data.
