package ai.alphacompute.nativeapp.notes

import android.app.Activity
import android.app.KeyguardManager
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager

/** The only Notes surface allowed over the keyguard. It never opens a notes database. */
class QuickNoteActivity : Activity() {
    private var requestedUnlock = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (intent.action != NotesIntentParser.ACTION_CREATE_NOTE) finish()
    }

    override fun onResume() {
        super.onResume()
        if (isFinishing || requestedUnlock) return
        val keyguard = getSystemService(KeyguardManager::class.java) ?: return finish()
        if (!keyguard.isKeyguardLocked && !keyguard.isDeviceLocked) {
            openNewNote(keyguard)
            return
        }
        requestedUnlock = true
        keyguard.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
            override fun onDismissCancelled() = finish()
            override fun onDismissError() = finish()
            override fun onDismissSucceeded() = openNewNote(keyguard)
        })
    }

    private fun openNewNote(keyguard: KeyguardManager) {
        if (isFinishing || isDestroyed) return
        if (intent.action != NotesIntentParser.ACTION_CREATE_NOTE ||
            keyguard.isKeyguardLocked || keyguard.isDeviceLocked
        ) return finish()
        val request = Intent(this, NotesActivity::class.java).apply {
            action = NotesIntentParser.ACTION_CREATE_NOTE
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            listOf(Intent.EXTRA_SUBJECT, Intent.EXTRA_TEXT, NotesActivity.EXTRA_CREATE_TITLE, NotesActivity.EXTRA_CREATE_BODY)
                .forEach { key -> intent.getStringExtra(key)?.let { putExtra(key, it) } }
            val stylus = NotesIntentParser.EXTRA_USE_STYLUS_MODE
            putExtra(stylus, intent.getBooleanExtra(stylus, false))
        }
        startActivity(request)
        finish()
    }
}
