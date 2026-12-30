package app.ledgerline.ui.screens.forms

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.ledgerline.ui.Fmt
import app.ledgerline.ui.components.ButtonKind
import app.ledgerline.ui.components.Chip
import app.ledgerline.ui.components.LButton
import app.ledgerline.ui.components.Sheet
import app.ledgerline.ui.components.TextAction
import app.ledgerline.ui.theme.Ledger
import app.ledgerline.ui.theme.Space

/** Draws whichever form sheet [form] is (nothing when null) over the screen. */
@Composable
fun BoxScope.FormSheet(form: FormState?, actions: FormActions) {
    when (form) {
        null -> {}
        is FormState.Account -> AccountSheet(form, actions)
        is FormState.Income -> IncomeSheet(form, actions)
        is FormState.Bill -> BillSheet(form, actions)
        is FormState.Goal -> GoalSheet(form, actions)
        is FormState.Wish -> WishSheet(form, actions)
        is FormState.Balance -> BalanceSheet(form, actions)
    }
}

@Composable
private fun BoxScope.FormFrame(title: String, actions: FormActions, errors: Map<String, String>, content: @Composable ColumnScope.() -> Unit) {
    Sheet(actions::closeForm, title = title) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
            FormError(errors)
            content()
        }
    }
}

/** What the ledger refused that belongs to no one field (shown at the top of the sheet). */
@Composable
fun FormError(errors: Map<String, String>) {
    val e = errors[FormRules.FORM_ERROR] ?: return
    Box(Modifier.padding(horizontal = Space.margin, vertical = 4.dp)) { FieldNote(e, null) }
}

@Composable
private fun BoxScope.AccountSheet(f: FormState.Account, actions: FormActions) {
    val d = f.d
    FormFrame(if (d.id == null) "Add an account" else "Edit ${d.name.ifBlank { "account" }}", actions, f.errors) {
        Field("Name", d.name, { actions.editForm(f.copy(d = d.copy(name = it))) }, "SBI Savings", f.errors["name"], words = true)
        Choice("Kind", FormRules.KINDS.map { it to FormRules.kindLabel(it) }, d.kind, { actions.editForm(f.copy(d = d.copy(kind = it))) }, f.errors["kind"])
        Field(if (d.kind == "card") "What you owe on it now" else "Balance now", d.opening, { actions.editForm(f.copy(d = d.copy(opening = it))) }, "0", f.errors["opening"], money = true,
            help = if (d.kind == "card") "Card dues are never counted as money to spend." else "From your bank app. Every payment seen from now moves it.")
        if (d.kind != "cash") Field("Last 4 digits (optional)", d.last4, { actions.editForm(f.copy(d = d.copy(last4 = it.filter(Char::isDigit).take(4)))) }, "1234", f.errors["last4"], digits = true,
            help = "Matches bank messages that say XX1234.")
        if (d.kind != "card") Toggle("Set aside, don't count as spendable", d.setAside, { actions.editForm(f.copy(d = d.copy(setAside = it))) },
            help = "For savings pots and deposits. Money moved into it is a transfer, not a spend.")
        Actions(if (d.id == null) "Add account" else "Save", actions, delete = if (d.id != null) "Remove account" else null)
    }
}

/** One yes/no choice; the whole row is the switch. */
@Composable
private fun Toggle(label: String, on: Boolean, change: (Boolean) -> Unit, help: String) {
    val c = Ledger.colors
    Row(
        Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = change).heightIn(min = 56.dp).padding(horizontal = Space.margin, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, style = Ledger.type.body)
            Text(help, style = Ledger.type.label)
        }
        Spacer(Modifier.width(12.dp))
        Switch(on, onCheckedChange = null, colors = SwitchDefaults.colors(checkedTrackColor = c.ink, checkedThumbColor = c.paper))
    }
}

@Composable
private fun BoxScope.IncomeSheet(f: FormState.Income, actions: FormActions) {
    FormFrame("Income", actions, emptyMap()) { IncomeFields(f, actions); Actions("Save income", actions) }
}

