# EBG-AN00 提权优化（ENOTTY 重试门 / 本地重编）

> 本文不属于临时 root 的最小方案，只记录 2026-12-12 的重编与重试门；实测记录见
> [EBG-NOTES.md](EBG-NOTES.md)。

## 背景

- 旧 WM-BT 预编译单轮约 50%；失败常见
  `cfi misc_fops mismatch ... read=0 errno=25 (ENOTTY)`。
- ENOTTY 表示 payload 页被零页（reclaim miss）；EBG target 原来无条件 poison + 硬停。
- 上游 MRX-W19 的补丁：ENOTTY 时零表 ops 全 NULL，同 boot 重试安全，不 poison；
  `cfi_thread` 会重新请求 `doreplacefops()`（重新做页捕获）。

## 结果

- 连续 4 个 boot：`root OK @20s`、5/5 MATCH、Magisk 31.1、`su`=uid0、permissive。
- 这 4 次首轮 CFI 均命中，ENOTTY 门未被触发；它只是后备。

## 补丁

`../patches/EBG-AN00-enotty-gate.patch`（基于 `qwe28256/IonStack-HW@f4bca6e`）。

## 重编

```bash
git clone https://github.com/qwe28256/IonStack-HW _ebg/IonStack-HW
cd _ebg/IonStack-HW
git checkout f4bca6e
git apply ../../patches/EBG-AN00-enotty-gate.patch
NDK_ROOT=<NDK r27> make PROJECT=EBG-AN00
NDK_ROOT=<NDK r27> make PROJECT=EBG-AN00 hu
cp build/EBG-AN00/bin/cve-2026-43499 ../IonStack-EBG-main/repro/bin/
cp build/EBG-AN00/bin/hu            ../IonStack-EBG-main/repro/bin/
```

- 重编的 `cve` 与 `hu` 必须成对使用，不要与旧版混用。
- **不要加 `HKIP_SAFEFORK=1`**：EBG 上会让 relay 子进程停在 uid 2000。
- 回退：把 `repro/bin/*.orig` 覆盖回原名即可。
- Windows 下用 NDK 自带的 `prebuilt/windows-x86_64/bin/make.exe`（Git Bash 没有 make）。

## 脚本修复

`../ebg-temproot.sh` 已包含：Python 解释器探测（`python`，回退 `py`）、
Magisk 版本匹配 `*:MAGISK:*`、root 等待 360s。
