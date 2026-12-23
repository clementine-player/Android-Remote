package de.qspool.clementineremote.ui.search

import android.content.res.Resources
import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.qspool.clementineremote.R
import de.qspool.clementineremote.backend.AddAction
import de.qspool.clementineremote.backend.database.SongSelectItem
import de.qspool.clementineremote.ui.browse.ARTIST_AHEAD
import de.qspool.clementineremote.ui.browse.ArtistHeaderImage
import de.qspool.clementineremote.ui.browse.BrowseItems
import de.qspool.clementineremote.ui.browse.BrowseLevel
import de.qspool.clementineremote.ui.browse.BrowseRow
import de.qspool.clementineremote.ui.browse.BrowseSelectionBar
import de.qspool.clementineremote.ui.browse.ItemKind
import de.qspool.clementineremote.ui.browse.OpenedActions
import de.qspool.clementineremote.ui.browse.artistName
import de.qspool.clementineremote.ui.browse.toggle

/** A section of search results. */
enum class SearchSection(@StringRes val title: Int, val kind: ItemKind) {
    SONGS(R.string.search_songs, ItemKind.SONG),
    ARTISTS(R.string.search_artists, ItemKind.ARTIST),
    ALBUMS(R.string.search_albums, ItemKind.ALBUM),
    STATIONS(R.string.search_stations, ItemKind.SONG),
    OTHERS(R.string.search_other_matches, ItemKind.SONG);

    fun items(sections: SearchSections) = when (this) {
        SONGS -> sections.songs
        ARTISTS -> sections.artists
        ALBUMS -> sections.albums
        STATIONS -> sections.stations
        OTHERS -> sections.others
    }
}

/** A page opened from search results: all of a section, or what's in an artist or album. */
sealed interface SearchPage {
    data class All(val section: SearchSection) : SearchPage

    data class Opened(val level: BrowseLevel) : SearchPage
}

/** Search results in sections, and the pages opened from them; the last is shown. */
data class SearchResults(
    val sections: SearchSections = SearchSections(),
    val pages: List<SearchPage> = emptyList(),
) {
    fun seeAll(section: SearchSection) = copy(pages = pages + SearchPage.All(section))

    fun opened(level: BrowseLevel) = copy(pages = pages + SearchPage.Opened(level))

    /** Closes the page shown; null at the sections. */
    fun back(): SearchResults? = if (pages.isEmpty()) null else copy(pages = pages.dropLast(1))
}

/**
 * The list's key for each of [results] in [section]: its section and selection, and how many
 * before it had the same. Two results can have the same selection, such as two copies of a song
 * in one album, and a list's keys must differ.
 */
internal fun uniqueKeys(section: SearchSection, results: List<SearchItem>): List<Triple<SearchSection, List<String>, Int>> {
    val seen = mutableMapOf<List<String>, Int>()
    return results.map { result ->
        val copies = seen[result.selection] ?: 0
        seen[result.selection] = copies + 1
        Triple(section, result.selection, copies)
    }
}

/** How many of each section show before See all. */
private const val SHOWN = 4

/**
 * Search results: their sections, or the page opened from them. Tapping a song or station plays
 * it, or adds it to the playlist ([onOpen]); an artist or album opens ([onOpen] too); See all shows
 * all of a section. A long press offers the other ways to put it on the playlist ([onAdd]); on a page, it
 * also offers selecting items to add, or with [onDownload], download.
 * The sections are tagged "[tag]Sections", a page's list "[tag]Results", for tests.
 *
 * @param icon a provider's icon, by its name
 */
@Composable
internal fun SearchResultsContent(
    results: SearchResults,
    icon: (String) -> Bitmap?,
    onOpen: (SongSelectItem) -> Unit,
    onSeeAll: (SearchSection) -> Unit,
    onBack: () -> Unit,
    onPlay: (SongSelectItem) -> Unit,
    onAdd: (List<SongSelectItem>, AddAction) -> Unit,
    onDownload: ((List<SongSelectItem>) -> Unit)?,
    tag: String,
    modifier: Modifier = Modifier,
    canPlayNext: Boolean = false,
) {
    val resources = LocalResources.current
    BackHandler(results.pages.isNotEmpty(), onBack)
    when (val page = results.pages.lastOrNull()) {
        null -> Sections(results.sections, icon, onOpen, onSeeAll, onAdd, canPlayNext, tag, modifier)
        is SearchPage.All -> {
            val level = BrowseLevel(
                null,
                page.section.kind,
                page.section.items(results.sections).map { it.toSongSelectItem(resources, page.section, icon) },
            )
            Page(level, resources.getString(page.section.title), opened = null, onOpen, onBack, onPlay, onAdd, onDownload, canPlayNext, tag, modifier)
        }
        is SearchPage.Opened ->
            Page(page.level, page.level.opened?.listTitle.orEmpty(), page.level.opened, onOpen, onBack, onPlay, onAdd, onDownload, canPlayNext, tag, modifier)
    }
}

