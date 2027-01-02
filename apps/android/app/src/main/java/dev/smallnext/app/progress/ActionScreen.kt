package dev.smallnext.app.progress

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import dev.smallnext.app.R
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal const val FIREFLY_JAR = "fireflyJar"
internal const val NOTES_HANDLE = "notesHandle"

/** 병이 보이는 가장 작은 높이다. 공간이 이보다 작으면 병을 숨긴다(DESIGN 큰 글꼴). */
private val JAR_MIN_HEIGHT = 72.dp

/** 헤매는 반딧불이가 움직이는 자리의 크기다. 병이 숨으면 너비는 가로 전체다. */
private val WANDERER_WIDTH = 240.dp
internal val WANDERER_HEIGHT = 96.dp

/**
 * 실행 화면이다. 위에서 아래로 병 자리, 행동 글, `약 N분`·`끝나면`·`원래`, `되돌리기`와 `설명·메모`가 온다.
 * 막대가 본문에 있으면 [dismissHint]가 있는 동안 한 번만 보이는 `더 작게` 힌트가 명령 위에 온다.
 * 대상 설명·자료·결과·결과 메모는 [ActionNotesSheet]에 있다. 입력 초안은 시트 밖(이 화면)이 가져 시트를 닫아도 남는다.
 * [availableHeight]는 머리줄 아래 보이는 높이다. 병은 행동 글과 겹치지 않게 남는 공간에 맞춰 줄고, 모자라면 숨는다.
 */
