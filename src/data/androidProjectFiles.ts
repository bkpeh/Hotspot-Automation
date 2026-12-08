import readmeRaw from '../../android-app/README.md?raw';
import settingsGradleRaw from '../../android-app/settings.gradle.kts?raw';
import rootGradleRaw from '../../android-app/build.gradle.kts?raw';
import gradlePropsRaw from '../../android-app/gradle.properties?raw';
import manifestRaw from '../../android-app/app/src/main/AndroidManifest.xml?raw';
import appGradleRaw from '../../android-app/app/build.gradle.kts?raw';
import proguardRaw from '../../android-app/app/proguard-rules.pro?raw';
import stringsXmlRaw from '../../android-app/app/src/main/res/values/strings.xml?raw';
import themesXmlRaw from '../../android-app/app/src/main/res/values/themes.xml?raw';
import accessibilityConfigXmlRaw from '../../android-app/app/src/main/res/xml/accessibility_service_config.xml?raw';
import dataExtractionXmlRaw from '../../android-app/app/src/main/res/xml/data_extraction_rules.xml?raw';
import networkSecurityXmlRaw from '../../android-app/app/src/main/res/xml/network_security_config.xml?raw';
import icBgRaw from '../../android-app/app/src/main/res/drawable/ic_launcher_background.xml?raw';
import icFgRaw from '../../android-app/app/src/main/res/drawable/ic_launcher_foreground.xml?raw';
import icLauncherRaw from '../../android-app/app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml?raw';
import icLauncherRoundRaw from '../../android-app/app/src/main/res/mipmap-anydpi-v26/ic_launcher_round.xml?raw';
import securityValidatorRaw from '../../android-app/app/src/main/java/com/autohotspot/app/SecurityValidator.kt?raw';
import prefsRepoRaw from '../../android-app/app/src/main/java/com/autohotspot/app/PreferencesRepository.kt?raw';
import hotspotControllerRaw from '../../android-app/app/src/main/java/com/autohotspot/app/HotspotController.kt?raw';
import accessibilityServiceRaw from '../../android-app/app/src/main/java/com/autohotspot/app/HotspotAccessibilityService.kt?raw';
import monitorServiceRaw from '../../android-app/app/src/main/java/com/autohotspot/app/BluetoothMonitorService.kt?raw';
import bootReceiverRaw from '../../android-app/app/src/main/java/com/autohotspot/app/BootCompletedReceiver.kt?raw';
import mainViewModelRaw from '../../android-app/app/src/main/java/com/autohotspot/app/MainViewModel.kt?raw';
import mainActivityRaw from '../../android-app/app/src/main/java/com/autohotspot/app/MainActivity.kt?raw';
import setupGuideRaw from '../../android-app/SETUP_GUIDE.md?raw';
import signingKeystoreB64Raw from '../../android-app/app/autohotspot-signing.keystore.b64?raw';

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

permissions:
  contents: write

