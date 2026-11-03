# 公开隐藏状态协议 hide-v1

插件可声明并发布隐藏状态，任意应用、脚本或其他插件均可读取；无需消费者白名单或管理器页面运行。本协议不规定消费者的业务行为。

## 声明与发现

app-v1 的 plugin.json 可选字段：

```json
"statePublisher": "hide-v1"
```

这表示发布能力，不表示插件已经启用或正在隐藏。旧插件省略此字段继续有效。运行时状态存放在 Android `Settings.System`，每个发布者独立使用键 `owornate_hide_public.<插件ID>`。可用 `settings list system` 按前缀发现发布者；不维护消费者登记表。

一键隐藏的例子：

```sh
settings get system owornate_hide_public.dev.owornate.hide
```

```json
{"version":1,"publisher":"dev.owornate.hide","state":"hidden"}
```

`state` 为 `hidden`、`shown` 或 `unavailable`。消费者须校验版本、publisher 与所读键一致及 state 枚举。缺失、格式错误或未知版本是“未知”，不能冒充“显示”或猜测为隐藏。`unavailable` 是发布者明确撤销其隐藏约束；卸载保留此撤销记录供离线消费者下次启动读取。

这是持久的模式状态，不是所有界面元素已成功隐藏的证明。应用过滤等执行结果仍由插件自己的运行回执报告。进程暂时退出不会撤销隐藏模式。状态不是身份认证或跨 root 插件的安全隔离；拥有系统设置写权限的进程可修改它。

## Android 读取

使用 `Settings.System.getString(resolver, key)` 读取，使用 `ContentObserver` 监听 `Settings.System.getUriFor(key)`。先注册监听再读取一次当前状态，变化后重新读取，不依赖回调次数。读取不需要写设置权限。消费者自行选择发布者；多个发布者之间不默认执行 OR 合并。

完整的独立读取器源码见 [PublicHideState.java](../shared-qq/shared-java/dev/owornate/shared/PublicHideState.java)，可直接编译进消费者，不依赖管理器 SDK。它在平台解析前校验标准 JSON、重复键、字段类型及版本字面量 `1`，避免 Android 宽松解析或 `optInt` 类型转换把无效状态当成显示。以下示例读取一键隐藏发布者：

```java
import dev.owornate.shared.PublicHideState;

String id = PublicHideState.PUBLISHER;
String text = Settings.System.getString(resolver, "owornate_hide_public." + id);
PublicHideState.State state = PublicHideState.parse(text);
// UNKNOWN 保留此前已经建立的隐藏约束；SHOWN / UNAVAILABLE 才解除该约束。
```

## 一键隐藏生命周期

- 启用时先显示；Launcher 初始化发布当前持久模式。
- 页面与快捷格子切换走同一发布路径。发布失败会报告错误，不把未发布的切换当成功。
- 配置刷新不产生隐藏状态转换。隐藏中升级、Launcher 重启、整表重启恢复原模式。
- 停用先恢复显示再发布 unavailable；卸载保留 unavailable，不删除其他发布者的键。
- 首次支持协议的升级若回滚到不支持协议的旧包，管理器撤销新版的公开状态；后续版本移除发布能力时同样撤销。不能把旧包无法再更新的 hidden 留给消费者。
- 管理器退出不影响发布者或消费者。

## 可选通知清理

一键隐藏配置 `clearNotificationsOnHide` 默认为 false，旧配置缺字段按 false 解释。开启后只在显示→隐藏时请求 SystemUI 清理一次：系统通知、OEM 通知历史/未读展示及 MCU 卡片。不删除应用内部消息、登录或其他业务数据，也不持续拦截新通知。已清除的展示无法通过恢复显示还原。

SystemUI 组件属于隐藏插件；独立运行环境也必须部署该组件，不依赖其他业务插件。运行组件重新注入不重放历史清理请求；重复通知不重复清理，失败不自动重试。Launcher 有限等待清理回执，缺失或失败显示通知清理错误，隐藏模式仍保持。

`owornate_hide_clear_request.<id>` 与 `owornate_hide_clear_result.<id>` 是该插件内部命令/回执，不属于 hide-v1 的公共消费接口。其他插件只读取 public 键，不写这些命令。

## 验证边界

本机测试可覆盖解析、发布/撤销、状态转换、重复通知、失败回执和脚本生命周期。真实 SystemUI/MCU 清理效果、重启恢复、后台消费者联动及无关通知保留，必须用新的设备备份进行实机补测；不得由模拟回执推断实机通过。
