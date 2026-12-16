package com.kt2960.ebgtemproot;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

import rikka.shizuku.Shizuku;
import rikka.shizuku.ShizukuRemoteProcess;

/**
 * 通过 Shizuku 以 shell（uid 2000）身份执行命令 / 写文件。
 * 与 adb shell 等价：设备端所有步骤都用它，避免 PC 参与。
 */
final class Shell {

    /** 单次命令输出上限，超出保留尾部（避免异常命令把进程内存吃光）。 */
    private static final int MAX_OUTPUT = 512 * 1024;

    private static final String[] ENV = {
            "PATH=/debug_ramdisk:/system/bin:/system/xbin:/sbin",
            "HOME=/data/local/tmp",
            "TMPDIR=/data/local/tmp",
    };

    private Shell() {
    }

    static final class Result {
        final int code;
        final String out;
        final boolean timedOut;
        /** 启动/通信层错误（Shizuku 抛出），正常退出时为 null。 */
        final String error;

        Result(int code, String out, boolean timedOut, String error) {
            this.code = code;
            this.out = out;
            this.timedOut = timedOut;
            this.error = error;
        }

        String trim() {
            return out.trim();
        }
    }

    static ShizukuRemoteProcess open(String cmd) throws Exception {
        // 整条命令放进 { } 里统一重定向，兼容 cmd 自身带 & / 重定向的写法
        String wrapped = "{ " + cmd + "; } 2>&1";
        return Shizuku.newProcess(new String[]{"/system/bin/sh", "-c", wrapped}, ENV, "/data/local/tmp");
    }

    static Result run(String cmd, long timeoutMs) {
        ShizukuRemoteProcess p = null;
        StringBuffer out = new StringBuffer();
        int code = -1;
        boolean timedOut = false;
        String error = null;
        try {
            p = open(cmd);
            final InputStream stream = p.getInputStream();
            Thread reader = new Thread(() -> {
                char[] buf = new char[4096];
                int n;
                try (InputStreamReader isr = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
                    while ((n = isr.read(buf)) > 0) {
                        out.append(buf, 0, n);
                        if (out.length() > MAX_OUTPUT) {
                            out.delete(0, out.length() - MAX_OUTPUT);
                        }
                    }
                } catch (IOException ignored) {
                    // 进程被 destroy 时流会抛异常，属正常收尾
                }
            }, "shell-reader");
            reader.setDaemon(true);
            reader.start();

            boolean finished = p.waitForTimeout(timeoutMs, TimeUnit.MILLISECONDS);
            if (finished) {
                code = p.exitValue();
            } else {
                timedOut = true;
                try {
                    p.destroy();
                } catch (Exception ignored) {
                }
            }
            reader.join(finished ? 2000 : 1000);
        } catch (Throwable t) {
            error = t.getClass().getSimpleName() + ": " + t.getMessage();
        } finally {
            if (p != null) {
                try {
                    p.destroy();
                } catch (Exception ignored) {
                }
            }
        }
        return new Result(code, out.toString(), timedOut, error);
    }

    /** 把一段文本写到设备文件（内容原样，不做 shell 转义）。 */
    static void write(String remote, String content, int mode) throws Exception {
        try (InputStream in = new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8))) {
            push(in, remote, mode);
        }
    }

    /**
     * 把流写到设备文件并 chmod。
     * 先写临时文件，按字节数确认写完后再 mv 覆盖目标并 chmod，
     * 避免同大小旧文件被误判为成功；也不依赖 waitFor（不同版本服务端行为不一致）。
     */
    static long push(InputStream src, String remote, int mode) throws Exception {
        long total = 0;
        String tmp = remote + ".part";
        String modeStr = String.format(Locale.US, "%o", mode);
        Result rm = run("rm -f '" + tmp + "'", 15000);
        if (rm.timedOut || rm.error != null || rm.code != 0) {
            throw new IOException("无法清理临时文件: " + errText(rm));
        }
        ShizukuRemoteProcess p = open("cat > '" + tmp + "'");
        boolean ok = false;
        try {
            OutputStream os = p.getOutputStream();
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = src.read(buf)) > 0) {
                os.write(buf, 0, n);
                total += n;
            }
            os.flush();
            os.close(); // EOF：cat 收到后把缓冲写完并退出

            String size = "";
            for (int i = 0; i < 40; i++) {
                Result r = run("stat -c %s '" + tmp + "'", 20000);
                if (r.timedOut || r.error != null) {
                    throw new IOException("无法校验写入大小: " + errText(r));
                }
                size = r.out.trim();
                if (size.matches("\\d+") && size.equals(String.valueOf(total))) {
                    ok = true;
                    break;
                }
                Thread.sleep(50);
            }
            if (!ok) {
                throw new IOException("写入 " + remote + " 不完整（期望 " + total + "，实际 " + (size.isEmpty() ? "无" : size) + "）");
            }
        } finally {
            try {
                p.destroy();
            } catch (Exception ignored) {
            }
            if (!ok) {
                run("rm -f '" + tmp + "'", 15000);
            }
        }
        Result mv = run("mv -f '" + tmp + "' '" + remote + "' && chmod " + modeStr + " '" + remote + "'", 20000);
        if (mv.timedOut || mv.error != null || mv.code != 0) {
            run("rm -f '" + tmp + "'", 15000);
            throw new IOException("替换 " + remote + " 失败: " + errText(mv));
        }
        return total;
    }

    static String errText(Result r) {
        if (r.error != null) {
            return r.error;
        }
        if (r.timedOut) {
            return "超时";
        }
        String o = r.out.trim();
        return o.isEmpty() ? ("exit " + r.code) : o;
    }
}
