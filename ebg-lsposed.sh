#!/system/bin/sh
# 临时 root 下拉起 LSPosed（LSPosed 守护进程 lspd + 软重启 zygote）。
#
# 用法（MT 管理器终端 / adb shell / Termux / APK 流水线均可）：
#   sh ebg-lsposed.sh                 自动 su 提权后执行：起 lspd -> 软重启 zygote
#   sh ebg-lsposed.sh --install-manager   同上，并把模块自带管理器装到手机
#   sh ebg-lsposed.sh --force         即使 lspd 已在运行也强制重启
#   sh ebg-lsposed.sh --status        查看 lspd 与桥接状态（zygote 重启后约 15s 再跑）
#
# 注意：基于临时 root（内存态），设备重启后 root/Magisk 消失，需重新 root 后再执行。

MODDIR=/data/adb/modules/zygisk_lsposed
LOGDIR=/data/adb/lspd/log
MANAGER_PKG=org.lsposed.manager

MODE=start
INSTALL_MANAGER=0
FORCE=0
for arg in "$@"; do
    case "$arg" in
        --status) MODE=status ;;
        --install-manager) INSTALL_MANAGER=1 ;;
        --force) FORCE=1 ;;
        *) echo "[lsposed] 未知参数: $arg" >&2; exit 2 ;;
    esac
done

say() { echo "[lsposed] $*"; }
die() { echo "[lsposed] 错误: $*" >&2; exit 1; }

newest_log() {
    ls -t "$LOGDIR"/verbose_*.log 2>/dev/null | head -1
}

BASELINE=/data/local/tmp/ebg-root/.lsposed_baseline

current_boot_id() {
    cat /proc/sys/kernel/random/boot_id 2>/dev/null | tr -d '\r\n'
}

# 记录启动 lspd 前的最新日志路径与大小；之后必须有新日志/新内容才算桥接。
write_baseline() {
    log=$(newest_log)
    size=""
    if [ -n "$log" ]; then
        size=$(stat -c %s "$log" 2>/dev/null || true)
    fi
    mkdir -p /data/local/tmp/ebg-root && chmod 700 /data/local/tmp/ebg-root 2>/dev/null
    printf '%s|%s|%s\n' "$(current_boot_id)" "$log" "$size" > "$BASELINE" 2>/dev/null || true
    chmod 600 "$BASELINE" 2>/dev/null || true
}

