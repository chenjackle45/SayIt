package tw.jackle.sayit.ui

internal const val MOVE_PHONE = "可以移開手機了"
internal const val SYNC_SUCCESS = "同步完成"
private val captions = listOf(
    "在電腦選「同步到手機」\n按「顯示同步碼」",
    "點「開始掃碼」\n相機權限請按「允許」",
    "保持對準電腦上的同步碼\n等「$MOVE_PHONE」",
    "看到提示再移開手機\n確認「$SYNC_SUCCESS」",
)
internal val syncSteps = captions.joinToString("\n")

internal fun syncDuration(lesson: Boolean) = if (lesson) 8640 else 4000

internal class SyncFrame(time: Float, lesson: Boolean, reduced: Boolean) {
    // 沿用每單位 8 秒的分鏡，只在完整教學的成功畫面多停 640ms。
    private val duration = syncDuration(lesson) / 8000f
    private val t = if (reduced) .705f * minOf(duration, 1f) else time * duration
    val enter = if (lesson) ease(.22f, .26f) - ease(1.03f, 1.06f) else 0f
    val codeAlpha = if (t < .16f) 0f else 1f - ease(duration - .04f, duration - .02f)
    val buttonAlpha = if (t < .16f) 1f else ease(duration - .02f, duration)
    val press = if (t < .16f) ease(.12f, .15f) else 0f
    val travel = if (t < .16f) 1 - ease(.025f, .12f) else 1f
    val permission = t >= .405f
    val tap = if (permission) ease(.47f, .50f) else ease(.37f, .405f)
    val step = when {
        !lesson || t < .22f || t >= 1.06f -> 0
        t < .50f -> 1
        t < .76f -> 2
        else -> 3
    }
    val caption = if (reduced) syncSteps else captions[step]
    val offset = 1f - ease(.50f, .65f) + ease(.82f, .88f)
    val collecting = t >= .65f
    val scanLabel = when {
        !collecting -> "對準同步碼"
        t < .76f -> "收齊中"
        t < .88f -> MOVE_PHONE
        else -> SYNC_SUCCESS
    }
    val progress = ((t - .65f) / (.76f - .65f)).coerceIn(0f, 1f)
    val page = (progress * 4).toInt().coerceAtMost(3)

    fun ease(start: Float, end: Float): Float {
        val x = ((t - start) / (end - start)).coerceIn(0f, 1f)
        return x * x * (3f - 2f * x)
    }
}