/** The income fields, also used inline on the onboarding Income step. */
@Composable
fun IncomeFields(f: FormState.Income, actions: FormActions) {
    val d = f.d
    FormError(f.errors)
    Field("Amount", d.amount, { actions.editForm(f.copy(d = d.copy(amount = it))) }, "25,000", f.errors["amount"], money = true)
    Choice("How often", FormRules.SCHEDULES.map { it to FormRules.scheduleLabel(it) }, d.schedule, { actions.editForm(f.copy(d = d.copy(schedule = it))) }, f.errors["schedule"])
    DateField("Next one lands on", d.nextDate, { actions.editForm(f.copy(d = d.copy(nextDate = it))) }, "1 Jan", f.errors["nextDate"], f.today)
    val amount = FormRules.parseAmount(d.amount)
    val next = FormRules.parseDate(d.nextDate, f.today)
    if (amount != null && amount > 0 && next != null && f.errors.isEmpty()) {
        val every = when (d.schedule) { "weekly" -> "every ${Fmt.weekday(next)}"; "biweekly" -> "every other ${Fmt.weekday(next)}"; else -> "on the ${ordinal(next.day)} of each month" }
        Text("${Fmt.whole(amount)} $every, starting ${Fmt.shortDate(next)}", style = Ledger.type.label, modifier = Modifier.padding(horizontal = Space.margin, vertical = 4.dp))
    }
}

@Composable
private fun BoxScope.BillSheet(f: FormState.Bill, actions: FormActions) {
    val d = f.d
    FormFrame(if (d.id == null) "Add a bill" else "Edit ${d.name.ifBlank { "bill" }}", actions, f.errors) {
        Field("Name", d.name, { actions.editForm(f.copy(d = d.copy(name = it))) }, "Rent", f.errors["name"], words = true)
        Field("Amount", d.amount, { actions.editForm(f.copy(d = d.copy(amount = it))) }, "499", f.errors["amount"], money = true)
        Choice("How often", FormRules.BILL_SCHEDULES.map { it to FormRules.scheduleLabel(it) }, d.schedule, { actions.editForm(f.copy(d = d.copy(schedule = it))) }, f.errors["schedule"])
        DateField("Next due", d.nextDate, { actions.editForm(f.copy(d = d.copy(nextDate = it))) }, "5 Jan", f.errors["nextDate"], f.today)
        if (f.accounts.isNotEmpty()) Choice("Paid from (optional)", listOf<Pair<String?, String>>(null to "Any") + f.accounts, d.accountId, { actions.editForm(f.copy(d = d.copy(accountId = it))) }, f.errors["account"])
        Text("Bills are set aside before today's number is worked out, so paying one never eats your room.", style = Ledger.type.label, modifier = Modifier.padding(horizontal = Space.margin, vertical = 4.dp))
        Actions(if (d.id == null) "Add bill" else "Save", actions, delete = if (d.id != null) "Remove bill" else null)
    }
}

@Composable
private fun BoxScope.GoalSheet(f: FormState.Goal, actions: FormActions) {
    val d = f.d
    FormFrame(if (d.id == null) "Add a goal" else "Edit ${d.name.ifBlank { "goal" }}", actions, f.errors) {
        Field("What it's for", d.name, { actions.editForm(f.copy(d = d.copy(name = it))) }, "Goa trip", f.errors["name"], words = true)
        Field("Target", d.target, { actions.editForm(f.copy(d = d.copy(target = it))) }, "15,000", f.errors["target"], money = true,
            help = if (f.savedPaise > 0) "${Fmt.whole(f.savedPaise)} is already saved; it stays." else null)
        DateField("By (optional)", d.date, { actions.editForm(f.copy(d = d.copy(date = it))) }, "14 Feb", f.errors["date"], f.today,
            help = "With a date I work out a daily amount. Without one it fills when there's room.")
        Field("Why (optional)", d.reason, { actions.editForm(f.copy(d = d.copy(reason = it))) }, "A laptop of my own for projects", f.errors["reason"])
        Actions(if (d.id == null) "Add goal" else "Save", actions)
    }
}

