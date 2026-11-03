# 包内自定义页面：app-v1 协议

状态：app-v1 已实现，并在 A.92 / WebView 83 上完成页面、隐藏插件及独立运行环境的多轮验收，旧版页面验收基线为rc34/code43（2026-10-31），当前整合候选为rc35/code44。页面资源缺失、脚本语法错误和未处理 Promise 异常的错误展示、修复后重新加载及原生导航已在原表补验；测试后恢复原生产管理器及数据。本页定义当前实现的字段名、协议编号与目录结构。它是新增的可选表现层：`shell-v1`（[脚本插件](PLUGIN-DEVELOPMENT.md)）和 `launcher-v1`（[Launcher 插件](LAUNCHER-PLUGINS.md)）的包格式、通用设置页和运行行为都不变。

已验证与未验证的范围见文末第 11 节。

2026-11-01 源码扩展：新增 `statePublisher: "hide-v1"` 与 `systemui` 目标，用于公开隐藏状态和可选通知清理。一键隐藏候选升级为 1.1.0/code11，详见 [HIDE-STATE.md](HIDE-STATE.md)。rc35/code44整合了这些新增行为，具体本轮实测以公开验证记录为准；旧code43 APK不含新增代码。

## 1. 为什么是新的 runtime

需要自定义页面的插件，通常还需要页面能调用的后端动作、比 `choice` 更复杂的配置，有时还要驻留在系统进程里的 Hook。现有两种 runtime 各覆盖一部分，因此新增 **`app-v1`**：

| 能力 | shell-v1 | launcher-v1 | app-v1 |
| --- | --- | --- | --- |
| 管理器调用的 root 脚本 | `plugin.sh` | — | `control.sh` |
| 设置界面 | 声明式 `choice` | 无 | 包内离线网页 |
| 配置 | 字符串 `choice` | 无 | 插件自有 JSON 对象 |
| 页面可调用的动作 | — | — | 清单 `operations` 声明的名字 |
| 驻留 Hook | — | Launcher | 可选 `targets`：Launcher、设置、SystemUI |

旧管理器不认识 `app-v1`，导入时报“runtime 不支持”并拒绝，不会静默忽略页面或操作声明。

## 2. 包结构

`.owo` 仍是 ZIP，所有条目都是普通文件，不写目录项：

~~~text
plugin.json            清单
control.sh             管理器调用的 root 脚本
page/index.html        页面入口（清单 page.entry 指定）
page/...               其余页面资源
hooks/launcher.js      可选：targets 含 launcher 时必须有
hooks/settings.js      可选：targets 含 settings 时必须有
hooks/systemui.js      可选：targets 含 systemui 时必须有
~~~

除此之外不接受任何文件。约束：

- `page/` 下最多 64 个文件，目录层级最多 4 层；单个文件不超过 1MiB。
- 路径段使用 `A-Z a-z 0-9 . _ -`，不能以 `.` 开头，单段最多 64 字符，`page/` 之后的完整路径最多 160 字符。忽略大小写后重名的两个文件被拒绝。首段不能是 `__owo`（管理器保留路径）。
- 扩展名只允许 `.html .htm .css .js .mjs .json .svg .png .jpg .jpeg .gif .webp .woff .woff2 .ttf`。文本类（html/htm/css/js/mjs/json/svg）必须是合法 UTF-8 且不含 NUL；可带 BOM 和 CRLF。
- `control.sh` 与 `hooks/*.js`：非空 UTF-8、无 BOM、LF 换行、无 NUL，规则同 `plugin.sh` / `hook.js`。
- 压缩包不超过 2MiB，解压总量不超过 2MiB，清单不超过 32KiB。

页面代码随包离线携带，基本设置不依赖 CDN 或在线下载。

## 3. 清单

公共字段与 shell-v1 相同：`schemaVersion`=1、`runtime`=`"app-v1"`、`permissions`=`["root"]`、`device`、`id`、`name`、`description`、`versionName`、`versionCode`、可选 `updateUrl`、可选 `restoreOnBoot`。`id` 用 shell-v1 的 safeID 规则，不能占用内置 ID。

