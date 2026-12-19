package com.drivesync.app

import android.content.Context
import android.util.Base64
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/** Barcha sozlamalar va holat shu yerda saqlanadi. Maxfiy qiymatlar shifrlangan. */
class Store(ctx: Context) {
    private val p = ctx.applicationContext.getSharedPreferences("ovoz_store_v2", Context.MODE_PRIVATE)

    @Synchronized
    fun secret(key: String): String? = p.getString("s_$key", null)?.let { Crypto.decrypt(it) }

    @Synchronized
    fun setSecret(key: String, value: String) {
        val enc = Crypto.encrypt(value)
        if (enc.isNotEmpty()) {
            p.edit().putString("s_$key", enc).apply()
        }
    }

    @Synchronized
    fun removeSecret(key: String) {
        p.edit().remove("s_$key").apply()
    }

    var folder: String
        get() = p.getString("folder", "Recordings/Call") ?: "Recordings/Call"
        set(v) { p.edit().putString("folder", v).apply() }

    var startMillis: Long
        get() = p.getLong("start", 0L)
        set(v) { p.edit().putLong("start", v).apply() }

    var enabled: Boolean
        get() = p.getBoolean("enabled", false)
        set(v) { p.edit().putBoolean("enabled", v).apply() }

    var useTopics: Boolean
        get() = p.getBoolean("use_topics", true)
        set(v) { p.edit().putBoolean("use_topics", v).apply() }

    var callLogEnabled: Boolean
        get() = p.getBoolean("call_log_enabled", true)
        set(v) { p.edit().putBoolean("call_log_enabled", v).apply() }

    var analyticsEnabled: Boolean
        get() = p.getBoolean("analytics_enabled", true)
        set(v) { p.edit().putBoolean("analytics_enabled", v).apply() }

    var biometric: Boolean
        get() = p.getBoolean("biometric", true)
        set(v) { p.edit().putBoolean("biometric", v).apply() }

    var failCount: Int
        get() = p.getInt("fail", 0)
        set(v) { p.edit().putInt("fail", v).apply() }

    var lockUntil: Long
        get() = p.getLong("lock_until", 0L)
        set(v) { p.edit().putLong("lock_until", v).apply() }

    var lastScan: Long
        get() = p.getLong("last_scan", 0L)
        set(v) { p.edit().putLong("last_scan", v).apply() }

    var lastError: String
        get() = p.getString("last_error", "") ?: ""
        set(v) { p.edit().putString("last_error", v).apply() }

    var lastInfo: String
        get() = p.getString("last_info", "") ?: ""
        set(v) { p.edit().putString("last_info", v).apply() }

    var sentTotal: Int
        get() = p.getInt("sent_total", 0)
        set(v) { p.edit().putInt("sent_total", v).apply() }

    var sentCallsTotal: Int
        get() = p.getInt("sent_calls_total", 0)
        set(v) { p.edit().putInt("sent_calls_total", v).apply() }

    var lastCallInfo: String
        get() = p.getString("last_call_info", "") ?: ""
        set(v) { p.edit().putString("last_call_info", v).apply() }

    var lastCallError: String
        get() = p.getString("last_call_error", "") ?: ""
        set(v) { p.edit().putString("last_call_error", v).apply() }

    var sentGroup2Total: Int
        get() = p.getInt("sent_group2_total", 0)
        set(v) { p.edit().putInt("sent_group2_total", v).apply() }

    var lastGroup2Info: String
        get() = p.getString("last_group2_info", "") ?: ""
        set(v) { p.edit().putString("last_group2_info", v).apply() }

    var lastGroup2Error: String
        get() = p.getString("last_group2_error", "") ?: ""
        set(v) { p.edit().putString("last_group2_error", v).apply() }

    var lastDailyReport: String
        get() = p.getString("last_daily_report", "") ?: ""
        set(v) { p.edit().putString("last_daily_report", v).apply() }

    var lastWeeklyReport: String
        get() = p.getString("last_weekly_report", "") ?: ""
        set(v) { p.edit().putString("last_weekly_report", v).apply() }

    var lastMonthlyReport: String
        get() = p.getString("last_monthly_report", "") ?: ""
        set(v) { p.edit().putString("last_monthly_report", v).apply() }

    var lastAnalyticsInfo: String
        get() = p.getString("last_analytics_info", "") ?: ""
        set(v) { p.edit().putString("last_analytics_info", v).apply() }

    var lastAnalyticsError: String
        get() = p.getString("last_analytics_error", "") ?: ""
        set(v) { p.edit().putString("last_analytics_error", v).apply() }

    // ---- Parol (PBKDF2WithHmacSHA256) ----
    fun hasPassword(): Boolean = p.contains("pw_hash")

    fun setPassword(pw: String) {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        p.edit()
            .putString("pw_salt", Base64.encodeToString(salt, Base64.NO_WRAP))
            .putString("pw_hash", Base64.encodeToString(hash(pw, salt), Base64.NO_WRAP))
            .apply()
    }

    fun clearPassword() {
        p.edit().remove("pw_salt").remove("pw_hash").apply()
    }

    fun checkPassword(pw: String): Boolean {
        val s = p.getString("pw_salt", null) ?: return false
        val h = p.getString("pw_hash", null) ?: return false
        return try {
            val calc = hash(pw, Base64.decode(s, Base64.NO_WRAP))
            MessageDigest.isEqual(calc, Base64.decode(h, Base64.NO_WRAP))
        } catch (_: Exception) {
            false
        }
    }

    private fun hash(pw: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(pw.toCharArray(), salt, 100_000, 256)
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
    }

    // ---- Yuborilgan fayllar (Telegram va Drive alohida) ----
    @Synchronized
    fun loadSentTg(): MutableSet<String> = HashSet(p.getStringSet("sent_tg", emptySet()) ?: emptySet())

    @Synchronized
    fun saveSentTg(s: Set<String>) {
        p.edit().putStringSet("sent_tg", HashSet(s)).apply()
    }

    @Synchronized
    fun loadSentDrive(): MutableSet<String> = HashSet(p.getStringSet("sent_drive", emptySet()) ?: emptySet())

    @Synchronized
    fun saveSentDrive(s: Set<String>) {
        p.edit().putStringSet("sent_drive", HashSet(s)).apply()
    }

    // ---- Yuborilgan qo'ng'iroqlar jurnali ----
    @Synchronized
    fun loadSentCalls(): MutableSet<String> = HashSet(p.getStringSet("sent_calls", emptySet()) ?: emptySet())

    @Synchronized
    fun saveSentCalls(s: Set<String>) {
        p.edit().putStringSet("sent_calls", HashSet(s)).apply()
    }

    // ---- 2-guruhga (raqamlar bo'yicha) yuborilgan audiolar ----
    @Synchronized
    fun loadSentTg2(): MutableSet<String> = HashSet(p.getStringSet("sent_tg2", emptySet()) ?: emptySet())

    @Synchronized
    fun saveSentTg2(s: Set<String>) {
        p.edit().putStringSet("sent_tg2", HashSet(s)).apply()
    }

    // ---- Topic ID'lar ----
    @Synchronized
    fun topic(key: String): Long = p.getLong("t_$key", -1L)

    @Synchronized
    fun setTopic(key: String, id: Long) {
        p.edit().putLong("t_$key", id).apply()
    }

    @Synchronized
    fun removeTopic(key: String) {
        p.edit().remove("t_$key").apply()
    }
}
