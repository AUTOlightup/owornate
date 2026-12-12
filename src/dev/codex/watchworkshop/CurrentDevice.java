package dev.codex.watchworkshop;

import android.os.Build;

/** 读取当前手表设备四元组，供插件导入、下载、安装与执行门禁使用。 */
final class CurrentDevice {
    private static volatile PluginManifest.DeviceTarget testOverride;

    private CurrentDevice() {}

    static void setForTest(PluginManifest.DeviceTarget device) {
        testOverride = device;
    }

    static PluginManifest.DeviceTarget detect() {
        PluginManifest.DeviceTarget override = testOverride;
        if (override != null) return override;
        String model = Build.MODEL;
        String firmware = Build.DISPLAY;
        int sdk = Build.VERSION.SDK_INT;
        String abi = primaryAbi();
        if (model == null || model.isEmpty() || firmware == null || firmware.isEmpty()
                || sdk <= 0 || abi == null || abi.isEmpty()) {
            return null;
        }
        return new PluginManifest.DeviceTarget(model, firmware, sdk, abi);
    }

    @SuppressWarnings("deprecation")
    private static String primaryAbi() {
        String[] abis = Build.SUPPORTED_ABIS;
        if (abis != null) {
            for (String candidate : abis) {
                if (candidate != null && !candidate.isEmpty()) return candidate;
            }
        }
        return Build.CPU_ABI;
    }
}
