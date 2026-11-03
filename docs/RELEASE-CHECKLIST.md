# 发布准备清单：1.0.1-rc35 / code44

本清单供本地候选审阅与后续上传使用。完成构建和归档不代表已发布，也不代表未测实机项目通过。

## 本地候选

- [x] Manifest 与 APK 均为 rc35/code44，证书保持原签名，非 debuggable。
- [x] 使用当前源码生成新 APK；旧 code43 APK 和旧 release-smoke 目录不混入。
- [x] 相关离线测试通过，证据记录在当前本地报告；源码导出可构建。
- [x] hide 1.1.0/code11 由生产解析器接受，包内无特定消息消费者引用。
- [x] 11 个顶层附件齐全，Windows 内插件与独立附件逐字节一致。
- [x] 更新清单版本、ID、文件名、tag URL 和 SHA-256 与实际附件一致。
- [x] `SHA256SUMS.txt` 与全部附件一致；新目录不含历史候选。
- [x] 导出脚本在 Windows PowerShell 5.1 中解析通过；README 本地链接与图片有效。

## 公开范围

- [x] 仅提交 `owornate-source/` 白名单源码树，不提交维护目录或设备证据目录。
- [x] 无 APK/ADB 私钥、口令、访问令牌、设备备份、账号数据或付款照片。
- [x] 文档与测试不依赖开发者机器绝对路径；示例参数明确。
- [x] MIT、Material Color Utilities 与 Frida 许可保留；二进制来源、版本和 NOTICE 可核验。
- [x] 本轮以 `-ExternalAdb` 导出，Windows包无adb/DLL；安装说明提供官方Platform Tools下载和PATH/`-Adb`用法。Frida保留固定来源和原许可，见 [THIRD-PARTY.md](THIRD-PARTY.md)。
- [x] 验证与验收文档明确区分旧版实机、本机夹具、本轮实测和待测。

## 发布前决定与人工步骤

1. 确认 GitHub 目标仓库、分支、tag `v1.0.1-rc35` 和预发布状态；本次源码同步不创建tag或公开Release。
2. 审阅 [发布说明草稿](GITHUB-RELEASE.md) 及 [待验收范围](ACCEPTANCE.md)，决定以有限实测的 RC 发布，或补测后再发。
3. 审阅源码 diff 和附件清单，再创建提交/tag/Release。不要移动已公开 tag。
4. 上传同次候选的完整附件，再核对公网下载摘要；验证前不宣称在线升级通过。
5. 确认后再将候选下载链接用于公开 README 或更新入口。

手表调试窗口结束后不得继续发设备命令；未完成实测应保留待测结论，不因上传准备而省略。