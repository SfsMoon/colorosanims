package io.github.colorosanims.editor

import android.app.Application

/** Editor process only (LSPosed loads the hooks through ModuleMain, never this class). */
class EditorApp : Application() {
    override fun onCreate() {
        super.onCreate()
        ConfigRepository.init(this)
    }
}
