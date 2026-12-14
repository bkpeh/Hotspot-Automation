import { describe, expect, test } from 'bun:test';
import fs from 'node:fs';
import path from 'node:path';
import JSZip from 'jszip';
import {
  computeLockScreenSwipePoints,
  evaluateBankCloseTransition,
  isAllowedSystemUiPackage,
  isLikelyBankingApp,
  isValidAndroidPackageName,
  isValidMacAddress,
  matchOemHotspotTile,
  parseTileOnOffState,
  redactMacAddress,
  runSelfTestAudit,
  sanitizeLogLabel,
  shouldClickHotspotTile,
  shouldRelockAfterSession,
  verifyKotlinBalancedBraces,
} from '../src/utils/autohotspotChecks';

const ROOT = path.resolve(import.meta.dir, '..');
const ANDROID_DIR = path.join(ROOT, 'android-app');

function readRel(relPath: string): string {
  return fs.readFileSync(path.join(ROOT, relPath), 'utf8');
}

describe('AutoHotspot Requirements & 100% Pure-Logic Branch Coverage', () => {
  test('MAC validation and privacy redaction cover all valid & invalid paths', () => {
    expect(isValidMacAddress('C4:98:5C:3A:11:40')).toBe(true);
    expect(isValidMacAddress('a4:c1:38:9f:22:10')).toBe(true);
    expect(isValidMacAddress('  D0:27:88:3C:5A:E1  ')).toBe(true);
    expect(isValidMacAddress('')).toBe(false);
    expect(isValidMacAddress('   ')).toBe(false);
    expect(isValidMacAddress(null)).toBe(false);
    expect(isValidMacAddress(undefined)).toBe(false);
    expect(isValidMacAddress('INVALID-MAC')).toBe(false);
    expect(isValidMacAddress('C4:98:5C:3A:11')).toBe(false);
    expect(isValidMacAddress('C4:98:5C:3A:11:GG')).toBe(false);

    expect(redactMacAddress('c4:98:5c:3a:11:40')).toBe('XX:XX:XX:XX:11:40');
    expect(redactMacAddress('INVALID')).toBe('INVALID-MAC');
  });

  test('OEM Hotspot Quick Settings tile label matching covers all 5 OEMs + negative cases', () => {
    expect(matchOemHotspotTile('Hotspot')).toBe('hotspot');
    expect(matchOemHotspotTile('Portable hotspot')).toBe('hotspot');
    expect(matchOemHotspotTile('Mobile Hotspot')).toBe('hotspot');
    expect(matchOemHotspotTile('Wi-Fi hotspot, Off')).toBe('hotspot');
    expect(matchOemHotspotTile('Tethering')).toBe('tethering');
    expect(matchOemHotspotTile('Bluetooth')).toBeNull();
    expect(matchOemHotspotTile('')).toBeNull();
    expect(matchOemHotspotTile(null)).toBeNull();
  });

  test('Tile state inspection and 6-case idempotency decision table', () => {
    expect(parseTileOnOffState('Mobile Hotspot, Off')).toBe(false);
    expect(parseTileOnOffState('Inactive')).toBe(false);
    expect(parseTileOnOffState('Disabled')).toBe(false);
    expect(parseTileOnOffState('Not active')).toBe(false);
    expect(parseTileOnOffState('Turned off')).toBe(false);
    expect(parseTileOnOffState('Hotspot, On')).toBe(true);
    expect(parseTileOnOffState('Active, 1 device connected')).toBe(true);
    expect(parseTileOnOffState('Enabled')).toBe(true);
    expect(parseTileOnOffState('Turning on')).toBe(true);
    expect(parseTileOnOffState('Connected')).toBe(true);
    expect(parseTileOnOffState('Hotspot')).toBeNull();
    expect(parseTileOnOffState('')).toBeNull();
    expect(parseTileOnOffState(null)).toBeNull();

    expect(shouldClickHotspotTile(false, true)).toBe(true);
    expect(shouldClickHotspotTile(true, true)).toBe(false);
    expect(shouldClickHotspotTile(true, false)).toBe(true);
    expect(shouldClickHotspotTile(false, false)).toBe(false);
    expect(shouldClickHotspotTile(null, true)).toBe(true);
    expect(shouldClickHotspotTile(null, false)).toBe(true);

    // Lock-screen conditional re-lock policy + top-right swipe bounds
    expect(shouldRelockAfterSession(false, false)).toBe(false);
    expect(shouldRelockAfterSession(true, false)).toBe(true);
    expect(shouldRelockAfterSession(false, true)).toBe(true);
    expect(shouldRelockAfterSession(true, true)).toBe(true);

    const swipe = computeLockScreenSwipePoints(1080, 2400);
    expect(swipe.startX).toBeGreaterThan(800);
    expect(swipe.startY).toBeLessThan(100);
    expect(swipe.endY).toBeGreaterThan(900);
    expect(swipe.endY).toBeLessThan(2400);
  });

  test('Banking App Guard classification & foreground close transitions cover every overlay', () => {
    expect(isLikelyBankingApp('DBS digibank', 'com.dbs.sg.dbsmbanking')).toBe(true);
    expect(isLikelyBankingApp('OCBC Digital', 'com.ocbc.mobile')).toBe(true);
    expect(isLikelyBankingApp('Singpass', 'sg.ndi.sp')).toBe(true);
    expect(isLikelyBankingApp('Spotify', 'com.spotify.music')).toBe(false);

    const watched = ['com.dbs.sg.dbsmbanking', 'com.ocbc.mobile'];
    expect(evaluateBankCloseTransition(watched, 'com.dbs.sg.dbsmbanking', 'com.dbs.sg.dbsmbanking')).toBe(
      'STILL_IN_BANK_APP'
    );
    expect(evaluateBankCloseTransition(watched, 'com.dbs.sg.dbsmbanking', 'com.ocbc.mobile')).toBe(
      'STILL_IN_BANK_APP'
    );
    expect(evaluateBankCloseTransition(watched, 'com.dbs.sg.dbsmbanking', '')).toBe(
      'TRANSIENT_OVERLAY_IGNORED'
    );
    expect(evaluateBankCloseTransition(watched, 'com.dbs.sg.dbsmbanking', null)).toBe(
      'TRANSIENT_OVERLAY_IGNORED'
    );
    expect(evaluateBankCloseTransition(watched, 'com.dbs.sg.dbsmbanking', 'com.android.systemui')).toBe(
      'TRANSIENT_OVERLAY_IGNORED'
    );
    expect(
      evaluateBankCloseTransition(watched, 'com.dbs.sg.dbsmbanking', 'com.google.android.inputmethod.latin')
    ).toBe('TRANSIENT_OVERLAY_IGNORED');
    expect(
      evaluateBankCloseTransition(watched, 'com.dbs.sg.dbsmbanking', 'com.samsung.keyboard')
    ).toBe('TRANSIENT_OVERLAY_IGNORED');
    expect(
      evaluateBankCloseTransition(watched, 'com.dbs.sg.dbsmbanking', 'com.android.biometric.prompt')
    ).toBe('TRANSIENT_OVERLAY_IGNORED');
    expect(evaluateBankCloseTransition(watched, 'com.dbs.sg.dbsmbanking', 'com.miui.home')).toBe(
      'LEFT_BANK_APP'
    );
    expect(evaluateBankCloseTransition(watched, 'com.dbs.sg.dbsmbanking', 'com.whatsapp')).toBe(
      'LEFT_BANK_APP'
    );
  });

  test('Kotlin brace-balance checker handles comments, strings, escapes, and mismatches', () => {
    expect(
      verifyKotlinBalancedBraces(`
        // comment with { unbalanced brace
        /* block comment with } and { */
        val s = "escaped \\" quote and { }"
        val c = '\\''
        fun ok() { if (true) { println(s + c) } }
      `)
    ).toEqual({ balanced: true, depth: 0 });

    expect(verifyKotlinBalancedBraces('fun bad() { } }')).toEqual({ balanced: false, depth: -1 });
    expect(verifyKotlinBalancedBraces('fun unclosed() {')).toEqual({ balanced: false, depth: 1 });
  });

  test('runSelfTestAudit reports PASS when all required files satisfy v3.4.0 invariants and FAIL on regressions', () => {
    const validFiles = [
      { id: 'manifest', relativePath: 'AndroidManifest.xml', content: readRel('android-app/app/src/main/AndroidManifest.xml') },
      { id: 'app-gradle', relativePath: 'app/build.gradle.kts', content: readRel('android-app/app/build.gradle.kts') },
      { id: 'bank-app-guard', relativePath: 'BankAppGuard.kt', content: readRel('android-app/app/src/main/java/com/autohotspot/app/BankAppGuard.kt') },
      { id: 'hotspot-accessibility-service', relativePath: 'HotspotAccessibilityService.kt', content: readRel('android-app/app/src/main/java/com/autohotspot/app/HotspotAccessibilityService.kt') },
      { id: 'bluetooth-trigger-service', relativePath: 'BluetoothTriggerService.kt', content: readRel('android-app/app/src/main/java/com/autohotspot/app/BluetoothTriggerService.kt') },
    ];
    const passing = runSelfTestAudit(validFiles);
    expect(passing.length).toBe(5);
    expect(passing.every((c) => c.passed)).toBe(true);

    // Regression test: missing files / forbidden INTERNET permission must trigger FAIL
    const failing = runSelfTestAudit([
      { id: 'manifest', relativePath: 'AndroidManifest.xml', content: '<uses-permission android:name="android.permission.INTERNET" />' },
    ]);
    expect(failing[0].passed).toBe(false);
    expect(failing[0].title.startsWith('FAIL:')).toBe(true);
    expect(failing[1].passed).toBe(false);
    expect(failing[4].passed).toBe(false);
  });
});

