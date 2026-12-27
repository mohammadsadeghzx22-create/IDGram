package com.idgram.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import org.drinkless.tdlib.Client
import org.drinkless.tdlib.TdApi
import java.io.File
import java.security.SecureRandom
import java.util.Collections
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import android.util.Base64

/**
 * IDGram is a small profile lookup client using the original TDLib 1.8.73 Java/JNI API.
 * It intentionally uses only Telegram-supported public/contact/known-account lookups.
 * Numeric user IDs are not a server-side discovery API in TDLib 1.8.73: GetUser is offline
 * for ordinary user accounts and can only return users already known to this account.
 */
class MainActivity : Activity() {
    private val bg = Color.rgb(8, 13, 25)
    private val panel = Color.rgb(18, 27, 46)
    private val blue = Color.rgb(101, 135, 255)
    private val white = Color.rgb(240, 244, 255)
    private val muted = Color.rgb(155, 169, 195)

    private lateinit var prefs: android.content.SharedPreferences
    private var tdClient: Client? = null
    private var stage = Stage.LOADING
    private var pendingAvatarId = 0
    private var profileImage: ImageView? = null
    private var currentId: Long = 0
    private var avatarBitmap: Bitmap? = null
    private var messageView: TextView? = null
    private var searchInput: EditText? = null
    private var pendingIncomingTarget: String? = null

    private enum class Stage { LOADING, PHONE, CODE, PASSWORD, SEARCH }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = bg
        window.navigationBarColor = bg
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        prefs = securePreferences()
        pendingIncomingTarget = extractIncomingTarget(intent)

