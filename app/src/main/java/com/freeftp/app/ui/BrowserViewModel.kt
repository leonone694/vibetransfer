package com.freeftp.app.ui

import android.content.Context
import android.net.Uri
import com.freeftp.app.transfer.FolderUpload
import com.freeftp.app.transfer.scanFolder
import kotlinx.coroutines.ensureActive
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.freeftp.app.AppContainer
import com.freeftp.app.FileClipboard
import com.freeftp.app.engine.RcloneCopyMoveKind
import com.freeftp.app.engine.RcloneFileOperationProgress
import com.freeftp.app.engine.RcloneRemote
import com.freeftp.app.engine.copyMoveDestinationProblem
import com.freeftp.app.engine.needsSftpCopyOptimization
import com.freeftp.app.engine.optimizeSftpForCopy
import com.freeftp.app.settings.AppSettings
import com.freeftp.app.settings.BrowserLayout
import com.freeftp.app.settings.BrowserSort
import com.freeftp.core.RemoteFileOrdering
import com.freeftp.core.RemoteFile
import com.freeftp.core.RemoteFileAlreadyExistsException
import com.freeftp.core.RemotePath
import com.freeftp.core.ServerProfile
import com.freeftp.core.CancellationSignal
import com.freeftp.core.TransferCancelledException
import com.freeftp.core.bulk.BulkTransferPolicy
import com.freeftp.core.bulk.RemoteTreeScan
import com.freeftp.core.bulk.ScannedFile
import com.freeftp.core.bulk.scanForDownload
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A bulk action waiting for the user to confirm it. */
data class PendingBulkAction(
    val kind: Kind,
    val fileCount: Int,
    val totalBytes: Long,
    val truncated: Boolean,
    val scan: RemoteTreeScan? = null,
    val entries: List<RemoteFile> = emptyList(),
) {
    enum class Kind { DOWNLOAD, DELETE }
}

data class BrowserState(
    val path: String = RemotePath.ROOT,
    val entries: List<RemoteFile> = emptyList(),
    val hiddenCount: Int = 0,
    val loading: Boolean = false,
    val busyMessage: String? = null,
    val error: String? = null,
    val notice: String? = null,
    val serverName: String = "",
    val startPath: String = RemotePath.ROOT,
    val browsesSmbShares: Boolean = false,
    val sessionEnded: Boolean = false,
    /** Remote paths of the selected entries; non-empty means selection mode is on. */
    val selected: Set<String> = emptySet(),
    val pendingBulk: PendingBulkAction? = null,
    val folderUpload: FolderUpload? = null,
    val details: RemoteEntryDetails? = null,
    val selectionSummary: SelectionSizeSummary? = null,
    val copyMoveProgress: CopyMoveProgressState? = null,
) {
    val showingShares get() = browsesSmbShares && path == RemotePath.ROOT
    val selectionMode: Boolean get() = selected.isNotEmpty()
    val selectedEntries: List<RemoteFile> get() = entries.filter { it.path in selected }
}

class BrowserViewModel(private val container: AppContainer) : ViewModel() {

    private val connectionId = container.session.connectionId
    private val profile = container.session.profile.value

    private val _state = MutableStateFlow(BrowserState())
    val state: StateFlow<BrowserState> = _state.asStateFlow()

    val transfers = container.session.transfers
    val preferences = container.settings.settings
    val clipboard = container.clipboard.state
    private var directoryEntries = emptyList<RemoteFile>()
    private var pendingLoad: Job? = null
    private var activePasteCancel: CancellationSignal? = null

    init {
        if (profile == null) {
            // Android restored the browser screen but the process (and with it the
            // connection) was killed in between; there is nothing to browse.
            _state.value = _state.value.copy(sessionEnded = true)
        } else {
            _state.value = _state.value.copy(
                serverName = profile.name,
                browsesSmbShares = profile.browsesSmbShares,
                path = profile.initialPath,
                startPath = profile.initialPath,
            )
            refresh()
        }
    }

    fun refresh() = load(_state.value.path)

    fun open(entry: RemoteFile) {
        if (entry.isDirectory) load(entry.path)
    }

    fun navigateUp() {
        val current = _state.value.path
        if (current != RemotePath.ROOT) load(RemotePath.parent(current))
    }

    fun setSort(sort: BrowserSort) {
        container.settings.update { it.copy(browserSort = sort) }
        _state.value = visibleEntries(_state.value, preferences.value)
    }

