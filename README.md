# JMapp

JMapp 是一个独立开发的第三方 Android 漫画阅读器。支持搜索、分类和续读，也可以把漫画下载到自己选择的文件夹。

## 安装与更新

在 Android 8.0 或更新版本上，从 [GitHub Releases](https://github.com/Li-Ta/JMapp/releases/latest) 下载最新的 JMapp APK，打开后按系统提示安装。已安装本仓库发布的版本时，可以直接覆盖安装。

从 **v0.16.0** 起，JMapp 在打开时会检查 GitHub 上的正式发行版。发现带有 APK 的新版本后，会提示下载。也可以到 **个人中心 → 关于 JMapp** 查看当前版本、手动检查更新或阅读版本说明。

从 **v0.17.0** 起，点「下载新版」会在 JMapp 内下载，完成后打开 Android 安装界面。首次使用时按系统提示允许 JMapp 安装应用，再返回确认安装。

从 **v0.17.1** 起，GitHub API 暂时不可用时，JMapp 会通过公开发布页继续检查更新。

## 功能

- 首页推荐支持本地缓存，另有搜索和分类浏览。可粘贴 JM 链接搜索，也可从 Android 的分享菜单打开漫画。
- 按章节续读，支持竖向滚动、横向单页、音量键翻屏和双指缩放。阅读模式和页宽按漫画记忆。
- 章节目录支持十章分组、未读和已下载筛选，以及跳到最新章。
- 阅读接近章尾时，符合网络条件会预读下一章首图。公开图源返回空清单时，会尝试可用的备用线路。
- 离线下载支持后台队列、断点续传、自选存放位置及检查补页。离线库可按最近下载、最近阅读或书名排序。
- 登录后可在个人中心签到、管理收藏目录，并为收藏漫画开启追更提醒。「只看有更新」会分批检查当前目录的收藏。

## 从源码构建

使用 JDK 17 和 Android SDK 36。可用 Android Studio 打开项目，也可以在仓库根目录运行 Gradle Wrapper。

| 环境 | 调试包构建命令 |
| --- | --- |
| Windows | `.\gradlew.bat :app:assembleDebug` |
| macOS / Linux | `./gradlew :app:assembleDebug` |

生成的调试 APK 位于 `app/build/outputs/apk/debug/`。

## 发布新版

1. 在 [app/build.gradle.kts](app/build.gradle.kts) 中提升三段式的 `versionName`，并递增 `versionCode`。
2. 用与已有正式包相同的应用 ID 和签名构建 release APK。
3. 在 GitHub 创建正式 Release。以 `0.17.0` 为例，标签可写为 `v0.17.0`，APK 建议命名为 `JMapp-0.17.0.apk`。上传 APK 后将该 Release 发布为最新正式版本，应用就能在检查时识别到。

手机上的安装提示以附带 APK 的最新正式 Release 为准。

## 反馈与许可证

遇到问题可在 [GitHub Issues](https://github.com/Li-Ta/JMapp/issues) 提交反馈，附上 JMapp 版本号、安卓版本和复现步骤即可。

项目使用 [MIT 许可证](LICENSE)。第三方库的许可随项目提供，见 [JMComic-Api-Java 许可](app/src/main/assets/licenses/JMComic-Api-Java.txt)。
