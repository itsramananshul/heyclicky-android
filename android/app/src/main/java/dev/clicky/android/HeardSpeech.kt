package dev.clicky.android

/**
 * Small rules for what Clicky hears while it is always listening. The user
 * doesn't have to say "hey clicky", but may, so the name is dropped before
 * the request goes to the AI. "Stop" and friends are handled on the phone
 * at once instead of waiting for the AI.
 */
object HeardSpeech {

    // Recognizers often hear "clicky" as one of these.
    private val leadingWakeWordPattern = Regex(
        """^\s*(?:(?:hey|hi|hello|ok|okay)[\s,]+)?(?:clicky|clickie|clicki|quickie|klicky)\b[\s,.!?]*""",
        RegexOption.IGNORE_CASE,
    )

    private val stopPhrases = setOf(
        "stop", "stop it", "stop that", "stop stop", "cancel", "cancel that", "never mind", "nevermind",
        "wait", "hold on", "be quiet", "quiet", "shut up", "that's enough", "enough",
    )

    /** True when [transcript] starts with Clicky's name, e.g. "hey clicky, ..." */
    fun startsWithWakeWord(transcript: String): Boolean = leadingWakeWordPattern.containsMatchIn(transcript)

    /** [transcript] without a leading "hey clicky". */
    fun withoutWakeWord(transcript: String): String = transcript.replace(leadingWakeWordPattern, "").trim()

    /** True when everything the user said means "stop what you're doing". */
    fun isStopRequest(transcript: String): Boolean {
        val normalizedTranscript = withoutWakeWord(transcript)
            .lowercase()
            .replace(Regex("""[^a-z' ]"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
        return normalizedTranscript in stopPhrases
    }
}
