package com.sendub.app

enum class ConfigurationCommitResult { SAVED, ROLLED_BACK, FAILED_CLOSED }

object ConfigurationCommitPolicy {
    fun commit(snapshot: Map<String, Any?>, write: () -> Boolean,
        restore: (Map<String, Any?>) -> Boolean, failClosed: () -> Unit): ConfigurationCommitResult {
        if (runCatching(write).getOrDefault(false)) return ConfigurationCommitResult.SAVED
        if (runCatching { restore(snapshot) }.getOrDefault(false)) return ConfigurationCommitResult.ROLLED_BACK
        failClosed()
        return ConfigurationCommitResult.FAILED_CLOSED
    }
}
