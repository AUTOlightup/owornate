# OWOrnate 1.0.1-rc35 / code44 · 发布候选

Release说明草稿，附件尚未发布。整合 app-v1 第三方离线页面、一键隐藏迁移、公开 hide-v1 状态及 SystemUI 通知组件。

- 一键隐藏 1.1.0 发布通用状态，可由任意消费者读取；包内无特定消息应用逻辑。
- 新增默认关闭的“进入隐藏时清除所有通知”，每次显示→隐藏仅执行一次，不删除应用内消息。
- 自有 runtime v5 与已知共享 v14 支持 Launcher、设置、SystemUI 组合；共享基座更新保留插件载荷并带失败回滚。
- 升级失败保留真实原因；旧包回滚或移除发布能力会撤销公开状态，避免残留隐藏约束。
- 现有共享消息消费者适配源码单独维护，读取公开状态并保留充电、睡眠、手动暂停与离腕约束。此适配不随 Setup 自动部署。
- 统一Android与桌面的严格状态解析，拒绝重复键和非标准JSON，避免异常值解除既有隐藏约束；修复已在A.92系统解析器上通过45项检查。

先同签升级管理器，再导入 `hide-1.1.0.owo`。旧 code43 APK 不支持新包。已有共享环境按 [迁移说明](HIDE-MIGRATION.md) 操作，不直接覆盖复合 Hook。设备基线为 OW20W1 / A.92 / API27 / root。

这是有明确验证边界的候选：旧版隐藏/页面/生命周期已有分项实机证据，新 SystemUI 通知链与共享消费者的完整实机验收、所有原生手势回退、其他固件和长期功耗尚未完成。以 [VALIDATION.md](VALIDATION.md) 与 [ACCEPTANCE.md](ACCEPTANCE.md) 首部为准。

顶层预期 11 个附件：APK、Windows ZIP、完整源码 ZIP、莫奈 helper 源码 ZIP、`monet-1.1.0.owo`、`widgets-1.0.0.owo`、`capture-1.1.0.owo`、`hide-1.1.0.owo`、`alipay-global-0.2.1.owo`、`owornate-updates.json`、`SHA256SUMS.txt`。附件必须来自同一次新目录构建与导出；上传清单时同时上传它引用的所有包。

公开源码不包含设备备份或私钥。Windows候选不内置ADB/DLL，需用户官方安装Platform Tools并使用PATH或 `-Adb`；Frida保留固定16.7.19来源和完整原许可，见 [第三方组件](THIRD-PARTY.md)。发布准备与最后人工步骤见 [RELEASE-CHECKLIST.md](RELEASE-CHECKLIST.md)。
