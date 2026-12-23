package de.qspool.clementineremote.ui.browse

import androidx.annotation.DrawableRes
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.qspool.clementineremote.R
import de.qspool.clementineremote.backend.AddAction
import de.qspool.clementineremote.backend.covers.LibraryArtistImages
import de.qspool.clementineremote.backend.database.SongSelectItem
import de.qspool.clementineremote.ui.queue.PlayingBars
import de.qspool.clementineremote.ui.queue.PlayingTitle

/**
 * Where each open level is scrolled to, the top level first, so going back shows the level where
 * it was left. A level just opened starts at the top.
 *
 * @param depth how many levels are open
 */
@Composable
internal fun rememberLevelListState(depth: Int): LazyListState {
    val states = rememberSaveable(saver = LevelListStatesSaver) { mutableListOf<LazyListState>() }
    // Levels closed since are forgotten; levels opened start afresh.
    while (states.size > maxOf(depth, 1)) states.removeAt(states.lastIndex)
    while (states.size < maxOf(depth, 1)) states.add(LazyListState())
    return states.last()
}

/** Keeps each level's first visible item and its offset, across a configuration change. */
private val LevelListStatesSaver = listSaver<MutableList<LazyListState>, Int>(
    save = { states -> states.flatMap { listOf(it.firstVisibleItemIndex, it.firstVisibleItemScrollOffset) } },
    restore = { saved -> saved.chunked(2).map { LazyListState(it[0], it[1]) }.toMutableList() },
)

/**
 * The items of a level: tapping one runs [onClick]. A long press offers the ways to put it on the
 * playlist ([onAdd]), keeping it on this phone ([onKeep], for items it [canKeep]) and selecting it
 * ([onToggle]); while items are selected, it selects or deselects it instead. An artist's songs are
 * under headers for their albums, whose menus offer the same for the whole album, and with
 * [onDownload], downloading it. The list is tagged [tag], for tests.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun BrowseItems(
    shown: BrowseLevel,
    selection: Set<Int>,
    onClick: (Int, SongSelectItem) -> Unit,
    onToggle: (Set<Int>) -> Unit,
    onAdd: (SongSelectItem, AddAction) -> Unit,
    canPlayNext: Boolean,
    tag: String,
    listState: LazyListState = rememberLazyListState(),
    canKeep: (SongSelectItem) -> Boolean = { false },
    onKeep: (SongSelectItem) -> Unit = {},
    onDownload: ((SongSelectItem) -> Unit)? = null,
    /** Rows above the items, such as the library's smart playlists. */
    header: LazyListScope.() -> Unit = {},
) {
    @Composable
    fun Row(index: Int, section: BrowseSection? = null) {
        val item = shown.items[index]
        val ahead = if (shown.kind == ItemKind.ARTIST) {
            shown.items.subList(index + 1, minOf(index + 1 + ARTIST_AHEAD, shown.items.size))
                .map(::artistName)
                .filter { it.isNotEmpty() }
        } else {
            emptyList()
        }
        BrowseRow(
            shown.kind, item, index in selection,
            onClick = { onClick(index, item) },
            onAdd = { onAdd(item, it) },
            canPlayNext = canPlayNext,
            onSelect = { onToggle(setOf(index)) },
            selecting = selection.isNotEmpty(),
            onKeep = if (canKeep(item)) ({ onKeep(item) }) else null,
            compact = section != null,
            // Numbers from several albums, in a year, would be in no order.
            track = if (section?.kind == ItemKind.ALBUM) item.track else 0,
            ahead = ahead,
        )
    }

    LazyColumn(Modifier.fillMaxSize().testTag(tag), state = listState) {
        header()
        if (shown.sections.isEmpty()) {
            items(shown.items.size) { Row(it) }
        }
        shown.sections.forEachIndexed { number, section ->
            stickyHeader {
                var menu by remember { mutableStateOf(false) }
                val songs = section.range.toSet()
                val isAlbum = section.kind == ItemKind.ALBUM
                BrowseSectionHeader(
                    section.item.listTitle,
                    // Without a name, there's no album to have a cover.
                    album = if (isAlbum) section.item.album.orEmpty() else "",
                    artists = listOfNotNull(shown.opened?.listTitle, section.item.artist),
                    songUrl = shown.songUrl(section),
                    ahead = shown.sections.drop(number + 1).take(3).map(shown::songUrl),
                ) {
                    if (selection.isNotEmpty()) {
                        val description = stringResource(R.string.library_select)
                        Checkbox(
                            checked = selection.containsAll(songs),
                            // Selects the rest of the album, or if there's none, deselects it.
                            onCheckedChange = { all -> onToggle(if (all) songs - selection else songs) },
                            modifier = Modifier.semantics { contentDescription = description }.testTag("sectionSelect"),
                        )
                    } else {
                        SectionMenuButton { menu = true }
                    }
                    AddMenu(
                        menu,
                        onDismiss = { menu = false },
                        canPlayNext = canPlayNext,
                        onAdd = { onAdd(section.item, it) },
                        onSelect = { onToggle(songs) },
                        onKeep = if (canKeep(section.item)) ({ onKeep(section.item) }) else null,
                        onDownload = onDownload?.let { download -> { download(section.item) } },
                    )
                }
            }
            items(section.range.count()) { Row(section.range.first + it, section) }
        }
    }
}

