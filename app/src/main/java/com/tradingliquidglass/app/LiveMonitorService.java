package com.tradingliquidglass.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import androidx.core.app.NotificationCompat;

import org.json.JSONArray;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Servicio en primer plano que mantiene una notificación activa silenciosa
 * con el estado en vivo de BTC, ETH y BNB en velas de 5 minutos (rango desde
 * apertura 5m, probabilidad GBM y si apostar o no), incluso con la pantalla
 * apagada o usando Binance.
 */
public class LiveMonitorService extends Service {
    public static final String ACTION_STOP = "com.tradingliquidglass.app.STOP_LIVE_MONITOR";
    private static final String CH_MONITOR = "tlg_monitor_5m";
    private static final String CH_ALERT = "tlg_live";
    private static final int NOTIF_ID = 7001;
    private static final long POLL_MS = 10000L;
    private static final String[] SYMBOLS = {"BTCUSDT", "ETHUSDT", "BNBUSDT"};
    private static final String[] SHORTS = {"BTC", "ETH", "BNB"};

    private ExecutorService executor;
    private Handler handler;
    private volatile boolean running = false;
    private final Set<String> alertedKeys = new HashSet<>();

    private final Runnable pollTask = new Runnable() {
        @Override
        public void run() {
            if (!running) return;
            executor.execute(() -> {
                updateFromBinance();
                if (running) {
                    handler.postDelayed(pollTask, POLL_MS);
                }
            });
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        executor = Executors.newSingleThreadExecutor();
        handler = new Handler(Looper.getMainLooper());
        ensureChannels();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        Notification init = buildNotification(
                "5m En Vivo · Iniciando…",
                "BTC · ETH · BNB · Consultando Binance…",
                "Conectando con data-api.binance.vision para seguir el rango de 5 minutos."
        );
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, init, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(NOTIF_ID, init);
        }
        if (!running) {
            running = true;
            handler.post(pollTask);
        }
        return START_STICKY;
    }

