package dev.codex.watchworkshop;

import android.content.Context;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * Shared download, SHA-256 verification, staging, and upgrade preflight for {@code .owo} packages.
 */
final class PluginDownloads {
    static final int MAX_PLUGIN_BYTES = 2 * 1024 * 1024;

    private PluginDownloads() {}

    static String downloadAndStage(Context context, UpdateClient client, UpdateClient.Release release)
            throws Exception {
        return downloadAndStage(context, client, release, release == null ? "" : release.id);
    }

    static String downloadAndStage(Context context, UpdateClient client, UpdateClient.Release release,
            String expectedId) throws Exception {
        if (release == null) throw new IOException("缺少插件版本信息");
        String targetId = expectedId == null || expectedId.isEmpty() ? release.id : expectedId;
        File dir = new File(context.getFilesDir(), "updates");
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("无法创建更新下载目录");
        File file = File.createTempFile("plugin-", ".owo", dir);
        PluginRepository repository = ExternalPlugins.repository(context);
        PluginRepository.Pending pending = null;
        try {
            client.download(release, file, MAX_PLUGIN_BYTES);
            try (InputStream in = new FileInputStream(file)) {
                pending = repository.stage(in);
            }
            pending.manifest.requireCompatibleDevice(CurrentDevice.detect());
            if (!targetId.equals(pending.manifest.id)
                    || !release.id.equals(pending.manifest.id)
                    || pending.manifest.versionCode != release.versionCode
                    || !release.versionName.equals(pending.manifest.versionName)) {
                throw new IOException("插件标识或版本与更新清单不一致");
            }
            if (repository.load(pending.manifest.id) != null) {
                repository.upgradeFrom(pending);
            }
            return pending.token;
        } catch (Exception problem) {
            if (pending != null) repository.cancel(pending);
            throw problem;
        } finally {
            file.delete();
        }
    }
}
