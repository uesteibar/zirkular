package com.uesteibar.zirkular.ui.inbox

import kotlinx.serialization.Serializable
import com.uesteibar.zirkular.replica.AgentRequest
import com.uesteibar.zirkular.replica.Answer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.math.floor

/** The external app a request is about (`src/decision.rs` `App`). */
data class AppInfo(
    val domain: String,
    val name: String? = null,
)

private val GENERIC_SUBDOMAINS = setOf("www", "mail", "app", "docs", "wiki")

/** `name` when given, else the domain's main label (`mail.google.com` -> "Google"). */
fun appName(app: AppInfo): String {
    if (!app.name.isNullOrBlank()) return app.name
    val labels = app.domain.split('.')
    val named = if (labels.size > 1) labels.dropLast(1) else labels
    val main = named.firstOrNull { it !in GENERIC_SUBDOMAINS } ?: named.firstOrNull() ?: app.domain
    return main.replaceFirstChar { it.uppercaseChar() }
}

enum class DemoFrame(val wire: String) {
    Desktop("desktop"),
    Phone("phone"),
    ;

    companion object {
        fun parse(raw: String?): DemoFrame = if (raw == "phone") Phone else Desktop
    }
}

enum class DraftFormat(val wire: String) {
    Markdown("markdown"),
    Email("email"),
    Plain("plain"),
    ;

    companion object {
        fun parse(raw: String?): DraftFormat = when (raw) {
            "markdown" -> Markdown
            "email" -> Email
            else -> Plain
        }
    }
}

data class DraftMeta(val label: String, val value: String)

data class Pane(val label: String, val attachment: String)

interface OptionItem {
    val id: String
    val label: String
    val detail: String?
    val recommended: Boolean
}

data class ChoiceOption(
    override val id: String,
    override val label: String,
    override val detail: String? = null,
    override val recommended: Boolean = false,
) : OptionItem

data class VariantOption(
    override val id: String,
    override val label: String,
    override val detail: String? = null,
    override val recommended: Boolean = false,
    val image: String? = null,
    val demo: String? = null,
    val frame: DemoFrame? = null,
) : OptionItem

/** Every block of `src/decision.rs`: view blocks to read, and answer blocks to fill. */
sealed interface DecisionBlock {
    sealed interface View : DecisionBlock

    sealed interface Answer : DecisionBlock {
        val id: String
        val label: String?
    }

    data class Text(val text: String) : View

    data class Image(val attachment: String, val caption: String? = null) : View

    data class Compare(val a: Pane, val b: Pane, val caption: String? = null) : View

    data class Demo(
        val attachment: String,
        val title: String? = null,
        val frame: DemoFrame = DemoFrame.Desktop,
        val caption: String? = null,
    ) : View

    data class Choice(
        override val id: String,
        override val label: String? = null,
        val options: List<ChoiceOption>,
    ) : Answer

    data class Multi(
        override val id: String,
        override val label: String? = null,
        val options: List<ChoiceOption>,
        val min: Int? = null,
        val max: Int? = null,
    ) : Answer

    data class Number(
        override val id: String,
        override val label: String? = null,
        val unit: String? = null,
        val min: Double,
        val max: Double,
        val step: Double? = null,
        val suggested: Double? = null,
    ) : Answer

    data class Range(
        override val id: String,
        override val label: String? = null,
        val unit: String? = null,
        val min: Double,
        val max: Double,
        val step: Double? = null,
        val suggested: Pair<Double, Double>? = null,
    ) : Answer

    data class Variants(
        override val id: String,
        override val label: String? = null,
        val options: List<VariantOption>,
    ) : Answer

    data class FreeText(
        override val id: String,
        override val label: String? = null,
        val placeholder: String? = null,
        val optional: Boolean = false,
    ) : Answer

    data class Approval(
        override val id: String,
        override val label: String? = null,
    ) : Answer

    data class Draft(
        override val id: String,
        override val label: String? = null,
        val text: String,
        val format: DraftFormat = DraftFormat.Plain,
        val meta: List<DraftMeta> = emptyList(),
    ) : Answer
}

/** One answer block's typed value (`src/decision.rs` `BlockValue`). */
@Serializable
sealed interface BlockValue {
    @Serializable
    data class Choice(val option: String, val label: String = "") : BlockValue
    @Serializable
    data class Multi(val options: List<String>, val labels: List<String> = emptyList()) : BlockValue
    @Serializable
    data class Number(val value: Double, val unit: String? = null, val unitFirst: Boolean = false) : BlockValue
    @Serializable
    data class Range(val min: Double, val max: Double, val unit: String? = null, val unitFirst: Boolean = false) : BlockValue
    @Serializable
    data class Variants(val option: String, val label: String = "") : BlockValue
    @Serializable
    data class FreeText(val text: String) : BlockValue
    @Serializable
    data class Approval(val approved: Boolean, val note: String? = null) : BlockValue
    @Serializable
    data class Draft(
        val approved: Boolean,
        val text: String? = null,
        val changed: Boolean = false,
        val note: String? = null,
    ) : BlockValue
}

