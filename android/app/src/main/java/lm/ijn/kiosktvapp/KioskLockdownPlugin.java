package com.kiosktvapp;

import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import lm.ijn.kiosktvapp.KioskLockdown;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.text.InputType;
import android.widget.EditText;
import com.getcapacitor.JSObject;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

@CapacitorPlugin(name = "KioskLockdown")
public class KioskLockdownPlugin extends Plugin {
  @PluginMethod public void setEnabled(PluginCall call) {
    Boolean enabled = call.getBoolean("enabled");
    if (enabled == null) { call.reject("enabled is required"); return; }
    getActivity().runOnUiThread(() -> call.resolve(KioskLockdown.setEnabled(getActivity(), enabled)));
  }
  @PluginMethod public void requestEmergencyUnlock(PluginCall call) {
    getActivity().runOnUiThread(() -> {
      SharedPreferences prefs = getContext().getSharedPreferences("ijn-recovery-auth", Context.MODE_PRIVATE);
      if (prefs.getLong("retryAfter", 0) > System.currentTimeMillis()) {
        JSObject result = new JSObject(); result.put("unlocked", false); result.put("message", "Too many attempts. Wait 30 seconds."); call.resolve(result); return;
      }
      EditText input = new EditText(getActivity());
      input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
      input.setSingleLine(true); input.setHint("Recovery password");
      new AlertDialog.Builder(getActivity()).setTitle("Emergency unlock")
        .setMessage("Enter the recovery password to allow leaving the kiosk.")
        .setView(input)
        .setNegativeButton("Cancel", (dialog, which) -> { JSObject r=new JSObject();r.put("unlocked",false);r.put("message","Unlock cancelled");call.resolve(r); })
        .setOnCancelListener(dialog -> { JSObject r=new JSObject();r.put("unlocked",false);r.put("message","Unlock cancelled");call.resolve(r); })
        .setPositiveButton("Unlock", (dialog, which) -> {
          JSObject result = new JSObject();
          try {
            String password = input.getText().toString(); input.setText("");
            byte[] actual = MessageDigest.getInstance("SHA-256").digest(password.getBytes(StandardCharsets.UTF_8));
            String expectedHex = "c14046dc4056c155678d118d7eb0484b2c7aea13886328a7b0cc696f9fb1789f";
            byte[] expected = new byte[32];
            for (int i=0;i<32;i++) expected[i]=(byte)Integer.parseInt(expectedHex.substring(i*2,i*2+2),16);
            if (!MessageDigest.isEqual(actual, expected)) {
              int failures = prefs.getInt("failures", 0) + 1;
              prefs.edit().putInt("failures", failures >= 5 ? 0 : failures).putLong("retryAfter", failures >= 5 ? System.currentTimeMillis()+30000 : 0).commit();
              result.put("unlocked",false);result.put("message","Incorrect recovery password");
            } else {
              KioskLockdown.recover(getContext());
              KioskLockdown.apply(getActivity());
              prefs.edit().clear().commit();
              boolean unlocked = !KioskLockdown.locked(getContext());
              result.put("unlocked",unlocked);
              result.put("message",unlocked ? "Emergency unlock active. Admin must disable lockdown before enabling it again." : "TV rejected emergency unlock. Use ADB recovery.");
            }
          } catch (Exception error) { result.put("unlocked",false);result.put("message","Unlock failed. Use ADB recovery."); }
          call.resolve(result);
        }).show();
    });
  }
  @PluginMethod public void getStatus(PluginCall call) {
    call.resolve(KioskLockdown.status(getContext()));
  }
}
