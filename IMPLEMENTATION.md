# Vibetransfer Android 实施方案

## 0.5.0 导航侧边栏

- 所有页面的普通左上角导航入口统一打开侧边栏。提供主界面、传输队列、设置、已保存服务器和添加服务器入口，显示当前连接。文件多选时左侧按钮用于退出选择。系统返回键先关闭已打开的侧栏，文件浏览时继续逐级返回目录。
- 侧栏由应用级连接 ViewModel 共用站点列表、连接状态、失败提示和 SSH 指纹确认。进入页面或打开侧栏时刷新站点列表。选择当前服务器会返回现有浏览页并保留目录，回主界面后再次进入从站点起始目录打开。
- 成功读取新站点起始目录后替换浏览连接，导航栈清除旧浏览页与预览页。连接失败保留原连接。浏览操作和断开请求绑定连接编号，传输任务绑定创建时的站点，避免切换期间的旧操作作用于其他服务器。


签名 APK 已在 Android 16 模拟器覆盖安装。验证了侧栏关闭与系统目录返回、当前站点保留目录、WebDAV／SMB／SFTP 切换、连接失败后的原站点刷新、SSH 指纹取消和确认、预览页切站、主界面与设置导航。12 MiB WebDAV 下载继续后切换服务器，成品 SHA-256 一致。核心测试 295 项通过，3 项跳过。真实手机上的交互仍需验收。

## 0.4.0 文件浏览

- 排序、点号文件显隐和列表／网格切换放在文件浏览页，更新已经读到的文件列表。目录优先，同一排序下按名称稳定排列。隐藏点号文件会清除这些文件的选中状态。文件操作与长按多选适用于两种视图。
- 列表与方形网格共用文件图标和操作。优先识别 rclone 提供的具体 MIME 类型，用后缀处理缺失或通用类型。默认黄色文件夹、白色通用文件带轮廓。文件夹和文件颜色都可在设置中调整。浏览选项、视图及颜色使用现有应用设置存储，兼容 0.3.1 的排序和显隐设置。

签名 APK 已在 Android 16 模拟器覆盖安装。实测同目录排序、显隐、两种视图切换、网格目录导航及长按多选。自定义两种图标颜色后重新启动，视图与显隐设置均恢复。核心测试 295 项通过，3 项跳过。

## 0.3.1 透明启动器图标

应用直接使用由 `logo.png` 生成的带透明通道的各密度位图。0.3.0 的附加深色底层已移除。原图圆形内部的深色和渐变保留。已检查签名包内五种密度的图标均保留透明像素，并在 Android 16 模拟器覆盖安装后核对浅色应用详情的图标。启动器可根据系统主题自行添加外框。

## 0.3.0 WebDAV、SMB 与图标

- 使用项目根目录的 [logo.png](logo.png) 生成启动器图标，包含自适应图标、单色图标以及各密度位图资源。
- rclone 工具链独立注册 WebDAV 和 SMB 后端，复用认证的 RC 文件操作和普通上传。WebDAV 下载使用 `cat --offset`，SMB 下载使用同一引擎的认证回环 RC Range 流，避免某些服务器在 CLI 关闭 SMB 会话时卡住。WebDAV 站点保存带路径的 HTTP(S) 地址与服务类型，SMB 站点保存共享名与可选的域。共享名留空时从主机列出共享，指定时以该共享为根。两者的上传停止后从头重试。 [引擎入口](engine/main.go) · [站点配置映射](app/src/main/java/com/freeftp/app/engine/RcloneSite.kt)
- WebDAV 下载续传要求服务器提供有效的 HTTP Range 响应，遇到明确的范围读取错误时提供从头重试。SMB 站点使用 SMB 2/3 用户名密码认证。协议、地址、共享或域变化会使先前任务的站点绑定失效。

签名 APK 已在 Android 16 x86_64 模拟器覆盖安装，应用详情显示新图标。两种协议都通过目录浏览、128 KiB 上传和 12 MiB 下载及跨重启续传，成品与源文件一致。WebDAV 使用 rclone 服务端测试。SMB 使用本地 SMB2 测试服务，上传验收服务把缺失文件状态映射为客户端识别的 `STATUS_OBJECT_NAME_NOT_FOUND`。Windows 和实际 NAS 留待验证。核心测试 293 项通过，3 项跳过。

## 0.2.0 设置与队列

