# 第三方组件与交付边界

自有源码使用MIT；第三方源文件保留原版权头和许可，MIT不替代第三方条款。

| 组件 | 固定来源 | 本候选内容与许可 |
| --- | --- | --- |
| Material Color Utilities | commit `5b3618b16fdc3825e21d5679bafd144662088ea1` | 所需Java源代码及helper构建来源，Apache-2.0；`licenses/material-color-utilities.txt`，vendor原版权头保留 |
| Frida | 16.7.19 Android ARM | Windows候选提供原样`frida-inject`；保留`licenses/frida-core.txt`、`frida-core-library.txt`和`frida-gum.txt`完整原文 |
| Android Platform Tools | 用户从Android官方下载的版本 | **本轮Windows候选不内置adb、配套DLL或SDK工具包**；通过PATH或`-Adb`调用用户安装版本 |

Platform Tools由用户自行下载、接受适用条款并使用，安装命令见 [INSTALL.md](INSTALL.md)。公开源码与Windows控制脚本本身不要求再分发SDK二进制。历史打包脚本保留接收ADB目录的兼容入口；本轮导出使用外部ADB模式，不能把历史带工具包的清单或许可结论套用到当前候选。

Android SDK条款3.4限制SDK再分发，3.5将开源组件的复制与分发交给其各自许可。因此，如未来恢复内置ADB/DLL，需核对实际构建来源、完整NOTICE与每个组件许可，不以“ADB开源”替代整套预编译工具的来源检查。[Android SDK条款](https://developer.android.com/studio/terms)

上游固定来源与许可：

- [Material Color Utilities固定源码](https://github.com/material-foundation/material-color-utilities/tree/5b3618b16fdc3825e21d5679bafd144662088ea1/java)
- [Frida16.7.19发布](https://github.com/frida/frida/releases/tag/16.7.19)、[frida-core许可](https://github.com/frida/frida-core/blob/16.7.19/COPYING)、[frida-gum许可](https://github.com/frida/frida-gum/blob/16.7.19/COPYING)
- [Android Platform Tools官方下载](https://developer.android.com/tools/releases/platform-tools)、[ADB上游源码](https://android.googlesource.com/platform/packages/modules/adb/)

Frida二进制未作修改，随包保留wxWindows Library Licence及相关原许可文本；不要把它改标为项目MIT。APP内可查看HCT与Frida许可。候选不包含OPPO系统APK、支付宝APK、用户表盘素材或预制私钥。