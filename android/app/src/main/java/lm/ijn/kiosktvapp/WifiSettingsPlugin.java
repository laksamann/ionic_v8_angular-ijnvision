package com.kiosktvapp;

import android.app.UiModeManager;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.provider.Settings;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import java.util.ArrayList;
import java.util.List;

@CapacitorPlugin(name = "WifiSettings")
public class WifiSettingsPlugin extends Plugin {
  @PluginMethod
  public void openSettings(PluginCall call) {
    // Settings activities must be launched on the activity's UI thread. Use
    // the current task so Back returns to the kiosk preferences screen.
    getActivity().runOnUiThread(() -> {
      UiModeManager uiMode = (UiModeManager) getContext().getSystemService(Context.UI_MODE_SERVICE);
      boolean television = uiMode != null
        && uiMode.getCurrentModeType() == Configuration.UI_MODE_TYPE_TELEVISION;
      List<Intent> candidates = new ArrayList<>();
      if (television) {
        // AOSP TV exposes its full network UI here. The phone Wi-Fi action
        // can resolve to a short-lived redirect on TV firmware.
        candidates.add(new Intent().setComponent(new ComponentName(
          "com.android.tv.settings", "com.android.tv.settings.connectivity.NetworkActivity")));
        candidates.add(new Intent(Settings.ACTION_WIRELESS_SETTINGS));
      }
      candidates.add(new Intent(Settings.ACTION_WIFI_SETTINGS));
      candidates.add(new Intent(Settings.ACTION_SETTINGS));

      for (Intent intent : candidates) {
        try {
          getActivity().startActivity(intent);
          call.resolve();
          return;
        } catch (ActivityNotFoundException | SecurityException error) {
          // OEM firmware can omit or restrict individual settings activities.
        }
      }
      call.reject("No accessible network settings screen is available on this device.");
    });
  }
}
