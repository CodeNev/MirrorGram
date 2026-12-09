package com.mirrorgram.app

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

// ═══════════════════════ Activity ═══════════════════════
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(applicationContext)
        setContent {
            val vm: AppViewModel = viewModel()
            var themeKey by remember { mutableStateOf(Prefs.getTheme()) }
            var unlocked by remember { mutableStateOf(!Prefs.lockEnabled()) }

            val lifecycleOwner = LocalLifecycleOwner.current
            DisposableEffect(lifecycleOwner) {
                val observer = LifecycleEventObserver { _, event ->
                    if ((event == Lifecycle.Event.ON_STOP || event == Lifecycle.Event.ON_PAUSE)
                        && Prefs.lockEnabled()
                    ) {
                        unlocked = false
                    }
                }
                lifecycleOwner.lifecycle.addObserver(observer)
                onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
            }

            MiramTheme(themeKey) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    if (!unlocked) {
                        LockScreen(
                            onUnlock = { unlocked = true },
                            onWipe = {
                                vm.clearAll()
                                Prefs.setPinHash(null)
                                Prefs.setEmergencyPinHash(null)
                                Prefs.setLockEnabled(false)
                                Prefs.setEmergencyEnabled(false)
                                unlocked = true
                            }
                        )
                    } else {
                        AppRoot(vm, themeKey, onThemeChange = {
                            themeKey = it
                            Prefs.setTheme(it)
                        })
                    }
                }
            }
        }
    }
}

// ═══════════════════════ Prefs ═══════════════════════
object Prefs {
    private lateinit var sp: android.content.SharedPreferences
    fun init(ctx: Context) { sp = ctx.getSharedPreferences("mirror_gram", Context.MODE_PRIVATE) }
    fun getTheme() = sp.getString("theme", "green") ?: "green"
    fun setTheme(k: String) { sp.edit().putString("theme", k).apply() }
    fun lockEnabled() = sp.getBoolean("lock_enabled", false)
    fun setLockEnabled(b: Boolean) { sp.edit().putBoolean("lock_enabled", b).apply() }
    fun setPinHash(h: String?) { sp.edit().putString("pin_hash", h).apply() }
    fun verifyPin(pin: String): Boolean {
        val stored = sp.getString("pin_hash", null) ?: return false
        return stored == hashPin(pin)
    }
    fun hashPin(pin: String): String =
        MessageDigest.getInstance("SHA-256").digest(pin.toByteArray())
            .joinToString("") { "%02x".format(it) }

    fun emergencyEnabled() = sp.getBoolean("emergency_enabled", false)
    fun setEmergencyEnabled(b: Boolean) { sp.edit().putBoolean("emergency_enabled", b).apply() }
    fun setEmergencyPinHash(h: String?) { sp.edit().putString("emergency_pin_hash", h).apply() }
    fun verifyEmergencyPin(pin: String): Boolean {
        val stored = sp.getString("emergency_pin_hash", null) ?: return false
        return stored == hashPin(pin)
    }
}

// ═══════════════════════ Models ═══════════════════════
data class Channel(
    val username: String,
    val title: String,
    val avatarUrl: String? = null,
    val bio: String? = null,
    val isPinned: Boolean = false,
    val isArchived: Boolean = false
)

data class Post(
    val id: String,
    val postId: Int,
    val text: String?,
    val imageUrl: String?,
    val videoUrl: String?,
    val audioUrl: String? = null,
    val documentUrl: String? = null,
    val documentName: String? = null,
    val dateMillis: Long,
    val views: Int
)

data class SavedMessage(
    val id: String,
    val text: String,
    val sourceChannel: String? = null,
    val sourceMessageId: Int? = null,
    val savedAt: Long = System.currentTimeMillis(),
    val isPinned: Boolean = false
)

data class ChannelFetch(
    val title: String?,
    val avatarUrl: String?,
    val bio: String? = null,
    val posts: List<Post>
)

// ═══════════════════════ Repository ═══════════════════════
class Repository {
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private val userAgent =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/122.0.0.0 Safari/537.36"

    suspend fun fetchChannel(username: String): Result<ChannelFetch> = withContext(Dispatchers.IO) {
        tryDirect(username)?.let { return@withContext Result.success(it) }
        tryGoogleTranslateProxy(username)?.let { return@withContext Result.success(it) }
        tryGitHubBackup(username)?.let { return@withContext Result.success(it) }
        Result.failure(Exception("Failed to fetch channel from all sources. Check your internet or proxy availability."))
    }

    private fun tryDirect(username: String): ChannelFetch? {
        val urls = listOf("https://t.me/s/$username", "https://telegram.me/s/$username")
        for (url in urls) {
            try {
                val html = fetchHtml(url) ?: continue
                if (isValidChannelPage(html)) return parseTelegramHtml(html)
            } catch (_: Exception) { }
        }
        return null
    }

    private fun tryGoogleTranslateProxy(username: String): ChannelFetch? {
        return try {
            val targetUrl = "https://t.me/s/$username"
            val proxyUrl = "https://translate.google.com/translate?sl=auto&tl=en&u=${Uri.encode(targetUrl)}"
            val html = fetchHtml(proxyUrl) ?: return null
            if (isValidChannelPage(html)) parseTelegramHtml(html) else null
        } catch (_: Exception) { null }
    }

    private fun tryGitHubBackup(username: String): ChannelFetch? {
        return try {
            val url = "https://raw.githubusercontent.com/ircfspace/teleFeed/main/channels/$username.json"
            val json = fetchHtml(url) ?: return null
            parseTeleFeedJson(json)
        } catch (_: Exception) { null }
    }

    private fun fetchHtml(url: String): String? = try {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", userAgent)
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .header("Accept-Language", "en-US,en;q=0.9")
            .build()
        client.newCall(req).execute().use { resp ->
            if (resp.isSuccessful) resp.body?.string() else null
        }
    } catch (_: Exception) { null }

    private fun isValidChannelPage(html: String): Boolean {
        return html.contains("tgme_widget_message") || html.contains("tgme_channel_info")
    }

    private fun parseTelegramHtml(html: String): ChannelFetch {
        val title = extractMeta(html, "og:title")
        val avatar = extractMeta(html, "og:image")
        val bio = extractBio(html)
        val posts = parsePosts(html)
        return ChannelFetch(title, avatar, bio, posts)
    }

    private fun extractBio(html: String): String? {
        val bioRegex = Regex(
            """<div class="tgme_channel_info_description">(.*?)</div>""",
            setOf(RegexOption.DOT_MATCHES_ALL)
        )
        return bioRegex.find(html)?.groupValues?.get(1)
            ?.replace(Regex("<br\\s*/?>"), "\n")
            ?.replace(Regex("<[^>]+>"), "")
            ?.trim()
            ?.takeIf { it.isNotBlank() }
    }

    private fun extractMeta(html: String, property: String): String? =
        Regex("""<meta[^>]+property=["']$property["'][^>]+content=["']([^"']+)["']""")
            .find(html)?.groupValues?.get(1)
            ?: Regex("""<meta[^>]+content=["']([^"']+)["'][^>]+property=["']$property["']""")
                .find(html)?.groupValues?.get(1)

