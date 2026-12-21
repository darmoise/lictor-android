package com.github.darmoise.lictor.android

import android.app.Activity
import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.github.darmoise.lictor.core.Clock
import com.github.darmoise.lictor.core.ForegroundTracker
import com.github.darmoise.lictor.core.Notifier
import com.github.darmoise.lictor.core.UrlOpener

internal object AndroidClock : Clock {
    override fun nowMillis(): Long = System.currentTimeMillis()

    override fun monotonicMillis(): Long = SystemClock.elapsedRealtime()
}

/** Delivers tasks on the main thread. */
internal class MainThreadNotifier : Notifier {
    private val handler = Handler(Looper.getMainLooper())

    override fun post(task: Runnable) {
        handler.post(task)
    }
}

/** Opens the page with ACTION_VIEW from the application context. */
internal class AndroidUrlOpener(private val context: Context) : UrlOpener {
    override fun open(url: String): Boolean =
        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            true
        } catch (e: ActivityNotFoundException) {
            false
        } catch (e: SecurityException) {
            false
        }
}

/** Feeds started and stopped activities to the [ForegroundTracker]. */
internal class LifecycleBridge(private val tracker: ForegroundTracker) : Application.ActivityLifecycleCallbacks {
    override fun onActivityStarted(activity: Activity) = tracker.activityStarted(System.identityHashCode(activity))

    override fun onActivityStopped(activity: Activity) = tracker.activityStopped(System.identityHashCode(activity))

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}

    override fun onActivityResumed(activity: Activity) {}

    override fun onActivityPaused(activity: Activity) {}

    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}

    override fun onActivityDestroyed(activity: Activity) {}
}
