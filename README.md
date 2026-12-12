# UClip Android

UClip keeps the **100 most recent plain-text clips** on your phone and can sync them with another Android device. To reuse a clip in another app, tap the **floating UClip icon** at the edge of the screen, then tap a history entry. UClip copies the full text and closes the panel so you can paste into the field you were using. Clips can contain links and multiple lines.

<p>
  <img src="design/history.png" width="238" alt="UClip history showing a multiline note and a link">
  <img src="design/overlay.png" width="238" alt="UClip history panel open over another Android app">
</p>

## Run on an emulator

Open the project in Android Studio and run the `app` module. UClip uses Kotlin, Jetpack Compose, and Room. It runs on Android 10 (API 29) or later and builds with Android SDK 36 and JDK 17. On Linux or macOS, you can also launch an existing Android Virtual Device (AVD) from the repository root. Replace the example name with your AVD name.

```bash
./scripts/run-emulator.sh Pixel_2_API_30
```

The app currently displays its controls in Chinese. The steps below give their English equivalents.

1. **Save text.** Select text in a browser or another app, choose **Share → UClip**, review the preview, and tap **Save**. To save text you already copied, open UClip and tap **Save from clipboard**.
2. **Enable the floating icon.** Open **Settings → Floating icon**, allow UClip to display over other apps in Android settings, then return. The icon is off by default. History and the Android share menu also work without this permission.
3. **Copy into another app.** Open a text field in another app, tap the floating icon, then tap an entry and paste. Even when the preview fits only two lines, UClip copies the entire entry. Drag the icon to change its height or dock it on the other edge. Tap outside the panel or tap **Collapse** to close it.
4. **Sync two phones.** Connect both to the same local network. On the receiving phone, open **Settings → Device sync**, tap **Start receiving**, then **Copy invitation**. Send the invitation to the other phone. In its sync settings, tap **Paste invitation**, then **Sync now**. Both phones show how many clip bodies they sent and received and when the last sync succeeded. You can reuse an invitation for ten minutes while the receiver is active. Start a new session after it stops or expires.

## History, overlays, and privacy

| Feature | Behavior |
| --- | --- |
| Android share menu | UClip accepts plain text through `ACTION_SEND`, `text/plain`, and `EXTRA_TEXT`. Saving requires confirmation. Canceling returns to the source app. A share request keeps its ID across rotation or a retry. |
| History screen | Entries appear newest first. Search matches a literal substring in local history, including Chinese text. Tap a preview to read the full entry or tap **Copy** to copy it. Empty history points to the share menu. Clear the query to leave an empty search result. |
| Floating panel | Opening the panel or copying an entry preserves history order. A drag begins at Android's touch threshold. On release, the icon snaps to the nearest edge. UClip remembers the edge and relative height across rotation. The panel scrolls through long lists and explains how to save the first clip when empty. |
| Clipboard and storage | UClip reads the clipboard on a user action while its window has focus. Saving a clip marked sensitive requires a separate confirmation. UClip hides its preview and restores the sensitive flag when copying it. Each clip can contain up to 64 KiB of UTF-8 text. An app-private database stores history. Android backups exclude history and preferences. |
| Overlay lifecycle | A foreground service hosts the `TYPE_APPLICATION_OVERLAY` window. The panel leaves input focus with the app underneath. UClip removes the overlay on lock and restores the collapsed icon on unlock. Pages that block overlays temporarily hide the icon. Turning the icon off or revoking permission stops the service. Android 13 and later provide system copy feedback. |
| Appearance and accessibility | UClip uses a single-column layout, paper-white and dark-green backgrounds, and sage accents. It follows the system theme and font size. The icon has a 48 dp touch target and screen reader actions for docking on either edge. The panel includes a **Collapse** button. |

The original Android research draft is in the local copy awaiting import into the project documentation service. The design also draws on the UClip visual guidelines and Android's sharing, clipboard, and overlay APIs. [Project documentation](https://router.whiteskirt.top:15173/api/workspace/project-docs/) · [UClip visual guidelines](https://router.whiteskirt.top:15173/api/workspace/project-docs/source/uclip/design-system/uclip/MASTER.md) · [Receiving shared content](https://developer.android.com/develop/ui/compose/sharing/receive) · [Clipboard access](https://developer.android.com/about/versions/10/privacy/changes#clipboard-data) · [Copy feedback and sensitive content](https://developer.android.com/develop/ui/views/touch-and-input/copy-paste) · [Overlay windows](https://developer.android.com/reference/android/view/WindowManager.LayoutParams#TYPE_APPLICATION_OVERLAY)

