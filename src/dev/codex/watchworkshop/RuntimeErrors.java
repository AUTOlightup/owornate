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
            return "请先在本地插件中导入所需功能包；迁移旧运行组件需备齐原已安装功能的包";
        }
        if (code.contains("PLUGIN_INVALID")) return "插件载荷不完整，请重新导入对应插件包";
        if (code.contains("DEVICE_UNSUPPORTED")) return "当前仅适配 OPPO Watch 2 46mm / A.92";
        return null;
    }

    static String moduleMessage(String code) {
        String common = commonPluginOrDevice(code);
        if (common != null) return common;
        if (code.contains("SETUP_REQUIRED") || code.contains("ROOT_REQUIRED")) {
            return "首次部署未完成，请用电脑部署管理器一次";
        }
        if (code.contains("OWN_REQUIRED")) return "共享运行组件不能单独卸载，可停用莫奈";
        if (code.contains("SHARED_RUNTIME")) return "现有共享组件不能单独安装或卸载";
        if (code.contains("UNKNOWN_FILES")) return "发现其他组件文件，安装已停止";
        if (code.contains("FOREIGN_RUNTIME")) return "表盘已有其他运行组件，无法安装第二套莫奈";
        if (code.contains("PAYLOAD_INVALID")) return "安装文件不完整，请重新安装管理器 APK";
        if (code.contains("UPDATE_REQUIRED")) return "组件需要先更新";
        if (code.contains("START_FAILED") || code.contains("NOT_READY")) {
            return "组件已安装，启动失败。请点启用重试";
        }
        return "功能操作未完成，请刷新后重试（" + truncate(code, 100) + "）";
    }

    static String widgetMessage(String result) {
        String common = commonPluginOrDevice(result);
        if (common != null) return common;
        if (result.contains("OWN_REQUIRED")) {
            return "共享运行组件不能单独卸载；小组件开关由共享组件管理";
        }
        if (result.contains("SHARED_REQUIRED")) return "需要适配的共享运行组件；当前环境暂不支持接入";
        if (result.contains("ROOT_REQUIRED")) return "本机授权未完成，请先完成管理器首次部署";
        if (result.contains("SUPERVISOR_REQUIRED")) return "原有启动服务未运行，请先恢复共享运行组件";
        if (result.contains("START_UNCONFIRMED") || result.contains("NOT_READY")) {
            return "模块文件已保存，启动未确认；请重新接入恢复";
        }
        if (result.contains("BACKUP_MISMATCH")) return "原组件备份不匹配，未替换运行文件";
        if (result.contains("KEEP_UNAVAILABLE")) return "后台保活修复未完成，请检查系统权限后重试";
        if (result.contains("CAPTURE_SETTING_FAILED")) return "截屏录屏模块开关未保存，请重试";
        if (result.contains("MODULE_DISABLED")) return "该功能已停用，请先启用";
        if (result.contains("UPDATE_REQUIRED")) return "运行组件版本需要更新";
        if (result.contains("MODULE_NOT_INSTALLED")) return "该功能尚未安装";
        return "接入未完成，请检查首次授权或重新读取状态";
    }

    static String appHookMessage(String output) {
        if (output.contains("SHARED_RUNTIME")) return "当前是共享运行环境，不能部署驻留组件";
        if (output.contains("SHARED_V13")) return "共享运行环境仍是 v13，需先升级到 v14";
        if (output.contains("SETUP_REQUIRED")) return "请先完成管理器基础部署";
        if (output.contains("START_UNCONFIRMED")) return "驻留组件启动未确认";
        if (output.contains("PLUGIN_REQUIRED") || output.contains("PLUGIN_INVALID")) return "插件组件文件缺失或无效";
        return "运行组件操作失败：" + truncate(output, 200);
    }
}
