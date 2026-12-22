package com.dlna.tvplayer

import android.app.Activity
import android.app.Application
import android.os.Bundle

class TvPlayerApp : Application() {

    val container: AppContainer by lazy { AppContainer(this) }

    private var startedActivities = 0

    override fun onCreate() {
        super.onCreate()
        container.startNetworkTracking()
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                startedActivities++
            }

            override fun onActivityStopped(activity: Activity) {
                val wasForeground = startedActivities > 0
                if (startedActivities > 0) startedActivities--
                if (wasForeground && startedActivities == 0) {
                    container.playback.onAppBackgrounded()
                }
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }
}
