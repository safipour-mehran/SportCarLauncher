# Sport Car Launcher (Android Head Unit 1280x720)

Native Kotlin Android Launcher designed for aftermarket Android car head units.

## Build APK without installing Android Studio (GitHub Actions)
1. Create a new repository on GitHub (public or private).
2. Extract this ZIP and upload all files (including `.github/workflows/build-apk.yml`) to the repository.
3. Open the **Actions** tab on GitHub -> click the **Build Android APK** workflow run.
4. Once finished (~2 minutes), download **SportCarLauncher-debug-apk** under **Artifacts**, unzip it, and install `app-debug.apk` on your car head unit.

## Build APK locally (Android Studio)
1. Extract this ZIP and open the folder in Android Studio.
2. Wait for Gradle sync to finish.
3. Click **Build -> Generate App Bundles or APKs -> Generate APKs**.
