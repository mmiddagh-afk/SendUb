package com.sendub.app

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class SendUbAccessibilityService : AccessibilityService() {
    companion object {
        private val active = MutableStateFlow(false)
        val isServiceActiveFlow: StateFlow<Boolean> = active.asStateFlow()
        fun isAccessibilityEnabled(context: Context): Boolean {
            val expected = ComponentName(context, SendUbAccessibilityService::class.java)
            return Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
                ?.split(':')?.any { ComponentName.unflattenFromString(it) == expected } == true
        }
    }
    private val policy = DestinationCapturePolicy()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var sampleJob: Job? = null
    private var generation = 0L
    override fun onServiceConnected() { super.onServiceConnected(); active.value = true }
    override fun onUnbind(intent: Intent?): Boolean { active.value = false; return super.onUnbind(intent) }
    private fun enabled(): Boolean {
        val p = getSharedPreferences("sendub_prefs", Context.MODE_PRIVATE)
        return p.getBoolean("is_sender_mode", true) && p.getBoolean("capture_enabled", false)
    }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString() ?: return
        val prefs = getSharedPreferences("sendub_prefs", Context.MODE_PRIVATE)
        policy.onPackage(pkg, prefs.getBoolean("is_sender_mode", true), prefs.getBoolean("capture_enabled", false), SystemClock.elapsedRealtime())
        generation++
        sampleJob?.cancel()
        if (!policy.isArmed(pkg, SystemClock.elapsedRealtime()) || !enabled()) return
        val root = rootInActiveWindow ?: return
        val payload = try {
            if (root.packageName?.toString() != pkg) null else DestinationCapturePolicy.extract(pkg, fields(root))
        } finally { root.recycle() }
        if (payload == null) { policy.clearCandidate(); return }
        policy.stable(payload, SystemClock.elapsedRealtime())
        val expectedGeneration = generation
        val expectedEpoch = SenderDispatcher.currentEpoch()
        sampleJob = scope.launch {
            delay(550)
            if (generation != expectedGeneration || !enabled() || !policy.isArmed(pkg, SystemClock.elapsedRealtime())) return@launch
            val current = rootInActiveWindow ?: return@launch
            val verified = try {
                if (current.packageName?.toString() != pkg) null else DestinationCapturePolicy.extract(pkg, fields(current))
            } finally { current.recycle() }
            if (verified != payload || !policy.stable(payload, SystemClock.elapsedRealtime())) return@launch
            if (SenderDispatcher.currentEpoch() != expectedEpoch) { policy.resetWindow(); return@launch }
            if (!policy.begin(payload, SystemClock.elapsedRealtime())) return@launch
            SenderDispatcher.dispatchIfCurrent(applicationContext, payload.copy(rawUri = null), expectedEpoch) { result ->
                policy.complete(payload, result.isSuccess, SystemClock.elapsedRealtime())
                if (result.isSuccess) policy.resetWindow()
                // Recent driver events do not prove launch attribution. Never issue global BACK
                // from this heuristic, even after ACK: manual Maps could be foreground now.
            }
        }
    }
    private fun fields(root: AccessibilityNodeInfo): List<DestinationField> {
        val result = mutableListOf<DestinationField>()
        var visited = 0
        var truncated = false
        fun walk(node: AccessibilityNodeInfo, depth: Int) {
            if (depth > 14 || visited++ >= 300) { truncated = true; return }
            if (node.isVisibleToUser) result.add(DestinationField(node.viewIdResourceName, node.text?.toString(), node.isShowingHintText))
            if (node.childCount > 100) truncated = true
            for (i in 0 until minOf(node.childCount, 100)) {
                val child = node.getChild(i) ?: continue
                try { walk(child, depth + 1) } finally { child.recycle() }
            }
        }
        walk(root, 0)
        return if (truncated) emptyList() else result
    }
    override fun onInterrupt() { generation++; sampleJob?.cancel(); policy.resetWindow() }
    override fun onDestroy() { active.value = false; scope.cancel(); super.onDestroy() }
}
