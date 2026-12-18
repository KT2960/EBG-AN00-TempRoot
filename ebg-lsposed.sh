#!/system/bin/sh
# 临时 root 下拉起 LSPosed（LSPosed 守护进程 lspd + 软重启 zygote）。
#
# 用法（MT 管理器终端 / adb shell / Termux / APK 流水线均可）：
#   sh ebg-lsposed.sh                 自动 su 提权后执行：起 lspd -> 等桥接就绪 -> 软重启 zygote
#   sh ebg-lsposed.sh --force         即使 lspd 已在运行也强制重启
#   sh ebg-lsposed.sh --status        查看 lspd 与桥接状态（zygote 重启后约 15s 再跑）
#
# 注意：基于临时 root（内存态），设备重启后 root/Magisk 消失，需重新 root 后再执行。
#
# 两个关键点：
# 1. 从 Shizuku/hu 中继等被裁剪的环境里运行时缺少 BOOTCLASSPATH/ANDROID_*，
#    app_process 会静默退出导致 lspd 永远起不来；启动前从 zygote 的 /proc/<pid>/environ 补齐。
# 2. lspd 刚出现时还没完成 systemMain 初始化，此时立刻重启 zygote 会让它因
#    DeadSystemException 崩溃；必须等桥接就绪（或稳定运行足够久）后再重启 zygote。

MODDIR=/data/adb/modules/zygisk_lsposed
LOGDIR=/data/adb/lspd/log
RROOT=/data/local/tmp/ebg-root
BASELINE=$RROOT/.lsposed_baseline
STARTLOG=$RROOT/.lsposed_start.log

MODE=start
FORCE=0
for arg in "$@"; do
    case "$arg" in
        --status) MODE=status ;;
        --force) FORCE=1 ;;
        *) echo "[lsposed] 未知参数: $arg" >&2; exit 2 ;;
    esac
done

say() { echo "[lsposed] $*"; }
die() { echo "[lsposed] 错误: $*" >&2; exit 1; }

newest_log() {
    ls -t "$LOGDIR"/verbose_*.log 2>/dev/null | head -1
}

current_boot_id() {
    cat /proc/sys/kernel/random/boot_id 2>/dev/null | tr -d '\r\n'
}

now_epoch() {
    date +%s 2>/dev/null || echo 0
}

# 记录启动 lspd 前的最新日志路径、大小与时间；之后必须有新日志/新内容才算桥接。
write_baseline() {
    _log=$(newest_log)
    _size=0
    if [ -n "$_log" ]; then
        _size=$(stat -c %s "$_log" 2>/dev/null || true)
        case "$_size" in ''|*[!0-9]*) _size=0 ;; esac
    else
        _log="-"
    fi
    mkdir -p "$RROOT" && chmod 700 "$RROOT" 2>/dev/null
    printf '%s|%s|%s|%s\n' "$(current_boot_id)" "$_log" "$_size" "$(now_epoch)" > "$BASELINE" 2>/dev/null || true
    chmod 600 "$BASELINE" 2>/dev/null || true
}

# 取最新 verbose 日志，并按基线限制后续只扫描新内容；成功时设置 _log/_from。
# 基线格式：boot_id|log_path|size|start_epoch（兼容旧的三段格式）。
set_log_window() {
    _log=$(newest_log)
    [ -n "$_log" ] || return 1
    _btime=$(awk '/^btime/{print $2}' /proc/stat 2>/dev/null || true)
    _mtime=$(stat -c %Y "$_log" 2>/dev/null || true)
    [ -n "$_btime" ] && [ -n "$_mtime" ] || return 1
    [ "$_mtime" -lt "$_btime" ] 2>/dev/null && return 1
    _from=1
    if [ -r "$BASELINE" ]; then
        _line=$(cat "$BASELINE" 2>/dev/null || true)
        _b_boot=""; _b_log=""; _b_size=""; _b_time=""
        if [ -n "$_line" ]; then
            IFS='|' read -r _b_boot _b_log _b_size _b_time _extra <<EOF
$_line
EOF
        fi
        case "$_b_size" in ''|*[!0-9]*) _b_size="" ;; esac
        case "$_b_time" in ''|*[!0-9]*) _b_time="" ;; esac
        if [ "$_b_boot" = "$(current_boot_id)" ]; then
            if [ "$_log" = "$_b_log" ]; then
                _cur_size=$(stat -c %s "$_log" 2>/dev/null || true)
                if [ -z "$_cur_size" ] || [ -z "$_b_size" ] || [ "$_cur_size" -le "$_b_size" ]; then
                    return 1
                fi
                _from=$((_b_size + 1))
            else
                # 日志轮转/换了新文件：只接受基线之后创建或更新的日志，避免拿旧文件的桥接记录误判
                if [ -n "$_b_time" ] && [ "$_b_time" -gt 0 ]; then
                    [ "$_mtime" -ge "$((_b_time - 2))" ] 2>/dev/null || return 1
                else
                    return 1
                fi
            fi
        fi
    fi
    return 0
}

