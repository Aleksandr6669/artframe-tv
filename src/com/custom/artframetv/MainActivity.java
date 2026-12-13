package com.custom.artframetv;

import android.app.Activity;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;

public class MainActivity extends Activity {
    private FrameWebViewHelper.Host host;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        hideSystemUI();

        host = new FrameWebViewHelper.Host(this, () -> runOnUiThread(this::finish), false);
        setContentView(host.getRootView());
        host.getWebView().requestFocus();
        BootReceiver.triggerTailscaleVpn(getApplicationContext());
    }

    private void hideSystemUI() {
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
        );
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (FrameWebViewHelper.handleKey(host, event)) {
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    protected void onResume() {
        super.onResume();
        hideSystemUI();
        if (host != null) host.onResume();
    }

    @Override
    protected void onPause() {
        if (host != null) host.onPause();
        super.onPause();
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (host != null && level >= TRIM_MEMORY_MODERATE) {
            host.trimMemory();
        }
    }

    @Override
    protected void onDestroy() {
        if (host != null) {
            host.destroy();
            host = null;
        }
        super.onDestroy();
    }
}
