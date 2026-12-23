package com.hiweny.tianxiapi;

import android.content.Context;
import android.content.SharedPreferences;

import com.hiweny.tianxiapi.core.TianxiClient;

import java.security.SecureRandom;

/** 轻量配置持久化 */
public final class Prefs {
    private static final String NAME = "tianxi_api_prefs";

    public static int port(Context ctx) {
        return sp(ctx).getInt("port", 8787);
    }

    public static String apiKey(Context ctx) {
        return sp(ctx).getString("api_key", "sk-tianxi");
    }

    public static String defaultModel(Context ctx) {
        return sp(ctx).getString("model", TianxiClient.DEFAULT_MODEL);
    }

    public static String imei(Context ctx) {
        String v = sp(ctx).getString("imei", "");
        if (v == null || v.length() != 15) {
            v = randomImei();
            sp(ctx).edit().putString("imei", v).apply();
        }
        return v;
    }

    public static boolean wantRunning(Context ctx) {
        return sp(ctx).getBoolean("want_running", false);
    }

    public static boolean bootStart(Context ctx) {
        return sp(ctx).getBoolean("boot_start", true);
    }

    public static void save(Context ctx, int port, String apiKey, String model) {
        if (port < 1024 || port > 65535) port = 8787;
        sp(ctx).edit()
                .putInt("port", port)
                .putString("api_key", apiKey == null ? "" : apiKey.trim())
                .putString("model", model == null ? "" : model)
                .apply();
    }

    public static void setWantRunning(Context ctx, boolean v) {
        sp(ctx).edit().putBoolean("want_running", v).apply();
    }

    public static void setBootStart(Context ctx, boolean v) {
        sp(ctx).edit().putBoolean("boot_start", v).apply();
    }

    private static SharedPreferences sp(Context ctx) {
        return ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE);
    }

    private static String randomImei() {
        SecureRandom r = new SecureRandom();
        StringBuilder sb = new StringBuilder("86");
        for (int i = 0; i < 13; i++) sb.append(r.nextInt(10));
        return sb.toString();
    }
}
