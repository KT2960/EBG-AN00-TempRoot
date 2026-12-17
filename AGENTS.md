# AGENTS.md

本文件是仓库级的 agent 约定，适用于所有 AI 编码代理。覆盖三件事：
**怎么跑脚本**、**失败怎么处置**、**换内核/换固件怎么适配**。

> 仓库定位：EBG-AN00（荣耀 30 Pro，HarmonyOS 4.2.0.121 / Linux 5.10.43 / Kirin 990）的
> 临时 root 方案（CVE-2026-43499 提权 + Magisk 31.1 live 安装）。仅限自有设备。

## 0. 关键路径

| 对象 | 位置 |
|---|---|
| 一键脚本 | `ebg-temproot.sh`（step 0-6；闸门在 step 0，偏移自检在 step 4） |
| LSPosed 脚本 | `ebg-lsposed.sh`（PC 自动步骤与 APK 共用；`--status` / `--force`） |
| PC 侧日志 | `_ebg/run/ebg_YYYYmmdd_HHMMSS.log`（最新一份即本次） |
| 设备侧日志 | `/data/local/tmp/{run.out,slideout.log,oc_setup.log}` |
| 偏移表 | `_ebg/IonStack-EBG-main/lion-port/src/targets/EBG-AN00/target.h` |
| 脚本内锚点 | `ebg-temproot.sh` 的 `ANCHORS`（5 个符号，必须与 target.h 一致） |
| 设计文档 | `docs/EBG-NOTES.md`（实测）、`docs/EBG-ADAPTATION.md`（适配原理）、`docs/OPTIMIZATION.md`（重编） |
| 手机端 APK | `android/`（Shizuku 通道；构建/限制见 `docs/APP.md`） |

## 1. 跑脚本（agent 流程）

### 1.1 前置自检

```bash
adb devices | grep -q "EBG-AN00.*device"        # 设备在线；unauthorized 就解锁手机授权
adb shell getprop sys.boot_completed            # 1
python -c 'print(1)'                            # 有输出（只影响偏移自检，没有也能跑）
ls _ebg/IonStack-EBG-main/repro/bin/{cve-2026-43499,hu,slide-ebg.so}
ls _ebg/IonStack-EBG-main/repro/payload/magisk-43499-device.sh
```

缺上游或缺 bin：按 README §2 准备，或用 `repro/bin/*.orig` 回退，或按 §5.7 重编。
不满足就先修，不要带病开跑 —— 每轮失败都要多赔一个 boot。

### 1.2 执行

```bash
bash ebg-temproot.sh          # 默认重启 -> 提权 -> Magisk；典型 2-4 min，最坏约 15 min
```

- **后台运行 + 长等待（≥900s）**：脚本含 `reboot` + 30s + 开机等待（最多 300s）+ 静置 45s +
  root 轮询（最多 360s）+ Magisk 轮询（最多 150s）。不要 5s 一次轮询。
- 不要并发跑第二份：上一轮没结束时再跑会打断 boot，等于白扔一次机会。
- 只有「本 boot 干净」才加 `--no-reboot`：uptime < 120s、无 poison、本 boot 没打过链。
- 常用环境变量：`SETTLE=45`（开机静置秒数）、`REPRO_ADB=<adb 路径>`、`EBG_REPO=<上游目录>`。
- Magisk/su 验收通过且检测到已启用的 Zygisk LSPosed 模块时，PC 脚本会自动拉起 LSPosed（软重启 zygote）；加 `--no-lsposed` 关闭。
- 运行期间别动手机（解锁、滑动、装应用都会改变页分配），也别手动 `adb reboot`。

### 1.3 读结果

只看退出码和日志，不要凭"最后一行像成功"下结论：

| 退出码 | 含义 | 下一步 |
|---|---|---|
| 0 | 流程走完 | 仍要做 §6 验证（Magisk 可能被跳过） |
| 2 | 参数/环境问题（adb 缺失、缺二进制、无设备） | 修环境后重跑 |
| 3 | 推送失败或 KASLR 泄露失败 | 按 §3 处理 |
| 4 | 提权失败（CFI 未命中 / relay 死） | 按 §3 处理 |
| 5 | 闸门拒绝（内核/固件与偏移表不符） | 按 §5 适配 |

成功后向用户回报：`su -c id`、`magisk -v`、`hu -c id`、permissive 四项结果，
以及本次日志路径（`ls -t _ebg/run/ebg_*.log | head -1`）。

## 2. 失败先做三件事

```bash
adb shell 'cut -d" " -f1 /proc/uptime'                 # 是否还是失败的那一 boot
adb shell 'ls /data/local/tmp/.cve_miscfops_poison'    # 有 = 本 boot 已废
tail -40 "$(ls -t _ebg/run/ebg_*.log | head -1)"
```

poison 存在、或 uptime 明显大于本次运行耗时 → **先重启，不要调参**。

## 3. 症状 → 处置

