import { App } from '@capacitor/app';
import { Capacitor } from '@capacitor/core';
import { environment } from '../../environments/environment';

/**
 * The version reported to the server must be the one Android actually
 * installed (versionName in android/app/build.gradle). A hand-maintained
 * constant drifts after every release; when it is older than the uploaded
 * APK the server keeps treating the device as outdated and re-queues the
 * same install_apk command. Read it from the native package instead.
 */
let resolved: string | null = null;

export async function resolveAppVersion(): Promise<string> {
  if (resolved) return resolved;
  if (Capacitor.isNativePlatform()) {
    try {
      const info = await App.getInfo();
      if (info.version) resolved = info.version;
    } catch (err) {
      console.log('[kiosk] App.getInfo() failed, using build constant:', err);
    }
  }
  resolved ??= environment.appVersion;
  return resolved;
}

/** Synchronous accessor; valid after resolveAppVersion() has completed. */
export function appVersion(): string {
  return resolved ?? environment.appVersion;
}
