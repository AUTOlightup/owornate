package dev.codex.watchworkshop;

/** Shared shell script paths, string helpers, and error-code translations. */
final class RuntimeErrors {
    static final String FILES_DIR = "/data/user/0/dev.codex.watchworkshop/files/";
    static final String RUNTIME_CONTROL = FILES_DIR + "monet/runtime-manage.sh";
    static final String WIDGET_CONTROL = FILES_DIR + "widget-host/widget-manage.sh";

    private RuntimeErrors() {}

    static boolean oneOf(String value, String... allowed) {
        if (value == null) return false;
        for (String item : allowed) {
            if (item.equals(value)) return true;
        }
        return false;
    }

    static String firstLine(String value) {
        if (value == null) return "";
        int end = value.indexOf('\n');
        return (end < 0 ? value : value.substring(0, end)).trim();
    }

    static String lastLine(String value) {
        if (value == null) return "";
        int end = value.lastIndexOf('\n');
        return (end < 0 ? value : value.substring(end + 1)).trim();
    }

    static String truncate(String value, int maxLen) {
        if (value == null) return "";
        String flat = value.replace('\n', ' ');
        return flat.substring(0, Math.min(flat.length(), maxLen));
    }

    private static String commonPluginOrDevice(String code) {
        if (code.contains("PLUGIN_REQUIRED")) {
            return "缺少插件包，请先下载或导入";
        }
        if (code.contains("PLUGIN_INVALID")) return "插件包损坏，请重导";
        if (code.contains("DEVICE_UNSUPPORTED")) return "仅支持 OW20W1 / A.92 或 OWW211 / A.142";
        return null;
    }

    static String moduleMessage(String code) {
        String common = commonPluginOrDevice(code);
        if (common != null) return common;
        if (code.contains("SETUP_REQUIRED") || code.contains("ROOT_REQUIRED")) {
            return "需先电脑初始化";
        }
        if (code.contains("OWN_REQUIRED")) return "共享环境不可单独卸载";
        if (code.contains("SHARED_RUNTIME")) return "共享环境不支持";
        if (code.contains("UNKNOWN_FILES")) return "发现冲突组件，已停止";
        if (code.contains("FOREIGN_RUNTIME")) return "组件冲突，请用电脑排查";
        if (code.contains("PAYLOAD_INVALID")) return "安装文件损坏，请重装管理器";
        if (code.contains("UPDATE_REQUIRED")) return "组件需先更新";
        if (code.contains("START_FAILED") || code.contains("NOT_READY")) {
            return "启动失败，请重试";
        }
        return "操作失败，请重试（" + truncate(code, 100) + "）";
    }

    static String widgetMessage(String result) {
        String common = commonPluginOrDevice(result);
        if (common != null) return common;
        if (result.contains("OWN_REQUIRED")) {
            return "共享环境不可单独卸载";
        }
        if (result.contains("SHARED_REQUIRED")) return "共享环境不支持";
        if (result.contains("ROOT_REQUIRED")) return "需先电脑初始化";
        if (result.contains("SUPERVISOR_REQUIRED")) return "服务未启动，请修复共享组件";
        if (result.contains("START_UNCONFIRMED") || result.contains("NOT_READY")) {
            return "启动失败，请重试";
        }
        if (result.contains("BACKUP_MISMATCH")) return "原组件备份不匹配";
        if (result.contains("KEEP_UNAVAILABLE")) return "后台白名单写入失败";
        if (result.contains("CAPTURE_SETTING_FAILED")) return "截屏录屏开关保存失败";
        if (result.contains("MODULE_DISABLED")) return "请先启用该功能";
        if (result.contains("UPDATE_REQUIRED")) return "组件需先更新";
        if (result.contains("MODULE_NOT_INSTALLED")) return "功能尚未安装";
        return "操作失败，请重试";
    }

    static String appHookMessage(String output) {
        if (output.contains("SHARED_RUNTIME")) return "共享环境不支持";
        if (output.contains("SHARED_V13")) return "共享环境需升至 v14";
        if (output.contains("SETUP_REQUIRED")) return "需先电脑初始化";
        if (output.contains("START_UNCONFIRMED")) return "组件启动未就绪";
        if (output.contains("PLUGIN_REQUIRED") || output.contains("PLUGIN_INVALID")) return "缺少插件包或已损坏";
        return "组件操作失败：" + truncate(output, 200);
    }
}
