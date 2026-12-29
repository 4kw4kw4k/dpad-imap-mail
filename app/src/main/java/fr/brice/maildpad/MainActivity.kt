package fr.brice.maildpad

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import kotlin.concurrent.thread

// Mail D-pad : entièrement au clavier physique, jamais de tactile obligatoire.
// Flèches naviguer, OK ouvrir/valider, B boîtes, Menu options, Retour revenir.
// Thème sombre assorti à Midori D-pad par défaut, clair en option (Menu).
class MainActivity : Activity() {

    private enum class Screen { SETUP, HOWTO, FOLDERS, LIST, MAIL, COMPOSE }

    private lateinit var root: LinearLayout
    private lateinit var header: TextView
    private lateinit var bottomBar: LinearLayout
    private var bottomActions: List<() -> Unit> = emptyList()
    private var listView: ListView? = null
    private var sendAction: (() -> Unit)? = null
    private var howToReturn = Screen.SETUP
    private lateinit var content: LinearLayout

    private var screen = Screen.LIST
    private var composeReturn = Screen.LIST
    private var folders: List<MailFolder> = emptyList()
    private var currentFolder = MailFolder("INBOX", "Boîte de réception", "inbox")
    private var headers: List<MailHeader> = emptyList()
    private var totalExists = 0
    private var loadedEndSeq = 0 // seq du plus ancien chargé
    private var unseenCount = 0
    private var current: MailHeader? = null
    private var currentBody = ""
    private var composeFields: Triple<EditText, EditText, EditText>? = null
    private var busy = false

    // Palette sombre Midori D-pad : fond #101418, panneau #1E262C,
    // accent #7AC74F, texte #F2F5F0, secondaire #9AA7B1.
    private var darkModeCache: Boolean? = null
    private val darkMode: Boolean
        get() = darkModeCache ?: getSharedPreferences("maildpad", Context.MODE_PRIVATE)
            .getBoolean("dark_mode", true).also { darkModeCache = it }

    private val bg get() = if (darkMode) Color.rgb(16, 20, 24) else Color.WHITE
    private val panel get() = if (darkMode) Color.rgb(30, 38, 44) else Color.rgb(220, 235, 248)
    private val accent get() = if (darkMode) Color.rgb(122, 199, 79) else Color.rgb(18, 64, 110)
    private val textMain get() = if (darkMode) Color.rgb(242, 245, 240) else Color.rgb(25, 25, 25)
    private val textMuted get() = if (darkMode) Color.rgb(154, 167, 177) else Color.rgb(80, 90, 100)
    private val headerBg get() = if (darkMode) Color.rgb(30, 38, 44) else Color.rgb(18, 64, 110)
    private val headerText get() = if (darkMode) Color.rgb(122, 199, 79) else Color.WHITE
    private val selBg get() = if (darkMode) Color.rgb(36, 51, 31) else Color.rgb(255, 248, 205)
    private val divider get() = if (darkMode) Color.rgb(44, 54, 62) else Color.rgb(200, 200, 200)

    // Densité bornée (~480 dp de large) quel que soit le DPI Override
    // système (120 ou 240 dpi) : même rendu physique, dialogues inclus.
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(UiDensity.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
        }
        header = TextView(this).apply {
            setBackgroundColor(headerBg); setTextColor(headerText)
            textSize = 18f; setTypeface(typeface, Typeface.BOLD)
            setPadding(16, 10, 16, 10); includeFontPadding = true
            minHeight = 48; maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(panel)
            minimumHeight = 52
        }
        root.addView(header)
        root.addView(content)
        root.addView(bottomBar)
        setContentView(root)

