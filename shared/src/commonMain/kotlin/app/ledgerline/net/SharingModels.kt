package app.ledgerline.net

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/*
 * Wire types of the Ledgerline sharing server (server/openapi.json). Money is integer paise; dates
 * are "yyyy-MM-dd" (India); timestamps are ISO strings. Unknown fields from the server are ignored,
 * and requests carry only the fields below: the server rejects unknown fields, so a UTR, VPA or
 * account number cannot ride along by accident (and the types have no place for one).
 */

@Serializable data class GoogleSignInRequest(val idToken: String, val inviteToken: String? = null)
@Serializable data class RefreshRequest(val refreshToken: String)

@Serializable
data class TokenPairView(
    val accessToken: String,
    val accessTokenExpiresIn: Long,
    val refreshToken: String,
    val refreshTokenExpiresAt: String,
)

@Serializable
data class MeView(
    val id: String,
    val name: String,
    val email: String? = null,
    val avatarUrl: String? = null,
    val upiVpa: String? = null,
    val upiVisible: Boolean = false,
    val createdAt: String = "",
)

@Serializable
data class InviteAcceptedView(
    val kind: String,
    val groupId: String? = null,
    val memberId: String? = null,
    val friendUserId: String? = null,
    val alreadyAccepted: Boolean = false,
)

@Serializable data class InviteOutcomeView(val accepted: Boolean, val result: InviteAcceptedView? = null, val errorCode: String? = null)

@Serializable data class SignInView(val user: MeView, val created: Boolean, val tokens: TokenPairView, val invite: InviteOutcomeView? = null)

/** PATCH /me. Leave a field null to keep it. The owner's own UPI ID is theirs to share or not. */
@Serializable data class UpdateProfileRequest(val name: String? = null, val upiVpa: String? = null, val upiVisible: Boolean? = null)

@Serializable data class FriendGroupBalanceView(val groupId: String, val groupName: String, val netPaise: Long)

@Serializable
data class FriendView(
    val userId: String,
    val name: String,
    val avatarUrl: String? = null,
    val upiAvailable: Boolean = false,
    val netPaise: Long = 0,
    val groups: List<FriendGroupBalanceView> = emptyList(),
    val since: String = "",
)

@Serializable data class CreateGroupRequest(val id: String, val name: String, val simplifyDebts: Boolean? = null)
@Serializable data class UpdateGroupRequest(val version: Int, val name: String? = null, val simplifyDebts: Boolean? = null)

@Serializable
data class MemberView(
    val id: String,
    val userId: String? = null,
    val displayName: String,
    val avatarUrl: String? = null,
    val role: String = "member",
    val placeholder: Boolean = false,
    val active: Boolean = true,
    val upiAvailable: Boolean = false,
    val position: Int = 0,
)

@Serializable
data class GroupView(
    val id: String,
    val name: String,
    val currency: String = "INR",
    val simplifyDebts: Boolean = true,
    val version: Int = 1,
    val createdAt: String = "",
    val updatedAt: String = "",
    val myMemberId: String,
    val myRole: String = "member",
    val members: List<MemberView> = emptyList(),
)

@Serializable
data class GroupSummaryView(
    val id: String,
    val name: String,
    val currency: String = "INR",
    val simplifyDebts: Boolean = true,
    val version: Int = 1,
    val memberCount: Int = 0,
    val myMemberId: String,
    val myNetPaise: Long = 0,
    val updatedAt: String = "",
)

@Serializable data class AddMemberRequest(val id: String, val displayName: String)

@Serializable data class MemberBalanceView(val memberId: String, val displayName: String, val netPaise: Long)
@Serializable data class TransferView(val fromMemberId: String, val toMemberId: String, val amountPaise: Long)

@Serializable
data class BalancesView(
    val groupId: String,
    val simplified: Boolean,
    val members: List<MemberBalanceView> = emptyList(),
    val transfers: List<TransferView> = emptyList(),
    val pairwise: List<TransferView> = emptyList(),
)

@Serializable data class PayerInput(val memberId: String, val paidPaise: Long)
/** value: exact paise, percent basis points (10000 = 100%) or integer shares; omitted for equal. */
@Serializable data class ShareInput(val memberId: String, val value: Long? = null)

object SplitType {
    const val EQUAL = "equal"
    const val EXACT = "exact"
    const val PERCENT = "percent"
    const val SHARES = "shares"
}