    fun toggleDotfiles() {
        container.settings.update { it.copy(showDotfiles = !it.showDotfiles) }
        _state.value = visibleEntries(_state.value, preferences.value)
    }

    fun toggleLayout() = container.settings.update {
        it.copy(browserLayout = if (it.browserLayout == BrowserLayout.LIST) BrowserLayout.GRID else BrowserLayout.LIST)
    }

    private fun load(path: String) {
        pendingLoad?.cancel()
        _state.value = _state.value.copy(
            loading = true,
            error = null,
            selected = emptySet(),
            details = null,
            selectionSummary = null,
        )
        pendingLoad = viewModelScope.launch {
            try {
                directoryEntries = withContext(Dispatchers.IO) { container.session.withClient(connectionId) { it.list(path) } }
                _state.value = visibleEntries(_state.value.copy(path = path, loading = false), preferences.value)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = _state.value.copy(loading = false, error = e.message ?: "无法打开 $path")
            }
        }
    }

    private fun visibleEntries(state: BrowserState, settings: AppSettings): BrowserState {
        val entries = if (settings.showDotfiles) directoryEntries else directoryEntries.filterNot { it.name.startsWith('.') }
        val foldersFirst = compareByDescending<RemoteFile> { it.isDirectory }
        val order = when (settings.browserSort) {
            BrowserSort.NAME -> RemoteFileOrdering
            BrowserSort.NAME_DESCENDING -> foldersFirst.thenBy(String.CASE_INSENSITIVE_ORDER.reversed()) { it.name }
                .thenByDescending { it.name }
            BrowserSort.MODIFIED -> foldersFirst.thenByDescending { it.modifiedEpochMillis ?: Long.MIN_VALUE }
                .then(RemoteFileOrdering)
            BrowserSort.MODIFIED_ASCENDING -> foldersFirst.thenBy { it.modifiedEpochMillis ?: Long.MAX_VALUE }
                .then(RemoteFileOrdering)
            BrowserSort.SIZE -> foldersFirst.thenByDescending { if (it.isDirectory) 0 else it.size }
                .then(RemoteFileOrdering)
            BrowserSort.SIZE_ASCENDING -> foldersFirst.thenBy { if (it.isDirectory) 0 else it.size }
                .then(RemoteFileOrdering)
        }
        val selected = if (state.selected.isEmpty() || settings.showDotfiles) state.selected else {
            state.selected.intersect(entries.map { it.path }.toSet())
        }
        return state.copy(entries = entries.sortedWith(order), hiddenCount = directoryEntries.size - entries.size, selected = selected)
    }

    // ---------------------------------------------------------------- selection

    fun toggleSelection(entry: RemoteFile) {
        val selected = _state.value.selected
        _state.value = _state.value.copy(
            selected = if (entry.path in selected) selected - entry.path else selected + entry.path,
            selectionSummary = null,
        )
    }

    fun selectAll() {
        _state.value = _state.value.copy(
            selected = _state.value.entries.map { it.path }.toSet(),
            selectionSummary = null,
        )
    }

    fun clearSelection() {
        _state.value = _state.value.copy(selected = emptySet(), selectionSummary = null)
    }

