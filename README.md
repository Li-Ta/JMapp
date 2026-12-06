# JMapp

JMapp 是一个独立开发的第三方 Android 漫画阅读器。支持搜索、分类和续读，也可以把漫画下载到自己选择的文件夹。

启动画面沿用桌面图标的银发人物，并跟随系统切换浅色或深色背景。

## 安装与更新

1. 在 Android 8.0 或更新版本上，下载最新正式版里的 `JMapp-<版本号>.apk`，按 Android 提示安装。[GitHub Releases](https://github.com/Li-Ta/JMapp/releases/latest)
2. 已安装本仓库发布的 JMapp 时，可以到 **个人中心 → 关于 JMapp → 检查更新** 查看新版。点「下载新版」后，应用会下载安装包并打开 Android 安装界面。
3. 如果系统提示授权，按提示允许 JMapp 安装应用，再返回确认覆盖安装。

JMapp 打开时也会检查正式发行版。GitHub API 暂时不可用时，应用会尝试通过公开发布页检查更新。

## 使用

### 搜索和阅读

- 首页推荐支持本地缓存。可以按分类浏览，用关键词或 JM 编号搜索，也可粘贴漫画或章节链接，或者从 Android 分享菜单发送给 JMapp。
- 漫画详情每十章分一组，支持「只看未读」「只看已下载」和「跳到最新章」。章节列表会显示阅读中、已读完和已下载标记，长按章节可调整阅读状态。
- 阅读器支持竖向滚动、横向单页、音量键翻屏和双指缩放。阅读方式和页宽按漫画记忆，切换方式时会保留页码。阅读进度和已读标记保存在本机，可在 **个人中心 → 续读记录** 查看。
- 阅读接近章尾时，符合网络条件会预读下一章首图。公开图源返回空图片列表时，应用会尝试另一条可用线路。仍无法打开时，阅读页会显示 JM 编号、章名和重试入口。

### 离线下载

- 在漫画详情点「下载」选择章节，在 **个人中心 → 离线下载** 管理队列。下载支持后台运行、断点续传、仅 Wi-Fi 下载和缺页补下载。
- 在 **离线下载 → 存放位置** 可更改目录。要在系统文件管理器里找到下载，可以在 `Download` 下新建 `JMapp` 子文件夹，再在系统目录选择器里点「使用此文件夹」。
- 每部漫画单独存放，章节按目录顺序排列。更换位置后可复制或搬移已有下载，搬移时会先验证新位置的文件。
- 离线库可按书名、最近下载或最近阅读排序，并显示离线未读章数。点「续读」时会跳过未下载的章节。

### 签到和收藏

- 登录 JM 账号后，可在个人中心直接签到。应用会自动复查结果，确认后显示「今天已签到」。个人中心停在前台跨天时，签到状态会自动刷新。
- 收藏时可选择目录，也可以移动已收藏的漫画。在 **个人中心 → 收藏** 可以新建或删除目录、刷新列表、按收藏时间或更新时间排序，以及开启追更提醒。「只看有更新」只检查当前目录的收藏。

## 从源码构建

使用 JDK 17 和 Android SDK 36。可用 Android Studio 打开项目，也可以在仓库根目录运行 Gradle Wrapper。命令行构建前，可通过 `ANDROID_HOME` 或本机的 `local.properties` 指定 SDK 目录。

| 环境 | 调试包构建命令 |
| --- | --- |
| Windows | `.\gradlew.bat :app:assembleDebug` |
| macOS / Linux | `./gradlew :app:assembleDebug` |

生成的调试 APK 位于 `app/build/outputs/apk/debug/`。

## 发布新版

1. 在 [app/build.gradle.kts](app/build.gradle.kts) 中提升三段式的 `versionName`，并递增 `versionCode`。
2. 用 Gradle Wrapper 的 `:app:assembleRelease` 构建 APK。用与已有正式包相同的应用 ID 和签名，确保可以覆盖安装。构建产物在 `app/build/outputs/apk/release/`。
3. 将对应源码提交推送到 `main`，在该提交上创建 `v<版本号>` 标签并发布 GitHub Release。上传 `JMapp-<版本号>.apk` 并设为最新正式版本。
4. 在上一版的「关于 JMapp」里验证能检测、下载和覆盖安装新版。

手机上的安装提示以附带 APK 的最新正式 Release 为准。

## 反馈与许可证

遇到问题可在 [GitHub Issues](https://github.com/Li-Ta/JMapp/issues) 提交反馈，附上 JMapp 版本号、安卓版本和复现步骤即可。

项目使用 [MIT 许可证](LICENSE)。第三方库的许可随项目提供，见 [JMComic-Api-Java 许可](app/src/main/assets/licenses/JMComic-Api-Java.txt)。
