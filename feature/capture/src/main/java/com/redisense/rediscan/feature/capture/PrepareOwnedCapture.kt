package com.redisense.rediscan.feature.capture

/** Preparation cannot trigger acquisition retries; release its buffer on every exit path. */
internal suspend fun <T : AutoCloseable, R> prepareOwnedCapture(input: T, prepare: suspend (T) -> R): R =
    try { prepare(input) } finally { input.close() }
