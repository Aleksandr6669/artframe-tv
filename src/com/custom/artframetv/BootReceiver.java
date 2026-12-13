package com.custom.artframetv;

import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

public class BootReceiver extends BroadcastReceiver {
    private static final String TAG = "ArtFrameTV";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        Log.i(TAG, "BootReceiver triggered: " + intent.getAction());

        final Context appCtx = context.getApplicationContext();
        final PendingResult pending = goAsync();
        final Handler handler = new Handler(Looper.getMainLooper());

        // Automatically reconnect Tailscale VPN after TV powers on (Wi-Fi settle + retry)
        // ArtFrame TV itself launches automatically via Android TV Sleep Mode (ArtDreamService).
        handler.postDelayed(() -> triggerTailscaleVpn(appCtx), 4000);
        handler.postDelayed(() -> triggerTailscaleVpn(appCtx), 12000);
        handler.postDelayed(pending::finish, 14000);
    }

    public static void triggerTailscaleVpn(Context ctx) {
        try {
            Intent vpn = new Intent("com.tailscale.ipn.CONNECT_VPN");
            vpn.setComponent(new ComponentName("com.tailscale.ipn", "com.tailscale.ipn.IPNReceiver"));
            ctx.sendBroadcast(vpn);
            Log.i(TAG, "Sent com.tailscale.ipn.CONNECT_VPN broadcast");
        } catch (Exception e) {
            Log.w(TAG, "Failed to trigger Tailscale VPN", e);
        }
    }
}
