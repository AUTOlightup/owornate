package dev.codex.watchworkshop;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Pure-Java import preview, load snapshot, and failure reconciliation for {@link PluginActivity}. */
final class PluginImportState {
    static final class Preview {
        final PluginManifest previous;
        final String upgradeProblem;

        Preview(PluginManifest previous, String upgradeProblem) {
            this.previous = previous;
            this.upgradeProblem = upgradeProblem == null ? "" : upgradeProblem;
        }
    }

    static final class LoadResult {
        final List<PluginManifest> plugins;
        final PluginRepository.Pending pending;
        final Preview preview;
        final PluginManifest manifest;
        final Map<String, String> config;
        final String pendingError;
        final String importError;

        LoadResult(List<PluginManifest> plugins, PluginRepository.Pending pending, Preview preview,
                PluginManifest manifest, Map<String, String> config,
                String pendingError, String importError) {
            this.plugins = plugins;
            this.pending = pending;
            this.preview = preview;
            this.manifest = manifest;
            this.config = config;
            this.pendingError = pendingError == null ? "" : pendingError;
            this.importError = importError == null ? "" : importError;
        }
    }

    static final class FailureResult {
        final PluginRepository.Pending remaining;
        final Preview preview;
        final String pendingToken;
        final String importError;
        final String notice;

        FailureResult(PluginRepository.Pending remaining, Preview preview, String pendingToken,
                String importError, String notice) {
            this.remaining = remaining;
            this.preview = preview;
            this.pendingToken = pendingToken == null ? "" : pendingToken;
            this.importError = importError == null ? "" : importError;
            this.notice = notice == null ? "" : notice;
        }
    }

    private PluginImportState() {}

    static String bootIncompatibleReason(PluginManifest manifest,
            PluginManifest.DeviceTarget currentDevice) {
        return manifest == null ? null : manifest.incompatibilityReason(currentDevice);
    }

    static Preview inspectPending(PluginRepository repository, PluginRepository.Pending pending) {
        return inspectPending(repository, pending, null);
    }

    static Preview inspectPending(PluginRepository repository, PluginRepository.Pending pending,
            PluginManifest.DeviceTarget currentDevice) {
        if (pending == null) return new Preview(null, "");
        PluginManifest previous = null;
        String upgradeProblem = "";
        try {
            previous = repository.load(pending.manifest.id);
            pending.manifest.requireCompatibleDevice(currentDevice);
            if (previous != null) repository.upgradeFrom(pending);
        } catch (Exception problem) {
            upgradeProblem = message(problem);
        }
        return new Preview(previous, upgradeProblem);
    }

    static LoadResult load(PluginRepository repository, String selected, String pendingToken,
            String importError) throws IOException {
        return load(repository, selected, pendingToken, importError, null);
    }

    static LoadResult load(PluginRepository repository, String selected, String pendingToken,
            String importError, PluginManifest.DeviceTarget currentDevice) throws IOException {
        List<PluginManifest> plugins = repository.list();
        PluginRepository.Pending pending = null;
        String pendingError = "";
        if (pendingToken != null && !pendingToken.isEmpty()) {
            try {
                pending = repository.pending(pendingToken);
            } catch (RuntimeException missing) {
                pendingError = message(missing);
            }
        }
        Preview preview = inspectPending(repository, pending, currentDevice);
        PluginManifest manifest = null;
        Map<String, String> config = null;
        if (selected != null && !selected.isEmpty()) {
            manifest = repository.load(selected);
            if (manifest == null) throw new IOException("插件已移除，请返回列表");
            config = manifest.runtime.equals(PluginManifest.LAUNCHER_RUNTIME)
                    ? new LinkedHashMap<>()
                    : repository.config(selected);
        }
        return new LoadResult(plugins, pending, preview, manifest, config, pendingError, importError);
    }

    static FailureResult reconcileFailure(PluginRepository repository,
            PluginRepository.Pending accepted, Exception failure) {
        return reconcileFailure(repository, accepted, failure, null);
    }

    static FailureResult reconcileFailure(PluginRepository repository,
            PluginRepository.Pending accepted, Exception failure,
            PluginManifest.DeviceTarget currentDevice) {
        PluginRepository.Pending remaining = null;
        Exception readProblem = null;
        try {
            remaining = repository.pending(accepted.token);
        } catch (Exception problem) {
            readProblem = problem;
        }
        Preview preview = inspectPending(repository, remaining, currentDevice);
        String importError = message(failure);
        if (readProblem != null) importError += "\n" + message(readProblem);
        String notice = remaining == null ? "请重新选择插件包后重试。" : "";
        return new FailureResult(remaining, preview, remaining == null ? "" : remaining.token,
                importError, notice);
    }

    static boolean shouldRedirect(boolean packageOnly, boolean managementOnly,
            PluginRepository.Pending pending, String importError) {
        return packageOnly && !managementOnly && pending == null
                && (importError == null || importError.isEmpty());
    }

    static String message(Throwable error) {
        if (error == null) return "";
        String text = error.getMessage();
        return text != null && !text.trim().isEmpty() ? text.trim() : error.getClass().getSimpleName();
    }
}
