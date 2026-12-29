package com.gestaobem.babaeletronica

import android.content.res.AssetManager
import br.com.babaeletronica.monitor.ContentTypes
import br.com.babaeletronica.monitor.WebAsset
import br.com.babaeletronica.monitor.WebAssets
import java.io.IOException

/** Serve apenas os arquivos conhecidos de app/src/main/assets/web. */
class AssetWebAssets(private val assets: AssetManager) : WebAssets {
  override fun get(path: String): WebAsset? {
    val clean = path.trimStart('/')
    if (clean !in ALLOWED) return null
    return try {
      val bytes = assets.open("web/$clean").use { it.readBytes() }
      WebAsset(bytes, ContentTypes.forPath(clean))
    } catch (_: IOException) {
      null
    }
  }

  companion object {
    private val ALLOWED = setOf(
      "index.html",
      "app.css",
      "app.js",
      "manifest.webmanifest",
      "icons/apple-touch-icon.png",
      "icons/icon-192.png",
      "icons/icon-512.png",
    )
  }
}
