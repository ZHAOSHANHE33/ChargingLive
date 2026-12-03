package com.fish.charging.core

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * 会话仓库：落盘 + 查询 + 充电器命名记忆。
 *
 * 为什么不用 Room：会话数据量很小（一次充电一条，一年也就几百条），
 * 而 Room 要引入 KSP 插件和 schema 目录，给编译链路多一个变数。
 * 这里用 SharedPreferences 存一段 JSON，`org.json` 是 Android 内置的，零额外依赖。
 */
class SessionRepository private constructor(context: Context) {

    private val sp = context.applicationContext
        .getSharedPreferences("charging_sessions", Context.MODE_PRIVATE)

    private val _sessions = MutableStateFlow(readSessions())
    val sessions: StateFlow<List<ChargeSession>> = _sessions.asStateFlow()

    /** 充电器命名记忆：chargerKey → 用户起的名字。 */
    private val names: JSONObject = readNames()

    fun find(id: Long): ChargeSession? = _sessions.value.firstOrNull { it.id == id }

    /**
     * 记忆里有没有这台充电器的名字；有就自动带上，用户只需要命名一次。
     */
    fun rememberedName(chargerKey: String): String? = names.optString(chargerKey, null)

    fun add(session: ChargeSession) {
        val merged = (listOf(session) + _sessions.value)
            .sortedByDescending { it.startMs }
            .take(MAX_SESSIONS)
        _sessions.value = merged
        persist()
    }

    /** 改名会同时写进记忆，之后同一套器材自动套用。 */
    fun rename(id: Long, name: String?) {
        val trimmed = name?.trim().orEmpty()
        val updated = _sessions.value.map {
            if (it.id == id) it.copy(label = trimmed.ifEmpty { null }) else it
        }
        _sessions.value = updated
        updated.firstOrNull { it.id == id }?.let { session ->
            if (trimmed.isEmpty()) {
                names.remove(session.chargerKey)
            } else {
                names.put(session.chargerKey, trimmed)
            }
            persistNames()
        }
        persist()
    }

    fun delete(id: Long) {
        _sessions.value = _sessions.value.filterNot { it.id == id }
        persist()
    }

    fun clear() {
        _sessions.value = emptyList()
        persist()
    }

    // ── 待汇报队列 ────────────────────────────────────────────────────────────

    /**
     * 标记"这条会话还没跟用户汇报过"。
     *
     * 存在的理由很实际：拔电那一刻进程很可能已经被 ColorOS 冻结，`postSummary`
     * 根本没机会执行，用户就永远看不到"这次充了多少"。所以先落盘一个 id，
     * 等下一次进程被唤醒（服务重启、打开 App、闹钟兜底）再补发。
     */
    fun markPendingReport(id: Long) {
        sp.edit().putLong(KEY_PENDING_REPORT, id).apply()
    }

    fun clearPendingReport() {
        sp.edit().remove(KEY_PENDING_REPORT).apply()
    }

    /** 取出待汇报的会话（不消费）。找不到对应记录就顺手清掉，避免一直挂着。 */
    fun pendingReport(): ChargeSession? {
        val id = sp.getLong(KEY_PENDING_REPORT, -1L)
        if (id < 0L) return null
        val session = find(id)
        if (session == null) clearPendingReport()
        return session
    }

    // ── 进行中会话的草稿 ──────────────────────────────────────────────────────

    /**
     * 把"还没结束的这一场"定期存一份。
     *
     * 为什么必须做：ColorOS 冻结进程时不会给 `onDestroy`，内存里的采样数据
     * 会连同进程一起消失，闹钟醒来也只剩空。之前那次"插了 5 分钟只记到 30 秒"
     * 就是丢在这里 —— 有草稿的话，最多只丢最后 60 秒。
     *
     * 草稿不写进历史列表，只占一个独立的 key，拔电时由正式记录接手。
     */
    fun saveDraft(session: ChargeSession) {
        runCatching { sp.edit().putString(KEY_DRAFT, session.toJson().toString()).apply() }
    }

