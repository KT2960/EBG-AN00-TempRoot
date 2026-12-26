# Changelog

## 1.2.2

- **新增「软重启」按钮**（与「拉起 LSPosed」同一行）：状态卡探测到 root 已获取后启用；确认后通过 root 通道执行 `setprop ctl.restart zygote`，仅重启 Android 框架，不重启内核，内存中的临时 root / Magisk 会保留；期间应用会被断开，Shizuku 服务需要重新启动。

## 1.2.1

针对手机端 APK 的 LSPosed 修复：

- **修复「拉起 LSPosed」/「一键修复 LSPosed」按钮始终失败**：APK 通过 `Shizuku.newProcess` 启动子进程时原本只传了 `PATH/HOME/TMPDIR`，`app_process`（`lspd`）因缺 `BOOTCLASSPATH/ANDROID_*` 静默退出；现在 `Shell` 保留 Android 运行时环境，共享脚本 `ebg-lsposed.sh` 也会从 zygote 的 `/proc/<pid>/environ` 兜底补齐环境（兼容 APK 的 `hu` 中继与 MT 终端）。
- **修复临时 root 后 `lspd` 经常拉不起、脚本需多次执行才生效**：原脚本只等 `pidof lspd`（8 秒）就立即 `setprop ctl.restart zygote`，此时 `lspd` 尚未完成 `ActivityThread.systemMain`，会因 system_server 被杀抛 `DeadSystemException` 退出；现改为等待初始化完成日志（`no response from bridge` 或桥接记录，最多 15 秒）后再软重启 zygote，`lspd` 等待放宽到 90 秒；停止旧 daemon 改用 `ps+awk`（原逐 `/proc` 扫描在真机上耗时 30 秒以上），检测基线加入启动时间并排除轮转旧日志，桥接状态以最后一条生命周期事件为准。

## 1.2.0

针对手机端 APK 的修复与加固：

- **新增「一键修复 LSPosed」按钮**：状态卡探测到 root 已获取后启用；只用
  `ebg-lsposed.sh --force` 强制重启 `lspd` 并软重启 zygote，不安装 `manager.apk`。
  本应用不会自行安装 LSPosed 模块或管理器；该按钮只是作者自用遇到 LSPosed 问题时的快速拉起/修复入口。
- **加固 Magisk 运行检测**：「Magisk 已在运行」快路径要求存在 `/debug_ramdisk/.magisk/live`
  （或 `/sbin/.magisk/live`）标记，以区分本工具的 live 临时安装与正式安装在 boot 上的 Magisk；
  检测到非 live 的正式 `magiskd` 时直接中止并提示先恢复原厂 boot / 卸载正式 Magisk。
- **su 自检**：live 快路径补写策略后实测 `/debug_ramdisk/su -c id`，确认返回 `uid=0` 才跳过安装。
- **自动授权 Magisk 管理器**：`grantSu` 除 `uid=2000` 外，同时为已安装的 Magisk 管理器
  （`com.topjohnwu.magisk` 等）写入 su 策略，避免管理器 App 显示“未获取到 root”。
- **日志与提示区分**：验收新增「验收摘要」（`hu` / `su` / `magisk` / `permissive`）；
  完成 toast 区分「root + Magisk 已生效」与「临时 root 已生效（未安装/未校验 Magisk）」。
- **界面改版**：底部「首页 / 使用说明」标签页，首页可滚动；移除首页内嵌日志区，改为「日志详情」弹窗
  （实时更新；可复制当前日志；无日志时显示「暂无日志」）。
- **Magisk 管理器说明**：使用说明补充管理器需手动安装（APK 不安装、无桌面图标）。

## 1.1.0（APK 实现版本）

- 新增 Android 端 APK（`android/`），不接电脑，通过 **Shizuku**（shell / uid 2000）在手机上完成临时 root：
  环境/内核闸门 → 推送设备端组件 → KASLR 泄露 → CVE-2026-43499 提权 → 偏移自检 → Magisk 31.1 live 安装与 `su` 授权 → 验收。
- 内置设备端二进制由构建时从上游 `repro/` 复制进 APK assets（可用 `-Pupstream=` 覆盖）。
- 界面：状态卡（含 Root 状态、Magisk 版本、LSPosed 状态、本 boot poison 状态）、日志放大、复制/清空/刷新、重启按钮。
- 前台服务 + WakeLock 保活；支持自动化参数（仅 debug 构建、只接受 adb shell / 本应用发起）。
- Magisk 安装以 `hu` 中继的 root 身份启动，`su` 使用绝对路径 `/debug_ramdisk/su`；
  Magisk 已在运行时只补 su 策略、不重复 live 安装。
- 支持 poison 残留按 `boot_id` 区分跨 boot 自动清理；ENOTTY 门同 boot 自动重试；自检后恢复 `kptr_restrict`。
- 接入 LSPosed 自动/手动拉起（共享设备脚本 `ebg-lsposed.sh`），PC 脚本同步支持，可用 `--no-lsposed` 关闭。
- 文档：新增 `docs/APP.md`，更新 `README.md`、`AGENTS.md`。

## 1.0.0（最初纯 PC 脚本版本）

- PC 端一键脚本 `ebg-temproot.sh`（通过 adb）：重启 → 内核/固件闸门 → 推送设备端组件 →
  KASLR 泄露 → CVE-2026-43499 提权 → 5 符号偏移自检 → Magisk 31.1 live 安装 + `su` 授权 → 验收。
- 适配 EBG-AN00（荣耀 30 Pro，HarmonyOS 4.2.0.121 / 内核 5.10.43 / build 2025-11-27）；
  提供偏移表 `target.h`、ENOTTY 重试门补丁及适配/重编文档。
- root 与 Magisk 均为内存态 live 安装，不改 boot、不刷分区，重启后消失。