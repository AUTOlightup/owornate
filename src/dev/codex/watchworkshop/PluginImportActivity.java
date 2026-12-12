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
            return PluginImportState.load(repository, "", pendingToken, storedImportError, CurrentDevice.detect());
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
                error = "无存储权限，请用文件选择";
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
            notice = "无系统文件选择器";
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
            return new Staged(staged, PluginImportState.inspectPending(repository, staged, CurrentDevice.detect()));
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
                    ? "已导入，组件按需更新"
                    : "已导入";
            Toast.makeText(this, okNotice, Toast.LENGTH_LONG).show();
            if (!returnToCaller) {
                startActivity(PluginActivity.settingsIntent(this, installed));
            }
            finish();
        });
    }

    private void failedImport(PluginRepository.Pending accepted, Exception failure) {
        inBackground(DeviceQueues.LOCAL,
                () -> PluginImportState.reconcileFailure(repository, accepted, failure, CurrentDevice.detect()),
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
            ui.header((pending != null || startedWithPending) ? "确认导入" : "本地导入", false, this::onBackPressed, null);
            if (!error.isEmpty()) ui.note(error, "warning");
            if (!importError.isEmpty()) ui.note("插件导入失败：" + importError, "warning");
            if (!notice.isEmpty()) ui.note(notice);
            if (busy) ui.note("处理中…");

            if (pending != null) {
                ui.value("名称", pending.manifest.name);
                ui.value("版本", pending.manifest.versionName);
                ui.value("ID", pending.manifest.id);
                ui.value("适配", pending.manifest.supportedDevicesLabel());
                if (pendingPrevious != null) {
                    ui.value("当前", pendingPrevious.versionName);
                    ui.note(pending.manifest.runtime.equals("launcher-v1")
                            ? "仅更新包，组件按需更新"
                            : pending.manifest.app()
                            ? "热升级，失败自动回滚"
                            : "需先停用再升级");
                }
                if (!pendingUpgradeProblem.isEmpty()) ui.note(pendingUpgradeProblem, "warning");
                ui.note(pending.manifest.description);
                if (!pending.manifest.updateUrl.isEmpty()) ui.value("更新源", pending.manifest.updateUrl);
                ui.note(pending.manifest.runtime.equals("launcher-v1")
                        ? "含 Root 与表盘注入，仅装可信包"
                        : pending.manifest.app()
                        ? (pending.manifest.targets.isEmpty()
                                ? "含 Root 脚本，仅装可信包"
                                : "含 Root 脚本及系统注入，仅装可信包")
                        : "含 Root 脚本，仅装可信包", "warning");
                ui.button(pendingPrevious == null ? "导入" : "升级", true,
                        !busy && pendingUpgradeProblem.isEmpty(), this::acceptImport);
                ui.button("取消", false, !busy, this::cancelImport);
                return;
            }

            if (startedWithPending) {
                ui.button("返回", true, !busy, this::finish);
                return;
            }

            if (!hasStoragePermission()) {
                ui.note("需存储权限以扫描 Download");
                ui.button("授权扫描", true, !busy, this::scanDownloads);
            } else {
                for (File file : downloads) {
                    ui.row(file.getName(), "", "layers", () -> stage(() -> new FileInputStream(file)));
                }
                if (downloadsLoaded && downloads.isEmpty()) {
                    ui.note("Download 下无 .owo 包");
                }
                ui.button("刷新", false, !busy, this::scanDownloads);
            }
            ui.button("选择文件", false, !busy, this::pick);
        });
    }
}
