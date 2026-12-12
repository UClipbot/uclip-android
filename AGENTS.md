# Repository Guidelines

UClip Android is a native Kotlin application. Its product design and emulator instructions are in [README.md](README.md).

## Project Structure

In the `app` module, place production Kotlin code in `app/src/main/kotlin/` and the manifest at `app/src/main/AndroidManifest.xml`. Put compiled resources such as strings and drawables in `app/src/main/res/`. Use `app/src/main/assets/` for files the app reads by their original names.

## Build and Run

Use JDK 17 and Android SDK 36. Run these commands from the repository root.

- `./gradlew :app:assembleDebug` builds a debug APK.
- `./gradlew :app:installDebug` installs it on a connected device or running emulator. Open the app from the device launcher.
- `./gradlew :app:lintDebug` runs Android Lint for the debug variant.

## Coding Style

For Kotlin, use four-space indentation, `PascalCase` for classes, and `lowerCamelCase` for functions and properties. Use lowercase resource names with underscores, such as `action_save.xml`.

## Testing

Use JUnit in `app/src/test/` for logic that can run on the JVM. Name test classes after the subject, such as `SettingsParserTest`, and run them with `./gradlew :app:testDebugUnitTest`. For behavior that needs the Android runtime, use AndroidX Test in `app/src/androidTest/` and run `./gradlew :app:connectedDebugAndroidTest` with a device or emulator connected.

## Commits and Pull Requests

Prefer English for Markdown documents and commit messages. Use short imperative commit subjects such as `Add debug build configuration`. In each pull request, describe the change, list the checks you ran, and link any related issue. Include a screenshot when reviewers need to verify a visible change.