| 字段 | 要求 |
| --- | --- |
| `settings` | 必须是空数组；app-v1 的配置由页面读写 |
| `nativeSettings` | 不允许 |
| `page` | 必填，`{"entry": "<page/ 下的 .html 或 .htm 相对路径>"}`，入口文件必须在包内 |
| `operations` | 必填数组，0–16 个唯一名字，匹配 `[a-z][a-z0-9_]{0,31}`；不能使用 `status enable disable configure uninstall restore` |
| `targets` | 可选数组，元素只能是 `launcher`、`settings`、`systemui`，不重复；省略等于空数组 |
| `statePublisher` | 可选字符串，目前仅支持 `hide-v1`，见 [公开隐藏状态](HIDE-STATE.md) |

shell-v1 与 launcher-v1 清单出现 `page`、`operations`、`targets`、`statePublisher` 时直接拒绝。旧管理器会拒绝不认识的新字段或 target，须升级管理器后导入新包。

~~~json
{
  "schemaVersion": 1,
  "runtime": "app-v1",
  "permissions": ["root"],
  "device": {"model": "OW20W1", "firmware": "OW20W1_11_A.92", "sdk": 27, "abi": "armeabi-v7a"},
  "id": "dev.example.page-demo",
  "name": "页面示例",
  "description": "演示包内页面、配置与声明式操作。",
  "versionName": "1.0.0",
  "versionCode": 1,
  "settings": [],
  "page": {"entry": "index.html"},
  "operations": ["ping"]
}
~~~

## 4. control.sh

管理器以 `sh control.sh ACTION` 调用，复用 shell-v1 的 root/设备检查、操作锁和 20 秒单命令上限。环境变量：

| 变量 | 含义 |
| --- | --- |
| `OW_PLUGIN_DATA` | 本插件数据目录；管理器保留 `config.json`、`.config-*`、`.operation-lock`、`.restore-enabled.json` |
| `OW_PLUGIN_CONFIG` | 本次应读取的配置文件；`configure` 时指向候选配置，其余动作指向已保存的 `config.json`（可能尚不存在，此时脚本按默认值处理） |
| `OW_PLUGIN_PACKAGE` | 只读的已安装包目录，可读取自己的 `hooks/` 等文件 |

动作分两类：

- **生命周期**：`status`、`enable`、`disable`、`configure`、`uninstall`，以及声明 `restoreOnBoot` 时的 `restore`。语义、确认顺序和最后一行回执 `OWORNATE_PLUGIN_V1 enabled|disabled` 与 shell-v1 完全相同。页面不能直接调用这些动作。
- **页面操作**：清单 `operations` 中的名字。成功时 exit 0，最后一行为 `OWORNATE_APP_V1 ` 加一个 JSON 对象（不超过 64KiB），这个对象原样返回给页面；失败返回非零并输出简短原因。

管理器不解释操作结果，也不替插件确认副作用。需要“确认后才算成功”的操作（例如写入后回读），由脚本自己完成后再输出结果。

## 5. 配置

app-v1 配置是插件自有的 JSON 对象，保存在 `OW_PLUGIN_DATA/config.json`。管理器只检查通用形状，不理解业务字段：

- 顶层为对象，最多 64 个键，键匹配 `[A-Za-z][A-Za-z0-9_]{0,31}`；
- 值可以是：字符串（最多 4096 字符）、布尔、32 位整数，或由字符串（各最多 255 字符）与 32 位整数组成、最多 512 项的数组；不接受 null、小数和嵌套对象；
- 规范化后不超过 128KiB。

保存流程与 shell-v1 的 `configure` 一致：管理器先读启停状态，把候选配置写入 `.config-pending.json`，以它为 `OW_PLUGIN_CONFIG` 运行 `configure`，再确认启停状态没有改变；全部成功才原子替换 `config.json`，否则丢弃候选、保留旧配置。插件停用时 `configure` 不得启用它。

升级包时配置原样保留，字段迁移由新版脚本负责。

## 6. 页面宿主

页面在管理器内的 WebView 中显示。管理器负责公共外框：返回、插件名称、总开关和“管理与更新”入口（点按页头标题）。内容区布局、配色和子页面由插件决定。

