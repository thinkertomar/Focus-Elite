package com.focusguardpro.app

import android.app.Activity
import android.app.Application
import android.content.Context
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DeactivationConfirmationTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences(DeactivationActivity.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .putBoolean(DeactivationActivity.KEY_SHIELD_ACTIVE, true)
            .apply()
    }

    @Test
    fun phraseValidator_handlesExactTrimCaseMismatchAndEmptyInputs() {
        val exact = DeactivationActivity.validatePhrase(DeactivationActivity.TARGET_PHRASE)
        assertTrue(exact.isMatch)

        val upperAndSpaces = DeactivationActivity.validatePhrase(
            "   ${DeactivationActivity.TARGET_PHRASE.uppercase(Locale.US)}  \u00A0"
        )
        assertTrue(upperAndSpaces.isMatch)

        val lower = DeactivationActivity.validatePhrase(
            DeactivationActivity.TARGET_PHRASE.lowercase(Locale.US)
        )
        assertTrue(lower.isMatch)

        val empty = DeactivationActivity.validatePhrase("   ")
        assertEquals(DeactivationActivity.Companion.ValidationStatus.EMPTY, empty.status)
        assertFalse(empty.isMatch)

        val yesMismatch = DeactivationActivity.validatePhrase("yes")
        assertEquals(DeactivationActivity.Companion.ValidationStatus.MISMATCH, yesMismatch.status)
        assertFalse(yesMismatch.isMatch)
        assertTrue(yesMismatch.message.contains("word 1", ignoreCase = true))

        val partial = DeactivationActivity.validatePhrase("I am choosing to abandon my focus")
        assertEquals(DeactivationActivity.Companion.ValidationStatus.MISMATCH, partial.status)
        assertTrue(partial.message.contains("incomplete", ignoreCase = true))

        val extraText = DeactivationActivity.validatePhrase("${DeactivationActivity.TARGET_PHRASE} now")
        assertEquals(DeactivationActivity.Companion.ValidationStatus.MISMATCH, extraText.status)
    }

    @Test
    fun activity_displaysRequiredPhraseClearlyAndPreservesInputOnInvalidSubmission() {
        val controller = Robolectric.buildActivity(DeactivationActivity::class.java).setup()
        val activity = controller.get()

        val tvPhrase = activity.findViewById<TextView>(R.id.tvRequiredPhrase)
        val tvCounter = activity.findViewById<TextView>(R.id.tvCounter)
        val etInput = activity.findViewById<EditText>(R.id.etPhraseInput)
        val tvFeedback = activity.findViewById<TextView>(R.id.tvValidationFeedback)
        val btnSubmit = activity.findViewById<Button>(R.id.btnSubmitPhrase)

        // Required phrase must be clearly visible on first render
        assertTrue(tvPhrase.text.toString().contains(DeactivationActivity.TARGET_PHRASE))
        assertEquals("0 / 10 Completed", tvCounter.text.toString())

        // Submitting "yes" shows inline validation feedback and preserves input without advancing
        etInput.setText("yes")
        btnSubmit.performClick()

        assertEquals(View.VISIBLE, tvFeedback.visibility)
        assertTrue(tvFeedback.text.toString().isNotBlank())
        assertEquals("yes", etInput.text.toString())
        assertEquals("0 / 10 Completed", tvCounter.text.toString())
        assertTrue(isShieldActive())
    }

    @Test
    fun activity_cancelNeverModifiesShieldStateOrExecutesDeactivation() {
        val controller = Robolectric.buildActivity(DeactivationActivity::class.java).setup()
        val activity = controller.get()

        val etInput = activity.findViewById<EditText>(R.id.etPhraseInput)
        val btnSubmit = activity.findViewById<Button>(R.id.btnSubmitPhrase)
        val btnCancel = activity.findViewById<Button>(R.id.btnCancelDeactivation)

        etInput.setText(DeactivationActivity.TARGET_PHRASE)
        btnSubmit.performClick()

        btnCancel.performClick()

        assertTrue(activity.isFinishing)
        assertEquals(Activity.RESULT_CANCELED, shadowOf(activity).resultCode)
        assertTrue("Cancel must keep shield_active = true", isShieldActive())
    }

    @Test
    fun activity_recreatePreservesProgressAndTypedInput() {
        val controller = Robolectric.buildActivity(DeactivationActivity::class.java).setup()
        val firstActivity = controller.get()

        val etInput = firstActivity.findViewById<EditText>(R.id.etPhraseInput)
        val btnSubmit = firstActivity.findViewById<Button>(R.id.btnSubmitPhrase)

        repeat(3) {
            etInput.setText(DeactivationActivity.TARGET_PHRASE)
            btnSubmit.performClick()
        }
        etInput.setText("I am choosing")

        controller.recreate()
        val recreated = controller.get()

        assertEquals("3 / 10 Completed", recreated.findViewById<TextView>(R.id.tvCounter).text.toString())
        assertEquals("I am choosing", recreated.findViewById<EditText>(R.id.etPhraseInput).text.toString())
    }

    @Test
    fun activity_completesProtectedDeactivationOnlyAfterTenMatchesAndNonBlankReason_andPreventsDuplicateSubmit() {
        val controller = Robolectric.buildActivity(DeactivationActivity::class.java).setup()
        val activity = controller.get()

        val etInput = activity.findViewById<EditText>(R.id.etPhraseInput)
        val btnSubmit = activity.findViewById<Button>(R.id.btnSubmitPhrase)
        val llReason = activity.findViewById<LinearLayout>(R.id.llReasonSection)
        val etReason = activity.findViewById<EditText>(R.id.etDeactivationReason)
        val tvReasonFeedback = activity.findViewById<TextView>(R.id.tvReasonFeedback)
        val btnFinal = activity.findViewById<Button>(R.id.btnFinalDeactivate)

        assertEquals(View.GONE, llReason.visibility)

        // Complete all 10 required exact entries
        repeat(DeactivationActivity.REQUIRED_COUNT) {
            etInput.setText("  ${DeactivationActivity.TARGET_PHRASE}  ")
            btnSubmit.performClick()
        }

        assertEquals(View.VISIBLE, llReason.visibility)
        assertEquals(View.GONE, etInput.visibility)
        assertTrue(isShieldActive())

        // Blank reason must be blocked with inline error
        etReason.setText("   ")
        btnFinal.performClick()
        assertEquals(View.VISIBLE, tvReasonFeedback.visibility)
        assertTrue(isShieldActive())
        assertFalse(activity.isFinishing)

        // Valid reason commits deactivation exactly once even if clicked twice
        etReason.setText("Scheduled maintenance window")
        btnFinal.performClick()
        btnFinal.performClick()

        assertFalse("Shield must be deactivated after valid confirmation", isShieldActive())
        assertTrue(activity.isFinishing)
        assertEquals(Activity.RESULT_OK, shadowOf(activity).resultCode)

        val dateKey = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
        val notes = context.getSharedPreferences(DeactivationActivity.PREFS_NAME, Context.MODE_PRIVATE)
            .getString("${dateKey}_notes", "")
            .orEmpty()
        val occurrences = Regex("\\[SHIELD DEACTIVATED\\] Reason: Scheduled maintenance window")
            .findAll(notes)
            .count()
        assertEquals("Duplicate submission must be prevented", 1, occurrences)
    }

    private fun isShieldActive(): Boolean {
        return context.getSharedPreferences(DeactivationActivity.PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(DeactivationActivity.KEY_SHIELD_ACTIVE, true)
    }
}
