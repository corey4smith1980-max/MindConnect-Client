package com.ismartcoding.plain.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import com.ismartcoding.plain.features.chat.peer.PeerStatusClient
import com.ismartcoding.plain.ui.platform.system.getIcon
import com.ismartcoding.plain.i18n.Res
import com.ismartcoding.plain.i18n.local_chat
import com.ismartcoding.plain.i18n.local_chat_desc
import com.ismartcoding.plain.i18n.support_chat_live_counts
import com.ismartcoding.plain.i18n.support_chat_live_lede
import com.ismartcoding.plain.i18n.support_chat_live_title
import com.ismartcoding.plain.i18n.support_chat_section_assistant
import com.ismartcoding.plain.i18n.support_chat_section_channels
import com.ismartcoding.plain.i18n.support_chat_section_devices
import com.ismartcoding.plain.ui.base.BottomSpace
import com.ismartcoding.plain.ui.base.TopSpace
import com.ismartcoding.plain.ui.base.VerticalSpace
import com.ismartcoding.plain.ui.base.pullrefresh.PullToRefresh
import com.ismartcoding.plain.ui.base.pullrefresh.RefreshContentState
import com.ismartcoding.plain.ui.base.pullrefresh.rememberRefreshLayoutState
import com.ismartcoding.plain.ui.base.pullrefresh.setRefreshState
import com.ismartcoding.plain.ui.media.extensions.collectAsStateValue
import com.ismartcoding.plain.ui.navigation.Routing
import com.ismartcoding.plain.ui.navigation.MainNavScaffold
import com.ismartcoding.plain.ui.chat.components.CreateChannelDialog
import com.ismartcoding.plain.ui.chat.components.PeerListItem
import com.ismartcoding.plain.ui.resources.Res as UiRes
import com.ismartcoding.plain.ui.resources.bot as ui_drawable_bot
import com.ismartcoding.plain.ui.resources.hash as ui_drawable_hash
import org.jetbrains.compose.resources.stringResource

/**
 * MindCore-Desk "Support Chat live" — branded session/device list.
 * Same reachability as upstream chat list; presented as a polished live support chat.
 */
@Composable
fun ChatListPage(
    navController: NavHostController,
    peerVM: PeerViewModel,
    channelVM: ChannelViewModel,
    onTabSelected: ((Int) -> Unit)? = null,
    observeUpdates: Boolean = true,
) {
    val local = com.ismartcoding.plain.ui.navigation.LocalContentSource.current is com.ismartcoding.plain.rust.graphql.ContentSource.Local
    val allPeers = peerVM.peerList.collectAsStateValue()
    val latestChats by peerVM.latestChats.collectAsState()
    LaunchedEffect(peerVM, observeUpdates) { if (observeUpdates) peerVM.observe() }
    LaunchedEffect(channelVM, observeUpdates) { if (observeUpdates) channelVM.observe() }
    val refreshState = rememberRefreshLayoutState {
        if (local) PeerStatusClient.reconnectNow("chat_list_pull_refresh")
        peerVM.load()
        channelVM.load()
        setRefreshState(RefreshContentState.Finished)
    }
    val channels = sortChatChannels(channelVM.channels.collectAsStateValue(), latestChats)

    MainNavScaffold(
        selectedIndex = 1,
        onTabSelected = onTabSelected,
        topBar = { TopBarChat(navController, onCreateChannel = { channelVM.showCreateChannelDialog.value = true }) },
    ) { paddingValues ->
        PullToRefresh(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xFF070B1A))
                .padding(top = paddingValues.calculateTopPadding()),
            refreshLayoutState = refreshState
        ) {
            LazyColumn(modifier = Modifier.fillMaxSize()) {
                item { TopSpace() }
                item {
                    SupportChatHeroBanner(
                        deviceCount = allPeers.size,
                        channelCount = channels.size,
                    )
                    VerticalSpace(12.dp)
                }
                item {
                    SectionLabel(stringResource(Res.string.support_chat_section_assistant))
                    VerticalSpace(6.dp)
                    PeerListItem(
                        title = stringResource(Res.string.local_chat),
                        desc = stringResource(Res.string.local_chat_desc),
                        icon = UiRes.drawable.ui_drawable_bot,
                        latestChat = latestChats["local"],
                        onClick = { navController.navigate(Routing.Chat("peer:local")) })
                    VerticalSpace(8.dp)
                }
                if (channels.isNotEmpty()) {
                    item {
                        SectionLabel(stringResource(Res.string.support_chat_section_channels))
                        VerticalSpace(6.dp)
                    }
                    items(items = channels, key = { it.id }) { channel ->
                        PeerListItem(
                            title = channel.name,
                            desc = "",
                            icon = UiRes.drawable.ui_drawable_hash,
                            latestChat = latestChats[channel.id],
                            onClick = {
                                navController.navigate(Routing.Chat("channel:${channel.id}"))
                            },
                        )
                        VerticalSpace(8.dp)
                    }
                }
                if (allPeers.isNotEmpty()) {
                    item {
                        SectionLabel(stringResource(Res.string.support_chat_section_devices))
                        VerticalSpace(6.dp)
                    }
                    items(items = allPeers, key = { it.id }) { peer ->
                        PeerListItem(
                            title = peer.name,
                            desc = peer.ip,
                            icon = peer.deviceType.getIcon(),
                            online = peer.online,
                            latestChat = latestChats[peer.id],
                            peerId = peer.id,
                            onDelete = { peerVM.removePeer(it) },
                            onClick = { navController.navigate(Routing.Chat("peer:${peer.id}")) },
                        )
                        VerticalSpace(8.dp)
                    }
                }
                item { BottomSpace(paddingValues) }
            }
        }

        CreateChannelDialog(
            channelVM.showCreateChannelDialog,
            onConfirm = {
                channelVM.createChannel(it)
            })
    }
}

@Composable
private fun SupportChatHeroBanner(deviceCount: Int, channelCount: Int) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(
                Brush.linearGradient(
                    listOf(Color(0xFF00B4F0), Color(0xFF7B2FF7), Color(0xFFC020E8)),
                ),
            )
            .padding(1.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(15.dp))
                .background(Color(0xFF0F1430))
                .padding(horizontal = 16.dp, vertical = 14.dp),
        ) {
            Text(
                text = stringResource(Res.string.support_chat_live_title),
                color = Color.White,
                fontWeight = FontWeight.Bold,
                fontSize = 18.sp,
            )
            Text(
                text = stringResource(Res.string.support_chat_live_lede),
                color = Color(0xFFD1D5DB),
                fontSize = 13.sp,
                modifier = Modifier.padding(top = 4.dp, bottom = 10.dp),
            )
            Text(
                text = stringResource(
                    Res.string.support_chat_live_counts,
                    deviceCount,
                    channelCount,
                ),
                color = Color(0xFF00C2FF),
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text.uppercase(),
        color = Color(0xFF9CA3AF),
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.8.sp,
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 2.dp),
    )
}
