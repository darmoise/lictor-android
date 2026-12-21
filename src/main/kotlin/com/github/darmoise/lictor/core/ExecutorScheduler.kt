package com.github.darmoise.lictor.core

import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** The production [Scheduler]: one daemon thread. */
internal class ExecutorScheduler : Scheduler {
    private val executor = ScheduledThreadPoolExecutor(1) { r ->
        Thread(r, "lictor-worker").also { it.isDaemon = true }
    }.also { it.removeOnCancelPolicy = true }

    override fun execute(task: Runnable) {
        executor.execute(task)
    }

    override fun schedule(delayMillis: Long, task: Runnable): Cancellable {
        val future: ScheduledFuture<*> = executor.schedule(task, delayMillis, TimeUnit.MILLISECONDS)
        return object : Cancellable {
            override fun cancel() {
                future.cancel(false)
            }
        }
    }
}
