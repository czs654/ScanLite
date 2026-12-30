package com.czs.scanlite;

import android.app.Application;
import android.util.Log;

public class ScanApp extends Application {
    private static final String TAG = "ScanLite";
    private static android.content.Context appContext;

    public static android.content.Context context() {
        return appContext;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        appContext = getApplicationContext();
        try {
            System.loadLibrary("opencv_java4");
        } catch (Throwable t) {
            Log.e(TAG, "load opencv failed", t);
        }
    }
}
