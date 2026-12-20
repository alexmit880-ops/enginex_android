package com.subq.enginex

/**
 * Заглушка YouTube-резолвера для flavor `store` (закрытая сборка без
 * NewPipeExtractor/GPL-кода). Поиск YouTube в Store-сборке недоступен;
 * радио, Internet Archive, IPTV и локальные файлы работают.
 *
 * Исходники полной версии — в app/src/full/java/com/subq/enginex/YoutubeResolver.kt.
 */
object YoutubeResolver {
    fun search(query: String): List<Station> = emptyList()
    fun resolveAudio(videoId: String): String? = null
    fun resolveVideoTracks(videoId: String): Triple<String?, String?, String?> =
        Triple(null, null, null)
}
