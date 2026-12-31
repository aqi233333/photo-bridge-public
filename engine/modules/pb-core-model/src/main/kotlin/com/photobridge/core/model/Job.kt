package com.photobridge.core.model

enum class JobKind { IMPORT, RENDER_EXPORT, PUBLISH, LAB, BATCH_REGISTER, RAW_FINAL }

enum class JobState {
    PENDING,
    RUNNING,
    WAITING_DEVICE,
    WAITING_RESOURCE,
    WAITING_INPUT,
    NEEDS_CONFIRMATION,
    SUCCEEDED,
    FAILED,
    CANCELLED,
}

data class RunToken(
    val jobId: String,
    val runId: String,
    val generation: Long,
)

data class ClaimedJob(
    val token: RunToken,
    val kind: JobKind,
    val payload: String,
    val attempt: Int,
)
