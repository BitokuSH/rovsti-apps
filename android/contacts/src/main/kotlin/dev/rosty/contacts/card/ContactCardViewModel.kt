package dev.rosty.contacts.card

import androidx.annotation.StringRes
import dev.rosty.contacts.R
import dev.rosty.contacts.cards.CardStudioSubject
import dev.rosty.contacts.cards.eventMonthDay
import dev.rosty.contacts.data.Book
import dev.rosty.contacts.data.BookRepository
import dev.rosty.contacts.data.ContactsStore
import dev.rosty.contacts.me.MeOps
import dev.rosty.contacts.pinContactToHome
import dev.rosty.core.Outcome
import dev.rosty.core.model.contacts.AccountLabelRequest
import dev.rosty.core.model.contacts.AgeRequest
import dev.rosty.core.model.contacts.CallTarget
import dev.rosty.core.model.contacts.CardAnswer
import dev.rosty.core.model.contacts.CardRequest
import dev.rosty.core.model.contacts.ContactDraft
import dev.rosty.core.model.contacts.ContactHistoryRequest
import dev.rosty.core.model.contacts.DraftEdit
import dev.rosty.core.model.contacts.DraftEditRequest
import dev.rosty.core.model.contacts.DraftEvent
import dev.rosty.core.model.contacts.DraftField
import dev.rosty.core.model.contacts.DraftRelation
import dev.rosty.core.model.contacts.EventKind
import dev.rosty.core.model.contacts.EventLineRequest
import dev.rosty.core.model.contacts.FieldKind
import dev.rosty.core.model.contacts.FieldList
import dev.rosty.core.model.contacts.FieldMenuRequest
import dev.rosty.core.model.contacts.Group
import dev.rosty.core.model.contacts.LocalYmdRequest
import dev.rosty.core.model.contacts.MapsUrlRequest
import dev.rosty.core.model.contacts.NumberKeyRequest
import dev.rosty.core.model.contacts.RelationAction
import dev.rosty.core.model.contacts.RelationKind
import dev.rosty.core.model.contacts.RelationTapRequest
import dev.rosty.core.model.contacts.TextFileAnswer
import dev.rosty.core.model.contacts.TitleDetail
import dev.rosty.core.model.contacts.VcardWriteRequest
import dev.rosty.core.model.contacts.WaCardAnswer
import dev.rosty.core.model.contacts.WaCardRequest
import dev.rosty.core.model.contacts.WaLookup
import dev.rosty.core.model.contacts.WaPresence
import dev.rosty.core.model.contacts.WaProfileInput
import dev.rosty.core.model.contacts.WaProfileLine
import dev.rosty.core.model.contacts.WaProfileLinesRequest
import dev.rosty.core.model.contacts.WebUrlRequest
import dev.rosty.core.model.phone.DateOrder
import dev.rosty.core.model.phone.HistoryRequest
import dev.rosty.core.model.phone.LocaleTime
import dev.rosty.core.model.phone.TimeFormat
import dev.rosty.core.model.qr.QrEncodeRequest
import dev.rosty.core.model.qr.QrMatrix
import dev.rosty.core.model.search.WireContact
import dev.rosty.core.model.shared.ContactQrRequest
import dev.rosty.core.model.shared.CopiedNoticeRequest
import dev.rosty.core.model.shared.CountryLineRequest
import dev.rosty.core.model.shared.FileNameRequest
import dev.rosty.core.model.shared.FormsRequest
import dev.rosty.core.model.shared.InferHomeCcRequest
import dev.rosty.core.model.shared.QrNumber
import dev.rosty.core.ops.ContactsOps
import dev.rosty.core.ops.ContactsWaOps
import dev.rosty.core.ops.PhoneOps
import dev.rosty.core.ops.QrOps
import dev.rosty.core.ops.SharedOps
import dev.rosty.design.text.UiText
import dev.rosty.platform.calllog.CallLogRepository
import dev.rosty.platform.contacts.ContactResult
import dev.rosty.platform.contacts.ContactsRepository
import dev.rosty.platform.contacts.ShortcutsRepository
import dev.rosty.platform.files.ClipboardRepository
import dev.rosty.platform.files.FilesRepository
import dev.rosty.platform.system.CountryNames
import dev.rosty.platform.system.permissions.PermissionState
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.TimeZone

