# OWOrnate

**源码候选：1.0.1-rc35 / code44**。配套APK和Windows附件尚未发布到GitHub Release，新增运行链的实机验收范围见 [验证记录](docs/VALIDATION.md)。

OWOrnate（`dev.codex.watchworkshop`）是面向已有 root 的 OPPO Watch 2 的原生 Android 插件管理器。支持 `.owo` 本地信任导入、启停与卸载、声明式设置、包内离线页面和主动检查更新。

## 安装

适配基线为 OPPO Watch 2 46mm / OW20W1 / A.92 / Android 8.1 API27 / ARMv7。Windows 工具不负责获取 root。

1. 首次使用，先从Android官方安装Platform Tools，再解压配套Windows候选包。本轮不内置ADB；运行 `00-Setup.cmd -Adb "C:\Android\platform-tools\adb.exe"`，安装管理器并建立基础环境和root ADB授权，也可使用PATH中的adb。已有用户使用同签APK覆盖升级，保留数据。
2. 将所需 `.owo` 放入手表 `Download`，从“发现优化 → 本地插件”选择包、审阅并确认信任。Setup 不自动安装功能插件。
3. 从功能设置页完成安装、接入或启用。导入包本身不等于启用功能。

先更新管理器，再导入一键隐藏 1.1.0；旧 code43 不认识新增的公开状态声明和 SystemUI 目标。共享环境迁移先阅读 [一键隐藏迁移](docs/HIDE-MIGRATION.md)。完整步骤见 [安装说明](docs/INSTALL.md)。

## 功能插件

| 包 | 版本 | 功能 |
| --- | --- | --- |
| `monet-1.1.0.owo` | code2 | 控制中心取色、固定颜色和连续圆角 |
| `widgets-1.0.0.owo` | code1 | 负一屏信息卡片、倒计时与课表 |
| `capture-1.1.0.owo` | code2 | 原生截图与 H.264 无声录屏，单段最多 180 秒 |
| `hide-1.1.0.owo` | code11 | 应用、格子与网络入口隐藏；公开 hide-v1 状态；可选进入隐藏时清除通知 |
| `alipay-global-0.2.1.owo` | code3 | 全局碰一下与 NFC 进程重启后自动恢复 |

一键隐藏的“进入隐藏时清除所有通知”默认关闭，仅在显示切到隐藏时执行一次，不删除应用内消息。隐藏包保持通用；公开状态可由任意消费者独立读取。现有共享 QQ 组件的适配源码单独放在 `shared-qq/`，未作为独立 `.owo` 或自动升级步骤分发。新 SystemUI 通知链与消费者的实机边界见验证记录。

碰一下需要用户自行安装并登录 OPPO 渠道支付宝 10.6.41.260917 / code3152；包内不含该 APK。支付金额与确认继续由原支付宝处理。安装和限制见 [碰一下说明](docs/ALIPAY-GLOBAL.md)。

## 插件开发

支持 `shell-v1` 脚本、`launcher-v1` Hook，以及 `app-v1` 包内离线页面与声明式操作。app-v1 可按清单声明 Launcher、设置和 SystemUI 目标。自有运行环境 v5 由同一个 supervisor 管理；已知共享 v14 环境通过组合入口保留原基座，不能直接覆盖复合 Hook。

插件具有 root 或系统进程内执行能力，依赖用户信任，没有沙箱隔离。格式和摘要校验不等于代码审计。见 [快速开始](docs/PLUGIN-QUICKSTART.md)、[开发指南](docs/PLUGIN-DEVELOPMENT.md)、[页面协议](docs/PLUGIN-PAGES.md) 和 [公开隐藏状态](docs/HIDE-STATE.md)。

## 候选验证与源码

本轮将公开隐藏协议、通用 SystemUI 组合支持、共享消费者适配、升级回滚与导入失败提示整合进 code44。此前本机测试与旧版实机记录按版本保留，不能替代 code44 新运行链验收。通知/MCU 展示清理、消费者恢复约束、整表重启、其他固件与长期功耗仍须按 [验收范围](docs/ACCEPTANCE.md) 分别确认。

发布候选应包含 APK、Windows 包、完整源码包、莫奈 helper 源码包、五个功能 `.owo`、更新清单和 SHA-256 清单。候选构建与打包不自动创建仓库、推送或上传附件。见 [源码与打包](docs/SOURCE.md)、[发布准备清单](docs/RELEASE-CHECKLIST.md) 和 [发布说明草稿](docs/GITHUB-RELEASE.md)。

自有代码使用 MIT；第三方代码保留原许可。设备备份、用户名单、账号数据、签名和 ADB 私钥不进入公开归档。见 [隐私说明](docs/PRIVACY.md) 和 [第三方组件](docs/THIRD-PARTY.md)。