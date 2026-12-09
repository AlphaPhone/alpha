package ai.alphacompute.nativeapp.inbox

import android.content.Context

interface InboxPreferences {
    fun loadRemoteImages(): Boolean
    fun setLoadRemoteImages(enabled: Boolean)
}

class InMemoryInboxPreferences(
    initialLoadRemoteImages: Boolean = false,
) : InboxPreferences {
    @Volatile
    private var remoteImagesEnabled: Boolean = initialLoadRemoteImages

    override fun loadRemoteImages(): Boolean = remoteImagesEnabled

    override fun setLoadRemoteImages(enabled: Boolean) {
        remoteImagesEnabled = enabled
    }
}

class SharedPrefsInboxPreferences(
    context: Context,
) : InboxPreferences {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun loadRemoteImages(): Boolean = prefs.getBoolean(KEY_LOAD_REMOTE_IMAGES, false)

    override fun setLoadRemoteImages(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_LOAD_REMOTE_IMAGES, enabled).apply()
    }

    companion object {
        private const val PREFS_NAME = "alpha_inbox_prefs"
        private const val KEY_LOAD_REMOTE_IMAGES = "load_remote_images"
    }
}
