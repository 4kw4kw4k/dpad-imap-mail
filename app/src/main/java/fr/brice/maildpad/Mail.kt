package fr.brice.maildpad

import android.util.Base64
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

// Client IMAP/SMTP minimal, protocole direct, aucune bibliothèque mail.
// Optimisé 1 Go RAM : en-têtes par lot de 30, corps à la demande plafonné,
// pièces jointes jamais téléchargées en V1, rien de la boîte entière en mémoire.

data class MailHeader(
    val uid: Long,
    val from: String,
    val fromAddr: String,
    val subject: String,
    val date: String,
    val seen: Boolean,
    val to: String = "",
    val toAddr: String = ""
)

/** Dossier IMAP : [name] est le nom brut serveur, [display] le nom français affiché. */
data class MailFolder(
    val name: String,
    val display: String,
    val kind: String, // inbox, sent, drafts, trash, spam, all, important, starred, label
    val unseen: Int = -1
)

class MailException(message: String) : Exception(message)

private const val MAX_BODY_BYTES = 512 * 1024
// Plafond mémoire d'un littéral IMAP : au-delà, l'excédent est lu et jeté
// (le flux reste aligné) au lieu d'allouer un tableau géant qui peut tuer
// le processus sur 1 Go de RAM si le serveur ignore la lecture partielle.
private const val MAX_LITERAL_BYTES = MAX_BODY_BYTES + 64 * 1024
const val PAGE_SIZE = 30

// Regex compilées une seule fois (avant : recompilées à chaque ligne lue,
// chaque en-tête et chaque partie MIME, coût CPU sensible sur QM215).
private val LITERAL_RE = Regex("\\{(\\d+)\\}$")
private val LIST_RE = Regex(
    "^\\* LIST \\(([^)]*)\\) (?:\"((?:[^\"\\\\]|\\\\.)*)\"|NIL) " +
        "(?:\"((?:[^\"\\\\]|\\\\.)*)\"|(\\S+))$"
)
private val UNSEEN_RE = Regex("UNSEEN (\\d+)")
private val EXISTS_RE = Regex("^\\* (\\d+) EXISTS")
private val UID_RE = Regex("UID (\\d+)")
private val BOUNDARY_RE = Regex("boundary=\"?([^\";]+)\"?")
private val CHARSET_RE = Regex("charset=\"?([^\";]+)\"?")
private val WHITESPACE_RE = Regex("\\s")
private val SCRIPT_RE = Regex("(?is)<script.*?</script>")
private val STYLE_RE = Regex("(?is)<style.*?</style>")
private val BR_RE = Regex("(?i)<br\\s*/?>")
private val BLOCK_END_RE = Regex("(?i)</(p|div|tr|li|h[1-6])>")
private val TAG_RE = Regex("<[^>]+>")
private val NUMERIC_ENTITY_RE = Regex("&#(\\d+);")
private val SPACES_RE = Regex("[ \\t]+")
private val BLANK_LINES_RE = Regex("\\n\\s*\\n\\s*\\n+")
private val ADDR_RE = Regex("<([^>]+)>")
private val ENCODED_WORD_RE = Regex("=\\?([^?]+)\\?([BbQq])\\?([^?]*)\\?=")
private val ADJACENT_WORDS_RE = Regex("(\\?=)\\s+(=\\?)")

private fun plainSocket(host: String, port: Int): Socket {
    val socket = Socket()
    socket.connect(InetSocketAddress(host, port), 20000)
    socket.soTimeout = 30000
    // Petites commandes interactives : éviter le délai Nagle/ACK différé
    // qui peut ajouter des dizaines de ms à chaque aller-retour IMAP/SMTP.
    socket.tcpNoDelay = true
    return socket
}

private fun upgradeTls(socket: Socket, host: String, port: Int): SSLSocket {
    val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
    val tls = factory.createSocket(socket, host, port, true) as SSLSocket
    val params = tls.sslParameters
    params.endpointIdentificationAlgorithm = "HTTPS"
    tls.sslParameters = params
    tls.startHandshake()
    return tls
}

private fun sslSocket(host: String, port: Int): SSLSocket =
    upgradeTls(plainSocket(host, port), host, port)

private class LineReader(private val input: InputStream) {
    private val buf = BufferedInputStream(input, 8192)