describe('Android Project Completeness, Version Consistency & ZIP Packaging Integrity', () => {
  test('Every ?raw import in src/data/androidProjectFiles.ts resolves to a real non-empty file and packages cleanly into a valid ZIP', async () => {
    const manifestTs = readRel('src/data/androidProjectFiles.ts');
    const importRegex = /import\s+\w+\s+from\s+'(\.\.\/\.\.\/android-app\/[^?']+)\?raw';/g;
    const importedPaths: string[] = [];
    let match: RegExpExecArray | null;
    while ((match = importRegex.exec(manifestTs)) !== null) {
      importedPaths.push(match[1].replace('../../', ''));
    }

    expect(importedPaths.length).toBeGreaterThanOrEqual(28);

    const zip = new JSZip();
    for (const relPath of importedPaths) {
      const fullPath = path.join(ROOT, relPath);
      expect(fs.existsSync(fullPath)).toBe(true);
      const content = fs.readFileSync(fullPath, 'utf8');
      expect(content.trim().length).toBeGreaterThan(0);
      zip.file(relPath.replace(/^android-app\//, ''), content);
    }

    // Generate real ZIP buffer and unpack to confirm 100% archive integrity
    const buffer = await zip.generateAsync({ type: 'nodebuffer' });
    expect(buffer.byteLength).toBeGreaterThan(10_000);

    const loaded = await JSZip.loadAsync(buffer);
    const zipEntries = Object.keys(loaded.files);
    expect(zipEntries).toContain('app/src/main/AndroidManifest.xml');
    expect(zipEntries).toContain('app/src/main/java/com/autohotspot/app/HotspotAccessibilityService.kt');
    expect(zipEntries).toContain('app/src/main/java/com/autohotspot/app/BankAppGuard.kt');
    expect(zipEntries).toContain('app/src/main/java/com/autohotspot/app/BankPauseTileService.kt');
    expect(zipEntries).toContain('app/src/test/java/com/autohotspot/app/AutoHotspotInternalTest.kt');
    expect(zipEntries).toContain('app/src/test/java/com/autohotspot/app/AutoHotspotSecurityTest.kt');
    expect(zipEntries).toContain('app/autohotspot-signing.keystore.b64');
  });

  test('All Kotlin source and test files under android-app have balanced braces and valid package declarations', () => {
    const kotlinDirs = [
      path.join(ANDROID_DIR, 'app/src/main/java/com/autohotspot/app'),
      path.join(ANDROID_DIR, 'app/src/test/java/com/autohotspot/app'),
    ];
    let ktCount = 0;
    for (const dir of kotlinDirs) {
      for (const file of fs.readdirSync(dir)) {
        if (!file.endsWith('.kt')) continue;
        ktCount++;
        const content = fs.readFileSync(path.join(dir, file), 'utf8');
        expect(content.startsWith('package com.autohotspot.app')).toBe(true);
        const result = verifyKotlinBalancedBraces(content);
        expect(result.balanced).toBe(true);
      }
    }
    expect(ktCount).toBe(13);
  });

  test('Gradle, JaCoCo coverage, GitHub Actions workflows, and ProGuard rules are synchronized for v3.5.0', () => {
    const appGradle = readRel('android-app/app/build.gradle.kts');
    expect(appGradle).toContain('versionCode = 13');
    expect(appGradle).toContain('versionName = "3.5.0"');
    expect(appGradle).toContain('minSdk = 26');
    expect(appGradle).toContain('targetSdk = 35');
    expect(appGradle).toContain('id("jacoco")');
    expect(appGradle).toContain('enableUnitTestCoverage = true');
    expect(appGradle).toContain('tasks.register<JacocoReport>("jacocoTestReport")');

    const rootWorkflow = readRel('.github/workflows/build-apk.yml');
    expect(rootWorkflow).toContain('testDebugUnitTest jacocoTestReport assembleDebug');

    const projectFilesTs = readRel('src/data/androidProjectFiles.ts');
    expect(projectFilesTs).toContain('testDebugUnitTest jacocoTestReport assembleDebug');
    expect(projectFilesTs).toContain('AutoHotspotSecurityTest.kt');

    const proguard = readRel('android-app/app/proguard-rules.pro');
    expect(proguard).toContain('BankAppGuard');
    expect(proguard).toContain('BankPauseTileService');
  });

  test('Lock-screen auto-toggle, conditional re-lock, on-unlock retry & Banking App Guard wiring exist across Kotlin modules', () => {
    const controller = readRel('android-app/app/src/main/java/com/autohotspot/app/HotspotController.kt');
    expect(controller).toContain('catch (t: Throwable)');

    const accessibilitySvc = readRel(
      'android-app/app/src/main/java/com/autohotspot/app/HotspotAccessibilityService.kt'
    );
    expect(accessibilitySvc).toContain('GLOBAL_ACTION_LOCK_SCREEN');
    expect(accessibilitySvc).toContain('shouldRelockAfterSession');
    expect(accessibilitySvc).toContain('dispatchLockScreenQuickSettingsSwipe');

    const monitorSvc = readRel(
      'android-app/app/src/main/java/com/autohotspot/app/BluetoothMonitorService.kt'
    );
    expect(monitorSvc).toContain('ACTION_USER_PRESENT');
    expect(monitorSvc).toContain('pendingUnlockSyncTarget');

    const mainVm = readRel('android-app/app/src/main/java/com/autohotspot/app/MainViewModel.kt');
    expect(mainVm).toContain('toggleWatchedBankingPackage');
    expect(mainVm).toContain('pauseAccessibilityForBanking');

    const mainActivity = readRel('android-app/app/src/main/java/com/autohotspot/app/MainActivity.kt');
    expect(mainActivity).toContain('Banking App Guard');
    expect(mainActivity).toContain('BankGuardPickerDialog');

    const bootReceiver = readRel('android-app/app/src/main/java/com/autohotspot/app/BootCompletedReceiver.kt');
    expect(bootReceiver).toContain('runCatching');
  });

  test('Package name and label sanitization helpers cover every boundary case', () => {
    expect(isValidAndroidPackageName('com.dbs.sg.dbsmbanking')).toBe(true);
    expect(isValidAndroidPackageName('com.autohotspot.app')).toBe(false);
    expect(isValidAndroidPackageName('singleword')).toBe(false);
    expect(isValidAndroidPackageName('')).toBe(false);
    expect(isValidAndroidPackageName(null)).toBe(false);
    expect(isValidAndroidPackageName(`com.${'a'.repeat(160)}`)).toBe(false);

    expect(isAllowedSystemUiPackage('com.android.systemui')).toBe(true);
    expect(isAllowedSystemUiPackage('com.dbs.sg.dbsmbanking')).toBe(false);
    expect(isAllowedSystemUiPackage('')).toBe(false);
    expect(isAllowedSystemUiPackage(null)).toBe(false);

    expect(sanitizeLogLabel(null, 'Fallback')).toBe('Fallback');
    expect(sanitizeLogLabel('   ', 'Fallback')).toBe('Fallback');
    expect(sanitizeLogLabel('\u0000\r\n', 'Fallback')).toBe('Fallback');
    expect(sanitizeLogLabel('DBS\r\nFakeLog\u0007', 'Fallback')).toBe('DBSFakeLog');
    expect(sanitizeLogLabel('A'.repeat(100), 'Fallback', 16).length).toBe(16);
  });
});
