package com.hiweny.tianxiapi;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

import com.hiweny.tianxiapi.core.TianxiClient;
import com.hiweny.tianxiapi.server.ApiRouter;
import com.hiweny.tianxiapi.server.HttpServer;

import java.util.List;

/** 前台服务：承载本地 OpenAI 兼容 HTTP 服务 + 保活。 */
public class ApiService extends Service {

    public static final String ACTION_START = "com.hiweny.tianxiapi.action.START";
    public static final String ACTION_STOP = "com.hiweny.tianxiapi.action.STOP";
    public static final String ACTION_UPDATE = "com.hiweny.tianxiapi.action.UPDATE";
    public static final String ACTION_RESTART = "com.hiweny.tianxiapi.action.RESTART";
    private static final String CHANNEL_ID = "tianxi_api_foreground_v2";
    private static final int NOTIF_ID = 2001;
    private static final int FGS_TYPE_SPECIAL_USE = 0x40000000;

    public static volatile ApiService INSTANCE;
    public static volatile boolean RUNNING = false;
    public static volatile String BASE_URL = "";
    public static volatile String LOCAL_URL = "";
    public static volatile String LAN_IP = "127.0.0.1";
    public static volatile int PORT = 8787;
    public static volatile List<TianxiClient.ModelInfo> MODELS = TianxiClient.builtinModels();
    public static volatile ApiRouter ROUTER;
    public static volatile int CALL_COUNT = 0;
    public static volatile String LAST_CALL = "";

    public static boolean isRunning() {
        return RUNNING;
    }

    /** 由 ApiRouter 回调：同步 API 调用情况到常驻通知 */
    public static void onApiCall(String model, boolean ok, long elapsedMs, long tokens, boolean filtered) {
        CALL_COUNT++;
        String cost = elapsedMs >= 1000 ? String.format(java.util.Locale.ROOT, "%.1fs", elapsedMs / 1000.0)
                : elapsedMs + "ms";
        LAST_CALL = (model == null ? "?" : model) + " " + cost + (ok ? (filtered ? " · 已保留" : "") : " · 失败");
        ApiService svc = INSTANCE;
        if (svc != null) svc.postNotificationUpdate();
    }

    private HttpServer server;
    private TianxiClient client;
    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;
    private final Handler ui = new Handler(Looper.getMainLooper());

