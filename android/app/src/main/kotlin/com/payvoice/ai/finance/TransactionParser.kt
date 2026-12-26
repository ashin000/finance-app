package com.payvoice.ai.finance

/**
 * Pure, Android-free parsing rules for financial notifications.
 *
 * Precision is valued over recall: a notification only becomes a transaction when the text
 * carries an explicit *completed* credit/debit verb AND a currency amount that can be tied
 * to that verb. Phone numbers, OTPs, reference/UTR numbers, masked account digits, balances,
 * reward points, dates and quantities are excluded explicitly, so chat messages and
 * promotional SMS never turn into spend.
 */
object TransactionParser {

    /** Parsed results below this confidence are discarded. */
    const val MIN_CONFIDENCE = 60

    enum class Channel { UPI_APP, BANK_APP, SMS, UNSUPPORTED }

    data class Result(
        val amount: Double,
        val type: String,
        val sender: String,
        val receiver: String,
        val merchant: String,
        val bank: String,
        val upiApp: String,
        val notificationText: String,
        val confidence: Int
    )

    // ---------------------------------------------------------------- channels

    private val UPI_APP_PACKAGES = mapOf(
        "com.google.android.apps.nbu.paisa.user" to "Google Pay",
        "com.google.android.apps.nbu.paisa.merchant" to "Google Pay Business",
        "com.phonepe.app" to "PhonePe",
        "com.phonepe.business" to "PhonePe Business",
        "net.one97.paytm" to "Paytm",
        "in.org.npci.upiapp" to "BHIM",
        "com.amazon.mShop.android.shopping" to "Amazon Pay",
        "co.cred.android" to "CRED",
        "com.mobikwik_new" to "MobiKwik",
        "com.freecharge.android" to "Freecharge",
        "money.super.payments" to "Super Money",
        "com.naviapp" to "Navi",
        "com.whatsapp.payments" to "WhatsApp Pay"
    )

    private val BANK_APP_PACKAGES = mapOf(
        "com.sbi.upi" to "SBI",
        "com.sbi.SBIOnyx" to "SBI",
        "com.sbi.yono" to "SBI YONO",
        "com.sbi.lotusintouch" to "SBI YONO",
        "com.snapwork.hdfc" to "HDFC Bank",
        "com.hdfcbank.smartbuy" to "HDFC Bank",
        "com.csg.icici" to "ICICI Bank",
        "com.icicibank.imobile" to "ICICI iMobile",
        "com.axis.mobile" to "Axis Bank",
        "com.msf.kbank.mobile" to "Kotak Bank",
        "com.canarabank.mobility" to "Canara Bank",
        "com.indianbank.mobilebanking" to "Indian Bank",
        "com.infrasofttech.indianbankmobile" to "Indian Bank",
        "com.unionbank.corporate" to "Union Bank",
        "com.unionbank.retail" to "Union Bank",
        "com.fedmobile" to "Federal Bank",
        "com.bankofbaroda.mconnect" to "Bank of Baroda",
        "com.pnb.pnbone" to "Punjab National Bank",
        "com.idfcfirstbank.optimus" to "IDFC First Bank",
        "com.rblbank.mobank" to "RBL Bank",
        "com.bandhanbank.mbanking" to "Bandhan Bank"
    )

    private val SMS_PACKAGES = setOf(
        "com.google.android.apps.messaging",
        "com.samsung.android.messaging",
        "com.android.mms",
        "com.android.messaging",
        "com.miui.smsextra",
        "com.oneplus.mms",
        "com.motorola.messaging"
    )

    /**
     * Classifies the source app. Unknown packages are rejected unless the package id itself
     * names a bank or UPI - the previous `contains("pay")` style matching let unrelated
     * shopping, chat and game apps through.
     */
    fun channelFor(packageName: String): Channel {
        if (SMS_PACKAGES.contains(packageName)) return Channel.SMS
        if (UPI_APP_PACKAGES.containsKey(packageName)) return Channel.UPI_APP
        if (BANK_APP_PACKAGES.containsKey(packageName)) return Channel.BANK_APP

        val lower = packageName.lowercase()
        val looksLikeBank = Regex("""(^|\.)[a-z0-9_]*(bank|upi)[a-z0-9_]*(\.|$)""").containsMatchIn(lower)
        return if (looksLikeBank) Channel.BANK_APP else Channel.UNSUPPORTED
    }

