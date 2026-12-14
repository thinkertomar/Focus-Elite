package com.focusguardpro.app

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * High-friction exact-text confirmation screen required before deactivating the Focus Shield.
 *
 * Security invariants preserved:
 * - Requires typing [TARGET_PHRASE] exactly (case-insensitive, surrounding whitespace trimmed)
 *   [REQUIRED_COUNT] (10) separate times.
 * - Requires a non-blank written reason logged to FocusGuard_ITR daily notes.
 * - Cancel / Back never modifies shield state or stops WatchdogService.
 */
class DeactivationActivity : AppCompatActivity() {

    companion object {
        const val TARGET_PHRASE = "I am choosing to abandon my focus and deactivate my shield"
        const val REQUIRED_COUNT = 10
        const val PREFS_NAME = "FocusGuard_ITR"
        const val KEY_SHIELD_ACTIVE = "shield_active"

        private const val STATE_CURRENT_COUNT = "state_current_count"
        private const val STATE_FRICTION_CLEARED = "state_friction_cleared"
        private const val STATE_PHRASE_INPUT = "state_phrase_input"
        private const val STATE_REASON_INPUT = "state_reason_input"
        private const val STATE_VALIDATION_ERROR = "state_validation_error"
        private const val STATE_REASON_ERROR = "state_reason_error"

        enum class ValidationStatus {
            EMPTY,
            MISMATCH,
            MATCH
        }

        data class ValidationResult(
            val status: ValidationStatus,
            val normalizedInput: String,
            val message: String
        ) {
            val isMatch: Boolean get() = status == ValidationStatus.MATCH
        }

        /**
         * Normalizes leading/trailing whitespace and converts non-breaking spaces (\u00A0)
         * to regular spaces without weakening exact phrase verification.
         */
        fun normalizeInput(raw: String?): String {
            if (raw == null) return ""
            return raw.replace('\u00A0', ' ').trim()
        }

        /**
         * Authoritative exact-phrase validator used on Submit.
         */
        fun validatePhrase(rawInput: String?): ValidationResult {
            val normalized = normalizeInput(rawInput)
            if (normalized.isEmpty()) {
                return ValidationResult(
                    status = ValidationStatus.EMPTY,
                    normalizedInput = normalized,
                    message = "Please type the exact confirmation phrase shown above."
                )
            }
            if (normalized.equals(TARGET_PHRASE, ignoreCase = true)) {
                return ValidationResult(
                    status = ValidationStatus.MATCH,
                    normalizedInput = normalized,
                    message = "Exact phrase matched."
                )
            }
            return ValidationResult(
                status = ValidationStatus.MISMATCH,
                normalizedInput = normalized,
                message = buildMismatchHint(normalized)
            )
        }

        /**
         * Non-intrusive live guidance while the user types.
         */
        fun evaluateLiveProgress(rawInput: String?): Pair<Boolean, String> {
            val normalized = normalizeInput(rawInput)
            if (normalized.isEmpty()) {
                return Pair(false, "")
            }
            if (normalized.equals(TARGET_PHRASE, ignoreCase = true)) {
                return Pair(true, "Phrase matches — tap Submit Entry to record.")
            }
            if (TARGET_PHRASE.startsWith(normalized, ignoreCase = true)) {
                val remainingChars = (TARGET_PHRASE.length - normalized.length).coerceAtLeast(1)
                return Pair(false, "Matching so far ($remainingChars characters left).")
            }
            return Pair(false, buildMismatchHint(normalized))
        }

        private fun buildMismatchHint(normalized: String): String {
            val expectedWords = TARGET_PHRASE.split(' ')
            val enteredWords = normalized.split(' ').filter { it.isNotEmpty() }
            val mismatchIndex = enteredWords.indices.firstOrNull { idx ->
                idx >= expectedWords.size || !enteredWords[idx].equals(expectedWords[idx], ignoreCase = true)
            }
            return if (mismatchIndex != null && mismatchIndex < expectedWords.size) {
                "Text does not match around word ${mismatchIndex + 1} (expected \"${expectedWords[mismatchIndex]}\")."
            } else if (enteredWords.size < expectedWords.size) {
                "Phrase is incomplete — type all ${expectedWords.size} words shown above."
            } else {
                "Extra text detected — type only the exact confirmation phrase shown above."
            }
        }
    }

    private var currentCount: Int = 0
    private var frictionCleared: Boolean = false
    private var isDeactivating: Boolean = false
    private var lastPhraseError: String? = null
    private var lastReasonError: String? = null

