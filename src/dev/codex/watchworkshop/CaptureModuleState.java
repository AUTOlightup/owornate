package dev.codex.watchworkshop;

/** Deployment/enabling of the OWOrnate module, distinct from a recording session. */
final class CaptureModuleState {
    final String kind, owner;

    CaptureModuleState(String kind) {
        this(kind, "");
    }

    CaptureModuleState(String kind, String owner) {
        if (!"available".equals(kind)
                && !"ready".equals(kind)
                && !"disabled".equals(kind)
                && !"installed".equals(kind)
                && !"update".equals(kind)
                && !"setup".equals(kind)
                && !"conflict".equals(kind))
            throw new IllegalArgumentException("capture module state");
        this.kind = kind;
        this.owner = owner == null ? "" : owner;
    }

    boolean installed() {
        return "ready".equals(kind) || "installed".equals(kind) || "disabled".equals(kind)
                || "update".equals(kind);
    }

    boolean enabled() {
        return "ready".equals(kind) || "installed".equals(kind);
    }

    /** update 状态只说明文件需要刷新，不能把未知的启停值当成停用。 */
    boolean enabledKnown() {
        return "ready".equals(kind) || "installed".equals(kind) || "disabled".equals(kind);
    }

    boolean live() {
        return "ready".equals(kind);
    }

    boolean removable() {
        return installed() && "own".equals(owner);
    }

    String message() {
        if ("ready".equals(kind)) return "已启用";
        if ("disabled".equals(kind)) return "已停用";
        if ("installed".equals(kind)) return "已安装 · 未就绪";
        if ("update".equals(kind)) return "可更新";
        if ("setup".equals(kind)) return "需电脑初始化";
        if ("conflict".equals(kind)) return "组件冲突";
        return "未安装";
    }
}
