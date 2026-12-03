package dev.codex.watchworkshop;

import android.Manifest;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.widget.Toast;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * 统一的 .owo 插件导入与信任审核页。
 *
 * <p>入口 A（无 pendingUpdate）：扫描 /sdcard/Download/*.owo，底部提供系统文件选择器与刷新目录。
 * 入口 B（携带 pendingUpdate token）：直接展示待确认的导入/升级预览。
 */
public final class PluginImportActivity extends WatchActivity {
    private static final int PICK = 81;
    private static final int STORAGE = 82;

    private PluginRepository repository;
    private List<File> downloads = new ArrayList<>();
    private PluginRepository.Pending pending;
    private PluginManifest pendingPrevious;
    private String pendingUpgradeProblem = "";
    private String pendingToken = "";
    private String error = "";
    private String importError = "";
    private String notice = "";
    private boolean busy;
    private boolean downloadsLoaded;
    private boolean returnToCaller;
    private boolean startedWithPending;

    static Intent intent(Context context) {
        return new Intent(context, PluginImportActivity.class);
    }

    static Intent pendingIntent(Context context, String token, boolean returnToCaller) {
        return new Intent(context, PluginImportActivity.class)
                .putExtra("pendingUpdate", token)
                .putExtra("returnToCaller", returnToCaller);
    }

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        repository = ExternalPlugins.repository(this);
        if (saved != null) {
            pendingToken = saved.getString("pending", "");
            returnToCaller = saved.getBoolean("returnToCaller");
            startedWithPending = saved.getBoolean("startedWithPending");
        } else {
            String incoming = getIntent().getStringExtra("pendingUpdate");
            if (incoming != null) pendingToken = incoming;
            returnToCaller = getIntent().getBooleanExtra("returnToCaller", false);
            startedWithPending = !pendingToken.isEmpty();
        }
        render();
        if (!pendingToken.isEmpty()) {
            loadPending();
        } else if (hasStoragePermission()) {
            scanDownloads();
        }
    }

    @Override protected void onSaveInstanceState(Bundle saved) {
        super.onSaveInstanceState(saved);
        saved.putString("pending", pendingToken);
        saved.putBoolean("returnToCaller", returnToCaller);
        saved.putBoolean("startedWithPending", startedWithPending);
    }

    @Override public void onBackPressed() {
        if (busy) return;
        if (pending != null) {
            cancelImport();
            return;
        }
        super.onBackPressed();
    }

    private boolean hasStoragePermission() {
        return checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    private void loadPending() {
        if (busy) return;
        busy = true;
        render();
        Context app = getApplicationContext();
        inBackground(DeviceQueues.LOCAL, () -> {
            String storedImportError = ExternalPlugins.importFailure(app, "", pendingToken);
            return PluginImportState.load(repository, "", pendingToken, storedImportError);
        }, (result, problem) -> {
            busy = false;
            if (problem != null) {
                error = message(problem);
                render();
                return;
            }
            pending = result.pending;
            applyPreview(result.preview);
            if (pending == null) pendingToken = "";
            importError = result.importError;
            error = result.pendingError;
            render();
        });
    }

    private void scanDownloads() {
        if (busy) return;
        if (!hasStoragePermission()) {
            requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE}, STORAGE);
            return;
        }
        busy = true;
        error = "";
        render();
        inBackground(DeviceQueues.LOCAL, () -> {
            File directory = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
            File[] files = directory.listFiles();
            if (files == null) throw new java.io.IOException("无法读取下载目录");
            List<File> result = new ArrayList<>();
            for (File file : files) {
                if (file.isFile() && file.getName().toLowerCase(Locale.ROOT).endsWith(".owo")) {
                    result.add(file);
                }
            }
            Collections.sort(result, (a, b) -> a.getName().compareTo(b.getName()));
            return result;
        }, (result, problem) -> {
            busy = false;
            if (problem != null) {
                error = message(problem);
            } else {
                downloads = result;
                downloadsLoaded = true;
                error = "";
            }
            render();
        });
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request == STORAGE) {
            if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
                scanDownloads();
            } else {
                error = "未授予下载目录读取权限，可使用系统文件选择器。";
                render();
            }
        }
    }

    private void pick() {
        if (busy) return;
        try {
            startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), PICK);
        } catch (ActivityNotFoundException missing) {
            notice = "没有系统文件选择器，可从下载目录导入。";
            scanDownloads();
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == PICK && result == RESULT_OK && data != null && data.getData() != null) {
            Uri uri = data.getData();
            stage(() -> getContentResolver().openInputStream(uri));
        }
    }

    private interface Source { InputStream open() throws Exception; }

    private static final class Staged {
        final PluginRepository.Pending pending;
        final PluginImportState.Preview preview;

        Staged(PluginRepository.Pending pending, PluginImportState.Preview preview) {
            this.pending = pending;
            this.preview = preview;
        }
    }

    private void applyPreview(PluginImportState.Preview preview) {
        pendingPrevious = preview == null ? null : preview.previous;
        pendingUpgradeProblem = preview == null ? "" : preview.upgradeProblem;
    }

    private void stage(Source source) {
        if (busy) return;
        busy = true;
        error = "";
        importError = "";
        notice = "";
        render();
        inBackground(DeviceQueues.LOCAL, () -> {
            if (pending != null) repository.cancel(pending);
            PluginRepository.Pending staged = repository.stage(source.open());
            return new Staged(staged, PluginImportState.inspectPending(repository, staged));
        }, (result, problem) -> {
            busy = false;
            pending = result == null ? null : result.pending;
            applyPreview(result == null ? null : result.preview);
            pendingToken = pending == null ? "" : pending.token;
            if (problem != null) error = message(problem);
            render();
        });
    }

    private void acceptImport() {
        if (busy || pending == null) return;
        PluginRepository.Pending accepted = pending;
        busy = true;
        error = "";
        importError = "";
        render();
        Context app = getApplicationContext();
        inBackground(DeviceQueues.GENERAL, () -> ExternalPlugins.importPackage(app, accepted), (installed, problem) -> {
            if (problem != null) {
                failedImport(accepted, problem);
                return;
            }
            busy = false;
            pending = null;
            applyPreview(null);
            pendingToken = "";
            String okNotice = PluginManifest.LAUNCHER_RUNTIME.equals(installed.runtime)
                    ? "导入包已保存；已部署组件保持原状，可按需更新组件。"
                    : "插件包已保存，配置与数据保留。启用前请检查设置。";
            Toast.makeText(this, okNotice, Toast.LENGTH_LONG).show();
            if (!returnToCaller) {
                startActivity(PluginActivity.settingsIntent(this, installed));
            }
            finish();
        });
    }

    private void failedImport(PluginRepository.Pending accepted, Exception failure) {
        inBackground(DeviceQueues.LOCAL,
                () -> PluginImportState.reconcileFailure(repository, accepted, failure),
                (outcome, problem) -> {
            busy = false;
            if (problem != null) {
                pending = null;
                applyPreview(null);
                pendingToken = "";
                error = "";
                importError = message(failure) + "\n" + message(problem);
                notice = "请重新选择插件包后重试。";
            } else {
                pending = outcome.remaining;
                applyPreview(outcome.preview);
                pendingToken = outcome.pendingToken;
                error = "";
                importError = outcome.importError;
                notice = outcome.notice;
            }
            render();
        });
    }

    private void cancelImport() {
        if (busy || pending == null) return;
        PluginRepository.Pending cancelled = pending;
        busy = true;
        render();
        inBackground(DeviceQueues.LOCAL, () -> {
            repository.cancel(cancelled);
            return true;
        }, (ok, problem) -> {
            busy = false;
            if (problem != null) {
                error = message(problem);
                render();
                return;
            }
            pending = null;
            applyPreview(null);
            pendingToken = "";
            error = "";
            if (returnToCaller || startedWithPending) {
                finish();
                return;
            }
            render();
            if (hasStoragePermission() && !downloadsLoaded) scanDownloads();
        });
    }

    private void render() {
        String page = (pending != null || startedWithPending) ? "import-preview" : "import-downloads";
        rebuild(page, () -> {
            ui.header((pending != null || startedWithPending) ? "确认导入" : "导入插件", false, this::onBackPressed, null);
            if (!error.isEmpty()) ui.note(error, "warning");
            if (!importError.isEmpty()) ui.note("插件导入失败：" + importError, "warning");
            if (!notice.isEmpty()) ui.note(notice);
            if (busy) ui.note("正在处理，请稍候…");

            if (pending != null) {
                ui.value("插件", pending.manifest.name);
                ui.value("版本", pending.manifest.versionName);
                ui.value("标识", pending.manifest.id);
                if (pendingPrevious != null) {
                    ui.value("当前版本", pendingPrevious.versionName);
                    ui.note(pending.manifest.runtime.equals("launcher-v1")
                            ? "升级导入包，保留配置和已部署组件；安装后可另行更新组件。"
                            : pending.manifest.app()
                            ? "可在启用状态下升级。保留配置、数据和启停状态；新版读到的状态与升级前不一致时恢复原包。"
                            : "先停用此插件再升级。保留配置和数据；包校验或新版状态检查失败时恢复原包。");
                }
                if (!pendingUpgradeProblem.isEmpty()) ui.note(pendingUpgradeProblem, "warning");
                ui.note(pending.manifest.description);
                if (!pending.manifest.updateUrl.isEmpty()) ui.value("更新源", pending.manifest.updateUrl);
                ui.note(pending.manifest.runtime.equals("launcher-v1")
                        ? "此插件会在 Launcher 中运行代码，并可使用 root 部署。只导入你信任的代码；导入后仍需安装到自有运行环境，不能直接替换共享组件。"
                        : pending.manifest.app()
                        ? "本地插件未经官方审核。导入后，它的脚本可使用 root，能够修改系统及应用数据；网页设置页只能调用它声明的操作。"
                                + (pending.manifest.targets.isEmpty() ? "" : "它还包含会在系统界面进程中运行的组件。")
                                + "仅导入你信任的作者或自己编写的插件。"
                        : "本地插件未经官方审核。导入后，它的状态读取和管理脚本均可使用 root，能够修改系统及应用数据。仅导入你信任的作者或自己编写的插件。", "warning");
                ui.button(pendingPrevious == null ? "信任并导入" : "信任并升级", true,
                        !busy && pendingUpgradeProblem.isEmpty(), this::acceptImport);
                ui.button("取消", false, !busy, this::cancelImport);
                return;
            }

            if (startedWithPending) {
                ui.button("返回", true, !busy, this::finish);
                return;
            }

            if (!hasStoragePermission()) {
                ui.note("授予存储读取权限后，可直接扫描 Download 目录中的 .owo 插件包。");
                ui.button("授权并扫描下载目录", true, !busy, this::scanDownloads);
            } else {
                ui.note("将 .owo 插件包放入 Download 目录后在此选择。");
                for (File file : downloads) {
                    ui.row(file.getName(), "", "layers", () -> stage(() -> new FileInputStream(file)));
                }
                if (downloadsLoaded && downloads.isEmpty()) {
                    ui.note("下载目录中没有 .owo 插件包。");
                }
                ui.button("刷新目录", false, !busy, this::scanDownloads);
            }
            ui.button("使用系统文件选择器", false, !busy, this::pick);
        });
    }
}
