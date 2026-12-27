package app.sillon.player

import android.content.Context
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheKeyFactory
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import okhttp3.OkHttpClient
import java.io.File

/**
 * What the player listens to from the server is kept on the phone (2 GB, the oldest leaves first): a song
 * already heard plays again without network, and the next songs are downloaded whole in advance (see the
 * service), so a dead zone does not cut the music. Apple Music songs still being downloaded by the server are
 * not kept (their file may be incomplete), and nor are the songs already stored on the phone.
 */
@UnstableApi
object StreamCache {
    const val MAX_BYTES = 2L * 1024 * 1024 * 1024

    private var cache: SimpleCache? = null

    @Synchronized
    fun get(context: Context): SimpleCache = cache ?: SimpleCache(
        File(context.applicationContext.cacheDir, "stream"),
        LeastRecentlyUsedCacheEvictor(MAX_BYTES),
        StandaloneDatabaseProvider(context.applicationContext),
    ).also { cache = it }

    /** The same song has the same key whatever the sign-in key in its address (it changes when renewed). */
    private val keys = CacheKeyFactory { spec: DataSpec ->
        val u = spec.uri
        "${u.path}?id=${u.getQueryParameter("id").orEmpty()}" + (u.getQueryParameter("v")?.let { "&v=$it" } ?: "")
    }

    fun isLibraryStream(uri: android.net.Uri): Boolean =
        (uri.scheme == "http" || uri.scheme == "https") && uri.path.let { it?.startsWith("/rest/stream") == true || it == "/api/mix/segment" }

    /** The source for the web addresses: library songs through the cache, the rest straight from the server. */
    fun httpFactory(context: Context, http: OkHttpClient): DataSource.Factory {
        val cached = CacheDataSource.Factory()
            .setCache(get(context))
            .setCacheKeyFactory(keys)
            .setUpstreamDataSourceFactory(OkHttpDataSource.Factory(http))
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        val plain = OkHttpDataSource.Factory(http)
        return DataSource.Factory { Routing(cached.createDataSource(), plain.createDataSource()) }
    }

    /** A source writing into the cache, to download a song whole before it is needed. */
    fun writer(context: Context, http: OkHttpClient): CacheDataSource = CacheDataSource.Factory()
        .setCache(get(context))
        .setCacheKeyFactory(keys)
        .setUpstreamDataSourceFactory(OkHttpDataSource.Factory(http))
        .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        .createDataSource()

    fun sizeBytes(context: Context): Long = get(context).cacheSpace

    fun clear(context: Context) {
        val c = get(context)
        c.keys.toList().forEach { runCatching { c.removeResource(it) } }
    }

    private class Routing(private val cached: DataSource, private val plain: DataSource) : DataSource {
        private var active: DataSource? = null
        override fun addTransferListener(l: TransferListener) { cached.addTransferListener(l); plain.addTransferListener(l) }
        override fun open(dataSpec: DataSpec): Long {
            val d = if (isLibraryStream(dataSpec.uri)) cached else plain
            active = d
            return d.open(dataSpec)
        }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = active!!.read(buffer, offset, length)
        override fun getUri() = active?.uri
        override fun getResponseHeaders(): Map<String, List<String>> = active?.responseHeaders ?: emptyMap()
        override fun close() { try { active?.close() } finally { active = null } }
    }
}
