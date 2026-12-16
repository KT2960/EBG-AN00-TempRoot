package com.kt2960.ebgtemproot;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.method.ScrollingMovementMethod;
import android.util.Log;
import android.view.View;
import android.widget.Button;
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
    private Button btnStart;
    private Switch swMagisk;

    private boolean logExpanded;
    private boolean autoPending;
    private boolean autoForce;
    private boolean pendingAfterPerm;
    private boolean notifPrompted;
    private int probeGen;

    private final Runnable autoStartTask = this::startRun;

    private Shizuku.OnBinderReceivedListener binderReceivedListener;
    private Shizuku.OnBinderDeadListener binderDeadListener;

    private final Shizuku.OnRequestPermissionResultListener permResult =
            (requestCode, grantResult) -> {
                if (requestCode != REQ_SHIZUKU) {
                    return;
                }
                boolean granted = grantResult == PackageManager.PERMISSION_GRANTED;
                toast(granted ? "Shizuku 已授权" : "Shizuku 授权被拒绝");
                if (!granted) {
                    pendingAfterPerm = false;
                    clearAutoPending();
                }
                refreshStatus();
                if (granted && pendingAfterPerm) {
                    pendingAfterPerm = false;
                    startRun();
                }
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
        cardStatus = findViewById(R.id.cardStatus);
        btnExpandLog = findViewById(R.id.btnExpandLog);
        btnStart = findViewById(R.id.btnStart);
        swMagisk = findViewById(R.id.swMagisk);

        btnExpandLog.setOnClickListener(v -> toggleLogExpanded());
        tvLog.setMovementMethod(new ScrollingMovementMethod());

        btnStart.setOnClickListener(v -> startRun());
        findViewById(R.id.btnGrant).setOnClickListener(v -> requestShizuku());
        findViewById(R.id.btnReboot).setOnClickListener(v -> confirmReboot());
        findViewById(R.id.btnRefresh).setOnClickListener(v -> refreshStatus());
        findViewById(R.id.btnCopy).setOnClickListener(v -> copyLog());
        findViewById(R.id.btnClear).setOnClickListener(v -> {
            Engine.get().clearLog();
            tvLog.setText("");
        });

        binderReceivedListener = this::refreshStatus;
        binderDeadListener = () -> ui(() -> {
            tvShizuku.setText("未运行（先在 Shizuku 启动服务）");
            tvShell.setText("-");
            tvRoot.setText("-");
            tvMagisk.setText("-");
        });
        Shizuku.addRequestPermissionResultListener(permResult);
        Shizuku.addBinderReceivedListener(binderReceivedListener);
        Shizuku.addBinderDeadListener(binderDeadListener);

        if (savedInstanceState != null) {
            if (savedInstanceState.getBoolean("logExpanded", false)) {
                logExpanded = true;
                cardStatus.setVisibility(View.GONE);
                btnExpandLog.setText(R.string.restore_log);
            }
            pendingAfterPerm = savedInstanceState.getBoolean("pendingAfterPerm", false);
            notifPrompted = savedInstanceState.getBoolean("notifPrompted", false);
            autoPending = savedInstanceState.getBoolean("autoPending", false);
            autoForce = savedInstanceState.getBoolean("autoForce", false);
        }

        handleAutomationIntent(getIntent(), savedInstanceState != null);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleAutomationIntent(intent, false);
    }

    @Override
    protected void onStart() {
        super.onStart();
        Engine.get().attach(this);
        tvLog.setText(Engine.get().logText());
        tvPhase.setText("当前阶段：" + Engine.get().phase());
        syncRunUi();
        refreshStatus();
    }

    @Override
    protected void onStop() {
        super.onStop();
        Engine.get().detach(this);
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putBoolean("logExpanded", logExpanded);
        outState.putBoolean("pendingAfterPerm", pendingAfterPerm);
        outState.putBoolean("notifPrompted", notifPrompted);
        outState.putBoolean("autoPending", autoPending);
        outState.putBoolean("autoForce", autoForce);
    }

    @Override
    protected void onDestroy() {
        Shizuku.removeRequestPermissionResultListener(permResult);
        Shizuku.removeBinderReceivedListener(binderReceivedListener);
        Shizuku.removeBinderDeadListener(binderDeadListener);
        probe.shutdownNow();
        main.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_NOTIFICATION) {
            boolean granted = grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            boolean wasPending = pendingAfterPerm;
            pendingAfterPerm = false;
            if (!granted) {
                toast("未授予通知权限：进度通知不会显示");
            }
            if (wasPending) {
                startRun();
            }
        }
    }

    // ------------------------------------------------------------------ engine

    @Override
    public void onLog(String line) {
        if (isDestroyed()) {
            return;
        }
        tvLog.append(line + "\n");
        logScroll.post(() -> {
            if (!isDestroyed()) {
                logScroll.fullScroll(View.FOCUS_DOWN);
            }
        });
    }

    @Override
    public void onPhase(String phase, boolean running) {
        if (isDestroyed()) {
            return;
        }
        tvPhase.setText("当前阶段：" + phase);
        syncRunUi();
    }

    @Override
    public void onFinished(boolean ok, long runId) {
        if (isDestroyed()) {
            return;
        }
        syncRunUi();
        toast(ok ? "完成：root 已生效（内存态）" : "失败：看日志最后一段");
        refreshStatus();
    }

    // ------------------------------------------------------------------ actions

    private void syncRunUi() {
        boolean running = Engine.get().isRunning();
        btnStart.setEnabled(!running);
        btnStart.setText(running ? "执行中…" : "开始（一键临时 root）");
    }

    private void clearAutoPending() {
        autoPending = false;
        autoForce = false;
    }

    private void startRun() {
        if (Engine.get().isRunning()) {
            clearAutoPending();
            toast("已有任务在运行");
            return;
        }
        boolean ping;
        try {
            ping = Shizuku.pingBinder();
        } catch (Throwable t) {
            ping = false;
        }
        if (!ping) {
            clearAutoPending();
            toast("Shizuku 未运行，正在打开 Shizuku");
            openShizuku();
            return;
        }
        int perm;
        try {
            perm = Shizuku.checkSelfPermission();
        } catch (Throwable t) {
            clearAutoPending();
            toast("Shizuku 状态读取失败，请重试");
            refreshStatus();
            return;
        }
        if (perm != PackageManager.PERMISSION_GRANTED) {
            pendingAfterPerm = true;
            toast("请先授权 Shizuku");
            try {
                Shizuku.requestPermission(REQ_SHIZUKU);
            } catch (Throwable t) {
                pendingAfterPerm = false;
                clearAutoPending();
                toast("无法发起 Shizuku 授权");
            }
            return;
        }
        if (Build.VERSION.SDK_INT >= 33 && !notifPrompted
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
            notifPrompted = true;
            pendingAfterPerm = true;
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, REQ_NOTIFICATION);
            return;
        }
        if (autoPending) {
            boolean force = autoForce;
            clearAutoPending();
            launch(force);
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("开始临时 root？")
                .setMessage("流程：内核闸门 → 推送组件 → KASLR 泄露 → 提权 → 偏移自检"
                        + (swMagisk.isChecked() ? " → Magisk live 安装" : "")
                        + "。\n\n每个 boot 只有一次机会，中途不要操作手机；"
                        + "重启后 root 消失，需重新运行。")
                .setNegativeButton("取消", null)
                .setPositiveButton("开始", (d, w) -> launch(false))
                .show();
    }

    private void launch(boolean force) {
        if (isDestroyed() || isFinishing()) {
            return;
        }
        if (Engine.get().isRunning()) {
            toast("已有任务在运行");
            return;
        }
        clearAutoPending();
        tvLog.setText("");
        Engine.get().clearLog();
        try {
            RootService.startRun(this, swMagisk.isChecked(), force);
        } catch (RuntimeException e) {
            toast("无法启动前台服务：" + e.getMessage());
        }
    }

    private void requestShizuku() {
        boolean ping;
        try {
            ping = Shizuku.pingBinder();
        } catch (Throwable t) {
            ping = false;
        }
        if (!ping) {
            openShizuku();
            return;
        }
        try {
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                toast("已授权");
                return;
            }
            Shizuku.requestPermission(REQ_SHIZUKU);
        } catch (Throwable t) {
            toast("Shizuku 状态读取失败");
            refreshStatus();
        }
    }

    private void confirmReboot() {
        if (Engine.get().isRunning()) {
            toast("任务运行中，不能重启");
            return;
        }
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

    /** 自动化参数只在 debuggable 构建、且首次创建/新 Intent 时生效一次。 */
    private void handleAutomationIntent(Intent intent, boolean recreation) {
        if (intent == null || recreation) {
            return;
        }
        if ((getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) == 0) {
            return;
        }
        String from = null;
        try {
            from = getLaunchedFromPackage();
        } catch (Throwable ignored) {
        }
        Log.i("EbgRoot", "automation request from=" + from);
        if (from != null && !"com.android.shell".equals(from) && !getPackageName().equals(from)) {
            return;
        }
        if (!intent.getBooleanExtra("autostart", false)) {
            return;
        }
        boolean magisk = intent.getBooleanExtra("magisk", true);
        boolean force = intent.getBooleanExtra("force", false);
        intent.removeExtra("autostart");
        intent.removeExtra("magisk");
        intent.removeExtra("force");
        autoForce = force;
        swMagisk.setChecked(magisk);
        autoPending = true;
        main.postDelayed(autoStartTask, 1500);
    }

    /** 放大日志：收起状态卡，把日志区扩到接近整屏；再点还原。 */
    private void toggleLogExpanded() {
        logExpanded = !logExpanded;
        cardStatus.setVisibility(logExpanded ? View.GONE : View.VISIBLE);
        btnExpandLog.setText(logExpanded ? R.string.restore_log : R.string.expand_log);
        if (logExpanded) {
            logScroll.post(() -> {
                if (!isDestroyed()) {
                    logScroll.fullScroll(View.FOCUS_DOWN);
                }
            });
        }
    }

    private void refreshStatus() {
        if (isDestroyed()) {
            return;
        }
        boolean ping;
        try {
            ping = Shizuku.pingBinder();
        } catch (Throwable t) {
            ping = false;
        }
        if (!ping) {
            probeGen++;
            tvShizuku.setText("未运行（先在 Shizuku 启动服务）");
            clearProbeFields();
            return;
        }
        final boolean granted;
        final int ver;
        try {
            granted = Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
            ver = Shizuku.getVersion();
        } catch (Throwable t) {
            probeGen++;
            tvShizuku.setText("Shizuku 状态读取失败");
            clearProbeFields();
            return;
        }
        Log.i("EbgRoot", "shizuku ping=true perm=" + granted + " ver=" + ver);
        tvShizuku.setText(granted ? "已授权 · v" + ver : "未授权（点「授权」）");
        if (!granted) {
            probeGen++;
            return;
        }
        final int gen = ++probeGen;
        probe.execute(() -> {
            if (isDestroyed()) {
                return;
            }
            Shell.Result id = Shell.run("id", 20000);
            Shell.Result model = Shell.run("getprop ro.product.model; getprop ro.build.display.id", 20000);
            Shell.Result krel = Shell.run("uname -r", 20000);
            Shell.Result boot = Shell.run("cut -d' ' -f1 /proc/uptime; "
                    + "p=/data/local/tmp/.cve_miscfops_poison; "
                    + "if [ -e $p ]; then b=$(awk '/^btime/{print $2}' /proc/stat); m=$(stat -c %Y $p 2>/dev/null); "
                    + "if [ -n \"$m\" ] && [ \"$m\" -lt \"$b\" ]; then echo CLEAN; else echo POISON; fi; "
                    + "else echo CLEAN; fi", 20000);
            Shell.Result hu = Shell.run(Engine.RDIR + "/hu -c id", 15000);
            Shell.Result su = Shell.run("/debug_ramdisk/su -c id", 15000);
            Shell.Result mag = Shell.run("/debug_ramdisk/magisk -v", 15000);
            for (Shell.Result r : new Shell.Result[]{id, model, krel, boot, hu, su, mag}) {
                if (r.timedOut || r.error != null) {
                    return; // 探测途中 Shizuku 异常：保留旧状态，别用空结果覆盖
                }
            }
            final String rootText;
            final boolean rootOk;
            if (hu.out.contains("uid=0") && !hu.timedOut && hu.error == null) {
                rootText = "已获取（hu 中继存活）" + suffixUid(hu.out);
                rootOk = true;
            } else if (su.out.contains("uid=0") && !su.timedOut && su.error == null) {
                rootText = "已获取（su 可用，hu 中继已不在）" + suffixUid(su.out);
                rootOk = true;
            } else {
                rootText = "未获取（点「开始」按需提权；每 boot 仅一次）";
                rootOk = false;
            }
            String m = mag.out.trim().replace("\n", " ");
            final String magText = m.contains(":MAGISK:") ? m : "未安装（重启后失效，需要重装）";
            final boolean magOk = m.contains(":MAGISK:");
            final String bootText = boot.out.trim().replace("\n", "  ");
            final String idText = id.out.trim();
            final String modelText = model.out.replace("\n", " · ").trim();
            final String krelText = krel.out.trim();
            ui(() -> {
                if (gen != probeGen) {
                    return;
                }
                Log.i("EbgRoot", "probe id=" + idText + " model=" + modelText + " kernel=" + krelText
                        + " root=" + rootText + " magisk=" + magText);
                tvShell.setText(idText);
                tvRoot.setText(rootText);
                tvRoot.setTextColor(getColor(rootOk ? R.color.accent : R.color.muted));
                tvMagisk.setText(magText);
                tvMagisk.setTextColor(getColor(magOk ? R.color.accent : R.color.muted));
                tvDevice.setText(modelText);
                tvKernel.setText(krelText);
                tvBoot.setText(bootText);
            });
        });
    }

    private void clearProbeFields() {
        tvShell.setText("-");
        tvRoot.setText("-");
        tvMagisk.setText("-");
        tvDevice.setText("-");
        tvKernel.setText("-");
        tvBoot.setText("-");
    }

    private void ui(Runnable r) {
        main.post(() -> {
            if (!isDestroyed()) {
                r.run();
            }
        });
    }

    private static String suffixUid(String idOut) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("uid=0\\(\\w+\\)").matcher(idOut);
        return m.find() ? " · " + m.group() : "";
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }
}