    fun isSupportedPackage(packageName: String): Boolean =
        channelFor(packageName) != Channel.UNSUPPORTED

    fun appNameFor(packageName: String): String =
        UPI_APP_PACKAGES[packageName]
            ?: BANK_APP_PACKAGES[packageName]
            ?: when (channelFor(packageName)) {
                Channel.SMS -> "SMS Alert"
                else -> "Bank App"
            }

    // ------------------------------------------------------------ sender trust

    /** Entity ids used by Indian banks/PSPs inside DLT sender headers. */
    private val KNOWN_SENDER_IDS = listOf(
        "SBI", "HDFC", "ICICI", "AXIS", "KOTAK", "CANBNK", "CANARA", "INDBNK", "IOB",
        "UNIONB", "UBIN", "FEDBNK", "BOBIBN", "BARODA", "PNBSMS", "PUNJAB", "IDFC",
        "RBLBNK", "INDUS", "YESBNK", "CITIBK", "HSBC", "AUBANK", "BOIIND", "CBIN",
        "UCOBNK", "PAYTM", "PHONPE", "GPAY", "BHIM", "UPI", "ATMSBI", "SBIUPI", "SBICRD",
        "AMZPAY", "CRED", "SLICE", "JUPITR", "FINO", "AIRBNK", "NPCI"
    )

    private val BANK_NAME_HINTS = listOf(
        "bank", "sbi", "hdfc", "icici", "axis", "kotak", "canara", "indian bk", "union b",
        "federal", "baroda", "pnb", "idfc", "rbl", "indusind", "yes bk", "paytm", "phonepe",
        "google pay", "gpay", "bhim", "upi", "card alert", "txn alert"
    )

    /**
     * SMS is the noisiest channel: only DLT/TRAI sender headers (AX-HDFCBK, VM-SBIINB-S) or
     * labels that explicitly name a bank are trusted. Anything that is or contains a phone
     * number, and any ordinary contact name, is rejected.
     */
    fun isTrustedSmsSender(sender: String?): Boolean {
        if (sender.isNullOrBlank()) return false
        val raw = sender.trim()
        if (raw.startsWith("+")) return false

        val compact = raw.replace(Regex("""[\s()]"""), "")
        // Plain numbers, short codes and anything carrying a phone number are personal senders.
        if (compact.matches(Regex("""^\d+$"""))) return false
        if (Regex("""\d{6,}""").containsMatchIn(compact.replace("-", ""))) return false

        // DLT header: two letter operator prefix + entity id (+ optional category suffix).
        if (compact.matches(Regex("""^[A-Za-z]{2}-[A-Za-z0-9]{3,10}(-[A-Za-z]{1,2})?$"""))) return true

        // Some OEMs surface only the entity id.
        val upper = compact.uppercase()
        if (compact.matches(Regex("""^[A-Za-z]{4,10}$""")) && KNOWN_SENDER_IDS.any { upper.contains(it) }) return true

        val lower = raw.lowercase()
        return BANK_NAME_HINTS.any { lower.contains(it) }
    }

    // ------------------------------------------------------------------ spam

    private val HARD_SPAM_PHRASES = listOf(
        "up to", "upto", "chance to", "stand a chance", "lucky winner", "use code",
        "apply coupon", "promo code", "gift voucher", "gift card", "reward points",
        "cashback points", "bonus points", "supercoins", "scratch card", "pre-approved",
        "pre approved", "approved for", "valid till", "valid until", "expires on",
        "expiring soon", "refer and earn", "refer & earn", "invite friends", "refer a friend",
        "will be credited", "will be debited", "will be deposited", "would be credited",
        "can get", "to win", "spin to", "play to", "scratch to", "instant cash loan",
        "get instant loan", "increase your limit", "credit limit up to", "apply now",
        "click here", "t&c apply", "terms apply", "unsubscribe", "sale is live",
        "shop now", "book now", "limited period", "hurry"
    )

