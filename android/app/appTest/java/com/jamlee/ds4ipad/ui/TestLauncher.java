package com.jamlee.ds4ipad.ui;

import android.app.Activity;
import android.os.Bundle;

/**
 * Launcher entry for the test package, and nothing else.
 *
 * <p>The phone's installer shows a "no launcher icon" risk page for an APK that cannot be opened
 * from the launcher, and that page is a second tap-through on every first install. Declaring this
 * activity makes the test package look like an ordinary app to the installer. Opening it does
 * nothing: there is no screen behind it, and it closes at once.
 */
public class TestLauncher extends Activity {

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        finish();
    }
}