@Composable
internal fun ActionContent(
    card: ActionCard,
    smallerStatus: SmallerStatus?,
    dismissHint: (() -> Unit)?,
    commandsInBody: Boolean,
    availableHeight: Dp,
    commandsEnabled: Boolean = true,
    completed: Int,
    reduceMotion: Boolean,
    undone: Boolean,
    notesOpen: Boolean,
    setNotesOpen: (Boolean) -> Unit,
    suggestionInput: SuggestionInput?,
    smaller: () -> Unit,
    cancel: () -> Unit,
    undo: () -> Unit,
    defer: () -> Unit,
    save: (suspend () -> Unit) -> Unit,
    storageFailed: Boolean,
    flow: ProgressFlow,
    run: (suspend () -> Unit) -> Unit,
    saveDraft: (String, Long) -> Job,
    cardCommands: Mutex,
    draftInputs: MutableMap<Long, String>,
    anchors: EffectAnchors,
    jarRises: Boolean = true,
    complete: () -> Unit,
) {
    var draftText by rememberSaveable(card.id) { mutableStateOf(card.draft) }
    // 기록하는 동안 버튼을 꺼 연타로 같은 결과가 두 번 기록되지 않게 한다.
    var recording by remember(card.id) { mutableStateOf(false) }
    // 마지막 자동 저장이다. 결과를 기록하기 전에 끝나기를 기다려, 늦은 초안 저장이 기록한 결과를 초안으로 되살리지 않게 한다.
    val lastSave = remember(card.id) { arrayOfNulls<Job>(1) }
    // 화면을 다시 만들면 입력란은 복구되지만 끝나지 않은 자동 저장은 취소된다. 복구한 입력을 다시 저장한다.
    LaunchedEffect(card.id) {
        if (draftText != card.draft) lastSave[0] = saveDraft(draftText, card.id)
    }
    // 완료를 누르면 사라지는 이 화면의 완료 수도 늘어난다. 그때 안내가 먼저 빠져 병이 움직이지 않게 처음 값으로 정한다.
    val startedEmpty = remember(card.id) { completed == 0 }
    JarAbove(
        availableHeight,
        jar = { FireflyJar(completed, reduceMotion, anchors.jarMotion, it.testTag(FIREFLY_JAR).reportBounds { r -> anchors.jar = r }, rise = jarRises) },
        // 완료한 행동이 없을 때만 빈 병이 무엇인지 알린다. 큰 글꼴에서는 행동 글의 자리를 먼저 둔다.
        hint = if (startedEmpty && !isLargeText()) ({ EmptyJarHint() }) else null,
        onHintHeight = { anchors.hintHeights[card.id] = it },
    ) {
        Column(Modifier.onSizeChanged { anchors.contentHeights[card.id] = it.height }, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val quiet = card.origin != null
            Text(
                card.task,
                Modifier.fillMaxWidth().semantics { heading() }.reportBounds { anchors.text = it },
                style = (if (quiet) FireflyType.actionQuiet else FireflyType.action).copy(
                    // 행동 글의 빛 번짐은 약하게 둔다. 남은 범위 안내가 함께 보일 때는 두지 않는다.
                    shadow = if (quiet) null else Shadow(FireflyColors.firefly.copy(alpha = .28f), blurRadius = 18f),
                ),
                color = FireflyColors.ink,
            )
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                MetaRow(stringResource(R.string.estimate_label), stringResource(R.string.minutes_value, card.estimatedMinutes)) { DecorativeIcon(R.drawable.ic_clock) }
                MetaRow(stringResource(R.string.done_when_label), card.doneWhen, style = MaterialTheme.typography.bodyLarge) { DecorativeIcon(R.drawable.ic_flag) }
                // 남은 범위는 원래 행동 옆의 작은 빛으로 남는다. 되돌리거나 완료할 때까지 켜져 있다.
                card.origin?.let { MetaRow(stringResource(R.string.split_origin), it.task, strong = false) { RemainingLight() } }
            }
            if (undone) Secondary(stringResource(R.string.undo_notice))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), maxItemsInEachRow = if (isLargeText()) 1 else Int.MAX_VALUE) {
                // '되돌리기'는 되돌릴 분할 원본이 있을 때만 보인다(기존 메뉴와 같은 조건).
                if (quiet) QuietButton(R.string.undo_split, R.drawable.ic_undo, undo)
                QuietButton(R.string.notes, R.drawable.ic_note) { setNotesOpen(true) }
            }
            if (commandsInBody) {
                // 더 작게 연출이 도는 동안 본문 명령도 막대처럼 잠시 누를 수 없고 투명도 0.4로 보인다.
                Column(Modifier.padding(top = 12.dp).alpha(if (commandsEnabled) 1f else .4f), Arrangement.spacedBy(12.dp)) {
                    dismissHint?.let { SmallerHintRow(it) }
                    CommandButton(R.string.complete, paused = !commandsEnabled, onClick = complete)
                    if (smallerStatus is SmallerStatus.Question) {
                        QuestionAnswer(smallerStatus.question, R.string.smaller_question_prompt, R.string.smaller_question_example, suggestionInput, flow, run, save)
                    } else {
                        SmallerSection(smallerStatus, smaller, cancel, paused = !commandsEnabled)
                    }
                    CommandButton(R.string.defer, prominent = false, paused = !commandsEnabled, onClick = defer)
                    if (smallerStatus is SmallerStatus.Question) ReportSuggestion(ReportableSuggestion.Kind.QUESTION, smallerStatus.question)
                }
            }
        }
    }
    if (notesOpen) {
        ActionNotesSheet(
            card,
            draftText,
            onDraftChange = { text ->
                // 사라지는 카드에 늦게 들어온 입력은 받지 않는다.
                if ((flow.state.value.screen as? ProgressScreen.CurrentAction)?.card?.id == card.id) {
                    draftText = text
                    lastSave[0] = saveDraft(text, card.id)
                }
            },
            recording = recording,
            record = {
                // 다시 그리기 전에 들어온 두 번째 탭도 막는다.
                if (!recording) {
                    val text = draftText
                    recording = true
                    run {
                        try {
                            cardCommands.withLock {
                                lastSave[0]?.join()
                                flow.recordResult(text, card.id)
                                // 기록하는 동안 더 적은 내용은 초안으로 남긴다.
                                if (draftText == text) {
                                    draftText = ""
                                    draftInputs[card.id] = ""
                                }
                            }
                        } finally {
                            recording = false
                        }
                    }
                }
            },
            storageFailed = storageFailed,
            saveAgain = if (storageFailed && draftText != card.draft) ({ lastSave[0] = saveDraft(draftText, card.id) }) else null,
            onDismiss = { setNotesOpen(false) },
        )
    }
}

/** 빈 병 아래 한 줄이다. */
@Composable
private fun EmptyJarHint() {
    Text(
        stringResource(R.string.empty_jar_hint),
        Modifier.fillMaxWidth(),
        style = MaterialTheme.typography.bodySmall,
        color = FireflyColors.inkSecondary,
        textAlign = TextAlign.Center,
    )
}

