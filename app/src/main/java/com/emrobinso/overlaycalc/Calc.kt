package com.emrobinso.overlaycalc

import java.math.BigDecimal
import java.math.MathContext

/** Evaluator ekspresi: + − × ÷ dan % (postfix = bagi 100), minus unary. */
object Calc {

    fun eval(input: String): Double? {
        val s = input.replace('-', '−').replace('*', '×').replace('/', '÷')
        if (s.isEmpty()) return null
        return Parser(s).parse()
    }

    fun format(d: Double): String {
        if (d.isNaN() || d.isInfinite()) return "Error"
        if (Math.abs(d) >= 1e15) return "Error"
        val bd = BigDecimal(d).round(MathContext(12)).stripTrailingZeros()
        val s = bd.toPlainString()
        return s.replace('-', '−')
    }

    private class Parser(val s: String) {
        var i = 0

        fun parse(): Double? {
            return try {
                val v = expr()
                if (i != s.length) null else v
            } catch (e: IllegalArgumentException) {
                null
            }
        }

        fun expr(): Double {
            var v = term()
            while (i < s.length && (s[i] == '+' || s[i] == '−')) {
                val op = s[i]
                i++
                val r = term()
                v = if (op == '+') v + r else v - r
            }
            return v
        }

        fun term(): Double {
            var v = unary()
            while (i < s.length && (s[i] == '×' || s[i] == '÷')) {
                val op = s[i]
                i++
                val r = unary()
                if (op == '×') {
                    v *= r
                } else {
                    if (r == 0.0) throw IllegalArgumentException("div0")
                    v /= r
                }
            }
            return v
        }

        fun unary(): Double {
            if (i < s.length && s[i] == '−') {
                i++
                return -unary()
            }
            return postfix()
        }

        fun postfix(): Double {
            var v = number()
            while (i < s.length && s[i] == '%') {
                i++
                v /= 100.0
            }
            return v
        }

        fun number(): Double {
            val st = i
            while (i < s.length && (s[i].isDigit() || s[i] == '.')) i++
            if (st == i) throw IllegalArgumentException("num")
            return s.substring(st, i).toDoubleOrNull() ?: throw IllegalArgumentException("num")
        }
    }
}
