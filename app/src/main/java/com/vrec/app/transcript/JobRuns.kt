package com.vrec.app.transcript

import java.util.concurrent.ConcurrentHashMap

/** One entry per start of a job, so a stopped run stays stopped when Android starts the same job again. */
internal class JobRuns {
    class Run { @Volatile var stopped = false; internal set }

    private val runs = ConcurrentHashMap<Int, Run>()

    fun start(jobId: Int): Run = Run().also { runs.put(jobId, it)?.stopped = true }
    fun stop(jobId: Int) { runs.remove(jobId)?.stopped = true }
    fun stopAll() { runs.values.forEach { it.stopped = true }; runs.clear() }
}
