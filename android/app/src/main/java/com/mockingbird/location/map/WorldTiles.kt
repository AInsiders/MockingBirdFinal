package com.mockingbird.location.map

import android.content.Context
import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import androidx.core.graphics.createBitmap
import androidx.core.graphics.drawable.toDrawable
import android.graphics.drawable.Drawable
import android.util.LruCache
import org.osmdroid.tileprovider.modules.MapTileModuleProviderBase
import org.osmdroid.tileprovider.tilesource.ITileSource
import org.osmdroid.util.MapTileIndex
import java.io.DataInputStream
import java.nio.ByteBuffer
import java.util.zip.InflaterInputStream

/** A bounded shared cache of local vector blocks. Reading and drawing happen on tile workers. */
private class Atlas(private val file: String, maxBytes: Int) {
    private val blocks = object : LruCache<Int, ByteArray>(maxBytes) {
        override fun sizeOf(key: Int, value: ByteArray) = value.size
    }
    private lateinit var keys: IntArray
    private lateinit var positions: IntArray
    private lateinit var lengths: IntArray

    private fun loadIndex(assets: AssetManager) {
        DataInputStream(assets.open(file).buffered()).use { input ->
            check(input.readInt() == 0x4d424131) // MBA1
            val count = input.readInt()
            positions = IntArray(count)
            lengths = IntArray(count)
            keys = IntArray(count) {
                val key = input.readInt()
                positions[it] = input.readInt()
                lengths[it] = input.readInt()
                key
            }
        }
    }

    @Synchronized
    fun block(assets: AssetManager, key: Int): ByteArray? {
        blocks.get(key)?.let { return it }
        if (!::keys.isInitialized) loadIndex(assets)
        val index = keys.binarySearch(key)
        if (index < 0) return null // Open ocean
        val compressed = ByteArray(lengths[index])
        assets.openFd(file).use { descriptor ->
            DataInputStream(descriptor.createInputStream()).use { input ->
                check(input.skipBytes(positions[index]) == positions[index])
                input.readFully(compressed)
            }
        }
        return InflaterInputStream(compressed.inputStream()).use { it.readBytes() }.also { blocks.put(key, it) }
    }
}

internal class WorldTiles(private val context: Context) : MapTileModuleProviderBase(2, 96) {
    private companion object {
        const val REGIONAL_ZOOM = 10
        val world = Atlas("world.atlas", 4 * 1024 * 1024)
        val regional = Atlas("regional-roads.atlas", 2 * 1024 * 1024)

        fun sourceKey(zoom: Int, x: Int, y: Int, source: Int): Int {
            val shift = zoom - source
            return (source shl 20) or ((x shr shift) shl 10) or (y shr shift)
        }
    }

    override fun getName() = "Offline world"
    override fun getThreadGroupName() = "Atlas"
    override fun getUsesDataConnection() = false
    override fun getMinimumZoomLevel() = 0
    override fun getMaximumZoomLevel() = 19
    override fun setTileSource(tileSource: ITileSource?) = Unit

    override fun getTileLoader() = object : TileLoader() {
        override fun loadTile(index: Long): Drawable {
            val z = MapTileIndex.getZoom(index)
            val x = MapTileIndex.getX(index)
            val y = MapTileIndex.getY(index)
            val source = when {
                z >= 8 -> 8
                z >= 5 -> 5
                z >= 3 -> 3
                else -> 0
            }
            val block = world.block(context.assets, sourceKey(z, x, y, source))
            val roads = if (z >= REGIONAL_ZOOM) {
                regional.block(context.assets, sourceKey(z, x, y, REGIONAL_ZOOM))
            } else null
            val bitmap = createBitmap(256, 256)
            bitmap.density = Bitmap.DENSITY_NONE
            val canvas = Canvas(bitmap)
            canvas.drawColor(0xFF102C39.toInt())
            if (block != null) drawBlock(canvas, block, z, x, y, 1 shl (z - source), hideRoads = roads != null)
            if (roads != null) drawBlock(canvas, roads, z, x, y, 1 shl (z - REGIONAL_ZOOM), regionalRoads = true)
            // A subtle reference grid keeps panning legible beyond the geographic detail.
            if (z >= 12) {
                val paint = Paint().also { it.color = 0x2276ABAC; it.strokeWidth = 1f }
                for (v in 0..255 step 128) {
                    canvas.drawLine(v.toFloat(), 0f, v.toFloat(), 256f, paint)
                    canvas.drawLine(0f, v.toFloat(), 256f, v.toFloat(), paint)
                }
            }
            return bitmap.toDrawable(context.resources)
        }
    }

    private fun drawBlock(
        canvas: Canvas, block: ByteArray, zoom: Int, x: Int, y: Int, scale: Int,
        hideRoads: Boolean = false, regionalRoads: Boolean = false
    ) {
        val data = ByteBuffer.wrap(block)
        val multiplier = scale / 4096f
        val originX = (x % scale) * 256
        val originY = (y % scale) * 256
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).also {
            it.strokeJoin = Paint.Join.ROUND
            it.strokeCap = Paint.Cap.ROUND
        }
        val path = Path().apply { fillType = Path.FillType.EVEN_ODD }
        val detail = (zoom - 5).coerceIn(0, 7)
        while (data.hasRemaining()) {
            val layer = data.get().toInt()
            val contours = data.short.toInt() and 65535
            if (hideRoads && layer in 6..7) {
                repeat(contours) {
                    val coordinates = data.int
                    data.position(data.position() + coordinates * 8)
                }
                continue
            }
            path.rewind()
            repeat(contours) {
                val count = data.int
                repeat(count) { n ->
                    val px = data.int * multiplier - originX
                    val py = data.int * multiplier - originY
                    if (n == 0) path.moveTo(px, py) else path.lineTo(px, py)
                }
                if (layer <= 2) path.close()
            }
            paint.style = if (layer <= 2) Paint.Style.FILL else Paint.Style.STROKE
            paint.color = when (layer) {
                0 -> 0xFF28483E // Land
                1 -> 0xFF40534C // Urban extent
                2 -> 0xFF153443 // Lakes
                3 -> 0xFF42798C // Rivers
                4 -> 0xFF4B7166 // Regional boundaries
                5 -> 0xFF739688 // National boundaries and coast
                6 -> if (regionalRoads) 0xFF768A85 else 0xFF899180 // Roads
                else -> 0xFFCEA95F // Highways
            }.toInt()
            paint.strokeWidth = when (layer) {
                3 -> 0.7f + detail * 0.4f
                4 -> 0.8f + detail * 0.12f
                5 -> 1f + detail * 0.18f
                6 -> if (regionalRoads) 0.8f + detail * 0.2f else 0.85f + detail * 0.5f
                7 -> 1.25f + detail * 0.7f
                else -> 0f
            }
            canvas.drawPath(path, paint)
        }
    }
}
