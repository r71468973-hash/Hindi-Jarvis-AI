package com.agentic91.hindijarvis.data

enum class Role { USER, ASSISTANT, ERROR }

data class ChatMessage(
    val role: Role,
    val text: String,
    val id: Long = System.nanoTime(),
    val timeMillis: Long = System.currentTimeMillis()
)
