package com.redisense.rediscan.core.sync

import kotlinx.serialization.Serializable

@Serializable
enum class EntityType { folder, document, page, signature, signaturePlacement }
