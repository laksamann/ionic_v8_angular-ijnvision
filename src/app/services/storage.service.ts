import { Injectable } from '@angular/core';
import { Preferences } from '@capacitor/preferences';
import type { DeviceConfig, DeviceCreds } from '../models/types';

const KEYS = {
  serverUrl: 'kiosk:serverUrl',
  creds: 'kiosk:deviceCreds',
  urlOverride: 'kiosk:urlOverride',
  hostname: 'kiosk:hostname',
  displayModeId: 'kiosk:displayModeId',
  zoomOverride: 'kiosk:zoomOverride',
  rotationDegrees: 'kiosk:rotationDegrees',
  lastRemoteConfig: 'kiosk:lastRemoteConfig',
  pendingDisconnectReason: 'kiosk:pendingDisconnectReason',
} as const;

@Injectable({ providedIn: 'root' })
export class StorageService {
  async getServerUrl(): Promise<string | null> {
    const { value } = await Preferences.get({ key: KEYS.serverUrl });
    return value;
  }
  async setServerUrl(url: string): Promise<void> {
    await Preferences.set({ key: KEYS.serverUrl, value: url });
  }

  async getCreds(): Promise<DeviceCreds | null> {
    const { value } = await Preferences.get({ key: KEYS.creds });
    if (!value) return null;
    try {
      const creds: unknown = JSON.parse(value);
      if (creds && typeof creds === 'object' &&
          'deviceId' in creds && typeof creds.deviceId === 'string' && creds.deviceId.trim() &&
          'token' in creds && typeof creds.token === 'string' && creds.token.trim()) {
        return { deviceId: creds.deviceId, token: creds.token };
      }
    } catch {
      // A damaged preference must not prevent registration on the next launch.
    }
    await this.clearCreds();
    return null;
  }
  async setCreds(creds: DeviceCreds): Promise<void> {
    await Preferences.set({ key: KEYS.creds, value: JSON.stringify(creds) });
  }
  async clearCreds(): Promise<void> {
    await Preferences.remove({ key: KEYS.creds });
  }

  async getLastRemoteConfig(): Promise<DeviceConfig | null> {
    const { value } = await Preferences.get({ key: KEYS.lastRemoteConfig });
    if (!value) return null;
    try {
      return JSON.parse(value) as DeviceConfig;
    } catch {
      await Preferences.remove({ key: KEYS.lastRemoteConfig });
      return null;
    }
  }

  async setLastRemoteConfig(config: DeviceConfig): Promise<void> {
    await Preferences.set({ key: KEYS.lastRemoteConfig, value: JSON.stringify(config) });
  }

  async clearLastRemoteConfig(): Promise<void> {
    await Preferences.remove({ key: KEYS.lastRemoteConfig });
  }

  async getPendingDisconnectReason(): Promise<'network_lost' | 'app_backgrounded' | null> {
    const { value } = await Preferences.get({ key: KEYS.pendingDisconnectReason });
    return value === 'network_lost' || value === 'app_backgrounded' ? value : null;
  }

  async setPendingDisconnectReason(reason: 'network_lost' | 'app_backgrounded' | null): Promise<void> {
    if (reason) await Preferences.set({ key: KEYS.pendingDisconnectReason, value: reason });
    else await Preferences.remove({ key: KEYS.pendingDisconnectReason });
  }

  /** Legacy keys retained only to migrate installs made before two-way sync. */
  async getUrlOverride(): Promise<string | null> {
    const { value } = await Preferences.get({ key: KEYS.urlOverride });
    return value;
  }
  async setUrlOverride(url: string | null): Promise<void> {
    if (url) await Preferences.set({ key: KEYS.urlOverride, value: url });
    else await Preferences.remove({ key: KEYS.urlOverride });
  }

  async getHostname(): Promise<string | null> {
    const { value } = await Preferences.get({ key: KEYS.hostname });
    return value;
  }
  async setHostname(hostname: string): Promise<void> {
    await Preferences.set({ key: KEYS.hostname, value: hostname });
  }

  /** A manually-picked display mode (from the settings screen) wins over
   * auto-selecting the highest available resolution, until cleared. */
  async getDisplayModeId(): Promise<number | null> {
    const { value } = await Preferences.get({ key: KEYS.displayModeId });
    return value ? Number(value) : null;
  }
  async setDisplayModeId(modeId: number | null): Promise<void> {
    if (modeId !== null) await Preferences.set({ key: KEYS.displayModeId, value: String(modeId) });
    else await Preferences.remove({ key: KEYS.displayModeId });
  }

  /** Legacy zoom override retained only to migrate older installs. */
  async getZoomOverride(): Promise<number | null> {
    const { value } = await Preferences.get({ key: KEYS.zoomOverride });
    return value ? Number(value) : null;
  }
  async setZoomOverride(percent: number | null): Promise<void> {
    if (percent !== null) await Preferences.set({ key: KEYS.zoomOverride, value: String(percent) });
    else await Preferences.remove({ key: KEYS.zoomOverride });
  }

  /** Manual content rotation (0/90/180/270) — persisted so it survives
   * restarts, since it's set once for however the device is physically
   * mounted, not something expected to change often. */
  async getRotationDegrees(): Promise<number> {
    const { value } = await Preferences.get({ key: KEYS.rotationDegrees });
    return value ? Number(value) : 0;
  }
  async setRotationDegrees(degrees: number): Promise<void> {
    await Preferences.set({ key: KEYS.rotationDegrees, value: String(degrees) });
  }
}