/** A song of [section], which stands for its album. */
private fun BrowseLevel.songUrl(section: BrowseSection): String = items[section.range.first].url.orEmpty()

/** These selected items with each of [items] selected if it wasn't, and not if it was. */
internal fun Set<Int>.toggle(items: Set<Int>): Set<Int> = (this - items) + (items - this)

/**
 * The header of an album (or year) in an artist's songs, with an [action] for all of it at its end.
 * It has the cover of [album], if there is one: that of [songUrl], one of its songs, in Clementine's
 * library, or else one on the phone, by any of [artists]. The headers below are of the songs [ahead].
 */
@Composable
internal fun BrowseSectionHeader(
    title: String,
    album: String,
    artists: List<String>,
    songUrl: String = "",
    ahead: List<String> = emptyList(),
    action: @Composable () -> Unit,
) {
    val covers = LocalAlbumCovers.current
    val phoneCover by produceState<ImageBitmap?>(null, covers, album, artists) {
        value = if (album.isEmpty()) null else covers.cover(album, artists)
    }
    val libraryCover by produceState<ImageBitmap?>(null, covers, album, songUrl) {
        value = null
        if (album.isNotEmpty() && songUrl.isNotEmpty()) covers.libraryCover(songUrl, ahead).collect { value = it }
    }
    val cover = libraryCover ?: phoneCover
    // Opaque, as it stays at the top while its songs scroll under it.
    Row(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            // Read together, so it's clear which album the action is for.
            .semantics { isTraversalGroup = true }
            .padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        cover?.let {
            Image(
                it,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.padding(end = 12.dp).size(48.dp).clip(RoundedCornerShape(8.dp)).testTag("sectionCover"),
            )
        }
        Text(
            title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).semantics { heading() }.testTag("sectionTitle"),
        )
        Box { action() }
    }
}

/** Opens the menu of a [BrowseSectionHeader]. */
@Composable
internal fun SectionMenuButton(onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.testTag("sectionMenu")) {
        Icon(painterResource(R.drawable.ic_more_vert), stringResource(R.string.shell_more))
    }
}

/**
 * An item of a level, of [kind]: tapping it runs [onClick]. A long press offers the ways to put
 * it on the playlist ([onAdd]) and, with [onKeep] and [onSelect], keeping it on this phone and
 * selecting it; while [selecting], it runs [onSelect] straight away. A song under a header is
 * [compact], with its [track] number, when it has one (it's over 0). The song playing
 * ([LocalPlayingSong]) is marked, as in the queue.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun BrowseRow(
    kind: ItemKind,
    item: SongSelectItem,
    isSelected: Boolean = false,
    onClick: () -> Unit,
    onAdd: (AddAction) -> Unit,
    canPlayNext: Boolean,
    onSelect: (() -> Unit)? = null,
    selecting: Boolean = false,
    onKeep: (() -> Unit)? = null,
    compact: Boolean = false,
    track: Int = 0,
    ahead: List<String> = emptyList(),
) {
    var menu by remember { mutableStateOf(false) }
    val playing = LocalPlayingSong.current?.takeIf { kind == ItemKind.SONG && it.matches(item) }
    val background = if (isSelected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent
    val modifier = Modifier
        .combinedClickable(
            onClick = onClick,
            onLongClickLabel = stringResource(R.string.shell_more),
            onLongClick = { if (selecting && onSelect != null) onSelect() else menu = true },
        )
        .semantics { selected = isSelected }
    Box {
        if (compact) {
            AlbumSongRow(
                item.listTitle, track, modifier.background(background),
                subtitle = item.listSubtitle.orEmpty(),
                marked = playing != null,
                playing = playing?.isPlaying == true,
            )
        } else {
            ListItem(
                headlineContent = {
                    PlayingTitle(item.listTitle, marked = playing != null, playing = playing?.isPlaying == true)
                },
                supportingContent = item.listSubtitle?.takeIf { it.isNotEmpty() }?.let { subtitle ->
                    { Text(subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                },
                leadingContent = { Leading(kind, item, ahead) },
                colors = ListItemDefaults.colors(containerColor = background),
                modifier = modifier,
            )
        }
        AddMenu(menu, onDismiss = { menu = false }, canPlayNext = canPlayNext, onAdd = onAdd, onSelect = onSelect, onKeep = onKeep)
    }
}

/**
 * A song under its album's header: small, as the header says the rest, but still tall enough to
 * tap. It has its [track] number, or a note where that isn't known (it's 0). The
 * song playing is [marked], moving while it's [playing].
 */
