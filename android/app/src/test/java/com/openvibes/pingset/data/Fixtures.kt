package com.openvibes.pingset.data

/** Loads JSON captured from a throwaway demo server (made-up people, example.com addresses). */
object Fixtures {
    fun text(name: String): String =
        checkNotNull(Fixtures::class.java.classLoader!!.getResourceAsStream("captured/$name.json")) { "missing fixture $name" }
            .bufferedReader().use { it.readText() }

    inline fun <reified T> parse(name: String): T = PingsetJson.decodeFromString(text(name))
}
