package com.auctorserv

import android.app.Application
import com.auctorserv.download.ModelDownloadManager
import com.auctorserv.inference.LlmManager
import com.auctorserv.server.ApiServer

/**
 * Application-scoped singletons shared between the ViewModel and the
 * foreground service.
 */
class MainApp : Application() {

    override fun onCreate() {
        super.onCreate()
        AppDependencies.init(this)
    }
}
