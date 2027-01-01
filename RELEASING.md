# Releasing a YouKids APK to Afterlight

Follow this flow every time a new YouKids version is pushed to TVs.
Afterlight serves the APK to the in-app updater, so a mistake here reaches
every installed TV.

- Settings page: https://afterlight.yasiraz.my/settings ("YouKids APK" section)
- Public update feed (what TVs read): https://afterlight.yasiraz.my/api/v1/public/app-updates/youkids

## 0. Before you start

- Work on `main` with a clean tree (`git status --short` prints nothing, apart
  from changes that are meant to ship; commit those first).
- Build on **this Mac**. Release builds are signed with this machine's debug
  key (`signingConfigs.getByName("debug")` in `app/build.gradle.kts`). An APK
  signed anywhere else will not install over the TVs' current version.
- Gradle needs Android Studio's bundled JDK:

  ```bash
  export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
  ```

## 1. Pick the next version

Read what Afterlight currently serves:

```bash
curl -s https://afterlight.yasiraz.my/api/v1/public/app-updates/youkids | python3 -m json.tool
```

- New `versionCode` = the **higher** of (server `version_code`, local
  `versionCode`) **+ 1**. TVs are only offered a strictly higher code.
- New `versionName` = bump the minor number (e.g. `2.19` → `2.20`).

Set both in `app/build.gradle.kts` (`defaultConfig.versionCode` / `versionName`).

## 2. Test and build the release APK

```bash
./gradlew :app:testDebugUnitTest :app:assembleRelease
```

Output: `app/build/outputs/apk/release/app-release.apk`

Check the package and note the checksum:

```bash
~/Library/Android/sdk/build-tools/36.0.0/aapt2 dump badging app/build/outputs/apk/release/app-release.apk | head -1
```

```bash
shasum -a 256 app/build/outputs/apk/release/app-release.apk
```

The badging line must show `name='com.example.youkids'` and the new
`versionCode` / `versionName`.

## 3. Smoke-test on the TV emulator

The release build is minified (R8), so check that it starts.

```bash
~/Library/Android/sdk/emulator/emulator -avd Television_4K -no-snapshot-save -no-audio
```

Run that in the background, wait for boot, then:

```bash
ADB=~/Library/Android/sdk/platform-tools/adb
$ADB install -r app/build/outputs/apk/release/app-release.apk
$ADB logcat -c
$ADB shell am start -n com.example.youkids/.MainActivity
```

Check that:

- the home screen loads the catalogue (take a screenshot with
  `$ADB exec-out screencap -p > shot.png`), and
- `$ADB logcat -d -b crash | grep FATAL` prints nothing. If it prints
  anything, don't publish: find the cause, fix it, and repeat from step 2.

Note: because the local build is newer than the server, no "update available"
dialog appears. Don't press Back to dismiss one, or you leave the app.

## 4. Commit and push

```bash
git add app/build.gradle.kts
git commit -m "chore(release): bump YouKids to <versionName>"
git push origin main
```

## 5. Upload on the Afterlight settings page

Use the built-in browser.

1. Open https://afterlight.yasiraz.my/settings. If it redirects to
   `/login`, ask the user to sign in in the browser pane (never type the
   password), then reload settings.
2. In the **YouKids APK** form, set **Version code** and **Version name** to
   the new values with real key presses: click the field, press End, press
   Backspace until it is empty, then type. Cmd+A does not select the old text
   (the new text is added to it), and setting the value programmatically does
   not stick because the page resets it.
3. **APK file:** attach `app/build/outputs/apk/release/app-release.apk` with the
   browser's `file_upload` tool (absolute path; find the input with
   `type="file"`). If that tool is missing or fails, reveal the APK in Finder
   and ask the user to click **Choose File** and pick it.
4. Verify before publishing (run in the page):

   ```js
   const f = document.querySelector('input[type=file]').files[0];
   [f?.name, f?.size,
    document.querySelector('form.settings-form input[type=number]')?.value,
    document.querySelector('form.settings-form input[maxlength="40"]')?.value]
   ```

   Expect `app-release.apk`, the exact byte size of the built APK, and the
   new version code and name. If any value is wrong, retype it or attach the
   file again.
5. Click **Publish APK**, wait for "Publishing..." to finish, and confirm the
   section now lists `YouKids <versionName>`.

## 6. Verify what TVs will get

```bash
curl -s https://afterlight.yasiraz.my/api/v1/public/app-updates/youkids | python3 -m json.tool
```

`version_code`, `version_name`, `file_size` and `sha256` must all match step 2.
If the checksum differs, the wrong file was uploaded: publish again with the
correct APK.

## 7. Report back

Tell the user:

- the new version and code,
- the commits that were pushed,
- the checksum match from step 6,
- anything not checked (for example, the emulator test was skipped).