/**
 * [content] 위에 병을 둔다. 병은 [availableHeight]에서 [content]를 뺀 남는 공간의 가운데 아래쪽에 놓인다.
 * 크기는 [jarSize]가 정하고, 높이가 [JAR_MIN_HEIGHT]보다 작으면 병을 숨긴다.
 *
 * [hint]는 병과 [content] 사이의 한 줄이다. 병과 함께 들어가지 않으면 이 줄만 숨기고, 병이 숨으면 함께 숨긴다.
 * 차지한 높이(아래 간격 포함, 없으면 0)는 [onHintHeight]로 알린다.
 * [wanderer]는 병 위쪽에 겹치는 장식이라 자리를 차지하지 않는다. 병이 숨으면 [content] 맨 위에 가로 전체로 놓인다.
 */
@Composable
internal fun JarAbove(
    availableHeight: Dp,
    jar: @Composable (Modifier) -> Unit,
    hint: (@Composable () -> Unit)? = null,
    onHintHeight: (Int) -> Unit = {},
    wanderer: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    Layout(
        content = {
            Box { jar(Modifier.fillMaxSize()) }
            Box { content() }
            Box { hint?.invoke() }
            Box { wanderer?.invoke() }
        },
    ) { measurables, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val rest = measurables[1].measure(loose)
        val gap = 16.dp.roundToPx()
        val spaceAbove = { below: Int -> availableHeight.roundToPx() - below - gap }
        val jarFor = { below: Int -> jarSize(constraints.maxWidth.toFloat(), spaceAbove(below).toFloat(), density) }
        val fits = { below: Int -> jarFor(below).height.toInt() >= JAR_MIN_HEIGHT.roundToPx() }
        // 병이 숨는 기준은 이 줄이 없을 때와 같다. 이 줄까지 넣으면 병이 숨을 때는 이 줄을 뺀다(iOS `JarAboveLayout.plan`과 같음).
        val hintSpace = if (hint == null) 0 else measurables[2].minIntrinsicHeight(constraints.maxWidth) + 12.dp.roundToPx()
        val hinted = hintSpace > 0 && fits(rest.height + hintSpace)
        // 보이지 않는 줄은 재거나 놓지 않아 접근성 트리에도 없다.
        val hintPlaceable = if (hinted) measurables[2].measure(loose) else null
        onHintHeight(if (hinted) hintSpace else 0)
        val below = rest.height + if (hinted) hintSpace else 0
        val space = spaceAbove(below)
        val size = jarFor(below)
        val jarHeight = size.height.toInt()
        val jarWidth = size.width.toInt()
        val shown = fits(below)
        // 숨긴 병도 크기 0으로 놓아 자리 보고가 null로 바뀌게 한다.
        val jarPlaceable = measurables[0].measure(if (shown) Constraints.fixed(jarWidth, jarHeight) else Constraints.fixed(0, 0))
        val wandererHeight = WANDERER_HEIGHT.roundToPx()
        val wandererPlaceable = if (wanderer == null) null else measurables[3].measure(
            Constraints.fixed(if (shown) WANDERER_WIDTH.roundToPx() else constraints.maxWidth, wandererHeight),
        )
        val top = when {
            shown -> space + gap
            wandererPlaceable != null -> wandererHeight + gap
            else -> 0
        }
        layout(constraints.maxWidth, top + below) {
            jarPlaceable.placeRelative(if (shown) (constraints.maxWidth - jarWidth) / 2 else 0, if (shown) space - jarHeight else 0)
            hintPlaceable?.placeRelative(0, top)
            rest.placeRelative(0, top + below - rest.height)
            wandererPlaceable?.let {
                it.placeRelative((constraints.maxWidth - it.width) / 2, if (shown) space - jarHeight - 8.dp.roundToPx() - it.height else 0)
            }
        }
    }
}

