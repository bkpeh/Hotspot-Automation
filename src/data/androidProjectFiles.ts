import readmeRaw from '../../android-app/README.md?raw';
import settingsGradleRaw from '../../android-app/settings.gradle.kts?raw';
import rootGradleRaw from '../../android-app/build.gradle.kts?raw';
import gradlePropsRaw from '../../android-app/gradle.properties?raw';
import manifestRaw from '../../android-app/app/src/main/AndroidManifest.xml?raw';
import appGradleRaw from '../../android-app/app/build.gradle.kts?raw';
import proguardRaw from '../../android-app/app/proguard-rules.pro?raw';
import stringsXmlRaw from '../../android-app/app/src/main/res/values/strings.xml?raw';
import themesXmlRaw from '../../android-app/app/src/main/res/values/themes.xml?raw';
import dataExtractionXmlRaw from '../../android-app/app/src/main/res/xml/data_extraction_rules.xml?raw';
import networkSecurityXmlRaw from '../../android-app/app/src/main/res/xml/network_security_config.xml?raw';
import icBgRaw from '../../android-app/app/src/main/res/drawable/ic_launcher_background.xml?raw';
import icFgRaw from '../../android-app/app/src/main/res/drawable/ic_launcher_foreground.xml?raw';
import icLauncherRaw from '../../android-app/app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml?raw';
import icLauncherRoundRaw from '../../android-app/app/src/main/res/mipmap-anydpi-v26/ic_launcher_round.xml?raw';
import securityValidatorRaw from '../../android-app/app/src/main/java/com/autohotspot/app/SecurityValidator.kt?raw';
import prefsRepoRaw from '../../android-app/app/src/main/java/com/autohotspot/app/PreferencesRepository.kt?raw';
import hotspotControllerRaw from '../../android-app/app/src/main/java/com/autohotspot/app/HotspotController.kt?raw';
import bluetoothTriggerServiceRaw from '../../android-app/app/src/main/java/com/autohotspot/app/BluetoothTriggerService.kt?raw';
import hotspotAccessibilityServiceRaw from '../../android-app/app/src/main/java/com/autohotspot/app/HotspotAccessibilityService.kt?raw';
import bankAppGuardRaw from '../../android-app/app/src/main/java/com/autohotspot/app/BankAppGuard.kt?raw';
import bankPauseTileServiceRaw from '../../android-app/app/src/main/java/com/autohotspot/app/BankPauseTileService.kt?raw';
import accessibilityXmlRaw from '../../android-app/app/src/main/res/xml/hotspot_accessibility_service.xml?raw';
import monitorServiceRaw from '../../android-app/app/src/main/java/com/autohotspot/app/BluetoothMonitorService.kt?raw';
import bootReceiverRaw from '../../android-app/app/src/main/java/com/autohotspot/app/BootCompletedReceiver.kt?raw';
import mainViewModelRaw from '../../android-app/app/src/main/java/com/autohotspot/app/MainViewModel.kt?raw';
import mainActivityRaw from '../../android-app/app/src/main/java/com/autohotspot/app/MainActivity.kt?raw';
import internalTestRaw from '../../android-app/app/src/test/java/com/autohotspot/app/AutoHotspotInternalTest.kt?raw';
import securityTestRaw from '../../android-app/app/src/test/java/com/autohotspot/app/AutoHotspotSecurityTest.kt?raw';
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

      - name: Run Unit & Security Tests, JaCoCo Coverage, and Compile APK
        run: gradle testDebugUnitTest jacocoTestReport assembleDebug --no-daemon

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
    id: 'hotspot-accessibility-service',
    filename: 'HotspotAccessibilityService.kt',
    relativePath: 'app/src/main/java/com/autohotspot/app/HotspotAccessibilityService.kt',
    language: 'kotlin',
    layer: '2. Accessibility Automation Engine (Lock-Screen 5-State FSM)',
    summary: 'Strict 5-state FSM supporting black/locked-screen wake, top-right HyperOS Control Center swipe fallback, SystemUI-only UI tree isolation, and automatic GLOBAL_ACTION_LOCK_SCREEN re-lock.',
    content: hotspotAccessibilityServiceRaw,
    featuredInTabs: true,
  },
  {
    id: 'bluetooth-trigger-service',
    filename: 'BluetoothTriggerService.kt',
    relativePath: 'app/src/main/java/com/autohotspot/app/BluetoothTriggerService.kt',
    language: 'kotlin',
    layer: '1. Trigger Engine (Android 14+ connectedDevice FGS)',
    summary: 'ForegroundService (foregroundServiceType="connectedDevice") registering a dynamic BroadcastReceiver for ACTION_ACL_CONNECTED and ACTION_ACL_DISCONNECTED with SharedPreferences + DataStore persistence.',
    content: bluetoothTriggerServiceRaw,
    featuredInTabs: true,
  },
  {
    id: 'internal-test',
    filename: 'AutoHotspotInternalTest.kt',
    relativePath: 'app/src/test/java/com/autohotspot/app/AutoHotspotInternalTest.kt',
    language: 'kotlin',
    layer: 'Automated Internal Verification Suite (JUnit 4)',
    summary: 'Verifies Play Protect compliance, BluetoothTriggerService MAC validation, all 5 OEM Quick Settings tile labels, state inspection idempotency, 5-state FSM transitions, 3s circuit breaker, HyperOS bounds/gesture fallback, and Banking App Guard transitions.',
    content: internalTestRaw,
    featuredInTabs: true,
  },
  {
    id: 'security-test',
    filename: 'AutoHotspotSecurityTest.kt',
    relativePath: 'app/src/test/java/com/autohotspot/app/AutoHotspotSecurityTest.kt',
    language: 'kotlin',
    layer: 'Automated Security Verification Suite (JUnit 4)',
    summary: 'Verifies SystemUI-only Accessibility UI-tree privacy boundary, Android package-name injection resistance, MAC redaction, control-character sanitization, Bluetooth broadcast allowlist, anti-flap cooldown, and zero ADB/hidden-API classes.',
    content: securityTestRaw,
    featuredInTabs: true,
  },
  {
    id: 'accessibility-xml',
    filename: 'hotspot_accessibility_service.xml',
    relativePath: 'app/src/main/res/xml/hotspot_accessibility_service.xml',
    language: 'xml',
    layer: 'Accessibility Metadata (HyperOS + Banking Guard)',
    summary: 'Supports Xiaomi HyperOS Control Center touch fallback and instant package-name-only Banking App Guard auto-pause without reading non-SystemUI UI trees.',
    content: accessibilityXmlRaw,
    featuredInTabs: true,
  },
  {
    id: 'bank-app-guard',
    filename: 'BankAppGuard.kt',
    relativePath: 'app/src/main/java/com/autohotspot/app/BankAppGuard.kt',
    language: 'kotlin',
    layer: 'Banking App Guard (Zero Debugging · v3.4.0)',
    summary: 'Auto-pauses Accessibility via disableSelf() the instant a chosen banking app opens, then watches UsageStatsManager only while paused to prompt a 1-tap Turn ON when you exit the banking app.',
    content: bankAppGuardRaw,
    featuredInTabs: true,
  },
  {
    id: 'bank-pause-tile',
    filename: 'BankPauseTileService.kt',
    relativePath: 'app/src/main/java/com/autohotspot/app/BankPauseTileService.kt',
    language: 'kotlin',
    layer: '1-Tap Quick Settings Bank Pause Tile',
    summary: 'Android TileService letting you pause Accessibility in 1 swipe before opening strict banking apps and jump straight back to Accessibility Settings when done.',
    content: bankPauseTileServiceRaw,
    featuredInTabs: true,
  },
  {
    id: 'manifest',
    filename: 'AndroidManifest.xml',
    relativePath: 'app/src/main/AndroidManifest.xml',
    language: 'xml',
    layer: '100% Offline Manifest (Zero Debugging / Zero INTERNET)',
    summary: 'Declares zero INTERNET and zero WRITE_SECURE_SETTINGS; adds standard launcher <queries>, optional Usage Access, and BankPauseTileService.',
    content: manifestRaw,
    featuredInTabs: true,
  },
  {
    id: 'hotspot-controller',
    filename: 'HotspotController.kt',
    relativePath: 'app/src/main/java/com/autohotspot/app/HotspotController.kt',
    language: 'kotlin',
    layer: 'Crash-Safe Hotspot Controller (Zero ADB / HiddenApiBypass)',
    summary: 'Crash-hardened controller delegating Quick Settings tile toggling to HotspotAccessibilityService across Xiaomi HyperOS and AOSP.',
    content: hotspotControllerRaw,
    featuredInTabs: true,
  },
  {
    id: 'bluetooth-service',
    filename: 'BluetoothMonitorService.kt',
    relativePath: 'app/src/main/java/com/autohotspot/app/BluetoothMonitorService.kt',
    language: 'kotlin',
    layer: 'Bluetooth Monitor & Auto-Disable Service',
    summary: 'Coordinates ACL + A2DP + HFP Bluetooth state, 5s disconnect debounce, and 3s background sync to ensure Hotspot always disables when Bluetooth is disconnected.',
    content: monitorServiceRaw,
    featuredInTabs: true,
  },
  {
    id: 'main-activity',
    filename: 'MainActivity.kt',
    relativePath: 'app/src/main/java/com/autohotspot/app/MainActivity.kt',
    language: 'kotlin',
    layer: 'Minimalist UI Layer (Jetpack Compose M3)',
    summary: 'Streamlined Ocean Blue 3-page UI (Setup, Bluetooth, Status) with compact shared 1-tap Hotspot bar, always-on automation, and clean status strip & error logs.',
    content: mainActivityRaw,
    featuredInTabs: true,
  },
  {
    id: 'main-viewmodel',
    filename: 'MainViewModel.kt',
    relativePath: 'app/src/main/java/com/autohotspot/app/MainViewModel.kt',
    language: 'kotlin',
    layer: 'Presentation Layer (MVVM)',
    summary: 'Coordinates BluetoothTriggerService, HotspotAccessibilityService FSM state, paired Bluetooth devices, and internal self-tests.',
    content: mainViewModelRaw,
    featuredInTabs: true,
  },
  {
    id: 'preferences-repo',
    filename: 'PreferencesRepository.kt',
    relativePath: 'app/src/main/java/com/autohotspot/app/PreferencesRepository.kt',
    language: 'kotlin',
    layer: 'Data Layer (SharedPreferences + DataStore)',
    summary: 'Persists selected Bluetooth MAC addresses and connect/disconnect toggle preferences across both SharedPreferences and Jetpack DataStore.',
    content: prefsRepoRaw,
    featuredInTabs: true,
  },
  {
    id: 'security-validator',
    filename: 'SecurityValidator.kt',
    relativePath: 'app/src/main/java/com/autohotspot/app/SecurityValidator.kt',
    language: 'kotlin',
    layer: 'Security Validation Layer',
    summary: 'Enforces IEEE 802.3 EUI-48 MAC validation, control-character sanitization, MAC redaction, and broadcast action allowlists.',
    content: securityValidatorRaw,
    featuredInTabs: true,
  },
  {
    id: 'app-gradle',
    filename: 'app/build.gradle.kts',
    relativePath: 'app/build.gradle.kts',
    language: 'kotlin',
    layer: 'App Gradle Configuration (v3.5.0)',
    summary: '100% pure AndroidX + Jetpack Compose build with JaCoCo coverage, zero ADB, zero Conscrypt, zero HiddenApiBypass, and dedicated V1+V2 publisher signing.',
    content: appGradleRaw,
    featuredInTabs: true,
  },
  {
    id: 'github-apk-workflow',
    filename: 'build-apk.yml',
    relativePath: '.github/workflows/build-apk.yml',
    language: 'yaml',
    layer: 'Cloud APK Builder (GitHub Actions)',
    summary: 'Runs JUnit internal verification tests (testDebugUnitTest) and compiles AutoHotspot-debug.apk on GitHub Actions.',
    content: githubWorkflowRaw,
    featuredInTabs: true,
  },
  {
    id: 'readme',
    filename: 'README.md',
    relativePath: 'README.md',
    language: 'markdown',
    layer: 'GitHub Repository README',
    summary: 'Complete GitHub documentation covering BluetoothTriggerService, HotspotAccessibilityService 5-state FSM, Play Protect compliance, and cloud APK instructions.',
    content: readmeRaw,
    featuredInTabs: false,
  },
  {
    id: 'setup-guide',
    filename: 'SETUP_GUIDE.md',
    relativePath: 'SETUP_GUIDE.md',
    language: 'markdown',
    layer: 'Setup & Play Protect Guide',
    summary: 'Step-by-step instructions for 3-click setup and Android 13–15 Accessibility permission.',
    content: setupGuideRaw,
    featuredInTabs: false,
  },
  {
    id: 'boot-receiver',
    filename: 'BootCompletedReceiver.kt',
    relativePath: 'app/src/main/java/com/autohotspot/app/BootCompletedReceiver.kt',
    language: 'kotlin',
    layer: 'System Broadcast Receiver',
    summary: 'Protected by android.permission.RECEIVE_BOOT_COMPLETED; restarts BluetoothTriggerService and BluetoothMonitorService after device reboot.',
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
    summary: 'Clean ProGuard rules with zero hidden API bypasses.',
    content: proguardRaw,
    featuredInTabs: false,
  },
  {
    id: 'strings-xml',
    filename: 'strings.xml',
    relativePath: 'app/src/main/res/values/strings.xml',
    language: 'xml',
    layer: 'Android Resources',
    summary: 'Defines the AutoHotspot app name and Accessibility Service description.',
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
    layer: 'Dedicated Publisher APK Signing Keystore',
    summary: 'Base64-encoded dedicated PKCS#12 publisher keystore (CN=AutoHotspot Utility, O=AutoHotspot Open Source, C=SG) with V1+V2 signing.',
    content: signingKeystoreB64Raw,
    featuredInTabs: false,
  },
];
