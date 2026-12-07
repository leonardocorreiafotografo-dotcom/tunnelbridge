package com.tunnelnet

import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.EmojiEmotions
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Photo
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.tunnelnet.client.ControlClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Biblioteca de emojis padrão (sem imagens: são os emojis do próprio Android). */
val EMOJIS = listOf(
    "😀", "😃", "😄", "😁", "😆", "😅", "😂", "🤣", "😊", "🙂", "😉", "😍", "🥰", "😘", "😋", "😜",
    "🤪", "😎", "🤩", "🥳", "🤔", "🤗", "🤭", "😐", "😏", "🙄", "😬", "😌", "😴", "🤤", "😷", "🤒",
    "🤯", "😱", "😨", "😢", "😭", "😤", "😡", "🥺", "😇", "🤠", "🤓", "🧐", "😮", "😲", "🙃", "😶",
    "👍", "👎", "👌", "✌️", "🤞", "🤙", "👏", "🙌", "🙏", "💪", "👋", "🤝", "👀", "🫶", "✋", "👉",
    "❤️", "🧡", "💛", "💚", "💙", "💜", "🖤", "💔", "💕", "💯", "🔥", "✨", "⭐", "🎉", "🎂", "🎁",
    "☀️", "🌙", "⛅", "🌧️", "⚡", "🌊", "🏖️", "🌴", "🍕", "🍔", "☕", "🍺", "🚗", "🏠", "📍", "⏰",
    "✅", "❌", "⚠️", "❓", "❗", "🆘", "📞", "📷", "🔋", "📶", "🛵", "🚶",
)

private fun isOnlyEmoji(s: String): Boolean {
    val x = s.trim()
    return x.isNotEmpty() && x.codePointCount(0, x.length) <= 4 && x.none { it.isLetterOrDigit() }
}

private object PhotoCache { val map = HashMap<String, ImageBitmap>() }

private suspend fun loadPhoto(id: String): ByteArray? = withContext(Dispatchers.IO) {
    ChatStore.photo(id) ?: AppState.photos[id] ?: AppState.meshPhotos[id]
        ?: (if (AppState.clientConnected.value) ControlClient.fetchPhoto(id)?.also { ChatStore.putPhoto(id, it) } else null)
}

// ------------------------------------------------------------------ aba Chat