    private lateinit var tvCounter: TextView
    private var pbConfirmationProgress: ProgressBar? = null
    private var tvRequiredPhrase: TextView? = null
    private var cardPhraseChallenge: View? = null
    private lateinit var etPhraseInput: EditText
    private var tvValidationFeedback: TextView? = null
    private lateinit var btnSubmitPhrase: Button
    private lateinit var llReasonSection: LinearLayout
    private lateinit var etDeactivationReason: EditText
    private var tvReasonFeedback: TextView? = null
    private lateinit var btnFinalDeactivate: Button
    private lateinit var btnCancelDeactivation: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_deactivation)

        findViewById<View>(R.id.deactivationRoot)?.let { root ->
            ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
                val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
            ViewCompat.requestApplyInsets(root)
        }

        tvCounter = findViewById(R.id.tvCounter)
        pbConfirmationProgress = findViewById(R.id.pbConfirmationProgress)
        tvRequiredPhrase = findViewById(R.id.tvRequiredPhrase)
        cardPhraseChallenge = findViewById(R.id.cardPhraseChallenge)
        etPhraseInput = findViewById(R.id.etPhraseInput)
        tvValidationFeedback = findViewById(R.id.tvValidationFeedback)
        btnSubmitPhrase = findViewById(R.id.btnSubmitPhrase)
        llReasonSection = findViewById(R.id.llReasonSection)
        etDeactivationReason = findViewById(R.id.etDeactivationReason)
        tvReasonFeedback = findViewById(R.id.tvReasonFeedback)
        btnFinalDeactivate = findViewById(R.id.btnFinalDeactivate)
        btnCancelDeactivation = findViewById(R.id.btnCancelDeactivation)

        // Show exact required phrase prominently; disable long-press copy to preserve deliberate friction.
        tvRequiredPhrase?.apply {
            text = "\"$TARGET_PHRASE\""
            isLongClickable = false
            setTextIsSelectable(false)
        }

        if (savedInstanceState != null) {
            currentCount = savedInstanceState.getInt(STATE_CURRENT_COUNT, 0).coerceIn(0, REQUIRED_COUNT)
            frictionCleared = savedInstanceState.getBoolean(STATE_FRICTION_CLEARED, currentCount >= REQUIRED_COUNT)
            val restoredPhrase = savedInstanceState.getString(STATE_PHRASE_INPUT, "")
            val restoredReason = savedInstanceState.getString(STATE_REASON_INPUT, "")
            lastPhraseError = savedInstanceState.getString(STATE_VALIDATION_ERROR)
            lastReasonError = savedInstanceState.getString(STATE_REASON_ERROR)
            etPhraseInput.setText(restoredPhrase)
            etPhraseInput.setSelection(restoredPhrase.length)
            etDeactivationReason.setText(restoredReason)
            etDeactivationReason.setSelection(restoredReason.length)
        }

        etPhraseInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (frictionCleared) return
                lastPhraseError = null
                val (isReady, liveMsg) = evaluateLiveProgress(s?.toString())
                if (liveMsg.isEmpty()) {
                    hideFeedback(tvValidationFeedback)
                } else {
                    val colorRes = when {
                        isReady -> R.color.success_green
                        liveMsg.startsWith("Matching so far") -> R.color.text_secondary
                        else -> R.color.distract_red
                    }
                    showFeedback(tvValidationFeedback, liveMsg, colorRes)
                }
            }
        })

        etPhraseInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                handlePhraseSubmit()
                true
            } else {
                false
            }
        }

        etDeactivationReason.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (!s.isNullOrBlank()) {
                    lastReasonError = null
                    hideFeedback(tvReasonFeedback)
                }
            }
        })

        etDeactivationReason.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                handleFinalDeactivation()
                true
            } else {
                false
            }
        }

        btnSubmitPhrase.setOnClickListener { handlePhraseSubmit() }
        btnFinalDeactivate.setOnClickListener { handleFinalDeactivation() }
        btnCancelDeactivation.setOnClickListener { cancelAndExit() }

        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    cancelAndExit()
                }
            }
        )

        renderState()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_CURRENT_COUNT, currentCount)
        outState.putBoolean(STATE_FRICTION_CLEARED, frictionCleared)
        outState.putString(STATE_PHRASE_INPUT, etPhraseInput.text?.toString().orEmpty())
        outState.putString(STATE_REASON_INPUT, etDeactivationReason.text?.toString().orEmpty())
        outState.putString(STATE_VALIDATION_ERROR, lastPhraseError)
        outState.putString(STATE_REASON_ERROR, lastReasonError)
    }

    private fun handlePhraseSubmit() {
        if (frictionCleared || isDeactivating) return
        val result = validatePhrase(etPhraseInput.text?.toString())
        if (!result.isMatch) {
            // Preserve the user's input so typos can be corrected without starting over.
            lastPhraseError = result.message
            showFeedback(tvValidationFeedback, result.message, R.color.distract_red)
            etPhraseInput.requestFocus()
            return
        }

        lastPhraseError = null
        currentCount = (currentCount + 1).coerceAtMost(REQUIRED_COUNT)
        etPhraseInput.text?.clear()

        if (currentCount >= REQUIRED_COUNT) {
            frictionCleared = true
            renderState()
            etDeactivationReason.requestFocus()
        } else {
            renderState()
            val remaining = REQUIRED_COUNT - currentCount
            val entryWord = if (remaining == 1) "entry" else "entries"
            showFeedback(
                tvValidationFeedback,
                "Entry $currentCount of $REQUIRED_COUNT recorded ($remaining $entryWord remaining).",
                R.color.success_green
            )
            etPhraseInput.requestFocus()
        }
    }

    private fun handleFinalDeactivation() {
        if (!frictionCleared || isDeactivating) return
        val reason = normalizeInput(etDeactivationReason.text?.toString())
        if (reason.isEmpty()) {
            val err = "Please enter a brief reason before deactivating your shield."
            lastReasonError = err
            showFeedback(tvReasonFeedback, err, R.color.distract_red)
            etDeactivationReason.requestFocus()
            return
        }

        // Prevent duplicate submissions while committing state and navigating.
        isDeactivating = true
        btnFinalDeactivate.isEnabled = false
        btnFinalDeactivate.text = "Deactivating…"
        lastReasonError = null
        hideFeedback(tvReasonFeedback)

        val dateKey = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val existingNotes = prefs.getString("${dateKey}_notes", "").orEmpty()
        prefs.edit()
            .putString("${dateKey}_notes", "$existingNotes\n- [SHIELD DEACTIVATED] Reason: $reason")
            .putBoolean(KEY_SHIELD_ACTIVE, false)
            .apply()

        try {
            stopService(Intent(this, WatchdogService::class.java))
        } catch (_: Throwable) {}

        Toast.makeText(
            this,
            "Focus Shield deactivated. You may now disable Accessibility if needed.",
            Toast.LENGTH_LONG
        ).show()

        setResult(RESULT_OK)

        try {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        } catch (_: Throwable) {
            // Safe fallback if system Accessibility settings cannot be launched in test/restricted environments.
        }
        finish()
    }

    private fun cancelAndExit() {
        setResult(RESULT_CANCELED)
        finish()
    }

    private fun renderState() {
        pbConfirmationProgress?.max = REQUIRED_COUNT
        pbConfirmationProgress?.progress = currentCount

        if (frictionCleared) {
            tvCounter.text = "$REQUIRED_COUNT / $REQUIRED_COUNT Completed — Friction Cleared"
            tvCounter.setTextColor(ContextCompat.getColor(this, R.color.success_green))
            cardPhraseChallenge?.visibility = View.GONE
            etPhraseInput.visibility = View.GONE
            btnSubmitPhrase.visibility = View.GONE
            llReasonSection.visibility = View.VISIBLE
            btnFinalDeactivate.isEnabled = !isDeactivating
            lastReasonError?.let { showFeedback(tvReasonFeedback, it, R.color.distract_red) }
        } else {
            tvCounter.text = "$currentCount / $REQUIRED_COUNT Completed"
            tvCounter.setTextColor(ContextCompat.getColor(this, R.color.accent_purple))
            cardPhraseChallenge?.visibility = View.VISIBLE
            etPhraseInput.visibility = View.VISIBLE
            btnSubmitPhrase.visibility = View.VISIBLE
            llReasonSection.visibility = View.GONE

            val err = lastPhraseError
            if (!err.isNullOrBlank()) {
                showFeedback(tvValidationFeedback, err, R.color.distract_red)
            } else {
                val (isReady, liveMsg) = evaluateLiveProgress(etPhraseInput.text?.toString())
                if (liveMsg.isNotEmpty()) {
                    val colorRes = when {
                        isReady -> R.color.success_green
                        liveMsg.startsWith("Matching so far") -> R.color.text_secondary
                        else -> R.color.distract_red
                    }
                    showFeedback(tvValidationFeedback, liveMsg, colorRes)
                } else {
                    hideFeedback(tvValidationFeedback)
                }
            }
        }
    }

    private fun showFeedback(view: TextView?, message: String, colorRes: Int) {
        view ?: return
        view.text = message
        view.setTextColor(ContextCompat.getColor(this, colorRes))
        view.visibility = View.VISIBLE
    }

    private fun hideFeedback(view: TextView?) {
        view ?: return
        view.text = ""
        view.visibility = View.GONE
    }
}
