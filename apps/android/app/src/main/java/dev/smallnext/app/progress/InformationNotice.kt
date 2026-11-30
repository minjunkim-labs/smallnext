package dev.smallnext.app.progress

import com.google.gson.annotations.SerializedName

/**
 * 공급자가 근거 부족을 알린 마지막 안내다. iOS `InformationNotice`와 같은 값이다. 목표별로 하나만 저장한다.
 * [inputFingerprint]는 안내를 받은 요청의 입력 지문이다. 이 안내가 지금 입력에 대한 것인지는 지문을 다시 만들어 비교한다.
 */
data class InformationNotice(
    val requestId: Long,
    val requestKind: SuggestionKind,
    val goalRevision: Int,
    val inputFingerprint: String,
    val reason: String,
    /** 수신 시각이다. epoch 밀리초. */
    val receivedAt: Long,
    /** 안내를 받을 때 현재 행동이었던 행동이다. 없으면 null이다. */
    val currentActionId: Long?,
    /**
     * 안내를 받은 요청에 담아 보낸 보충 입력이다. [ServerSuggestionProvider.normalizedText]로 정규화했고, 담지 않았으면 빈 문자열이다.
     * 이 값이 새로 확인한 값과 같은지로 '새 정보가 생겼는지'를 정한다. 이 필드가 없던 때 저장한 안내는 null이다.
     */
    val supplementalText: String? = null,
)

/**
 * 목표별 보충 입력이다. iOS `SupplementalContext`와 같다. 확인해 저장한 값과 아직 확인하지 않은 초안은 따로 보관한다.
 * 저장만으로는 AI에 보내지 않는다. 전송은 '새 정보로 다시 제안'에서만 확인값을 보낸다.
 * 저장 레코드가 없는 목표는 이 값 자체가 null이다. 빈 초안(`draftText == ""`)과 구분한다.
 */
data class SupplementalContext(
    val confirmedText: String = "",
    val draftText: String? = null,
    val lastNotice: InformationNotice? = null,
    /** 확인값을 마지막으로 바꾼 때의 목표 리비전이다. 확인한 적이 없으면 null이다. */
    val confirmedRevision: Int? = null,
) {
    /**
     * 마지막 안내를 받은 뒤 새 정보를 확인해 저장했는지다. 안내를 받은 요청에 담은 값과 지금 확인값이 다를 때만 true다.
     * 확인값을 바꿨다가 안내 당시 값으로 되돌리면 false다. 담은 값을 모르는 이전 안내는 확인한 리비전만 비교한다.
     */
    val hasChangesSinceNotice: Boolean
        get() {
            val notice = lastNotice ?: return false
            val revision = confirmedRevision ?: return false
            if (revision <= notice.goalRevision) return false
            val sent = notice.supplementalText ?: return true
            return ServerSuggestionProvider.normalizedText(confirmedText) != sent
        }
}

/**
 * 목표별 보충 맥락 메타데이터(`supplemental_context:<목표 ID>`)의 저장 형태다. 키 이름은 iOS `SupplementalContext`와 같다.
 * [confirmedText]·[draftText]는 보충 입력이고 [lastNotice]는 공급자가 근거 부족을 알린 마지막 안내다.
 */
internal data class StoredSupplementalContext(
    @SerializedName("confirmed_text") val confirmedText: String = "",
    @SerializedName("draft_text") val draftText: String? = null,
    @SerializedName("last_notice") val lastNotice: StoredNotice? = null,
    @SerializedName("confirmed_revision") val confirmedRevision: Int? = null,
    /** 확인값을 담아 보낸 '새 정보로 다시 제안' 요청과 그 수동 재시도 중 가장 마지막 요청의 ID다. */
    @SerializedName("reproposal_request_id") val reproposalRequestId: Long? = null,
) {
    fun toPublic() = SupplementalContext(confirmedText, draftText, lastNotice?.toNotice(), confirmedRevision)
}

internal data class StoredNotice(
    @SerializedName("request_id") val requestId: Long,
    @SerializedName("request_kind") val requestKind: String,
    @SerializedName("goal_revision") val goalRevision: Int,
    @SerializedName("input_fingerprint") val inputFingerprint: String,
    @SerializedName("reason") val reason: String,
    @SerializedName("received_at") val receivedAt: Long,
    @SerializedName("current_action_id") val currentActionId: Long?,
    @SerializedName("supplemental_text") val supplementalText: String? = null,
) {
    /** 알 수 없는 요청 종류가 저장돼 있으면 null이다. 안내로 보이지 않는다. */
    fun toNotice(): InformationNotice? = SuggestionKind.of(requestKind)?.let {
        InformationNotice(requestId, it, goalRevision, inputFingerprint, reason, receivedAt, currentActionId, supplementalText)
    }
}
