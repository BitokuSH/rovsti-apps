package dev.rosty.phone

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import android.telephony.TelephonyManager
import dev.rosty.core.Outcome
import dev.rosty.core.Rust
import dev.rosty.core.getOrNull
import dev.rosty.core.log.RostyLog
import dev.rosty.core.map
import dev.rosty.core.model.chat.CallReminderRequest
import dev.rosty.core.model.chat.ReminderSlot
import dev.rosty.core.model.phone.LocaleTime
import dev.rosty.core.model.phone.NumberKind
import dev.rosty.core.model.phone.TelUriRequest
import dev.rosty.core.model.phone.WireCallState
import dev.rosty.core.model.shared.InferHomeCcRequest
import dev.rosty.core.model.shared.NumberForm
import dev.rosty.core.model.shared.RenderRequest
import dev.rosty.core.model.wa.CallSummary
import dev.rosty.core.model.wa.WaIds
import dev.rosty.core.ops.ChatOps
import dev.rosty.core.ops.ContactsOps
import dev.rosty.core.ops.NativeChatOps
import dev.rosty.core.ops.NativeContactsOps
import dev.rosty.core.ops.NativePeopleOps
import dev.rosty.core.ops.NativePhoneOps
import dev.rosty.core.ops.NativeQrOps
import dev.rosty.core.ops.NativeSearchOps
import dev.rosty.core.ops.NativeSharedOps
import dev.rosty.core.ops.NativeWaIdBookOps
import dev.rosty.core.ops.PhoneOps
import dev.rosty.core.ops.QrOps
import dev.rosty.core.ops.SearchOps
import dev.rosty.core.ops.SharedOps
import dev.rosty.core.ops.WaIdentityBook
import dev.rosty.people.AvatarResolver
import dev.rosty.people.LiveWaNames
import dev.rosty.people.MemoryLiveNameStore
import dev.rosty.people.PeopleIdentitySource
import dev.rosty.people.PeopleSource
import dev.rosty.people.PeopleSources
import dev.rosty.people.ProviderSource
import dev.rosty.people.WaFullPictures
import dev.rosty.people.sync.PeopleStore
import dev.rosty.people.sync.PeopleSyncRunner
import dev.rosty.phone.data.AndroidCallLauncher
import dev.rosty.phone.data.BlockRepo
import dev.rosty.phone.data.CallLauncher
import dev.rosty.phone.data.CallPlacer
import dev.rosty.phone.data.DeviceLocaleTime
import dev.rosty.phone.data.FileNameMemory
import dev.rosty.phone.data.NumberDisplay
import dev.rosty.phone.data.People
import dev.rosty.phone.data.PeopleIndex
import dev.rosty.phone.data.PhoneStore
import dev.rosty.phone.data.RecentsRepository
import dev.rosty.phone.data.SimState
import dev.rosty.phone.data.SpeedDial
import dev.rosty.phone.data.liveCalls
import dev.rosty.phone.details.CallDetailsTarget
import dev.rosty.phone.details.CallDetailsViewModel
import dev.rosty.phone.details.PersonSheetViewModel
import dev.rosty.phone.details.PersonTarget
import dev.rosty.phone.incall.CoreInCallBackend
import dev.rosty.phone.incall.InCallBackend
import dev.rosty.phone.incall.InCallViewModel
import dev.rosty.phone.incall.RepoInCallBlocker
import dev.rosty.phone.incall.StoreInCallNotes
import dev.rosty.phone.incall.ToneMemory
import dev.rosty.phone.incoming.CallSource
import dev.rosty.phone.incoming.CoreIncomingBackend
import dev.rosty.phone.incoming.IncomingBackend
import dev.rosty.phone.incoming.IncomingViewModel
import dev.rosty.phone.incoming.NamedCallSource
import dev.rosty.phone.incoming.RegistryCallSource
import dev.rosty.phone.notes.NotesViewModel
import dev.rosty.phone.people.PhonePeopleSyncWorker
import dev.rosty.phone.people.StandalonePeople
import dev.rosty.phone.recording.PlayerEngine
import dev.rosty.phone.recording.RecordingLibrary
import dev.rosty.phone.recording.VoicePlayerEngine
import dev.rosty.phone.setup.AndroidSetupFacts
import dev.rosty.phone.setup.InMemorySetupMemory
import dev.rosty.phone.setup.SetupFactsSource
import dev.rosty.phone.setup.SetupMemory
import dev.rosty.phone.stats.StatsViewModel
import dev.rosty.phone.wa.CoreWaArbiter
import dev.rosty.phone.wa.PrefsForgottenCalls
import dev.rosty.phone.wa.WaCallLauncher
import dev.rosty.phone.wa.WaCallsRouter
import dev.rosty.phone.wa.WaChatOpener
import dev.rosty.phone.wa.WaIdBook
import dev.rosty.phone.wa.WaIdentitySync
import dev.rosty.phone.wa.WaInCallEffects
import dev.rosty.phone.wa.WaMergedCallSource
import dev.rosty.phone.wa.WaNotices
import dev.rosty.phone.wa.WaRingNotifier
import dev.rosty.phone.wa.resolvedWaCalls
import dev.rosty.platform.calllog.AndroidBlocklistRepository
import dev.rosty.platform.calllog.AndroidCallLogRepository
import dev.rosty.platform.calllog.BlocklistRepository
import dev.rosty.platform.calllog.CallLogRepository
import dev.rosty.platform.calllog.PrefixStore
import dev.rosty.platform.calllog.PrefsPrefixStore
import dev.rosty.platform.contacts.AndroidContactsRepository
import dev.rosty.platform.contacts.ContactsQuery
import dev.rosty.platform.contacts.ContactsRepository
import dev.rosty.platform.files.MediaShare
import dev.rosty.platform.identity.CallerIdentity
import dev.rosty.platform.identity.CallerIds
import dev.rosty.platform.identity.DeviceContactsSource
import dev.rosty.platform.identity.NumberKinds
import dev.rosty.platform.identity.PhoneNumbers
import dev.rosty.platform.notify.ReminderItem
import dev.rosty.platform.notify.ReminderRepositories
import dev.rosty.platform.notify.RemindersRepository
import dev.rosty.platform.recording.AacSink
import dev.rosty.platform.recording.AndroidPcmInputs
import dev.rosty.platform.recording.CallRecorder
import dev.rosty.platform.recording.CallRecordingService
import dev.rosty.platform.recording.CaptureParts
import dev.rosty.platform.recording.RecordingRules
import dev.rosty.platform.recording.RecordingSettingsStore
import dev.rosty.platform.recording.RecordingStore
import dev.rosty.platform.system.Handoff
import dev.rosty.platform.system.SettingsMirror
import dev.rosty.platform.system.permissions.AppPermissions
import dev.rosty.platform.system.permissions.PermissionGroup
import dev.rosty.platform.system.permissions.PermissionState
import dev.rosty.platform.telephony.AndroidSimRepository
import dev.rosty.platform.telephony.CallRegistry
import dev.rosty.platform.telephony.CallsApi
import dev.rosty.platform.telephony.SimRepository
import dev.rosty.platform.wa.AndroidProximityLock
import dev.rosty.platform.wa.WaCallService
import dev.rosty.platform.wa.WaIncoming
import dev.rosty.platform.wa.WaProximity
import dev.rosty.platform.wa.communicationOnEarpiece
import dev.rosty.shell.ShellContainer
import dev.rosty.wa.avatars.WaAvatar
import dev.rosty.wa.calls.AndroidCallAudioPump
import dev.rosty.wa.calls.CallAudioPump
import dev.rosty.wa.calls.ForgottenCalls
import dev.rosty.wa.calls.WaCallActions
import dev.rosty.wa.calls.WaCalls
import dev.rosty.wa.presence.GatewayPresencePorts
import dev.rosty.wa.presence.WaPresenceWatch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/** A number the Keypad is asked to show: a `tel:` link decoded by `dial.fromTelUri`, or a WhatsApp hand-off. */
data class DialRequest(
    val text: String,
    /** The number came from a sibling app's WhatsApp hand-off. */
    val fromHandoff: Boolean = false,
    /** Makes two requests for the same number two values, so the Keypad takes the second one too. */
    val serial: Long = 0,
)