## How the 100-clip sync works

1. **Order and deduplicate.** Each explicit save gets a UUID and a save time. When two clips contain identical text, the newest save wins. Case, newlines, and surrounding whitespace count. Entries with the same save time sort by ascending ID. Arrival time does not affect the order.
2. **Select the clips to transfer.** Each phone sends metadata for up to 100 entries, including the ID, save time, SHA-256 digest of the text, and sensitive flag. Both choose the same newest 100 from the combined set. Each sends only the selected clip bodies its peer is missing. The receiver verifies each digest. Repeating a sync with unchanged history transfers zero clip bodies.
3. **Merge and acknowledge.** After verification, each phone merges the selected entries with its current history in a Room transaction, removes duplicates, and keeps the newest 100. This includes new saves made during sync. The receiver commits and sends an acknowledgment before the initiator commits. If the acknowledgment is lost, the sync can be retried. Removing an older clip to make room affects only local storage.
4. **Verify the peer.** The receiving device keeps its private key in Android Keystore. Its invitation contains the address, port, certificate fingerprint, and a random session credential. The peers check the TLS certificate fingerprint and invitation before exchanging history. The invitation works only during the receiving session and is marked sensitive when copied. [Android Keystore](https://developer.android.com/privacy-and-security/keystore)

Android devices use the peer-to-peer protocol `uclip-recent-1`. Desktop UClip's LAN v4 manifest omits the capture time and content digest, so the two protocols cannot pair directly. Desktop integration would need an ordered list of candidate clips and would need to preserve desktop version handling for edits, trash, restores, and permanent deletions. The phone's 100-clip limit must leave desktop history intact. [Desktop replica model](https://github.com/UClipbot/UClip/blob/51306a5d504d26780bd8a7859263648d005a709e/crates/uclip-core/src/replica.rs)

## Build and verify

On Linux, run `bash scripts/setup-android.sh --check` to check the toolchain. Android Studio configures the Gradle JDK. For command-line builds, set `JAVA_HOME` to your JDK and `ANDROID_HOME` to your Android SDK.

```bash
./gradlew :app:assembleDebug :app:lintDebug :app:testDebugUnitTest
./gradlew :app:installDebug
./gradlew :app:connectedDebugAndroidTest
python3 scripts/test-two-emulators.py emulator-5554 emulator-5556
```

The last command requires two running emulators. Pass the receiving emulator's serial first and the connecting emulator's serial second.

| Test | What it checks |
| --- | --- |
| JVM unit tests | Two sets of 70 clips with 20 in common converge on the same newest 100. Tests cover ties, repeated merges, trailing spaces, and newlines. |
| Android 10 and 11 device tests | Cancel and confirm a share, rotate the screen, search, copy through the floating panel, paste into a real text field in a separate test app, save again, and revoke overlay permission. |
| TLS and database tests | An invalid invitation leaves history intact. A valid invitation merges history in both directions. Repeating the sync sends and receives zero clip bodies. |
| Two-emulator test | Each emulator starts with 70 entries in a separate in-memory database. The test verifies that both end with the same 100 entries in the same order. ADB port forwarding connects the isolated AVD networks. The app handles invitation checks, TLS, text transfer, and Room transactions. |

The three device tests passed on both a Nexus 6 (API 29) and a Pixel 2 (API 30). Both JVM unit tests passed. The two-emulator test synced through the settings screen and transferred zero clip bodies on the second sync. Local checks also verified the debug APK signature and built the release APK and Android App Bundle.

### Manually sync two emulators

Older AVDs run on separate virtual networks. On the receiving emulator, start a session and find the port immediately before `#` in the invitation. On the development machine, replace `RECEIVER_PORT` with that number and use the receiver's ADB serial.

```bash
adb -s emulator-5554 forward tcp:43123 tcp:RECEIVER_PORT
```

On the connecting emulator, change only the invitation's address and port to `10.0.2.2:43123`, then tap **Sync now**. When finished, run `adb -s emulator-5554 forward --remove tcp:43123`. Two phones on the same Wi-Fi network can use the original invitation directly.
