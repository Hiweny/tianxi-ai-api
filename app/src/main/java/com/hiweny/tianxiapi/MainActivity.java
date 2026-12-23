package com.hiweny.tianxiapi;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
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
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import com.hiweny.tianxiapi.core.TianxiClient;
import com.hiweny.tianxiapi.server.HttpServer;

import java.util.ArrayList;
import java.util.List;

public class MainActivity extends Activity {

    private View dot;
    private TextView statusText, baseUrl, localUrl, btnToggle, modelCount, modelSummary, logView;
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
        setContentView(R.layout.activity_main);

        dot = findViewById(R.id.dot);
        statusText = findViewById(R.id.statusText);
        baseUrl = findViewById(R.id.baseUrl);
        localUrl = findViewById(R.id.localUrl);
        btnToggle = findViewById(R.id.btnToggle);
        modelCount = findViewById(R.id.modelCount);
        modelSummary = findViewById(R.id.modelSummary);
        logView = findViewById(R.id.logView);
        logScroll = findViewById(R.id.logScroll);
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

        findViewById(R.id.btnModels).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showModelsDialog();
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

        refreshState();
        ui.post(stateTick);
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

    private void ensureNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 101);
            }
        }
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
            if (m.id.equals(pref)) selected = i;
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
    }

    private void showModelsDialog() {
        final List<TianxiClient.ModelInfo> list = new ArrayList<>(models);
        if (list.isEmpty()) {
            Toast.makeText(this, "暂无模型列表", Toast.LENGTH_SHORT).show();
            return;
        }
        CharSequence[] items = new CharSequence[list.size()];
        for (int i = 0; i < list.size(); i++) {
            TianxiClient.ModelInfo m = list.get(i);
            items[i] = (m.shortName == null ? m.name : m.shortName)
                    + "\n" + m.id
                    + (m.description == null || m.description.isEmpty() ? "" : "\n" + m.description);
        }
        new AlertDialog.Builder(this)
                .setTitle("模型广场（点击复制 modelId）")
                .setItems(items, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface dialog, int which) {
                        TianxiClient.ModelInfo m = list.get(which);
                        copy("model_id", m.id);
                        Toast.makeText(MainActivity.this, "已复制 " + m.id, Toast.LENGTH_SHORT).show();
                    }
                })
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
    }
}
