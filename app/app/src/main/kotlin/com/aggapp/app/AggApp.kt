package com.aggapp.app

import android.app.Application
import com.aggapp.app.di.SessionRepository
import com.aggapp.platform.api.AppLog
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

@HiltAndroidApp
class AggApp : Application() {
    @Inject lateinit var sessionRepo: SessionRepository

    override fun onCreate() {
        super.onCreate()
        // 启动即恢复各平台登录凭据（此前仅在「我的」页 MineViewModel 里恢复，
        // 导致启动直落快递页时凭据未就绪、误报「请先登录」）
        sessionRepo.restore()
        // 应用内日志环同步镜像到 logcat（「我的」页日志板块展示 AppLog 环内容）
        AppLog.logcatSink = { level, tag, line ->
            when (level) {
                "E" -> android.util.Log.e(tag, line)
                "W" -> android.util.Log.w(tag, line)
                else -> android.util.Log.d(tag, line)
            }
        }
        // 落盘保底：部分机型 logd 间歇丢日志，AppLog 全量追加到 filesDir/aggapp.log
        // 轮转策略（上游 v1.0.10）：当前文件超 2MB → 重命名为 aggapp.log.1（旧的 .1 被覆盖），
        // 保留上一代历史，覆盖自安装以来的完整日志。
        val logFile = java.io.File(getFilesDir(), "aggapp.log")
        val logOld = java.io.File(getFilesDir(), "aggapp.log.1")
        val logIo = java.util.concurrent.Executors.newSingleThreadExecutor()
        AppLog.fileSink = { line ->
            logIo.execute {
                try {
                    if (logFile.length() > 2_000_000) {
                        logOld.delete()
                        logFile.renameTo(logOld)
                    }
                    java.io.FileWriter(logFile, true).use { it.append(line).append('\n') }
                } catch (_: java.io.IOException) {
                }
            }
        }
        AppLog.d("AggApp", "app start")
        // debug 包开启全量请求日志（含 body/Set-Cookie 摘要）；release 包保持关闭
        val isDebug = (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
        com.aggapp.platform.api.NetDebug.enabled = isDebug
        com.aggapp.platform.api.NetDebug.withBody = isDebug
        AppLog.d("AggApp", "NetDebug enabled=$isDebug")
        com.aggapp.app.di.KeepAliveWorker.schedule(this)
    }
}