- **地址**：每个插件有独立的虚拟 HTTPS 源 `https://p-<32位十六进制>.owornate.invalid/`（由插件 ID 的 SHA-256 截取），页面文件映射到该源下的同名路径。`.invalid` 永不解析，所有请求都由管理器从本地安装目录直接提供。
- **离线与隔离**：该源以外的请求和导航一律拒绝；不同插件的 localStorage 等存储互不共享，卸载插件时一并清除。
- **内容安全策略**：管理器为每个响应附加 CSP，`script-src 'self'`，禁止内联 `<script>` 和 `onclick` 这类内联事件；脚本必须放在独立的 `.js` 文件。`connect-src 'self'`，`worker-src 'none'`，`object-src 'none'`。包名、应用名这类外部数据请用 `textContent` 渲染，不要拼进 `innerHTML`。
- **返回**：右滑或页头返回先走页面历史。在页面内用 `history.pushState` 进入子页面，返回时触发 `popstate`；没有历史时回到打开页面前的位置。
- **字体**：WebView 文字缩放跟随系统字体大小。
- **失败**：页面加载失败、渲染进程退出或资源缺失时，管理器显示原生错误提示，并保留返回、重试和管理入口。

管理器保留路径：

| 路径 | 内容 |
| --- | --- |
| `/__owo/bridge.js` | 桥接脚本，页面用 `<script src="/__owo/bridge.js"></script>` 引入 |
| `/__owo/base.css` | 可选的默认样式，与管理器原生页面同色系，适配 201×238dp 小屏 |
| `/__owo/icon/<包名>.png` | 已安装应用的图标 |

## 7. 桥接 API

页面加载失败时使用管理器原生错误页，保留返回、重新加载和管理入口。包内脚本、样式等资源加载失败，或 WebView 上报 ERROR 级脚本诊断（包括语法错误、未捕获异常）时，管理器在公共外框显示首个错误及资源路径/脚本行号，并提供“重新加载页面”。此提示保留当前页面和操作通道，不自动重试操作或重新加载；普通控制台日志、警告和已移除应用的图标缺失不作为页面故障。切换文档后清除旧提示，排队中的旧文档资源错误不会覆盖新页面。插件已捕获的业务操作失败仍应使用 Promise 的错误信息在页面内反馈。

`bridge.js` 定义 `window.owo`。所有方法返回 Promise，失败时 reject 一个带 `message` 的 Error，不会把失败当作成功。

| 方法 | 结果 |
| --- | --- |
| `owo.ready` | 桥接建立后 resolve 为插件信息 `{id, name, versionName, versionCode, operations}` |
| `owo.status()` | 管理器当前确认的状态 `{enabled, confirmed, busy, error}`；`enabled` 未确认时为 `null` |
| `owo.config.get()` | 已保存的配置对象；尚未保存过时为 `{}` |
| `owo.config.save(object)` | 按第 5 节保存，成功后返回规范化配置 |
| `owo.apps()` | 有桌面入口的已安装应用（含系统应用），按包名去重：`[{package, label, system}]` |
| `owo.iconUrl(package)` | 该应用图标的同源地址 |
| `owo.invoke(name)` | 运行一个已声明的操作，返回脚本输出的 JSON 对象 |
| `owo.openManagement()` | 打开本插件的“管理与更新”页 |
| `owo.on('status', fn)` | 页头总开关等原因导致状态变化时回调 |

边界：

- 桥接通过 `WebMessagePort` 只交给本插件源的主框架，绑定当前插件身份。页面不能指定另一个插件 ID，也没有任何执行任意命令的入口。
- `invoke` 只接受清单声明过的名字，且不带参数；操作需要的名单、选项先用 `config.save` 保存，脚本从 `OW_PLUGIN_CONFIG` 读取。新增按钮只需修改插件的 `operations` 和 `control.sh`，不需要改管理器。
- 页面不能调用生命周期动作；启停只由页头总开关完成。
- 请求按顺序执行，与页头操作共用设备操作锁。页面关闭或重新加载后，未完成请求的结果被丢弃，不会重新执行。
- 受信任的 root 插件不是沙箱。这些限制约束的是页面接口，不能阻止插件脚本或 Hook 本身做任何 root 能做的事。

## 8. 驻留 Hook（targets）

`hooks/launcher.js`、`hooks/settings.js` 与 `hooks/systemui.js` 的写法与 launcher-v1 的 `hook.js` 相同：文件内容是 factory 函数体，参数 `plugin` 提供只读 `id`、目标进程的 `context` 与 `report(error)`。部署、启停与重启恢复走管理器现有运行环境，不为单个插件另建注入守护。

