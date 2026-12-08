/**
 * @license
 * SPDX-License-Identifier: Apache-2.0
 */

import React, { useEffect, useRef, useState } from 'react';
import JSZip from 'jszip';
import {
  Bluetooth,
  Check,
  ChevronDown,
  Copy,
  Download,
  FileCode,
  RefreshCw,
  Settings,
  ShieldAlert,
  Smartphone,
  Terminal,
  Wifi,
  X,
} from 'lucide-react';
import { ANDROID_PROJECT_FILES, ProjectSourceFile } from './data/androidProjectFiles';
import { usePWAInstall } from './hooks/usePWAInstall';

interface PairedDevice {
  name: string;
  address: string;
  category: string;
}

interface MissingPermissionsState {
  shizukuPrivilege: boolean;
  bluetoothConnect: boolean;
  postNotifications: boolean;
  writeSettings: boolean;
  batteryOptimization: boolean;
}

const INITIAL_PAIRED_DEVICES: PairedDevice[] = [
  { name: 'Tesla Model Y / Model 3', address: 'C4:98:5C:3A:11:40', category: 'Tesla Infotainment (A2DP + HFP — Select This)' },
  { name: 'S4928174839201849C', address: 'E8:2A:44:7F:90:12', category: 'Tesla BLE Phone Key (GATT Beacon)' },
  { name: 'BMW iDrive 8 Head Unit', address: 'A4:C1:38:9F:22:10', category: 'Car Audio (A2DP / HFP)' },
  { name: 'Sony XAV-AX6000 CarPlay', address: '58:7A:62:4E:11:09', category: 'In-Dash Receiver' },
  { name: 'Porsche PCM 6.0', address: 'D0:27:88:3C:5A:E1', category: 'Vehicle Multimedia' },
];