    /** Lit une ligne CRLF. Si elle se termine par {n}, lit le littéral et le renvoie à part. */
    fun readLineWithLiteral(): Pair<String, ByteArray?> {
        val sb = StringBuilder(128)
        while (true) {
            val b = buf.read()
            if (b == -1) throw MailException("Connexion fermée par le serveur")
            if (b == '\n'.code) break
            if (b != '\r'.code) sb.append(b.toChar())
            if (sb.length > 16384) throw MailException("Réponse serveur trop longue")
        }
        val line = sb.toString()
        val m = LITERAL_RE.find(line)
        if (m != null) {
            val n = m.groupValues[1].toLongOrNull()
                ?: throw MailException("Littéral IMAP illisible")
            val keep = minOf(n, MAX_LITERAL_BYTES.toLong()).toInt()
            val data = ByteArray(keep)
            var read = 0
            while (read < keep) {
                val r = buf.read(data, read, keep - read)
                if (r == -1) throw MailException("Connexion fermée pendant un littéral")
                read += r
            }
            // Excédent éventuel : lu et jeté par petits blocs, sans allocation.
            var remaining = n - keep
            if (remaining > 0) {
                val scratch = ByteArray(8192)
                while (remaining > 0) {
                    val r = buf.read(scratch, 0, minOf(remaining, scratch.size.toLong()).toInt())
                    if (r == -1) throw MailException("Connexion fermée pendant un littéral")
                    remaining -= r
                }
            }
            return line to data
        }
        return line to null
    }

    fun readLine(): String = readLineWithLiteral().first
}

class ImapClient(private val config: MailConfig, private val password: String) {
    private var socket: Socket? = null
    private var reader: LineReader? = null
    private var tagSeq = 0

    fun connect() {
        var s: Socket = if (config.imapSecurity == "STARTTLS")
            plainSocket(config.imapHost, config.imapPort)
        else sslSocket(config.imapHost, config.imapPort)
        socket = s
        reader = LineReader(s.inputStream)
        val greeting = reader!!.readLine()
        if (!greeting.startsWith("* OK") && !greeting.startsWith("* PREAUTH"))
            throw MailException("Accueil IMAP inattendu : $greeting")
        if (config.imapSecurity == "STARTTLS") {
            val tlsResp = command("STARTTLS")
            if (!tlsResp.ok) throw MailException("STARTTLS IMAP refusé : ${tlsResp.text}")
            s = upgradeTls(s, config.imapHost, config.imapPort)
            socket = s
            reader = LineReader(s.inputStream)
        }
        val resp = command("LOGIN ${quote(config.username)} ${quote(password)}")
        if (!resp.ok) throw authError(resp.text)
    }

    fun close() {
        try { command("LOGOUT") } catch (_: Exception) {}
        try { socket?.close() } catch (_: Exception) {}
    }

    /** Ferme sans LOGOUT : pour le contrôle périodique en arrière-plan,
     *  où attendre la réponse ne sert à rien et garde la radio éveillée. */
    fun closeSocketOnly() {
        try { socket?.close() } catch (_: Exception) {}
    }