/**
 * `설명·메모` 시트다. 대상 이름(없으면 `설명·메모`)이 제목이고, 설명, 자료 링크, 앞서 남긴 결과, 이 행동의 결과 메모 입력과 `남기기`, `제안 신고`를 담는다.
 * 입력은 [onDraftChange]로 바로 자동 저장된다. 저장에 실패했으면 [saveAgain]이 `입력 다시 저장`을 보인다.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ActionNotesSheet(
    card: ActionCard,
    draftText: String,
    onDraftChange: (String) -> Unit,
    recording: Boolean,
    record: () -> Unit,
    storageFailed: Boolean,
    saveAgain: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    // 시트는 별도 창이라 안에서 읽은 처리기는 이 화면의 것과 다를 수 있다. 바깥에서 읽어 넘긴다.
    val uriHandler = LocalUriHandler.current
    // 작은 화면에서도 입력란과 `남기기`가 보이게 처음부터 끝까지 펼친다. 키보드가 올라오면 시트가 그만큼 줄고 본문을 스크롤한다.
    val sheet = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet, shape = FireflyShapes.sheet, containerColor = FireflyColors.sheet) {
        NotesBody(card, draftText, onDraftChange, recording, record, storageFailed, saveAgain, uriHandler, onDismiss)
    }
}

@Composable
private fun NotesBody(
    card: ActionCard,
    draftText: String,
    onDraftChange: (String) -> Unit,
    recording: Boolean,
    record: () -> Unit,
    storageFailed: Boolean,
    saveAgain: (() -> Unit)?,
    uriHandler: UriHandler,
    onDismiss: () -> Unit,
) {
    Column(
        Modifier.verticalScroll(rememberScrollState()).padding(start = FireflySpacing.screenX, end = FireflySpacing.screenX, bottom = 24.dp),
        Arrangement.spacedBy(16.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(FireflySpacing.compact), verticalAlignment = Alignment.CenterVertically) {
            Text(card.targetName ?: stringResource(R.string.notes), Modifier.weight(1f).semantics { heading() }, style = FireflyType.sheetTitle)
            EdgeTextButton(R.string.close, atEnd = true, onClick = onDismiss)
        }
        card.targetDescription?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
        // 기기 브라우저로 연다. 열 앱이 없어도 화면을 닫지 않는다.
        for (link in card.materialLinks.filter(CandidatePolicy::isWebLink)) {
            // 주소는 길어서 어디로 가는지만 보인다. 여는 주소는 전체 주소다.
            val host = link.toUri().host ?: link
            Chip(host, Modifier.fillMaxWidth(), R.drawable.ic_link, label = stringResource(R.string.link_label, host)) { runCatching { uriHandler.openUri(link) } }
        }
        ResultSection(R.string.previous_results, card.previousResults)
        ResultSection(R.string.action_results, card.results)
        val label = stringResource(R.string.action_result_input)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            // 이름은 입력란이 읽는다. 두 번 읽히지 않게 보이는 글자는 접근성 트리에서 뺀다.
            Text(label, Modifier.clearAndSetSemantics {}, style = FireflyType.fieldLabel, color = FireflyColors.inkSecondary)
            OutlinedTextField(
                draftText,
                onDraftChange,
                Modifier.fillMaxWidth().fieldName(label),
                placeholder = { Text(stringResource(R.string.action_result_placeholder), Modifier.clearAndSetSemantics {}) },
                minLines = 3,
                maxLines = 8,
                shape = FireflyShapes.button,
            )
        }
        CommandButton(R.string.record_result, enabled = draftText.isNotBlank() && !recording, prominent = false, onClick = record)
        if (storageFailed) StorageFailure()
        if (saveAgain != null) {
            CommandButton(R.string.save_draft_again, prominent = false, onClick = saveAgain)
        }
        ReportSuggestion(ReportableSuggestion.Kind.ACTION, "${card.task}\n${card.doneWhen}")
    }
}

@Composable
private fun Secondary(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = FireflyColors.inkSecondary)
}

/**
 * 테두리 없는 글자 버튼이다. 행동 글 근처는 그러데이션이 밝아 선 색 테두리가 3:1을 못 지키므로 테두리를 두지 않는다.
 * 완료 조건보다 눈에 띄지 않게 다른 버튼보다 작고 가는 글자를 쓴다.
 */
@Composable
private fun QuietButton(@StringRes title: Int, @DrawableRes icon: Int, onClick: () -> Unit) {
    // 아이콘의 왼쪽을 행동 글과 맞춘다.
    TextButton(onClick, Modifier.heightIn(min = FireflySpacing.touchMin), contentPadding = PaddingValues(end = 12.dp)) {
        DecorativeIcon(icon)
        Text(
            stringResource(title),
            Modifier.padding(start = 8.dp),
            color = FireflyColors.ink,
            style = MaterialTheme.typography.labelLarge.copy(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium),
        )
    }
}

/** 첫 행동에서 한 번만 보이는 `더 작게` 힌트다. 닫거나 막대의 버튼을 쓰면 다시 보이지 않는다. */
@Composable
private fun SmallerHintRow(dismiss: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(FireflyColors.chip, FireflyShapes.chip).padding(start = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(R.string.smaller_hint), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
        IconButton(dismiss, Modifier.size(FireflySpacing.touchMin)) {
            Icon(painterResource(R.drawable.ic_close), stringResource(R.string.smaller_hint_close), Modifier.size(scaledIcon(20.sp)), FireflyColors.inkSecondary)
        }
    }
}

