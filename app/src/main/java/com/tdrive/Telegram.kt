package com.tdrive

import android.content.Context
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.drinkless.tdlib.Client
import org.drinkless.tdlib.TdApi
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

enum class TgStep { LOADING, PHONE, CODE, PASSWORD, EMAIL, EMAIL_CODE, READY, UNSUPPORTED }

/** Signs in with the user's own Telegram account (TDLib) and moves files through it. */
object TgClient {
    private const val STORAGE_TITLE = "TDrive Storage"

    var step by mutableStateOf(TgStep.LOADING); private set
    var busy by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set
    var hint by mutableStateOf(""); private set
    var account by mutableStateOf(""); private set
    var storageReady by mutableStateOf(false); private set

    val configured get() = BuildConfig.TG_API_ID != 0 && BuildConfig.TG_API_HASH.isNotBlank()

    @Volatile private var client: Client? = null
    private lateinit var app: Context
    @Volatile private var ready = CountDownLatch(1)

    private class Sending { val done = CountDownLatch(1); @Volatile var messageId = 0L }
    private val sending = ConcurrentHashMap<String, Sending>()

    @Synchronized fun start(c: Context) {
        app = c.applicationContext
        if (client != null || !configured) return
        val created = Client.create({ onUpdate(it) }, null, null)
        client = created
        created.send(TdApi.SetLogVerbosityLevel(1)) { }
    }

    private fun onUpdate(u: TdApi.Object) {
        when (u) {
            is TdApi.UpdateAuthorizationState -> onAuth(u.authorizationState)
            is TdApi.UpdateMessageSendSucceeded -> sending.remove("${u.message.chatId}:${u.oldMessageId}")?.let { it.messageId = u.message.id; it.done.countDown() }
            is TdApi.UpdateMessageSendFailed -> sending.remove("${u.message.chatId}:${u.oldMessageId}")?.done?.countDown()
        }
    }

    private fun onAuth(s: TdApi.AuthorizationState) {
        busy = false; error = null
        when (s) {
            is TdApi.AuthorizationStateWaitTdlibParameters -> submit(TdApi.SetTdlibParameters().apply {
                databaseDirectory = File(app.filesDir, "tdlib").path
                filesDirectory = File(app.cacheDir, "tdlib").path
                databaseEncryptionKey = ByteArray(0)
                useFileDatabase = true; useChatInfoDatabase = true; useMessageDatabase = true
                apiId = BuildConfig.TG_API_ID; apiHash = BuildConfig.TG_API_HASH
                systemLanguageCode = "en"; deviceModel = Build.MODEL; systemVersion = Build.VERSION.RELEASE; applicationVersion = BuildConfig.VERSION_NAME
            })
            is TdApi.AuthorizationStateWaitPhoneNumber -> { signedIn(false); step = TgStep.PHONE }
            is TdApi.AuthorizationStateWaitCode -> step = TgStep.CODE
            is TdApi.AuthorizationStateWaitPassword -> { hint = s.passwordHint; step = TgStep.PASSWORD }
            is TdApi.AuthorizationStateWaitEmailAddress -> step = TgStep.EMAIL
            is TdApi.AuthorizationStateWaitEmailCode -> step = TgStep.EMAIL_CODE
            is TdApi.AuthorizationStateReady -> {
                signedIn(true); step = TgStep.READY; ready.countDown()
                // blocking requests are not allowed on TDLib's own thread
                Thread { loadAccount(); storageChat() }.start()
            }
            is TdApi.AuthorizationStateLoggingOut -> { signedIn(false); step = TgStep.LOADING }
            is TdApi.AuthorizationStateClosed -> {
                client = null; ready = CountDownLatch(1); step = TgStep.LOADING
                start(app)
            }
            else -> step = TgStep.UNSUPPORTED
        }
    }

    private fun signedIn(on: Boolean) {
        Prefs(app).sp.edit().putBoolean("tg_ok", on).apply()
        if (!on) { account = ""; storageReady = false }
    }

    // ---- sign-in steps (safe to call from the UI) ----
    private fun submit(f: TdApi.Function<TdApi.Ok>) {
        busy = true; error = null
        client?.send(f) { r -> if (r is TdApi.Error) { busy = false; error = readable(r) } }
    }

    private fun readable(e: TdApi.Error) = when {
        e.message.contains("PHONE_NUMBER_INVALID") -> "That phone number isn't valid. Include the country code, like +91."
        e.message.contains("PHONE_CODE_INVALID") -> "Wrong code. Check the message from Telegram."
        e.message.contains("PASSWORD_HASH_INVALID") -> "Wrong password."
        e.code == 429 -> "Too many attempts. ${e.message}"
        else -> e.message
    }

    fun sendPhone(phone: String) = submit(TdApi.SetAuthenticationPhoneNumber().apply { phoneNumber = phone })
    fun sendCode(value: String) = submit(TdApi.CheckAuthenticationCode().apply { code = value })
    fun sendPassword(value: String) = submit(TdApi.CheckAuthenticationPassword().apply { password = value })
    fun sendEmail(value: String) = submit(TdApi.SetAuthenticationEmailAddress().apply { emailAddress = value })
    fun sendEmailCode(value: String) = submit(TdApi.CheckAuthenticationEmailCode().apply { code = TdApi.EmailAddressAuthenticationCode(value) })
    fun logOut() = submit(TdApi.LogOut())

