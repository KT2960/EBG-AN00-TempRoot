# 手机端 APK（android/）

> 目标：不接电脑，在手机上用 **Shizuku** 拿到 shell 身份后跑完
> CVE-2026-43499 → Magisk 31.1 live 安装。仅限自有设备。

## 1. 它做了什么

PC 脚本 `ebg-temproot.sh` 的每一步设备侧动作都平移到了 APK 里，PC 只负责 adb 的部分
（推文件、重启等待）改由 Shizuku 的 shell 进程完成：

| PC 脚本（adb） | APK（Shizuku） |
|---|---|
| `adb push repro/bin/*` | 内置 assets → 流式写入 `/data/local/tmp/ebg-app/`（按字节数校验） |
| `adb shell <cmd>` | `Shizuku.newProcess({"sh","-c",cmd})`，uid=2000 shell |
| `adb shell "hu -c id"` | 同上，轮询 `uid=0` |
| `adb shell "su -c id"` | 同上，Magisk 起来后可用 |
| `adb reboot` + 等待 | 界面「重启」按钮走 Shizuku shell 执行 `reboot`，不自动等待开机；也可手动重启 |

流水线（`Engine.java`）：

1. 环境检查：Shizuku 状态、`id`（shell 2000；若 Shizuku 本身以 root 运行则跳过提权直接走 root shell）、
   机型/内核/build 闸门
2. 推送组件：`cve_ebg.so` / `hu` / `slideonly.so`（Magisk payload 到 `/data/local/tmp/magisk-adb`
   在 6/6 才推）；随后检测 hu 中继是否已存活，没有才检查 poison 残留
   （poison 文件内容创建时的 boot_id，与当前 `/proc/sys/kernel/random/boot_id` 不同 = 上个 boot 残留，自动清理；
   相同/读不出 = 本 boot 残留，拒绝并要求重启）
3. KASLR 泄露：`LD_PRELOAD=slideonly.so FOPS_PAGE_DRY_RUN=1 /system/bin/true`，解析 `base=`
4. 提权：后台 setsid 启动 exploit，5s 轮询 `hu -c id`；命中 ENOTTY 重试门时同 boot 再试（最多 3 次）
5. 自检：root 执行 kallsyms 脚本（shell 模式经 `hu -c '… && sh …'`，root 模式直接 `sh`），
   Java 侧算 5 个符号偏移是否与 `ANCHORS` 一致；脚本结束会恢复 `kptr_restrict` 原值
6. Magisk：脚本写到 shell 侧后由 **root** 拷进 `/data/local/tmp/ebg-root`（0700）再执行
   `launch_setup.sh`，以 root 启动 `magisk-43499-device.sh up`
   （setup.sh 要写 `/debug_ramdisk`、`/dev/.hagisk_dev`，以 shell 跑会报「需要 root 权限」；
   `/dev/.hagisk_dev` 收紧为 root 0700）→ 轮询 `/debug_ramdisk/magisk -v` → 写 su 策略（uid 2000）
   并校验策略行存在；已在运行时只补策略、不重装
   - 「Magisk 已在运行」快路径只在 `/debug_ramdisk/.magisk/live`（或 `/sbin/.magisk/live`）存在
     时生效，且补策略后会实测 `su -c id`；检测到非 live 的正式 Magisk 守护进程会直接中止并提示先卸载/恢复原厂 boot
   - `grantSu` 除 uid=2000 外，也会给已安装的 Magisk 管理器（`com.topjohnwu.magisk` 等）写入 su 策略，
     避免管理器 App 显示“未获取到 root”；验收日志额外打印一行`验收摘要`（hu/su/magisk/permissive）
7. 验收：`hu`（root shell 模式跳过）/ `/debug_ramdisk/su -c id` / `magisk -v` /
   tmpfs 挂载 —— 勾了 Magisk 时必须 `su=uid=0` + `31.1:MAGISK:R` + `MOUNT_OK` 同时成立
