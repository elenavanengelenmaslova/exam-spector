package nl.vintik.examspector.agent.application.decision

/**
 * Bounds on agent-authored free text in the response (Req 18.10). Pure: truncates and reports which field
 * (or collection) was truncated so the caller can record exactly one Finding per truncation. Reports carry
 * lengths and counts only, never the text itself.
 */
object FreeTextBounds {
    /** A bounded free-text field and its maximum length in characters. */
    enum class Field(val maxChars: Int) {
        STEM(2000),
        OPTION_TEXT(500),
        OPTION_EXPLANATION(1000),
        CHANGE_TARGET(100),
        CHANGE_WHAT(500),
        CHANGE_WHY(500),
        AGENT_FINDING(500)
    }

    /** A bounded collection and its maximum number of items. */
    enum class Collection(val maxItems: Int) {
        OPTIONS(10),
        CHANGES(20),
        AGENT_FINDINGS(20)
    }

    data class TextTruncation(val field: Field, val originalLength: Int)

    data class CountTruncation(val collection: Collection, val originalCount: Int)

    data class BoundedText(val text: String, val truncation: TextTruncation?) {
        val truncated: Boolean get() = truncation != null
    }

    data class BoundedList<T>(val items: List<T>, val truncation: CountTruncation?)

    /** Truncates [text] to the field's limit without splitting a surrogate pair. */
    fun bound(field: Field, text: String): BoundedText {
        if (text.length <= field.maxChars) return BoundedText(text, null)
        var end = field.maxChars
        if (text[end - 1].isHighSurrogate()) end--
        return BoundedText(text.substring(0, end), TextTruncation(field, text.length))
    }

    /** Keeps the first [Collection.maxItems] items. */
    fun <T> boundCount(collection: Collection, items: List<T>): BoundedList<T> {
        if (items.size <= collection.maxItems) return BoundedList(items, null)
        return BoundedList(items.take(collection.maxItems), CountTruncation(collection, items.size))
    }
}
