package com.mahan.mcamera

import android.content.Context
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/**
 * Downloads the pinned, publicly released NAFNet SIDD package and installs it
 * atomically into app-private storage. Inference is offline after installation.
 */
object NafNetModelInstaller {
    const val MODEL_ID = "denoise-nafnet"
    const val MODEL_BYTES = 108_413_592L
    const val MODEL_SHA256 = "a21b7ae98a71d0faa7b033414f242fe4fcff1c831ddc2bc7d5624ba10ebc17a6"
    const val MODEL_URL =
        "https://github.com/darktable-org/darktable-ai/releases/download/nightly-5.7.0/denoise-nafnet.dtmodel"

    fun installedModel(context: Context): File? {
        val file = File(File(context.filesDir, "ai-models/$MODEL_ID"), "model.onnx")
        return file.takeIf { it.isFile && it.length() > 0L }
    }

    fun install(context: Context, onProgress: (Long, Long) -> Unit = { _, _ -> }): File {
        installedModel(context)?.let { return it }

        val root = File(context.filesDir, "ai-models")
        if (!root.exists() && !root.mkdirs()) {
            throw IllegalStateException("Cannot create private AI model directory.")
        }
        val archive = File(root, "$MODEL_ID.dtmodel.part")
        val connection = (URL(MODEL_URL).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 60_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "M-Camera Android")
            if (archive.exists() && archive.length() in 1 until MODEL_BYTES) {
                setRequestProperty("Range", "bytes=${archive.length()}-")
            }
        }

        try {
            connection.connect()
            val code = connection.responseCode
            val append = code == HttpURLConnection.HTTP_PARTIAL && archive.exists()
            if (code != HttpURLConnection.HTTP_OK && !append) {
                throw IllegalStateException("Model server returned HTTP $code")
            }
            if (!append && archive.exists() && !archive.delete()) {
                throw IllegalStateException("Cannot reset incomplete model download.")
            }

            val start = if (append) archive.length() else 0L
            val total = connection.getHeaderFieldLong("Content-Length", -1L)
                .let { if (it > 0L) it + start else MODEL_BYTES }
            BufferedInputStream(connection.inputStream).use { input ->
                FileOutputStream(archive, append).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var count: Int
                    var downloaded = start
                    while (input.read(buffer).also { count = it } != -1) {
                        output.write(buffer, 0, count)
                        downloaded += count
                        onProgress(downloaded, total)
                    }
                    output.fd.sync()
                }
            }
        } finally {
            connection.disconnect()
        }

        check(archive.length() == MODEL_BYTES) {
            "Model size mismatch: expected $MODEL_BYTES bytes, got ${archive.length()}."
        }
        check(sha256(archive) == MODEL_SHA256) {
            "Model SHA-256 verification failed. The downloaded file was rejected."
        }

        val staging = File(root, "$MODEL_ID.installing")
        deleteRecursively(staging)
        check(staging.mkdirs()) { "Cannot create model staging directory." }

        try {
            ZipInputStream(BufferedInputStream(FileInputStream(archive))).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    if (!entry.isDirectory) {
                        val normalized = entry.name.replace('\\\\', '/')
                        val segments = normalized.split('/')
                        require(segments.none { it == ".." || it.isEmpty() }) {
                            "Unsafe path in model archive."
                        }
                        val fileName = segments.last()
                        if (fileName == "model.onnx" || fileName == "config.json") {
                            val target = File(staging, fileName)
                            FileOutputStream(target).use { output -> zip.copyTo(output) }
                        }
                    }
                    zip.closeEntry()
                    entry = zip.nextEntry
                }
            }
            val model = File(staging, "model.onnx")
            check(model.isFile && model.length() > 1_000_000L) {
                "The archive does not contain a valid model.onnx file."
            }
            check(File(staging, "config.json").isFile) {
                "The model archive is missing config.json."
            }

            val installedDir = File(root, MODEL_ID)
            val backup = File(root, "$MODEL_ID.previous")
            deleteRecursively(backup)
            if (installedDir.exists()) {
                check(installedDir.renameTo(backup)) { "Cannot back up the previous model." }
            }
            if (!staging.renameTo(installedDir)) {
                if (backup.exists()) backup.renameTo(installedDir)
                throw IllegalStateException("Cannot activate the downloaded model.")
            }
            deleteRecursively(backup)
            if (archive.exists()) archive.delete()
            return File(installedDir, "model.onnx")
        } catch (error: Throwable) {
            deleteRecursively(staging)
            throw error
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(64 * 1024)
            var count: Int
            while (input.read(buffer).also { count = it } != -1) {
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun deleteRecursively(file: File) {
        if (file.isDirectory) file.listFiles()?.forEach { deleteRecursively(it) }
        if (file.exists()) file.delete()
    }
}
