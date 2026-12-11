package me.mpairwelauben.food.server

import java.net.URI
import java.net.URISyntaxException
import java.net.URLDecoder

/** Where the orders database is, in the form pgJDBC takes: a `jdbc:postgresql://` URL, with the credentials apart. */
data class DatabaseSettings(val jdbcUrl: String, val user: String?, val password: String?) {
    override fun toString() = "DatabaseSettings(jdbcUrl=${jdbcUrl.replace(passwordParameter, "$1***")}, user=$user)"

    companion object {
        /**
         * Reads `DATABASE_URL` as Neon gives it, `postgresql://user:password@host[:port]/db?sslmode=require`, or a
         * `jdbc:postgresql://` URL, which is used as it is. An error never repeats the URL, because it holds the password.
         */
        fun parse(databaseUrl: String): DatabaseSettings {
            if (databaseUrl.startsWith("jdbc:postgresql://")) return DatabaseSettings(databaseUrl, null, null)
            val uri = try {
                URI(databaseUrl)
            } catch (ignored: URISyntaxException) {
                throw IllegalArgumentException("DATABASE_URL is not a valid URL. Percent-encode special characters in the password.")
            }
            require(uri.scheme == "postgresql" || uri.scheme == "postgres") { "DATABASE_URL must start with postgresql:// or jdbc:postgresql://" }
            require(!uri.host.isNullOrEmpty()) { "DATABASE_URL has no host. Percent-encode special characters in the user and password." }

            val credentials = uri.rawUserInfo?.split(':', limit = 2)?.map(::percentDecode)
            val port = if (uri.port == -1) "" else ":${uri.port}"
            // pgJDBC ignores libpq's channel_binding, so without the rename the connection would not require it.
            val query = uri.rawQuery?.split('&')?.joinToString("&", prefix = "?") {
                if (it.startsWith("channel_binding=")) "channelBinding=" + it.substringAfter('=') else it
            }.orEmpty()
            return DatabaseSettings(
                "jdbc:postgresql://${uri.host}$port${uri.rawPath.orEmpty()}$query",
                credentials?.getOrNull(0),
                credentials?.getOrNull(1),
            )
        }

        // URLDecoder is for form data and would turn a '+' in a password into a space.
        private fun percentDecode(text: String) = URLDecoder.decode(text.replace("+", "%2B"), Charsets.UTF_8)

        // Also matches sslpassword, the key's password.
        private val passwordParameter = Regex("(password=)[^&]*", RegexOption.IGNORE_CASE)
    }
}