**部署**：启用声明了 `targets` 的包时，管理器先运行 `control.sh enable`，再通过自有运行环境（runtime v5）或已迁移的共享 v14 部署并启用组件，等到 supervisor 确认才算成功；任何一步失败都回退为停用。停用先由脚本恢复显示，再撤下组件；卸载同理。包升级（已启用时）会重新部署并确认新组件运行，失败则恢复原包与原组件。

- `hooks/launcher.js` 并入 Launcher 的 `hook.js` 合成体，与 launcher-v1 插件共用同一个 supervisor 和同一次注入。
- `hooks/settings.js` 另合成为 `settings-hook.js`，由同一 supervisor 注入 `com.android.settings`（仅当存在已启用的设置组件时才每秒检查该进程）。设置组件的启停掩码写入系统键 `owornate_settings_plugins`，掩码或合成体变化时重启设置进程一次，该进程之后按需重新拉起。
- `hooks/systemui.js` 面向 `com.heytap.wearable.systemui`，用于独立于其他业务组件的系统通知展示操作。自有环境由同一 supervisor 注入；共享环境保留原 SystemUI 组件并组合为一次注入，不覆盖原组件职责。
- 可仅声明一个进程目标；SystemUI-only 包也由同一 supervisor 部署，不需要空的 Launcher Hook。
- **共享 WatchHide v13 等未迁移环境不部署**：先按 [HIDE-MIGRATION.md](HIDE-MIGRATION.md) 处理；已校验的共享 v14 使用原 supervisor 装配插件，不叠加第二套注入。
- 已部署的 runtime v4 原样可用，下一次安装、更新或卸载时就地迁移为 v5。

**code40 自有 v5 服务修复**：修正 supervisor 循环中的 PID 归属判断，避免启动后立即退出；修复已随 code41/42 构建并在独立环境验证。管理器继续识别该已知旧 v5 的精确载荷；`fresh` 对其返回 `stale`，更新或再次启用时用校验通过的新基础载荷替换服务，保留其他插件载荷和启停状态。读取和停用不自动换入载荷，未知服务字节继续拒绝接管。

本机回归：`python tests/runtime_supervisor_shell_test.py --bash <bash>` 执行真实后台 shell 循环，覆盖 Launcher 单目标及带 Settings 时的持续运行、TERM 清理与 PID 归属变化；Android/Frida 步骤使用夹具。`node tests/runtime_v5_test.js` 覆盖旧 v5 的识别、更新/启用修复及校验失败保留原部署。以上不替代独立环境的真机注入与重启验收。

## 9. 升级与卸载

- 同 ID、同 runtime、严格更大的 `versionCode` 才能升级，导入时仍需“信任并升级”。
- app-v1 升级**不要求先停用**：替换包后用新版脚本读取 `status`，必须与升级前一致，否则恢复旧包。配置与开启意图保留。带 `targets` 且已启用的包会重新部署并确认新版组件，失败则恢复原包与原组件；停用中的包不会因升级自动启用。
- 卸载先确认停用，再运行 `uninstall` 与 `status`，全部成功才删除安装包，并清除页面存储；`data/<id>` 保留。

## 10. 开发与校验

- 创建：`./plugins/new-plugin.ps1 -Runtime app-v1 -PluginDirectory <新目录> -Id <id> -Name <名称>`，从 [页面示例](../plugins/examples/page-demo/) 复制。
- 打包：`./plugins/pack-plugin.ps1` 会收集 `control.sh`、`page/` 子树和声明的 `hooks/`，拒绝额外文件。
- 校验：`./plugins/test-plugin.ps1` 使用生产解析器检查结构与清单，不执行任何插件代码。

桌面浏览器可以直接打开 `page/index.html` 做排版预览，但没有 `owo` 桥接与 CSP，不能替代手表上的验证。

## 11. 源码落点与验证范围

| 文件 | 职责 |
| --- | --- |
| `PluginManifest` | 解析 app-v1、页面路径规则、配置形状校验 |
| `PluginRepository` | `page/`、`hooks/` 子树的暂存、注册、升级、读取；候选配置的写入、提交与丢弃 |
| `PluginRunner` | `control.sh` 生命周期、`configure` 确认与提交、页面操作与回执解析 |
| `ExternalPlugins` | root 通道入口；app-v1 升级的“前后状态一致”校验；声明 `targets` 时经 `AppHooks` 部署组件并确认运行 |
| `PluginPageRoutes` / `PluginBridgeProtocol` | 虚拟源与路由、MIME、CSP；桥接请求解析与回复格式 |
| `PluginPageActivity` | 公共页头、受限 WebView、端口桥接、应用列表与图标、失败回退 |
| `plugin-page/bridge.js`、`base.css` | 页面端桥接与可选默认样式，构建时复制到 `assets/plugin-page/` |

