package dev.codex.watchworkshop;

import android.content.Context;
import java.io.File;
import java.io.IOException;

/**
 * 本机 root adbd 的唯一入口：进程内只读一次密钥文件，一次操作只开一个连接。
 *
 * <p>调用方把同一操作里的几条命令放进一个 {@link Body}，它们共用一次握手和一次 RSA 签名
 * （{@link AdbClient#shell} 支持在一个连接上连续开流）。调用方为包内管理器；
 * 本地插件仅在用户信任导入后，由 PluginRunner 校验协议并引用私有目录中的脚本。
 * 不向其他应用导出 shell 接口。
 */
final class RootShell {
    interface Body<T> {
        T run(AdbClient adb) throws Exception;
    }

    private static final String[] SU_PATHS = {"/system/xbin/su", "/system/bin/su", "/sbin/su"};
    private static final Object SU_LOCK = new Object();
    private static AdbClient sharedSu;
    private static RsaKeyStore keys;

    private RootShell() { }

    static synchronized RsaKeyStore keys(Context context) {
        if (keys == null) keys = new RsaKeyStore(new File(context.getApplicationContext().getFilesDir(), "adb"));
        return keys;
    }

    /** 提前生成或读入密钥；第一次生成 2048 位密钥要几秒，放在后台线程调用。 */
    static void prime(Context context) throws Exception {
        keys(context).publicKeyLine();
    }

    static String findSuBinary() {
        for (String path : SU_PATHS) {
            File file = new File(path);
            if (file.isFile() && file.canExecute()) return path;
        }
        return null;
    }

    private static int suHandshakeTimeoutMs(int readMs) {
        return Math.min(Math.max(readMs, 5_000), 15_000);
    }

    private static AdbClient ensureSharedSu(String su, int readMs) throws IOException {
        if (sharedSu != null && !sharedSu.isSuAlive()) {
            resetSharedSu();
        }
        if (sharedSu == null) {
            sharedSu = AdbClient.openSu(su, suHandshakeTimeoutMs(readMs));
        }
        return sharedSu;
    }

    private static void resetSharedSu() {
        if (sharedSu != null) {
            sharedSu.close();
            sharedSu = null;
        }
    }

    static <T> T session(Context context, int connectMs, int readMs, Body<T> body) throws Exception {
        String su = findSuBinary();
        if (su != null) {
            synchronized (SU_LOCK) {
                AdbClient client;
                try {
                    client = ensureSharedSu(su, readMs);
                } catch (IOException suError) {
                    resetSharedSu();
                    RsaKeyStore store = keys(context);
                    try (AdbClient adb = AdbClient.open(connectMs, readMs, store.privateKey(), store.publicKeyLine())) {
                        return body.run(adb);
                    } catch (Exception ignored) {
                        throw suError;
                    }
                }
                try {
                    return body.run(client);
                } catch (Exception bodyError) {
                    if (client.isSuBroken()) resetSharedSu();
                    throw bodyError;
                }
            }
        }
        RsaKeyStore store = keys(context);
        try (AdbClient adb = AdbClient.open(connectMs, readMs, store.privateKey(), store.publicKeyLine())) {
            return body.run(adb);
        }
    }

    static <T> T sessionIsolated(Context context, int connectMs, int readMs, Body<T> body)
            throws Exception {
        String su = findSuBinary();
        if (su != null) {
            AdbClient suClient;
            try {
                suClient = AdbClient.openSu(su, suHandshakeTimeoutMs(readMs));
            } catch (IOException suError) {
                RsaKeyStore store = keys(context);
                try (AdbClient adb = AdbClient.open(connectMs, readMs, store.privateKey(), store.publicKeyLine())) {
                    return body.run(adb);
                } catch (Exception ignored) {
                    throw suError;
                }
            }
            try (AdbClient client = suClient) {
                return body.run(client);
            }
        }
        RsaKeyStore store = keys(context);
        try (AdbClient adb = AdbClient.open(connectMs, readMs, store.privateKey(), store.publicKeyLine())) {
            return body.run(adb);
        }
    }
}
