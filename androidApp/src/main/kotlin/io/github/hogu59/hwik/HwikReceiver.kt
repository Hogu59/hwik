package io.github.hogu59.hwik

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** 알림의 버튼을 처리하고, 재부팅하거나 앱을 업데이트한 뒤에도 `앱을 닫아도 받기`를 이어 간다. */
class HwikReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val engine = (context.applicationContext as HwikApplication).engine
        when (intent.action) {
            ACCEPT -> engine.answerIncoming(intent.identifier.orEmpty(), accept = true)
            DECLINE -> engine.answerIncoming(intent.identifier.orEmpty(), accept = false)
            TURN_OFF -> engine.setAlwaysReceive(false)
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED ->
                if (engine.state.value.alwaysReceive) HwikService.start(context)
        }
    }

    companion object {
        const val ACCEPT = "io.github.hogu59.hwik.ACCEPT"
        const val DECLINE = "io.github.hogu59.hwik.DECLINE"
        const val TURN_OFF = "io.github.hogu59.hwik.TURN_OFF"

        /** 요청마다 다른 인텐트를 만들어, 사라진 요청의 알림을 눌러도 새 요청에 답하지 않게 한다. */
        fun intentFor(context: Context, action: String, requestId: String? = null): PendingIntent {
            val intent = Intent(context, HwikReceiver::class.java).setAction(action).setIdentifier(requestId)
            return PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE)
        }
    }
}
