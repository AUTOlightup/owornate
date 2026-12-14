package dev.codex.watchworkshop;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 管理器界面的四条后台队列。后台任务不访问任何 View，结果经 {@link WatchActivity#inBackground} 回到主线程。
 *
 * <p>设备队列 {@link #GENERAL}、{@link #WIDGETS} 与 {@link #PLUGIN_PAGE} 各为单线程，互不排队；真正改动共享组件的操作另有各
 * Manager 的类锁串行。{@link #NETWORK} 专用于插件商店/更新网络请求，{@link #LOCAL} 专用于纯本地仓库与
 * Download 目录读写，避免慢网络或慢 ADB 互相阻塞。
 */
final class DeviceQueues {
    /** 莫奈读写、运行环境检测、本机密钥准备、截屏录屏模块管理和插件运行/导入操作。 */
    static final ExecutorService GENERAL = Executors.newSingleThreadExecutor();

    /** 插件页面状态读取、配置保存与操作调用，避免被主页莫奈/小组件队列阻塞。 */
    static final ExecutorService PLUGIN_PAGE = Executors.newSingleThreadExecutor();

    /** 负一屏小组件：接入、状态读取、后台更新修复和隐藏小布助手。 */
    static final ExecutorService WIDGETS = Executors.newSingleThreadExecutor();

    /** 插件商店目录拉取、更新检查与安装包下载。 */
    static final ExecutorService NETWORK = Executors.newFixedThreadPool(2);

    /** 纯本地插件仓库读取、Download 目录扫描与本地暂存。 */
    static final ExecutorService LOCAL = Executors.newSingleThreadExecutor();

    private DeviceQueues() {}
}