/** Parses `AgentRequest.app` into a typed [AppInfo]. */
fun parseApp(raw: JsonObject?): AppInfo? {
    val obj = raw ?: return null
    val domain = obj.str("domain") ?: return null
    return AppInfo(domain = domain, name = obj.str("name"))
}

/** Parses `AgentRequest.blocks` into typed [DecisionBlock]s, skipping unknown types gracefully. */
fun parseBlocks(raw: JsonArray): List<DecisionBlock> = raw.mapNotNull { elem ->
    val obj = elem as? JsonObject ?: return@mapNotNull null
    parseBlock(obj)
}

fun AgentRequest.parsedBlocks(): List<DecisionBlock> = parseBlocks(blocks)

fun AgentRequest.parsedApp(): AppInfo? = parseApp(app)

private fun parseBlock(obj: JsonObject): DecisionBlock? = when (val type = obj.str("type")) {
    "text" -> obj.str("text")?.let { DecisionBlock.Text(it) }
    "image" -> obj.str("attachment")?.let { DecisionBlock.Image(it, obj.str("caption")) }
    "compare" -> {
        val a = obj.obj("a")?.let(::parsePane) ?: return null
        val b = obj.obj("b")?.let(::parsePane) ?: return null
        DecisionBlock.Compare(a, b, obj.str("caption"))
    }
    "demo" -> obj.str("attachment")?.let {
        DecisionBlock.Demo(
            attachment = it,
            title = obj.str("title"),
            frame = DemoFrame.parse(obj.str("frame")),
            caption = obj.str("caption"),
        )
    }
    "choice" -> DecisionBlock.Choice(
        id = obj.str("id").orEmpty().ifEmpty { type },
        label = obj.str("label"),
        options = parseChoiceOptions(obj["options"] as? JsonArray),
    )
    "multi" -> DecisionBlock.Multi(
        id = obj.str("id").orEmpty().ifEmpty { type },
        label = obj.str("label"),
        options = parseChoiceOptions(obj["options"] as? JsonArray),
        min = obj.intVal("min"),
        max = obj.intVal("max"),
    )
    "number" -> {
        val min = obj.dbl("min") ?: return null
        val max = obj.dbl("max") ?: return null
        DecisionBlock.Number(
            id = obj.str("id").orEmpty().ifEmpty { type },
            label = obj.str("label"),
            unit = obj.str("unit"),
            min = min,
            max = max,
            step = obj.dbl("step"),
            suggested = obj.dbl("suggested"),
        )
    }
    "range" -> {
        val min = obj.dbl("min") ?: return null
        val max = obj.dbl("max") ?: return null
        val sugArr = obj["suggested"] as? JsonArray
        val suggested = if (sugArr != null && sugArr.size == 2) {
            val lo = sugArr[0].jsonPrimitive.doubleOrNull
            val hi = sugArr[1].jsonPrimitive.doubleOrNull
            if (lo != null && hi != null) lo to hi else null
        } else {
            null
        }
        DecisionBlock.Range(
            id = obj.str("id").orEmpty().ifEmpty { type },
            label = obj.str("label"),
            unit = obj.str("unit"),
            min = min,
            max = max,
            step = obj.dbl("step"),
            suggested = suggested,
        )
    }
    "variants" -> DecisionBlock.Variants(
        id = obj.str("id").orEmpty().ifEmpty { type },
        label = obj.str("label"),
        options = parseVariantOptions(obj["options"] as? JsonArray),
    )
    "free_text" -> DecisionBlock.FreeText(
        id = obj.str("id").orEmpty().ifEmpty { type },
        label = obj.str("label"),
        placeholder = obj.str("placeholder"),
        optional = obj.bool("optional") ?: false,
    )
    "approval" -> DecisionBlock.Approval(
        id = obj.str("id").orEmpty().ifEmpty { type },
        label = obj.str("label"),
    )
    "draft" -> obj.str("text")?.let {
        DecisionBlock.Draft(
            id = obj.str("id").orEmpty().ifEmpty { type },
            label = obj.str("label"),
            text = it,
            format = DraftFormat.parse(obj.str("format")),
            meta = parseMeta(obj["meta"] as? JsonArray),
        )
    }
    else -> null
}

private fun parsePane(obj: JsonObject): Pane? {
    val label = obj.str("label") ?: return null
    val attachment = obj.str("attachment") ?: return null
    return Pane(label = label, attachment = attachment)
}

private fun parseChoiceOptions(arr: JsonArray?): List<ChoiceOption> =
    arr?.mapIndexedNotNull { idx, elem ->
        val obj = elem as? JsonObject ?: return@mapIndexedNotNull null
        val label = obj.str("label") ?: return@mapIndexedNotNull null
        ChoiceOption(
            id = obj.str("id").orEmpty().ifEmpty { (idx + 1).toString() },
            label = label,
            detail = obj.str("detail"),
            recommended = obj.bool("recommended") ?: false,
        )
    }.orEmpty()