# 桥接就绪：lspd 在跑 + 当前 boot 的最新 verbose 日志有桥接记录，且不是启动前基线。
bridge_ok() {
    [ -n "$(pidof lspd 2>/dev/null)" ] || return 1
    log=$(newest_log)
    [ -n "$log" ] || return 1
    btime=$(awk '/^btime/{print $2}' /proc/stat 2>/dev/null || true)
    mtime=$(stat -c %Y "$log" 2>/dev/null || true)
    [ -n "$btime" ] && [ -n "$mtime" ] || return 1
    [ "$mtime" -lt "$btime" ] 2>/dev/null && return 1
    grep_from=1
    if [ -r "$BASELINE" ]; then
        line=$(cat "$BASELINE" 2>/dev/null || true)
        b_boot=${line%%|*}
        rest=${line#*|}
        b_log=${rest%%|*}
        b_size=${rest#*|}
        case "$b_size" in ''|*[!0-9]*) b_size="" ;; esac
        if [ "$b_boot" = "$(current_boot_id)" ]; then
            cur_size=$(stat -c %s "$log" 2>/dev/null || true)
            if [ "$log" = "$b_log" ]; then
                if [ -z "$cur_size" ] || [ -z "$b_size" ] || [ "$cur_size" = "$b_size" ]; then
                    return 1
                fi
                grep_from=$((b_size + 1))
            fi
        fi
    fi
    if [ "$grep_from" -gt 1 ]; then
        tail -c +$grep_from "$log" 2>/dev/null | grep -aqE "system server context dispatched|binder received|sent service to bridge"
    else
        grep -aqE "system server context dispatched|binder received|sent service to bridge" "$log" 2>/dev/null
    fi
}

# ---- --status：只读查询，不强制提权（非 root 时尽量显示进程，日志不可读则标注） ----
if [ "$MODE" = "status" ]; then
    pid="$(pidof lspd 2>/dev/null || true)"
    if [ -n "$pid" ]; then
        say "lspd 运行中: pid=$pid"
    else
        say "lspd 未运行"
    fi
    is_root=0
    [ "$(id -u)" = "0" ] && is_root=1
    log="$(newest_log)"
    can_read=0
    if [ -n "$log" ] && [ -r "$log" ]; then
        can_read=1
    fi
    if [ "$is_root" = "1" ] || [ "$can_read" = "1" ]; then
        if bridge_ok; then
            say "桥接: 已连接"
        else
            say "桥接: 未就绪"
        fi
    else
        say "桥接: 未知（需要 root 读取日志）"
    fi
    if [ -d "$LOGDIR" ] && [ "$is_root" = "1" ]; then
        if [ -n "$log" ]; then
            say "最新日志: $log"
            grep -aE "system restarted|system server context dispatched|binder received|sent service to bridge" "$log" 2>/dev/null | tail -5
        else
            say "还没有 verbose 日志（LSPosed 可能尚未加载）"
        fi
        newest_mod="$(ls -t "$LOGDIR"/modules_*.log 2>/dev/null | head -1)"
        if [ -n "$newest_mod" ]; then
            say "模块日志: $newest_mod"
        fi
    fi
    if [ "$is_root" = "1" ]; then
        [ -n "$pid" ] && bridge_ok && exit 0
        exit 1
    fi
    [ -n "$pid" ] && exit 0
    exit 1
fi

# ---- 自行提权（仅 start 模式；参数只有固定 flag，路径拒绝单引号以免拼接注入） ----
if [ "$(id -u)" != "0" ]; then
    SELF="$0"
    case "$SELF" in
        /*) ;;
        *) SELF="$(pwd)/$SELF" ;;
    esac
    case "$SELF" in
        *"'"*) die "脚本路径包含单引号，无法安全提权：$SELF" ;;
    esac
    SU=""
    for cand in /debug_ramdisk/su su; do
        case "$cand" in
            /*) if [ -x "$cand" ]; then SU="$cand"; break; fi ;;
            *) if command -v "$cand" >/dev/null 2>&1; then SU="$cand"; break; fi ;;
        esac
    done
    [ -n "$SU" ] || die "找不到 su：请先用 APK 拿到本 boot 的临时 root"
    ARGS=""
    [ "$INSTALL_MANAGER" = "1" ] && ARGS="$ARGS --install-manager"
    [ "$FORCE" = "1" ] && ARGS="$ARGS --force"
    say "未以 root 运行，尝试通过 $SU 提权…"
    if [ -n "$ARGS" ]; then
        exec "$SU" -c "sh '$SELF'$ARGS"
    else
        exec "$SU" -c "sh '$SELF'"
    fi
fi

# ---- 环境检查 ----
[ -f "$MODDIR/service.sh" ] || die "未找到 $MODDIR/service.sh：Zygisk LSPosed 模块未安装或未启用"
if [ -e "$MODDIR/disable" ] || [ -e "$MODDIR/remove" ]; then
    die "Zygisk LSPosed 模块已禁用或待移除：$MODDIR（请先在 Magisk 中启用）"
fi
if [ -x /debug_ramdisk/magisk ] && ! /debug_ramdisk/magisk -v 2>/dev/null | grep -q ":MAGISK:"; then
    say "警告：/debug_ramdisk/magisk -v 没有返回 MAGISK，Magisk 可能未运行，Zygisk 注入不会生效"
fi

# ---- 可选：安装 LSPosed 管理器 ----
if [ "$INSTALL_MANAGER" = "1" ]; then
    if pm list packages 2>/dev/null | grep -q "$MANAGER_PKG"; then
        say "LSPosed 管理器已安装（$MANAGER_PKG）"
    else
        apk="$MODDIR/manager.apk"
        [ -f "$apk" ] || die "找不到模块自带管理器: $apk"
        tmp=/data/local/tmp/lsposed-manager.apk
        cp "$apk" "$tmp" && chmod 644 "$tmp" || die "复制 $apk 失败"
        say "安装 LSPosed 管理器…"
        pm install -r "$tmp" && rm -f "$tmp" || say "pm install 失败，可手动安装 $tmp"
    fi
fi

# ---- 幂等：已运行则跳过重启 ----
if [ "$FORCE" != "1" ] && bridge_ok; then
    say "LSPosed 已在运行（pid=$(pidof lspd 2>/dev/null)），跳过重启"
    exit 0
fi

# ---- 1) 重启 lspd ----
old="$(pidof lspd 2>/dev/null || true)"
if [ -n "$old" ]; then
    say "停止已有 lspd ($old)"
    kill $old 2>/dev/null || true
    sleep 1
    kill -9 $old 2>/dev/null || true
    i=0
    while [ "$i" -lt 5 ] && [ -n "$(pidof lspd 2>/dev/null || true)" ]; do
        sleep 1
        i=$((i+1))
    done
fi

write_baseline
say "启动 lspd…"
cd "$MODDIR" || die "无法进入 $MODDIR"
nohup setsid sh "$MODDIR/service.sh" >/dev/null 2>&1 &
started=0
i=0
while [ "$i" -lt 8 ]; do
    cur="$(pidof lspd 2>/dev/null || true)"
    if [ -n "$cur" ] && [ "$cur" != "$old" ]; then
        started=1
        break
    fi
    sleep 1
    i=$((i+1))
done
if [ "$started" != "1" ]; then
    die "lspd 未启动（service.sh 执行失败？）；未重启 zygote"
fi

# ---- 2) 软重启 zygote ----
# 重启后系统会杀掉应用进程（MT 终端 / APK 可能随之中断），这属正常现象。
say "软重启 zygote（会短暂黑屏/闪屏，终端或应用可能被断开，属正常）…"
setprop ctl.restart zygote || die "setprop ctl.restart zygote 失败"

say "已触发。等约 15~25 秒后重新打开应用/终端，运行 status 或 --status 查看结果"