    private fun parsePosts(html: String): List<Post> {
        val out = mutableListOf<Post>()
        val markers = Regex(
            """<div class="tgme_widget_message[^"]*"[^>]*data-post="([^"]+)/(\d+)"[^>]*>"""
        ).findAll(html).toList()

        markers.forEachIndexed { idx, m ->
            val postId = m.groupValues[2].toIntOrNull() ?: return@forEachIndexed
            val start = m.range.last + 1
            val end = if (idx + 1 < markers.size) markers[idx + 1].range.first else html.length
            val block = html.substring(start, end)

            val textHtml = Regex(
                """<div class="tgme_widget_message_text[^"]*"[^>]*>(.*?)</div>""",
                setOf(RegexOption.DOT_MATCHES_ALL)
            ).find(block)?.groupValues?.get(1)

            val text = textHtml?.let {
                it.replace(Regex("<br\\s*/?>"), "\n")
                    .replace(Regex("<[^>]+>"), "")
                    .replace("&amp;", "&")
                    .replace("&lt;", "<")
                    .replace("&gt;", ">")
                    .replace("&quot;", "\"")
                    .replace("&#39;", "'")
                    .replace("&nbsp;", " ")
                    .replace(Regex("\n{3,}"), "\n\n")
                    .trim()
                    .takeIf { s -> s.isNotBlank() }
            }

            val img = Regex("""background-image:url\('([^']+)'\)""").find(block)?.groupValues?.get(1)
                ?: Regex("""<img[^>]*src="([^"]+)"""").find(block)?.groupValues?.get(1)
            val video = Regex("""<video[^>]*src="([^"]+)"""").find(block)?.groupValues?.get(1)
            val audio = Regex("""<audio[^>]*src="([^"]+)"""").find(block)?.groupValues?.get(1)
            val docLink = Regex("""<a[^>]*class="[^"]*tgme_widget_message_document[^"]*"[^>]*href="([^"]+)"""")
                .find(block)?.groupValues?.get(1)
            val docName = Regex("""<div class="tgme_widget_message_document_title[^"]*">([^<]+)<""")
                .find(block)?.groupValues?.get(1)

            val viewsText = Regex("""class="tgme_widget_message_views">([^<]+)<""")
                .find(block)?.groupValues?.get(1)
            val views = parseViews(viewsText)

            val dateStr = Regex("""datetime="([^"]+)"""").find(block)?.groupValues?.get(1)
            val date = parseDate(dateStr)

            if (text != null || img != null || video != null || audio != null || docLink != null) {
                out += Post(
                    "p$postId", postId, text, img, video, audio,
                    docLink, docName, date, views
                )
            }
        }
        return out
    }

    private fun parseViews(s: String?): Int {
        if (s == null) return 0
        val v = s.trim().uppercase()
        return when {
            v.endsWith("K") -> (v.dropLast(1).toFloatOrNull()?.times(1000))?.toInt() ?: 0
            v.endsWith("M") -> (v.dropLast(1).toFloatOrNull()?.times(1_000_000))?.toInt() ?: 0
            v.endsWith("B") -> (v.dropLast(1).toFloatOrNull()?.times(1_000_000_000))?.toInt() ?: 0
            else -> v.replace(",", "").toIntOrNull() ?: 0
        }
    }

    private fun parseDate(s: String?): Long {
        if (s == null) return System.currentTimeMillis()
        val patterns = listOf(
            "yyyy-MM-dd'T'HH:mm:ssXXX",
            "yyyy-MM-dd'T'HH:mm:ss",
            "yyyy-MM-dd HH:mm:ss"
        )
        for (p in patterns) {
            try { return SimpleDateFormat(p, Locale.US).parse(s)?.time ?: continue } catch (_: Exception) {}
        }
        return System.currentTimeMillis()
    }

    private fun parseTeleFeedJson(json: String): ChannelFetch? {
        return try {
            val root = org.json.JSONObject(json)
            val channelObj = root.optJSONObject("channel") ?: root
            val title = channelObj.optString("title", null)
            val avatar = channelObj.optString("avatar", null)
            val bio = channelObj.optString("bio", null)
            val postsArray = root.optJSONArray("posts") ?: return null
            val posts = mutableListOf<Post>()
            for (i in 0 until postsArray.length()) {
                val p = postsArray.getJSONObject(i)
                posts += Post(
                    id = "json_${p.optInt("id", i)}",
                    postId = p.optInt("id", i),
                    text = p.optString("text", null),
                    imageUrl = p.optString("image", null),
                    videoUrl = p.optString("video", null),
                    audioUrl = p.optString("audio", null),
                    documentUrl = p.optString("document", null),
                    documentName = p.optString("documentName", null),
                    dateMillis = p.optLong("date", System.currentTimeMillis()),
                    views = p.optInt("views", 0)
                )
            }
            return ChannelFetch(title, avatar, bio, posts)
        } catch (_: Exception) { null }
    }
}

// ═══════════════════════ ViewModel ═══════════════════════
class AppViewModel : ViewModel() {
    private val repo = Repository()
    private val _channels = MutableStateFlow<List<Channel>>(emptyList())
    val channels: StateFlow<List<Channel>> = _channels
    private val _search = MutableStateFlow("")
    val search: StateFlow<String> = _search
    private val _savedMessages = MutableStateFlow<List<SavedMessage>>(emptyList())
    val savedMessages: StateFlow<List<SavedMessage>> = _savedMessages
    private val _showArchived = MutableStateFlow(false)
    val showArchived: StateFlow<Boolean> = _showArchived
    private val _addLoading = MutableStateFlow(false)
    val addLoading: StateFlow<Boolean> = _addLoading
    private val _addError = MutableStateFlow<String?>(null)
    val addError: StateFlow<String?> = _addError
    private val _refreshing = MutableStateFlow(false)
    val refreshing: StateFlow<Boolean> = _refreshing
    private val postsMap = mutableMapOf<String, MutableStateFlow<List<Post>>>()

    fun postsFor(u: String): MutableStateFlow<List<Post>> =
        postsMap.getOrPut(u) { MutableStateFlow<List<Post>>(emptyList()) }

    fun onSearch(q: String) { _search.value = q }
    fun toggleShowArchived() { _showArchived.value = !_showArchived.value }

    fun addChannel(input: String, onDone: () -> Unit) {
        viewModelScope.launch {
            _addLoading.value = true
            _addError.value = null
            try {
                val u = input.trim()
                    .removePrefix("https://t.me/").removePrefix("http://t.me/")
                    .removePrefix("t.me/").removePrefix("@")
                    .substringAfterLast("/").substringBefore("?").trim()
                if (u.isBlank()) {
                    _addError.value = "Invalid ID"
                    return@launch
                }
                val result = repo.fetchChannel(u)
                result.onSuccess { data ->
                    val ch = Channel(
                        username = u,
                        title = data.title ?: u,
                        avatarUrl = data.avatarUrl,
                        bio = data.bio
                    )
                    val curr = _channels.value
                    if (curr.none { it.username == u }) {
                        _channels.value = curr + ch
                    }
                    postsFor(u).value = data.posts
                    onDone()
                }.onFailure { e ->
                    _addError.value = e.message ?: "Error fetching channel"
                }
            } catch (e: Exception) {
                _addError.value = e.message ?: "Unknown error"
            } finally {
                _addLoading.value = false
            }
        }
    }

    fun removeChannel(u: String) {
        _channels.value = _channels.value.filterNot { it.username == u }
    }
    fun setChannelPinned(u: String, p: Boolean) {
        _channels.value = _channels.value.map { if (it.username == u) it.copy(isPinned = p) else it }
    }
    fun setChannelArchived(u: String, a: Boolean) {
        _channels.value = _channels.value.map { if (it.username == u) it.copy(isArchived = a) else it }
    }

    fun refreshChannel(u: String) {
        viewModelScope.launch {
            _refreshing.value = true
            repo.fetchChannel(u).onSuccess { data ->
                postsFor(u).value = data.posts
                _channels.value = _channels.value.map {
                    if (it.username == u)
                        it.copy(
                            title = data.title ?: it.title,
                            avatarUrl = data.avatarUrl ?: it.avatarUrl,
                            bio = data.bio ?: it.bio
                        )
                    else it
                }
            }
            _refreshing.value = false
        }
    }

    fun saveMessage(text: String, src: String? = null, mid: Int? = null) {
        _savedMessages.value = _savedMessages.value + SavedMessage(
            id = System.currentTimeMillis().toString(),
            text = text, sourceChannel = src, sourceMessageId = mid
        )
    }
    fun pinSavedMessage(id: String, p: Boolean) {
        _savedMessages.value = _savedMessages.value.map { if (it.id == id) it.copy(isPinned = p) else it }
    }
    fun deleteSavedMessage(m: SavedMessage) {
        _savedMessages.value = _savedMessages.value.filterNot { it.id == m.id }
    }
    fun clearCache() { postsMap.values.forEach { it.value = emptyList() } }
    fun clearAll() {
        _channels.value = emptyList()
        _savedMessages.value = emptyList()
    }
    fun clearAddError() { _addError.value = null }
}

// ═══════════════════════ Theme ═══════════════════════
enum class AppThemePreset(
    val key: String, val label: String,
    val primary: Long, val primaryLight: Long, val mint: Long
) {
    GREEN("green", "Moss Green (Default)", 0xFF2D5A3D, 0xFF4A8B62, 0xFFB8E0C4),
    BLUE("blue", "Ocean Blue", 0xFF1E3A5F, 0xFF2E6BB0, 0xFF8FC7F0),
    PURPLE("purple", "Night Purple", 0xFF3D2D5A, 0xFF6A4A8B, 0xFFC4B8E0),
    RED("red", "Fiery Red", 0xFF5A2D2D, 0xFF8B4A4A, 0xFFE0B8B8),
    AMBER("amber", "Amber", 0xFF5A4A2D, 0xFF8B704A, 0xFFE0D0B8),
    TEAL("teal", "Turquoise", 0xFF2D5A5A, 0xFF4A8B8B, 0xFFB8E0E0),
    PINK("pink", "Pink", 0xFF5A2D4A, 0xFF8B4A70, 0xFFE0B8D0),
    INDIGO("indigo", "Indigo", 0xFF2D2D5A, 0xFF4A4A8B, 0xFFB8B8E0);
    companion object { fun byKey(k: String) = values().find { it.key == k } ?: GREEN }
}

val DangerRed = Color(0xFFE57373)
val GlassWhite = Color(0x1AFFFFFF)

data class ThemeColors(
    val bg: Color, val surface: Color, val surface2: Color,
    val textPrimary: Color, val textSecondary: Color
)

private fun deriveTheme(preset: AppThemePreset): ThemeColors {
    val p = Color(preset.primary)
    val mint = Color(preset.mint)
    return ThemeColors(
        bg = Color(p.red * 0.18f, p.green * 0.18f, p.blue * 0.18f),
        surface = Color(p.red * 0.28f, p.green * 0.28f, p.blue * 0.28f),
        surface2 = Color(p.red * 0.38f, p.green * 0.38f, p.blue * 0.38f),
        textPrimary = mint.copy(alpha = 0.95f),
        textSecondary = mint.copy(alpha = 0.60f)
    )
}

private val AppTypography = Typography(
    headlineLarge = TextStyle(
        fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold,
        fontSize = 22.sp, letterSpacing = 1.sp
    ),
    headlineMedium = TextStyle(
        fontFamily = FontFamily.Default, fontWeight = FontWeight.SemiBold, fontSize = 22.sp
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.Default, fontWeight = FontWeight.SemiBold, fontSize = 19.sp
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.Default, fontWeight = FontWeight.Medium, fontSize = 16.sp
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.Default, fontSize = 15.sp, lineHeight = 22.sp
    ),
    bodyMedium = TextStyle(fontFamily = FontFamily.Default, fontSize = 13.sp),
    labelSmall = TextStyle(fontFamily = FontFamily.Default, fontSize = 11.sp)
)

@Composable
fun MiramTheme(themeKey: String, content: @Composable () -> Unit) {
    val p = AppThemePreset.byKey(themeKey)
    val t = deriveTheme(p)
    val scheme = darkColorScheme(
        primary = Color(p.primaryLight),
        onPrimary = Color.White,
        primaryContainer = Color(p.primary),
        onPrimaryContainer = Color(p.mint),
        background = t.bg, onBackground = t.textPrimary,
        surface = t.surface, onSurface = t.textPrimary,
        surfaceVariant = t.surface2, onSurfaceVariant = t.textSecondary,
        outline = Color(p.mint).copy(alpha = 0.35f),
        error = DangerRed
    )
    MaterialTheme(colorScheme = scheme, typography = AppTypography, content = content)
}

// ═══════════════════════ Components ═══════════════════════
@Composable
fun GlassPanel(
    modifier: Modifier = Modifier,
    corner: Dp = 18.dp,
    content: @Composable ColumnScope.() -> Unit
) {
    val infinite = rememberInfiniteTransition(label = "glass")
    val pulse by infinite.animateFloat(
        initialValue = 0.15f,
        targetValue = 0.55f,
        animationSpec = infiniteRepeatable(
            tween(2200, easing = FastOutSlowInEasing),
            RepeatMode.Reverse
        ),
        label = "pulse"
    )
    val surfaceVariant = MaterialTheme.colorScheme.surfaceVariant
    val outline = MaterialTheme.colorScheme.outline
    val accent = MaterialTheme.colorScheme.primaryContainer

    Column(
        modifier = modifier
            .animateContentSize()
            .shadow(12.dp, RoundedCornerShape(corner), ambientColor = accent.copy(alpha = 0.5f))
            .clip(RoundedCornerShape(corner))
            .background(
                Brush.linearGradient(
                    listOf(
                        GlassWhite.copy(alpha = 0.2f),
                        surfaceVariant.copy(alpha = 0.75f),
                        surfaceVariant.copy(alpha = 0.55f)
                    )
                )
            )
            .border(
                1.5.dp,
                Brush.linearGradient(
                    listOf(
                        outline.copy(alpha = pulse),
                        outline.copy(alpha = pulse * 0.15f),
                        outline.copy(alpha = pulse * 0.4f)
                    )
                ),
                RoundedCornerShape(corner)
            ),
        content = content
    )
}

@Composable
fun GlowFab(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(
        if (pressed) 0.88f else 1f,
        spring(dampingRatio = 0.5f),
        label = "fab"
    )
    val infinite = rememberInfiniteTransition(label = "fab")
    val glow by infinite.animateFloat(
        initialValue = 0.3f, targetValue = 0.8f,
        animationSpec = infiniteRepeatable(tween(1800, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "glow"
    )
    Box(
        modifier = modifier.scale(scale).size(56.dp)
            .shadow(22.dp, CircleShape, ambientColor = MaterialTheme.colorScheme.primary.copy(alpha = glow))
            .clip(CircleShape)
            .background(
                Brush.linearGradient(
                    listOf(
                        MaterialTheme.colorScheme.primary,
                        MaterialTheme.colorScheme.primaryContainer
                    )
                )
            )
            .border(1.5.dp, MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.6f), CircleShape),
        contentAlignment = Alignment.Center
    ) {
        TextButton(
            onClick = onClick,
            interactionSource = source,
            modifier = Modifier.fillMaxSize(),
            shape = CircleShape,
            colors = ButtonDefaults.textButtonColors(contentColor = Color.White)
        ) {
            Text("＋", style = MaterialTheme.typography.titleLarge)
        }
    }
}

private fun formatDate(ms: Long): String =
    SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.US).format(Date(ms))

// ═══════════════════════ Root ═══════════════════════
enum class Tab { Home, Saved, Settings }

@Composable
fun AppRoot(vm: AppViewModel, themeKey: String, onThemeChange: (String) -> Unit) {
    var tab by remember { mutableStateOf(Tab.Home) }
    var openChannel by remember { mutableStateOf<String?>(null) }

    BackHandler(enabled = openChannel != null) { openChannel = null }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            if (openChannel == null) {
                NavigationBar(
                    containerColor = MaterialTheme.colorScheme.surface,
                    tonalElevation = 4.dp
                ) {
                    NavigationBarItem(
                        selected = tab == Tab.Home,
                        onClick = { tab = Tab.Home },
                        icon = { Icon(Icons.Default.Home, null) },
                        label = { Text("Home") }
                    )
                    NavigationBarItem(
                        selected = tab == Tab.Saved,
                        onClick = { tab = Tab.Saved },
                        icon = { Icon(Icons.Default.Bookmark, null) },
                        label = { Text("Saved") }
                    )
                    NavigationBarItem(
                        selected = tab == Tab.Settings,
                        onClick = { tab = Tab.Settings },
                        icon = { Icon(Icons.Default.Settings, null) },
                        label = { Text("Settings") }
                    )
                }
            }
        }
    ) { pad ->
        Box(Modifier.fillMaxSize().padding(pad)) {
            AnimatedContent(
                targetState = Triple(tab, openChannel, themeKey),
                transitionSpec = {
                    (fadeIn(tween(220)) + scaleIn(initialScale = 0.98f)) togetherWith
                        (fadeOut(tween(180)) + scaleOut(targetScale = 0.98f))
                },
                label = "root"
            ) { (t, ch, _) ->
                if (ch != null) {
                    ChannelScreen(vm, ch, onBack = { openChannel = null })
                } else when (t) {
                    Tab.Home -> HomeScreen(
                        vm,
                        onChannelOpen = { openChannel = it },
                        onOpenSaved = { tab = Tab.Saved }
                    )
                    Tab.Saved -> SavedMessagesScreen(vm)
                    Tab.Settings -> SettingsScreen(vm, themeKey, onThemeChange)
                }
            }
        }
    }
}

// ═══════════════════════ Home ═══════════════════════
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun HomeScreen(vm: AppViewModel, onChannelOpen: (String) -> Unit, onOpenSaved: () -> Unit) {
    val q by vm.search.collectAsStateWithLifecycle()
    val channels by vm.channels.collectAsStateWithLifecycle()
    val loading by vm.addLoading.collectAsStateWithLifecycle()
    val err by vm.addError.collectAsStateWithLifecycle()
    val saved by vm.savedMessages.collectAsStateWithLifecycle()
    val showArchived by vm.showArchived.collectAsStateWithLifecycle()
    var showAdd by remember { mutableStateOf(false) }

    val filtered = remember(channels, q, showArchived) {
        channels
            .filter { if (showArchived) it.isArchived else !it.isArchived }
            .filter {
                q.isBlank() || it.username.contains(q, true) || it.title.contains(q, true)
            }
            .sortedByDescending { it.isPinned }
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            Spacer(Modifier.statusBarsPadding())
            Text(
                "Mirror Gram",
                modifier = Modifier.fillMaxWidth().padding(top = 0.dp, bottom = 0.dp),
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.headlineLarge.copy(fontSize = 20.sp),
                color = MaterialTheme.colorScheme.primary
            )

            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    Modifier.weight(1f).clip(RoundedCornerShape(20.dp))
                        .background(
                            Brush.linearGradient(
                                listOf(GlassWhite, MaterialTheme.colorScheme.surfaceVariant)
                            )
                        )
                ) {
                    TextField(
                        value = q, onValueChange = vm::onSearch,
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = {
                            Text("Search channels…", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        },
                        leadingIcon = {
                            Icon(Icons.Default.Search, null, tint = MaterialTheme.colorScheme.primary)
                        },
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent,
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent
                        ),
                        singleLine = true
                    )
                }
                Spacer(Modifier.width(6.dp))
                IconButton(onClick = { vm.toggleShowArchived() }) {
                    Icon(
                        if (showArchived) Icons.Default.Archive else Icons.Default.Unarchive,
                        contentDescription = "Archive",
                        tint = if (showArchived) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            GlassPanel(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp)
                    .clickable { onOpenSaved() }
            ) {
                Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Default.Bookmark, null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Saved Messages", style = MaterialTheme.typography.titleMedium)
                        Text(
                            if (saved.isEmpty()) "Tap to view"
                            else "${saved.size} saved messages",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                    Icon(
                        Icons.Default.ChevronLeft, null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (filtered.isEmpty()) {
                Column(
                    Modifier.fillMaxWidth().padding(top = 60.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        Icons.Default.AlternateEmail, null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(72.dp)
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        if (q.isNotBlank()) "No results found" else "No channels added yet",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text("Tap + to add", style = MaterialTheme.typography.bodyMedium)
                }
            }

            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 120.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(filtered, key = { it.username }) { ch ->
                    ChannelRow(
                        ch = ch,
                        onClick = { onChannelOpen(ch.username) },
                        onDelete = { vm.removeChannel(ch.username) },
                        onArchive = { vm.setChannelArchived(ch.username, !ch.isArchived) },
                        onPin = { vm.setChannelPinned(ch.username, !ch.isPinned) }
                    )
                }
            }
        }

        GlowFab(
            onClick = { showAdd = true },
            modifier = Modifier.align(Alignment.BottomEnd).padding(end = 16.dp, bottom = 88.dp)
        )

        AnimatedVisibility(
            visible = showAdd,
            enter = fadeIn() + scaleIn(initialScale = 0.9f),
            exit = fadeOut() + scaleOut(targetScale = 0.9f)
        ) {
            AddChannelDialog(
                loading, err,
                onDismiss = { showAdd = false; vm.clearAddError() },
                onAdd = { vm.addChannel(it) { showAdd = false } }
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChannelRow(
    ch: Channel, onClick: () -> Unit, onDelete: () -> Unit,
    onArchive: () -> Unit, onPin: () -> Unit
) {
    var menu by remember { mutableStateOf(false) }
    GlassPanel(
        Modifier.fillMaxWidth().combinedClickable(
            onClick = onClick,
            onLongClick = { menu = true }
        )
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            AsyncImage(
                model = ch.avatarUrl, contentDescription = null,
                modifier = Modifier.size(52.dp).clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primaryContainer)
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (ch.isPinned) {
                        Icon(
                            Icons.Default.PushPin, null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                    }
                    Text(
                        ch.title, style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
                Text(
                    "@${ch.username}" + if (ch.isArchived) " • Archived" else "",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Box {
                IconButton(onClick = { menu = true }) {
                    Icon(Icons.Default.MoreVert, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Text(if (ch.isPinned) "Unpin" else "Pin") },
                        leadingIcon = { Icon(Icons.Default.PushPin, null) },
                        onClick = { onPin(); menu = false }
                    )
                    DropdownMenuItem(
                        text = { Text(if (ch.isArchived) "Unarchive" else "Archive") },
                        leadingIcon = {
                            Icon(
                                if (ch.isArchived) Icons.Default.Unarchive else Icons.Default.Archive,
                                null
                            )
                        },
                        onClick = { onArchive(); menu = false }
                    )
                    DropdownMenuItem(
                        text = { Text("Delete") },
                        leadingIcon = { Icon(Icons.Default.Delete, null, tint = DangerRed) },
                        onClick = { onDelete(); menu = false }
                    )
                }
            }
        }
    }
}

@Composable
private fun AddChannelDialog(
    loading: Boolean, error: String?,
    onDismiss: () -> Unit, onAdd: (String) -> Unit
) {
    var input by remember { mutableStateOf("") }
    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.6f)).clickable { onDismiss() },
        contentAlignment = Alignment.Center
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(0.92f).clickable { },
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 12.dp,
            shape = RoundedCornerShape(20.dp),
            border = androidx.compose.foundation.BorderStroke(
                1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)
            )
        ) {
            Column(Modifier.padding(20.dp)) {
                Text("Add Channel", style = MaterialTheme.typography.headlineMedium)
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = input, onValueChange = { input = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Channel ID or Link") },
                    placeholder = { Text("@channel or t.me/channel") },
                    singleLine = true, enabled = !loading,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant
                    )
                )
                if (error != null) {
                    Spacer(Modifier.height(10.dp))
                    Surface(
                        color = DangerRed.copy(alpha = 0.15f),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(
                            error, color = DangerRed,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }
                Spacer(Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                    TextButton(onClick = onDismiss, enabled = !loading) { Text("Cancel") }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = { if (input.isNotBlank()) onAdd(input) },
                        enabled = !loading && input.isNotBlank(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary
                        )
                    ) {
                        if (loading) CircularProgressIndicator(
                            Modifier.size(18.dp), color = Color.White, strokeWidth = 2.dp
                        ) else Text("Add")
                    }
                }
            }
        }
    }
}

// ═══════════════════════ Channel ═══════════════════════
@Composable
fun JumpToLastFab(
    visible: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(modifier) {
        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(tween(180)) + scaleIn(initialScale = 0.85f),
            exit = fadeOut(tween(140)) + scaleOut(targetScale = 0.85f)
        ) {
            SmallFloatingActionButton(
                onClick = onClick,
                containerColor = MaterialTheme.colorScheme.primary
            ) {
                Icon(
                    Icons.Default.KeyboardArrowDown,
                    contentDescription = "Last message",
                    tint = Color.White
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun ChannelScreen(vm: AppViewModel, username: String, onBack: () -> Unit) {
    val posts by vm.postsFor(username).collectAsStateWithLifecycle()
    val refreshing by vm.refreshing.collectAsStateWithLifecycle()
    val channels by vm.channels.collectAsStateWithLifecycle()
    val channel = channels.find { it.username == username }

    var search by remember { mutableStateOf("") }
    var showSearch by remember { mutableStateOf(false) }
    var selectionMode by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf(setOf<String>()) }

    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val clip = LocalClipboardManager.current
    val ctx = LocalContext.current

    LaunchedEffect(username) { vm.refreshChannel(username) }
    BackHandler(enabled = selectionMode) {
        selectionMode = false
        selectedIds = emptySet()
    }

    val filtered = remember(posts, search) {
        if (search.isBlank()) posts
        else posts.filter { it.text?.contains(search, true) == true }
    }

    val showJump by remember {
        derivedStateOf {
            val info = listState.layoutInfo
            if (info.totalItemsCount == 0) return@derivedStateOf false
            val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: 0
            lastVisible < info.totalItemsCount - 1
        }
    }

    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = {
                when {
                    selectionMode -> Text("${selectedIds.size} selected")
                    showSearch -> OutlinedTextField(
                        value = search, onValueChange = { search = it },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text("Search posts…") }, singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant
                        )
                    )
                    else -> Row(verticalAlignment = Alignment.CenterVertically) {
                        AsyncImage(
                            model = channel?.avatarUrl, contentDescription = null,
                            modifier = Modifier.size(32.dp).clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primaryContainer)
                        )
                        Spacer(Modifier.width(8.dp))
                        Column {
                            Text(
                                channel?.title ?: "@$username",
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                "@$username",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            },
            navigationIcon = {
                if (selectionMode) {
                    IconButton(onClick = { selectionMode = false; selectedIds = emptySet() }) {
                        Icon(Icons.Default.Close, null)
                    }
                } else {
                    IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, null) }
                }
            },
            actions = {
                if (selectionMode) {
                    IconButton(onClick = {
                        val text = posts.filter { it.id in selectedIds }
                            .joinToString("\n\n") { it.text ?: "" }
                        if (text.isNotBlank()) clip.setText(AnnotatedString(text))
                        selectionMode = false
                        selectedIds = emptySet()
                    }) {
                        Icon(Icons.Default.ContentCopy, null, tint = MaterialTheme.colorScheme.primary)
                    }
                    IconButton(onClick = {
                        posts.filter { it.id in selectedIds }.forEach {
                            vm.saveMessage(it.text ?: "", username, it.postId)
                        }
                        selectionMode = false
                        selectedIds = emptySet()
                    }) {
                        Icon(Icons.Default.Bookmark, null, tint = MaterialTheme.colorScheme.primary)
                    }
                } else {
                    IconButton(onClick = {
                        showSearch = !showSearch
                        if (!showSearch) search = ""
                    }) {
                        Icon(if (showSearch) Icons.Default.Close else Icons.Default.Search, null)
                    }
                    IconButton(onClick = { vm.refreshChannel(username) }, enabled = !refreshing) {
                        if (refreshing)
                            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        else Icon(Icons.Default.Refresh, null)
                    }
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.background,
                titleContentColor = MaterialTheme.colorScheme.onBackground,
                actionIconContentColor = MaterialTheme.colorScheme.primary,
                navigationIconContentColor = MaterialTheme.colorScheme.onBackground
            )
        )

        if (!channel?.bio.isNullOrBlank()) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
            ) {
                Text(
                    channel.bio,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(12.dp)
                )
            }
        }

        if (filtered.isEmpty() && !refreshing) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        Icons.Default.Inbox, null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(48.dp)
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        if (search.isNotBlank()) "No results found"
                        else "No posts to display",
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        Box(Modifier.weight(1f)) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items(filtered, key = { it.id }) { p ->
                    PostCard(
                        p = p,
                        isSelected = p.id in selectedIds,
                        selectionMode = selectionMode,
                        onToggleSelect = {
                            if (selectionMode) {
                                selectedIds = if (p.id in selectedIds) selectedIds - p.id
                                else selectedIds + p.id
                                if (selectedIds.isEmpty()) selectionMode = false
                            }
                        },
                        onEnterSelection = {
                            selectionMode = true
                            selectedIds = setOf(p.id)
                        },
                        onCopy = { clip.setText(AnnotatedString(p.text ?: "")) },
                        onForward = { vm.saveMessage(p.text ?: "", username, p.postId) },
                        onShare = {
                            val i = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(
                                    Intent.EXTRA_TEXT,
                                    "${p.text}\n\nhttps://t.me/$username/${p.postId}"
                                )
                            }
                            ctx.startActivity(Intent.createChooser(i, "Share"))
                        },
                        onOpenTelegram = {
                            ctx.startActivity(
                                Intent(
                                    Intent.ACTION_VIEW,
                                    Uri.parse("https://t.me/$username/${p.postId}")
                                )
                            )
                        },
                        onDownload = { url, name ->
                            downloadFile(ctx, url, name)
                        }
                    )
                }
            }

            JumpToLastFab(
                visible = showJump && filtered.isNotEmpty(),
                onClick = {
                    scope.launch { listState.animateScrollToItem(filtered.lastIndex) }
                },
                modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp)
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PostCard(
    p: Post, isSelected: Boolean, selectionMode: Boolean,
    onToggleSelect: () -> Unit, onEnterSelection: () -> Unit,
    onCopy: () -> Unit, onForward: () -> Unit,
    onShare: () -> Unit, onOpenTelegram: () -> Unit,
    onDownload: (String, String) -> Unit
) {
    var menu by remember { mutableStateOf(false) }
    GlassPanel(
        Modifier.fillMaxWidth().combinedClickable(
            onClick = { if (selectionMode) onToggleSelect() },
            onLongClick = { if (selectionMode) onToggleSelect() else menu = true }
        )
    ) {
        Row(Modifier.padding(14.dp)) {
            if (selectionMode) {
                Checkbox(
                    checked = isSelected, onCheckedChange = { onToggleSelect() },
                    colors = CheckboxDefaults.colors(
                        checkedColor = MaterialTheme.colorScheme.primary
                    )
                )
                Spacer(Modifier.width(6.dp))
            }
            Column(Modifier.weight(1f)) {
                if (!p.text.isNullOrBlank()) {
                    Text(p.text, style = MaterialTheme.typography.bodyLarge)
                    Spacer(Modifier.height(8.dp))
                }
                p.imageUrl?.let { url ->
                    AsyncImage(
                        model = url, contentDescription = null,
                        modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp)
                            .clip(RoundedCornerShape(12.dp)),
                        contentScale = ContentScale.FillWidth
                    )
                    Spacer(Modifier.height(8.dp))
                }
                p.videoUrl?.let { url ->
                    InlineVideoPlayer(url = url)
                    Spacer(Modifier.height(8.dp))
                }
                p.audioUrl?.let { url ->
                    AudioPlayer(url = url, onDownload = { onDownload(url, "audio.mp3") })
                    Spacer(Modifier.height(8.dp))
                }
                p.documentUrl?.let { url ->
                    FileItem(
                        url = url,
                        name = p.documentName ?: "File",
                        onDownload = { onDownload(url, p.documentName ?: "file") }
                    )
                    Spacer(Modifier.height(8.dp))
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row {
                        Text(
                            formatDate(p.dateMillis),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(
                            "👁 ${p.views}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (!selectionMode) {
                        Box {
                            IconButton(onClick = { menu = true }) {
                                Icon(
                                    Icons.Default.MoreVert, null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                DropdownMenuItem(
                                    text = { Text("Copy Text") },
                                    leadingIcon = { Icon(Icons.Default.ContentCopy, null) },
                                    onClick = { onCopy(); menu = false }
                                )
                                DropdownMenuItem(
                                    text = { Text("Forward to Saved") },
                                    leadingIcon = { Icon(Icons.Default.Bookmark, null) },
                                    onClick = { onForward(); menu = false }
                                )
                                DropdownMenuItem(
                                    text = { Text("Share") },
                                    leadingIcon = { Icon(Icons.Default.Share, null) },
                                    onClick = { onShare(); menu = false }
                                )
                                DropdownMenuItem(
                                    text = { Text("Open in Telegram") },
                                    leadingIcon = { Icon(Icons.Default.OpenInNew, null) },
                                    onClick = { onOpenTelegram(); menu = false }
                                )
                                DropdownMenuItem(
                                    text = { Text("Multi-select") },
                                    leadingIcon = { Icon(Icons.Default.Checklist, null) },
                                    onClick = { onEnterSelection(); menu = false }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

// ═══════════════════════ Media Components ═══════════════════════
@Composable
fun InlineVideoPlayer(url: String) {
    val context = LocalContext.current
    val exoPlayer = remember {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(url))
            prepare()
            playWhenReady = false
        }
    }
    DisposableEffect(Unit) {
        onDispose { exoPlayer.release() }
    }
    AndroidView(
        factory = { ctx ->
            PlayerView(ctx).apply {
                player = exoPlayer
                useController = true
            }
        },
        modifier = Modifier
            .fillMaxWidth()
            .height(200.dp)
            .clip(RoundedCornerShape(12.dp))
    )
}

@Composable
fun AudioPlayer(url: String, onDownload: () -> Unit) {
    val context = LocalContext.current
    val exoPlayer = remember {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(url))
            prepare()
            playWhenReady = false
        }
    }
    DisposableEffect(Unit) {
        onDispose { exoPlayer.release() }
    }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
            .padding(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = {
            if (exoPlayer.isPlaying) exoPlayer.pause() else exoPlayer.play()
        }) {
            Icon(
                if (exoPlayer.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                contentDescription = "Play/Pause",
                tint = MaterialTheme.colorScheme.primary
            )
        }
        Text(
            "Audio",
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f)
        )
        IconButton(onClick = onDownload) {
            Icon(Icons.Default.Download, contentDescription = "Download", tint = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
fun FileItem(url: String, name: String, onDownload: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Default.Description, null, tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(8.dp))
        Text(
            name,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
            maxLines = 1, overflow = TextOverflow.Ellipsis
        )
        IconButton(onClick = onDownload) {
            Icon(Icons.Default.Download, contentDescription = "Download", tint = MaterialTheme.colorScheme.primary)
        }
    }
}

fun downloadFile(context: Context, url: String, fileName: String) {
    val request = DownloadManager.Request(Uri.parse(url))
        .setTitle(fileName)
        .setDescription("Downloading…")
        .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
        .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
        .setAllowedOverMetered(true)
        .setAllowedOverRoaming(true)

    val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
    manager.enqueue(request)
}

// ═══════════════════════ Saved ═══════════════════════
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun SavedMessagesScreen(vm: AppViewModel) {
    val messages by vm.savedMessages.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    val clip = LocalClipboardManager.current
    val sorted = remember(messages) { messages.sortedByDescending { it.isPinned } }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Text(
            "Saved Messages",
            style = MaterialTheme.typography.headlineMedium,
            modifier = Modifier.padding(20.dp)
        )
        if (messages.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    "No saved messages yet",
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 100.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            items(sorted, key = { it.id }) { m ->
                var menu by remember { mutableStateOf(false) }
                GlassPanel(
                    Modifier.fillMaxWidth().combinedClickable(
                        onClick = { }, onLongClick = { menu = true }
                    )
                ) {
                    Column(Modifier.padding(14.dp)) {
                        if (m.sourceChannel != null && m.sourceMessageId != null) {
                            Surface(
                                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.3f),
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.fillMaxWidth().clickable {
                                    ctx.startActivity(
                                        Intent(
                                            Intent.ACTION_VIEW,
                                            Uri.parse("https://t.me/${m.sourceChannel}/${m.sourceMessageId}")
                                        )
                                    )
                                }
                            ) {
                                Row(
                                    Modifier.padding(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        Icons.Default.Forward, null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        "Forwarded from @${m.sourceChannel} — Go to message",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                            Spacer(Modifier.height(8.dp))
                        }
                        if (m.text.isNotBlank())
                            Text(m.text, style = MaterialTheme.typography.bodyLarge)
                        Spacer(Modifier.height(8.dp))
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                formatDate(m.savedAt),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (m.isPinned)
                                Icon(
                                    Icons.Default.PushPin, null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(14.dp)
                                )
                        }
                    }
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Text(if (m.isPinned) "Unpin" else "Pin") },
                        leadingIcon = { Icon(Icons.Default.PushPin, null) },
                        onClick = { vm.pinSavedMessage(m.id, !m.isPinned); menu = false }
                    )
                    DropdownMenuItem(
                        text = { Text("Copy") },
                        leadingIcon = { Icon(Icons.Default.ContentCopy, null) },
                        onClick = { clip.setText(AnnotatedString(m.text)); menu = false }
                    )
                    DropdownMenuItem(
                        text = { Text("Delete") },
                        leadingIcon = { Icon(Icons.Default.Delete, null, tint = DangerRed) },
                        onClick = { vm.deleteSavedMessage(m); menu = false }
                    )
                }
            }
        }
    }
}

// ═══════════════════════ Lock ═══════════════════════
@Composable
fun LockScreen(onUnlock: () -> Unit, onWipe: () -> Unit) {
    var pin by remember { mutableStateOf("") }
    var error by remember { mutableStateOf(false) }
    val shake = remember { Animatable(0f) }

    if (error) {
        LaunchedEffect(Unit) {
            shake.animateTo(
                1f,
                animationSpec = keyframes {
                    durationMillis = 400
                    0f at 0
                    -10f at 50
                    10f at 100
                    -10f at 150
                    10f at 200
                    0f at 250
                }
            )
            error = false
            pin = ""
        }
    }

    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        val infinite = rememberInfiniteTransition(label = "lock")
        val scale by infinite.animateFloat(
            initialValue = 1f, targetValue = 1.06f,
            animationSpec = infiniteRepeatable(tween(1800), RepeatMode.Reverse),
            label = "lock-scale"
        )
        Icon(
            Icons.Default.Lock, null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(64.dp).scale(scale)
        )
        Spacer(Modifier.height(16.dp))
        Text("Mirror Gram Lock", style = MaterialTheme.typography.headlineMedium)
        Text("Enter 4-digit PIN", style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(24.dp))

        Row(
            Modifier.graphicsLayer { translationX = shake.value },
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            repeat(4) { index ->
                Box(
                    Modifier
                        .size(20.dp)
                        .clip(CircleShape)
                        .background(
                            if (index < pin.length) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.surfaceVariant
                        )
                        .border(
                            1.dp,
                            MaterialTheme.colorScheme.outline.copy(alpha = 0.5f),
                            CircleShape
                        )
                )
            }
        }

        if (error) {
            Spacer(Modifier.height(8.dp))
            Text("Incorrect PIN", color = DangerRed)
        }
        Spacer(Modifier.height(24.dp))

        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            for (row in listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"), listOf("", "0", "←"))) {
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    row.forEach { key ->
                        if (key.isNotEmpty()) {
                            Button(
                                onClick = {
                                    when (key) {
                                        "←" -> { if (pin.isNotEmpty()) pin = pin.dropLast(1) }
                                        else -> {
                                            if (pin.length < 4) {
                                                pin += key
                                                if (pin.length == 4) {
                                                    if (Prefs.emergencyEnabled() && Prefs.verifyEmergencyPin(pin)) {
                                                        onWipe()
                                                    } else if (Prefs.verifyPin(pin)) {
                                                        onUnlock()
                                                    } else {
                                                        error = true
                                                    }
                                                }
                                            }
                                        }
                                    }
                                },
                                modifier = Modifier.size(72.dp),
                                shape = CircleShape,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceVariant
                                )
                            ) {
                                Text(
                                    key,
                                    style = MaterialTheme.typography.headlineMedium.copy(
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                )
                            }
                        } else {
                            Spacer(Modifier.size(72.dp))
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
        }
    }
}

// ═══════════════════════ Settings ═══════════════════════
@Composable
fun SettingsScreen(vm: AppViewModel, currentTheme: String, onThemeChange: (String) -> Unit) {
    var showTheme by remember { mutableStateOf(false) }
    var showPin by remember { mutableStateOf(false) }
    var showEmergencyPin by remember { mutableStateOf(false) }
    var lockEnabled by remember { mutableStateOf(Prefs.lockEnabled()) }
    var emergencyEnabled by remember { mutableStateOf(Prefs.emergencyEnabled()) }

    Column(
        modifier = Modifier.fillMaxSize().statusBarsPadding().padding(20.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Settings", style = MaterialTheme.typography.headlineMedium)

        GlassPanel(Modifier.fillMaxWidth()) {
            Row(
                Modifier.padding(16.dp).fillMaxWidth().clickable { showTheme = true },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.Palette, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text("Theme", style = MaterialTheme.typography.titleMedium)
                    Text(
                        AppThemePreset.byKey(currentTheme).label,
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
                Icon(
                    Icons.Default.ChevronLeft, null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        GlassPanel(Modifier.fillMaxWidth()) {
            Row(
                Modifier.padding(16.dp).fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.Lock, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text("App Lock", style = MaterialTheme.typography.titleMedium)
                    Text(
                        if (lockEnabled) "Enabled (4-digit)" else "Disabled",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
                Switch(
                    checked = lockEnabled,
                    onCheckedChange = { on ->
                        if (on) showPin = true
                        else {
                            Prefs.setLockEnabled(false)
                            Prefs.setPinHash(null)
                            lockEnabled = false
                        }
                    },
                    colors = SwitchDefaults.colors(
                        checkedTrackColor = MaterialTheme.colorScheme.primary
                    )
                )
            }
        }

        GlassPanel(Modifier.fillMaxWidth()) {
            Row(
                Modifier.padding(16.dp).fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.Warning, null, tint = DangerRed)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text("Emergency Wipe PIN", style = MaterialTheme.typography.titleMedium)
                    Text(
                        if (emergencyEnabled) "Enabled (wipes all data on entry)" else "Disabled",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
                Switch(
                    checked = emergencyEnabled,
                    onCheckedChange = { on ->
                        if (on) showEmergencyPin = true
                        else {
                            Prefs.setEmergencyEnabled(false)
                            Prefs.setEmergencyPinHash(null)
                            emergencyEnabled = false
                        }
                    },
                    colors = SwitchDefaults.colors(
                        checkedTrackColor = DangerRed
                    )
                )
            }
        }

        GlassPanel(Modifier.fillMaxWidth()) {
            Row(
                Modifier.padding(16.dp).fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.Storage, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text("Clear Cache", style = MaterialTheme.typography.titleMedium)
                    Text("Saved posts will be deleted", style = MaterialTheme.typography.bodyMedium)
                }
                Button(
                    onClick = vm::clearCache,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary
                    )
                ) { Text("Clear") }
            }
        }

        GlassPanel(Modifier.fillMaxWidth()) {
            Row(
                Modifier.padding(16.dp).fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.DeleteForever, null, tint = DangerRed)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text("Delete All Data", style = MaterialTheme.typography.titleMedium)
                    Text("Channels and posts will be deleted", style = MaterialTheme.typography.bodyMedium)
                }
                Button(
                    onClick = vm::clearAll,
                    colors = ButtonDefaults.buttonColors(containerColor = DangerRed)
                ) { Text("Delete") }
            }
        }

        Spacer(Modifier.height(20.dp))
        Text(
            "Mirror Gram v1.0.0",
            modifier = Modifier.align(Alignment.CenterHorizontally),
            style = MaterialTheme.typography.bodyMedium
        )
    }

    if (showTheme) {
        AlertDialog(
            onDismissRequest = { showTheme = false },
            title = { Text("Choose Theme") },
            text = {
                Column {
                    AppThemePreset.values().forEach { p ->
                        Row(
                            Modifier.fillMaxWidth().clickable {
                                onThemeChange(p.key)
                                Prefs.setTheme(p.key)
                                showTheme = false
                            }.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                Modifier.size(28.dp).clip(CircleShape)
                                    .background(Color(p.primaryLight))
                            )
                            Spacer(Modifier.width(12.dp))
                            Text(
                                p.label,
                                style = MaterialTheme.typography.titleMedium,
                                color = if (currentTheme == p.key) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurface
                            )
                            if (currentTheme == p.key) {
                                Spacer(Modifier.weight(1f))
                                Icon(
                                    Icons.Default.Check, null,
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showTheme = false }) { Text("Close") }
            },
            containerColor = MaterialTheme.colorScheme.surface
        )
    }

    if (showPin) {
        var pin by remember { mutableStateOf("") }
        var confirm by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showPin = false },
            title = { Text("Set Lock PIN") },
            text = {
                Column {
                    OutlinedTextField(
                        value = pin,
                        onValueChange = {
                            if (it.length <= 4 && it.all { c -> c.isDigit() }) pin = it
                        },
                        label = { Text("4-digit PIN") }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword)
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = confirm,
                        onValueChange = {
                            if (it.length <= 4 && it.all { c -> c.isDigit() }) confirm = it
                        },
                        label = { Text("Confirm PIN") }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword)
                    )
                    if (pin.length == 4 && confirm.length == 4 && pin != confirm) {
                        Spacer(Modifier.height(8.dp))
                        Text("PINs don't match", color = DangerRed)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (pin.length == 4 && pin == confirm) {
                            Prefs.setPinHash(Prefs.hashPin(pin))
                            Prefs.setLockEnabled(true)
                            lockEnabled = true
                            showPin = false
                        }
                    },
                    enabled = pin.length == 4 && pin == confirm
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showPin = false }) { Text("Cancel") }
            },
            containerColor = MaterialTheme.colorScheme.surface
        )
    }

    if (showEmergencyPin) {
        var pin by remember { mutableStateOf("") }
        var confirm by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showEmergencyPin = false },
            title = { Text("Set Emergency Wipe PIN") },
            text = {
                Column {
                    Text(
                        "Entering this PIN will immediately wipe all data (channels, messages, settings).",
                        style = MaterialTheme.typography.bodyMedium,
                        color = DangerRed
                    )
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = pin,
                        onValueChange = {
                            if (it.length <= 4 && it.all { c -> c.isDigit() }) pin = it
                        },
                        label = { Text("4-digit Wipe PIN") }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword)
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = confirm,
                        onValueChange = {
                            if (it.length <= 4 && it.all { c -> c.isDigit() }) confirm = it
                        },
                        label = { Text("Confirm Wipe PIN") }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword)
                    )
                    if (pin.length == 4 && confirm.length == 4 && pin != confirm) {
                        Spacer(Modifier.height(8.dp))
                        Text("PINs don't match", color = DangerRed)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (pin.length == 4 && pin == confirm) {
                            Prefs.setEmergencyPinHash(Prefs.hashPin(pin))
                            Prefs.setEmergencyEnabled(true)
                            emergencyEnabled = true
                            showEmergencyPin = false
                        }
                    },
                    enabled = pin.length == 4 && pin == confirm
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showEmergencyPin = false }) { Text("Cancel") }
            },
            containerColor = MaterialTheme.colorScheme.surface
        )
    }
}