    private void ensureChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm == null) return;
            NotificationChannel chMon = new NotificationChannel(
                    CH_MONITOR,
                    "Monitor activo 5m (BTC/ETH/BNB)",
                    NotificationManager.IMPORTANCE_LOW
            );
            chMon.setShowBadge(false);
            chMon.enableVibration(false);
            chMon.setSound(null, null);
            nm.createNotificationChannel(chMon);

            NotificationChannel chAlert = new NotificationChannel(
                    CH_ALERT,
                    "Trading en Vivo",
                    NotificationManager.IMPORTANCE_HIGH
            );
            chAlert.enableVibration(true);
            nm.createNotificationChannel(chAlert);
        }
    }

    private Notification buildNotification(String title, String summary, String bigText) {
        Intent openIntent = new Intent(this, MainActivity.class);
        openIntent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        PendingIntent openPi = PendingIntent.getActivity(this, 10, openIntent, piFlags);

        Intent stopIntent = new Intent(this, LiveMonitorService.class);
        stopIntent.setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(this, 11, stopIntent, piFlags);

        return new NotificationCompat.Builder(this, CH_MONITOR)
                .setSmallIcon(android.R.drawable.ic_menu_compass)
                .setContentTitle(title)
                .setContentText(summary)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(bigText))
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .setContentIntent(openPi)
                .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Detener", stopPi)
                .build();
    }

    private void postSignalAlert(String title, String msg) {
        Intent openIntent = new Intent(this, MainActivity.class);
        openIntent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        PendingIntent openPi = PendingIntent.getActivity(this, 12, openIntent, piFlags);

        Notification n = new NotificationCompat.Builder(this, CH_ALERT)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(title)
                .setContentText(msg)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(msg))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(openPi)
                .build();
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) nm.notify((int) (System.currentTimeMillis() & 0x7fffffff), n);
    }

    private String httpGet(String urlStr) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setConnectTimeout(6000);
        conn.setReadTimeout(6000);
        conn.setRequestProperty("User-Agent", "TradingLiquidGlass/1.0");
        try {
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) throw new Exception("HTTP " + code);
            BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream()));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) sb.append(line);
            br.close();
            return sb.toString();
        } finally {
            conn.disconnect();
        }
    }

    private static double erf(double x) {
        double sign = x < 0 ? -1.0 : 1.0;
        double ax = Math.abs(x);
        double t = 1.0 / (1.0 + 0.3275911 * ax);
        double y = 1.0 - (((((1.061405429 * t - 1.453152027) * t) + 1.421413741) * t - 0.284496736) * t + 0.254829592) * t * Math.exp(-ax * ax);
        return sign * y;
    }

    private static double normCdf(double z) {
        return 0.5 * (1.0 + erf(z / Math.sqrt(2.0)));
    }

    private void updateFromBinance() {
        long nowSec = System.currentTimeMillis() / 1000L;
        long left = 300L - (nowSec % 300L);
        if (left == 300L) left = 0L;
        String timer = String.format(Locale.US, "%02d:%02d", left / 60L, left % 60L);

        StringBuilder big = new StringBuilder();
        StringBuilder compact = new StringBuilder();
        int enterCount = 0;

        for (int i = 0; i < SYMBOLS.length; i++) {
            String sym = SYMBOLS[i];
            String sh = SHORTS[i];
            try {
                String json = httpGet("https://data-api.binance.vision/api/v3/klines?symbol=" + sym + "&interval=5m&limit=32");
                JSONArray arr = new JSONArray(json);
                int n = arr.length();
                if (n < 15) continue;

                JSONArray cur = arr.getJSONArray(n - 1);
                long candleStart = cur.getLong(0);
                double open = Double.parseDouble(cur.getString(1));
                double close = Double.parseDouble(cur.getString(4));
                double diff = close - open;

                // Volatilidad de las velas cerradas previas
                double sumSq = 0.0;
                int cnt = 0;
                for (int j = Math.max(1, n - 30); j < n - 1; j++) {
                    double prevC = Double.parseDouble(arr.getJSONArray(j - 1).getString(4));
                    double cC = Double.parseDouble(arr.getJSONArray(j).getString(4));
                    double d = cC - prevC;
                    sumSq += d * d;
                    cnt++;
                }
                double sigma = Math.sqrt(cnt > 0 ? sumSq / cnt : 0.0);
                if (sigma < open * 0.0002) sigma = open * 0.0002;
                double frac = Math.max(0.02, Math.min(1.0, left / 300.0));
                double pUp = Math.max(0.01, Math.min(0.99, normCdf(diff / (sigma * Math.sqrt(frac)))));
                String dir = pUp >= 0.5 ? "SUBIR" : "BAJAR";
                int conf = (int) Math.round(Math.max(pUp, 1.0 - pUp) * 100.0);
                int maxOdds = Math.max(5, Math.min(95, conf - 4));

                // Detector rápido de mechazo peligroso
                double rangeSum = 0.0;
                int rCnt = 0;
                for (int j = Math.max(0, n - 18); j < n - 2; j++) {
                    JSONArray row = arr.getJSONArray(j);
                    rangeSum += Math.max(1e-9, Double.parseDouble(row.getString(2)) - Double.parseDouble(row.getString(3)));
                    rCnt++;
                }
                double avgRange = rCnt > 0 ? rangeSum / rCnt : 1e-9;
                double curRange = Double.parseDouble(cur.getString(2)) - Double.parseDouble(cur.getString(3));
                boolean hazard = curRange >= avgRange * 2.6;

                String decision;
                String shortTag;
                if (hazard) {
                    decision = "ESPERAR (mechazo)";
                    shortTag = "⚠";
                } else if (conf >= 75 && left >= 20) {
                    decision = dir + " " + conf + "% (máx ≤" + maxOdds + "%)";
                    shortTag = (pUp >= 0.5 ? "↑" : "↓") + conf + "%";
                    enterCount++;
                    String key = candleStart + "_" + sym;
                    if (conf >= 78 && left >= 30 && left <= 180 && !alertedKeys.contains(key)) {
                        alertedKeys.add(key);
                        postSignalAlert(
                                "⚡ " + sh + " 5m: " + dir + " " + conf + "%",
                                String.format(Locale.US, "Rango: %s$%.2f · Queda %s · Solo entra si cuota ≤ %d%%",
                                        diff >= 0 ? "+" : "-", Math.abs(diff), timer, maxOdds)
                        );
                    }
                } else {
                    decision = "NO ENTRAR (" + conf + "%)";
                    shortTag = "—";
                }

                String diffStr = String.format(Locale.US, "%s$%.2f", diff >= 0 ? "+" : "-", Math.abs(diff));
                if (big.length() > 0) big.append("\n");
                big.append(sh).append(" ").append(diffStr).append(" · ").append(decision);
                if (compact.length() > 0) compact.append(" · ");
                compact.append(sh).append(" ").append(shortTag);
            } catch (Exception e) {
                if (big.length() > 0) big.append("\n");
                big.append(sh).append(" · Sin conexión");
            }
        }

        // Limpiar claves antiguas
        if (alertedKeys.size() > 60) alertedKeys.clear();

        String title = enterCount > 0
                ? String.format(Locale.US, "5m Live · %d señal(es) · Cierra %s", enterCount, timer)
                : String.format(Locale.US, "5m Live · No entrar · Cierra %s", timer);
        String bigText = big.length() > 0 ? big.toString() : "Esperando datos de Binance…";
        String summary = compact.length() > 0 ? compact.toString() : bigText;

        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) nm.notify(NOTIF_ID, buildNotification(title, summary, bigText));
    }

    @Override
    public void onDestroy() {
        running = false;
        if (handler != null) handler.removeCallbacksAndMessages(null);
        if (executor != null) executor.shutdownNow();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
