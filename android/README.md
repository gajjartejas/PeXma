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
