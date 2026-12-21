package de.qspool.clementineremote.backend.sync

import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.SyncEdit
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.SyncEditKind
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.SyncEditOutcome
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.SyncRefresh
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.SyncRuleState
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.SyncSourceKind
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** Changes to the rules made in Clementine (SYNC_EDITS), and how the phone answers them. */
@RunWith(RobolectricTestRunner::class)
class SyncEditsTest {

    private lateinit var store: SyncStore

    @Before
    fun setUp() {
        store = SyncStore(RuntimeEnvironment.getApplication(), name = null)
    }

    @After
    fun tearDown() {
        store.close()
    }

    private fun keep(sourceId: String, title: String, position: Int = 0): SyncRule {
        val id = store.addRule(
            SyncRule(
                serverId = SERVER, sourceId = sourceId, title = title,
                kind = SyncSourceKind.SYNC_SOURCE_KIND_ALBUM, refreshPolicy = RefreshPolicy.NEVER,
                position = position,
            )
        )
        return store.rule(id)!!
    }

    private fun add(editId: String, sourceId: String, title: String, kind: SyncSourceKind) =
        SyncEdit.newBuilder()
            .setEditId(editId)
            .setKind(SyncEditKind.SYNC_EDIT_KIND_ADD_RULE)
            .setRule(SyncRuleState.newBuilder().setSourceId(sourceId).setTitle(title).setKind(kind))
            .build()

    private fun remove(editId: String, rule: SyncRule, baseRevision: Long = rule.revision) =
        SyncEdit.newBuilder()
            .setEditId(editId)
            .setKind(SyncEditKind.SYNC_EDIT_KIND_REMOVE_RULE)
            .setRuleId(rule.ruleId)
            .setBaseRevision(baseRevision)
            .build()

    private fun change(editId: String, rule: SyncRule, settings: SyncRuleState.Builder) =
        SyncEdit.newBuilder()
            .setEditId(editId)
            .setKind(SyncEditKind.SYNC_EDIT_KIND_CHANGE_RULE)
            .setRuleId(rule.ruleId)
            .setBaseRevision(rule.revision)
            .setRule(settings)
            .build()

    private fun applyAll(vararg edits: SyncEdit) = applySyncEdits(store, SERVER, edits.toList(), NOW)

    @Test
    fun addsARuleAfterTheOthers() {
        keep("library/album/Radiohead/OK%20Computer", "OK Computer")

        val applied = applyAll(add("edit_1", "playlist/7", "Running", SyncSourceKind.SYNC_SOURCE_KIND_PLAYLIST))

        val result = applied.results.single()
        assertEquals("edit_1", result.editId)
        assertEquals(SyncEditOutcome.SYNC_EDIT_OUTCOME_APPLIED, result.outcome)
        assertTrue(applied.needsSync)
        val rules = store.rules(SERVER)
        assertEquals(listOf("OK Computer", "Running"), rules.map { it.title })
        assertEquals(rules[1].ruleId, result.ruleId)
        assertTrue(result.ruleId.startsWith("rule_"))
        // As the phone keeps playlists it's asked to.
        assertEquals(RefreshPolicy.ON_CONNECT, rules[1].refreshPolicy)
    }

    @Test
    fun addingASourceAlreadyKeptChangesNothing() {
        val kept = keep("playlist/7", "Running")

        val applied = applyAll(add("edit_1", "playlist/7", "Running", SyncSourceKind.SYNC_SOURCE_KIND_PLAYLIST))

        assertEquals(SyncEditOutcome.SYNC_EDIT_OUTCOME_ALREADY_KEPT, applied.results.single().outcome)
        assertEquals(kept.ruleId, applied.results.single().ruleId)
        assertFalse(applied.needsSync)
        assertEquals(1, store.rules(SERVER).size)
    }

    @Test
    fun removesARule() {
        val kept = keep("playlist/7", "Running")

        val applied = applyAll(remove("edit_1", kept))

        assertEquals(SyncEditOutcome.SYNC_EDIT_OUTCOME_APPLIED, applied.results.single().outcome)
        assertEquals(listOf(kept.id), applied.removed.map { it.id })
        assertFalse(applied.needsSync)
        assertTrue(store.rules(SERVER).isEmpty())
    }

