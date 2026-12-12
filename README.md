# Vibetransfer Android

Vibetransfer 是一个 Android 文件传输客户端。可以保存 SFTP、FTP、FTPS、WebDAV 和 SMB 站点，浏览和管理远端文件，从系统文件选择器上传文件，以及下载到手机。

## 安装和使用

- 安装项目根目录 `dist/Vibetransfer-0.9.5-standard.apk`（网盘后端用 `-full.apk`）。需要 Android 8.0 或更新版本，支持 `arm64-v8a` 与 `x86_64`。应用 ID 为 `app.vibetransfer.android`，可和 FreeFTP 并排安装。
- 左上角菜单可打开导航侧边栏，直接返回主界面、切换已保存服务器，或进入传输队列和设置。系统返回键在文件浏览页逐级返回上级目录。
- 在站点页添加服务器。第一次连接 SFTP 时，请将界面上的 SHA-256 主机指纹和服务器提供的指纹核对。
- WebDAV 填写完整的 HTTP 或 HTTPS 地址，包含服务路径。Nextcloud 选择相应的服务器类型，可使用应用密码。下载续传需要服务器支持 HTTP Range。
- SMB 填写主机、端口（默认 445）、账号和密码。共享名称和域可选。共享留空且起始目录为 `/` 时列出主机共享，也可填写起始目录 `/Public/reports`。服务器禁止列举共享时可指定共享直连。例如 `smb://nas/Public/reports` 填主机 `nas`、共享 `Public`、起始目录 `/reports`。支持 SMB 2/3 用户名密码认证。
- WebDAV 和 SMB 都通过 rclone 浏览和传输，上传停止后从头重试。
- 进入站点后，从文件的操作菜单下载，或者点右下角的文件操作按钮上传。上传直接从系统文件选择器读取源文件并流式写入远端，不复制到应用临时目录。默认下载位置为 `Download/Vibetransfer`。可以在设置中选择其他目录。
- 站点页和文件浏览页都能打开传输队列。下载可暂停并在重开应用后继续。普通 rclone 上传可以停止并从头重试。
- 直连 OpenSSH 等支持对已有文件偏移写入的 SFTP 服务器时，可以为站点启用 **SFTP 上传续传**。若站点为 `rclone serve sftp --vfs-cache-mode off`，使用默认的普通上传。
- 失败任务显示错误，可以逐项移除，也可以在队列菜单批量清理。清理失败记录会释放这些任务的本地临时文件。若上传错误留下远端临时文件，失败详情会显示它的路径。

## 调整传输

- **设置 → 传输与队列**可设 1–64 个并发任务，默认 16 个，每任务独立的下载及上传限速、自动开始、失败时暂停排队、屏幕常亮和系统通知。限速填 0 表示不限速，下次开始或继续时生效。多任务并发会叠加各任务的带宽；大量小文件建议用 16–32 个并发。
- **文件浏览页**的工具栏可按名称、修改时间或大小升降序排列，切换列表／网格，以及显示或隐藏点号文件。目录始终排在文件前面。浏览选项会记住。
- **设置 → 外观**可分别设置文件夹和文件图标颜色，或切换主题。默认是黄色文件夹、带描边的白色通用文件图标。图片、视频、音频、PDF、压缩包和常见文档会按 MIME 或后缀显示不同图标。
- **编辑站点 → 高级选项**可调整连接超时、传输超时和 rclone 底层尝试次数。SFTP 还可以调分块大小、单文件在途请求数、并发读取、并发写入、FSTAT、符号链接，以及 SSHJ 写入窗口。FTP/FTPS 可调整 EPSV 和 MLSD。
- `rclone serve sftp --vfs-cache-mode off` 使用默认的 32 KiB 分块并关闭并发写入。调整只影响后续执行。已保存的站点和任务可以随 APK 覆盖升级保留。


## 从源码构建

Android 工程位于项目根目录。安装 JDK 21、Android SDK Platform 36 和 Build Tools 36.0.0。重新编译内置 rclone 需要 Linux x86-64、Go 1.26.4、Android NDK r29 和 Python 3。切换 ABI 时，用脚本构建对应二进制。

```bash
export ANDROID_HOME=/path/to/android-sdk
export RCLONE_ANDROID_NDK=/path/to/android-ndk-r29
./engine/build-android.sh arm64-v8a x86_64
./gradlew :app:assembleDebug :core:testDebugUnitTest
```

Go 模块下载慢时，可在构建引擎的命令前加 `GOPROXY=https://goproxy.cn,https://proxy.golang.org,direct`，仅对该次构建生效，保留 Go 模块校验。

构建网盘引擎对比包时，先执行 `export RCLONE_EDITION=standard` 或 `export RCLONE_EDITION=full`，再运行 `bash engine/build-android.sh arm64-v8a x86_64` 和 `./gradlew :app:assembleRelease`。两步沿用同一环境变量。标准版增加 Drive、OneDrive、Dropbox、MEGA 和 S3，完整版引入上游 backend/all。两者共用应用界面和包名，通过「添加站点 → 云存储」选择服务并按向导配置。Google Drive 必须填写自己的桌面应用 OAuth Client ID 和 Client Secret，缺少任一项将拒绝授权和连接。执行 `unset RCLONE_EDITION` 恢复原版构建。

Debug APK 位于 `app/build/outputs/apk/debug/`。`assembleRelease` 生成 release APK，发行时用同一把应用签名密钥签名。适配层在 `app/src/main/java/com/freeftp/app/engine/`，任务调度及断点处理在同级的 `transfer/`。

内置 rclone v1.76.1 和 SSHJ 0.40.0。rclone 构建注册了 SFTP、FTP/FTPS、WebDAV、SMB、本地后端以及各种云盘。后续可以独立升级引擎，或添加后端和站点配置。实现差异和后续验收见 [IMPLEMENTATION.md](IMPLEMENTATION.md)。