/**
 * What Rosty Phone adds to the shared [ShellContainer] (ARCH 5.3). Every member is lazy and built by a `create*`
 * seam, so a cold path (the `InCallService`, a notification receiver) pays for what it touches and tests swap in fakes
 * without a native library.
 */
open class PhoneContainer(
    context: Context,
) : ShellContainer(context, AppPermissions.phone) {
    /**
     * The commands of the call screens: the registry's (`CallRegistry`, the process-wide singleton the `InCallService`
     * feeds), with the WhatsApp call's commands routed to [waCalls] (AD-WA5) once the calls are merged ([callSource]).
     */
    val calls: CallsApi by lazy {
        val registry = registryCalls
        (callSource as? WaMergedCallSource)?.let { WaCallsRouter(registry, waCalls, it, waNotices, scope) } ?: registry
    }

    /** The cellular calls alone. */
    val registryCalls: CallsApi by lazy { createCalls() }

    /** Where WhatsApp calls tell the user something (microphone missing, the gateway refused). */
    val waNotices: WaNotices = WaNotices()

    /** The ids of WhatsApp calls inside the merged call snapshot. */
    val waIds: WaIdBook = WaIdBook()

    /** Places WhatsApp calls: the Recents row menu, the person sheets, the keypad's call menu, a sibling app's hand-off. */
    val waLauncher: WaCallLauncher by lazy {
        WaCallLauncher(
            waCalls = waCalls,
            link = wa.linkState,
            ops = ops,
            busy = {
                callSource.snapshot.value.calls
                    .any { it.state != WireCallState.Unknown }
            },
            e164 = ::e164,
            notices = waNotices,
            scope = scope,
            onStarted = leaves::leave,
        )
    }

    /** "The user leaves the screen" (a call was placed, the SMS composer opened): the app closes its overlays. */
    val leaves: ScreenLeaves = ScreenLeaves()

    /** Answer and Decline tapped on the WhatsApp call notification: once per call, after the core is ready (rule b). */
    val waActions: WaCallActions by lazy { WaCallActions(waCalls, ready = ::awaitRustReady, scope = scope) }

    val callLog: CallLogRepository by lazy { createCallLog() }

    val blocklist: BlocklistRepository by lazy { createBlocklist() }

    val contacts: ContactsRepository by lazy { createContacts() }

    /** The call-capable SIMs and the system default. */
    val sims: SimRepository by lazy { createSims() }

    /** Every phone decision the Rust core makes (ARCH 4). */
    val ops: PhoneOps by lazy { createOps() }

    /** The contact index and T9 search. */
    val search: SearchOps by lazy { createSearch() }

    val qr: QrOps by lazy { createQr() }

    /** The contact list view (sections, favorites order and moves) of the Favorites and Contacts tabs. */
    val contactsOps: ContactsOps by lazy { createContactsOps() }

    /** The photo of a caller for the call screens' background: the contacts photo, or a WhatsApp profile picture. */
    val callPhotos: dev.rosty.phone.incoming.CallPhotos by lazy {
        object : dev.rosty.phone.incoming.CallPhotos {
            override fun photoOf(contactId: Long) =
                contacts.all().map { list -> list.firstOrNull { it.id == contactId }?.photoUri }

            override fun photoOfJid(jid: String) =
                kotlinx.coroutines.flow.flow {
                    avatars.start()
                    avatars.want(jid)
                    emitAll(
                        avatars.revision
                            .map { if (avatars.file(jid) != null) WaAvatar(jid) else null }
                            .distinctUntilChanged(),
                    )
                }
        }
    }

    /**
     * "Remind me" on a missed-call notification: the core makes the reminder one hour from now (`call_reminder.make`,
     * after `Rust.init`, rule b) and the store arms its alarm. False when either step failed.
     */
    suspend fun remindInOneHour(
        number: String,
        name: String?,
    ): Boolean {
        awaitRustReady()
        val now = clock()
        val tz =
            java.util.TimeZone
                .getDefault()
                .getOffset(now) / 1_000
        val made =
            (chat.callReminder(CallReminderRequest(number, name, ReminderSlot.In1Hour, now, tz)) as? Outcome.Ok)?.value
        return made != null && callReminders.arm(made.armJson)
    }

    /** The call-back reminders (`call_reminder.*`, `message_reminder.slots`). */
    val chat: ChatOps by lazy { createChat() }

    /** The armed call-back reminders and their alarms. */
    val callReminders: RemindersRepository<ReminderItem> by lazy { createCallReminders() }

    /** The number formats (`format.render`, `format.infer_home_cc`) for "Copy as +E.164". */
    val sharedOps: SharedOps by lazy { createSharedOps() }

    /** The WhatsApp calls of the linked instance; started with the container (the merged call source and Recents read it). */
    val waCalls: WaCalls by lazy { createWaCalls() }

    /**
     * Phone's own identity table (WA-R2): the number behind a LID, for a WhatsApp caller the gateway names by a LID
     * alone. Phone shows no messages, so it never opens the offline store of Messages. Since the vault the table lives
     * only in the DK-encrypted vault cache (`plans/wa-vault.md` 13.5; a `wa-identity.json` of an earlier build is moved
     * in and deleted at the first unlock), and in memory while the vault is open.
     */
    val waIdentity: WaIdentityBook by lazy { createWaIdentity() }

    /** Keeps [waIdentity] current from the gateway's pairs, its events and the calls; started with [waCalls]. */
    val waIdentitySync: WaIdentitySync by lazy {
        WaIdentitySync(
            wa = wa,
            book = waIdentity,
            instanceId = { waLinkSource.read().map { it?.instanceId } },
            fetch = { since -> wa.gateway()?.identityMappings(since) },
            calls = waCalls.calls,
            scope = scope,
            ready = ::awaitRustReady,
        )
    }

    /** "WhatsApp message" on a person: opens the chat in Rosty Messages when it is installed (WA-R2). */
    val waChat: WaChatOpener by lazy {
        WaChatOpener(
            link = wa.linkState,
            e164 = ::e164,
            installed = { Handoff.canStart(context, Handoff.ACTION_WA_CHAT) },
            start = { jid, name -> Handoff.start(context, Handoff.ACTION_WA_CHAT, jid, name) },
            notices = waNotices,
            scope = scope,
        ).also { it.refresh() }
    }

    /**
     * Blocking, off the main thread: the number behind the LID [jid] for a push that wakes a cold process (installed
     * as `WaPush.lidNumber` by the app). The table in memory answers; a table not opened yet is opened first, for at
     * most [WA_IDENTITY_WAIT_MS]. Null for a LID nobody mapped.
     */
    fun waNumberBlocking(jid: String): String? {
        waIdentity.numberOf(jid)?.let { return it }
        if (!WaIds.isLid(jid)) return null
        return runBlocking {
            withTimeoutOrNull(WA_IDENTITY_WAIT_MS) {
                waIdentitySync.ensureOpen()
                waIdentity.numberOf(jid)
            }
        }
    }

    /** The preferences (`prefs.json`) and the call notes; loaded by the first screen that needs them. */
    val store: PhoneStore by lazy { createStore() }

    /** The call log and the WhatsApp calls as Recents rows; started by the Recents screen. */
    val recents: RecentsRepository by lazy { createRecents() }

    /** The contacts with a number, their search index and T9; follows READ_CONTACTS. */
    val people: PeopleIndex by lazy { createPeople() }

    /** The home region (SIM, network, locale, else TR) that national numbers are normalized in. */
    val homeRegion: String
        get() =
            simRegion
                ?: PhoneNumbers.homeRegion(context).also { if (PhoneNumbers.simReady(context)) simRegion = it }

    /** Kept only once the SIM has said it: a process started at boot, before the SIM, would guess from the language. */
    @Volatile private var simRegion: String? = null

    /** The full-size WhatsApp picture the photo viewer swaps in (S12); a small cache folder, never the people cache. */
    val waFullPictures: WaFullPictures by lazy {
        WaFullPictures(File(context.cacheDir, WaFullPictures.DIR_NAME), picture = { body ->
            wa.gateway()?.picture(body)
        })
    }

    /** The people cache in memory (X.1d): names and WhatsApp pictures by number, read without blocking by every surface. */
    val peopleIndex: dev.rosty.people.PeopleIndex by lazy {
        dev.rosty.people
            .PeopleIndex { PhoneNumbers.e164(it, homeRegion) }
    }

    /** Own photo, else the WhatsApp picture, else initials: the one place a Phone avatar is decided. */
    val avatarResolver: AvatarResolver by lazy { AvatarResolver(peopleIndex) }

    /**
     * Phone without Contacts: its own people cache (people sync v2 S10), filled by the shared sync engine, started by
     * [startPeople] only then.
     */
    val standalonePeople: StandalonePeople by lazy { createStandalonePeople() }

    protected open fun createStandalonePeople(): StandalonePeople =
        StandalonePeople(
            store = PeopleStore(NativePeopleOps(rust), waOps, File(context.filesDir, PeopleStore.DIR_NAME)),
            ops = NativePeopleOps(rust),
            wa = wa,
            numbers = ::peopleNumbers,
            scope = scope,
            clear = {
                withContext(Dispatchers.IO) {
                    listOf(PEOPLE_BOOK, PEOPLE_CHECKPOINT).forEach { File(context.noBackupFilesDir, it).delete() }
                }
            },
            gatewayUrl = { (waLinkSource.read() as? Outcome.Ok)?.value?.gatewayUrl.orEmpty() },
            lockFile = File(context.noBackupFilesDir, PEOPLE_LOCK),
            // Runs go to the foreground worker (people sync v2 S11), so a long first sync outlives the app's screens.
            request = { start -> PhonePeopleSyncWorker.startNow(context, start) },
            bundleDir = File(context.cacheDir, PeopleSyncRunner.BUNDLE_DIR),
        )

    /**
     * The people sync the worker runs: Phone's own ([standalonePeople]) once Rust is up, or null when Contacts is
     * installed (Phone reads its provider then and syncs nothing). Starts following the source when the worker wakes a
     * process with no UI.
     */
    suspend fun standaloneSync(): StandalonePeople? {
        startPeople()
        val source = peopleSource
        if (source == null || source is ProviderSource) return null
        awaitRustReady()
        // While the WhatsApp vault is locked a run makes no gateway request; the next unlock runs the due one.
        val vault = waVault
        vault.refresh()
        if (!vault.unlocked) {
            RostyLog.event(PeopleSyncRunner.TAG, "worker_skipped", "reason" to "vault_locked")
            return null
        }
        return standalonePeople
    }

    /** Which source feeds [peopleIndex]: Contacts' provider when it is installed, else the gateway (null before [startPeople]). */
    @Volatile var peopleSource: PeopleSource? = null
        private set

    /**
     * Follows the people source once `Rust.init` is done (rule b): Contacts' provider when installed, else the
     * gateway synced into memory at start and whenever WhatsApp is linked. Idempotent; safe to call early.
     */
    fun startPeople() {
        synchronized(this) {
            if (peopleSource != null) return
            peopleSource =
                PeopleSources.choose(
                    context.packageManager,
                    provider = { ProviderSource(context.contentResolver) },
                    gateway = { standalonePeople.source },
                )
        }
        val source = peopleSource ?: return
        scope.launch {
            if (source === standalonePeople.source) {
                runCatching { awaitRustReady() }
                standalonePeople.start()
            }
            peopleIndex.attach(this, source)
        }
    }

    /** E.164 numbers worth asking WhatsApp about: the recent callers first, then the address book. */
    protected open suspend fun peopleNumbers(): List<String> =
        withContext(Dispatchers.IO) {
            val recent = callLog.entries(PEOPLE_RECENT_CALLS).first().map { it.normalized }
            val book =
                (people.people.value as? People.Ready)?.contacts.orEmpty().flatMap { c ->
                    c.numbers.map { it.normalized ?: PhoneNumbers.e164(it.raw, homeRegion).orEmpty() }
                }
            (recent + book).filter { it.startsWith("+") }.distinct().take(PeopleSyncRunner.MAX_NUMBERS)
        }

    /**
     * Who a number is (F28, F29), for every surface that shows a person for a number: the device contacts through the
     * core's number book ([people], `search.match_numbers`). More sources (the Contacts app's WhatsApp names and
     * photos) plug in here.
     */
    val callerIds: CallerIds by lazy {
        createCallerIds().also { ids ->
            // The call service names calls with it too (CallerLookup); a new answer re-names the live calls (F39).
            scope.launch {
                combine(ids.revisions) { values -> values.sum() }
                    .distinctUntilChanged()
                    .collect { CallRegistry.refreshNames() }
            }
        }
    }

    /**
     * Blocking, off the main thread: who [number] is for the call service and the call notifications (F39, installed
     * as `CallerLookup` by the app). [callerIds] answers once its index is built, exactly as Recents names the number;
     * before (a cold process woken by a call), Android's `PhoneLookup` with the same rules, and the registry asks again
     * when the index is ready.
     */
    fun identifyBlocking(number: String): CallerIdentity? {
        val ids = callerIds
        // A short code or an emergency number shows as dialled, whoever saved it as a contact (X.4.3a).
        if (kindBlocking(number) != NumberKind.Normal) return null
        val who =
            if (ids.ready) {
                val known = runBlocking { ids.resolve(number) }
                // Not in the index: Android's own lookup has the last word, as in every other dialer. It also finds what
                // the index cannot (a contact added a moment ago, a number stored in an unusual form).
                if (known?.isContact == true) {
                    known
                } else {
                    val contact = ContactsQuery.identity(context, number, homeRegion)
                    if (contact != null && known != null) contact.orElse(known) else contact ?: known
                }
            } else {
                // Cold process: Android's PhoneLookup for the contact, then the WhatsApp names already in memory.
                val contact = ContactsQuery.identity(context, number, homeRegion)
                val wa =
                    runBlocking {
                        PeopleIdentitySource(peopleIndex).lookup(listOf(number))[number]
                            ?: liveWaNames.lookup(listOf(number))[number]
                    }
                if (contact != null && wa != null) contact.orElse(wa) else contact ?: wa
            }
        // Nobody owns the number: show it now and ask WhatsApp; a name found re-names the call in place.
        if (who?.title == null) liveWaNames.ask(number)
        return who
    }

    /**
     * Blocking, off the main thread: what [number] is (X.4.3a). The core's rule once the app is up; before that (a cold
     * process woken by a call) the platform's local stand-in, which never waits for the core.
     */
    fun kindBlocking(number: String): NumberKind {
        val local = PhoneNumbers.kindOf(number)
        val ids = callerIds
        return if (ids.ready) runBlocking { ids.kind(number) } else local
    }

    /** WhatsApp names asked on demand for numbers no contact or cached person covers (contact, WhatsApp, number). */
    val liveWaNames: LiveWaNames by lazy {
        LiveWaNames(
            gateway = { wa.gateway() },
            e164 = { PhoneNumbers.e164(it, homeRegion) },
            scope = scope,
            // In memory since the vault (`plans/wa-vault.md` 13.5): a restart or a lock asks again. The file of an
            // earlier build goes.
            store = liveNamesMemory.also { File(context.noBackupFilesDir, LEGACY_LIVE_NAMES).delete() },
        )
    }

    /** The WhatsApp names asked in this process (in memory since the vault). */
    private val liveNamesMemory = MemoryLiveNameStore()

    /**
     * Locks WhatsApp (`plans/wa-vault.md` 6, 13.3): besides the repository and the keys, what Phone holds of WhatsApp
     * in memory or as plaintext copies goes: the identity table in memory (it stays sealed in the vault cache), the
     * names asked, the full-size pictures. Calls that ring while locked show content-free from the push alone.
     */
    override suspend fun lockWhatsApp() {
        super.lockWhatsApp()
        waIdentity.open(null)
        liveNamesMemory.clear()
        liveWaNames.forget()
        waFullPictures.clear()
    }

    /**
     * The vault opened: the identity table is read from the vault cache first, so the first catch-up of the new
     * socket resumes from its cursor; then the repository connects. People sync runs the due run held back by the
     * lock.
     */
    override suspend fun unlockedWhatsApp() {
        waIdentitySync.ensureOpen()
        super.unlockedWhatsApp()
        val source = peopleSource
        if (source != null && source !is ProviderSource) standalonePeople.syncIfStale()
    }

    /** Changes whenever [callerIds] may answer differently (the contacts changed). */
    val callerIdsChanged: Flow<Long> by lazy {
        val revisions = callerIds.revisions
        combine(revisions) { values -> values.sum() }.distinctUntilChanged()
    }

    /** The WhatsApp calls with the caller named by the contact that owns the number (F28); see [waCalls]. */
    val waCallsNamed: StateFlow<List<CallSummary>>
        get() = waCalls.let { if (::namedWaCalls.isInitialized) namedWaCalls else it.calls }

    private lateinit var namedWaCalls: StateFlow<List<CallSummary>>

    /** [waCalls] with the numbers of LID peers filled in from [waIdentity]; set when [waCalls] is created. */
    private lateinit var resolvedCalls: StateFlow<List<CallSummary>>

    /** The WhatsApp calls as Recents lists them: a LID peer with the number the identity table knows. */
    val waCallsResolved: StateFlow<List<CallSummary>>
        get() = waCalls.let { if (::resolvedCalls.isInitialized) resolvedCalls else it.calls }

    /** The SIMs as chips and the "ask every time" state. */
    val simState: SimState by lazy { SimState(sims, ops, scope) }

    /** The system blocklist with the core's rules and Undo snapshots. */
    val block: BlockRepo by lazy { BlockRepo(blocklist, ops, scope, prefixStore = createPrefixStore()) }

    val speedDial: SpeedDial by lazy { SpeedDial(store, ops) }

    /** Validation, the SIM choice and the call itself (`dial.validate`, `TelecomManager.placeCall`). */
    val placer: CallPlacer by lazy {
        CallPlacer(ops, simState.sims, createCallLauncher(), onLeave = leaves::leave, remembered = simChoices)
    }

    /** The SIM remembered for each number while the phone asks every time. */
    val simChoices: dev.rosty.phone.settings.sim.SimChoices by lazy { createSimChoices() }

    /** The user's choices about call recording; readable in a cold process, without the core. */
    val recordingSettings: RecordingSettingsStore by lazy { RecordingSettingsStore.of(context) }

    /** The user accepted the notice, which turns recording on. */
    fun acceptRecordingNotice() = recordingSettings.acceptNotice(clock())

    /** The recorded calls on this phone. */
    val recordingStore: RecordingStore by lazy {
        RecordingStore(
            dir = File(context.noBackupFilesDir, RecordingStore.DIR_NAME),
            rules = createRecordingRules(),
            limits = { recordingSettings.settings.value.limits },
            clock = clock,
            io = Dispatchers.IO,
        )
    }

    /** Records cellular calls (AD-P1): the In-Call button and auto-record. The app starts it with [startRecording]. */
    val callRecorder: CallRecorder by lazy { createCallRecorder() }

    /** The recorded calls for the screens. */
    val recordings: RecordingLibrary by lazy {
        RecordingLibrary(
            store = recordingStore,
            engine = createPlayerEngine(),
            files = files,
            whoIs = ::whoIs,
            forgetShared = { names -> MediaShare.forget(context, names.map { "$it.m4a" }) },
            scope = scope,
        )
    }

    /** Follows the cellular calls so auto-record can start; off the main thread, and nothing of the core is loaded. */
    fun startRecording() = callRecorder.watch()

    /** The name the call screens would show for [number], else the number as people read it. */
    suspend fun whoIs(number: String): String =
        callerIds.resolve(number)?.title?.takeIf { it.isNotBlank() } ?: numberDisplay.text(number)

    /** Every number of the contact [id]. */
    fun numbersOf(id: Long): List<String> =
        (people.people.value as? People.Ready)
            ?.contacts
            ?.firstOrNull { it.id == id }
            ?.numbers
            .orEmpty()
            .map { it.raw }

    protected open fun createRecordingRules(): RecordingRules =
        RecordingRules.of {
            awaitRustReady()
            ops
        }

    protected open fun createPlayerEngine(): PlayerEngine = VoicePlayerEngine(context)

    protected open fun createCallRecorder(): CallRecorder =
        CallRecorder(
            calls = CallRegistry.state,
            settings = recordingSettings.settings,
            store = recordingStore,
            parts = CaptureParts(AndroidPcmInputs(), AacSink, Dispatchers.IO),
            foreground = CallRecordingService.foreground(context),
            hasMicrophone = {
                context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            },
            isEmergency = ::isEmergencyNumber,
            sameNumber = ::sameLine,
            scope = scope,
            elapsed = SystemClock::elapsedRealtime,
        )

    /** The platform's own list (it knows the network's numbers), or 112 / 911 when it cannot say. */
    private fun isEmergencyNumber(number: String): Boolean =
        PhoneNumbers.kindOf(number) == NumberKind.Emergency ||
            try {
                context.getSystemService(TelephonyManager::class.java)?.isEmergencyNumber(number) == true
            } catch (_: RuntimeException) {
                false
            }

    /** Whether [a] and [b] are one line, however each was written. */
    private fun sameLine(
        a: String,
        b: String,
    ): Boolean {
        val one = PhoneNumbers.e164(a, homeRegion)
        return if (one !=
            null
        ) {
            one == PhoneNumbers.e164(b, homeRegion)
        } else {
            a.digits() == b.digits() && a.digits() != ""
        }
    }

    private fun String.digits() = filter { it.isDigit() }

    /** What Android says about the Setup checklist rows. */
    val setupFacts: SetupFactsSource by lazy { createSetupFacts() }

    /** The Xiaomi confirmations and the "already offered" flag. In memory until `PhoneStore` (Step 2) persists them. */
    val setupMemory: SetupMemory by lazy { createSetupMemory() }

    /** A number for the Keypad from a `tel:` link or a hand-off; the Keypad consumes it (sets it back to null). */
    val pendingDial: MutableStateFlow<DialRequest?> = MutableStateFlow(null)

    /** The JID of a WhatsApp call handed over by a sibling app; the app places the call and clears it. */
    val pendingHandoff: MutableStateFlow<String?> = MutableStateFlow(null)

    /** The payload of an Answer or Decline tapped on a WhatsApp call notification, until [waActions] has taken it. */
    val pendingWaCallAction: MutableStateFlow<String?> = MutableStateFlow(null)

    /**
     * Whether the keyguard is up, as the activity last read it (resume, unlock, screen off, a call). The merged call
     * snapshot uses it for WhatsApp calls: the registry's snapshot only refreshes the keyguard while a cellular call runs.
     */
    val keyguardLocked: MutableStateFlow<Boolean> by lazy { MutableStateFlow(readKeyguardLocked()) }

    private var dialSerial = 0L

    /** The wall clock in ms; one seam for the data layer. */
    protected open val clock: () -> Long = System::currentTimeMillis

    /** Sets [text] as the next [pendingDial]. */
    fun offerDial(
        text: String,
        fromHandoff: Boolean = false,
    ) {
        pendingDial.value = DialRequest(text, fromHandoff, ++dialSerial)
    }

    /** Decodes a `tel:` link with `dial.fromTelUri` and offers the number to the Keypad (an empty link is an empty field). */
    fun openTelUri(uri: String) {
        scope.launch {
            ops
                .fromTelUri(TelUriRequest(uri))
                .getOrNull()
                ?.let { offerDial(it.text) }
        }
    }

    /** What the device says about local time now (the time zone and 12/24 h can change while the app runs). */
    fun localeNow(): LocaleTime = DeviceLocaleTime.now(context, clock())

    /** The calls as the screens read them (the registry's last snapshot); lazy so a cold path pays nothing. */
    val callSource: CallSource by lazy { createCallSource() }

    /** [callSource] with every caller named by [callerIds], as the call screens show it (F39). */
    val namedCallSource: CallSource by lazy { NamedCallSource(callSource, callerIds, callerIdsChanged, scope) }

    /** The reply choices and the reminder slots of the Incoming screen (the Rust core). */
    val incomingBackend: IncomingBackend by lazy { createIncomingBackend() }

    /** Numbers as people read them (`+90 555 111 22 33`), shared by the call screens. */
    val numberDisplay: NumberDisplay by lazy { NumberDisplay(sharedOps, ::homeCc) }

    /** Set by the app while the Incoming model lives: a power or volume key press; true when it was consumed. */
    @Volatile
    var ringKey: (() -> Boolean)? = null

    /** The model of the Incoming screen and the waiting-call card (E5.6); [scope] is the app's, [unknown] its word. */
    open fun incomingModel(
        scope: CoroutineScope,
        unknown: String,
        emergency: String = "Emergency",
    ): IncomingViewModel =
        IncomingViewModel(
            source = namedCallSource,
            calls = calls,
            backend = incomingBackend,
            reminders = callReminders,
            display = numberDisplay,
            sims = simState.sims,
            savedReplies = { store.prefs.value.quickReplies },
            unknownLabel = unknown,
            scope = scope,
            clock = clock,
            kindOf = callerIds::kindOf,
            emergencyLabel = emergency,
        )

    /** The reasons the In-Call screen asks the core (words, route rows, tone plans). */
    val inCallBackend: InCallBackend by lazy { createInCallBackend() }

    /** The tones pasted per number, offered again when that number next connects (U51); lives as long as the process. */
    val toneMemory: ToneMemory = ToneMemory()

    /** The model of the single-call In-Call screen (E5.7a); [scope] is the app's, [unknown] its word. */
    open fun inCallModel(
        scope: CoroutineScope,
        unknown: String,
        conference: String = "Conference call",
        emergency: String = "Emergency",
    ): InCallViewModel =
        InCallViewModel(
            source = namedCallSource,
            calls = calls,
            backend = inCallBackend,
            notes = StoreInCallNotes(store, ops, clock),
            blocker = RepoInCallBlocker(block),
            clipboard = clipboard,
            tones = toneMemory,
            display = numberDisplay,
            sims = simState.sims,
            bluetoothGranted =
                permissions
                    .state(PermissionGroup.BLUETOOTH)
                    .map { it is PermissionState.Granted }
                    .stateIn(
                        scope,
                        SharingStarted.Eagerly,
                        permissions.state(PermissionGroup.BLUETOOTH).value is PermissionState.Granted,
                    ),
            unknownLabel = unknown,
            scope = scope,
            clock = clock,
            placer = placer,
            conferenceLabel = conference,
            kindOf = callerIds::kindOf,
            emergencyLabel = emergency,
            presence =
                WaPresenceWatch(
                    GatewayPresencePorts(
                        gateway = {
                            awaitRustReady()
                            wa.gateway()
                        },
                        ops = waOps,
                    ),
                    scope,
                ),
            presenceEvents = wa.events,
        )

    /** The model of one Contact / Number sheet (E5.4); [scope] belongs to the sheet and ends with it. */
    open fun personModel(
        target: PersonTarget,
        scope: CoroutineScope,
    ): PersonSheetViewModel =
        PersonSheetViewModel(
            target = target,
            recents = recents,
            callLog = callLog,
            ops = ops,
            shared = sharedOps,
            qr = qr,
            placer = placer,
            block = block,
            sims = simState.sims,
            store = store,
            clipboard = clipboard,
            homeCc = ::homeCc,
            locale = ::localeNow,
            placeWhatsApp = waLauncher::place,
            whatsAppAvailable = waLauncher.available,
            messageWhatsApp = waChat::open,
            whatsAppMessageAvailable = waChat.also { it.refresh() }.available,
            scope = scope,
            clock = clock,
            identify = { number -> callerIds.resolve(number) },
        )

    /** The model of the Statistics page (E5.10); [scope] belongs to the page and ends with it. */
    open fun statsModel(scope: CoroutineScope): StatsViewModel =
        StatsViewModel(
            recents = recents,
            ops = ops,
            shared = sharedOps,
            homeCc = ::homeCc,
            locale = ::localeNow,
            scope = scope,
            clock = clock,
        )

    /** The model of the Notes page (E5.11); [scope] belongs to the page and ends with it. */
    open fun notesModel(scope: CoroutineScope): NotesViewModel =
        NotesViewModel(
            store = store,
            recents = recents,
            ops = ops,
            // F29: the contact that owns the number now; the people index answers while the resolver cannot.
            nameOf = { number ->
                callerIds.resolve(number)?.name?.takeIf { it.isNotBlank() }
                    ?: people.matchNumber(number)?.let { people.displayName(it) }?.takeIf { it.isNotBlank() }
            },
            display = numberDisplay,
            locale = ::localeNow,
            scope = scope,
            clock = clock,
        )

    /** The model of one Call details sheet (E5.4). */
    open fun callModel(
        target: CallDetailsTarget,
        scope: CoroutineScope,
    ): CallDetailsViewModel =
        CallDetailsViewModel(
            target = target,
            recents = recents,
            callLog = callLog,
            ops = ops,
            chat = chat,
            store = store,
            clipboard = clipboard,
            reminders = callReminders,
            sims = simState.sims,
            locale = ::localeNow,
            scope = scope,
            clock = clock,
            kindOf = callerIds::kind,
            library = recordings,
        )

    protected open fun createCalls(): CallsApi = CallRegistry

    protected open fun createCallSource(): CallSource =
        WaMergedCallSource(
            base = RegistryCallSource(registryCalls, CallRegistry.snapshotSeq, scope),
            waCalls = waCallsNamed,
            muted = waCalls.mutedCalls,
            speaker = waCalls.speakerOn,
            arbiter = CoreWaArbiter(ops),
            ids = waIds,
            // A cellular call rings: the WhatsApp offer is declined, once per call (the core's RejectWaBusy).
            onBusy = { id -> scope.launch { waCalls.reject(id) } },
            scope = scope,
            clock = clock,
            keyguardLocked = keyguardLocked,
        )

    /** `KeyguardManager.isKeyguardLocked`; locked when it cannot be read (slide to answer is the safe side). */
    protected open fun readKeyguardLocked(): Boolean =
        context.getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked != false

    /** Waits until the Rust core is initialised: nothing WhatsApp-related may touch it before (start-up crash, rule b). */
    protected open suspend fun awaitRustReady() {
        rust
        Rust.ready.first { it }
    }

    protected open fun createIncomingBackend(): IncomingBackend = CoreIncomingBackend(ops, chat)

    protected open fun createInCallBackend(): InCallBackend = CoreInCallBackend(ops)

    protected open fun createCallLog(): CallLogRepository = AndroidCallLogRepository(context, Dispatchers.IO)

    protected open fun createPrefixStore(): PrefixStore = PrefsPrefixStore(context)

    protected open fun createBlocklist(): BlocklistRepository = AndroidBlocklistRepository(context, Dispatchers.IO)

    protected open fun createContacts(): ContactsRepository = AndroidContactsRepository(context, Dispatchers.IO)

    protected open fun createSims(): SimRepository = AndroidSimRepository(context, Dispatchers.IO)

    protected open fun createOps(): PhoneOps = NativePhoneOps(rust)

    protected open fun createSearch(): SearchOps = NativeSearchOps(rust)

    protected open fun createQr(): QrOps = NativeQrOps(rust)

    protected open fun createContactsOps(): ContactsOps = NativeContactsOps(rust)

    protected open fun createChat(): ChatOps = NativeChatOps(rust)

    protected open fun createCallReminders(): RemindersRepository<ReminderItem> = ReminderRepositories.calls(context)

    protected open fun createSharedOps(): SharedOps = NativeSharedOps(rust)

    /** The voicemail number the SIM reports, null when it has none or may not be read. */
    @SuppressLint("MissingPermission")
    open fun voicemailNumber(): String? =
        try {
            context.getSystemService(TelephonyManager::class.java)?.voiceMailNumber
        } catch (_: SecurityException) {
            null
        }

    /** The system's "dial pad tones" setting (default on). */
    open fun systemKeypadTones(): Boolean = SettingsMirror.systemKeypadTones(context)

    /** The calling code of home ("90"), guessed from the contacts' own numbers; null when there is nothing to guess from. */
    open suspend fun homeCc(): String? {
        // The provider's E.164 form next to the stored one is the surest pair to read the country from.
        val numbers =
            (people.people.value as? People.Ready)
                ?.contacts
                ?.flatMap { c -> c.numbers.flatMap { listOfNotNull(it.raw, it.normalized) } }
                .orEmpty()
        return (sharedOps.inferHomeCc(InferHomeCcRequest(numbers.take(HOME_CC_SAMPLE))) as? Outcome.Ok)?.value?.homeCc
    }

    /** [typed] in `+` form, null when it has none. The home country comes from the contacts' own numbers. */
    open suspend fun e164(typed: String): String? {
        val numbers =
            (people.people.value as? People.Ready)?.contacts?.flatMap { c -> c.numbers.map { it.raw } }.orEmpty()
        val home =
            (
                sharedOps.inferHomeCc(
                    InferHomeCcRequest(numbers.take(HOME_CC_SAMPLE)),
                ) as? Outcome.Ok
            )?.value?.homeCc
        return (sharedOps.render(RenderRequest(typed, NumberForm.E164, home)) as? Outcome.Ok)?.value?.text
    }

    protected open fun createWaIdentity(): WaIdentityBook =
        WaIdentityBook(NativeWaIdBookOps(rust), clock = clock, vault = true)

    protected open fun createCallPump(): CallAudioPump = AndroidCallAudioPump(context)

    protected open fun createWaCalls(): WaCalls =
        WaCalls(
            wa,
            permissions.state(PermissionGroup.MICROPHONE),
            createCallPump(),
            scope,
            forgotten = createForgottenCalls(),
            // Answered, declined or over: the ringing notification goes, and a late push cannot post it again.
            ringOver = { id -> WaIncoming.cancel(context, id) },
        ).also {
            it.start()
            // A LID caller gets its number from Phone's identity table before anything names or lists the call.
            val resolved = resolvedWaCalls(it.calls, waIdentity, { context.getString(R.string.wa_user_unknown) }, scope)
            resolvedCalls = resolved
            namedWaCalls = namedCalls(resolved)
            scope.launch { waIdentitySync.start() }
            WaRingNotifier(namedWaCalls, scope, clock) { id, title -> WaIncoming.show(context, id, title) }.start()
            // The screen goes dark at the ear, and the ongoing notification names the call and leads back to it.
            WaInCallEffects(
                calls = namedWaCalls,
                muted = it.mutedCalls,
                speaker = it.speakerOn,
                earpiece = communicationOnEarpiece(context),
                proximity = WaProximity(AndroidProximityLock(context)),
                describe = WaCallService::describe,
                scope = scope,
                clock = clock,
            ).start()
        }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private fun namedCalls(calls: StateFlow<List<CallSummary>>): StateFlow<List<CallSummary>> =
        combine(calls, callerIdsChanged) { list, _ -> list }
            .mapLatest { callerIds.liveCalls(it) }
            .stateIn(scope, SharingStarted.Eagerly, calls.value)

    protected open fun createCallerIds(): CallerIds =
        CallerIds(
            listOf(
                DeviceContactsSource(
                    book = people,
                    e164 = { PhoneNumbers.e164(it, homeRegion) },
                    homeCc = ::homeCc,
                    name = { people.displayName(it) },
                ),
                // WhatsApp names and pictures from the people cache: they only add what a contact lacks (X.1d).
                PeopleIdentitySource(peopleIndex),
                // Names asked from WhatsApp for an unknown caller; last, so a contact or cached name always wins.
                liveWaNames,
            ),
            kinds = NumberKinds.of(ops),
        )

    /** The deleted WhatsApp calls, kept across restarts. */
    protected open fun createForgottenCalls(): ForgottenCalls = PrefsForgottenCalls(context)

    protected open fun createStore(): PhoneStore = PhoneStore(ops, scope)

    protected open fun createSimChoices(): dev.rosty.phone.settings.sim.SimChoices =
        dev.rosty.phone.settings.sim
            .PrefsSimChoices(context.getSharedPreferences("sim-choices", Context.MODE_PRIVATE))

    protected open fun createRecents(): RecentsRepository =
        RecentsRepository(
            callLog = callLog,
            ops = ops,
            scope = scope,
            clock = clock,
            extras = waCallsResolved.map { RecentsRepository.extraCalls(it) },
            ids = callerIds,
            idsChanged = callerIdsChanged,
            // Re-reads the log when READ_CALL_LOG is granted while the process runs (first launch after install).
            callLogGranted = permissions.state(PermissionGroup.CALL_LOG).map { it == PermissionState.Granted },
            memory = FileNameMemory(File(context.noBackupFilesDir, RECENT_NAMES)),
            contactsHeld = { permissions.state(PermissionGroup.CONTACTS).value == PermissionState.Granted },
            locale = { DeviceLocaleTime.now(context, clock()) },
            lastSeenMs = { store.prefs.value.ui.missedSeenMs },
        ).also { it.start() }

    protected open fun createPeople(): PeopleIndex =
        PeopleIndex(
            contacts = contacts,
            permission = permissions.state(PermissionGroup.CONTACTS),
            search = search,
            ops = ops,
            scope = scope,
            nameFormat = { store.prefs.value.settings.nameFormat },
            e164 = { PhoneNumbers.e164(it, homeRegion) },
            homeCc = ::homeCc,
        )

    protected open fun createCallLauncher(): CallLauncher = AndroidCallLauncher(context)

    protected open fun createSetupFacts(): SetupFactsSource = AndroidSetupFacts(context, permissions, specialAccess)

    protected open fun createSetupMemory(): SetupMemory = InMemorySetupMemory()
}

/** How many contact numbers the home-country guess reads. */
private const val HOME_CC_SAMPLE = 200

/** How long a push waits for Phone's identity table of a cold process (`PhoneContainer.waNumberBlocking`). */
private const val WA_IDENTITY_WAIT_MS = 1_500L

/** How many recent calls the people sync reads numbers from. */
private const val PEOPLE_RECENT_CALLS = 300

/** The contact names of the last Recents list, for the first frames of a cold start. */
private const val RECENT_NAMES = "recent-names.json"

/** The WhatsApp names file of builds before the vault, deleted. */
private const val LEGACY_LIVE_NAMES = "wa-live-names.json"

/** The people cache files in the Rust data directory (`people::FILE`, `people_sync::FILE`), deleted on unlink. */
private const val PEOPLE_BOOK = "people.json"
private const val PEOPLE_CHECKPOINT = "people-sync.json"

/** The people sync's cross-process guard, in `noBackupFilesDir`. */
private const val PEOPLE_LOCK = "people-sync.lock"
