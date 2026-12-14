package com.privacy.agent.util

import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.text.TextUtils
import com.privacy.agent.accessibility.PrivacyAgentAccessibilityService

object AccessibilityUtils {

    enum class ServiceState {
        /** 系统开关已开且服务实例已连接，可执行任务 */
        READY,
        /** 系统开关已开但实例未连接（刚开启、被系统回收等） */
        ENABLED_NOT_CONNECTED,
        /** 系统开关已关但实例仍残留（假死/状态不同步） */
        STALE_INSTANCE,
        /** 未开启 */
        DISABLED
    }

    fun getServiceState(context: Context): ServiceState {
        val systemEnabled = isEnabledInSettings(context)
        val connected = PrivacyAgentAccessibilityService.instance != null
        return when {
            systemEnabled && connected -> ServiceState.READY
            systemEnabled && !connected -> ServiceState.ENABLED_NOT_CONNECTED
            !systemEnabled && connected -> ServiceState.STALE_INSTANCE
            else -> ServiceState.DISABLED
        }
    }

    fun isReadyForAgent(context: Context): Boolean {
        return getServiceState(context) == ServiceState.READY
    }

    fun isEnabledInSettings(context: Context): Boolean {
        val enabledServices = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        if (enabledServices.isBlank()) return false

        val expected = ComponentName(
            context,
            PrivacyAgentAccessibilityService::class.java
        ).flattenToString()

        return TextUtils.SimpleStringSplitter(':').let { splitter ->
            splitter.setString(enabledServices)
            generateSequence { if (splitter.hasNext()) splitter.next() else null }
                .any { it.equals(expected, ignoreCase = true) }
        }
    }
}
