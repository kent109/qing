package com.gemform.qing.model

/**
 * 专辑模型，用于专辑标签页列表展示
 * @param name 专辑名
 * @param artist 该专辑下数量最多的歌手名（用于副标题显示）
 * @param songCount 该专辑的歌曲数量
 * @param songList 该专辑的歌曲列表
 * @param firstLetter 专辑名首字母分组（A-Z / #），由 ViewModel 后台计算后携带，避免 Fragment 重复算拼音
 * @param coverPath 用户自定义封面的本地副本路径，空串表示使用默认图标
 */
data class Album(
    val name: String,
    val artist: String,
    var songCount: Int,
    val songList: MutableList<Song> = mutableListOf(),
    val firstLetter: String = "",
    val coverPath: String = ""
)
