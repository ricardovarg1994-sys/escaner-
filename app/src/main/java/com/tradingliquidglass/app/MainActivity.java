package com.tradingliquidglass.app;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Build;
import android.os.Bundle;
import android.speech.tts.TextToSpeech;
import android.util.Base64;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import androidx.core.app.ActivityCompat;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;

import java.util.Locale;

public class MainActivity extends Activity {
    private WebView web;
    private TextToSpeech tts;
    private static final int REQ_NOTIF = 101;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        web = new WebView(this);
        setContentView(web);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setAllowFileAccess(true);
        s.setAllowContentAccess(true);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);

        web.setWebViewClient(new WebViewClient());
        web.setWebChromeClient(new WebChromeClient());
        web.addJavascriptInterface(new Bridge(), "Android");

        tts = new TextToSpeech(this, status -> {
            if (status == TextToSpeech.SUCCESS) {
                tts.setLanguage(new Locale("es", "ES"));
                tts.setPitch(1.25f); // voz más aguda/femenina
            }
        });

        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        createNotificationChannel();
        requestNotifPermission();
        startLiveMonitor();
        web.loadUrl("file:///android_asset/index.html");
    }

    private void startLiveMonitor() {
        try {
            if (Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(this, "android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
                return;
            }
            android.content.Intent i = new android.content.Intent(this, LiveMonitorService.class);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(i);
            else startService(i);
        } catch (Exception ignored) {}
    }

    private void stopLiveMonitor() {
        try {
            stopService(new android.content.Intent(this, LiveMonitorService.class));
        } catch (Exception ignored) {}
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_NOTIF && grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            startLiveMonitor();
        }
    }

    @Override
    public void onBackPressed() {
        if (web != null) {
            web.evaluateJavascript(
                "(window.handleAndroidBack && window.handleAndroidBack()) ? 'handled' : 'exit'",
                res -> {
                    if (res == null || !res.contains("handled")) {
                        runOnUiThread(() -> {
                            if (web.canGoBack()) web.goBack();
                            else MainActivity.super.onBackPressed();
                        });
                    }
                }
            );
        } else {
            super.onBackPressed();
        }
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel("tlg_live", "Trading en Vivo", NotificationManager.IMPORTANCE_HIGH);
            ch.enableVibration(true);
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) nm.createNotificationChannel(ch);
        }
    }

    private void requestNotifPermission() {
        if (Build.VERSION.SDK_INT >= 33) {
            if (ContextCompat.checkSelfPermission(this, "android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(this, new String[]{"android.permission.POST_NOTIFICATIONS"}, REQ_NOTIF);
            }
        }
    }

    private void showNativeNotification(String title, String msg, Bitmap largeIcon) {
        NotificationCompat.Builder b = new NotificationCompat.Builder(this, "tlg_live")
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(title)
                .setContentText(msg)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(msg))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true);
        if (largeIcon != null) b.setLargeIcon(largeIcon);
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) nm.notify((int) System.currentTimeMillis(), b.build());
    }

    class Bridge {
        @JavascriptInterface
        public void alert(String t, String m) {
            runOnUiThread(() -> Toast.makeText(MainActivity.this, m, Toast.LENGTH_LONG).show());
        }

        @JavascriptInterface
        public void say(String m) {
            if (tts != null) runOnUiThread(() -> tts.speak(m, TextToSpeech.QUEUE_FLUSH, null, "tlg"));
        }

        @JavascriptInterface
        public void status(String t, String m) {
            runOnUiThread(() -> showNativeNotification(t, m, null));
        }

        @JavascriptInterface
        public void statusImg(String t, String m, String base64) {
            runOnUiThread(() -> {
                Bitmap bmp = null;
                try {
                    String pure = base64.contains(",") ? base64.split(",")[1] : base64;
                    byte[] decoded = Base64.decode(pure, Base64.DEFAULT);
                    bmp = BitmapFactory.decodeByteArray(decoded, 0, decoded.length);
                } catch (Exception ignored) {}
                showNativeNotification(t, m, bmp);
            });
        }

        @JavascriptInterface
        public void setLiveMonitor(boolean on) {
            runOnUiThread(() -> {
                if (on) startLiveMonitor();
                else stopLiveMonitor();
            });
        }

        @JavascriptInterface
        public String httpGet(String urlStr) {
            // Solo permite endpoints públicos HTTPS para evitar CORS en Acciones/Deportes
            if (urlStr == null || !urlStr.startsWith("https://")) return "";
            java.net.HttpURLConnection conn = null;
            try {
                conn = (java.net.HttpURLConnection) new java.net.URL(urlStr).openConnection();
                conn.setConnectTimeout(6000);
                conn.setReadTimeout(6000);
                conn.setRequestProperty("User-Agent", "Mozilla/5.0");
                if (conn.getResponseCode() < 200 || conn.getResponseCode() >= 300) return "";
                java.io.BufferedReader br = new java.io.BufferedReader(new java.io.InputStreamReader(conn.getInputStream()));
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = br.readLine()) != null) sb.append(line);
                br.close();
                return sb.toString();
            } catch (Exception e) {
                return "";
            } finally {
                if (conn != null) conn.disconnect();
            }
        }

        @JavascriptInterface public void minimize() { runOnUiThread(() -> moveTaskToBack(true)); }
        @JavascriptInterface public void pip(boolean on) {}
        @JavascriptInterface public void mic(boolean on) {}
        @JavascriptInterface public void listen() {}
        @JavascriptInterface public void listenStop() {}
        @JavascriptInterface public void stop() {}
    }

    @Override
    protected void onDestroy() {
        if (tts != null) { tts.stop(); tts.shutdown(); }
        super.onDestroy();
    }
}