初始本机验证（2026-10-29）：

- `tests/run-plugin-pages-tests.ps1`：`PluginPagesTest` 12 组 415 项（清单、路径与配置规则、仓库、路由、桥接报文、运行器），`PluginPageDemoTest` 4 组（真实示例 `control.sh` 经 Git Bash 与伪造的 `id`/`getprop` 执行）。
- `node tests/plugin_page_bridge_test.js`：`bridge.js` 6 组，用真实 `MessageChannel` 模拟宿主。
- 原有回归保持：仓库 22 组 250 项、运行器 8 组、恢复 16 组 68 项、升级集成 6 组 69 项、Launcher 9 组 90 项、捕获设置 9 组 86 项、管理页 15 组。
- 全部 88 个源码文件对照 android.jar 编译通过；未签名、未生成 APK。
- 示例包经 `pack-plugin.ps1` 打包、生产解析器校验；`new-plugin.ps1 -Runtime app-v1` 生成、打包、校验通过；四种违规目录被打包工具拒绝。
- 示例页面在桌面 Chromium、201×190 CSS px、同样的 CSP 头与模拟宿主下：无 CSP 违规，配置保存、操作调用、子页面与返回正常。

已在手表上验证（2026-10-30）：WebView 83 加载、桥接、导入/升级/启停、子页面导航。**页面脚本必须按 WebView 83（Chrome 83）写**：没有 `replaceChildren`、`replaceAll`、`Array.at`、逻辑赋值（`||=` 等）、`structuredClone` 等较新 API，用了会在手表上直接抛错而桌面浏览器正常；`tests/plugin_page_compat_test.js` 会扫描仓库内的页面脚本。

后续实机记录（2026-10-30 至 31）：隐藏插件的页面、桥接、导入/信任、启停、配置、子页面、125% 字体及长列表已验证，并记录冷启动和重复进退的内存表现；独立环境的进程/整表重启恢复、变化载荷升级、状态不一致回滚及移除已有证据。阻断管理器 UID 的非回环流量后，本地隐藏/恢复和名单操作仍可用；没有全表断网。当前可见的 15 个格子各四种成功手势通过，音量 ID10 未验证，原功能回退尚未逐格补齐。

本轮错误处理的本机检查入口为 `tests/run-plugin-pages-tests.ps1` 中的 `PluginPageFailureTest`：从真实 Activity 提取回调，使用确定队列验证资源错误、脚本诊断和过期回调；不运行 Android WebView，不能代替实机证据；code43 已另行完成缺失 JS/CSS、语法错误与未处理 Promise 异常的显示、重载及导航补验。code43 已另测 Launcher Hook 初始化抛错后的后台升级回滚（旧包、数据、载荷及隐藏状态恢复），但最终错误页未验收；注入器附加失败等分支仍未覆盖；完整按轮次记录见工程 HANDOFF.md。

2026-11-01 源码修复（尚未构建/装表）：导入事务失败由后台在 `plugin_import` 偏好中记录最近一次失败的插件ID、审核token与原因，完成记录后才抛回原异常，不依赖Activity回调仍然存在。管理页恢复或重建时读取对应结果，单独显示导入失败；正常状态刷新不会覆盖该提示，也不会因候选已消耗而直接跳到功能页。不同插件/新审核不显示旧错误，下一次明确确认导入会清除上次结果；只读刷新不重试导入。此改动不改变包/数据/载荷回滚事务，实机错误页补验留到下一候选。

标准 `plugins/pack-launcher-plugins.ps1` 现在同时打包 monet、widgets、capture 和 `hide-1.0.6.owo`（版本取各包清单）。`make-release.ps1` 将这些包放入 Windows 包的 `payload/plugins/`、输出独立附件并交给更新清单生成器；页面示例仍位于 `plugins/examples/`，不混入正式插件更新清单。打包和校验不执行插件，不代表安装或运行成功。