/**
 * 하단 고정 막대다. `완료`(약 1.6배 넓게), `더 작게`, `나중에`가 한 줄에 있다.
 * 더 작게를 기다리거나 실패하면 막대 위 줄에 상태와 `취소`가 나온다. 그 줄의 높이를 미리 잡아 버튼이 움직이지 않고, `취소`는 `더 작게` 자리에 오지 않는다(#64).
 * 같은 줄에 [dismissHint]가 있는 동안 한 번만 보이는 `더 작게` 힌트가 나온다. 힌트가 사라져도 버튼과 병은 움직이지 않는다.
 * 막대 위 손잡이를 끌어올리면 `설명·메모` 시트가 열린다. 같은 시트는 화면의 `설명·메모` 버튼으로도 연다.
 * 낮은 창([compact])에서는 행동 글이 보일 자리를 남기려고 버튼 한 줄만 둔다. 손잡이와 힌트는 없고, 상태 줄은 기다리거나 실패한 동안에만 버튼 위에 나온다.
 */
@Composable
internal fun ActionBar(
    smallerStatus: SmallerStatus?,
    dismissHint: (() -> Unit)?,
    compact: Boolean,
    storageFailed: Boolean,
    enabled: Boolean = true,
    complete: () -> Unit,
    smaller: () -> Unit,
    cancel: () -> Unit,
    defer: () -> Unit,
    openNotes: () -> Unit,
) {
    // 손잡이가 없으면 스크롤하는 본문이 버튼에 붙지 않게 위를 띄운다.
    val edges = Modifier.padding(horizontal = FireflySpacing.screenX).padding(top = if (compact) 8.dp else 0.dp, bottom = 12.dp)
    Column(edges.alpha(if (enabled) 1f else .4f), Arrangement.spacedBy(8.dp)) {
        if (!compact) NotesHandle { if (enabled) openNotes() }
        if (storageFailed) StorageFailure()
        val gate = LocalConsentGate.current
        if (gate.declined) ConsentDeclined()
        if (compact) {
            SmallerLine(smallerStatus, cancel)
        } else {
            ReservingHeight({ SmallerLine(SmallerStatus.Waiting, {}, enabled = false) }) { if (dismissHint != null) SmallerHintRow(dismissHint) else SmallerLine(smallerStatus, cancel) }
        }
        // 한 버튼의 글자가 두 줄이 돼도 세 버튼의 높이가 같다.
        Row(Modifier.height(IntrinsicSize.Min), Arrangement.spacedBy(8.dp)) {
            Button(complete, Modifier.weight(1.6f).heightIn(min = FireflySpacing.barButton).fillMaxHeight(), enabled, shape = FireflyShapes.button, colors = primaryButtonColors(paused = true)) {
                Text(stringResource(R.string.complete))
            }
            BarOutline(R.string.smaller, Modifier.weight(1f).fillMaxHeight(), enabled = smallerStatus != SmallerStatus.Waiting, paused = !enabled) { gate.ask(R.string.ai_consent_agree, smaller) }
            BarOutline(R.string.defer, Modifier.weight(1f).fillMaxHeight(), paused = !enabled, onClick = defer)
        }
    }
}

@Composable
private fun BarOutline(@StringRes title: Int, modifier: Modifier, enabled: Boolean = true, paused: Boolean = false, onClick: () -> Unit) {
    OutlinedButton(
        onClick,
        modifier.heightIn(min = FireflySpacing.barButton),
        enabled && !paused,
        shape = FireflyShapes.button,
        colors = outlineButtonColors(paused = paused),
        border = outlineButtonBorder,
        // 좁은 화면(320dp)과 글꼴 배율 1.3에서도 `나중에`가 낱말 가운데에서 갈라지지 않게 좌우 여백을 줄인다. 모자라면 줄바꿈하고 버튼이 높아진다.
        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp),
    ) { Text(stringResource(title), textAlign = TextAlign.Center) }
}

