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
import privilegedDaemonRaw from '../../android-app/app/src/main/java/com/autohotspot/app/PrivilegedHotspotDaemon.kt?raw';
import builtInAdbManagerRaw from '../../android-app/app/src/main/java/com/autohotspot/app/BuiltInAdbManager.kt?raw';
import wirelessPairingServiceRaw from '../../android-app/app/src/main/java/com/autohotspot/app/WirelessPairingService.kt?raw';
import wirelessPairingReplyReceiverRaw from '../../android-app/app/src/main/java/com/autohotspot/app/WirelessPairingReplyReceiver.kt?raw';
import hotspotControllerRaw from '../../android-app/app/src/main/java/com/autohotspot/app/HotspotController.kt?raw';
import bluetoothTriggerServiceRaw from '../../android-app/app/src/main/java/com/autohotspot/app/BluetoothTriggerService.kt?raw';
import hotspotAccessibilityServiceRaw from '../../android-app/app/src/main/java/com/autohotspot/app/HotspotAccessibilityService.kt?raw';
import accessibilityXmlRaw from '../../android-app/app/src/main/res/xml/hotspot_accessibility_service.xml?raw';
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
    id: 'hotspot-accessibility-service',
    filename: 'HotspotAccessibilityService.kt',
    relativePath: 'app/src/main/java/com/autohotspot/app/HotspotAccessibilityService.kt',
    language: 'kotlin',
    layer: '2. Accessibility Automation Engine (5-State FSM)',
    summary: 'Strict 5-state FSM (IDLE -> EXPANDING_QS -> FINDING_TILE -> TOGGLING -> DISMISSING_QS -> IDLE) with 5s global timeout, 3s tile search circuit breaker, screen wake lock / lock-screen guard, OEM label substring matching, and node recycling.',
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
    id: 'readme',
    filename: 'README.md',
    relativePath: 'README.md',
    language: 'markdown',
    layer: 'GitHub Repository README',
    summary: 'Complete GitHub documentation covering BluetoothTriggerService, HotspotAccessibilityService 5-state FSM, and cloud APK instructions.',
    content: readmeRaw,
    featuredInTabs: true,
  },
  {
    id: 'builtin-adb-manager',
    filename: 'BuiltInAdbManager.kt',
    relativePath: 'app/src/main/java/com/autohotspot/app/BuiltInAdbManager.kt',
    language: 'kotlin',
    layer: 'Built-In Wireless Debugging Engine (v2.0)',
    summary: 'Loopback-only ADB-over-TLS + SPAKE2+ client with AndroidKeyStore AES-256-GCM encrypted RSA identity that launches PrivilegedHotspotDaemon as UID 2000 with zero external apps.',
    content: builtInAdbManagerRaw,
    featuredInTabs: true,
  },
  {
    id: 'privileged-daemon',
    filename: 'PrivilegedHotspotDaemon.kt',
    relativePath: 'app/src/main/java/com/autohotspot/app/PrivilegedHotspotDaemon.kt',
    language: 'kotlin',
    layer: 'Resident UID 2000 app_process Daemon',
    summary: 'Runs natively as UID 2000 (com.android.shell) over an abstract Unix domain socket with kernel SO_PEERCRED UID verification, 256-bit constant-time session token check, and fixed 4-command allowlist.',
    content: privilegedDaemonRaw,
    featuredInTabs: true,
  },
  {
    id: 'wireless-pairing-service',
    filename: 'WirelessPairingService.kt',
    relativePath: 'app/src/main/java/com/autohotspot/app/WirelessPairingService.kt',
    language: 'kotlin',
    layer: 'mDNS Discovery & Quick-Reply Pairing',
    summary: 'Discovers _adb-tls-pairing._tcp and _adb-tls-connect._tcp via NsdManager and posts a high-priority RemoteInput quick-reply notification for the 6-digit Wireless Debugging pairing code.',
    content: wirelessPairingServiceRaw,
    featuredInTabs: true,
  },
  {
    id: 'wireless-pairing-reply-receiver',
    filename: 'WirelessPairingReplyReceiver.kt',
    relativePath: 'app/src/main/java/com/autohotspot/app/WirelessPairingReplyReceiver.kt',
    language: 'kotlin',
    layer: 'Quick-Reply Broadcast Receiver',
    summary: 'Non-exported receiver capturing the 6-digit Wireless Debugging pairing code from the notification quick-reply input.',
    content: wirelessPairingReplyReceiverRaw,
    featuredInTabs: false,
  },
  {
    id: 'hotspot-controller',
    filename: 'HotspotController.kt',
    relativePath: 'app/src/main/java/com/autohotspot/app/HotspotController.kt',
    language: 'kotlin',
    layer: 'Xiaomi HyperOS Hardware-Verified Engine',
    summary: 'Play-Protect-clean hardware-verified engine: Stage 1 Built-In UID 2000 Engine (primary), Stage 2 optional external Shizuku Binder IPC, Stage 3 direct TetheringManager / WifiManager reflection.',
    content: hotspotControllerRaw,
    featuredInTabs: true,
  },
  {
    id: 'security-validator',
    filename: 'SecurityValidator.kt',
    relativePath: 'app/src/main/java/com/autohotspot/app/SecurityValidator.kt',
    language: 'kotlin',
    layer: 'Security Validation Layer',
    summary: 'Enforces loopback-only ADB host checks, 6-digit pairing code & port validation, APK classpath allowlists, EUI-48 MAC validation & redaction, and UID 2000 verification.',
    content: securityValidatorRaw,
    featuredInTabs: true,
  },
  {
    id: 'bluetooth-service',
    filename: 'BluetoothMonitorService.kt',
    relativePath: 'app/src/main/java/com/autohotspot/app/BluetoothMonitorService.kt',
    language: 'kotlin',
    layer: 'Tesla Multi-Profile Service & Reboot Recovery',
    summary: 'Monitors ACL + Tesla A2DP + Hands-Free HFP broadcasts with hybrid post-reboot recovery (one-tap reminder notification + passive _adb-tls-connect._tcp mDNS auto-reconnect watcher).',
    content: monitorServiceRaw,
    featuredInTabs: true,
  },
  {
    id: 'main-activity',
    filename: 'MainActivity.kt',
    relativePath: 'app/src/main/java/com/autohotspot/app/MainActivity.kt',
    language: 'kotlin',
    layer: 'UI Layer (Jetpack Compose M3)',
    summary: 'Single-screen Material 3 UI featuring the 4-state Built-In Hotspot Engine card, one-tap Wireless Debugging pairing, Test Hotspot button, and Hardware Verification Trace.',
    content: mainActivityRaw,
    featuredInTabs: true,
  },
  {
    id: 'main-viewmodel',
    filename: 'MainViewModel.kt',
    relativePath: 'app/src/main/java/com/autohotspot/app/MainViewModel.kt',
    language: 'kotlin',
    layer: 'Presentation Layer (MVVM)',
    summary: 'Coordinates Built-In UID 2000 daemon health checks, WirelessPairingService state, Bluetooth device discovery, and direct hotspot diagnostic tests.',
    content: mainViewModelRaw,
    featuredInTabs: true,
  },
  {
    id: 'preferences-repo',
    filename: 'PreferencesRepository.kt',
    relativePath: 'app/src/main/java/com/autohotspot/app/PreferencesRepository.kt',
    language: 'kotlin',
    layer: 'Data Layer (Jetpack DataStore)',
    summary: 'Persists target Bluetooth MAC, pairing state, and per-boot daemon IPC socket session metadata to Jetpack DataStore.',
    content: prefsRepoRaw,
    featuredInTabs: true,
  },
  {
    id: 'manifest',
    filename: 'AndroidManifest.xml',
    relativePath: 'app/src/main/AndroidManifest.xml',
    language: 'xml',
    layer: 'Manifest & Play Protect Clean Hardening',
    summary: 'Declares loopback-only INTERNET & multicast state for built-in Wireless Debugging, shortService pairing service, non-exported reply receiver, and zero AccessibilityService.',
    content: manifestRaw,
    featuredInTabs: true,
  },
  {
    id: 'app-gradle',
    filename: 'app/build.gradle.kts',
    relativePath: 'app/build.gradle.kts',
    language: 'kotlin',
    layer: 'App Gradle Configuration',
    summary: 'Targets SDK 35 (Android 15) v2.0.0 with libadb-android, Conscrypt TLS 1.3, BouncyCastle, and persistent PKCS#12 keystore signing for in-place updates.',
    content: appGradleRaw,
    featuredInTabs: true,
  },
  {
    id: 'setup-guide',
    filename: 'SETUP_GUIDE.md',
    relativePath: 'SETUP_GUIDE.md',
    language: 'markdown',
    layer: 'Xiaomi 13 Ultra + Tesla & OWASP Guide',
    summary: 'Step-by-step instructions for Xiaomi 13 Ultra (HyperOS) Shizuku setup, Tesla dual-Bluetooth pairing, and OWASP Top 10 security matrix.',
    content: setupGuideRaw,
    featuredInTabs: true,
  },
  {
    id: 'github-apk-workflow',
    filename: 'build-apk.yml',
    relativePath: '.github/workflows/build-apk.yml',
    language: 'yaml',
    layer: 'Cloud APK Builder (GitHub Actions)',
    summary: 'Compiles a directly installable AutoHotspot app-debug.apk on GitHub Actions using Node 24 actions (@v5).',
    content: githubWorkflowRaw,
    featuredInTabs: true,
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
    id: 'accessibility-xml',
    filename: 'hotspot_accessibility_service.xml',
    relativePath: 'app/src/main/res/xml/hotspot_accessibility_service.xml',
    language: 'xml',
    layer: 'Accessibility Service Metadata',
    summary: 'Configures typeWindowStateChanged | typeWindowContentChanged events and canRetrieveWindowContent for HotspotAccessibilityService.',
    content: accessibilityXmlRaw,
    featuredInTabs: true,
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
  {
    id: 'signing-keystore-b64',
    filename: 'autohotspot-signing.keystore.b64',
    relativePath: 'app/autohotspot-signing.keystore.b64',
    language: 'properties',
    layer: 'Persistent APK Signing Keystore',
    summary: 'Base64-encoded persistent PKCS#12 keystore (CN=Android Debug, O=Android, C=US) so every APK build shares the same signature for direct in-place updates.',
    content: signingKeystoreB64Raw,
    featuredInTabs: false,
  },
];
