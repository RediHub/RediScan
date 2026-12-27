package com.redisense.rediscan.sync.gdrive

enum class NetworkTransport { WIFI, CELLULAR, OTHER }

/** SPEC.md §10.1 — "8 MB on Wi-Fi, 1 MB on cellular," both multiples of the required 256 KB. */
fun chunkSizeBytes(transport: NetworkTransport): Long =
    if (transport == NetworkTransport.WIFI) 8L * 1024 * 1024 else 1L * 1024 * 1024
