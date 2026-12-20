package com.cardarchive.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Typeface
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.provider.Settings
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.UserNotAuthenticatedException
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.MaterialAutoCompleteTextView
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout

class MainActivity : AppCompatActivity() {

    private lateinit var store: CardStore
    private var cards: List<Card> = emptyList()
    private var unlocked = false
    private var authInProgress = false
    private var nfcAdapter: NfcAdapter? = null
    private var openDialog: AlertDialog? = null
    private val handler = Handler(Looper.getMainLooper())

    private lateinit var lockedView: View
    private lateinit var contentView: View
    private lateinit var statusText: TextView
    private lateinit var listContainer: LinearLayout
    private lateinit var filterRow: com.google.android.material.chip.ChipGroup

    /** Owner filter: null = all cards. Remembered across restarts. */
    private var selectedOwner: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // Hide the app's content from screenshots, screen recording and the recent-apps preview.
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        store = CardStore(this)
        BinDatabase.preload(this)
        selectedOwner = getSharedPreferences(PREFS, MODE_PRIVATE).getString(PREF_OWNER, null)
        nfcAdapter = NfcAdapter.getDefaultAdapter(this)
        setContentView(buildUi())
        render()
    }

    override fun onResume() {
        super.onResume()
        render()
        if (unlocked) {
            enableReader()
        } else {
            handler.post {
                if (!unlocked && !authInProgress && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                    authenticate { unlockAndLoad() }
                }
            }
        }
    }

    override fun onPause() {
        super.onPause()
        disableReader()
    }

    override fun onStop() {
        super.onStop()
        // Lock whenever the app leaves the screen, except while the system PIN screen is showing.
        if (!authInProgress && !isChangingConfigurations) lock()
    }

    // ---------- Locking ----------

    private fun lock() {
        unlocked = false
        cards = emptyList()
        openDialog?.dismiss()
        openDialog = null
        render()
    }

    private fun authenticate(onSuccess: () -> Unit) {
        val authenticators = BIOMETRIC_STRONG or DEVICE_CREDENTIAL
        if (BiometricManager.from(this).canAuthenticate(authenticators) != BiometricManager.BIOMETRIC_SUCCESS) {
            showMessage(
                "Screen lock needed",
                "Set up a screen lock (PIN, pattern, password or fingerprint) in Settings first. It's what encrypts and protects your cards.",
            )
            return
        }
        authInProgress = true
        val prompt = BiometricPrompt(
            this,
            ContextCompat.getMainExecutor(this),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    authInProgress = false
                    onSuccess()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    authInProgress = false
                    render()
                }
            },
        )
        prompt.authenticate(
            BiometricPrompt.PromptInfo.Builder()
                .setTitle("Unlock Card Archive")
                .setAllowedAuthenticators(authenticators)
                .build(),
        )
    }

    private fun unlockAndLoad() {
        try {
            cards = store.load()
            unlocked = true
            render()
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) enableReader()
        } catch (e: KeyPermanentlyInvalidatedException) {
            offerWipe()
        } catch (e: UserNotAuthenticatedException) {
            showMessage("Unlock failed", "Please try unlocking again.")
        } catch (e: Exception) {
            showMessage("Couldn't open your cards", e.message ?: e.toString())
        }
    }

    private fun offerWipe() {
        showDialog(
            MaterialAlertDialogBuilder(this)
                .setTitle("Saved cards can't be opened")
                .setMessage(
                    "The encryption key was reset by Android, usually because the screen lock was removed. " +
                        "The saved cards can't be recovered. Delete them and start fresh?",
                )
                .setPositiveButton("Delete and start fresh") { _, _ ->
                    store.wipe()
                    cards = emptyList()
                    unlocked = true
                    render()
                    enableReader()
                }
                .setNegativeButton("Cancel", null),
        )
    }

    // ---------- Saving ----------

    private fun persist(newCards: List<Card>, onDone: () -> Unit = {}) {
        try {
            store.save(newCards)
            cards = newCards
            render()
            onDone()
        } catch (e: UserNotAuthenticatedException) {
            // The unlock window ran out; ask again, then retry the save.
            authenticate { persist(newCards, onDone) }
        } catch (e: KeyPermanentlyInvalidatedException) {
            offerWipe()
        } catch (e: Exception) {
            showMessage("Couldn't save", e.message ?: e.toString())
        }
    }

    // ---------- NFC ----------

    private fun enableReader() {
        if (!unlocked) return
        nfcAdapter?.enableReaderMode(
            this,
            { tag -> onTag(tag) },
            NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B or NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK,
            null,
        )
    }

    private fun disableReader() {
        runCatching { nfcAdapter?.disableReaderMode(this) }
    }

    /** Called on a background thread when a card is tapped. */
    private fun onTag(tag: Tag) {
        val result = runCatching { EmvReader.read(tag) }
        runOnUiThread {
            if (!unlocked) return@runOnUiThread
            result
                .onSuccess { read ->
                    val existing = cards.firstOrNull { it.number == read.number }
                    if (existing != null) {
                        toast("Already saved as \"${existing.title()}\"")
                        showDetails(existing)
                    } else {
                        showEditor(
                            Card(
                                label = read.product,
                                number = read.number,
                                expiry = read.expiry,
                                holder = read.holder,
                                scheme = read.scheme,
                            ),
                            isNew = true,
                        )
                    }
                }
                .onFailure { toast(it.message ?: "Couldn't read that card. Try again.") }
        }
    }

    // ---------- Screens ----------

    private fun buildUi(): View {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        root.addView(TextView(this).apply {
            text = getString(R.string.app_name)
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_HeadlineSmall)
        })

        lockedView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            addView(TextView(context).apply {
                text = "Locked"
                gravity = Gravity.CENTER
                setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleMedium)
            })
            addView(MaterialButton(context).apply {
                text = "Unlock"
                setOnClickListener { if (!authInProgress) authenticate { unlockAndLoad() } }
            }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                gravity = Gravity.CENTER
                topMargin = dp(16)
            })
        }
        root.addView(lockedView, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))

        statusText = TextView(this).apply {
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
            setOnClickListener {
                if (nfcAdapter?.isEnabled == false) startActivity(Intent(Settings.ACTION_NFC_SETTINGS))
            }
        }
        val addButton = MaterialButton(this).apply {
            text = "Add card manually"
            setOnClickListener { showEditor(Card(), isNew = true) }
        }
        listContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        filterRow = com.google.android.material.chip.ChipGroup(this).apply { isSingleLine = true }
        contentView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(android.widget.HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                addView(filterRow)
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) })
            addView(statusText, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(12) })
            addView(addButton, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(8) })
            addView(ScrollView(context).apply { addView(listContainer) },
                LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply { topMargin = dp(8) })
            addView(TextView(context).apply {
                text = "Bank suggestions: binlist-data by Ian Nuttall, CC BY 4.0. Suggestions may be out of date."
                setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodySmall)
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) })
        }
        root.addView(contentView, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))

        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(dp(16) + bars.left, dp(16) + bars.top, dp(16) + bars.right, dp(16) + bars.bottom)
            insets
        }
        return root
    }

    private fun render() {
        lockedView.visibility = if (unlocked) View.GONE else View.VISIBLE
        contentView.visibility = if (unlocked) View.VISIBLE else View.GONE

        val adapter = nfcAdapter
        statusText.text = when {
            adapter == null -> "This phone has no NFC, so add cards manually."
            !adapter.isEnabled -> "NFC is off. Tap here to turn it on, then hold a card to the back of the phone."
            else -> "Hold a card against the back of the phone to add it."
        }

        listContainer.removeAllViews()
        if (!unlocked) return
        if (cards.isEmpty()) {
            listContainer.addView(TextView(this).apply {
                text = "No cards yet."
                setPadding(0, dp(24), 0, 0)
            })
        }
        renderOwnerFilter()
        val shown = cards
            .filter { selectedOwner == null || ownerKey(it) == selectedOwner }
            .sortedWith(compareBy<Card>({ it.gigsky.isNotBlank() }, { it.gigsky }, { it.title().lowercase() }))
        if (shown.isEmpty() && cards.isNotEmpty()) {
            listContainer.addView(TextView(this).apply {
                text = "No cards for this owner."
                setPadding(0, dp(24), 0, 0)
            })
        }
        shown.forEach { card -> listContainer.addView(cardRow(card)) }
            }
    }

    private fun cardRow(card: Card): View {
        val inner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
            addView(TextView(context).apply {
                text = card.title()
                setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleMedium)
            })
            addView(TextView(context).apply {
                text = listOf(
                    card.masked(),
                    card.expiry.takeIf { it.isNotBlank() }?.let { "exp $it" },
                    card.rewards.takeIf { it.isNotBlank() },
                    if (card.gigsky.isBlank()) "GigSky: not used" else "GigSky: ${Card.displayDate(card.gigsky)}",
                    card.renewal.takeIf { it.isNotBlank() }?.let { "renews ${card.renewalDisplay()}" },
                )
                    .filterNotNull()
                    .joinToString("   ")
                setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
            })
        }
        return MaterialCardView(this).apply {
            addView(inner)
            isClickable = true
            setOnClickListener { showDetails(card) }
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) }
        }
    }

    private fun showDetails(card: Card) {
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), 0)
        }
        fun row(label: String, value: String, secret: Boolean = false) {
            if (value.isBlank()) return
            val valueView = TextView(this).apply {
                text = if (secret) "•••" else value
                typeface = Typeface.MONOSPACE
                setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyLarge)
                if (secret) setOnClickListener { text = if (text == "•••") value else "•••" }
            }
            val line = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(TextView(context).apply {
                        text = if (secret) "$label (tap to show)" else label
                        setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_LabelMedium)
                    })
                    addView(valueView)
                }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                addView(Button(context, null, androidx.appcompat.R.attr.borderlessButtonStyle).apply {
                    text = "Copy"
                    setOnClickListener { copy(label, if (label == "Number") card.number else value) }
                })
            }
            body.addView(line, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) })
        }
        row("Bank", card.bank)
        row("Card", card.label)
        row("Number", card.grouped())
        row("Expiry", card.expiry)
        row("Name on card", card.holder)
        row("CVV", card.cvv, secret = true)
        row("Rewards", card.rewards)
        row("GigSky used", if (card.gigsky.isBlank()) "Not yet" else Card.displayDate(card.gigsky))
        row("Renewal date", if (card.renewal.isBlank()) "" else card.renewalDisplay())
        row("Network", card.scheme)
        row("Note", card.note)

        showDialog(
            MaterialAlertDialogBuilder(this)
                .setTitle(card.title())
                .setView(ScrollView(this).apply { addView(body) })
                .setPositiveButton("Done", null)
                .setNegativeButton("Edit") { _, _ -> showEditor(card, isNew = false) }
                .setNeutralButton("Delete") { _, _ -> confirmDelete(card) },
        )
    }

    private fun confirmDelete(card: Card) {
        showDialog(
            MaterialAlertDialogBuilder(this)
                .setTitle("Delete \"${card.title()}\"?")
                .setMessage("This can't be undone.")
                .setPositiveButton("Delete") { _, _ -> persist(cards.filter { it.id != card.id }) }
                .setNegativeButton("Cancel", null),
        )
    }

    private fun showEditor(card: Card, isNew: Boolean) {
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), 0)
        }
        val holder = dropdownField(form, "Name on card (owner)", card.holder, suggestions { listOf(it.holder) })
        val initialBin = BinDatabase.lookup(this, card.number)
        val initialBank = bankSuggestion(card.number)
        val bank = dropdownField(
            form, "Bank", card.bank,
            (listOf(initialBank) + suggestions { listOf(it.bank) }).filter { it.isNotBlank() }.distinctBy { it.lowercase() },
        )
        // "Suggested: …" line under Bank. Only fills the field when you tap it.
        val bankHint = TextView(this).apply {
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_LabelLarge)
            setTextColor(com.google.android.material.color.MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary))
            setPadding(dp(4), dp(8), dp(4), dp(4))
            isClickable = true
            visibility = View.GONE
        }
        form.addView(bankHint, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        val productGuess = initialBin?.let {
            listOf(Card.detectScheme(card.number).ifBlank { card.scheme }, it.level, it.type)
                .filter { part -> part.isNotBlank() }.distinct().joinToString(" ")
        }.orEmpty()
        val label = dropdownField(
            form, "Card (e.g. Visa Gold)", card.label,
            (listOf(card.label, productGuess) + suggestions { listOf(it.label) })
                .filter { it.isNotBlank() }.distinctBy { it.lowercase() },
        )
        val number = field(form, "Card number", card.grouped(), InputType.TYPE_CLASS_NUMBER)
        val expiry = field(form, "Expiry (MM/YY)", card.expiry, InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_DATE)
        val cvv = field(form, "CVV (not on the chip, type it in)", card.cvv, InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD)
        val rewards = dropdownField(
            form, "Rewards category", card.rewards,
            (suggestions { listOf(it.rewards) } + Card.COMMON_REWARDS).distinctBy { it.lowercase() },
        )
        val gigsky = dateField(form, "GigSky used on", card.gigsky)
        val renewal = dateField(form, "Renewal date", card.renewal)
        val note = field(form, "Note", card.note, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE)
        number.second.keyListener = android.text.method.DigitsKeyListener.getInstance("0123456789 ")
        fun refreshBankHint() {
            val guess = bankSuggestion(number.second.text.toString().filter { it.isDigit() })
            val current = bank.second.text.toString().trim()
            if (guess.isEmpty() || guess.equals(current, ignoreCase = true)) {
                bankHint.visibility = View.GONE
            } else {
                bankHint.text = "Suggested: $guess (tap to use)"
                bankHint.setOnClickListener { setDropdownText(bank.second, guess); refreshBankHint() }
                bankHint.visibility = View.VISIBLE
            }
        }
        val hintWatcher = object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) = refreshBankHint()
        }
        number.second.addTextChangedListener(hintWatcher)
        bank.second.addTextChangedListener(hintWatcher)
        refreshBankHint()

        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(if (isNew) "Save card" else "Edit card")
            .setView(ScrollView(this).apply { addView(form) })
            .setPositiveButton("Save", null)
            .setNegativeButton("Cancel", null)
            .setCancelable(false)
            .create()
        dialog.setCanceledOnTouchOutside(false)
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                listOf(number, expiry, cvv, gigsky, renewal).forEach { it.first.error = null }

                val digits = number.second.text.toString().filter { it.isDigit() }
                if (!Card.luhnValid(digits)) {
                    number.first.error = "That doesn't look like a valid card number"
                    return@setOnClickListener
                }
                val exp = normalizeExpiry(expiry.second.text.toString())
                if (exp == null) {
                    expiry.first.error = "Use MM/YY, e.g. 07/29"
                    return@setOnClickListener
                }
                val cvvText = cvv.second.text.toString().trim()
                if (cvvText.isNotEmpty() && (cvvText.length !in 3..4 || cvvText.any { !it.isDigit() })) {
                    cvv.first.error = "3 or 4 digits"
                    return@setOnClickListener
                }

                val gigskyDate = parseDateInput(gigsky.second.text.toString())
                if (gigskyDate == null) {
                    gigsky.first.error = "Use ${entryPatternHint()} or \"today\""
                    return@setOnClickListener
                }
                val renewalDate = parseDateInput(renewal.second.text.toString())
                if (renewalDate == null) {
                    renewal.first.error = "Use ${entryPatternHint()} or \"today\""
                    return@setOnClickListener
                }

                val updated = card.copy(
                    bank = bank.second.text.toString().trim(),
                    scheme = Card.detectScheme(digits).ifBlank { card.scheme },
                    label = label.second.text.toString().trim(),
                    number = digits,
                    expiry = exp,
                    holder = holder.second.text.toString().trim(),
                    cvv = cvvText,
                    rewards = rewards.second.text.toString().trim(),
                    renewal = renewalDate,
                    gigsky = gigskyDate,
                    note = note.second.text.toString().trim(),
                )
                val newList = if (isNew) cards + updated else cards.map { if (it.id == updated.id) updated else it }
                persist(newList) {
                    dialog.dismiss()
                    toast(if (isNew) "Card saved" else "Card updated")
                }
            }
        }
        openDialog?.dismiss()
        openDialog = dialog
        dialog.show()
    }

    // ---------- Helpers ----------

    /** Distinct non-blank values from saved cards, for dropdown suggestions. */
    private fun suggestions(pick: (Card) -> List<String>): List<String> =
        cards.flatMap(pick).map { it.trim() }.filter { it.isNotEmpty() }
            .distinctBy { it.lowercase() }.sortedBy { it.lowercase() }

    private fun ownerKey(card: Card): String = card.holder.trim().ifEmpty { NO_NAME }

    /** Chips at the top: All, then each name on card. Tapping one filters the list and is remembered. */
    private fun renderOwnerFilter() {
        filterRow.removeAllViews()
        val owners = cards.map { ownerKey(it) }.distinctBy { it.lowercase() }
            .sortedWith(compareBy<String>({ it == NO_NAME }, { it.lowercase() }))
        // Forget a remembered owner that no longer has cards.
        if (selectedOwner != null && owners.none { it == selectedOwner }) setOwnerFilter(null, rerender = false)
        if (owners.size < 2 && selectedOwner == null) {
            filterRow.visibility = View.GONE
            return
        }
        filterRow.visibility = View.VISIBLE
        fun chip(label: String, key: String?) = com.google.android.material.chip.Chip(this).apply {
            text = label
            isCheckable = true
            isChecked = selectedOwner == key
            setOnClickListener { setOwnerFilter(key) }
        }
        filterRow.addView(chip("All", null))
        owners.forEach { key -> filterRow.addView(chip(if (key == NO_NAME) "No name" else key, key)) }
    }

    private fun setOwnerFilter(key: String?, rerender: Boolean = true) {
        selectedOwner = key
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().apply {
            if (key == null) remove(PREF_OWNER) else putString(PREF_OWNER, key)
        }.apply()
        if (rerender) render()
    }

    /** Suggested bank: your own earlier card with the same first 6 digits first, else the offline database. */
    private fun bankSuggestion(digits: String): String =
        bankForBin(digits).ifEmpty { BinDatabase.lookup(this, digits)?.bank.orEmpty() }

    /** Bank of a saved card with the same first 6 digits, or "". */
    private fun bankForBin(digits: String): String {
        if (digits.length < 6) return ""
        val bin = digits.take(6)
        return cards.firstOrNull { it.bin() == bin && it.bank.isNotBlank() }?.bank.orEmpty()
    }

    /** A text field with a dropdown of earlier answers. You can still type anything. */
    private fun dropdownField(parent: LinearLayout, hint: String, value: String, options: List<String>): Pair<TextInputLayout, EditText> {
        val layout = TextInputLayout(this)
        layout.hint = hint
        val edit = MaterialAutoCompleteTextView(layout.context)
        edit.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
        edit.setAdapter(ArrayAdapter(this, android.R.layout.simple_dropdown_item_1line, options))
        edit.threshold = 1
        edit.setText(value, false)
        layout.addView(edit)
        if (options.isNotEmpty()) layout.endIconMode = TextInputLayout.END_ICON_DROPDOWN_MENU
        parent.addView(layout, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) })
        return layout to edit
    }

    // ---------- Dates: stored as yyyy-MM-dd, typed in the phone's usual format ----------

    private val usDates: Boolean get() = java.util.Locale.getDefault().country == "US"

    private fun entryPattern(): String = if (usDates) "MM/dd/yyyy" else "dd.MM.yyyy"

    private fun entryPatternHint(): String = if (usDates) "MM/DD/YYYY" else "DD.MM.YYYY"

    private fun isoToEntry(iso: String): String = runCatching {
        val date = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).parse(iso)!!
        java.text.SimpleDateFormat(entryPattern(), java.util.Locale.US).format(date)
    }.getOrDefault(iso)

    /**
     * Accepts "today", "2026-12-20", "20.12.2026", "20.12.26" and, with slashes, 12/20/2026 on US phones
     * or 20/12/2026 elsewhere. Returns yyyy-MM-dd, "" for blank, or null if it can't be read.
     */
    private fun parseDateInput(raw: String): String? {
        val text = raw.trim().lowercase()
        if (text.isEmpty()) return ""
        val cal = java.util.Calendar.getInstance()
        if (text == "today" || text == "heute" || text == "t") return isoOf(cal)
        val iso = Regex("^(\\d{4})-(\\d{1,2})-(\\d{1,2})$").find(text)
        val dotted = Regex("^(\\d{1,2})\\.(\\d{1,2})\\.(\\d{2}|\\d{4})$").find(text)
        val slashed = Regex("^(\\d{1,2})/(\\d{1,2})/(\\d{2}|\\d{4})$").find(text)
        val (y, m, d) = when {
            iso != null -> Triple(iso.groupValues[1], iso.groupValues[2], iso.groupValues[3])
            dotted != null -> Triple(dotted.groupValues[3], dotted.groupValues[2], dotted.groupValues[1])
            slashed != null && usDates -> Triple(slashed.groupValues[3], slashed.groupValues[1], slashed.groupValues[2])
            slashed != null -> Triple(slashed.groupValues[3], slashed.groupValues[2], slashed.groupValues[1])
            else -> return null
        }
        val year = y.toInt().let { if (y.length == 2) 2000 + it else it }
        val month = m.toInt()
        val day = d.toInt()
        cal.isLenient = false
        cal.clear()
        return runCatching {
            cal.set(year, month - 1, day)
            cal.time // throws if the date doesn't exist, e.g. 31.02.
            isoOf(cal)
        }.getOrNull()
    }

    private fun isoOf(cal: java.util.Calendar): String =
        "%04d-%02d-%02d".format(cal.get(java.util.Calendar.YEAR), cal.get(java.util.Calendar.MONTH) + 1, cal.get(java.util.Calendar.DAY_OF_MONTH))

    /** Typed date with a calendar button at the end that opens a picker (starting today if empty). */
    private fun dateField(parent: LinearLayout, hint: String, iso: String): Pair<TextInputLayout, EditText> {
        val pair = field(
            parent, "$hint (${entryPatternHint()})", if (iso.isBlank()) "" else isoToEntry(iso),
            InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_DATE,
        )
        pair.first.endIconMode = TextInputLayout.END_ICON_CUSTOM
        pair.first.endIconDrawable = ContextCompat.getDrawable(this, android.R.drawable.ic_menu_my_calendar)
        pair.first.endIconContentDescription = "Pick a date"
        pair.first.setEndIconOnClickListener { pickDate(pair.second) }
        return pair
    }

    private fun pickDate(edit: EditText) {
        val calendar = java.util.Calendar.getInstance()
        parseDateInput(edit.text.toString())?.takeIf { it.isNotEmpty() }?.let { iso ->
            runCatching { java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).parse(iso) }.getOrNull()
                ?.let { calendar.time = it }
        }
        val picker = android.app.DatePickerDialog(
            this,
            { _, year, month, day -> edit.setText(isoToEntry("%04d-%02d-%02d".format(year, month + 1, day))) },
            calendar.get(java.util.Calendar.YEAR),
            calendar.get(java.util.Calendar.MONTH),
            calendar.get(java.util.Calendar.DAY_OF_MONTH),
        )
        picker.setButton(android.content.DialogInterface.BUTTON_NEUTRAL, "Clear") { _, _ -> edit.setText("") }
        picker.show()
    }

    private fun setDropdownText(edit: EditText, text: String) {
        if (edit is MaterialAutoCompleteTextView) edit.setText(text, false) else edit.setText(text)
    }

    private fun field(parent: LinearLayout, hint: String, value: String, inputType: Int): Pair<TextInputLayout, EditText> {
        val layout = TextInputLayout(this)
        layout.hint = hint
        val edit = TextInputEditText(layout.context)
        edit.inputType = inputType
        edit.setText(value)
        layout.addView(edit)
        parent.addView(layout, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) })
        return layout to edit
    }

    /** Accepts "0729", "07/29", "7/29" or blank. Returns "MM/YY", "" for blank, or null if invalid. */
    private fun normalizeExpiry(raw: String): String? {
        val text = raw.trim()
        if (text.isEmpty()) return ""
        val match = Regex("^(\\d{1,2})\\s*[/\\-.]?\\s*(\\d{2})$").find(text) ?: return null
        val month = match.groupValues[1].toInt()
        if (month !in 1..12) return null
        return "%02d/%s".format(month, match.groupValues[2])
    }

    private fun copy(label: String, value: String) {
        val clipboard = getSystemService(ClipboardManager::class.java)
        val clip = ClipData.newPlainText(CLIP_LABEL, value)
        // Tells Android not to show the copied value in the clipboard preview.
        clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
        clipboard.setPrimaryClip(clip)
        toast("$label copied. Clipboard clears in 60 s while the app is open.")
        handler.removeCallbacks(clearClipboard)
        handler.postDelayed(clearClipboard, 60_000)
    }

    private val clearClipboard = Runnable {
        runCatching {
            val clipboard = getSystemService(ClipboardManager::class.java)
            if (clipboard.primaryClipDescription?.label == CLIP_LABEL) clipboard.clearPrimaryClip()
        }
    }

    private fun showDialog(builder: MaterialAlertDialogBuilder) {
        openDialog?.dismiss()
        openDialog = builder.show()
    }

    private fun showMessage(title: String, message: String) {
        showDialog(MaterialAlertDialogBuilder(this).setTitle(title).setMessage(message).setPositiveButton("OK", null))
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val CLIP_LABEL = "Card Archive"
        private const val PREFS = "ui"
        private const val PREF_OWNER = "owner_filter"
        private const val NO_NAME = "\u0000none"
    }
}
