package online.liukoushuiblog.hub.core.util

import kotlinx.coroutines.CancellationException

/**
 * 协程感知型 runCatching
 * 关键安全规则: CancellationException 属于结构化并发流程控制信号，绝不可被捕获包装为 Result.failure。
 * 此函数确保 CancellationException 始终直接重抛，同时安全捕获业务与系统异常。
 */
inline fun <T, R> T.runCatchingCancellable(block: T.() -> R): Result<R> {
    return try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        Result.failure(e)
    }
}

inline fun <R> runCatchingCancellable(block: () -> R): Result<R> {
    return try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        Result.failure(e)
    }
}
