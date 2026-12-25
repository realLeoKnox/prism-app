package app.prism.mail

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** Persistent settings: server base URL, username, session cookie, FCM token. */
class Prefs(context: Context) {
    private val sp: SharedPreferences =
        context.getSharedPreferences("prism", Context.MODE_PRIVATE)
    var server: String
        // Blank stored value (e.g. from an old install) falls back to the
        // embedded default so the login field is always prefilled.
        get() = sp.getString("server", DEFAULT_SERVER)?.takeIf { it.isNotBlank() }
            ?: DEFAULT_SERVER
        set(v) = sp.edit().putString("server", v.trim().trimEnd('/')).apply()
    var username: String
        get() = sp.getString("username", "") ?: ""
        set(v) = sp.edit().putString("username", v).apply()
    /** Raw value of the `prism_session` cookie (HttpOnly on the web; we store it ourselves). */
    var sessionCookie: String
        get() = sp.getString("prism_session", "") ?: ""
        set(v) = sp.edit().putString("prism_session", v).apply()
    var fcmToken: String
        get() = sp.getString("fcm_token", "") ?: ""
        set(v) = sp.edit().putString("fcm_token", v).apply()
    fun clearSession() = sp.edit().remove("prism_session").apply()
    companion object { val DEFAULT_SERVER: String get() = BuildConfig.DEFAULT_SERVER }
}

data class MailItem(
    val id: Long, val mailboxId: Long, val mailboxAddress: String, val folder: String,
    val sender: String, val recipient: String, val recipientAddress: String,
    val recipientDomain: String, val subject: String, val preview: String,
    val isRead: Boolean, val isStarred: Boolean, val hasAttachments: Boolean,
    val createdAt: String,
)

data class MailDetail(
    val item: MailItem, val bodyHtml: String, val bodyText: String,
    val attachments: List<String>,
)

data class RecipientNode(val address: String, val count: Int, val unread: Int)
data class DomainNode(
    val domain: String, val count: Int, val unread: Int,
    val recipients: List<RecipientNode>,
)

data class Mailbox(val id: Long, val address: String)

/** 接口路径集中处，改路径只改这里，不要在 UI 层写死。 */
object ApiPaths {
    const val BULK_READ = "/api/mails/bulk-read"
    const val BULK_DELETE = "/api/mails/bulk-delete"
    /** 单封操作：PATCH /api/mails/{id}（is_read/is_starred/folder）、DELETE /api/mails/{id}。 */
    const val MAILS = "/api/mails"
}

/**
 * 批量操作范围，与列表当前视图一致：文件夹 + 搜索词 + 收件域/收件地址筛选。
 * 后端定版 payload：folder/search/recipient_domain/recipient_address/
 * unread_only/mailbox_id/dry_run（本客户端只发前四项 + dry_run）。
 */
data class BulkScope(
    val folder: String,
    val search: String = "",
    val recipientDomain: String? = null,
    val recipientAddress: String? = null,
)

/** dry_run 预览结果：matchedCount 为影响封数，permanent 标明删除语义。 */
data class BulkPreview(val matchedCount: Int, val permanent: Boolean)

class ApiException(val code: Int, message: String) : Exception(message)

/**
 * REST client for prism-mail, matching backend/main.py + auth_portal.py:
 *  - POST /api/auth/login {username,password,remember} -> Set-Cookie: prism_session
 *  - GET  /api/mails?folder&limit&offset&search&recipient_domain&recipient_address&mailbox_id
 *  - GET  /api/recipient-domains -> {total, domains:[{domain,count,unread_count,recipients:[...]}]}
 *  - GET  /api/mails/{id} (mark_read honoured only with X-Requested-With: prismmail)
 *  - POST /api/mails {mailbox_id, recipient, subject, body_text, body_html}
 *  - PATCH /api/mails/{id} {is_read|is_starred|folder}（左滑已读/星标/撤销删除）
 *  - DELETE /api/mails/{id}（移入已删除，已在已删除则彻底删除）
 *  - POST /api/mails/bulk-read|bulk-delete {folder,search,recipient_domain,
 *    recipient_address,dry_run} -> {matched_count,permanent,...}（路径见 ApiPaths）
 *  - GET  /api/mailboxes/grouped -> {groups:[{mailboxes:[{id,address}]}]}
 *  - POST /api/devices/register {token, platform}  (not yet in backend; 404 tolerated)
 */