- 全局设置由 `AppSettingsStore` 持久化。调度器按并发数认领任务，同一主机与端口上的同一路径一次只运行一个任务。下载成品的发布也串行执行，确保同名文件可以保留各自的副本。每次认领按方向读取任务限速。rclone 使用原生带宽限制，SSHJ 按写块节奏限速。 [设置存储](app/src/main/java/com/freeftp/app/settings/AppSettings.kt) · [任务队列](app/src/main/java/com/freeftp/app/transfer/TransferQueue.kt)
- 自动开始关闭时，新增任务等用户手动启动。打开失败时暂停排队后，失败会让等待中的任务暂停，已运行的其他任务可以完成。手动暂停、重开恢复与全部继续复用同一队列。
- 站点高级配置和站点库一起保存。旧站点读取兼容默认值，SFTP 为 32 KiB、64 个 rclone 请求、32 个 SSHJ 在途写入，rclone 并发写入关闭。调整性能参数不会使旧任务的站点版本失效。更改地址、协议、端口、凭据或证书信任规则仍会更新版本。 [rclone 配置映射](app/src/main/java/com/freeftp/app/engine/RcloneProcess.kt)
- 0.2.0 使用与 0.1.0 相同的包名和签名。覆盖安装保留了站点和任务。Android 16 x86_64 模拟器上，关闭自动开始后，新任务等待手动启动。两项下载按各自 128 KiB/s 限速同时运行，实际显示约 127.5–127.7 KiB/s。暂停后解除限速并继续，48 MiB 成品 SHA-256 一致。普通上传限速验证了 256 KiB/s 设置和成品哈希。上传重名失败触发等待任务暂停。站点编辑中开启 FSTAT 并调整在途请求数后，重新连接并通过 32,769 字节下载复测。核心套件 290 项通过，3 项跳过。用户实际服务器和同机吞吐仍需验收。

## 0. 0.1.0 实施记录

应用工程与本文件位于 Vibetransfer 项目根目录。下文保留分阶段方案和上游参考。FreeFTP 参考仓库继续位于 `free-ftp/`。

- **构建**　SDK 36、Build Tools 36.0.0、最低 Android 8.0。构建脚本固定 Go 1.26.4、NDK r29 和 rclone v1.76.1，APK 包含 arm64 与 x86_64。应用 ID 为 `app.vibetransfer.android`。 [构建脚本](engine/build-android.sh) · [Gradle 配置](app/build.gradle.kts)
- **引擎和认证**　rclone 进程通过认证的随机回环端口提供 RC。进程从环境读取当前站点的配置。密码和私钥长期保存在应用的 Android Keystore 加密站点库。直连 SFTP 使用同一条已确认的主机公钥，rclone 走 `host_keys`，SSHJ 校验该公钥的指纹。App 被杀时，rclone 根据 stdin 的 EOF 退出。 [rclone 进程](app/src/main/java/com/freeftp/app/engine/RcloneProcess.kt) · [主机公钥](app/src/main/java/com/freeftp/app/engine/SshHostKeys.kt)
- **传输状态**　首版使用 Android `AtomicFile` 保存队列、站点版本和断点，使用串行调度器和 `dataSync` 前台服务。0.1.0 上的进程恢复由用户在队列中触发。全局和逐任务控制共用同一个队列。 [任务队列](app/src/main/java/com/freeftp/app/transfer/TransferQueue.kt) · [前台服务](app/src/main/java/com/freeftp/app/transfer/TransferService.kt)
- **文件保存**　下载先写应用私有工作文件，校验后发布到 MediaStore、应用文件夹或 SAF 目录。首版下载重名时保留两个文件，上传重名时报错。SAF 上传源先复制到固定的私有工作文件，可在重开应用后继续。 [传输执行器](app/src/main/java/com/freeftp/app/transfer/TransferRunner.kt) · [文件保存](app/src/main/java/com/freeftp/app/storage/DownloadPublisher.kt)
- **适配范围**　SSHJ 仅用于启用了上传续传的直连 SFTP 站点。写入使用有界请求窗口，定期等待确认后保存进度。常规上传由 rclone 先写远端临时名，成功后提交到目标。通用 remote 配置、Room、UIDT 与真实手机吞吐对照属于后续阶段。


### 0.1.0 验收

