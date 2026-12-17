package com.example.jarvis

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Live state shared between the background service and the on-screen HUD.
 * Only ever written from the main thread.
 */
object JarvisBus {
    var running by mutableStateOf(false)
    var status by mutableStateOf("OFFLINE")
    var partial by mutableStateOf("")
    var level by mutableFloatStateOf(0f)
    var emergency by mutableStateOf(false)

    /** Newest first. Never contains passcodes. */
    val log = mutableStateListOf<String>()

    fun add(line: String) {
        log.add(0, line)
        while (log.size > 60) log.removeAt(log.size - 1)
    }
}
