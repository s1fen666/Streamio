package com.example.telegramplayer

import com.lagradost.cloudstream3.BuildConfig
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.MainActivity
import com.lagradost.cloudstream3.syncproviders.AccountManager.Companion.APP_STRING_RESUME_WATCHING
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.app.AlertDialog
import android.os.Bundle
import android.text.InputType
import android.text.TextWatcher
import android.text.Editable
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.ImageView
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.FragmentActivity
import androidx.biometric.BiometricPrompt
import androidx.biometric.BiometricManager
import androidx.core.content.ContextCompat
import androidx.activity.OnBackPressedCallback
import androidx.core.view.WindowCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import io.github.tdlibandroid.ktx.TdClient
import io.github.tdlibandroid.ktx.TdException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import org.drinkless.tdlib.TdApi
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@androidx.media3.common.util.UnstableApi
class TelegramActivity : FragmentActivity() {
    private var td: TdClient? = null
    private var biometricPrompt: BiometricPrompt? = null
    private var unlockPromptShown = false
    private lateinit var body: LinearLayout
    private lateinit var status: TextView
    private var apiId: android.widget.EditText? = null
    private var apiHash: android.widget.EditText? = null
    private var input: android.widget.EditText? = null
    private var authStepKey = ""
    private var authRequestInFlight = false
    private var qrRefreshJob: Job? = null
    private var chatsLoading = false
    private var cachedChats: List<TdApi.Chat> = emptyList()
    private var hasCachedChats = false
    private var showingSubPage = false
    private var chatHistoryJob: Job? = null
    private var telegramScrollView: ScrollView? = null

