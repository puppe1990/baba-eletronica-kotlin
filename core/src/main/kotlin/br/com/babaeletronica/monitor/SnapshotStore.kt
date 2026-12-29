package br.com.babaeletronica.monitor

import java.io.File
import java.util.UUID

interface SnapshotStore {
  fun save(type: EventType, atMs: Long, jpeg: ByteArray): String
  fun read(name: String): ByteArray?
  fun delete(name: String)
}

class FileSnapshotStore(
  private val dir: File,
  private val idGenerator: () -> String = { UUID.randomUUID().toString().take(8) },
) : SnapshotStore {
  init {
    dir.mkdirs()
  }

  override fun save(type: EventType, atMs: Long, jpeg: ByteArray): String {
    dir.mkdirs()
    val id = idGenerator().filter { it.isLetterOrDigit() }.ifEmpty { "x" }
    val name = "${type.wire}_${atMs}_$id.jpg"
    File(dir, name).writeBytes(jpeg)
    return name
  }

  override fun read(name: String): ByteArray? {
    val file = resolve(name) ?: return null
    if (!file.isFile) return null
    return file.readBytes()
  }

  override fun delete(name: String) {
    val file = resolve(name) ?: return
    if (file.isFile) file.delete()
  }

  private fun resolve(name: String): File? {
    if (name.isBlank() || name.contains('/') || name.contains('\\') || name.contains("..")) return null
    val file = File(dir, name)
    return if (file.canonicalFile.parentFile == dir.canonicalFile) file else null
  }
}

interface WebAssets {
  fun get(path: String): WebAsset?
}

data class WebAsset(val bytes: ByteArray, val contentType: String)

class MapWebAssets(assets: Map<String, String>) : WebAssets {
  private val entries = assets.mapValues { (key, value) ->
    WebAsset(value.toByteArray(Charsets.UTF_8), ContentTypes.forPath(key))
  }

  override fun get(path: String): WebAsset? = entries[path.trimStart('/')]
}

object ContentTypes {
  fun forPath(path: String): String = when (path.substringAfterLast('.', "").lowercase()) {
    "html", "htm" -> "text/html; charset=utf-8"
    "css" -> "text/css; charset=utf-8"
    "js", "mjs" -> "text/javascript; charset=utf-8"
    "json" -> "application/json; charset=utf-8"
    "webmanifest" -> "application/manifest+json"
    "png" -> "image/png"
    "jpg", "jpeg" -> "image/jpeg"
    "svg" -> "image/svg+xml"
    "ico" -> "image/x-icon"
    "txt" -> "text/plain; charset=utf-8"
    else -> "application/octet-stream"
  }
}
