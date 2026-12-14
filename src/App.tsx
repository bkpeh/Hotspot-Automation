/**
 * @license
 * SPDX-License-Identifier: Apache-2.0
 */

import React, { useEffect, useRef, useState } from 'react';
import JSZip from 'jszip';
import {
  AlertCircle,
  Bluetooth,
  Check,
  Copy,
  Download,
  FileCode,
  History,
  Power,
  RefreshCw,
  Sliders,
  Smartphone,
  Wifi,
  X,
} from 'lucide-react';
import { ANDROID_PROJECT_FILES, ProjectSourceFile } from './data/androidProjectFiles';
import { usePWAInstall } from './hooks/usePWAInstall';
import { runSelfTestAudit } from './utils/autohotspotChecks';

type AppTab = 'setup' | 'bluetooth' | 'status';
type FsmState = 'IDLE' | 'EXPANDING_QS' | 'FINDING_TILE' | 'TOGGLING' | 'DISMISSING_QS';

interface PairedDevice {
  name: string;
  address: string;
  brandNote: string;
}

interface LogEntry {
  id: string;
  timestamp: string;
  title: string;
  detail: string;
  isError: boolean;
}

interface SetupItemsState {
  bluetoothAndAlerts: boolean;
  builtInEngine: boolean;
  backgroundBattery: boolean;
}

const INITIAL_DEVICES: PairedDevice[] = [
  { name: 'Tesla Model Y / Model 3', address: 'C4:98:5C:3A:11:40', brandNote: 'Vehicle Audio & Hands-Free' },
  { name: 'BMW iDrive 8', address: 'A4:C1:38:9F:22:10', brandNote: 'In-Car Bluetooth' },
  { name: 'Sony XAV-AX6000', address: '58:7A:62:4E:11:09', brandNote: 'Head Unit Receiver' },
  { name: 'Porsche PCM 6.0', address: 'D0:27:88:3C:5A:E1', brandNote: 'Vehicle Multimedia' },
];

function nowTimeStr(): string {
  const d = new Date();
  return d.toTimeString().slice(0, 8);
}