8. LSPosed（勾了 Magisk 且验收通过时自动执行）：内嵌的 `ebg-lsposed.sh`（与 PC 脚本共用同一份）
   由 root 拷到 `/data/local/tmp/ebg-root` 后执行 —— 拉起 `lspd`，等 `lspd` 初始化完成（最多 15 秒）后再 `setprop ctl.restart zygote`；
   已在运行（`pidof lspd` 且当前 boot 的 verbose 日志桥接正常）时跳过重启。模块未安装/已禁用则只记录跳过，
   **实现注意**：APK 的 `Shizuku.newProcess` 子进程必须保留 `BOOTCLASSPATH`/`ANDROID_*` 等运行时环境，
   且 `hu` 中继环境被裁剪时脚本会从 zygote 的 `/proc/<pid>/environ` 补齐，否则 `app_process`/`lspd` 会静默退出；
   不要在 `lspd` 刚出现（8 秒内）就重启 zygote，否则它会在初始化阶段因 `DeadSystemException` 崩溃，表现为“脚本要执行多次才生效”。
   不影响 root/Magisk。软重启会再次断开本应用：**首次装 Magisk 时应用已在 `LAUNCHED` 被断开，不会走到本步；
   重开应用再点「开始」时才会触发 LSPosed 并可能再次断开，等 15~25 秒重开即可**。
   状态卡「LSPosed 状态」显示 `运行中（pid …，桥接正常）` / `进程在（pid …，桥接未确认）` / `未运行`。
   也可随时点界面「拉起 LSPosed」按钮手动执行（走 RootService 前台保活，需已有 root + Magisk；拉起前会弹确认框）。
   **说明：本应用不会自行安装 LSPosed 模块或管理器**；需自行安装并启用 Zygisk LSPosed 模块。
   「拉起 LSPosed」/「一键修复 LSPosed」只是作者自用过程中遇到 LSPosed 未启动/异常时提供的快速拉起/修复按钮。
   界面另有「一键修复 LSPosed」按钮：**只有状态卡探测到 root 已获取后才会启用**（未获取 root 时置灰，点击也会提示先完成一键临时 root）；
   执行时以 `ebg-lsposed.sh --force` 强制停止旧 lspd、重写检测基线、重启 lspd 并软重启 zygote；
   同样走 RootService 前台保活并弹确认框。适合框架挂掉/桥接未就绪时一键恢复。
   同一行另有「软重启」按钮（同样需先获取 root 后启用）：通过 root 通道执行 `setprop ctl.restart zygote`，
   只重启 Android 框架、不重启内核，保留内存中的临时 root / Magisk；会断开本应用与 Shizuku 服务，
   等 15~25 秒后重新启动 Shizuku 并打开本应用即可。

> 验收用绝对路径 `/debug_ramdisk/su`：Shizuku 的进程在独立 mount namespace 里，
> 看不到 magiskd 注入的 `su`（adb shell 能看到，Shizuku shell 看不到）

## 2. 构建

设备端二进制不在仓库里（GPL 上游，见 README §2），构建时从
`_ebg/IonStack-EBG-main/repro` 复制进 APK 的 assets：

```bash
cd android
./gradlew assembleDebug          # 产物 app/build/outputs/apk/debug/app-debug.apk
# 上游在别处时：
./gradlew assembleDebug -Pupstream=/path/to/IonStack-EBG/repro
```

工具链：JDK 17、Android SDK（compileSdk 35）、AGP 8.13.1。APK 约 4.4 MB，**未混淆/未加固**，
只在你自己的设备上用。

## 3. 使用

界面底部有两个标签页：**首页**（可滚动；状态卡、Magisk 开关、操作按钮）和 **使用说明**（分步操作指引，含 Magisk 管理器需自行安装的说明）。
首页不再内嵌日志区：点「日志详情」按钮弹出对话框查看运行日志（实时更新；对话框内有「复制日志」复制当前日志，无日志时显示「暂无日志」）；
首页底部按钮仍有「复制日志」「清空」「刷新状态」等。

1. 装 Shizuku（`moe.shizuku.privileged.api`），用 adb / 无线调试把它的服务启动起来
2. 打开本应用 → 右上「授权」→ 在 Shizuku 弹窗里允许
3. 看状态卡：应显示 `uid=2000(shell)`、**Root 状态**（`已获取（hu 中继存活）` / `已获取（su 可用）` / `未获取`）、
   机型 EBG-AN00、内核 5.10.43、本 boot 状态 `CLEAN`、**Magisk 版本**（`31.1:MAGISK:R` 或 `未安装`）、
   **LSPosed 状态**（`运行中（pid …，桥接正常）` / `进程在（pid …，桥接未确认）` / `未运行`）
4. 点「开始（一键临时 root）」；Magisk 开关默认开
   - 本应用不安装 Magisk 管理器、桌面没有图标；不装不影响 `su` 与脚本使用。需要图形界面/模块管理时请手动安装官方 Magisk v31.1 管理器，应用会自动给已安装的管理器授予 su 策略
5. 完成后点「日志详情」，日志末尾应出现 `hu: uid=0`、`su: uid=0`、`magisk: 31.1:MAGISK:R`、`MOUNT_OK`；
   装了 Zygisk LSPosed 模块且验收通过后会自动拉起（日志含 `[lsposed] 已触发…` / `跳过重启`；
   zygote 软重启时应用可能被断开，日志最后几行可能来不及落盘）
