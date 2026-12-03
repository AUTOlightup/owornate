package dev.codex.watchworkshop;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 在线插件商店与本地导入统一入口。
 */
public final class StoreActivity extends WatchActivity {
    private static final String[] CORE_ORDER = {
        "dev.owornate.widgets",
        "dev.owornate.monet",
        "dev.owornate.capture",
        "dev.owornate.hide",
        "dev.owornate.alipay-global"
    };

    private final UpdateClient client = new UpdateClient();
    private PluginRepository repository;
    private List<UpdateClient.Release> catalog = new ArrayList<>();
    private final Map<String, PluginManifest> installed = new LinkedHashMap<>();
    private UpdateClient.Release selectedRelease;
    private String sourceUrl = "";
    private String catalogError = "";
    private String detailError = "";
    private String statusText = "";
    private boolean loadingCatalog;
    private boolean downloading;
    private boolean catalogLoaded;
    private int catalogGeneration;

    static Intent intent(Context context) {
        return new Intent(context, StoreActivity.class);
    }

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        repository = ExternalPlugins.repository(this);
        sourceUrl = SettingsActivity.storeSource(this);
        render();
        loadLocalAndCatalog(true);
    }

    @Override protected void onResume() {
        super.onResume();
        String latestSource = SettingsActivity.storeSource(this);
        boolean sourceChanged = !latestSource.equals(sourceUrl);
        sourceUrl = latestSource;
        loadLocalPluginsOnly();
        if (sourceChanged) {
            catalog.clear();
            selectedRelease = null;
            catalogError = "";
            detailError = "";
            statusText = "";
            catalogLoaded = false;
            loadCatalog(true);
        } else if (!catalogLoaded && !loadingCatalog) {
            loadCatalog(false);
        }
    }

    @Override public void onBackPressed() {
        if (downloading) return;
        if (selectedRelease != null) {
            selectedRelease = null;
            detailError = "";
            statusText = "";
            render();
            return;
        }
        super.onBackPressed();
    }

    private void loadLocalAndCatalog(boolean fetchCatalog) {
        loadLocalPluginsOnly();
        if (fetchCatalog) loadCatalog();
    }

    private void loadLocalPluginsOnly() {
        inBackground(DeviceQueues.LOCAL, () -> repository.list(), (list, problem) -> {
            if (problem == null && list != null) {
                installed.clear();
                for (PluginManifest plugin : list) {
                    installed.put(plugin.id, plugin);
                }
            }
            render();
        });
    }

    private void loadCatalog() {
        loadCatalog(false);
    }

    private void loadCatalog(boolean force) {
        if (!force && loadingCatalog) return;
        final int generation = ++catalogGeneration;
        loadingCatalog = true;
        catalogError = "";
        final String targetSource = sourceUrl;
        render();
        inBackground(DeviceQueues.NETWORK, () -> client.catalog(targetSource), (result, problem) -> {
            if (generation != catalogGeneration) return;
            loadingCatalog = false;
            if (problem != null) {
                catalogError = message(problem);
            } else {
                catalogLoaded = true;
                List<UpdateClient.Release> filtered = new ArrayList<>();
                if (result != null) {
                    for (UpdateClient.Release item : result) {
                        if (!UpdateClient.MANAGER_ID.equals(item.id)) filtered.add(item);
                    }
                }
                catalog = filtered;
            }
            render();
        });
    }

    private void downloadAndStage(UpdateClient.Release release) {
        if (downloading || release == null) return;
        downloading = true;
        detailError = "";
        statusText = "正在下载并校验 SHA-256…";
        render();
        Context app = getApplicationContext();
        inBackground(DeviceQueues.NETWORK,
                () -> PluginDownloads.downloadAndStage(app, client, release),
                (token, problem) -> {
            downloading = false;
            statusText = "";
            if (problem != null) {
                detailError = message(problem);
                render();
                return;
            }
            startActivity(PluginImportActivity.pendingIntent(this, token, false));
        });
    }

    private List<UpdateClient.Release> sortedCatalog() {
        List<UpdateClient.Release> sorted = new ArrayList<>(catalog);
        Collections.sort(sorted, (a, b) -> {
            int rankA = statusRank(a);
            int rankB = statusRank(b);
            if (rankA != rankB) return Integer.compare(rankA, rankB);
            int coreA = coreIndex(a.id);
            int coreB = coreIndex(b.id);
            if (coreA != coreB) return Integer.compare(coreA, coreB);
            return a.displayName().compareToIgnoreCase(b.displayName());
        });
        return sorted;
    }

    private int statusRank(UpdateClient.Release release) {
        PluginManifest local = installed.get(release.id);
        if (local == null) return 0;
        return release.versionCode > local.versionCode ? 1 : 2;
    }

    private static int coreIndex(String id) {
        for (int i = 0; i < CORE_ORDER.length; i++) {
            if (CORE_ORDER[i].equals(id)) return i;
        }
        return CORE_ORDER.length;
    }

    private String rowSubtitle(UpdateClient.Release release) {
        PluginManifest local = installed.get(release.id);
        if (local == null) return "v" + release.versionName;
        if (release.versionCode > local.versionCode) {
            return "可更新 · v" + local.versionName + " → v" + release.versionName;
        }
        return "已安装 · v" + local.versionName;
    }

    private static String hostOf(String url) {
        try {
            String host = URI.create(url).getHost();
            return host == null || host.isEmpty() ? url : host;
        } catch (Exception e) {
            return url;
        }
    }

    private void render() {
        String page = selectedRelease != null ? "store-detail:" + selectedRelease.id : "store-list";
        rebuild(page, () -> {
            if (selectedRelease != null) {
                renderDetail(selectedRelease);
                return;
            }
            renderList();
        });
    }

    private void renderList() {
        ui.header("插件商店", false, this::onBackPressed, null);
        ui.highlightedRow("从本地导入插件", "Download 目录或文件选择器", "layers",
                () -> startActivity(PluginImportActivity.intent(this)));

        ui.title("在线插件 · " + SettingsActivity.storeSourceLabel(sourceUrl));
        if (loadingCatalog) {
            ui.note("正在拉取插件目录…");
        } else if (!catalogError.isEmpty()) {
            ui.note("目录加载失败：" + catalogError, "warning");
            ui.button("重试", true, true, this::loadCatalog);
            ui.button("配置插件源", false, true,
                    () -> startActivity(SettingsActivity.intent(this, SettingsActivity.SECTION_STORE_SOURCE)));
        } else {
            List<UpdateClient.Release> items = sortedCatalog();
            if (items.isEmpty()) {
                ui.note("当前插件源没有可用的在线插件。");
            } else {
                for (UpdateClient.Release item : items) {
                    ui.row(item.displayName(), rowSubtitle(item), "compass", () -> {
                        selectedRelease = item;
                        detailError = "";
                        statusText = "";
                        render();
                    });
                }
            }
            ui.button("刷新目录", false, true, this::loadCatalog);
            ui.button("配置插件源", false, true,
                    () -> startActivity(SettingsActivity.intent(this, SettingsActivity.SECTION_STORE_SOURCE)));
        }
    }

    private void renderDetail(UpdateClient.Release release) {
        ui.header(release.displayName(), false, this::onBackPressed, null);
        PluginManifest local = installed.get(release.id);
        boolean isUpdate = local != null && release.versionCode > local.versionCode;
        boolean isLatest = local != null && release.versionCode <= local.versionCode;

        if (local == null) {
            ui.value("版本", release.versionName + " (" + release.versionCode + ")");
        } else {
            ui.value("当前版本", local.versionName + " (" + local.versionCode + ")");
            ui.value("商店版本", release.versionName + " (" + release.versionCode + ")");
        }
        if (!release.notes.isEmpty()) ui.note(release.notes);
        ui.value("插件标识", release.id);
        ui.value("下载源", hostOf(release.url));
        ui.note("下载后将校验 SHA-256，并在下一步要求手动确认信任，不会静默安装。");

        if (!statusText.isEmpty()) ui.note(statusText);
        if (!detailError.isEmpty()) ui.note(detailError, "warning");

        if (isLatest) {
            ui.note("已是最新版本", "success");
            ui.button("打开插件", true, !downloading,
                    () -> startActivity(PluginActivity.settingsIntent(this, local)));
        } else {
            ui.button(isUpdate ? "下载更新" : "下载并导入", true, !downloading,
                    () -> downloadAndStage(release));
        }
    }
}
