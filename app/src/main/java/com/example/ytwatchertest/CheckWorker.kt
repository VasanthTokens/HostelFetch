package com.example.ytwatchertest

import android.content.Context
import androidx.work.Worker
import androidx.work.WorkerParameters

class CheckWorker(context: Context, params: WorkerParameters) : Worker(context, params) {

    override fun doWork(): Result {
        val ctx = applicationContext

        // Rule 1: work only on Wi-Fi (modem or hotspot) that really has internet.
        if (!Watcher.canDownload(ctx)) {
            val net = Watcher.networkStatus(ctx)
            Watcher.saveLastRun(ctx, "Skipped: ${Watcher.describe(net)}\nWill try again later.")
            return Result.success()
        }

        // Rule 2: after a YouTube block, rest for 2 hours.
        if (Watcher.inCooldown(ctx)) {
            Watcher.saveLastRun(ctx, Watcher.blockedMessage(ctx))
            return Result.success()
        }

        Watcher.saveLastRun(ctx, "Step 0: job started, starting the engine...")
        return try {
            Watcher.startEngine(ctx) { step -> Watcher.saveLastRun(ctx, step) }
            Watcher.saveLastRun(ctx, "Step 2: engine ready, reading the channel...")
            val result = Watcher.runCheck(ctx) { progress -> Watcher.saveLastRun(ctx, progress) }
            Watcher.saveLastRun(ctx, result)
            val doneTitles = result.lines()
                .filter { it.startsWith("DONE: ") }
                .map { it.removePrefix("DONE: ") }
            Notifier.showDownloaded(ctx, doneTitles)
            Result.success()
        } catch (e: Exception) {
            Watcher.saveLastRun(ctx, "FAILED: ${e.message}")
            Result.retry()
        }
    }
}