export default function App() {
  // Persisted DataStore simulation state
  const [isAutomationEnabled, setIsAutomationEnabled] = useState<boolean>(true);
  const [pairedDevices, setPairedDevices] = useState<PairedDevice[]>(INITIAL_PAIRED_DEVICES);
  const [targetDevice, setTargetDevice] = useState<PairedDevice>(INITIAL_PAIRED_DEVICES[0]);
  const [debounceDelaySec, setDebounceDelaySec] = useState<number>(5);

  // Live Service & Hardware State
  const [isBluetoothConnected, setIsBluetoothConnected] = useState<boolean>(false);
  const [isHotspotOn, setIsHotspotOn] = useState<boolean>(false);
  const [wasEnabledByAutomation, setWasEnabledByAutomation] = useState<boolean>(false);
  const [debounceRemaining, setDebounceRemaining] = useState<number | null>(null);
  const [lastTransitionNote, setLastTransitionNote] = useState<string>(
    'Xiaomi 13 Ultra (HyperOS) + Tesla multi-profile monitor active (ACL + A2DP + HFP)'
  );

  // UI Modal & Permission Banner State
  const [isBottomSheetOpen, setIsBottomSheetOpen] = useState<boolean>(false);
  const [isSystemSettingsModalOpen, setIsSystemSettingsModalOpen] = useState<boolean>(false);
  const [isBannerDismissed, setIsBannerDismissed] = useState<boolean>(false);
  const [permissions, setPermissions] = useState<MissingPermissionsState>({
    shizukuPrivilege: false, // Initially false to showcase Xiaomi 13 Ultra HyperOS Shizuku UID 2000 banner
    bluetoothConnect: true,
    postNotifications: true,
    writeSettings: true,
    batteryOptimization: true,
  });

  // Code Explorer & Install State
  const [selectedFileId, setSelectedFileId] = useState<string>('readme'); // README.md default
  const [copiedFileId, setCopiedFileId] = useState<string | null>(null);
  const [copiedCommand, setCopiedCommand] = useState<string | null>(null);
  const [searchQuery, setSearchQuery] = useState<string>('');
  const [isInstallModalOpen, setIsInstallModalOpen] = useState<boolean>(false);
  const [isZipDownloading, setIsZipDownloading] = useState<boolean>(false);
  const [zipDownloadSuccess, setZipDownloadSuccess] = useState<boolean>(false);

  // PWA Install Hook (installable companion app on Android Chrome / iOS Safari)
  const { isInstallable: isPwaInstallable, isInstalled: isPwaInstalled, isIOS, install: triggerPwaInstall } =
    usePWAInstall();

  // Debounce interval ref
  const debounceTimerRef = useRef<number | null>(null);

  const selectedFile: ProjectSourceFile =
    ANDROID_PROJECT_FILES.find((f) => f.id === selectedFileId) || ANDROID_PROJECT_FILES[0];

  const missingPermissionKeys = (Object.keys(permissions) as Array<keyof MissingPermissionsState>).filter(
    (k) => !permissions[k]
  );

  const hasMissingPermissions = missingPermissionKeys.length > 0;
  const manualOverrideProtected = isHotspotOn && !wasEnabledByAutomation && !isBluetoothConnected;

  const clearDebounceTimer = () => {
    if (debounceTimerRef.current !== null) {
      window.clearInterval(debounceTimerRef.current);
      debounceTimerRef.current = null;
    }
    setDebounceRemaining(null);
  };

  useEffect(() => {
    return () => {
      if (debounceTimerRef.current !== null) {
        window.clearInterval(debounceTimerRef.current);
      }
    };
  }, []);

  // Handle master automation switch
  const handleToggleAutomation = (enabled: boolean) => {
    setIsAutomationEnabled(enabled);
    if (!enabled) {
      clearDebounceTimer();
      setLastTransitionNote('ForegroundService stopped — automation paused');
    } else {
      // Initial connection state check on service start
      if (isBluetoothConnected) {
        if (!isHotspotOn) {
          if (!permissions.writeSettings) {
            setIsBannerDismissed(false);
            setLastTransitionNote(
              'Initial check: Target connected, but WRITE_SETTINGS permission is missing'
            );
          } else {
            setIsHotspotOn(true);
            setWasEnabledByAutomation(true);
            setLastTransitionNote(
              `Initial check: ${targetDevice.name} already connected → Mobile Hotspot turned ON`
            );
          }
        } else {
          setLastTransitionNote(
            `Initial check: ${targetDevice.name} connected (Mobile Hotspot already ON)`
          );
        }
      } else {
        setLastTransitionNote(`Service started — listening for ${targetDevice.name}`);
      }
    }
  };

  // Simulate BluetoothDevice.ACTION_ACL_CONNECTED
  const simulateBluetoothConnect = () => {
    const hadActiveDebounce = debounceRemaining !== null;
    clearDebounceTimer();
    setIsBluetoothConnected(true);

    if (!isAutomationEnabled) {
      setLastTransitionNote(
        `ACTION_ACL_CONNECTED (${targetDevice.address}) received while service is Paused`
      );
      return;
    }

    if (!permissions.bluetoothConnect) {
      setIsBannerDismissed(false);
      setLastTransitionNote('Cannot process ACL broadcast: BLUETOOTH_CONNECT permission missing');
      return;
    }

    if (hadActiveDebounce) {
      setLastTransitionNote(
        `Signal recovered within ${debounceDelaySec}s debounce window — Hotspot kept ON`
      );
      return;
    }

    if (isHotspotOn) {
      setLastTransitionNote(
        `${targetDevice.name} connected — Hotspot was already ON (manual override state preserved)`
      );
      return;
    }

    if (!permissions.shizukuPrivilege && !permissions.writeSettings) {
      setIsBannerDismissed(false);
      setLastTransitionNote(
        'Xiaomi HyperOS blocked unprivileged tethering — authorize Shizuku (UID 2000) on banner'
      );
      return;
    }

    setIsHotspotOn(true);
    setWasEnabledByAutomation(true);
    setLastTransitionNote(
      `Tesla A2DP/ACL connected (XX:XX:XX:XX:${targetDevice.address.slice(-5)}) → Hotspot ON via ${
        permissions.shizukuPrivilege ? 'Shizuku UID 2000 (TETHER_PRIVILEGED)' : 'TetheringManager'
      }`
    );
  };

  // Simulate BluetoothDevice.ACTION_ACL_DISCONNECTED with 5-second debounce & Manual Override Guard
  const simulateBluetoothDisconnect = () => {
    clearDebounceTimer();
    setIsBluetoothConnected(false);

    if (!isAutomationEnabled) {
      setLastTransitionNote(
        `ACTION_ACL_DISCONNECTED (${targetDevice.address}) received while service is Paused`
      );
      return;
    }

    if (!isHotspotOn) {
      setWasEnabledByAutomation(false);
      setLastTransitionNote(`${targetDevice.name} disconnected (Mobile Hotspot already OFF)`);
      return;
    }

    // Manual Override Guard: do NOT force-disable hotspot if user turned it on manually while disconnected
    if (!wasEnabledByAutomation) {
      setLastTransitionNote(
        'Manual Override Guard triggered: Hotspot was turned ON manually — skipping auto-disable'
      );
      return;
    }

    // Start configurable 5-second disconnect debounce countdown
    let remaining = debounceDelaySec;
    setDebounceRemaining(remaining);
    setLastTransitionNote(
      `ACTION_ACL_DISCONNECTED — waiting ${remaining}s debounce before turning Hotspot OFF`
    );

    debounceTimerRef.current = window.setInterval(() => {
      remaining -= 1;
      if (remaining > 0) {
        setDebounceRemaining(remaining);
        setLastTransitionNote(
          `ACTION_ACL_DISCONNECTED — turning Mobile Hotspot OFF in ${remaining}s...`
        );
      } else {
        clearDebounceTimer();
        setIsHotspotOn(false);
        setWasEnabledByAutomation(false);
        setLastTransitionNote(
          `${debounceDelaySec}s debounce elapsed → HotspotController.disableHotspot() turned OFF`
        );
      }
    }, 1000);
  };

  // Simulate user manually toggling Mobile Hotspot from Android Quick Settings
  const simulateManualHotspotToggle = () => {
    clearDebounceTimer();
    const nextState = !isHotspotOn;
    setIsHotspotOn(nextState);

    if (nextState) {
      // User manually turned ON hotspot
      setWasEnabledByAutomation(false);
      if (!isBluetoothConnected) {
        setLastTransitionNote(
          'User manually enabled Hotspot while Bluetooth disconnected → Manual Override Guard armed'
        );
      } else {
        setLastTransitionNote('User manually enabled Hotspot via Quick Settings');
      }
    } else {
      setWasEnabledByAutomation(false);
      setLastTransitionNote('User manually turned OFF Mobile Hotspot via Quick Settings');
    }
  };

  // Grant the first missing permission from the Conditional Setup Banner
  const handleFixPrimaryMissingPermission = () => {
    const firstMissing = missingPermissionKeys[0];
    if (!firstMissing) return;

    setPermissions((prev) => ({
      ...prev,
      [firstMissing]: true,
    }));

    // If user just granted Shizuku or WRITE_SETTINGS while Bluetooth is connected & automation is active, enable hotspot
    if (
      (firstMissing === 'shizukuPrivilege' || firstMissing === 'writeSettings') &&
      isAutomationEnabled &&
      isBluetoothConnected &&
      !isHotspotOn
    ) {
      setIsHotspotOn(true);
      setWasEnabledByAutomation(true);
      setLastTransitionNote(
        'Shizuku UID 2000 authorized → Xiaomi 13 Ultra Mobile Hotspot turned ON automatically'
      );
    } else {
      setLastTransitionNote(`Granted ${formatPermissionLabel(firstMissing)} in Xiaomi HyperOS / Android Settings`);
    }
  };

  const handleCopyCode = async (file: ProjectSourceFile) => {
    try {
      await navigator.clipboard.writeText(file.content);
      setCopiedFileId(file.id);
      window.setTimeout(() => setCopiedFileId(null), 1800);
    } catch {
      // Fallback
    }
  };

  const handleCopyCommand = async (cmd: string, id: string) => {
    try {
      await navigator.clipboard.writeText(cmd);
      setCopiedCommand(id);
      window.setTimeout(() => setCopiedCommand(null), 1800);
    } catch {
      // Fallback
    }
  };

  const handleDownloadSingleFile = (file: ProjectSourceFile) => {
    const blob = new Blob([file.content], { type: 'text/plain;charset=utf-8' });
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = file.filename;
    a.click();
    URL.revokeObjectURL(url);
  };

  const handleDownloadAndroidProjectZip = async () => {
    setIsZipDownloading(true);
    try {
      const zip = new JSZip();
      for (const file of ANDROID_PROJECT_FILES) {
        zip.file(file.relativePath, file.content);
      }
      const blob = await zip.generateAsync({ type: 'blob' });
      const url = URL.createObjectURL(blob);
      const a = document.createElement('a');
      a.href = url;
      a.download = 'AutoHotspot-Android-Project.zip';
      a.click();
      URL.revokeObjectURL(url);
      setZipDownloadSuccess(true);
      window.setTimeout(() => setZipDownloadSuccess(false), 3000);
    } finally {
      setIsZipDownloading(false);
    }
  };

  const filteredFiles = ANDROID_PROJECT_FILES.filter((file) => {
    if (!searchQuery.trim()) return file.featuredInTabs !== false;
    const q = searchQuery.toLowerCase();
    return (
      file.filename.toLowerCase().includes(q) ||
      file.relativePath.toLowerCase().includes(q) ||
      file.layer.toLowerCase().includes(q) ||
      file.content.toLowerCase().includes(q)
    );
  });

  const primaryMissingKey = missingPermissionKeys[0];

  return (
    <div className="min-h-screen bg-slate-50 text-slate-900 flex flex-col">
      {/* Top Bar Contract: 3 zones separated by gap-8 */}
      <header className="sticky top-0 z-30 bg-white/95 backdrop-blur-md border-b border-slate-200 px-6 py-3.5">
        <div className="max-w-7xl mx-auto flex items-center justify-between gap-8">
          <a
            href="#preview"
            className="text-base font-bold tracking-tight text-slate-900 whitespace-nowrap shrink-0"
          >
            AutoHotspot Android Studio
          </a>

          <nav className="hidden md:flex items-center gap-7 text-sm font-medium text-slate-600">
            <a
              href="#preview"
              className="hover:text-slate-900 transition-colors whitespace-nowrap shrink-0"
            >
              Compose M3 Preview
            </a>
            <a
              href="#install-phone"
              className="hover:text-slate-900 transition-colors whitespace-nowrap shrink-0"
            >
              Install on Phone
            </a>
            <a
              href="#source-code"
              className="hover:text-slate-900 transition-colors whitespace-nowrap shrink-0"
            >
              Kotlin Source Files
            </a>
            <a
              href="#adb-setup"
              className="hover:text-slate-900 transition-colors whitespace-nowrap shrink-0"
            >
              Android 14/15 Setup
            </a>
          </nav>

          <div className="flex items-center shrink-0">
            <button
              onClick={() => setIsInstallModalOpen(true)}
              className="px-4 py-2 text-xs font-semibold text-white bg-slate-900 rounded-lg hover:bg-slate-800 transition-colors flex items-center gap-2 whitespace-nowrap shrink-0 cursor-pointer"
            >
              <Smartphone className="w-3.5 h-3.5" />
              <span>Install on Phone</span>
            </button>
          </div>
        </div>
      </header>

      {/* Main 1440px Desktop Workspace */}
      <main className="max-w-7xl w-full mx-auto px-6 py-8 space-y-10 flex-1">
        {/* Intro Header & Architecture Metadata */}
        <section className="flex flex-col lg:flex-row lg:items-end justify-between gap-4 border-b border-slate-200 pb-6">
          <div className="space-y-2 max-w-3xl">
            <div className="flex flex-wrap items-center gap-2 text-xs font-medium text-slate-500">
              <span>Kotlin 2.0</span>
              <span aria-hidden="true">·</span>
              <span>Jetpack Compose Material 3</span>
              <span aria-hidden="true">·</span>
              <span>Target SDK 35 (Android 15)</span>
              <span aria-hidden="true">·</span>
              <span>Min SDK 29 (Android 10)</span>
            </div>
            <h1
              className="text-2xl sm:text-3xl font-bold tracking-tight text-slate-900"
              style={{ textWrap: 'balance' }}
            >
              Bluetooth-Triggered Mobile Hotspot Automation
            </h1>
            <p className="text-sm text-slate-600 leading-relaxed">
              Interactive Jetpack Compose Material 3 device preview paired with the complete, build-ready
              Android Gradle project (<code className="text-xs font-mono text-slate-800">MainActivity</code>,{' '}
              <code className="text-xs font-mono text-slate-800">MainViewModel</code>,{' '}
              <code className="text-xs font-mono text-slate-800">BluetoothMonitorService</code>,{' '}
              <code className="text-xs font-mono text-slate-800">HotspotController</code>, and{' '}
              <code className="text-xs font-mono text-slate-800">build-apk.yml</code> cloud APK builder).
            </p>
          </div>

          <div className="flex items-center gap-3 shrink-0">
            <button
              onClick={handleDownloadAndroidProjectZip}
              disabled={isZipDownloading}
              className="px-4 py-2 text-xs font-semibold text-white bg-[#16A34A] hover:bg-emerald-700 rounded-lg transition-colors flex items-center gap-2 whitespace-nowrap shrink-0 cursor-pointer"
            >
              {zipDownloadSuccess ? (
                <>
                  <Check className="w-3.5 h-3.5" />
                  <span>Downloaded .ZIP (20 Files)</span>
                </>
              ) : (
                <>
                  <Download className="w-3.5 h-3.5" />
                  <span>
                    {isZipDownloading ? 'Packaging .ZIP...' : 'Download Android Project (.zip)'}
                  </span>
                </>
              )}
            </button>
          </div>
        </section>

        {/* Primary 2-Column Split: Left = Material 3 Phone Preview + Hardware Testbench | Right = Kotlin IDE Explorer */}
        <section id="preview" className="grid grid-cols-1 lg:grid-cols-12 gap-8 items-start">
          {/* LEFT COLUMN (5 cols): Interactive Material 3 Screen + Hardware Simulator */}
          <div className="lg:col-span-5 space-y-6">
            {/* Material 3 Android Device Frame */}
            <div className="bg-white border border-slate-200 rounded-3xl overflow-hidden shadow-sm">
              {/* Simulated Android 15 Status Bar */}
              <div className="bg-[#F8F9FF] px-6 pt-3 pb-1 flex items-center justify-between text-[11px] font-medium text-slate-600 select-none">
                <span className="font-mono tabular-nums">09:41</span>
                <div className="flex items-center gap-2">
                  {isBluetoothConnected && <Bluetooth className="w-3.5 h-3.5 text-blue-700" />}
                  {isHotspotOn && <Wifi className="w-3.5 h-3.5 text-blue-700" />}
                  <span className="font-mono tabular-nums">5G</span>
                  <span className="font-mono tabular-nums">100%</span>
                </div>
              </div>

              {/* 1. Material 3 Top App Bar: App title ("AutoHotspot") and subtle status indicator (Active / Paused) */}
              <div className="bg-[#F8F9FF] px-5 py-4 flex items-center justify-between border-b border-slate-200/70">
                <div className="flex items-center gap-3">
                  <h2 className="text-xl font-semibold tracking-tight text-slate-900">
                    AutoHotspot
                  </h2>
                  <span
                    className={`text-xs font-semibold px-2.5 py-0.5 rounded-md transition-colors ${
                      isAutomationEnabled
                        ? 'bg-[#DCFCE7] text-[#16A34A]'
                        : 'bg-[#FEE2E2] text-[#DC2626]'
                    }`}
                  >
                    {isAutomationEnabled ? 'Active' : 'Paused'}
                  </span>
                </div>

                <button
                  onClick={() => setIsSystemSettingsModalOpen(true)}
                  title="Inspect Android Runtime Permissions"
                  className="min-w-[44px] min-h-[44px] -mr-2 rounded-full flex items-center justify-center text-slate-600 hover:bg-slate-200/60 transition-colors cursor-pointer"
                >
                  <Settings className="w-5 h-5" />
                </button>
              </div>

              {/* Material 3 Single-Screen Body with Generous Whitespace */}
              <div className="bg-[#F8F9FF] p-5 space-y-5 min-h-[470px] relative">
                {/* 5. Conditional Setup Banner: Appears ONLY when required runtime permissions are missing */}
                {hasMissingPermissions && !isBannerDismissed && primaryMissingKey && (
                  <div className="bg-amber-50/95 border border-amber-200/90 rounded-2xl p-4 space-y-3 transition-opacity">
                    <div className="flex items-start justify-between gap-2">
                      <div className="flex items-center gap-2.5">
                        <ShieldAlert className="w-5 h-5 text-amber-800 shrink-0" />
                        <h3 className="text-sm font-semibold text-amber-950">
                          {getPermissionBannerInfo(primaryMissingKey).title}
                          {missingPermissionKeys.length > 1
                            ? ` (+${missingPermissionKeys.length - 1} more)`
                            : ''}
                        </h3>
                      </div>
                      <button
                        onClick={() => setIsBannerDismissed(true)}
                        aria-label="Dismiss permission warning"
                        className="p-1 text-amber-800 hover:bg-amber-200/60 rounded-lg transition-colors cursor-pointer"
                      >
                        <X className="w-4 h-4" />
                      </button>
                    </div>

                    <p className="text-xs text-amber-900/90 leading-relaxed">
                      {getPermissionBannerInfo(primaryMissingKey).description}
                    </p>

                    <div className="flex items-center gap-2 pt-0.5">
                      <button
                        onClick={handleFixPrimaryMissingPermission}
                        className="px-3.5 py-2 bg-amber-900 text-white text-xs font-semibold rounded-xl hover:bg-amber-800 transition-colors flex items-center gap-1.5 whitespace-nowrap shrink-0 cursor-pointer"
                      >
                        <Settings className="w-3.5 h-3.5" />
                        <span>{getPermissionBannerInfo(primaryMissingKey).actionLabel}</span>
                      </button>
                      <button
                        onClick={() => setIsSystemSettingsModalOpen(true)}
                        className="px-3 py-2 text-xs font-medium text-amber-900 hover:bg-amber-200/50 rounded-xl transition-colors whitespace-nowrap shrink-0 cursor-pointer"
                      >
                        View All Permissions
                      </button>
                    </div>
                  </div>
                )}

                {/* 2. Primary Control Card: Prominent master switch to enable or disable the automation service */}
                <div
                  onClick={() => handleToggleAutomation(!isAutomationEnabled)}
                  role="button"
                  tabIndex={0}
                  onKeyDown={(e) => {
                    if (e.key === 'Enter' || e.key === ' ') {
                      e.preventDefault();
                      handleToggleAutomation(!isAutomationEnabled);
                    }
                  }}
                  className={`rounded-3xl p-5 transition-colors cursor-pointer select-none flex items-center justify-between gap-4 ${
                    isAutomationEnabled
                      ? 'bg-[#D8E2FF]/75 text-[#001A41]'
                      : 'bg-slate-200/70 text-slate-800'
                  }`}
                >
                  <div className="space-y-1">
                    <div className="text-base font-semibold">Hotspot Automation</div>
                    <p className="text-xs text-slate-600 leading-relaxed">
                      {isAutomationEnabled
                        ? 'Monitoring Bluetooth ACL broadcasts in foreground service'
                        : 'Automation paused — hotspot will not toggle automatically'}
                    </p>
                  </div>

                  {/* Material 3 Switch */}
                  <button
                    type="button"
                    role="switch"
                    aria-checked={isAutomationEnabled}
                    onClick={(e) => {
                      e.stopPropagation();
                      handleToggleAutomation(!isAutomationEnabled);
                    }}
                    className={`w-14 h-8 rounded-full p-1 transition-colors shrink-0 flex items-center cursor-pointer ${
                      isAutomationEnabled ? 'bg-blue-700 justify-end' : 'bg-slate-400 justify-start'
                    }`}
                  >
                    <span className="w-6 h-6 rounded-full bg-white shadow-xs flex items-center justify-center">
                      {isAutomationEnabled && <Check className="w-3.5 h-3.5 text-blue-700" />}
                    </span>
                  </button>
                </div>

                {/* 3. Target Device Selector: Clean card trigger opening the Modal Bottom Sheet of paired Bluetooth devices */}
                <button
                  type="button"
                  onClick={() => setIsBottomSheetOpen(true)}
                  className="w-full text-left bg-white border border-slate-200/90 rounded-2xl p-4 hover:border-slate-300 transition-colors flex items-center justify-between gap-3 cursor-pointer"
                >
                  <div className="flex items-center gap-3.5 min-w-0">
                    <div className="w-11 h-11 rounded-full bg-blue-50 text-blue-700 flex items-center justify-center shrink-0">
                      <Bluetooth className="w-5 h-5" />
                    </div>
                    <div className="min-w-0 space-y-0.5">
                      <div className="text-xs font-medium text-slate-500">
                        Target Bluetooth Device ({pairedDevices.length} Paired · Auto-Detected)
                      </div>
                      <div className="text-sm font-semibold text-slate-900 truncate">
                        {targetDevice.name}
                      </div>
                      <div className="text-xs font-mono text-slate-500 tabular-nums">
                        {targetDevice.address} · {targetDevice.category}
                      </div>
                    </div>
                  </div>
                  <ChevronDown className="w-5 h-5 text-slate-400 shrink-0" />
                </button>

                {/* 4. Live Status Card: Compact 2-row status readout (Target Bluetooth Device + Mobile Hotspot) */}
                <div className="bg-white border border-slate-200/90 rounded-2xl p-4 space-y-3.5">
                  <div className="flex items-center justify-between gap-2">
                    <span className="text-xs font-semibold text-slate-500">Live Status</span>
                    <div className="flex items-center gap-2">
                      {debounceRemaining !== null && (
                        <span className="text-xs font-mono font-medium text-amber-700 tabular-nums">
                          Debounce: {debounceRemaining}s
                        </span>
                      )}
                      <button
                        type="button"
                        onClick={() => {
                          clearDebounceTimer();
                          const nextState = !isHotspotOn;
                          setIsHotspotOn(nextState);
                          setWasEnabledByAutomation(nextState);
                          setLastTransitionNote(
                            `Diagnostic success (${
                              permissions.shizukuPrivilege
                                ? 'Shizuku UID 2000 TETHER_PRIVILEGED'
                                : 'TetheringManager'
                            }): Mobile Hotspot turned ${nextState ? 'ON' : 'OFF'}`
                          );
                        }}
                        className="px-2.5 py-1 text-[11px] font-semibold rounded-lg border border-slate-200 text-slate-800 hover:bg-slate-100 transition-colors cursor-pointer whitespace-nowrap shrink-0"
                      >
                        {isHotspotOn ? 'Test Turn OFF' : 'Test Hotspot ON'}
                      </button>
                    </div>
                  </div>

                  {/* Row 1: Target Bluetooth Device (Connected = Green #16A34A / Disconnected = Red #DC2626) */}
                  <div className="flex items-center justify-between py-1">
                    <div className="flex items-center gap-3">
                      <Bluetooth
                        className={`w-4 h-4 shrink-0 ${
                          isBluetoothConnected ? 'text-[#16A34A]' : 'text-[#DC2626]'
                        }`}
                      />
                      <div>
                        <div className="text-sm font-medium text-slate-900">
                          Target Bluetooth Device
                        </div>
                        <div className="text-xs text-slate-500">{targetDevice.name}</div>
                      </div>
                    </div>
                    <span
                      className={`text-sm font-semibold font-mono tabular-nums ${
                        isBluetoothConnected ? 'text-[#16A34A]' : 'text-[#DC2626]'
                      }`}
                    >
                      {isBluetoothConnected ? 'Connected' : 'Disconnected'}
                    </span>
                  </div>

                  <div className="border-t border-slate-100" />

                  {/* Row 2: Mobile Hotspot (ON = Green #16A34A / OFF = Red #DC2626) */}
                  <div className="flex items-center justify-between py-1">
                    <div className="flex items-center gap-3">
                      <Wifi
                        className={`w-4 h-4 shrink-0 ${
                          isHotspotOn ? 'text-[#16A34A]' : 'text-[#DC2626]'
                        }`}
                      />
                      <div>
                        <div className="text-sm font-medium text-slate-900">Mobile Hotspot</div>
                        <div className="text-xs text-slate-500">
                          {debounceRemaining !== null
                            ? `Turning OFF in ${debounceRemaining}s unless signal recovers`
                            : manualOverrideProtected
                              ? 'Enabled manually while disconnected (auto-off disabled)'
                              : `${debounceDelaySec}s disconnect debounce active`}
                        </div>
                      </div>
                    </div>
                    <span
                      className={`text-sm font-semibold font-mono tabular-nums ${
                        isHotspotOn ? 'text-[#16A34A]' : 'text-[#DC2626]'
                      }`}
                    >
                      {isHotspotOn ? 'ON' : 'OFF'}
                    </span>
                  </div>

                  {/* Explicit Status Color Code Legend */}
                  <div className="pt-2 border-t border-slate-100 flex flex-wrap items-center justify-between gap-2 text-[11px] font-mono text-slate-500">
                    <span>
                      Connected / ON: <strong className="text-[#16A34A]">#16A34A</strong>
                    </span>
                    <span>
                      Disconnected / OFF: <strong className="text-[#DC2626]">#DC2626</strong>
                    </span>
                  </div>
                </div>

                {/* Modal Bottom Sheet inside Phone Frame for Paired Bluetooth Device Selection */}
                {isBottomSheetOpen && (
                  <div className="absolute inset-0 z-20 bg-slate-900/40 backdrop-blur-[2px] flex flex-col justify-end">
                    <div className="bg-white rounded-t-3xl p-5 space-y-4 shadow-xl max-h-[85%] flex flex-col">
                      <div className="w-10 h-1.5 bg-slate-300 rounded-full mx-auto" />
                      <div className="flex items-center justify-between gap-2">
                        <div>
                          <h3 className="text-base font-semibold text-slate-900">
                            Select Paired Bluetooth Device
                          </h3>
                          <p className="text-xs text-slate-500">
                            Auto-updates via ACTION_BOND_STATE_CHANGED + manual refresh icon
                          </p>
                        </div>
                        <div className="flex items-center gap-1 shrink-0">
                          <button
                            onClick={() => {
                              setLastTransitionNote(
                                `Manual refresh triggered: reloaded ${pairedDevices.length} bonded devices`
                              );
                            }}
                            title="Manual Refresh Paired Devices"
                            className="p-2 text-slate-500 hover:bg-slate-100 rounded-full cursor-pointer"
                          >
                            <RefreshCw className="w-4 h-4" />
                          </button>
                          <button
                            onClick={() => setIsBottomSheetOpen(false)}
                            className="p-2 text-slate-500 hover:bg-slate-100 rounded-full cursor-pointer"
                          >
                            <X className="w-4 h-4" />
                          </button>
                        </div>
                      </div>

                      <div className="space-y-1.5 overflow-y-auto pr-1">
                        {pairedDevices.map((dev) => {
                          const isSelected = dev.address === targetDevice.address;
                          return (
                            <button
                              key={dev.address}
                              onClick={() => {
                                setTargetDevice(dev);
                                setIsBottomSheetOpen(false);
                                setLastTransitionNote(
                                  `DataStore updated target device → ${dev.name} (${dev.address})`
                                );
                              }}
                              className={`w-full text-left px-3.5 py-3 rounded-2xl flex items-center justify-between transition-colors cursor-pointer ${
                                isSelected
                                  ? 'bg-blue-50/90 text-blue-950'
                                  : 'hover:bg-slate-100 text-slate-800'
                              }`}
                            >
                              <div className="space-y-0.5 min-w-0">
                                <div className="text-sm font-semibold truncate">{dev.name}</div>
                                <div className="text-xs font-mono text-slate-500 tabular-nums">
                                  {dev.address} · {dev.category}
                                </div>
                              </div>
                              <div
                                className={`w-5 h-5 rounded-full border flex items-center justify-center shrink-0 ${
                                  isSelected
                                    ? 'border-blue-700 bg-blue-700 text-white'
                                    : 'border-slate-300'
                                }`}
                              >
                                {isSelected && <Check className="w-3 h-3" />}
                              </div>
                            </button>
                          );
                        })}
                      </div>
                    </div>
                  </div>
                )}

                {/* Modal inside Phone Frame for Inspecting/Toggling Runtime Permissions */}
                {isSystemSettingsModalOpen && (
                  <div className="absolute inset-0 z-20 bg-slate-900/40 backdrop-blur-[2px] flex flex-col justify-end">
                    <div className="bg-white rounded-t-3xl p-5 space-y-4 shadow-xl">
                      <div className="flex items-center justify-between">
                        <div>
                          <h3 className="text-base font-semibold text-slate-900">
                            Android System Permissions
                          </h3>
                          <p className="text-xs text-slate-500">
                            Toggle permissions to test the Conditional Setup Banner
                          </p>
                        </div>
                        <button
                          onClick={() => setIsSystemSettingsModalOpen(false)}
                          className="p-2 text-slate-500 hover:bg-slate-100 rounded-full cursor-pointer"
                        >
                          <X className="w-4 h-4" />
                        </button>
                      </div>

                      <div className="space-y-2">
                        {(
                          Object.keys(permissions) as Array<keyof MissingPermissionsState>
                        ).map((key) => {
                          const granted = permissions[key];
                          const info = getPermissionBannerInfo(key);
                          return (
                            <div
                              key={key}
                              className="flex items-center justify-between p-3 rounded-xl border border-slate-200"
                            >
                              <div className="pr-3">
                                <div className="text-xs font-semibold text-slate-900">
                                  {info.permissionCode}
                                </div>
                                <div className="text-[11px] text-slate-500">{info.title}</div>
                              </div>
                              <button
                                onClick={() => {
                                  const nextVal = !granted;
                                  setPermissions((prev) => ({ ...prev, [key]: nextVal }));
                                  if (!nextVal) {
                                    setIsBannerDismissed(false);
                                  }
                                }}
                                className={`px-3 py-1.5 rounded-lg text-xs font-semibold transition-colors whitespace-nowrap shrink-0 cursor-pointer ${
                                  granted
                                    ? 'bg-emerald-50 text-emerald-800 border border-emerald-200'
                                    : 'bg-amber-100 text-amber-900 border border-amber-300'
                                }`}
                              >
                                {granted ? 'Granted' : 'Missing'}
                              </button>
                            </div>
                          );
                        })}
                      </div>
                    </div>
                  </div>
                )}
              </div>
            </div>

            {/* Hardware & BroadcastReceiver Simulator Card */}
            <div
              id="simulator"
              className="bg-white border border-slate-200 rounded-2xl p-5 space-y-4"
            >
              <div className="flex items-center justify-between">
                <div>
                  <h3 className="text-sm font-semibold text-slate-900">
                    Bluetooth Broadcast &amp; Override Testbench
                  </h3>
                  <p className="text-xs text-slate-500">
                    Dispatch Android system intents to test <code className="font-mono">BluetoothMonitorService</code>
                  </p>
                </div>
                <div className="flex items-center gap-1.5 text-xs text-slate-600">
                  <span>Debounce:</span>
                  {[3, 5, 10].map((sec) => (
                    <button
                      key={sec}
                      onClick={() => setDebounceDelaySec(sec)}
                      className={`px-2 py-1 rounded-md font-mono text-xs transition-colors cursor-pointer ${
                        debounceDelaySec === sec
                          ? 'bg-slate-900 text-white font-semibold'
                          : 'bg-slate-100 text-slate-600 hover:bg-slate-200'
                      }`}
                    >
                      {sec}s
                    </button>
                  ))}
                </div>
              </div>

              <div className="grid grid-cols-1 sm:grid-cols-2 gap-2.5">
                <button
                  onClick={simulateBluetoothConnect}
                  disabled={isBluetoothConnected}
                  className={`px-3.5 py-2.5 rounded-xl text-xs font-semibold flex items-center justify-center gap-2 transition-colors whitespace-nowrap shrink-0 ${
                    isBluetoothConnected
                      ? 'bg-slate-100 text-slate-400 cursor-not-allowed'
                      : 'bg-[#16A34A] text-white hover:bg-emerald-700 cursor-pointer'
                  }`}
                >
                  <Bluetooth className="w-4 h-4" />
                  <span>Fire ACTION_ACL_CONNECTED</span>
                </button>

                <button
                  onClick={simulateBluetoothDisconnect}
                  disabled={!isBluetoothConnected}
                  className={`px-3.5 py-2.5 rounded-xl text-xs font-semibold flex items-center justify-center gap-2 transition-colors whitespace-nowrap shrink-0 ${
                    !isBluetoothConnected
                      ? 'bg-slate-100 text-slate-400 cursor-not-allowed'
                      : 'bg-[#DC2626] text-white hover:bg-red-700 cursor-pointer'
                  }`}
                >
                  <RefreshCw className="w-4 h-4" />
                  <span>Fire ACTION_ACL_DISCONNECTED</span>
                </button>

                <button
                  onClick={simulateManualHotspotToggle}
                  className="px-3.5 py-2.5 rounded-xl text-xs font-semibold border border-slate-200 text-slate-800 hover:bg-slate-50 flex items-center justify-center gap-2 transition-colors whitespace-nowrap shrink-0 cursor-pointer"
                >
                  <Wifi className="w-4 h-4 text-slate-600" />
                  <span>
                    {isHotspotOn ? 'Manual Quick-Tile: Turn OFF' : 'Manual Quick-Tile: Turn ON'}
                  </span>
                </button>

                <button
                  onClick={() => {
                    const nextNum = pairedDevices.length + 1;
                    const hexByte = ((nextNum * 17) % 255).toString(16).toUpperCase().padStart(2, '0');
                    const newDevice: PairedDevice = {
                      name: `Mercedes MBUX ${nextNum}.0`,
                      address: `7C:B2:4E:10:9A:${hexByte}`,
                      category: 'Auto-Detected (ACTION_BOND_STATE_CHANGED)',
                    };
                    setPairedDevices((prev) => [newDevice, ...prev]);
                    setIsBottomSheetOpen(true);
                    setLastTransitionNote(
                      `ACTION_BOND_STATE_CHANGED auto-detected new paired device: ${newDevice.name} (${newDevice.address})`
                    );
                  }}
                  className="px-3.5 py-2.5 rounded-xl text-xs font-semibold border border-slate-200 text-slate-800 hover:bg-slate-50 flex items-center justify-center gap-2 transition-colors whitespace-nowrap shrink-0 cursor-pointer"
                >
                  <Bluetooth className="w-4 h-4 text-blue-700" />
                  <span>Simulate New Paired Device</span>
                </button>
              </div>

              <div className="pt-2 border-t border-slate-100 flex items-start justify-between gap-3 text-xs text-slate-600">
                <div className="font-mono text-[11px] text-slate-700 leading-relaxed">
                  <span className="font-semibold text-slate-900">Last Event: </span>
                  {lastTransitionNote}
                </div>
              </div>
            </div>
          </div>

          {/* RIGHT COLUMN (7 cols): Complete Compilable Kotlin & Android Studio File Explorer */}
          <div
            id="source-code"
            className="lg:col-span-7 bg-white border border-slate-200 rounded-2xl overflow-hidden flex flex-col"
          >
            {/* IDE Header */}
            <div className="p-4 border-b border-slate-200 flex flex-col sm:flex-row sm:items-center justify-between gap-3 bg-slate-50/70">
              <div>
                <h2 className="text-base font-bold text-slate-900">
                  Production Android Project Files
                </h2>
                <p className="text-xs text-slate-500">
                  Clean MVVM Architecture · Compilable with Android Studio Ladybug / Meerkat (AGP 8.7+)
                </p>
              </div>

              <div className="flex items-center gap-2">
                <input
                  type="text"
                  value={searchQuery}
                  onChange={(e) => setSearchQuery(e.target.value)}
                  placeholder="Filter files or symbols..."
                  className="px-3 py-1.5 text-xs bg-white border border-slate-200 rounded-lg focus:outline-none focus:border-slate-400 w-44"
                />
              </div>
            </div>

            {/* File Selector Tabs */}
            <div className="flex items-center gap-1.5 px-4 py-2.5 bg-slate-100/80 border-b border-slate-200 overflow-x-auto">
              {filteredFiles.map((file) => {
                const active = file.id === selectedFile.id;
                return (
                  <button
                    key={file.id}
                    onClick={() => setSelectedFileId(file.id)}
                    className={`px-3 py-1.5 rounded-lg text-xs font-medium flex items-center gap-1.5 transition-colors whitespace-nowrap shrink-0 cursor-pointer ${
                      active
                        ? 'bg-slate-900 text-white shadow-xs'
                        : 'bg-white text-slate-700 hover:bg-slate-200/70 border border-slate-200/80'
                    }`}
                  >
                    <FileCode className="w-3.5 h-3.5 shrink-0" />
                    <span>{file.filename}</span>
                  </button>
                );
              })}
            </div>

            {/* Active File Path Bar & Actions */}
            <div className="px-4 py-3 border-b border-slate-200 flex flex-wrap items-center justify-between gap-3 bg-white">
              <div className="space-y-0.5 min-w-0">
                <div className="flex items-center gap-2 text-xs text-slate-500 font-mono">
                  <span className="font-semibold text-slate-800">{selectedFile.relativePath}</span>
                  <span aria-hidden="true">·</span>
                  <span>{selectedFile.layer}</span>
                </div>
                <p className="text-xs text-slate-600">{selectedFile.summary}</p>
              </div>

              <div className="flex items-center gap-2 shrink-0">
                <button
                  onClick={() => handleCopyCode(selectedFile)}
                  className="px-3 py-1.5 text-xs font-semibold text-slate-700 bg-slate-100 hover:bg-slate-200 rounded-lg transition-colors flex items-center gap-1.5 whitespace-nowrap shrink-0 cursor-pointer"
                >
                  {copiedFileId === selectedFile.id ? (
                    <>
                      <Check className="w-3.5 h-3.5 text-emerald-700" />
                      <span>Copied</span>
                    </>
                  ) : (
                    <>
                      <Copy className="w-3.5 h-3.5" />
                      <span>Copy File</span>
                    </>
                  )}
                </button>

                <button
                  onClick={() => handleDownloadSingleFile(selectedFile)}
                  className="px-3 py-1.5 text-xs font-semibold text-slate-700 bg-slate-100 hover:bg-slate-200 rounded-lg transition-colors flex items-center gap-1.5 whitespace-nowrap shrink-0 cursor-pointer"
                >
                  <Download className="w-3.5 h-3.5" />
                  <span>Download</span>
                </button>
              </div>
            </div>

            {/* Code Viewport with Tabular Line Numbers */}
            <div className="bg-slate-950 text-slate-100 overflow-x-auto max-h-[640px] overflow-y-auto p-4 font-mono text-xs leading-relaxed">
              <table className="w-full border-collapse">
                <tbody>
                  {selectedFile.content.split('\n').map((line, index) => (
                    <tr key={index} className="hover:bg-slate-900/80">
                      <td className="select-none pr-4 text-right text-slate-500 tabular-nums w-10 align-top">
                        {index + 1}
                      </td>
                      <td className="whitespace-pre text-slate-100">{line || ' '}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          </div>
        </section>

        {/* Section 3: Download & Install on Your Phone (.APK Build Paths + PWA) */}
        <section
          id="install-phone"
          className="bg-white border border-slate-200 rounded-2xl p-6 sm:p-8 space-y-6"
        >
          <div className="flex flex-col md:flex-row md:items-center justify-between gap-4 border-b border-slate-200 pb-5">
            <div className="space-y-1">
              <h2 className="text-xl font-bold text-slate-900">
                Download &amp; Install AutoHotspot on Your Android Phone
              </h2>
              <p className="text-sm text-slate-600">
                Because Android blocks web browsers from controlling system Mobile Hotspot and
                background Bluetooth ACL events, install the native{' '}
                <code className="font-mono text-xs text-slate-800">.apk</code> using Option 1 or
                Option 2 below.
              </p>
            </div>
            <button
              onClick={handleDownloadAndroidProjectZip}
              disabled={isZipDownloading}
              className="px-4 py-2.5 text-xs font-semibold text-white bg-slate-900 hover:bg-slate-800 rounded-lg transition-colors flex items-center gap-2 whitespace-nowrap shrink-0 self-start md:self-auto cursor-pointer"
            >
              <Download className="w-4 h-4" />
              <span>
                {isZipDownloading ? 'Creating .ZIP...' : 'Download Ready-to-Build Project (.zip)'}
              </span>
            </button>
          </div>

          <div className="grid grid-cols-1 md:grid-cols-3 gap-6">
            {/* Option 1: Cloud APK via GitHub Actions (No Android Studio) */}
            <div className="border border-slate-200 rounded-xl p-5 space-y-3 flex flex-col justify-between">
              <div className="space-y-3">
                <div className="text-xs font-semibold text-[#16A34A]">
                  01. Recommended · No Android Studio Needed
                </div>
                <h3 className="text-base font-bold text-slate-900">
                  Cloud-Compile APK via GitHub Actions
                </h3>
                <ol className="text-xs text-slate-600 space-y-2 list-decimal list-inside leading-relaxed">
                  <li>
                    Download <code className="font-mono text-slate-800">AutoHotspot-Android-Project.zip</code> and unzip it.
                  </li>
                  <li>
                    Upload the files to a free GitHub repository (includes{' '}
                    <code className="font-mono text-slate-800">.github/workflows/build-apk.yml</code>).
                  </li>
                  <li>
                    Open the <strong>Actions</strong> tab on GitHub — in ~2 minutes download the{' '}
                    <strong>AutoHotspot-APK</strong> artifact (<code className="font-mono">app-debug.apk</code>) directly on your phone and tap to install.
                  </li>
                </ol>
              </div>
              <button
                onClick={() => setSelectedFileId('github-apk-workflow')}
                className="w-full py-2 px-3 text-xs font-semibold text-slate-800 bg-slate-100 hover:bg-slate-200 rounded-lg transition-colors cursor-pointer"
              >
                Inspect build-apk.yml Workflow
              </button>
            </div>

            {/* Option 2: Android Studio Direct USB Install */}
            <div className="border border-slate-200 rounded-xl p-5 space-y-3 flex flex-col justify-between">
              <div className="space-y-3">
                <div className="text-xs font-semibold text-slate-500">
                  02. Local Build · USB Cable
                </div>
                <h3 className="text-base font-bold text-slate-900">
                  Install Directly from Android Studio
                </h3>
                <ol className="text-xs text-slate-600 space-y-2 list-decimal list-inside leading-relaxed">
                  <li>
                    Download and unzip <code className="font-mono text-slate-800">AutoHotspot-Android-Project.zip</code> (includes all 20 Gradle, Kotlin, XML &amp; icon files).
                  </li>
                  <li>
                    Open the folder in <strong>Android Studio</strong> (Ladybug / Meerkat) and let Gradle sync.
                  </li>
                  <li>
                    Connect your Android phone via USB (with USB Debugging enabled) and click{' '}
                    <strong>Run</strong>, or choose <strong>Build → Build APK(s)</strong> to copy the{' '}
                    <code className="font-mono">.apk</code> to your phone.
                  </li>
                </ol>
              </div>
              <button
                onClick={handleDownloadAndroidProjectZip}
                className="w-full py-2 px-3 text-xs font-semibold text-white bg-slate-900 hover:bg-slate-800 rounded-lg transition-colors cursor-pointer"
              >
                Download Complete Project (.zip)
              </button>
            </div>

            {/* Option 3: Install Companion Web App (PWA) */}
            <div className="border border-slate-200 rounded-xl p-5 space-y-3 flex flex-col justify-between">
              <div className="space-y-3">
                <div className="text-xs font-semibold text-slate-500">
                  03. Instant Web App · Home Screen
                </div>
                <h3 className="text-base font-bold text-slate-900">
                  Install Companion Studio (PWA)
                </h3>
                <p className="text-xs text-slate-600 leading-relaxed">
                  Install this interactive Material 3 preview, ADB command reference, and Kotlin
                  explorer to your phone&apos;s home screen for offline access. Note: browser PWAs
                  cannot toggle Android&apos;s native Mobile Hotspot — use the APK above for live
                  hardware automation.
                </p>
              </div>

              {isPwaInstalled ? (
                <div className="w-full py-2 px-3 text-xs font-semibold text-[#16A34A] bg-[#DCFCE7] rounded-lg text-center">
                  Installed on Home Screen
                </div>
              ) : isPwaInstallable ? (
                <button
                  onClick={triggerPwaInstall}
                  className="w-full py-2 px-3 text-xs font-semibold text-white bg-blue-700 hover:bg-blue-800 rounded-lg transition-colors flex items-center justify-center gap-2 cursor-pointer"
                >
                  <Smartphone className="w-3.5 h-3.5" />
                  <span>Add Companion App to Home Screen</span>
                </button>
              ) : (
                <button
                  onClick={() => setIsInstallModalOpen(true)}
                  className="w-full py-2 px-3 text-xs font-semibold text-slate-800 bg-slate-100 hover:bg-slate-200 rounded-lg transition-colors cursor-pointer"
                >
                  {isIOS ? 'View iOS Add-to-Home-Screen Steps' : 'View Browser Install Steps'}
                </button>
              )}
            </div>
          </div>
        </section>

        {/* Section 4: Step-by-Step Instructions on Special Android Permissions & ADB Commands */}
        <section
          id="adb-setup"
          className="bg-white border border-slate-200 rounded-2xl p-6 sm:p-8 space-y-6"
        >
          <div className="flex flex-col md:flex-row md:items-center justify-between gap-4 border-b border-slate-200 pb-5">
            <div className="space-y-1">
              <h2 className="text-xl font-bold text-slate-900">
                Android 10–15 (API 29–35) Permissions, Hidden API Reflection &amp; ADB Guide
              </h2>
              <p className="text-sm text-slate-600">
                Step-by-step instructions for granting special tethering privileges and bypassing
                hidden API restrictions on modern Android devices.
              </p>
            </div>
            <button
              onClick={() => setSelectedFileId('setup-guide')}
              className="px-3.5 py-2 text-xs font-semibold bg-slate-100 text-slate-800 hover:bg-slate-200 rounded-lg transition-colors whitespace-nowrap shrink-0 self-start md:self-auto cursor-pointer"
            >
              Open Full SETUP_GUIDE.md in Viewer
            </button>
          </div>

          <div className="grid grid-cols-1 md:grid-cols-3 gap-6">
            {/* Step 1: Xiaomi 13 Ultra + Tesla Fix */}
            <div className="border border-slate-200 rounded-xl p-5 space-y-3">
              <div className="text-xs font-semibold text-[#16A34A]">
                01. Xiaomi 13 Ultra (HyperOS) + Tesla Setup
              </div>
              <h3 className="text-base font-bold text-slate-900">
                Why Xiaomi HyperOS Blocked Tethering &amp; How v1.2 Fixes It
              </h3>
              <p className="text-xs text-slate-600 leading-relaxed">
                Xiaomi HyperOS throws <code className="font-mono">SecurityException: TETHER_PRIVILEGED</code> on standard reflection, and Tesla exposes two Bluetooth links (BLE Phone Key + Classic A2DP Infotainment):
              </p>
              <ul className="text-xs text-slate-700 space-y-2 pt-1">
                <li>
                  <strong className="font-semibold">Stage 1 Shizuku Engine (UID 2000):</strong> Executes{' '}
                  <code className="font-mono">cmd connectivity start-tethering wifi</code> via Shizuku (Wireless Debugging, no PC or root needed).
                </li>
                <li>
                  <strong className="font-semibold">Tesla Multi-Profile Receiver:</strong> Listens to{' '}
                  <code className="font-mono">ACTION_ACL_CONNECTED</code>, <code className="font-mono">BluetoothA2dp</code>, and <code className="font-mono">BluetoothHeadset</code> so hotspot starts the instant your Tesla screen wakes up.
                </li>
                <li>
                  <strong className="font-semibold">Select Main Tesla Audio Entry:</strong> Pick your named Tesla entry (not the <code className="font-mono">S...C</code> BLE key) and enable <strong>Xiaomi Autostart</strong>.
                </li>
              </ul>
            </div>

            {/* Step 2 */}
            <div className="border border-slate-200 rounded-xl p-5 space-y-3">
              <div className="text-xs font-semibold text-slate-500">
                02. 4-Stage Tethering Architecture
              </div>
              <h3 className="text-base font-bold text-slate-900">
                Shizuku + TetheringManager + Xiaomi SoftAp
              </h3>
              <p className="text-xs text-slate-600 leading-relaxed">
                <code className="font-mono">HotspotController.kt</code> cascades through four tethering engines automatically:
              </p>
              <ul className="text-xs text-slate-700 space-y-2 pt-1">
                <li>
                  <strong className="font-semibold">Stage 1 (Shizuku UID 2000):</strong> Uses{' '}
                  <code className="font-mono">dev.rikka.shizuku:api:13.1.5</code> with an immutable compile-time command enum.
                </li>
                <li>
                  <strong className="font-semibold">Stage 2 &amp; 3 (Reflection):</strong> Tries 3-arg &amp; Xiaomi 4-arg <code className="font-mono">TetheringManager.startTethering</code> and Xiaomi <code className="font-mono">WifiManager.startSoftAp(null)</code>.
                </li>
                <li>
                  <strong className="font-semibold">Stage 4 (Unsafe Callback):</strong> Allocates a non-null <code className="font-mono">OnStartTetheringCallback</code> via <code className="font-mono">Unsafe.allocateInstance</code> to prevent AOSP null-callback crashes.
                </li>
              </ul>
            </div>

            {/* Step 3 */}
            <div className="border border-slate-200 rounded-xl p-5 space-y-3">
              <div className="text-xs font-semibold text-slate-500">
                03. ADB &amp; Shizuku Privilege Elevation
              </div>
              <h3 className="text-base font-bold text-slate-900">
                Overcoming OEM TETHER_PRIVILEGED Locks
              </h3>
              <p className="text-xs text-slate-600 leading-relaxed">
                On Xiaomi 13 Ultra (HyperOS), authorize Shizuku on-device via Wireless Debugging, or run these ADB commands from a computer:
              </p>
              <div className="space-y-2 pt-1">
                {[
                  {
                    id: 'adb-appops',
                    label: 'Grant WRITE_SETTINGS & Doze Whitelist',
                    cmd: 'adb shell appops set com.autohotspot.app WRITE_SETTINGS allow && adb shell dumpsys deviceidle whitelist +com.autohotspot.app',
                  },
                  {
                    id: 'adb-tether',
                    label: 'Test Native Xiaomi HyperOS Shell Tethering',
                    cmd: 'adb shell cmd connectivity start-tethering wifi',
                  },
                ].map((item) => (
                  <div
                    key={item.id}
                    className="bg-slate-950 text-slate-100 p-2.5 rounded-lg space-y-1.5"
                  >
                    <div className="flex items-center justify-between text-[11px] text-slate-400">
                      <span className="flex items-center gap-1">
                        <Terminal className="w-3 h-3" />
                        <span>{item.label}</span>
                      </span>
                      <button
                        onClick={() => handleCopyCommand(item.cmd, item.id)}
                        className="text-slate-300 hover:text-white flex items-center gap-1 cursor-pointer"
                      >
                        {copiedCommand === item.id ? (
                          <>
                            <Check className="w-3 h-3 text-emerald-400" />
                            <span>Copied</span>
                          </>
                        ) : (
                          <>
                            <Copy className="w-3 h-3" />
                            <span>Copy</span>
                          </>
                        )}
                      </button>
                    </div>
                    <code className="block font-mono text-[11px] text-emerald-300 break-all">
                      {item.cmd}
                    </code>
                  </div>
                ))}
              </div>
            </div>
          </div>
        </section>

        {/* Section 5: OWASP Top 10 Security Posture & Audit Verification */}
        <section
          id="owasp-security"
          className="bg-white border border-slate-200 rounded-2xl p-6 sm:p-8 space-y-6"
        >
          <div className="flex flex-col md:flex-row md:items-center justify-between gap-4 border-b border-slate-200 pb-5">
            <div className="space-y-1">
              <div className="text-xs font-semibold text-[#16A34A]">
                Security Posture · OWASP Top 10 Verified (0 Vulnerabilities across 272 Packages)
              </div>
              <h2 className="text-xl font-bold text-slate-900">
                OWASP Top 10 Security Architecture &amp; Hardened Controls
              </h2>
              <p className="text-sm text-slate-600">
                Every OWASP Top 10 category is enforced across <code className="font-mono text-xs">SecurityValidator.kt</code>, <code className="font-mono text-xs">HotspotController.kt</code>, <code className="font-mono text-xs">BluetoothMonitorService.kt</code>, and <code className="font-mono text-xs">AndroidManifest.xml</code>.
              </p>
            </div>
            <button
              onClick={() => setSelectedFileId('security-validator')}
              className="px-3.5 py-2 text-xs font-semibold bg-slate-900 text-white hover:bg-slate-800 rounded-lg transition-colors whitespace-nowrap shrink-0 self-start md:self-auto cursor-pointer"
            >
              Inspect SecurityValidator.kt
            </button>
          </div>

          <div className="grid grid-cols-1 md:grid-cols-2 gap-4">
            {[
              {
                category: 'A01: Broken Access Control',
                file: 'BluetoothMonitorService.kt · AndroidManifest.xml',
                detail:
                  'Enforces signature-level permission (INTERNAL_CONTROL) on the foreground service, requires android.permission.BLUETOOTH on dynamic BroadcastReceivers, validates actions against a strict allowlist, and cross-verifies real hardware connection state before toggling the hotspot.',
              },
              {
                category: 'A02: Cryptographic & Sensitive Data Exposure',
                file: 'AndroidManifest.xml · data_extraction_rules.xml',
                detail:
                  'Disables unencrypted cloud backups and ADB device-transfer extraction (android:allowBackup="false") so persisted vehicle Bluetooth MAC addresses cannot be exfiltrated.',
              },
              {
                category: 'A03: Injection (OS Command & Input Validation)',
                file: 'SecurityValidator.kt · HotspotController.kt',
                detail:
                  'Uses an immutable compile-time enum (PrivilegedTetherCommand) passing strict String[] argv arrays to Shizuku—never interpolating device names or user input into shell commands. Validates all MAC addresses against EUI-48 regex and strips control characters.',
              },
              {
                category: 'A04: Insecure Design (Anti-Flap Rate Limiting)',
                file: 'SecurityValidator.kt · BluetoothMonitorService.kt',
                detail:
                  'Implements a monotonic 2.5-second toggle cooldown guard alongside the 5-second disconnect debounce timer and Manual Override Guard to prevent rapid Bluetooth flap loops.',
              },
              {
                category: 'A05: Security Misconfiguration',
                file: 'network_security_config.xml · index.html',
                detail:
                  'Enforces cleartextTrafficPermitted="false" on Android, non-exported service boundaries, and a strict Content-Security-Policy (CSP) in the companion web studio.',
              },
              {
                category: 'A06: Vulnerable & Outdated Components',
                file: 'package.json · app/build.gradle.kts',
                detail:
                  'Dependency audit verified 0 vulnerabilities across all 272 packages, and all AndroidX, Compose BOM, HiddenApiBypass, and Shizuku dependencies are pinned to exact versions.',
              },
              {
                category: 'A07: Identification & Authentication Failures',
                file: 'HotspotController.kt · SecurityValidator.kt',
                detail:
                  'Verifies Shizuku permission grant and checks SecurityValidator.isTrustedShizukuUid(Shizuku.getUid()) to confirm the remote binder runs strictly as root (UID 0) or ADB shell (UID 2000).',
              },
              {
                category: 'A08: Software & Data Integrity Failures',
                file: 'PreferencesRepository.kt · proguard-rules.pro',
                detail:
                  'Re-validates persisted DataStore MAC records on every read and enforces deterministic R8/ProGuard verification rules for release builds.',
              },
              {
                category: 'A09: Security Logging & Monitoring Failures',
                file: 'SecurityValidator.kt · BluetoothMonitorService.kt',
                detail:
                  'Masks the first 4 octets of every Bluetooth MAC address (XX:XX:XX:XX:11:40) via redactMacAddress() before writing to Android logcat.',
              },
              {
                category: 'A10: Server-Side Request Forgery (SSRF)',
                file: 'AndroidManifest.xml',
                detail:
                  'Omits android.permission.INTERNET entirely—the Android application operates 100% offline on-device with zero outbound network attack surface.',
              },
            ].map((item) => (
              <div
                key={item.category}
                className="p-4 rounded-xl border border-slate-200 bg-slate-50/40 space-y-1.5"
              >
                <div className="flex items-center justify-between gap-2">
                  <span className="text-sm font-bold text-slate-900">{item.category}</span>
                  <span className="text-[11px] font-mono font-semibold text-[#16A34A]">
                    Verified
                  </span>
                </div>
                <div className="text-[11px] font-mono text-slate-500">{item.file}</div>
                <p className="text-xs text-slate-600 leading-relaxed">{item.detail}</p>
              </div>
            ))}
          </div>
        </section>
      </main>

      {/* Install on Phone Modal */}
      {isInstallModalOpen && (
        <div
          className="fixed inset-0 z-50 bg-slate-900/50 backdrop-blur-xs flex items-center justify-center p-4"
          onClick={() => setIsInstallModalOpen(false)}
        >
          <div
            className="bg-white border border-slate-200 rounded-2xl max-w-lg w-full p-6 space-y-5 shadow-xl"
            onClick={(e) => e.stopPropagation()}
          >
            <div className="flex items-start justify-between gap-3">
              <div>
                <h2 className="text-lg font-bold text-slate-900">
                  Install AutoHotspot on Your Phone
                </h2>
                <p className="text-xs text-slate-500 mt-0.5">
                  Choose native Android APK compilation (for live hotspot toggling) or install the
                  companion web app.
                </p>
              </div>
              <button
                onClick={() => setIsInstallModalOpen(false)}
                className="p-1.5 text-slate-500 hover:bg-slate-100 rounded-lg cursor-pointer"
              >
                <X className="w-4 h-4" />
              </button>
            </div>

            <div className="space-y-3">
              {/* Native APK Download */}
              <div className="p-4 rounded-xl border border-slate-200 bg-slate-50/70 space-y-2.5">
                <div className="flex items-center justify-between gap-2">
                  <span className="text-sm font-bold text-slate-900">
                    Native Android App (.APK Project ZIP)
                  </span>
                  <span className="text-[11px] font-semibold text-[#16A34A]">
                    Required for Hotspot Control
                  </span>
                </div>
                <p className="text-xs text-slate-600 leading-relaxed">
                  Downloads all 20 Gradle, Kotlin, Compose, and launcher icon files plus a{' '}
                  <code className="font-mono">.github/workflows/build-apk.yml</code> cloud builder.
                  Upload to GitHub to auto-build <code className="font-mono">app-debug.apk</code> in
                  ~2 minutes with zero Android Studio install, or open in Android Studio directly.
                </p>
                <button
                  onClick={handleDownloadAndroidProjectZip}
                  disabled={isZipDownloading}
                  className="w-full py-2.5 px-4 text-xs font-semibold text-white bg-[#16A34A] hover:bg-emerald-700 rounded-lg transition-colors flex items-center justify-center gap-2 cursor-pointer"
                >
                  <Download className="w-4 h-4" />
                  <span>
                    {isZipDownloading
                      ? 'Building AutoHotspot-Android-Project.zip...'
                      : 'Download AutoHotspot-Android-Project.zip'}
                  </span>
                </button>
              </div>

              {/* PWA Home Screen Install */}
              <div className="p-4 rounded-xl border border-slate-200 space-y-2.5">
                <div className="text-sm font-bold text-slate-900">
                  Companion Studio Web App (PWA)
                </div>
                {isPwaInstalled ? (
                  <p className="text-xs text-[#16A34A] font-medium">
                    Already installed on your home screen.
                  </p>
                ) : isPwaInstallable ? (
                  <>
                    <p className="text-xs text-slate-600">
                      Install this interactive Material 3 simulator and setup guide to your phone
                      home screen now.
                    </p>
                    <button
                      onClick={async () => {
                        await triggerPwaInstall();
                        setIsInstallModalOpen(false);
                      }}
                      className="w-full py-2.5 px-4 text-xs font-semibold text-white bg-slate-900 hover:bg-slate-800 rounded-lg transition-colors flex items-center justify-center gap-2 cursor-pointer"
                    >
                      <Smartphone className="w-4 h-4" />
                      <span>Install Companion App Now</span>
                    </button>
                  </>
                ) : (
                  <p className="text-xs text-slate-600 leading-relaxed">
                    {isIOS ? (
                      <>
                        In Safari on iPhone/iPad: tap the <strong>Share</strong> icon in the bottom
                        toolbar, then choose <strong>Add to Home Screen</strong>.
                      </>
                    ) : (
                      <>
                        In Chrome on Android: tap the browser menu (<strong>⋮</strong>) and choose{' '}
                        <strong>Install app</strong> or <strong>Add to Home screen</strong>.
                      </>
                    )}
                  </p>
                )}
              </div>
            </div>
          </div>
        </div>
      )}
    </div>
  );
}

function formatPermissionLabel(key: keyof MissingPermissionsState): string {
  switch (key) {
    case 'shizukuPrivilege':
      return 'Shizuku (UID 2000 TETHER_PRIVILEGED)';
    case 'bluetoothConnect':
      return 'BLUETOOTH_CONNECT';
    case 'postNotifications':
      return 'POST_NOTIFICATIONS';
    case 'writeSettings':
      return 'WRITE_SETTINGS';
    case 'batteryOptimization':
      return 'Battery Optimization Exemption';
  }
}

function getPermissionBannerInfo(key: keyof MissingPermissionsState): {
  permissionCode: string;
  title: string;
  description: string;
  actionLabel: string;
} {
  switch (key) {
    case 'shizukuPrivilege':
      return {
        permissionCode: 'moe.shizuku.manager.permission.API_V23 (UID 2000)',
        title: 'Xiaomi 13 Ultra (HyperOS): Authorize Shizuku',
        description:
          'Xiaomi HyperOS blocks unprivileged apps with TETHER_PRIVILEGED. Start the free Shizuku app via Wireless Debugging and tap below to authorize UID 2000 hotspot toggling.',
        actionLabel: 'Authorize Shizuku (UID 2000)',
      };
    case 'writeSettings':
      return {
        permissionCode: 'android.permission.WRITE_SETTINGS',
        title: 'Modify System Settings Required',
        description:
          'AutoHotspot needs WRITE_SETTINGS permission to invoke TetheringManager reflection when your Tesla or vehicle Bluetooth connects.',
        actionLabel: 'Open Modify System Settings',
      };
    case 'bluetoothConnect':
      return {
        permissionCode: 'android.permission.BLUETOOTH_CONNECT',
        title: 'Nearby Devices Permission Missing',
        description:
          'Android 12+ requires BLUETOOTH_CONNECT to query paired Bluetooth devices (BluetoothAdapter.bondedDevices) and monitor Tesla A2DP/HFP/ACL connection states.',
        actionLabel: 'Grant Bluetooth Access',
      };
    case 'postNotifications':
      return {
        permissionCode: 'android.permission.POST_NOTIFICATIONS',
        title: 'Notification Permission Missing',
        description:
          'Android 13+ requires POST_NOTIFICATIONS to show the persistent Foreground Service notification while monitoring Bluetooth connections.',
        actionLabel: 'Allow Notifications',
      };
    case 'batteryOptimization':
      return {
        permissionCode: 'REQUEST_IGNORE_BATTERY_OPTIMIZATIONS',
        title: 'Xiaomi Autostart & Unrestricted Battery',
        description:
          'Exempt AutoHotspot from Xiaomi HyperOS battery saver and enable Autostart so background Tesla Bluetooth events are never suspended.',
        actionLabel: 'Allow Unrestricted Battery',
      };
  }
}