@Composable
private fun BoxScope.WishSheet(f: FormState.Wish, actions: FormActions) {
    val d = f.d
    FormFrame(if (d.id == null) "Add a wish" else "Edit ${d.name.ifBlank { "wish" }}", actions, f.errors) {
        Field("What is it", d.name, { actions.editForm(f.copy(d = d.copy(name = it))) }, "Running shoes", f.errors["name"], words = true)
        Field("Price", d.price, { actions.editForm(f.copy(d = d.copy(price = it))) }, "3,999", f.errors["price"], money = true)
        WantPicker(d.want, { actions.editForm(f.copy(d = d.copy(want = it))) }, f.errors["want"])
        if (f.goals.isNotEmpty()) Choice("Saving for it in (optional)", listOf<Pair<String?, String>>(null to "None") + f.goals, d.goalId, { actions.editForm(f.copy(d = d.copy(goalId = it))) }, f.errors["goal"])
        Field("Link (optional)", d.link, { actions.editForm(f.copy(d = d.copy(link = it))) }, "https://", f.errors["link"], uri = true)
        Actions(if (d.id == null) "Add to wishlist" else "Save", actions, extra = if (d.id != null) ("Mark bought" to actions::markFormWishBought) else null)
    }
}

@Composable
private fun BoxScope.BalanceSheet(f: FormState.Balance, actions: FormActions) {
    val d = f.d
    val t = Ledger.type
    val acc = f.accounts.firstOrNull { it.first == d.accountId }
    FormFrame("Fix a balance", actions, f.errors) {
        if (f.accounts.size > 1) Choice("Account", f.accounts.map { it.first to it.second }, d.accountId, { actions.editForm(f.copy(d = d.copy(accountId = it))) }, f.errors["account"])
        if (acc != null) Text("Ledgerline has ${acc.second} at ${Fmt.money(acc.third)}.", style = t.body, modifier = Modifier.padding(horizontal = Space.margin, vertical = 6.dp))
        Field("Your ${acc?.second?.substringBefore(' ') ?: "bank"} app says", d.says, { actions.editForm(f.copy(d = d.copy(says = it))) }, "0", f.errors["says"], money = true,
            help = "I move the starting balance so they agree. No payment is added or changed.")
        Actions("Fix balance", actions)
    }
}

// ---- fields ----

private val R2 = RoundedCornerShape(12.dp)

