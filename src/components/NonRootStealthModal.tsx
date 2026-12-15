import React, { useState } from 'react';
import {
  X,
  Shield,
  Zap,
  Bell,
  Accessibility,
  Terminal,
  CheckCircle2,
  Sliders,
  ExternalLink,
  Cpu,
  Lock,
} from 'lucide-react';
import { LocateGoSettings } from '../types';
import { NativeAutomationStatus } from '../utils/nativeBridge';
import { Language } from '../utils/i18n';

interface NonRootStealthModalProps {
  settings: LocateGoSettings;
  nativeStatus: NativeAutomationStatus;
  isNativeAndroid: boolean;
  lang: Language;
  initialTab?: 'methods' | 'stealth';
  onClose: () => void;
  onUpdateSettings: (patch: Partial<LocateGoSettings>) => void;
  onOpenAccessibility?: () => void;
  onOpenNotificationListener?: () => void;
  onRequestShizuku?: () => void;
  onOpenShizukuSettings?: () => void;
}

export const NonRootStealthModal: React.FC<NonRootStealthModalProps> = ({
  settings,
  nativeStatus,
  isNativeAndroid,
  lang,
  initialTab = 'methods',
  onClose,
  onUpdateSettings,
  onOpenAccessibility,
  onOpenNotificationListener,
  onRequestShizuku,
  onOpenShizukuSettings,
}) => {
  const [activeTab, setActiveTab] = useState<'methods' | 'stealth'>(initialTab);
  const [notice, setNotice] = useState<string | null>(null);

  const maskEnabled = settings.accessibilityMaskEnabled ?? true;
  const shizukuEnabled = settings.shizukuEnabled ?? false;
  const notifEnabled = settings.notificationAssistEnabled ?? true;
  const rootEnabled = settings.rootModeEnabled ?? false;

  const showTempNotice = (msg: string) => {
    setNotice(msg);
    setTimeout(() => setNotice(null), 2600);
  };

  const activeEngineLabel =
    shizukuEnabled && (nativeStatus.isShizukuAuthorized || !isNativeAndroid)
      ? lang === 'ar'
        ? '⚡ محرك Shizuku (ADB بدون روت)'
        : '⚡ Shizuku Engine (Non-Root ADB)'
      : rootEnabled && (nativeStatus.isRootAvailable || !isNativeAndroid)
        ? lang === 'ar'
          ? '🔓 وضع الروت المباشر (su)'
          : '🔓 Direct Root Shell (su)'
        : lang === 'ar'
          ? `🛡️ إمكانية الوصول + ${maskEnabled ? 'قناع الإخفاء نشط' : 'بدون قناع'}`
          : `🛡️ Accessibility + ${maskEnabled ? 'Mask Active' : 'Standard'}`;

  return (
    <div
      className="fixed inset-0 z-50 flex items-center justify-center p-2 sm:p-4 bg-black/85 backdrop-blur-md animate-fadeIn overflow-y-auto overscroll-contain"
      dir={lang === 'ar' ? 'rtl' : 'ltr'}
    >
      <div className="w-full max-w-2xl bg-[#0b1224] border border-cyan-500/35 rounded-3xl shadow-2xl overflow-hidden flex flex-col max-h-[92dvh] my-auto">
        {/* Top Header */}
        <div className="shrink-0 px-5 py-4 bg-gradient-to-l from-[#0f1c38] via-[#0b1329] to-[#0b1224] border-b border-slate-800 flex items-center justify-between gap-3">
          <div className="flex items-center gap-3">
            <div className="w-10 h-10 rounded-2xl bg-gradient-to-br from-emerald-400 to-cyan-500 text-slate-950 flex items-center justify-center shadow-[0_0_18px_rgba(16,185,129,0.45)]">
              <Zap className="w-5 h-5" />
            </div>
            <div>
              <h2 className="text-base font-black text-white leading-tight">
                {lang === 'ar'
                  ? 'السحب التلقائي بدون روت وإخفاء الأتمتة'
                  : 'Non-Root Automation & Anti-Detection'}
              </h2>
              <p className="text-[11px] text-cyan-300/90 mt-0.5">
                {lang === 'ar'
                  ? 'قراءة الشاشة وشروط المسافة المزدوجة تعمل كما هي مع حماية كاملة'
                  : 'Preserves screen scanning & pickup/delivery distance rules'}
              </p>
            </div>
          </div>

          <button
            type="button"
            onClick={onClose}
            className="w-8 h-8 rounded-full bg-slate-800/90 hover:bg-slate-700 border border-slate-700 flex items-center justify-center text-slate-300 hover:text-white cursor-pointer"
          >
            <X className="w-4 h-4" />
          </button>
        </div>

        {/* Navigation Tabs matching reference UI */}
        <div className="shrink-0 px-5 pt-3 pb-2 bg-[#0b1224] border-b border-slate-800/80 flex flex-wrap items-center justify-between gap-2">
          <div className="flex items-center gap-2">
            <button
              type="button"
              onClick={() => setActiveTab('methods')}
              className={`px-3.5 py-2 rounded-xl text-xs font-extrabold flex items-center gap-1.5 transition-all cursor-pointer border ${
                activeTab === 'methods'
                  ? 'bg-cyan-500/20 text-cyan-300 border-cyan-400/60 shadow-[0_0_12px_rgba(34,211,238,0.2)]'
                  : 'bg-slate-900/80 text-slate-400 border-slate-800 hover:text-slate-200'
              }`}
            >
              <Zap className="w-3.5 h-3.5" />
              <span>{lang === 'ar' ? 'طرق التشغيل بدون روت' : 'Non-Root Methods'}</span>
            </button>

            <button
              type="button"
              onClick={() => setActiveTab('stealth')}
              className={`px-3.5 py-2 rounded-xl text-xs font-extrabold flex items-center gap-1.5 transition-all cursor-pointer border ${
                activeTab === 'stealth'
                  ? 'bg-emerald-500/20 text-emerald-300 border-emerald-400/60 shadow-[0_0_12px_rgba(16,185,129,0.2)]'
                  : 'bg-slate-900/80 text-slate-400 border-slate-800 hover:text-slate-200'
              }`}
            >
              <Sliders className="w-3.5 h-3.5" />
              <span>{lang === 'ar' ? 'إعدادات إخفاء الأتمتة' : 'Stealth & Masking'}</span>
            </button>
          </div>

          <span className="px-3 py-1 rounded-xl bg-emerald-950/60 border border-emerald-500/40 text-emerald-300 text-[11px] font-bold flex items-center gap-1.5">
            <CheckCircle2 className="w-3.5 h-3.5" />
            <span>
              {rootEnabled
                ? lang === 'ar'
                  ? 'وضع الروت الاختياري'
                  : 'Root Mode Enabled'
                : lang === 'ar'
                  ? 'بدون روت (آمن 100%)'
                  : 'Non-Root (100% Safe)'}
            </span>
          </span>
        </div>

        {/* Notice Toast */}
        {notice && (
          <div className="mx-5 mt-3 px-3.5 py-2 rounded-xl bg-cyan-950/80 border border-cyan-400/50 text-cyan-200 text-xs font-bold text-center">
            {notice}
          </div>
        )}

        {/* Scrollable Content */}
        <div className="flex-1 overflow-y-auto p-5 space-y-4">
          {activeTab === 'methods' ? (
            <>
              {/* Hero Banner */}
              <div className="rounded-2xl bg-gradient-to-l from-[#101c3d] to-[#0f172f] border border-indigo-500/30 p-4 flex flex-col sm:flex-row sm:items-center justify-between gap-3">
                <div className="space-y-1">
                  <div className="text-[11px] text-cyan-300 font-bold flex items-center gap-1.5">
                    <span className="w-2 h-2 rounded-full bg-cyan-400" />
                    <span>
                      {lang === 'ar'
                        ? 'بدون روت • بدون فتح بوتلودر • حماية كاملة للضمان'
                        : 'No Root • No Bootloader Unlock • Warranty Safe'}
                    </span>
                  </div>
                  <h3 className="text-lg font-black text-white">
                    {lang === 'ar'
                      ? 'تشغيل السحب التلقائي بدون روت (Non-Root Mode)'
                      : 'Non-Root Auto-Swipe Engine'}
                  </h3>
                  <p className="text-xs text-slate-300 leading-relaxed">
                    {lang === 'ar'
                      ? 'يمكنك الاعتماد على خدمات الوصول، أو دمج Shizuku (عبر ADB اللاسلكي) ومستمع الإشعارات لتنفيذ السحب بدون اكتشاف، مع بقاء قراءة الشاشة وحدود المسافة المزدوجة كما هي.'
                      : 'Combine Accessibility screen reading with Shizuku wireless ADB touch injection and Notification Listener while preserving all distance filtering rules.'}
                  </p>
                </div>

                <div className="shrink-0 px-3.5 py-2.5 rounded-xl bg-[#0a1329] border border-cyan-500/30 text-center min-w-[140px]">
                  <div className="text-[10px] text-slate-400 mb-0.5">
                    {lang === 'ar' ? 'المحرك النشط' : 'Active Engine'}
                  </div>
                  <div className="text-xs font-extrabold text-emerald-300">{activeEngineLabel}</div>
                </div>
              </div>

              {/* 3 Main Non-Root Method Cards */}
              <div className="grid grid-cols-1 md:grid-cols-3 gap-3">
                {/* Method 1: Accessibility API */}
                <div className="rounded-2xl bg-[#101933] border border-slate-700/80 p-4 flex flex-col justify-between gap-3">
                  <div>
                    <div className="flex items-center justify-between mb-2">
                      <span className="px-2 py-0.5 rounded-lg bg-cyan-950/80 border border-cyan-500/30 text-cyan-300 text-[10px] font-bold">
                        {lang === 'ar' ? 'الطريقة الأولى' : 'Method 1'}
                      </span>
                      <Accessibility className="w-4 h-4 text-cyan-400" />
                    </div>
                    <h4 className="text-sm font-black text-white mb-1">
                      {lang === 'ar' ? 'خدمات الوصول (Accessibility API)' : 'Accessibility API'}
                    </h4>
                    <p className="text-[11px] text-slate-300/90 leading-relaxed">
                      {lang === 'ar'
                        ? 'لقراءة شاشة الطلبات، استخراج مسافة المطعم والعميل، وتنفيذ السحب تلقائياً بدون روت.'
                        : 'Reads order cards, checks restaurant/customer distances, and dispatches gestures.'}
                    </p>
                  </div>

                  <div className="pt-2 border-t border-slate-800 space-y-2">
                    <div className="flex items-center justify-between text-[11px]">
                      <span className="text-slate-400">{lang === 'ar' ? 'الحالة:' : 'Status:'}</span>
                      <span
                        className={`font-bold ${
                          nativeStatus.isAccessibilityEnabled ? 'text-emerald-400' : 'text-amber-300'
                        }`}
                      >
                        {nativeStatus.isAccessibilityEnabled
                          ? lang === 'ar'
                            ? 'مفعلة ✅'
                            : 'Enabled ✅'
                          : isNativeAndroid
                            ? lang === 'ar'
                              ? 'يلزم التفعيل ⚡'
                              : 'Needs Enable ⚡'
                            : lang === 'ar'
                              ? 'أساسية لقراءة الشاشة'
                              : 'Core Screen Reader'}
                      </span>
                    </div>
                    <button
                      type="button"
                      onClick={() => {
                        if (isNativeAndroid && onOpenAccessibility) {
                          onOpenAccessibility();
                        } else {
                          showTempNotice('افتح إعدادات الهاتف > إمكانية الوصول > تحسين وضوح النص');
                        }
                      }}
                      className="w-full py-2 px-3 rounded-xl bg-slate-800 hover:bg-slate-700 border border-slate-600/60 text-cyan-300 text-xs font-bold flex items-center justify-center gap-1.5 cursor-pointer"
                    >
                      <ExternalLink className="w-3.5 h-3.5" />
                      <span>{lang === 'ar' ? 'فتح إعدادات الوصول' : 'Accessibility Settings'}</span>
                    </button>
                  </div>
                </div>

                {/* Method 2: Shizuku (ADB Wireless Non-Root) */}
                <div
                  className={`rounded-2xl p-4 flex flex-col justify-between gap-3 border transition-all ${
                    shizukuEnabled
                      ? 'bg-[#10203a] border-cyan-400/60 shadow-[0_0_18px_rgba(6,182,212,0.18)]'
                      : 'bg-[#101933] border-slate-700/80'
                  }`}
                >
                  <div>
                    <div className="flex items-center justify-between mb-2">
                      <span className="px-2 py-0.5 rounded-lg bg-cyan-950/80 border border-cyan-500/30 text-cyan-300 text-[10px] font-bold">
                        {lang === 'ar' ? 'الطريقة الثانية' : 'Method 2'}
                      </span>
                      <Cpu className="w-4 h-4 text-cyan-400" />
                    </div>
                    <h4 className="text-sm font-black text-white mb-1">
                      {lang === 'ar'
                        ? 'Shizuku (تصحيح لاسلكي ADB)'
                        : 'Shizuku (Wireless ADB)'}
                    </h4>
                    <p className="text-[11px] text-slate-300/90 leading-relaxed">
                      {lang === 'ar'
                        ? 'يمنح صلاحيات سحب نظامية عبر الواي فاي بدون روت ولا فتح بوتلودر، فلا تكتشفه تطبيقات التوصيل التي تحظر السحب البرمجي.'
                        : 'Injects hardware-level swipes over wireless ADB without root or bootloader unlock.'}
                    </p>
                  </div>

                  <div className="pt-2 border-t border-slate-800 space-y-2">
                    <div className="flex items-center justify-between">
                      <span className="text-[11px] text-slate-300 font-bold">
                        {lang === 'ar' ? 'التفعيل:' : 'Enable:'}
                      </span>
                      <button
                        type="button"
                        onClick={() => {
                          const next = !shizukuEnabled;
                          onUpdateSettings({ shizukuEnabled: next });
                          if (next && isNativeAndroid && onRequestShizuku) {
                            onRequestShizuku();
                          } else {
                            showTempNotice(
                              next
                                ? 'تم تفعيل محرك Shizuku (يرجى ربطه بالتصحيح اللاسلكي في الهاتف)'
                                : 'تم إيقاف محرك Shizuku والعودة للسحب الافتراضي'
                            );
                          }
                        }}
                        className={`relative inline-flex h-6 w-11 shrink-0 cursor-pointer rounded-full p-0.5 transition-colors ${
                          shizukuEnabled ? 'bg-cyan-500' : 'bg-slate-700'
                        }`}
                        role="switch"
                        aria-checked={shizukuEnabled}
                      >
                        <span
                          className={`pointer-events-none inline-block h-5 w-5 rounded-full bg-white shadow transition-transform ${
                            shizukuEnabled ? 'translate-x-0' : '-translate-x-5'
                          }`}
                        />
                      </button>
                    </div>

                    <div className="text-[10px] font-bold">
                      {isNativeAndroid ? (
                        nativeStatus.isShizukuAuthorized ? (
                          <span className="text-emerald-400">
                            {lang === 'ar' ? '● متصل ومصرّح وجاهز للسحب ✅' : '● Connected & Authorized ✅'}
                          </span>
                        ) : nativeStatus.isShizukuRunning ? (
                          <span className="text-amber-300">
                            {lang === 'ar' ? '● Shizuku يعمل — اضغط لمنح الإذن' : '● Shizuku Running — Tap Authorize'}
                          </span>
                        ) : (
                          <span className="text-slate-400">
                            {lang === 'ar'
                              ? '● فعّل Shizuku بالتصحيح اللاسلكي ثم اطلب الإذن'
                              : '● Start Shizuku via Wireless Debugging'}
                          </span>
                        )
                      ) : (
                        <span className="text-cyan-300/90">
                          {lang === 'ar'
                            ? '● مدمج في APK (بديل السحب المقاوم للحظر)'
                            : '● Built into APK for protected apps'}
                        </span>
                      )}
                    </div>

                    <div className="grid grid-cols-2 gap-1.5">
                      <button
                        type="button"
                        onClick={() => {
                          if (isNativeAndroid && onRequestShizuku) {
                            onRequestShizuku();
                          } else {
                            showTempNotice('في تطبيق الأندرويد يطلب إذن Shizuku مباشرة');
                          }
                        }}
                        className="py-1.5 px-2 rounded-lg bg-cyan-600/30 hover:bg-cyan-600/40 border border-cyan-500/40 text-cyan-200 text-[10px] font-bold cursor-pointer"
                      >
                        {lang === 'ar' ? 'منح الإذن ⚡' : 'Authorize'}
                      </button>
                      <button
                        type="button"
                        onClick={() => {
                          if (isNativeAndroid && onOpenShizukuSettings) {
                            onOpenShizukuSettings();
                          } else {
                            showTempNotice('افتح تطبيق Shizuku أو خيارات المطور > تصحيح USB اللاسلكي');
                          }
                        }}
                        className="py-1.5 px-2 rounded-lg bg-slate-800 hover:bg-slate-700 border border-slate-600/60 text-slate-200 text-[10px] font-bold cursor-pointer"
                      >
                        {lang === 'ar' ? 'فتح Shizuku ⚙️' : 'Open Shizuku'}
                      </button>
                    </div>
                  </div>
                </div>

                {/* Method 3: Notification Listener */}
                <div
                  className={`rounded-2xl p-4 flex flex-col justify-between gap-3 border transition-all ${
                    notifEnabled
                      ? 'bg-[#10203a] border-emerald-500/50'
                      : 'bg-[#101933] border-slate-700/80'
                  }`}
                >
                  <div>
                    <div className="flex items-center justify-between mb-2">
                      <span className="px-2 py-0.5 rounded-lg bg-cyan-950/80 border border-cyan-500/30 text-cyan-300 text-[10px] font-bold">
                        {lang === 'ar' ? 'الطريقة الثالثة' : 'Method 3'}
                      </span>
                      <Bell className="w-4 h-4 text-emerald-400" />
                    </div>
                    <h4 className="text-sm font-black text-white mb-1">
                      {lang === 'ar'
                        ? 'مستمع الإشعارات (Notification Listener)'
                        : 'Notification Listener'}
                    </h4>
                    <p className="text-[11px] text-slate-300/90 leading-relaxed">
                      {lang === 'ar'
                        ? 'التقاط إشعارات طلبات التوصيل الواردة فوراً في أجزاء من الثانية لتحفيز الفحص مع تطبيق شروط المسافة.'
                        : 'Detects incoming order notifications instantly and triggers burst screen evaluation.'}
                    </p>
                  </div>

                  <div className="pt-2 border-t border-slate-800 space-y-2">
                    <div className="flex items-center justify-between">
                      <span className="text-[11px] text-slate-300 font-bold">
                        {lang === 'ar' ? 'التفعيل:' : 'Enable:'}
                      </span>
                      <button
                        type="button"
                        onClick={() => onUpdateSettings({ notificationAssistEnabled: !notifEnabled })}
                        className={`relative inline-flex h-6 w-11 shrink-0 cursor-pointer rounded-full p-0.5 transition-colors ${
                          notifEnabled ? 'bg-emerald-500' : 'bg-slate-700'
                        }`}
                        role="switch"
                        aria-checked={notifEnabled}
                      >
                        <span
                          className={`pointer-events-none inline-block h-5 w-5 rounded-full bg-white shadow transition-transform ${
                            notifEnabled ? 'translate-x-0' : '-translate-x-5'
                          }`}
                        />
                      </button>
                    </div>

                    <button
                      type="button"
                      onClick={() => {
                        if (isNativeAndroid && onOpenNotificationListener) {
                          onOpenNotificationListener();
                        } else {
                          showTempNotice('افتح إعدادات الهاتف > الوصول للإشعارات > عارض النصوص');
                        }
                      }}
                      className="w-full py-2 px-3 rounded-xl bg-slate-800 hover:bg-slate-700 border border-slate-600/60 text-emerald-300 text-xs font-bold flex items-center justify-center gap-1.5 cursor-pointer"
                    >
                      <Bell className="w-3.5 h-3.5" />
                      <span>
                        {nativeStatus.isNotificationListenerEnabled
                          ? lang === 'ar'
                            ? 'صلاحية الإشعارات مفعلة ✅'
                            : 'Permission Granted ✅'
                          : lang === 'ar'
                            ? 'منح صلاحية الإشعارات ⚡'
                            : 'Grant Notification Access ⚡'}
                      </span>
                    </button>
                  </div>
                </div>
              </div>

              {/* Optional Root Section */}
              <div className="rounded-2xl bg-[#111930] border border-amber-500/30 p-4 flex items-center justify-between gap-3">
                <div className="flex items-start gap-3">
                  <div className="p-2 rounded-xl bg-amber-500/10 border border-amber-500/30 text-amber-300 shrink-0 mt-0.5">
                    <Terminal className="w-4 h-4" />
                  </div>
                  <div>
                    <div className="flex items-center gap-2 flex-wrap">
                      <h4 className="text-sm font-bold text-white">
                        {lang === 'ar'
                          ? 'وضع الروت الاختياري (su) — بدون إلزام بفتح البوتلودر'
                          : 'Optional Root Shell (su)'}
                      </h4>
                      <span
                        className={`text-[10px] px-2 py-0.5 rounded-md font-bold ${
                          nativeStatus.isRootAvailable
                            ? 'bg-emerald-950/70 text-emerald-300 border border-emerald-500/30'
                            : 'bg-slate-800 text-slate-400 border border-slate-700'
                        }`}
                      >
                        {nativeStatus.isRootAvailable
                          ? lang === 'ar'
                            ? 'روت متوفر في الجهاز'
                            : 'Root Detected'
                          : lang === 'ar'
                            ? 'اختياري (الجهاز يعمل بدون روت)'
                            : 'Optional (Non-Root Default)'}
                      </span>
                    </div>
                    <p className="text-[11px] text-slate-400 mt-1">
                      {lang === 'ar'
                        ? 'إذا كان جهازك يحمل صلاحيات روت، يمكنك تفعيل هذا الخيار لتنفيذ السحب عبر su كبديل إضافي عند إيقاف Shizuku.'
                        : 'If your device has su access, enable to inject touches via root shell as an alternative to Shizuku.'}
                    </p>
                  </div>
                </div>

                <button
                  type="button"
                  onClick={() => onUpdateSettings({ rootModeEnabled: !rootEnabled })}
                  className={`relative inline-flex h-6 w-11 shrink-0 cursor-pointer rounded-full p-0.5 transition-colors ${
                    rootEnabled ? 'bg-amber-500' : 'bg-slate-700'
                  }`}
                  role="switch"
                  aria-checked={rootEnabled}
                >
                  <span
                    className={`pointer-events-none inline-block h-5 w-5 rounded-full bg-white shadow transition-transform ${
                      rootEnabled ? 'translate-x-0' : '-translate-x-5'
                    }`}
                  />
                </button>
              </div>
            </>
          ) : (
            /* TAB 2: إعدادات إخفاء الأتمتة */
            <div className="space-y-4">
              <div>
                <h3 className="text-lg font-black text-white">
                  {lang === 'ar'
                    ? 'إعدادات إخفاء أداة السحب عن تطبيقات التوصيل'
                    : 'Automation Stealth & Masking Settings'}
                </h3>
                <p className="text-xs text-slate-400 mt-0.5">
                  {lang === 'ar'
                    ? 'تقوم تطبيقات التوصيل أحياناً باكتشاف أدوات الأتمتة؛ هذا الإعداد يخفي بصمة أداة السحب ويحافظ على قراءة الشاشة والمسافات.'
                    : 'Reduces automation fingerprints while keeping all distance rules intact.'}
                </p>
              </div>

              <div className="rounded-2xl bg-[#101a35] border border-cyan-500/35 p-4 space-y-4">
                <div className="flex items-center justify-between gap-4">
                  <div className="space-y-1">
                    <h4 className="text-sm font-black text-white flex items-center gap-2">
                      <Shield className="w-4 h-4 text-emerald-400" />
                      <span>
                        {lang === 'ar'
                          ? 'قناع إخفاء خدمات الوصول (Accessibility Mask)'
                          : 'Accessibility Mask'}
                      </span>
                    </h4>
                    <p className="text-xs text-slate-300/90 leading-relaxed">
                      {lang === 'ar'
                        ? 'يمنع تطبيقات التوصيل من معرفة أن هناك تطبيقاً خارجياً يستخدم Accessibility للنقر، ويقلل أعلام النظام مع تمرير اللمس عبر Shizuku/Shell عند تفعيله.'
                        : 'Minimizes Accessibility service flags, randomizes gesture paths, and delegates touches via Shizuku when active.'}
                    </p>
                  </div>

                  <button
                    type="button"
                    onClick={() => onUpdateSettings({ accessibilityMaskEnabled: !maskEnabled })}
                    className={`relative inline-flex h-7 w-13 shrink-0 cursor-pointer rounded-full p-0.5 transition-colors ${
                      maskEnabled
                        ? 'bg-cyan-500 shadow-[0_0_12px_rgba(6,182,212,0.5)]'
                        : 'bg-slate-700'
                    }`}
                    role="switch"
                    aria-checked={maskEnabled}
                  >
                    <span
                      className={`pointer-events-none inline-block h-6 w-6 rounded-full bg-white shadow transition-transform ${
                        maskEnabled ? 'translate-x-0' : '-translate-x-6'
                      }`}
                    />
                  </button>
                </div>

                {/* Highlight callout matching screenshot */}
                <div className="rounded-xl bg-[#091229] border border-cyan-500/30 p-3.5 text-xs text-cyan-300 leading-relaxed flex items-start gap-2.5">
                  <Lock className="w-4 h-4 text-cyan-400 shrink-0 mt-0.5" />
                  <span>
                    {lang === 'ar'
                      ? '[+] ملاحظة هامة: عند تفعيل قناع الإخفاء مع Shizuku ومستمع الإشعارات، تظل قراءة الشاشة وفحص مسافة المطعم والعميل تعمل بدقة 100% بينما يتم السحب عبر محاكاة اللمس النظامي بدون أي روت.'
                      : '[+] Note: Screen reading and pickup/delivery distance checks remain 100% active while touch swipes use non-root system input when Shizuku is enabled.'}
                  </span>
                </div>
              </div>

              {/* Active Stealth Protections Summary */}
              <div className="rounded-2xl bg-[#10182f] border border-slate-800 p-4 space-y-2 text-xs">
                <div className="font-bold text-slate-200 mb-1">
                  {lang === 'ar' ? 'الحمايات المدمجة النشطة تلقائياً:' : 'Built-in Active Stealth Layers:'}
                </div>
                <div className="flex items-center gap-2 text-emerald-300">
                  <CheckCircle2 className="w-3.5 h-3.5 shrink-0" />
                  <span>
                    {lang === 'ar'
                      ? 'تمويه هوية التطبيق والخدمة («عارض النصوص / تحسين وضوح النص») في النظام'
                      : 'Stealth system display label & obfuscated package identity'}
                  </span>
                </div>
                <div className="flex items-center gap-2 text-emerald-300">
                  <CheckCircle2 className="w-3.5 h-3.5 shrink-0" />
                  <span>
                    {lang === 'ar'
                      ? 'مسارات لمس منحنية طبيعية بتوقيت متغير وإلغاء جميع سجلات التشخيص (No Logs)'
                      : 'Organic Bézier touch trajectories & stripped release logs'}
                  </span>
                </div>
                <div className="flex items-center gap-2 text-emerald-300">
                  <CheckCircle2 className="w-3.5 h-3.5 shrink-0" />
                  <span>
                    {lang === 'ar'
                      ? `محرك الحقن الحالي: ${activeEngineLabel}`
                      : `Current Input Engine: ${activeEngineLabel}`}
                  </span>
                </div>
              </div>
            </div>
          )}
        </div>

        {/* Footer */}
        <div className="shrink-0 px-5 py-3 bg-[#080e1d] border-t border-slate-800 flex items-center justify-end gap-2">
          <button
            type="button"
            onClick={onClose}
            className="px-5 py-2.5 rounded-xl bg-emerald-500 hover:bg-emerald-400 text-slate-950 text-xs font-black cursor-pointer transition-all"
          >
            {lang === 'ar' ? 'تم وحفظ الإعدادات ✓' : 'Done & Save ✓'}
          </button>
        </div>
      </div>
    </div>
  );
};