    private fun quote(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    private fun authError(text: String): MailException {
        val lower = text.lowercase()
        return if (lower.contains("authenticationfailed") || lower.contains("invalid credentials") ||
            lower.contains("username and password not accepted")
        ) {
            MailException(
                "Authentification refusée par le fournisseur.\n" +
                    "Vérifie l'identifiant, le mot de passe (mot de passe d'application " +
                    "chez Gmail, Yahoo et iCloud) et les réglages serveur dans le How To.\n" +
                    "Réponse du serveur : $text"
            )
        } else MailException("Erreur IMAP : $text")
    }

    private class Resp(val ok: Boolean, val text: String, val untagged: List<Pair<String, ByteArray?>>)

    private fun command(cmd: String): Resp {
        val tag = "a" + (++tagSeq)
        val out = socket!!.outputStream
        out.write("$tag $cmd\r\n".toByteArray(Charsets.UTF_8))
        out.flush()
        val untagged = ArrayList<Pair<String, ByteArray?>>()
        while (true) {
            val (line, literal) = reader!!.readLineWithLiteral()
            if (line.startsWith("$tag ")) {
                val rest = line.substring(tag.length + 1)
                return Resp(rest.startsWith("OK"), rest, untagged)
            }
            untagged.add(line to literal)
            if (untagged.size > 2000) throw MailException("Réponse IMAP trop volumineuse")
        }
    }

    /** Liste les dossiers (LIST), noms français, non-lus via STATUS borné. */
    fun listFolders(): List<MailFolder> {
        val resp = command("LIST \"\" \"*\"")
        if (!resp.ok) throw MailException("Liste des boîtes refusée : ${resp.text}")
        val folders = ArrayList<MailFolder>()
        val lineRe = LIST_RE
        for ((line, _) in resp.untagged) {
            val m = lineRe.find(line) ?: continue
            val flags = m.groupValues[1].lowercase()
            if (flags.contains("\\noselect")) continue
            val rawName = unescapeQuoted(m.groupValues[3].ifEmpty { m.groupValues[4] })
            if (rawName.isBlank()) continue
            folders.add(folderFor(rawName, flags))
        }
        if (folders.none { it.kind == "inbox" }) {
            folders.add(0, MailFolder("INBOX", "Boîte de réception", "inbox"))
        }
        val order = listOf("inbox", "sent", "drafts", "trash", "spam", "all", "important", "starred", "label")
        val sorted = folders.sortedWith(
            compareBy<MailFolder> { order.indexOf(it.kind).let { i -> if (i < 0) order.size else i } }
                .thenBy { it.display.lowercase() }
        )
        // Non-lus par boîte : un STATUS par dossier, borné à 40, même connexion.
        return sorted.mapIndexed { index, folder ->
            if (index >= 40) folder else folder.copy(unseen = statusUnseen(folder.name))
        }
    }

    private fun unescapeQuoted(s: String): String =
        s.replace("\\\\", "\u0000").replace("\\\"", "\"").replace("\u0000", "\\")

    private fun folderFor(rawName: String, flags: String): MailFolder {
        val decoded = decodeImapUtf7(rawName)
        val leaf = decoded.removePrefix("[Gmail]/").removePrefix("[Google Mail]/")
        val kind = when {
            rawName.equals("INBOX", true) || flags.contains("\\inbox") -> "inbox"
            flags.contains("\\sent") -> "sent"
            flags.contains("\\drafts") -> "drafts"
            flags.contains("\\trash") -> "trash"
            flags.contains("\\junk") -> "spam"
            flags.contains("\\all") -> "all"
            flags.contains("\\important") -> "important"
            flags.contains("\\flagged") -> "starred"
            else -> when (leaf.lowercase()) {
                "sent mail", "messages envoyés", "envoyés", "sent", "sent items", "éléments envoyés" -> "sent"
                "drafts", "brouillons" -> "drafts"
                "trash", "corbeille", "deleted items", "éléments supprimés", "deleted" -> "trash"
                "spam", "indésirables", "junk", "courrier indésirable", "junk e-mail", "pourriels" -> "spam"
                "all mail", "tous les messages", "archive", "archives" -> "all"
                "important", "importants" -> "important"
                "starred", "suivis", "messages suivis" -> "starred"
                "snoozed", "en attente" -> "label"
                else -> "label"
            }
        }
        val display = when (kind) {
            "inbox" -> "Boîte de réception"
            "sent" -> "Envoyés"
            "drafts" -> "Brouillons"
            "trash" -> "Corbeille"
            "spam" -> "Indésirables"
            "all" -> "Tous les messages"
            "important" -> "Importants"
            "starred" -> "Suivis"
            else -> leaf.replace('/', '›')
        }
        return MailFolder(rawName, display, kind)
    }

    fun statusUnseen(name: String): Int {
        return try {
            val resp = command("STATUS ${quote(name)} (UNSEEN)")
            if (!resp.ok) return -1
            for ((line, _) in resp.untagged) {
                val m = UNSEEN_RE.find(line)
                if (m != null) return m.groupValues[1].toInt()
            }
            -1
        } catch (_: Exception) { -1 }
    }

    /** Non-lus de la réception par STATUS seul, sans SELECT : un aller-retour
     *  de moins pour le contrôle périodique toutes les 30 minutes. */
    fun unseenInbox(): Int = statusUnseen("INBOX")

    /** Sélectionne un dossier : nombre total et non-lus, sans rien charger d'autre. */
    fun selectFolder(name: String): Pair<Int, Int> {
        val resp = command("SELECT ${quote(name)}")
        if (!resp.ok) throw MailException("Ouverture de la boîte refusée : ${resp.text}")
        var exists = 0
        for ((line, _) in resp.untagged) {
            val m = EXISTS_RE.find(line)
            if (m != null) exists = m.groupValues[1].toInt()
        }
        val unseen = statusUnseen(name)
        return exists to if (unseen < 0) 0 else unseen
    }

    fun selectInbox(): Pair<Int, Int> = selectFolder("INBOX")

    /** SELECT sans le STATUS des non-lus, quand le compte n'est pas affiché
     *  (ouverture d'un message, déplacement, suppression, chargement ancien). */
    fun selectFolderOnly(name: String) {
        val resp = command("SELECT ${quote(name)}")
        if (!resp.ok) throw MailException("Ouverture de la boîte refusée : ${resp.text}")
    }

    /** Un lot d'en-têtes : les [count] messages se terminant à [endSeq] (1 = plus ancien). */
    fun fetchHeaders(endSeq: Int, count: Int = PAGE_SIZE): List<MailHeader> {
        if (endSeq <= 0) return emptyList()
        val start = maxOf(1, endSeq - count + 1)
        val resp = command(
            "FETCH $start:$endSeq (UID FLAGS BODY.PEEK[HEADER.FIELDS (FROM TO SUBJECT DATE)])"
        )
        if (!resp.ok) throw MailException("Lecture des en-têtes refusée : ${resp.text}")
        val headers = ArrayList<MailHeader>()
        var pendingUid = 0L
        var pendingSeen = false
        for ((line, literal) in resp.untagged) {
            if (line.contains("FETCH")) {
                pendingUid = UID_RE.find(line)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                pendingSeen = line.contains("\\Seen")
            }
            if (literal != null && pendingUid > 0) {
                val fields = parseHeaderFields(String(literal, Charsets.UTF_8))
                val (name, addr) = parseFrom(fields["from"] ?: "")
                val (toName, toAddr) = parseFrom(fields["to"] ?: "")
                headers.add(
                    MailHeader(
                        uid = pendingUid,
                        from = name.ifBlank { addr },
                        fromAddr = addr,
                        subject = decodeWords(fields["subject"] ?: "(sans objet)"),
                        date = formatDate(fields["date"] ?: ""),
                        seen = pendingSeen,
                        to = toName.ifBlank { toAddr },
                        toAddr = toAddr
                    )
                )
                pendingUid = 0L
            }
        }
        return headers.reversed() // plus récent d'abord
    }

    /** Corps texte d'un message, plafonné, pièces jointes ignorées. Marque lu. */
    fun fetchBodyText(uid: Long): String {
        val resp = command("UID FETCH $uid (BODY.PEEK[]<0.$MAX_BODY_BYTES>)")
        if (!resp.ok) throw MailException("Lecture du message refusée : ${resp.text}")
        val raw = resp.untagged.firstOrNull { it.second != null }?.second
            ?: throw MailException("Message introuvable (uid $uid)")
        val truncated = raw.size > MAX_BODY_BYTES
        val bytes = if (truncated) raw.copyOf(MAX_BODY_BYTES) else raw
        command("UID STORE $uid +FLAGS (\\Seen)")
        val text = Mime.extractText(bytes)
        return if (truncated) text + "\n\n[Message tronqué à l'affichage, trop volumineux]" else text
    }

    fun markSeen(uid: Long, seen: Boolean) {
        val op = if (seen) "+FLAGS" else "-FLAGS"
        val resp = command("UID STORE $uid $op (\\Seen)")
        if (!resp.ok) throw MailException("Marquage refusé : ${resp.text}")
    }

    /** Déplace vers le premier dossier candidat accepté par le serveur. */
    fun moveTo(uid: Long, folder: String) = moveToAny(uid, listOf(folder))

    fun moveToAny(uid: Long, folders: List<String>) {
        var lastError = ""
        for (folder in folders) {
            var resp = command("UID MOVE $uid ${quote(folder)}")
            if (resp.ok) return
            lastError = resp.text
            // Repli : COPY + suppression de l'original
            resp = command("UID COPY $uid ${quote(folder)}")
            if (resp.ok) {
                command("UID STORE $uid +FLAGS (\\Deleted)")
                command("EXPUNGE")
                return
            }
            lastError = resp.text
        }
        throw MailException("Déplacement refusé : $lastError")
    }

    /** Suppression définitive (depuis la corbeille). */
    fun deletePermanently(uid: Long) {
        val resp = command("UID STORE $uid +FLAGS (\\Deleted)")
        if (!resp.ok) throw MailException("Suppression refusée : ${resp.text}")
        val exp = command("UID EXPUNGE $uid")
        if (!exp.ok) command("EXPUNGE")
    }
}

/** Décode l'UTF-7 modifié IMAP (RFC 3501) des noms de dossiers. */
fun decodeImapUtf7(s: String): String {
    if (!s.contains('&')) return s
    val sb = StringBuilder()
    var i = 0
    while (i < s.length) {
        val c = s[i]
        if (c != '&') { sb.append(c); i++; continue }
        val end = s.indexOf('-', i)
        if (end < 0) { sb.append(s.substring(i)); break }
        val chunk = s.substring(i + 1, end)
        if (chunk.isEmpty()) {
            sb.append('&')
        } else {
            try {
                var b64 = chunk.replace(',', '/')
                while (b64.length % 4 != 0) b64 += "="
                val bytes = Base64.decode(b64, Base64.DEFAULT)
                sb.append(String(bytes, Charsets.UTF_16BE))
            } catch (_: Exception) {
                sb.append('&').append(chunk).append('-')
            }
        }
        i = end + 1
    }
    return sb.toString()
}

object Mime {
    fun extractText(raw: ByteArray): String {
        val text = String(raw, Charsets.ISO_8859_1) // 1 octet = 1 caractère, sûr pour la structure
        val split = splitHeadersBody(text)
        val headers = parseHeaderFields(split.first)
        val plain = findPart(headers, split.second, "text/plain")
        if (plain != null) return plain.trim()
        val html = findPart(headers, split.second, "text/html")
        if (html != null) return htmlToText(html).trim()
        return "(message sans texte lisible, pièce jointe éventuelle non affichée en V1)"
    }

