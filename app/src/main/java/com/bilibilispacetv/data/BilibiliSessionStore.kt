package com.bilibilispacetv.data

import android.annotation.SuppressLint
import android.content.Context
import com.bilibilispacetv.model.PlaybackCheckpoint
import com.bilibilispacetv.model.SpaceChannel
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

class BilibiliSessionStore(context: Context) {

    companion object {
        const val DEFAULT_SPACE_ID = "1343321779"
        const val DEFAULT_SPACE_NAME = "央视农业"

        private const val PREFS_NAME = "bilibili_space_tv_prefs"
        private const val KEY_SPACES_JSON = "spaces_json"
        private const val KEY_CURRENT_SPACE_ID = "current_space_id"
        private const val KEY_COOKIES_JSON = "cookies_json"
        private const val KEY_REFRESH_TOKEN = "refresh_token"
        private const val KEY_PLAYBACK_CHECKPOINTS_JSON = "playback_checkpoints_json"

        private val LOGIN_COOKIE_KEYS = setOf(
            "SESSDATA",
            "bili_jct",
            "DedeUserID",
            "DedeUserID__ckMd5"
        )
    }

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val gson = Gson()

    @Synchronized
    fun getSpaces(): List<SpaceChannel> {
        val json = prefs.getString(KEY_SPACES_JSON, null)
        if (!json.isNullOrBlank()) {
            try {
                val type = object : TypeToken<List<SpaceChannel>>() {}.type
                val parsed: List<SpaceChannel>? = gson.fromJson(json, type)
                if (!parsed.isNullOrEmpty()) {
                    return parsed
                }
            } catch (_: Exception) {
                // Fall back to default space
            }
        }
        val defaults = listOf(SpaceChannel(mid = DEFAULT_SPACE_ID, name = DEFAULT_SPACE_NAME))
        saveSpaces(defaults)
        return defaults
    }

    @Synchronized
    fun saveSpaces(spaces: List<SpaceChannel>) {
        prefs.edit().putString(KEY_SPACES_JSON, gson.toJson(spaces)).apply()
    }

    @Synchronized
    fun addSpace(channel: SpaceChannel): Boolean {
        val list = getSpaces().toMutableList()
        val existingIdx = list.indexOfFirst { it.mid == channel.mid }
        if (existingIdx >= 0) {
            val existing = list[existingIdx]
            if (channel.name.isNotBlank() && existing.name != channel.name) {
                list[existingIdx] = existing.copy(
                    name = channel.name,
                    avatarUrl = channel.avatarUrl.ifBlank { existing.avatarUrl }
                )
                saveSpaces(list)
            }
            return false
        }
        list.add(channel)
        saveSpaces(list)
        return true
    }

    @Synchronized
    fun updateSpaceMetadata(mid: String, name: String, avatarUrl: String = "") {
        if (name.isBlank() && avatarUrl.isBlank()) return
        val list = getSpaces().toMutableList()
        val idx = list.indexOfFirst { it.mid == mid }
        if (idx >= 0) {
            val old = list[idx]
            val updated = old.copy(
                name = name.ifBlank { old.name },
                avatarUrl = avatarUrl.ifBlank { old.avatarUrl }
            )
            if (updated != old) {
                list[idx] = updated
                saveSpaces(list)
            }
        }
    }

    @Synchronized
    fun removeSpace(mid: String): List<SpaceChannel> {
        val list = getSpaces().toMutableList()
        if (list.size <= 1) return list
        list.removeAll { it.mid == mid }
        saveSpaces(list)
        clearPlaybackCheckpoint(mid)
        if (getCurrentSpaceId() == mid && list.isNotEmpty()) {
            setCurrentSpaceId(list.first().mid)
        }
        return list
    }

    @Synchronized
    fun getPlaybackCheckpoint(spaceMid: String): PlaybackCheckpoint? {
        return getAllPlaybackCheckpoints()[spaceMid]
    }

    @Synchronized
    @SuppressLint("ApplySharedPref")
    fun savePlaybackCheckpoint(checkpoint: PlaybackCheckpoint, commitSync: Boolean = false) {
        if (checkpoint.spaceMid.isBlank() || checkpoint.bvid.isBlank()) return
        val map = getAllPlaybackCheckpoints().toMutableMap()
        map[checkpoint.spaceMid] = checkpoint
        val editor = prefs.edit().putString(KEY_PLAYBACK_CHECKPOINTS_JSON, gson.toJson(map))
        if (commitSync) {
            editor.commit()
        } else {
            editor.apply()
        }
    }

    @Synchronized
    fun clearPlaybackCheckpoint(spaceMid: String) {
        val map = getAllPlaybackCheckpoints().toMutableMap()
        if (map.remove(spaceMid) != null) {
            prefs.edit().putString(KEY_PLAYBACK_CHECKPOINTS_JSON, gson.toJson(map)).apply()
        }
    }

    private fun getAllPlaybackCheckpoints(): Map<String, PlaybackCheckpoint> {
        val json = prefs.getString(KEY_PLAYBACK_CHECKPOINTS_JSON, null) ?: return emptyMap()
        return try {
            val type = object : TypeToken<Map<String, PlaybackCheckpoint>>() {}.type
            gson.fromJson<Map<String, PlaybackCheckpoint>>(json, type) ?: emptyMap()
        } catch (_: Exception) {
            emptyMap()
        }
    }

    @Synchronized
    fun getCurrentSpaceId(): String {
        val spaces = getSpaces()
        val saved = prefs.getString(KEY_CURRENT_SPACE_ID, null)
        return if (saved != null && spaces.any { it.mid == saved }) {
            saved
        } else {
            val first = spaces.first().mid
            setCurrentSpaceId(first)
            first
        }
    }

    @Synchronized
    fun setCurrentSpaceId(mid: String) {
        prefs.edit().putString(KEY_CURRENT_SPACE_ID, mid).apply()
    }

    @Synchronized
    fun getCookies(): Map<String, String> {
        val json = prefs.getString(KEY_COOKIES_JSON, null) ?: return emptyMap()
        return try {
            val type = object : TypeToken<Map<String, String>>() {}.type
            gson.fromJson<Map<String, String>>(json, type) ?: emptyMap()
        } catch (_: Exception) {
            emptyMap()
        }
    }

    @Synchronized
    fun putCookies(newCookies: Map<String, String>) {
        if (newCookies.isEmpty()) return
        val merged = getCookies().toMutableMap()
        for ((k, v) in newCookies) {
            if (k.isNotBlank() && v.isNotBlank()) {
                merged[k.trim()] = v.trim()
            }
        }
        prefs.edit().putString(KEY_COOKIES_JSON, gson.toJson(merged)).apply()
    }

    @Synchronized
    fun getCookieHeader(): String {
        return getCookies().entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    @Synchronized
    fun hasLoginCookies(): Boolean {
        val cookies = getCookies()
        return !cookies["SESSDATA"].isNullOrBlank()
    }

    @Synchronized
    fun setRefreshToken(token: String) {
        prefs.edit().putString(KEY_REFRESH_TOKEN, token).apply()
    }

    @Synchronized
    fun clearLoginCookies() {
        val remaining = getCookies().toMutableMap()
        for (key in LOGIN_COOKIE_KEYS) {
            remaining.remove(key)
        }
        prefs.edit()
            .putString(KEY_COOKIES_JSON, gson.toJson(remaining))
            .remove(KEY_REFRESH_TOKEN)
            .apply()
    }
}