    /**
     * Unambiguous marketing phrasing. An offer stays an offer even when the message quotes a
     * real account number, so these are decisive on their own.
     */
    private val OFFER_PHRASES = listOf(
        "offer", "discount", "promo", "coupon", "voucher", "on your next", "on orders",
        "min order", "minimum order", "order above", "new user", "sign up", "signup",
        "cashback on", "congratulations", "lucky", "jackpot", "assured", "eligible for",
        "plan starting", "no cost emi", "loan"
    )

    /** Softer marketing words - only decisive when nothing identifies a bank account. */
    private val OFFER_WORDS = listOf("reward", "bonus", "deal", "sale", "subscribe", "scheme", "shopping")

    /**
     * Offers lead with the call to action ("Get cashback of Rs.100"), whereas a real payee
     * name follows the amount ("paid Rs.300 to Free Bird Cafe"), so this is only applied to
     * the text preceding the amount.
     */
    private val OFFER_LEAD = Regex(
        """\b(get|win|earn|claim|flat|free|avail|unlock|grab)\b""",
        RegexOption.IGNORE_CASE
    )

    /** Marketing copy that no amount of transaction wording should rescue. */
    fun isHardSpam(lowerText: String): Boolean = HARD_SPAM_PHRASES.any { lowerText.contains(it) }

    // -------------------------------------------------------- transaction state

    private val NOT_COMPLETED = listOf(
        "failed", "declined", "unsuccessful", "pending", "reversed", "cancelled", "canceled",
        "requested", "has requested", "is requesting", "initiated", "processing",
        "in progress", "awaiting", "scheduled", "will be", "due on", "due by", "reminder",
        "statement is", "e-statement", "autopay set", "mandate"
    )

    fun isCompletedTransaction(lowerText: String): Boolean =
        NOT_COMPLETED.none { lowerText.contains(it) }

    // ------------------------------------------------------------------ verbs

    private val CREDIT_VERB = Regex(
        """\b(credited|received|deposited|refunded|refund|cashback|added\s+to)\b""",
        RegexOption.IGNORE_CASE
    )
    private val CREDIT_PHRASE = Regex(
        """\b(?:sent|paid|transferred)\s+(?:money\s+)?(?:to\s+)?you(?:r\s+a/c|r\s+account)?\b""",
        RegexOption.IGNORE_CASE
    )
    private val DEBIT_VERB = Regex(
        """\b(debited|debit|spent|withdrawn|withdrawal|purchased|purchase|charged|paid|sent|transferred|transfer|payment)\b""",
        RegexOption.IGNORE_CASE
    )

    private data class VerbHit(val index: Int, val isCredit: Boolean)

    private fun findVerbs(text: String): List<VerbHit> {
        val hits = mutableListOf<VerbHit>()
        CREDIT_VERB.findAll(text).forEach { hits += VerbHit(it.range.first, true) }

        val creditPhraseRanges = CREDIT_PHRASE.findAll(text).map { it.range }.toList()
        creditPhraseRanges.forEach { hits += VerbHit(it.first, true) }

        DEBIT_VERB.findAll(text).forEach { m ->
            // "paid you" / "sent to you" is money coming in - don't count it twice.
            val insideCreditPhrase = creditPhraseRanges.any { m.range.first >= it.first && m.range.first <= it.last }
            if (!insideCreditPhrase) hits += VerbHit(m.range.first, false)
        }
        return hits.sortedBy { it.index }
    }

    // ---------------------------------------------------------------- evidence