- 签名 Release APK 已在 Android 16 x86_64 模拟器安装，实际启动内置 rclone，并通过 SFTP 浏览与 32,769 字节文件下载复测。用 rclone v1.76.1 的 `off` 测试服务下载 32,769 字节与 48 MiB 文件，后者在 18,870,272 字节处暂停，强制关闭 App 后重开并继续。两个成品均与源文件 SHA-256 一致。
- 同一 `off` 测试服务上传 8 MiB 文件，SHA-256 一致。重复上传同名文件得到失败记录，经批量清理后四条成功记录与原有文件均保留。
- 使用 OpenSSH 直连站点的 SSHJ 路径上传 48 MiB 文件，暂停时远端临时文件与应用检查点均为 14,143,248 字节。强制关闭 App 后重开并继续，临时文件提交为正式文件，SHA-256 一致。
- 核心套件共 292 个用例，289 个通过，3 个跳过。Release 构建通过。用户原始服务器和同手机的 Rclone Manager 吞吐对照仍待验证。


## 1. 首版交付

从当前 FreeFTP 1.9.1（`f1d018f`）创建 Vibetransfer 分支。复用 Kotlin、Compose、站点管理和文件浏览界面。APK 内置 rclone，用户在同一个界面里浏览、选择本地目录、上传、下载和管理队列。

- **rclone** 负责站点浏览、文件操作、常规上传和下载。下载走 `cat --offset`，本地保留断点。
- **SSHJ** 负责直连 SFTP 的可续传上传。复用 FreeFTP 的认证和主机密钥校验，在适配器里加强临时文件、断点校验和提交。第一版复用已有的 SSHJ 依赖，兼容性测试通过后可以随上游升级。
- **Android 应用** 负责保存传输意图、显示逐任务进度、处理 Android 存储和后台运行、保留失败原因。传输页支持逐项操作、整队暂停与继续，以及清理成功和失败记录。所有操作从 App 发起。

首版验收覆盖普通 OpenSSH SFTP 和 `rclone serve sftp` 的 `off`、`writes` 两种模式。rclone remote 接口同时保留给 FTP/FTPS、WebDAV、S3 和其他后端。每新增一种后端，单独验收身份认证、文件操作和可用的传输能力。

## 2. 任务路由和界面行为

| 操作 / 站点 | 执行引擎 | 队列操作 |
| --- | --- | --- |
| 浏览、查属性、建目录、重命名、删除 | rclone RC | 使用当前站点的 rclone remote |
| 下载，且远端和本地目标满足续传条件 | rclone `cat --offset` | 暂停、继续、重试、取消 |
| 下载，源身份无法校验或者该远端不支持偏移读 | rclone `cat` 从零读取 | 停止、从头重试、取消 |
| 常规上传 | rclone RC `operations/copyfile` | 停止、从头重试、取消 |
| 可续传上传，直连 OpenSSH 或已验证支持续写的直连 SFTP | SSHJ | 暂停、继续、重试、取消 |
| `rclone serve sftp --vfs-cache-mode off` | 下载走 rclone 偏移读取，上传走 rclone 常规上传 | 下载暂停和继续，上传停止或从头重试 |

站点分成**应用管理的直连 SFTP**和**普通 rclone remote**。两类都能走 rclone。直连 SFTP 的两条路径使用同一个站点 ID、主机、端口、用户名、根路径和已确认的 SSH 主机公钥。对 `crypt`、`alias`、`union` 等 rclone remote，整个路径按 rclone 的语义处理。SSHJ 只接收应用管理的直连 SFTP 站点。

直连站点保存上传续传能力 `UNKNOWN`、`SUPPORTED` 或 `UNSUPPORTED`，并绑定到站点配置版本。未知能力按普通上传处理，站点可以显式启用续传上传并用测试目录验证。OpenSSH 名称和 SSH banner 只能作为提示。收到明确的偏移写或随机访问限制时，保留临时文件和失败原因，提供「从头重试」。连接中断、超时和鉴权失败按各自原因处理。修改站点地址、认证身份、根目录或主机密钥后，旧任务在校验站点版本前进入待处理状态。

入队时写入引擎、能力和目标快照。只有用户选择从头重试时，才允许重新选引擎。整队暂停会冻结待开始的任务、暂停支持续传的运行任务，并停止只能从头重试的运行任务。界面按单项状态显示下一步操作。

## 3. 代码落点

