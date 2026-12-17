package io.github.zangles.sendero.storage

import com.intellij.credentialStore.CredentialAttributes
import com.intellij.credentialStore.generateServiceName
import com.intellij.ide.passwordSafe.PasswordSafe
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import java.util.concurrent.ConcurrentHashMap

/**
 * Values of secret environment variables, in the IDE's password store (on Windows the Credential
 * Manager; on other systems the keychain or KeePass, as set in Settings > Appearance & Behavior >
 * System Settings > Passwords). Kept per project folder, environment and variable, on this machine only.
 *
 * Values are cached: variables are looked up on every keystroke (completion, undefined warnings)
 * and the password store may be slow.
 */
@Service(Service.Level.APP)
class SecretStore {

    /** Key -> value; [NONE] when the store has nothing for it. */
    private val cache = ConcurrentHashMap<String, String>()

    fun get(folder: String, environment: String, variable: String): String? {
        val key = key(folder, environment, variable)
        val value = cache.getOrPut(key) { passwordSafe().getPassword(attributes(key)) ?: NONE }
        return value.takeIf { it !== NONE }
    }

    /** Stores [value]; null or empty removes it. */
    fun set(folder: String, environment: String, variable: String, value: String?) {
        val key = key(folder, environment, variable)
        val stored = value?.takeIf { it.isNotEmpty() }
        val cached = cache[key]
        if (cached != null && (if (cached === NONE) stored == null else cached == stored)) return
        passwordSafe().setPassword(attributes(key), stored)
        cache[key] = stored ?: NONE
    }

    private fun key(folder: String, environment: String, variable: String) = "$folder/$environment/$variable"

    private fun attributes(key: String) = CredentialAttributes(generateServiceName("Sendero", key))

    // Not PasswordSafe.instance: a Kotlin companion, which can change between IDE builds.
    private fun passwordSafe(): PasswordSafe = ApplicationManager.getApplication().getService(PasswordSafe::class.java)

    companion object {
        /** Compared by identity: an empty string of our own, never a stored value. */
        @Suppress("StringOperationCanBeSimplified")
        private val NONE = String(CharArray(0))

        fun getInstance(): SecretStore = ApplicationManager.getApplication().getService(SecretStore::class.java)
    }
}
