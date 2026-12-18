# 构建、清理与发布漫屿

[使用说明](../README.md) · [更新记录](../CHANGELOG.md)

下面的命令从仓库根目录运行。Windows 示例使用 PowerShell，macOS 和 Linux 将 `.\gradlew.bat` 换成 `./gradlew`。

## 准备环境

- 使用 JDK 17、Android SDK Platform 37.2（`platforms;android-37.2`）和 Android SDK Build Tools 36.0.0。通过 `ANDROID_HOME` 或根目录 `local.properties` 的 `sdk.dir` 指向本机 SDK。
- 使用仓库自带的 Gradle Wrapper。Gradle 版本和校验值见 [gradle-wrapper.properties](../gradle/wrapper/gradle-wrapper.properties)，Android Gradle Plugin、Kotlin 和库版本见 [libs.versions.toml](../gradle/libs.versions.toml)。
- 保留现有应用 ID 和签名才能覆盖安装。最低 API 26，目标 API 37。构建配置见 [app/build.gradle.kts](../app/build.gradle.kts)。
- Windows 中文路径使用 [gradle.properties](../gradle.properties) 中的 `android.overridePathCheck=true`。Gradle 配置阶段可能提示此选项为实验性选项。Android Lint 的结果请以各变体的检查报告为准。

## 本地构建与验证

调试安装包可直接用 Android Studio 构建，或运行以下命令。

```powershell
.\gradlew.bat :app:assembleDebug
```

发布前运行两种构建的单元测试和 Lint，再核对 Release 产物。项目已将 `:app:testReleaseUnitTest` 设为 `:app:assembleRelease` 的依赖。

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:assembleRelease :app:lintDebug :app:lintRelease
```

| 产物 | 路径 |
| --- | --- |
| 调试 APK | `app/build/outputs/apk/debug/app-debug.apk` |
| 发布 APK | `app/build/outputs/apk/release/app-release.apk` |
| 单元测试报告 | `app/build/reports/tests/testDebugUnitTest/index.html`、`app/build/reports/tests/testReleaseUnitTest/index.html` |
| Lint 报告 | `app/build/reports/lint-results-debug.html`、`app/build/reports/lint-results-release.html` |

在相互独立的 Android 测试环境用三档下载同一章节，对比保存大小与离线显示。暂停并继续任务，检查压缩档在队列和已下载章节中的显示。将含下载任务的完整备份导入独立测试环境，核对恢复后暂停任务的画质。

## 清理项目

先将要保留的安装包、日志和报告移出构建目录。已验签的本地试用包可保存在仓库根目录，APK 由 Git 忽略。日常清理可执行下面的任务，它会删除整个 `app/build/`，其中也包括手工放入的文件。

```powershell
.\gradlew.bat :app:clean
```

深度清理前先结束构建并关闭占用项目文件的 IDE。确认目录中仅有可重新生成的内容，再按需清理。下次构建可能需要更长时间。

| 仓库内的路径 | 处理方式 |
| --- | --- |
| `app/build/` | 含 APK、编译中间产物、测试与 Lint 报告。临时验证文件也应放在此目录下。 |
| `build/` | 根项目生成的报告，可按需清理。 |
| `.gradle/`、`.kotlin/` | 项目级缓存和会话文件，可重新生成。无需清理用户主目录下的全局缓存。 |
| `gradle/`、`gradlew`、`gradlew.bat` | 必须保留。注意 `gradle/` 没有前导点，包含 Wrapper 和依赖版本目录。 |
| `app/src/`、Gradle 脚本、`gradle.properties`、`.git/` | 保留源码、资源、构建配置和版本历史。 |
| `local.properties`、密钥库、签名配置、已归档的 `漫屿-*.apk` 和 `Manyu-*.apk` | 即使被 Git 忽略，也需要保留。不要提交本机配置或签名密钥。 |

以上操作只针对开发项目。手机上的缓存和离线下载请在应用中[分别管理](../README.md#离线下载与清理)。

## 发布检查

1. 在 [app/build.gradle.kts](../app/build.gradle.kts) 中递增 `versionCode` 和三段式 `versionName`，同步使用说明及更新记录，运行上面的构建和检查命令。
2. 用 SDK Build Tools 的 `aapt dump badging` 核对包名和版本，分别对上一版与新 APK 执行 `apksigner verify --print-certs`。应用 ID 和签名证书 SHA-256 必须与上一版一致。
3. 本地安装包可命名为 `漫屿-X.Y.Z.apk`。公开发布时只附上一个通用安装包，命名为 `Manyu-X.Y.Z.apk`，与应用更新器使用的文件名一致。用 `Get-FileHash -Algorithm SHA256` 记录文件摘要。将源码提交推送到 `main`，在同一提交创建 `vX.Y.Z` 标签。
4. 在 [Li-Ta/Manyu](https://github.com/Li-Ta/Manyu) 发布正式 GitHub Release，附上该 APK，设为最新正式版。核对远端分支、标签和发布目标指向相同提交。
5. 检查[最新正式版接口](https://api.github.com/repositories/1484192403/releases/latest)中的版本、附件名称、大小和下载地址。重新下载公开附件，比对本机和线上文件的 SHA-256。应用识别规则见 [AppUpdates.kt](../app/src/main/kotlin/io/manyu/reader/AppUpdates.kt)。
6. 在上一版的「个人中心 → 关于 → 检查更新」验证发现新版、下载与覆盖安装，安装后核对版本和已有数据。

**签名注意事项**　当前 Release 沿用原构建环境的 `debug` 签名配置，以保持已有安装的更新兼容性。新环境自动生成的同名密钥通常具有不同证书，不能直接用于更新已有安装。请妥善保管原签名密钥，勿将其上传到仓库或发布附件。
