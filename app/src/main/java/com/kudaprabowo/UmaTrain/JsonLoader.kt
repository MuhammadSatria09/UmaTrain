package com.kudaprabowo.UmaTrain

import android.content.Context
import com.google.gson.Gson

// JsonLoader.kt
class JsonLoader(private val context: Context) {

    fun loadEventsFromAsset(fileName: String): List<CharacterData> {
        try {
            context.assets.open(fileName).use { inputStream ->
                val json = inputStream.bufferedReader().use { it.readText() }
                return Gson().fromJson(json, Array<CharacterData>::class.java).toList()
            }
        } catch (e: Exception) {
            e.printStackTrace()
            return emptyList()
        }
    }
}