/** The best match, then the first few of each section. */
@Composable
private fun Sections(
    sections: SearchSections,
    icon: (String) -> Bitmap?,
    onOpen: (SongSelectItem) -> Unit,
    onSeeAll: (SearchSection) -> Unit,
    onAdd: (List<SongSelectItem>, AddAction) -> Unit,
    canPlayNext: Boolean,
    tag: String,
    modifier: Modifier,
) {
    val resources = LocalResources.current
    val top = sections.top
    val topSection = SearchSection.entries.firstOrNull { it.items(sections).firstOrNull() == top }
    LazyColumn(modifier.fillMaxSize().testTag("${tag}Sections")) {
        if (top != null && topSection != null) {
            item(key = "top") { Header(stringResource(R.string.search_top_result)) }
            item(key = "topItem") {
                // Include providerIcon in remember() because station icons arrive asynchronously after results.
                val providerIcon = if (topSection == SearchSection.STATIONS) icon(top.source) else null
                val item = remember(top, providerIcon) {
                    top.toSongSelectItem(resources, topSection, icon, topMeta = true)
                }
                BrowseRow(
                    topSection.kind, item,
                    onClick = { onOpen(item) },
                    onAdd = { onAdd(listOf(item), it) },
                    canPlayNext = canPlayNext,
                )
            }
        }
        for (section in SearchSection.entries) {
            val all = section.items(sections)
            // The top result shows once, above.
            val shown = if (top != null && all.firstOrNull() == top) all.drop(1) else all
            if (shown.isEmpty()) {
                continue
            }
            item(key = section) {
                Header(stringResource(section.title), seeAll = if (shown.size > SHOWN) ({ onSeeAll(section) }) else null)
            }
            val first = shown.take(SHOWN)
            val keys = uniqueKeys(section, first)
            itemsIndexed(first, key = { index, _ -> keys[index] }) { index, result ->
                // Re-resolve when providerIcon arrives so station tiles update from placeholders.
                val providerIcon = if (section == SearchSection.STATIONS) icon(result.source) else null
                val item = remember(result, providerIcon) { result.toSongSelectItem(resources, section, icon) }
                val ahead = if (section == SearchSection.ARTISTS) {
                    first.subList(index + 1, minOf(index + 1 + ARTIST_AHEAD, first.size))
                        .map { artistName(it.name) }
                        .filter { it.isNotEmpty() }
                } else {
                    emptyList()
                }
                BrowseRow(
                    section.kind, item,
                    onClick = { onOpen(item) },
                    onAdd = { onAdd(listOf(item), it) },
                    canPlayNext = canPlayNext,
                    ahead = ahead,
                )
            }
        }
    }
}

@Composable
private fun Header(title: String, seeAll: (() -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f).semantics { heading() },
        )
        if (seeAll != null) {
            val description = stringResource(R.string.search_see_all_of, title)
            TextButton(onClick = seeAll, modifier = Modifier.semantics { contentDescription = description }) {
                Text(stringResource(R.string.search_see_all))
            }
        }
    }
}

/**
 * A page of results: its title, how many, and for an [opened] artist or album, what to do with
 * all of it; then its items, which can be selected.
 */
