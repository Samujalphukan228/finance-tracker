# Finance Tracker (Android)

A small, sideload-only Android app that asks **"what was this for?"** on the
payment screen before you pay, records the payment, and syncs it to the Rust
backend.

No Play Store, no root, no bank login. Personal use, open source.

> **Why is this possible at all?** GPay, PhonePe and Paytm refuse to complete a
> payment while a third-party Accessibility service is enabled. So the reader
> here asks for the purpose on the payment screen, then **switches itself off**
> before the PIN screen. The payment app sees no accessibility service and pays
> normally. The confirmation notification then switches the reader back on for
> the next payment.

## How it works

```
You open GPay / PhonePe / Paytm and enter the amount and payee
   │  (accessibility reader is ON)
   ▼
popup: "₹450 to Sharma Store — what was this for?"
   → Save → recorded locally as PENDING
   → reader switches itself OFF (disableSelf)
   ▼
You pay normally — the payment app never sees the reader
   │
   ▼
NotificationListener: "You paid ₹450 to Sharma Store"
   → row marked COMPLETED, synced to the backend
   → reader switches itself back ON for the next payment
```

If the screen reader misses the payment screen, the notification flow still
records the payment and asks for the purpose after you pay. Nothing is lost
either way.

## Auto re-arm (one adb command)

Android lets a service switch itself off but not back on. To re-arm
automatically after each payment, grant this once from a PC with USB debugging:

```bash
adb shell pm grant com.financetracker android.permission.WRITE_SECURE_SETTINGS
```

Without it, the app still works: it records the payment after the fact and asks
for the purpose. The status line in the app shows whether auto re-arm is ready;
tapping **Open accessibility settings** also lets you switch the reader back on
by hand.

## Requirements

- Android 8.0 (API 26) or newer.
- Google Pay (India), PhonePe, or Paytm installed.
- The backend from `../backend` running and reachable from the phone: either the
  hosted `https://finance-tracker-api-samujal.fly.dev/api/v1`, or your PC on the
  same Wi-Fi at `http://192.168.x.x:8090/api/v1`.

## Build the APK

### Option A — GitHub Actions (no Android Studio)

Push the repo to GitHub. The workflow at
`../.github/workflows/android.yml` builds a debug APK on every push and uploads
it as an artifact:

1. GitHub → **Actions** → **Build Android APK** → latest run.
2. Download **finance-tracker-debug-apk**.
3. Install `app-debug.apk` on the phone.

### Option B — Android Studio

1. Open the `android/` folder in Android Studio.
2. Let it sync.
3. Run on your phone (USB debugging) or **Build → Build APK(s)**.

### Option C — command line

The repo ships `android/build.sh`, which points Gradle at the local toolchain in
`~/.local/share/finance-build` (override with `FINANCE_BUILD_HOME`):

```bash
cd android
./build.sh
```

If you installed the SDK elsewhere, build manually:

```bash
export ANDROID_HOME=/path/to/android-sdk
export JAVA_HOME=/path/to/jdk-17
cd android
echo "sdk.dir=$ANDROID_HOME" > local.properties
gradle assembleDebug   # or /path/to/gradle-8.7/bin/gradle
```

The APK ends up at `app/build/outputs/apk/debug/app-debug.apk`.

## Install and set up

### Install over USB (optional)

With the phone connected and USB debugging enabled:

