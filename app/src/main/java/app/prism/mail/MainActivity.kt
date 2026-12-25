package app.prism.mail

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.os.Build
import android.os.Bundle
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

// ---------- Theme (prism violet, light + dark follow system) ----------
private val LightScheme = lightColorScheme(
    primary = Color(0xFF6C4BD8),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFE7DEFF),
    onPrimaryContainer = Color(0xFF2A1660),
    secondary = Color(0xFF5E5A72),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE4E0F2),
    onSecondaryContainer = Color(0xFF1C1A2B),
    background = Color(0xFFFBFAFD),
    onBackground = Color(0xFF1B1A24),
    surface = Color(0xFFFBFAFD),
    onSurface = Color(0xFF1B1A24),
    surfaceVariant = Color(0xFFEDEAF4),
    onSurfaceVariant = Color(0xFF5B576E),
    outline = Color(0xFF8B869E),
    outlineVariant = Color(0xFFD9D4E8),
)
private val DarkScheme = darkColorScheme(
    primary = Color(0xFFC9B8FF),
    onPrimary = Color(0xFF351E7A),
    primaryContainer = Color(0xFF4C348F),
    onPrimaryContainer = Color(0xFFE7DEFF),
    secondary = Color(0xFFC6C1DC),
    onSecondary = Color(0xFF302D42),
    secondaryContainer = Color(0xFF454159),
    onSecondaryContainer = Color(0xFFE4E0F2),
    background = Color(0xFF131218),
    onBackground = Color(0xFFE6E2F2),
    surface = Color(0xFF131218),
    onSurface = Color(0xFFE6E2F2),
    surfaceVariant = Color(0xFF2A2836),
    onSurfaceVariant = Color(0xFFB9B3CC),
    outline = Color(0xFF8B869E),
    outlineVariant = Color(0xFF403C52),
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            registerForActivityResult(ActivityResultContracts.RequestPermission()) {}
                .launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        val initialMailId = intent?.getStringExtra("mail_id")?.toLongOrNull()
        setContent {
            val dark = isSystemInDarkTheme()
            // Edge-to-edge: transparent bars, icon brightness follows theme.
            SideEffect {
                val style = if (dark) SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                            else SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
            }
            MaterialTheme(colorScheme = if (dark) DarkScheme else LightScheme) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    App(initialMailId)
                }
            }
        }
    }
}

private data class Filter(val domain: String? = null, val address: String? = null, val label: String = "全部邮件")
private val FOLDERS = listOf(
    "inbox" to "收件箱", "starred" to "星标", "sent" to "已发送",
    "drafts" to "草稿箱", "trash" to "已删除",
)
private const val PAGE = 30

private enum class BulkAction { READ, DELETE }

/** 一次批量操作的快照：点入口那一刻的范围，确认框与执行都用它，不随列表变化漂移。 */
private data class BulkRequest(
    val action: BulkAction,
    val scope: BulkScope,
    val scopeLabel: String,
)

// ---------- Formatting helpers ----------
/** "Name <addr@x>" -> ("Name", "addr@x"); bare address -> (addr, addr). */
private fun parseSender(raw: String): Pair<String, String> {
    val s = raw.trim()
    val m = Regex("""^(.*?)<([^>]+)>$""").find(s)
    if (m != null) {
        val name = m.groupValues[1].trim().trim('"', '\'')
        val addr = m.groupValues[2].trim()
        return (if (name.isNotEmpty()) name else addr) to addr
    }
    return s to s
}

private fun parseInstant(raw: String): Instant? = try {
    Instant.parse(raw)
} catch (_: Exception) {
    try { java.time.OffsetDateTime.parse(raw).toInstant() } catch (_: Exception) { null }
}

/** List date: today HH:mm, yesterday, MM-dd within year, else yyyy-MM-dd. */
private fun formatListDate(raw: String): String {
    val inst = parseInstant(raw) ?: return raw.take(10)
    val zone = ZoneId.systemDefault()
    val dt = inst.atZone(zone)
    val today = LocalDate.now(zone)
    val day = dt.toLocalDate()
    return when {
        day == today -> dt.format(DateTimeFormatter.ofPattern("HH:mm"))
        day == today.minusDays(1) -> "昨天"
        ChronoUnit.DAYS.between(day, today) in 2..6 ->
            listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")[day.dayOfWeek.value - 1]
        day.year == today.year -> dt.format(DateTimeFormatter.ofPattern("M月d日"))
        else -> dt.format(DateTimeFormatter.ofPattern("yyyy/MM/dd"))
    }
}

