import React, { useState, useEffect, useRef } from 'react';
import { X, Check } from 'lucide-react';
import { LocateGoSettings, LocateGoStatus } from '../types';
import { Language, translations } from '../utils/i18n';

interface LocateAssistantModalProps {
  settings: LocateGoSettings;
  status: LocateGoStatus;
  onClose?: () => void;
  onTogglePower: () => void;
  onUpdateSettings: (newSettings: Partial<LocateGoSettings>) => void;
  isFloating?: boolean;
  lang?: Language;
  onLanguageChange?: (lang: Language) => void;
  onLogout?: () => void;
  onOpenNonRootStealth?: (tab?: 'methods' | 'stealth') => void;
}

export const LocateAssistantModal: React.FC<LocateAssistantModalProps> = ({
  settings,
  status,
  onClose,
  onTogglePower,
  onUpdateSettings,
  isFloating = false,
  lang = 'ar',
  onLanguageChange,
  onLogout,
  onOpenNonRootStealth,
}) => {
  const t = translations[lang];
  const [saveToast, setSaveToast] = useState<boolean>(false);
  const [draft, setDraft] = useState<LocateGoSettings>(settings);
  const draftRef = useRef<LocateGoSettings>(settings);
  const lastLocalEditAtRef = useRef<number>(0);

  useEffect(() => {
    if (Date.now() - lastLocalEditAtRef.current > 2500) {
      draftRef.current = settings;
      setDraft(settings);
    }
  }, [settings]);

  const commitDraftPatch = (patch: Partial<LocateGoSettings>) => {
    lastLocalEditAtRef.current = Date.now();
    const nextDraft: LocateGoSettings = { ...draftRef.current, ...patch };
    draftRef.current = nextDraft;
    setDraft(nextDraft);
    onUpdateSettings(patch);
  };

  const isAutoAcceptActive = draft.autoAccept;
  const isAutoRejectActive = draft.autoReject ?? false;
  const isTestModeActive = draft.testMode ?? false;
  const isNotificationAssistActive = draft.notificationAssistEnabled ?? true;
  const isAccessibilityMaskActive = draft.accessibilityMaskEnabled ?? true;
  const isShizukuActive = draft.shizukuEnabled ?? false;
  const isDistanceRuleEnabled = draft.distanceRuleEnabled ?? true;
  const currentPickupKm = draft.maxPickupDistanceKm ?? 1.5;
  const currentDeliveryKm = draft.maxDistanceKm ?? 3.0;
  const currentCardLang = draft.orderCardLanguage ?? lang;

  const handleAdjustPickup = (delta: number) => {
    const base = draftRef.current.maxPickupDistanceKm ?? 1.5;
    const next = Math.max(0.2, Math.min(25, Math.round((base + delta) * 10) / 10));
    commitDraftPatch({ maxPickupDistanceKm: next });
  };

  const handleAdjustDelivery = (delta: number) => {
    const base = draftRef.current.maxDistanceKm ?? 3.0;
    const next = Math.max(0.5, Math.min(25, Math.round((base + delta) * 10) / 10));
    commitDraftPatch({ maxDistanceKm: next });
  };

  const handleCardLangChange = (selectedLang: 'ar' | 'en') => {
    commitDraftPatch({ orderCardLanguage: selectedLang });
  };

  const handleResetDefaults = () => {
    commitDraftPatch({
      autoAccept: true,
      autoReject: false,
      testMode: false,
      notificationAssistEnabled: true,
      accessibilityMaskEnabled: true,
      shizukuEnabled: false,
      rootModeEnabled: false,
      distanceRuleEnabled: true,
      maxPickupDistanceKm: 1.5,
      maxDistanceKm: 3.0,
      swipeSpeedMs: 25,
    });
  };

  const handleSaveSettings = () => {
    const current = draftRef.current;
    commitDraftPatch({
      maxPickupDistanceKm: current.maxPickupDistanceKm ?? 1.5,
      maxDistanceKm: current.maxDistanceKm ?? 3.0,
      autoAccept: current.autoAccept,
      autoReject: current.autoReject ?? false,
      testMode: current.testMode ?? false,
      notificationAssistEnabled: current.notificationAssistEnabled ?? true,
      accessibilityMaskEnabled: current.accessibilityMaskEnabled ?? true,
      shizukuEnabled: current.shizukuEnabled ?? false,
      rootModeEnabled: current.rootModeEnabled ?? false,
      distanceRuleEnabled: current.distanceRuleEnabled ?? true,
      orderCardLanguage: current.orderCardLanguage ?? lang,
      swipeSpeedMs: 25,
    });
    // Show green toast
    setSaveToast(true);
    setTimeout(() => {
      setSaveToast(false);
      if (onClose) onClose();
    }, 1000);
  };

  return (
    <div
      className={`w-full max-w-md mx-auto bg-[#131b34]/98 backdrop-blur-2xl border border-indigo-500/40 rounded-3xl shadow-2xl text-white font-sans select-none relative max-h-[92dvh] sm:max-h-[88vh] flex flex-col overflow-hidden ${
        isFloating ? 'ring-1 ring-cyan-500/40 shadow-[0_0_35px_rgba(6,182,212,0.25)]' : ''
      }`}
      dir={lang === 'ar' ? 'rtl' : 'ltr'}
    >
      {/* Toast Notification: تم حفظ الإعدادات بنجاح (Fixed inside top of modal) */}
      {saveToast && (
        <div className="absolute top-3 left-1/2 -translate-x-1/2 z-50 bg-emerald-950/98 border-2 border-emerald-400 text-emerald-200 px-5 py-2 rounded-full shadow-[0_0_30px_rgba(16,185,129,0.8)] flex items-center gap-2 text-xs font-extrabold animate-bounce">
          <Check className="w-4 h-4 text-emerald-300 stroke-[3]" />
          <span>{t.settingsSavedToast}</span>
        </div>
      )}

      {/* HEADER: L.H Badge + Title + Language switcher + Logout + Close Button (Fixed at Top) */}
      <div className="shrink-0 p-4 pb-2 border-b border-indigo-500/20 bg-[#131b34]">
        <div className="flex items-center justify-between pb-1.5">
          <div className="flex items-center gap-2.5">
            {/* L.H Round Badge */}
            <div className="w-9 h-9 rounded-full bg-emerald-500 flex items-center justify-center font-black text-slate-950 text-xs shadow-[0_0_15px_rgba(16,185,129,0.5)] border-2 border-emerald-300">
              L.H
            </div>
            <h2 className="text-lg font-extrabold tracking-tight text-white">
              {t.helperTitle}
            </h2>
          </div>

          <div className="flex items-center gap-2">
            {/* Language Toggle in Modal */}
            {onLanguageChange && (
              <div className="flex bg-[#0e1528] rounded-xl p-0.5 border border-slate-700">
                <button
                  type="button"
                  onClick={() => onLanguageChange('en')}
                  className={`px-2.5 py-0.5 text-[11px] font-bold rounded-lg transition-all ${
                    lang === 'en' ? 'bg-emerald-500 text-slate-950 shadow-sm' : 'text-slate-400'
                  }`}
                >
                  En
                </button>
                <button
                  type="button"
                  onClick={() => onLanguageChange('ar')}
                  className={`px-2.5 py-0.5 text-[11px] font-bold rounded-lg transition-all ${
                    lang === 'ar' ? 'bg-emerald-500 text-slate-950 shadow-sm' : 'text-slate-400'
                  }`}
                >
                  عربي
                </button>
              </div>
            )}

            {/* Logout in Modal */}
            {onLogout && (
              <button
                type="button"
                onClick={onLogout}
                className="px-2.5 py-1 rounded-xl bg-rose-950/40 border border-rose-500/40 text-rose-300 text-[10px] font-bold hover:bg-rose-900/60"
              >
                {t.logout}
              </button>
            )}

            {onClose && (
              <button
                type="button"
                onClick={onClose}
                className="w-8 h-8 rounded-full bg-slate-800/80 hover:bg-slate-700 border border-slate-700/80 flex items-center justify-center text-slate-300 hover:text-white transition-colors cursor-pointer"
                title="إغلاق"
              >
                <X className="w-4 h-4" />
              </button>
            )}
          </div>
        </div>

        {/* STATUS SUB-HEADER & QUICK MONITORING TOGGLE */}
        <div className="flex items-center justify-between pt-1 gap-2">
          <p
            className={`text-xs font-bold tracking-wide transition-colors ${
              status.isRunning
                ? isTestModeActive
                  ? 'text-amber-400'
                  : 'text-emerald-400 drop-shadow-[0_0_8px_rgba(52,211,153,0.4)]'
                : 'text-rose-400/90'
            }`}
          >
            {status.isRunning
              ? (isTestModeActive ? (lang === 'ar' ? '🧪 وضع الاختبار نشط (رصد بدون نقر)' : '🧪 Test Mode Active') : t.autoAcceptActive)
              : t.autoAcceptStopped}
          </p>
          <button
            type="button"
            onClick={onTogglePower}
            className={`px-3 py-1 rounded-xl text-[11px] font-black transition-all cursor-pointer ${
              status.isRunning
                ? 'bg-rose-600/90 hover:bg-rose-500 text-white'
                : 'bg-emerald-500 hover:bg-emerald-400 text-slate-950'
            }`}
          >
            {status.isRunning ? (lang === 'ar' ? 'إيقاف المراقبة' : 'Stop') : (lang === 'ar' ? 'بدء المراقبة' : 'Start')}
          </button>
        </div>
      </div>

      {/* SCROLLABLE BODY: Contains all the settings cards smoothly */}
      <div className="flex-1 overflow-y-auto overscroll-contain p-4 py-3 space-y-3 custom-scrollbar">
        {/* SECTION 1: الأتمتة (Auto Accept, Auto Reject, Test Mode) */}
        <div className="bg-[#1b2548]/85 rounded-2xl p-3.5 border border-indigo-500/20 shadow-sm space-y-3">
          {/* 1A: القبول التلقائي */}
          <div className="flex items-center justify-between gap-2">
            <div className="text-right">
              <h3 className="text-sm font-bold text-white">{t.autoAcceptToggleTitle}</h3>
              <p className="text-[11px] text-slate-300/80">{t.autoAcceptToggleDesc}</p>
            </div>
            <button
              onClick={() => commitDraftPatch({ autoAccept: !draftRef.current.autoAccept })}
              type="button"
              className={`relative inline-flex h-7 w-13 shrink-0 cursor-pointer rounded-full p-0.5 transition-colors duration-300 ease-in-out focus:outline-none ${
                isAutoAcceptActive
                  ? 'bg-emerald-500 shadow-[0_0_12px_rgba(16,185,129,0.5)]'
                  : 'bg-slate-700'
              }`}
              role="switch"
              aria-checked={isAutoAcceptActive}
            >
              <span
                className={`pointer-events-none inline-block h-6 w-6 transform rounded-full bg-white shadow-md ring-0 transition duration-300 ease-in-out ${
                  isAutoAcceptActive ? 'translate-x-0' : '-translate-x-6'
                }`}
              />
            </button>
          </div>

          {/* 1B: الرفض التلقائي */}
          <div className="flex items-center justify-between gap-2 pt-2.5 border-t border-indigo-500/15">
            <div className="text-right">
              <h3 className="text-sm font-bold text-rose-200">{t.autoRejectToggleTitle}</h3>
              <p className="text-[11px] text-slate-300/80">{t.autoRejectToggleDesc}</p>
            </div>
            <button
              onClick={() => commitDraftPatch({ autoReject: !(draftRef.current.autoReject ?? false) })}
              type="button"
              className={`relative inline-flex h-7 w-13 shrink-0 cursor-pointer rounded-full p-0.5 transition-colors duration-300 ease-in-out focus:outline-none ${
                isAutoRejectActive
                  ? 'bg-rose-500 shadow-[0_0_12px_rgba(244,63,94,0.5)]'
                  : 'bg-slate-700'
              }`}
              role="switch"
              aria-checked={isAutoRejectActive}
            >
              <span
                className={`pointer-events-none inline-block h-6 w-6 transform rounded-full bg-white shadow-md ring-0 transition duration-300 ease-in-out ${
                  isAutoRejectActive ? 'translate-x-0' : '-translate-x-6'
                }`}
              />
            </button>
          </div>

          {/* 1C: وضع الاختبار */}
          <div className="flex items-center justify-between gap-2 pt-2.5 border-t border-indigo-500/15">
            <div className="text-right">
              <h3 className="text-sm font-bold text-amber-200">{t.testModeToggleTitle}</h3>
              <p className="text-[11px] text-slate-300/80">{t.testModeToggleDesc}</p>
            </div>
            <button
              onClick={() => commitDraftPatch({ testMode: !(draftRef.current.testMode ?? false) })}
              type="button"
              className={`relative inline-flex h-7 w-13 shrink-0 cursor-pointer rounded-full p-0.5 transition-colors duration-300 ease-in-out focus:outline-none ${
                isTestModeActive
                  ? 'bg-amber-500 shadow-[0_0_12px_rgba(245,158,11,0.5)]'
                  : 'bg-slate-700'
              }`}
              role="switch"
              aria-checked={isTestModeActive}
            >
              <span
                className={`pointer-events-none inline-block h-6 w-6 transform rounded-full bg-white shadow-md ring-0 transition duration-300 ease-in-out ${
                  isTestModeActive ? 'translate-x-0' : '-translate-x-6'
                }`}
              />
            </button>
          </div>

          {/* 1D: التقاط الإشعارات الذكي */}
          <div className="flex items-center justify-between gap-2 pt-2.5 border-t border-indigo-500/15">
            <div className="text-right">
              <h3 className="text-sm font-bold text-cyan-200">
                {lang === 'ar' ? 'التقاط الإشعارات الذكي 🔔' : 'Smart Notification Assist 🔔'}
              </h3>
              <p className="text-[11px] text-slate-300/80">
                {lang === 'ar'
                  ? 'رصد فوري للعرض عند وصول إشعار الطلب مع بقاء شروط المسافة كما هي'
                  : 'Instant offer trigger on delivery notification while keeping distance rules'}
              </p>
            </div>
            <button
              onClick={() => commitDraftPatch({ notificationAssistEnabled: !(draftRef.current.notificationAssistEnabled ?? true) })}
              type="button"
              className={`relative inline-flex h-7 w-13 shrink-0 cursor-pointer rounded-full p-0.5 transition-colors duration-300 ease-in-out focus:outline-none ${
                isNotificationAssistActive
                  ? 'bg-cyan-500 shadow-[0_0_12px_rgba(6,182,212,0.5)]'
                  : 'bg-slate-700'
              }`}
              role="switch"
              aria-checked={isNotificationAssistActive}
            >
              <span
                className={`pointer-events-none inline-block h-6 w-6 transform rounded-full bg-white shadow-md ring-0 transition duration-300 ease-in-out ${
                  isNotificationAssistActive ? 'translate-x-0' : '-translate-x-6'
                }`}
              />
            </button>
          </div>

          {/* 1E: قناع إخفاء خدمات الوصول */}
          <div className="flex items-center justify-between gap-2 pt-2.5 border-t border-indigo-500/15">
            <div className="text-right">
              <h3 className="text-sm font-bold text-emerald-200">
                {lang === 'ar' ? 'قناع إخفاء الأتمتة 🛡️' : 'Accessibility Mask 🛡️'}
              </h3>
              <p className="text-[11px] text-slate-300/80">
                {lang === 'ar'
                  ? 'يمنع تطبيقات التوصيل من اكتشاف أداة السحب ويخفي بصمة Accessibility'
                  : 'Hides Accessibility automation footprint from delivery apps'}
              </p>
            </div>
            <button
              onClick={() => commitDraftPatch({ accessibilityMaskEnabled: !(draftRef.current.accessibilityMaskEnabled ?? true) })}
              type="button"
              className={`relative inline-flex h-7 w-13 shrink-0 cursor-pointer rounded-full p-0.5 transition-colors duration-300 ease-in-out focus:outline-none ${
                isAccessibilityMaskActive
                  ? 'bg-emerald-500 shadow-[0_0_12px_rgba(16,185,129,0.5)]'
                  : 'bg-slate-700'
              }`}
              role="switch"
              aria-checked={isAccessibilityMaskActive}
            >
              <span
                className={`pointer-events-none inline-block h-6 w-6 transform rounded-full bg-white shadow-md ring-0 transition duration-300 ease-in-out ${
                  isAccessibilityMaskActive ? 'translate-x-0' : '-translate-x-6'
                }`}
              />
            </button>
          </div>

          {/* 1F: محرك Shizuku بدون روت */}
          <div className="flex items-center justify-between gap-2 pt-2.5 border-t border-indigo-500/15">
            <div className="text-right">
              <h3 className="text-sm font-bold text-cyan-200">
                {lang === 'ar' ? 'محرك Shizuku (ADB بدون روت) ⚡' : 'Shizuku Non-Root ADB ⚡'}
              </h3>
              <p className="text-[11px] text-slate-300/80">
                {lang === 'ar'
                  ? 'سحب ونقر على مستوى النظام لتجاوز التطبيقات التي تحظر السحب العادي'
                  : 'System-level touch injection via wireless ADB without root'}
              </p>
            </div>
            <button
              onClick={() => commitDraftPatch({ shizukuEnabled: !(draftRef.current.shizukuEnabled ?? false) })}
              type="button"
              className={`relative inline-flex h-7 w-13 shrink-0 cursor-pointer rounded-full p-0.5 transition-colors duration-300 ease-in-out focus:outline-none ${
                isShizukuActive
                  ? 'bg-cyan-500 shadow-[0_0_12px_rgba(6,182,212,0.5)]'
                  : 'bg-slate-700'
              }`}
              role="switch"
              aria-checked={isShizukuActive}
            >
              <span
                className={`pointer-events-none inline-block h-6 w-6 transform rounded-full bg-white shadow-md ring-0 transition duration-300 ease-in-out ${
                  isShizukuActive ? 'translate-x-0' : '-translate-x-6'
                }`}
              />
            </button>
          </div>

          {onOpenNonRootStealth && (
            <button
              type="button"
              onClick={() => onOpenNonRootStealth('methods')}
              className="w-full mt-1 py-2 px-3 rounded-xl bg-cyan-950/60 hover:bg-cyan-900/70 border border-cyan-500/40 text-cyan-200 text-xs font-bold cursor-pointer"
            >
              {lang === 'ar' ? '🛡️ فتح إدارة Shizuku والروت وقناع الإخفاء' : '🛡️ Manage Shizuku, Root & Stealth Mask'}
            </button>
          )}
        </div>

        {/* SECTION 1.5: تفعيل قاعدة المسافة */}
        <div className="bg-[#1b2548]/85 rounded-2xl p-3.5 border border-indigo-500/20 shadow-sm flex items-center justify-between gap-2">
          <div className="text-right">
            <h3 className="text-sm font-bold text-cyan-200">{t.distanceRuleToggleTitle}</h3>
            <p className="text-[11px] text-slate-300/80">{t.distanceRuleToggleDesc}</p>
          </div>
          <button
            onClick={() => commitDraftPatch({ distanceRuleEnabled: !(draftRef.current.distanceRuleEnabled ?? true) })}
            type="button"
            className={`relative inline-flex h-7 w-13 shrink-0 cursor-pointer rounded-full p-0.5 transition-colors duration-300 ease-in-out focus:outline-none ${
              isDistanceRuleEnabled
                ? 'bg-cyan-500 shadow-[0_0_12px_rgba(6,182,212,0.5)]'
                : 'bg-slate-700'
            }`}
            role="switch"
            aria-checked={isDistanceRuleEnabled}
          >
            <span
              className={`pointer-events-none inline-block h-6 w-6 transform rounded-full bg-white shadow-md ring-0 transition duration-300 ease-in-out ${
                isDistanceRuleEnabled ? 'translate-x-0' : '-translate-x-6'
              }`}
            />
          </button>
        </div>

      {/* SECTION 2: مسافة المطعم (Restaurant Distance Stepper Card) */}
      <div className="bg-[#1b2548]/85 rounded-2xl p-3.5 mb-3 border border-indigo-500/20 shadow-sm text-center">
        <div className="flex items-center justify-center gap-1.5 mb-2 text-slate-200">
          <span className="text-red-400 text-sm">📍</span>
          <h3 className="text-sm font-bold">{t.restaurantDistanceTitle}</h3>
        </div>

        {/* Stepper Buttons Row: [ 1+ ] [ + ] [ 1.5 كم ] [ - ] [ -1 ] */}
        <div className="flex items-center justify-center gap-2 mb-1.5 dir-ltr">
          <button
            onClick={() => handleAdjustPickup(-1.0)}
            className="w-10 h-9 rounded-xl bg-[#23315e] hover:bg-[#2b3c74] active:scale-95 border border-indigo-400/30 font-bold text-xs text-slate-100 flex items-center justify-center transition-all cursor-pointer shadow-sm"
            title="تقليل 1 كم"
          >
            -1
          </button>
          <button
            onClick={() => handleAdjustPickup(-0.5)}
            className="w-10 h-9 rounded-xl bg-[#23315e] hover:bg-[#2b3c74] active:scale-95 border border-indigo-400/30 font-bold text-sm text-slate-100 flex items-center justify-center transition-all cursor-pointer shadow-sm"
            title="تقليل 0.5 كم"
          >
            -
          </button>

          {/* Central Value Display Pill */}
          <div className="min-w-[95px] h-9 px-2.5 rounded-xl bg-[#0e152a] border border-cyan-500/40 flex items-center justify-center shadow-inner font-mono font-extrabold text-sm text-white tracking-wider">
            {currentPickupKm.toFixed(1)} {t.kmUnit}
          </div>

          <button
            onClick={() => handleAdjustPickup(0.5)}
            className="w-10 h-9 rounded-xl bg-[#23315e] hover:bg-[#2b3c74] active:scale-95 border border-indigo-400/30 font-bold text-sm text-slate-100 flex items-center justify-center transition-all cursor-pointer shadow-sm"
            title="زيادة 0.5 كم"
          >
            +
          </button>
          <button
            onClick={() => handleAdjustPickup(1.0)}
            className="w-10 h-9 rounded-xl bg-[#23315e] hover:bg-[#2b3c74] active:scale-95 border border-indigo-400/30 font-bold text-xs text-slate-100 flex items-center justify-center transition-all cursor-pointer shadow-sm"
            title="زيادة 1 كم"
          >
            1+
          </button>
        </div>

        <p className="text-[11px] text-slate-300/80">{t.restaurantDistanceDesc}</p>
      </div>

      {/* SECTION 3: مسافة العميل (Customer Distance Stepper Card) */}
      <div className="bg-[#1b2548]/85 rounded-2xl p-3.5 mb-3 border border-indigo-500/20 shadow-sm text-center">
        <div className="flex items-center justify-center gap-1.5 mb-2 text-slate-200">
          <span className="text-red-400 text-sm">📍</span>
          <h3 className="text-sm font-bold">{t.customerDistanceTitle}</h3>
        </div>

        {/* Stepper Buttons Row: [ 1+ ] [ + ] [ 3.0 كم ] [ - ] [ -1 ] */}
        <div className="flex items-center justify-center gap-2 mb-1.5 dir-ltr">
          <button
            onClick={() => handleAdjustDelivery(-1.0)}
            className="w-10 h-9 rounded-xl bg-[#23315e] hover:bg-[#2b3c74] active:scale-95 border border-indigo-400/30 font-bold text-xs text-slate-100 flex items-center justify-center transition-all cursor-pointer shadow-sm"
            title="تقليل 1 كم"
          >
            -1
          </button>
          <button
            onClick={() => handleAdjustDelivery(-0.5)}
            className="w-10 h-9 rounded-xl bg-[#23315e] hover:bg-[#2b3c74] active:scale-95 border border-indigo-400/30 font-bold text-sm text-slate-100 flex items-center justify-center transition-all cursor-pointer shadow-sm"
            title="تقليل 0.5 كم"
          >
            -
          </button>

          {/* Central Value Display Pill */}
          <div className="min-w-[95px] h-9 px-2.5 rounded-xl bg-[#0e152a] border border-cyan-500/40 flex items-center justify-center shadow-inner font-mono font-extrabold text-sm text-white tracking-wider">
            {currentDeliveryKm.toFixed(1)} {t.kmUnit}
          </div>

          <button
            onClick={() => handleAdjustDelivery(0.5)}
            className="w-10 h-9 rounded-xl bg-[#23315e] hover:bg-[#2b3c74] active:scale-95 border border-indigo-400/30 font-bold text-sm text-slate-100 flex items-center justify-center transition-all cursor-pointer shadow-sm"
            title="زيادة 0.5 كم"
          >
            +
          </button>
          <button
            onClick={() => handleAdjustDelivery(1.0)}
            className="w-10 h-9 rounded-xl bg-[#23315e] hover:bg-[#2b3c74] active:scale-95 border border-indigo-400/30 font-bold text-xs text-slate-100 flex items-center justify-center transition-all cursor-pointer shadow-sm"
            title="زيادة 1 كم"
          >
            1+
          </button>
        </div>

        <p className="text-[11px] text-slate-300/80">{t.customerDistanceDesc}</p>
      </div>

      {/* SECTION 4: السرعة الموحدة الفائقة التلقائية */}
      <div className="bg-[#1b2548]/85 rounded-2xl p-3.5 mb-3 border border-cyan-500/25 shadow-sm text-center">
        <h3 className="text-xs font-bold text-cyan-300 mb-1 flex items-center justify-center gap-1.5">
          <span>⚡</span>
          <span>{t.unifiedSpeedTitle}</span>
        </h3>
        <p className="text-[11px] text-slate-300 leading-relaxed">
          {t.unifiedSpeedDesc}
        </p>
      </div>

      {/* SECTION 5: لغة بطاقة الطلب (Order Card Language) */}
      <div className="bg-[#1b2548]/85 rounded-2xl p-3.5 mb-4 border border-indigo-500/20 shadow-sm">
        <div className="flex items-center justify-between">
          <div className="text-right">
            <h3 className="text-xs font-bold text-slate-200">{t.orderCardLangTitle}</h3>
            <p className="text-[10px] text-slate-400">{t.orderCardLangDesc}</p>
          </div>
          <div className="flex items-center gap-1.5 bg-[#0e152a] p-1 rounded-xl border border-indigo-500/30">
            <button
              type="button"
              onClick={() => handleCardLangChange('en')}
              className={`px-3 py-1 rounded-lg text-xs font-bold transition-all cursor-pointer ${
                currentCardLang === 'en'
                  ? 'bg-emerald-500 text-slate-950 shadow-sm'
                  : 'text-slate-400 hover:text-slate-200'
              }`}
            >
              English
            </button>
            <button
              type="button"
              onClick={() => handleCardLangChange('ar')}
              className={`px-3 py-1 rounded-lg text-xs font-bold transition-all cursor-pointer ${
                currentCardLang === 'ar'
                  ? 'bg-emerald-500 text-slate-950 shadow-sm'
                  : 'text-slate-400 hover:text-slate-200'
              }`}
            >
              العربية
            </button>
          </div>
        </div>
      </div>
      </div>
      {/* Close SCROLLABLE BODY (flex-1 overflow-y-auto) */}

      {/* STICKY FOOTER: أزرار الحفظ وإعادة الضبط ثابتة في الأسفل */}
      <div className="shrink-0 p-4 pt-2.5 pb-3 border-t border-indigo-500/30 bg-[#101728]/98 backdrop-blur-md shadow-[0_-10px_25px_rgba(0,0,0,0.5)] z-20">
        <div className="flex items-center gap-2">
          <button
            type="button"
            onClick={handleSaveSettings}
            className="flex-1 py-3 px-4 rounded-2xl bg-gradient-to-r from-emerald-500 to-teal-500 hover:from-emerald-400 hover:to-teal-400 active:scale-98 text-slate-950 font-black text-sm tracking-wide shadow-[0_0_25px_rgba(16,185,129,0.45)] transition-all cursor-pointer flex items-center justify-center gap-2 border border-emerald-300/40"
          >
            <Check className="w-5 h-5 stroke-[3]" />
            <span>{t.saveSettings}</span>
          </button>
          <button
            type="button"
            onClick={handleResetDefaults}
            className="py-3 px-4 rounded-2xl bg-slate-800 hover:bg-slate-700 border border-slate-600/60 text-slate-200 font-bold text-xs transition-all cursor-pointer"
          >
            {t.resetDefaults}
          </button>
        </div>

        {/* FOOTER SHORTCUT HINT */}
        <p className="text-[10px] text-slate-400 text-center mt-1.5 font-medium leading-relaxed">
          {t.volumeDownHint}
        </p>
      </div>
    </div>
  );
};