_log_scan() {
    if [ "$_from" -gt 1 ]; then
        tail -c +"$_from" "$_log" 2>/dev/null
    else
        cat "$_log" 2>/dev/null
    fi
}

# 桥接已连接：lspd 在跑 + 基线之后最后一条生命周期事件是“已连接”。
bridge_ok() {
    [ -n "$(pidof lspd 2>/dev/null)" ] || return 1
    set_log_window || return 1
    _latest=$(_log_scan | grep -aE "system server died|system restarted|starting new bridge|system server context dispatched|binder received|sent service to bridge" | tail -1)
    case "$_latest" in
        *"system server context dispatched"*|*"binder received"*|*"sent service to bridge"*) return 0 ;;
        *) return 1 ;;
    esac
}

# lspd 初始化完成（ActivityThread.systemMain 已结束）：正常会先打印 no response from bridge，
# 若 system_server 已在等待连接则直接出现 starting new bridge / dispatched / sent 等桥接记录。
lspd_init_ok() {
    [ -n "$(pidof lspd 2>/dev/null)" ] || return 1
    set_log_window || return 1
    _log_scan | grep -aqE "no response from bridge|starting new bridge|system server context dispatched|binder received|sent service to bridge"
}

# 补齐 app_process 运行所需的环境（Shizuku newProcess 旧实现 / hu 中继只给 3~4 个变量）。
ensure_art_env() {
    if [ -n "$BOOTCLASSPATH" ] && [ -n "$SYSTEMSERVERCLASSPATH" ] && [ -n "$ANDROID_ROOT" ]; then
        return 0
    fi
    for _p in $(pidof zygote64 2>/dev/null) $(pidof zygote 2>/dev/null) $(pidof system_server 2>/dev/null); do
        [ -r "/proc/$_p/environ" ] || continue
        _dump=$(xargs -0 -n1 echo < "/proc/$_p/environ" 2>/dev/null) || continue
        [ -n "$_dump" ] || continue
        while IFS= read -r _envline; do
            _key=${_envline%%=*}
            _val=${_envline#*=}
            [ "$_key" != "$_envline" ] || continue
            case "$_key" in
                BOOTCLASSPATH|DEX2OATBOOTCLASSPATH|SYSTEMSERVERCLASSPATH|ARK_BOOTCLASSPATH|ANDROID_ROOT|ANDROID_DATA|ANDROID_ART_ROOT|ANDROID_I18N_ROOT|ANDROID_TZDATA_ROOT|ANDROID_ASSETS|ANDROID_STORAGE|ANDROID_BOOTLOGO|ANDROID_RUNTIME_ROOT|ANDROID_ICU_DATA|ANDROID_CONSCRYPT_ROOT|ASEC_MOUNTPOINT|CUST_POLICY_DIRS|DOWNLOAD_CACHE|EXTERNAL_STORAGE|ODM_PRODUCT|OEM_ROOT|STANDALONE_RUNTIME)
                    export "$_key=$_val" ;;
            esac
        done <<EOF
$_dump
EOF
        if [ -n "$BOOTCLASSPATH" ] && [ -n "$SYSTEMSERVERCLASSPATH" ] && [ -n "$ANDROID_ROOT" ]; then
            return 0
        fi
    done
    return 1
}

# 停掉可能仍在 dexopt/等待的旧 LSPosed daemon，避免它延迟后又拉起一个 lspd。
# 用 ps+awk 一次拿 PID（逐 /proc 扫描在真机上会慢 30s+）。
_daemon_pids() {
    ps -A -o PID,ARGS 2>/dev/null | awk -v pat="$MODDIR/daemon" '$2 != "awk" && index($0, pat) { print $1 }'
}

kill_stale_daemon() {
    _pids=$(_daemon_pids)
    [ -n "$_pids" ] || return 0
    for _dpid in $_pids; do
        kill "$_dpid" 2>/dev/null || true
    done
    sleep 1
    _pids=$(_daemon_pids)
    [ -n "$_pids" ] || return 0
    for _dpid in $_pids; do
        kill -9 "$_dpid" 2>/dev/null || true
    done
}