@Serializable
data class CreateExpenseRequest(
    /** Client-generated UUID: the idempotency key. Never a transaction id or UTR. */
    val id: String,
    val payerMemberId: String? = null,
    val payers: List<PayerInput>? = null,
    val totalPaise: Long,
    val description: String,
    val category: String? = null,
    val date: String,
    val splitType: String,
    val shares: List<ShareInput>,
)

@Serializable
data class UpdateExpenseRequest(
    val version: Int,
    val payerMemberId: String? = null,
    val payers: List<PayerInput>? = null,
    val totalPaise: Long? = null,
    val description: String? = null,
    val category: String? = null,
    val date: String? = null,
    val splitType: String? = null,
    val shares: List<ShareInput>? = null,
)

@Serializable data class PayerView(val memberId: String, val paidPaise: Long)
@Serializable data class ShareView(val memberId: String, val value: Long? = null, val sharePaise: Long)

@Serializable
data class ExpenseView(
    val id: String,
    val groupId: String,
    val payerMemberId: String? = null,
    val payers: List<PayerView> = emptyList(),
    val totalPaise: Long,
    val description: String,
    val category: String? = null,
    val date: String,
    val splitType: String,
    val shares: List<ShareView> = emptyList(),
    val version: Int = 1,
    val createdBy: String = "",
    val createdAt: String = "",
    val updatedAt: String = "",
    val deletedAt: String? = null,
    /** The group's change counter at this row's last change: the sync cursor (`changedAfter`). */
    val changeSeq: Long = 0,
)

@Serializable data class CreateCommentRequest(val id: String, val body: String)
@Serializable data class CommentView(val id: String, val expenseId: String, val authorId: String, val authorName: String, val body: String, val createdAt: String)

@Serializable
data class SettleUpLinkView(
    /** upi://pay?pa=&pn=&am=&tn=&cu=INR for the payer's own UPI app; the server never moves money. */
    val upiUrl: String,
    val fromMemberId: String,
    val toMemberId: String,
    val payeeName: String,
    val amountPaise: Long,
    val note: String = "",
    val instructions: String = "",
)

object SettlementMethod {
    const val UPI = "upi"
    const val CASH = "cash"
    const val OTHER = "other"
}

@Serializable
data class CreateSettlementRequest(
    val id: String,
    val fromMemberId: String,
    val toMemberId: String,
    val amountPaise: Long,
    val method: String,
    val note: String? = null,
    val date: String? = null,
)

@Serializable data class UpdateSettlementRequest(val version: Int, val amountPaise: Long? = null, val method: String? = null, val note: String? = null, val date: String? = null)

@Serializable
data class SettlementView(
    val id: String,
    val groupId: String,
    val fromMemberId: String,
    val toMemberId: String,
    val amountPaise: Long,
    val method: String,
    val note: String? = null,
    val date: String,
    val version: Int = 1,
    val createdBy: String = "",
    val createdAt: String = "",
    val updatedAt: String = "",
    val deletedAt: String? = null,
    /** The group's change counter at this row's last change: the sync cursor (`changedAfter`). */
    val changeSeq: Long = 0,
)

@Serializable data class CreateInviteRequest(val kind: String, val groupId: String? = null, val memberId: String? = null, val ttlHours: Int? = null, val maxUses: Int? = null)
@Serializable data class InviteCreatedView(val id: String, val token: String, val url: String, val expiresAt: String, val maxUses: Int = 1)

@Serializable
data class InvitePreviewView(
    val kind: String,
    val inviterName: String,
    val groupName: String? = null,
    val placeholderName: String? = null,
    val expiresAt: String = "",
    val valid: Boolean = false,
)

@Serializable
data class ActivityItemView(
    val id: Long,
    val groupId: String? = null,
    val type: String,
    val actorId: String,
    val actorName: String,
    val entityId: String? = null,
    val summary: JsonObject = JsonObject(emptyMap()),
    val createdAt: String,
)

@Serializable
data class AuditEntryView(
    val id: Long,
    val actorId: String,
    val actorName: String,
    val action: String,
    val before: JsonObject? = null,
    val after: JsonObject? = null,
    val createdAt: String,
)

@Serializable data class RegisterDeviceRequest(val token: String, val platform: String)
@Serializable data class UnregisterDeviceRequest(val token: String)

/** `{ statusCode, code, message, details? }` */
@Serializable data class ApiErrorBody(val statusCode: Int = 0, val code: String = "error", val message: String = "", val details: JsonElement? = null)
