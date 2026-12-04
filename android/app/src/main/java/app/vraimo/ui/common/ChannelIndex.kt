package app.vraimo.ui.common

import app.vraimo.data.Channel
import app.vraimo.data.VraimoApi

/**
 * Port of web/src/channelIndex.ts: all channels, loaded the first time search opens and kept for the
 * session (spec SRCH-01), shared by search and the search results page.
 */
object ChannelIndex {
    private var server: String? = null
    private var channels: List<Channel>? = null

    suspend fun load(api: VraimoApi): List<Channel> {
        val key = api.baseUrl.toString()
        channels?.takeIf { server == key }?.let { return it }
        return api.channels().also {
            server = key
            channels = it
        }
    }

    /** Channels whose name contains the query, ignoring case (spec SRCH-02). */
    fun match(channels: List<Channel>, query: String, limit: Int): List<Channel> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        return channels.asSequence().filter { it.name.lowercase().contains(q) }.take(limit).toList()
    }
}