/** Detail date: yyyy-MM-dd HH:mm in local zone. */
private fun formatFullDate(raw: String): String {
    val inst = parseInstant(raw) ?: return raw
    return inst.atZone(ZoneId.systemDefault())
        .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
}

@Composable
private fun App(initialMailId: Long?) {
    val context = LocalContext.current
    val prefs = remember { Prefs(context) }
    val api = remember { Api(prefs) }
    var loggedIn by remember { mutableStateOf(prefs.sessionCookie.isNotEmpty()) }
    var checking by remember { mutableStateOf(loggedIn) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        if (loggedIn) {
            try { api.me(); PrismFcmService.fetchAndRegister(context) }
            catch (e: ApiException) { if (e.code == 401 || e.code == 403) { prefs.clearSession(); loggedIn = false } }
            catch (_: Exception) { /* offline: keep session, list will show error */ }
            checking = false
        }
    }
    when {
        checking -> Box(Modifier.fillMaxSize().systemBarsPadding(), Alignment.Center) {
            CircularProgressIndicator()
        }
        !loggedIn -> LoginScreen(prefs, api) {
            loggedIn = true; PrismFcmService.fetchAndRegister(context)
        }
        else -> MailScreen(prefs, api, initialMailId) {
            scope.launch { api.logout(); loggedIn = false }
        }
    }
}

