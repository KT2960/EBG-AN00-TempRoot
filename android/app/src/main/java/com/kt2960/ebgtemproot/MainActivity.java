package com.kt2960.ebgtemproot;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.method.ScrollingMovementMethod;
import android.view.View;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import rikka.shizuku.Shizuku;

public class MainActivity extends Activity implements Engine.Sink {

    private static final int REQ_SHIZUKU = 1001;
    private static final int REQ_NOTIFICATION = 1002;
    private static final String SHIZUKU_PKG = "moe.shizuku.privileged.api";

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService probe = Executors.newSingleThreadExecutor();
    private TextView tvShizuku;
    private TextView tvShell;
    private TextView tvRoot;
    private TextView tvMagisk;
    private TextView tvDevice;
    private TextView tvKernel;
    private TextView tvBoot;
    private TextView tvPhase;
    private TextView tvLog;
    private ScrollView logScroll;
    private View cardStatus;
    private Button btnExpandLog;
    private boolean logExpanded;
    private Button btnStart;
    private Button btnGrant;
    private Switch swMagisk;
    private boolean autoStart;
    private boolean autoForce;

    private Shizuku.OnRequestPermissionResultListener permResult =
            (requestCode, grantResult) -> {
                if (grantResult == PackageManager.PERMISSION_GRANTED) {
                    toast("Shizuku 已授权");
                } else {
                    toast("Shizuku 授权被拒绝");
                }
                refreshStatus();
            };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        tvShizuku = findViewById(R.id.tvShizuku);
        tvShell = findViewById(R.id.tvShell);
        tvRoot = findViewById(R.id.tvRoot);
        tvMagisk = findViewById(R.id.tvMagisk);
        tvDevice = findViewById(R.id.tvDevice);
        tvKernel = findViewById(R.id.tvKernel);
        tvBoot = findViewById(R.id.tvBoot);
        tvPhase = findViewById(R.id.tvPhase);
        tvLog = findViewById(R.id.tvLog);
        logScroll = findViewById(R.id.logScroll);
        btnStart = findViewById(R.id.btnStart);
        btnGrant = findViewById(R.id.btnGrant);
        swMagisk = findViewById(R.id.swMagisk);

        cardStatus = findViewById(R.id.cardStatus);
        btnExpandLog = findViewById(R.id.btnExpandLog);
        btnExpandLog.setOnClickListener(v -> toggleLogExpanded());
        tvLog.setMovementMethod(new ScrollingMovementMethod());

        btnStart.setOnClickListener(v -> startRun());
        btnGrant.setOnClickListener(v -> requestShizuku());
        findViewById(R.id.btnReboot).setOnClickListener(v -> confirmReboot());
        findViewById(R.id.btnRefresh).setOnClickListener(v -> refreshStatus());
        findViewById(R.id.btnCopy).setOnClickListener(v -> copyLog());
        findViewById(R.id.btnClear).setOnClickListener(v -> {
            Engine.get().clearLog();
            tvLog.setText("");
        });

        Shizuku.addRequestPermissionResultListener(permResult);
        Shizuku.addBinderReceivedListener((rikka.shizuku.Shizuku.OnBinderReceivedListener) this::refreshStatus);

