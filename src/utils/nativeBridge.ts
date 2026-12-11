/**
 * LocateGoNativeBridge TypeScript Interface & Helpers
 * يتيح لواجهة React التفاعل مباشرة وبشكل سلس مع طبقة نظام أندرويد الأصيلة.
 */

export interface LocateGoNativeInterface {
  getSettingsJson(): string;
  saveSettings(settingsJsonStr: string): boolean;
  setTrackingActive(active: boolean): void;
  getAndroidStatusJson(): string;
  openAccessibilitySettings(): void;
  isAccessibilityEnabled?(): boolean;
  openNotificationListenerSettings?(): void;
  isNotificationListenerEnabled?(): boolean;
  requestShizukuPermission?(): boolean;
  openShizukuSettings?(): void;
  toggleFloatingOverlay(): void;
  requestBatteryOptimization(): void;
  showToast(message: string): void;
  getDeviceId?(): string;
  setDeviceId?(newId: string): boolean;
  getSecurityStatusJson?(): string;
  killAllServices?(): boolean;
  stopAllServices?(): boolean;
  isVipLicensed?(): boolean;
  setVipLicensed?(licensed: boolean): boolean;
  getLocalOrdersJson?(): string;
  clearLocalOrders?(): boolean;
}

export interface NativeAutomationStatus {
  isAccessibilityEnabled: boolean;
  isNotificationListenerEnabled: boolean;
  isShizukuInstalled: boolean;
  isShizukuRunning: boolean;
  isShizukuAuthorized: boolean;
  isShizukuReady: boolean;
  isRootAvailable: boolean;
  activeInputEngine: 'shizuku' | 'root' | 'accessibility';
}

declare global {
  interface Window {
    LocateGoNative?: LocateGoNativeInterface;
    onLocateGoNativeSync?: (state: {
      isNativeApp: boolean;
      isVipLicensed?: boolean;
      isTrackingRunning: boolean;
      isOverlayShowing: boolean;
      isAccessibilityEnabled?: boolean;
      isNotificationListenerEnabled?: boolean;
      isShizukuInstalled?: boolean;
      isShizukuRunning?: boolean;
      isShizukuAuthorized?: boolean;
      isShizukuReady?: boolean;
      isRootAvailable?: boolean;
      activeInputEngine?: 'shizuku' | 'root' | 'accessibility';
      lat: number;
      lng: number;
      autoAccept?: boolean;
      autoReject?: boolean;
      testMode?: boolean;
      distanceRuleEnabled?: boolean;
      notificationAssistEnabled?: boolean;
      accessibilityMaskEnabled?: boolean;
      shizukuEnabled?: boolean;
      rootModeEnabled?: boolean;
      maxPickupDistanceKm?: number;
      maxDistanceKm?: number;
    }) => void;
    onLocateGoDecisionLogged?: (order: any) => void;
  }
}

export const isRunningInAndroidApp = (): boolean => {
  return typeof window !== 'undefined' && !!window.LocateGoNative;
};

export const getNativeBridge = (): LocateGoNativeInterface | null => {
  if (typeof window !== 'undefined' && window.LocateGoNative) {
    return window.LocateGoNative;
  }
  return null;
};
