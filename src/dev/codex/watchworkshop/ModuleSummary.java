package dev.codex.watchworkshop;

import android.content.Context;
import java.util.List;

/**
 * Unified read-only summary of the three native modules and deduplicated local plugins.
 */
final class ModuleSummary {
    final StatusObservation<ModuleState> monet;
    final StatusObservation<WidgetHostManager.Status> widgets;
    final StatusObservation<CaptureModuleState> capture;

    ModuleSummary(StatusObservation<ModuleState> monet,
            StatusObservation<WidgetHostManager.Status> widgets,
            StatusObservation<CaptureModuleState> capture) {
        this.monet = monet;
        this.widgets = widgets;
        this.capture = capture;
    }

    static ModuleSummary read(Context context) {
        return new ModuleSummary(
                RuntimeStateStore.monet(context),
                RuntimeStateStore.widgets(context),
                RuntimeStateStore.capture(context));
    }

    static boolean isWidgetHostInstalled(String host) {
        return "installed".equals(host)
                || "ready".equals(host)
                || "disabled".equals(host)
                || "update".equals(host);
    }

    boolean monetKnown() {
        return monet != null && monet.value != null;
    }

    boolean widgetKnown() {
        return widgets != null && widgets.value != null && !widgets.value.host.isEmpty();
    }

    boolean captureKnown() {
        return capture != null && capture.value != null;
    }

    boolean allModulesKnown() {
        return monetKnown() && widgetKnown() && captureKnown();
    }

    boolean monetInstalled() {
        return monetKnown() && monet.value.installed();
    }

    boolean widgetInstalled() {
        return widgetKnown() && isWidgetHostInstalled(widgets.value.host);
    }

    boolean captureInstalled() {
        return captureKnown() && capture.value.installed();
    }

    boolean installedFeature(String feature) {
        if ("monet".equals(feature)) return monetInstalled();
        if ("widgets".equals(feature)) return widgetInstalled();
        if ("capture".equals(feature)) return captureInstalled();
        return false;
    }

    int installedCount(List<PluginManifest> localPlugins) {
        int count = 0;
        if (monetInstalled()) count++;
        if (widgetInstalled()) count++;
        if (captureInstalled()) count++;
        if (localPlugins != null) {
            for (PluginManifest plugin : localPlugins) {
                if (plugin != null && !installedFeature(plugin.feature())) count++;
            }
        }
        return count;
    }

    boolean anyReadFailed() {
        return (monet != null && !monet.error.isEmpty())
                || (widgets != null && !widgets.error.isEmpty())
                || (capture != null && !capture.error.isEmpty());
    }

    boolean needsSetup() {
        return (monet != null && monet.value != null && "setup".equals(monet.value.kind))
                || (widgets != null && widgets.value != null && "setup".equals(widgets.value.host))
                || (capture != null && capture.value != null && "setup".equals(capture.value.kind));
    }

    boolean incompatible() {
        return (monet != null && monet.value != null && "conflict".equals(monet.value.kind))
                || (widgets != null && widgets.value != null && "conflict".equals(widgets.value.host))
                || (capture != null && capture.value != null && "conflict".equals(capture.value.kind));
    }

    boolean managerReady() {
        return monet != null && monet.confirmedAt > 0 && monet.value != null
                && widgets != null && widgets.confirmedAt > 0
                && capture != null && capture.confirmedAt > 0
                && !needsSetup() && !incompatible();
    }
}
