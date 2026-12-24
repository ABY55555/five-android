import java.util.Locale

enum class SecurityDecision {
    ALLOW,
    REQUIRE_CONFIRMATION,
    HARD_BLOCK
}

data class SecurityCheckResult(
    val decision: SecurityDecision,
    val reason: String
)

object FiveSecurityGuard {
    private val blockedPackages = setOf(
        "com.google.android.apps.nbu.paisa.user", // Google Pay
        "com.phonepe.app",                        // PhonePe
        "net.one97.paytm",                        // Paytm
        "in.org.npci.upiapp",                     // BHIM
        "com.csam.icici.bank.imobile",
        "com.sbi.lotusintouch",
        "com.snapwork.hdfc",
        "com.axis.mobile"
    )

    private val hardBlockedKeywords = listOf(
        "upi pin", "enter pin", "atm pin", "mpin", "cvv",
        "enter otp", "otp", "one time password", "authorize payment",
        "pay now", "confirm payment", "bank password", "netbanking password"
    )

    private val confirmationKeywords = listOf(
        "send message", "send whatsapp", "send sms", "call ",
        "dial ", "delete", "remove", "uninstall", "transfer",
        "send money", "post", "publish", "email"
    )

    fun isProtectedBankingPackage(packageName: String?): Boolean {
        if (packageName.isNullOrBlank()) return false
        val pkg = packageName.lowercase(Locale.ROOT)
        return blockedPackages.any { pkg == it || pkg.contains("bank") || pkg.contains("upi") }
    }

    fun evaluate(
        actionType: String,
        targetPackage: String?,
        spokenOrGoalText: String?,
        nodeTextOrDesc: String? = null
    ): SecurityCheckResult {
        val combined = listOfNotNull(actionType, spokenOrGoalText, nodeTextOrDesc)
            .joinToString(" ")
            .lowercase(Locale.ROOT)

        if (isProtectedBankingPackage(targetPackage)) {
            return SecurityCheckResult(
                SecurityDecision.HARD_BLOCK,
                "Blocked on protected banking/payment app ($targetPackage)."
            )
        }

        if (hardBlockedKeywords.any { combined.contains(it) }) {
            return SecurityCheckResult(
                SecurityDecision.HARD_BLOCK,
                "Hard-blocked: FIVE never automates UPI PINs, OTPs, CVVs, or payment authorization."
            )
        }

        val normalizedAction = actionType.lowercase(Locale.ROOT)
        val requiresConfirm = normalizedAction in setOf("send", "call", "delete", "pay") ||
            confirmationKeywords.any { combined.contains(it) }

        if (requiresConfirm) {
            return SecurityCheckResult(
                SecurityDecision.REQUIRE_CONFIRMATION,
                "Confirmation required before executing: $actionType"
            )
        }

        return SecurityCheckResult(SecurityDecision.ALLOW, "Safe action.")
    }
}
