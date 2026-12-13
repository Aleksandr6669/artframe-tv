package com.custom.artframetv;

import android.service.dreams.DreamService;
import android.view.KeyEvent;
import android.view.WindowManager;

public class ArtDreamService extends DreamService {
    private FrameWebViewHelper.Host host;

    @Override
    public void onAttachedToWindow() {
        super.onAttachedToWindow();
        setInteractive(true);
        setFullscreen(true);
        setScreenBright(true);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        host = new FrameWebViewHelper.Host(this, this::finish, true);
        setContentView(host.getRootView());
    }

    @Override
    public void onDreamingStarted() {
        super.onDreamingStarted();
        if (host != null) {
            host.onResume();
            host.getWebView().requestFocus();
        }
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (FrameWebViewHelper.handleKey(host, event)) {
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    public void onDreamingStopped() {
        if (host != null) host.onPause();
        super.onDreamingStopped();
    }

    @Override
    public void onDetachedFromWindow() {
        if (host != null) {
            host.destroy();
            host = null;
        }
        super.onDetachedFromWindow();
    }
}
