package dev.smallnext.app.progress

/**
 * 공유 계약 `contracts/fixtures/insufficient-info.json`의 문구다. iOS `InsufficientInfoFixture`와 같은 값을 쓴다.
 * 계기 테스트(androidTest)는 저장소 파일을 읽을 수 없어 값을 옮겨 둔다. JVM 테스트 `InsufficientInfoFixtureDriftTest`가 파일과 같은지 대조한다.
 * 값은 따옴표·역슬래시·개행 없이 한 줄 문자열 상수로 둔다. 대조가 이 형태를 전제로 읽는다.
 */
object InsufficientInfoFixture {
    /** `response.proposal.reason`이다. */
    const val REASON = "현재 제공된 정보로는 당시 역할을 확인할 수 없고, 유용한 중간 단계나 새로 물을 내용도 제시하기 어려워요."

    /** `question`이다. */
    const val QUESTION = "직접 확인할 수 있는 기록이 있나요?"

    /** `answer`다. */
    const val ANSWER = "모르고 확인할 자료도 없어요."

    // 첫 행동 요청의 공유 `input`이다. 서버 경로 테스트가 Android의 송신 본문을 이 값과 대조한다.

    /** `input.goal`이다. */
    const val INPUT_GOAL = "과거 경력 사실 정리"

    /** `input.current_blocker`다. */
    const val INPUT_BLOCKER = "당시 역할을 모르고 기억도 나지 않으며 확인할 자료도 없어요."

    /** `input.available`의 `현재 상태: ` 뒤 값이다. */
    const val INPUT_STATE = "확인 가능한 자료와 추가로 답할 내용이 없어요."

    // `supplemental_first_action`이다. `confirmed_text`는 두 줄을 `\r\n`으로 잇는다. 값이 `\r\n`을 담을 수 없어 두 줄로 나눠 둔다.

    const val SUPPLEMENTAL_LINE_1 = "제가 첫 문단을 작성했어요."

    const val SUPPLEMENTAL_LINE_2 = "資料は手元の抜粋です。 https://example.invalid/selected"

    /** `draft_text`다. 보내지 않는 초안이다. */
    const val SUPPLEMENTAL_DRAFT = "아직 확인하지 않은 다른 초안"

    /** `available_fact`에서 확인값 앞에 붙는 문구다. */
    const val SUPPLEMENTAL_FACT_PREFIX = "사용자가 확인해 저장한 보충 내용(외부 검증 미확인): "

    /** `response.proposal.action`이다. */
    const val SUPPLEMENTAL_ACTION = "확인한 첫 문단을 메모에 옮기기"

    /** 새 정보를 받은 뒤 서버가 되묻는 `supplemental_question`이다. */
    const val SUPPLEMENTAL_QUESTION = "選んだ資料はいつの記録ですか？"

    /** `response.proposal.completion_condition`이다. */
    const val SUPPLEMENTAL_COMPLETION = "사용자 진술로 표시한 첫 문단이 메모에 있다"

    /** `confirmed_text`다. */
    val SUPPLEMENTAL_CONFIRMED = SUPPLEMENTAL_LINE_1 + "\r\n" + SUPPLEMENTAL_LINE_2

    /** `available_fact`다. */
    val SUPPLEMENTAL_FACT = SUPPLEMENTAL_FACT_PREFIX + SUPPLEMENTAL_CONFIRMED
}