| 现有代码 | 实施位置 |
| --- | --- |
| [`SessionHolder`](free-ftp/app/src/main/java/com/freeftp/app/SessionHolder.kt) | 保留浏览会话和 UI 状态的入口，浏览交给 `RcloneClient`。传输调度提升到应用级组件，离开浏览页仍能传输 |
| [`RemoteClient`](free-ftp/core/src/main/java/com/freeftp/core/RemoteClient.kt) | 可以复用浏览模型和操作签名。单独定义传输入口，用能力表达某个引擎支持的操作，避免要求每个后端实现全部方法 |
| [`TransferManager`](free-ftp/core/src/main/java/com/freeftp/core/transfer/TransferManager.kt) | 将内存队列改为 Room 支撑的任务仓库和调度器。UI 继续订阅 `StateFlow` |
| [`SftpRemoteClient`](free-ftp/core/src/main/java/com/freeftp/core/sftp/SftpRemoteClient.kt) | 复用 SSHJ 连接、认证、主机密钥和文件属性逻辑。新增上传适配器，显式管理远端临时文件和已确认写入位置 |
| [`LocalTarget`](free-ftp/core/src/main/java/com/freeftp/core/transfer/LocalTarget.kt) 与 [Android 存储实现](free-ftp/app/src/main/java/com/freeftp/app/storage) | 区分可用于断点的工作文件与用户可见的最终目标。保留 SAF 和 MediaStore 的导入、导出能力 |
| [`TransfersScreen`](free-ftp/app/src/main/java/com/freeftp/app/ui/TransfersScreen.kt) | 按任务能力显示操作。增加逐项移除、清理成功和清理失败。保留失败详情和重试入口 |

首版组件边界保持小。`RcloneProcess` 管可执行文件和子进程；`RcloneClient` 管 RC 和二进制流；`SftpUploadAdapter` 管可续传上传；队列统一创建、调度和恢复任务。引擎返回进度、结束结果与错误，由队列决定状态变更。Room 是任务状态的持久来源。

## 4. rclone 随 APK 交付

