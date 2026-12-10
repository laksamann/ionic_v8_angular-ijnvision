package lm.ijn.kiosktvapp;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Manifest restricts this receiver to the ADB shell/system DUMP permission. */
public class KioskRecoveryReceiver extends BroadcastReceiver {
  @Override public void onReceive(Context context, Intent intent) {
    if (!"lm.ijn.kiosktvapp.UNLOCK".equals(intent.getAction())) return;
    try { KioskLockdown.recover(context); setResultCode(0); }
    catch (RuntimeException error) { setResultCode(1); }
  }
}