# ---- --status：只读查询，不强制提权（非 root 时尽量显示进程，日志不可读则标注） ----
if [ "$MODE" = "status" ]; then
    _pid="$(pidof lspd 2>/dev/null || true)"
    if [ -n "$_pid" ]; then
        say "lspd 运行中: pid=$_pid"
    else
        say "lspd 未运行"
    fi
    _is_root=0
    [ "$(id -u)" = "0" ] && _is_root=1
    _log="$(newest_log)"
    _can_read=0
    if [ -n "$_log" ] && [ -r "$_log" ]; then
        _can_read=1
    fi
    if [ "$_is_root" = "1" ] || [ "$_can_read" = "1" ]; then
        if bridge_ok; then
            say "桥接: 已连接"
        else
            say "桥接: 未就绪"
        fi
    else
        say "桥接: 未知（需要 root 读取日志）"
    fi
    if [ -d "$LOGDIR" ] && [ "$_is_root" = "1" ]; then
        if [ -n "$_log" ]; then
            say "最新日志: $_log"
            grep -aE "system restarted|system server context dispatched|binder received|sent service to bridge" "$_log" 2>/dev/null | tail -5
        else
            say "还没有 verbose 日志（LSPosed 可能尚未加载）"
        fi
        _newest_mod="$(ls -t "$LOGDIR"/modules_*.log 2>/dev/null | head -1)"
        if [ -n "$_newest_mod" ]; then
            say "模块日志: $_newest_mod"
        fi
    fi
    if [ "$_is_root" = "1" ]; then
        [ -n "$_pid" ] && bridge_ok && exit 0
        exit 1
    fi
    [ -n "$_pid" ] && exit 0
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
ensure_art_env || say "警告：未找到 BOOTCLASSPATH 等运行环境，lspd 可能无法启动"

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
kill_stale_daemon
if [ -n "$(pidof lspd 2>/dev/null || true)" ]; then
    die "旧 lspd 未能停止，请重启设备或手动处理后重试"
fi

write_baseline
say "启动 lspd…"
cd "$MODDIR" || die "无法进入 $MODDIR"
: > "$STARTLOG" 2>/dev/null || true
chmod 600 "$STARTLOG" 2>/dev/null || true
nohup setsid sh "$MODDIR/service.sh" >"$STARTLOG" 2>&1 </dev/null &

# 首次启动 daemon 可能因 dexopt/系统负载较慢，给足 90s；旧版 8s 在慢机上会误报
LSPD_WAIT=90
started=0
i=0
while [ "$i" -lt "$LSPD_WAIT" ]; do
    cur="$(pidof lspd 2>/dev/null || true)"
    if [ -n "$cur" ] && [ "$cur" != "$old" ]; then
        started=1
        break
    fi
    sleep 1
    i=$((i+1))
done
if [ "$started" != "1" ]; then
    _tail=$(tail -c 500 "$STARTLOG" 2>/dev/null | tr '\n' ' ')
    die "lspd 未启动（等待 $LSPD_WAIT 秒；service.sh 输出: ${_tail:-无}）；未重启 zygote"
fi
newpid="$cur"
say "lspd 已启动: pid=$newpid，等待初始化/桥接就绪…"

# ---- 2) 等 lspd 初始化完成再重启 zygote ----
# lspd 刚 fork 出来时还没完成 ActivityThread.systemMain；此时立刻重启 zygote 会杀掉 system_server，
# 导致 lspd 抛 DeadSystemException 退出（这正是“执行了但没生效/要执行多次”的根因）。
# 初始化完成会打印 no response from bridge（或已直接开始桥接），之后 lspd 就能扛住 system_server 重启。
INIT_WAIT=15
init_ok=0
i=0
while [ "$i" -lt "$INIT_WAIT" ]; do
    if [ -z "$(pidof lspd 2>/dev/null || true)" ]; then
        _tail=$(tail -c 500 "$STARTLOG" 2>/dev/null | tr '\n' ' ')
        die "lspd 启动后退出了（pid=$newpid；service.sh 输出: ${_tail:-无}）；未重启 zygote，请查看 /data/adb/lspd/log"
    fi
    if lspd_init_ok; then
        init_ok=1
        break
    fi
    sleep 1
    i=$((i+1))
done
if [ "$init_ok" = "1" ]; then
    say "lspd 初始化完成（约 $((i+1)) 秒）"
else
    say "lspd 已存活 $INIT_WAIT 秒（未匹配到初始化日志，按已完成初始化继续）"
fi
if [ -z "$(pidof lspd 2>/dev/null || true)" ]; then
    die "lspd 在重启 zygote 前退出；未重启 zygote，请查看 /data/adb/lspd/log"
fi

# ---- 3) 软重启 zygote ----
# 重启后系统会杀掉应用进程（MT 终端 / APK 可能随之中断），这属正常现象。
say "软重启 zygote（会短暂黑屏/闪屏，终端或应用可能被断开，属正常）…"
setprop ctl.restart zygote || die "setprop ctl.restart zygote 失败"

say "已触发。等约 15~25 秒后重新打开应用/终端，运行 status 或 --status 查看结果"