/**
 * One contact's page (E4.3). The contact is read from the provider ([ContactsRepository.detail]) and the book (photo,
 * lookup key); the rows, labels, dates, ages, the maps and web addresses, the default markers and the field menus are
 * answers of the Rust ops (`contacts.card`, `contacts.event_line`, `contacts.age`, `contacts.maps_url`,
 * `contacts.web_url`, `contacts.field_menu`, `format.copy_forms`, `contacts.relation_tap`, `contacts.account_label`).
 * This class orders the calls and maps their answers to one [ContactCardUiState].
 *
 * Recent calls (C21/C37) are read only while READ_CALL_LOG is granted; until then the section is a permission row.
 * WhatsApp (AD-CT5, AD-CT6): once per open card, `contacts.wa_card` names the JIDs to look up and [CardWaPort.lookup]
 * asks the gateway; the chips, the presence line and the profile lines follow its answers. Nothing leaves the phone when
 * the instance is not linked.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ContactCardViewModel(
    private val id: Long,
    private val repo: ContactsRepository,
    private val book: BookRepository,
    private val ops: ContactsOps,
    private val shared: SharedOps,
    private val phoneOps: PhoneOps,
    private val waOps: ContactsWaOps,
    private val wa: CardWaPort,
    private val callLog: CallLogRepository,
    private val callLogPermission: Flow<PermissionState>,
    private val store: ContactsStore,
    private val clipboard: ClipboardRepository,
    private val files: FilesRepository,
    private val qr: QrOps,
    private val shortcuts: ShortcutsRepository,
    /** A cache directory the vCard is written to before it is staged for sharing. */
    private val stagingDir: File,
    private val clock: () -> Long = System::currentTimeMillis,
    private val locale: (Long) -> LocaleTime = ::defaultLocale,
    /** The app's language, for country names and dates (the phone's, or the per-app choice). */
    private val appLocale: () -> Locale = { Locale.getDefault() },
    private val scope: CoroutineScope,
    private val worker: CoroutineDispatcher = Dispatchers.Default,
    /** Whether a sibling Rosty app can take a WhatsApp call (`Handoff.canStart(ACTION_WA_CALL)`). */
    private val waCallReachable: () -> Boolean = { false },
) {
    private val outbox = Channel<ContactCardEffect>(Channel.UNLIMITED)
    private val me = MeOps(store, ops)

    /** One-shot results. */
    val effects: Flow<ContactCardEffect> = outbox.receiveAsFlow()

    private class Base(
        val draft: ContactDraft,
        val wire: WireContact,
        val card: CardAnswer,
        val homeCc: String?,
        val myCard: Boolean,
        val emergency: Boolean,
    ) {
        val numbers: List<String> get() = card.numbers.map { it.raw }
    }

    private class WaInputs(
        val linked: Boolean = false,
        val chatUsers: List<String> = emptyList(),
        val lookup: WaLookup? = null,
        val presence: WaPresence? = null,
        val profile: WaProfileInput? = null,
    )

    private class WaView(
        val answer: WaCardAnswer? = null,
        val lines: List<WaProfileLine> = emptyList(),
    )

    private class Parts(
        val base: Result<Base?>?,
        val wa: WaView,
        val groups: List<Group>,
        val recent: CardRecent,
    )

    private val waInputs = MutableStateFlow(WaInputs())
    private val lookupMutex = Any()
    private var lookupAsked = false
    private var homeCcCache: String? = null
    private var homeCcFor: Int = -1

    /** null while loading; a [Gone] marker is the second state. */
    private val base: StateFlow<Result<Base?>?> =
        combine(repo.detail(id), book.book, store.prefs) { draft, b, prefs -> Triple(draft, b, prefs) }
            .mapLatest { (draft, b, prefs) ->
                when {
                    b is Book.Loading -> null
                    draft == null -> Result.success(null)
                    b !is Book.Ready -> null
                    else -> Result.success(baseOf(draft, b, prefs.nameFormat, prefs.myCard, prefs.emergency))
                }
            }.flowOn(worker)
            .stateIn(scope, SharingStarted.Eagerly, null)

    private val numbers: Flow<List<String>> =
        base.map { it?.getOrNull()?.numbers.orEmpty() }.distinctUntilChanged()

    private val waView: Flow<WaView> =
        combine(waInputs, base) { inputs, b -> inputs to b?.getOrNull() }
            .mapLatest { (inputs, b) -> waViewOf(inputs, b) }
            .flowOn(worker)

    private val recent: Flow<CardRecent> =
        combine(callLogPermission, numbers) { permission, nums -> permission to nums }
            .mapLatest { (permission, nums) -> recentOf(permission, nums) }
            .flowOn(worker)

    /** The page. */
    val state: StateFlow<ContactCardUiState> =
        combine(base, waView, repo.groups(), recent) { b, w, groups, r -> Parts(b, w, groups, r) }
            .mapLatest { build(it.base, it.wa, it.groups, it.recent) }
            .flowOn(worker)
            .stateIn(scope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), ContactCardUiState())

    init {
        scope.launch { store.load() }
        scope.launch { driveLookup() }
        scope.launch { drivePresence() }
        scope.launch {
            // A contact that disappears (deleted elsewhere) closes the page.
            base.first { it != null && it.getOrNull() == null }
            outbox.trySend(ContactCardEffect.Close)
        }
    }

    fun onAction(action: ContactCardAction) {
        when (action) {
            ContactCardAction.Call -> {
                scope.launch { call() }
            }

            ContactCardAction.CallOptions -> {
                scope.launch { callOptions() }
            }

            is ContactCardAction.CallNumber -> {
                send(ContactCardEffect.Call(action.raw))
            }

            is ContactCardAction.CallWhatsApp -> {
                scope.launch { waJidFor()?.let { send(ContactCardEffect.WaCall(it, nameOf(), action.video)) } }
            }

            ContactCardAction.Message -> {
                scope.launch { primaryNumber()?.let { send(ContactCardEffect.Sms(it)) } }
            }

            ContactCardAction.WhatsApp -> {
                scope.launch { whatsapp() }
            }

            ContactCardAction.Email -> {
                scope.launch { firstEmail()?.let { send(ContactCardEffect.Email(it)) } }
            }

            ContactCardAction.Delete -> {
                send(ContactCardEffect.AskDelete(id))
            }

            ContactCardAction.Edit -> {
                send(ContactCardEffect.OpenEditor(id))
            }

            ContactCardAction.ToggleStar -> {
                scope.launch { toggleStar() }
            }

            ContactCardAction.OpenInContacts -> {
                send(
                    ContactCardEffect.OpenAndroidContact(
                        id,
                        base.value
                            ?.getOrNull()
                            ?.wire
                            ?.lookupKey,
                    ),
                )
            }

            is ContactCardAction.Tap -> {
                scope.launch { run(action.op) }
            }

            is ContactCardAction.Field -> {
                scope.launch { run(action.op) }
            }

            is ContactCardAction.Relation -> {
                scope.launch { relation(action.name) }
            }

            is ContactCardAction.WaChip -> {
                scope.launch { chat(action.jid) }
            }

            is ContactCardAction.Wish -> {
                send(ContactCardEffect.Sms(action.number, action.text))
            }

            ContactCardAction.ShareText -> {
                base()?.let { send(ContactCardEffect.Share(it.card.shareText)) }
            }

            ContactCardAction.ShareFile -> {
                scope.launch { shareFile() }
            }

            ContactCardAction.MakeCard -> {
                scope.launch { makeCard() }
            }

            ContactCardAction.ShowQr -> {
                scope.launch { showQr() }
            }

            ContactCardAction.ExportVcf -> {
                scope.launch { vcard()?.let { send(ContactCardEffect.ExportVcf(it.fileName, it.text)) } }
            }

            ContactCardAction.CopyContact -> {
                base()?.let { copyText(it.card.shareText, UiText.Res(R.string.contacts_contact_copied)) }
            }

            ContactCardAction.CopyVcard -> {
                scope.launch { vcard()?.let { copyText(it.text, UiText.Res(R.string.contacts_vcard_copied)) } }
            }

            ContactCardAction.AddToHome -> {
                scope.launch { pinToHome() }
            }

            ContactCardAction.ToggleMyCard -> {
                scope.launch { toggleMyCard() }
            }

            ContactCardAction.ToggleEmergency -> {
                scope.launch { toggleEmergency() }
            }
        }
    }

    private fun send(effect: ContactCardEffect) {
        outbox.trySend(effect)
    }

    // ---- actions

    private suspend fun call() {
        val b = base.value?.getOrNull() ?: return
        when (val plan = planOf(b, waJidFor())) {
            is CallPlan.Cellular -> send(ContactCardEffect.Call(plan.number))
            CallPlan.Sheet -> callOptions()
            is CallPlan.WhatsApp -> send(ContactCardEffect.WaCall(plan.jid, b.card.name, video = false))
            CallPlan.Nothing -> Unit
        }
    }

    /** The call-source sheet: every number, and WhatsApp voice and video when they can be placed. */
    private suspend fun callOptions() {
        val b = base.value?.getOrNull() ?: return
        val jid = waJidFor()?.takeIf { waCallReachable() }
        val choices =
            b.card.numbers
                .map { CallChoice(it.raw, it.display, it.label) }
                .toImmutableList()
        if (choices.isEmpty() && jid == null) return
        send(ContactCardEffect.CallSource(choices, jid, b.card.name))
    }

    private fun planOf(
        b: Base,
        jid: String?,
    ): CallPlan {
        val default =
            if (b.card.callTarget == CallTarget.Direct) {
                b.card.callIndex
                    ?.let { b.card.numbers.getOrNull(it) }
                    ?.raw
            } else {
                null
            }
        return callPlan(b.numbers, default, waCallReachable(), jid)
    }

    private suspend fun waJidFor(): String? = waView.first().answer?.jid

    private fun nameOf(): String =
        base.value
            ?.getOrNull()
            ?.card
            ?.name
            .orEmpty()

    private fun primaryNumber(): String? {
        val b = base.value?.getOrNull() ?: return null
        return (b.card.numbers.firstOrNull { it.default } ?: b.card.numbers.firstOrNull())?.raw
    }

    private fun firstEmail(): String? =
        base.value
            ?.getOrNull()
            ?.draft
            ?.let(::emailOf)

    private suspend fun whatsapp() {
        val jid = waView.first().answer?.jid ?: return
        chat(jid)
    }

    private fun chat(jid: String) {
        send(
            ContactCardEffect.WhatsApp(
                jid,
                base.value
                    ?.getOrNull()
                    ?.card
                    ?.name
                    .orEmpty(),
            ),
        )
    }

    private suspend fun toggleStar() {
        val b = base.value?.getOrNull() ?: return
        if (repo.setStarred(id, !b.draft.starred) is ContactResult.Failed) {
            send(ContactCardEffect.Toast(UiText.Res(R.string.contacts_cant_change_favorite)))
        }
    }

    /** "This Is Me" / "Not Me" (C38): Rust says what was done. */
    private suspend fun toggleMyCard() {
        val b = base() ?: return
        val ready = book.book.value as? Book.Ready ?: return
        send(ContactCardEffect.Toast(me.setMyCard(b.wire, on = !b.myCard, ready.contacts).notice))
    }

    /** "Add to / Remove from Emergency Contacts" (C43): the limit and the missing number are Rust's refusals. */
    private suspend fun toggleEmergency() {
        val b = base() ?: return
        send(ContactCardEffect.Toast(me.toggleEmergency(b.wire).notice))
    }

    private fun base(): Base? = base.value?.getOrNull()

    private fun copyText(
        text: String,
        notice: UiText,
    ) {
        if (clipboard.copy(text)) send(ContactCardEffect.Toast(notice))
    }

    /** `contacts.vcard_write` for this one contact; the file name is the op's own (`<Name>.vcf`). */
    private suspend fun vcard(): TextFileAnswer? {
        val b = base() ?: return null
        val now = clock()
        val day =
            ok(ops.localYmd(LocalYmdRequest(now, TimeZone.getDefault().getOffset(now) / MS_PER_S))) ?: return null
        val file = ok(ops.vcardWrite(VcardWriteRequest(listOf(b.draft), day)))
        if (file == null) send(ContactCardEffect.Toast(UiText.Res(R.string.contacts_cant_make_file)))
        return file
    }

    /** Writes the vCard under its own name, stages it for the share provider and hands the URI to the entry. */
    private suspend fun shareFile() {
        val file = vcard() ?: return
        val uri =
            withContext(worker) {
                val source = File(stagingDir, "vcard-source.tmp")
                source.writeText(file.text)
                files.stageForShare(source.absolutePath, file.fileName)
            }
        if (uri == null) {
            send(ContactCardEffect.Toast(UiText.Res(R.string.contacts_cant_share_file)))
        } else {
            send(ContactCardEffect.ShareFile(uri, file.fileName))
        }
    }

    /** The QR sheet: `format.contact_qr` fits the vCard into a code, `qr.encode` makes the modules. */
    private suspend fun showQr() {
        val b = base() ?: return
        val name = b.card.name
        val numbers =
            b.draft.numbers
                .filter { it.value.isNotBlank() }
                .map { QrNumber(it.value, it.label) }
        val payload = ok(shared.contactQr(ContactQrRequest(name, numbers, b.homeCc)))?.payload
        val matrix = payload?.let { ok(qr.encode(QrEncodeRequest(it))) }?.let(QrMatrix::fromAnswer)
        if (matrix == null) {
            send(ContactCardEffect.Toast(UiText.Res(R.string.contacts_too_big_qr)))
            return
        }
        val fileName = ok(shared.fileName(FileNameRequest(name)))?.qrFileName ?: "contact-qr.png"
        send(ContactCardEffect.ShowQr(QrSheetModel(name, matrix, fileName, files, stagingDir)))
    }

    /** Card Studio: the name, picture and numbers of the card page, the birthday row if there is one, and the vCard. */
    private suspend fun makeCard() {
        val ui = state.first { it.header != null }
        val header = ui.header ?: return
        // Only a birthday with a real month and day counts: anything else opens on the Contact template.
        val birthday =
            ui.sections
                .flatMap { it.rows }
                .firstNotNullOfOrNull { it.birthday }
                ?.takeIf { it.month != null && it.day != null }
        val b = base()
        val payload =
            b?.let {
                val numbers =
                    it.draft.numbers
                        .filter { n ->
                            n.value.isNotBlank()
                        }.map { n -> QrNumber(n.value, n.label) }
                ok(shared.contactQr(ContactQrRequest(header.name, numbers, it.homeCc)))?.payload
            }
        send(
            ContactCardEffect.OpenCardStudio(
                CardStudioSubject(
                    contactId = header.id,
                    name = header.name,
                    birthday = birthday != null,
                    dateLine = birthday?.dateLine,
                    ageYears = birthday?.ageYears,
                    birthMonth = birthday?.month,
                    birthDay = birthday?.day,
                    photo = header.photoUri,
                    numbers =
                        b
                            ?.draft
                            ?.numbers
                            ?.map { it.value }
                            ?.filter { it.isNotBlank() } ?: header.numbers,
                    vcard = payload,
                ),
            ),
        )
    }

    private suspend fun pinToHome() {
        val b = base() ?: return
        val toast = pinContactToHome(ops, shortcuts, id, b.wire.lookupKey, b.card.name) ?: return
        send(ContactCardEffect.Toast(toast))
    }

    private suspend fun relation(name: String) {
        val all = (book.book.value as? Book.Ready)?.contacts.orEmpty()
        val answer = ok(ops.relationTap(RelationTapRequest(name, all))) ?: return
        when (answer.action) {
            RelationAction.Open -> answer.contactId?.let { send(ContactCardEffect.OpenCard(it)) }
            RelationAction.Search -> send(ContactCardEffect.SearchFor(answer.query ?: name))
        }
    }

    private suspend fun run(op: FieldOp) {
        when (op) {
            is FieldOp.Copy -> {
                if (clipboard.copy(op.text)) send(ContactCardEffect.Toast(op.notice))
            }

            is FieldOp.ShareText -> {
                send(ContactCardEffect.Share(op.text))
            }

            is FieldOp.Dial -> {
                send(ContactCardEffect.Dial(op.number))
            }

            is FieldOp.Sms -> {
                send(ContactCardEffect.Sms(op.number))
            }

            is FieldOp.Email -> {
                send(ContactCardEffect.Email(op.address))
            }

            is FieldOp.OpenUrl -> {
                send(ContactCardEffect.OpenUrl(op.url))
            }

            is FieldOp.SetDefault -> {
                setDefault(op)
            }
        }
    }

    private suspend fun setDefault(op: FieldOp.SetDefault) {
        val draft = base.value?.getOrNull()?.draft ?: return
        val list = if (op.emails) draft.emails else draft.numbers
        val index =
            if (op.emails) {
                list.indexOfFirst {
                    it.value.equals(op.value, ignoreCase = true)
                }
            } else {
                indexOfNumber(list, op.value)
            }
        if (index < 0) {
            send(ContactCardEffect.Toast(UiText.Res(R.string.contacts_entry_changed)))
            return
        }
        val edited =
            ok(
                ops.draftEdit(
                    DraftEditRequest(
                        draft = draft,
                        edit = DraftEdit.SetPrimary,
                        list = if (op.emails) FieldList.Emails else FieldList.Numbers,
                        index = if (op.clear) null else index,
                    ),
                ),
            )?.draft ?: return
        when (repo.save(edited)) {
            is ContactResult.Ok -> {
                send(
                    ContactCardEffect.Toast(
                        when {
                            op.clear -> UiText.Res(R.string.contacts_default_cleared)
                            op.emails -> UiText.Res(R.string.contacts_default_email_set)
                            else -> UiText.Res(R.string.contacts_default_number_set)
                        },
                    ),
                )
            }

            is ContactResult.Failed -> {
                send(ContactCardEffect.Toast(UiText.Res(R.string.contacts_cant_change_default)))
            }
        }
    }

    private suspend fun indexOfNumber(
        list: List<DraftField>,
        raw: String,
    ): Int {
        val key = numberKey(raw)
        return list.indexOfFirst { numberKey(it.value) == key }
    }

    private suspend fun numberKey(raw: String): String = ok(ops.numberKey(NumberKeyRequest(raw)))?.key ?: raw.trim()

    // ---- the contact

    private suspend fun baseOf(
        draft: ContactDraft,
        b: Book.Ready,
        format: dev.rosty.core.model.search.NameFormat,
        myCard: String?,
        emergency: List<String>,
    ): Base? {
        val wire = b.contacts.firstOrNull { it.id == id } ?: return null
        val card = ok(ops.card(CardRequest(wire, format))) ?: return null
        if (homeCcFor != b.contacts.size) {
            val numbers = b.contacts.flatMap { c -> c.numbers.map { it.raw } }
            homeCcCache = ok(shared.inferHomeCc(InferHomeCcRequest(numbers)))?.homeCc
            homeCcFor = b.contacts.size
        }
        val key = wire.lookupKey?.takeIf { it.isNotEmpty() }
        return Base(draft, wire, card, homeCcCache, key != null && myCard == key, key != null && key in emergency)
    }

    // ---- WhatsApp

    private suspend fun driveLookup() {
        wa.linked
            .flatMapLatest { linked ->
                if (linked) {
                    combine(wa.chatUsers(), numbers) { users, nums -> users to nums }
                } else {
                    waInputs.value = WaInputs()
                    flowOf<Pair<List<String>, List<String>>>()
                }
            }.collect { (users, nums) ->
                waInputs.update { WaInputs(true, users, it.lookup, it.presence, it.profile) }
                if (nums.isEmpty() || !firstAsk()) return@collect
                val request =
                    ok(waOps.card(WaCardRequest(id, nums, users, nowMs = clock(), homeCc = homeCcCache)))
                        ?: return@collect
                if (request.lookupRequest.isEmpty()) {
                    synchronized(lookupMutex) { lookupAsked = false }
                    return@collect
                }
                waInputs.update {
                    WaInputs(
                        it.linked,
                        it.chatUsers,
                        WaLookup(WaLookup.CHECKING),
                        it.presence,
                        it.profile,
                    )
                }
                val result = wa.lookup(request.lookupRequest)
                waInputs.update { WaInputs(it.linked, it.chatUsers, result, it.presence, it.profile) }
            }
    }

    /** True for the one caller that may ask the gateway in this open card. */
    private fun firstAsk(): Boolean =
        synchronized(lookupMutex) {
            if (lookupAsked) return false
            lookupAsked = true
            true
        }

    private suspend fun drivePresence() {
        waView
            .map { it.answer?.jid }
            .distinctUntilChanged()
            .collectLatestJid()
    }

    private suspend fun Flow<String?>.collectLatestJid() {
        collectLatest { jid ->
            if (jid == null) return@collectLatest
            coroutineScope {
                launch {
                    wa.presence(jid).collect { p ->
                        waInputs.update { WaInputs(it.linked, it.chatUsers, it.lookup, p, it.profile) }
                    }
                }
                wa.subscribePresence(jid)
                val profile = wa.profile(jid)
                waInputs.update { WaInputs(it.linked, it.chatUsers, it.lookup, it.presence, profile) }
                awaitCancellation()
            }
        }
    }

    private suspend fun waViewOf(
        inputs: WaInputs,
        b: Base?,
    ): WaView {
        if (!inputs.linked || b == null || b.numbers.isEmpty()) return WaView()
        val request =
            WaCardRequest(
                id = id,
                numbers = b.numbers,
                chatUsers = inputs.chatUsers,
                lookup = inputs.lookup,
                presence = inputs.presence,
                nowMs = clock(),
                offsetS = locale(clock()).tzOffsetS,
                homeCc = b.homeCc,
            )
        val answer = ok(waOps.card(request)) ?: return WaView()
        val profile = inputs.profile
        val lines =
            if (profile != null && answer.jid != null) {
                ok(waOps.profileLines(WaProfileLinesRequest(profile, b.card.name)))?.lines.orEmpty()
            } else {
                emptyList()
            }
        return WaView(answer, lines)
    }

    // ---- recent calls

    private suspend fun recentOf(
        permission: PermissionState,
        numbers: List<String>,
    ): CardRecent {
        val now = clock()
        val time = locale(now)
        if (permission != PermissionState.Granted) {
            val text =
                ok(ops.history(ContactHistoryRequest(emptyList(), now, time)))?.permission ?: return CardRecent.Hidden
            return CardRecent.NeedsPermission(text)
        }
        if (numbers.isEmpty()) return CardRecent.Hidden
        val entries = callLog.entries().first()
        val lines =
            ok(
                phoneOps.history(HistoryRequest(entries = entries, numbers = numbers, limit = PULL_LIMIT)),
            )?.lines.orEmpty()
        if (lines.isEmpty()) return CardRecent.Hidden
        val answer = ok(ops.history(ContactHistoryRequest(lines, now, time))) ?: return CardRecent.Hidden
        return CardRecent.Calls(answer.summary, answer.rows.map { TitleDetail(it.title, it.detail) }.toImmutableList())
    }

    // ---- building the page

    private suspend fun build(
        result: Result<Base?>?,
        w: WaView,
        groups: List<Group>,
        recent: CardRecent,
    ): ContactCardUiState {
        val b = result?.getOrNull()
        if (result == null) return ContactCardUiState(CardPhase.Loading)
        if (b == null) return ContactCardUiState(CardPhase.Gone)
        val draft = b.draft
        val card = b.card
        val now = clock()
        val jid = w.answer?.jid
        val chips = w.answer?.chips.orEmpty()
        val jids = w.answer?.numberJids.orEmpty()
        val sections = mutableListOf<CardSection>()

        fun add(
            kind: RowKind,
            title: UiText?,
            rows: List<CardRow>,
        ) {
            if (rows.isNotEmpty()) sections += CardSection(kind, title, rows.toImmutableList())
        }

        add(RowKind.Number, UiText.Res(R.string.contacts_phone), numberRows(b, chips, jids))
        add(RowKind.Email, UiText.Res(R.string.contacts_email), emailRows(draft))
        add(RowKind.Date, UiText.Res(R.string.contacts_dates), dateRows(b, now))
        add(RowKind.Address, UiText.Res(R.string.contacts_address), addressRows(draft))
        add(RowKind.Website, UiText.Res(R.string.contacts_websites), websiteRows(draft))
        add(RowKind.Relation, UiText.Res(R.string.contacts_related_people_lower), relationRows(draft))
        add(
            RowKind.Group,
            UiText.Res(R.string.tab_groups),
            draft.groups.mapNotNull { gid -> groups.firstOrNull { it.id == gid } }.map {
                CardRow(key = "group-${it.id}", kind = RowKind.Group, title = UiText.Literal(it.title))
            },
        )
        val extras = mutableListOf<CardRow>()
        if (draft.nickname.isNotBlank()) {
            extras +=
                textRow(
                    "nickname",
                    RowKind.Nickname,
                    UiText.Res(R.string.contacts_nickname),
                    draft.nickname.trim(),
                    UiText.Res(R.string.contacts_nickname_copied),
                )
        }
        phonetic(draft)?.let {
            extras +=
                textRow(
                    "phonetic",
                    RowKind.Phonetic,
                    UiText.Res(R.string.contacts_phonetic_name),
                    it,
                    UiText.Res(R.string.contacts_phonetic_name_copied),
                )
        }
        if (draft.note.isNotBlank()) {
            extras +=
                textRow(
                    "note",
                    RowKind.Note,
                    UiText.Res(R.string.contacts_note),
                    draft.note.trim(),
                    UiText.Res(R.string.contacts_note_copied),
                    UiText.Res(R.string.contacts_copy_note),
                )
        }
        add(RowKind.Note, null, extras)
        if (draft.account.isNotBlank()) {
            val label = ok(ops.accountLabel(AccountLabelRequest(draft.account)))?.label ?: draft.account
            add(
                RowKind.Account,
                null,
                listOf(
                    CardRow("account", RowKind.Account, UiText.Literal(label), UiText.Res(R.string.contacts_account)),
                ),
            )
        }
        val waRows = mutableListOf<CardRow>()
        if (jid ==
            null
        ) {
            waStatusOf(w.answer)?.let {
                waRows += CardRow("wa-status", RowKind.Whatsapp, it, UiText.Res(R.string.contacts_status))
            }
        }
        w.lines.forEachIndexed { i, line ->
            waRows +=
                textRow(
                    "wa-$i",
                    RowKind.Whatsapp,
                    UiText.Literal(line.label),
                    line.value,
                    UiText.Res(R.string.contacts_copied_format, listOf(line.label)),
                )
        }
        add(RowKind.Whatsapp, UiText.Res(R.string.settings_whatsapp), waRows)

        val email = emailOf(draft)
        val hasNumber = card.numbers.isNotEmpty()
        val capsules =
            buildList {
                val plan = planOf(b, jid)
                val choices = callChoiceCount(b.numbers, waCallReachable(), jid)
                add(
                    CardCapsule(
                        CapsuleKind.Call,
                        UiText.Res(R.string.emergency_call),
                        plan != CallPlan.Nothing,
                        options = choices > 1,
                    ),
                )
                add(CardCapsule(CapsuleKind.Message, UiText.Res(R.string.contacts_message), hasNumber))
                if (jid != null) add(CardCapsule(CapsuleKind.WhatsApp, UiText.Res(R.string.settings_whatsapp)))
                if (email != null) add(CardCapsule(CapsuleKind.Email, UiText.Res(R.string.contacts_email)))
            }
        return ContactCardUiState(
            phase = CardPhase.Ready,
            header =
                CardHeader(
                    id = id,
                    name = card.name,
                    orgLine = orgLine(draft.title, draft.org),
                    photoUri = b.wire.photoUri,
                    presence = if (jid != null) waStatusOf(w.answer) else null,
                    starred = draft.starred,
                    isMyCard = b.myCard,
                    isEmergency = b.emergency,
                    numbers = b.wire.numbers.map { it.raw },
                ),
            capsules = capsules.toImmutableList(),
            sections = sections.toImmutableList(),
            recent = recent,
            lookupKey = b.wire.lookupKey,
            waJid = jid,
            callChoices =
                if (card.callTarget == CallTarget.Choose) {
                    card.numbers.map { CallChoice(it.raw, it.display, it.label) }.toImmutableList()
                } else {
                    persistentListOf()
                },
        )
    }

    /** The words of the card's WhatsApp line, from the kind Rust answered; the old English sentence only as a fallback. */
    private fun waStatusOf(answer: WaCardAnswer?): UiText? {
        answer ?: return null
        answer.status?.let { return waStatusText(it, clock(), locale(clock()), appLocale()) }
        return answer.statusLine?.let { UiText.Literal(it) }
    }

    private suspend fun numberRows(
        b: Base,
        chips: List<Boolean>,
        jids: List<String?>,
    ): List<CardRow> {
        val count = b.card.numbers.size
        return b.card.numbers.mapIndexed { i, n ->
            val line = ok(shared.countryLine(CountryLineRequest(n.raw, b.homeCc)))
            // The country is named in the phone's language from its ISO code; the English name only when there is none.
            val country = CountryNames.display(line?.iso, appLocale()) ?: line?.line
            val label = if (country != null) "${n.label} · $country" else n.label
            val action = ok(ops.fieldMenu(FieldMenuRequest(n.default, count)))?.action
            val forms = ok(shared.copyForms(FormsRequest(n.raw, b.homeCc)))?.forms.orEmpty()
            val menu = mutableListOf<FieldMenuItem>()
            menu += FieldMenuItem(UiText.Res(R.string.emergency_call), FieldOp.Dial(n.raw))
            menu += FieldMenuItem(UiText.Res(R.string.contacts_message), FieldOp.Sms(n.raw))
            if (forms.size >= 2) {
                for (form in forms) {
                    val notice =
                        ok(shared.copiedNotice(CopiedNoticeRequest(form.form)))?.notice?.let { UiText.Literal(it) }
                            ?: UiText.Res(R.string.contacts_copied)
                    menu +=
                        FieldMenuItem(
                            UiText.Res(R.string.contacts_copy_format, listOf(form.label)),
                            FieldOp.Copy(form.text, notice),
                        )
                }
            } else {
                menu +=
                    FieldMenuItem(
                        UiText.Res(R.string.contacts_copy_number),
                        FieldOp.Copy(n.raw, UiText.Res(R.string.contacts_number_copied)),
                    )
            }
            menu += FieldMenuItem(UiText.Res(R.string.contacts_share_number), FieldOp.ShareText(n.raw))
            if (action !=
                null
            ) {
                menu +=
                    FieldMenuItem(UiText.Literal(action.label), FieldOp.SetDefault(false, n.raw, action.clears))
            }
            CardRow(
                key = "number-$i",
                kind = RowKind.Number,
                title = UiText.Literal(n.display),
                label = UiText.Literal(label),
                isDefault = n.default && count > 1,
                waJid = if (chips.getOrNull(i) == true) jids.getOrNull(i) else null,
                tap = FieldOp.Dial(n.raw),
                menu = menu.toImmutableList(),
            )
        }
    }

    private suspend fun emailRows(draft: ContactDraft): List<CardRow> {
        val shown = draft.emails.filter { it.value.isNotBlank() }
        return shown.mapIndexed { i, email ->
            val value = email.value.trim()
            val action = ok(ops.fieldMenu(FieldMenuRequest(email.primary, shown.size)))?.action
            val menu =
                mutableListOf(
                    FieldMenuItem(UiText.Res(R.string.contacts_send_email), FieldOp.Email(value)),
                    FieldMenuItem(
                        UiText.Res(R.string.contacts_copy_email),
                        FieldOp.Copy(value, UiText.Res(R.string.contacts_email_copied)),
                    ),
                )
            if (action !=
                null
            ) {
                menu +=
                    FieldMenuItem(UiText.Literal(action.label), FieldOp.SetDefault(true, value, action.clears))
            }
            CardRow(
                key = "email-$i",
                kind = RowKind.Email,
                title = UiText.Literal(value),
                label = fieldTitle(email.kind, email.label),
                isDefault = email.primary && shown.size > 1,
                tap = FieldOp.Email(value),
                menu = menu.toImmutableList(),
            )
        }
    }

    private suspend fun dateRows(
        b: Base,
        now: Long,
    ): List<CardRow> {
        val tz = locale(now).tzOffsetS
        val primary = (b.card.numbers.firstOrNull { it.default } ?: b.card.numbers.firstOrNull())?.raw
        return b.draft.events.mapIndexedNotNull { i, event: DraftEvent ->
            val line = ok(ops.eventLine(EventLineRequest(event, b.card.name, now, tz))) ?: return@mapIndexedNotNull null
            val text = line.line ?: return@mapIndexedNotNull null
            val parts = text.split(" · ")
            val caption = parts.first()
            val value = parts.drop(1).joinToString(" · ")
            val age = ok(ops.age(AgeRequest(event.date, now, tz)))
            val years = age?.takeIf { it.valid && event.kind == EventKind.Birthday }?.age
            val label: UiText =
                if (years != null &&
                    years >= 0
                ) {
                    UiText.Res(
                        R.string.contacts_joined_dot,
                        listOf(UiText.Literal(caption), UiText.Plural(R.plurals.contacts_years_old, years.toInt())),
                    )
                } else {
                    UiText.Literal(caption)
                }
            CardRow(
                key = "date-$i",
                kind = RowKind.Date,
                title = UiText.Literal(value),
                label = label,
                wish = if (event.kind == EventKind.Birthday && primary != null) line.wish else null,
                wishNumber = primary,
                birthday =
                    if (event.kind == EventKind.Birthday) {
                        eventMonthDay(event.date).let { md ->
                            BirthdayInfo(value, years?.takeIf { it > 0 }?.toInt(), md?.first, md?.second)
                        }
                    } else {
                        null
                    },
                menu =
                    persistentListOf(
                        FieldMenuItem(
                            UiText.Res(R.string.contacts_copy_date),
                            FieldOp.Copy(
                                "$caption · ${parts.getOrElse(1) { value }}",
                                UiText.Res(R.string.contacts_date_copied),
                            ),
                        ),
                    ),
            )
        }
    }

    private suspend fun addressRows(draft: ContactDraft): List<CardRow> =
        draft.addresses.filter { it.value.isNotBlank() }.mapIndexed { i, address ->
            val text = address.value.trim()
            val url = ok(ops.mapsUrl(MapsUrlRequest(text)))?.url
            val menu =
                mutableListOf(
                    FieldMenuItem(
                        UiText.Res(R.string.contacts_copy_address),
                        FieldOp.Copy(text, UiText.Res(R.string.contacts_address_copied)),
                    ),
                    FieldMenuItem(UiText.Res(R.string.contacts_share_address), FieldOp.ShareText(text)),
                )
            if (url != null) menu += FieldMenuItem(UiText.Res(R.string.contacts_open_in_maps), FieldOp.OpenUrl(url))
            CardRow(
                key = "address-$i",
                kind = RowKind.Address,
                title = UiText.Literal(text),
                label = fieldTitle(address.kind, address.label, UiText.Res(R.string.contacts_address)),
                tap = url?.let { FieldOp.OpenUrl(it) },
                menu = menu.toImmutableList(),
            )
        }

    private suspend fun websiteRows(draft: ContactDraft): List<CardRow> =
        draft.websites.filter { it.isNotBlank() }.mapIndexed { i, site ->
            val text = site.trim()
            val url = ok(ops.webUrl(WebUrlRequest(text)))?.url
            val menu = mutableListOf<FieldMenuItem>()
            if (url != null) menu += FieldMenuItem(UiText.Res(R.string.contacts_open_link), FieldOp.OpenUrl(url))
            menu +=
                FieldMenuItem(
                    UiText.Res(R.string.contacts_copy_link),
                    FieldOp.Copy(text, UiText.Res(R.string.contacts_link_copied)),
                )
            menu += FieldMenuItem(UiText.Res(R.string.contacts_share_link), FieldOp.ShareText(text))
            CardRow(
                key = "website-$i",
                kind = RowKind.Website,
                title = UiText.Literal(text),
                tap = url?.let { FieldOp.OpenUrl(it) },
                menu = menu.toImmutableList(),
            )
        }

    private fun relationRows(draft: ContactDraft): List<CardRow> =
        draft.relations.filter { it.name.isNotBlank() }.mapIndexed { i, relation: DraftRelation ->
            CardRow(
                key = "relation-$i",
                kind = RowKind.Relation,
                title = UiText.Literal(relation.name.trim()),
                label = relationTitle(relation),
                relationName = relation.name.trim(),
                menu =
                    persistentListOf(
                        FieldMenuItem(
                            UiText.Res(R.string.contacts_copy_name),
                            FieldOp.Copy(relation.name.trim(), UiText.Res(R.string.contacts_name_copied)),
                        ),
                    ),
            )
        }

    private fun textRow(
        key: String,
        kind: RowKind,
        label: UiText,
        value: String,
        notice: UiText,
        copyLabel: UiText = UiText.Res(R.string.contacts_copy),
    ) = CardRow(
        key = key,
        kind = kind,
        title = UiText.Literal(value),
        label = label,
        menu = persistentListOf(FieldMenuItem(copyLabel, FieldOp.Copy(value, notice))),
    )

    private fun <T> ok(outcome: Outcome<T>): T? = (outcome as? Outcome.Ok)?.value

    companion object {
        private const val STOP_TIMEOUT_MS = 5_000L

        /** Newest call-log rows read to find the calls with this contact (`contact_history::PULL_LIMIT`). */
        const val PULL_LIMIT = 500

        /** The device's offset from UTC and the common 12-hour, day-first formats; the app passes the real ones. */
        fun defaultLocale(now: Long): LocaleTime =
            LocaleTime(
                tzOffsetS = TimeZone.getDefault().getOffset(now) / MS_PER_S,
                format = TimeFormat(hour12 = true, dateOrder = DateOrder.DayMonthYear),
            )

        private const val MS_PER_S = 1000
    }
}