    private val MASKED_ACCOUNT = Regex("""(?:[xX*]{2,}|ending\s+)\s*\d{3,6}\b""")
    private val ACCOUNT_WORD = Regex("""\b(a/c|ac|acct|account|card|wallet|vpa|upi)\b""", RegexOption.IGNORE_CASE)
    private val REF_MARKER = Regex(
        """\b(ref(?:erence)?(?:\s*(?:no|id|num|number))?|utr|rrn|txn(?:\s*id)?|transaction\s*(?:id|no)|upi\s*ref|imps|neft|rtgs)\b""",
        RegexOption.IGNORE_CASE
    )

    // ------------------------------------------------------------------ amount

    private val NUMBER = Regex("""\d[\d,]*(?:\.\d{1,2})?""")
    private val CURRENCY_BEFORE = Regex("""(?:rs\.?|inr|₹|rupees)\s*$""", RegexOption.IGNORE_CASE)
    private val CURRENCY_AFTER = Regex("""^\s*(?:rs\.?|inr|rupees|/-)""", RegexOption.IGNORE_CASE)
    private val BALANCE_BEFORE = Regex(
        """\b(bal|balance|avl|available|avbl|limit|outstanding|due|o/s|minimum|min\s+due|total\s+due|emi\s+of)\b[^\d]{0,14}$""",
        RegexOption.IGNORE_CASE
    )
    // Word alternatives are anchored with \b so that "paid 500" is not mistaken for an id
    // reference just because "paid" ends in "id".
    private val IDENTIFIER_BEFORE = Regex(
        """(?:[xX*#/-]|\+\d{1,3}|\b(?:no\.?|no:|number|id|ref|utr|rrn|otp|pin|code|password|a/c|ac|acct|account|card|vpa|upi|ending))\s*$""",
        RegexOption.IGNORE_CASE
    )
    private val UNIT_AFTER = Regex(
        """^\s*(?:points?|pts|coins?|%|percent|days?|hrs?|hours?|mins?|items?|kg|km|gb|mb|reward|times?)\b""",
        RegexOption.IGNORE_CASE
    )
    private val SECRET_BEFORE = Regex("""\b(otp|pin|code|password)\b""", RegexOption.IGNORE_CASE)
    private val DATE_LIKE = listOf(
        Regex("""\d{1,4}[-/.]\d{1,2}[-/.]\d{2,4}"""),
        Regex("""\d{1,2}[-\s](?:jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*(?:[-\s]\d{2,4})?""", RegexOption.IGNORE_CASE),
        Regex("""\d{1,2}:\d{2}(?::\d{2})?""")
    )

    private data class AmountCandidate(
        val value: Double,
        val start: Int,
        val hasCurrency: Boolean,
        val formatted: Boolean,
        val verbDistance: Int,
        val nearestVerbIsCredit: Boolean
    ) {
        val verbAdjacent: Boolean get() = verbDistance <= 40
        val score: Int
            get() = (if (hasCurrency) 50 else 0) +
                (if (verbAdjacent) 40 else 0) +
                (if (formatted) 10 else 0) +
                (40 - minOf(40, verbDistance / 2))
    }

