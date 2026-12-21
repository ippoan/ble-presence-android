package org.ippoan.blepresence

import android.os.Handler
import android.os.Looper

/** サービスと画面のあいだで状態を受け渡す。リスナーは常にメインスレッドで呼ぶ。 */
object AdvertiseState {
    sealed class Status {
        object Stopped : Status()
        object Advertising : Status()
        data class Failed(val errorCode: Int) : Status()
    }

    private val main = Handler(Looper.getMainLooper())
    private val listeners = mutableSetOf<(Status) -> Unit>()

    @Volatile
    var status: Status = Status.Stopped
        private set

    fun set(s: Status) {
        main.post {
            status = s
            listeners.toList().forEach { it(s) }
        }
    }

    fun addListener(l: (Status) -> Unit) {
        listeners.add(l)
        l(status)
    }

    fun removeListener(l: (Status) -> Unit) {
        listeners.remove(l)
    }
}