jobs:
  build-apk:
    runs-on: ubuntu-latest

    steps:
      - name: Checkout repository
        uses: actions/checkout@v5

      - name: Set up JDK 17
        uses: actions/setup-java@v5
        with:
          java-version: '17'
          distribution: 'temurin'

      - name: Setup Gradle
        uses: gradle/actions/setup-gradle@v5
        with:
          gradle-version: '8.9'

      - name: Compile Debug APK (Directly Installable on Android)
        run: gradle assembleDebug --no-daemon

      - name: Rename APK
        run: cp app/build/outputs/apk/debug/app-debug.apk AutoHotspot-debug.apk

      - name: Publish APK to Releases
        uses: softprops/action-gh-release@v3
        with:
          tag_name: latest-apk
          name: AutoHotspot APK
          files: AutoHotspot-debug.apk
          fail_on_unmatched_files: true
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
    summary: 'Complete GitHub documentation covering Xiaomi 13 Ultra (HyperOS) + Tesla setup, OWASP Top 10 security posture, and cloud APK instructions.',
    content: readmeRaw,
    featuredInTabs: true,
  },
  {
    id: 'hotspot-controller',
    filename: 'HotspotController.kt',
    relativePath: 'app/src/main/java/com/autohotspot/app/HotspotController.kt',
    language: 'kotlin',
    layer: 'Xiaomi HyperOS 5-Stage Hardware-Verified Engine',
    summary: '5-stage engine with CountDownLatch callback waiting + hardware AP state verification: (1A) Shizuku ITetheringConnector Binder IPC, (1B) Shizuku IWifiManager, (2) TetheringManager, (3) WifiManager.startTetheredHotspot/startSoftAp, (4) ConnectivityManager, (5) Rootless Xiaomi Accessibility Auto-Toggler.',
    content: hotspotControllerRaw,
    featuredInTabs: true,
  },
  {
    id: 'accessibility-service',
    filename: 'HotspotAccessibilityService.kt',
    relativePath: 'app/src/main/java/com/autohotspot/app/HotspotAccessibilityService.kt',
    language: 'kotlin',
    layer: 'Stage 5 Rootless Xiaomi HyperOS Auto-Toggler',
    summary: '100% standalone (zero Shizuku / zero PC) Xiaomi 13 Ultra HyperOS helper that launches TetherSettings, clicks the MIUIX Portable Hotspot switch, verifies hardware state 13, and closes Settings in <400ms.',
    content: accessibilityServiceRaw,
    featuredInTabs: true,
  },
  {
    id: 'security-validator',
    filename: 'SecurityValidator.kt',
    relativePath: 'app/src/main/java/com/autohotspot/app/SecurityValidator.kt',
    language: 'kotlin',
    layer: 'OWASP Top 10 Security Layer',
    summary: 'Enforces broadcast action allowlists (A01), MAC redaction (A02/A09), strict EUI-48 regex & compile-time Shizuku command enum (A03), 2.5s cooldown (A04), and UID 2000 verification (A07).',
    content: securityValidatorRaw,
    featuredInTabs: true,
  },
  {
    id: 'bluetooth-service',
    filename: 'BluetoothMonitorService.kt',
    relativePath: 'app/src/main/java/com/autohotspot/app/BluetoothMonitorService.kt',
    language: 'kotlin',
    layer: 'Tesla Multi-Profile Service & Anti-Spoofing',
    summary: 'Monitors ACL + Tesla A2DP + Hands-Free HFP broadcasts with broadcaster permission enforcement, hardware state cross-verification, 5s debounce, and MAC redaction.',
    content: monitorServiceRaw,
    featuredInTabs: true,
  },
  {
    id: 'main-activity',
    filename: 'MainActivity.kt',
    relativePath: 'app/src/main/java/com/autohotspot/app/MainActivity.kt',
    language: 'kotlin',
    layer: 'UI Layer (Jetpack Compose M3)',
    summary: 'Single-screen Material 3 UI with one-tap Test Hotspot button, 5-Stage Hardware Verification Trace readout, 1-tap Xiaomi Auto-Toggler & Shizuku setup actions, and Tesla selection guide.',
    content: mainActivityRaw,
    featuredInTabs: true,
  },
  {
    id: 'main-viewmodel',
    filename: 'MainViewModel.kt',
    relativePath: 'app/src/main/java/com/autohotspot/app/MainViewModel.kt',
    language: 'kotlin',
    layer: 'Presentation Layer (MVVM)',
    summary: 'Executes direct background hotspot diagnostic tests, auto-detects newly paired Bluetooth devices, and checks Xiaomi HyperOS Accessibility & Shizuku engines.',
    content: mainViewModelRaw,
    featuredInTabs: true,
  },
  {
    id: 'preferences-repo',
    filename: 'PreferencesRepository.kt',
    relativePath: 'app/src/main/java/com/autohotspot/app/PreferencesRepository.kt',
    language: 'kotlin',
    layer: 'Data Layer (Jetpack DataStore)',
    summary: 'Validates EUI-48 MAC addresses and sanitizes device names before persisting to Jetpack DataStore.',
    content: prefsRepoRaw,
    featuredInTabs: true,
  },
  {
    id: 'manifest',
    filename: 'AndroidManifest.xml',
    relativePath: 'app/src/main/AndroidManifest.xml',
    language: 'xml',
    layer: 'Manifest & OWASP Hardening',
    summary: 'Declares HotspotAccessibilityService, ShizukuProvider, package visibility <queries>, signature permission INTERNAL_CONTROL, allowBackup=false, and zero INTERNET permission.',
    content: manifestRaw,
    featuredInTabs: true,
  },
  {
    id: 'app-gradle',
    filename: 'app/build.gradle.kts',
    relativePath: 'app/build.gradle.kts',
    language: 'kotlin',
    layer: 'App Gradle Configuration',
    summary: 'Targets SDK 35 (Android 15) v1.3.0 with pinned dependencies: Compose BOM, DataStore, HiddenApiBypass 4.3, and Shizuku API 13.1.5.',
    content: appGradleRaw,
    featuredInTabs: true,
  },
  {
    id: 'setup-guide',
    filename: 'SETUP_GUIDE.md',
    relativePath: 'SETUP_GUIDE.md',
    language: 'markdown',
    layer: 'Xiaomi 13 Ultra + Tesla & OWASP Guide',
    summary: 'Step-by-step instructions for Xiaomi 13 Ultra (HyperOS) 1-Tap Auto-Toggler & Shizuku setup, Tesla dual-Bluetooth pairing, and OWASP Top 10 security matrix.',
    content: setupGuideRaw,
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
    id: 'accessibility-config-xml',
    filename: 'accessibility_service_config.xml',
    relativePath: 'app/src/main/res/xml/accessibility_service_config.xml',
    language: 'xml',
    layer: 'OWASP Scoped Accessibility Config',
    summary: 'Restricts HotspotAccessibilityService strictly to com.android.settings so no user apps are ever observed.',
    content: accessibilityConfigXmlRaw,
    featuredInTabs: false,
  },
  {
    id: 'boot-receiver',
    filename: 'BootCompletedReceiver.kt',
    relativePath: 'app/src/main/java/com/autohotspot/app/BootCompletedReceiver.kt',
    language: 'kotlin',
    layer: 'System Broadcast Receiver',
    summary: 'Protected by android.permission.RECEIVE_BOOT_COMPLETED; restarts BluetoothMonitorService after device reboot if automation was enabled.',
    content: bootReceiverRaw,
    featuredInTabs: false,
  },
  {
    id: 'data-extraction-xml',
    filename: 'data_extraction_rules.xml',
    relativePath: 'app/src/main/res/xml/data_extraction_rules.xml',
    language: 'xml',
    layer: 'OWASP A02 Data Protection',
    summary: 'Excludes DataStore preferences from cloud backup and unencrypted device transfer.',
    content: dataExtractionXmlRaw,
    featuredInTabs: false,
  },
  {
    id: 'network-security-xml',
    filename: 'network_security_config.xml',
    relativePath: 'app/src/main/res/xml/network_security_config.xml',
    language: 'xml',
    layer: 'OWASP A05 Network Security',
    summary: 'Disallows all cleartext traffic across the application.',
    content: networkSecurityXmlRaw,
    featuredInTabs: false,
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
    summary: 'Preserves HiddenApiBypass, Shizuku, SecurityValidator, and HotspotController reflection signatures in release APKs.',
    content: proguardRaw,
    featuredInTabs: false,
  },
  {
    id: 'strings-xml',
    filename: 'strings.xml',
    relativePath: 'app/src/main/res/values/strings.xml',
    language: 'xml',
    layer: 'Android Resources',
    summary: 'Defines the AutoHotspot app name and Xiaomi HyperOS Accessibility service labels.',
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
  {
    id: 'signing-keystore-b64',
    filename: 'autohotspot-signing.keystore.b64',
    relativePath: 'app/autohotspot-signing.keystore.b64',
    language: 'properties',
    layer: 'Persistent APK Signing Keystore',
    summary: 'Base64-encoded persistent PKCS#12 keystore decoded automatically by app/build.gradle.kts so every APK build shares the same signature for direct in-place updates.',
    content: signingKeystoreB64Raw,
    featuredInTabs: false,
  },
];
