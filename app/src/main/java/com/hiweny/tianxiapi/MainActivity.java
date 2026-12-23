package com.hiweny.tianxiapi;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.InputType;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import com.hiweny.tianxiapi.core.Json;
import com.hiweny.tianxiapi.core.TianxiClient;
import com.hiweny.tianxiapi.server.HttpServer;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public class MainActivity extends Activity {

    public static final String ACTION_AUTO_START = "com.hiweny.tianxiapi.action.START_SERVICE";

    private View dot;
    private TextView statusText, baseUrl, localUrl, btnToggle, modelCount, modelSummary, selectedMeta, logView, notifyHint;
    private EditText port, apiKey;
    private Spinner modelSpinner;
    private CheckBox switchBoot;
    private ScrollView logScroll;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private final List<TianxiClient.ModelInfo> models = new ArrayList<>();
    private String selectedModelId = "";
    private boolean spinnerReady = false;
    private boolean touchingLog = false;
    private boolean stickBottom = true;

    private final StringBuilder logBuf = new StringBuilder();
    private boolean logDirty = false;

    private final Runnable logFlush = new Runnable() {
        @Override
        public void run() {
            String chunk;
            synchronized (logBuf) {
                if (!logDirty) return;
                logDirty = false;
                chunk = logBuf.toString();
                logBuf.setLength(0);
            }
            logView.append(chunk);
            if (stickBottom && !touchingLog) {
                logScroll.post(new Runnable() {
                    @Override
                    public void run() {
                        logScroll.fullScroll(View.FOCUS_DOWN);
                    }
                });
            }
        }
    };

    private final Log.Listener logListener = new Log.Listener() {
        @Override
        public void onLine(String line) {
            synchronized (logBuf) {
                logBuf.append(line).append('\n');
                logDirty = true;
                if (logBuf.length() > 30000) {
                    logBuf.setLength(0);
                    logDirty = false;
                    final String all = Log.text();
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            logView.setText(all);
                        }
                    });
                }
            }
            ui.removeCallbacks(logFlush);
            ui.postDelayed(logFlush, 100);
        }

        @Override
        public void onCleared() {
            synchronized (logBuf) {
                logBuf.setLength(0);
                logDirty = false;
            }
            ui.post(new Runnable() {
                @Override
                public void run() {
                    logView.setText("");
                }
            });
        }
    };

    private final Runnable stateTick = new Runnable() {
        @Override
        public void run() {
            refreshState();
            ui.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Window w = getWindow();
        w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        int bg = getColor(R.color.bg);
        w.setStatusBarColor(bg);
        w.setNavigationBarColor(bg);
        applySystemBarIcons(w);
        setContentView(R.layout.activity_main);

        dot = findViewById(R.id.dot);
        statusText = findViewById(R.id.statusText);
        baseUrl = findViewById(R.id.baseUrl);
        localUrl = findViewById(R.id.localUrl);
        btnToggle = findViewById(R.id.btnToggle);
        modelCount = findViewById(R.id.modelCount);
        modelSummary = findViewById(R.id.modelSummary);
        selectedMeta = findViewById(R.id.selectedMeta);
        logView = findViewById(R.id.logView);
        logScroll = findViewById(R.id.logScroll);
        notifyHint = findViewById(R.id.notifyHint);
        port = findViewById(R.id.port);
        apiKey = findViewById(R.id.apiKey);
        modelSpinner = findViewById(R.id.modelSpinner);
        switchBoot = findViewById(R.id.switchBoot);

        port.setText(String.valueOf(Prefs.port(this)));
        apiKey.setText(Prefs.apiKey(this));
        switchBoot.setChecked(Prefs.bootStart(this));

        List<TianxiClient.ModelInfo> initial = ApiService.MODELS;
        if (initial == null || initial.isEmpty()) initial = TianxiClient.builtinModels();
        populateModels(initial, Prefs.defaultModel(this));

        btnToggle.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (ApiService.isRunning()) {
                    Prefs.setWantRunning(MainActivity.this, false);
                    BootReceiver.cancelWatchdog(MainActivity.this);
                    Intent stop = new Intent(MainActivity.this, ApiService.class);
                    stop.setAction(ApiService.ACTION_STOP);
                    startService(stop);
                    Log.add("[ui] 已请求停止服务");
                    ui.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            refreshState();
                        }
                    }, 400);
                } else {
                    saveConfig(true);
                    ensureNotificationPermission();
                    startApiService();
                    Log.add("[ui] 已请求启动服务");
                    ui.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            refreshState();
                        }
                    }, 700);
                }
            }
        });

        findViewById(R.id.copyUrl).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                copy("base_url", currentBaseUrl());
                Toast.makeText(MainActivity.this, "已复制 Base URL", Toast.LENGTH_SHORT).show();
            }
        });

        findViewById(R.id.btnCopyConfig).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                saveConfig(false);
                String cfg = "Base URL: " + currentBaseUrl() + "\n"
                        + "API Key: " + apiKey.getText().toString().trim() + "\n"
                        + "Model: " + selectedModelId;
                copy("api_config", cfg);
                Toast.makeText(MainActivity.this, "已复制接入配置", Toast.LENGTH_SHORT).show();
            }
        });

        findViewById(R.id.btnRefreshModels).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                refreshModelsFromNetwork(true);
            }
        });

        findViewById(R.id.btnSelfTest).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                runSelfTest();
            }
        });

        notifyHint.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!notificationGranted()) {
                    ensureNotificationPermission();
                } else {
                    openNotificationSettings();
                }
            }
        });

        findViewById(R.id.btnModels).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showModelsDialog();
            }
        });

        findViewById(R.id.btnCopyLog).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String text = Log.text();
                if (text == null || text.trim().isEmpty()) {
                    Toast.makeText(MainActivity.this, "暂无日志", Toast.LENGTH_SHORT).show();
                    return;
                }
                copy("tianxi-log", text);
                Toast.makeText(MainActivity.this, "已复制全部日志（" + text.split("\n").length + " 行）", Toast.LENGTH_SHORT).show();
            }
        });

        findViewById(R.id.btnClearLog).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Log.clear();
            }
        });

        findViewById(R.id.btnBattery).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openBatterySettings();
            }
        });

        switchBoot.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Prefs.setBootStart(MainActivity.this, switchBoot.isChecked());
            }
        });

        modelSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (!spinnerReady || position < 0 || position >= models.size()) return;
                selectedModelId = models.get(position).id;
                refreshModelSummary();
                saveConfig(true);
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });

        logScroll.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, android.view.MotionEvent event) {
                if (event.getAction() == android.view.MotionEvent.ACTION_DOWN) {
                    touchingLog = true;
                    android.view.ViewParent parent = v.getParent();
                    if (parent != null) parent.requestDisallowInterceptTouchEvent(true);
                } else if (event.getAction() == android.view.MotionEvent.ACTION_UP
                        || event.getAction() == android.view.MotionEvent.ACTION_CANCEL) {
                    touchingLog = false;
                    stickBottom = atLogBottom();
                    android.view.ViewParent parent = v.getParent();
                    if (parent != null) parent.requestDisallowInterceptTouchEvent(false);
                }
                return false;
            }
        });

        logView.setText(Log.text());
        Log.subscribe(logListener);

        ensureNotificationPermission();
        refreshState();
        ui.post(stateTick);

        // 供自动化测试/快捷方式使用：带 action 启动时直接开启服务
        if (getIntent() != null && ACTION_AUTO_START.equals(getIntent().getAction())) {
            ui.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (!ApiService.isRunning()) {
                        saveConfig(false);
                        startApiService();
                    }
                }
            }, 300);
        }
    }

    @SuppressWarnings("deprecation")
    private void applySystemBarIcons(Window w) {
        boolean night = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        int flags = w.getDecorView().getSystemUiVisibility();
        if (night) {
            flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            flags &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        } else {
            flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        }
        w.getDecorView().setSystemUiVisibility(flags);
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 如果用户之前希望服务运行（比如从最近任务划掉再打开），自动恢复
        if (Prefs.wantRunning(this) && !ApiService.isRunning()) {
            startApiService();
        }
        if (ApiService.MODELS != null && !ApiService.MODELS.isEmpty()) {
            populateModels(ApiService.MODELS, Prefs.defaultModel(this));
        }
        refreshState();
    }

    @Override
    protected void onPause() {
        super.onPause();
        saveConfig(true);
    }

    @Override
    protected void onDestroy() {
        Log.unsubscribe(logListener);
        ui.removeCallbacks(stateTick);
        ui.removeCallbacks(logFlush);
        super.onDestroy();
    }

    private boolean atLogBottom() {
        View child = logScroll.getChildAt(0);
        if (child == null) return true;
        return logScroll.getScrollY() + logScroll.getHeight() >= child.getBottom() - dp(14);
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private void copy(String label, String text) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText(label, text));
    }

    private int parsePort() {
        try {
            int p = Integer.parseInt(port.getText().toString().trim());
            if (p >= 1024 && p <= 65535) return p;
        } catch (Exception ignore) {
        }
        return 8787;
    }

    private void saveConfig(boolean notifyService) {
        int p = parsePort();
        String key = apiKey.getText().toString().trim();
        if (key == null) key = "";
        String model = selectedModelId;
        if (model == null || model.isEmpty()) model = Prefs.defaultModel(this);
        Prefs.save(this, p, key, model);
        if (notifyService && ApiService.isRunning()) {
            Intent u = new Intent(this, ApiService.class);
            u.setAction(ApiService.ACTION_UPDATE);
            u.putExtra("port", p);
            u.putExtra("api_key", key);
            u.putExtra("model", model);
            startService(u);
        }
    }

    private void startApiService() {
        Intent i = new Intent(this, ApiService.class);
        i.setAction(ApiService.ACTION_START);
        i.putExtra("port", parsePort());
        i.putExtra("api_key", apiKey.getText().toString().trim());
        i.putExtra("model", selectedModelId);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(i);
        } else {
            startService(i);
        }
        Prefs.setWantRunning(this, true);
        BootReceiver.scheduleWatchdog(this);
    }

    private boolean notificationGranted() {
        if (Build.VERSION.SDK_INT >= 33) {
            return checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
        }
        return true;
    }

    private void ensureNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 && !notificationGranted()) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 101);
        }
    }

    private void openNotificationSettings() {
        try {
            Intent i = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS);
            i.putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName());
            startActivity(i);
        } catch (Exception e) {
            try {
                startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + getPackageName())));
            } catch (Exception ignore) {
            }
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        refreshState();
    }

    private void runSelfTest() {
        if (!ApiService.isRunning()) {
            Toast.makeText(this, "请先启动服务", Toast.LENGTH_SHORT).show();
            return;
        }
        saveConfig(false);
        final int p = parsePort();
        final String key = apiKey.getText().toString().trim();
        final String model = selectedModelId;
        Log.add("[自检] 开始: model=" + model);
        new Thread(new Runnable() {
            @Override
            public void run() {
                HttpURLConnection conn = null;
                try {
                    conn = (HttpURLConnection) new URL("http://127.0.0.1:" + p + "/v1/chat/completions").openConnection();
                    conn.setRequestMethod("POST");
                    conn.setDoOutput(true);
                    conn.setConnectTimeout(10000);
                    conn.setReadTimeout(90000);
                    conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                    if (!key.isEmpty()) conn.setRequestProperty("Authorization", "Bearer " + key);
                    String body = "{\"model\":" + Json.write(model)
                            + ",\"max_tokens\":32,\"messages\":[{\"role\":\"user\",\"content\":\"只回复：OK\"}]}";
                    byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                    conn.setFixedLengthStreamingMode(bytes.length);
                    OutputStream os = conn.getOutputStream();
                    os.write(bytes);
                    os.flush();
                    os.close();
                    int status = conn.getResponseCode();
                    InputStream in = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
                    StringBuilder sb = new StringBuilder();
                    if (in != null) {
                        BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
                        String line;
                        while ((line = br.readLine()) != null) sb.append(line);
                        br.close();
                    }
                    final String resp = sb.toString();
                    if (status == 200) {
                        String content = "";
                        try {
                            Map<String, Object> root = Json.parseObj(resp);
                            List<Object> choices = Json.arr(root, "choices");
                            if (!choices.isEmpty() && choices.get(0) instanceof Map) {
                                @SuppressWarnings("unchecked") Map<String, Object> ch = (Map<String, Object>) choices.get(0);
                                content = Json.str(Json.obj(ch, "message"), "content");
                            }
                        } catch (Exception ignore) {
                        }
                        final String outText = content == null || content.isEmpty() ? "OK" : content;
                        Log.add("[自检] 成功 HTTP 200: " + outText);
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                Toast.makeText(MainActivity.this, "自检成功：" + outText, Toast.LENGTH_LONG).show();
                            }
                        });
                    } else {
                        Log.add("[自检] 失败 HTTP " + status + ": " + resp);
                        final String err = resp;
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                Toast.makeText(MainActivity.this, "自检失败 HTTP " + status + "：" + err, Toast.LENGTH_LONG).show();
                            }
                        });
                    }
                } catch (final Exception e) {
                    Log.add("[自检] 异常: " + e);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            Toast.makeText(MainActivity.this, "自检异常：" + e.getMessage(), Toast.LENGTH_LONG).show();
                        }
                    });
                } finally {
                    if (conn != null) conn.disconnect();
                }
            }
        }, "self-test").start();
    }

    private void openBatterySettings() {
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            if (pm != null && pm.isIgnoringBatteryOptimizations(getPackageName())) {
                Toast.makeText(this, "已在电池优化白名单中", Toast.LENGTH_SHORT).show();
                return;
            }
            Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
            i.setData(Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Exception e) {
            try {
                startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            } catch (Exception ex) {
                Toast.makeText(this, "请手动在系统设置中允许后台运行", Toast.LENGTH_SHORT).show();
            }
        }
    }

    private void refreshModelsFromNetwork(final boolean toast) {
        final String imei = Prefs.imei(this);
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    TianxiClient c = new TianxiClient(imei, new TianxiClient.Logger() {
                        @Override
                        public void log(String line) {
                            Log.add(line);
                        }
                    });
                    final List<TianxiClient.ModelInfo> list = c.listModels(true);
                    if (list != null && !list.isEmpty()) {
                        ApiService.MODELS = list;
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                populateModels(list, Prefs.defaultModel(MainActivity.this));
                                refreshState();
                                if (toast) Toast.makeText(MainActivity.this, "已刷新 " + list.size() + " 个模型", Toast.LENGTH_SHORT).show();
                            }
                        });
                    }
                } catch (final Exception e) {
                    Log.add("[models] 刷新失败: " + e.getMessage());
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (toast) Toast.makeText(MainActivity.this, "刷新失败，使用内置列表", Toast.LENGTH_SHORT).show();
                        }
                    });
                }
            }
        }, "refresh-models").start();
    }

    private void populateModels(List<TianxiClient.ModelInfo> list, String preferred) {
        if (list == null || list.isEmpty()) list = TianxiClient.builtinModels();
        spinnerReady = false;
        models.clear();
        models.addAll(list);
        List<String> labels = new ArrayList<>();
        int selected = -1;
        String pref = preferred == null ? "" : preferred;
        for (int i = 0; i < models.size(); i++) {
            TianxiClient.ModelInfo m = models.get(i);
            String label = (m.shortName == null || m.shortName.isEmpty() ? m.name : m.shortName);
            if (m.name != null && !m.name.isEmpty() && !label.equals(m.name)) label += "  ·  " + m.name;
            labels.add(label);
            if (m.id.equals(pref) || m.upstreamId.equals(pref)) selected = i;
        }
        if (selected < 0) selected = 0;
        ArrayAdapter<String> adapter = new ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, labels) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                TextView tv = (TextView) super.getView(position, convertView, parent);
                tv.setTextSize(13f);
                tv.setTextColor(MainActivity.this.getColor(R.color.text));
                tv.setSingleLine(true);
                tv.setPadding(0, 0, 0, 0);
                return tv;
            }

            @Override
            public View getDropDownView(int position, View convertView, ViewGroup parent) {
                TextView tv = (TextView) super.getDropDownView(position, convertView, parent);
                tv.setTextSize(14f);
                tv.setTextColor(MainActivity.this.getColor(R.color.text));
                tv.setPadding(dp(12), dp(12), dp(12), dp(12));
                return tv;
            }
        };
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        modelSpinner.setAdapter(adapter);
        modelSpinner.setSelection(selected, false);
        selectedModelId = models.get(selected).id;
        spinnerReady = true;
        refreshModelSummary();
    }

    private void refreshModelSummary() {
        modelCount.setText(models.size() + " 个模型");
        StringBuilder sb = new StringBuilder();
        int max = Math.min(4, models.size());
        for (int i = 0; i < max; i++) {
            if (sb.length() > 0) sb.append(" · ");
            TianxiClient.ModelInfo m = models.get(i);
            sb.append(m.shortName == null || m.shortName.isEmpty() ? m.name : m.shortName);
        }
        if (models.size() > max) sb.append(" · 等 ").append(models.size()).append(" 个");
        modelSummary.setText(sb.toString());
        if (selectedMeta != null) {
            TianxiClient.ModelInfo sel = null;
            for (TianxiClient.ModelInfo m : models) {
                if (m.id.equals(selectedModelId)) { sel = m; break; }
            }
            selectedMeta.setText(sel == null ? "当前模型：—" : modelMetaText(sel));
        }
    }

    private static String modelMetaText(TianxiClient.ModelInfo m) {
        StringBuilder sb = new StringBuilder();
        sb.append("当前：").append(m.id);
        if (m.contextLength > 0) {
            int k = m.contextLength;
            String ctx = k >= 1000 ? (Math.round(k / 1000.0 * 10) / 10.0 + "").replace(".0", "") + "K" : k + "";
            sb.append(" · 上下文 ").append(ctx);
        }
        sb.append(" · 输出 ").append(Math.max(1, m.maxOutputTokens / 1024)).append("K");
        sb.append(" · 工具 ").append(m.supportsTools ? "✓" : "✗");
        sb.append(" · 识图 ").append(m.supportsVision ? "✓" : "✗");
        sb.append(" · 推理 ").append(m.supportsReasoning ? "✓" : "✗");
        sb.append(" · 流式 ").append(m.supportsStreaming ? "✓" : "✗");
        return sb.toString();
    }

    private void showModelsDialog() {
        final List<TianxiClient.ModelInfo> list = new ArrayList<>(models);
        if (list.isEmpty()) {
            Toast.makeText(this, "暂无模型列表", Toast.LENGTH_SHORT).show();
            return;
        }
        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(14);
        for (int i = 0; i < list.size(); i++) {
            final TianxiClient.ModelInfo m = list.get(i);
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setBackgroundResource(R.drawable.bg_inner);
            card.setPadding(pad, pad, pad, pad);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(i == 0 ? 6 : 10);
            lp.bottomMargin = dp(2);

            TextView title = new TextView(this);
            title.setText(m.id);
            title.setTextColor(getColor(R.color.text));
            title.setTextSize(15);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            card.addView(title);

            TextView sub = new TextView(this);
            sub.setText("模型 ID：" + m.upstreamId + "  ·  点击卡片复制调用名");
            sub.setTextColor(getColor(R.color.muted));
            sub.setTextSize(11);
            sub.setPadding(0, dp(4), 0, 0);
            card.addView(sub);

            TextView caps = new TextView(this);
            caps.setText(modelMetaText(m).replace("当前：" + m.id + " · ", ""));
            caps.setTextColor(getColor(R.color.accent));
            caps.setTextSize(11);
            caps.setPadding(0, dp(6), 0, 0);
            card.addView(caps);

            if (m.description != null && !m.description.isEmpty()) {
                TextView desc = new TextView(this);
                desc.setText(m.description);
                desc.setTextColor(getColor(R.color.text_soft));
                desc.setTextSize(12);
                desc.setPadding(0, dp(6), 0, 0);
                card.addView(desc);
            }

            card.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    copy("model_id", m.id);
                    Toast.makeText(MainActivity.this, "已复制 " + m.id, Toast.LENGTH_SHORT).show();
                }
            });
            container.addView(card, lp);
        }
        ScrollView sv = new ScrollView(this);
        sv.setPadding(dp(18), dp(6), dp(18), dp(6));
        sv.addView(container);
        new AlertDialog.Builder(this)
                .setTitle("模型广场 · " + list.size() + " 个模型")
                .setView(sv)
                .setPositiveButton("关闭", null)
                .show();
    }

    private String currentBaseUrl() {
        if (ApiService.isRunning() && ApiService.BASE_URL != null && !ApiService.BASE_URL.isEmpty()) {
            return ApiService.BASE_URL;
        }
        List<String> ips = HttpServer.localIps();
        String ip = ips.isEmpty() ? "127.0.0.1" : ips.get(0);
        return "http://" + ip + ":" + parsePort() + "/v1";
    }

    private void refreshState() {
        boolean running = ApiService.isRunning();
        dot.setBackgroundResource(running ? R.drawable.bg_dot_on : R.drawable.bg_dot_off);
        statusText.setText(running ? "运行中" : "已停止");
        statusText.setTextColor(getColor(running ? R.color.green : R.color.muted));
        btnToggle.setText(running ? "停止服务" : "启动服务");
        btnToggle.setBackgroundResource(running ? R.drawable.bg_ghost : R.drawable.bg_primary);
        btnToggle.setTextColor(getColor(running ? R.color.text : R.color.on_accent));
        baseUrl.setText(currentBaseUrl());
        localUrl.setText("本机: http://127.0.0.1:" + parsePort() + "/v1");
        modelCount.setText(models.size() + " 个模型");
        boolean granted = notificationGranted();
        if (!granted) {
            notifyHint.setText("常驻通知：通知权限未授予，点此授权 ›");
            notifyHint.setTextColor(getColor(R.color.red));
        } else if (running) {
            notifyHint.setText("常驻通知：已开启（下拉通知栏可见）· 点此管理 ›");
            notifyHint.setTextColor(getColor(R.color.green));
        } else {
            notifyHint.setText("常驻通知：权限已就绪，启动服务后常驻显示");
            notifyHint.setTextColor(getColor(R.color.muted));
        }
    }
}