        // 供自动化测试使用：adb shell am start ... --ez autostart true --ez magisk true
        if (getIntent() != null && getIntent().getBooleanExtra("autostart", false)) {
            autoStart = true;
            autoForce = getIntent().getBooleanExtra("force", false);
            swMagisk.setChecked(getIntent().getBooleanExtra("magisk", true));
            main.postDelayed(this::startRun, 1500);
        }
        Shizuku.addBinderDeadListener(() -> main.post(() -> {
            tvShizuku.setText("未运行");
            tvShell.setText("-");
        }));
    }

    @Override
    protected void onStart() {
        super.onStart();
        Engine.get().attach(this);
        tvLog.setText(Engine.get().logText());
        tvPhase.setText("当前阶段：" + Engine.get().phase());
        btnStart.setEnabled(!Engine.get().isRunning());
        refreshStatus();
    }

    @Override
    protected void onStop() {
        super.onStop();
        Engine.get().detach(this);
    }

    @Override
    protected void onDestroy() {
        Shizuku.removeRequestPermissionResultListener(permResult);
        super.onDestroy();
    }

    // ------------------------------------------------------------------ engine

    @Override
    public void onLog(String line) {
        tvLog.append(line + "\n");
        logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
    }

    @Override
    public void onPhase(String phase, boolean running) {
        tvPhase.setText("当前阶段：" + phase);
        btnStart.setEnabled(!running);
        btnStart.setText(running ? "执行中…" : "开始（一键临时 root）");
    }

    @Override
    public void onFinished(boolean ok) {
        btnStart.setEnabled(true);
        btnStart.setText("开始（一键临时 root）");
        toast(ok ? "完成：root 已生效（内存态）" : "失败：看日志最后一段");
        refreshStatus();
    }

    // ------------------------------------------------------------------ actions

    private void startRun() {
        if (Engine.get().isRunning()) {
            toast("已有任务在运行");
            return;
        }
        if (!Shizuku.pingBinder()) {
            toast("Shizuku 未运行，正在打开 Shizuku");
            openShizuku();
            return;
        }
        if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
            toast("请先授权 Shizuku");
            Shizuku.requestPermission(REQ_SHIZUKU);
            return;
        }
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, REQ_NOTIFICATION);
        }
        if (autoStart) {
            launch();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("开始临时 root？")
                .setMessage("流程：内核闸门 → 推送组件 → KASLR 泄露 → 提权 → 偏移自检"
                        + (swMagisk.isChecked() ? " → Magisk live 安装" : "")
                        + "。\n\n每个 boot 只有一次机会，中途不要操作手机；"
                        + "重启后 root 消失，需重新运行。")
                .setNegativeButton("取消", null)
                .setPositiveButton("开始", (d, w) -> launch())
                .show();
    }

    private void launch() {
        tvLog.setText("");
        Engine.get().clearLog();
        RootService.startRun(this, swMagisk.isChecked(), autoForce);
    }

    private void requestShizuku() {
        if (!Shizuku.pingBinder()) {
            openShizuku();
            return;
        }
        if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
            toast("已授权");
            return;
        }
        Shizuku.requestPermission(REQ_SHIZUKU);
    }

    private void confirmReboot() {
        new AlertDialog.Builder(this)
                .setTitle("重启设备？")
                .setMessage("用于清掉本 boot 的残留（每 boot 只能打一次链）。"
                        + "\n重启后 Shizuku 服务会停止，需要重新启动 Shizuku 再回到本应用。")
                .setNegativeButton("取消", null)
                .setPositiveButton("重启", (d, w) -> Engine.get().reboot())
                .show();
    }

    private void copyLog() {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        cm.setPrimaryClip(ClipData.newPlainText("ebg-root-log", Engine.get().logText()));
        toast("日志已复制");
    }

    private void openShizuku() {
        Intent i = getPackageManager().getLaunchIntentForPackage(SHIZUKU_PKG);
        if (i == null) {
            toast("未安装 Shizuku（moe.shizuku.privileged.api）");
            return;
        }
        startActivity(i);
    }

    // ------------------------------------------------------------------ status

    private void refreshStatus() {
        if (!Shizuku.pingBinder()) {
            tvShizuku.setText("未运行（先在 Shizuku 启动服务）");
            tvShell.setText("-");
            return;
        }
        final boolean granted = Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
        android.util.Log.i("EbgRoot", "shizuku ping=" + Shizuku.pingBinder() + " perm=" + granted
                + " ver=" + Shizuku.getVersion());
        main.post(() -> tvShizuku.setText(granted
                ? "已授权 · v" + Shizuku.getVersion()
                : "未授权（点「授权」）"));
        if (!granted) {
            return;
        }
        probe.execute(() -> {
            Shell.Result id = Shell.run("id", 20000);
            Shell.Result model = Shell.run("getprop ro.product.model; getprop ro.build.display.id", 20000);
            Shell.Result krel = Shell.run("uname -r", 20000);
            Shell.Result boot = Shell.run("cut -d' ' -f1 /proc/uptime; "
                    + "test -e /data/local/tmp/.cve_miscfops_poison && echo POISON || echo CLEAN", 20000);
            Shell.Result hu = Shell.run(Engine.RDIR + "/hu -c id", 15000);
            Shell.Result su = Shell.run("/debug_ramdisk/su -c id", 15000);
            Shell.Result mag = Shell.run("/debug_ramdisk/magisk -v", 15000);
            final String rootText;
            final boolean rootOk;
            if (hu.out.contains("uid=0")) {
                rootText = "已获取（hu 中继存活）" + suffixUid(hu.out);
                rootOk = true;
            } else if (su.out.contains("uid=0")) {
                rootText = "已获取（su 可用，hu 中继已不在）" + suffixUid(su.out);
                rootOk = true;
            } else {
                rootText = "未获取（点「开始」按需提权；每 boot 仅一次）";
                rootOk = false;
            }
            String m = mag.out.trim().replace("\n", " ");
            final String magText = m.contains(":MAGISK:") ? m : "未安装（重启后失效，需要重装）";
            final boolean magOk = m.contains(":MAGISK:");
            main.post(() -> {
                android.util.Log.i("EbgRoot", "probe id=" + id.trim() + " model=" + model.out.trim() + " kernel=" + krel.trim()
                        + " root=" + rootText + " magisk=" + magText);
                tvShell.setText(id.trim());
                tvRoot.setText(rootText);
                tvRoot.setTextColor(getColor(rootOk ? R.color.accent : R.color.muted));
                tvMagisk.setText(magText);
                tvMagisk.setTextColor(getColor(magOk ? R.color.accent : R.color.muted));
                tvDevice.setText(model.out.replace("\n", " · ").trim());
                tvKernel.setText(krel.trim());
                String b = boot.out.trim().replace("\n", "  ");
                tvBoot.setText(b);
            });
        });
    }

    /** 放大日志：收起状态卡，把日志区扩到接近整屏；再点还原。 */
    private void toggleLogExpanded() {
        logExpanded = !logExpanded;
        cardStatus.setVisibility(logExpanded ? View.GONE : View.VISIBLE);
        btnExpandLog.setText(logExpanded ? R.string.restore_log : R.string.expand_log);
        if (logExpanded) {
            logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
        }
    }

    private static String suffixUid(String idOut) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("uid=0\\(\\w+\\)").matcher(idOut);
        return m.find() ? " · " + m.group() : "";
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }
}