        val apiId = BuildConfig.TELEGRAM_API_ID
        val apiHash = BuildConfig.TELEGRAM_API_HASH
        if (apiId <= 0 || apiHash.isBlank()) {
            showSetupNotice("اطلاعات API برنامه تنظیم نشده است.")
            return
        }
        showLoading("در حال آماده‌سازی موتور TDLib 1.8.73…")
        startTdLib(apiId, apiHash)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val target = extractIncomingTarget(intent)
        if (!target.isNullOrBlank()) {
            pendingIncomingTarget = target
            if (stage == Stage.SEARCH) consumePendingTarget()
        }
    }

    private fun securePreferences(): android.content.SharedPreferences {
        val masterKey = MasterKey.Builder(this)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        return EncryptedSharedPreferences.create(
            this,
            "idgram_secure",
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    private fun startTdLib(apiId: Int, apiHash: String) {
        if (tdClient != null) return
        try {
            System.loadLibrary("tdjni")
            tdClient = Client.create(
                { update ->
                    when (update) {
                        is TdApi.UpdateAuthorizationState -> handleAuthorizationState(update.authorizationState, apiId, apiHash)
                        is TdApi.UpdateFile -> handleFileUpdate(update.file)
                    }
                },
                { error -> runOnUiThread { setMessage("خطای دریافت به‌روزرسانی: ${error.message ?: "نامشخص"}") } },
                { error -> runOnUiThread { setMessage("خطای TDLib: ${error.message ?: "نامشخص"}") } }
            )
        } catch (error: Throwable) {
            showSetupNotice("بارگذاری موتور TDLib 1.8.73 ناموفق بود: ${error.message ?: error.javaClass.simpleName}")
        }
    }

    private fun handleAuthorizationState(state: TdApi.AuthorizationState, apiId: Int, apiHash: String) {
        when (state) {
            is TdApi.AuthorizationStateWaitTdlibParameters -> {
                val base = File(filesDir, "tdlib")
                val database = File(base, "database")
                val files = File(base, "files")
                database.mkdirs()
                files.mkdirs()

                val parameters = TdApi.SetTdlibParameters()
                parameters.useTestDc = false
                parameters.databaseDirectory = database.absolutePath
                parameters.filesDirectory = files.absolutePath
                parameters.databaseEncryptionKey = getOrCreateDbKey()
                parameters.useFileDatabase = true
                parameters.useChatInfoDatabase = true
                parameters.useMessageDatabase = true
                parameters.useSecretChats = false
                parameters.apiId = apiId
                parameters.apiHash = apiHash
                parameters.systemLanguageCode = Locale.getDefault().language.ifBlank { "en" }
                parameters.deviceModel = Build.MODEL ?: "Android"
                parameters.systemVersion = Build.VERSION.RELEASE ?: "Android"
                parameters.applicationVersion = BuildConfig.VERSION_NAME
                tdClient?.send(parameters) { result ->
                    if (result is TdApi.Error) runOnUiThread { setMessage("تنظیمات موتور رد شد: ${result.message}") }
                }
            }
            is TdApi.AuthorizationStateWaitEmailAddress -> runOnUiThread { showEmail() }
            is TdApi.AuthorizationStateWaitEmailCode -> runOnUiThread { showEmailCode() }
            is TdApi.AuthorizationStateWaitPremiumPurchase -> runOnUiThread {
                showNotice("تلگرام برای ورود با این شماره خرید Premium می‌خواهد. این برنامه خرید را انجام نمی‌دهد.")
            }
            is TdApi.AuthorizationStateWaitPhoneNumber -> runOnUiThread { showPhone() }
            is TdApi.AuthorizationStateWaitCode -> runOnUiThread { showCode() }
            is TdApi.AuthorizationStateWaitPassword -> runOnUiThread { showPassword(state.passwordHint ?: "") }
            is TdApi.AuthorizationStateReady -> runOnUiThread {
                showSearch()
                consumePendingTarget()
            }
            is TdApi.AuthorizationStateWaitOtherDeviceConfirmation -> runOnUiThread {
                val body = newPage("تأیید ورود", "تلگرام تأیید ورود از دستگاه دیگری را درخواست کرده است.")
                addParagraph(body, "لینک زیر را فقط در برنامهٔ رسمی تلگرام روی دستگاهی که از قبل وارد حساب خودت شده باز کن:")
                addInfo(body, "لینک تأیید", state.link)
                addMessageSlot(body)
                install(body)
            }
            is TdApi.AuthorizationStateWaitRegistration -> runOnUiThread {
                showNotice("این حساب نیاز به تکمیل ثبت‌نام دارد. ورود در این نسخه تا مرحلهٔ ثبت‌نام جدید ادامه داده نمی‌شود.")
            }
            is TdApi.AuthorizationStateClosed -> runOnUiThread { showNotice("ارتباط با موتور تلگرام بسته شد. برنامه را دوباره اجرا کن.") }
        }
    }

    private fun getOrCreateDbKey(): ByteArray {
        val saved = prefs.getString("tdlib_db_key", null)
        if (!saved.isNullOrBlank()) return Base64.decode(saved, Base64.NO_WRAP)
        val key = ByteArray(32)
        SecureRandom().nextBytes(key)
        prefs.edit().putString("tdlib_db_key", Base64.encodeToString(key, Base64.NO_WRAP)).apply()
        return key
    }

    private fun sendAuth(function: TdApi.Function<*>, success: (() -> Unit)? = null) {
        val client = tdClient ?: run { setMessage("موتور تلگرام هنوز آماده نیست."); return }
        client.send(function) { result ->
            runOnUiThread {
                if (result is TdApi.Error) setMessage("تلگرام: ${result.message} (${result.code})")
                else success?.invoke()
            }
        }
    }

    private fun showPhone() {
        stage = Stage.PHONE
        val body = newPage("ورود به تلگرام", "شمارهٔ حساب تلگرامت را با کد کشور وارد کن.")
        addParagraph(body, "کد ورود از طرف تلگرام ارسال می‌شود. کد ورود و رمز دومرحله‌ای را با هیچ‌کس به اشتراک نگذار.")
        val phone = field("شماره تلفن با کد کشور", InputType.TYPE_CLASS_PHONE)
        body.addView(phone, lpTop(16))
        body.addView(actionButton("دریافت کد") {
            val value = phone.text.toString().trim().replace(" ", "")
            if (!value.startsWith("+") || value.length < 8) setMessage("شماره را با + و کد کشور وارد کن.")
            else {
                setMessage("درخواست کد ارسال شد…")
                sendAuth(TdApi.SetAuthenticationPhoneNumber(value, null))
            }
        }, lpTop(16))
        addMessageSlot(body)
        install(body)
    }

    private fun showCode() {
        stage = Stage.CODE
        val body = newPage("کد تأیید", "کدی را وارد کن که تلگرام برای ورود فرستاده است.")
        val code = field("کد تلگرام", InputType.TYPE_CLASS_NUMBER)
        body.addView(code, lpTop(16))
        body.addView(actionButton("تأیید کد") {
            val value = code.text.toString().trim()
            if (value.length < 4) setMessage("کد واردشده کوتاه است.")
            else sendAuth(TdApi.CheckAuthenticationCode(value))
        }, lpTop(16))
        addMessageSlot(body)
        install(body)
    }

    private fun showEmail() {
        stage = Stage.CODE
        val body = newPage("ایمیل ورود", "تلگرام برای ادامهٔ ورود آدرس ایمیل می‌خواهد.")
        val email = field("ایمیل", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
        body.addView(email, lpTop(16))
        body.addView(actionButton("ارسال کد به ایمیل") {
            val value = email.text.toString().trim()
            if (!value.contains("@")) setMessage("ایمیل معتبر وارد کن.")
            else sendAuth(TdApi.SetAuthenticationEmailAddress(value))
        }, lpTop(16))
        addMessageSlot(body)
        install(body)
    }

    private fun showEmailCode() {
        stage = Stage.CODE
        val body = newPage("کد ایمیل", "کدی را وارد کن که به ایمیلت فرستاده شده است.")
        val code = field("کد", InputType.TYPE_CLASS_TEXT)
        body.addView(code, lpTop(16))
        body.addView(actionButton("تأیید کد") {
            val value = code.text.toString().trim()
            if (value.isBlank()) setMessage("کد را وارد کن.")
            else sendAuth(TdApi.CheckAuthenticationEmailCode(TdApi.EmailAddressAuthenticationCode(value)))
        }, lpTop(16))
        addMessageSlot(body)
        install(body)
    }

    private fun showPassword(hint: String) {
        stage = Stage.PASSWORD
        val body = newPage("رمز دومرحله‌ای", "حساب تلگرام رمز تأیید دومرحله‌ای دارد.")
        if (hint.isNotBlank()) addParagraph(body, "راهنمای رمز: $hint")
        val password = field("رمز دومرحله‌ای", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        body.addView(password, lpTop(16))
        body.addView(actionButton("ورود") {
            val value = password.text.toString()
            if (value.isBlank()) setMessage("رمز را وارد کن.")
            else sendAuth(TdApi.CheckAuthenticationPassword(value))
        }, lpTop(16))
        addMessageSlot(body)
        install(body)
    }

    private fun showSearch() {
        stage = Stage.SEARCH
        val body = newPage("جست‌وجوی پروفایل", "آیدی عددی، نام کاربری، شماره، نام مخاطب یا لینک تلگرام را وارد کن.")
        val input = field("مثلاً 8956635406 یا @username یا لینک", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        searchInput = input
        body.addView(input, lpTop(16))
        body.addView(actionButton("جست‌وجوی خودکار") { runAutomaticSearch(input.text.toString()) }, lpTop(12))
        body.addView(actionButton("جست‌وجو با آیدی عددی") { runIdSearch(input.text.toString()) }, lpTop(8))
        body.addView(actionButton("جست‌وجو با نام کاربری") { runUsernameSearch(input.text.toString()) }, lpTop(8))
        body.addView(actionButton("جست‌وجو بین مخاطبین و نام‌ها") { searchByName(input.text.toString()) }, lpTop(8))
        body.addView(actionButton("جست‌وجو با شماره تلفن") { confirmPhoneLookup(input.text.toString()) }, lpTop(8))
        addParagraph(body, "روش‌های پشتیبانی‌شده: آیدیِ شناخته‌شده در حساب، نام کاربری عمومی، مخاطبین همگام‌شده، جست‌وجوی عمومی تلگرام، گفتگوهای شناخته‌شده و واردکردن شماره با اجازهٔ خودت.")
        addParagraph(body, "محدودیت مهم: TDLib متد جست‌وجوی سروری برای آیدی عددی دلخواه ندارد. GetUser برای حساب معمولی آفلاین است؛ بنابراین آیدی ناشناخته فقط با واردکردن عدد قابل کشف قطعی نیست.")
        addMessageSlot(body)
        install(body)
    }

    private fun consumePendingTarget() {
        val target = pendingIncomingTarget ?: return
        pendingIncomingTarget = null
        if (stage != Stage.SEARCH) {
            pendingIncomingTarget = target
            return
        }
        searchInput?.setText(target)
        runAutomaticSearch(target)
    }

    private fun extractIncomingTarget(incoming: Intent?): String? {
        val data = incoming?.data ?: return null
        val scheme = data.scheme?.lowercase(Locale.ROOT) ?: return null
        if (scheme == "tg") {
            data.getQueryParameter("user_id")?.takeIf { it.isNotBlank() }?.let { return it }
            data.getQueryParameter("id")?.takeIf { it.isNotBlank() }?.let { return it }
            data.getQueryParameter("domain")?.takeIf { it.isNotBlank() }?.let { return "@$it" }
            data.getQueryParameter("phone")?.takeIf { it.isNotBlank() }?.let { return normalizePhone(it) }
            val first = data.pathSegments.firstOrNull().orEmpty()
            if (first.equals("openmessage", true)) return null
            return null
        }
        if (scheme == "https" || scheme == "http") {
            val host = data.host?.lowercase(Locale.ROOT).orEmpty()
            if (host == "t.me" || host == "www.t.me" || host == "telegram.me" || host == "www.telegram.me") {
                val segments = data.pathSegments
                val name = segments.firstOrNull().orEmpty()
                if (name.isBlank() || name == "+" || name == "joinchat" || name == "c") return null
                if (name == "s" && segments.size > 1) return "@${segments[1]}"
                return if (name.startsWith("@")) name else "@$name"
            }
        }
        return null
    }

    private fun runAutomaticSearch(raw: String) {
        val query = raw.trim()
        if (query.isBlank()) { setMessage("مقدار جست‌وجو را وارد کن."); return }
        val parsed = parseTarget(query)
        when (parsed.first) {
            "id" -> runIdSearch(parsed.second)
            "username" -> runUsernameSearch(parsed.second)
            "phone" -> confirmPhoneLookup(parsed.second)
            else -> searchByName(parsed.second)
        }
    }

    private fun parseTarget(raw: String): Pair<String, String> {
        val value = raw.trim()
        val uri = try { Uri.parse(value) } catch (_: Throwable) { null }
        if (uri != null && uri.scheme.equals("tg", true)) {
            uri.getQueryParameter("user_id")?.let { return "id" to it }
            uri.getQueryParameter("id")?.let { return "id" to it }
            uri.getQueryParameter("domain")?.let { return "username" to it }
            uri.getQueryParameter("phone")?.let { return "phone" to it }
        }
        val uriHost = uri?.host?.lowercase(Locale.ROOT).orEmpty()
        if (uri != null && (uri.scheme == "https" || uri.scheme == "http") &&
            (uriHost.endsWith("t.me") || uriHost == "telegram.me" || uriHost == "www.telegram.me")) {
            val segments = uri.pathSegments
            val part = if (segments.firstOrNull() == "s") segments.getOrNull(1).orEmpty() else segments.firstOrNull().orEmpty()
            if (part.isNotBlank() && part != "+" && part != "joinchat" && part != "c") {
                return "username" to part.removePrefix("@")
            }
        }
        if (value.startsWith("+") || value.startsWith("00")) return "phone" to normalizePhone(value)
        if (value.startsWith("@")) return "username" to value.removePrefix("@").trim()
        if (value.matches(Regex("[0-9]{5,16}"))) return "id" to value
        return "name" to value
    }

    private fun runIdSearch(raw: String) {
        val id = raw.trim().toLongOrNull()
        if (id == null || id <= 0L || id > 9_007_199_254_740_991L) {
            setMessage("آیدی عددی معتبر وارد کن.")
            return
        }
        searchUser(id)
    }

    private fun runUsernameSearch(raw: String) {
        val parsed = parseTarget(raw.trim())
        val candidate = if (parsed.first == "username") parsed.second else raw.trim()
        val username = candidate.removePrefix("@").takeWhile { it.isLetterOrDigit() || it == '_' }
        if (username.length < 5) { setMessage("نام کاربری عمومی معتبر وارد کن."); return }
        val client = tdClient ?: run { setMessage("موتور تلگرام آماده نیست."); return }
        setMessage("در حال جست‌وجوی نام کاربری عمومی @$username…")
        client.send(TdApi.SearchPublicChat(username)) { result ->
            when (result) {
                is TdApi.Chat -> {
                    val privateType = result.type
                    if (privateType is TdApi.ChatTypePrivate) searchUser(privateType.userId)
                    else runOnUiThread { setMessage("این نام کاربری به گروه یا کانال می‌رسد، نه پروفایل شخصی.") }
                }
                is TdApi.Error -> runOnUiThread { setMessage("نام کاربری پیدا نشد یا عمومی نیست: ${result.message}") }
                else -> runOnUiThread { setMessage("پاسخ نامعتبر از تلگرام دریافت شد.") }
            }
        }
    }

    private fun searchUser(userId: Long) {
        val client = tdClient ?: run { setMessage("موتور تلگرام آماده نیست."); return }
        currentId = userId
        avatarBitmap = null
        pendingAvatarId = 0
        setMessage("در حال بررسی آیدی $userId در داده‌های حساب…")
        client.send(TdApi.GetUser(userId)) { result ->
            when (result) {
                is TdApi.User -> {
                    runOnUiThread { renderProfile(result, null) }
                    if (result.haveAccess) {
                        client.send(TdApi.GetUserFullInfo(userId)) { full ->
                            if (full is TdApi.UserFullInfo) runOnUiThread { renderProfile(result, full) }
                        }
                    }
                    val small = result.profilePhoto?.small
                    if (small != null) {
                        pendingAvatarId = small.id
                        client.send(TdApi.DownloadFile(small.id, 16, 0L, 0L, false)) { fileResult ->
                            if (fileResult is TdApi.File) showDownloadedAvatar(fileResult)
                        }
                    }
                }
                is TdApi.Error -> runOnUiThread {
                    setMessage("این آیدی در اطلاعات شناخته‌شدهٔ حساب پیدا نشد. در TDLib، GetUser برای حساب معمولی آفلاین است؛ خود عدد به‌تنهایی دسترسی به کاربر ناشناخته ایجاد نمی‌کند. (${result.message})")
                }
                else -> runOnUiThread { setMessage("پاسخ قابل‌شناسایی از تلگرام دریافت نشد.") }
            }
        }
    }

    private fun searchByName(raw: String) {
        val query = raw.trim().removePrefix("@")
        if (query.isBlank()) { setMessage("نام یا عبارت جست‌وجو را وارد کن."); return }
        val client = tdClient ?: run { setMessage("موتور تلگرام آماده نیست."); return }
        setMessage("در حال بررسی مخاطبین، گفتگوهای قبلی و نتایج عمومی…")

        val found = Collections.synchronizedSet(LinkedHashSet<Long>())
        val pending = AtomicInteger(4)
        fun complete() {
            if (pending.decrementAndGet() == 0) {
                val ids = synchronized(found) { found.toList().take(30) }
                fetchUsers(ids) { users ->
                    runOnUiThread {
                        if (users.isEmpty()) setMessage("نتیجه‌ای در مخاطبین، گفتگوهای شناخته‌شده یا جست‌وجوی عمومی پیدا نشد.")
                        else renderUserResults(users)
                    }
                }
            }
        }
        client.send(TdApi.SearchContacts(query, 50)) { result ->
            if (result is TdApi.Users) synchronized(found) { result.userIds.forEach { found.add(it) } }
            complete()
        }
        client.send(TdApi.SearchChats(query, null, 50)) { result ->
            if (result is TdApi.Chats) collectPrivateUsers(result.chatIds) { ids -> synchronized(found) { found.addAll(ids) }; complete() }
            else complete()
        }
        client.send(TdApi.SearchChatsOnServer(query, null, 50)) { result ->
            if (result is TdApi.Chats) collectPrivateUsers(result.chatIds) { ids -> synchronized(found) { found.addAll(ids) }; complete() }
            else complete()
        }
        client.send(TdApi.SearchPublicChats(query, null)) { result ->
            if (result is TdApi.Chats) collectPrivateUsers(result.chatIds) { ids -> synchronized(found) { found.addAll(ids) }; complete() }
            else complete()
        }
    }

    private fun collectPrivateUsers(chatIds: LongArray, callback: (List<Long>) -> Unit) {
        val client = tdClient
        val ids = chatIds.distinct().take(50)
        if (client == null || ids.isEmpty()) { callback(emptyList()); return }
        val users = Collections.synchronizedList(mutableListOf<Long>())
        val remaining = AtomicInteger(ids.size)
        ids.forEach { chatId ->
            client.send(TdApi.GetChat(chatId)) { result ->
                if (result is TdApi.Chat && result.type is TdApi.ChatTypePrivate) {
                    users.add((result.type as TdApi.ChatTypePrivate).userId)
                }
                if (remaining.decrementAndGet() == 0) callback(users.distinct())
            }
        }
    }

    private fun fetchUsers(ids: List<Long>, callback: (List<TdApi.User>) -> Unit) {
        val client = tdClient
        val distinct = ids.distinct().take(30)
        if (client == null || distinct.isEmpty()) { callback(emptyList()); return }
        val users = Collections.synchronizedList(mutableListOf<TdApi.User>())
        val remaining = AtomicInteger(distinct.size)
        distinct.forEach { id ->
            client.send(TdApi.GetUser(id)) { result ->
                if (result is TdApi.User) users.add(result)
                if (remaining.decrementAndGet() == 0) callback(users.toList())
            }
        }
    }

    private fun confirmPhoneLookup(raw: String) {
        val number = normalizePhone(raw)
        if (!number.startsWith("+") || number.count { it.isDigit() } < 7) {
            setMessage("شماره را با + و کد کشور وارد کن؛ مثال: +491234567890")
            return
        }
        AlertDialog.Builder(this)
            .setTitle("جست‌وجو با شماره تلفن")
            .setMessage("برای جست‌وجو، این شماره به‌عنوان مخاطب به حساب تلگرامت وارد می‌شود. فقط شماره‌ای را وارد کن که اجازهٔ استفاده از آن را داری.")
            .setNegativeButton("انصراف", null)
            .setPositiveButton("تأیید و جست‌وجو") { _, _ -> importPhoneContact(number) }
            .show()
    }

    private fun importPhoneContact(number: String) {
        val client = tdClient ?: run { setMessage("موتور تلگرام آماده نیست."); return }
        setMessage("در حال بررسی شماره از راه قابلیت مخاطبین تلگرام…")
        val contact = TdApi.ImportedContact(number, "IDGram", "Lookup", TdApi.FormattedText("", emptyArray()))
        client.send(TdApi.ImportContacts(arrayOf(contact))) { result ->
            when (result) {
                is TdApi.ImportedContacts -> {
                    val id = result.userIds.firstOrNull() ?: 0L
                    if (id > 0L) searchUser(id)
                    else runOnUiThread { setMessage("تلگرام شماره‌ای برای این مخاطب برنگرداند. ممکن است شماره ثبت نشده باشد یا حریم خصوصی اجازهٔ یافتن ندهد.") }
                }
                is TdApi.Error -> runOnUiThread { setMessage("جست‌وجوی شماره انجام نشد: ${result.message}") }
                else -> runOnUiThread { setMessage("پاسخ نامعتبر از تلگرام دریافت شد.") }
            }
        }
    }

    private fun normalizePhone(value: String): String {
        val cleaned = value.trim().replace(" ", "").replace("-", "").replace("(", "").replace(")", "")
        return if (cleaned.startsWith("00")) "+${cleaned.drop(2)}" else cleaned
    }

    private fun renderProfile(user: TdApi.User, full: TdApi.UserFullInfo?) {
        if (stage != Stage.SEARCH || user.id != currentId) return
        val container = newPage("نتیجهٔ جست‌وجو", "اطلاعاتی که حساب تلگرام اجازهٔ نمایش آن را می‌دهد")
        val avatar = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(104), dp(104)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(14)
            }
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = rounded(Color.rgb(38, 55, 92), 52)
            clipToOutline = true
        }
        profileImage = avatar
        avatarBitmap?.let { avatar.setImageBitmap(it) }
        container.addView(avatar)

        val name = listOf(user.firstName, user.lastName).filter { it.isNotBlank() }.joinToString(" ").ifBlank { "بدون نام نمایشی" }
        container.addView(TextView(this).apply {
            text = name
            textSize = 21f
            setTextColor(white)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }, lpTop(2))

        addInfo(container, "شناسهٔ عددی", user.id.toString())
        addInfo(container, "نام کاربری", username(user).takeIf { it.isNotBlank() }?.let { "@$it" } ?: "ثبت نشده / در دسترس نیست")
        addInfo(container, "بیو", full?.bio?.text?.takeIf { it.isNotBlank() } ?: "در دسترس نیست")
        addInfo(container, "وضعیت دسترسی", if (user.haveAccess) "اطلاعات کامل‌تر قابل دریافت است" else "محدود؛ فقط اطلاعات پایه در دسترس است")
        addInfo(container, "تأیید تلگرام", if (user.verificationStatus?.isVerified == true) "تأییدشده" else "نشان تأیید ندارد")
        addInfo(container, "وضعیت هشدار", when { user.verificationStatus?.isFake == true -> "حساب با برچسب جعلی"; user.verificationStatus?.isScam == true -> "حساب با برچسب کلاهبرداری"; else -> "برچسب هشدار ثبت نشده" })
        addInfo(container, "عکس پروفایل", if (user.profilePhoto != null) "در حال دریافت / موجود" else "عکس عمومی موجود نیست")
        addParagraph(container, "شماره تلفن و اطلاعات خصوصی در این برنامه نمایش داده نمی‌شوند.")
        addMessageSlot(container)
        container.addView(actionButton("بازگشت به جست‌وجو") { showSearch() }, lpTop(16))
        install(container)
        setMessage("اطلاعات پروفایل دریافت شد.")
    }

    private fun username(user: TdApi.User): String =
        user.usernames?.activeUsernames?.firstOrNull().orEmpty()

    private fun renderUserResults(users: List<TdApi.User>) {
        val container = newPage("نتایج جست‌وجو", "روی یک نتیجه بزن تا پروفایل باز شود.")
        users.forEach { user ->
            val name = listOf(user.firstName, user.lastName).filter { it.isNotBlank() }.joinToString(" ").ifBlank { "بدون نام نمایشی" }
            val label = if (username(user).isNotBlank()) "$name  ·  @${username(user)}" else name
            container.addView(actionButton(label) { searchUser(user.id) }, lpTop(9))
            addParagraph(container, "ID: ${user.id}")
        }
        addMessageSlot(container)
        container.addView(actionButton("جست‌وجوی جدید") { showSearch() }, lpTop(16))
        install(container)
        setMessage("${users.size} نتیجه پیدا شد.")
    }

    private fun handleFileUpdate(file: TdApi.File) {
        if (file.id == pendingAvatarId && file.local != null && file.local.isDownloadingCompleted) showDownloadedAvatar(file)
    }

    private fun showDownloadedAvatar(file: TdApi.File) {
        val path = file.local?.path ?: return
        if (path.isBlank()) return
        val bitmap = BitmapFactory.decodeFile(path) ?: return
        avatarBitmap = bitmap
        runOnUiThread { profileImage?.setImageBitmap(bitmap) }
    }

    private fun showLoading(text: String) {
        val body = newPage("IDGram", text)
        body.addView(ProgressBar(this), lpTop(24))
        addMessageSlot(body)
        install(body)
    }

    private fun showSetupNotice(text: String) {
        val body = newPage("راه‌اندازی IDGram", text)
        addParagraph(body, "این نسخه با موتور بومی TDLib 1.8.73 ساخته می‌شود. برای ساخت APK باید فایل‌های JNI و کلاس‌های Java همان نسخه در فرایند ساخت تولید شوند.")
        addMessageSlot(body)
        install(body)
    }

    private fun showNotice(text: String) {
        val body = newPage("ورود تکمیل نشد", text)
        addParagraph(body, "برای ادامه باید وضعیت ورود حساب در تلگرام تکمیل شود.")
        addMessageSlot(body)
        install(body)
    }

    private fun newPage(title: String, subtitle: String): LinearLayout {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(28), dp(22), dp(28))
            background = rounded(bg, 0)
        }
        root.addView(TextView(this).apply {
            text = "IDGRAM  ·  TDLib 1.8.73"
            textSize = 12f
            letterSpacing = 0.12f
            setTextColor(blue)
            typeface = Typeface.DEFAULT_BOLD
        })
        root.addView(TextView(this).apply {
            text = title
            textSize = 26f
            setTextColor(white)
            typeface = Typeface.DEFAULT_BOLD
        }, lpTop(12))
        root.addView(TextView(this).apply {
            text = subtitle
            textSize = 14f
            setTextColor(muted)
            setLineSpacing(dp(3).toFloat(), 1f)
        }, lpTop(8))
        return root
    }

    private fun install(content: LinearLayout) {
        val scroll = ScrollView(this).apply {
            setBackgroundColor(bg)
            isFillViewport = true
            addView(content, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        setContentView(scroll)
    }

    private fun field(hint: String, type: Int): EditText = EditText(this).apply {
        this.hint = hint
        inputType = type
        textSize = 16f
        setTextColor(white)
        setHintTextColor(muted)
        setPadding(dp(16), dp(13), dp(16), dp(13))
        background = rounded(panel, 14)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    private fun actionButton(label: String, action: () -> Unit): Button = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 14f
        setTextColor(Color.WHITE)
        background = rounded(blue, 14)
        setOnClickListener { action() }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52))
    }

    private fun addParagraph(parent: LinearLayout, text: String) {
        parent.addView(TextView(this).apply {
            this.text = text
            textSize = 13f
            setTextColor(muted)
            setLineSpacing(dp(3).toFloat(), 1f)
        }, lpTop(14))
    }

    private fun addInfo(parent: LinearLayout, label: String, value: String) {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(11), dp(14), dp(11))
            background = rounded(panel, 13)
        }
        card.addView(TextView(this).apply { text = label; textSize = 12f; setTextColor(muted) })
        card.addView(TextView(this).apply {
            text = value
            textSize = 15f
            setTextColor(white)
            setTextIsSelectable(true)
        }, lpTop(5))
        parent.addView(card, lpTop(9))
    }

    private fun addMessageSlot(parent: LinearLayout) {
        messageView = TextView(this).apply {
            textSize = 13f
            setTextColor(blue)
            setPadding(2, dp(12), 2, dp(12))
        }
        parent.addView(messageView)
    }

    private fun setMessage(message: String) {
        runOnUiThread {
            val target = messageView
            if (target != null) target.text = message
            else Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        }
    }

    private fun lpTop(margin: Int): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(margin) }

    private fun rounded(color: Int, radius: Int): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        super.onDestroy()
        // Keep the TDLib session database; do not log out automatically on Activity recreation.
    }
}
