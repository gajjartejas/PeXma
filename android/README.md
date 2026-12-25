# Expense tracker Android app

| | ID | Name on the phone | Key |
| --- | --- | --- | --- |
| Real app | `com.gajjartejas.expenses` | My Expenses | Your release key |
| Test app | `com.gajjartejas.expenses.debug` | Expenses Test | This computer’s debug key |

They are separate apps with separate data, so both fit on one phone. Only the test app offers the example ledger.

## Build the real app

```bash
./gradlew :app:assembleRelease
```

The app is `app/build/outputs/apk/release/app-release.apk`. Raise `versionCode` in `app/build.gradle.kts` before an update.

## Move to another phone

1. On the old phone, open **More → Export and restore** and export **All time** with documents. Save the ZIP somewhere private, because it is not encrypted.
2. Install the app on the new phone and open the same screen. Tap **Choose an export** and pick the ZIP.

The app checks the whole file before it changes anything, and asks before it replaces what is there. An export made by the web app works too. An export of a period is for reading only. If the phone syncs, disconnect it first.

## Android’s own backup

Android copies the ledger to your Google account about once a day, while the phone charges, is idle and is on Wi-Fi. It comes back by itself when the app is installed on a phone with the same Google account, and with Android’s copy from one phone to another. **More → Export and restore → Back up with Android** shows how the latest backup went, and switches it off.

- **What is in it:** the whole ledger, the theme, and the newest documents that fit. Google allows 25 MB for each app. A ledger with 20,000 purchases takes about 15 MB of that, and one with more than about 30,000 is too large. For more documents, use an export or sync.
- **Who can read it:** nobody but you. The app makes a backup only when Android encrypts it with the screen lock, or sends it straight to another phone. This needs Android 9 or newer.
- **What stays behind:** the connection to a server. Connect the new phone again.
- **What it never does:** replace a ledger that already has transactions.

To try it, use an emulator and Android’s test store:

```bash
adb shell bmgr enable true && adb shell bmgr transport com.android.localtransport/.LocalTransport
```

```bash
adb shell settings put secure backup_local_transport_parameters is_encrypted=true
```

```bash
adb shell bmgr backupnow com.gajjartejas.expenses.debug
```

Then remove the test app and install it again.

## Keep the release key safe

The key and its password are in `~/Documents/expenses-signing/`, outside the project. Android accepts an update only if it is signed with the same key. **Without that folder you cannot update the installed app**, only remove it together with its data, so keep a copy somewhere safe and private. To use another place, set `expenses.signing=/path/to/keystore.properties` in `~/.gradle/gradle.properties`.

## Test

```bash
./gradlew :app:testDebugUnitTest
```

These include syncing through the real web server, if `npm install` was run in `web/`. The device tests need an emulator or a phone, and use only the test app:

```bash
./gradlew :app:connectedDebugAndroidTest
```
