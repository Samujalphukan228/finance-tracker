# Finance Tracker (Android)

A small, sideload-only Android app that watches **Google Pay / PhonePe / Paytm**
payment notifications, records every payment, syncs it to the Rust backend, and
shows the ones still missing a purpose at the top of the app.

No Play Store, no root, no bank login. Personal use, open source.

> **Why no popup and no notification?** UPI apps block a payment if anything is
> drawn over their payment screen or if a third-party Accessibility service is
> enabled. Notifications posted from the background are also unreliable on
> phones with aggressive battery managers (Realme/ColorOS, Xiaomi, Vivo), which
> silently drop them. So this app does neither: it only *reads* the payment
> app's confirmation notification, and the purpose is entered inside the app.

## How it works

```
You pay in GPay / PhonePe / Paytm (nothing of ours is running over it)
   │
   ▼
NotificationListener: "You paid ₹450 to Sharma Store"
   │
   ▼
PaymentParser → amount + payee → saved + synced to the backend
   │
   ▼
Open Finance Tracker:
   Needs a purpose (1)
   ₹450 to Sharma Store  •  2 Dec, 18:37   [Food] [Travel] [Bills] [Other…]
   → one tap saves the purpose and syncs it
```

A purpose can never be lost: the payment is already recorded, and it stays in
the **Needs a purpose** section until you give it one.

**Sync** (and simply opening the app) also *downloads* the backend's history, so
reinstalling the app or clearing its data does not lose past payments.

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
   - **Notification access** — Settings → Notifications → Device & app
     notifications → Finance Tracker → allow. This is what records payments.
   - **Battery unrestricted** — allow (important on Xiaomi/Samsung/Vivo/etc.).
3. Set **Backend URL**:
   - local: `http://192.168.1.10:8090/api/v1`
   - hosted: `https://finance-tracker-api-samujal.fly.dev/api/v1`

   Find your PC's LAN IP with `hostname -I`; the backend listens on
   `0.0.0.0:8090`.
4. Paste the **Device token** from `../backend/.env`
   (`FINANCE_DEVICE_TOKEN`). Save.
5. Set your **Wallet balance** so payments can be subtracted. Do this once, or
   whenever you want to reset it.
6. Open GPay and pay a small amount (₹1 is fine). The payment is recorded and
   synced immediately.
7. Open **Finance Tracker** — the payment is at the top under **Needs a
   purpose**. Tap **Food**, **Travel**, **Bills**, or **Other…** to name it.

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

- The purpose is entered **inside the app**, so you have to open Finance Tracker
  after paying. In exchange, nothing can be blocked by the payment app or the
  phone's notification policy.
- It parses the payment app's notification. A wording change in GPay/PhonePe/
  Paytm can break it; the debug panel at the bottom of the app shows the last
  notification, so fixing it is a small change in `PaymentParser.kt`.
- Payments without a purpose stay in the **Needs a purpose** section until you
  give them one; they are recorded and synced either way.
- Not publishable on the Play Store. Sideload only.
- The backend persists to `FINANCE_DATA_FILE` (default `finance-data.json`); the
  phone's local SQLite database is still the source of truth while offline.
- All three packages are watched (`PaymentApps.TARGET_PACKAGES`); normally only
  one is installed.

## Privacy

- Only the payment confirmation notification from the three payment packages is
  read (`PaymentApps.TARGET_PACKAGES`); every other app is ignored.
- No accessibility service, no overlay, and no notification is posted by this
  app, so PIN screens and other apps' contents are never readable by it.
- Only the extracted amount and payee are stored, never raw notifications.
- The debug panel keeps the last notification locally in SharedPreferences; it
  is not uploaded.
- API calls are authenticated with the device token and sent over HTTPS when the
  hosted backend is used.

## License

MIT — see `../LICENSE`.
