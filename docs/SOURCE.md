# 源码与打包

当前目标为 **1.0.1-rc35 / code44**，隐藏插件 **1.1.0 / code11**；本轮更新源码；配套Release附件尚未发布。构建结果与实机结论以 [验证记录](VALIDATION.md) 首部和产物 SHA-256 为准，不能复用旧 code43 APK 或历史 release-smoke 目录作为新候选。

## 公开源码范围

在维护项目中运行 `make-release.ps1`，以白名单导出 `owornate-source/`。该目录是准备提交 GitHub 的源码树。不要直接提交完整开发目录。

白名单包含 `src/`、`res/`、`assets/`、`tests/`、`standalone/`、`widget-host/`、`capture/`、`plugins/`、`plugin-page/`、`shared-java/`，以及 `runtime-helper/native-src/`、`runtime-helper/vendor/`、必要构建/安装/打包脚本、LICENSE、Git 属性、许可证和公开文档。`shared-java/dist/`、Python 缓存、开发交接、设备证据、签名和工作目录不导出。

功能包与源码的职责如下：

- `shell-v1`：root 脚本和声明式设置。
- `launcher-v1`：用户信任的 Launcher Hook，可使用第三方 safeID。
- `app-v1`：包内离线页面、配置和清单声明的操作，可选 Launcher、设置和 SystemUI Hook。
- `statePublisher: "hide-v1"`：开放隐藏状态；协议与读取示例见 [HIDE-STATE.md](HIDE-STATE.md)。
- `shared-java/`：开放隐藏状态的独立读取器源码（`PublicHideState.java`）及其纯 Java 测试，可直接编译进任意消费者。QQ 等消息消费者不在公开仓库内维护。

自有 runtime v5 使用同一个 supervisor；已知共享 v14 使用保留基座的组合接口，不叠加第二套 supervisor，不直接覆盖复合 Hook。Hook 在系统进程内执行，无沙箱；格式与摘要校验不等于安全审计。

完整源码含主题 helper 兼容 JAR 与可重建源码。另一个 `watch2-monet-v6-source.zip` 仅包含 helper、vendor、运行时与必要 capture 片段、构建脚本及许可证，不能代替完整管理器源码。

## 工具链与构建

使用 JDK 21、Android SDK 平台及 build-tools 35；Java 目标为 Java 8。构建目录须为纯 ASCII 路径。签名材料必须在工程外，通过参数或环境变量提供；构建不自动生成或更换证书。已有用户只有同签 APK 可以保留安装直接覆盖升级。

```powershell
pwsh -File ./build.ps1 -PublicRelease -SdkRoot '<SDK>' -JdkHome '<JDK>' -BuildRoot '<ASCII构建目录>' -SigningDir '<工程外私有签名目录>'
```

`-PublicRelease` 输出 `dist/OWOrnate-v1.0.1-rc35.apk`，并检查非 debuggable 与许可资产。构建只产出 APK，不连接或安装到设备。

```powershell
pwsh -File ./make-release.ps1 -ExternalAdb -FridaInject '<frida-inject-16.7.19-android-arm>' -ReleaseRoot '<不存在的新目录>'
```

发布脚本从 Manifest 读取版本，以新目录隔离旧资产；导出 PowerShell 脚本带 UTF-8 BOM，供 Windows PowerShell 5.1 使用。它会生成配套 `.owo`、文件清单、更新清单和校验和，执行过程不创建 GitHub 仓库、tag 或 Release。

## 预期附件

本候选预期 11 个顶层附件：

- `OWOrnate-v1.0.1-rc35.apk`
- `OWOrnate-v1.0.1-rc35-Windows.zip`
- `owornate-v1.0.1-rc35-source.zip`
- `watch2-monet-v6-source.zip`
- `monet-1.1.0.owo`、`widgets-1.0.0.owo`、`capture-1.1.0.owo`
- `hide-1.1.0.owo`、`alipay-global-0.2.1.owo`
- `owornate-updates.json`
- `SHA256SUMS.txt`

本轮Windows包提供管理器、功能包、Setup/Status入口、Frida注入器、文档、许可证和示例，不内置ADB或配套DLL。用户从Android官方安装Platform Tools，通过PATH或 `00-Setup.cmd -Adb "C:\Android\platform-tools\adb.exe"` 调用。Setup仅建立管理器基础环境，功能需要表上明确导入与启用。`manifest.json` 记录实际文件摘要；更新清单引用同一 tag 的实际附件。上传更新清单必须同时上传它引用的全部 APK 与 `.owo`。

完整源码包带插件工具与测试入口。Windows 包带示例源码和可导入示例，示例不计入官方顶层附件或更新清单。

## 发布验证

先运行与本轮修改相关的离线测试，再从新构建导出候选。验证导出源码可编译、插件可由生产解析器接受，ZIP/APK 中的载荷与当前源码一致，清单引用文件和 SHA-256 一致，Windows PowerShell 5.1 可解析所有导出脚本。运行测试时显式提供工具链和新的输出目录，例如：

```powershell
pwsh -File ./tests/run-plugin-upgrade-tests.ps1 -JdkHome '<JDK>' -JsonJar '<org.json JAR>' -BuildRoot '<新输出目录>'
pwsh -File ./tests/run-plugin-pages-tests.ps1 -JdkHome '<JDK>' -JsonJar '<org.json JAR>' -Bash '<Git Bash>' -BuildRoot '<另一新输出目录>'
node ./tests/hide_launcher_hook_test.js
node ./tests/hide_systemui_hook_test.js
node ./tests/runtime_v5_test.js
node ./tests/runtime_systemui_shared_test.js
pwsh -File ./shared-java/scripts/test.ps1 -JdkHome '<JDK>' -JsonJar '<org.json JAR>' -EvidenceRoot '<新证据目录>'
```

测试脚本可能还需要 Git Bash、Python 或 ripgrep，按相应脚本参数提供。离线夹具不能证明 Android、Frida、MCU、实际通知或功耗行为通过。独立/共享环境、升级失败错误页、通知开关、消费者恢复和重启应分别记录；保留未完成项，见 [ACCEPTANCE.md](ACCEPTANCE.md)。

公开前检查见 [RELEASE-CHECKLIST.md](RELEASE-CHECKLIST.md)。私有设备备份、ADB keys、账号与付款照片不随源码交付。原始部署载荷用 `.gitattributes` 固定字节，避免 Git 换行转换改变运行时校验摘要。