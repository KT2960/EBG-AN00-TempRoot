# EBG-AN00 临时 Root + Magisk

> 荣耀 30 Pro（EBG-AN00，HarmonyOS 4.2.0.121，内核 Linux 5.10.43）上的
> **临时 root**：通过 CVE-2026-43499 取得 uid=0，并在内存中完成 **Magisk 31.1 live 安装**。
>
> ⚠️ **仅限自有设备与经授权的安全研究。** 详见文末《法律与伦理声明》。

## 这是什么

本项目是一套**设备侧无持久化**的 root 方案：

```
PC(Windows) ──adb──> EBG-AN00
  1. slide 干跑泄漏 KASLR
  2. exploit(CVE-2026-43499) 内核任意读写 → uid=0
  3. 内存中 live 安装 Magisk 31.1（magiskd / su）
  4. 重启即失效，需重跑
```

所有改动都在内存中（`/debug_ramdisk` tmpfs），**重启即失效**；持久部分只有
`/data/adb`（Magisk 配置/模块/授权策略）。本项目复用
[WM-BT/IonStack-EBG](https://github.com/WM-BT/IonStack-EBG) 的 EBG-AN00 适配
（`target.h`、Magisk payload）；`repro/bin` 中的 `cve-2026-43499`/`hu` 为本地重编版，
细节见 `docs/OPTIMIZATION.md`。

## 能力矩阵（已在真机验证）

| 能力 | 状态 |
|---|---|
| 临时 root（uid=0，SELinux 行为层 permissive） | ✅ |
| Magisk 31.1 live 安装 + `su` | ✅ |
| 偏移自检 5 符号（security_hook_heads / ashmem_misc / ashmem_fops / init_cred / selinux_state） | ✅ |
| 开机自动恢复 | ❌（需另写 EBG 版 watcher） |

## 目录结构

| 路径 | 内容 |
|---|---|
| `ebg-temproot.sh` | 一键脚本：重启 → 提权 → 自检 → Magisk → `su` 授权 |
| `ebg-lsposed.sh` | 设备侧 LSPosed 拉起/查询/强制修复脚本（PC 自动流程与 APK 共用） |
| `docs/` | 详细文档：实测记录、适配、优化 |
| `_ebg/config_filtered.txt` | 设备 `/proc/config.gz` 关键配置 |
| `_ebg/run/` | 实测证据日志（`final_evidence.txt`、`reroot_evidence.txt`、`prev/`） |
| `_ebg/IonStack-EBG-main/` | 上游克隆（gitignore）；`repro/bin/` 含本地重编的 `cve-2026-43499`/`hu` 与 `.orig` 备份 |
| `patches/EBG-AN00-enotty-gate.patch` | 本地重编的 ENOTTY 重试门（基于 `qwe28256/IonStack-HW@f4bca6e`） |
| `android/` | 手机端 APK（Shizuku 授权，设备上跑完整流程），见 `docs/APP.md` |
| `LICENSE` | Apache-2.0（原创部分） |
| `NOTICE` | 第三方引用声明（不打包） |

## 快速开始

### 0) 声明

运行前请确认：**这是你自己的设备**，或你已获得设备所有者与相关代码作者的明确授权，
并了解临时 root / 内核内存利用可能导致的设备损坏风险。详见文末声明。

### 1) 环境

- Windows 10/11 + Git Bash（bash 4+，需 cygpath）+ adb（加入 PATH 或设 `REPRO_ADB`）
- EBG-AN00，HarmonyOS 4.2.0.x，内核 5.10.43（build 2025-11-27），已开启 USB 调试
- **可用的 Python**：`python -c 'print(1)'` 必须有输出；脚本探测 `python`（回退 `py`），
  全不可用则跳过偏移比对。

### 2) 第三方材料（本仓库不打包）

在**本仓库根目录**执行（必要时先 `mkdir -p _ebg`）：

```bash
git clone https://github.com/WM-BT/IonStack-EBG _ebg/IonStack-EBG-main
```

确认以下文件存在：

```
_ebg/IonStack-EBG-main/repro/bin/cve-2026-43499
_ebg/IonStack-EBG-main/repro/bin/hu
_ebg/IonStack-EBG-main/repro/bin/slide-ebg.so
_ebg/IonStack-EBG-main/repro/payload/magisk-payload/arm64-v8a/{magisk,magisk32,magiskboot,magiskinit,magiskpolicy,busybox}
_ebg/IonStack-EBG-main/repro/payload/magisk-payload/assets/{addon.d.sh,app_functions.sh,boot_patch.sh,module_installer.sh,uninstaller.sh,util_functions.sh}
_ebg/IonStack-EBG-main/repro/payload/magisk-43499-device.sh
```

> `repro/bin/cve-2026-43499` 与 `hu` 已替换为本地重编版（原文件 `.orig` 备份）。
> 重新 clone 上游后需按 `docs/OPTIMIZATION.md` 重编，或用 `.orig` 回退。

### 3) 启动

```bash
bash ebg-temproot.sh                  # 重启 -> 提权 -> 自检 -> Magisk -> su 授权
bash ebg-temproot.sh --no-magisk      # 只要临时 root
bash ebg-temproot.sh --no-reboot      # 本 boot 还没打过链时用（否则必然失败）
bash ebg-temproot.sh --no-lsposed     # 不自动拉起 LSPosed
bash ebg-temproot.sh --force-offsets  # 跳过机型/内核 build 闸门（换固件调试时用）
```

等 2-4 分钟，日志出现 `root OK` 与 `magisk=31.1:MAGISK:R`。验证：

```bash
adb shell su -c id                    # uid=0(root)
adb shell /debug_ramdisk/magisk -v    # 31.1:MAGISK:R
```

### 4) 手机端 APK（不接电脑）

`android/` 是同一套流程的 Android 端实现：用 **Shizuku** 拿到 shell（uid 2000）后，
在手机上完成闸门 → KASLR → 提权 → 偏移自检 → Magisk 安装。

```bash
cd android && ./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

构建时会把 `_ebg/IonStack-EBG-main/repro` 下的设备端组件打进 APK assets
（仓库仍不打包第三方二进制）。使用前先在 Shizuku 里启动服务并授权；重启后
Shizuku 服务同样需要重新启动。细节、限制与自动化参数见 `docs/APP.md`。

### 注意

- 每个 boot 只有一次机会；CFI 未命中会写 `.cve_miscfops_poison`，必须重启重跑。
- 单轮成功率受页捕获影响。当前重编版带 ENOTTY 同 boot 重试门（见 `docs/OPTIMIZATION.md`），
  实测连续 4 个 boot 命中；失败直接重跑脚本（会重启）。
- 同一 boot 成功一次后不能重打。

## 原理（详见 `docs/EBG-ADAPTATION.md` / `docs/EBG-NOTES.md`）

- **CVE-2026-43499（GhostLock）**：KernelSnitch 页捕获 → rtmutex `remove_waiter` UAF →
  `rb_erase` 任意写 → 劫持 `ashmem_misc.fops` → configfs 内核任意读写
- **SELinux 行为层 permissive**：不修改 `getenforce`，通过伪造 policydb 让检查放行
- **Magisk live 安装**：`/data/adb` 持久 + `/debug_ramdisk` 临时
- **偏移绑定内核 build**：OTA 换内核后必须重算（见 `docs/EBG-ADAPTATION.md` §10）

## 相关文档

| 文档 | 内容 |
|---|---|
| `docs/EBG-NOTES.md` | 实测记录、证据、踩坑与限制 |
| `docs/EBG-ADAPTATION.md` | 符号偏移、物理布局、`task_struct` 适配 |
| `docs/OPTIMIZATION.md` | ENOTTY 重试门与本地重编 |

## 已知限制

1. 临时性：root/Magisk 重启即失效
2. 页捕获成功率受 boot 状态影响；旧预编译约 50%，本地重编 + ENOTTY 重试门后实测连续 4/4
3. 手机端 APK 需通过 Shizuku 获取 shell（uid 2000），重启后需重新启动 Shizuku；APK 不安装 Magisk 管理器，需要图形界面时手动安装官方 Magisk v31.1 管理器
4. LSPosed 支持需已安装并启用的 Zygisk LSPosed 模块（本工具不会自行安装 LSPosed 模块或管理器；内置 `ebg-lsposed.sh` 仅提供拉起/快速修复，PC 自动步骤可用 `--no-lsposed` 关闭），不含其他 Zygisk 框架
5. KernelSU 不可用（该内核无 `CONFIG_KPROBES`）
6. 无开机自动恢复 watcher

## 致谢

- [WM-BT/IonStack-EBG](https://github.com/WM-BT/IonStack-EBG)（GPL-3.0）：
  EBG-AN00 适配、预编译 bin 与 Magisk payload
- [djakh564/LIO-AL00-Proot](https://github.com/djakh564/LIO-AL00-Proot)：
  Magisk live 安装蓝本（仅引用，不分发）
- [topjohnwu/Magisk](https://github.com/topjohnwu/Magisk)（GPL-3.0）

## 许可证

本项目原创部分采用 **Apache License 2.0**（见 `LICENSE`）。
本仓库不打包任何第三方代码；引用的 IonStack-EBG / LIO / Magisk 仅以链接方式引用，
其代码与二进制版权归各自作者所有，遵循各自许可证（GPL-3.0 等）。

## 法律与伦理声明

本项目仅面向**自有设备的兼容性研究、系统定制与安全学习**。使用者必须：
1. 只对自己拥有或获得明确书面授权的设备使用；
2. 遵守所在国家/地区法律（包括但不限于计算机系统安全、逆向工程与出口管制相关法规）；
3. 不将本项目用于未授权设备、他人设备或任何非法用途；
4. 理解内核内存利用可能导致设备不稳定、数据丢失或硬件损坏，风险自负；
5. 漏洞信息（CVE-2026-43499）请遵循负责任披露原则，不要用于大规模攻击。

作者不对任何滥用或由此产生的后果承担责任。