    /**
     * Collects every number in the text and drops the ones that cannot be a transacted
     * amount: phone numbers, OTPs, masked account/card digits, reference numbers, dates,
     * balances and counted units.
     */
    private fun amountCandidates(text: String, verbs: List<VerbHit>): List<AmountCandidate> {
        if (verbs.isEmpty()) return emptyList()
        val dateRanges = DATE_LIKE.flatMap { re -> re.findAll(text).map { it.range }.toList() }
        val candidates = mutableListOf<AmountCandidate>()

        for (m in NUMBER.findAll(text)) {
            val raw = m.value
            val start = m.range.first
            val end = m.range.last + 1
            if (dateRanges.any { start >= it.first && start <= it.last }) continue

            val before = text.substring(maxOf(0, start - 22), start)
            val after = text.substring(end, minOf(text.length, end + 14))
            val digitsOnly = raw.replace(Regex("""[,.]"""), "")
            val hasCurrency = CURRENCY_BEFORE.containsMatchIn(before) || CURRENCY_AFTER.containsMatchIn(after)

            if (BALANCE_BEFORE.containsMatchIn(before)) continue
            if (!hasCurrency && IDENTIFIER_BEFORE.containsMatchIn(before)) continue
            if (!hasCurrency && UNIT_AFTER.containsMatchIn(after)) continue
            if (SECRET_BEFORE.containsMatchIn(before)) continue

            // Phone numbers and long identifiers are never amounts.
            val isPlainInteger = !raw.contains('.') && !raw.contains(',')
            if (isPlainInteger && digitsOnly.length == 10 && digitsOnly.first() in '6'..'9') continue
            if (isPlainInteger && digitsOnly.length >= 11) continue

            val value = raw.replace(",", "").toDoubleOrNull() ?: continue
            if (value <= 0.0 || !value.isFinite() || value > 100_000_000.0) continue

            val nearest = verbs.minByOrNull { verbDistance(it, start, end) } ?: continue
            candidates += AmountCandidate(
                value = value,
                start = start,
                hasCurrency = hasCurrency,
                formatted = raw.contains('.') || raw.contains(','),
                verbDistance = verbDistance(nearest, start, end),
                nearestVerbIsCredit = nearest.isCredit
            )
        }
        return candidates
    }

    private fun verbDistance(verb: VerbHit, start: Int, end: Int): Int =
        if (verb.index < start) start - verb.index else verb.index - end

    // ------------------------------------------------------------------- parse

    fun parse(title: String?, text: String, packageName: String): Result? {
        val channel = channelFor(packageName)
        if (channel == Channel.UNSUPPORTED) return null

        val combined = if (title.isNullOrEmpty()) text else "$title. $text"
        val cleanText = combined.replace(Regex("""\s+"""), " ").trim()
        if (cleanText.isEmpty()) return null
        val lower = cleanText.lowercase()

        if (isHardSpam(lower)) return null
        if (!isCompletedTransaction(lower)) return null
        if (channel == Channel.SMS && !isTrustedSmsSender(title)) return null

        val verbs = findVerbs(cleanText)
        if (verbs.isEmpty()) return null

        val best = amountCandidates(cleanText, verbs)
            .filter { it.hasCurrency || (it.verbAdjacent && it.formatted) }
            .maxByOrNull { it.score } ?: return null

        // Outside first-party app notifications a currency marker is mandatory: bank SMS
        // always prints Rs./INR/rupee symbol, so bare numbers there are refs or balances.
        if (channel != Channel.UPI_APP && !best.hasCurrency) return null

        val maskedAccount = MASKED_ACCOUNT.containsMatchIn(cleanText)
        val refMarker = REF_MARKER.containsMatchIn(cleanText)
        val accountWord = ACCOUNT_WORD.containsMatchIn(cleanText)
        val bankEvidence = accountWord && (maskedAccount || refMarker)

        // A real bank SMS identifies the account and prints a reference. Requiring both keeps
        // "I paid 500 rs" style chat messages out even when the sender header looks official.
        if (channel == Channel.SMS && !bankEvidence) return null

        // An amount sitting next to "cashback" is exactly how offers are written, so marketing
        // language is checked independently of how close the amount is to the verb.
        val beforeAmount = lower.substring(0, best.start)
        val isOffer = OFFER_PHRASES.any { lower.contains(it) } ||
            OFFER_LEAD.containsMatchIn(beforeAmount) ||
            (!bankEvidence && OFFER_WORDS.any { lower.contains(it) })
        if (isOffer) return null

        val isCredit = best.nearestVerbIsCredit
        val type = when {
            lower.contains("cashback") && isCredit -> "Cashback"
            lower.contains("refund") && isCredit -> "Refund"
            isCredit -> "Income"
            else -> "Expense"
        }

        var confidence = 40
        if (best.hasCurrency) confidence += 20
        if (best.verbAdjacent) confidence += 15
        if (maskedAccount) confidence += 10
        if (refMarker) confidence += 8
        confidence += when (channel) {
            Channel.UPI_APP -> 10
            Channel.BANK_APP -> 5
            Channel.SMS -> 10
            Channel.UNSUPPORTED -> 0
        }
        confidence = confidence.coerceIn(0, 100)
        if (confidence < MIN_CONFIDENCE) return null

        val appName = appNameFor(packageName)
        val counterparty = extractCounterparty(cleanText, isCredit)

        return Result(
            amount = best.value,
            type = type,
            sender = if (isCredit) counterparty else "",
            receiver = if (!isCredit) counterparty else "",
            merchant = if (!isCredit) counterparty else "",
            bank = detectBank(lower, appName, title),
            upiApp = appName,
            notificationText = cleanText,
            confidence = confidence
        )
    }

