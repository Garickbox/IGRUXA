package com.garickbox.igruxa2.catalog

object CatalogFilterState {
    @Volatile
    var pendingSystem: ConsoleSystem? = null

    fun consumePending(): ConsoleSystem? {
        val sys = pendingSystem
        pendingSystem = null
        return sys
    }
}
