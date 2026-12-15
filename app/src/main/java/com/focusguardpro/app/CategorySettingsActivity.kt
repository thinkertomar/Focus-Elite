package com.focusguardpro.app

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.roundToInt

class CategorySettingsActivity : AppCompatActivity() {

    private lateinit var adapter: CategoryAdapter
    private lateinit var rows: List<CategoryAppRow>

    private var initialStudyApps: Set<String> = emptySet()
    private var initialImprovementApps: Set<String> = emptySet()
    private var initialIgnoredApps: Set<String> = emptySet()
    private var unlockedByProofOfEffort: Boolean = false
    private var activeInfoDialog: AlertDialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_category_settings)

        val rootContainer = findViewById<View>(R.id.categoryRootContainer)
        if (rootContainer != null) {
            val basePad = dp(16f)
            ViewCompat.setOnApplyWindowInsetsListener(rootContainer) { view, insets ->
                val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
                view.setPadding(
                    basePad + bars.left,
                    basePad + bars.top,
                    basePad + bars.right,
                    basePad + bars.bottom
                )
                insets
            }
        }

        initialStudyApps = AppCategoryPrefs.getStudyApps(this)
        initialImprovementApps = AppCategoryPrefs.getImprovementApps(this)
        initialIgnoredApps = AppCategoryPrefs.getIgnoredApps(this)

        findViewById<TextView>(R.id.categoryBackButton).setOnClickListener {
            attemptSaveAndExit()
        }

        findViewById<ImageButton>(R.id.btnCategoryInfo)?.setOnClickListener {
            showCategoryInfoDialog()
        }

        findViewById<View>(R.id.categoryLegendRow)?.setOnClickListener {
            showCategoryInfoDialog()
        }

        val recyclerView = findViewById<RecyclerView>(R.id.categoryAppList)
        recyclerView.layoutManager = LinearLayoutManager(this)

        rows = buildRows()
        adapter = CategoryAdapter(rows)
        recyclerView.adapter = adapter

        val saveBtn = findViewById<Button>(R.id.categorySaveButton)
        if (intent.getBooleanExtra("from_guided_setup", false)) {
            saveBtn.text = "✓ Save App Criteria & Continue to Step 3 (Focus Schedule) →"
        }
        saveBtn.setOnClickListener {
            attemptSaveAndExit()
        }

        findViewById<EditText>(R.id.etSearchApps).addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                adapter.filter(s?.toString() ?: "")
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        applyFocusLock()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        attemptSaveAndExit()
    }

    override fun onResume() {
        super.onResume()
        applyFocusLock()
    }

    override fun onDestroy() {
        activeInfoDialog?.dismiss()
        activeInfoDialog = null
        super.onDestroy()
    }

    private fun dp(v: Float): Int = (v * resources.displayMetrics.density).roundToInt()

    private fun applyFocusLock() {
        val isFortressLocked = FocusLayerManager.isLockedUntilCalendarHoliday(this)
        val graceMins = FocusLayerManager.getPreWindowGraceRemainingMinutes(this)

        // Keep inline notice card hidden so the screen stays clean; status lives inside top-right Info icon
        findViewById<LinearLayout>(R.id.focusLockNoticeCard)?.visibility = View.GONE
        adapter.setLocked(false) // Allow demoting to Distract freely; promotions remain gated in attemptSaveAndExit()

        val infoBtn = findViewById<ImageButton>(R.id.btnCategoryInfo)
        if (infoBtn != null) {
            when {
                isFortressLocked && !unlockedByProofOfEffort -> {
                    infoBtn.imageTintList = ColorStateList.valueOf(Color.parseColor("#F59E0B"))
                    infoBtn.contentDescription = "App categories info — Fortress Lock active, tap for details and S/I/X guide"
                }
                graceMins > 0 -> {
                    infoBtn.imageTintList = ColorStateList.valueOf(Color.parseColor("#38BDF8"))
                    infoBtn.contentDescription = "App categories info — Grace period open ($graceMins min left), tap for S/I/X guide"
                }
                else -> {
                    infoBtn.imageTintList = ColorStateList.valueOf(Color.parseColor("#00E5FF"))
                    infoBtn.contentDescription = "App categories info — S/I/X guide and system apps info"
                }
            }
        }

        findViewById<Button>(R.id.categorySaveButton).isEnabled = true
    }

    internal fun showCategoryInfoDialog() {
        activeInfoDialog?.dismiss()

        val isFortressLocked = FocusLayerManager.isLockedUntilCalendarHoliday(this)
        val graceMins = FocusLayerManager.getPreWindowGraceRemainingMinutes(this)

        val scroll = ScrollView(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18f), dp(18f), dp(18f), dp(14f))
            setBackgroundColor(Color.parseColor("#0B111A"))
        }
        scroll.addView(root)

        // Header
        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12f) }
        }
        titleRow.addView(TextView(this).apply {
            text = "App Categories Guide"
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#F1F5F9"))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        root.addView(titleRow)

        // 1. Live Lock / Grace Status Card
        val statusCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            val (bgHex, strokeHex) = when {
                isFortressLocked && !unlockedByProofOfEffort -> "#261214" to "#EF4444"
                graceMins > 0 -> "#1A190C" to "#F59E0B"
                else -> "#0D241C" to "#10B981"
            }
            background = GradientDrawable().apply {
                cornerRadius = dp(12f).toFloat()
                setColor(Color.parseColor(bgHex))
                setStroke(dp(1f), Color.parseColor(strokeHex))
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12f) }
        }

        val (statusTitle, statusTitleColor, statusBody) = when {
            isFortressLocked && !unlockedByProofOfEffort -> Triple(
                "🔒 Fortress Lock Active",
                "#FCA5A5",
                "Focus hours are active. You can still uncheck apps to block them, while promoting an app into S, I, or X requires Proof-of-Effort."
            )
            isFortressLocked && unlockedByProofOfEffort -> Triple(
                "🔓 Promotions Unlocked (This Session)",
                "#4ADE80",
                "Proof-of-Effort verified. You can freely edit and save app categories during this session."
            )
            graceMins > 0 -> Triple(
                "⚡ Pre-Window Grace Period Open ($graceMins min left)",
                "#FCD34D",
                "Fortress Lock begins in $graceMins min. You can freely edit categories right now."
            )
            else -> Triple(
                "✓ Free Edit Window Open",
                "#4ADE80",
                "You can freely classify apps right now without Fortress Lock friction."
            )
        }

        statusCard.addView(TextView(this).apply {
            text = statusTitle
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor(statusTitleColor))
        })
        statusCard.addView(TextView(this).apply {
            text = statusBody
            textSize = 12f
            setTextColor(Color.parseColor("#CBD5E1"))
            setPadding(0, dp(4f), 0, 0)
            setLineSpacing(0f, 1.15f)
        })

        var dialogRef: AlertDialog? = null
        if (isFortressLocked && !unlockedByProofOfEffort) {
            statusCard.addView(Button(this).apply {
                text = "🏋️ Unlock Category Promotions (Proof-of-Effort)"
                textSize = 11.5f
                isAllCaps = false
                gravity = Gravity.CENTER
                includeFontPadding = false
                setTextColor(Color.WHITE)
                typeface = Typeface.DEFAULT_BOLD
                minHeight = dp(44f)
                background = GradientDrawable().apply {
                    cornerRadius = dp(10f).toFloat()
                    setColor(Color.parseColor("#DC2626"))
                    setStroke(dp(1f), Color.parseColor("#FCA5A5"))
                }
                setPadding(dp(12f), dp(8f), dp(12f), dp(8f))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(10f) }
                setOnClickListener {
                    dialogRef?.dismiss()
                    CognitiveFrictionGate.show(
                        context = this@CategorySettingsActivity,
                        title = "Unlock Category Promotions",
                        reasonPrompt = "Fortress Lock freezes whitelisting new Study/Improve/Ignored apps during focus hours. Complete physical proof-of-effort to unlock category promotions."
                    ) {
                        unlockedByProofOfEffort = true
                        Toast.makeText(
                            this@CategorySettingsActivity,
                            "🔓 Category promotions unlocked for this session!",
                            Toast.LENGTH_SHORT
                        ).show()
                        applyFocusLock()
                    }
                }
            })
        }
        root.addView(statusCard)

        // 2. S / I / X Category Key Card
        val keyCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            background = GradientDrawable().apply {
                cornerRadius = dp(12f).toFloat()
                setColor(Color.parseColor("#0E151E"))
                setStroke(dp(1f), Color.parseColor("#1F2D3D"))
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12f) }
        }
        keyCard.addView(TextView(this).apply {
            text = "What S, I, and X Mean"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#F1F5F9"))
            setPadding(0, 0, 0, dp(8f))
        })

        fun addCategoryRow(badge: String, badgeBg: String, badgeText: String, title: String, desc: String) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.TOP
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(8f) }
            }
            row.addView(TextView(this).apply {
                text = badge
                textSize = 12f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setTextColor(Color.parseColor(badgeText))
                background = GradientDrawable().apply {
                    cornerRadius = dp(8f).toFloat()
                    setColor(Color.parseColor(badgeBg))
                    setStroke(dp(1f), Color.parseColor(badgeText))
                }
                layoutParams = LinearLayout.LayoutParams(dp(28f), dp(28f)).apply {
                    marginEnd = dp(10f)
                    topMargin = dp(2f)
                }
            })
            val textCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            textCol.addView(TextView(this).apply {
                text = title
                textSize = 12.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.parseColor(badgeText))
            })
            textCol.addView(TextView(this).apply {
                text = desc
                textSize = 11.5f
                setTextColor(Color.parseColor("#CBD5E1"))
                setLineSpacing(0f, 1.15f)
            })
            row.addView(textCol)
            keyCard.addView(row)
        }

        addCategoryRow(
            badge = "S",
            badgeBg = "#0D2818",
            badgeText = "#4ADE80",
            title = "Study — Always Allowed",
            desc = "Stays open during Focus Shield and counts toward your Study & Focus score (lectures, PDFs, notes, coding)."
        )
        addCategoryRow(
            badge = "I",
            badgeBg = "#0C2338",
            badgeText = "#38BDF8",
            title = "Improve — Always Allowed",
            desc = "Productive self-improvement & skill-building apps allowed during Focus Shield (reading, languages, fitness, tools)."
        )
        addCategoryRow(
            badge = "X",
            badgeBg = "#1A2230",
            badgeText = "#94A3B8",
            title = "Ignore — 30 min/day Cap",
            desc = "Neutral utility apps capped at 30 minutes per day and excluded from Study/Distract scoring (banking, delivery, travel)."
        )
        addCategoryRow(
            badge = "—",
            badgeBg = "#261214",
            badgeText = "#F87171",
            title = "Unchecked — Distract (Blocked)",
            desc = "Leave all three boxes unchecked to treat the app as a distraction and block it automatically during Focus Shield."
        )
        root.addView(keyCard)

        // 3. System Apps Excluded Card
        val sysCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            background = GradientDrawable().apply {
                cornerRadius = dp(12f).toFloat()
                setColor(Color.parseColor("#0D2818"))
                setStroke(dp(1f), Color.parseColor("#22C55E"))
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12f) }
        }
        sysCard.addView(TextView(this).apply {
            text = "🛡️ Android System Apps Automatically Allowed"
            textSize = 12.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#4ADE80"))
        })
        sysCard.addView(TextView(this).apply {
            text = "System utilities (Phone, SMS, Camera, Clock/Alarm, Calculator, Contacts, Files, Settings, Payments) are automatically excluded from this list and always work 24/7."
            textSize = 11.5f
            setTextColor(Color.parseColor("#CBD5E1"))
            setPadding(0, dp(4f), 0, 0)
            setLineSpacing(0f, 1.15f)
        })
        root.addView(sysCard)

        // Close button
        val closeBtn = Button(this).apply {
            text = "Got It"
            isAllCaps = false
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#060B10"))
            minHeight = dp(48f)
            background = GradientDrawable().apply {
                cornerRadius = dp(12f).toFloat()
                setColor(Color.parseColor("#00B8D4"))
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            setOnClickListener { dialogRef?.dismiss() }
        }
        root.addView(closeBtn)

        val dialog = AlertDialog.Builder(this)
            .setView(scroll)
            .create()
        dialogRef = dialog
        activeInfoDialog = dialog
        dialog.window?.setBackgroundDrawable(GradientDrawable().apply {
            cornerRadius = dp(18f).toFloat()
            setColor(Color.parseColor("#0B111A"))
            setStroke(dp(1f), Color.parseColor("#1F2D3D"))
        })
        dialog.show()
    }

    private fun buildRows(): List<CategoryAppRow> {
        val pm = packageManager
        val intent = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val activities = pm.queryIntentActivities(intent, 0)
        val studyApps = AppCategoryPrefs.getStudyApps(this)
        val improvementApps = AppCategoryPrefs.getImprovementApps(this)
        val ignoredApps = AppCategoryPrefs.getIgnoredApps(this)

        val seen = HashSet<String>()
        val result = ArrayList<CategoryAppRow>()

        for (resolveInfo in activities) {
            val pkg = resolveInfo.activityInfo.packageName
            if (pkg == packageName || pkg == "com.focusguardpro.elite" || pkg == "com.focusguardpro.app") continue
            // CRITICAL: Exclude all Android system & utility apps from the criteria list so
            // users never have to manually whitelist Camera, Clock, Calculator, Phone, SMS, Files, etc.
            if (SystemExclusions.isExcludedPackage(this, pkg)) continue
            if (!seen.add(pkg)) continue

            val appName = resolveInfo.loadLabel(pm)?.toString() ?: pkg
            val icon = resolveInfo.loadIcon(pm)
            val isStudy = studyApps.contains(pkg)
            val isImprovement = improvementApps.contains(pkg)
            val isIgnored = ignoredApps.contains(pkg)

            result.add(
                CategoryAppRow(
                    appName = appName,
                    packageName = pkg,
                    icon = icon,
                    isStudy = isStudy,
                    isImprovement = isImprovement,
                    isIgnored = isIgnored
                )
            )
        }

        return result.sortedBy { it.appName.lowercase() }
    }

    private fun attemptSaveAndExit() {
        val newStudy = rows.filter { it.isStudy }.map { it.packageName }.toSet()
        val newImprovement = rows.filter { it.isImprovement }.map { it.packageName }.toSet()
        val newIgnored = rows.filter { it.isIgnored }.map { it.packageName }.toSet()

        val promotedStudy = newStudy - initialStudyApps
        val promotedImprovement = newImprovement - initialImprovementApps
        val promotedIgnored = newIgnored - initialIgnoredApps
        val hasPromotions = promotedStudy.isNotEmpty() ||
            promotedImprovement.isNotEmpty() ||
            promotedIgnored.isNotEmpty()

        val isFortressLocked = FocusLayerManager.isLockedUntilCalendarHoliday(this)

        if (isFortressLocked && hasPromotions && !unlockedByProofOfEffort) {
            val promotedCount = promotedStudy.size + promotedImprovement.size + promotedIgnored.size
            CognitiveFrictionGate.show(
                context = this,
                title = "Authorize Category Promotion ($promotedCount App${if (promotedCount > 1) "s" else ""})",
                reasonPrompt = "You are promoting $promotedCount app(s) into a whitelisted/allowed category during active Focus hours. Complete physical proof-of-effort to authorize."
            ) {
                unlockedByProofOfEffort = true
                commitSaveAndFinish(newStudy, newImprovement, newIgnored)
            }
        } else {
            commitSaveAndFinish(newStudy, newImprovement, newIgnored)
        }
    }

    private fun commitSaveAndFinish(
        newStudy: Set<String>,
        newImprovement: Set<String>,
        newIgnored: Set<String>
    ) {
        AppCategoryPrefs.setStudyApps(this, newStudy)
        AppCategoryPrefs.setImprovementApps(this, newImprovement)
        AppCategoryPrefs.setIgnoredApps(this, newIgnored)
        UiThemePrefs.markSetupCategoriesConfigured(this)

        // Ensure apps placed in Ignored (30m cap) have no stale 'unblockedForToday' bypass and have a 30m cap registered
        for (pkg in newIgnored) {
            BlockPolicyEngine.setUnblockedForToday(this, pkg, false)
            val existingLimit = TimeLimitManager.getLimitMinutes(this, pkg)
            if (existingLimit <= 0 || existingLimit > 30) {
                TimeLimitManager.setLimitMinutes(this, pkg, 30)
            }
        }

        UsageStatsHelper.invalidateCache()

        try {
            EliteCommandWidgetProvider.updateAllWidgets(this)
        } catch (_: Exception) {}

        val msg = if (intent.getBooleanExtra("from_guided_setup", false)) {
            "✓ Step 2 Complete! Next: Step 3 — Confirm your Focus Schedule."
        } else {
            "✓ App categories saved (all system apps automatically allowed)"
        }
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        finish()
    }
}