private fun parseVariantOptions(arr: JsonArray?): List<VariantOption> =
    arr?.mapIndexedNotNull { idx, elem ->
        val obj = elem as? JsonObject ?: return@mapIndexedNotNull null
        val label = obj.str("label") ?: return@mapIndexedNotNull null
        VariantOption(
            id = obj.str("id").orEmpty().ifEmpty { (idx + 1).toString() },
            label = label,
            detail = obj.str("detail"),
            recommended = obj.bool("recommended") ?: false,
            image = obj.str("image"),
            demo = obj.str("demo"),
            frame = obj.str("frame")?.let { DemoFrame.parse(it) },
        )
    }.orEmpty()

private fun parseMeta(arr: JsonArray?): List<DraftMeta> =
    arr?.mapNotNull { elem ->
        val obj = elem as? JsonObject ?: return@mapNotNull null
        val label = obj.str("label") ?: return@mapNotNull null
        val value = obj.str("value") ?: return@mapNotNull null
        DraftMeta(label, value)
    }.orEmpty()

/** Parses `Answer.values` JSON object into typed [BlockValue]s. */
fun parseAnswerValues(raw: JsonObject?): Map<String, BlockValue> {
    if (raw == null) return emptyMap()
    val out = LinkedHashMap<String, BlockValue>()
    for ((k, v) in raw) {
        val obj = v as? JsonObject ?: continue
        parseBlockValue(obj)?.let { out[k] = it }
    }
    return out
}

fun Answer.parsedValues(): Map<String, BlockValue> = parseAnswerValues(values)

private fun parseBlockValue(obj: JsonObject): BlockValue? = when (obj.str("type")) {
    "choice" -> obj.str("option")?.let { BlockValue.Choice(it, obj.str("label").orEmpty()) }
    "multi" -> BlockValue.Multi(
        options = (obj["options"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty(),
        labels = (obj["labels"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty(),
    )
    "number" -> obj.dbl("value")?.let {
        BlockValue.Number(value = it, unit = obj.str("unit"), unitFirst = obj.bool("unit_first") ?: false)
    }
    "range" -> {
        val min = obj.dbl("min") ?: return null
        val max = obj.dbl("max") ?: return null
        BlockValue.Range(min = min, max = max, unit = obj.str("unit"), unitFirst = obj.bool("unit_first") ?: false)
    }
    "variants" -> obj.str("option")?.let { BlockValue.Variants(it, obj.str("label").orEmpty()) }
    "free_text" -> obj.str("text")?.let { BlockValue.FreeText(it) }
    "approval" -> obj.bool("approved")?.let { BlockValue.Approval(it, obj.str("note")) }
    "draft" -> obj.bool("approved")?.let {
        BlockValue.Draft(
            approved = it,
            text = obj.str("text"),
            changed = obj.bool("changed") ?: false,
            note = obj.str("note"),
        )
    }
    else -> null
}

/** Encodes a [BlockValue] to the exact wire JSON accepted by `POST /api/requests/{id}/answer`. */
fun BlockValue.toJsonObject(): JsonObject = buildJsonObject {
    when (this@toJsonObject) {
        is BlockValue.Choice -> {
            put("type", "choice")
            put("option", option)
            if (label.isNotEmpty()) put("label", label)
        }
        is BlockValue.Multi -> {
            put("type", "multi")
            put("options", JsonArray(options.map(::JsonPrimitive)))
            if (labels.isNotEmpty()) put("labels", JsonArray(labels.map(::JsonPrimitive)))
        }
        is BlockValue.Number -> {
            put("type", "number")
            put("value", jsonNumber(value))
            unit?.let { put("unit", it) }
            if (unitFirst) put("unit_first", true)
        }
        is BlockValue.Range -> {
            put("type", "range")
            put("min", jsonNumber(min))
            put("max", jsonNumber(max))
            unit?.let { put("unit", it) }
            if (unitFirst) put("unit_first", true)
        }
        is BlockValue.Variants -> {
            put("type", "variants")
            put("option", option)
            if (label.isNotEmpty()) put("label", label)
        }
        is BlockValue.FreeText -> {
            put("type", "free_text")
            put("text", text)
        }
        is BlockValue.Approval -> {
            put("type", "approval")
            put("approved", approved)
            note?.takeIf { it.isNotEmpty() }?.let { put("note", it) }
        }
        is BlockValue.Draft -> {
            put("type", "draft")
            put("approved", approved)
            text?.let { put("text", it) }
            if (changed) put("changed", true)
            note?.takeIf { it.isNotEmpty() }?.let { put("note", it) }
        }
    }
}

/** Whole doubles serialize as JSON integers (120, not 120.0); fractions stay doubles. */
fun jsonNumber(value: Double): JsonPrimitive =
    if (value.isFinite() && floor(value) == value && value >= Long.MIN_VALUE.toDouble() && value <= Long.MAX_VALUE.toDouble()) {
        JsonPrimitive(value.toLong())
    } else {
        JsonPrimitive(value)
    }

private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
private fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull
private fun JsonObject.intVal(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull
private fun JsonObject.dbl(key: String): Double? = (this[key] as? JsonPrimitive)?.doubleOrNull
