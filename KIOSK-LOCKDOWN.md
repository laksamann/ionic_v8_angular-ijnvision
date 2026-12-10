# Kiosk lockdown setup and recovery

Deploy the updated API and admin, then install an APK containing the native Device Owner receiver. The API schema needs `device_configs.kiosk_lockdown` (default false) and `heartbeats.lockdown_status`. These were applied and verified on default, prod and UAT during development. No TV was provisioned or locked during development.

## Provision one test TV

Keep an authorized ADB connection available and leave the admin switch off until recovery has been tested. Installing the APK does not make it Device Owner.

For the production APK, run from an authorized ADB host:

```sh
adb connect 172.16.99.78:5555
adb -s 172.16.99.78:5555 shell dpm set-device-owner lm.ijn.kiosktvapp/lm.ijn.kiosktvapp.KioskDeviceAdminReceiver
adb -s 172.16.99.78:5555 shell dumpsys device_policy
```

For UAT, the component is `lm.ijn.kiosktvapp.uat/lm.ijn.kiosktvapp.KioskDeviceAdminReceiver`. A TV can have only one Device Owner. Use the full receiver class name: the UAT application ID has a suffix, but the receiver class does not.

The TV firmware must support Device Owner provisioning. Existing accounts, users, setup state or another owner can cause Android to reject this command. Read the reported reason; do not reset the TV automatically. A factory reset may be required for proper provisioning and is a separate administrator decision.

## Lock and unlock from admin

On the device detail page, enable **Device config → Kiosk security → Kiosk lockdown**, then save. The TV applies the allowlist and enters Lock Task mode only if this app is Device Owner. The status badge reports the TV's actual state separately from the requested switch position. Unprovisioned TVs never fall back to user-exitable screen pinning.

Disable the same switch and save to unlock. Changes arrive through WebSocket or queued-command heartbeat delivery when HTTP is available. Device state returns with the normal heartbeat, typically within 15 seconds. The settings page keeps this communication alive.

Lockdown persists when this app resumes/restarts. This change does not install a custom Home launcher or guarantee app launch after TV reboot. Firmware Power, HDMI/source switching, hardware reset and manufacturer menus may bypass Android Lock Task. Validate those controls on the actual TV.

## Password recovery in app settings

Use the remote Back button and wait for the existing app settings page. Select **Emergency unlock → Unlock kiosk**. Enter the default password **MISIJN** in the native password dialog. Five incorrect attempts cause a 30-second cooldown. The password is checked natively; it is not sent to the server.

Recovery works offline and keeps a persistent local override. Returning to the display, reconnecting, or restarting the app does not immediately re-enable lockdown. The admin sees the recovery override after the next heartbeat. To re-arm lockdown, disable the admin switch and save while the TV is connected, wait for the reported off state, then enable and save again.

## ADB recovery

Use **Emergency unlock** in the admin ADB controls, or run:

```sh
adb -s 172.16.99.78:5555 shell am broadcast -a lm.ijn.kiosktvapp.UNLOCK -n lm.ijn.kiosktvapp/lm.ijn.kiosktvapp.KioskRecoveryReceiver
```

For UAT, use `-n lm.ijn.kiosktvapp.uat/lm.ijn.kiosktvapp.KioskRecoveryReceiver`; the action remains `lm.ijn.kiosktvapp.UNLOCK`. The receiver requires the shell/system `android.permission.DUMP` permission, so ordinary third-party apps cannot invoke recovery. Recovery does not remove Device Owner ownership or erase app/device data.

## Test before rollout

1. With the switch off, confirm the app and remote behave normally.
2. Provision the test TV and enable lockdown. Confirm actual status is active and test Home, Back, Settings, source and Power.
3. Disable lockdown from admin and verify normal Home behavior returns.
4. Enable again, disconnect networking, and unlock from app settings with the password. Verify wrong passwords fail.
5. Reconnect and confirm the override is reported and persists. Complete the off-then-on sequence to re-arm.
6. Verify the ADB recovery path independently before deploying to more TVs.

References: [Android Lock Task mode](https://developer.android.com/work/dpc/dedicated-devices/lock-task-mode), [dedicated devices cookbook](https://developer.android.com/work/dpc/dedicated-devices/cookbook).