    @Test
    fun leavesARuleChangedOnThePhone() {
        val kept = keep("playlist/7", "Running")
        store.updateRule(kept.copy(limitItems = 50))

        val applied = applyAll(remove("edit_1", kept, baseRevision = kept.revision))

        assertEquals(SyncEditOutcome.SYNC_EDIT_OUTCOME_CHANGED_ON_CLIENT, applied.results.single().outcome)
        assertTrue(applied.removed.isEmpty())
        assertNotNull(store.rule(kept.id))
    }

    @Test
    fun answersForARuleThatIsGone() {
        val kept = keep("playlist/7", "Running")
        store.removeRule(kept.id)

        val applied = applyAll(remove("edit_1", kept))

        assertEquals(SyncEditOutcome.SYNC_EDIT_OUTCOME_RULE_GONE, applied.results.single().outcome)
    }

    @Test
    fun changesOnlyTheSettingsGiven() {
        val kept = keep("playlist/7", "Running")
        store.updateRule(kept.copy(limitBytes = 1_000_000))
        val current = store.rule(kept.id)!!

        val applied = applyAll(
            change(
                "edit_1", current,
                SyncRuleState.newBuilder().setRefresh(SyncRefresh.SYNC_REFRESH_ON_CONNECT).setLimitItems(20),
            )
        )

        assertEquals(SyncEditOutcome.SYNC_EDIT_OUTCOME_APPLIED, applied.results.single().outcome)
        assertTrue(applied.needsSync)
        val changed = store.rule(kept.id)!!
        assertEquals(RefreshPolicy.ON_CONNECT, changed.refreshPolicy)
        assertEquals(20, changed.limitItems)
        assertEquals(1_000_000L, changed.limitBytes)
        assertEquals(current.revision + 1, changed.revision)
        assertEquals("Running", changed.title)
    }

    @Test
    fun answersARepeatTheSameWithoutApplyingItAgain() {
        val first = applyAll(add("edit_1", "playlist/7", "Running", SyncSourceKind.SYNC_SOURCE_KIND_PLAYLIST))
        val rule = store.rules(SERVER).single()
        // Removed on the phone, and then the same change arrives again.
        store.removeRule(rule.id)

        val again = applyAll(add("edit_1", "playlist/7", "Running", SyncSourceKind.SYNC_SOURCE_KIND_PLAYLIST))

        assertEquals(first.results, again.results)
        assertFalse(again.needsSync)
        assertTrue(store.rules(SERVER).isEmpty())
    }

    @Test
    fun refusesChangesItCantMakeSenseOf() {
        val noId = add("", "playlist/7", "Running", SyncSourceKind.SYNC_SOURCE_KIND_PLAYLIST)
        val noKind = SyncEdit.newBuilder().setEditId("edit_2").build()
        val noSource = add("edit_3", "", "Running", SyncSourceKind.SYNC_SOURCE_KIND_PLAYLIST)

        val applied = applyAll(noId, noKind, noSource)

        assertEquals(
            List(3) { SyncEditOutcome.SYNC_EDIT_OUTCOME_REFUSED },
            applied.results.map { it.outcome },
        )
        assertTrue(store.rules(SERVER).isEmpty())
        assertNull(store.appliedEdit(SERVER, ""))
    }

    @Test
    fun appliesInOrder() {
        val applied = applyAll(
            add("edit_1", "playlist/7", "Running", SyncSourceKind.SYNC_SOURCE_KIND_PLAYLIST),
            add("edit_2", "playlist/7", "Running", SyncSourceKind.SYNC_SOURCE_KIND_PLAYLIST),
        )

        assertEquals(
            listOf(SyncEditOutcome.SYNC_EDIT_OUTCOME_APPLIED, SyncEditOutcome.SYNC_EDIT_OUTCOME_ALREADY_KEPT),
            applied.results.map { it.outcome },
        )
        assertEquals(applied.results[0].ruleId, applied.results[1].ruleId)
    }

    @Test
    fun remembersOnlyTheLastAnswers() {
        for (i in 0..SyncStore.MAX_APPLIED_EDITS) {
            store.rememberEdit(
                SERVER, "edit_$i", AppliedEdit(SyncEditOutcome.SYNC_EDIT_OUTCOME_RULE_GONE, ""), NOW + i,
            )
        }

        assertNull(store.appliedEdit(SERVER, "edit_0"))
        assertNotNull(store.appliedEdit(SERVER, "edit_1"))
        assertNotNull(store.appliedEdit(SERVER, "edit_${SyncStore.MAX_APPLIED_EDITS}"))
    }

    private companion object {
        const val SERVER = "server-1"
        const val NOW = 1_766_300_000_000L
    }
}