    private fun splitHeadersBody(s: String): Pair<String, String> {
        val idx = s.indexOf("\r\n\r\n")
        if (idx >= 0) return s.substring(0, idx) to s.substring(idx + 4)
        val idx2 = s.indexOf("\n\n")
        if (idx2 >= 0) return s.substring(0, idx2) to s.substring(idx2 + 2)
        return s to ""
    }

    private fun findPart(headers: Map<String, String>, body: String, wanted: String): String? {
        val ctype = (headers["content-type"] ?: "text/plain").lowercase()
        val boundary = BOUNDARY_RE.find(ctype)?.groupValues?.get(1)
        if (ctype.startsWith("multipart/") && boundary != null) {
            val parts = body.split("--$boundary")
            var found: String? = null
            for (part in parts) {
                val clean = part.trim('\r', '\n', '-')
                if (clean.isBlank()) continue
                val (h, b) = splitHeadersBody(part.trimStart('\r', '\n'))
                val ph = parseHeaderFields(h)
                val r = findPart(ph, b, wanted)
                if (r != null) { found = r; break }
            }
            return found
        }
        if (!ctype.startsWith(wanted)) return null
        val charset = CHARSET_RE.find(ctype)?.groupValues?.get(1) ?: "utf-8"
        val encoding = (headers["content-transfer-encoding"] ?: "").lowercase().trim()
        val bytes = when (encoding) {
            "base64" -> try {
                Base64.decode(body.replace(WHITESPACE_RE, ""), Base64.DEFAULT)
            } catch (_: Exception) { body.toByteArray(Charsets.ISO_8859_1) }
            "quoted-printable" -> decodeQuotedPrintable(body)
            else -> body.toByteArray(Charsets.ISO_8859_1)
        }
        return try {
            String(bytes, charset(charset))
        } catch (_: Exception) {
            String(bytes, Charsets.UTF_8)
        }
    }

