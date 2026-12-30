package app.liverecorder.tiktok

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import android.webkit.CookieManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

/** [working] is false once TikTok has said the login no longer counts, or after logging out. */
data class Account(val name: String, val working: Boolean)

data class AccountState(val accounts: List<Account> = emptyList(), val activeName: String? = null) {
    val active: Account? get() = accounts.find { it.name == activeName && it.working }
}

/**
 * Remembers TikTok logins. Only the session cookies are kept, encrypted with a key that cannot leave
 * the phone. Passwords are typed into TikTok's own page and never pass through here.
 */
class Accounts(context: Context) {
    private val file = AtomicFile(File(context.filesDir, "accounts.bin"))
    private val cookies = LinkedHashMap<String, String>()
    private val _state = MutableStateFlow(AccountState())
    val state: StateFlow<AccountState> = _state

    init { load() }

    /** Uses this account, or no account when null. */
    suspend fun use(name: String?) {
        keepCurrentCookies()
        _state.value = _state.value.copy(activeName = name)
        putCookies(name?.let { cookies[it] })
        save()
    }

    /** Empties the browser so somebody new can log in. Call [use] or [add] afterwards. */
    suspend fun clearBrowser() {
        keepCurrentCookies()
        // From here the browser's cookies belong to whoever is logging in, not to the last account.
        _state.value = _state.value.copy(activeName = null)
        putCookies(null)
    }

    /** Puts the active account back in the browser if a crash left it out. */
    suspend fun restore() {
        val name = _state.value.active?.name ?: return
        if (!hasSession()) putCookies(cookies[name])
    }

    fun hasSession(): Boolean = sessionIn(browserCookies())

    fun add(name: String) {
        cookies[name] = browserCookies().orEmpty()
        val others = _state.value.accounts.filter { it.name != name }
        _state.value = AccountState(others + Account(name, true), name)
        CookieManager.getInstance().flush()
        save()
    }

    fun setWorking(account: Account, working: Boolean) {
        val s = _state.value
        if (s.accounts.find { it.name == account.name }?.working == working) return
        _state.value = s.copy(accounts = s.accounts.map { if (it.name == account.name) it.copy(working = working) else it })
        save()
    }

    /** Drops the session but keeps the name in the list, ready to log in again. */
    suspend fun logOut(name: String) {
        cookies.remove(name)
        val wasActive = _state.value.activeName == name
        _state.value = _state.value.let { s ->
            s.copy(accounts = s.accounts.map { if (it.name == name) it.copy(working = false) else it }, activeName = if (wasActive) null else s.activeName)
        }
        if (wasActive) putCookies(null)
        save()
    }

    suspend fun forget(name: String) {
        logOut(name)
        _state.value = _state.value.let { s -> s.copy(accounts = s.accounts.filter { it.name != name }) }
        save()
    }

    /** TikTok refreshes cookies as it goes, so take the newest before switching away. */
    private fun keepCurrentCookies() {
        val name = _state.value.active?.name ?: return
        browserCookies()?.takeIf(::sessionIn)?.let { cookies[name] = it }
    }

    private fun browserCookies(): String? = CookieManager.getInstance().getCookie(Page.HOME)

    private fun sessionIn(c: String?) = c.orEmpty().split(";").any { it.trim().startsWith("sessionid=") && it.substringAfter('=').isNotBlank() }

    private suspend fun putCookies(value: String?) {
        val cm = CookieManager.getInstance()
        suspendCoroutine { k -> cm.removeAllCookies { k.resume(Unit) } }
        value?.split(";")?.map { it.trim() }?.filter { it.contains('=') }?.forEach {
            val domain = if (it.startsWith("__Host-")) "" else "; Domain=.tiktok.com"
            cm.setCookie(Page.HOME, "$it$domain; Path=/; Secure; Max-Age=15552000")
        }
        cm.flush()
    }

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }

    private fun save() {
        val s = _state.value
        val json = JSONObject().put("active", s.activeName ?: JSONObject.NULL).put("accounts", JSONArray().apply {
            s.accounts.forEach { put(JSONObject().put("name", it.name).put("working", it.working).put("cookies", cookies[it.name].orEmpty())) }
        })
        try {
            val c = Cipher.getInstance(AES).apply { init(Cipher.ENCRYPT_MODE, key()) }
            val data = c.iv + c.doFinal(json.toString().toByteArray())
            val out = file.startWrite()
            try { out.write(data); file.finishWrite(out) } catch (e: Exception) { file.failWrite(out); throw e }
        } catch (_: Exception) {
            // Still usable until the app closes; the next change tries again.
        }
    }

    private fun load() {
        try {
            val b = file.readFully()
            val c = Cipher.getInstance(AES).apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, b, 0, 12)) }
            val o = JSONObject(c.doFinal(b, 12, b.size - 12).decodeToString())
            val list = o.getJSONArray("accounts")
            _state.value = AccountState(List(list.length()) { i ->
                val a = list.getJSONObject(i)
                cookies[a.getString("name")] = a.getString("cookies")
                Account(a.getString("name"), a.getBoolean("working"))
            }, if (o.isNull("active")) null else o.getString("active"))
        } catch (_: Exception) {
            // First run, or the key was wiped by the system: start with no accounts.
        }
    }

    private companion object { const val ALIAS = "accounts"; const val AES = "AES/GCM/NoPadding" }
}
