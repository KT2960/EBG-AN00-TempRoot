package com.kt2960.ebgtemproot;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

import rikka.shizuku.Shizuku;
import rikka.shizuku.ShizukuRemoteProcess;

/**
 * 通过 Shizuku 以 shell（uid 2000）身份执行命令 / 写文件。
 * 与 adb shell 等价：设备端所有步骤都用它，避免 PC 参与。
 */
final class Shell {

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

        Result(int code, String out) {
            this.code = code;
            this.out = out;
        }

        boolean isRoot() {
            return out.contains("uid=0");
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
        StringBuilder sb = new StringBuilder();
        int code = -1;
        ShizukuRemoteProcess p = null;
        try {
            p = open(cmd);
            sb.append(readAll(p.getInputStream()));
            boolean finished = p.waitForTimeout(timeoutMs, TimeUnit.MILLISECONDS);
            if (finished) {
                code = p.exitValue();
            } else {
                p.destroy();
                sb.append("\n!! 命令超时（").append(timeoutMs / 1000).append("s）");
            }
        } catch (Throwable t) {
            sb.append("!! ").append(t.getClass().getSimpleName()).append(": ").append(t.getMessage());
        } finally {
            if (p != null) {
                try {
                    p.destroy();
                } catch (Exception ignored) {
                }
            }
        }
        return new Result(code, sb.toString());
    }

    static String readAll(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            bos.write(buf, 0, n);
        }
        return new String(bos.toByteArray(), StandardCharsets.UTF_8);
    }

    /** 把一段文本写到设备文件（内容原样，不做 shell 转义）。 */
    static void write(String remote, String content, int mode) throws Exception {
        try (InputStream in = new java.io.ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8))) {
            push(in, remote, mode);
        }
    }

    /**
     * 把流写到设备文件并 chmod。
     * 不依赖 ShizukuRemoteProcess.waitFor（不同版本服务端行为不一致），
     * 关闭 stdin 让 cat 收到 EOF，再按文件大小确认真写完了。
     */
    static long push(InputStream src, String remote, int mode) throws Exception {
        long total = 0;
        ShizukuRemoteProcess p = open("cat > '" + remote + "'");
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

            // 等 cat 落盘完成再销毁进程，否则管道尾部的数据会被丢掉
            String size = "";
            for (int i = 0; i < 200; i++) {
                size = run("stat -c %s '" + remote + "' 2>/dev/null", 20000).out.trim();
                if (size.equals(String.valueOf(total))) {
                    break;
                }
                Thread.sleep(50);
            }
            if (!size.equals(String.valueOf(total))) {
                throw new IOException("写入 " + remote + " 不完整（期望 " + total + "，实际 " + size + "）");
            }
            run("chmod " + String.format(java.util.Locale.US, "%o", mode) + " '" + remote + "'", 20000);
        } finally {
            try {
                p.destroy();
            } catch (Exception ignored) {
            }
        }
        return total;
    }

    static boolean exists(String path) {
        Result r = run("test -e '" + path + "' && echo YES || echo NO", 15000);
        return r.out.contains("YES");
    }
}
