package com.sendub.app

data class ValidatedConfiguration(val ip: String, val port: Int)
enum class ReceiverAction { NONE, STOP, RESTART }

object ConfigurationPolicy {
    fun validate(sender: Boolean, ip: String, port: String): ValidatedConfiguration? {
        if (!port.matches(Regex("[0-9]{1,5}"))) return null
        val number = port.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        if (sender && !isIpv4(ip)) return null
        return ValidatedConfiguration(ip, number)
    }

    fun isIpv4(ip: String): Boolean {
        val parts = ip.split('.')
        return parts.size == 4 && parts.all {
            it.matches(Regex("0|[1-9][0-9]{0,2}")) && (it.toIntOrNull() ?: 256) in 0..255
        }
    }

    fun receiverAction(sender: Boolean, running: Boolean, listenerChanged: Boolean): ReceiverAction = when {
        sender -> ReceiverAction.STOP
        running && listenerChanged -> ReceiverAction.RESTART
        else -> ReceiverAction.NONE
    }
}