/** 더 작게를 기다리는 동안의 진행 표시·문구·`취소`, 또는 실패 이유다. 상태가 없으면 비어 있다. */
@Composable
private fun SmallerLine(status: SmallerStatus?, cancel: () -> Unit, enabled: Boolean = true) {
    when (status) {
        SmallerStatus.Waiting -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            val message = stringResource(R.string.preparing_smaller)
            Row(Modifier.weight(1f).semantics(mergeDescendants = true) {}, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                InlineProgress()
                Text(message, style = MaterialTheme.typography.bodyMedium)
            }
            TextButton(cancel, Modifier.heightIn(min = FireflySpacing.touchMin), enabled) { Text(stringResource(R.string.cancel), color = FireflyColors.ink) }
        }
        is SmallerStatus.Problem -> Text(problemDetail(LocalResources.current, status.problem, LocalConsentGate.current.missing), style = MaterialTheme.typography.bodyMedium)
        is SmallerStatus.Question, null -> Unit
    }
}

/** 끌어올리면 `설명·메모` 시트를 여는 손잡이다. 장식이라 읽지 않는다. 같은 동작은 보이는 `설명·메모` 버튼이 한다. */
@Composable
private fun NotesHandle(open: () -> Unit) {
    val openCurrent by rememberUpdatedState(open)
    Box(
        Modifier.fillMaxWidth().height(24.dp).testTag(NOTES_HANDLE).clearAndSetSemantics {}.pointerInput(Unit) {
            var dragged = 0f
            detectVerticalDragGestures(
                onDragStart = { dragged = 0f },
                onDragEnd = { if (dragged < -24.dp.toPx()) openCurrent() },
            ) { _, amount -> dragged += amount }
        },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.width(36.dp).height(4.dp).background(FireflyColors.line, RoundedCornerShape(2.dp)))
    }
}

/** 나눈 행동의 남은 범위를 뜻하는 작은 빛이다. 장식이라 스크린리더가 건너뛰고, 뜻은 옆 글이 전한다. */
@Composable
private fun RemainingLight() {
    Canvas(Modifier.size(with(LocalDensity.current) { 14.sp.toDp() }).clearAndSetSemantics {}) {
        fireflyGlow(center, size.minDimension / 2, .35)
        fireflyDot(center, size.minDimension * 1.8f / 14, FireflyColors.fireflyCore, .8)
    }
}

/**
 * 완료 직후의 화면이다. 행동 글 자리에 `하나 끝났어요.`가 불티가 옅어진 뒤 페이드로 나온다. 병이 숨어 있었으면 병 없이 문구만 보인다.
 * 병은 불티가 닿기 전까지 누르기 전의 수를, 닿은 뒤([arrived])에는 하나 더한 수를 보인다.
 * 불티가 없으면([reduceMotion]) 문구가 바로 보이고 병에 새 점이 바로 나타난다.
 */
@Composable
internal fun CompletionStage(completion: Completion, arrived: Boolean, availableHeight: Dp, reduceMotion: Boolean, anchors: EffectAnchors) {
    val alpha = remember(completion) { Animatable(if (reduceMotion) 1f else 0f) }
    LaunchedEffect(completion) {
        if (!reduceMotion) {
            // 불티와 연출 종료는 실제 시간을 쓴다. tween의 지연은 애니메이터 배율을 따라 늘어나 문구가 연출이 끝난 뒤에 나올 수 있다.
            delay((FireflyMotion.COMPLETE_MILLIS * FireflyMotion.COMPLETE_TEXT).toLong())
            alpha.animateTo(1f, tween(FireflyMotion.TEXT_FADE_MILLIS))
        }
    }
    val count = completion.completedBefore + if (arrived) 1 else 0
    // 상한을 넘긴 완료는 보이는 수가 그대로이고 병 안의 무리가 한 번 함께 반짝인다.
    val sparkle = arrived && completion.completedBefore >= FireflyMotion.JAR_CAP
    val text = @Composable {
        Text(
            stringResource(R.string.completion_done),
            Modifier.fillMaxWidth().graphicsLayer { this.alpha = alpha.value },
            style = FireflyType.completion,
            color = FireflyColors.ink,
        )
    }
    if (!completion.jar) return text()
    JarAbove(availableHeight, jar = { FireflyJar(count, reduceMotion, anchors.jarMotion, it.testTag(FIREFLY_JAR).reportBounds { r -> anchors.jar = r }, rise = false, sparkle = sparkle) }) {
        with(LocalDensity.current) {
            Box(Modifier.padding(top = completion.hintHeight.toDp()).heightIn(min = completion.contentHeight.toDp())) { text() }
        }
    }
}
