package com.kt2960.ebgtemproot;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.os.Build;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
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
    private TextView tvLsposed;
    private TextView tvDevice;
    private TextView tvKernel;
    private TextView tvBoot;
    private TextView tvPhase;
    private TextView tvGuideManager;
    private TextView tvGuideSteps;
    private Button btnStart;
    private Button btnLsposed;
    private Button btnLsposedRepair;
    private Button btnSoftReboot;
    private Button btnReboot;
    private Switch swMagisk;
    private View homePage;
    private View guidePage;
    private TextView tabHome;
    private TextView tabGuide;
    private AlertDialog logDialog;
    private TextView logDialogText;
    private ScrollView logDialogScroll;

    private boolean autoPending;
    private boolean autoForce;
    private boolean pendingAfterPerm;
    private boolean notifPrompted;
    private boolean rootAcquired;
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
        tvLsposed = findViewById(R.id.tvLsposed);
        tvDevice = findViewById(R.id.tvDevice);
        tvKernel = findViewById(R.id.tvKernel);
        tvBoot = findViewById(R.id.tvBoot);
        tvPhase = findViewById(R.id.tvPhase);
        tvGuideManager = findViewById(R.id.tvGuideManager);
        tvGuideSteps = findViewById(R.id.tvGuideSteps);
        tvGuideManager.setText(formatGuide(getString(R.string.guide_manager)));
        tvGuideSteps.setText(formatGuide(getString(R.string.guide_text)));
        btnStart = findViewById(R.id.btnStart);
        btnLsposed = findViewById(R.id.btnLsposed);
        btnLsposedRepair = findViewById(R.id.btnLsposedRepair);
        btnSoftReboot = findViewById(R.id.btnSoftReboot);
        swMagisk = findViewById(R.id.swMagisk);
        homePage = findViewById(R.id.homePage);
        guidePage = findViewById(R.id.guidePage);
        tabHome = findViewById(R.id.tabHome);
        tabGuide = findViewById(R.id.tabGuide);

        tabHome.setOnClickListener(v -> selectTab(false));
        tabGuide.setOnClickListener(v -> selectTab(true));
        selectTab(false);

        btnStart.setOnClickListener(v -> startRun());
        btnLsposed.setOnClickListener(v -> confirmLsposed(false));
        btnLsposedRepair.setOnClickListener(v -> confirmLsposed(true));
        btnSoftReboot.setOnClickListener(v -> confirmSoftReboot());
        findViewById(R.id.btnGrant).setOnClickListener(v -> requestShizuku());
        btnReboot = findViewById(R.id.btnReboot);
        btnReboot.setOnClickListener(v -> confirmReboot());
        findViewById(R.id.btnRefresh).setOnClickListener(v -> refreshStatus());
        findViewById(R.id.btnCopy).setOnClickListener(v -> copyLog());
        findViewById(R.id.btnLogDetail).setOnClickListener(v -> showLogDialog());
        findViewById(R.id.btnClear).setOnClickListener(v -> Engine.get().clearLog());

        binderReceivedListener = this::refreshStatus;
        binderDeadListener = () -> ui(() -> {
            tvShizuku.setText("未运行（先在 Shizuku 启动服务）");
            tvShell.setText("-");
            tvRoot.setText("-");
            tvMagisk.setText("-");
            tvLsposed.setText("-");
            rootAcquired = false;
            syncRunUi();
        });
        Shizuku.addRequestPermissionResultListener(permResult);
        Shizuku.addBinderReceivedListener(binderReceivedListener);
        Shizuku.addBinderDeadListener(binderDeadListener);

        if (savedInstanceState != null) {
            pendingAfterPerm = savedInstanceState.getBoolean("pendingAfterPerm", false);
            notifPrompted = savedInstanceState.getBoolean("notifPrompted", false);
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
        tvPhase.setText("当前阶段：" + Engine.get().phase());
        updatePhaseColor(Engine.get().phase());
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
        outState.putBoolean("pendingAfterPerm", pendingAfterPerm);
        outState.putBoolean("notifPrompted", notifPrompted);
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
        if (logDialog != null && logDialog.isShowing() && logDialogText != null) {
            if (logDialogText.getText().toString().equals(getString(R.string.log_empty))) {
                logDialogText.setText("");
            }
            logDialogText.append(line + "\n");
            logDialogScroll.post(() -> {
                if (logDialog != null && logDialog.isShowing() && logDialogScroll != null) {
                    logDialogScroll.fullScroll(View.FOCUS_DOWN);
                }
            });
        }
    }

    @Override
    public void onPhase(String phase, boolean running) {
        if (isDestroyed()) {
            return;
        }
        tvPhase.setText("当前阶段：" + phase);
        updatePhaseColor(phase);
        syncRunUi();
    }

    @Override
    public void onFinished(boolean ok, long runId) {
        if (isDestroyed() || runId != Engine.get().currentRunId()) {
            return;
        }
        syncRunUi();
        updatePhaseColor(Engine.get().phase());
        if (Engine.get().isLsposedRepairRun(runId)) {
            toast(ok ? "LSPosed 修复指令已执行（若应用断开请重新打开查看）" : "LSPosed 修复失败：看日志最后一段");
        } else if (Engine.get().isLsposedOnlyRun(runId)) {
            toast(ok ? "LSPosed 已拉起（若应用断开请重新打开查看）" : "LSPosed 拉起失败：看日志最后一段");
        } else if (ok && !Engine.get().isLastRunMagiskReady()) {
            toast("完成：临时 root 已生效（未安装/未校验 Magisk）");
        } else {
            toast(ok ? "完成：root + Magisk 已生效（内存态）" : "失败：看日志最后一段");
        }
        refreshStatus();
    }

    // ------------------------------------------------------------------ actions

    private void syncRunUi() {
        boolean running = Engine.get().isRunning();
        boolean rebooting = Engine.get().isRebooting();
        boolean busy = running || rebooting;
        btnStart.setEnabled(!busy);
        btnStart.setText(running ? "执行中…" : (rebooting ? "重启中…" : getString(R.string.start)));
        btnLsposed.setEnabled(!busy);
        btnLsposedRepair.setEnabled(!busy && rootAcquired);
        btnSoftReboot.setEnabled(!busy && rootAcquired);
        swMagisk.setEnabled(!busy);
        btnReboot.setEnabled(!busy);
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
        if (Engine.get().isRebooting()) {
            clearAutoPending();
            toast("正在重启，稍后再试");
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
        if (Engine.get().isRebooting()) {
            toast("正在重启，稍后再试");
            return;
        }
        clearAutoPending();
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

    private void confirmLsposed(boolean repair) {
        if (Engine.get().isRunning()) {
            toast("已有任务在运行");
            return;
        }
        if (Engine.get().isRebooting()) {
            toast("正在重启，稍后再试");
            return;
        }
        if (repair && !rootAcquired) {
            toast("尚未获取 root：请先完成一键临时 root");
            return;
        }
        String title = repair ? "一键修复 LSPosed 框架？" : "拉起 LSPosed？";
        String msg = repair
                ? "流程：停止旧 lspd → 重写检测基线 → 启动 lspd → 软重启 zygote。"
                    + "\n\n需要本 boot 已获取 root 且 Magisk 在运行；重启 zygote 会短暂闪屏/黑屏，"
                    + "本应用可能被系统断开，等 15~25 秒后重新打开应用即可查看状态。"
                : "流程：启动 lspd → 软重启 zygote。需要本 boot 已获取 root 并安装 Magisk。"
                    + "\n\n重启 zygote 会短暂闪屏/黑屏，本应用可能被系统断开，属正常现象；"
                    + "等 15~25 秒后重新打开应用即可查看状态。";
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(msg)
                .setNegativeButton("取消", null)
                .setPositiveButton(repair ? "修复" : "拉起", (d, w) -> launchLsposed(repair))
                .show();
    }

    private void launchLsposed(boolean repair) {
        if (isDestroyed() || isFinishing()) {
            return;
        }
        if (Engine.get().isRunning()) {
            toast("已有任务在运行");
            return;
        }
        if (Engine.get().isRebooting()) {
            toast("正在重启，稍后再试");
            return;
        }
        if (repair && !rootAcquired) {
            toast("尚未获取 root：请先完成一键临时 root");
            return;
        }
        boolean ping;
        try {
            ping = Shizuku.pingBinder();
        } catch (Throwable t) {
            ping = false;
        }
        if (!ping) {
            toast("Shizuku 未运行，正在打开 Shizuku");
            openShizuku();
            return;
        }
        try {
            if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                toast(repair ? "请先授权 Shizuku 再点「一键修复 LSPosed」" : "请先授权 Shizuku 再点「拉起 LSPosed」");
                Shizuku.requestPermission(REQ_SHIZUKU);
                return;
            }
        } catch (Throwable t) {
            toast("Shizuku 状态读取失败，请重试");
            refreshStatus();
            return;
        }
        try {
            if (repair) {
                RootService.startLsposedRepair(this);
            } else {
                RootService.startLsposed(this);
            }
        } catch (RuntimeException e) {
            toast("无法启动前台服务：" + e.getMessage());
        }
    }

    private void confirmSoftReboot() {
        if (Engine.get().isRunning()) {
            toast("已有任务在运行");
            return;
        }
        if (Engine.get().isRebooting()) {
            toast("正在重启，稍后再试");
            return;
        }
        if (!rootAcquired) {
            toast("尚未获取 root：请先完成一键临时 root");
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("软重启 zygote？")
                .setMessage("只重启 Android 框架（setprop ctl.restart zygote），不重启内核，"
                        + "内存中的临时 root / Magisk 会保留。"
                        + "\n\n期间会短暂黑屏/闪屏，本应用会被系统断开，Shizuku 服务需要重新启动；"
                        + "等 15~25 秒后重新启动 Shizuku 并打开本应用即可。")
                .setNegativeButton("取消", null)
                .setPositiveButton("软重启", (d, w) -> {
                    if (Engine.get().softReboot()) {
                        syncRunUi();
                    }
                })
                .show();
    }

    private void confirmReboot() {
        if (Engine.get().isRunning()) {
            toast("任务运行中，不能重启");
            return;
        }
        if (Engine.get().isRebooting()) {
            toast("已经在重启中");
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("重启设备？")
                .setMessage("用于清掉本 boot 的残留（每 boot 只能打一次链）。"
                        + "\n重启后 Shizuku 服务会停止，需要重新启动 Shizuku 再回到本应用。")
                .setNegativeButton("取消", null)
                .setPositiveButton("重启", (d, w) -> {
                    if (Engine.get().reboot()) {
                        syncRunUi();
                    }
                })
                .show();
    }

    private void copyLog() {
        copyLogText(Engine.get().logText());
    }

    private void copyLogText(String text) {
        if (text == null || text.isEmpty()) {
            toast("暂无日志");
            return;
        }
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        cm.setPrimaryClip(ClipData.newPlainText("ebg-root-log", text));
        toast("日志已复制");
    }

    private void selectTab(boolean guide) {
        guidePage.setVisibility(guide ? View.VISIBLE : View.GONE);
        homePage.setVisibility(guide ? View.GONE : View.VISIBLE);
        tabGuide.setTextColor(getColor(guide ? R.color.accent : R.color.muted));
        tabHome.setSelected(!guide);
        tabGuide.setSelected(guide);
        tabHome.setTextColor(getColor(guide ? R.color.muted : R.color.accent));
        tabGuide.setTypeface(null, guide ? Typeface.BOLD : Typeface.NORMAL);
        tabHome.setTypeface(null, guide ? Typeface.NORMAL : Typeface.BOLD);
    }

    private void showLogDialog() {
        String text = Engine.get().logText();
        if (text == null || text.isEmpty()) {
            text = getString(R.string.log_empty);
        }
        logDialogText = new TextView(this);
        logDialogText.setText(text);
        logDialogText.setTypeface(Typeface.MONOSPACE);
        logDialogText.setTextSize(12f);
        logDialogText.setTextColor(getColor(R.color.text));
        logDialogText.setTextIsSelectable(true);
        logDialogScroll = new ScrollView(this);
        logDialogScroll.setBackgroundResource(R.drawable.bg_log);
        int pad = (int) (10 * getResources().getDisplayMetrics().density);
        logDialogScroll.setPadding(pad, pad, pad, pad);
        logDialogScroll.addView(logDialogText, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        int maxH = (int) (getResources().getDisplayMetrics().heightPixels * 0.6f);
        logDialogScroll.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, maxH));
        logDialog = new AlertDialog.Builder(this)
                .setTitle(R.string.log_dialog_title)
                .setView(logDialogScroll)
                .setPositiveButton(R.string.copy_log, (d, w) -> {
                    String cur = logDialogText != null ? logDialogText.getText().toString() : "";
                    if (cur.equals(getString(R.string.log_empty))) {
                        cur = "";
                    }
                    copyLogText(cur);
                })
                .setNegativeButton(R.string.close, null)
                .create();
        logDialog.setOnDismissListener(d -> {
            logDialog = null;
            logDialogText = null;
            logDialogScroll = null;
        });
        logDialog.show();
        logDialogScroll.post(() -> {
            if (logDialogScroll != null) {
                logDialogScroll.fullScroll(View.FOCUS_DOWN);
            }
        });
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
            rootAcquired = false;
            syncRunUi();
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
            Shell.Result hu = Shell.run("if [ -x " + Engine.RDIR + "/hu ]; then " + Engine.RDIR
                    + "/hu -c id; elif [ -x /data/local/tmp/hu ]; then /data/local/tmp/hu -c id; fi", 15000);
            Shell.Result su = Shell.run("/debug_ramdisk/su -c id", 15000);
            Shell.Result mag = Shell.run("/debug_ramdisk/magisk -v", 15000);
            Shell.Result lsp = Shell.run("pidof lspd", 15000);
            for (Shell.Result r : new Shell.Result[]{id, model, krel, boot, hu, su, mag}) {
                if (r.timedOut || r.error != null) {
                    return; // 探测途中 Shizuku 异常：保留旧状态，别用空结果覆盖
                }
            }
            final String rootText;
            final boolean rootOk;
            boolean shizukuRoot = id.error == null && !id.timedOut && id.out.contains("uid=0");
            if (shizukuRoot) {
                rootText = "已获取（Shizuku 以 root 运行）" + suffixUid(id.out);
                rootOk = true;
            } else if (hu.out.contains("uid=0") && !hu.timedOut && hu.error == null) {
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
            final String lspText;
            final int lspColor;
            String lspPid = "";
            if (lsp.error == null && !lsp.timedOut) {
                for (String ln : lsp.out.split("\n")) {
                    ln = ln.trim();
                    if (ln.matches("[0-9 ]+")) {
                        lspPid = ln;
                    }
                }
            }
            boolean lspBridge = false;
            if (!lspPid.isEmpty()) {
                String st = Engine.get().probeLsposedStatus();
                lspBridge = st != null && st.contains("桥接: 已连接");
            }
            if (!lspPid.isEmpty() && lspBridge) {
                lspText = "运行中（pid " + lspPid + "，桥接正常）";
                lspColor = R.color.accent;
            } else if (!lspPid.isEmpty()) {
                lspText = "进程在（pid " + lspPid + "，桥接未确认）";
                lspColor = R.color.warn;
            } else {
                lspText = rootOk ? "未运行（点「拉起 LSPosed」或「一键修复」）" : "未运行（需先获取 root）";
                lspColor = R.color.muted;
            }
            final String bootText = boot.out.trim().replace("\n", "  ");
            final String idText = id.out.trim();
            final String idDisplay = uidLabel(idText);
            final String modelText = model.out.replace("\n", " · ").trim();
            final String krelText = krel.out.trim();
            ui(() -> {
                if (gen != probeGen) {
                    return;
                }
                rootAcquired = rootOk;
                syncRunUi();
                Log.i("EbgRoot", "probe id=" + idText + " model=" + modelText + " kernel=" + krelText
                        + " root=" + rootText + " magisk=" + magText + " lsposed=" + lspText);
                tvShell.setText(idDisplay);
                tvRoot.setText(rootText);
                tvRoot.setTextColor(getColor(rootOk ? R.color.accent : R.color.muted));
                tvMagisk.setText(magText);
                tvMagisk.setTextColor(getColor(magOk ? R.color.accent : R.color.muted));
                tvLsposed.setText(lspText);
                tvLsposed.setTextColor(getColor(lspColor));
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
        tvLsposed.setText("-");
        tvDevice.setText("-");
        tvKernel.setText("-");
        tvBoot.setText("-");
        rootAcquired = false;
        syncRunUi();
    }

    private void ui(Runnable r) {
        main.post(() -> {
            if (!isDestroyed()) {
                r.run();
            }
        });
    }

    private static String uidLabel(String idOut) {
        String t = idOut == null ? "" : idOut.trim();
        int sp = t.indexOf(' ');
        return sp > 0 ? t.substring(0, sp) : t;
    }

    private CharSequence formatGuide(String raw) {
        SpannableStringBuilder out = new SpannableStringBuilder();
        String[] blocks = raw.split("\n\n");
        for (int i = 0; i < blocks.length; i++) {
            String block = blocks[i];
            int nl = block.indexOf('\n');
            String head = nl >= 0 ? block.substring(0, nl) : block;
            String body = nl >= 0 ? block.substring(nl + 1) : "";
            if (i > 0) {
                out.append("\n\n");
            }
            int hs = out.length();
            out.append(head);
            out.setSpan(new StyleSpan(Typeface.BOLD), hs, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            out.setSpan(new ForegroundColorSpan(getColor(R.color.accent)), hs, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            if (!body.isEmpty()) {
                out.append("\n").append(body);
            }
        }
        return out;
    }

    private void updatePhaseColor(String phase) {
        if (tvPhase == null) {
            return;
        }
        String p = phase == null ? "" : phase;
        int color;
        if (p.contains("失败")) {
            color = R.color.danger;
        } else if (p.contains("完成") || p.contains("已启动") || p.contains("已修复")) {
            color = R.color.accent;
        } else if (p.contains("空闲")) {
            color = R.color.muted;
        } else {
            color = R.color.warn;
        }
        tvPhase.setTextColor(getColor(color));
    }

    private static String suffixUid(String idOut) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("uid=0\\(\\w+\\)").matcher(idOut);
        return m.find() ? " · " + m.group() : "";
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }
}
