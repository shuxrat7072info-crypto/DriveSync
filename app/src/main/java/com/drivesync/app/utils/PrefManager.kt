package com.drivesync.app.utils

import android.content.Context
import android.content.SharedPreferences

class PrefManager(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    companion object {
        private const val PREF_NAME = "DriveSyncPrefs"
        private const val KEY_BOT_TOKEN = "bot_token"
        private const val KEY_CHAT_ID = "chat_id"
        private const val KEY_ENABLE_TOPICS = "enable_topics"
        private const val KEY_SILENT_MODE = "silent_mode"
        private const val KEY_FILTER_START_DATE = "filter_start_date_millis"
        private const val KEY_FILTER_DATE_STR = "filter_date_str"
        private const val KEY_DRIVE_URL = "drive_url"
        private const val KEY_FOLDER_URI = "folder_uri"
        private const val KEY_INTERVAL = "interval_minutes"
        private const val KEY_SERVICE_RUNNING = "is_service_running"
        private const val KEY_SYNCED_FILES = "synced_files_set"
        private const val KEY_TG_PARTIAL = "synced_tg_partial_set"
        private const val KEY_DRIVE_PARTIAL = "synced_drive_partial_set"
        private const val KEY_LAST_SYNC = "last_sync_time"
        private const val KEY_APP_LOCK_HASH = "app_lock_hash"
        private const val KEY_RECOVERY_CHAT_ID = "recovery_chat_id"
        private const val KEY_BIOMETRIC_ENABLED = "biometric_enabled"
        private const val PREFIX_TOPIC = "topic_date_"
    }

    var botToken: String
        get() {
            val raw = prefs.getString(KEY_BOT_TOKEN, "") ?: ""
            if (raw.isEmpty()) return ""
            if (!CryptoHelper.isEncrypted(raw)) {
                // Eski ochiq matnli tokenni avtomatik shifrlangan formatga o'tkazish
                val encrypted = CryptoHelper.encrypt(raw)
                prefs.edit().putString(KEY_BOT_TOKEN, encrypted).apply()
                return raw
            }
            return CryptoHelper.decrypt(raw)
        }
        set(value) {
            val clean = value.trim()
            val stored = if (clean.isEmpty()) "" else CryptoHelper.encrypt(clean)
            prefs.edit().putString(KEY_BOT_TOKEN, stored).apply()
        }

    var chatId: String
        get() = prefs.getString(KEY_CHAT_ID, "") ?: ""
        set(value) = prefs.edit().putString(KEY_CHAT_ID, value.trim()).apply()

    var enableTopics: Boolean
        get() = prefs.getBoolean(KEY_ENABLE_TOPICS, false)
        set(value) = prefs.edit().putBoolean(KEY_ENABLE_TOPICS, value).apply()

    var silentMode: Boolean
        get() = prefs.getBoolean(KEY_SILENT_MODE, true)
        set(value) = prefs.edit().putBoolean(KEY_SILENT_MODE, value).apply()

    var filterStartDateMillis: Long
        get() = prefs.getLong(KEY_FILTER_START_DATE, 0L)
        set(value) = prefs.edit().putLong(KEY_FILTER_START_DATE, value).apply()

    var filterStartDateStr: String
        get() = prefs.getString(KEY_FILTER_DATE_STR, "Barcha sanalar (cheklovsiz)") ?: "Barcha sanalar (cheklovsiz)"
        set(value) = prefs.edit().putString(KEY_FILTER_DATE_STR, value).apply()

    var driveUrl: String
        get() {
            val raw = prefs.getString(KEY_DRIVE_URL, "") ?: ""
            if (raw.isEmpty()) return ""
            if (!CryptoHelper.isEncrypted(raw)) {
                val encrypted = CryptoHelper.encrypt(raw)
                prefs.edit().putString(KEY_DRIVE_URL, encrypted).apply()
                return raw
            }
            return CryptoHelper.decrypt(raw)
        }
        set(value) {
            val clean = value.trim()
            val stored = if (clean.isEmpty()) "" else CryptoHelper.encrypt(clean)
            prefs.edit().putString(KEY_DRIVE_URL, stored).apply()
        }

    var folderUri: String
        get() = prefs.getString(KEY_FOLDER_URI, "") ?: ""
        set(value) = prefs.edit().putString(KEY_FOLDER_URI, value).apply()

    var intervalMinutes: Int
        get() = prefs.getInt(KEY_INTERVAL, 15)
        set(value) = prefs.edit().putInt(KEY_INTERVAL, value).apply()

    var isServiceRunning: Boolean
        get() = prefs.getBoolean(KEY_SERVICE_RUNNING, false)
        set(value) = prefs.edit().putBoolean(KEY_SERVICE_RUNNING, value).apply()

    var lastSyncTime: String
        get() = prefs.getString(KEY_LAST_SYNC, "Hali sinxronizatsiya qilinmagan") ?: ""
        set(value) = prefs.edit().putString(KEY_LAST_SYNC, value).apply()

    var appLockHash: String
        get() = prefs.getString(KEY_APP_LOCK_HASH, "") ?: ""
        set(value) = prefs.edit().putString(KEY_APP_LOCK_HASH, value).apply()

    var recoveryChatId: String
        get() {
            val raw = prefs.getString(KEY_RECOVERY_CHAT_ID, "") ?: ""
            if (raw.isEmpty()) return ""
            return CryptoHelper.decrypt(raw)
        }
        set(value) {
            val clean = value.trim()
            val stored = if (clean.isEmpty()) "" else CryptoHelper.encrypt(clean)
            prefs.edit().putString(KEY_RECOVERY_CHAT_ID, stored).apply()
        }

    var biometricEnabled: Boolean
        get() = prefs.getBoolean(KEY_BIOMETRIC_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_BIOMETRIC_ENABLED, value).apply()

    fun isAppLockEnabled(): Boolean = appLockHash.isNotEmpty()

    @Synchronized
    fun getSyncedFiles(): Set<String> {
        return prefs.getStringSet(KEY_SYNCED_FILES, emptySet()) ?: emptySet()
    }

    @Synchronized
    fun isFileSynced(fileName: String, fileLength: Long): Boolean {
        val key = "${fileName}_$fileLength"
        return getSyncedFiles().contains(key)
    }

    @Synchronized
    fun isTgSynced(fileName: String, fileLength: Long): Boolean {
        val key = "${fileName}_$fileLength"
        if (getSyncedFiles().contains(key)) return true
        val tgPartial = prefs.getStringSet(KEY_TG_PARTIAL, emptySet()) ?: emptySet()
        return tgPartial.contains(key)
    }

    @Synchronized
    fun isDriveSynced(fileName: String, fileLength: Long): Boolean {
        val key = "${fileName}_$fileLength"
        if (getSyncedFiles().contains(key)) return true
        val drivePartial = prefs.getStringSet(KEY_DRIVE_PARTIAL, emptySet()) ?: emptySet()
        return drivePartial.contains(key)
    }

    @Synchronized
    fun markTgSynced(fileName: String, fileLength: Long) {
        val key = "${fileName}_$fileLength"
        val current = HashSet(prefs.getStringSet(KEY_TG_PARTIAL, emptySet()) ?: emptySet())
        current.add(key)
        prefs.edit().putStringSet(KEY_TG_PARTIAL, current).apply()
    }

    @Synchronized
    fun markDriveSynced(fileName: String, fileLength: Long) {
        val key = "${fileName}_$fileLength"
        val current = HashSet(prefs.getStringSet(KEY_DRIVE_PARTIAL, emptySet()) ?: emptySet())
        current.add(key)
        prefs.edit().putStringSet(KEY_DRIVE_PARTIAL, current).apply()
    }

    @Synchronized
    fun markFileSynced(fileName: String, fileLength: Long) {
        val key = "${fileName}_$fileLength"
        val current = HashSet(getSyncedFiles())
        current.add(key)

        val tgPartial = HashSet(prefs.getStringSet(KEY_TG_PARTIAL, emptySet()) ?: emptySet())
        val drivePartial = HashSet(prefs.getStringSet(KEY_DRIVE_PARTIAL, emptySet()) ?: emptySet())
        tgPartial.remove(key)
        drivePartial.remove(key)

        prefs.edit()
            .putStringSet(KEY_SYNCED_FILES, current)
            .putStringSet(KEY_TG_PARTIAL, tgPartial)
            .putStringSet(KEY_DRIVE_PARTIAL, drivePartial)
            .apply()
    }

    @Synchronized
    fun getTopicIdForDate(dateStr: String): Int {
        return prefs.getInt(PREFIX_TOPIC + dateStr, -1)
    }

    @Synchronized
    fun saveTopicIdForDate(dateStr: String, threadId: Int) {
        prefs.edit().putInt(PREFIX_TOPIC + dateStr, threadId).apply()
    }

    fun isTelegramConfigured(): Boolean {
        return botToken.isNotEmpty() && chatId.isNotEmpty()
    }

    fun isDriveConfigured(): Boolean {
        return driveUrl.isNotEmpty()
    }

    fun isConfigured(): Boolean {
        return folderUri.isNotEmpty() && (isTelegramConfigured() || isDriveConfigured())
    }
}
