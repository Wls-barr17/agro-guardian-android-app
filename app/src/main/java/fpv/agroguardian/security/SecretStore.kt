package fpv.agroguardian.security

import android.content.Context
import java.io.File
import java.security.SecureRandom

/**
 * Keeps the two device secrets the app needs before it can open its database:
 *
 *  - the 256-bit SQLCipher key, created once at random;
 *  - the token of the current login session.
 *
 * Both are wrapped with [KeystoreCipher] and written to `noBackupFilesDir`, which Android never
 * includes in backups. The files hold ciphertext only.
 */
class SecretStore(context: Context) {
    private val dir = File(context.noBackupFilesDir, "secrets").apply { mkdirs() }
    private val cipher = KeystoreCipher("agro_guardian_master_v1")
    private val random = SecureRandom()

    /** Returns the database key, creating it on first use. */
    @Synchronized
    fun databaseKey(): ByteArray {
        read(DB_KEY_FILE)?.let { return it }
        val key = ByteArray(32).also(random::nextBytes)
        write(DB_KEY_FILE, key)
        return key
    }

    fun hasDatabaseKey(): Boolean = File(dir, DB_KEY_FILE).exists()

    fun saveSessionToken(token: ByteArray) = write(SESSION_FILE, token)

    fun sessionToken(): ByteArray? = runCatching { read(SESSION_FILE) }.getOrNull()

    fun clearSessionToken() {
        File(dir, SESSION_FILE).delete()
    }

    /**
     * Forgets every secret and the Keystore key. Called when the user resets the app's data,
     * or when the wrapped key can no longer be unwrapped (for example after a Keystore reset).
     */
    fun wipe() {
        dir.listFiles()?.forEach { it.delete() }
        runCatching { cipher.destroy() }
    }

    fun newRandomBytes(size: Int): ByteArray = ByteArray(size).also(random::nextBytes)

    private fun read(name: String): ByteArray? {
        val file = File(dir, name)
        if (!file.exists()) return null
        return cipher.decrypt(file.readBytes())
    }

    /** Writes through a temp file and a rename, so a crash can never leave a half-written secret. */
    private fun write(name: String, plain: ByteArray) {
        val temp = File(dir, "$name.tmp")
        temp.writeBytes(cipher.encrypt(plain))
        if (!temp.renameTo(File(dir, name))) {
            temp.delete()
            error("Could not store secret $name")
        }
    }

    private companion object {
        const val DB_KEY_FILE = "db.key"
        const val SESSION_FILE = "session.token"
    }
}