/** chatId: "" = conversa do grupo; senão o id do membro (conversa privada). */
@Composable
fun ChatTab(onOpen: (String) -> Unit) {
    var sub by remember { mutableIntStateOf(0) }
    Column(Modifier.fillMaxSize().background(Brand.Bg)) {
        SubTabs(listOf(t("chat.tab.group"), t("chat.tab.mesh")), sub) { sub = it }
        if (sub == 0) GroupChatHome(onOpen)
        else Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) { SocialSection(); Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
private fun GroupChatHome(onOpen: (String) -> Unit) {
    val g by Group.current.collectAsState()
    val members by Group.members.collectAsState()
    val group by ChatStore.group.collectAsState()
    val privates by ChatStore.privates.collectAsState()
    val unread by ChatStore.unread.collectAsState()
    var tick by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var invite by remember { mutableStateOf(false) }
    var share by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { while (true) { delay(5000); tick = System.currentTimeMillis() } }
    val list = members.values.sortedWith(compareByDescending<GroupMember> { Group.isOnline(it, tick) }.thenBy { it.name.lowercase() })
    val online = list.count { Group.isOnline(it, tick) }

    LazyColumn(Modifier.fillMaxSize()) {
        item {
            UCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(g?.name ?: "", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                        Text(t("chat.online.count", online + 1, list.size + 1), color = Brand.Green, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                Spacer(Modifier.height(8.dp))
                BigButton(t("invite.addMembers"), { invite = true }, icon = Icons.Filled.PersonAdd, color = Brand.Green)
                Spacer(Modifier.height(6.dp))
                Row(Modifier.fillMaxWidth().clickable { share = true }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.QrCode2, null, tint = Brand.Blue, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(t("share.cta.chat"), color = Brand.Blue, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                }
            }
        }
        item {
            val last = group.lastOrNull()
            ChatRow(
                title = t("chat.group.row"), key = "#group", emoji = "👥",
                preview = last?.let { (if (it.fromId == AppState.deviceId) t("chat.you") else it.from) + ": " + preview(it) } ?: t("chat.group.empty"),
                time = last?.time, unread = unread[""] ?: 0, online = null,
            ) { onOpen("") }
        }
        item {
            Text(t("chat.members", list.size), Modifier.padding(start = 18.dp, top = 12.dp, bottom = 4.dp),
                fontWeight = FontWeight.Bold, color = Brand.Text2, fontSize = 13.sp)
        }
        if (list.isEmpty()) item { UCard { Hint(t("chat.members.none")) } }
        items(list, key = { it.id }) { m ->
            val on = Group.isOnline(m, tick)
            val last = privates[m.id]?.lastOrNull()
            ChatRow(
                title = (if (m.base && on) "📶 " else "") + m.name, key = m.id,
                preview = last?.let { "🔒 " + preview(it) } ?: if (on) t("member.online") else t("member.seen", fmtAgo(m.lastSeen, tick)),
                time = last?.time, unread = unread[m.id] ?: 0, online = on,
            ) { onOpen(m.id) }
        }
        item { Spacer(Modifier.height(16.dp)) }
    }
    if (invite) InviteDialog { invite = false }
    if (share) {
        Dialog(onDismissRequest = { share = false }) {
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Brand.Bg).padding(vertical = 10.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                ShareAppSection()
                TextButton(onClick = { share = false }, modifier = Modifier.align(Alignment.CenterHorizontally)) { Text(t("btn.close")) }
            }
        }
    }
}

private fun preview(m: ChatMsg): String = when {
    m.kind == "buzz" -> "🔔 " + t("chat.buzz")
    m.photoId != null && m.text.isBlank() -> "📷 " + t("notif.photo")
    else -> m.text
}

@Composable
private fun ChatRow(title: String, key: String, emoji: String? = null, preview: String, time: Long?, unread: Int, online: Boolean?, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).background(Color.White).padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AvatarCircle(title, key, 48.dp, online, emoji)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(preview, fontSize = 13.sp, color = Brand.Text2, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Column(horizontalAlignment = Alignment.End) {
            if (time != null) Text(AppState.hhmm(time), fontSize = 11.sp, color = if (unread > 0) Brand.Green else Brand.Grey)
            Spacer(Modifier.height(4.dp))
            Badge(unread)
        }
    }
    HorizontalDivider(Modifier.padding(start = 74.dp), color = Color(0xFFEDF0F5))
}

// ------------------------------------------------------------------ conversa (grupo ou privada)

@Composable
fun ConversationScreen(chatId: String, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val isGroup = chatId.isEmpty()
    val g by Group.current.collectAsState()
    val members by Group.members.collectAsState()
    val groupMsgs by ChatStore.group.collectAsState()
    val privates by ChatStore.privates.collectAsState()
    val hostOn by AppState.hostRunning.collectAsState()
    val cliOn by AppState.clientConnected.collectAsState()
    val meshOn by AppState.meshOn.collectAsState()
    var tick by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(3000); tick = System.currentTimeMillis() } }
    val peer = members[chatId]
    val msgs = if (isGroup) groupMsgs else privates[chatId] ?: emptyList()
    var text by remember { mutableStateOf("") }
    var emoji by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var askDelete by remember { mutableStateOf(false) }
    var viewer by remember { mutableStateOf<ImageBitmap?>(null) }
    var busy by remember { mutableStateOf(false) }
    val canSend = hostOn || cliOn || meshOn
    val hasKey = isGroup || remember(peer?.pub) { Identity.canTalk(chatId) }
    val listState = rememberLazyListState()

    DisposableEffect(chatId) {
        ChatStore.openChat = chatId
        onDispose { ChatStore.openChat = null }
    }
    LaunchedEffect(msgs.size) {
        ChatStore.markRead(chatId)
        msgs.forEach { m -> if (m.fromId.isNotEmpty() && m.fromId != AppState.deviceId) ChatThrottle.noteIncoming(chatId, m.time) }
        if (msgs.isNotEmpty()) listState.scrollToItem(0)
    }
    BackHandler(enabled = emoji) { emoji = false }
    BackHandler(enabled = !emoji) { onBack() }

    fun send(block: () -> Unit) {
        if (!ChatThrottle.tryUse(chatId)) {
            Toast.makeText(ctx, t("chat.throttle", ChatThrottle.waitSeconds(chatId)), Toast.LENGTH_SHORT).show(); return
        }
        scope.launch {
            val err = withContext(Dispatchers.IO) { try { block(); null } catch (e: Exception) { e.message ?: "erro" } }
            if (err != null) Toast.makeText(ctx, t("chat.fail", err), Toast.LENGTH_LONG).show()
        }
    }
    fun sendText(s: String, kind: String = "text") = send {
        if (isGroup) Messenger.sendGroup(s, kind) else Messenger.sendPrivate(chatId, s, kind)
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scope.launch {
            busy = true
            val b = withContext(Dispatchers.IO) { scalePhoto(ctx, uri) }
            busy = false
            if (b != null) { val cap = text.trim(); text = ""; send { Messenger.sendGroup(cap, "text", b) } }
        }
    }

    Column(Modifier.fillMaxSize().background(Color(0xFFEAF0F8))) {
        val online = peer?.let { Group.isOnline(it, tick) } ?: false
        val onlineCount = members.values.count { Group.isOnline(it, tick) } + 1
        TopBar(
            title = if (isGroup) g?.name ?: "" else peer?.name ?: "?",
            subtitle = if (isGroup) t("chat.online.count", onlineCount, members.size + 1)
            else if (online) t("member.online") else peer?.let { t("member.seen", fmtAgo(it.lastSeen, tick)) },
            onBack = onBack,
            leading = { AvatarCircle(if (isGroup) g?.name ?: "" else peer?.name ?: "?", if (isGroup) "#group" else chatId, 38.dp, if (isGroup) null else online, if (isGroup) "👥" else null) },
        ) {
            IconButton(onClick = { sendText(t("chat.buzz.text"), "buzz") }, enabled = canSend && hasKey) {
                Icon(Icons.Filled.NotificationsActive, t("chat.buzz"), tint = Color.White)
            }
            if (!isGroup) {
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, null, tint = Color.White) }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(
                            text = { Text(t("chat.delete")) },
                            leadingIcon = { Icon(Icons.Filled.Delete, null, tint = Brand.Red) },
                            onClick = { menu = false; askDelete = true },
                        )
                    }
                }
            }
        }
        if (!isGroup) {
            Text(
                "🔒 " + t("chat.e2e.note"), Modifier.fillMaxWidth().background(Color(0xFFFFF8E1)).padding(horizontal = 12.dp, vertical = 6.dp),
                fontSize = 11.sp, color = Brand.Amber,
            )
            if (!hasKey) Banner(t("chat.private.noKey"))
        }
        if (!canSend) Banner(t("chat.offline.banner"), Brand.Red)

        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = listState, reverseLayout = true, contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 8.dp)) {
            val rev = msgs.asReversed()
            items(rev.size, key = { i -> rev[i].uid.ifEmpty { "i$i" } }) { i ->
                val m = rev[i]
                val older = rev.getOrNull(i + 1)
                Bubble(m, isGroup, showName = isGroup && (older == null || older.fromId != m.fromId)) { viewer = it }
                if (older == null || dayOf(older.time) != dayOf(m.time)) DayChip(m.time)
            }
            if (msgs.isEmpty()) item { Box(Modifier.fillMaxWidth().padding(30.dp), contentAlignment = Alignment.Center) { Hint(if (isGroup) t("chat.group.empty") else t("chat.private.empty")) } }
        }

        // barra de escrita (padrão WhatsApp)
        if (text.length > ChatThrottle.CHAR_LIMIT - 30) {
            Text("${text.length}/${ChatThrottle.CHAR_LIMIT}", Modifier.fillMaxWidth().padding(horizontal = 16.dp), fontSize = 11.sp, color = Brand.Grey)
        }
        Row(Modifier.fillMaxWidth().padding(6.dp), verticalAlignment = Alignment.Bottom) {
            Row(
                Modifier.weight(1f).clip(RoundedCornerShape(26.dp)).background(Color.White).padding(horizontal = 4.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                IconButton(onClick = { emoji = !emoji }) {
                    Icon(if (emoji) Icons.Filled.Keyboard else Icons.Filled.EmojiEmotions, t("chat.emoji"), tint = Brand.Grey)
                }
                TextField(
                    value = text, onValueChange = { text = it.take(ChatThrottle.CHAR_LIMIT) },
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp), maxLines = 5,
                    placeholder = { Text(t("chat.input"), color = Brand.Grey) },
                    enabled = canSend && hasKey,
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = Color.White, unfocusedContainerColor = Color.White, disabledContainerColor = Color.White,
                        focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent, disabledIndicatorColor = Color.Transparent,
                    ),
                )
                if (isGroup) {
                    IconButton(onClick = { picker.launch("image/*") }, enabled = canSend && !busy) {
                        Icon(Icons.Filled.Photo, t("chat.photo"), tint = Brand.Grey)
                    }
                }
            }
            Spacer(Modifier.width(6.dp))
            Box(
                Modifier.size(50.dp).clip(CircleShape).background(if (text.isNotBlank() && canSend && hasKey) Brand.Blue else Brand.Grey)
                    .clickable(enabled = text.isNotBlank() && canSend && hasKey) { val s = text.trim(); text = ""; sendText(s) },
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.AutoMirrored.Filled.Send, t("chat.send"), tint = Color.White) }
        }
        if (emoji) {
            LazyVerticalGrid(GridCells.Fixed(8), Modifier.fillMaxWidth().height(230.dp).background(Color.White)) {
                items(EMOJIS) { e ->
                    Box(
                        Modifier.size(44.dp).clickable { if (text.length + e.length <= ChatThrottle.CHAR_LIMIT) text += e },
                        contentAlignment = Alignment.Center,
                    ) { Text(e, fontSize = 24.sp) }
                }
            }
        }
    }

    if (askDelete) DeleteChatDialog(peer?.name ?: "?", onCancel = { askDelete = false }) {
        askDelete = false
        ChatStore.deletePrivate(chatId)
        Toast.makeText(ctx, t("chat.deleted"), Toast.LENGTH_SHORT).show()
    }
    viewer?.let { img ->
        Dialog(onDismissRequest = { viewer = null }) {
            Image(img, null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxWidth().clickable { viewer = null })
        }
    }
}

