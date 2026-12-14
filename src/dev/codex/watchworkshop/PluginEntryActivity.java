package dev.codex.watchworkshop;

import android.app.Activity;
import android.os.Bundle;

/**
 * 控制中心/表盘快捷入口的受保护转发页（只有持 STATUS_BAR 权限的 Launcher 或本包能打开）。
 * 仅校验合法 {@code pluginId} 且已安装的 {@code app-v1} 插件后转发到 {@link PluginPageActivity}，
 * 本页不显示界面，立即结束。
 */
public final class PluginEntryActivity extends Activity {
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        String requested = getIntent().getStringExtra("pluginId");
        if (requested != null && PluginManifest.isSafeId(requested)) {
            PluginManifest manifest = ExternalPlugins.repository(this).load(requested);
            if (manifest != null && manifest.app()) {
                startActivity(CaptureEntryActivity.quickPage(this, PluginPageActivity.class)
                        .putExtra("pluginId", requested));
            }
        }
        finishAndRemoveTask();
        overridePendingTransition(0, 0);
    }
}
