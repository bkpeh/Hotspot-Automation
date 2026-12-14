import { describe, expect, test } from 'bun:test';
import fs from 'node:fs';
import path from 'node:path';
import {
  isAllowedSystemUiPackage,
  isValidAndroidPackageName,
  isValidMacAddress,
  sanitizeLogLabel,
} from '../src/utils/autohotspotChecks';

const ROOT = path.resolve(import.meta.dir, '..');

function readRel(relPath: string): string {
  return fs.readFileSync(path.join(ROOT, relPath), 'utf8');
}

function collectFiles(dir: string, exts: string[]): string[] {
  const results: string[] = [];
  for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
    const full = path.join(dir, entry.name);
    if (entry.isDirectory()) {
      if (entry.name === 'node_modules' || entry.name === 'dist' || entry.name === '.git') continue;
      results.push(...collectFiles(full, exts));
    } else if (exts.some((ext) => entry.name.endsWith(ext))) {
      results.push(full);
    }
  }
  return results;
}

describe('Android Security & Privacy Hardening Verification', () => {
  const manifest = readRel('android-app/app/src/main/AndroidManifest.xml');
  const dataExtraction = readRel('android-app/app/src/main/res/xml/data_extraction_rules.xml');
  const networkSecurity = readRel('android-app/app/src/main/res/xml/network_security_config.xml');
  const appGradle = readRel('android-app/app/build.gradle.kts');
  const accessibilitySvc = readRel(
    'android-app/app/src/main/java/com/autohotspot/app/HotspotAccessibilityService.kt'
  );
  const prefsRepo = readRel(
    'android-app/app/src/main/java/com/autohotspot/app/PreferencesRepository.kt'
  );
  const bankGuard = readRel(
    'android-app/app/src/main/java/com/autohotspot/app/BankAppGuard.kt'
  );

  test('100% offline least-privilege AndroidManifest: zero INTERNET, zero WRITE_SECURE_SETTINGS, zero QUERY_ALL_PACKAGES', () => {
    expect(manifest).not.toContain('android.permission.INTERNET');
    expect(manifest).not.toContain('android.permission.WRITE_SECURE_SETTINGS');
    expect(manifest).not.toContain('android.permission.QUERY_ALL_PACKAGES');
    expect(manifest).not.toContain('android.permission.ACCESS_FINE_LOCATION');
    expect(manifest).toContain('android:allowBackup="false"');
    expect(manifest).toContain('android:fullBackupContent="false"');
    expect(manifest).toContain('android:usesCleartextTraffic="false"');
    expect(manifest).toContain('android:protectionLevel="signature"');
  });

  test('Exported Android components enforce strict system permissions', () => {
    expect(manifest).toContain('android:permission="android.permission.BIND_ACCESSIBILITY_SERVICE"');
    expect(manifest).toContain('android:permission="android.permission.BIND_QUICK_SETTINGS_TILE"');
    expect(manifest).toContain('android:permission="android.permission.RECEIVE_BOOT_COMPLETED"');
    expect(manifest).toContain('android:permission="com.autohotspot.app.permission.INTERNAL_CONTROL"');
    // Internal services must not be exported
    expect(manifest).toMatch(/\.BluetoothTriggerService[\s\S]*?android:exported="false"/);
    expect(manifest).toMatch(/\.BluetoothMonitorService[\s\S]*?android:exported="false"/);
  });

  test('Zero backup leakage & zero cleartext network allowance', () => {
    expect(dataExtraction).toContain('<exclude domain="sharedpref"');
    expect(dataExtraction).toContain('<exclude domain="file" path="datastore/"');
    expect(networkSecurity).toContain('cleartextTrafficPermitted="false"');
  });

  test('Zero Wireless Debugging, ADB, Conscrypt, or HiddenApiBypass libraries in Gradle', () => {
    expect(appGradle).not.toContain('libadb');
    expect(appGradle).not.toContain('conscrypt');
    expect(appGradle).not.toContain('hiddenapibypass');
    expect(appGradle).not.toContain('okhttp');
    expect(appGradle).not.toContain('retrofit');
  });

  test('Accessibility privacy boundary strictly locks UI tree traversal to com.android.systemui', () => {
    // Must check isAllowedSystemUiPackage in both onAccessibilityEvent and inspectActiveWindowForHotspotTile
    const matches = accessibilitySvc.match(/SecurityValidator\.isAllowedSystemUiPackage/g) ?? [];
    expect(matches.length).toBeGreaterThanOrEqual(4);

    // Banking apps, third-party apps, and spoofed prefixes must NEVER pass allowlist
    const blocked = [
      'com.dbs.sg.dbsmbanking',
      'com.ocbc.mobile',
      'com.android.systemui.spoof',
      'evil.com.android.systemui',
      'com.autohotspot.app',
    ];
    for (const pkg of blocked) {
      expect(isAllowedSystemUiPackage(pkg)).toBe(false);
    }
    expect(isAllowedSystemUiPackage('com.android.systemui')).toBe(true);
  });

  test('Banking package validation & label sanitization enforced in PreferencesRepository and BankAppGuard', () => {
    expect(prefsRepo).toContain('SecurityValidator.isValidPackageName');
    expect(prefsRepo).toContain('SecurityValidator.MAX_WATCHED_BANKING_PACKAGES');
    expect(bankGuard).toContain('SecurityValidator.isValidPackageName');
    expect(bankGuard).toContain('SecurityValidator.sanitizeLabel');

    // Injection payloads rejected by package name & MAC validators
    const maliciousInputs = [
      'com.bank.app; rm -rf /',
      '../etc/passwd',
      'com.bank.app\nFake Log',
      '<script>alert(1)</script>',
      'com.autohotspot.app',
    ];
    for (const payload of maliciousInputs) {
      expect(isValidAndroidPackageName(payload)).toBe(false);
      expect(isValidMacAddress(payload)).toBe(false);
    }

    const sanitized = sanitizeLogLabel('Bank\r\n[FAKE ERROR]\u0007', 'Banking App');
    expect(sanitized).not.toContain('\n');
    expect(sanitized).not.toContain('\r');
    expect(sanitized).not.toContain('\u0007');
  });
});