    // ---- blocking helpers: call from a background thread only ----
    private fun <T : TdApi.Object> ask(f: TdApi.Function<T>, seconds: Long = 60): TdApi.Object? {
        val cl = client ?: return null
        val latch = CountDownLatch(1); var out: TdApi.Object? = null
        cl.send(f) { out = it; latch.countDown() }
        latch.await(seconds, TimeUnit.SECONDS)
        return out?.takeIf { it !is TdApi.Error }
    }

    fun awaitReady(c: Context): Boolean {
        start(c)
        return client != null && ready.await(30, TimeUnit.SECONDS)
    }

    private fun loadAccount() {
        val me = ask(TdApi.GetMe()) as? TdApi.User ?: return
        account = listOf(me.firstName, me.lastName).filter { it.isNotBlank() }.joinToString(" ") + " · +" + me.phoneNumber
    }

    /** The private channel that holds the files. Reuses the saved or an existing one, else creates it. 0 on failure. */
    @Synchronized fun storageChat(): Long {
        val p = Prefs(app)
        // LoadChats returns an error once every chat is loaded
        var pages = 0
        while (pages++ < 20 && ask(TdApi.LoadChats(TdApi.ChatListMain(), 100)) != null) { }
        val saved = p.chat.toLongOrNull()
        if (saved != null && ask(TdApi.GetChat(saved)) != null && canStore(saved)) { storageReady = true; return saved }
        val found = (ask(TdApi.SearchChats(STORAGE_TITLE, 20)) as? TdApi.Chats)?.chatIds?.firstOrNull { canStore(it) }
        val id = found ?: (ask(TdApi.CreateNewSupergroupChat().apply {
            title = STORAGE_TITLE; isChannel = true; description = "Files backed up by TDrive. Do not delete."
        }) as? TdApi.Chat)?.id
        if (id == null) { error = "Couldn't create the storage channel. Check your connection and try again."; return 0L }
        p.chat = id.toString(); storageReady = true
        return id
    }

    /** Only a private channel created by this account is used, so files never land somewhere shared. */
    private fun canStore(chatId: Long): Boolean {
        val type = (ask(TdApi.GetChat(chatId)) as? TdApi.Chat)?.type as? TdApi.ChatTypeSupergroup ?: return false
        if (!type.isChannel) return false
        val group = ask(TdApi.GetSupergroup(type.supergroupId)) as? TdApi.Supergroup ?: return false
        return group.status is TdApi.ChatMemberStatusCreator && group.usernames == null
    }

    /** Sends one local file as a document and waits for Telegram to accept it. Returns "tg:chat:message". */
    fun sendFile(file: File): String? {
        val chat = storageChat()
        if (chat == 0L) return null
        val cl = client ?: return null
        val wait = Sending(); val accepted = CountDownLatch(1); var key: String? = null
        val request = TdApi.SendMessage().apply {
            chatId = chat
            inputMessageContent = TdApi.InputMessageDocument().apply {
                document = TdApi.InputFileLocal(file.path)
                disableContentTypeDetection = true
            }
        }
        cl.send(request) { r ->
            // registered on TDLib's thread, before the "send succeeded" update can arrive
            if (r is TdApi.Message) { key = "$chat:${r.id}"; sending["$chat:${r.id}"] = wait }
            accepted.countDown()
        }
        if (!accepted.await(60, TimeUnit.SECONDS)) return null
        val k = key ?: return null
        val finished = wait.done.await(6, TimeUnit.HOURS)
        sending.remove(k)
        return if (finished && wait.messageId != 0L) "tg:$chat:${wait.messageId}" else null
    }

    private fun document(ref: String): TdApi.Document? {
        val parts = ref.split(":")
        if (parts.size != 3) return null
        val chat = parts[1].toLongOrNull() ?: return null
        val message = parts[2].toLongOrNull() ?: return null
        val m = ask(TdApi.GetMessage(chat, message)) as? TdApi.Message ?: return null
        return (m.content as? TdApi.MessageDocument)?.document
    }

    private fun fetch(fileId: Int, seconds: Long): File? {
        val f = ask(TdApi.DownloadFile(fileId, 1, 0, 0, true), seconds) as? TdApi.File ?: return null
        return if (f.local.isDownloadingCompleted) File(f.local.path) else null
    }

    fun thumbnail(ref: String): String? = document(ref)?.thumbnail?.file?.let { fetch(it.id, 60)?.path }

    /** Downloads the file behind [ref], passes it to [use], then drops TDLib's cached copy. */
    fun download(ref: String, use: (File) -> Unit): Boolean {
        val id = document(ref)?.document?.id ?: return false
        val file = fetch(id, 6 * 3600) ?: return false
        use(file)
        ask(TdApi.DeleteFile(id))
        return true
    }
}
