package com.adetkov.droid

import android.content.Context
import android.content.Intent

/**
 * Single target application configuration for this tailored Droid build.
 * All autonomous game-task workflows, quick actions, and system instructions focus on [PACKAGE].
 */
object TargetApp {
    const val PACKAGE = "com.requapp.requ"
    const val DISPLAY_NAME = "AttaPoll"

    /** Quick-start autonomous missions tailored for [PACKAGE]. */
    val MISSIONS = listOf(
        Mission(
            title = "Play & complete game tasks",
            prompt = "Launch $PACKAGE on your hidden display, navigate to the Games tab, inspect active game tasks and their milestone goals, and autonomously play the current game to make progress and complete tasks. Dismiss ads/popups cleanly and avoid any purchases.",
        ),
        Mission(
            title = "Resume active game",
            prompt = "Check what game or task is currently open or in progress via $PACKAGE on your hidden display, bring it forward, and continue playing toward the next milestone or reward.",
        ),
        Mission(
            title = "Scan available game offers",
            prompt = "Open $PACKAGE on your hidden display, navigate to the Games section, list all available games/tasks with their rewards and progress, and show a clean summary page so I can pick which one to run.",
        ),
    )

    data class Mission(val title: String, val prompt: String)

    /** Whether [PACKAGE] is installed on this device. */
    fun isInstalled(ctx: Context): Boolean = runCatching {
        ctx.packageManager.getPackageInfo(PACKAGE, 0)
        true
    }.getOrDefault(false)

    /** Launch intent for [PACKAGE], or null if not installed / no launcher activity. */
    fun launchIntent(ctx: Context): Intent? =
        ctx.packageManager.getLaunchIntentForPackage(PACKAGE)
}
