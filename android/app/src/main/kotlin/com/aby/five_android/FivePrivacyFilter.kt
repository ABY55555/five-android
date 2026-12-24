import android.view.accessibility.AccessibilityNodeInfo
import java.util.Locale

object FivePrivacyFilter {
    private val sensitiveLabelHints = listOf(
        "password", "passcode", "pin", "upi pin", "mpin",
        "otp", "one-time password", "verification code", "security code",
        "cvv", "cvc", "card number", "account number", "ifsc", "routing number"
    )

    private val otpDigitPattern = Regex("""\b\d{4,8}\b""")

    fun sanitizeNodeText(node: AccessibilityNodeInfo): Pair<String, String> {
        val rawText = node.text?.toString().orEmpty()
        val rawDesc = node.contentDescription?.toString().orEmpty()

        val combinedHints = "$rawText $rawDesc".lowercase(Locale.ROOT)
        val isPasswordField = node.isPassword
        val looksSensitiveLabel = sensitiveLabelHints.any { combinedHints.contains(it) }

        if (isPasswordField) {
            return Pair("[REDACTED_PASSWORD]", if (rawDesc.isNotBlank()) "[REDACTED_PASSWORD_FIELD]" else "")
        }

        val safeText = when {
            looksSensitiveLabel && rawText.isNotBlank() -> "[REDACTED_SENSITIVE]"
            looksSensitiveLabel -> rawText
            otpDigitPattern.containsMatchIn(rawText) &&
                combinedHints.contains("code") -> "[REDACTED_OTP]"
            else -> rawText
        }

        val safeDesc = if (looksSensitiveLabel && rawDesc.any { it.isDigit() }) {
            "[REDACTED_SENSITIVE_DESC]"
        } else {
            rawDesc
        }

        return Pair(safeText, safeDesc)
    }
}