private fun dayOf(ms: Long): Long = java.util.Calendar.getInstance().apply { timeInMillis = ms }.let {
    it.get(java.util.Calendar.YEAR) * 1000L + it.get(java.util.Calendar.DAY_OF_YEAR)
}

@Composable
private fun DayChip(ms: Long) {
    val label = when (dayOf(ms)) {
        dayOf(System.currentTimeMillis()) -> t("day.today")
        dayOf(System.currentTimeMillis() - 86_400_000L) -> t("day.yesterday")
        else -> java.text.SimpleDateFormat("dd/MM/yyyy", java.util.Locale.getDefault()).format(java.util.Date(ms))
    }
    Box(Modifier.fillMaxWidth().padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
        Text(label, Modifier.clip(RoundedCornerShape(8.dp)).background(Color(0xFFDDE6F3)).padding(horizontal = 10.dp, vertical = 3.dp),
            fontSize = 11.sp, color = Brand.Text2)
    }
}

@Composable
private fun Bubble(m: ChatMsg, isGroup: Boolean, showName: Boolean, onOpenPhoto: (ImageBitmap) -> Unit) {
    val mine = m.fromId == AppState.deviceId
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp),
        horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start,
    ) {
        Column(
            Modifier.widthIn(max = 290.dp)
                .clip(RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp, bottomStart = if (mine) 14.dp else 4.dp, bottomEnd = if (mine) 4.dp else 14.dp))
                .background(if (m.kind == "buzz") Color(0xFFFFE9A8) else if (mine) Brand.MyBubble else Color.White)
                .padding(horizontal = 10.dp, vertical = 6.dp),
        ) {
            if (!mine && isGroup && showName) Text(m.from, color = colorOf(m.fromId.ifEmpty { m.from }), fontWeight = FontWeight.Bold, fontSize = 13.sp)
            m.photoId?.let { id -> PhotoView(id, onOpenPhoto); Spacer(Modifier.height(4.dp)) }
            when {
                m.kind == "buzz" -> Text("🔔 " + m.text, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                m.text.isNotBlank() -> Text(m.text, fontSize = if (isOnlyEmoji(m.text)) 36.sp else 15.sp, lineHeight = 20.sp)
            }
            Text(AppState.hhmm(m.time), Modifier.align(Alignment.End), fontSize = 10.sp, color = Brand.Grey)
        }
    }
}

