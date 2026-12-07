import readmeRaw from '../../android-app/README.md?raw';
import settingsGradleRaw from '../../android-app/settings.gradle.kts?raw';
import rootGradleRaw from '../../android-app/build.gradle.kts?raw';
import gradlePropsRaw from '../../android-app/gradle.properties?raw';
import manifestRaw from '../../android-app/app/src/main/AndroidManifest.xml?raw';
import appGradleRaw from '../../android-app/app/build.gradle.kts?raw';
import proguardRaw from '../../android-app/app/proguard-rules.pro?raw';
import stringsXmlRaw from '../../android-app/app/src/main/res/values/strings.xml?raw';
import themesXmlRaw from '../../android-app/app/src/main/res/values/themes.xml?raw';
import icBgRaw from '../../android-app/app/src/main/res/drawable/ic_launcher_background.xml?raw';
import icFgRaw from '../../android-app/app/src/main/res/drawable/ic_launcher_foreground.xml?raw';
import icLauncherRaw from '../../android-app/app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml?raw';
import icLauncherRoundRaw from '../../android-app/app/src/main/res/mipmap-anydpi-v26/ic_launcher_round.xml?raw';
import prefsRepoRaw from '../../android-app/app/src/main/java/com/autohotspot/app/PreferencesRepository.kt?raw';
import hotspotControllerRaw from '../../android-app/app/src/main/java/com/autohotspot/app/HotspotController.kt?raw';
import monitorServiceRaw from '../../android-app/app/src/main/java/com/autohotspot/app/BluetoothMonitorService.kt?raw';
import bootReceiverRaw from '../../android-app/app/src/main/java/com/autohotspot/app/BootCompletedReceiver.kt?raw';
import mainViewModelRaw from '../../android-app/app/src/main/java/com/autohotspot/app/MainViewModel.kt?raw';
import mainActivityRaw from '../../android-app/app/src/main/java/com/autohotspot/app/MainActivity.kt?raw';
import setupGuideRaw from '../../android-app/SETUP_GUIDE.md?raw';

const gitignoreRaw = `*.iml
.gradle/
/local.properties
/.idea/
.DS_Store
/build/
/captures/
.externalNativeBuild/
.cxx/
local.properties
app/build/
`;

const githubWorkflowRaw = `name: Build Installable Android APK

on:
  push:
    branches: [ main, master ]
  workflow_dispatch:

jobs:
  build-apk:
    runs-on: ubuntu-latest

    steps:
      - name: Checkout repository
        uses: actions/checkout@v4

      - name: Set up JDK 17
        uses: actions/setup-java@v4
        with:
          java-version: '17'
          distribution: 'temurin'

      - name: Setup Gradle
        uses: gradle/actions/setup-gradle@v4
        with:
          gradle-version: '8.9'

      - name: Compile Debug APK (Directly Installable on Android)
        run: gradle assembleDebug --no-daemon

      - name: Upload AutoHotspot-debug.apk Artifact
        uses: actions/upload-artifact@v4
        with:
          name: AutoHotspot-APK
          path: app/build/outputs/apk/debug/app-debug.apk
          retention-days: 30
`;

export interface ProjectSourceFile {
  id: string;
  filename: string;
  relativePath: string;
  language: 'xml' | 'kotlin' | 'markdown' | 'yaml' | 'properties';
  layer: string;
  summary: string;
  content: string;
  featuredInTabs?: boolean;
}

