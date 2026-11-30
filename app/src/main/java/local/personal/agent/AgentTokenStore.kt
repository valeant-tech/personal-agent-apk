package local.personal.agent

import android.content.Context

object AgentTokenStore {
    private const val PREFS = "agent_secure_prefs"
    private const val KEY = "x_agent_token"

    fun save(context: Context, token: String) {
        val clean = token.trim()
        if (clean.length >= 16) {
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY, clean)
                .apply()
        }
    }

    fun get(context: Context): String {
        return context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY, "") ?: ""
    }
}
