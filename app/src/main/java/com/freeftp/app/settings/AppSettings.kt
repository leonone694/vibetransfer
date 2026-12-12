package com.freeftp.app.settings

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class AppTheme(val label: String) {
    SYSTEM("跟随系统"), LIGHT("浅色"), DARK("深色"),
}

enum class BrowserSort(val label: String) {
    NAME("名称 A–Z"), NAME_DESCENDING("名称 Z–A"),
    MODIFIED("最新修改优先"), MODIFIED_ASCENDING("最早修改优先"),
    SIZE("最大文件优先"), SIZE_ASCENDING("最小文件优先"),
}

enum class BrowserLayout { LIST, GRID }

enum class FileIconColor(val label: String, val light: Long, val dark: Long = light) {
    YELLOW("黄色", 0xFFD69213, 0xFFFFC557),
    WHITE("白色", 0xFFFFFFFF, 0xFFF1F3F8),
    BLUE("蓝色", 0xFF3768C8, 0xFFA8BFFF),
    GREEN("绿色", 0xFF187755, 0xFF85D8B3),
    PURPLE("紫色", 0xFF7C42AF, 0xFFD6AEF6),
    ORANGE("橙色", 0xFFB65120, 0xFFFFAD7B),
    GRAY("灰色", 0xFF566176, 0xFFBBC4D5),
}

data class AppSettings(
    val parallelTasks: Int = 16,
    val downloadKiBPerSecond: Int = 0,
    val uploadKiBPerSecond: Int = 0,
    val startOnEnqueue: Boolean = true,
    val networkProxy: String = "",
    val holdQueueOnFailure: Boolean = false,
    val keepScreenOn: Boolean = false,
    val showDotfiles: Boolean = true,
    val browserSort: BrowserSort = BrowserSort.NAME,
    val browserLayout: BrowserLayout = BrowserLayout.LIST,
    val folderColor: FileIconColor = FileIconColor.YELLOW,
    val fileColor: FileIconColor = FileIconColor.WHITE,
    val theme: AppTheme = AppTheme.SYSTEM,
)

class AppSettingsStore(context: Context) {
    private val preferences = context.getSharedPreferences("app-settings", Context.MODE_PRIVATE)
    private val _settings = MutableStateFlow(
        AppSettings(
            parallelTasks = initialParallelTasks(),
            downloadKiBPerSecond = preferences.getInt("downloadKiBPerSecond", 0).coerceIn(0, MAX_RATE),
            uploadKiBPerSecond = preferences.getInt("uploadKiBPerSecond", 0).coerceIn(0, MAX_RATE),
            startOnEnqueue = preferences.getBoolean("startOnEnqueue", true),
            networkProxy = preferences.getString("networkProxy", "").orEmpty(),
            holdQueueOnFailure = preferences.getBoolean("holdQueueOnFailure", false),
            keepScreenOn = preferences.getBoolean("keepScreenOn", false),
            showDotfiles = preferences.getBoolean("showDotfiles", true),
            browserSort = BrowserSort.entries.firstOrNull { it.name == preferences.getString("browserSort", null) }
                ?: BrowserSort.NAME,
            browserLayout = BrowserLayout.entries.firstOrNull { it.name == preferences.getString("browserLayout", null) }
                ?: BrowserLayout.LIST,
            folderColor = readColor("folderColor", FileIconColor.YELLOW),
            fileColor = readColor("fileColor", FileIconColor.WHITE),
            theme = AppTheme.entries.firstOrNull { it.name == preferences.getString("theme", null) } ?: AppTheme.SYSTEM,
        ),
    )
    val settings = _settings.asStateFlow()
    val current get() = settings.value

    @Synchronized
    fun update(transform: (AppSettings) -> AppSettings) {
        val updated = transform(current)
        preferences.edit().apply {
            putInt("parallelTasks", updated.parallelTasks)
            putBoolean("parallelTasksMigrated", true)
            putInt("downloadKiBPerSecond", updated.downloadKiBPerSecond)
            putInt("uploadKiBPerSecond", updated.uploadKiBPerSecond)
            putBoolean("startOnEnqueue", updated.startOnEnqueue)
            putString("networkProxy", updated.networkProxy)
            putBoolean("holdQueueOnFailure", updated.holdQueueOnFailure)
            putBoolean("keepScreenOn", updated.keepScreenOn)
            putBoolean("showDotfiles", updated.showDotfiles)
            putString("browserSort", updated.browserSort.name)
            putString("browserLayout", updated.browserLayout.name)
            putString("folderColor", updated.folderColor.name)
            putString("fileColor", updated.fileColor.name)
            putString("theme", updated.theme.name)
        }.apply()
        _settings.value = updated
    }

    /**
     * Older releases defaulted to one transfer at a time. That made a directory of
     * thousands of small files look stalled, so bump that old default once without
     * touching a value the user has deliberately chosen since.
     */
    private fun initialParallelTasks(): Int {
        val stored = preferences.getInt("parallelTasks", 16).coerceIn(1, 64)
        if (preferences.getBoolean("parallelTasksMigrated", false)) return stored
        val migrated = if (stored == 1) 16 else stored
        preferences.edit()
            .putInt("parallelTasks", migrated)
            .putBoolean("parallelTasksMigrated", true)
            .apply()
        return migrated
    }

    private fun readColor(key: String, fallback: FileIconColor): FileIconColor {
        val value = preferences.getString(key, null)
        return FileIconColor.entries.firstOrNull { it.name == value } ?: fallback
    }

    companion object {
        const val MAX_RATE = 1_048_576
    }
}