    private fun decodeQuotedPrintable(s: String): ByteArray {
        // Pré-dimensionné : évite les recopies par doublements successifs.
        val out = ByteArrayOutputStream(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '=' && i + 2 < s.length) {
                val hex = s.substring(i + 1, i + 3)
                if (hex == "\r\n" || hex.startsWith("\n")) { i += 2; continue }
                val v = hex.toIntOrNull(16)
                if (v != null) { out.write(v); i += 3; continue }
            }
            if (c == '=' && i + 1 < s.length && (s[i + 1] == '\n')) { i += 2; continue }
            out.write(c.code and 0xFF)
            i++
        }
        return out.toByteArray()
    }

    fun htmlToText(html: String): String {
        var t = html
        t = t.replace(SCRIPT_RE, " ")
        t = t.replace(STYLE_RE, " ")
        t = t.replace(BR_RE, "\n")
        t = t.replace(BLOCK_END_RE, "\n")
        t = t.replace(TAG_RE, " ")
        t = t.replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<")
            .replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'")
        t = t.replace(NUMERIC_ENTITY_RE) { m ->
            m.groupValues[1].toIntOrNull()?.toChar()?.toString() ?: ""
        }
        t = t.replace(SPACES_RE, " ")
        t = t.replace(BLANK_LINES_RE, "\n\n")
        return t
    }
}