```bash
cd android
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Or copy the APK to the phone and install it, allowing **Install unknown apps**
for your file manager/browser.

1. Open **Finance Tracker**.
2. Grant these permissions:
   - **Accessibility → Finance Tracker payment reader** — allow. This asks for
     the purpose before you pay, and switches itself off for the payment.
   - **Notification access** — Settings → Notifications → Device & app
     notifications → Finance Tracker → allow. This confirms and completes the
     payment.
   - **Display over other apps** — allow. This draws the purpose popup.
   - **Battery unrestricted** — allow (important on Xiaomi/Samsung/Vivo/etc.).
3. Optional but recommended — re-arm the reader automatically after each
   payment, once from a PC with USB debugging:

   ```bash
   adb shell pm grant com.financetracker android.permission.WRITE_SECURE_SETTINGS
   ```

   Without it the reader stays off after a payment until you toggle it in
   Settings (or open the app, which tries to re-arm it).
4. Tap **Preview the purpose popup**. If the ₹450 / Sharma Store card appears and
   the keyboard opens, overlays and input are working.
5. Set **Backend URL**:
   - local: `http://192.168.1.10:8090/api/v1`
   - hosted: `https://finance-tracker-api-samujal.fly.dev/api/v1`

   Find your PC's LAN IP with `hostname -I`; the backend listens on
   `0.0.0.0:8090`.
6. Paste the **Device token** from `../backend/.env`
   (`FINANCE_DEVICE_TOKEN`). Save.
7. Set your **Wallet balance** so payments can be subtracted. Do this once, or
   whenever you want to reset it.
8. Open GPay and pay a small amount (₹1 is fine). The purpose popup appears on
   the payment screen before the PIN. Enter the purpose and save, then complete
   the payment. After the confirmation notification the reader re-arms (if the
   adb grant above was done).

## HTTP vs HTTPS

Find the PC's LAN IP with `hostname -I` (Linux) or `ipconfig` (Windows). If the
phone cannot reach the backend, allow the port and test it from the phone's
browser first:

```bash
sudo ufw allow 8090/tcp        # if you use ufw
curl http://<PC-LAN-IP>:8090/health
```

The phone browser should show `{"status":"ok"}` at
`http://<PC-LAN-IP>:8090/health`. If it does not, the phone and PC are on
different networks or the firewall is blocking the port.

The app allows cleartext HTTP for LAN testing
(`app/src/main/res/xml/network_security_config.xml`). That is fine on your own
Wi-Fi. If you expose the backend to the internet, put it behind HTTPS and remove
the cleartext exception.

## Phone quirks

- **Xiaomi/Redmi (MIUI):** enable Autostart, set battery saver to "No
  restrictions", and lock the app in Recents.
- **Samsung:** Settings → Battery → Background usage limits → never sleeping
  apps → add Finance Tracker.
- **Vivo/Oppo/Realme:** allow auto-start and background activity.

Notification listeners are usually restarted by Android after a reboot; battery
optimisation is the main reason they get killed.

## Known limitations

- The reader asks for the purpose **before** payment, but UPI apps only stay
  unblocked because it switches itself off once you save. If the reader cannot
  parse the payment screen, the payment still goes through the notification
  fallback (purpose asked after you pay).
- Automatic re-arm needs the one-time `WRITE_SECURE_SETTINGS` adb grant. Without
  it, switch the reader back on from the app or Android settings.
- It parses both the payment screen and the notification. A wording or layout
  change in GPay/PhonePe/Paytm can break it; the debug panel at the bottom of
  the app shows the last screen and notification, so fixing it is a small change
  in `PaymentParser.kt`.
- Some payment apps hide overlays. If the pre-payment popup is hidden, the
  notification fallback still records the payment and asks for the purpose.
- Not publishable on the Play Store. Sideload only.
- The backend persists to `FINANCE_DATA_FILE` (default `finance-data.json`); the
  phone's local SQLite database is still the source of truth while offline.
- All three packages are watched (`PaymentApps.TARGET_PACKAGES`); normally only
  one is installed.

## Privacy

- The accessibility reader only looks at the three payment packages
  (`PaymentApps.TARGET_PACKAGES`); every other app is ignored. Password fields
  (`node.isPassword`) are skipped explicitly.
- It is enabled only long enough to ask for the purpose; it switches itself off
  before the PIN screen and re-arms after the payment.
- Only the extracted amount and payee are stored, never raw screens or
  notifications.
- The debug panel keeps the last screen/notification locally in
  SharedPreferences; it is not uploaded.
- API calls are authenticated with the device token and sent over HTTPS when the
  hosted backend is used.

## License

MIT — see `../LICENSE`.
