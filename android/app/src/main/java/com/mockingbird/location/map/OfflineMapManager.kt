package com.mockingbird.location.map

import android.content.Context
import android.net.Uri
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.MapTileProviderArray
import org.osmdroid.tileprovider.modules.ArchiveFileFactory
import org.osmdroid.tileprovider.modules.MapTileFileArchiveProvider
import org.osmdroid.tileprovider.modules.MapTileModuleProviderBase
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.tileprovider.util.SimpleRegisterReceiver
import org.osmdroid.views.MapView
import java.io.File
import java.io.FileOutputStream

/**
 * Configures osmdroid for fully offline use.
 * Map view uses the bundled atlas and local archives only.
 */
object OfflineMapManager {
    private val version = kotlinx.coroutines.flow.MutableStateFlow(0)
    val revision: kotlinx.coroutines.flow.StateFlow<Int> = version
    fun refresh() { version.value++ }


    fun configure(context: Context) {
        val cfg = Configuration.getInstance()
        cfg.load(context, context.getSharedPreferences("osmdroid", Context.MODE_PRIVATE))
        cfg.userAgentValue = context.packageName
        cfg.osmdroidBasePath = File(context.filesDir, "osmdroid").also { it.mkdirs() }
        cfg.osmdroidTileCache = File(cfg.osmdroidBasePath, "tiles").also { it.mkdirs() }
        cfg.expirationOverrideDuration = 365L * 24 * 60 * 60 * 1000
    }

    fun archivesDir(context: Context): File =
        File(context.filesDir, "osmdroid/archives").also { it.mkdirs() }

    fun listArchives(context: Context): List<File> =
        archivesDir(context).listFiles { f ->
            f.isFile && (
                f.name.endsWith(".mbtiles", ignoreCase = true) ||
                    f.name.endsWith(".zip", ignoreCase = true) ||
                    f.name.endsWith(".sqlite", ignoreCase = true)
                )
        }?.sortedBy { it.name.lowercase() } ?: emptyList()

    fun importArchive(context: Context, uri: Uri): File {
        val column = android.provider.OpenableColumns.DISPLAY_NAME
        val name = context.contentResolver.query(uri, arrayOf(column), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: uri.lastPathSegment.orEmpty()
        val extension = name.substringAfterLast('.').lowercase()
        require(extension in setOf("mbtiles", "zip", "sqlite")) { "Choose an MBTiles, SQLite or ZIP map." }
        val stem = name.substringBeforeLast('.').replace(Regex("[^A-Za-z0-9_-]"), "_").take(80)
        val dir = archivesDir(context)
        val dest = File(dir, "$stem.$extension")
        require(!dest.exists()) { "A map with that name already exists." }
        val temp = File.createTempFile("import", ".part", dir)
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(temp).use { output -> input.copyTo(output) }
            } ?: error("Cannot open this file.")
            if (extension == "zip") {
                java.util.zip.ZipFile(temp).use { zip ->
                    val tile = Regex("""Mapnik/\d+/\d+/\d+\.png""")
                    require(zip.entries().asSequence().any { tile.matches(it.name) }) {
                        "Expected a ZIP with Mapnik/z/x/y.png tiles."
                    }
                }
            } else {
                val header = ByteArray(16)
                temp.inputStream().use { java.io.DataInputStream(it).readFully(header) }
                require(String(header, Charsets.US_ASCII).startsWith("SQLite format 3")) { "Invalid SQLite map." }
            }
            check(temp.renameTo(dest)) { "Unable to store this archive." }
            refresh()
            return dest
        } finally {
            temp.delete()
        }
    }

    fun deleteArchive(file: File): Boolean = file.exists() && file.delete().also { if (it) refresh() }

    /** Local archive tiles take priority. Missing tiles are drawn from the bundled atlas. */
    fun applyOfflineTiles(context: Context, mapView: MapView) {
        val receiver = SimpleRegisterReceiver(context)
        val source = TileSourceFactory.MAPNIK
        val archives = listArchives(context).mapNotNull {
            try { ArchiveFileFactory.getArchiveFile(it) } catch (_: Exception) { null }
        }
        val modules = mutableListOf<MapTileModuleProviderBase>()
        if (archives.isNotEmpty()) {
            modules += MapTileFileArchiveProvider(receiver, source, archives.toTypedArray())
        }
        modules += WorldTiles(context.applicationContext)
        mapView.tileProvider = MapTileProviderArray(source, receiver, modules.toTypedArray())
        mapView.setUseDataConnection(false)
    }
}
