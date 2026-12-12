package com.freeftp.core

import java.util.Locale

enum class BrowserFileType {
    IMAGE, VIDEO, AUDIO, PDF, ARCHIVE, DOCUMENT, SPREADSHEET, PRESENTATION, CODE, TEXT, OTHER;

    companion object {
        private val extensions = mapOf(
            IMAGE to "jpg jpeg png gif webp bmp heic heif avif tiff tif svg ico dng",
            VIDEO to "mp4 mov mkv webm avi m4v mpg mpeg ts mts m2ts wmv flv",
            AUDIO to "mp3 wav flac m4a aac ogg opus wma aiff mid",
            PDF to "pdf",
            ARCHIVE to "zip rar 7z tar gz tgz bz2 tbz2 xz txz zst lz4 cab iso",
            DOCUMENT to "doc docx odt rtf pages",
            SPREADSHEET to "xls xlsx ods csv tsv numbers",
            PRESENTATION to "ppt pptx odp key",
            CODE to "kt kts java py js jsx tsx css html htm json xml yaml yml toml sh bash fish ps1 sql c cc cpp h hpp rs go php rb swift lua gradle ini conf",
            TEXT to "txt md markdown log nfo srt ass",
        ).flatMap { (type, names) -> names.split(' ').map { it to type } }.toMap()

        fun of(file: RemoteFile): BrowserFileType {
            val mime = file.mimeType.orEmpty().substringBefore(';').trim().lowercase(Locale.ROOT)
            val extension = RemotePath.extension(file.path).lowercase(Locale.ROOT)
            val fromName = extensions[extension]
            return when {
                mime.startsWith("image/") -> IMAGE
                mime.startsWith("video/") -> VIDEO
                mime.startsWith("audio/") -> AUDIO
                mime == "application/pdf" -> PDF
                mime in archiveMimes -> ARCHIVE
                mime.contains("spreadsheet") || mime == "application/vnd.ms-excel" || mime == "text/csv" -> SPREADSHEET
                mime.contains("presentation") || mime == "application/vnd.ms-powerpoint" -> PRESENTATION
                mime.contains("wordprocessing") || mime.contains("opendocument.text") ||
                    mime == "application/msword" || mime == "application/rtf" -> DOCUMENT
                mime in codeMimes || mime.endsWith("+json") || mime.endsWith("+xml") -> CODE
                fromName != null -> fromName
                mime.startsWith("text/") -> TEXT
                else -> OTHER
            }
        }

        private val archiveMimes = setOf("application/zip", "application/gzip", "application/x-gzip",
            "application/x-tar", "application/x-7z-compressed", "application/vnd.rar", "application/x-rar-compressed",
            "application/x-bzip2", "application/x-xz", "application/zstd")
        private val codeMimes = setOf("application/json", "application/xml", "application/javascript",
            "text/javascript", "text/html", "text/css", "text/xml", "text/yaml", "application/yaml")
    }
}
