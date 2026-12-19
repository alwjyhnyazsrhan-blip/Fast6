import React, { useState, useEffect } from 'react';
import { 
  Smartphone, 
  Layers, 
  Accessibility, 
  BatteryCharging, 
  Sliders, 
  CheckCircle2, 
  AlertCircle, 
  ExternalLink,
  ShieldCheck,
  Radio,
  RefreshCw,
  Target,
  Zap,
  ScanEye
} from 'lucide-react';
import { getNativeBridge, isRunningInAndroidApp } from '../utils/nativeBridge';
import { LocateGoSettings, LocateGoStatus } from '../types';

interface AndroidNativeControlsProps {
  settings: LocateGoSettings;
  status: LocateGoStatus;
  onTogglePower: () => void;
  onUpdateSettings: (newSettings: Partial<LocateGoSettings>) => void;
}

const TARGET_PACKAGES_INFO = [
  { pkg: 'Sa.lg.android.locate', name: 'Locate Go', label: 'الرئيسي' },
  { pkg: 'sa.lg.android.locatcc', name: 'Locate CC', label: 'كول سنتر' },
  { pkg: 'Sa.lg.android.locati', name: 'Locate I', label: 'فئة I' },
  { pkg: 'sa.lg.android.locatm', name: 'Locate M', label: 'فئة M' },
  { pkg: 'sa.lg.android.locatg', name: 'Locate G', label: 'فئة G' },
  { pkg: 'Sa.lg.android.locatf', name: 'Locate F', label: 'فئة F' },
];

