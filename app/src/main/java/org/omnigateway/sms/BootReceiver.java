package org.omnigateway.sms;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.util.Log;

/** Starts the gateway after a phone restart, an app update, or the service being killed - without anyone opening the app. */
public class BootReceiver extends BroadcastReceiver {
    static final String ACTION_RESTART = "org.omnigateway.sms.RESTART";

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        boolean restart = ACTION_RESTART.equals(action);
        if (!restart && !Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !"android.intent.action.QUICKBOOT_POWERON".equals(action)
                && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            return;
        }
        // Watchdog/restart alarms respect the owner's STOP; boot and update always start it
        if (restart && (SmsGatewayService.isServiceActive
                || context.getSharedPreferences("SmsGatewayPrefs", Context.MODE_PRIVATE).getBoolean("user_stopped", false))) {
            return;
        }
        Intent serviceIntent = new Intent(context, SmsGatewayService.class);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(serviceIntent);
            } else {
                context.startService(serviceIntent);
            }
        } catch (Exception e) {
            // Android 12+ may refuse a background start without the battery exemption; the next alarm retries
            Log.w("BootReceiver", "Could not start gateway: " + e.getMessage());
        }
    }
}
