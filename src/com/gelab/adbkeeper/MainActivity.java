package com.gelab.adbkeeper;

import android.app.Activity;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Bundle;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Status screen, built in code (no XML layouts). Remote D-pad moves focus between the two buttons. */
public class MainActivity extends Activity {
    private static final int BG = 0xFF0F1419;
    private static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;

    private TextView messageView;
    private TextView statusView;
    private TextView errorView;
    private Button ensureButton;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().getDecorView().setBackgroundColor(BG);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        scroll.setFillViewport(true);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(64), dp(36), dp(64), dp(36));
        scroll.addView(root, new ScrollView.LayoutParams(MATCH, WRAP));

        TextView title = text("ADB 守护", 40, Color.WHITE);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);
        root.addView(text("开机后自动把 ADB 调试（adb_enabled）恢复为 1，并每 15 分钟复查一次", 22, 0xFF9AA7B2), top(6));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        ensureButton = button("立即恢复");
        Button scheduleButton = button("重新调度守护");
        LinearLayout.LayoutParams first = new LinearLayout.LayoutParams(WRAP, WRAP);
        first.rightMargin = dp(36);
        row.addView(ensureButton, first);
        row.addView(scheduleButton, new LinearLayout.LayoutParams(WRAP, WRAP));
        root.addView(row, top(28));

        messageView = text("", 26, 0xFFFFD54F);
        root.addView(messageView, top(22));

        statusView = text("", 28, 0xFFE6EDF3);
        statusView.setLineSpacing(dp(8), 1f);
        root.addView(statusView, top(18));

        errorView = text("", 24, 0xFFFF6B6B);
        root.addView(errorView, top(14));

        root.addView(text("授权：adb shell pm grant com.gelab.adbkeeper android.permission.WRITE_SECURE_SETTINGS\n"
                + "测试：adb shell am broadcast -n com.gelab.adbkeeper/.EnsureReceiver", 20, 0xFF7D8590), top(26));

        setContentView(scroll);

        ensureButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                messageView.setText("立即恢复 → " + Keeper.ensure(MainActivity.this, "manual"));
                refresh();
            }
        });
        scheduleButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                boolean ok = Keeper.schedulePeriodic(MainActivity.this);
                messageView.setText(ok ? "已重新调度：每 15 分钟检查一次（重启后保留）" : "调度失败，请查看 logcat（tag ADBKeeper）");
                refresh();
            }
        });

        // Opening the app also counts as a check, and makes sure the periodic job exists.
        Keeper.schedulePeriodic(this);
        messageView.setText("打开应用时自动检查 → " + Keeper.ensure(this, "app-open"));
        ensureButton.requestFocus();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    private void refresh() {
        SharedPreferences p = Keeper.prefs(this);
        int adb = Keeper.readGlobal(this, Settings.Global.ADB_ENABLED);
        int dev = Keeper.readGlobal(this, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED);
        boolean granted = Keeper.hasWriteSecure(this);

        StringBuilder sb = new StringBuilder();
        sb.append("adb_enabled 当前值：").append(adb).append(adb == 1 ? "（已开启）" : "（已关闭）").append('\n');
        sb.append("开发者选项 development_settings_enabled：").append(dev).append('\n');
        sb.append("WRITE_SECURE_SETTINGS：").append(granted ? "已授予" : "未授予（请先执行下方授权命令）").append('\n');
        sb.append("周期守护任务（15 分钟）：").append(Keeper.isPeriodicScheduled(this) ? "已调度" : "未调度").append('\n');
        sb.append("上次检查：").append(Keeper.fmt(p.getLong(Keeper.K_LAST_CHECK, 0)))
                .append(suffix(p.getString(Keeper.K_LAST_CHECK_SRC, null))).append('\n');
        sb.append("上次恢复：").append(Keeper.fmt(p.getLong(Keeper.K_LAST_RESTORE, 0)))
                .append(suffix(p.getString(Keeper.K_LAST_RESTORE_SRC, null))).append('\n');
        sb.append("累计恢复次数：").append(p.getInt(Keeper.K_RESTORE_COUNT, 0)).append('\n');
        sb.append("上次触发来源：").append(p.getString(Keeper.K_LAST_TRIGGER, "从未")).append("（")
                .append(Keeper.fmt(p.getLong(Keeper.K_LAST_TRIGGER_TIME, 0))).append("）\n");
        sb.append("上次屏幕唤醒触发：").append(Keeper.fmt(p.getLong(Keeper.K_LAST_SCREEN_WAKE, 0)))
                .append("（来源 ").append(p.getString(Keeper.K_LAST_SCREEN_WAKE_SRC, "从未")).append("）\n");
        sb.append("收到的开机触发（最近一次）：")
                .append(p.getString(Keeper.K_LAST_BOOT_ACTION, "从未")).append("（")
                .append(Keeper.fmt(p.getLong(Keeper.K_LAST_BOOT, 0))).append("）\n");
        sb.append("无障碍服务：").append(Keeper.isA11yEnabled(this) ? "已开启" : "未开启").append('\n');
        sb.append("通知监听：").append(RevivalListener.isConnected() ? "已连接" : "未连接").append('\n');
        sb.append("上次复活来源（revival）时间：")
                .append(Keeper.fmt(p.getLong(Keeper.K_LAST_REVIVAL, 0)))
                .append("（来源 ").append(p.getString(Keeper.K_LAST_REVIVAL_SRC, "从未")).append("）\n");
        sb.append("开机复查闹钟：").append(p.getString(Keeper.K_LAST_ALARM_MODE, "未调度")).append('\n');
        sb.append("写入失败次数：").append(p.getInt(Keeper.K_FAIL_COUNT, 0));
        statusView.setText(sb.toString());

        String err = p.getString(Keeper.K_LAST_ERROR, null);
        if (err != null && err.length() > 0) {
            errorView.setText("上次失败（" + Keeper.fmt(p.getLong(Keeper.K_LAST_ERROR_TIME, 0)) + "）：" + err);
            errorView.setVisibility(View.VISIBLE);
        } else {
            errorView.setVisibility(View.GONE);
        }
        statusView.setTextColor(adb == 1 && granted ? 0xFFE6EDF3 : 0xFFFFB74D);
    }

    private static String suffix(String src) {
        return src == null ? "" : "（来源 " + src + "）";
    }

    private TextView text(String s, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        return t;
    }

    private Button button(String label) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 28);
        b.setTextColor(Color.WHITE);
        b.setPadding(dp(40), dp(18), dp(40), dp(18));
        b.setFocusable(true);
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[]{android.R.attr.state_pressed}, round(0xFF1565C0, Color.WHITE));
        s.addState(new int[]{android.R.attr.state_focused}, round(0xFF1E88E5, Color.WHITE));
        s.addState(new int[0], round(0xFF2D333B, 0xFF444C56));
        b.setBackground(s);
        b.setStateListAnimator(null);
        b.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override
            public void onFocusChange(View v, boolean hasFocus) {
                float scale = hasFocus ? 1.08f : 1f;
                v.animate().scaleX(scale).scaleY(scale).setDuration(120).start();
            }
        });
        return b;
    }

    private GradientDrawable round(int fill, int stroke) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp(14));
        g.setStroke(dp(3), stroke);
        return g;
    }

    private LinearLayout.LayoutParams top(int marginDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(MATCH, WRAP);
        lp.topMargin = dp(marginDp);
        return lp;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
