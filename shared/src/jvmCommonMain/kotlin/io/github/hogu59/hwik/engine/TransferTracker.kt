package io.github.hogu59.hwik.engine

import io.github.hogu59.hwik.HwikState
import io.github.hogu59.hwik.Transfer
import io.github.hogu59.hwik.TransferStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicLong

private const val PUBLISH_INTERVAL_NANOS = 100_000_000L
private const val MAX_HISTORY = 50

/** 전송 하나의 진행 상황을 화면 상태에 반영한다. 여러 스레드에서 불러도 된다. */
internal class TransferTracker(private val state: MutableStateFlow<HwikState>, transfer: Transfer) {
    val id: String = transfer.id
    private val bytes = AtomicLong()

    // 첫 진행률은 기다리지 않고 바로 보여 준다.
    @Volatile
    private var publishedAt = System.nanoTime() - PUBLISH_INTERVAL_NANOS

    init {
        state.update { it.copy(transfers = (listOf(transfer) + it.transfers).take(MAX_HISTORY)) }
    }

    /** 진행한 바이트 수를 더한다. 화면은 0.1초에 한 번만 갱신한다. */
    fun advance(count: Long) {
        bytes.addAndGet(count)
        val now = System.nanoTime()
        if (now - publishedAt < PUBLISH_INTERVAL_NANOS) return
        publishedAt = now
        update { it }
    }

    fun succeed(savedPath: String? = null) =
        update { it.copy(doneFiles = it.doneFiles + 1, savedPath = savedPath ?: it.savedPath) }

    fun fail(fileName: String) = update { it.copy(failedFiles = it.failedFiles + fileName) }

    fun finish() =
        update { it.copy(status = if (it.doneFiles > 0) TransferStatus.Finished else TransferStatus.Failed) }

    fun update(change: (Transfer) -> Transfer) = state.update { current ->
        current.copy(
            transfers = current.transfers.map { if (it.id == id) change(it).copy(doneBytes = bytes.get()) else it },
        )
    }
}