fun parseHeaderFields(block: String): Map<String, String> {
    val map = HashMap<String, String>()
    var currentKey: String? = null
    for (rawLine in block.split("\r\n", "\n")) {
        if (rawLine.isEmpty()) continue
        if ((rawLine[0] == ' ' || rawLine[0] == '\t') && currentKey != null) {
            map[currentKey] = (map[currentKey] ?: "") + " " + rawLine.trim()
            continue
        }
        val idx = rawLine.indexOf(':')
        if (idx <= 0) continue
        currentKey = rawLine.substring(0, idx).lowercase().trim()
        map[currentKey] = rawLine.substring(idx + 1).trim()
    }
    return map
}

fun parseFrom(from: String): Pair<String, String> {
    val decoded = decodeWords(from)
    val m = ADDR_RE.find(decoded)
    val addr = m?.groupValues?.get(1)?.trim() ?: decoded.trim()
    var name = if (m != null) decoded.substring(0, m.range.first).trim().trim('"') else ""
    if (name == addr) name = ""
    return name to addr
}

/** Décode les encoded-words RFC 2047 (=?UTF-8?B?...?=). */
fun decodeWords(s: String): String {
    var result = s
    // Les encoded-words adjacents séparés par un blanc se collent
    result = result.replace(ADJACENT_WORDS_RE, "$1$2")
    return ENCODED_WORD_RE.replace(result) { m ->
        val charset = m.groupValues[1]
        val enc = m.groupValues[2].uppercase()
        val data = m.groupValues[3]
        try {
            val bytes = if (enc == "B") Base64.decode(data, Base64.DEFAULT)
            else {
                val qp = data.replace('_', ' ')
                val out = ByteArrayOutputStream(qp.length)
                var i = 0
                while (i < qp.length) {
                    if (qp[i] == '=' && i + 2 < qp.length) {
                        val v = qp.substring(i + 1, i + 3).toIntOrNull(16)
                        if (v != null) { out.write(v); i += 3; continue }
                    }
                    out.write(qp[i].code and 0xFF); i++
                }
                out.toByteArray()
            }
            String(bytes, charset(charset))
        } catch (_: Exception) {
            m.value
        }
    }
}

// Formateurs créés une fois par thread : avant, jusqu'à 7 SimpleDateFormat
// par en-tête, soit ~210 constructions pour un lot de 30 messages.
private class DateFormatters {
    val parsers = listOf(
        "EEE, dd MMM yyyy HH:mm:ss Z", "EEE, dd MMM yyyy HH:mm:ss zzz",
        "dd MMM yyyy HH:mm:ss Z", "EEE, dd MMM yyyy HH:mm Z"
    ).map { SimpleDateFormat(it, Locale.US) }
    val day = SimpleDateFormat("yyyyMMdd", Locale.FRANCE)
    val time = SimpleDateFormat("HH:mm", Locale.FRANCE)
    val dayTime = SimpleDateFormat("dd/MM HH:mm", Locale.FRANCE)
}

private val dateFormatters = ThreadLocal<DateFormatters>()

fun formatDate(rfc822: String): String {
    if (rfc822.isBlank()) return ""
    var fmt = dateFormatters.get()
    if (fmt == null) {
        fmt = DateFormatters()
        dateFormatters.set(fmt)
    }
    val trimmed = rfc822.trim()
    for (parser in fmt.parsers) {
        try {
            val d = parser.parse(trimmed) ?: continue
            val sameDay = fmt.day.format(d) == fmt.day.format(Date())
            return if (sameDay) fmt.time.format(d) else fmt.dayTime.format(d)
        } catch (_: Exception) { /* essai suivant */ }
    }
    return rfc822.take(16)
}

