package io.github.hogu59.hwik

import android.app.DownloadManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.text.format.Formatter
import androidx.annotation.StringRes
import androidx.core.app.NotificationCompat
import io.github.hogu59.hwik.engine.HwikEngine
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** 알림 종류. 시스템 설정에서 종류별로 끌 수 있고, [detail]은 그 화면에 보인다. */
enum class Channel(val id: String, @StringRes val label: Int, val importance: Int, @StringRes val detail: Int? = null) {
    Waiting("waiting", R.string.channel_waiting, NotificationManager.IMPORTANCE_LOW, R.string.channel_waiting_detail),
    Transfer("transfer", R.string.channel_transfer, NotificationManager.IMPORTANCE_LOW),
    Request("request", R.string.channel_request, NotificationManager.IMPORTANCE_HIGH),
    Result("result", R.string.channel_result, NotificationManager.IMPORTANCE_DEFAULT),
}

fun Context.createNotificationChannels() {
    val channels = Channel.entries.map { channel ->
        NotificationChannel(channel.id, getString(channel.label), channel.importance).apply {
            description = channel.detail?.let(::getString)
        }
    }
    getSystemService(NotificationManager::class.java).createNotificationChannels(channels)
}

/** 누르면 앱이 열리는 알림. */
fun Context.notification(channel: Channel, title: String): NotificationCompat.Builder {
    // 아이콘을 누를 때와 같은 인텐트여야 이미 열린 화면이 있으면 그 화면으로 돌아간다.
    val launch = packageManager.getLaunchIntentForPackage(packageName)!!
    return NotificationCompat.Builder(this, channel.id)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle(title)
        .setContentIntent(PendingIntent.getActivity(this, 0, launch, PendingIntent.FLAG_IMMUTABLE))
}

/** 화면이 보이지 않는 동안 받기 요청과 받은 결과를 알림으로 보여 준다. */
class Notifier(private val context: Context, private val engine: HwikEngine) {
    private val notifications = context.getSystemService(NotificationManager::class.java)

    suspend fun run(isVisible: Flow<Boolean>): Unit = coroutineScope {
        // 화면이 보이면 같은 내용이 앱 안에 나타나므로 알림을 거둔다.
        val unseen = combine(engine.state, isVisible) { state, visible -> state.takeUnless { visible } }
        launch { unseen.map { it?.incoming }.distinctUntilChanged().collect(::showRequest) }
        launch { unseen.map { it?.messages.orEmpty() }.distinctUntilChanged().collect(::showMessages) }
        launch {
            val announced = HashSet<String>()
            combine(engine.state, isVisible, ::Pair).collect { (state, visible) ->
                for (transfer in state.transfers) {
                    if (!transfer.isIncoming || transfer.isActive || !announced.add(transfer.id)) continue
                    if (!visible && transfer.status != TransferStatus.Cancelled) showResult(transfer)
                }
            }
        }
    }

    private fun showRequest(request: IncomingRequest?) {
        if (request == null) return notifications.cancel(REQUEST_ID)
        val size = Formatter.formatShortFileSize(context, request.totalBytes)
        val files = if (request.fileCount == 1) {
            context.getString(R.string.one_file, request.firstName, size)
        } else {
            context.getString(R.string.many_files, request.firstName, request.fileCount - 1, size)
        }
        val accept = HwikReceiver.intentFor(context, HwikReceiver.ACCEPT, request.id)
        val decline = HwikReceiver.intentFor(context, HwikReceiver.DECLINE, request.id)
        val notification = context.notification(Channel.Request, context.getString(R.string.files_from, request.sender))
            .setContentText(files)
            .addAction(0, context.getString(R.string.decline), decline)
            .addAction(0, context.getString(R.string.accept), accept)
            .setDeleteIntent(decline) // 밀어서 지우면 거절로 본다. 그러지 않으면 상대가 계속 기다린다.
            .setGroup(Channel.Request.id) // 다른 알림과 한데 묶이면 버튼이 접혀서 보이지 않는다.
        notifications.notify(REQUEST_ID, notification.build())
    }

    private fun showMessages(messages: List<ReceivedMessage>) {
        if (messages.isEmpty()) return notifications.cancel(MESSAGE_ID)
        val title = messages.singleOrNull()?.let { context.getString(R.string.message_from, it.sender) }
            ?: context.getString(R.string.many_messages, messages.size)
        val text = messages.joinToString("\n") { it.text }
        val notification = context.notification(Channel.Result, title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
        notifications.notify(MESSAGE_ID, notification.build())
    }

    private fun showResult(transfer: Transfer) {
        val missing = transfer.fileCount - transfer.doneFiles
        val text = when {
            transfer.doneFiles == 0 -> context.getString(R.string.receive_failed)
            missing == 0 -> context.getString(R.string.received, transfer.doneFiles)
            else -> context.getString(R.string.received_partly, transfer.doneFiles, missing)
        }
        val notification = context.notification(Channel.Result, transfer.peer).setContentText(text).setAutoCancel(true)
        if (transfer.doneFiles > 0) {
            val downloads = Intent(DownloadManager.ACTION_VIEW_DOWNLOADS)
            notification.setContentIntent(PendingIntent.getActivity(context, 0, downloads, PendingIntent.FLAG_IMMUTABLE))
        }
        notifications.notify(transfer.id, RESULT_ID, notification.build())
    }

    // 1번과 5번은 HwikService의 알림이다.
    private companion object {
        const val REQUEST_ID = 2
        const val MESSAGE_ID = 3
        const val RESULT_ID = 4
    }
}