export const ANDROID_PROJECT_FILES: ProjectSourceFile[] = [
  {
    id: 'readme',
    filename: 'README.md',
    relativePath: 'README.md',
    language: 'markdown',
    layer: 'GitHub Repository README',
    summary: 'Complete GitHub documentation with git push commands, GitHub Actions cloud APK instructions, architecture overview, and permission guide.',
    content: readmeRaw,
    featuredInTabs: true,
  },
  {
    id: 'manifest',
    filename: 'AndroidManifest.xml',
    relativePath: 'app/src/main/AndroidManifest.xml',
    language: 'xml',
    layer: 'Manifest & Permissions',
    summary: 'Declares BLUETOOTH_CONNECT, FOREGROUND_SERVICE_CONNECTED_DEVICE, WRITE_SETTINGS, TETHER_PRIVILEGED, and BluetoothMonitorService.',
    content: manifestRaw,
    featuredInTabs: true,
  },
  {
    id: 'gitignore',
    filename: '.gitignore',
    relativePath: '.gitignore',
    language: 'properties',
    layer: 'Git Configuration',
    summary: 'Standard Android Studio and Gradle .gitignore for clean GitHub repository commits.',
    content: gitignoreRaw,
    featuredInTabs: false,
  },
  {
    id: 'app-gradle',
    filename: 'app/build.gradle.kts',
    relativePath: 'app/build.gradle.kts',
    language: 'kotlin',
    layer: 'App Gradle Configuration',
    summary: 'Targets SDK 35 (Android 15) with Min SDK 29 (Android 10), Jetpack Compose BOM (Material 3), DataStore Preferences, and HiddenApiBypass.',
    content: appGradleRaw,
    featuredInTabs: true,
  },
  {
    id: 'main-activity',
    filename: 'MainActivity.kt',
    relativePath: 'app/src/main/java/com/autohotspot/app/MainActivity.kt',
    language: 'kotlin',
    layer: 'UI Layer (Jetpack Compose M3)',
    summary: 'Single-screen Material 3 UI with green/red status colors, Primary Control Card, Target Device BottomSheet, 2-row Live Status Card, and Conditional Setup Banner.',
    content: mainActivityRaw,
    featuredInTabs: true,
  },
  {
    id: 'main-viewmodel',
    filename: 'MainViewModel.kt',
    relativePath: 'app/src/main/java/com/autohotspot/app/MainViewModel.kt',
    language: 'kotlin',
    layer: 'Presentation Layer (MVVM)',
    summary: 'Auto-detects newly paired Bluetooth devices via ACTION_BOND_STATE_CHANGED, combines DataStore preferences, service telemetry, and runtime permission diagnostics.',
    content: mainViewModelRaw,
    featuredInTabs: true,
  },
  {
    id: 'bluetooth-service',
    filename: 'BluetoothMonitorService.kt',
    relativePath: 'app/src/main/java/com/autohotspot/app/BluetoothMonitorService.kt',
    language: 'kotlin',
    layer: 'Service & BroadcastReceiver',
    summary: 'connectedDevice Foreground Service listening to ACTION_ACL_CONNECTED / DISCONNECTED with initial connection check, 5s debounce timer, and manual override guard.',
    content: monitorServiceRaw,
    featuredInTabs: true,
  },
  {
    id: 'hotspot-controller',
    filename: 'HotspotController.kt',
    relativePath: 'app/src/main/java/com/autohotspot/app/HotspotController.kt',
    language: 'kotlin',
    layer: 'Platform Reflection Controller',
    summary: 'Wraps ConnectivityManager & TetheringManager startTethering/stopTethering reflection with HiddenApiBypass and structured error handling.',
    content: hotspotControllerRaw,
    featuredInTabs: true,
  },
  {
    id: 'preferences-repo',
    filename: 'PreferencesRepository.kt',
    relativePath: 'app/src/main/java/com/autohotspot/app/PreferencesRepository.kt',
    language: 'kotlin',
    layer: 'Data Layer (Jetpack DataStore)',
    summary: 'Persists target Bluetooth MAC address, device name, automation master toggle, 5s disconnect debounce delay, and manual override guard flag.',
    content: prefsRepoRaw,
    featuredInTabs: true,
  },
  {
    id: 'boot-receiver',
    filename: 'BootCompletedReceiver.kt',
    relativePath: 'app/src/main/java/com/autohotspot/app/BootCompletedReceiver.kt',
    language: 'kotlin',
    layer: 'System Broadcast Receiver',
    summary: 'Automatically restarts BluetoothMonitorService after device reboot if automation was enabled.',
    content: bootReceiverRaw,
    featuredInTabs: true,
  },
  {
    id: 'github-apk-workflow',
    filename: 'build-apk.yml',
    relativePath: '.github/workflows/build-apk.yml',
    language: 'yaml',
    layer: 'Cloud APK Builder (GitHub Actions)',
    summary: 'Compiles a directly installable AutoHotspot app-debug.apk on GitHub Actions in ~2 minutes with zero local Android Studio setup required.',
    content: githubWorkflowRaw,
    featuredInTabs: true,
  },
  {
    id: 'setup-guide',
    filename: 'SETUP_GUIDE.md',
    relativePath: 'SETUP_GUIDE.md',
    language: 'markdown',
    layer: 'Android 14/15 Setup & ADB Guide',
    summary: 'Step-by-step instructions for WRITE_SETTINGS, Battery Optimization exemption, ADB AppOps commands, and Shizuku fallback on Android 13–15.',
    content: setupGuideRaw,
    featuredInTabs: true,
  },
  // Complete Android Gradle & Resource Files bundled into the downloadable .zip archive
  {
    id: 'settings-gradle',
    filename: 'settings.gradle.kts',
    relativePath: 'settings.gradle.kts',
    language: 'kotlin',
    layer: 'Root Gradle Settings',
    summary: 'Configures Google/MavenCentral repositories and registers the :app module.',
    content: settingsGradleRaw,
    featuredInTabs: false,
  },
  {
    id: 'root-gradle',
    filename: 'build.gradle.kts',
    relativePath: 'build.gradle.kts',
    language: 'kotlin',
    layer: 'Root Gradle Build',
    summary: 'Declares Android Gradle Plugin 8.7.3 and Kotlin 2.0.21 Compose compiler plugins.',
    content: rootGradleRaw,
    featuredInTabs: false,
  },
  {
    id: 'gradle-properties',
    filename: 'gradle.properties',
    relativePath: 'gradle.properties',
    language: 'properties',
    layer: 'Gradle Properties',
    summary: 'Enables AndroidX, non-transitive R classes, and 2 GB JVM heap for Gradle builds.',
    content: gradlePropsRaw,
    featuredInTabs: false,
  },
  {
    id: 'proguard-rules',
    filename: 'proguard-rules.pro',
    relativePath: 'app/proguard-rules.pro',
    language: 'properties',
    layer: 'ProGuard / R8 Rules',
    summary: 'Preserves HiddenApiBypass and HotspotController reflection signatures in release APKs.',
    content: proguardRaw,
    featuredInTabs: false,
  },
  {
    id: 'strings-xml',
    filename: 'strings.xml',
    relativePath: 'app/src/main/res/values/strings.xml',
    language: 'xml',
    layer: 'Android Resources',
    summary: 'Defines the AutoHotspot app name string resource.',
    content: stringsXmlRaw,
    featuredInTabs: false,
  },
  {
    id: 'themes-xml',
    filename: 'themes.xml',
    relativePath: 'app/src/main/res/values/themes.xml',
    language: 'xml',
    layer: 'Android Resources',
    summary: 'Defines Theme.AutoHotspot inheriting from built-in Material Light NoActionBar.',
    content: themesXmlRaw,
    featuredInTabs: false,
  },
  {
    id: 'ic-bg',
    filename: 'ic_launcher_background.xml',
    relativePath: 'app/src/main/res/drawable/ic_launcher_background.xml',
    language: 'xml',
    layer: 'Launcher Icon',
    summary: 'Adaptive app icon background vector drawable.',
    content: icBgRaw,
    featuredInTabs: false,
  },
  {
    id: 'ic-fg',
    filename: 'ic_launcher_foreground.xml',
    relativePath: 'app/src/main/res/drawable/ic_launcher_foreground.xml',
    language: 'xml',
    layer: 'Launcher Icon',
    summary: 'Adaptive app icon foreground vector drawable.',
    content: icFgRaw,
    featuredInTabs: false,
  },
  {
    id: 'ic-launcher',
    filename: 'ic_launcher.xml',
    relativePath: 'app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml',
    language: 'xml',
    layer: 'Launcher Icon',
    summary: 'Android adaptive launcher icon XML.',
    content: icLauncherRaw,
    featuredInTabs: false,
  },
  {
    id: 'ic-launcher-round',
    filename: 'ic_launcher_round.xml',
    relativePath: 'app/src/main/res/mipmap-anydpi-v26/ic_launcher_round.xml',
    language: 'xml',
    layer: 'Launcher Icon',
    summary: 'Android round adaptive launcher icon XML.',
    content: icLauncherRoundRaw,
    featuredInTabs: false,
  },
];
