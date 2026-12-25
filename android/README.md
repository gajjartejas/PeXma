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
