package com.agentic91.hindijarvis.logic

/**
 * Safe offline calculator. It uses a small recursive-descent parser instead of
 * eval/script engines, so only numbers and + - * / ^ ( ) are ever evaluated.
 */
object Calculator {

    private val fillerWords = listOf(
        "calculate", "calc", "what is", "equals", "equal", "kitna", "kitne", "kya", "hai",
        "कैलकुलेट", "कितना", "कितने", "क्या", "है", "बराबर", "का", "की", "के"
    ).sortedByDescending { it.length }

    private val operatorWords = listOf(
        "divided by" to "/", "multiplied by" to "*", "multiply" to "*", "times" to "*",
        "into" to "*", "to the power" to "^", "power" to "^", "plus" to "+", "minus" to "-",
        "गुणा" to "*", "बटा" to "/", "भाग" to "/", "जोड़" to "+", "जमा" to "+", "घटा" to "-",
        "माइनस" to "-", "×" to "*", "÷" to "/"
    )

    /** Returns the numeric result, or null when the input is not a valid expression. */
    fun evaluate(raw: String): Double? {
        val expression = normalize(raw) ?: return null
        return try {
            Parser(expression).parse()
        } catch (e: RuntimeException) {
            null
        }
    }

    private fun normalize(raw: String): String? {
        var s = raw.lowercase()
        for ((word, symbol) in operatorWords) {
            s = s.replace(word, " $symbol ")
        }
        // Treat "5 x 3" as multiplication, but leave variable-like text alone.
        s = s.replace(Regex("(?<=\\d)\\s*x\\s*(?=\\d)"), " * ")
        for (filler in fillerWords) {
            s = s.replace(filler, " ")
        }
        s = s.filter { it.isDigit() || it in "+-*/^(). " }.trim()
        return if (s.any { it.isDigit() }) s else null
    }

    /** Recursive-descent parser: expr -> term -> power -> unary -> primary. */
    private class Parser(private val s: String) {
        private var pos = 0

        fun parse(): Double {
            val value = expr()
            skipSpaces()
            require(pos == s.length) { "Unexpected character" }
            return value
        }

        private fun skipSpaces() {
            while (pos < s.length && s[pos] == ' ') pos++
        }

        private fun peek(): Char? {
            skipSpaces()
            return if (pos < s.length) s[pos] else null
        }

        private fun expr(): Double {
            var value = term()
            while (true) {
                when (peek()) {
                    '+' -> { pos++; value += term() }
                    '-' -> { pos++; value -= term() }
                    else -> return value
                }
            }
        }

        private fun term(): Double {
            var value = power()
            while (true) {
                when (peek()) {
                    '*' -> { pos++; value *= power() }
                    '/' -> {
                        pos++
                        val divisor = power()
                        require(divisor != 0.0) { "Division by zero" }
                        value /= divisor
                    }
                    else -> return value
                }
            }
        }

        private fun power(): Double {
            val base = unary()
            if (peek() == '^') {
                pos++
                return Math.pow(base, power())
            }
            return base
        }

        private fun unary(): Double = when (peek()) {
            '-' -> { pos++; -unary() }
            '+' -> { pos++; unary() }
            else -> primary()
        }

        private fun primary(): Double {
            if (peek() == '(') {
                pos++
                val value = expr()
                require(peek() == ')') { "Missing )" }
                pos++
                return value
            }
            val start = pos
            while (pos < s.length && (s[pos].isDigit() || s[pos] == '.')) pos++
            require(pos > start) { "Number expected" }
            return s.substring(start, pos).toDouble()
        }
    }
}