| 症状 | 含义 | 动作 |
|---|---|---|
| `!! 型号不是 …` / `内核版本 … != 期望` / `内核 build=… != 期望`（exit 5） | 闸门：偏移表与当前内核不符 | 走 §5；不要用 `--force-offsets` 绕过 |
| `!! KASLR 泄露失败（tracefs 被占/内核不匹配）`（exit 3） | slide 干跑没拿到 `_text` | 重启重试一次；连续两次 → 偏移表/内核不匹配，走 §5 |
| exit 4，`run.out` 尾有 `cfi misc_fops mismatch` / `read=0` / `errno=25` | 页捕获未命中（reclaim miss） | 本 boot 不能再打，重启重跑；重编版有 ENOTTY 门会先同 boot 重试 |
| exit 4，但 `run.out` 有 `exploit completed` / `root=1`，`hu -c id` 空 | relay 进程没活下来 | 重启重跑；反复出现则确认 `cve` 与 `hu` 同源成对（§5.7） |
| `hu -c id` 返回 uid=2000 | relay 在但没 root | 检查是否设了 `HKIP_SAFEFORK=1`（必须不设）；否则重跑 |
| 偏移自检 1-5 行 `MISMATCH` | 偏移表与内核不符（1 行也算） | 先确认 `python -c 'print(1)'` 有输出；仍 MISMATCH → §5 |
| `magisk=<空>（最后输出: Cannot connect to daemon…）` | magiskd 没起来 | 看 `/data/local/tmp/oc_setup.log`；确认 `SVC_PERM=1`、`SKIP_CGROUP=1` |
| `su -c id` 非 root，但 `hu -c id` 是 root | policies 没写进去 | 用 `hu -f` 跑 su 授权脚本：`magisk --sqlite "INSERT OR REPLACE INTO policies(uid,policy,until,logging,notification) VALUES(2000,2,0,1,1)"` |
| 黑屏 / 自动重启 | `PANIC_ON_OOPS=y`，写错目标 | 等开机重跑；同一 boot 不要找原因 |

查看 `run.out` 关键行：

```bash
adb shell 'grep -aE "slide-kaslr-ok|hu deploy|rootsvc|exploit completed|cfi misc_fops|retry gate" /data/local/tmp/run.out' | tr -d '\r'
```

## 4. 不要做

- 同一 boot 内重试：poison 会拒绝，继续打只会把 `pi_blocked_on` 残渣攒到 panic。
- 日常加 `--force-offsets`：它只跳过闸门，不修正偏移，等于拿一个 boot 赌。
- 设 `HKIP_SAFEFORK=1`：EBG 上 relay 子进程降权到 2000 后回不去。
- 混用 `cve-2026-43499` 与 `hu` 的不同来源（必须同源成对，见 §5.7）。

## 5. 换内核 / 换固件适配

### 5.1 判定变了什么

```bash
adb shell 'getprop ro.product.model; getprop ro.build.display.id'
adb shell 'uname -r; uname -v'
```

内核版本或 build 日期变了 → 偏移全部作废（偏移绑定内核 build，不是机型）。
同型号 OTA 也算。

### 5.2 config 闸门

```bash
adb shell 'zcat /proc/config.gz' > /tmp/config.new   # 或 adb pull /proc/config.gz
```

与 `_ebg/config_filtered.txt` 比对，任一项翻转就重评整条链：
`CONFIG_CFI_CLANG`、`CONFIG_PANIC_ON_OOPS`、`CONFIG_KPROBES`、`CONFIG_MODULE_SIG_FORCE`、
`CONFIG_ASHMEM`、`CONFIG_CONFIGFS_FS`、`CONFIG_SECURITY_SELINUX`、`CONFIG_KALLSYMS`、
`CONFIG_SLAB_FREELIST_RANDOM`、`CONFIG_RANDOMIZE_BASE`。

### 5.3 重算偏移

1. 干跑泄漏 `_text`（不需要 root）：

```bash
adb shell 'cd /data/local/tmp; HKIP_GATE_PATH_ENV=/data/local/tmp/.hkip_oc FOPS_PAGE_DRY_RUN=1 \
  LD_PRELOAD=/data/local/tmp/slideonly.so /system/bin/true' 2>&1 | grep -a slide-kaslr-ok
```

2. 取当前内核符号地址（需要能读 kallsyms；无 root 时从固件的 kernel 镜像离线解）：

```bash
adb shell 'su -c "grep -E \" (_text|security_hook_heads|ashmem_misc|ashmem_fops|init_cred|selinux_state)$\" /proc/kallsyms"'
```

3. `off = symbol - _text`，把 `target.h` 里所有 `*_OFF` 全部重算（符号偏移 + 结构字段偏移两类）；
   `ashmem_misc` 的 `fops` 字段是 `+0x10`（`ASHMEM_MISC_FOPS_OFF = ashmem_misc_off + 0x10`）。

4. 同步脚本锚点 `ANCHORS`（5 个值，单位十六进制不带 0x）。少改一个就会在 step 4 报 MISMATCH。

### 5.4 5/5 校验（不过不要往下打）