    // ---------------------------------------------------------- counterparties

    private val FROM_PATTERNS = listOf(
        Regex("""(?:received\s+from|credited\s+by|deposited\s+by|sent\s+by|transferred\s+by|from)\s+([^.,;]+)""", RegexOption.IGNORE_CASE),
        Regex("""([A-Za-z][\w&.\s]{1,40}?)\s+(?:sent|paid|transferred)\s+(?:money\s+)?(?:to\s+)?you""", RegexOption.IGNORE_CASE)
    )
    private val TO_PATTERNS = listOf(
        Regex("""(?:paid\s+to|sent\s+to|transferred\s+to|payment\s+to|debited\s+for|spent\s+at|\bat)\s+([^.,;]+)""", RegexOption.IGNORE_CASE),
        Regex("""\bto\s+([A-Za-z][\w&.\s]{1,40})""", RegexOption.IGNORE_CASE)
    )

    fun extractCounterparty(text: String, isCredit: Boolean): String {
        val patterns = if (isCredit) FROM_PATTERNS else TO_PATTERNS
        for (pattern in patterns) {
            val match = pattern.find(text) ?: continue
            val name = cleanName(match.groupValues[1])
            if (name.isNotEmpty()) return name
        }
        return ""
    }

    private val NAME_STOP_WORDS = listOf(
        "ref", "refno", "utr", "rrn", "transaction id", "txn", "via", "on", "using", "a/c",
        "ac", "acct", "account", "at", "towards", "from", "for", "upi", "imps", "neft",
        "rtgs", "bal", "balance", "avl", "if not you", "call", "sms", "dial", "no"
    )

    private fun cleanName(input: String): String {
        var clean = input.trim()
        for (word in NAME_STOP_WORDS) {
            val idx = clean.indexOf(" $word", ignoreCase = true)
            if (idx > 0) clean = clean.substring(0, idx)
        }
        clean = clean.trim().trim('.', ',', '-', ':', ';').trim()
        // A counterparty that is really a phone number or a masked id adds no information.
        if (clean.matches(Regex("""^[\d\s+*xX-]+$"""))) return ""
        if (clean.length > 48) clean = clean.substring(0, 48).trim()
        return clean
    }

    // ------------------------------------------------------------------- banks

    private val BANK_KEYWORDS = listOf(
        "sbi" to "SBI",
        "state bank" to "SBI",
        "hdfc" to "HDFC",
        "icici" to "ICICI",
        "axis" to "Axis",
        "kotak" to "Kotak",
        "canara" to "Canara",
        "indian bank" to "Indian Bank",
        "indbnk" to "Indian Bank",
        "union bank" to "Union Bank",
        "unionb" to "Union Bank",
        "federal" to "Federal Bank",
        "fedbnk" to "Federal Bank",
        "baroda" to "Bank of Baroda",
        "pnb" to "Punjab National Bank",
        "idfc" to "IDFC First",
        "rbl" to "RBL Bank",
        "indusind" to "IndusInd",
        "yes bank" to "Yes Bank"
    )

    fun detectBank(lowerText: String, appName: String, title: String?): String {
        val haystack = lowerText + " " + (title ?: "").lowercase()
        for ((keyword, bank) in BANK_KEYWORDS) {
            if (haystack.contains(keyword)) return bank
        }
        return if (BANK_APP_PACKAGES.containsValue(appName)) appName else ""
    }
}