object Smtp {
    fun send(config: MailConfig, password: String, to: String, subject: String, body: String) {
        val email = config.email
        var socket: Socket = if (config.smtpSecurity == "STARTTLS") plainSocket(config.smtpHost, config.smtpPort) else sslSocket(config.smtpHost, config.smtpPort)
        try {
            var reader = LineReader(socket.inputStream)
            var out = socket.outputStream
            fun readReply(): Pair<Int, String> {
                var code = 0
                val sb = StringBuilder()
                while (true) {
                    val line = reader.readLine()
                    sb.append(line).append('\n')
                    code = line.take(3).toIntOrNull() ?: 0
                    if (line.length < 4 || line[3] != '-') break
                }
                return code to sb.toString().trim()
            }
            fun cmd(c: String): Pair<Int, String> {
                out.write((c + "\r\n").toByteArray(Charsets.UTF_8)); out.flush()
                return readReply()
            }
            fun expect(reply: Pair<Int, String>, vararg codes: Int, what: String) {
                if (reply.first !in codes) {
                    if (reply.first == 535 || reply.second.contains("Username and Password not accepted")) {
                        throw MailException(
                            "Envoi refusé : authentification SMTP refusée.\n" +
                                "Vérifie l'identifiant et le mot de passe (mot de passe d'application si requis).\n" +
                                "Réponse du serveur : ${reply.second}"
                        )
                    }
                    throw MailException("$what refusé par le serveur : ${reply.second}")
                }
            }
            expect(readReply(), 220, what = "Accueil SMTP")
            expect(cmd("EHLO maildpad"), 250, what = "EHLO")
            if (config.smtpSecurity == "STARTTLS") {
                expect(cmd("STARTTLS"), 220, what = "STARTTLS")
                socket = upgradeTls(socket, config.smtpHost, config.smtpPort)
                reader = LineReader(socket.inputStream)
                out = socket.outputStream
                expect(cmd("EHLO maildpad"), 250, what = "EHLO après STARTTLS")
            }
            expect(cmd("AUTH LOGIN"), 334, what = "AUTH")
            expect(cmd(Base64.encodeToString(config.username.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)), 334, what = "Identifiant")
            expect(cmd(Base64.encodeToString(password.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)), 235, what = "Mot de passe")
            expect(cmd("MAIL FROM:<$email>"), 250, what = "Expéditeur")
            val recipients = to.split(",", ";").map { it.trim() }.filter { it.isNotBlank() }
            if (recipients.isEmpty()) throw MailException("Aucun destinataire")
            for (r in recipients) expect(cmd("RCPT TO:<$r>"), 250, 251, what = "Destinataire $r")
            expect(cmd("DATA"), 354, what = "DATA")
            val date = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss Z", Locale.US).format(Date())
            val msg = StringBuilder()
            msg.append("From: <$email>\r\n")
            msg.append("To: ${recipients.joinToString(", ")}\r\n")
            msg.append("Subject: ${encodeSubject(subject)}\r\n")
            msg.append("Date: $date\r\n")
            msg.append("MIME-Version: 1.0\r\n")
            msg.append("Content-Type: text/plain; charset=UTF-8\r\n")
            msg.append("Content-Transfer-Encoding: base64\r\n")
            msg.append("X-Mailer: Mail D-pad\r\n")
            msg.append("\r\n")
            val b64 = Base64.encodeToString(body.toByteArray(Charsets.UTF_8), Base64.DEFAULT)
            msg.append(b64.replace("\n", "\r\n"))
            if (!msg.endsWith("\r\n")) msg.append("\r\n")
            msg.append(".\r\n")
            out.write(msg.toString().toByteArray(Charsets.UTF_8)); out.flush()
            expect(readReply(), 250, what = "Envoi du message")
            try { cmd("QUIT") } catch (_: Exception) {}
        } finally {
            try { socket.close() } catch (_: Exception) {}
        }
    }

    private fun encodeSubject(subject: String): String {
        if (subject.all { it.code < 128 }) return subject
        val b64 = Base64.encodeToString(subject.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        return "=?UTF-8?B?$b64?="
    }
}
