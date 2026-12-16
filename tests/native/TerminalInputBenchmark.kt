// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.sessions

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel

/*
 * Synthetic main-thread callback burst with a completely stalled transport. Measures
 * enqueue only. NOT a PTY, Android keyboard latency, CPU or rendering benchmark.
 *
 * Build from the repository root with Kotlin/JVM and the pinned coroutines-core-jvm jar:
 * kotlinc -cp "$COROUTINES" core/sessions/src/main/java/io/github/aqsama/fandroidterminal/sessions/TerminalInput.kt \
 *   tests/native/TerminalInputBenchmark.kt -d "$TMPDIR/queue.jar"
 * for run in 1 2 3 4 5; do
 *   kotlin -J-Xmx384m -J-XX:ActiveProcessorCount=2 -cp "$COROUTINES:$TMPDIR/queue.jar" \
 *     io.github.aqsama.fandroidterminal.sessions.TerminalInputBenchmarkKt
 * done
 */
private fun burst(rebuilt: Boolean): Long {
    val count = 20_000
    // Unconfined starts synchronously, like the old Main.immediate callback on main.
    val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
    val keyboard = Channel<ByteArray>(64)
    val queue = TerminalInput()
    val bytes = byteArrayOf(65)
    val start = System.nanoTime()
    repeat(count) {
        if (rebuilt) check(queue.offer(bytes))
        else scope.launch { keyboard.send(bytes.copyOf()) } // previous SessionManager path
    }
    val micros = (System.nanoTime() - start) / 1000
    val jobs = scope.coroutineContext.job.children.count()
    var writes = 0
    var received = 0
    runBlocking {
        if (rebuilt) queue.drain { received += it.size; writes++; if (received == count) queue.close() }
        else repeat(count) { received += keyboard.receive().size; writes++ }
    }
    check(received == count)
    scope.cancel()
    check(jobs == if (rebuilt) 0 else count - 64)
    check(writes == if (rebuilt) 2 else count)
    return micros
}

fun main() {
    repeat(6) { burst(false); burst(true) }
    val samples = List(9) { round ->
        if (round % 2 == 0) burst(false) to burst(true)
        else (burst(true) to burst(false)).let { it.second to it.first }
    }
    println("Blocked 20,000-byte burst, median enqueue µs (9 rounds after 6 warmups): " +
        "old=${samples.map { it.first }.sorted()[4]} new=${samples.map { it.second }.sorted()[4]}")
    println("Pending sender jobs: 19936 -> 0; drain batches: 20000 -> 2; drained bytes: 20000 each")
}
