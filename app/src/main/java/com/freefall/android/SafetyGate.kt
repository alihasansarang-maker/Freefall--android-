package com.freefall.android

import java.util.Locale

data class RiskVerdict(
    val isRisky: Boolean,
    val reason: String
)

/**
 * Local deterministic safety gate inspired by Freefall Desktop's safety/gate.py.
 * Runs AFTER the model writes an action and BEFORE Accessibility executes it,
 * so the gate works identically regardless of which Gemini / OpenRouter model is chosen.
 */
object SafetyGate {

    private val paymentKeywords = listOf(
        "pay", "payment", "upi", "gpay", "phonepe", "paytm", "bhim",
        "checkout", "buy now", "place order", "confirm order", "transfer",
        "bank", "credit card", "debit card", "cvv", "otp", "paise bhej", "rupay"
    )

    private val destructiveKeywords = listOf(
        "delete", "remove", "uninstall", "erase", "format", "factory reset",
        "clear all", "permanently", "trash", "wipe", "hatao", "mita do"
    )

    private val messagingKeywords = listOf(
        "send", "send message", "post", "publish", "submit", "forward",
        "reply", "bhej", "bhejo", "confirm send"
    )

    private val credentialKeywords = listOf(
        "password", "passcode", "pin", "login", "sign in", "secret", "api key"
    )

    fun evaluate(action: AgentAction, nodeLabel: String?): RiskVerdict {
        val combined = buildString {
            append(action.type).append(' ')
            append(action.targetLabel ?: "").append(' ')
            append(action.text ?: "").append(' ')
            append(nodeLabel ?: "")
        }.lowercase(Locale.ROOT)

        paymentKeywords.firstOrNull { combined.contains(it) }?.let { kw ->
            return RiskVerdict(true, "Payment/financial action detected ('$kw'): ${describe(action, nodeLabel)}")
        }

        destructiveKeywords.firstOrNull { combined.contains(it) }?.let { kw ->
            return RiskVerdict(true, "Delete/destructive action detected ('$kw'): ${describe(action, nodeLabel)}")
        }

        credentialKeywords.firstOrNull { combined.contains(it) }?.let { kw ->
            return RiskVerdict(true, "Password/credential field detected ('$kw'): ${describe(action, nodeLabel)}")
        }

        if (action.type == "tap") {
            messagingKeywords.firstOrNull { combined.contains(it) }?.let { kw ->
                return RiskVerdict(true, "Send/submit action detected ('$kw'): ${describe(action, nodeLabel)}")
            }
        }

        return RiskVerdict(false, "")
    }

    private fun describe(action: AgentAction, nodeLabel: String?): String {
        val target = nodeLabel?.takeIf { it.isNotBlank() } ?: action.targetLabel ?: "screen control"
        return when (action.type) {
            "tap" -> "Tap \"$target\""
            "type" -> "Type text into \"$target\""
            else -> "${action.type} ($target)"
        }
    }
}