internal fun orgLine(
    title: String,
    org: String,
): String? = listOf(title.trim(), org.trim()).filter { it.isNotEmpty() }.joinToString(" · ").ifEmpty { null }

internal fun phonetic(draft: ContactDraft): String? =
    listOf(draft.phoneticGiven.trim(), draft.phoneticFamily.trim())
        .filter {
            it.isNotEmpty()
        }.joinToString(" ")
        .ifEmpty { null }

internal fun emailOf(draft: ContactDraft): String? =
    (
        draft.emails.firstOrNull { it.primary && it.value.isNotBlank() }
            ?: draft.emails.firstOrNull { it.value.isNotBlank() }
    )?.value
        ?.trim()

internal fun fieldTitle(
    kind: FieldKind,
    label: String?,
    fallback: UiText = UiText.Res(R.string.contacts_other),
): UiText =
    when (kind) {
        FieldKind.Mobile -> UiText.Res(R.string.contacts_mobile)
        FieldKind.Home -> UiText.Res(R.string.contacts_home)
        FieldKind.Work -> UiText.Res(R.string.contacts_work)
        FieldKind.Custom -> label?.takeIf { it.isNotBlank() }?.let { UiText.Literal(it) } ?: fallback
        FieldKind.Other -> fallback
    }

internal fun relationTitle(relation: DraftRelation): UiText =
    when (relation.kind) {
        RelationKind.Custom -> {
            relation.label.takeIf { it.isNotBlank() }?.let { UiText.Literal(it) }
                ?: UiText.Res(R.string.contacts_related)
        }

        else -> {
            UiText.Res(relationWord(relation.kind))
        }
    }

/** What a kind of relation is called ("Mother"). */
@StringRes
internal fun relationWord(kind: RelationKind): Int =
    when (kind) {
        RelationKind.Spouse -> R.string.contacts_relation_spouse
        RelationKind.Partner -> R.string.contacts_relation_partner
        RelationKind.Child -> R.string.contacts_relation_child
        RelationKind.Mother -> R.string.contacts_relation_mother
        RelationKind.Father -> R.string.contacts_relation_father
        RelationKind.Parent -> R.string.contacts_relation_parent
        RelationKind.Brother -> R.string.contacts_relation_brother
        RelationKind.Sister -> R.string.contacts_relation_sister
        RelationKind.Relative -> R.string.contacts_relation_relative
        RelationKind.Friend -> R.string.contacts_relation_friend
        RelationKind.Manager -> R.string.contacts_relation_manager
        RelationKind.Assistant -> R.string.contacts_relation_assistant
        RelationKind.Custom -> R.string.contacts_custom
    }
