package com.garickbox.igruxa2.rom

import android.content.Context
import com.garickbox.igruxa2.GameInfo
import com.garickbox.igruxa2.catalog.ConsoleSystem

object Ps1LibraryBridge {
    fun isPs1Entry(uriString: String, info: GameInfo?): Boolean =
        RetroLibraryBridge.targetSystem(uriString, info) == ConsoleSystem.PS1

    fun tryLaunchFromLibrary(context: Context, uriString: String, info: GameInfo?): Boolean =
        RetroLibraryBridge.tryLaunchFromLibrary(context, uriString, info)

    fun findMatchingRom(repo: RetroRomRepository, fileName: String?, title: String?): RomEntry? =
        RetroLibraryBridge.findMatchingRom(repo, fileName, title, ConsoleSystem.PS1)
}