    @Override
    public void onCreate() {
        super.onCreate();
        INSTANCE = this;
        createChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? ACTION_START : (intent.getAction() == null ? ACTION_START : intent.getAction());
        if (ACTION_STOP.equals(action)) {
            Prefs.setWantRunning(this, false);
            stopServer();
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (intent != null && ACTION_UPDATE.equals(action)) {
            applyConfig(intent);
            int newPort = Prefs.port(this);
            if (RUNNING && newPort != PORT) {
                Log.add("[svc] 端口变化 " + PORT + " -> " + newPort + "，重启服务");
                stopServer();
                startServer();
            } else if (ROUTER != null) {
                ROUTER.setApiKey(Prefs.apiKey(this));
                ROUTER.setDefaultModel(Prefs.defaultModel(this));
                Log.add("[svc] 配置已更新");
            }
            return START_STICKY;
        }
        // 无论 START / RESTART / 系统重建（intent 可能为 null），都从 Prefs 恢复配置
        startForegroundSafely();
        startServer();
        return START_STICKY;
    }

    private void applyConfig(Intent intent) {
        int port = intent.getIntExtra("port", Prefs.port(this));
        String key = intent.getStringExtra("api_key");
        String model = intent.getStringExtra("model");
        if (key == null) key = Prefs.apiKey(this);
        if (model == null) model = Prefs.defaultModel(this);
        Prefs.save(this, port, key, model);
    }

    private void startServer() {
        int port = Prefs.port(this);
        String apiKey = Prefs.apiKey(this);
        String model = Prefs.defaultModel(this);
        String imei = Prefs.imei(this);
        if (RUNNING && server != null && PORT == port) {
            if (ROUTER != null) {
                ROUTER.setApiKey(apiKey);
                ROUTER.setDefaultModel(model);
            }
            updateNotification();
            return;
        }
        if (server != null) stopServer();
        try {
            PORT = port;
            client = new TianxiClient(imei, new TianxiClient.Logger() {
                @Override
                public void log(String line) {
                    Log.add(line);
                }
            });
            ROUTER = new ApiRouter(client, apiKey, model, new ApiRouter.Logger() {
                @Override
                public void log(String line) {
                    Log.add(line);
                }
            });
            ROUTER.setActivityListener(new ApiRouter.ActivityListener() {
                @Override
                public void onChat(String m, boolean ok, long elapsedMs, long tokens, boolean filtered) {
                    ApiService.onApiCall(m, ok, elapsedMs, tokens, filtered);
                }
            });
            HttpServer s = new HttpServer(port, ROUTER, new HttpServer.Logger() {
                @Override
                public void log(String line) {
                    Log.add(line);
                }
            });
            s.start();
            server = s;
            RUNNING = true;
            CALL_COUNT = 0;
            LAST_CALL = "";
            LAN_IP = firstIp();
            BASE_URL = "http://" + LAN_IP + ":" + port + "/v1";
            LOCAL_URL = "http://127.0.0.1:" + port + "/v1";
            Log.add("[svc] 服务已启动 " + LAN_IP + ":" + port);
            acquireLocks();
            BootReceiver.scheduleWatchdog(this);
            updateNotification();
            preload();
        } catch (Exception e) {
            RUNNING = false;
            BASE_URL = "";
            LOCAL_URL = "";
            Log.add("[svc] 启动失败: " + e);
            updateNotification();
        }
    }

    /** 后台预热 Token 和模型列表，减少首个请求延迟 */
    private void preload() {
        final TianxiClient c = client;
        if (c == null) return;
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    c.getToken(false);
                    List<TianxiClient.ModelInfo> list = c.listModels(false);
                    if (list != null && !list.isEmpty()) MODELS = list;
                    Log.add("[svc] 模型广场预热完成，共 " + MODELS.size() + " 个模型");
                } catch (Exception e) {
                    Log.add("[svc] 预热失败（不影响服务）: " + e.getMessage());
                }
            }
        }, "tianxi-preload");
        t.setDaemon(true);
        t.start();
    }

    private void stopServer() {
        RUNNING = false;
        try {
            if (server != null) server.stop();
        } catch (Exception ignore) {
        }
        server = null;
        ROUTER = null;
        BASE_URL = "";
        LOCAL_URL = "";
        releaseLocks();
        BootReceiver.cancelWatchdog(this);
        Log.add("[svc] 服务已停止");
    }

    private String firstIp() {
        List<String> ips = HttpServer.localIps();
        return ips.isEmpty() ? "127.0.0.1" : ips.get(0);
    }

    private void acquireLocks() {
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            if (pm != null && wakeLock == null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "tianxi:api_server");
                wakeLock.setReferenceCounted(false);
                wakeLock.acquire();
            }
        } catch (Exception ignore) {
        }
        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm != null && wifiLock == null) {
                //noinspection deprecation
                wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "tianxi:api_wifi");
                wifiLock.setReferenceCounted(false);
                wifiLock.acquire();
            }
        } catch (Exception ignore) {
        }
    }

    private void releaseLocks() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        } catch (Exception ignore) {
        }
        wakeLock = null;
        try {
            if (wifiLock != null && wifiLock.isHeld()) wifiLock.release();
        } catch (Exception ignore) {
        }
        wifiLock = null;
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm == null) return;
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "天禧 API 常驻通知", NotificationManager.IMPORTANCE_DEFAULT);
            ch.setShowBadge(false);
            ch.setSound(null, null);
            ch.enableVibration(false);
            ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
            nm.createNotificationChannel(ch);
        }
    }

    private void startForegroundSafely() {
        Notification n = buildNotification();
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIF_ID, n, FGS_TYPE_SPECIAL_USE);
            } else {
                startForeground(NOTIF_ID, n);
            }
        } catch (Exception e) {
            Log.add("[svc] startForeground 失败: " + e);
        }
    }

    private Notification buildNotification() {
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent contentPi = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE);

        Intent stop = new Intent(this, ApiService.class);
        stop.setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(this, 1, stop, PendingIntent.FLAG_IMMUTABLE);

        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            b = new Notification.Builder(this, CHANNEL_ID);
        } else {
            b = new Notification.Builder(this);
        }
        String title = RUNNING ? "天禧 API · 运行中" : "天禧 API · 启动中";
        String text;
        if (!RUNNING) {
            text = "正在启动本地服务…";
        } else if (CALL_COUNT > 0) {
            text = "端口 " + PORT + " · 已调用 " + CALL_COUNT + " 次 · 最近 " + LAST_CALL;
        } else {
            text = PORT + " · " + (BASE_URL.isEmpty() ? "局域网可用" : BASE_URL);
        }
        b.setContentTitle(title)
                .setContentText(text)
                .setSmallIcon(R.drawable.ic_stat)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setCategory(Notification.CATEGORY_SERVICE)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setContentIntent(contentPi)
                .addAction(new Notification.Action.Builder(
                        android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel),
                        "停止服务", stopPi).build());
        if (Build.VERSION.SDK_INT >= 31) {
            b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        }
        return b.build();
    }

    private final Runnable notifyRunnable = new Runnable() {
        @Override
        public void run() {
            try {
                NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
                if (nm != null) nm.notify(NOTIF_ID, buildNotification());
            } catch (Exception ignore) {
            }
        }
    };

    private void updateNotification() {
        ui.removeCallbacks(notifyRunnable);
        notifyRunnable.run();
    }

    private void postNotificationUpdate() {
        ui.removeCallbacks(notifyRunnable);
        ui.postDelayed(notifyRunnable, 250);
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        super.onTaskRemoved(rootIntent);
        // 用户从最近任务划掉界面时，如果仍希望运行，则尽快把服务拉回来
        if (Prefs.wantRunning(this)) {
            try {
                Intent restart = new Intent(this, ApiService.class);
                restart.setAction(ACTION_RESTART);
                PendingIntent pi = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                        ? PendingIntent.getForegroundService(this, 3, restart,
                        PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_ONE_SHOT)
                        : PendingIntent.getService(this, 3, restart,
                        PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_ONE_SHOT);
                AlarmManager am = (AlarmManager) getSystemService(Context.ALARM_SERVICE);
                if (am != null) {
                    am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP,
                            android.os.SystemClock.elapsedRealtime() + 1200, pi);
                }
            } catch (Exception ignore) {
            }
        }
    }

    @Override
    public void onDestroy() {
        try {
            stopServer();
        } catch (Exception ignore) {
        }
        try {
            stopForeground(true);
        } catch (Exception ignore) {
        }
        INSTANCE = null;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