    /** Reads fresh metadata and, for a folder, recursively counts its contents. */
    fun viewDetails(entry: RemoteFile) {
        _state.value = _state.value.copy(busyMessage = "正在读取详细信息…", error = null)
        viewModelScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    container.session.withClient(connectionId) { client ->
                        val current = client.stat(entry.path)
                        val scan = if (current.isDirectory) {
                            client.scanForDownload(current.path, client.list(current.path))
                        } else {
                            null
                        }
                        RemoteEntryDetails(current, scan)
                    }
                }
            }
                .onSuccess { details ->
                    _state.value = _state.value.copy(busyMessage = null, details = details)
                }
                .onFailure {
                    _state.value = _state.value.copy(
                        busyMessage = null,
                        error = it.message ?: "无法读取详细信息",
                    )
                }
        }
    }

    fun dismissDetails() {
        _state.value = _state.value.copy(details = null)
    }

    /** Recursively totals everything in the current selection without touching the transfer queue. */
    fun viewSelectionSize() {
        val entries = _state.value.selectedEntries
        if (entries.isEmpty()) return
        val base = _state.value.path
        _state.value = _state.value.copy(busyMessage = "正在统计所选内容…", error = null)
        viewModelScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    container.session.withClient(connectionId) { client ->
                        client.scanForDownload(base, entries)
                    }
                }
            }
                .onSuccess { scan ->
                    _state.value = _state.value.copy(
                        busyMessage = null,
                        selectionSummary = SelectionSizeSummary(entries.size, scan),
                    )
                }
                .onFailure {
                    _state.value = _state.value.copy(
                        busyMessage = null,
                        error = it.message ?: "无法统计所选内容大小",
                    )
                }
        }
    }

    fun dismissSelectionSummary() {
        _state.value = _state.value.copy(selectionSummary = null)
    }

    // ---------------------------------------------------------------- copy / move

    fun copy(entry: RemoteFile) = stageForPaste(RcloneCopyMoveKind.COPY, listOf(entry))

    fun move(entry: RemoteFile) = stageForPaste(RcloneCopyMoveKind.MOVE, listOf(entry))

    fun copySelected() = stageForPaste(RcloneCopyMoveKind.COPY, _state.value.selectedEntries)

    fun moveSelected() = stageForPaste(RcloneCopyMoveKind.MOVE, _state.value.selectedEntries)

    private fun stageForPaste(kind: RcloneCopyMoveKind, entries: List<RemoteFile>) {
        if (entries.isEmpty()) return
        val source = profile ?: return
        container.clipboard.put(
            FileClipboard(
                sourceProfileId = source.id,
                sourceProfileName = source.name,
                kind = kind,
                entries = entries.toList(),
            )
        )
        _state.value = _state.value.copy(
            selected = emptySet(),
            selectionSummary = null,
            notice = "待粘贴：${entries.size} 项",
        )
    }

    fun paste() {
        val item = container.clipboard.current ?: return
        val destinationProfile = profile ?: return
        if (_state.value.copyMoveProgress?.finished == false) return
        val sourceProfile = container.profiles.find(item.sourceProfileId)
        if (sourceProfile == null) {
            _state.value = _state.value.copy(error = "源站点不存在")
            return
        }
        val destination = _state.value.path
        val crossServer = sourceProfile.id != destinationProfile.id
        if (!crossServer) {
            copyMoveDestinationProblem(item.entries, destination)?.let { problem ->
                _state.value = _state.value.copy(error = problem)
                return
            }
        }

        val cancellation = CancellationSignal()
        activePasteCancel = cancellation
        _state.value = _state.value.copy(
            selectionSummary = null,
            copyMoveProgress = CopyMoveProgressState(
                kind = item.kind,
                destination = if (crossServer) "${destinationProfile.name} · $destination" else destination,
                totalEntries = item.entries.size,
                currentEntry = item.entries.first().name,
            ),
        )

        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    cancellation.throwIfCancelled()
                    if (crossServer) {
                        checkDestinationTargets(item.entries, destination, cancellation)
                        pasteAcrossServers(sourceProfile, destinationProfile, item, destination, cancellation)
                    } else {
                        pasteOnSameServer(destinationProfile, item, destination, cancellation)
                    }
                }
                _state.update { current ->
                    val active = current.copyMoveProgress ?: return@update current
                    current.copy(
                        copyMoveProgress = active.copy(
                            completedBytes = maxOf(active.completedBytes, active.totalBytes),
                            completedEntries = active.totalEntries,
                            currentEntry = null,
                            speedBytesPerSecond = 0L,
                            etaSeconds = 0L,
                            finished = true,
                            succeeded = true,
                            error = null,
                        ),
                    )
                }
                container.clipboard.clear()
                load(_state.value.path)
            } catch (e: TransferCancelledException) {
                _state.update { current ->
                    val active = current.copyMoveProgress ?: return@update current
                    current.copy(
                        copyMoveProgress = active.copy(
                            finished = true,
                            succeeded = false,
                            cancelled = true,
                            cancelling = false,
                            speedBytesPerSecond = 0L,
                            etaSeconds = 0L,
                            error = null,
                        ),
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { current ->
                    val active = current.copyMoveProgress ?: return@update current
                    current.copy(
                        copyMoveProgress = active.copy(
                            finished = true,
                            succeeded = false,
                            cancelling = false,
                            speedBytesPerSecond = 0L,
                            etaSeconds = 0L,
                            error = e.message?.take(1000) ?: "复制或移动失败",
                        ),
                    )
                }
            } finally {
                if (activePasteCancel === cancellation) activePasteCancel = null
            }
        }
    }

    private suspend fun checkDestinationTargets(
        entries: List<RemoteFile>,
        destination: String,
        cancellation: CancellationSignal,
    ) {
        container.session.withClient(connectionId) { client ->
            cancellation.throwIfCancelled()
            for (entry in entries) {
                val target = RemotePath.join(destination, entry.name)
                if (client.exists(target)) throw RemoteFileAlreadyExistsException(target)
            }
        }
    }

    private suspend fun pasteAcrossServers(
        sourceProfile: ServerProfile,
        destinationProfile: ServerProfile,
        item: FileClipboard,
        destination: String,
        cancellation: CancellationSignal,
    ) {
        fun run(optimizeSftp: Boolean, allowExistingTarget: Boolean) {
            cancellation.throwIfCancelled()
            container.rclone.pairedControl(
                source = sourceProfile,
                destination = destinationProfile,
                optimizeDestinationSftpWrites = optimizeSftp,
            ).use { pair ->
                pair.copyOrMove(
                    entries = item.entries,
                    destinationPath = destination,
                    kind = item.kind,
                    onProgress = ::updatePasteProgress,
                    cancellation = cancellation,
                    allowExistingTarget = allowExistingTarget,
                )
            }
        }

        if (!needsSftpCopyOptimization(destinationProfile)) {
            run(optimizeSftp = false, allowExistingTarget = false)
            return
        }
        try {
            run(optimizeSftp = true, allowExistingTarget = false)
        } catch (e: TransferCancelledException) {
            throw e
        } catch (e: RemoteFileAlreadyExistsException) {
            throw e
        } catch (e: Exception) {
            cancellation.throwIfCancelled()
            // A few SFTP servers reject out-of-order writes. Resume with the profile's
            // compatibility setting instead of making the fast path unusable there.
            run(optimizeSftp = false, allowExistingTarget = true)
        }
    }

    private suspend fun pasteOnSameServer(
        profile: ServerProfile,
        item: FileClipboard,
        destination: String,
        cancellation: CancellationSignal,
    ) {
        if (item.kind != RcloneCopyMoveKind.COPY || !needsSftpCopyOptimization(profile)) {
            runBrowsedPaste(item, destination, cancellation, allowExistingTarget = false)
            return
        }
        try {
            val fastProfile = optimizeSftpForCopy(profile)
            RcloneRemote(fastProfile, container.rclone, serveFiles = false).use { remote ->
                remote.copyOrMove(
                    entries = item.entries,
                    destination = destination,
                    kind = item.kind,
                    onProgress = ::updatePasteProgress,
                    cancellation = cancellation,
                )
            }
        } catch (e: TransferCancelledException) {
            throw e
        } catch (e: RemoteFileAlreadyExistsException) {
            throw e
        } catch (e: Exception) {
            cancellation.throwIfCancelled()
            runBrowsedPaste(item, destination, cancellation, allowExistingTarget = true)
        }
    }

    private suspend fun runBrowsedPaste(
        item: FileClipboard,
        destination: String,
        cancellation: CancellationSignal,
        allowExistingTarget: Boolean,
    ) {
        container.session.withClient(connectionId) { client ->
            val remote = client as? RcloneRemote ?: error("当前连接不支持 rclone 文件操作")
            remote.copyOrMove(
                entries = item.entries,
                destination = destination,
                kind = item.kind,
                onProgress = ::updatePasteProgress,
                cancellation = cancellation,
                allowExistingTarget = allowExistingTarget,
            )
        }
    }

    private fun updatePasteProgress(progress: RcloneFileOperationProgress) {
        _state.update { current ->
            val active = current.copyMoveProgress ?: return@update current
            current.copy(
                copyMoveProgress = active.copy(
                    completedBytes = maxOf(active.completedBytes, progress.completedBytes),
                    totalBytes = maxOf(active.totalBytes, progress.totalBytes, progress.completedBytes),
                    completedEntries = maxOf(active.completedEntries, progress.completedEntries),
                    currentEntry = progress.currentEntry ?: active.currentEntry,
                    speedBytesPerSecond = progress.speedBytesPerSecond,
                    etaSeconds = progress.etaSeconds,
                ),
            )
        }
    }

    fun cancelPaste() {
        val cancellation = activePasteCancel ?: return
        val active = _state.value.copyMoveProgress ?: return
        if (active.finished || active.cancelling) return
        _state.update { current ->
            current.copy(
                copyMoveProgress = current.copyMoveProgress?.copy(cancelling = true),
            )
        }
        cancellation.cancel()
    }

    fun dismissCopyMoveProgress() {
        if (_state.value.copyMoveProgress?.finished == true) {
            _state.value = _state.value.copy(copyMoveProgress = null)
        }
    }

    // ---------------------------------------------------------------- bulk actions

    /** Downloads the selection, folders included, asking first when it is a lot. */
    fun downloadSelected() = prepareDownload(_state.value.selectedEntries)

    /** Downloads everything in the folder on screen. */
    fun downloadAll() = prepareDownload(_state.value.entries)

    private fun prepareDownload(entries: List<RemoteFile>) {
        if (entries.isEmpty()) return
        val base = _state.value.path
        _state.value = _state.value.copy(busyMessage = "Working out what to download…", error = null)
        viewModelScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    container.session.withClient(connectionId) { it.scanForDownload(base, entries) }
                }
            }
                .onSuccess { scan ->
                    _state.value = _state.value.copy(busyMessage = null)
                    when {
                        scan.fileCount == 0 -> _state.value =
                            _state.value.copy(notice = "Nothing to download — no files in there")

                        BulkTransferPolicy.needsConfirmation(scan) -> _state.value =
                            _state.value.copy(
                                pendingBulk = PendingBulkAction(
                                    kind = PendingBulkAction.Kind.DOWNLOAD,
                                    fileCount = scan.fileCount,
                                    totalBytes = scan.totalBytes,
                                    truncated = scan.truncated,
                                    scan = scan,
                                )
                            )

                        else -> enqueue(scan.files)
                    }
                }
                .onFailure {
                    _state.value = _state.value.copy(
                        busyMessage = null,
                        error = it.message ?: "Could not read that folder",
                    )
                }
        }
    }

    /** Deleting is always confirmed: there is no undo on a remote server. */
    fun deleteSelected() {
        val entries = _state.value.selectedEntries
        if (entries.isEmpty()) return
        _state.value = _state.value.copy(
            pendingBulk = PendingBulkAction(
                kind = PendingBulkAction.Kind.DELETE,
                fileCount = entries.size,
                totalBytes = entries.sumOf { it.size },
                truncated = false,
                entries = entries,
            )
        )
    }

    fun confirmBulk() {
        val pending = _state.value.pendingBulk ?: return
        _state.value = _state.value.copy(pendingBulk = null)
        when (pending.kind) {
            PendingBulkAction.Kind.DOWNLOAD -> pending.scan?.let { enqueue(it.files) }
            PendingBulkAction.Kind.DELETE -> deleteNow(pending.entries)
        }
    }

    fun dismissBulk() {
        _state.value = _state.value.copy(pendingBulk = null)
    }

    private fun enqueue(files: List<ScannedFile>) {
        val profile = profile ?: return
        transfers.download(profile, files.map { it.remotePath to it.relativePath })
        _state.value = _state.value.copy(
            selected = emptySet(),
            notice = if (files.size == 1) {
                "已添加 ${files.single().relativePath} 到传输队列"
            } else {
                "已添加 ${files.size} 个下载任务"
            },
        )
    }

    private fun deleteNow(entries: List<RemoteFile>) {
        _state.value = _state.value.copy(busyMessage = "Deleting…", error = null)
        viewModelScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    container.session.withClient(connectionId) { client ->
                        entries.forEach { client.deleteRecursively(it.path) }
                    }
                }
            }
                .onSuccess {
                    _state.value = _state.value.copy(
                        busyMessage = null,
                        selected = emptySet(),
                        notice = "Deleted ${entries.size} item${if (entries.size == 1) "" else "s"}",
                    )
                    refresh()
                }
                .onFailure {
                    _state.value = _state.value.copy(
                        busyMessage = null,
                        error = it.message ?: "Could not delete",
                    )
                }
        }
    }

    // ---------------------------------------------------------------- single-item actions

    fun createDirectory(name: String) = mutate("Created $name") {
        container.session.withClient(connectionId) { client ->
            client.makeDirectory(RemotePath.join(_state.value.path, name))
        }
    }

    fun rename(entry: RemoteFile, newName: String) = mutate("Renamed to $newName") {
        container.session.withClient(connectionId) { client ->
            client.rename(entry.path, RemotePath.join(RemotePath.parent(entry.path), newName))
        }
    }

    fun delete(entry: RemoteFile) = mutate("Deleted ${entry.name}") {
        container.session.withClient(connectionId) { it.deleteRecursively(entry.path) }
    }

    /** Downloads one entry; a folder goes through the same scan-and-confirm path. */
    fun download(entry: RemoteFile) {
        if (entry.isDirectory) {
            prepareDownload(listOf(entry))
            return
        }
        val profile = profile ?: return
        transfers.download(profile, listOf(entry.path to entry.name))
        _state.value = _state.value.copy(notice = "已添加 ${entry.name} 到传输队列")
    }

    fun chooseFolder(context: Context, uri: Uri) {
        val folder = state.value.path
        val resolver = context.contentResolver
        folderOperation("正在扫描文件夹…") {
            val plan = withContext(Dispatchers.IO) { scanFolder(resolver, uri, folder) }
            _state.value = state.value.copy(folderUpload = plan)
        }
    }

    fun dismissFolder() {
        _state.value = state.value.copy(folderUpload = null)
    }

    fun confirmFolder() {
        val plan = state.value.folderUpload ?: return
        val site = profile ?: return
        dismissFolder()
        folderOperation("正在创建远端目录…") {
            withContext(Dispatchers.IO) {
                container.session.withClient(connectionId) { client ->
                    for (path in plan.directories) {
                        ensureActive()
                        client.makeDirectories(path)
                    }
                }
            }
            transfers.uploadFolder(site, plan)
            refresh()
        }
    }

    private fun folderOperation(message: String, action: suspend () -> Unit) {
        viewModelScope.launch {
            _state.value = state.value.copy(busyMessage = message, error = null)
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = state.value.copy(error = e.message ?: "文件夹读取或创建失败")
            } finally {
                _state.value = state.value.copy(busyMessage = null)
            }
        }
    }

    fun upload(context: Context, uri: Uri) {
        val profile = profile ?: return
        val folder = _state.value.path
        viewModelScope.launch {
            runCatching { withContext(Dispatchers.IO) { displayName(context, uri) } }
                .onSuccess { name ->
                    if (name.isBlank() || name == "." || name == ".." || '/' in name || '\u0000' in name) {
                        _state.value = _state.value.copy(error = "所选文件的名称无效")
                    } else {
                        transfers.upload(profile, uri, RemotePath.join(folder, name))
                        _state.value = _state.value.copy(notice = "已添加 $name 到传输队列")
                    }
                }
                .onFailure { _state.value = _state.value.copy(error = it.message) }
        }
    }

    /**
     * Saves the folder currently on screen as this server's start folder, so the next
     * connection opens straight into it.
     */
    fun useCurrentFolderAsStart() {
        val profile = profile ?: return
        val path = _state.value.path
        viewModelScope.launch {
            runCatching {
                val updated = profile.copy(initialPath = path)
                withContext(Dispatchers.IO) { container.profiles.save(updated) }
                container.session.updateProfile(updated)
            }
                .onSuccess {
                    _state.value = _state.value.copy(
                        startPath = path,
                        notice = "${profile.name} will now open at $path",
                    )
                }
                .onFailure {
                    _state.value = _state.value.copy(
                        error = it.message ?: "Could not save the start folder",
                    )
                }
        }
    }

    fun disconnect() {
        viewModelScope.launch { container.session.disconnect(connectionId) }
    }

    fun dismissError() {
        _state.value = _state.value.copy(error = null)
    }

    fun dismissNotice() {
        _state.value = _state.value.copy(notice = null)
    }

    private fun mutate(success: String, action: suspend () -> Unit) {
        _state.value = _state.value.copy(loading = true, error = null)
        viewModelScope.launch {
            runCatching { withContext(Dispatchers.IO) { action() } }
                .onSuccess {
                    _state.value = _state.value.copy(notice = success)
                    load(_state.value.path)
                }
                .onFailure {
                    _state.value = _state.value.copy(loading = false, error = it.message ?: "Failed")
                }
        }
    }

    private fun displayName(context: Context, uri: Uri): String {
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val index = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
            if (index >= 0 && cursor.moveToFirst()) {
                cursor.getString(index)?.takeIf { it.isNotBlank() }?.let { return it }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "upload.bin"
    }

    class Factory(private val container: AppContainer) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = BrowserViewModel(container) as T
    }
}