    fun takeDraft(): ChargeSession? {
        val raw = sp.getString(KEY_DRAFT, null) ?: return null
        return runCatching { JSONObject(raw).toSession() }.getOrNull()
    }

    fun clearDraft() {
        sp.edit().remove(KEY_DRAFT).apply()
    }

    // ── 序列化 ────────────────────────────────────────────────────────────────

    private fun persist() {
        val array = JSONArray()
        _sessions.value.forEach { array.put(it.toJson()) }
        sp.edit().putString(KEY_SESSIONS, array.toString()).apply()
    }

    private fun persistNames() {
        val obj = JSONObject()
        names.keys().forEach { key -> obj.put(key, names.optString(key)) }
        sp.edit().putString(KEY_NAMES, obj.toString()).apply()
    }

    private fun readSessions(): List<ChargeSession> {
        val raw = sp.getString(KEY_SESSIONS, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList {
                for (i in 0 until array.length()) {
                    runCatching { array.getJSONObject(i).toSession() }.getOrNull()?.let(::add)
                }
            }.sortedByDescending { it.startMs }
        }.getOrDefault(emptyList())
    }

    private fun readNames(): JSONObject {
        val raw = sp.getString(KEY_NAMES, null) ?: return JSONObject()
        return runCatching { JSONObject(raw) }.getOrDefault(JSONObject())
    }

    private fun ChargeSession.toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("startMs", startMs)
        put("endMs", endMs)
        put("startSoc", startSoc)
        put("endSoc", endSoc)
        put("peakScreenOff", peakScreenOff)
        put("peakScreenOn", peakScreenOn)
        put("avgWatts", avgWatts)
        put("sampleCount", sampleCount)
        put("plugged", plugged)
        put("label", label ?: JSONObject.NULL)
        put("curve", JSONArray().also { arr -> curve.forEach { arr.put(it.toDouble()) } })
        put("curveTs", JSONArray().also { arr -> curveTs.forEach { arr.put(it.toDouble()) } })
        put("coveredMs", coveredMs)
        put("screenOffSamples", screenOffSamples)
        put("screenOnSamples", screenOnSamples)
    }

    private fun JSONObject.toSession(): ChargeSession = ChargeSession(
        id = getLong("id"),
        startMs = getLong("startMs"),
        endMs = getLong("endMs"),
        startSoc = getInt("startSoc"),
        endSoc = getInt("endSoc"),
        peakScreenOff = getDouble("peakScreenOff"),
        peakScreenOn = getDouble("peakScreenOn"),
        avgWatts = getDouble("avgWatts"),
        sampleCount = getInt("sampleCount"),
        plugged = getInt("plugged"),
        label = if (isNull("label")) null else optString("label").ifEmpty { null },
        // 老记录没有这两个字段，读到 0 正好表示"不知道"，界面会退化成不显示
        screenOffSamples = optInt("screenOffSamples", 0),
        screenOnSamples = optInt("screenOnSamples", 0),
        coveredMs = optLong("coveredMs", 0L),
        curveTs = optJSONArray("curveTs").let { arr ->
            if (arr == null) emptyList()
            else buildList { for (i in 0 until arr.length()) add(arr.getDouble(i).toFloat()) }
        },
        curve = optJSONArray("curve").let { arr ->
            if (arr == null) emptyList()
            else buildList { for (i in 0 until arr.length()) add(arr.getDouble(i).toFloat()) }
        },
    )

    companion object {
        private const val KEY_SESSIONS = "sessions"
        private const val KEY_NAMES = "charger_names"
        private const val KEY_PENDING_REPORT = "pending_report_id"
        private const val KEY_DRAFT = "active_draft"
        private const val MAX_SESSIONS = 200

        @Volatile
        private var instance: SessionRepository? = null

        fun get(context: Context): SessionRepository =
            instance ?: synchronized(this) {
                instance ?: SessionRepository(context.applicationContext).also { instance = it }
            }
    }
}
