package fpv.agroguardian.report

/**
 * RFC 4180 CSV with protection against formula injection: a cell that starts with `=`, `+`, `-`,
 * `@`, tab or carriage return is prefixed with an apostrophe, so Excel, LibreOffice and Google
 * Sheets show it as text instead of running it (titles and labels come from the network).
 */
object CsvWriter {

    fun row(values: List<Any?>): String = values.joinToString(",") { cell(it) } + "\r\n"

    fun cell(value: Any?): String {
        val text = when (value) {
            null -> ""
            is Double -> String.format(java.util.Locale.US, "%.4f", value)
            else -> value.toString()
        }
        val neutralized = if (text.isNotEmpty() && text[0] in FORMULA_TRIGGERS) "'$text" else text
        return "\"" + neutralized.replace("\"", "\"\"") + "\""
    }

    private val FORMULA_TRIGGERS = charArrayOf('=', '+', '-', '@', '\t', '\r')
}