class Api(private val prefs: Prefs) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()
    private val jsonType = "application/json; charset=utf-8".toMediaType()

    private fun base(): String {
        val s = prefs.server.trim().trimEnd('/')
        require(s.toHttpUrlOrNull() != null) { "服务器地址无效：$s" }
        return s
    }

    private fun request(path: String): Request.Builder {
        val b = Request.Builder().url(base() + path)
            .header("X-Requested-With", "prismmail") // CSRF-safe header backend checks
            .header("Accept", "application/json")
        if (prefs.sessionCookie.isNotEmpty()) {
            b.header("Cookie", "prism_session=${prefs.sessionCookie}")
        }
        return b
    }

    private suspend fun exec(req: Request): Pair<Int, String> = withContext(Dispatchers.IO) {
        client.newCall(req).execute().use { resp ->
            // Capture/refresh session cookie on any response.
            for (h in resp.headers("Set-Cookie")) {
                val first = h.substringBefore(';').trim()
                if (first.startsWith("prism_session=")) {
                    val v = first.removePrefix("prism_session=")
                    if (v.isNotEmpty()) prefs.sessionCookie = v
                }
            }
            resp.code to (resp.body?.string() ?: "")
        }
    }

    private fun ensureOk(code: Int, body: String): JSONObject {
        if (code !in 200..299) {
            val detail = try {
                JSONObject(body).optString("detail").ifEmpty { body.take(200) }
            } catch (_: Exception) { body.take(200) }
            throw ApiException(code, "HTTP $code：$detail")
        }
        return if (body.isBlank()) JSONObject() else JSONObject(body)
    }

    suspend fun login(server: String, username: String, password: String) {
        prefs.server = server
        prefs.username = username
        prefs.clearSession()
        val payload = JSONObject()
            .put("username", username).put("password", password).put("remember", true)
        val (code, body) = exec(
            request("/api/auth/login").post(payload.toString().toRequestBody(jsonType)).build()
        )
        ensureOk(code, body)
        check(prefs.sessionCookie.isNotEmpty()) { "登录成功但未收到 prism_session cookie" }
    }

    suspend fun me(): JSONObject {
        val (code, body) = exec(request("/api/auth/me").get().build())
        return ensureOk(code, body)
    }

    suspend fun logout() {
        try { exec(request("/api/auth/logout").post("{}".toRequestBody(jsonType)).build()) }
        catch (_: Exception) { /* local logout regardless */ }
        prefs.clearSession()
    }

    /** Best-effort FCM token registration. Backend endpoint may not exist yet (404 ignored). */
    suspend fun registerDevice(token: String): Boolean {
        if (token.isEmpty() || prefs.sessionCookie.isEmpty()) return false
        return try {
            val payload = JSONObject().put("token", token).put("platform", "android")
            val (code, _) = exec(
                request("/api/devices/register").post(payload.toString().toRequestBody(jsonType)).build()
            )
            code in 200..299
        } catch (_: Exception) { false }
    }

    suspend fun recipientDomains(): List<DomainNode> {
        val (code, body) = exec(request("/api/recipient-domains").get().build())
        val arr = ensureOk(code, body).optJSONArray("domains") ?: JSONArray()
        return (0 until arr.length()).map { i ->
            val d = arr.getJSONObject(i)
            val recips = d.optJSONArray("recipients") ?: JSONArray()
            DomainNode(
                domain = d.optString("domain"), count = d.optInt("count"),
                unread = d.optInt("unread_count"),
                recipients = (0 until recips.length()).map { j ->
                    val r = recips.getJSONObject(j)
                    RecipientNode(r.optString("address"), r.optInt("count"), r.optInt("unread_count"))
                },
            )
        }
    }

    suspend fun mails(
        folder: String, limit: Int, offset: Int, search: String,
        recipientDomain: String?, recipientAddress: String?, mailboxId: Long?,
    ): Pair<Int, List<MailItem>> {
        val url = (base() + "/api/mails").toHttpUrlOrNull()!!.newBuilder()
            .addQueryParameter("folder", folder)
            .addQueryParameter("limit", limit.toString())
            .addQueryParameter("offset", offset.toString())
        if (search.isNotBlank()) url.addQueryParameter("search", search.trim())
        if (!recipientDomain.isNullOrBlank()) url.addQueryParameter("recipient_domain", recipientDomain)
        if (!recipientAddress.isNullOrBlank()) url.addQueryParameter("recipient_address", recipientAddress)
        if (mailboxId != null) url.addQueryParameter("mailbox_id", mailboxId.toString())
        val req = request("/api/mails").url(url.build()).get().build()
        val (code, body) = exec(req)
        val obj = ensureOk(code, body)
        val items = obj.optJSONArray("items") ?: JSONArray()
        return obj.optInt("total") to (0 until items.length()).map { parseItem(items.getJSONObject(it)) }
    }

    suspend fun mailDetail(id: Long): MailDetail {
        val (code, body) = exec(request("/api/mails/$id").get().build())
        val o = ensureOk(code, body)
        val atts = o.optJSONArray("attachments") ?: JSONArray()
        val names = (0 until atts.length()).map { i ->
            val a = atts.optJSONObject(i)
            if (a == null) atts.optString(i)
            else listOf(a.optString("name"), a.optString("size")).filter { it.isNotEmpty() }
                .joinToString(" · ")
        }.filter { it.isNotEmpty() }
        return MailDetail(
            item = parseItem(o), bodyHtml = o.optString("body_html"),
            bodyText = o.optString("body_text"), attachments = names,
        )
    }

    suspend fun mailboxes(): List<Mailbox> {
        val (code, body) = exec(request("/api/mailboxes/grouped").get().build())
        val root = ensureOk(code, body)
        val found = LinkedHashMap<Long, Mailbox>()
        fun walk(v: Any?) {
            when (v) {
                is JSONObject -> {
                    val id = v.optLong("id", -1)
                    val addr = v.optString("address")
                    // Mailbox objects carry prefix/domain_name; recipient nodes don't.
                    if (id > 0 && addr.contains("@") &&
                        (v.has("prefix") || v.has("domain_name") || v.has("domain_id"))
                    ) found[id] = Mailbox(id, addr)
                    val keys = v.keys(); while (keys.hasNext()) walk(v.opt(keys.next()))
                }
                is JSONArray -> for (i in 0 until v.length()) walk(v.opt(i))
            }
        }
        walk(root)
        return found.values.sortedBy { it.address }
    }

    suspend fun send(mailboxId: Long, recipient: String, subject: String, text: String) {
        val payload = JSONObject()
            .put("mailbox_id", mailboxId).put("recipient", recipient.trim())
            .put("subject", subject).put("body_text", text).put("body_html", "")
        val (code, body) = exec(
            request("/api/mails").post(payload.toString().toRequestBody(jsonType)).build()
        )
        ensureOk(code, body)
    }

    // ---------- 单封操作（左滑：已读 / 星标 / 删除 / 撤销删除） ----------

    private suspend fun patchMail(id: Long, payload: JSONObject) {
        val (code, body) = exec(
            request("${ApiPaths.MAILS}/$id")
                .patch(payload.toString().toRequestBody(jsonType)).build()
        )
        ensureOk(code, body)
    }

    suspend fun setRead(id: Long, read: Boolean) =
        patchMail(id, JSONObject().put("is_read", read))

    suspend fun setStarred(id: Long, starred: Boolean) =
        patchMail(id, JSONObject().put("is_starred", starred))

    /** 撤销删除：把已移入已删除的邮件移回原文件夹。 */
    suspend fun restoreMail(id: Long, folder: String) =
        patchMail(id, JSONObject().put("folder", folder))

    /** 删除：移入已删除；已在已删除中则后端彻底删除（不可撤销）。 */
    suspend fun deleteMail(id: Long) {
        val (code, body) = exec(request("${ApiPaths.MAILS}/$id").delete().build())
        ensureOk(code, body)
    }

    // ---------- 批量操作（一键已读 / 一键删除） ----------

    private fun bulkPayload(scope: BulkScope, dryRun: Boolean): JSONObject {
        val p = JSONObject().put("folder", scope.folder)
        if (scope.search.isNotBlank()) p.put("search", scope.search.trim())
        if (!scope.recipientDomain.isNullOrBlank()) {
            p.put("recipient_domain", scope.recipientDomain)
        }
        if (!scope.recipientAddress.isNullOrBlank()) {
            p.put("recipient_address", scope.recipientAddress)
        }
        if (dryRun) p.put("dry_run", true)
        return p
    }

    private suspend fun bulk(path: String, scope: BulkScope, dryRun: Boolean): JSONObject {
        val (code, body) = exec(
            request(path)
                .post(bulkPayload(scope, dryRun).toString().toRequestBody(jsonType)).build()
        )
        return ensureOk(code, body)
    }

    /**
     * 预览计数：同参数加 dry_run:true，响应 matched_count 即影响封数
     * （bulk-read 为范围内未读数，bulk-delete 为范围内总封数），
     * permanent 标明删除是移入已删除还是永久删除。无副作用。
     */
    suspend fun bulkPreview(read: Boolean, scope: BulkScope): BulkPreview {
        val o = bulk(if (read) ApiPaths.BULK_READ else ApiPaths.BULK_DELETE, scope, true)
        return BulkPreview(
            matchedCount = bulkCount(o, "matched_count"),
            permanent = o.optBoolean("permanent", scope.folder == "trash"),
        )
    }

    /** 一键已读（去掉 dry_run 执行），返回实际标为已读的封数。 */
    suspend fun bulkRead(scope: BulkScope): Int =
        bulkCount(bulk(ApiPaths.BULK_READ, scope, false), "updated_count")

    /** 一键删除（去掉 dry_run 执行），返回删除封数。 */
    suspend fun bulkDelete(scope: BulkScope): Int =
        bulkCount(bulk(ApiPaths.BULK_DELETE, scope, false), "deleted_count")

    private fun bulkCount(o: JSONObject, primary: String): Int =
        when {
            o.has(primary) -> o.optInt(primary)
            o.has("matched_count") -> o.optInt("matched_count")
            o.has("count") -> o.optInt("count")
            o.has("affected") -> o.optInt("affected")
            else -> o.optInt("total")
        }

    private fun parseItem(o: JSONObject) = MailItem(
        id = o.optLong("id"), mailboxId = o.optLong("mailbox_id"),
        mailboxAddress = o.optString("mailbox_address"), folder = o.optString("folder"),
        sender = o.optString("sender"), recipient = o.optString("recipient"),
        recipientAddress = o.optString("recipient_address"),
        recipientDomain = o.optString("recipient_domain"),
        subject = o.optString("subject"), preview = o.optString("preview"),
        isRead = o.optBoolean("is_read"), isStarred = o.optBoolean("is_starred"),
        hasAttachments = o.optBoolean("has_attachments"),
        createdAt = o.optString("created_at"),
    )
}