```bash
python - <<'PY'
import subprocess
out = subprocess.run(["adb","shell","su -c 'grep -E \" (_text|security_hook_heads|ashmem_misc|ashmem_fops|init_cred|selinux_state)$\" /proc/kallsyms'"],
                     capture_output=True, text=True).stdout
sym = {}
for line in out.splitlines():
    p = line.split()
    if len(p) >= 3: sym[p[2]] = int(p[0], 16)
base = sym["_text"]
for n in ["security_hook_heads","ashmem_misc","ashmem_fops","init_cred","selinux_state"]:
    print(f"{n:24s} 0x{sym[n]-base:x}")
PY
```

输出的 5 个值与 `ANCHORS`/`target.h` 全等才算这份偏移表与本机镜像对得上。

### 5.5 物理布局 4 常量

```bash
adb shell 'cat /proc/iomem | head -3'
```

据 `memstart_addr` 重算 `target.h` 的 `P0_PHYS_OFFSET`、`P0_KERNEL_PHYS_LOAD`、
`VMEMMAP_START`、`KERNELSNITCH_IDENTITY_*`。不要沿用旧值。

### 5.6 task_struct 偏移

反汇编内核的 `copy_process()` / `remove_waiter()` 复核 `task_struct` 的
`pi_blocked_on`、`pi_top_task` 一类字段偏移。**不要抄任何机型/任何版本的值**，
不同 build 的字段顺序会变。

### 5.7 重编与部署

```bash
git clone https://github.com/qwe28256/IonStack-HW _ebg/IonStack-HW
cd _ebg/IonStack-HW && git checkout f4bca6e
git apply ../../patches/EBG-AN00-enotty-gate.patch
NDK=<NDK r27 路径>   # Windows 用 $NDK/prebuilt/windows-x86_64/bin/make.exe
"$NDK/prebuilt/windows-x86_64/bin/make.exe" PROJECT=EBG-AN00 SHELL=/bin/bash NDK_ROOT="$NDK" -j4
NDK_ROOT="$NDK" SHELL=/bin/bash "$NDK/prebuilt/windows-x86_64/bin/make.exe" PROJECT=EBG-AN00 hu
cp build/EBG-AN00/bin/cve-2026-43499 build/EBG-AN00/bin/hu ../IonStack-EBG-main/repro/bin/
```

部署前先备份：`cp cve-2026-43499{,.orig}`、`cp hu{,.orig}`。`cve` 与 `hu` 必须成对更新。

### 5.8 更新闸门与回滚

- `ebg-temproot.sh` 顶部三个期望值：`EXPECT_MODEL` / `EXPECT_KREL` / `EXPECT_KVBUILD`。
- 回滚：把 `repro/bin/*.orig` 覆盖回原名，恢复 `ANCHORS` 与三个期望值。

## 6. 验收清单

```bash
bash -n ebg-temproot.sh
adb shell 'su -c id'                       # uid=0
adb shell /debug_ramdisk/magisk -v         # 31.1:MAGISK:R
adb shell '/data/local/tmp/hu -c id'       # uid=0
adb shell 'su -c "mount -t tmpfs none /data/local/tmp/mtc && echo MOUNT_OK; umount /data/local/tmp/mtc"'
```

全部通过才算完成；只拿到 `hu` 而没有 `su` 说明 Magisk 段有问题（见 §3 最后两行）。

## 7. 手机端 APK（android/）

- 构建：`cd android && ./gradlew assembleDebug`；设备端组件构建时从
  `_ebg/IonStack-EBG-main/repro` 复制进 assets（可用 `-Pupstream=` 覆盖）。
- 设备上等价于 §1 的 step 2-6，走 Shizuku 的 shell（uid 2000）进程；
  运行日志 `adb logcat -s EbgRoot`，也会落到应用私有 `files/logs/root_*.log`。
- APK 构建时内置 `ebg-lsposed.sh`，验收通过后自动执行；界面另有「拉起 LSPosed」与「一键修复 LSPosed」（`--force`）。
- 闸门/poison/“每 boot 一次” 规则同 §2-§4；APK 有「重启」按钮（走 Shizuku shell 执行 `reboot`），
  但不会自动等待开机，也不会替用户重启 Shizuku。
- 自动化：`adb shell am start -n com.kt2960.ebgtemproot/.MainActivity --ez autostart true --ez magisk true`。
- 已知环境坑：Shizuku 13.6.0 在本机（HarmonyOS 4.2 / A12）起不来
  （`librish.so` 在 APK 内被压缩，zip 方式 `System.load` 失败），用 13.5.4。

## 8. 改动纪律

- 偏移/闸门/二进制三者必须同步：改一处就同步 `ANCHORS`、`EXPECT_*` 与 `repro/bin`。
- 不要在设备上留下调试脚本：`/data/local/tmp` 下的临时文件用完删除；
  `_ebg/run/` 下生成的 `_*.sh` 也清掉。
- 未经确认不要 `git push`：本仓库默认只在本地提交。
