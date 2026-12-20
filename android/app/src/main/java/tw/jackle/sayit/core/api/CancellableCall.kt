package tw.jackle.sayit.core.api

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.Response

/** 同步執行請求；協程取消時立刻中斷連線，已取消的錄音不會繼續上傳。 */
internal suspend fun <T> Call.executeCancellable(read: (Response) -> T): T = coroutineScope {
    val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
        try {
            awaitCancellation()
        } finally {
            cancel()
        }
    }
    try {
        execute().use(read)
    } finally {
        watcher.cancel()
    }
}
