package com.securevault.app.crypto

import java.security.SecureRandom

/** Generates strong random passwords with at least one of each character type. */
object PasswordGenerator {
    private const val LOWER = "abcdefghijkmnopqrstuvwxyz"
    private const val UPPER = "ABCDEFGHJKLMNPQRSTUVWXYZ"
    private const val DIGITS = "23456789"
    private const val SYMBOLS = "!@#\$%^&*()-_=+[]{}?"
    private val random = SecureRandom()

    fun generate(length: Int = 20): String {
        val groups = listOf(LOWER, UPPER, DIGITS, SYMBOLS)
        val all = groups.joinToString("")
        val chars = mutableListOf<Char>()
        groups.forEach { chars += it[random.nextInt(it.length)] }
        repeat(length - groups.size) { chars += all[random.nextInt(all.length)] }
        // Fisher–Yates shuffle with SecureRandom
        for (i in chars.indices.reversed()) {
            val j = random.nextInt(i + 1)
            val tmp = chars[i]; chars[i] = chars[j]; chars[j] = tmp
        }
        return chars.joinToString("")
    }
}