    private data class VideoEntry(
        val file: TdApi.File,
        val title: String,
        val date: Int,
        val duration: Int,
        val thumbnail: TdApi.File?,
        val messageId: Long,
        val albumId: Long,
        val searchText: String = title
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = 0xFF100B20.toInt()
        window.navigationBarColor = 0xFF100B20.toInt()
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(0xFF0B0716.toInt()) }
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(0, bars.top, 0, bars.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(root)
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(8))
        }
        val backToCloudStream = TextView(this).apply {
            text = "‹  CLOUDSTREAM"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(0xFFBBA5F5.toInt())
            setPadding(dp(10), dp(12), dp(14), dp(12))
            isClickable = true
            isFocusable = true
            setOnClickListener { finish() }
        }
        header.addView(backToCloudStream)
        header.addView(TextView(this).apply {
            text = "Streamio"
            textSize = 20f
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER_VERTICAL
        }, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(header)
        status = TextView(this).apply {
            text = "Підключення до Telegram"; textSize = 13f
            setTextColor(0xFFBBA5F5.toInt()); setPadding(dp(20), 0, dp(20), dp(14))
        }
        root.addView(status)
        val scroll = ScrollView(this)
        telegramScrollView = scroll
        body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), dp(24)) }
        scroll.addView(body); root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (showingSubPage) {
                    backToChats()
                } else {
                    finish()
                }
            }
        })
        val prefs = getSharedPreferences("telegram", MODE_PRIVATE)
        val savedId = prefs.getString("id", "")?.toIntOrNull() ?: 0
        val savedHash = prefs.getString("hash", "").orEmpty()
        val defaultId = BuildConfig.TELEGRAM_API_ID
        val defaultHash = BuildConfig.TELEGRAM_API_HASH
        val activeId = if (savedId > 0 && savedHash.isNotBlank()) savedId else defaultId
        val activeHash = if (savedId > 0 && savedHash.isNotBlank()) savedHash else defaultHash
        if (activeId > 0 && activeHash.isNotBlank()) {
            prefs.edit().putString("id", activeId.toString()).putString("hash", activeHash).apply()
            if (prefs.getBoolean("telegram_authorized", false)) {
                authenticateWithBiometric(activeId, activeHash)
            } else {
                connect(activeId, activeHash)
            }
        } else {
            credentials()
        }
    }

    private fun authenticateWithBiometric(id: Int, hash: String) {
        if (unlockPromptShown) return
        unlockPromptShown = true
        status.text = "ОЧІКУЮ ПІДТВЕРДЖЕННЯ ВЛАСНИКА"
        body.removeAllViews()
        body.addView(note("Підтверди особу відбитком пальця або PIN-кодом телефона, щоб відкрити Telegram-плеєр."))
        val executor = ContextCompat.getMainExecutor(this)
        biometricPrompt = BiometricPrompt(this, executor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                super.onAuthenticationSucceeded(result)
                connect(id, hash)
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                super.onAuthenticationError(errorCode, errString)
                if (errorCode == BiometricPrompt.ERROR_NEGATIVE_BUTTON ||
                    errorCode == BiometricPrompt.ERROR_USER_CANCELED ||
                    errorCode == BiometricPrompt.ERROR_CANCELED) {
                    finish()
                } else {
                    toast("Не вдалося підтвердити особу: $errString")
                    finish()
                }
            }

            override fun onAuthenticationFailed() {
                super.onAuthenticationFailed()
                toast("Відбиток не розпізнано. Спробуй ще раз.")
            }
        })
        val promptInfo = BiometricPrompt.PromptInfo.Builder()
            .setTitle("Розблокувати плеєр")
            .setSubtitle("Підтверди вхід відбитком пальця або PIN-кодом телефона")
            .setAllowedAuthenticators(
                BiometricManager.Authenticators.BIOMETRIC_STRONG or
                    BiometricManager.Authenticators.DEVICE_CREDENTIAL
            )
            .build()
        biometricPrompt?.authenticate(promptInfo)
    }

    private fun credentials() {
        body.removeAllViews()
        val prefs = getSharedPreferences("telegram", MODE_PRIVATE)
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(22), dp(20), dp(20))
            background = rounded(0xFF19112B.toInt(), 22)
        }
        card.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_brand_mark)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }, LinearLayout.LayoutParams(dp(54), dp(54)).apply { bottomMargin = dp(18) })
        card.addView(TextView(this).apply {
            text = "Підключи Telegram"
            textSize = 23f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
        })
        card.addView(TextView(this).apply {
            text = "Це одноразове налаштування. Після першого входу застосунок збереже сесію на телефоні."
            textSize = 13f
            setTextColor(0xFFB9ACD5.toInt())
            setLineSpacing(dp(4).toFloat(), 1f)
            setPadding(0, dp(9), 0, dp(20))
        })
        apiId = field("Telegram API ID", prefs.getString("id", "") ?: "").apply {
            inputType = InputType.TYPE_CLASS_NUMBER
        }
        apiHash = field("Telegram API HASH", prefs.getString("hash", "") ?: "")
        card.addView(apiId)
        card.addView(apiHash)
        val connectButton = button("ПІДКЛЮЧИТИ АКАУНТ") { }
        connectButton.setOnClickListener {
            val id = apiId?.text?.toString()?.trim()?.toIntOrNull() ?: 0
            val hash = apiHash?.text?.toString()?.trim().orEmpty()
            if (id <= 0 || hash.isBlank()) {
                toast("Введи API ID та API HASH")
                return@setOnClickListener
            }
            prefs.edit().putString("id", id.toString()).putString("hash", hash).apply()
            connect(id, hash)
        }
        card.addView(connectButton)
        body.addView(card)
        body.addView(note("API ID та API HASH потрібні для підключення TDLib. Вони зберігаються локально на цьому телефоні."))
    }

    private fun connect(id: Int, hash: String) {
        if (td != null) return
        val existing = TelegramSession.client
        if (existing != null) {
            td = existing
            // A client restored from TelegramSession must also be attached to the
            // streaming data source; otherwise playback fails after reopening the
            // Telegram screen even though the account is already connected.
            TdStreamAccess.attach(existing)
            if (TelegramSession.ready && TelegramSession.cachedChats != null) {
                cachedChats = TelegramSession.cachedChats!!
                hasCachedChats = true
                showChats(cachedChats)
                return
            }
            observeClient(existing)
            status.text = "Перевіряю збережену сесію Telegram…"
            body.removeAllViews()
            body.addView(note("Відновлюю поточний стан авторизації. Повторний вхід не потрібен, якщо сесія ще активна."))
            lifecycleScope.launch {
                try {
                    val state = existing.send(TdApi.GetAuthorizationState())
                    if (state is TdApi.AuthorizationState) {
                        auth(state)
                    } else {
                        status.text = "Очікую стан Telegram…"
                    }
                } catch (e: Exception) {
                    status.text = "Не вдалося відновити сесію"
                    toast(e.message ?: "Помилка перевірки сесії Telegram")
                }
            }
            return
        }
        try {
            System.loadLibrary("tdjni")
            status.text = "Відновлюю сесію Telegram…"
            body.removeAllViews()
            body.addView(note("Підключаюся до збереженого облікового запису. Повторний вхід не потрібен, якщо сесія Telegram активна."))
            val client = TdClient(filesDir = filesDir.absolutePath + "/telegram_tdlib", verbosityLevel = 1, apiId = id, apiHash = hash)
            td = client
            TdStreamAccess.attach(client)
            TelegramSession.client = client
            observeClient(client)
            client.init()
        } catch (e: Throwable) {
            status.text = "Не вдалося підключитися"
            toast(e.message ?: "Помилка TDLib")
        }
    }

    private fun observeClient(client: TdClient) {
        lifecycleScope.launch {
            client.updates.collect { update ->
                if (update is TdApi.UpdateAuthorizationState) auth(update.authorizationState)
            }
        }
    }

    private fun auth(state: TdApi.AuthorizationState) {
        when (state) {
            is TdApi.AuthorizationStateWaitTdlibParameters -> status.text = "Налаштування Telegram…"
            is TdApi.AuthorizationStateWaitPhoneNumber -> {
                if (authStepKey == "phone" || authStepKey == "qr") return
                authStepKey = "choice"
                authRequestInFlight = false
                showLoginChoice()
            }
            is TdApi.AuthorizationStateWaitCode -> {
                if (authStepKey == "code") return
                authStepKey = "code"
                authRequestInFlight = false
                status.text = "КРОК 2 З 3 · КОД ПІДТВЕРДЖЕННЯ"
                authPrompt(
                    "Перевір Telegram",
                    "Telegram надсилає код для цього входу. Введи один актуальний код із повідомлення про вхід. Не натискай надсилання повторно.",
                    "ПІДТВЕРДИТИ КОД",
                    "Код підтвердження",
                    InputType.TYPE_CLASS_NUMBER
                ) { value, button ->
                    if (authRequestInFlight) return@authPrompt
                    authRequestInFlight = true
                    button.isEnabled = false
                    button.alpha = 0.55f
                    lifecycleScope.launch {
                        try {
                            td?.send(TdApi.CheckAuthenticationCode(value))
                        } catch (e: Exception) {
                            authRequestInFlight = false
                            button.isEnabled = true
                            button.alpha = 1f
                            toast(e.message ?: "Неправильний або прострочений код")
                        }
                    }
                }
            }
            is TdApi.AuthorizationStateWaitPassword -> {
                if (authStepKey == "password") return
                authStepKey = "password"
                authRequestInFlight = false
                status.text = "КРОК 3 З 3 · ПАРОЛЬ 2FA"
                authPrompt(
                    "Двоетапна перевірка",
                    "Для цього акаунта увімкнений додатковий пароль Telegram.",
                    "УВІЙТИ",
                    "Пароль Telegram",
                    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                ) { value, button ->
                    if (authRequestInFlight) return@authPrompt
                    authRequestInFlight = true
                    button.isEnabled = false
                    button.alpha = 0.55f
                    lifecycleScope.launch {
                        try {
                            td?.send(TdApi.CheckAuthenticationPassword(value))
                        } catch (e: Exception) {
                            authRequestInFlight = false
                            button.isEnabled = true
                            button.alpha = 1f
                            toast(e.message ?: "Неправильний пароль")
                        }
                    }
                }
            }
            is TdApi.AuthorizationStateReady -> {
                getSharedPreferences("telegram", MODE_PRIVATE).edit().putBoolean("telegram_authorized", true).apply()
                TelegramSession.ready = true
                if (TelegramSession.cachedChats != null && !hasCachedChats) {
                    cachedChats = TelegramSession.cachedChats!!
                    hasCachedChats = true
                }
                if (authStepKey != "ready") {
                    authStepKey = "ready"
                    authRequestInFlight = false
                    qrRefreshJob?.cancel()
                    if (hasCachedChats) showChats(cachedChats) else loadChats()
                }
            }
            is TdApi.AuthorizationStateWaitOtherDeviceConfirmation -> {
                authStepKey = "qr"
                authRequestInFlight = false
                status.text = "СКАНУЙ QR-КОД У TELEGRAM"
                showQrConfirmation(state.link)
            }
            is TdApi.AuthorizationStateClosed -> status.text = "СЕСІЮ ЗАКРИТО"
            else -> status.text = "ОЧІКУВАННЯ АВТОРИЗАЦІЇ…"
        }
    }

    private fun showLoginChoice() {
        body.removeAllViews()
        status.text = "ОБЕРИ СПОСІБ ВХОДУ"
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(22), dp(20), dp(20))
            background = rounded(0xFF19112B.toInt(), 22)
        }
        card.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_brand_mark)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }, LinearLayout.LayoutParams(dp(58), dp(58)).apply { bottomMargin = dp(18) })
        card.addView(TextView(this).apply {
            text = "Підключення до Telegram"
            textSize = 22f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
        })
        card.addView(note("Обери зручний спосіб. Після входу сесія збережеться на цьому пристрої."))
        card.addView(button("УВІЙТИ ЗА НОМЕРОМ ТЕЛЕФОНУ") { showPhoneLogin() })
        card.addView(button("УВІЙТИ ЧЕРЕЗ QR-КОД") { startQrLogin() })
        body.addView(card)
    }

    private fun startQrLogin() {
        if (authRequestInFlight) return
        qrRefreshJob?.cancel()
        authStepKey = "qr"
        authRequestInFlight = true
        status.text = "ГОТУЮ QR-КОД TELEGRAM"
        showQrWaiting()
        lifecycleScope.launch {
            try {
                td?.send(TdApi.RequestQrCodeAuthentication(longArrayOf()))
                qrRefreshJob?.cancel()
                qrRefreshJob = lifecycleScope.launch {
                    while (authStepKey == "qr") {
                        kotlinx.coroutines.delay(20_000)
                        if (authStepKey != "qr") break
                        if (!authRequestInFlight) {
                            authRequestInFlight = true
                            try {
                                td?.send(TdApi.RequestQrCodeAuthentication(longArrayOf()))
                            } catch (e: Exception) {
                                authRequestInFlight = false
                                if (authStepKey == "qr") {
                                    status.text = "QR-КОД ПОТРЕБУЄ ОНОВЛЕННЯ"
                                }
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                authRequestInFlight = false
                authStepKey = "choice"
                toast(e.message ?: "Не вдалося створити QR-код")
                showLoginChoice()
            }
        }
    }

    private fun showQrWaiting() {
        body.removeAllViews()
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(20), dp(24), dp(20), dp(22))
            background = rounded(0xFF19112B.toInt(), 22)
        }
        card.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_brand_mark)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }, LinearLayout.LayoutParams(dp(54), dp(54)).apply { bottomMargin = dp(18) })
        card.addView(TextView(this).apply {
            text = "Увійти через QR-код"
            textSize = 23f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        })
        card.addView(note("Готую одноразовий QR-код Telegram…"))
        card.addView(note("Підтверди цей QR-код у Telegram на іншому пристрої, де вже виконано вхід."))
        body.addView(card)
    }

    private fun showQrConfirmation(link: String) {
        body.removeAllViews()
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(20), dp(24), dp(20), dp(22))
            background = rounded(0xFF19112B.toInt(), 22)
        }
        card.addView(TextView(this).apply {
            text = "Скануй QR-код"
            textSize = 23f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        })
        card.addView(TextView(this).apply {
            text = "На телефоні, де вже відкритий Telegram: Налаштування → Пристрої → Підключити пристрій."
            textSize = 13f
            setTextColor(0xFFB9ACD5.toInt())
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, dp(18))
        })
        try {
            val matrix = com.google.zxing.qrcode.QRCodeWriter().encode(
                link, com.google.zxing.BarcodeFormat.QR_CODE, 640, 640
            )
            val pixels = IntArray(640 * 640)
            for (y in 0 until 640) for (x in 0 until 640) {
                pixels[y * 640 + x] = if (matrix[x, y]) Color.BLACK else Color.WHITE
            }
            val bitmap = android.graphics.Bitmap.createBitmap(640, 640, android.graphics.Bitmap.Config.ARGB_8888)
            bitmap.setPixels(pixels, 0, 640, 0, 0, 640, 640)
            card.addView(ImageView(this).apply {
                setImageBitmap(bitmap)
                setBackgroundColor(Color.WHITE)
                setPadding(dp(8), dp(8), dp(8), dp(8))
                contentDescription = "QR-код для входу в Telegram"
            }, LinearLayout.LayoutParams(dp(240), dp(240)).apply { bottomMargin = dp(14) })
        } catch (e: Exception) {
            card.addView(note("Не вдалося сформувати QR-код: ${e.message}"))
        }
        card.addView(TextView(this).apply {
            text = "Очікую підтвердження в Telegram…"
            textSize = 12f
            setTextColor(0xFFB9ACD5.toInt())
            gravity = Gravity.CENTER
        })
        card.addView(note("QR-код одноразовий і швидко застаріває. Streamio автоматично оновлюватиме його кожні 20 секунд."))
        card.addView(button("ОНОВИТИ QR-КОД") {
            if (authRequestInFlight) return@button
            authRequestInFlight = true
            status.text = "ОНОВЛЮЮ QR-КОД…"
            lifecycleScope.launch {
                try {
                    td?.send(TdApi.RequestQrCodeAuthentication(longArrayOf()))
                } catch (e: Exception) {
                    authRequestInFlight = false
                    toast(e.message ?: "Не вдалося оновити QR-код")
                }
            }
        })
        card.addView(note("Якщо немає другого пристрою з активним Telegram, повернись назад і обери вхід за номером телефону."))
        body.addView(card)
    }

    private fun showPhoneLogin() {
        authStepKey = "phone"
        authRequestInFlight = false
        status.text = "ВХІД ЗА НОМЕРОМ ТЕЛЕФОНУ"
        authPrompt(
            "Підключення до Telegram",
            "Введи номер у міжнародному форматі, наприклад +48…",
            "НАДІСЛАТИ ОДИН КОД",
            "Номер телефону",
            InputType.TYPE_CLASS_PHONE
        ) { value, button ->
            if (authRequestInFlight) return@authPrompt
            authRequestInFlight = true
            button.isEnabled = false
            button.alpha = 0.55f
            lifecycleScope.launch {
                try {
                    td?.send(TdApi.SetAuthenticationPhoneNumber(value, null))
                } catch (e: Exception) {
                    authRequestInFlight = false
                    button.isEnabled = true
                    button.alpha = 1f
                    toast(e.message ?: "Не вдалося надіслати код")
                }
            }
        }
    }

    private fun authPrompt(
        heading: String,
        description: String,
        action: String,
        hint: String,
        inputType: Int,
        submit: (String, TextView) -> Unit
    ) {
        body.removeAllViews()
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(22), dp(20), dp(20))
            background = rounded(0xFF19112B.toInt(), 22)
        }
        val mark = ImageView(this).apply {
            setImageResource(R.drawable.ic_brand_mark)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        card.addView(mark, LinearLayout.LayoutParams(dp(54), dp(54)).apply { bottomMargin = dp(18) })
        card.addView(TextView(this).apply {
            text = heading
            textSize = 23f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
        })
        card.addView(TextView(this).apply {
            text = description
            textSize = 13f
            setTextColor(0xFFB9ACD5.toInt())
            setLineSpacing(dp(4).toFloat(), 1f)
            setPadding(0, dp(9), 0, dp(20))
        })
        val edit = field(hint).apply { this.inputType = inputType }
        input = edit
        card.addView(edit)
        val submitButton = button(action) { }
        submitButton.setOnClickListener {
            val value = edit.text.toString().trim()
            if (value.isBlank()) toast("Заповни поле") else submit(value, submitButton)
        }
        card.addView(submitButton)
        body.addView(card)
        if (authStepKey == "phone") {
            body.addView(note("Запит коду відправляється один раз. Кнопка блокується, поки Telegram обробляє запит."))
        }
        if (authStepKey == "code") {
            body.addView(note("Якщо Telegram показав код у самому застосунку, використовуй саме його."))
        }
    }

    private fun loadChats() {
        if (hasCachedChats) {
            showChats(cachedChats)
            return
        }
        if (chatsLoading) return
        val client = td ?: run {
            status.text = "Telegram ще не підключений"
            return
        }
        chatsLoading = true
        status.text = "Завантажую всі чати Telegram…"
        body.removeAllViews()
        body.addView(note("Отримую список чатів. У великому акаунті це може зайняти трохи часу."))
        lifecycleScope.launch {
            try {
                // Load both Telegram folders. TDLib reports 404 when one folder is fully loaded.
                val chatLists = listOf(TdApi.ChatListMain(), TdApi.ChatListArchive())
                val chatIds = linkedSetOf<Long>()
                for ((listIndex, chatList) in chatLists.withIndex()) {
                    var pagesLoaded = 0
                    while (pagesLoaded < 500) {
                        try {
                            client.send(TdApi.LoadChats(chatList, 100))
                            pagesLoaded++
                            if (pagesLoaded % 5 == 0) {
                                withContext(Dispatchers.Main) {
                                    status.text = "Завантажено сторінок чатів: " + pagesLoaded + " · папка " + (listIndex + 1) + "/2…"
                                }
                            }
                        } catch (e: Exception) {
                            if (e is TdException && e.code == 404) break
                            throw e
                        }
                    }
                    val chats = client.send(TdApi.GetChats(chatList, 10000))
                    chats.chatIds.forEach { chatIds.add(it) }
                }

                val items = mutableListOf<TdApi.Chat>()
                for (chatId in chatIds) {
                    try {
                        items.add(client.send(TdApi.GetChat(chatId)))
                    } catch (_: Exception) {
                        // A chat may disappear while the list is being refreshed.
                    }
                }
                withContext(Dispatchers.Main) {
                    cachedChats = items
                    hasCachedChats = items.isNotEmpty()
                    TelegramSession.cachedChats = items.takeIf { it.isNotEmpty() }
                    showChats(items)
                    if (items.isEmpty()) {
                        status.text = "ЧАТІВ НЕ ЗНАЙДЕНО"
                        body.addView(note("TDLib підключений, але не повернув жодного чату."))
                        body.addView(button("ПОВТОРИТИ ЗАВАНТАЖЕННЯ") { loadChats() })
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    status.text = "Не вдалося завантажити чати"
                    body.removeAllViews()
                    body.addView(note("Помилка TDLib: ${e.message ?: "невідома помилка"}"))
                    body.addView(button("СПРОБУВАТИ ЩЕ РАЗ") { loadChats() })
                }
            } finally {
                chatsLoading = false
            }
        }
    }

    private fun showChats(items: List<TdApi.Chat>) {
        showingSubPage = false
        cachedChats = items
        hasCachedChats = items.isNotEmpty()
        status.text = "TELEGRAM · ПІДКЛЮЧЕНО"
        body.removeAllViews()
        body.addView(TextView(this).apply {
            text = "Бібліотека"
            textSize = 25f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            setPadding(dp(2), dp(10), dp(2), dp(4))
        })
        body.addView(note("Обери чат, щоб знайти всі відео в його історії. Натисни й утримуй чат, щоб закріпити або відкріпити його."))
        body.addView(button("ІНСТРУМЕНТИ  ·  ІСТОРІЯ, ОФЛАЙН, АКАУНТ") {
            showLibraryTools()
        }, LinearLayout.LayoutParams(-1, dp(50)).apply { bottomMargin = dp(14) })
        val search = field("Пошук за назвою чату")
        body.addView(search)
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        body.addView(list)
        fun render(query: String) {
            list.removeAllViews()
            val filtered = items.filter { it.title.contains(query, ignoreCase = true) }.sortedByDescending { isChatPinned(it) }
            filtered.forEach { chat ->
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(13), dp(12), dp(14), dp(12))
                    background = rounded(0xFF1E1633.toInt(), 16)
                    layoutParams = LinearLayout.LayoutParams(-1, dp(76)).apply { bottomMargin = dp(9) }
                }
                val palette = intArrayOf(0xFF6845A8.toInt(), 0xFF8655E8.toInt(), 0xFF57418F.toInt(), 0xFF9B5EAB.toInt())
                val avatarColor = palette[kotlin.math.abs(chat.id.hashCode()) % palette.size]
                val avatarFrame = FrameLayout(this)
                val avatarFallback = TextView(this).apply {
                    text = chat.title.trim().take(1).uppercase(Locale.getDefault()).ifBlank { "T" }
                    textSize = 19f
                    typeface = Typeface.DEFAULT_BOLD
                    gravity = Gravity.CENTER
                    setTextColor(Color.WHITE)
                    background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(avatarColor) }
                    clipToOutline = true
                }
                avatarFrame.addView(avatarFallback, FrameLayout.LayoutParams(-1, -1))
                val avatarImage = ImageView(this).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(avatarColor) }
                    visibility = View.GONE
                    clipToOutline = true
                    outlineProvider = ViewOutlineProvider.BACKGROUND
                }
                avatarFrame.addView(avatarImage, FrameLayout.LayoutParams(-1, -1))
                row.addView(avatarFrame, LinearLayout.LayoutParams(dp(48), dp(48)))
                loadChatAvatar(chat, avatarImage)
                val labels = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(13), 0, 0, 0)
                }
                labels.addView(TextView(this).apply {
                    text = chat.title
                    textSize = 15f
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Color.WHITE)
                })
                labels.addView(TextView(this).apply {
                    text = if (isChatPinned(chat)) "📌 Закріплено · Відкрити відео та медіа" else "Відкрити відео та медіа"
                    textSize = 11f
                    setTextColor(0xFFB9ACD5.toInt())
                    setPadding(0, dp(4), 0, 0)
                })
                row.addView(labels, LinearLayout.LayoutParams(0, -1, 1f))
                row.addView(TextView(this).apply {
                    text = "›"
                    textSize = 26f
                    setTextColor(0xFF9886BA.toInt())
                    gravity = Gravity.CENTER
                })
                row.setOnClickListener { loadVideos(chat) }
                row.setOnLongClickListener {
                    val pinned = isChatPinned(chat)
                    AlertDialog.Builder(this).setTitle(chat.title)
                        .setItems(arrayOf(if (pinned) "Відкріпити чат" else "Закріпити чат угорі", "Відкрити чат")) { _, which ->
                            if (which == 0) {
                                val ids = getSharedPreferences("chat_pins", MODE_PRIVATE).getStringSet("pinned", emptySet())?.toMutableSet() ?: mutableSetOf()
                                if (pinned) ids.remove(chat.id.toString()) else ids.add(chat.id.toString())
                                getSharedPreferences("chat_pins", MODE_PRIVATE).edit().putStringSet("pinned", ids).apply()
                                render(search.text.toString())
                            } else loadVideos(chat)
                        }.show()
                    true
                }
                list.addView(row)
            }
            if (filtered.isEmpty()) list.addView(note("Чатів із такою назвою не знайдено."))
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { render(s?.toString().orEmpty()) }
            override fun afterTextChanged(s: Editable?) {}
        })
        render("")
        if (items.isEmpty()) body.addView(note("Чатів не знайдено."))
    }

    private fun loadVideos(chat: TdApi.Chat) {
        showingSubPage = true
        chatHistoryJob?.cancel()
        status.text = "Шукаю відео в усій історії «${chat.title}»…"
        body.removeAllViews()
        body.addView(note("Перевіряю до 10 000 останніх повідомлень сторінками по 100. Це обмежує час завантаження; старіші повідомлення можна буде переглянути окремо."))
        chatHistoryJob = runTd {
            val c = td ?: return@runTd
            val videosByMessage = linkedMapOf<Long, VideoEntry>()
            var fromMessageId = 0L
            var scanned = 0
            var previousCursor = Long.MAX_VALUE
            while (scanned < 10_000) {
                val pageLimit = minOf(100, 10_000 - scanned)
                val page = c.send(TdApi.GetChatHistory(chat.id, fromMessageId, 0, pageLimit, false))
                if (page.messages.isEmpty()) break

                // TDLib returns history newest-first. Always move to the smallest ID
                // in the page; using an assumed array position can repeat/skip pages.
                val nextCursor = page.messages.minOf { it.id }
                for (message in page.messages) {
                    val entry = extractVideo(message)
                    if (entry != null) videosByMessage[message.id] = entry
                }
                scanned += page.messages.size
                withContext(Dispatchers.Main) {
                    status.text = "«${chat.title}» · перевірено ${scanned} повідомлень · знайдено ${videosByMessage.size} відео"
                }

                if (scanned >= 10_000) break
                // TDLib may return fewer than 100 messages even when older history exists.
                // Continue until the cursor stops moving; never treat a short page as end-of-history.
                if (nextCursor <= 0L || nextCursor >= previousCursor) break
                previousCursor = nextCursor
                fromMessageId = nextCursor
            }
            val videos = videosByMessage.values.toList()
            withContext(Dispatchers.Main) { showVideos(chat, videos) }
        }
    }

    private fun extractVideo(message: TdApi.Message): VideoEntry? {
        val caption = messageCaption(message)
        fun title(fileName: String, fallback: String): String {
            fun clean(value: String): String {
                val trimmed = value.trim()
                val extension = trimmed.substringAfterLast('.', "").lowercase(Locale.ROOT)
                val withoutExtension = if (extension in setOf("mp4", "m4v", "mov", "mkv", "webm", "avi", "3gp", "mpeg", "mpg", "ts")) trimmed.substringBeforeLast('.') else trimmed
                return withoutExtension
                    .replace(Regex("[_\\.]+"), " ")
                    .replace(Regex("\\s+"), " ")
                    .trim(' ', '-', '_', '.')
                    .take(100)
            }
            val fileTitle = clean(fileName)
            val captionTitle = clean(caption.orEmpty())
            // Keep numeric and mixed letter/number filenames; they are often the
            // actual identifiers used by Telegram channels and must remain searchable.
            val usableFile = fileTitle.takeIf {
                it.length >= 2 && !it.equals("video", true) &&
                    !it.equals("file", true) && !it.equals("document", true)
            }
            val usableCaption = captionTitle.takeIf { it.length >= 2 }
            return (usableFile ?: usableCaption ?: fallback)
        }
        val time = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(message.date * 1000L))
        return when (val content = message.content) {
            is TdApi.MessageVideo -> {
                val video = content.video
                VideoEntry(video.video, title(video.fileName, "Відео · $time"), message.date, video.duration, video.thumbnail?.file, message.id, message.mediaAlbumId, listOf(video.fileName, caption.orEmpty()).joinToString(" "))
            }
            is TdApi.MessageDocument -> {
                val doc = content.document
                val name = doc.fileName.trim()
                val mime = doc.mimeType.trim().lowercase(Locale.ROOT)
                val videoExtension = name.substringAfterLast('.', "").lowercase(Locale.ROOT) in setOf("mp4", "m4v", "mov", "mkv", "webm", "avi", "3gp", "mpeg", "mpg", "ts")
                if (!mime.startsWith("video/") && !videoExtension) null
                else VideoEntry(doc.document, title(name, "Відео · $time"), message.date, 0, doc.thumbnail?.file, message.id, message.mediaAlbumId, listOf(name, caption.orEmpty()).joinToString(" "))
            }
            is TdApi.MessageVideoNote -> {
                val note = content.videoNote
                VideoEntry(note.video, "Відеоповідомлення · $time", message.date, note.duration, note.thumbnail?.file, message.id, message.mediaAlbumId)
            }
            is TdApi.MessageAnimation -> {
                val animation = content.animation
                VideoEntry(animation.animation, title(animation.fileName, "Анімація · $time"), message.date, animation.duration, animation.thumbnail?.file, message.id, message.mediaAlbumId, listOf(animation.fileName, caption.orEmpty()).joinToString(" "))
            }
            else -> null
        }
    }
    private fun messageCaption(message: TdApi.Message): String? {
        val text = when (val content = message.content) {
            is TdApi.MessageVideo -> content.caption.text
            is TdApi.MessageDocument -> content.caption.text
            is TdApi.MessageAnimation -> content.caption.text
            else -> ""
        }.trim()
        return text.takeIf { it.isNotBlank() }?.take(100)
    }

    private fun showVideos(chat: TdApi.Chat, videos: List<VideoEntry>) {
        showingSubPage = true
        body.removeAllViews()
        body.addView(button("←  УСІ ЧАТИ") { backToChats() })
        body.addView(TextView(this).apply {
            text = chat.title
            textSize = 23f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            setPadding(dp(3), dp(10), dp(3), dp(4))
        })
        body.addView(note("ЗНАЙДЕНО ${videos.size} ВІДЕО · МОЖНА ФІЛЬТРУВАТИ ЗА НАЗВОЮ АБО ДАТОЮ"))

        val search = field("Пошук за назвою відео або файлу")
        body.addView(search)
        var selectedDateKey: String? = null
        val results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        fun renderVideos(scrollToSelectedDate: Boolean = false) {
            results.removeAllViews()
            val query = search.text?.toString()?.trim().orEmpty()
            val dateFormat = SimpleDateFormat("yyyy-MM-dd", Locale.US)
            // Date selection is a jump point in the timeline, not a filter.
            val filtered = videos.filter { entry -> query.isBlank() || (entry.title.contains(query, ignoreCase = true) || entry.searchText.contains(query, ignoreCase = true)) }
                .sortedWith(compareByDescending<VideoEntry> { it.date }.thenByDescending { it.messageId })
            status.text = if (selectedDateKey == null) "${chat.title} · ${filtered.size} із ${videos.size} відео · усі дати"
                else "${chat.title} · уся стрічка · перехід до ${selectedDateKey}"
            if (filtered.isEmpty()) {
                results.addView(note("Відео за таким запитом не знайдено. Спробуй іншу назву."))
            } else {
                val headingFormat = SimpleDateFormat("d MMMM yyyy", Locale("uk"))
                val days = filtered.groupBy { dateFormat.format(Date(it.date * 1000L)) }
                val targetDay = selectedDateKey?.let { selected ->
                    if (days.containsKey(selected)) selected else {
                        val selectedMillis = dateFormat.parse(selected)?.time ?: 0L
                        days.keys.minByOrNull { key -> kotlin.math.abs((dateFormat.parse(key)?.time ?: Long.MAX_VALUE) - selectedMillis) }
                    }
                }
                var targetHeader: TextView? = null
                for ((dayKey, dayVideos) in days) {
                    val header = TextView(this).apply {
                        text = headingFormat.format(Date(dayVideos.first().date * 1000L)).uppercase(Locale("uk")) + if (dayKey == targetDay) "  ·  ОБРАНА ДАТА" else ""
                        textSize = 12f
                        typeface = Typeface.DEFAULT_BOLD
                        setTextColor(if (dayKey == targetDay) Color.WHITE else 0xFFC4A4FF.toInt())
                        setPadding(dp(10), dp(13), dp(10), dp(10))
                        if (dayKey == targetDay) background = rounded(0xFF49316E.toInt(), 10)
                    }
                    if (dayKey == targetDay) targetHeader = header
                    results.addView(header)
                    val albumGroups = dayVideos.groupBy { entry -> if (entry.albumId != 0L) "album:${entry.albumId}" else "message:${entry.messageId}" }
                    for (group in albumGroups.values) {
                        val ordered = group.sortedBy { it.messageId }
                        ordered.forEachIndexed { index, entry ->
                            val albumLabel = if (ordered.size > 1) "Відео ${index + 1} із ${ordered.size}" else null
                            addVideoCard(entry, albumLabel, filtered, chat.title, results)
                        }
                    }
                }
                if (scrollToSelectedDate && targetHeader != null) {
                    results.post { telegramScrollView?.smoothScrollTo(0, results.top + targetHeader!!.top) }
                }
            }
        }
        val filterRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        lateinit var dateButton: TextView
        dateButton = button("📅  ПЕРЕЙТИ ДО ДАТИ") {
            val today = java.util.Calendar.getInstance()
            android.app.DatePickerDialog(
                this,
                { _, year, month, day ->
                    selectedDateKey = String.format(Locale.US, "%04d-%02d-%02d", year, month + 1, day)
                    dateButton.text = "📅  %02d.%02d.%04d".format(Locale.getDefault(), day, month + 1, year)
                    renderVideos(scrollToSelectedDate = true)
                },
                today.get(java.util.Calendar.YEAR),
                today.get(java.util.Calendar.MONTH),
                today.get(java.util.Calendar.DAY_OF_MONTH)
            ).apply {
                datePicker.maxDate = System.currentTimeMillis()
            }.show()
        }
        val clearButton = button("СКИНУТИ") {
            selectedDateKey = null
            dateButton.text = "📅  ПЕРЕЙТИ ДО ДАТИ"
            search.setText("")
            renderVideos()
        }
        dateButton.layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f).apply { rightMargin = dp(8) }
        clearButton.layoutParams = LinearLayout.LayoutParams(dp(112), dp(48))
        filterRow.addView(dateButton)
        filterRow.addView(clearButton)
        body.addView(filterRow)
        body.addView(results)

        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { renderVideos() }
            override fun afterTextChanged(s: Editable?) {}
        })
        renderVideos()
    }

    private fun addVideoCard(entry: VideoEntry, albumLabel: String? = null, queue: List<VideoEntry>, chatTitle: String, container: LinearLayout = body) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(9), dp(9), dp(12), dp(9))
            background = rounded(0xFF1E1633.toInt(), 14)
            layoutParams = LinearLayout.LayoutParams(-1, dp(100)).apply { bottomMargin = dp(10) }
        }
        val preview = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundColor(0xFF3A2856.toInt())
        }
        row.addView(preview, LinearLayout.LayoutParams(dp(124), dp(82)))
        val details = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(12), 0, 0, 0) }
        if (albumLabel != null) details.addView(TextView(this).apply {
            text = albumLabel; textSize = 10f; typeface = Typeface.DEFAULT_BOLD
            setTextColor(0xFFC4A4FF.toInt())
        })
        details.addView(TextView(this).apply {
            text = entry.title; textSize = 14f; maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD
        })
        val meta = mutableListOf<String>()
        if (entry.duration > 0) meta.add(durationText(entry.duration))
        if (entry.file.size > 0) meta.add(String.format(Locale.US, "%.1f MB", entry.file.size / 1048576.0))
        meta.add(SimpleDateFormat("dd.MM.yyyy", Locale.getDefault()).format(Date(entry.date * 1000L)))
        details.addView(TextView(this).apply { text = meta.joinToString("  ·  "); textSize = 11f; setTextColor(0xFFB9ACD5.toInt()); setPadding(0, dp(6), 0, 0) })
        row.addView(details, LinearLayout.LayoutParams(0, -1, 1f))
        row.setOnClickListener {
            val uris = ArrayList(queue.map { "tdstream://file/${it.file.id}?size=${it.file.size}" })
            val titles = ArrayList(queue.map { it.title })
            val index = queue.indexOfFirst { it.messageId == entry.messageId }.coerceAtLeast(0)
            startActivity(android.content.Intent(this, FullscreenPlayerActivity::class.java).apply {
                data = android.net.Uri.parse(uris[index])
                putExtra("video_title", entry.title)
                putExtra("chat_title", chatTitle)
                putStringArrayListExtra("queue_uris", uris)
                putStringArrayListExtra("queue_titles", titles)
                putExtra("queue_index", index)
            })
        }
        container.addView(row)
        val thumb = entry.thumbnail ?: return
        lifecycleScope.launch {
            try {
                td?.send(TdApi.DownloadFile(thumb.id, 1, 0, 0, true)) ?: return@launch
                val downloaded = awaitDownloadedFile(thumb.id) ?: return@launch
                val path = downloaded.local?.path?.takeIf { it.isNotBlank() } ?: return@launch
                val bitmap = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(path) }
                if (bitmap != null && !isFinishing && preview.isAttachedToWindow) preview.setImageBitmap(bitmap)
            } catch (_: Exception) {}
        }
    }


    private fun showCinema() {
        showingSubPage = true
        status.text = "КІНО · CLOUDSTREAM"
        body.removeAllViews()
        body.addView(TextView(this).apply {
            text = "Кіно"
            textSize = 25f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            setPadding(dp(2), dp(10), dp(2), dp(4))
        })
        body.addView(note("Окремий розділ для CloudStream. Тут можна додавати HTTPS-репозиторії та переглядати їхні каталоги розширень."))
        body.addView(button("ДОДАТИ РЕПОЗИТОРІЙ") {
            addCloudStreamRepository()
        }, LinearLayout.LayoutParams(-1, dp(50)).apply { bottomMargin = dp(12) })

        val repositories = CloudStreamRepositories.getSaved(this)
        if (repositories.isEmpty()) {
            body.addView(note("Репозиторії ще не додані. Встав HTTPS-посилання на manifest.json свого репозиторію."))
        } else {
            repositories.forEach { repository ->
                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(14), dp(12), dp(14), dp(12))
                    background = rounded(0xFF1E1633.toInt(), 16)
                    layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(9) }
                }
                card.addView(TextView(this).apply {
                    text = repository.name
                    textSize = 15f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Color.WHITE)
                })
                card.addView(TextView(this).apply {
                    text = repository.url
                    textSize = 10f
                    setTextColor(0xFFB9ACD5.toInt())
                    setPadding(0, dp(4), 0, dp(8))
                })
                card.addView(button("ПЕРЕГЛЯНУТИ РОЗШИРЕННЯ") {
                    openCloudStreamRepository(repository)
                })
                card.addView(button("ВИДАЛИТИ РЕПОЗИТОРІЙ") {
                    AlertDialog.Builder(this@TelegramActivity)
                        .setTitle("Видалити репозиторій?")
                        .setMessage(repository.name)
                        .setNegativeButton("Скасувати", null)
                        .setPositiveButton("Видалити") { _, _ ->
                            CloudStreamRepositories.remove(this@TelegramActivity, repository.url)
                            showCinema()
                        }
                        .show()
                })
                body.addView(card)
            }
        }
        body.addView(note("Поточний етап: менеджер репозиторіїв і читання каталогу. Запуск сумісних .cs3-розширень ще не підключений — не показую його як готову функцію."))
    }

    private fun addCloudStreamRepository() {
        val input = android.widget.EditText(this).apply {
            hint = "https://example.org/repository.json"
            setSingleLine(true)
            setTextColor(Color.WHITE)
            setHintTextColor(0xFF8F82A8.toInt())
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Додати CloudStream-репозиторій")
            .setMessage("Встав HTTPS-посилання на manifest.json.")
            .setView(input)
            .setNegativeButton("Скасувати", null)
            .setPositiveButton("Додати", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val url = input.text?.toString()?.trim().orEmpty()
                if (url.isBlank()) {
                    input.error = "Встав посилання"
                    return@setOnClickListener
                }
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = false
                lifecycleScope.launch {
                    try {
                        val repository = CloudStreamRepositories.add(this@TelegramActivity, url)
                        toast("Додано: ${repository.name}")
                        dialog.dismiss()
                        showCinema()
                    } catch (error: Exception) {
                        dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = true
                        toast(error.message ?: "Не вдалося прочитати репозиторій")
                    }
                }
            }
        }
        dialog.show()
    }

    private fun openCloudStreamRepository(repository: CloudStreamRepository) {
        status.text = "ЗАВАНТАЖУЮ КАТАЛОГ РОЗШИРЕНЬ…"
        lifecycleScope.launch {
            try {
                val plugins = CloudStreamRepositories.loadPlugins(repository.url)
                status.text = "КІНО · ${repository.name}"
                if (plugins.isEmpty()) {
                    toast("У цьому репозиторії не знайдено розширень")
                    return@launch
                }
                val labels = plugins.map { "${it.name} · v${it.version}" }.toTypedArray()
                AlertDialog.Builder(this@TelegramActivity)
                    .setTitle(repository.name)
                    .setItems(labels) { _, index ->
                        val plugin = plugins[index]
                        AlertDialog.Builder(this@TelegramActivity)
                            .setTitle(plugin.name)
                            .setMessage(buildString {
                                append("Автори: ${plugin.authors.joinToString().ifBlank { "невідомо" }}")
                                plugin.description?.let { append("\n\n").append(it) }
                                plugin.language?.let { append("\n\nМова: ").append(it) }
                                append("\n\nВерсія: ").append(plugin.version)
                            })
                            .setPositiveButton("Зрозуміло", null)
                            .show()
                    }
                    .setNegativeButton("Закрити", null)
                    .show()
            } catch (error: Exception) {
                status.text = "КІНО · CLOUDSTREAM"
                toast(error.message ?: "Не вдалося завантажити каталог")
            }
        }
    }

    private fun showLibraryTools() {
        val dialog = AlertDialog.Builder(this).create()
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(16))
            background = rounded(0xFF171126.toInt(), 24)
        }
        panel.addView(TextView(this).apply {
            text = "Інструменти Streamio"
            textSize = 21f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            setPadding(dp(2), dp(2), 0, dp(5))
        })
        panel.addView(note("Твоя бібліотека та налаштування відтворення."))
        fun tool(symbol: String, title: String, subtitle: String, action: () -> Unit) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(13), dp(11), dp(13), dp(11))
                background = rounded(0xFF241A39.toInt(), 16)
                isClickable = true
                isFocusable = true
                setOnClickListener { dialog.dismiss(); action() }
            }
            row.addView(TextView(this).apply {
                text = symbol
                textSize = 20f
                gravity = Gravity.CENTER
                setTextColor(0xFFE0D2FF.toInt())
                background = rounded(0xFF44306B.toInt(), 13)
            }, LinearLayout.LayoutParams(dp(42), dp(42)).apply { rightMargin = dp(12) })
            val labels = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            labels.addView(TextView(this).apply {
                text = title; textSize = 14f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE)
            })
            labels.addView(TextView(this).apply {
                text = subtitle; textSize = 11f; setTextColor(0xFFB9ACD5.toInt()); setPadding(0, dp(3), 0, 0)
            })
            row.addView(labels, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(TextView(this).apply {
                text = "›"; textSize = 23f; setTextColor(0xFFBFA8FF.toInt())
            })
            panel.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        }
        tool("◷", "Історія перегляду", "Продовжити нещодавнє відео") { showSavedVideos(false) }
        tool("♡", "Обране", "Збережені відео") { showSavedVideos(true) }
        tool("↓", "Завантажені офлайн", "Файли на цьому пристрої") { showDownloadedVideos() }
        tool("▤", "Пам’ять і кеш", "Керування сховищем Telegram") { showStorageSettings() }
        tool("⇄", "Змінити акаунт", "Перепідключити Telegram") { switchTelegramAccount() }
        panel.addView(TextView(this).apply {
            text = "ЗАКРИТИ"
            gravity = Gravity.CENTER
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(0xFFCAB2FF.toInt())
            setPadding(0, dp(12), 0, dp(4))
            setOnClickListener { dialog.dismiss() }
        })
        dialog.setView(panel)
        dialog.show()
    }

    private fun switchTelegramAccount() {
        AlertDialog.Builder(this)
            .setTitle("Змінити Telegram-акаунт?")
            .setMessage("Поточний акаунт буде відключено на цьому пристрої. Потім можна увійти за номером іншого акаунта. Це поки не паралельне зберігання кількох акаунтів.")
            .setNegativeButton("Скасувати", null)
            .setPositiveButton("Вийти й змінити") { _, _ ->
                val client = td
                if (client == null) {
                    getSharedPreferences("telegram", MODE_PRIVATE).edit()
                        .putBoolean("telegram_authorized", false).apply()
                    recreate()
                    return@setPositiveButton
                }
                status.text = "Відключаю Telegram-акаунт…"
                lifecycleScope.launch {
                    try {
                        client.send(TdApi.LogOut())
                        delay(1200)
                        getSharedPreferences("telegram", MODE_PRIVATE).edit()
                            .putBoolean("telegram_authorized", false).apply()
                        TdStreamAccess.detach(client)
                        TelegramSession.ready = false
                        TelegramSession.cachedChats = null
                        TelegramSession.client = null
                        td = null
                        cachedChats = emptyList()
                        hasCachedChats = false
                        authStepKey = ""
                        recreate()
                    } catch (e: Exception) {
                        status.text = "Не вдалося відключити акаунт"
                        toast(e.message ?: "Помилка виходу з Telegram")
                    }
                }
            }
            .show()
    }

    private fun backToChats() {
        chatHistoryJob?.cancel()
        chatHistoryJob = null
        if (hasCachedChats) showChats(cachedChats) else loadChats()
    }

    private fun isChatPinned(chat: TdApi.Chat): Boolean =
        getSharedPreferences("chat_pins", MODE_PRIVATE).getStringSet("pinned", emptySet())?.contains(chat.id.toString()) == true

    private suspend fun awaitDownloadedFile(fileId: Int, timeoutMillis: Long = 30_000L): TdApi.File? {
        val client = td ?: return null
        val deadline = android.os.SystemClock.elapsedRealtime() + timeoutMillis
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            val file = client.send(TdApi.GetFile(fileId))
            val local = file.local
            val path = local?.path
            if (local?.isDownloadingCompleted == true && !path.isNullOrBlank() &&
                withContext(Dispatchers.IO) { java.io.File(path).isFile }) return file
            if (local?.isDownloadingActive != true && local?.isDownloadingCompleted != true) {
                client.send(TdApi.DownloadFile(fileId, 1, 0, 0, true))
            }
            delay(300)
        }
        return null
    }

    private fun loadChatAvatar(chat: TdApi.Chat, target: ImageView) {
        val photo = chat.photo?.small ?: return
        lifecycleScope.launch {
            try {
                td?.send(TdApi.DownloadFile(photo.id, 1, 0, 0, true)) ?: return@launch
                val file = awaitDownloadedFile(photo.id) ?: return@launch
                val path = file.local?.path?.takeIf { it.isNotBlank() } ?: return@launch
                val bitmap = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(path) }
                if (bitmap != null && !isFinishing && target.isAttachedToWindow) {
                    target.setImageBitmap(bitmap)
                    target.visibility = View.VISIBLE
                }
            } catch (_: Exception) { }
        }
    }

    private fun showStorageSettings() {
        showingSubPage = true
        body.removeAllViews()
        body.addView(button("←  ДО ВСІХ ЧАТІВ") { backToChats() })
        body.addView(TextView(this).apply {
            text = "Пам’ять і кеш"
            textSize = 25f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            setPadding(dp(2), dp(12), dp(2), dp(6))
        })
        body.addView(note("Керування кешем Telegram через TDLib. Очищення видаляє локальні копії медіафайлів, але не чати, не акаунт і не сесію входу."))

        val usage = TextView(this).apply {
            text = "Завантажую статистику сховища…"
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(0xFFC4A4FF.toInt())
            setPadding(dp(4), dp(10), dp(4), dp(18))
        }
        body.addView(usage)

        fun refreshUsage() {
            val client = td
            if (client == null) {
                usage.text = "Telegram не підключений"
                return
            }
            lifecycleScope.launch {
                try {
                    val stats = client.send(TdApi.GetStorageStatistics(0))
                    withContext(Dispatchers.Main) {
                        usage.text = "Зайнято: ${formatBytes(stats.size)}\nФайлів у кеші: ${stats.count}"
                    }
                } catch (e: Exception) {
                    withContext(Dispatchers.Main) {
                        usage.text = "Не вдалося отримати статистику: ${e.message ?: "помилка TDLib"}"
                    }
                }
            }
        }

        body.addView(button("ОЧИСТИТИ КЕШ ПОВНІСТЮ") {
            AlertDialog.Builder(this)
                .setTitle("Очистити кеш Telegram?")
                .setMessage("Буде видалено доступні для очищення локальні копії медіафайлів. Чати, обране, історія перегляду та авторизація залишаться.")
                .setNegativeButton("Скасувати", null)
                .setPositiveButton("Очистити") { _, _ ->
                    val client = td ?: run {
                        toast("Telegram не підключений")
                        return@setPositiveButton
                    }
                    usage.text = "Очищаю кеш…"
                    lifecycleScope.launch {
                        try {
                            client.send(TdApi.OptimizeStorage(
                                0L, 0, 0, 0,
                                emptyArray<TdApi.FileType>(),
                                longArrayOf(), longArrayOf(),
                                false, 0
                            ))
                            refreshUsage()
                            toast("Очищення кешу завершено")
                        } catch (e: Exception) {
                            usage.text = "Помилка очищення: ${e.message ?: "TDLib"}"
                            toast("Не вдалося очистити кеш")
                        }
                    }
                }
                .show()
        })
        body.addView(note("Можна також зменшити кеш до вибраного обсягу. TDLib видалить старі локальні файли, наскільки це можливо."))
        body.addView(button("ЗМЕНШИТИ ДО 500 МБ") { optimizeCacheTo(500L * 1024L * 1024L, usage) })
        body.addView(button("ЗМЕНШИТИ ДО 1 ГБ") { optimizeCacheTo(1024L * 1024L * 1024L, usage) })
        body.addView(button("ЗМЕНШИТИ ДО 2 ГБ") { optimizeCacheTo(2L * 1024L * 1024L * 1024L, usage) })
        body.addView(button("ОНОВИТИ СТАТИСТИКУ") { refreshUsage() })
        body.addView(note("Важливо: Telegram може повторно завантажити видалені файли під час наступного перегляду. Мініатюри та деякі службові дані можуть залишитися."))
        refreshUsage()
    }

    private fun optimizeCacheTo(maxBytes: Long, usage: TextView) {
        val client = td ?: run {
            toast("Telegram не підключений")
            return
        }
        usage.text = "Оптимізую кеш…"
        lifecycleScope.launch {
            try {
                client.send(TdApi.OptimizeStorage(
                    maxBytes, -1, -1, -1,
                    emptyArray<TdApi.FileType>(),
                    longArrayOf(), longArrayOf(),
                    false, 0
                ))
                val stats = client.send(TdApi.GetStorageStatistics(0))
                usage.text = "Зайнято: ${formatBytes(stats.size)}\nФайлів у кеші: ${stats.count}"
                toast("Оптимізацію кешу завершено")
            } catch (e: Exception) {
                usage.text = "Помилка оптимізації: ${e.message ?: "TDLib"}"
                toast("Не вдалося оптимізувати кеш")
            }
        }
    }

    private fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return "0 Б"
        val units = arrayOf("Б", "КБ", "МБ", "ГБ", "ТБ")
        var value = bytes.toDouble()
        var unit = 0
        while (value >= 1024.0 && unit < units.lastIndex) {
            value /= 1024.0
            unit++
        }
        return String.format(Locale.getDefault(), "%.1f %s", value, units[unit])
    }


    private fun showDownloadedVideos() {
        showingSubPage = true
        body.removeAllViews()
        body.addView(button("←  ДО ВСІХ ЧАТІВ") { backToChats() })
        body.addView(TextView(this).apply {
            text = "Завантажені"
            textSize = 25f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            setPadding(dp(3), dp(12), dp(3), dp(6))
        })
        val entries = LocalVideoLibrary.downloads(this)
        body.addView(note("Відео збережені у пам’яті Streamio та доступні без інтернету. Займають місце у сховищі застосунку."))
        entries.forEach { entry ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(13), dp(14), dp(13))
                background = rounded(0xFF1E1633.toInt(), 14)
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(9) }
            }
            card.addView(TextView(this).apply {
                text = entry.title
                textSize = 15f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.WHITE)
                maxLines = 2
            })
            card.addView(TextView(this).apply {
                text = "${entry.chat}  ·  ОФЛАЙН"
                textSize = 11f
                setTextColor(0xFFB9ACD5.toInt())
                setPadding(0, dp(5), 0, 0)
            })
            card.setOnClickListener {
                val file = java.io.File(entry.path)
                if (!file.isFile) {
                    toast("Файл не знайдено. Завантаж його повторно.")
                    return@setOnClickListener
                }
                startActivity(android.content.Intent(this, FullscreenPlayerActivity::class.java).apply {
                    data = android.net.Uri.fromFile(file)
                    putExtra("video_title", entry.title)
                    putExtra("chat_title", entry.chat)
                })
            }
            card.setOnLongClickListener {
                AlertDialog.Builder(this).setTitle(entry.title)
                    .setMessage("Видалити завантажений файл із пристрою?")
                    .setNegativeButton("Скасувати", null)
                    .setPositiveButton("Видалити") { _, _ ->
                        java.io.File(entry.path).delete()
                        showDownloadedVideos()
                        toast("Файл видалено")
                    }.show()
                true
            }
            body.addView(card)
        }
        if (entries.isEmpty()) body.addView(note("Тут поки немає завантажених відео. Відкрий відео з Telegram і натисни ⋮ → «Завантажити відео»."))
    }

    private fun showSavedVideos(favorites: Boolean) {
        showingSubPage = true
        val entries = LocalVideoLibrary.entries(this, favorites)
        body.removeAllViews()
        body.addView(button("←  ДО ВСІХ ЧАТІВ") { backToChats() })
        body.addView(TextView(this).apply {
            text = if (favorites) "Обране" else "Історія перегляду"
            textSize = 24f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            setPadding(dp(3), dp(12), dp(3), dp(6))
        })
        body.addView(note(if (favorites) "Збережені відео доступні локально на цьому телефоні." else "Останні переглянуті відео. Позиція відтворення зберігається автоматично."))
        entries.forEach { entry ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(13), dp(14), dp(13))
                background = rounded(0xFF1E1633.toInt(), 14)
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) }
            }
            card.addView(TextView(this).apply {
                text = entry.title
                textSize = 15f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.WHITE)
                maxLines = 2
            })
            card.addView(TextView(this).apply {
                text = entry.chat
                textSize = 11f
                setTextColor(0xFFB9ACD5.toInt())
                setPadding(0, dp(5), 0, 0)
            })
            card.setOnClickListener {
                if (entry.uri.startsWith("$APP_STRING_RESUME_WATCHING://")) {
                    startActivity(android.content.Intent(this, MainActivity::class.java).apply {
                        action = android.content.Intent.ACTION_VIEW
                        data = android.net.Uri.parse(entry.uri)
                    })
                } else {
                    startActivity(android.content.Intent(this, FullscreenPlayerActivity::class.java).apply {
                        data = android.net.Uri.parse(entry.uri)
                        putExtra("video_title", entry.title)
                        putExtra("chat_title", entry.chat)
                    })
                }
            }
            if (favorites) card.setOnLongClickListener {
                LocalVideoLibrary.toggleFavorite(this, entry.uri, entry.title, entry.chat)
                showSavedVideos(true)
                toast("Видалено з обраного")
                true
            }
            body.addView(card)
        }
        if (entries.isEmpty()) body.addView(note(if (favorites) "Обраних відео поки немає. Додай відео в обране з меню плеєра." else "Історія з’явиться після перегляду відео."))
    }

    private fun durationText(seconds: Int): String = String.format(Locale.US, "%d:%02d", seconds / 60, seconds % 60)

    private fun runTd(block: suspend () -> Unit): Job {
        return lifecycleScope.launch {
            try { block() } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                status.text = "Telegram: ${e.message ?: "помилка"}"
                toast(e.message ?: "Помилка Telegram")
            }
        }
    }

    private fun field(hintText: String, value: String = "") = android.widget.EditText(this).apply {
        hint = hintText; setText(value); setTextColor(Color.WHITE); setHintTextColor(0xFF9B8BB8.toInt())
        textSize = 15f; setPadding(dp(14), dp(12), dp(14), dp(12))
        background = rounded(0xFF211735.toInt(), 12)
        layoutParams = LinearLayout.LayoutParams(-1, dp(54)).apply { bottomMargin = dp(12) }
    }
    private fun button(value: String, click: () -> Unit) = TextView(this).apply {
        text = value; textSize = 14f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE)
        gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), dp(14), dp(16), dp(14))
        background = rounded(0xFF392653.toInt(), 13)
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(9) }
        setOnClickListener { click() }
    }
    private fun note(value: String) = TextView(this).apply {
        text = value; textSize = 12f; setTextColor(0xFFB9ACD5.toInt()); setPadding(dp(4), dp(8), dp(4), dp(14))
    }
    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(radius).toFloat() }
    private fun toast(value: String) = Toast.makeText(this, value, Toast.LENGTH_LONG).show()
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}
