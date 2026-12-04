package dev.codex.watchworkshop;

/** Confirmed observation, never the theme editor's draft. No Android dependencies. */
final class OWOrnateWidgetSnapshot {
    final String kind;
    final boolean activeKnown, active;
    final ThemeConfig theme;
    final long confirmedAt;
    final String error;

    OWOrnateWidgetSnapshot(String kind, boolean known, boolean active, ThemeConfig theme, long at) {
        this(kind, known, active, theme, at, "");
    }

    OWOrnateWidgetSnapshot(
            String kind, boolean known, boolean active, ThemeConfig theme, long at, String error) {
        this.kind = kind == null ? "unknown" : kind;
        this.activeKnown = known;
        this.active = known && active;
        this.theme = known && active && installed() ? theme : null;
        this.confirmedAt = known ? Math.max(0, at) : 0;
        this.error = error == null ? "" : error;
    }

    boolean installed() {
        return "installed".equals(kind) || "shared".equals(kind) || "disabled".equals(kind)
                || "update".equals(kind);
    }

    String statusText() {
        if (!error.isEmpty()) return "莫奈 · 读取失败";
        if ("update".equals(kind)) return "莫奈 · 可更新";
        if (!activeKnown) return "莫奈 · 未同步";
        if (installed()) return active ? "莫奈 · 已启用" : "莫奈 · 已停用";
        if ("available".equals(kind)) return "莫奈 · 未安装";
        if ("setup".equals(kind)) return "莫奈 · 未初始化";
        return "莫奈 · 环境异常";
    }

    String themeText() {
        if (!activeKnown) return "点击刷新";
        if (!installed() || !active) return "点击管理";
        return theme == null
                ? "配色未同步"
                : (error.isEmpty() ? "" : "缓存 · ")
                        + theme.modeLabel()
                        + " · "
                        + (theme.corners ? "连续圆角" : "原生圆角");
    }
}