@Composable
private fun PhotoView(id: String, onOpen: (ImageBitmap) -> Unit) {
    var bmp by remember(id) { mutableStateOf(PhotoCache.map[id]) }
    LaunchedEffect(id) {
        var tries = 0
        while (bmp == null && tries < 4) {
            val b = loadPhoto(id)?.let { withContext(Dispatchers.Default) { BitmapFactory.decodeByteArray(it, 0, it.size) } }
            if (b != null) { val ib = b.asImageBitmap(); PhotoCache.map[id] = ib; bmp = ib } else { tries++; delay(1500) }
        }
    }
    val b = bmp
    if (b == null) Box(Modifier.size(200.dp, 140.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xFFE3E8F0)), contentAlignment = Alignment.Center) {
        Text("📷 …", color = Brand.Grey)
    } else Image(b, null, contentScale = ContentScale.Crop, modifier = Modifier.size(220.dp).clip(RoundedCornerShape(10.dp)).clickable { onOpen(b) })
}

/** Excluir conversa privada: só depois de marcar "Tenho certeza". */
@Composable
fun DeleteChatDialog(name: String, onCancel: () -> Unit, onConfirm: () -> Unit) {
    var sure by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onCancel,
        icon = { Icon(Icons.Filled.Delete, null, tint = Brand.Red) },
        title = { Text(t("chat.delete.title")) },
        text = {
            Column {
                Text(t("chat.delete.body", name), fontSize = 14.sp)
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { sure = !sure }) {
                    Checkbox(checked = sure, onCheckedChange = { sure = it })
                    Text(t("chat.delete.sure"), fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        },
        confirmButton = { TextButton(onClick = onConfirm, enabled = sure) { Text(t("chat.delete.btn"), color = if (sure) Brand.Red else Brand.Grey) } },
        dismissButton = { TextButton(onClick = onCancel) { Text(t("btn.cancel")) } },
    )
}
