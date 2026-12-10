import { registerPlugin } from '@capacitor/core';

export interface LockdownStatus {
  deviceOwner: boolean;
  locked: boolean;
  requested: boolean;
  recoveryOverride: boolean;
  message: string;
}
export const KioskLockdown = registerPlugin<{
  setEnabled(options: {enabled: boolean}): Promise<LockdownStatus>;
  getStatus(): Promise<LockdownStatus>;
  requestEmergencyUnlock(): Promise<{unlocked:boolean;message:string}>;
}>('KioskLockdown');
