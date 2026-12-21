package com.forai.codepad

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity

/** Base class for full-screen pages: shared open/close animation, keyboard hiding and the in-app toast bar. */
open class PageActivity : AppCompatActivity() {

    /** How far above the bottom edge the toast bar sits (dp). */
    protected open val toastBottomDp: Int get() = 16

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Nav.attachPage(this, savedInstanceState)
    }

    override fun onResume() {
        super.onResume()
        UndoToast.attach(this, Ui.resolveTheme(this), toastBottomDp)
    }

    override fun onPause() {
        UndoToast.detach(this)
        super.onPause()
    }

    override fun finish() {
        Nav.pageClosing(this)
        super.finish()
        Nav.pageClosed(this)
    }
}