@Composable
internal fun AlbumSongRow(
    title: String,
    track: Int,
    modifier: Modifier = Modifier,
    subtitle: String = "",
    marked: Boolean = false,
    playing: Boolean = marked,
) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 40.dp).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.widthIn(min = 24.dp), contentAlignment = Alignment.Center) {
            if (marked) {
                PlayingBars(
                    playing = playing,
                    color = MaterialTheme.colorScheme.primary,
                    description = stringResource(R.string.queue_playing),
                    modifier = Modifier.size(16.dp).testTag("playingBars"),
                )
            } else if (track > 0) {
                Text(
                    track.toString(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            } else {
                Icon(
                    painterResource(R.drawable.ic_music_note),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyMedium,
                color = if (marked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                fontWeight = if (marked) FontWeight.Medium else null,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle.isNotEmpty()) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** How many upcoming artist rows are requested ahead of a visible row. */
internal const val ARTIST_AHEAD = 10

/** The library artist name of a raw selection value, or empty for unknown / Various artists. */
internal fun artistName(raw: String?): String =
    raw?.takeIf { LibraryArtistImages.isRequestableArtist(it) }.orEmpty()

/** The library artist name of an [ItemKind.ARTIST] item, or empty for unknown / Various artists. */
internal fun artistName(item: SongSelectItem): String = artistName(item.selection?.lastOrNull())

/** A tile for what an item groups; artists show their photo, and search sources their icon. */
@Composable
private fun Leading(kind: ItemKind, item: SongSelectItem, ahead: List<String> = emptyList()) {
    if (kind == ItemKind.ARTIST) {
        ArtistTile(artistName(item), ahead)
        return
    }
    // Key on item.icon too because search provider icons can arrive after item creation.
    val icon = remember(item, item.icon) { item.icon?.asImageBitmap() }
    val drawable = when (kind) {
        ItemKind.ARTIST -> R.drawable.ic_person
        ItemKind.ALBUM, ItemKind.YEAR -> R.drawable.ic_album
        ItemKind.SOURCE, ItemKind.GENRE, ItemKind.SONG -> R.drawable.ic_music_note
    }
    BrowseTile(drawable, playable = kind == ItemKind.SONG, image = icon)
}

/** A circular tile for [artist], showing their photo full-bleed or falling back to [R.drawable.ic_person]. */
@Composable
internal fun ArtistTile(artist: String, ahead: List<String> = emptyList()) {
    val artistImages = LocalArtistImages.current
    val connectionId by artistImages.connectionId.collectAsState()
    val photo by produceState(artistImages.cached(artist), artistImages, artist, connectionId) {
        value = artistImages.cached(artist)
        if (artist.isNotEmpty()) artistImages.image(artist, ahead).collect { value = it }
    }
    BrowseTile(
        R.drawable.ic_person,
        playable = false,
        image = photo,
        fillImage = true,
        imageTag = "artistImage",
    )
}

/** Circular photo of [artist] for an opened artist header, shown only when an image is available. */
@Composable
internal fun ArtistHeaderImage(artist: String, modifier: Modifier = Modifier) {
    val artistImages = LocalArtistImages.current
    val connectionId by artistImages.connectionId.collectAsState()
    val photo by produceState(artistImages.cached(artist), artistImages, artist, connectionId) {
        value = artistImages.cached(artist)
        if (artist.isNotEmpty()) artistImages.image(artist).collect { value = it }
    }
    photo?.let {
        Image(
            it,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = modifier
                .padding(start = 4.dp, end = 8.dp)
                .size(48.dp)
                .clip(CircleShape)
                .testTag("artistHeaderImage"),
        )
    }
}

/**
 * A row's tile: a rounded square for something that plays (a song), a circle for what groups
 * others. It shows [image], if there is one, or else [icon]. With [fillImage], [image] fills the
 * tile full-bleed with [ContentScale.Crop]; otherwise it stays at 24dp (for search provider icons).
 */
@Composable
internal fun BrowseTile(
    @DrawableRes icon: Int,
    playable: Boolean,
    image: ImageBitmap? = null,
    fillImage: Boolean = false,
    imageTag: String? = null,
) {
    val shape = if (playable) RoundedCornerShape(8.dp) else CircleShape
    val size = if (playable) 48.dp else 40.dp
    val background = if (playable) {
        MaterialTheme.colorScheme.surfaceContainerHighest
    } else {
        MaterialTheme.colorScheme.secondaryContainer
    }
    Box(Modifier.size(size).clip(shape).background(background), contentAlignment = Alignment.Center) {
        if (image != null) {
            val imageModifier = (if (fillImage) Modifier.fillMaxSize() else Modifier.size(24.dp))
                .let { if (imageTag != null) it.testTag(imageTag) else it }
            Image(
                image,
                contentDescription = null,
                contentScale = if (fillImage) ContentScale.Crop else ContentScale.Fit,
                modifier = imageModifier,
            )
        } else {
            Icon(painterResource(icon), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/**
 * The bar shown while items are selected: how many, and adding them to the playlist or, with
 * [onDownload], downloading them. Its parts are tagged "[tag]Selection", "[tag]Add" and
 * "[tag]Download".
 */
@Composable
internal fun BrowseSelectionBar(
    count: Int,
    onClear: () -> Unit,
    onAdd: () -> Unit,
    onDownload: (() -> Unit)?,
    tag: String,
) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth().testTag("${tag}Selection")) {
        Row(Modifier.padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClear) {
                Icon(painterResource(R.drawable.ic_close), stringResource(R.string.queue_clear_selection))
            }
            Text(
                pluralStringResource(R.plurals.queue_selected, count, count),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f).padding(start = 8.dp),
            )
            IconButton(onClick = onAdd, modifier = Modifier.testTag("${tag}Add")) {
                Icon(painterResource(R.drawable.ic_add), stringResource(R.string.library_add_to_playlist))
            }
            if (onDownload != null) {
                IconButton(onClick = onDownload, modifier = Modifier.testTag("${tag}Download")) {
                    Icon(painterResource(R.drawable.ic_download), stringResource(R.string.menu_download))
                }
            }
        }
    }
}

/**
 * What to do with all of an opened artist or album: play it, add it to the playlist, or with
 * [onDownload], download it.
 */
@Composable
internal fun OpenedActions(onPlay: () -> Unit, onAdd: () -> Unit, onDownload: (() -> Unit)?, tag: String) {
    // Wraps, for long translations and large text.
    FlowRow(
        Modifier.padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Button(
            onClick = onPlay,
            modifier = Modifier.testTag("${tag}PlayAll"),
            contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
        ) {
            Icon(painterResource(R.drawable.ic_player_play), contentDescription = null, modifier = Modifier.size(18.dp))
            Text(stringResource(R.string.internet_play), modifier = Modifier.padding(start = 8.dp))
        }
        FilledTonalButton(
            onClick = onAdd,
            modifier = Modifier.testTag("${tag}AddAll"),
            contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
        ) {
            Icon(painterResource(R.drawable.ic_add), contentDescription = null, modifier = Modifier.size(18.dp))
            Text(stringResource(R.string.library_add_to_playlist), modifier = Modifier.padding(start = 8.dp))
        }
        if (onDownload != null) {
            FilledTonalIconButton(onClick = onDownload, modifier = Modifier.testTag("${tag}DownloadAll")) {
                Icon(painterResource(R.drawable.ic_download), stringResource(R.string.menu_download))
            }
        }
    }
}