6. 需要单独拉起 LSPosed 时点「拉起 LSPosed」按钮；框架异常/未就绪时点「一键修复 LSPosed」
   （需先获取 root，按钮会在探测到 root 后启用；等同于 `sh ebg-lsposed.sh --force`，不安装 `manager.apk`）。
   PC 自动流程使用默认（启动）与 `--status`（查询）参数；APK「拉起 LSPosed」用默认参数、「一键修复 LSPosed」用 `--force`。
   需要单独重启框架时点同一行的「软重启」（`setprop ctl.restart zygote`，不重启内核、保留临时 root/Magisk）。

重启后 root 消失（内存态），重新打开 Shizuku 服务再跑一次即可。

## 4. 自动化（调试用）

```bash
adb shell am start -n com.kt2960.ebgtemproot/.MainActivity \
  --ez autostart true --ez magisk true [--ez force true]
```

跳过确认弹窗直接开跑；`--ez force true` 仍保留用于调试（界面不提供该开关，日常勿用）。
这两个参数只在 **debug 构建**（debuggable）生效，仅接受 `com.android.shell` 或本应用发起的 Intent，release 包忽略；每次 Intent 只消费一次。
日志同时写 logcat（tag `EbgRoot`）和
`/data/data/com.kt2960.ebgtemproot/files/logs/root_*.log`。

## 5. 已知限制 / 坑

- **每个 boot 只能打一次链**。失败（poison、非 ENOTTY 的 CFI 失败）后必须先重启；
  应用会直接拒绝继续，不会替你重启。
- **重启后 Shizuku 服务会停**，需要重新用 adb/无线调试启动，再回应用点开始。
  （APK 无法自己重启 Shizuku，这是 Shizuku 的设计。）
- 本机实测**软重启 zygote 后 Shizuku 服务也可能变成 stale binder**：进程还在但应用探测到“未运行”，
  重新执行 `pkill shizuku_server` 并用 adb/无线调试启动 Shizuku 服务即可恢复；不影响 LSPosed 自身运行。
- **Shizuku 13.6.0 在本机（HarmonyOS 4.2 / Android 12）起不来**：
  `java.lang.UnsatisfiedLinkError: dlopen failed: ... base.apk!/lib/arm64-v8a/librish.so not found`。
  13.6.0 的 native 库在 APK 里是压缩存储的，而 server 走 zip 路径 `System.load`。
  装 **13.5.4**（libs 未压缩）即可正常启动，客户端协议兼容（API 12）。
- Shizuku 必须以 **shell (uid 2000)** 运行；如果它以 root 运行，应用会跳过提权直接装 Magisk。
- ENOTTY 重试门只对 `patches/EBG-AN00-enotty-gate.patch` 重编的 `cve-2026-43499` 有效；
  用回 `.orig` 时必须关掉重试（否则同 boot 重打有 panic 风险）。
- 应用用 `Shizuku.newProcess`（API 12.2.0 提供，13.x 已移除）；服务端 13.x 仍支持该事务。
- 前台服务只是防止切后台被杀，跑之前请保持屏幕解锁状态。
- **首次 live 安装 Magisk 会重启 zygote/system_server**：setup.sh 执行到一半时系统会杀掉所有应用进程，
  包括本应用（日志停在 `LAUNCHED`，没有提示）。Magisk 装好后**重新打开应用再点「开始」**，
  会走「已有存活的 root 中继」快路径（幂等），补写 su 策略并完成验收，约 2 秒（装了 Zygisk LSPosed
  时随后还会自动拉起 LSPosed 并再软重启一次 zygote，应用可能再次被断开，重开即可看到 LSPosed 状态）。
  这是实测（2026-12-16）的新鲜 boot + Shizuku shell(2000) 完整路径。
- **自动/手动拉起 LSPosed 也会软重启 zygote**（lspd 未运行时），同样会断开本应用；这是预期行为。
  已运行后再点不会重复重启。PC 脚本默认在 Magisk 安装成功、su 验收通过且模块已启用时自动拉起，
  可加 `--no-lsposed` 关闭；两端都复用仓库根目录的 `ebg-lsposed.sh`。
- 不要在 exploit 环境里设 `umask 077`：root 中继和它启动的 magiskd 会继承，
  `/debug_ramdisk/.magisk` 变成 0700，shell 侧的 `magisk`/`su` 会报
  `Cannot connect to daemon: Permission denied`。只对 run.out 单独 chmod 600。
- 同 boot 重试只对 ENOTTY 门开放；实测偶发重试时内核 panic 自动重启（等同手动重启，不算额外损失）。
- 实测（2026-12-15，同一个 boot 内分两次运行验证）：
  `偏移自检: 5/5 MATCH`、`hu: uid=0`、`magisk: 31.1:MAGISK:R`、
  `su: uid=0`、`permiss.: MOUNT_OK`。

## 6. 声明

同 README 末尾：仅限自有设备与授权研究；临时 root 会在内存里改内核对象，
存在黑屏/自动重启/数据损坏风险。