1. **构建。** 原型复用桌面实验的 rclone `v1.76.1`。在构建脚本中固定源码版本、Go 工具链和 Android 构建参数。先编译 `arm64-v8a` 的 Android PIE 可执行文件并保留构建产物校验值。Gradle 把它放到对应 ABI 的 `jniLibs`，以 `librclone.so` 打包并启用安装时提取。运行时从 `applicationInfo.nativeLibraryDir` 取绝对路径，使用 `ProcessBuilder` 参数数组启动。通过 `version`、目录列表和实际数据流验证 APK，检查目标设备的 ABI 和页面大小兼容性。这个集成方式有 Round Sync 可参考。 [Round Sync 源码](https://github.com/newhinton/Round-Sync/blob/master/app/src/main/java/ca/pkay/rcloneexplorer/Rclone.java) · [Android 可执行文件限制](https://developer.android.com/about/versions/10/behavior-changes-10#execute-permission) · [16 KB 页面大小](https://developer.android.com/guide/practices/page-sizes)
2. **控制进程。** 应用级组件负责启动和回收 `rclone rcd`。使用应用私有配置路径，以 `--rc-addr 127.0.0.1:0 --log-level INFO` 启动并从日志读取实际端口，再调用 `core/version` 探活。每次启动生成独立的 RC 凭据，通过子进程环境中的 `RCLONE_RC_USER` 和 `RCLONE_RC_PASS` 传入。Android HTTP 客户端仅允许该 loopback 地址使用明文连接。凭据和配置内容留在应用私有目录或进程内，日志只保留脱敏后的错误。进程重启后重新探活，旧 RC 任务根据应用持久队列恢复。 [rclone rcd](https://rclone.org/commands/rclone_rcd/)
3. **站点凭据。** rclone 配置和私钥保存在应用私有目录。rclone 使用校验过的 `known_hosts_file`，SSHJ 使用由相同主机公钥建立的校验记录。首次连接展示 SHA-256 指纹，用户接受后再保存。两条路径遇到密钥变化都停止任务并报告。站点或私钥相关的详细命令行、密码和配置 JSON 从日志中剔除。 [rclone SFTP 主机密钥验证](https://rclone.org/sftp/#host-key-validation)
4. **独立升级。** rclone 源码版本及构建脚本与 Kotlin 适配器分开维护，升级时跑 RC 契约和数据完整性用例，由下一版 APK 携带新二进制。SSHJ 单独作为 Gradle 依赖升级。运行时使用 APK 已签名的版本。

### Android arm64 构建起点

从 rclone `v1.76.1` 的源码目录运行以下命令。`RCLONE_ANDROID_NDK` 指向已安装的 NDK。这里使用 Linux x86-64 构建机和 API 26 的编译器，匹配 App 的最低版本。以生成的 ELF 和设备验证确认兼容性，再把经验证的 Go 和 NDK 版本写进构建脚本。 [rclone 上游 Android 构建](https://github.com/rclone/rclone/blob/v1.76.1/.github/workflows/build.yml#L465)

```sh
GOOS=android GOARCH=arm64 CGO_ENABLED=1 \
  CC="$RCLONE_ANDROID_NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android26-clang" \
  go build -buildmode=pie -trimpath -tags 'android,noselfupdate' \
    -ldflags '-s -w -X github.com/rclone/rclone/fs.Version=v1.76.1' \
    -o build/librclone.so .
```

把产物放入 `app/src/main/jniLibs/arm64-v8a/`，设置 `jniLibs.useLegacyPackaging` 使其安装时提取，并通过 `keepDebugSymbols` 避免 AGP 再处理这个以 `.so` 命名的可执行文件。阶段 0 把命令封装到可重复执行的构建脚本，从 App 内记录 `version`、RC 可达性及退出状态。

### RC 契约

| 用途 | 方法 / 参数 |
| --- | --- |
| 站点配置 | `config/create`、`config/update`、`config/listremotes` |
| 列表、属性 | `operations/list`、`operations/stat`，传 `fs` 和 `remote`。界面的列表传 `opt.recurse=false` |
| 普通上传 | `operations/copyfile`，传 `srcFs`、`srcRemote`、`dstFs`、`dstRemote`，并设 `_async=true`、`_group=transfer/<任务 ID>/<尝试次数>` |
| 进度、结局 | `core/stats` 按 `group` 取进度，`job/status` 按 `jobid` 取结果，以 `finished` 和 `success` 判定成功 |
| 停止 | 调用 `job/stop` 后等待任务结束。停止与传输完成并发时，先确认最终结果，再更新队列 |
| 文件操作 | `operations/mkdir`、`operations/movefile`、`operations/deletefile`。目录删除或移动按对应后端实现单独验收 |

异步任务标识保存为 `executeId` 和 `jobid` 的组合。引擎重启后旧 `jobid` 只能用于审计。应用进程退出期间任务可能已经完成，恢复时先检查目标和已记录的提交信息，再决定是否重试。若上一个子进程可能仍在运行，先确认其已退出或接管其任务，再启动重试，保持单写入者约束。 [rclone RC](https://rclone.org/rc/)

## 5. 传输与断点一致性

### 持久队列

每个任务最少保存任务 ID、站点 ID 和配置版本、方向、引擎、源和目标定位符、源身份、临时文件、确认偏移、状态、最新错误和尝试次数。源身份优先用后端提供的稳定版本或内容哈希，SFTP 通常使用大小、修改时间和已传前缀尾部校验。文件偏移和大小统一用 64 位整数。

运行状态包含排队、执行、正在暂停或停止、已暂停、等待用户处理、提交中、完成、失败和取消。调度器原子认领任务。同资源的同一目标只允许一个任务写入，任务关闭流和文件句柄后再释放占用。进度可节流更新 UI。确认偏移持久化之前，下载先刷新本地文件，上传先等待 SSHJ 的写入应答。确认偏移表示应用可以据以校验并恢复的位置。

应用重启时检查上次的执行或提交记录。有可靠断点的任务恢复为可继续，其中本地文件长于持久检查点时，先截到检查点再续传。文件短于检查点、源身份变化或提交状态无法确认时，显示明确原因供用户选择。从队列清理终态记录只移除记录；清理未完成的临时文件是独立动作，按任务 ID 定位，避免误删正式文件。

### 下载

1. `operations/stat` 验证目标是单个文件，保存可用的源身份、大小和修改时间。为任务分配独占的本地临时文件。用户指定的 SAF/MediaStore 目标另存为待提交位置。
2. 用以下参数形态启动 rclone。标准输出只接收文件字节，标准错误单独读并限量留存。进度以本地成功写入的字节数为准。

   ```text
   librclone.so --config <app-private-config> cat --offset <offset> <remote:file>
   ```

3. 暂停时中止读取并结束对应子进程，刷新已写入的数据，将确认位置和暂停状态保存到数据库。继续时重新验证源身份。SFTP 元数据不足时，可用 `cat --offset` 和 `--count` 校验已下载尾部。源文件变化或远端无法按偏移读取时，从头重试。
4. 正常结束要同时满足子进程成功退出、已知大小匹配和执行中的源身份检查。然后进入提交状态。对可直接访问的同文件系统目录，用同目录临时文件重命名；对 SAF/MediaStore 用对应的文档或媒体接口提交。MediaStore 使用 pending 条目。SAF provider 的写入、重命名或替换能力由其接口决定，导出失败时保留已校验的临时文件供重试。

有文件路径的目标优先在同目录使用 `.part`，避免下载后额外复制。目标缺少稳定路径或可续写句柄时，使用应用私有工作文件。需要从私有工作文件导出时，在传输详情显示「正在保存」，并考虑临时文件和最终副本并存的磁盘占用。 [rclone cat](https://rclone.org/commands/rclone_cat/)

### 普通上传与可续传上传

**普通上传**通过 rclone `operations/copyfile` 执行。应用路径可直接传给 rclone。SAF 的 `content://` 源按需导入应用私有工作目录，再传本地路径。保留用户可选的文件冲突处理，并用 `job/status` 决定完成。停止后从零重试，界面按实际执行结果显示停止或完成。`off` 站点沿用单连接上传的默认配置，遇到服务端无法按序处理并发写入时，再对该站点试用 `disable_concurrent_writes`。 [rclone SFTP 参数](https://rclone.org/sftp/#advanced-options)

**可续传上传**在目标同一目录创建含任务 ID 的独占临时文件。首次使用 `WRITE | CREAT | EXCL` 创建；恢复时只用 `WRITE` 打开已验证的临时文件，从明确的偏移写入。SFTP 单包写入大小与 SSHJ 的未确认写请求上限分别配置。原型先按协商出的包容量扣除开销，每包最多 32 KiB，用 `RemoteFile.write(offset, ...)` 等待单包应答；测速后可以独立增大发送窗口。 [SSHJ `RemoteFile`](https://github.com/hierynomus/sshj/blob/v0.40.0/src/main/java/net/schmizz/sshj/sftp/RemoteFile.java)

恢复步骤固定为以下顺序。

1. 验证本地源和已接受的主机密钥，检查临时文件是本任务预期的路径和普通文件。对已确认前缀的尾部进行校验。
2. 以服务端实际文件长度为准，并与持久检查点核对。服务端多出的未确认尾部须逐字节比对本地相应范围后才能纳入断点。位置或数据不符时保留副本并报告，由用户选择从头重试。
3. 将本地源定位到验证后的偏移，从相同位置继续写。暂停时停止投递新块，等待已发请求确认并关闭句柄；若连接断开，下一次恢复重新检查临时文件。定期刷新写确认，避免发送进度提前充当可恢复进度。
4. 完成后验证文件大小，按可用的哈希能力或验收用例校验内容，再将临时文件重命名为最终文件。目标已存在时遵从既有冲突策略；提交前重新检查，使用后端正式支持的覆盖或不覆盖操作。无法验证一次中断后的提交结果时，保留任务和临时位置，避免再次覆盖目标。

## 6. Android 后台与实施顺序

**Vibetransfer 的构建基线用 SDK 36。** FreeFTP 1.9.1 上游的几个 AndroidX 依赖要求 `compileSdk 37`。在临时副本中，把 `app` 和 `core` 的 `compileSdk` 设为 36，并在 `gradle/libs.versions.toml` 采用下表版本后，`:app:assembleDebug` 已成功生成 APK。`targetSdk` 为 36，`minSdk` 为 26，Build Tools 用 36.0.0。阶段 0 在 Vibetransfer 分支落下这些版本。 [上游 Gradle 配置](free-ftp/app/build.gradle.kts) · [版本目录](free-ftp/gradle/libs.versions.toml)

| AndroidX 依赖 | SDK 36 构建验证版本 |
| --- | --- |
| Core KTX | `1.18.0` |
| Lifecycle | `2.10.0` |
| Navigation | `2.9.8` |
| Compose BOM | `2026.06.00` |

沿用项目当前 `minSdk 26`。Android 14 及以上的前台用户发起传输使用 UIDT `JobScheduler`，声明 `RUN_USER_INITIATED_JOBS`，在作业提交时设置网络要求，在 `JobService` 启动时发布传输通知。Android 13 及以下使用从可见界面启动的 `dataSync` 前台服务。活动、通知操作和系统停止回调使用同一套队列控制接口。系统终止、锁屏、断网和进程重建均走持久恢复路径。UI 离开浏览页后可继续查看通知和任务状态。 [Android UIDT](https://developer.android.com/develop/background-work/background-tasks/uidt) · [Android 前台服务](https://developer.android.com/develop/background-work/services/fgs)

| 阶段 | 交付 | 完成条件 |
| --- | --- | --- |
| 0. Android 引擎验证 | 在当前 FreeFTP 分支加最小 rclone 打包、独立 App ID 和启动诊断 | arm64 APK 可并排安装；在设备界面触发 `version`、RC 列表和 `cat` 读数据；后台退出可回收子进程 |
| 1. GUI 和主传输路径 | rclone 文件浏览、普通上传、可续传下载、持久队列、历史清理 | 用实际 `off` 上游下载此前失败的文件；暂停、恢复和 SHA-256 检查通过；与 Rclone Manager 对照测速 |
| 2. SFTP 可续传上传 | 接入 SSHJ 上传适配器及站点能力、冲突和提交处理 | OpenSSH 上中断后继续上传且哈希一致；`off` 模式给出从头重试并保持下载可续传 |
| 3. 回归与交付 | 整理 APK、依赖版本记录和测试结果 | 正常路径、断网、锁屏、系统终止、存储权限撤销和引擎重启均得到正确的任务状态 |

## 7. 验收清单

| 环境或场景 | 验收动作 | 预期结果 |
| --- | --- | --- |
| 实际 `rclone serve sftp --vfs-cache-mode off` | 下载原来在 FreeFTP 失败的文件，另测 32767、32768、32769、65537 字节和一个大文件 | 大小及 SHA-256 一致，下载结束后临时文件正确提交 |
| OpenSSH 真实文件系统 | 大文件上传和下载分别暂停，再杀掉 App 后重开，按任务继续 | 两个方向的恢复请求都从已验证偏移开始，成品哈希一致 |
| rclone `off` / `writes` | 对同一普通 SFTP 路径测试续写 | `off` 上传只支持从头重试；`writes` 通过服务端实际文件的续写用例。后端异步回写的测试同时检查最终存储上的文件 |
| 容错 | 下载或上传期间断网、锁屏、结束进程、更换原文件、清理缓存和撤销目录权限 | 任务保留明确状态及错误；数据不完整时保留为临时文件；可重新授权后导出或从头开始 |
| 进程竞争 | 快速暂停再继续、重复点击重试、两个任务投向同一目标、提交时结束 App | 只有一个写入者，已有正式文件遵从冲突策略，重建后能核对或报告提交结果 |
| 队列操作 | 制造认证失败或传输失败，然后清理记录 | 失败项可单独移除或批量清理，正在执行和暂停的任务仍可操作 |
| 性能 | 和 Rclone Manager 使用同一台手机、同一个服务端和文件、同一网络与保存位置，各做至少三次。分别记录完整下载平均速度、长文件稳定速度和中断后继续速度 | 用中位数和日志对比，同档吞吐为目标。如果差距可复现，分别测 rclone 到私有文件、保存到用户目录和可续传路径，定位瓶颈 |

### 已验证与待验证

- **桌面已验证**　rclone `v1.76.1` 的 `off` 服务端可以用 `cat --offset` 续读，拼接结果逐字节相同。另用 SSHJ 和 lftp 验证了服务端以 SFTP 打开已有临时文件、按偏移续写的行为，`off` 返回 `Illegal seek`，`writes` 保留已有前缀并正确写入后半段。回环测试的 32 KiB 边界文件通过 SHA-256 校验。还验证了 RC 随机回环端口、认证、列表、属性、异步复制、任务状态和按组统计。
- **实施中验证**　APK 内的 rclone 启动和后台生命周期、真实服务端原始故障、Android 存储性能和真实手机上的 Rclone Manager 对照结果。阶段 0 用已验证的 SDK 36 基线构建内置 rclone 的 APK，并记录 Go 和 NDK 版本。