@Composable
private fun Page(
    level: BrowseLevel,
    title: String,
    opened: SongSelectItem?,
    onOpen: (SongSelectItem) -> Unit,
    onBack: () -> Unit,
    onPlay: (SongSelectItem) -> Unit,
    onAdd: (List<SongSelectItem>, AddAction) -> Unit,
    onDownload: ((List<SongSelectItem>) -> Unit)?,
    canPlayNext: Boolean,
    tag: String,
    modifier: Modifier,
) {
    // Preserve selection across rotation and drop stale indices if the result page shrinks.
    var selection by rememberSaveable(
        level.opened?.url,
        level.opened?.listTitle,
        level.items.size,
        stateSaver = SearchSelectionSaver,
    ) { mutableStateOf(emptySet()) }
    val selected = level.items.filterIndexed { index, _ -> index in selection }
    LaunchedEffect(selected.isEmpty(), selection.isEmpty()) {
        if (selection.isNotEmpty() && selected.isEmpty()) {
            selection = emptySet()
        }
    }
    Column(modifier.fillMaxSize()) {
        if (selected.isNotEmpty()) {
            BrowseSelectionBar(
                count = selected.size,
                onClear = { selection = emptySet() },
                onAdd = {
                    onAdd(selected, AddAction.APPEND)
                    selection = emptySet()
                },
                onDownload = onDownload?.let { download ->
                    {
                        download(selected)
                        selection = emptySet()
                    }
                },
                tag = tag,
            )
        } else {
            Column(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 4.dp, end = 16.dp)) {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("${tag}Back")) {
                        Icon(painterResource(R.drawable.ic_arrow_back), stringResource(R.string.library_back))
                    }
                    if (opened != null && level.openedKind == ItemKind.ARTIST) {
                        ArtistHeaderImage(artistName(opened))
                    }
                    Column(Modifier.weight(1f).padding(start = 4.dp, top = 8.dp, bottom = 8.dp)) {
                        Text(
                            title,
                            style = MaterialTheme.typography.headlineSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.semantics { heading() }.testTag("${tag}Title"),
                        )
                        Text(
                            pluralStringResource(
                                // A section's can be stations, or of several kinds.
                                if (opened != null) level.kind.counted else R.plurals.number_items,
                                level.items.size,
                                level.items.size,
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (opened != null) {
                    OpenedActions(
                        onPlay = { onPlay(opened) },
                        onAdd = { onAdd(listOf(opened), AddAction.APPEND) },
                        onDownload = onDownload?.let { download -> { download(listOf(opened)) } },
                        tag = tag,
                    )
                }
            }
        }
        BrowseItems(
            level,
            selection,
            onClick = { index, item ->
                if (selected.isEmpty()) {
                    onOpen(item)
                } else {
                    selection = selection.toggle(setOf(index))
                }
            },
            onToggle = { selection = selection.toggle(it) },
            onAdd = { item, action -> onAdd(listOf(item), action) },
            canPlayNext = canPlayNext,
            tag = "${tag}Results",
            onDownload = onDownload?.let { download -> { download(listOf(it)) } },
        )
    }
}

private val SearchSelectionSaver = listSaver<Set<Int>, Int>(
    save = { it.toList() },
    restore = { it.toSet() },
)

/**
 * [this] as an item to show and open, in [section]: its second line says whose it is, or for the
 * [topMeta] top result, what it is too.
 */
internal fun SearchItem.toSongSelectItem(
    resources: Resources,
    section: SearchSection,
    icon: (String) -> Bitmap?,
    topMeta: Boolean = false,
): SongSelectItem {
    val unknown = resources.getString(R.string.unknown)
    val artist = artist.ifEmpty { unknown }
    val subtitle = when {
        topMeta -> when (section) {
            SearchSection.SONGS, SearchSection.OTHERS -> resources.getString(R.string.search_top_song, artist)
            SearchSection.ARTISTS -> resources.getString(R.string.search_top_artist)
            SearchSection.ALBUMS -> resources.getString(R.string.search_top_album, artist)
            SearchSection.STATIONS -> resources.getString(R.string.search_top_station, source)
        }
        else -> when (section) {
            SearchSection.SONGS, SearchSection.OTHERS -> "$artist / ${album.ifEmpty { unknown }}"
            SearchSection.ARTISTS -> resources.getQuantityString(R.plurals.queue_songs, count ?: 0, count ?: 0)
            SearchSection.ALBUMS -> artist
            SearchSection.STATIONS -> source
        }
    }
    val result = this
    return SongSelectItem().apply {
        level = result.selection.size - 1
        selection = result.selection.toTypedArray()
        url = result.url
        listTitle = result.name.ifEmpty { unknown }
        listSubtitle = subtitle
        if (section == SearchSection.STATIONS) {
            this.icon = icon(result.source)
        }
    }
}