        MailAlarm.schedule(this)
        if (Account.hasAccount(this)) {
            loadCachedFolders()
            loadCachedHeaders()
            showList()
            refresh()
        } else {
            showSetup()
        }
    }

    private fun applyThemeColors() {
        root.setBackgroundColor(bg)
        content.setBackgroundColor(bg)
        header.setBackgroundColor(headerBg); header.setTextColor(headerText)
        bottomBar.setBackgroundColor(panel)
    }

    private fun toggleTheme() {
        val prefs = getSharedPreferences("maildpad", Context.MODE_PRIVATE)
        val next = !darkMode
        darkModeCache = next
        prefs.edit().putBoolean("dark_mode", next).apply()
        applyThemeColors()
        toast(if (darkMode) "Mode sombre (Midori)" else "Mode clair")
        when (screen) {
            Screen.SETUP -> showSetup()
            Screen.HOWTO -> showHowTo()
            Screen.FOLDERS -> showFolders(refreshRemote = false)
            Screen.LIST -> showList()
            Screen.MAIL -> current?.let { openMail(it, reload = false) } ?: showList()
            Screen.COMPOSE -> {
                val f = composeFields
                val ret = composeReturn
                if (f != null) {
                    showCompose(f.first.text.toString(), f.second.text.toString(), f.third.text.toString())
                    composeReturn = ret
                } else showList()
            }
        }
    }

    /** Fond de sélection D-pad : cadre accent épais, bien visible dans les deux thèmes. */
    private fun selectorDrawable(): StateListDrawable {
        fun shape(fill: Int, stroke: Int, width: Int) = GradientDrawable().apply {
            setColor(fill); setStroke(width, stroke)
        }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), shape(selBg, accent, 4))
            addState(intArrayOf(android.R.attr.state_selected), shape(selBg, accent, 4))
            addState(intArrayOf(android.R.attr.state_pressed), shape(selBg, accent, 4))
            addState(intArrayOf(), shape(Color.TRANSPARENT, Color.TRANSPARENT, 0))
        }
    }

    private fun focusableBackground(): StateListDrawable {
        fun shape(fill: Int, stroke: Int, width: Int) = GradientDrawable().apply {
            setColor(fill); setStroke(width, stroke); cornerRadius = 6f
        }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), shape(selBg, accent, 4))
            addState(intArrayOf(android.R.attr.state_pressed), shape(selBg, accent, 4))
            addState(intArrayOf(), shape(panel, divider, 2))
        }
    }

    // ---------- écrans ----------

    private fun setScreen(
        title: String,
        left: Pair<String, () -> Unit>,
        center: Pair<String, () -> Unit>,
        right: Pair<String, () -> Unit>
    ) {
        header.text = title
        content.removeAllViews()
        bottomBar.removeAllViews()
        bottomActions = listOf(left.second, center.second, right.second)
        for ((text, action) in listOf(left, center, right)) {
            val btn = TextView(this).apply {
                this.text = text; textSize = 15f; includeFontPadding = true
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(accent); gravity = Gravity.CENTER
                setPadding(6, 12, 6, 12); minHeight = 52; maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                isFocusable = true
                background = focusableBackground()
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener { action() }
            }
            bottomBar.addView(btn)
        }
    }

    private fun label(text: String, size: Float = 15f, bold: Boolean = false): TextView =
        TextView(this).apply {
            this.text = text; textSize = size; setTextColor(textMain)
            if (bold) setTypeface(typeface, Typeface.BOLD)
            setPadding(16, 8, 16, 4); includeFontPadding = true
        }

    private fun field(hint: String, password: Boolean = false, multiline: Boolean = false): EditText =
        EditText(this).apply {
            this.hint = hint; textSize = 16f; includeFontPadding = true
            setTextColor(textMain); setHintTextColor(textMuted)
            background = focusableBackground()
            setPadding(16, 12, 16, 12)
            isFocusable = true
            inputType = when {
                password -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                multiline -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                    InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                else -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
            }
            if (multiline) { minLines = 6; gravity = Gravity.TOP }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(12, 4, 12, 4) }
        }

    private fun actionLabel(text: String, onClick: () -> Unit): TextView =
        label(text, 17f, true).apply {
            isFocusable = true
            setTextColor(accent)
            background = focusableBackground()
            setPadding(16, 14, 16, 14)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(12, 8, 12, 8) }
            setOnClickListener { onClick() }
        }

    private fun showSetup() {
        screen = Screen.SETUP
        setScreen(
            "Mail D-pad — Configuration",
            "How To" to { howToReturn = Screen.SETUP; showHowTo() },
            "Valider" to { /* validation dans le formulaire */ },
            "Menu" to { showMenu() }
        )
        val cfg = Account.config(this)
        val scroll = ScrollView(this)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(label("Adresse e-mail", 15f, true))
        val emailField = field("exemple@fournisseur.fr").apply { setText(cfg.email) }
        col.addView(emailField)
        col.addView(label("Mot de passe", 15f, true))
        val pwField = field("Mot de passe ou mot de passe d'application", password = true)
        col.addView(pwField)
        val status = label("", 14f)
        // Champs serveur, remplis par préréglage ou à la main
        col.addView(label("Identifiant (si différent de l'adresse)", 15f, true))
        val userField = field("Identifiant").apply {
            setText(if (cfg.username == cfg.email) "" else cfg.username)
            inputType = InputType.TYPE_CLASS_TEXT
        }
        col.addView(userField)
        col.addView(label("Serveur IMAP (réception)", 15f, true))
        val imapHost = field("imap.fournisseur.fr").apply {
            setText(cfg.imapHost); inputType = InputType.TYPE_CLASS_TEXT
        }
        col.addView(imapHost)
        val imapPort = field("Port IMAP (993)").apply {
            setText(cfg.imapPort.toString())
            inputType = InputType.TYPE_CLASS_NUMBER
        }
        col.addView(imapPort)
        var imapSec = cfg.imapSecurity
        val imapSecBtn = actionLabel("Sécurité IMAP : $imapSec (OK pour changer)") {}
        imapSecBtn.setOnClickListener {
            imapSec = if (imapSec == "SSL") "STARTTLS" else "SSL"
            imapSecBtn.text = "Sécurité IMAP : $imapSec (OK pour changer)"
            if (imapPort.text.toString() in listOf("993", "143"))
                imapPort.setText(if (imapSec == "SSL") "993" else "143")
        }
        col.addView(imapSecBtn)
        col.addView(label("Serveur SMTP (envoi)", 15f, true))
        val smtpHost = field("smtp.fournisseur.fr").apply {
            setText(cfg.smtpHost); inputType = InputType.TYPE_CLASS_TEXT
        }
        col.addView(smtpHost)
        val smtpPort = field("Port SMTP (465 ou 587)").apply {
            setText(cfg.smtpPort.toString())
            inputType = InputType.TYPE_CLASS_NUMBER
        }
        col.addView(smtpPort)
        var smtpSec = cfg.smtpSecurity
        val smtpSecBtn = actionLabel("Sécurité SMTP : $smtpSec (OK pour changer)") {}
        smtpSecBtn.setOnClickListener {
            smtpSec = if (smtpSec == "SSL") "STARTTLS" else "SSL"
            smtpSecBtn.text = "Sécurité SMTP : $smtpSec (OK pour changer)"
            if (smtpPort.text.toString() in listOf("465", "587"))
                smtpPort.setText(if (smtpSec == "SSL") "465" else "587")
        }
        col.addView(smtpSecBtn)
        col.addView(actionLabel("Détecter le fournisseur depuis l'adresse") {
            val email = emailField.text.toString().trim()
            if (!email.contains("@")) { status.text = "Saisis d'abord l'adresse e-mail."; return@actionLabel }
            val preset = Providers.preset(email)
            imapHost.setText(preset.imapHost); imapPort.setText(preset.imapPort.toString())
            imapSec = preset.imapSecurity
            imapSecBtn.text = "Sécurité IMAP : $imapSec (OK pour changer)"
            smtpHost.setText(preset.smtpHost); smtpPort.setText(preset.smtpPort.toString())
            smtpSec = preset.smtpSecurity
            smtpSecBtn.text = "Sécurité SMTP : $smtpSec (OK pour changer)"
            status.text = "Réglages proposés pour ${email.substringAfter('@')}, vérifie-les puis valide."
        })
        col.addView(status)
        val validate = {
            val email = emailField.text.toString().trim()
            val pw = pwField.text.toString().replace(" ", "")
            if (!email.contains("@") || pw.isBlank()) {
                status.text = "Adresse ou mot de passe manquant."
            } else {
                // Autodétection si les serveurs sont vides
                if (imapHost.text.isBlank() || smtpHost.text.isBlank()) {
                    val preset = Providers.preset(email)
                    if (imapHost.text.isBlank()) { imapHost.setText(preset.imapHost); imapPort.setText(preset.imapPort.toString()); imapSec = preset.imapSecurity }
                    if (smtpHost.text.isBlank()) { smtpHost.setText(preset.smtpHost); smtpPort.setText(preset.smtpPort.toString()); smtpSec = preset.smtpSecurity }
                }
                val config = MailConfig(
                    email,
                    userField.text.toString().trim().ifBlank { email },
                    imapHost.text.toString().trim(),
                    imapPort.text.toString().toIntOrNull() ?: 993, imapSec,
                    smtpHost.text.toString().trim(),
                    smtpPort.text.toString().toIntOrNull() ?: 587, smtpSec
                )
                status.text = "Test de connexion en cours…"
                runAsync({
                    val imap = ImapClient(config, pw)
                    try { imap.connect() } finally { imap.close() }
                }, {
                    Account.save(this@MainActivity, config, pw)
                    toast("Connexion OK, compte enregistré")
                    currentFolder = MailFolder("INBOX", "Boîte de réception", "inbox")
                    headers = emptyList(); folders = emptyList()
                    showList(); refresh()
                }, { e -> status.text = e.message })
            }
        }
        col.addView(actionLabel("▶ Valider et tester la connexion") { validate() })
        // Bouton central du bas = Valider aussi
        bottomActions = listOf(bottomActions[0], { validate() }, bottomActions[2])
        (bottomBar.getChildAt(1) as? TextView)?.setOnClickListener { validate() }
        scroll.addView(col)
        content.addView(scroll)
        emailField.requestFocus()
    }

    private fun showHowTo() {
        screen = Screen.HOWTO
        setScreen(
            "How To — Configuration",
            "Retour" to { backFromHowTo() },
            "Compte" to { showSetup() },
            "Menu" to { showMenu() }
        )
        val text = """
            Mail D-pad fonctionne avec tout fournisseur proposant IMAP et SMTP, sans services Google.

            1. Adresse et mot de passe
            Saisis ton adresse e-mail complète. Le mot de passe est stocké chiffré sur cet appareil uniquement, jamais en clair.

            2. Mot de passe d'application
            Gmail, Yahoo et iCloud refusent le mot de passe habituel dans les applications tierces : il faut un mot de passe d'application.
            • Gmail : myaccount.google.com/apppasswords, validation en deux étapes requise, 16 caractères. Indisponible si ta validation ne repose que sur des clés de sécurité ou si ton compte est en Protection avancée.
            • Yahoo : réglages du compte, sécurité, générer un mot de passe d'application.
            • iCloud : appleid.apple.com, connexion et sécurité, mots de passe pour applications.
            • Outlook, Orange, Free, SFR, La Poste et la plupart des autres : mot de passe habituel, sauf si le fournisseur exige aussi un mot de passe d'application.

            3. Fournisseur détecté automatiquement
            Gmail, Outlook/Hotmail, Yahoo, iCloud, Orange, Free, SFR et La Poste sont préréglés : saisis l'adresse, touche « Détecter le fournisseur », vérifie, puis valide. Pour un autre domaine, imap.ton-domaine et smtp.ton-domaine sont proposés.

            4. Réglages manuels
            Tout reste modifiable : serveur IMAP, port (993 en SSL, 143 en STARTTLS), serveur SMTP, port (465 en SSL, 587 en STARTTLS), et identifiant si ton fournisseur en utilise un différent de l'adresse e-mail.

            5. Touches
            Flèches naviguer, OK ouvrir ou valider, B boîtes, R actualiser, N nouveau message, Menu options. Les trois boutons en bas de l'écran reprennent les actions principales de chaque écran, comme sur Midori D-pad.
        """.trimIndent()
        val body = label(text, 15f)
        val scroll = ScrollView(this).apply {
            isFocusable = true
            addView(body)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        content.addView(scroll)
        scroll.requestFocus()
    }

    private fun backFromHowTo() {
        when (howToReturn) {
            Screen.LIST -> showList()
            Screen.FOLDERS -> showFolders(refreshRemote = false)
            Screen.MAIL -> current?.let { openMail(it, reload = false) } ?: showList()
            else -> showSetup()
        }
    }

    private fun showFolders(refreshRemote: Boolean = true) {
        screen = Screen.FOLDERS
        current = null
        setScreen("Boîtes",
            "Retour" to { showList() },
            "Ouvrir" to { listView?.let { lv -> val pos = lv.selectedItemPosition; if (pos in folders.indices) openFolder(folders[pos]) } },
            "Menu" to { showMenu() })
        if (folders.isEmpty()) {
            content.addView(label(
                if (busy) "Chargement des boîtes…" else "Aucune boîte chargée.\nMenu > Actualiser les boîtes.", 15f
            ))
        } else {
            val list = ListView(this).apply {
                adapter = FolderAdapter()
                isFocusable = true
                selector = selectorDrawable()
                setBackgroundColor(bg)
                dividerHeight = 1
                setOnItemClickListener { _, _, pos, _ -> openFolder(folders[pos]) }
            }
            listView = list
            content.addView(list)
            list.requestFocus()
            val idx = folders.indexOfFirst { it.name == currentFolder.name }
            list.setSelection(if (idx >= 0) idx else 0)
        }
        if (refreshRemote) refreshFolders()
    }

    private inner class FolderAdapter : ArrayAdapter<MailFolder>(this, 0, folders) {
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val f = getItem(position)!!
            val row = (convertView as? TextView) ?: TextView(this@MainActivity).apply {
                textSize = 17f; includeFontPadding = true
                setPadding(16, 14, 16, 14); minHeight = 52; maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            }
            val marker = if (f.name == currentFolder.name) "▶ " else "   "
            val unseen = if (f.unseen > 0) "  (${f.unseen} non lu${if (f.unseen > 1) "s" else ""})" else ""
            row.text = marker + f.display + unseen
            row.typeface = if (f.unseen > 0 || f.name == currentFolder.name) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            row.setTextColor(if (f.unseen > 0) accent else textMain)
            row.setBackgroundColor(Color.TRANSPARENT)
            return row
        }
    }

    private fun openFolder(folder: MailFolder) {
        if (folder.name != currentFolder.name) {
            currentFolder = folder
            headers = emptyList()
            totalExists = 0; loadedEndSeq = 0
            unseenCount = if (folder.unseen > 0) folder.unseen else 0
            loadCachedHeaders()
        }
        showList()
        refresh()
    }

    private fun showList() {
        screen = Screen.LIST
        val title = if (unseenCount > 0)
            "${currentFolder.display} ($unseenCount non lu${if (unseenCount > 1) "s" else ""})"
        else currentFolder.display
        setScreen(title,
            "Boîtes" to { showFolders() },
            "Nouveau" to { showCompose("", "", "") },
            "Menu" to { showMenu() })
        if (headers.isEmpty()) {
            content.addView(label(
                if (busy) "Chargement…" else "Aucun message dans cette boîte.\nR : actualiser · B : autres boîtes.", 15f
            ))
            return
        }
        val list = ListView(this).apply {
            adapter = HeaderAdapter()
            isFocusable = true
            selector = selectorDrawable()
            setBackgroundColor(bg)
            dividerHeight = 1
            setOnItemClickListener { _, _, pos, _ -> openMail(headers[pos]) }
        }
        listView = list
        content.addView(list)
        list.requestFocus()
        list.setSelection(0)
    }

    private inner class HeaderAdapter : ArrayAdapter<MailHeader>(this, 0, headers) {
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val h = getItem(position)!!
            val col = (convertView as? LinearLayout) ?: LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(16, 8, 16, 8)
                val from = TextView(this@MainActivity).apply { textSize = 16f; includeFontPadding = true }
                val subj = TextView(this@MainActivity).apply { textSize = 14f; includeFontPadding = true }
                addView(from); addView(subj)
                tag = from to subj
            }
            val pair = col.tag as Pair<*, *>
            val from = pair.first as TextView
            val subj = pair.second as TextView
            val who = if (currentFolder.kind == "sent" || currentFolder.kind == "drafts")
                "À : " + h.to.ifBlank { h.from } else h.from
            from.text = (if (h.seen) "" else "● ") + who + "   " + h.date
            from.typeface = if (h.seen) Typeface.DEFAULT else Typeface.DEFAULT_BOLD
            from.setTextColor(if (h.seen) textMuted else accent)
            from.maxLines = 1; from.ellipsize = android.text.TextUtils.TruncateAt.END
            subj.text = h.subject
            subj.typeface = if (h.seen) Typeface.DEFAULT else Typeface.DEFAULT_BOLD
            subj.setTextColor(textMain)
            subj.maxLines = 1; subj.ellipsize = android.text.TextUtils.TruncateAt.END
            col.setBackgroundColor(Color.TRANSPARENT)
            return col
        }
    }

    private fun openMail(h: MailHeader, reload: Boolean = true) {
        current = h
        screen = Screen.MAIL
        setScreen(h.subject.take(60),
            "Retour" to { current = null; showList() },
            "Répondre" to { replyCurrent() },
            "Menu" to { showMenu() })
        val info = label(
            "${h.from} <${h.fromAddr}>" +
                (if (h.toAddr.isNotBlank()) "\nÀ : ${h.to} <${h.toAddr}>" else "") +
                "\n${h.date}", 13f
        ).apply { setTextColor(textMuted) }
        content.addView(info)
        val body = label(if (reload) "Chargement du message…" else currentBody, 16f)
        val scroll = ScrollView(this).apply {
            isFocusable = true
            addView(body)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        content.addView(scroll)
        scroll.requestFocus()
        if (!reload) return
        val folderName = currentFolder.name
        runAsync({
            val imap = connectImap()
            try {
                imap.selectFolderOnly(folderName)
                imap.fetchBodyText(h.uid)
            } finally { imap.close() }
        }, { text ->
            currentBody = text
            body.text = text
            if (!h.seen) {
                headers = headers.map { if (it.uid == h.uid) it.copy(seen = true) else it }
                current = h.copy(seen = true)
                if (unseenCount > 0) unseenCount--
                saveCachedHeaders()
            }
        }, { e -> body.text = "Erreur : ${e.message}" })
    }

    private fun showCompose(to: String, subject: String, quoted: String) {
        composeReturn = if (screen == Screen.MAIL) Screen.MAIL else Screen.LIST
        screen = Screen.COMPOSE
        setScreen("Nouveau message",
            "Retour" to { onKeyDown(KeyEvent.KEYCODE_BACK, null) },
            "Envoyer" to { sendAction?.invoke() },
            "Menu" to { showMenu() })
        val scroll = ScrollView(this)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(label("À", 15f, true))
        val toField = field("destinataire@exemple.fr").apply { setText(to) }
        col.addView(toField)
        col.addView(label("Objet", 15f, true))
        val subjField = field("Objet").apply {
            setText(subject)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        col.addView(subjField)
        col.addView(label("Message", 15f, true))
        val bodyField = field("Ton message…", multiline = true).apply { setText(quoted) }
        col.addView(bodyField)
        val status = label("", 14f)
        col.addView(status)
        composeFields = Triple(toField, subjField, bodyField)
        val doSend = {
            val dest2 = toField.text.toString().trim()
            if (!dest2.contains("@")) { status.text = "Destinataire invalide." }
            else {
                status.text = "Envoi en cours…"
                runAsync({
                    Smtp.send(Account.config(this@MainActivity), Account.password(this@MainActivity),
                        dest2, subjField.text.toString(), bodyField.text.toString())
                }, {
                    toast("Message envoyé"); current = null; showList()
                }, { e -> status.text = e.message })
            }
        }
        sendAction = doSend
        col.addView(actionLabel("▶ Envoyer") {
            val dest = toField.text.toString().trim()
            if (!dest.contains("@")) { status.text = "Destinataire invalide."; return@actionLabel }
            doSend()
        })
        scroll.addView(col)
        content.addView(scroll)
        if (to.isBlank()) toField.requestFocus() else bodyField.requestFocus()
    }

    // ---------- actions ----------

    private fun connectImap(): ImapClient {
        val imap = ImapClient(Account.config(this), Account.password(this))
        imap.connect()
        return imap
    }

    private fun refreshFolders() {
        if (busy || !Account.hasAccount(this)) return
        busy = true
        runAsync({
            val imap = connectImap()
            try { imap.listFolders() } finally { imap.close() }
        }, { list ->
            busy = false
            folders = list
            saveCachedFolders()
            // Garder le dossier courant synchronisé (nom affiché, non-lus)
            list.firstOrNull { it.name == currentFolder.name }?.let { currentFolder = it }
            if (screen == Screen.FOLDERS) showFolders(refreshRemote = false)
            else if (screen == Screen.LIST && headers.isEmpty()) refresh()
        }, { e ->
            busy = false
            if (folders.isEmpty() && screen == Screen.FOLDERS) showError(e.message ?: "Erreur inconnue")
            if (screen == Screen.FOLDERS) showFolders(refreshRemote = false)
        })
    }

    private fun refresh() {
        if (busy) return
        busy = true
        val folderName = currentFolder.name
        toast("Actualisation…")
        runAsync({
            val imap = connectImap()
            try {
                val (exists, unseen) = imap.selectFolder(folderName)
                val list = imap.fetchHeaders(exists)
                Triple(exists, unseen, list)
            } finally { imap.close() }
        }, { (exists, unseen, list) ->
            busy = false
            if (folderName == currentFolder.name) {
                totalExists = exists; unseenCount = unseen; headers = list
                if (folderName == "INBOX") {
                    getSharedPreferences("maildpad", Context.MODE_PRIVATE)
                        .edit().putInt("last_unseen", unseen).apply()
                }
                loadedEndSeq = maxOf(1, exists - PAGE_SIZE + 1)
                saveCachedHeaders()
                folders = folders.map {
                    if (it.name == folderName) it.copy(unseen = unseen) else it
                }
                toast("${list.size} messages, $unseen non lu(s)")
                if (screen == Screen.LIST) showList()
                else if (screen == Screen.FOLDERS) refreshFolders()
            }
        }, { e ->
            busy = false
            showError(e.message ?: "Erreur inconnue")
            if (screen == Screen.LIST) showList()
        })
    }

    private fun loadMore() {
        if (busy || loadedEndSeq <= 1) { toast("Plus de messages anciens"); return }
        busy = true
        val end = loadedEndSeq - 1
        val folderName = currentFolder.name
        runAsync({
            val imap = connectImap()
            try {
                imap.selectFolderOnly(folderName)
                imap.fetchHeaders(end)
            } finally { imap.close() }
        }, { older ->
            busy = false
            headers = headers + older
            loadedEndSeq = maxOf(1, end - PAGE_SIZE + 1)
            toast("${older.size} messages plus anciens chargés")
            showList()
        }, { e -> busy = false; showError(e.message ?: "Erreur") })
    }

    /** Candidats serveur pour un type de dossier, d'après la liste réelle. */
    private fun folderCandidates(kind: String): List<String> {
        val found = folders.filter { it.kind == kind }.map { it.name }
        val fallbacks = when (kind) {
            "trash" -> listOf("Trash", "Corbeille", "Deleted Items", "[Gmail]/Trash", "[Gmail]/Corbeille")
            "all" -> listOf("Archive", "Archives", "[Gmail]/All Mail", "[Gmail]/Tous les messages")
            "inbox" -> listOf("INBOX")
            "spam" -> listOf("Junk", "Spam", "Indésirables", "[Gmail]/Spam", "[Gmail]/Indésirables")
            else -> emptyList()
        }
        return (found + fallbacks).distinct()
    }

    private fun moveCurrent(kind: String, doneMsg: String) {
        val h = current ?: return
        val folderName = currentFolder.name
        val candidates = folderCandidates(kind)
        runAsync({
            val imap = connectImap()
            try {
                imap.selectFolderOnly(folderName)
                imap.moveToAny(h.uid, candidates)
            } finally { imap.close() }
        }, {
            removeCurrentFromList(h, doneMsg)
        }, { e -> showError(e.message ?: "Erreur") })
    }

    private fun deleteCurrentPermanently() {
        val h = current ?: return
        val folderName = currentFolder.name
        runAsync({
            val imap = connectImap()
            try {
                imap.selectFolderOnly(folderName)
                imap.deletePermanently(h.uid)
            } finally { imap.close() }
        }, {
            removeCurrentFromList(h, "Message supprimé définitivement")
        }, { e -> showError(e.message ?: "Erreur") })
    }

    private fun removeCurrentFromList(h: MailHeader, doneMsg: String) {
        headers = headers.filter { it.uid != h.uid }
        if (!h.seen && unseenCount > 0) unseenCount--
        if (totalExists > 0) totalExists--
        current = null
        saveCachedHeaders()
        toast(doneMsg)
        showList()
    }

    private fun toggleSeenCurrent() {
        val h = current ?: return
        val target = !h.seen
        val folderName = currentFolder.name
        runAsync({
            val imap = connectImap()
            try {
                imap.selectFolderOnly(folderName)
                imap.markSeen(h.uid, target)
            } finally { imap.close() }
        }, {
            headers = headers.map { if (it.uid == h.uid) it.copy(seen = target) else it }
            current = h.copy(seen = target)
            unseenCount = (unseenCount + if (target) -1 else 1).coerceAtLeast(0)
            saveCachedHeaders()
            toast(if (target) "Marqué lu" else "Marqué non lu")
            current = null
            showList()
        }, { e -> showError(e.message ?: "Erreur") })
    }

    private fun replyCurrent() {
        val h = current ?: return
        if (currentFolder.kind == "drafts") {
            showCompose(h.toAddr, h.subject, currentBody)
            return
        }
        val dest = if (currentFolder.kind == "sent") h.toAddr else h.fromAddr
        val subj = if (h.subject.startsWith("Re:", true)) h.subject else "Re: ${h.subject}"
        showCompose(dest, subj, "\n\n")
    }

    // ---------- menu / touches ----------

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_MENU -> { showMenu(); return true }
            KeyEvent.KEYCODE_B -> if ((screen == Screen.LIST || screen == Screen.MAIL) &&
                Account.hasAccount(this)) { showFolders(); return true }
            KeyEvent.KEYCODE_R -> if (screen == Screen.LIST && Account.hasAccount(this)) {
                refresh(); return true
            }
            KeyEvent.KEYCODE_N -> if ((screen == Screen.LIST || screen == Screen.FOLDERS) &&
                Account.hasAccount(this)) { showCompose("", "", ""); return true }
            KeyEvent.KEYCODE_BACK -> {
                when (screen) {
                    Screen.MAIL -> { current = null; showList(); return true }
                    Screen.LIST -> if (Account.hasAccount(this)) { showFolders(); return true }
                    Screen.FOLDERS -> { showList(); return true }
                    Screen.COMPOSE -> {
                        if (composeReturn == Screen.MAIL && current != null) {
                            openMail(current!!, reload = false)
                        } else { current = null; showList() }
                        return true
                    }
                    Screen.HOWTO -> { backFromHowTo(); return true }
                    Screen.SETUP -> { /* sortie normale */ }
                }
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun dialogBuilder(): AlertDialog.Builder =
        AlertDialog.Builder(
            this,
            if (darkMode) android.R.style.Theme_Material_Dialog_Alert
            else android.R.style.Theme_Material_Light_Dialog_Alert
        )

    private fun showMenu() {
        val themeItem = if (darkMode) "Mode clair" else "Mode sombre (Midori)"
        when (screen) {
            Screen.MAIL -> {
                val replyItem = if (currentFolder.kind == "drafts") "Reprendre le brouillon" else "Répondre"
                val archiveItem = when (currentFolder.kind) {
                    "trash" -> "Restaurer vers la réception"
                    "spam" -> "Non indésirable (réception)"
                    "all" -> "Déplacer vers la réception"
                    else -> "Archiver"
                }
                val deleteItem = if (currentFolder.kind == "trash")
                    "Supprimer définitivement" else "Supprimer"
                val items = arrayOf(
                    replyItem, "Marquer lu / non lu", archiveItem, deleteItem,
                    "Boîtes", "How To", themeItem, "Retour à la liste"
                )
                dialogBuilder().setTitle(currentFolder.display)
                    .setItems(items) { _, which ->
                        when (which) {
                            0 -> replyCurrent()
                            1 -> toggleSeenCurrent()
                            2 -> when (currentFolder.kind) {
                                "trash", "spam", "all" ->
                                    moveCurrent("inbox", "Message déplacé vers la réception")
                                else -> moveCurrent("all", "Message archivé")
                            }
                            3 -> confirmDelete()
                            4 -> showFolders()
                            5 -> { howToReturn = Screen.MAIL; showHowTo() }
                            6 -> toggleTheme()
                            7 -> { current = null; showList() }
                        }
                    }.show()
            }
            Screen.FOLDERS -> {
                val items = arrayOf(
                    "Actualiser les boîtes", "Nouveau message", "How To", themeItem,
                    "Configuration du compte"
                )
                dialogBuilder().setTitle("Boîtes")
                    .setItems(items) { _, which ->
                        when (which) {
                            0 -> refreshFolders()
                            1 -> showCompose("", "", "")
                            2 -> { howToReturn = Screen.FOLDERS; showHowTo() }
                            3 -> toggleTheme()
                            4 -> showSetup()
                        }
                    }.show()
            }
            Screen.COMPOSE -> {
                dialogBuilder().setTitle("Nouveau message")
                    .setItems(arrayOf("How To", themeItem)) { _, which ->
                        if (which == 0) { howToReturn = Screen.LIST; showHowTo() } else toggleTheme()
                    }.show()
            }
            Screen.SETUP, Screen.HOWTO -> {
                dialogBuilder().setTitle("Mail D-pad")
                    .setItems(arrayOf("How To", themeItem)) { _, which ->
                        if (which == 0) { howToReturn = Screen.SETUP; showHowTo() } else toggleTheme()
                    }.show()
            }
            else -> {
                val items = arrayOf(
                    "Boîtes", "Actualiser", "Nouveau message",
                    "Messages plus anciens", "How To", themeItem, "Configuration du compte"
                )
                dialogBuilder().setTitle(currentFolder.display)
                    .setItems(items) { _, which ->
                        when (which) {
                            0 -> showFolders()
                            1 -> refresh()
                            2 -> showCompose("", "", "")
                            3 -> loadMore()
                            4 -> { howToReturn = Screen.LIST; showHowTo() }
                            5 -> toggleTheme()
                            6 -> showSetup()
                        }
                    }.show()
            }
        }
    }

    private fun confirmDelete() {
        val permanent = currentFolder.kind == "trash"
        dialogBuilder()
            .setTitle(if (permanent) "Supprimer définitivement ?" else "Supprimer ce message ?")
            .setMessage(
                if (permanent) "Il sera effacé pour de bon, sans retour possible."
                else "Il ira dans la corbeille."
            )
            .setPositiveButton("Supprimer") { _, _ ->
                if (permanent) deleteCurrentPermanently()
                else moveCurrent("trash", "Message supprimé")
            }
            .setNegativeButton("Annuler", null)
            .show()
    }

    // ---------- utilitaires ----------

    private fun <T> runAsync(work: () -> T, ok: (T) -> Unit, err: (Exception) -> Unit) {
        thread {
            try {
                val result = work()
                runOnUiThread { ok(result) }
            } catch (e: Exception) {
                runOnUiThread { err(e) }
            }
        }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private fun showError(msg: String) {
        dialogBuilder()
            .setTitle("Mail D-pad")
            .setMessage(msg)
            .setPositiveButton("OK", null)
            .show()
    }

    // Caches locaux bornés : 30 en-têtes par boîte, liste des boîtes plafonnée.
    // Écritures hors thread UI (avant : disque sur le thread principal),
    // sérialisées pour ne jamais entrelacer deux écritures du même fichier.
    private val cacheWriteLock = Any()

    private fun writeCacheAsync(file: File, text: String) {
        thread {
            synchronized(cacheWriteLock) {
                try { file.writeText(text) } catch (_: Exception) {}
            }
        }
    }

    private fun clean(s: String) = s.replace("\t", " ").replace("\n", " ").replace("\r", " ")

    private fun headersCacheFile(folderName: String): File {
        val key = folderName.hashCode().toUInt().toString(16)
        return File(filesDir, "headers-$key.tsv")
    }

    private fun saveCachedHeaders() {
        try {
            val sb = StringBuilder()
            for (h in headers.take(PAGE_SIZE)) {
                sb.append(h.uid).append('\t')
                    .append(clean(h.from)).append('\t')
                    .append(clean(h.fromAddr)).append('\t')
                    .append(clean(h.subject)).append('\t')
                    .append(h.date).append('\t')
                    .append(if (h.seen) "1" else "0").append('\t')
                    .append(clean(h.to)).append('\t')
                    .append(clean(h.toAddr)).append('\n')
            }
            writeCacheAsync(headersCacheFile(currentFolder.name), sb.toString())
        } catch (_: Exception) {}
    }

    private fun loadCachedHeaders() {
        try {
            var f = headersCacheFile(currentFolder.name)
            if (!f.exists() && currentFolder.kind == "inbox") {
                val legacy = File(filesDir, "headers.tsv") // cache 1.0.0
                if (legacy.exists()) f = legacy
            }
            if (!f.exists() || f.length() > 256 * 1024) return
            headers = f.readLines().take(PAGE_SIZE).mapNotNull { line ->
                val p = line.split("\t")
                if (p.size < 6) null else MailHeader(
                    p[0].toLongOrNull() ?: return@mapNotNull null,
                    p[1], p[2], p[3], p[4], p[5] == "1",
                    if (p.size > 6) p[6] else "", if (p.size > 7) p[7] else ""
                )
            }
            if (unseenCount == 0) unseenCount = headers.count { !it.seen }
        } catch (_: Exception) {}
    }

    private fun saveCachedFolders() {
        try {
            val sb = StringBuilder()
            for (f in folders.take(100)) {
                sb.append(clean(f.name)).append('\t')
                    .append(clean(f.display)).append('\t')
                    .append(f.kind).append('\t')
                    .append(f.unseen).append('\n')
            }
            writeCacheAsync(File(filesDir, "folders.tsv"), sb.toString())
        } catch (_: Exception) {}
    }

    private fun loadCachedFolders() {
        try {
            val f = File(filesDir, "folders.tsv")
            if (!f.exists() || f.length() > 256 * 1024) return
            folders = f.readLines().take(100).mapNotNull { line ->
                val p = line.split("\t")
                if (p.size < 4) null else MailFolder(p[0], p[1], p[2], p[3].toIntOrNull() ?: -1)
            }
        } catch (_: Exception) {}
    }
}