describe('Web Companion Security Audit (CSP, XSS Sinks & Secret Hygiene)', () => {
  test('index.html enforces a strict Content-Security-Policy with object-src none and script-src self', () => {
    const html = readRel('index.html');
    expect(html).toContain('http-equiv="Content-Security-Policy"');
    expect(html).toContain("script-src 'self'");
    expect(html).toContain("object-src 'none'");
    expect(html).toContain("base-uri 'self'");
    expect(html).toContain("form-action 'self'");
  });

  test('Web TypeScript/TSX source contains zero dangerous HTML/JS injection sinks or hardcoded secrets', () => {
    const srcFiles = collectFiles(path.join(ROOT, 'src'), ['.ts', '.tsx']);
    expect(srcFiles.length).toBeGreaterThan(0);

    const dangerousPatterns: Array<{ name: string; regex: RegExp }> = [
      { name: 'dangerouslySetInnerHTML', regex: /dangerouslySetInnerHTML/ },
      { name: 'innerHTML assignment', regex: /\.innerHTML\s*=/ },
      { name: 'document.write', regex: /document\.write\s*\(/ },
      { name: 'eval()', regex: /\beval\s*\(/ },
      { name: 'new Function()', regex: /new\s+Function\s*\(/ },
      { name: 'javascript: URI', regex: /javascript:/i },
      { name: 'hardcoded Google API key', regex: /AIza[0-9A-Za-z\-_]{35}/ },
      { name: 'hardcoded private key PEM', regex: /-----BEGIN (RSA |EC )?PRIVATE KEY-----/ },
    ];

    for (const file of srcFiles) {
      const content = fs.readFileSync(file, 'utf8');
      for (const pattern of dangerousPatterns) {
        expect(pattern.regex.test(content)).toBe(false);
      }
    }
  });
});