export default function App() {
  // Navigation Page (3 minimalist sections: 1. Setup, 2. Bluetooth, 3. Status & Error Logs)
  const [activeTab, setActiveTab] = useState<AppTab>('setup');

  // Core App State (Auto-Hotspot on Bluetooth is always enabled by default)
  const [pairedDevices, setPairedDevices] = useState<PairedDevice[]>(INITIAL_DEVICES);
  const [targetDevice, setTargetDevice] = useState<PairedDevice>(INITIAL_DEVICES[0]);
  const [isBluetoothConnected, setIsBluetoothConnected] = useState<boolean>(false);
  const [isHotspotOn, setIsHotspotOn] = useState<boolean>(false);
  const [debounceRemaining, setDebounceRemaining] = useState<number | null>(null);
  const [fsmState, setFsmState] = useState<FsmState>('IDLE');
  const [isScreenLockedPreview, setIsScreenLockedPreview] = useState<boolean>(false);

  // 3-Click Setup Checklist State + Zero-Debugging Banking App Guard
  const [setupItems, setSetupItems] = useState<SetupItemsState>({
    bluetoothAndAlerts: true,
    builtInEngine: true,
    backgroundBattery: true,
  });
  const [hasUsageAccess, setHasUsageAccess] = useState<boolean>(true);
  const [watchedBankApps, setWatchedBankApps] = useState<string[]>([
    'com.dbs.sg.dbsmbanking',
    'com.ocbc.mobile',
  ]);
  const [isBankGuardDialogOpen, setIsBankGuardDialogOpen] = useState<boolean>(false);
  const [bankSearchQuery, setBankSearchQuery] = useState<string>('');
  const [activeBankSession, setActiveBankSession] = useState<string | null>(null);
  const [showReenablePrompt, setShowReenablePrompt] = useState<boolean>(false);

  const sampleInstalledApps = [
    { label: 'DBS digibank', pkg: 'com.dbs.sg.dbsmbanking' },
    { label: 'OCBC Digital', pkg: 'com.ocbc.mobile' },
    { label: 'UOB TMRW', pkg: 'com.uob.mightyapp' },
    { label: 'Trust Bank', pkg: 'sg.trustbank.app' },
    { label: 'MariBank', pkg: 'sg.maribank.app' },
    { label: 'Singpass', pkg: 'sg.ndi.sp' },
  ];

  // Activity & Error Logs (Section 3)
  const [logs, setLogs] = useState<LogEntry[]>([
    {
      id: 'init-1',
      timestamp: '09:40:12',
      title: 'HotspotAccessibilityService Ready',
      detail: '5-State Quick Settings FSM active (5s global timeout · 3s tile circuit breaker)',
      isError: false,
    },
    {
      id: 'init-2',
      timestamp: '09:40:05',
      title: 'BluetoothTriggerService Active',
      detail: 'Listening for ACTION_ACL_CONNECTED / ACTION_ACL_DISCONNECTED (C4:98:5C:3A:11:40)',
      isError: false,
    },
  ]);

  // Code Explorer & ZIP Export State
  const [selectedFileId, setSelectedFileId] = useState<string>('hotspot-accessibility-service');
  const [copiedFileId, setCopiedFileId] = useState<string | null>(null);
  const [searchQuery, setSearchQuery] = useState<string>('');
  const [isInstallModalOpen, setIsInstallModalOpen] = useState<boolean>(false);
  const [isZipDownloading, setIsZipDownloading] = useState<boolean>(false);
  const [zipDownloadSuccess, setZipDownloadSuccess] = useState<boolean>(false);

  const { isInstallable: isPwaInstallable, isInstalled: isPwaInstalled, isIOS, install: triggerPwaInstall } =
    usePWAInstall();

  const debounceTimerRef = useRef<number | null>(null);

  const selectedFile: ProjectSourceFile =
    ANDROID_PROJECT_FILES.find((f) => f.id === selectedFileId) || ANDROID_PROJECT_FILES[0];

  const missingCount = Object.values(setupItems).filter((v) => !v).length;
  const errorCount = logs.filter((l) => l.isError).length;

  const appendLog = (title: string, detail: string, isError = false) => {
    setLogs((prev) => [
      {
        id: `${Date.now()}-${Math.random()}`,
        timestamp: nowTimeStr(),
        title,
        detail,
        isError,
      },
      ...prev.slice(0, 24),
    ]);
  };

  const clearDebounce = () => {
    if (debounceTimerRef.current !== null) {
      window.clearInterval(debounceTimerRef.current);
      debounceTimerRef.current = null;
    }
    setDebounceRemaining(null);
  };

  useEffect(() => {
    return () => clearDebounce();
  }, []);

  const runAccessibilityFsmAnimation = (
    targetOn: boolean,
    reasonPrefix: string,
    wasLocked = false
  ) => {
    setFsmState('EXPANDING_QS');
    window.setTimeout(() => setFsmState('FINDING_TILE'), 180);
    window.setTimeout(() => setFsmState('TOGGLING'), 380);
    window.setTimeout(() => {
      setIsHotspotOn(targetOn);
      setFsmState('DISMISSING_QS');
    }, 550);
    window.setTimeout(() => {
      setFsmState('IDLE');
      appendLog(
        targetOn
          ? wasLocked
            ? 'Hotspot ON (Lock Screen → Re-Locked)'
            : 'Hotspot TARGET_ON Complete'
          : wasLocked
            ? 'Hotspot OFF (Lock Screen → Re-Locked)'
            : 'Hotspot TARGET_OFF Complete',
        wasLocked
          ? `${reasonPrefix} · Woke black/locked screen → toggled QS tile → re-locked via GLOBAL_ACTION_LOCK_SCREEN`
          : `${reasonPrefix} · FSM: IDLE → EXPANDING_QS → FINDING_TILE → TOGGLING → DISMISSING_QS → IDLE`,
        false
      );
    }, 850);
  };

  const toggleWatchedBankApp = (pkg: string) => {
    setWatchedBankApps((prev) =>
      prev.includes(pkg) ? prev.filter((p) => p !== pkg) : [...prev, pkg]
    );
  };

  const handlePauseAccessibilityPreview = () => {
    setSetupItems((prev) => ({ ...prev, builtInEngine: false }));
    setActiveBankSession('Banking');
    appendLog(
      'Accessibility Paused (Bank Mode)',
      'Disabled via disableSelf() so banking apps open normally.',
      false
    );
  };

  const handleSimulateBankAppFlow = () => {
    if (!activeBankSession) {
      const picked =
        sampleInstalledApps.find((a) => watchedBankApps.includes(a.pkg)) || sampleInstalledApps[0];
      setActiveBankSession(picked.label);
      setShowReenablePrompt(false);
      setSetupItems((prev) => ({ ...prev, builtInEngine: false }));
      appendLog(
        `Bank Guard: Paused for ${picked.label}`,
        `Accessibility auto-turned OFF via disableSelf(). Close ${picked.label} to trigger Turn ON prompt.`,
        false
      );
    } else {
      const closedName = activeBankSession;
      setActiveBankSession(null);
      setShowReenablePrompt(true);
      appendLog(
        `Bank Guard: Exited ${closedName}`,
        'Usage Access detected exit — prompted to turn AutoHotspot Accessibility back ON.',
        false
      );
    }
  };

  const handleRestoreAccessibilityFromPrompt = () => {
    setSetupItems((prev) => ({ ...prev, builtInEngine: true }));
    setActiveBankSession(null);
    setShowReenablePrompt(false);
    appendLog(
      'Bank Guard: Accessibility Restored',
      'AutoHotspot automation is active again.',
      false
    );
  };

  // Requirement #5: 1-tap button inside the app to Enable / Disable Hotspot directly
  const handleToggleHotspotNow = () => {
    clearDebounce();
    if (!setupItems.builtInEngine) {
      appendLog(
        'Accessibility Paused or OFF',
        'Tap Turn ON in Setup Step 2 (or the Bank Guard prompt) to resume hotspot toggling.',
        true
      );
      setActiveTab('status');
      return;
    }

    const nextState = !isHotspotOn;
    runAccessibilityFsmAnimation(
      nextState,
      nextState ? 'Matched QS tile "Hotspot" → clicked ON' : 'Matched QS tile "Hotspot" → clicked OFF'
    );
  };

  const handleEnableSetupStep = (key: keyof SetupItemsState, label: string) => {
    setSetupItems((prev) => ({ ...prev, [key]: true }));
    appendLog(`${label} Enabled`, 'Configured inside AutoHotspot', false);
  };

  const simulateBluetoothConnect = () => {
    clearDebounce();
    setIsBluetoothConnected(true);

    if (!setupItems.bluetoothAndAlerts || !setupItems.builtInEngine) {
      appendLog(
        'Hotspot Error on Bluetooth Connect',
        'Setup incomplete: enable Bluetooth & Accessibility in Setup.',
        true
      );
      setActiveTab('status');
      return;
    }

    runAccessibilityFsmAnimation(
      true,
      `ACTION_ACL_CONNECTED (${targetDevice.name}) → Quick Settings tile toggled ON`,
      isScreenLockedPreview
    );
  };

  const simulateBluetoothDisconnect = () => {
    clearDebounce();
    setIsBluetoothConnected(false);

    if (!isHotspotOn) {
      appendLog(
        `ACTION_ACL_DISCONNECTED (${targetDevice.name})`,
        'Mobile Hotspot is already OFF (skipped click)',
        false
      );
      return;
    }

    let remaining = 5;
    setDebounceRemaining(remaining);
    debounceTimerRef.current = window.setInterval(() => {
      remaining -= 1;
      if (remaining > 0) {
        setDebounceRemaining(remaining);
      } else {
        clearDebounce();
        runAccessibilityFsmAnimation(
          false,
          `ACTION_ACL_DISCONNECTED (${targetDevice.name}) → Quick Settings tile toggled OFF`,
          isScreenLockedPreview
        );
      }
    }, 1000);
  };

  const runInternalSelfTests = () => {
    const testCases = runSelfTestAudit(ANDROID_PROJECT_FILES);
    const passedCount = testCases.filter((tc) => tc.passed).length;

    setLogs((prev) => [
      {
        id: `${Date.now()}-summary`,
        timestamp: nowTimeStr(),
        title: `Internal Self-Test: ${passedCount}/${testCases.length} Passed (${Math.round(
          (passedCount / testCases.length) * 100
        )}%)`,
        detail:
          'Play Protect clean package, SystemUI privacy lock, Banking App Guard & HotspotAccessibilityService FSM verified',
        isError: passedCount !== testCases.length,
      },
      ...testCases.map((tc, i) => ({
        id: `${Date.now()}-${i}`,
        timestamp: nowTimeStr(),
        title: tc.title,
        detail: tc.detail,
        isError: !tc.passed,
      })),
      ...prev.slice(0, 18),
    ]);
    setActiveTab('status');
  };

  const handleCopyCode = async (file: ProjectSourceFile) => {
    try {
      await navigator.clipboard.writeText(file.content);
      setCopiedFileId(file.id);
      window.setTimeout(() => setCopiedFileId(null), 1800);
    } catch {
      // ignore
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

  return (
    <div className="min-h-screen bg-[#001730] text-slate-100 flex flex-col">
      {/* Top Bar Contract: 3 zones separated by gap-8 */}
      <header className="sticky top-0 z-30 bg-[#001730]/90 backdrop-blur-md border-b border-[#38BDF8]/25 px-6 py-3.5">
        <div className="max-w-7xl mx-auto flex items-center justify-between gap-8">
          <a
            href="#preview"
            className="text-base font-bold tracking-tight text-white whitespace-nowrap shrink-0"
          >
            AutoHotspot
          </a>

          <nav className="hidden md:flex items-center gap-7 text-sm font-medium text-[#BAE6FD]">
            <a
              href="#preview"
              className="hover:text-white transition-colors whitespace-nowrap shrink-0"
            >
              Interactive App
            </a>
            <a
              href="#three-screens"
              className="hover:text-white transition-colors whitespace-nowrap shrink-0"
            >
              3-Page Overview
            </a>
            <a
              href="#source-code"
              className="hover:text-white transition-colors whitespace-nowrap shrink-0"
            >
              Kotlin Source
            </a>
            <a
              href="#install-phone"
              className="hover:text-white transition-colors whitespace-nowrap shrink-0"
            >
              Build APK
            </a>
          </nav>

          <div className="flex items-center shrink-0">
            <button
              onClick={handleDownloadAndroidProjectZip}
              disabled={isZipDownloading}
              className="min-w-[192px] justify-center px-4 py-2 text-xs font-semibold text-[#001D3D] bg-gradient-to-r from-[#7DD3FC] to-[#38BDF8] rounded-full hover:opacity-95 transition-opacity flex items-center gap-2 whitespace-nowrap shrink-0 cursor-pointer"
            >
              <Download className="w-3.5 h-3.5 shrink-0" />
              <span>
                {zipDownloadSuccess
                  ? 'Downloaded Project .ZIP'
                  : isZipDownloading
                    ? 'Packaging .ZIP...'
                    : 'Download Android Project'}
              </span>
            </button>
          </div>
        </div>
      </header>

      {/* Main 1440px Workspace */}
      <main className="max-w-7xl w-full mx-auto px-6 py-8 space-y-12 flex-1">
        {/* Intro Header */}
        <section className="flex flex-col lg:flex-row lg:items-end justify-between gap-4 border-b border-[#38BDF8]/20 pb-6">
          <div className="space-y-2 max-w-3xl">
            <div className="flex flex-wrap items-center gap-2 text-xs font-medium text-[#7DD3FC]">
              <span>Android 8.0 to 15 (Min SDK 26)</span>
              <span aria-hidden="true">·</span>
              <span>All Phone Brands</span>
              <span aria-hidden="true">·</span>
              <span>100% Self-Contained</span>
              <span aria-hidden="true">·</span>
              <span>3 Minimalist Pages</span>
            </div>
            <h1
              className="text-2xl sm:text-3xl font-bold tracking-tight text-white"
              style={{ textWrap: 'balance' }}
            >
              Minimalist Bluetooth-to-Hotspot Automation
            </h1>
            <p className="text-sm text-[#BAE6FD] leading-relaxed">
              Designed after your Ocean Blue theme with three focused pages: <strong>1. Setup</strong>{' '}
              (enable what is needed in 3 clicks), <strong>2. Bluetooth</strong> (pick your vehicle or
              device), and <strong>3. Status &amp; Logs</strong> (live readout, 1-tap Hotspot button,
              and error logs).
            </p>
          </div>

          <div className="flex items-center gap-3 shrink-0">
            <button
              onClick={() => setIsInstallModalOpen(true)}
              className="px-4 py-2 text-xs font-semibold text-white border border-[#38BDF8] rounded-full hover:bg-[#38BDF8]/15 transition-colors flex items-center gap-2 whitespace-nowrap shrink-0 cursor-pointer"
            >
              <Smartphone className="w-3.5 h-3.5 text-[#7DD3FC]" />
              <span>Install on Phone</span>
            </button>
          </div>
        </section>

        {/* Primary 2-Column Split: Left = Interactive Ocean-Blue Phone + Testbench | Right = Kotlin Source Explorer */}
        <section id="preview" className="grid grid-cols-1 lg:grid-cols-12 gap-8 items-start">
          {/* LEFT COLUMN (5 cols): Interactive Ocean Blue Android Device */}
          <div className="lg:col-span-5 space-y-6">
            {/* Phone Frame (fixed 680px height so switching pages, toggling options, or logs never resizes frame) */}
            <div className="rounded-[34px] p-1.5 bg-gradient-to-b from-[#38BDF8]/60 via-[#0284C7]/35 to-[#001D3D] shadow-2xl">
              <div className="rounded-[30px] overflow-hidden bg-gradient-to-b from-[#026AA7] via-[#014F86] to-[#001730] text-white flex flex-col h-[680px]">
                {/* Simulated Android Status Bar */}
                <div className="px-6 pt-3 pb-1 flex items-center justify-between text-[11px] font-medium text-[#BAE6FD] select-none shrink-0">
                  <span className="font-mono tabular-nums">09:41</span>
                  <div className="flex items-center gap-2">
                    <Bluetooth
                      className={`w-3.5 h-3.5 transition-opacity ${
                        isBluetoothConnected ? 'text-[#7DD3FC] opacity-100' : 'opacity-20'
                      }`}
                    />
                    <Wifi
                      className={`w-3.5 h-3.5 transition-opacity ${
                        isHotspotOn ? 'text-[#7DD3FC] opacity-100' : 'opacity-20'
                      }`}
                    />
                    <span className="font-mono tabular-nums">5G</span>
                    <span className="font-mono tabular-nums">100%</span>
                  </div>
                </div>

                {/* Slim Single-Line Top Header (no redundant status badge) */}
                <div className="px-5 py-3 flex items-center justify-between shrink-0">
                  <span className="text-lg font-semibold tracking-tight text-white whitespace-nowrap">
                    AutoHotspot
                  </span>
                  <span className="text-xs font-medium text-[#BAE6FD] whitespace-nowrap">
                    {activeTab === 'setup'
                      ? 'Setup'
                      : activeTab === 'bluetooth'
                        ? 'Bluetooth'
                        : 'Status'}
                  </span>
                </div>

                {/* Scrollable Screen Content (pinned height between header & bottom bar) */}
                <div className="px-5 pb-4 space-y-3.5 flex-1 overflow-y-auto">
                  {/* Heads-Up Re-Enable Prompt Preview (after exiting a banking app) */}
                  {showReenablePrompt && (
                    <div className="rounded-[14px] px-3.5 py-2.5 bg-[#001730] border border-[#7DD3FC] flex items-center justify-between gap-2.5 shadow-lg">
                      <div className="min-w-0 flex-1">
                        <div className="text-xs font-semibold text-white truncate">
                          Done banking?
                        </div>
                        <div className="text-[11px] text-[#BAE6FD] truncate">
                          Turn AutoHotspot Accessibility back ON
                        </div>
                      </div>
                      <button
                        type="button"
                        onClick={handleRestoreAccessibilityFromPrompt}
                        className="px-3 py-1.5 rounded-lg bg-[#38BDF8] text-[#001D3D] text-[11px] font-bold cursor-pointer shrink-0 whitespace-nowrap"
                      >
                        Turn ON
                      </button>
                    </div>
                  )}

                  {/* Compact Shared Hotspot Bar (all 3 pages, fixed-width button = zero shift) */}
                  <div className="rounded-[18px] px-4 py-3 bg-gradient-to-r from-[#7DD3FC] via-[#38BDF8] to-[#0096C7] text-[#001D3D] shadow-md flex items-center justify-between gap-3">
                    <div className="min-w-0 flex-1">
                      <div className="text-base font-bold tracking-tight whitespace-nowrap leading-tight">
                        {isHotspotOn ? 'Hotspot ON' : 'Hotspot OFF'}
                      </div>
                      <div className="text-xs font-medium text-[#001D3D]/80 truncate mt-0.5">
                        {debounceRemaining !== null
                          ? `Turning OFF in ${debounceRemaining}s`
                          : isBluetoothConnected
                            ? `${targetDevice.name} · Connected`
                            : `${targetDevice.name} · Waiting`}
                      </div>
                    </div>

                    <button
                      type="button"
                      onClick={handleToggleHotspotNow}
                      className="w-[98px] h-[40px] rounded-xl bg-[#001D3D] text-[#7DD3FC] hover:bg-[#001D3D]/90 transition-colors flex items-center justify-center gap-1.5 text-xs font-semibold cursor-pointer shrink-0 whitespace-nowrap"
                    >
                      <Power className="w-3.5 h-3.5 shrink-0" />
                      <span>{isHotspotOn ? 'Turn OFF' : 'Turn ON'}</span>
                    </button>
                  </div>

                  {/* PAGE 1: SETUP SECTION (Single minimalist 3-step card; automation always active) */}
                  {activeTab === 'setup' && (
                    <div className="rounded-[18px] p-4 bg-[#023E73]/50 border border-[#38BDF8]/45 space-y-3">
                      {/* Step 1 */}
                      <div className="flex items-center justify-between gap-3 h-[44px]">
                        <div className="flex items-center gap-3 min-w-0 flex-1">
                          <div
                            className={`w-8 h-8 rounded-full flex items-center justify-center text-xs font-bold shrink-0 ${
                              setupItems.bluetoothAndAlerts
                                ? 'bg-gradient-to-br from-[#7DD3FC] to-[#0096C7] text-[#001D3D]'
                                : 'bg-[#001730] border border-[#38BDF8]/60 text-white'
                            }`}
                          >
                            {setupItems.bluetoothAndAlerts ? <Check className="w-4 h-4" /> : '1'}
                          </div>
                          <div className="min-w-0 flex-1">
                            <div className="text-sm font-semibold text-white truncate">
                              Bluetooth &amp; Alerts
                            </div>
                            <div className="text-xs text-[#BAE6FD] truncate">
                              {setupItems.bluetoothAndAlerts
                                ? 'Granted'
                                : 'Detect Bluetooth connection'}
                            </div>
                          </div>
                        </div>
                        <div className="w-[72px] h-[34px] flex items-center justify-center shrink-0">
                          {setupItems.bluetoothAndAlerts ? (
                            <span className="text-xs font-semibold text-[#7DD3FC] whitespace-nowrap">
                              Ready
                            </span>
                          ) : (
                            <button
                              onClick={() =>
                                handleEnableSetupStep('bluetoothAndAlerts', 'Bluetooth & Alerts')
                              }
                              className="w-full h-full text-xs font-semibold text-white border border-[#38BDF8] rounded-lg hover:bg-[#38BDF8]/20 cursor-pointer whitespace-nowrap"
                            >
                              Enable
                            </button>
                          )}
                        </div>
                      </div>

                      <div className="border-t border-[#38BDF8]/25" />

                      {/* Step 2 */}
                      <div className="flex items-center justify-between gap-3 h-[44px]">
                        <div className="flex items-center gap-3 min-w-0 flex-1">
                          <div
                            className={`w-8 h-8 rounded-full flex items-center justify-center text-xs font-bold shrink-0 ${
                              setupItems.builtInEngine
                                ? 'bg-gradient-to-br from-[#7DD3FC] to-[#0096C7] text-[#001D3D]'
                                : 'bg-[#001730] border border-[#38BDF8]/60 text-white'
                            }`}
                          >
                            {setupItems.builtInEngine ? <Check className="w-4 h-4" /> : '2'}
                          </div>
                          <div className="min-w-0 flex-1">
                            <div className="text-sm font-semibold text-white truncate">
                              Accessibility Engine
                            </div>
                            <div className="text-xs text-[#BAE6FD] truncate">
                              {setupItems.builtInEngine
                                ? 'Active'
                                : activeBankSession
                                  ? `Paused for ${activeBankSession}`
                                  : 'Toggle Hotspot automatically'}
                            </div>
                          </div>
                        </div>
                        <div className="w-[72px] h-[34px] flex items-center justify-center shrink-0">
                          {setupItems.builtInEngine ? (
                            <span className="text-xs font-semibold text-[#7DD3FC] whitespace-nowrap">
                              Ready
                            </span>
                          ) : (
                            <button
                              onClick={handleRestoreAccessibilityFromPrompt}
                              className="w-full h-full text-xs font-semibold text-white border border-[#38BDF8] rounded-lg hover:bg-[#38BDF8]/20 cursor-pointer whitespace-nowrap"
                            >
                              Enable
                            </button>
                          )}
                        </div>
                      </div>

                      <div className="border-t border-[#38BDF8]/25" />

                      {/* Step 3 */}
                      <div className="flex items-center justify-between gap-3 h-[44px]">
                        <div className="flex items-center gap-3 min-w-0 flex-1">
                          <div
                            className={`w-8 h-8 rounded-full flex items-center justify-center text-xs font-bold shrink-0 ${
                              setupItems.backgroundBattery
                                ? 'bg-gradient-to-br from-[#7DD3FC] to-[#0096C7] text-[#001D3D]'
                                : 'bg-[#001730] border border-[#38BDF8]/60 text-white'
                            }`}
                          >
                            {setupItems.backgroundBattery ? <Check className="w-4 h-4" /> : '3'}
                          </div>
                          <div className="min-w-0 flex-1">
                            <div className="text-sm font-semibold text-white truncate">
                              Background Battery
                            </div>
                            <div className="text-xs text-[#BAE6FD] truncate">
                              {setupItems.backgroundBattery
                                ? 'Unrestricted'
                                : 'Keep running in background'}
                            </div>
                          </div>
                        </div>
                        <div className="w-[72px] h-[34px] flex items-center justify-center shrink-0">
                          {setupItems.backgroundBattery ? (
                            <span className="text-xs font-semibold text-[#7DD3FC] whitespace-nowrap">
                              Ready
                            </span>
                          ) : (
                            <button
                              onClick={() =>
                                handleEnableSetupStep('backgroundBattery', 'Background Battery')
                              }
                              className="w-full h-full text-xs font-semibold text-white border border-[#38BDF8] rounded-lg hover:bg-[#38BDF8]/20 cursor-pointer whitespace-nowrap"
                            >
                              Enable
                            </button>
                          )}
                        </div>
                      </div>

                      <div className="border-t border-[#38BDF8]/25" />

                      {/* Step 4: Banking App Guard (Zero Debugging) */}
                      <div className="flex items-center justify-between gap-3 h-[44px]">
                        <div className="flex items-center gap-3 min-w-0 flex-1">
                          <div
                            className={`w-8 h-8 rounded-full flex items-center justify-center text-xs font-bold shrink-0 ${
                              watchedBankApps.length > 0 && hasUsageAccess
                                ? 'bg-gradient-to-br from-[#7DD3FC] to-[#0096C7] text-[#001D3D]'
                                : 'bg-[#001730] border border-[#38BDF8]/60 text-white'
                            }`}
                          >
                            {watchedBankApps.length > 0 && hasUsageAccess ? (
                              <Check className="w-4 h-4" />
                            ) : (
                              '4'
                            )}
                          </div>
                          <div className="min-w-0 flex-1">
                            <div className="text-sm font-semibold text-white truncate">
                              Banking App Guard
                            </div>
                            <div className="text-xs text-[#BAE6FD] truncate">
                              {watchedBankApps.length > 0
                                ? `Watching ${watchedBankApps.length} app(s) · Open & Close`
                                : 'Auto-pause when banking opens'}
                            </div>
                          </div>
                        </div>
                        <div className="w-[72px] h-[34px] flex items-center justify-center shrink-0">
                          <button
                            onClick={() => setIsBankGuardDialogOpen(true)}
                            className="w-full h-full text-xs font-semibold text-white border border-[#38BDF8] rounded-lg hover:bg-[#38BDF8]/20 cursor-pointer whitespace-nowrap"
                          >
                            {watchedBankApps.length > 0 ? 'Edit' : 'Setup'}
                          </button>
                        </div>
                      </div>
                    </div>
                  )}

                  {/* PAGE 2: BLUETOOTH DEVICE SELECTION SECTION (Direct paired list only) */}
                  {activeTab === 'bluetooth' && (
                    <div className="space-y-3">
                      <div className="flex items-center justify-between h-[28px]">
                        <span className="text-sm font-semibold text-white">Paired Devices</span>
                        <button
                          type="button"
                          onClick={() =>
                            appendLog('Paired Devices Refreshed', 'Loaded bonded Bluetooth list', false)
                          }
                          className="flex items-center gap-1 text-xs font-medium text-[#7DD3FC] hover:underline cursor-pointer"
                        >
                          <RefreshCw className="w-3.5 h-3.5" />
                          <span>Refresh</span>
                        </button>
                      </div>

                      <div className="rounded-[18px] p-4 bg-[#023E73]/50 border border-[#38BDF8]/45 space-y-2.5">
                        {pairedDevices.map((dev, idx) => {
                          const selected = dev.address === targetDevice.address;
                          return (
                            <React.Fragment key={dev.address}>
                              <button
                                type="button"
                                onClick={() => {
                                  setTargetDevice(dev);
                                  appendLog(
                                    'Target Device Selected',
                                    `${dev.name} (${dev.address})`,
                                    false
                                  );
                                }}
                                className="w-full h-[46px] text-left flex items-center justify-between gap-3 cursor-pointer group"
                              >
                                <div className="flex items-center gap-3 min-w-0 flex-1">
                                  <div
                                    className={`w-8 h-8 rounded-full flex items-center justify-center shrink-0 ${
                                      selected
                                        ? 'bg-gradient-to-br from-[#7DD3FC] to-[#0096C7] text-[#001D3D]'
                                        : 'bg-[#001730] border border-[#38BDF8]/45 text-[#7DD3FC]'
                                    }`}
                                  >
                                    {selected ? (
                                      <Check className="w-4 h-4" />
                                    ) : (
                                      <Bluetooth className="w-4 h-4" />
                                    )}
                                  </div>
                                  <div className="min-w-0 flex-1">
                                    <div className="text-sm font-semibold text-white truncate">
                                      {dev.name}
                                    </div>
                                    <div className="text-[11px] font-mono text-[#BAE6FD] tabular-nums truncate">
                                      {dev.address}
                                    </div>
                                  </div>
                                </div>

                                <span
                                  className={`w-[62px] text-right text-xs font-semibold shrink-0 whitespace-nowrap ${
                                    selected
                                      ? 'text-[#7DD3FC]'
                                      : 'text-[#BAE6FD]/65 group-hover:text-white'
                                  }`}
                                >
                                  {selected ? 'Selected' : 'Select'}
                                </span>
                              </button>
                              {idx < pairedDevices.length - 1 && (
                                <div className="border-t border-[#38BDF8]/25" />
                              )}
                            </React.Fragment>
                          );
                        })}
                      </div>
                    </div>
                  )}

                  {/* PAGE 3: STATUS & LOGS SECTION (Compact 3-col strip + clean logs + inline Self-Test) */}
                  {activeTab === 'status' && (
                    <div className="space-y-3">
                      <div className="rounded-[18px] p-4 bg-[#023E73]/50 border border-[#38BDF8]/45 space-y-2.5">
                        <div className="grid grid-cols-3 gap-2 text-center">
                          <div>
                            <div className="text-[11px] text-[#BAE6FD]">Hotspot</div>
                            <div
                              className={`text-sm font-semibold ${
                                isHotspotOn ? 'text-[#7DD3FC]' : 'text-white'
                              }`}
                            >
                              {isHotspotOn ? 'ON' : 'OFF'}
                            </div>
                          </div>
                          <div>
                            <div className="text-[11px] text-[#BAE6FD]">Bluetooth</div>
                            <div
                              className={`text-sm font-semibold ${
                                isBluetoothConnected ? 'text-[#7DD3FC]' : 'text-white'
                              }`}
                            >
                              {isBluetoothConnected ? 'Connected' : 'Waiting'}
                            </div>
                          </div>
                          <div>
                            <div className="text-[11px] text-[#BAE6FD]">Engine</div>
                            <div
                              className={`text-sm font-semibold ${
                                setupItems.builtInEngine ? 'text-[#7DD3FC]' : 'text-white'
                              }`}
                            >
                              {setupItems.builtInEngine
                                ? fsmState === 'IDLE'
                                  ? 'Ready'
                                  : fsmState
                                : activeBankSession
                                  ? 'Paused'
                                  : 'Setup'}
                            </div>
                          </div>
                        </div>

                        <div className="border-t border-[#38BDF8]/25" />

                        <div className="text-xs text-[#BAE6FD] truncate">
                          {logs[0]?.title || `Listening for ${targetDevice.name}`}
                        </div>
                      </div>

                      {/* Compact Logs Header with inline Pause / Turn ON, Self-Test & Clear */}
                      <div className="flex items-center justify-between h-[28px]">
                        <span className="text-sm font-semibold text-white">Logs</span>
                        <div className="flex items-center gap-3">
                          {setupItems.builtInEngine ? (
                            <button
                              type="button"
                              onClick={handlePauseAccessibilityPreview}
                              className="text-xs font-medium text-red-300 hover:underline cursor-pointer whitespace-nowrap"
                            >
                              Pause
                            </button>
                          ) : (
                            <button
                              type="button"
                              onClick={handleRestoreAccessibilityFromPrompt}
                              className="text-xs font-medium text-[#7DD3FC] hover:underline cursor-pointer whitespace-nowrap"
                            >
                              Turn ON
                            </button>
                          )}
                          <button
                            type="button"
                            onClick={runInternalSelfTests}
                            className="text-xs font-medium text-[#7DD3FC] hover:underline cursor-pointer whitespace-nowrap"
                          >
                            Self-Test
                          </button>
                          {logs.length > 0 && (
                            <button
                              type="button"
                              onClick={() => setLogs([])}
                              className="text-xs font-medium text-[#BAE6FD] hover:underline cursor-pointer whitespace-nowrap"
                            >
                              Clear
                            </button>
                          )}
                        </div>
                      </div>

                      {/* Clean Error & Event Logs Card */}
                      <div className="rounded-[18px] p-4 bg-[#023E73]/50 border border-[#38BDF8]/45 space-y-2.5 h-[330px] overflow-y-auto">
                        {logs.length === 0 ? (
                          <div className="text-xs text-[#BAE6FD] py-1">No events yet.</div>
                        ) : (
                          logs.map((item, idx) => (
                            <React.Fragment key={item.id}>
                              <div className="flex items-start justify-between gap-2.5">
                                <div className="flex items-start gap-2.5 min-w-0 flex-1">
                                  <div
                                    className={`w-7 h-7 rounded-full flex items-center justify-center shrink-0 mt-0.5 ${
                                      item.isError
                                        ? 'bg-red-500/90 text-white'
                                        : 'bg-gradient-to-br from-[#7DD3FC] to-[#0096C7] text-[#001D3D]'
                                    }`}
                                  >
                                    {item.isError ? (
                                      <AlertCircle className="w-3.5 h-3.5" />
                                    ) : (
                                      <Check className="w-3.5 h-3.5" />
                                    )}
                                  </div>
                                  <div className="min-w-0 flex-1">
                                    <div
                                      className={`text-xs font-semibold truncate ${
                                        item.isError ? 'text-red-300' : 'text-white'
                                      }`}
                                    >
                                      {item.title}
                                    </div>
                                    <div className="text-[11px] text-[#BAE6FD] leading-snug line-clamp-2">
                                      {item.detail}
                                    </div>
                                  </div>
                                </div>
                                <span className="text-[10px] font-mono text-[#7DD3FC]/80 tabular-nums shrink-0">
                                  {item.timestamp}
                                </span>
                              </div>
                              {idx < logs.length - 1 && (
                                <div className="border-t border-[#38BDF8]/25" />
                              )}
                            </React.Fragment>
                          ))
                        )}
                      </div>
                    </div>
                  )}
                </div>

                {/* Minimalist 3-Tab Bottom Navigation Bar */}
                <div className="bg-[#001730]/90 border-t border-[#38BDF8]/30 px-4 py-2 grid grid-cols-3 gap-2 shrink-0">
                  <button
                    type="button"
                    onClick={() => setActiveTab('setup')}
                    className={`flex flex-col items-center justify-center py-1 rounded-xl transition-colors cursor-pointer ${
                      activeTab === 'setup'
                        ? 'text-[#7DD3FC]'
                        : 'text-[#BAE6FD]/55 hover:text-white'
                    }`}
                  >
                    <div className="relative w-8 h-6 flex items-center justify-center">
                      <Sliders className="w-5 h-5" />
                      {missingCount > 0 && (
                        <span className="absolute -top-1 -right-1 text-[10px] font-bold text-[#7DD3FC]">
                          {missingCount}
                        </span>
                      )}
                    </div>
                    <span className="text-[11px] font-medium mt-0.5 whitespace-nowrap">Setup</span>
                  </button>

                  <button
                    type="button"
                    onClick={() => setActiveTab('bluetooth')}
                    className={`flex flex-col items-center justify-center py-1 rounded-xl transition-colors cursor-pointer ${
                      activeTab === 'bluetooth'
                        ? 'text-[#7DD3FC]'
                        : 'text-[#BAE6FD]/55 hover:text-white'
                    }`}
                  >
                    <div className="relative w-8 h-6 flex items-center justify-center">
                      <Bluetooth className="w-5 h-5" />
                    </div>
                    <span className="text-[11px] font-medium mt-0.5 whitespace-nowrap">
                      Bluetooth
                    </span>
                  </button>

                  <button
                    type="button"
                    onClick={() => setActiveTab('status')}
                    className={`flex flex-col items-center justify-center py-1 rounded-xl transition-colors cursor-pointer ${
                      activeTab === 'status'
                        ? 'text-[#7DD3FC]'
                        : 'text-[#BAE6FD]/55 hover:text-white'
                    }`}
                  >
                    <div className="relative w-8 h-6 flex items-center justify-center">
                      <History className="w-5 h-5" />
                      {errorCount > 0 && (
                        <span className="absolute -top-1 -right-1 text-[10px] font-bold text-red-300">
                          {errorCount}
                        </span>
                      )}
                    </div>
                    <span className="text-[11px] font-medium mt-0.5 whitespace-nowrap">Status</span>
                  </button>
                </div>
              </div>
            </div>

            {/* Interactive Event Simulator Card */}
            <div className="rounded-2xl p-5 bg-[#023E73]/45 border border-[#38BDF8]/40 space-y-3.5">
              <div className="flex items-center justify-between gap-3">
                <div>
                  <h3 className="text-sm font-semibold text-white">
                    Test Bluetooth &amp; Lock-Screen Events
                  </h3>
                  <p className="text-xs text-[#BAE6FD]">
                    Simulate car Bluetooth, lock-screen wake/re-lock, or Banking App Guard
                  </p>
                </div>
                <button
                  type="button"
                  onClick={() => setIsScreenLockedPreview((prev) => !prev)}
                  className={`px-2.5 py-1 rounded-lg text-[11px] font-semibold border transition-colors cursor-pointer whitespace-nowrap shrink-0 ${
                    isScreenLockedPreview
                      ? 'bg-[#38BDF8] text-[#001D3D] border-[#7DD3FC]'
                      : 'bg-[#001730] text-[#BAE6FD] border-[#38BDF8]/45 hover:text-white'
                  }`}
                >
                  {isScreenLockedPreview ? 'Screen: Locked' : 'Screen: Awake'}
                </button>
              </div>

              <div className="grid grid-cols-1 sm:grid-cols-3 gap-2">
                <button
                  type="button"
                  onClick={simulateBluetoothConnect}
                  className="px-3 py-2.5 rounded-xl text-xs font-semibold bg-gradient-to-r from-[#7DD3FC] to-[#38BDF8] text-[#001D3D] hover:opacity-95 flex items-center justify-center gap-1.5 cursor-pointer whitespace-nowrap"
                >
                  <Bluetooth className="w-3.5 h-3.5" />
                  <span>Connect BT</span>
                </button>

                <button
                  type="button"
                  onClick={simulateBluetoothDisconnect}
                  className="px-3 py-2.5 rounded-xl text-xs font-semibold border border-[#38BDF8]/60 text-white hover:bg-[#38BDF8]/15 flex items-center justify-center gap-1.5 cursor-pointer whitespace-nowrap"
                >
                  <RefreshCw className="w-3.5 h-3.5" />
                  <span>Disconnect BT</span>
                </button>

                <button
                  type="button"
                  onClick={handleSimulateBankAppFlow}
                  className="px-3 py-2.5 rounded-xl text-xs font-semibold border border-[#7DD3FC]/70 text-[#7DD3FC] hover:bg-[#38BDF8]/15 flex items-center justify-center gap-1.5 cursor-pointer whitespace-nowrap"
                >
                  <Smartphone className="w-3.5 h-3.5" />
                  <span>{activeBankSession ? 'Close Bank App' : 'Open Bank App'}</span>
                </button>
              </div>
            </div>
          </div>

          {/* RIGHT COLUMN (7 cols): Kotlin & Android Studio File Explorer */}
          <div
            id="source-code"
            className="lg:col-span-7 rounded-2xl bg-[#012A4A]/80 border border-[#38BDF8]/40 overflow-hidden flex flex-col"
          >
            <div className="p-4 border-b border-[#38BDF8]/25 flex flex-col sm:flex-row sm:items-center justify-between gap-3">
              <div>
                <h2 className="text-base font-bold text-white">
                  Android Project Source Files (v3.5.0)
                </h2>
                <p className="text-xs text-[#BAE6FD]">
                  100% Offline · Lock-Screen Auto-Toggle &amp; Re-Lock · Banking App Guard · HyperOS &amp; AOSP
                </p>
              </div>

              <input
                type="text"
                value={searchQuery}
                onChange={(e) => setSearchQuery(e.target.value)}
                placeholder="Filter files..."
                className="px-3 py-1.5 text-xs bg-[#001730] border border-[#38BDF8]/40 text-white placeholder-[#7DD3FC]/50 rounded-lg focus:outline-none focus:border-[#7DD3FC] w-44"
              />
            </div>

            {/* File Selector Tabs */}
            <div className="flex items-center gap-1.5 px-4 py-2.5 bg-[#001D3D]/80 border-b border-[#38BDF8]/25 overflow-x-auto">
              {filteredFiles.map((file) => {
                const active = file.id === selectedFile.id;
                return (
                  <button
                    key={file.id}
                    onClick={() => setSelectedFileId(file.id)}
                    className={`px-3 py-1.5 rounded-lg text-xs font-medium flex items-center gap-1.5 transition-colors whitespace-nowrap shrink-0 cursor-pointer ${
                      active
                        ? 'bg-gradient-to-r from-[#7DD3FC] to-[#38BDF8] text-[#001D3D] font-semibold'
                        : 'bg-[#023E73]/50 text-[#BAE6FD] hover:text-white border border-[#38BDF8]/30'
                    }`}
                  >
                    <FileCode className="w-3.5 h-3.5 shrink-0" />
                    <span>{file.filename}</span>
                  </button>
                );
              })}
            </div>

            {/* File Info Bar */}
            <div className="px-4 py-3 border-b border-[#38BDF8]/25 flex flex-wrap items-center justify-between gap-3 bg-[#012A4A]">
              <div className="space-y-0.5 min-w-0">
                <div className="flex items-center gap-2 text-xs text-[#7DD3FC] font-mono">
                  <span className="font-semibold text-white">{selectedFile.relativePath}</span>
                  <span aria-hidden="true">·</span>
                  <span>{selectedFile.layer}</span>
                </div>
                <p className="text-xs text-[#BAE6FD]">{selectedFile.summary}</p>
              </div>

              <div className="flex items-center gap-2 shrink-0">
                <button
                  onClick={() => handleCopyCode(selectedFile)}
                  className="px-3 py-1.5 text-xs font-semibold text-white border border-[#38BDF8]/50 hover:bg-[#38BDF8]/15 rounded-lg transition-colors flex items-center gap-1.5 whitespace-nowrap shrink-0 cursor-pointer"
                >
                  {copiedFileId === selectedFile.id ? (
                    <>
                      <Check className="w-3.5 h-3.5 text-[#7DD3FC]" />
                      <span>Copied</span>
                    </>
                  ) : (
                    <>
                      <Copy className="w-3.5 h-3.5" />
                      <span>Copy</span>
                    </>
                  )}
                </button>

                <button
                  onClick={() => handleDownloadSingleFile(selectedFile)}
                  className="px-3 py-1.5 text-xs font-semibold text-white border border-[#38BDF8]/50 hover:bg-[#38BDF8]/15 rounded-lg transition-colors flex items-center gap-1.5 whitespace-nowrap shrink-0 cursor-pointer"
                >
                  <Download className="w-3.5 h-3.5" />
                  <span>Download</span>
                </button>
              </div>
            </div>

            {/* Code Viewport */}
            <div className="bg-[#001226] text-slate-100 overflow-x-auto max-h-[600px] overflow-y-auto p-4 font-mono text-xs leading-relaxed">
              <table className="w-full border-collapse">
                <tbody>
                  {selectedFile.content.split('\n').map((line, index) => (
                    <tr key={index} className="hover:bg-[#023E73]/30">
                      <td className="select-none pr-4 text-right text-[#7DD3FC]/50 tabular-nums w-10 align-top">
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

        {/* 3-Screen Side-by-Side Showcase matching theme.jpg */}
        <section
          id="three-screens"
          className="rounded-2xl bg-[#012A4A]/70 border border-[#38BDF8]/40 p-6 sm:p-8 space-y-6"
        >
          <div className="flex flex-col md:flex-row md:items-center justify-between gap-4 border-b border-[#38BDF8]/25 pb-5">
            <div className="space-y-1">
              <h2 className="text-xl font-bold text-white">
                3-Page Minimalist Architecture (No Crowded Single Page)
              </h2>
              <p className="text-sm text-[#BAE6FD]">
                Click any card below to jump directly to that page in the interactive phone preview.
              </p>
            </div>
          </div>

          <div className="grid grid-cols-1 md:grid-cols-3 gap-6">
            <button
              type="button"
              onClick={() => setActiveTab('setup')}
              className={`text-left rounded-[22px] p-5 border transition-colors cursor-pointer space-y-2 ${
                activeTab === 'setup'
                  ? 'bg-[#023E73]/80 border-[#7DD3FC]'
                  : 'bg-[#023E73]/40 border-[#38BDF8]/40 hover:border-[#7DD3FC]/70'
              }`}
            >
              <div className="text-xs font-semibold text-[#7DD3FC]">Page 1 · Setup</div>
              <div className="text-base font-bold text-white">Enable What Is Needed</div>
              <p className="text-xs text-[#BAE6FD] leading-relaxed">
                Master Auto-Hotspot toggle plus a 3-item checklist (Bluetooth Access, Built-In
                Hotspot Engine, and Background Battery) completed in 3 clicks with zero external
                apps.
              </p>
            </button>

            <button
              type="button"
              onClick={() => setActiveTab('bluetooth')}
              className={`text-left rounded-[22px] p-5 border transition-colors cursor-pointer space-y-2 ${
                activeTab === 'bluetooth'
                  ? 'bg-[#023E73]/80 border-[#7DD3FC]'
                  : 'bg-[#023E73]/40 border-[#38BDF8]/40 hover:border-[#7DD3FC]/70'
              }`}
            >
              <div className="text-xs font-semibold text-[#7DD3FC]">Page 2 · Bluetooth</div>
              <div className="text-base font-bold text-white">Bluetooth Device Selection</div>
              <p className="text-xs text-[#BAE6FD] leading-relaxed">
                Dedicated card displaying your active vehicle/device MAC address and a clean 1-tap
                list of paired Bluetooth devices.
              </p>
            </button>

            <button
              type="button"
              onClick={() => setActiveTab('status')}
              className={`text-left rounded-[22px] p-5 border transition-colors cursor-pointer space-y-2 ${
                activeTab === 'status'
                  ? 'bg-[#023E73]/80 border-[#7DD3FC]'
                  : 'bg-[#023E73]/40 border-[#38BDF8]/40 hover:border-[#7DD3FC]/70'
              }`}
            >
              <div className="text-xs font-semibold text-[#7DD3FC]">Page 3 · Status &amp; Logs</div>
              <div className="text-base font-bold text-white">
                Status Display, Toggle &amp; Error Logs
              </div>
              <p className="text-xs text-[#BAE6FD] leading-relaxed">
                Live Hotspot and Bluetooth status, an explicit Enable/Disable Mobile Hotspot button,
                and timestamped activity and error logs.
              </p>
            </button>
          </div>
        </section>

        {/* Build & Install APK Section */}
        <section
          id="install-phone"
          className="rounded-2xl bg-[#012A4A]/70 border border-[#38BDF8]/40 p-6 sm:p-8 space-y-6"
        >
          <div className="flex flex-col md:flex-row md:items-center justify-between gap-4 border-b border-[#38BDF8]/25 pb-5">
            <div className="space-y-1">
              <h2 className="text-xl font-bold text-white">
                Build &amp; Install AutoHotspot APK (v3.4.0)
              </h2>
              <p className="text-sm text-[#BAE6FD]">
                100% offline Android 8.0–15 app (`minSdk = 26`) with zero Wireless/USB Debugging:
                automatically pauses Accessibility when a chosen banking app opens and prompts you
                in 1 tap to turn it back ON when you exit.
              </p>
            </div>
            <button
              onClick={handleDownloadAndroidProjectZip}
              disabled={isZipDownloading}
              className="px-5 py-2.5 text-xs font-bold text-[#001D3D] bg-gradient-to-r from-[#7DD3FC] to-[#38BDF8] rounded-full hover:opacity-95 transition-opacity flex items-center gap-2 whitespace-nowrap shrink-0 cursor-pointer"
            >
              <Download className="w-4 h-4" />
              <span>Download Ready-to-Build Project (.zip)</span>
            </button>
          </div>

          <div className="grid grid-cols-1 md:grid-cols-3 gap-4 text-xs">
            <div className="rounded-2xl p-4 bg-[#023E73]/50 border border-[#38BDF8]/35 space-y-1.5">
              <div className="font-bold text-[#7DD3FC]">1. Install &amp; Enable Setup</div>
              <p className="text-[#BAE6FD] leading-relaxed">
                Pause Play Protect once to install{' '}
                <code className="font-mono text-white">AutoHotspot-debug.apk</code>, turn Play
                Protect right back <strong>ON</strong>, and enable Steps 1–3 inside AutoHotspot.
              </p>
            </div>

            <div className="rounded-2xl p-4 bg-[#023E73]/50 border border-[#38BDF8]/35 space-y-1.5">
              <div className="font-bold text-[#7DD3FC]">2. Select Banking Apps (No Debugging)</div>
              <p className="text-[#BAE6FD] leading-relaxed">
                Tap <strong>Setup → Banking App Guard</strong>, pick your banking apps, and toggle
                normal <strong>Usage Access</strong> ON. Accessibility auto-pauses when your bank
                opens and prompts you to turn it back ON when you close it.
              </p>
            </div>

            <div className="rounded-2xl p-4 bg-[#023E73]/50 border border-[#38BDF8]/35 space-y-1.5">
              <div className="font-bold text-[#7DD3FC]">3. Optional 1-Swipe Bank Pause Tile</div>
              <p className="text-[#BAE6FD] leading-relaxed">
                Add the <strong>Bank Pause</strong> Quick Settings tile for ultra-strict banks: one
                swipe pauses Accessibility before you tap your bank icon, and another tap jumps
                straight back to turn it ON.
              </p>
            </div>
          </div>
        </section>
      </main>

      {/* Banking App Guard Picker Preview Modal */}
      {isBankGuardDialogOpen && (
        <div
          className="fixed inset-0 z-50 bg-black/65 backdrop-blur-xs flex items-center justify-center p-4"
          onClick={() => setIsBankGuardDialogOpen(false)}
        >
          <div
            className="bg-[#012A4A] border border-[#38BDF8]/60 rounded-3xl max-w-sm w-full p-5 space-y-3.5 shadow-2xl text-white"
            onClick={(e) => e.stopPropagation()}
          >
            <div className="flex items-center justify-between">
              <h3 className="text-base font-bold text-white">Banking App Guard</h3>
              <button
                type="button"
                onClick={() => setIsBankGuardDialogOpen(false)}
                className="p-1 text-[#BAE6FD] hover:bg-[#38BDF8]/20 rounded-lg cursor-pointer"
              >
                <X className="w-4 h-4" />
              </button>
            </div>
            <p className="text-xs text-[#BAE6FD] leading-relaxed">
              Accessibility turns OFF automatically when a selected app opens, and prompts you to
              turn it back ON when you close it.
            </p>
            <div className="rounded-xl p-3 bg-[#023E73]/60 border border-[#38BDF8]/40 flex items-center justify-between gap-2">
              <div className="min-w-0">
                <div className="text-xs font-semibold text-white">Usage Access</div>
                <div className="text-[11px] text-[#7DD3FC] truncate">
                  {hasUsageAccess ? 'Granted · Prompts on bank exit' : 'Needed to prompt on exit'}
                </div>
              </div>
              <button
                type="button"
                onClick={() => setHasUsageAccess((v) => !v)}
                className="px-2.5 py-1 text-[11px] font-semibold border border-[#38BDF8] rounded-lg text-white hover:bg-[#38BDF8]/20 cursor-pointer shrink-0"
              >
                {hasUsageAccess ? 'On' : 'Grant'}
              </button>
            </div>
            <input
              type="text"
              value={bankSearchQuery}
              onChange={(e) => setBankSearchQuery(e.target.value)}
              placeholder="Search banking apps..."
              className="w-full px-3 py-2 text-xs bg-[#001730] border border-[#38BDF8]/50 text-white placeholder-[#7DD3FC]/50 rounded-xl focus:outline-none focus:border-[#7DD3FC]"
            />
            <div className="max-h-48 overflow-y-auto space-y-1">
              {sampleInstalledApps
                .filter(
                  (a) =>
                    !bankSearchQuery.trim() ||
                    a.label.toLowerCase().includes(bankSearchQuery.toLowerCase()) ||
                    a.pkg.toLowerCase().includes(bankSearchQuery.toLowerCase())
                )
                .map((app) => {
                  const checked = watchedBankApps.includes(app.pkg);
                  return (
                    <button
                      key={app.pkg}
                      type="button"
                      onClick={() => toggleWatchedBankApp(app.pkg)}
                      className="w-full px-2.5 py-2 rounded-xl hover:bg-[#023E73]/60 flex items-center justify-between gap-2 text-left cursor-pointer"
                    >
                      <div className="min-w-0">
                        <div className="text-xs font-medium text-white truncate">{app.label}</div>
                        <div className="text-[10px] font-mono text-[#7DD3FC]/65 truncate">
                          {app.pkg}
                        </div>
                      </div>
                      <div
                        className={`w-4 h-4 rounded flex items-center justify-center border shrink-0 ${
                          checked
                            ? 'bg-[#38BDF8] border-[#38BDF8] text-[#001D3D]'
                            : 'border-[#38BDF8]/50'
                        }`}
                      >
                        {checked && <Check className="w-3 h-3" />}
                      </div>
                    </button>
                  );
                })}
            </div>
            <div className="flex justify-end pt-1">
              <button
                type="button"
                onClick={() => setIsBankGuardDialogOpen(false)}
                className="px-4 py-2 text-xs font-semibold text-[#001D3D] bg-gradient-to-r from-[#7DD3FC] to-[#38BDF8] rounded-xl hover:opacity-95 cursor-pointer"
              >
                Done
              </button>
            </div>
          </div>
        </div>
      )}

      {/* Install Modal */}
      {isInstallModalOpen && (
        <div
          className="fixed inset-0 z-50 bg-black/65 backdrop-blur-xs flex items-center justify-center p-4"
          onClick={() => setIsInstallModalOpen(false)}
        >
          <div
            className="bg-[#012A4A] border border-[#38BDF8]/60 rounded-3xl max-w-lg w-full p-6 space-y-5 shadow-2xl text-white"
            onClick={(e) => e.stopPropagation()}
          >
            <div className="flex items-start justify-between gap-3">
              <div>
                <h2 className="text-lg font-bold text-white">Install AutoHotspot on Your Phone</h2>
                <p className="text-xs text-[#BAE6FD] mt-0.5">
                  Download the Android project ZIP and follow the 3-step install guide.
                </p>
              </div>
              <button
                onClick={() => setIsInstallModalOpen(false)}
                className="p-1.5 text-[#BAE6FD] hover:bg-[#38BDF8]/20 rounded-lg cursor-pointer"
              >
                <X className="w-4 h-4" />
              </button>
            </div>

            <div className="space-y-3">
              <div className="p-4 rounded-2xl bg-[#023E73]/60 border border-[#38BDF8]/50 space-y-2.5">
                <div className="text-sm font-bold text-white">
                  1. Native Android App (.APK Project ZIP)
                </div>
                <p className="text-xs text-[#BAE6FD] leading-relaxed">
                  Push to GitHub to run JUnit self-tests and compile{' '}
                  <code className="font-mono text-white">AutoHotspot-debug.apk</code>. Because the
                  app uses <code className="font-mono text-white">HotspotAccessibilityService</code>
                  , pause Play Protect once in Play Store settings during install (or use{' '}
                  <code className="font-mono text-white">adb install</code>), then turn Play Protect
                  right back ON.
                </p>
                <button
                  onClick={handleDownloadAndroidProjectZip}
                  disabled={isZipDownloading}
                  className="w-full py-2.5 px-4 text-xs font-bold text-[#001D3D] bg-gradient-to-r from-[#7DD3FC] to-[#38BDF8] rounded-full hover:opacity-95 transition-opacity flex items-center justify-center gap-2 cursor-pointer"
                >
                  <Download className="w-4 h-4" />
                  <span>Download AutoHotspot-Android-Project.zip</span>
                </button>
              </div>

              <div className="p-4 rounded-2xl bg-[#023E73]/40 border border-[#38BDF8]/35 space-y-2">
                <div className="text-sm font-bold text-white">2. Companion Web Preview (PWA)</div>
                {isPwaInstalled ? (
                  <p className="text-xs text-[#7DD3FC]">Installed on your home screen.</p>
                ) : isPwaInstallable ? (
                  <button
                    onClick={async () => {
                      await triggerPwaInstall();
                      setIsInstallModalOpen(false);
                    }}
                    className="w-full py-2.5 px-4 text-xs font-semibold text-white border border-[#38BDF8] rounded-full hover:bg-[#38BDF8]/20 transition-colors cursor-pointer"
                  >
                    Add Companion Preview to Home Screen
                  </button>
                ) : (
                  <p className="text-xs text-[#BAE6FD]">
                    {isIOS
                      ? 'In Safari: tap Share → Add to Home Screen.'
                      : 'In Chrome on Android: tap Menu (⋮) → Install app.'}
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
