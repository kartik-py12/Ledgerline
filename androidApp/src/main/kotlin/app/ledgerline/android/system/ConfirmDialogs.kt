package app.ledgerline.android.system

import android.app.Activity
import android.app.AlertDialog
import app.ledgerline.hub.PairReview
import app.ledgerline.net.InvitePreviewView

/** What the owner chose on the pairing confirmation. */
enum class PairChoice { PAIR, PAIR_AND_TURN_ON_AI }

/**
 * The confirmations a link needs before it does anything (review finding 5): `wristline://pair`
 * shows the Mac's id and what it replaces; `ledgerline://invite` asks before joining a group.
 * Framework dialogs (android.app.AlertDialog), so :appCheck compiles them.
 */
object ConfirmDialogs {
    fun pair(activity: Activity, review: PairReview.Confirm, onChoice: (PairChoice) -> Unit) {
        val b = AlertDialog.Builder(activity)
            .setTitle(review.title)
            .setMessage(review.message)
            .setNegativeButton("Cancel", null)
        if (review.aiOff) {
            b.setPositiveButton("Pair, keep AI off") { _, _ -> onChoice(PairChoice.PAIR) }
            b.setNeutralButton("Pair and turn on Mac AI") { _, _ -> onChoice(PairChoice.PAIR_AND_TURN_ON_AI) }
        } else {
            b.setPositiveButton(if (review.replacing != null && !review.sameMac) "Replace" else "Pair") { _, _ -> onChoice(PairChoice.PAIR) }
        }
        b.show()
    }

    fun invite(activity: Activity, preview: InvitePreviewView?, onJoin: () -> Unit) {
        AlertDialog.Builder(activity)
            .setTitle(InviteText.title(preview))
            .setMessage(InviteText.message(preview))
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Join") { _, _ -> onJoin() }
            .show()
    }
}

/** The invite confirmation's words, from the server's public preview when it could be read. Pure. */
object InviteText {
    fun title(p: InvitePreviewView?): String = when {
        p == null -> "Join a shared group?"
        p.kind == "group" && p.groupName != null -> "Join \"${p.groupName}\"?"
        p.kind == "friend" -> "Add ${p.inviterName} as a friend?"
        else -> "Join ${p.inviterName}'s group?"
    }

    fun message(p: InvitePreviewView?): String = buildString {
        if (p != null) append("Invited by ").append(p.inviterName).append(". ")
        append("Joining lets them and the group's members split expenses with you, and they will see the name on your Google account. Only join if you know who sent this link.")
    }

    /** Expired, used up or revoked: say so instead of asking. */
    const val INVALID = "This invite link has expired or was already used. Ask for a new one."

    /** The invite token from `ledgerline://invite/<token>` (the server's format: 20 to 100 of A-Z a-z 0-9 _ -), or null. */
    fun code(lastPathSegment: String?): String? = lastPathSegment?.takeIf { Regex("^[A-Za-z0-9_-]{20,100}$").matches(it) }
}
