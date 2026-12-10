package lm.ijn.kiosktvapp;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.KeyguardManager;
import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import com.getcapacitor.JSObject;

public final class KioskLockdown {
  private KioskLockdown() {}
  private static SharedPreferences prefs(Context context) {
    return context.getSharedPreferences("ijn-lockdown", Context.MODE_PRIVATE);
  }
  private static DevicePolicyManager policy(Context context) {
    return (DevicePolicyManager) context.getSystemService(Context.DEVICE_POLICY_SERVICE);
  }
  private static ComponentName admin(Context context) {
    return new ComponentName(context, KioskDeviceAdminReceiver.class);
  }
  public static boolean locked(Context context) {
    ActivityManager manager = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
    return manager != null && manager.getLockTaskModeState() == ActivityManager.LOCK_TASK_MODE_LOCKED;
  }
  public static JSObject status(Context context) {
    DevicePolicyManager dpm = policy(context);
    boolean owner = dpm != null && dpm.isDeviceOwnerApp(context.getPackageName());
    JSObject result = new JSObject();
    result.put("deviceOwner", owner);
    result.put("locked", locked(context));
    result.put("requested", prefs(context).getBoolean("enabled", false));
    result.put("recoveryOverride", prefs(context).getBoolean("recovery", false));
    result.put("message", !owner ? "Device Owner provisioning required" :
      prefs(context).getBoolean("recovery", false) ? "Recovery override: disable lockdown in admin before enabling again" :
      locked(context) ? "Kiosk lockdown active" :
      prefs(context).getBoolean("enabled", false) ? "Lockdown requested, not active" : "Kiosk lockdown off");
    return result;
  }
  public static JSObject setEnabled(Activity activity, boolean enabled) {
    SharedPreferences.Editor edit = prefs(activity).edit().putBoolean("enabled", enabled);
    if (!enabled) edit.putBoolean("recovery", false);
    edit.commit();
    return apply(activity);
  }
  public static JSObject apply(Activity activity) {
    DevicePolicyManager dpm = policy(activity);
    if (dpm == null || !dpm.isDeviceOwnerApp(activity.getPackageName())) return status(activity);
    boolean enabled = prefs(activity).getBoolean("enabled", false) && !prefs(activity).getBoolean("recovery", false);
    KeyguardManager keyguard = (KeyguardManager) activity.getSystemService(Context.KEYGUARD_SERVICE);
    if (enabled && keyguard != null && keyguard.isKeyguardLocked()) {
      JSObject result = status(activity);
      result.put("message", "Unlock the Android lock screen before enabling kiosk lockdown");
      return result;
    }
    try {
      if (enabled) {
        dpm.setLockTaskPackages(admin(activity), new String[]{activity.getPackageName()});
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
          dpm.setLockTaskFeatures(admin(activity), DevicePolicyManager.LOCK_TASK_FEATURE_NONE);
        }
        // Never fall back to user-exitable screen pinning on unprovisioned TVs.
        if (dpm.isLockTaskPermitted(activity.getPackageName()) && !locked(activity)) activity.startLockTask();
      } else {
        if (locked(activity)) activity.stopLockTask();
        dpm.setLockTaskPackages(admin(activity), new String[]{});
      }
      return status(activity);
    } catch (RuntimeException error) {
      JSObject result = status(activity);
      result.put("message", "TV rejected lockdown policy: " + error.getClass().getSimpleName());
      return result;
    }
  }
  /** Shell-only recovery remains effective through reconnects/restarts until admin disables lockdown. */
  public static void recover(Context context) {
    prefs(context).edit().putBoolean("enabled", false).putBoolean("recovery", true).commit();
    DevicePolicyManager dpm = policy(context);
    if (dpm != null && dpm.isDeviceOwnerApp(context.getPackageName())) {
      dpm.setLockTaskPackages(admin(context), new String[]{});
    }
  }
}
