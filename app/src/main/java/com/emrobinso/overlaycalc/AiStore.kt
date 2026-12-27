package com.emrobinso.overlaycalc

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

class AiData(
    val providers: List<Provider>,
    val provider: String,
    val roleplays: List<Roleplay>,
    val roleplay: String
)

/** Penyimpanan tab AI: satu dokumen JSON di SharedPreferences. */
class AiStore(ctx: Context) {
    private val sp = ctx.getSharedPreferences("ai_tab", Context.MODE_PRIVATE)

    fun load(): AiData {
        val fallback = AiData(AiCore.defaultProviders(), "Anthropic", listOf(Roleplay("Asisten", "asisten")), "Asisten")
        val raw = sp.getString("data", null) ?: return fallback
        return try {
            val o = JSONObject(raw)
            val ps = o.getJSONArray("providers")
            val rs = o.getJSONArray("roleplays")
            val saved = AiData(
                (0 until ps.length()).map { i ->
                    val p = ps.getJSONObject(i)
                    Provider(
                        p.getString("name"), p.optString("url"), p.optBoolean("builtIn"), p.optString("model"),
                        p.optString("key"), p.optInt("ctx", 8000), p.optInt("max", 1000), p.optInt("n", 20)
                    )
                },
                o.getString("provider"),
                (0 until rs.length()).map { i ->
                    val r = rs.getJSONObject(i)
                    val ms = r.optJSONArray("messages") ?: JSONArray()
                    Roleplay(
                        r.getString("name"), r.optString("role"), r.optString("system"), r.optString("docs"),
                        r.optString("memory"), r.optBoolean("rag"),
                        (0 until ms.length()).map {
                            val m = ms.getJSONObject(it)
                            ChatMessage(m.getBoolean("user"), m.getString("text"))
                        }
                    )
                },
                o.getString("roleplay")
            )
            // penyedia bawaan yang baru (mis. freellmapi) ditambahkan ke data dari versi lama
            val missing = AiCore.defaultProviders().filter { d -> saved.providers.none { AiCore.nameTaken(listOf(it.name), d.name) } }
            AiData(saved.providers + missing, saved.provider, saved.roleplays, saved.roleplay)
        } catch (e: Exception) {
            // simpan salinan data yang gagal dibaca supaya tidak hilang saat ditimpa
            sp.edit().putString("data_rusak", raw).apply()
            fallback
        }
    }

    fun save(d: AiData) {
        val ps = JSONArray()
        for (p in d.providers) ps.put(
            JSONObject().put("name", p.name).put("url", p.baseUrl).put("builtIn", p.builtIn).put("model", p.model)
                .put("key", p.apiKey).put("ctx", p.contextWindow).put("max", p.maxTokens).put("n", p.lastN)
        )
        val rs = JSONArray()
        for (r in d.roleplays) {
            val ms = JSONArray()
            for (m in r.messages) ms.put(JSONObject().put("user", m.fromUser).put("text", m.text))
            rs.put(
                JSONObject().put("name", r.name).put("role", r.role).put("system", r.system).put("docs", r.docs)
                    .put("memory", r.memory).put("rag", r.ragOn).put("messages", ms)
            )
        }
        val o = JSONObject().put("providers", ps).put("provider", d.provider)
            .put("roleplays", rs).put("roleplay", d.roleplay)
        sp.edit().putString("data", o.toString()).apply()
    }
}