@Composable
fun Field(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    hint: String,
    error: String?,
    help: String? = null,
    money: Boolean = false,
    digits: Boolean = false,
    words: Boolean = false,
    uri: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val c = Ledger.colors
    val t = Ledger.type
    Column(modifier.fillMaxWidth().padding(horizontal = Space.margin, vertical = 6.dp)) {
        Text(label, style = t.label.copy(color = c.ink2))
        Spacer(Modifier.height(6.dp))
        Row(
            Modifier.fillMaxWidth().height(52.dp).clip(R2).background(c.paper2)
                .border(if (error != null) 2.dp else 1.dp, if (error != null) c.tangerine else c.rule2, R2)
                .padding(horizontal = 14.dp)
                .semantics { contentDescription = label; if (error != null) error(error) },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // A persistent ₹ prefix: it stays when the field fills (review finding 24).
            if (money) { Text("₹", style = t.num.copy(color = c.ink2)); Spacer(Modifier.width(6.dp)) }
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                if (value.isEmpty()) Text(hint, style = (if (money || digits) t.num else t.body).copy(color = c.ink3), maxLines = 1)
                BasicTextField(
                    value, onChange, singleLine = true, cursorBrush = SolidColor(c.ink),
                    textStyle = if (money || digits) t.num else t.body,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = when { money -> KeyboardType.Decimal; digits -> KeyboardType.Number; uri -> KeyboardType.Uri; else -> KeyboardType.Text },
                        capitalization = if (words) KeyboardCapitalization.Words else KeyboardCapitalization.Sentences,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        FieldNote(error, help)
    }
}

@Composable
private fun FieldNote(error: String?, help: String?) {
    val c = Ledger.colors
    val t = Ledger.type
    when {
        error != null -> Text(error, style = t.label.copy(color = c.tangerineInk, fontWeight = FontWeight.SemiBold), modifier = Modifier.padding(top = 4.dp))
        help != null -> Text(help, style = t.label, modifier = Modifier.padding(top = 4.dp))
    }
}

/** A date typed the way people say it, read back underneath ("Reads as Fri 1 Jan"). */
@Composable
fun DateField(label: String, value: String, onChange: (String) -> Unit, hint: String, error: String?, today: kotlinx.datetime.LocalDate, help: String? = null) {
    val parsed = FormRules.parseDate(value, today)
    Field(label, value, onChange, hint, error, help = if (error == null && parsed != null) "Reads as ${FormRules.readBack(parsed, today)}" else help)
}

@Composable
fun <T> Choice(label: String, options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit, error: String?) {
    val c = Ledger.colors
    val t = Ledger.type
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Text(label, style = t.label.copy(color = c.ink2), modifier = Modifier.padding(horizontal = Space.margin))
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = Space.margin), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            options.forEach { (v, l) -> Chip(l, v == selected, { onSelect(v) }) }
        }
        if (error != null) Box(Modifier.padding(horizontal = Space.margin)) { FieldNote(error, null) }
    }
}

/** Want level 1..5 as the wishlist's small ink squares, big enough to tap. */
@Composable
fun WantPicker(level: Int, onPick: (Int) -> Unit, error: String?) {
    val c = Ledger.colors
    val t = Ledger.type
    Column(Modifier.fillMaxWidth().padding(horizontal = Space.margin, vertical = 6.dp)) {
        Text("How much you want it", style = t.label.copy(color = c.ink2))
        Spacer(Modifier.height(6.dp))
        // The 44dp targets spill 12dp into the margin so the first square lines up with the labels.
        Row(Modifier.offset(x = (-12).dp), verticalAlignment = Alignment.CenterVertically) {
            (1..5).forEach { i ->
                Box(Modifier.size(44.dp).clickable(role = Role.RadioButton) { onPick(i) }.semantics { contentDescription = "Want $i of 5" }, contentAlignment = Alignment.Center) {
                    Box(Modifier.size(20.dp).let { if (i <= level) it.background(c.ink) else it.border(1.5.dp, c.rule2) })
                }
            }
            Spacer(Modifier.width(8.dp))
            Text("want $level of 5", style = t.numS)
        }
        FieldNote(error, "Most wanted first: the plan funds them in this order.")
    }
}

@Composable
private fun Actions(save: String, actions: FormActions, delete: String? = null, extra: Pair<String, () -> Unit>? = null) {
    val c = Ledger.colors
    Spacer(Modifier.height(14.dp))
    LButton(save, actions::saveForm, Modifier.fillMaxWidth().padding(horizontal = Space.margin))
    if (extra != null) {
        Spacer(Modifier.height(8.dp))
        LButton(extra.first, extra.second, Modifier.fillMaxWidth().padding(horizontal = Space.margin), kind = ButtonKind.Outline)
    }
    if (delete != null) {
        Spacer(Modifier.height(4.dp))
        Row(Modifier.fillMaxWidth().padding(horizontal = Space.margin)) { TextAction(delete, actions::deleteForm, color = c.tangerineInk, flushEnd = false, flushStart = true) }
    }
}

private fun ordinal(n: Int) = "$n" + when { n in 11..13 -> "th"; n % 10 == 1 -> "st"; n % 10 == 2 -> "nd"; n % 10 == 3 -> "rd"; else -> "th" }
