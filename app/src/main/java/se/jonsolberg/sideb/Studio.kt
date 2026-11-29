/*
 * Side B – a four-track portastudio for Android
 * Copyright (C) 2026 Jon Solberg
 * Licensed under the GNU General Public License v3 or later. See the LICENSE file for details.
 */
package se.jonsolberg.sideb

import android.content.Context
import se.jonsolberg.sideb.audio.AudioEngine
import se.jonsolberg.sideb.project.Project
import se.jonsolberg.sideb.project.ProjectStore

/** App-wide singletons, so the engine and the open project survive activity re-creation. */
object Studio {
    lateinit var engine: AudioEngine
        private set
    lateinit var store: ProjectStore
        private set
    /** The project the UI shows. The engine switches to it asynchronously. */
    var project: Project? = null

    fun init(ctx: Context) {
        if (::engine.isInitialized) return
        val app = ctx.applicationContext
        engine = AudioEngine(app)
        store = ProjectStore(app)
    }
}
