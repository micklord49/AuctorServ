package com.auctorserv

import android.content.Context
import com.auctorserv.download.ModelDownloadManager
import com.auctorserv.inference.LlmManager
import com.auctorserv.server.ApiServer

/**
 * Simple dependency provider to avoid K2 compiler issues with the Application class.
 */
object AppDependencies {
    private var _llmManager: LlmManager? = null
    val llmManager: LlmManager get() = _llmManager!!

    private var _downloadManager: ModelDownloadManager? = null
    val downloadManager: ModelDownloadManager get() = _downloadManager!!

    private var _apiServer: ApiServer? = null
    val apiServer: ApiServer get() = _apiServer!!

    fun init(context: Context) {
        if (_llmManager != null) return
        val appContext = context.applicationContext
        _llmManager = LlmManager(appContext)
        _downloadManager = ModelDownloadManager(appContext)
        _apiServer = ApiServer(llmManager)
    }
}