@Composable
private fun LoginScreen(prefs: Prefs, api: Api, onDone: () -> Unit) {
    var server by remember { mutableStateOf(prefs.server) }
    var username by remember { mutableStateOf(prefs.username) }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    Column(
        Modifier.fillMaxSize().systemBarsPadding().imePadding()
            .padding(horizontal = 28.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.Center,
    ) {
        Text("PrismMail", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(4.dp))
        Text("登录你的 prism-mail 服务器", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(32.dp))
        OutlinedTextField(server, { server = it }, label = { Text("服务器地址") },
            singleLine = true, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(14.dp))
        OutlinedTextField(username, { username = it }, label = { Text("账号") },
            singleLine = true, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(14.dp))
        OutlinedTextField(password, { password = it }, label = { Text("密码") },
            singleLine = true, shape = RoundedCornerShape(14.dp),
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth())
        if (error.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            Text(error, color = MaterialTheme.colorScheme.error)
        }
        Spacer(Modifier.height(24.dp))
        Button(
            enabled = !busy && username.isNotBlank() && password.isNotEmpty(),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth().height(50.dp),
            onClick = {
                busy = true; error = ""
                scope.launch {
                    try { api.login(server, username.trim(), password); onDone() }
                    catch (e: Exception) { error = e.message ?: "登录失败" }
                    busy = false
                }
            },
        ) { Text(if (busy) "登录中…" else "登录") }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MailScreen(prefs: Prefs, api: Api, initialMailId: Long?, onLogout: () -> Unit) {
    val scope = rememberCoroutineScope()
    val drawer = rememberDrawerState(DrawerValue.Closed)
    var folder by remember { mutableStateOf("inbox") }
    var filter by remember { mutableStateOf(Filter()) }
    var search by remember { mutableStateOf("") }
    var appliedSearch by remember { mutableStateOf("") }
    var domains by remember { mutableStateOf<List<DomainNode>>(emptyList()) }
    var mails by remember { mutableStateOf<List<MailItem>>(emptyList()) }
    var total by remember { mutableStateOf(0) }
    var loading by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var detailId by remember { mutableStateOf(initialMailId) }
    var composing by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val snackbarHostState = remember { SnackbarHostState() }
    var menuOpen by remember { mutableStateOf(false) }
    var bulkRequest by remember { mutableStateOf<BulkRequest?>(null) }
    var bulkPreview by remember { mutableStateOf<BulkPreview?>(null) }
    var bulkBusy by remember { mutableStateOf(false) }
    var bulkError by remember { mutableStateOf("") }
    var showExit by remember { mutableStateOf(false) }
    var openSwipeId by remember { mutableStateOf<Long?>(null) }
    var pendingPermanentDelete by remember { mutableStateOf<MailItem?>(null) }

    suspend fun load(reset: Boolean) {
        if (loading) return
        loading = true; if (reset) refreshing = true
        try {
            val offset = if (reset) 0 else mails.size
            val (t, items) = api.mails(folder, PAGE, offset, appliedSearch,
                filter.domain, filter.address, null)
            total = t
            mails = if (reset) items else mails + items.filter { n -> mails.none { it.id == n.id } }
            error = ""
        } catch (e: Exception) { error = e.message ?: "加载失败" }
        loading = false; refreshing = false
    }
    suspend fun refreshDomains() {
        try { domains = api.recipientDomains() } catch (_: Exception) {}
    }
    suspend fun snack(msg: String) {
        snackbarHostState.showSnackbar(msg, duration = SnackbarDuration.Short)
    }
    LaunchedEffect(folder, filter, appliedSearch) { openSwipeId = null; load(true) }
    LaunchedEffect(Unit) { refreshDomains() }

    // ---------- 批量一键已读 / 一键删除 ----------
    fun requestBulk(action: BulkAction) {
        val bulkScope = BulkScope(folder, appliedSearch, filter.domain, filter.address)
        val parts = mutableListOf(FOLDERS.firstOrNull { it.first == folder }?.second ?: folder)
        if (filter.domain != null) parts += filter.label
        if (appliedSearch.isNotBlank()) parts += "搜索“$appliedSearch”"
        bulkRequest = BulkRequest(action, bulkScope, parts.joinToString(" · "))
    }
    // 确认框打开时同参数 dry_run 预览影响封数（无副作用）。
    LaunchedEffect(bulkRequest) {
        bulkPreview = null; bulkError = ""
        val req = bulkRequest ?: return@LaunchedEffect
        try { bulkPreview = api.bulkPreview(req.action == BulkAction.READ, req.scope) }
        catch (e: Exception) { bulkError = e.message ?: "统计失败" }
    }
    fun executeBulk() {
        val req = bulkRequest ?: return
        if (bulkBusy) return
        bulkBusy = true; bulkError = ""
        scope.launch {
            try {
                val n = if (req.action == BulkAction.READ) api.bulkRead(req.scope)
                        else api.bulkDelete(req.scope)
                bulkRequest = null
                load(true); refreshDomains()
                snack(if (req.action == BulkAction.READ) "已将 $n 封标为已读" else "已删除 $n 封")
            } catch (e: Exception) { bulkError = e.message ?: "操作失败" }
            bulkBusy = false
        }
    }

    // ---------- 左滑单封操作（乐观更新，失败回滚） ----------
    fun updateLocal(id: Long, transform: (MailItem) -> MailItem) {
        mails = mails.map { if (it.id == id) transform(it) else it }
    }
    fun removeLocal(id: Long) {
        if (mails.any { it.id == id }) { mails = mails.filter { it.id != id }; total = maxOf(0, total - 1) }
    }
    fun reinsertLocal(m: MailItem, index: Int) {
        if (mails.none { it.id == m.id }) {
            mails = mails.toMutableList().apply { add(index.coerceIn(0, size), m) }
            total += 1
        }
    }
    fun onSwipeRead(m: MailItem) {
        val target = !m.isRead
        openSwipeId = null
        updateLocal(m.id) { it.copy(isRead = target) }
        scope.launch {
            try { api.setRead(m.id, target); refreshDomains() }
            catch (e: Exception) {
                updateLocal(m.id) { it.copy(isRead = !target) }
                snack("操作失败：${e.message ?: ""}")
            }
        }
    }
    fun onSwipeStar(m: MailItem) {
        val target = !m.isStarred
        openSwipeId = null
        if (folder == "starred" && !target) {
            // 星标文件夹里取消星标后该封不再属于当前视图，移除并给撤销。
            val idx = mails.indexOfFirst { it.id == m.id }
            removeLocal(m.id)
            scope.launch {
                val job = async { runCatching { api.setStarred(m.id, false) } }
                val result = snackbarHostState.showSnackbar(
                    "已取消星标", actionLabel = "撤销", duration = SnackbarDuration.Long)
                val r = job.await()
                when {
                    r.isFailure -> {
                        reinsertLocal(m, idx)
                        snack("操作失败：${r.exceptionOrNull()?.message ?: ""}")
                    }
                    result == SnackbarResult.ActionPerformed -> try {
                        api.setStarred(m.id, true); load(true)
                    } catch (e: Exception) { snack("撤销失败：${e.message ?: ""}") }
                }
            }
        } else {
            updateLocal(m.id) { it.copy(isStarred = target) }
            scope.launch {
                try { api.setStarred(m.id, target) }
                catch (e: Exception) {
                    updateLocal(m.id) { it.copy(isStarred = !target) }
                    snack("操作失败：${e.message ?: ""}")
                }
            }
        }
    }
    fun onSwipeDelete(m: MailItem) {
        openSwipeId = null
        if (folder == "trash") {
            // 已删除里再删是彻底删除、不可撤销，先确认。
            pendingPermanentDelete = m
            return
        }
        val idx = mails.indexOfFirst { it.id == m.id }
        removeLocal(m.id)
        scope.launch {
            // 删除立即执行；撤销等删除落定后再 PATCH 回原文件夹，避免竞态。
            val job = async { runCatching { api.deleteMail(m.id) } }
            val result = snackbarHostState.showSnackbar(
                "已删除 1 封", actionLabel = "撤销", duration = SnackbarDuration.Long)
            val r = job.await()
            when {
                r.isFailure -> {
                    reinsertLocal(m, idx)
                    snack("删除失败：${r.exceptionOrNull()?.message ?: ""}")
                }
                result == SnackbarResult.ActionPerformed -> try {
                    val back = if (m.folder in listOf("inbox", "sent", "drafts", "trash"))
                        m.folder else "inbox"
                    api.restoreMail(m.id, back)
                    reinsertLocal(m, idx)
                } catch (e: Exception) {
                    snack("撤销失败：${e.message ?: ""}"); load(true)
                }
            }
            refreshDomains()
        }
    }
    fun confirmPermanentDelete() {
        val m = pendingPermanentDelete ?: return
        pendingPermanentDelete = null
        val idx = mails.indexOfFirst { it.id == m.id }
        removeLocal(m.id)
        scope.launch {
            try { api.deleteMail(m.id); snack("已彻底删除 1 封"); refreshDomains() }
            catch (e: Exception) {
                reinsertLocal(m, idx)
                snack("删除失败：${e.message ?: ""}")
            }
        }
    }
    val nearEnd by remember {
        derivedStateOf {
            val last = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            mails.isNotEmpty() && last >= mails.size - 5 && mails.size < total
        }
    }
    LaunchedEffect(nearEnd) { if (nearEnd) load(false) }

    if (detailId != null) {
        BackHandler { detailId = null; scope.launch { load(true) } }
        DetailScreen(api, detailId!!) { detailId = null; scope.launch { load(true) } }
        return
    }
    if (composing) {
        BackHandler { composing = false }
        ComposeScreen(api) { sent -> composing = false; if (sent) scope.launch { load(true) } }
        return
    }
    // Back closes the drawer first; on the root list it asks before exiting
    // (detail/compose returned above with their own handlers).
    BackHandler(enabled = drawer.isOpen) { scope.launch { drawer.close() } }
    val activity = LocalContext.current as? Activity
    BackHandler(enabled = !drawer.isOpen) { showExit = true }
    if (showExit) {
        AlertDialog(
            onDismissRequest = { showExit = false },
            title = { Text("退出 PrismMail？") },
            confirmButton = {
                TextButton(onClick = { showExit = false; activity?.finish() }) { Text("退出") }
            },
            dismissButton = {
                TextButton(onClick = { showExit = false }) { Text("取消") }
            },
        )
    }
    // 批量操作确认框：显示范围与影响封数。
    bulkRequest?.let { req ->
        AlertDialog(
            onDismissRequest = { if (!bulkBusy) bulkRequest = null },
            title = {
                Text(if (req.action == BulkAction.READ) "全部标为已读" else "全部删除")
            },
            text = {
                Column {
                    Text("范围：${req.scopeLabel}")
                    Spacer(Modifier.height(8.dp))
                    val preview = bulkPreview
                    when {
                        bulkError.isNotEmpty() ->
                            Text(bulkError, color = MaterialTheme.colorScheme.error)
                        preview == null -> Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("正在统计封数…")
                        }
                        preview.matchedCount == 0 -> Text(
                            if (req.action == BulkAction.READ) "范围内没有未读邮件。"
                            else "范围内没有邮件。")
                        req.action == BulkAction.READ ->
                            Text("范围内未读 ${preview.matchedCount} 封，将标为已读。")
                        preview.permanent ->
                            Text("范围内共 ${preview.matchedCount} 封，将永久删除，不可恢复。")
                        else ->
                            Text("范围内共 ${preview.matchedCount} 封，将移入已删除。")
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !bulkBusy && (bulkPreview?.matchedCount ?: 0) > 0,
                    onClick = { executeBulk() },
                ) {
                    Text(
                        if (bulkBusy) "处理中…"
                        else if (req.action == BulkAction.READ) "全部已读" else "全部删除",
                        color = if (req.action == BulkAction.DELETE)
                            MaterialTheme.colorScheme.error else Color.Unspecified,
                    )
                }
            },
            dismissButton = {
                TextButton(enabled = !bulkBusy, onClick = { bulkRequest = null }) {
                    Text("取消")
                }
            },
        )
    }
    // 已删除文件夹里左滑删除 = 彻底删除，先确认。
    pendingPermanentDelete?.let { m ->
        AlertDialog(
            onDismissRequest = { pendingPermanentDelete = null },
            title = { Text("彻底删除这封邮件？") },
            text = { Text("「${m.subject.ifEmpty { "(无主题)" }}」将彻底删除，不可恢复。") },
            confirmButton = {
                TextButton(onClick = { confirmPermanentDelete() }) {
                    Text("彻底删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingPermanentDelete = null }) { Text("取消") }
            },
        )
    }

    ModalNavigationDrawer(
        drawerState = drawer,
        drawerContent = {
            ModalDrawerSheet(
                Modifier.width(310.dp),
                drawerContainerColor = MaterialTheme.colorScheme.surface,
            ) {
                LazyColumn(
                    Modifier.fillMaxHeight(),
                    contentPadding = PaddingValues(
                        start = 14.dp, end = 14.dp,
                        top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 18.dp,
                        bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 18.dp,
                    ),
                ) {
                    item {
                        Text("PrismMail", style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(start = 12.dp))
                        Text(prefs.username + " @ " + prefs.server.removePrefix("https://"),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 12.dp, top = 2.dp))
                        Spacer(Modifier.height(22.dp))
                        Text("文件夹", style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 12.dp, bottom = 6.dp))
                    }
                    items(FOLDERS) { (id, name) ->
                        NavigationDrawerItem(
                            label = { Text(name) }, selected = folder == id,
                            shape = RoundedCornerShape(12.dp),
                            colors = NavigationDrawerItemDefaults.colors(
                                selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                selectedTextColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            ),
                            onClick = { folder = id; scope.launch { drawer.close() } })
                    }
                    item {
                        Spacer(Modifier.height(18.dp))
                        Text("按收件域分类", style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 12.dp, bottom = 6.dp))
                        NavigationDrawerItem(
                            label = { Text("全部邮件") }, selected = filter.domain == null,
                            shape = RoundedCornerShape(12.dp),
                            colors = NavigationDrawerItemDefaults.colors(
                                selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                selectedTextColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            ),
                            onClick = { filter = Filter(); scope.launch { drawer.close() } })
                    }
                    items(domains) { d ->
                        var expanded by remember(d.domain) { mutableStateOf(false) }
                        NavigationDrawerItem(
                            label = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(d.domain, maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f))
                                    if (d.unread > 0) UnreadBadge(d.unread)
                                    Text("  ${d.count}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            },
                            selected = filter.domain == d.domain && filter.address == null,
                            shape = RoundedCornerShape(12.dp),
                            colors = NavigationDrawerItemDefaults.colors(
                                selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                selectedTextColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            ),
                            onClick = {
                                filter = Filter(domain = d.domain, label = d.domain)
                                expanded = !expanded
                            },
                        )
                        if (expanded) {
                            d.recipients.forEach { r ->
                                NavigationDrawerItem(
                                    modifier = Modifier.padding(start = 18.dp),
                                    label = {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(r.address, maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                style = MaterialTheme.typography.bodySmall,
                                                modifier = Modifier.weight(1f))
                                            if (r.unread > 0) UnreadBadge(r.unread)
                                            Text("  ${r.count}",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    },
                                    selected = filter.address == r.address,
                                    shape = RoundedCornerShape(12.dp),
                                    colors = NavigationDrawerItemDefaults.colors(
                                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                        selectedTextColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                    ),
                                    onClick = {
                                        filter = Filter(d.domain, r.address, r.address)
                                        scope.launch { drawer.close() }
                                    },
                                )
                            }
                        }
                    }
                    item {
                        Spacer(Modifier.height(24.dp))
                        OutlinedButton(onClick = onLogout, shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()) {
                            Text("退出登录")
                        }
                    }
                }
            }
        },
    ) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            snackbarHost = {
                SnackbarHost(snackbarHostState, Modifier.navigationBarsPadding())
            },
            topBar = {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background,
                        titleContentColor = MaterialTheme.colorScheme.onBackground,
                    ),
                    title = {
                        Column {
                            Text(FOLDERS.firstOrNull { it.first == folder }?.second ?: folder,
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.SemiBold)
                            Text(filter.label, style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = { scope.launch { drawer.open() } }) {
                            Text("☰", fontSize = 20.sp)
                        }
                    },
                    actions = {
                        TextButton(onClick = { composing = true }) { Text("写信") }
                        Box {
                            IconButton(onClick = { menuOpen = true }) {
                                Text("⋮", fontSize = 20.sp)
                            }
                            DropdownMenu(menuOpen, onDismissRequest = { menuOpen = false }) {
                                DropdownMenuItem(
                                    text = {
                                        Text(if (appliedSearch.isNotBlank())
                                            "搜索结果一键已读" else "一键已读（当前范围）")
                                    },
                                    onClick = { menuOpen = false; requestBulk(BulkAction.READ) },
                                )
                                DropdownMenuItem(
                                    text = {
                                        Text(if (appliedSearch.isNotBlank())
                                            "搜索结果一键删除" else "一键删除（当前范围）")
                                    },
                                    onClick = { menuOpen = false; requestBulk(BulkAction.DELETE) },
                                )
                            }
                        }
                    },
                )
            },
        ) { pad ->
            Column(Modifier.padding(pad).fillMaxSize()) {
                Row(
                    Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextField(
                        search, { search = it },
                        placeholder = { Text("搜索邮件") },
                        singleLine = true,
                        shape = RoundedCornerShape(28.dp),
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent,
                            disabledIndicatorColor = Color.Transparent,
                        ),
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    FilledTonalButton(onClick = { appliedSearch = search },
                        shape = RoundedCornerShape(28.dp)) { Text("搜") }
                    if (appliedSearch.isNotEmpty()) {
                        TextButton(onClick = { search = ""; appliedSearch = "" }) { Text("清除") }
                    }
                }
                // 搜索状态下的关键词批量入口（范围含当前文件夹与域筛选）。
                if (appliedSearch.isNotBlank()) {
                    Row(
                        Modifier.padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("搜索“$appliedSearch”",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f))
                        TextButton(onClick = { requestBulk(BulkAction.READ) }) {
                            Text("一键已读")
                        }
                        TextButton(onClick = { requestBulk(BulkAction.DELETE) }) {
                            Text("一键删除", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
                if (error.isNotEmpty()) {
                    Text(error, color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
                }
                PullToRefreshBox(
                    isRefreshing = refreshing,
                    onRefresh = { scope.launch { load(true); refreshDomains() } },
                    modifier = Modifier.fillMaxSize(),
                ) {
                    LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                        items(mails, key = { it.id }) { m ->
                            SwipeMailRow(
                                m = m,
                                isOpen = openSwipeId == m.id,
                                onOpenChange = { open ->
                                    openSwipeId = when {
                                        open -> m.id
                                        openSwipeId == m.id -> null
                                        else -> openSwipeId
                                    }
                                },
                                onClick = {
                                    if (openSwipeId == m.id) openSwipeId = null
                                    else detailId = m.id
                                },
                                onRead = { onSwipeRead(m) },
                                onStar = { onSwipeStar(m) },
                                onDelete = { onSwipeDelete(m) },
                            )
                            HorizontalDivider(
                                Modifier.padding(start = 76.dp),
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                            )
                        }
                        item {
                            Box(
                                Modifier.fillMaxWidth()
                                    .navigationBarsPadding()
                                    .padding(20.dp),
                                Alignment.Center,
                            ) {
                                when {
                                    loading -> CircularProgressIndicator()
                                    mails.isEmpty() -> Text("没有邮件，下拉刷新试试",
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    mails.size >= total -> Text("共 $total 封，已全部加载",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    else -> TextButton(onClick = { scope.launch { load(false) } }) {
                                        Text("加载更多（${mails.size}/$total）")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun UnreadBadge(count: Int) {
    Box(
        Modifier.clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.primary)
            .padding(horizontal = 7.dp, vertical = 1.dp),
    ) {
        Text(if (count > 99) "99+" else "$count",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onPrimary, fontWeight = FontWeight.Bold)
    }
}

/**
 * 左滑露出 已读/星标/删除 三个按钮。开合状态由父级持有（同时只开一行）；
 * 拖动过 1/3 吸附打开，否则弹回。点已打开的行只关闭，不进详情。
 */
@Composable
private fun SwipeMailRow(
    m: MailItem,
    isOpen: Boolean,
    onOpenChange: (Boolean) -> Unit,
    onClick: () -> Unit,
    onRead: () -> Unit,
    onStar: () -> Unit,
    onDelete: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val actionsWidthPx = with(density) { 216.dp.toPx() } // 3 × 72dp
    val offsetX = remember(m.id) { Animatable(0f) }
    LaunchedEffect(isOpen) {
        offsetX.animateTo(if (isOpen) -actionsWidthPx else 0f, tween(220))
    }
    fun settle() {
        val open = offsetX.value < -actionsWidthPx / 3
        onOpenChange(open)
        scope.launch { offsetX.animateTo(if (open) -actionsWidthPx else 0f, tween(220)) }
    }
    Box(Modifier.fillMaxWidth()) {
        Row(Modifier.matchParentSize(), horizontalArrangement = Arrangement.End) {
            SwipeActionButton(
                if (m.isRead) "未读" else "已读",
                MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.onPrimary, onRead)
            SwipeActionButton(
                if (m.isStarred) "取消星标" else "星标",
                Color(0xFFD97706), Color.White, onStar)
            SwipeActionButton(
                "删除",
                MaterialTheme.colorScheme.error, MaterialTheme.colorScheme.onError, onDelete)
        }
        Box(
            Modifier
                .offset { IntOffset(offsetX.value.roundToInt(), 0) }
                .pointerInput(m.id) {
                    detectHorizontalDragGestures(
                        onDragEnd = { settle() },
                        onDragCancel = { settle() },
                    ) { change, dragAmount ->
                        change.consume()
                        scope.launch {
                            offsetX.snapTo(
                                (offsetX.value + dragAmount).coerceIn(-actionsWidthPx, 0f))
                        }
                    }
                }
        ) { MailRow(m, onClick) }
    }
}

@Composable
private fun RowScope.SwipeActionButton(
    label: String, bg: Color, fg: Color, onClick: () -> Unit,
) {
    Box(
        Modifier.width(72.dp).fillMaxHeight().background(bg).clickable(onClick = onClick),
        Alignment.Center,
    ) {
        Text(label, color = fg, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun MailRow(m: MailItem, onClick: () -> Unit) {
    val (name, _) = parseSender(m.sender)
    val displayName = name.ifEmpty { "(未知发件人)" }
    Row(
        // 不透明背景：左滑时盖住底下的操作按钮。
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.Top,
    ) {
        // Avatar initial
        Box(
            Modifier.size(42.dp).clip(CircleShape)
                .background(MaterialTheme.colorScheme.primaryContainer),
            Alignment.Center,
        ) {
            Text(displayName.take(1).uppercase(),
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(displayName,
                    fontWeight = if (m.isRead) FontWeight.Normal else FontWeight.Bold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f))
                if (!m.isRead) {
                    Box(Modifier.size(8.dp).clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary))
                    Spacer(Modifier.width(6.dp))
                }
                if (m.isStarred) {
                    Text("★ ", color = Color(0xFFD97706), fontSize = 13.sp)
                }
                Text(formatListDate(m.createdAt),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (m.isRead) MaterialTheme.colorScheme.onSurfaceVariant
                            else MaterialTheme.colorScheme.primary,
                    fontWeight = if (m.isRead) FontWeight.Normal else FontWeight.SemiBold)
            }
            Spacer(Modifier.height(2.dp))
            Text(m.subject.ifEmpty { "(无主题)" },
                fontWeight = if (m.isRead) FontWeight.Normal else FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            val sub = listOf(m.preview, m.recipientAddress)
                .filter { it.isNotEmpty() }.joinToString("  ·  ")
            if (sub.isNotEmpty()) {
                Spacer(Modifier.height(2.dp))
                Text(sub, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DetailScreen(api: Api, id: Long, onBack: () -> Unit) {
    var detail by remember { mutableStateOf<MailDetail?>(null) }
    var error by remember { mutableStateOf("") }
    val dark = isSystemInDarkTheme()
    LaunchedEffect(id) {
        try { detail = api.mailDetail(id) } catch (e: Exception) { error = e.message ?: "加载失败" }
    }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    titleContentColor = MaterialTheme.colorScheme.onBackground,
                ),
                title = { Text("邮件详情", style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Text("‹", fontSize = 26.sp) }
                },
            )
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            when {
                error.isNotEmpty() -> Text(error, color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(20.dp))
                detail == null -> Box(Modifier.fillMaxSize(), Alignment.Center) {
                    CircularProgressIndicator()
                }
                else -> {
                    val d = detail!!
                    val (name, addr) = parseSender(d.item.sender)
                    Column(Modifier.padding(horizontal = 20.dp, vertical = 10.dp)) {
                        Text(d.item.subject.ifEmpty { "(无主题)" },
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(14.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                Modifier.size(40.dp).clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primaryContainer),
                                Alignment.Center,
                            ) {
                                Text(name.ifEmpty { "?" }.take(1).uppercase(),
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    fontWeight = FontWeight.SemiBold)
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(name.ifEmpty { "(未知发件人)" },
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (addr.isNotEmpty() && addr != name) {
                                    Text(addr, style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            Text(formatFullDate(d.item.createdAt),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Spacer(Modifier.height(8.dp))
                        Text("收件人：${d.item.recipientAddress.ifEmpty { d.item.recipient }}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (d.attachments.isNotEmpty()) {
                            Spacer(Modifier.height(4.dp))
                            Text("附件：${d.attachments.joinToString("、")}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    if (d.bodyHtml.isNotBlank()) {
                        val bgCss = if (dark) "#131218" else "#ffffff"
                        val fgCss = if (dark) "#e6e2f2" else "#1b1a24"
                        AndroidView(
                            modifier = Modifier.fillMaxSize().navigationBarsPadding(),
                            factory = { ctx ->
                                WebView(ctx).apply {
                                    setBackgroundColor(AndroidColor.TRANSPARENT)
                                    settings.javaScriptEnabled = false
                                    settings.allowFileAccess = false
                                    settings.allowContentAccess = false
                                    settings.domStorageEnabled = false
                                    settings.loadWithOverviewMode = true
                                    settings.useWideViewPort = true
                                    webViewClient = object : WebViewClient() {
                                        override fun shouldOverrideUrlLoading(
                                            view: WebView?, request: WebResourceRequest?,
                                        ): Boolean = true
                                    }
                                }
                            },
                            update = { wv ->
                                val html = "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">" +
                                    "<style>html{background:$bgCss}img{max-width:100%;height:auto}" +
                                    "body{font-family:sans-serif;word-break:break-word;margin:16px;" +
                                    "background:$bgCss;color:$fgCss;line-height:1.55}</style>" +
                                    d.bodyHtml
                                wv.loadDataWithBaseURL(null, html, "text/html", "utf-8", null)
                            },
                        )
                    } else {
                        Text(d.bodyText.ifEmpty { "(无正文)" },
                            modifier = Modifier.fillMaxSize().navigationBarsPadding()
                                .padding(20.dp).verticalScroll(rememberScrollState()))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ComposeScreen(api: Api, onDone: (sent: Boolean) -> Unit) {
    val scope = rememberCoroutineScope()
    var mailboxes by remember { mutableStateOf<List<Mailbox>>(emptyList()) }
    var from by remember { mutableStateOf<Mailbox?>(null) }
    var menuOpen by remember { mutableStateOf(false) }
    var to by remember { mutableStateOf("") }
    var subject by remember { mutableStateOf("") }
    var body by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        try { mailboxes = api.mailboxes(); from = mailboxes.firstOrNull() }
        catch (e: Exception) { error = e.message ?: "加载发件邮箱失败" }
    }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    titleContentColor = MaterialTheme.colorScheme.onBackground,
                ),
                title = { Text("写信", style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    IconButton(onClick = { onDone(false) }) { Text("‹", fontSize = 26.sp) }
                },
                actions = {
                    TextButton(
                        enabled = !busy && from != null && to.isNotBlank() && subject.isNotBlank(),
                        onClick = {
                            busy = true; error = ""
                            scope.launch {
                                try { api.send(from!!.id, to, subject, body); onDone(true) }
                                catch (e: Exception) { error = e.message ?: "发送失败"; busy = false }
                            }
                        },
                    ) { Text(if (busy) "发送中…" else "发送", fontWeight = FontWeight.SemiBold) }
                },
            )
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().imePadding()
            .navigationBarsPadding().padding(horizontal = 20.dp, vertical = 8.dp)
            .verticalScroll(rememberScrollState())) {
            Box {
                OutlinedButton(onClick = { menuOpen = true }, shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()) {
                    Text("发件人：${from?.address ?: "加载中…"}")
                }
                DropdownMenu(menuOpen, onDismissRequest = { menuOpen = false }) {
                    mailboxes.forEach { mb ->
                        DropdownMenuItem(text = { Text(mb.address) },
                            onClick = { from = mb; menuOpen = false })
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            OutlinedTextField(to, { to = it }, label = { Text("收件人") }, singleLine = true,
                shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(14.dp))
            OutlinedTextField(subject, { subject = it }, label = { Text("主题") },
                singleLine = true, shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(14.dp))
            OutlinedTextField(body, { body = it }, label = { Text("正文") },
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth().heightIn(min = 220.dp))
            if (error.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                Text(error, color = MaterialTheme.colorScheme.error)
            }
        }
    }
}
