package com.freeftp.app.transfer

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract as Docs
import android.provider.DocumentsContract.Document
import com.freeftp.core.RemotePath
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

data class FolderUpload(val tree: Uri, val directories: List<String>, val files: List<Pair<String, Uri>>)

private fun child(parent: String, name: String?): String {
    require(!name.isNullOrBlank() && name != "." && name != ".." &&
        name.none { it == '/' || it == '\\' || it.isISOControl() }) { "文件夹中有不支持的名称：$name" }
    return RemotePath.join(parent, name)
}

suspend fun scanFolder(resolver: ContentResolver, tree: Uri, parent: String): FolderUpload {
    val root = Docs.getTreeDocumentId(tree)
    val name = resolver.query(Docs.buildDocumentUriUsingTree(tree, root),
        arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)?.use {
        check(it.moveToFirst()) { "无法读取文件夹" }
        it.getString(0)
    }
    val directories = mutableListOf(child(parent, name))
    val ids = mutableListOf(root)
    val seen = hashSetOf(root)
    val files = mutableListOf<Pair<String, Uri>>()
    val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE)
    var index = 0
    while (index < ids.size) {
        currentCoroutineContext().ensureActive()
        val uri = Docs.buildChildDocumentsUriUsingTree(tree, ids[index])
        val path = directories[index++]
        val names = hashSetOf<String>()
        val cursor = resolver.query(uri, columns, null, null, null) ?: error("无法读取 $path")
        cursor.use {
            while (it.moveToNext()) {
                currentCoroutineContext().ensureActive()
                val id = it.getString(0)
                val target = child(path, it.getString(1))
                check(names.add(target)) { "存在同名项目：$target" }
                if (it.getString(2) == Document.MIME_TYPE_DIR) {
                    check(seen.add(id)) { "发现重复目录：$target" }
                    ids.add(id)
                    directories.add(target)
                } else files.add(target to Docs.buildDocumentUriUsingTree(tree, id))
            }
            check(!it.extras.getBoolean(Docs.EXTRA_LOADING) && !it.extras.containsKey(Docs.EXTRA_ERROR)) {
                "目录未完整加载，请稍后重试：$path"
            }
        }
    }
    return FolderUpload(tree, directories, files)
}