export const AndroidNativeControls: React.FC<AndroidNativeControlsProps> = ({
  settings,
  status,
  onTogglePower,
  onUpdateSettings,
}) => {
  const isAndroid = isRunningInAndroidApp();
  const [nativeStatus, setNativeStatus] = useState<{
    isTrackingRunning?: boolean;
    hasOverlayPermission?: boolean;
    isOverlayShowing?: boolean;
    isAccessibilityEnabled?: boolean;
    currentLatitude?: number | null;
    currentLongitude?: number | null;
    isNativeApp?: boolean;
    androidVersion?: string;
    isRunningInsideVirtual?: boolean;
    virtualContainerInstalled?: boolean;
    virtualContainerPackage?: string;
    virtualContainerDetected?: boolean;
    virtualContainerCanReadNodes?: boolean;
    ocrMode?: string;
    autoOcrEnabled?: boolean;
    isScreenOcrRunning?: boolean;
    screenOcrStatus?: string;
    screenOcrLastSummary?: string;
    screenOcrLastError?: string;
  }>({});

  const refreshNativeState = () => {
    const bridge = getNativeBridge();
    if (bridge) {
      try {
        const res = JSON.parse(bridge.getAndroidStatusJson());
        if (typeof bridge.isAccessibilityEnabled === 'function') {
          res.isAccessibilityEnabled = bridge.isAccessibilityEnabled();
        }
        setNativeStatus(res);
      } catch {
        // Fallback
      }
    }
  };

  useEffect(() => {
    refreshNativeState();
    const timer = setInterval(() => {
      if (!document.hidden) {
        refreshNativeState();
      }
    }, 3000);
    const onVisibility = () => {
      if (!document.hidden) refreshNativeState();
    };
    document.addEventListener('visibilitychange', onVisibility);
    return () => {
      clearInterval(timer);
      document.removeEventListener('visibilitychange', onVisibility);
    };
  }, []);

  const handleOpenAccessibility = () => {
    const bridge = getNativeBridge();
    if (bridge) {
      bridge.openAccessibilitySettings();
    } else {
      alert('متاح فقط عند تشغيل التطبيق داخل بيئة أندرويد (Single App)');
    }
  };

  const handleToggleOverlay = () => {
    const bridge = getNativeBridge();
    if (bridge) {
      bridge.toggleFloatingOverlay();
      setTimeout(refreshNativeState, 500);
    } else {
      alert('متاح فقط عند تشغيل التطبيق داخل بيئة أندرويد (Single App)');
    }
  };

  const handleBatteryOptimization = () => {
    const bridge = getNativeBridge();
    if (bridge) {
      bridge.requestBatteryOptimization();
    } else {
      alert('متاح فقط عند تشغيل التطبيق داخل بيئة أندرويد (Single App)');
    }
  };

  const handleToggleScreenOcr = () => {
    const bridge = getNativeBridge();
    if (bridge && typeof bridge.toggleScreenOcr === 'function') {
      bridge.toggleScreenOcr();
      setTimeout(refreshNativeState, 600);
    } else {
      alert('متاح فقط عند تشغيل النسخة المحدّثة من تطبيق أندرويد');
    }
  };

  const isAutoOcrMode = nativeStatus.ocrMode === 'accessibility_auto';

  const virtualBadge = nativeStatus.screenOcrStatus === 'revoked'
    ? { text: 'توقفت الجلسة بعد القفل ⚠️', cls: 'text-amber-300 bg-amber-950/60 border-amber-500/40' }
    : nativeStatus.screenOcrStatus === 'screen_off'
      ? { text: 'متوقفة مؤقتاً (الشاشة مغلقة)', cls: 'text-slate-300 bg-slate-800/70 border-slate-600/50' }
      : nativeStatus.screenOcrStatus === 'needs_accessibility'
        ? { text: 'يلزم تفعيل إمكانية الوصول', cls: 'text-amber-300 bg-amber-950/60 border-amber-500/40' }
        : nativeStatus.isScreenOcrRunning
          ? {
              text: isAutoOcrMode ? 'قراءة تلقائية نشطة (تستأنف وحدها) ✅' : 'قراءة الشاشة (OCR) نشطة 👁️',
              cls: 'text-emerald-300 bg-emerald-950/60 border-emerald-500/40',
            }
          : nativeStatus.isRunningInsideVirtual
            ? { text: 'يعمل داخل VPhoneOS ✅', cls: 'text-emerald-300 bg-emerald-950/60 border-emerald-500/40' }
            : nativeStatus.virtualContainerDetected && !nativeStatus.virtualContainerCanReadNodes
              ? { text: 'شاشة VPhoneOS معزولة ⚠️', cls: 'text-amber-300 bg-amber-950/60 border-amber-500/40' }
              : nativeStatus.virtualContainerDetected && nativeStatus.virtualContainerCanReadNodes
                ? { text: 'تمت قراءة نافذة المحاكي ✅', cls: 'text-emerald-300 bg-emerald-950/60 border-emerald-500/40' }
                : { text: 'متوافق مع VPhoneOS', cls: 'text-cyan-300 bg-cyan-950/60 border-cyan-500/40' };

  return (
    <div className="bg-gradient-to-br from-[#0e1626] to-[#0a0f1d] border border-cyan-500/30 rounded-2xl p-5 shadow-xl relative overflow-hidden">
      {/* Glow highlight */}
      <div className="absolute -top-12 -right-12 w-32 h-32 bg-cyan-500/10 rounded-full blur-2xl pointer-events-none" />

      <div className="flex flex-col sm:flex-row sm:items-center justify-between gap-3 pb-4 border-b border-slate-800">
        <div className="flex items-center gap-3">
          <div className="w-10 h-10 rounded-xl bg-cyan-500/10 border border-cyan-500/40 flex items-center justify-center text-cyan-400">
            <Smartphone className="w-5 h-5" />
          </div>
          <div>
            <div className="flex items-center gap-2">
              <h3 className="text-base font-bold text-white">إدارة نظام أندرويد المتكاملة (Single App Mode)</h3>
              {isAndroid ? (
                <span className="flex items-center gap-1 text-[11px] px-2 py-0.5 rounded-full bg-emerald-950/70 border border-emerald-500/40 text-emerald-400 font-semibold">
                  <CheckCircle2 className="w-3 h-3" />
                  داخل تطبيق أندرويد
                </span>
              ) : (
                <span className="flex items-center gap-1 text-[11px] px-2 py-0.5 rounded-full bg-slate-800/80 border border-slate-700 text-slate-400">
                  <Radio className="w-3 h-3 text-cyan-400" />
                  محاكاة المتصفح
                </span>
              )}
            </div>
            <p className="text-xs text-slate-400">
              تحكم مباشر بخدمات الهاتف الخلفية، قراءة الشاشة، والنافذة العائمة من نفس واجهة السائق
            </p>
          </div>
        </div>

        {isAndroid && (
          <button
            onClick={refreshNativeState}
            className="flex items-center gap-1.5 text-xs text-cyan-400 hover:text-cyan-300 bg-cyan-950/40 border border-cyan-800/40 px-3 py-1.5 rounded-lg cursor-pointer active:scale-95 transition-all"
          >
            <RefreshCw className="w-3.5 h-3.5" />
            <span>تحديث حالة النظام</span>
          </button>
        )}
      </div>

      {/* Quick Action Grid */}
      <div className="grid grid-cols-1 md:grid-cols-3 gap-3 mt-4">
        {/* Button 1: Accessibility Service */}
        <button
          onClick={handleOpenAccessibility}
          className={`flex flex-col text-right p-3.5 rounded-xl bg-slate-900/80 border transition-all cursor-pointer group ${
            nativeStatus.isAccessibilityEnabled
              ? 'border-emerald-500/40 hover:bg-slate-800/60'
              : 'border-amber-500/40 hover:border-amber-400 bg-amber-950/20 hover:bg-amber-950/30'
          }`}
        >
          <div className="flex items-center justify-between w-full mb-2">
            <div className={`p-2 rounded-lg transition-transform group-hover:scale-105 ${
              nativeStatus.isAccessibilityEnabled ? 'bg-emerald-500/10 text-emerald-400' : 'bg-amber-500/10 text-amber-400'
            }`}>
              <Accessibility className="w-4 h-4" />
            </div>
            <span className={`text-[11px] px-2 py-0.5 rounded-md border ${
              nativeStatus.isAccessibilityEnabled
                ? 'text-emerald-400 bg-emerald-950/50 border-emerald-500/30'
                : 'text-amber-300 bg-amber-950/60 border-amber-500/40 animate-pulse'
            }`}>
              {nativeStatus.isAccessibilityEnabled ? 'الخدمة مفعلة ✅' : 'يلزم التفعيل ⚡'}
            </span>
          </div>
          <span className="text-sm font-semibold text-white mb-0.5">خدمة إمكانية الوصول (قراءة الشاشة)</span>
          <span className="text-[11px] text-slate-400 leading-relaxed">
            {nativeStatus.isAccessibilityEnabled
              ? 'الخدمة نشطة وتعمل الآن، قادرة على قراءة الطلبات والسحب التلقائي.'
              : 'اضغط لفتح إعدادات الهاتف وتفعيل Locate Go للسماح بالسحب التلقائي.'}
          </span>
        </button>

        {/* Button 2: Floating Overlay Pill */}
        <button
          onClick={handleToggleOverlay}
          className="flex flex-col text-right p-3.5 rounded-xl bg-slate-900/80 border border-slate-800 hover:border-cyan-500/40 hover:bg-slate-800/60 transition-all cursor-pointer group"
        >
          <div className="flex items-center justify-between w-full mb-2">
            <div className="p-2 rounded-lg bg-cyan-500/10 text-cyan-400 group-hover:scale-105 transition-transform">
              <Layers className="w-4 h-4" />
            </div>
            <span className={`text-[11px] px-2 py-0.5 rounded-md border ${
              nativeStatus.isOverlayShowing 
                ? 'text-cyan-300 bg-cyan-950/70 border-cyan-500/40' 
                : 'text-slate-400 bg-slate-800/60 border-slate-700'
            }`}>
              {nativeStatus.isOverlayShowing ? 'النافذة نشطة' : 'تفعيل / إيقاف'}
            </span>
          </div>
          <span className="text-sm font-semibold text-white mb-0.5">النافذة العائمة (Overlay Pill)</span>
          <span className="text-[11px] text-slate-400 leading-relaxed">
            ظهور كبسولة عائمة خفيفة وقابلة للتحريك أثناء استخدام تطبيقات التوصيل.
          </span>
        </button>

        {/* Button 3: Battery Optimization */}
        <button
          onClick={handleBatteryOptimization}
          className="flex flex-col text-right p-3.5 rounded-xl bg-slate-900/80 border border-slate-800 hover:border-amber-500/40 hover:bg-slate-800/60 transition-all cursor-pointer group"
        >
          <div className="flex items-center justify-between w-full mb-2">
            <div className="p-2 rounded-lg bg-amber-500/10 text-amber-400 group-hover:scale-105 transition-transform">
              <BatteryCharging className="w-4 h-4" />
            </div>
            <span className="text-[11px] text-amber-400 bg-amber-950/50 px-2 py-0.5 rounded-md border border-amber-500/20">
              استثناء فوري
            </span>
          </div>
          <span className="text-sm font-semibold text-white mb-0.5">استثناء توفير الطاقة</span>
          <span className="text-[11px] text-slate-400 leading-relaxed">
            منع نظام أندرويد من قتل خدمة الخلفية عند قفل شاشة الهاتف.
          </span>
        </button>
      </div>

      {/* VPhoneOS Virtual Phone Compatibility & Host Screen OCR Card */}
      <div className="mt-4 p-3.5 rounded-xl bg-slate-900/75 border border-indigo-500/35">
        <div className="flex flex-wrap items-center justify-between gap-2 mb-2">
          <div className="flex items-center gap-2">
            <ShieldCheck className="w-4 h-4 text-indigo-400" />
            <span className="text-xs font-bold text-white">قراءة بطاقات Locate Go داخل VPhoneOS</span>
          </div>
          <span className={`text-[11px] px-2 py-0.5 rounded-md border font-semibold ${virtualBadge.cls}`}>
            {virtualBadge.text}
          </span>
        </div>

        <p className="text-[11px] text-slate-300 leading-relaxed mb-3">
          يمكنك الآن تشغيل الأداة على <strong className="text-white">الهاتف الأصلي</strong> وترك Locate Go داخل <strong className="text-white">VPhoneOS</strong> عبر ميزة <strong className="text-cyan-300">قراءة الشاشة (OCR)</strong> المصمّمة لقراءة المسافتين الرقميتين (المطعم والعميل) وزر <strong className="text-white">Reject</strong> وتحديد موقع مقبض السحب الأخضر بدقة عالية، مع بقاء جميع شروط المسافات والرفض/الاختبار كما هي.
        </p>

        <div className="flex flex-col sm:flex-row sm:items-center justify-between gap-2.5 p-2.5 rounded-lg bg-slate-950/80 border border-slate-800">
          <div className="flex flex-col gap-0.5">
            <span className="text-xs font-bold text-white flex items-center gap-1.5">
              <ScanEye className="w-4 h-4 text-cyan-400" />
              <span>قراءة الشاشة (OCR) لـ VPhoneOS</span>
            </span>
            <span className="text-[11px] text-slate-400">
              {nativeStatus.screenOcrStatus === 'needs_accessibility'
                ? 'فعّل خدمة إمكانية الوصول مرة واحدة، وستعمل القراءة التلقائية وتستأنف وحدها بعد كل قفل شاشة بدون أي إذن إضافي.'
                : nativeStatus.screenOcrStatus === 'revoked'
                  ? 'أوقف نظام الهاتف الجلسة بعد قفل الشاشة — اضغط إعادة التفعيل.'
                  : nativeStatus.screenOcrStatus === 'screen_off'
                    ? 'متوقفة مؤقتاً أثناء إطفاء الشاشة وستستأنف تلقائياً فور فتحها بدون أي تدخل منك.'
                    : nativeStatus.screenOcrStatus === 'secure_window'
                      ? 'النافذة الحالية محمية (مثل شاشة القفل) — ستستأنف القراءة تلقائياً عند العودة لـ VPhoneOS.'
                      : nativeStatus.screenOcrLastSummary
                        ? `آخر قراءة: ${nativeStatus.screenOcrLastSummary}`
                        : nativeStatus.screenOcrLastError
                          ? nativeStatus.screenOcrLastError
                          : nativeStatus.isScreenOcrRunning
                            ? isAutoOcrMode
                              ? 'تعمل تلقائياً عبر إمكانية الوصول وتستأنف وحدها بعد فتح الشاشة دون أي نافذة إذن.'
                              : 'تراقب الشاشة الآن بانتظار ظهور بطاقة طلب داخل VPhoneOS...'
                            : isAutoOcrMode
                              ? 'وضع القراءة التلقائية متوقف — اضغط تفعيل لتعمل وتستأنف وحدها بعد قفل الشاشة.'
                              : 'تعمل محلياً على الهاتف الأساسي بإذن التقاط الشاشة وخدمة إمكانية الوصول.'}
            </span>
          </div>
          <button
            onClick={handleToggleScreenOcr}
            className={`px-3.5 py-2 rounded-lg text-xs font-bold transition-all cursor-pointer active:scale-95 whitespace-nowrap ${
              nativeStatus.isScreenOcrRunning
                ? 'bg-rose-600/90 hover:bg-rose-500 text-white border border-rose-400/40'
                : nativeStatus.screenOcrStatus === 'revoked' || nativeStatus.screenOcrStatus === 'needs_accessibility'
                  ? 'bg-amber-500 hover:bg-amber-400 text-slate-950'
                  : 'bg-cyan-500 hover:bg-cyan-400 text-slate-950'
            }`}
          >
            {nativeStatus.isScreenOcrRunning
              ? 'إيقاف قراءة الشاشة'
              : nativeStatus.screenOcrStatus === 'needs_accessibility'
                ? 'تفعيل إمكانية الوصول'
                : nativeStatus.screenOcrStatus === 'revoked'
                  ? 'إعادة تفعيل OCR'
                  : 'تفعيل القراءة التلقائية'}
          </button>
        </div>

        <p className="text-[10.5px] text-amber-300/90 mt-2 leading-relaxed">
          على أندرويد 11 وأحدث (ومنه هواتف سامسونج الحديثة)، تعمل قراءة الشاشة <strong className="text-amber-200">تلقائياً عبر خدمة إمكانية الوصول</strong> فتتوقف أثناء إطفاء الشاشة وتستأنف <strong className="text-amber-200">وحدها فور فتح القفل بدون أي تدخل يدوي</strong>. ولضمان عدم إيقاف النظام لخدمة إمكانية الوصول، اضبط البطارية على <strong className="text-amber-200">غير مقيد</strong> وأضف التطبيق إلى <strong className="text-amber-200">تطبيقات لا توضع في وضع السكون أبداً</strong>.
        </p>

        {/* Swipe Speed Control */}
        <div className="mt-2.5 p-2.5 rounded-lg bg-slate-950/80 border border-slate-800">
          <div className="flex items-center justify-between gap-2 mb-2">
            <span className="text-xs font-bold text-white flex items-center gap-1.5">
              <Sliders className="w-3.5 h-3.5 text-amber-400" />
              <span>سرعة السحب</span>
            </span>
            <span className="text-[11px] font-mono font-bold text-amber-300 bg-amber-950/60 border border-amber-500/30 px-2 py-0.5 rounded-md">
              {Math.max(60, Math.min(850, settings.swipeSpeedMs ?? 350))} مللي ثانية
            </span>
          </div>
          <div className="grid grid-cols-2 sm:grid-cols-4 gap-1.5 mb-2">
            {[
              { label: 'سريع جداً', value: 120 },
              { label: 'سريع', value: 220 },
              { label: 'متوازن', value: 350 },
              { label: 'بطيء وثابت', value: 550 },
            ].map((preset) => {
              const currentSpeed = Math.max(60, Math.min(850, settings.swipeSpeedMs ?? 350));
              const active = currentSpeed === preset.value;
              return (
                <button
                  key={preset.value}
                  type="button"
                  onClick={() => onUpdateSettings({ swipeSpeedMs: preset.value })}
                  className={`px-2 py-1.5 rounded-lg text-[11px] font-bold border transition-all cursor-pointer active:scale-95 ${
                    active
                      ? 'bg-amber-500/20 border-amber-400 text-amber-200'
                      : 'bg-slate-900 border-slate-700 text-slate-300 hover:border-slate-500'
                  }`}
                >
                  {preset.label} ({preset.value})
                </button>
              );
            })}
          </div>
          <input
            type="range"
            min={60}
            max={850}
            step={10}
            value={Math.max(60, Math.min(850, settings.swipeSpeedMs ?? 350))}
            onChange={(e) => onUpdateSettings({ swipeSpeedMs: Number(e.target.value) })}
            className="w-full accent-amber-400 cursor-pointer"
            aria-label="سرعة السحب"
          />
          <div className="flex items-center justify-between text-[10px] text-slate-400 mt-1">
            <span>أسرع (60 ms)</span>
            <span>إذا لم يكتمل الشريط للنهاية في VPhoneOS زِد الرقم</span>
            <span>أثبت (850 ms)</span>
          </div>
        </div>

        <div className="grid grid-cols-1 sm:grid-cols-3 gap-2 text-[11px] mt-2.5">
          <div className="bg-slate-950/70 border border-slate-800 rounded-lg px-2.5 py-2 text-slate-300">
            <strong className="text-indigo-300 block mb-0.5">1. إمكانية الوصول</strong>
            فعّل خدمة إمكانية الوصول على الهاتف الأصلي لتنفيذ السحب أو الرفض.
          </div>
          <div className="bg-slate-950/70 border border-slate-800 rounded-lg px-2.5 py-2 text-slate-300">
            <strong className="text-indigo-300 block mb-0.5">2. تشغيل OCR</strong>
            اضغط «تفعيل قراءة الشاشة (OCR)» ووافق على إذن التقاط الشاشة.
          </div>
          <div className="bg-slate-950/70 border border-slate-800 rounded-lg px-2.5 py-2 text-slate-300">
            <strong className="text-indigo-300 block mb-0.5">3. فتح VPhoneOS</strong>
            افتح Locate Go داخل VPhoneOS واترك البطاقات تُقرأ تلقائياً.
          </div>
        </div>
      </div>

      {/* Target Delivery Applications Matrix */}
      <div className="mt-4 pt-3.5 border-t border-slate-800/80">
        <div className="flex flex-col sm:flex-row sm:items-center justify-between gap-2 mb-2.5">
          <div className="flex items-center gap-2">
            <Target className="w-4 h-4 text-cyan-400" />
            <span className="text-xs font-bold text-white">حزم تطبيقات التوصيل المستهدفة (6 حزم + VPhoneOS - Zero Delay):</span>
          </div>
          <span className="text-[11px] text-teal-300 font-medium flex items-center gap-1">
            <Zap className="w-3 h-3 text-teal-400" />
            المطعم (≤ {settings.maxPickupDistanceKm ?? 1.5} كم) • العميل (≤ {settings.maxDistanceKm ?? 3.0} كم) • سرعة موحدة فائقة تلقائية
          </span>
        </div>

        <div className="grid grid-cols-2 sm:grid-cols-3 lg:grid-cols-6 gap-2">
          {TARGET_PACKAGES_INFO.map((item) => (
            <div
              key={item.pkg}
              className="bg-slate-900/90 border border-slate-800 hover:border-cyan-500/40 rounded-xl p-2.5 flex flex-col justify-between transition-colors"
            >
              <div className="flex items-center justify-between gap-1 mb-1">
                <span className="text-xs font-bold text-white">{item.name}</span>
                <span className="text-[10px] px-1.5 py-0.5 rounded bg-cyan-950/70 border border-cyan-500/30 text-cyan-300 font-mono">
                  {item.label}
                </span>
              </div>
              <span className="text-[10px] font-mono text-slate-400 truncate dir-ltr select-all" title={item.pkg}>
                {item.pkg}
              </span>
              <div className="mt-1.5 pt-1.5 border-t border-slate-800/60 flex items-center justify-between text-[10px]">
                <span className="text-emerald-400 flex items-center gap-1">
                  <span className="w-1.5 h-1.5 rounded-full bg-emerald-400" />
                  مراقب لحظياً
                </span>
                <span className="text-teal-300 font-bold">سحب فائق ⚡</span>
              </div>
            </div>
          ))}
        </div>
      </div>

      {/* Live System Diagnostics Sub-bar */}
      <div className="mt-3.5 pt-3 border-t border-slate-800/70 flex flex-wrap items-center justify-between gap-2 text-xs text-slate-400 font-mono">
        <div className="flex items-center gap-2">
          <span className="w-2 h-2 rounded-full bg-cyan-400 animate-pulse" />
          <span>حالة خدمة أندرويد: {status.isRunning ? 'نشطة ومتصلة' : 'متوقفة'}</span>
        </div>
        <div className="flex flex-wrap items-center gap-3">
          <span>نطاق العميل: <strong className="text-emerald-400 font-bold">{settings.maxDistanceKm ?? 3.0} كم</strong></span>
          <span>•</span>
          <span>نطاق المطعم: <strong className="text-teal-400 font-bold">{settings.maxPickupDistanceKm ?? 1.5} كم</strong></span>
          <span>•</span>
          <span>القبول التلقائي: <strong className={settings.autoAccept ? 'text-emerald-400' : 'text-slate-400'}>{settings.autoAccept ? 'مفعل' : 'معطل'}</strong></span>
          <span>•</span>
          <span>الرفض التلقائي: <strong className={settings.autoReject ? 'text-rose-400' : 'text-slate-400'}>{settings.autoReject ? 'مفعل' : 'معطل'}</strong></span>
          {settings.testMode && (
            <>
              <span>•</span>
              <span className="text-amber-300 font-bold">وضع الاختبار: مفعل 🧪</span>
            </>
          )}
        </div>
      </div>
    </div>
  );
};
