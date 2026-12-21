package com.forai.codepad

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Typeface
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.util.concurrent.Executors
import kotlin.math.min

/** One file or folder in the explorer tree (or a small status row such as "Loading..."). */
class FsNode(
    val docId: String,
    val name: String,
    val isDir: Boolean,
    val parent: FsNode?,
    val depth: Int,
    val placeholder: String? = null
) {
    var expanded = false
    var children: List<FsNode>? = null
    var loading = false
}

/**
 * Right-hand file explorer. Works on any folder the user grants through Android's folder picker
 * (Storage Access Framework), so it needs no storage permission.
 */
class Explorer(
    private val ctx: Context,
    private val panel: View,
    private val handle: TextView,
    private val title: TextView,
    private val filterBox: EditText,
    private val list: ListView,
    private val emptyView: LinearLayout,
    private val headerIcons: List<ImageView>,
    private val prefs: SharedPreferences
) {
    var onOpenFile: (Uri) -> Unit = {}
    var onRenamed: (Uri, Uri, String) -> Unit = { _, _, _ -> }
    var onDeleted: (Uri) -> Unit = {}
    var onToast: (String) -> Unit = {}
    var onPickFolder: () -> Unit = {}
    var onFolderOpened: (Uri, String) -> Unit = { _, _ -> }
    var onOpenRecentFolder: (RecentItem) -> Unit = {}

    private val ui = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private val cr = ctx.contentResolver

    private var treeUri: Uri? = null
    private var root: FsNode? = null
    private var selected: FsNode? = null
    private var currentDocId: String? = null
    private var filter = ""
    private val flat = ArrayList<FsNode>()
    private var index: List<Pair<FsNode, String>>? = null
    private var indexing = false

    var isOpen = false
        private set
    private var panelW = 0

    private var t: EditorTheme = Themes.all[0]

    val hasFolder: Boolean get() = root != null
    val rootName: String get() = root?.name ?: ""

    private fun dp(v: Int): Int = Ui.dp(ctx, v)

    // ------------------------------------------------------------------ rows

    private fun buildRow(): LinearLayout {
        val row = LinearLayout(ctx)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.minimumHeight = dp(40)
        val chev = ImageView(ctx)
        chev.setImageResource(R.drawable.ic_chevron)
        row.addView(chev, LinearLayout.LayoutParams(dp(18), dp(18)))
        val icon = ImageView(ctx)
        val ilp = LinearLayout.LayoutParams(dp(20), dp(20))
        ilp.setMargins(dp(4), 0, dp(8), 0)
        row.addView(icon, ilp)
        val name = TextView(ctx)
        name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        name.maxLines = 1
        name.ellipsize = android.text.TextUtils.TruncateAt.END
        row.addView(name, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        return row
    }

    private fun extColor(name: String): Int {
        return when (name.substringAfterLast('.', "").lowercase()) {
            "kt", "kts" -> 0xFFB38AF7.toInt()
            "java" -> 0xFFF28B54.toInt()
            "py" -> 0xFF5AA9E6.toInt()
            "js", "mjs", "cjs", "jsx" -> 0xFFF1DD5E.toInt()
            "ts", "tsx" -> 0xFF4C9BE8.toInt()
            "json" -> 0xFFE8C468.toInt()
            "xml", "svg" -> 0xFFE58A5C.toInt()
            "html", "htm" -> 0xFFE8653D.toInt()
            "css", "scss", "less" -> 0xFF56A8F5.toInt()
            "md", "markdown", "txt" -> 0xFF9AA5B1.toInt()
            "lua" -> 0xFF5B7FE0.toInt()
            "c", "h", "cpp", "hpp", "cc", "cs" -> 0xFF6AA3D8.toInt()
            "go" -> 0xFF4FC3D9.toInt()
            "rs" -> 0xFFE07B53.toInt()
            "sh", "bash", "zsh" -> 0xFF8BC34A.toInt()
            "yml", "yaml", "toml", "ini", "properties", "gradle" -> 0xFFB0BEC5.toInt()
            "png", "jpg", "jpeg", "gif", "webp" -> 0xFF4DB6AC.toInt()
            "zip", "apk", "jar", "gz", "7z", "rar" -> 0xFFD4A24C.toInt()
            else -> Ui.alpha(t.fg, 0xB0)
        }
    }

    private fun isCurrent(n: FsNode): Boolean = !n.isDir && n.placeholder == null && n.docId == currentDocId

    private val adapter = object : BaseAdapter() {
        override fun getCount(): Int = flat.size
        override fun getItem(position: Int): Any = flat[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val n = flat[position]
            val row = (convertView as? LinearLayout) ?: buildRow()
            val chev = row.getChildAt(0) as ImageView
            val icon = row.getChildAt(1) as ImageView
            val name = row.getChildAt(2) as TextView
            row.setPadding(dp(8 + n.depth * 14), 0, dp(10), 0)
            val ph = n.placeholder
            if (ph != null) {
                chev.visibility = View.INVISIBLE
                icon.visibility = View.GONE
                name.text = ph
                name.typeface = Typeface.defaultFromStyle(Typeface.ITALIC)
                name.setTextColor(Ui.alpha(t.fg, 0x88))
                row.background = null
                return row
            }
            icon.visibility = View.VISIBLE
            name.text = n.name
            if (n.isDir) {
                chev.visibility = View.VISIBLE
                chev.setColorFilter(Ui.alpha(t.fg, 0x99))
                chev.rotation = if (n.expanded) 90f else 0f
                icon.setImageResource(R.drawable.ic_folder)
                icon.setColorFilter(t.accent)
                name.typeface = Typeface.DEFAULT_BOLD
            } else {
                chev.visibility = View.INVISIBLE
                icon.setImageResource(R.drawable.ic_file)
                icon.setColorFilter(extColor(n.name))
                name.typeface = if (isCurrent(n)) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            }
            name.setTextColor(t.fg)
            row.background = when {
                isCurrent(n) -> Ui.rounded(ctx, Ui.alpha(t.accent, 0x38), 8)
                n === selected -> Ui.rounded(ctx, Ui.alpha(t.accent, 0x1A), 8)
                else -> null
            }
            return row
        }
    }

    init {
        list.adapter = adapter
        list.divider = null
        list.setOnItemClickListener { _, _, pos, _ -> if (pos in 0 until flat.size) clicked(flat[pos]) }
        list.setOnItemLongClickListener { _, _, pos, _ ->
            if (pos in 0 until flat.size && flat[pos].placeholder == null) menu(flat[pos])
            true
        }
        handle.setOnClickListener { toggle() }
        title.setOnClickListener { workspaceMenu() }
        title.setOnLongClickListener {
            val r = root
            if (r != null) menu(r)
            true
        }
        if (headerIcons.size >= 4) {
            headerIcons[0].setOnClickListener { newFile() }
            headerIcons[1].setOnClickListener { newFolder() }
            headerIcons[2].setOnClickListener { refresh() }
            headerIcons[3].setOnClickListener { workspaceMenu() }
        }
        filterBox.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                filter = (s?.toString() ?: "").trim().lowercase()
                rebuildFlat()
            }
        })
        updateEmptyState()
    }

    // ------------------------------------------------------------------ appearance

    fun applyTheme(theme: EditorTheme) {
        t = theme
        (list.parent as? ThumbFrame)?.thumbColor = t.fg
        panel.setBackgroundColor(t.gutterBg)
        title.setTextColor(t.fg)
        for (b in headerIcons) b.setColorFilter(t.barFg)
        handle.setBackgroundColor(t.bar)
        handle.setTextColor(t.barFg)
        filterBox.setTextColor(t.fg)
        filterBox.setHintTextColor(Ui.alpha(t.fg, 0x77))
        filterBox.background = Ui.rounded(ctx, t.bg, 10, Ui.alpha(t.barFg, 0x33), 1)
        filterBox.setPadding(dp(12), 0, dp(12), 0)
        buildEmpty()
        adapter.notifyDataSetChanged()
    }

    /** Call when the editor area changes size. */
    fun layout(areaWidth: Int) {
        val w = min(dp(310), (areaWidth * 0.9f).toInt())
        if (w == panelW) return
        panelW = w
        val lp = panel.layoutParams
        lp.width = w
        panel.layoutParams = lp
        if (!isOpen) panel.translationX = w.toFloat()
    }

    fun toggle() {
        if (isOpen) hide() else show()
    }

    fun show() {
        isOpen = true
        panel.visibility = View.VISIBLE
        panel.animate().translationX(0f).setDuration(Motion.ENTER).setInterpolator(Motion.EASING).start()
        handle.text = "›"
        buildEmpty()
        val r = root
        if (r != null && r.children == null && !r.loading) load(r)
    }

    fun hide() {
        isOpen = false
        panel.animate().translationX(panelW.toFloat()).setDuration(Motion.EXIT).setInterpolator(Motion.EASING).withEndAction {
            if (!isOpen) panel.visibility = View.INVISIBLE
        }.start()
        handle.text = "‹"
        val imm = ctx.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
        imm?.hideSoftInputFromWindow(filterBox.windowToken, 0)
    }

    /** Highlights the file that is open in the editor. */
    fun setCurrent(uri: Uri?) {
        currentDocId = try {
            if (uri == null) null else DocumentsContract.getDocumentId(uri)
        } catch (e: Exception) {
            null
        }
        adapter.notifyDataSetChanged()
    }

    // ------------------------------------------------------------------ empty state

    private fun updateEmptyState() {
        val has = root != null
        emptyView.visibility = if (has) View.GONE else View.VISIBLE
        list.visibility = if (has) View.VISIBLE else View.GONE
        filterBox.visibility = if (has) View.VISIBLE else View.GONE
    }

    private fun buildEmpty() {
        emptyView.removeAllViews()
        emptyView.gravity = Gravity.CENTER_HORIZONTAL
        emptyView.setPadding(dp(16), dp(28), dp(16), dp(16))
        val ic = ImageView(ctx)
        ic.setImageResource(R.drawable.ic_folder)
        ic.setColorFilter(Ui.alpha(t.accent, 0xCC))
        emptyView.addView(ic, LinearLayout.LayoutParams(dp(48), dp(48)))
        val tv = TextView(ctx)
        tv.text = "No folder open"
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        tv.setTextColor(t.fg)
        tv.setPadding(0, dp(10), 0, dp(2))
        emptyView.addView(tv)
        val sub = TextView(ctx)
        sub.text = "Open a folder to browse and edit its files"
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        sub.setTextColor(Ui.alpha(t.fg, 0x99))
        sub.gravity = Gravity.CENTER
        sub.setPadding(0, 0, 0, dp(14))
        emptyView.addView(sub)
        val btn = TextView(ctx)
        btn.text = "Open folder"
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        btn.typeface = Typeface.DEFAULT_BOLD
        btn.gravity = Gravity.CENTER
        btn.setTextColor(t.bg)
        btn.background = Ui.rounded(ctx, t.accent, 10)
        btn.setOnClickListener { onPickFolder() }
        emptyView.addView(btn, LinearLayout.LayoutParams(dp(180), dp(44)))
        val recents = Recents.folders(prefs)
        if (recents.isNotEmpty()) {
            val h = TextView(ctx)
            h.text = "RECENT FOLDERS"
            h.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            h.typeface = Typeface.DEFAULT_BOLD
            h.setTextColor(Ui.alpha(t.fg, 0x88))
            h.setPadding(0, dp(22), 0, dp(6))
            emptyView.addView(h, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            for (r in recents.take(5)) {
                val row = TextView(ctx)
                row.text = r.name
                row.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                row.setTextColor(t.accent)
                row.maxLines = 1
                row.ellipsize = android.text.TextUtils.TruncateAt.END
                row.setPadding(dp(4), dp(8), dp(4), dp(8))
                row.setOnClickListener { onOpenRecentFolder(r) }
                emptyView.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            }
        }
    }

    // ------------------------------------------------------------------ folder

    fun restore() {
        val s = prefs.getString("workspace_uri", null) ?: return
        try {
            setTree(Uri.parse(s), false)
        } catch (e: Exception) {
            prefs.edit().remove("workspace_uri").apply()
        }
    }

    fun setTree(uri: Uri, persist: Boolean) {
        treeUri = uri
        index = null
        val rootId = DocumentsContract.getTreeDocumentId(uri)
        val name = FileIO.displayName(cr, DocumentsContract.buildDocumentUriUsingTree(uri, rootId))
        val r = FsNode(rootId, name, true, null, -1)
        r.expanded = true
        root = r
        selected = null
        filterBox.setText("")
        if (persist) {
            prefs.edit().putString("workspace_uri", uri.toString()).apply()
            onFolderOpened(uri, name)
        }
        title.text = name
        updateEmptyState()
        load(r)
    }

    fun closeFolder() {
        root = null
        treeUri = null
        selected = null
        index = null
        flat.clear()
        prefs.edit().remove("workspace_uri").apply()
        title.text = "Explorer"
        updateEmptyState()
        buildEmpty()
        adapter.notifyDataSetChanged()
    }

    private fun docUri(n: FsNode): Uri = DocumentsContract.buildDocumentUriUsingTree(treeUri!!, n.docId)

    private fun rebuildFlat() {
        flat.clear()
        val r = root
        if (r != null) {
            if (filter.isEmpty()) {
                walk(r)
            } else {
                addFiltered(r)
                if (flat.isEmpty()) flat.add(FsNode("", "", false, r, 0, "No matches"))
            }
        }
        adapter.notifyDataSetChanged()
    }

    private fun walk(n: FsNode) {
        if (n.parent != null) flat.add(n)
        if (n.isDir && n.expanded) {
            val kids = n.children
            when {
                kids == null -> flat.add(FsNode("", "", false, n, n.depth + 1, "Loading…"))
                kids.isEmpty() -> flat.add(FsNode("", "", false, n, n.depth + 1, "(empty)"))
                else -> for (k in kids) walk(k)
            }
        }
    }

    private fun matches(n: FsNode): Boolean {
        if (n.name.lowercase().contains(filter)) return true
        return n.isDir && n.children?.any { matches(it) } == true
    }

    private fun addFiltered(n: FsNode) {
        val kids = n.children ?: return
        for (k in kids) {
            if (matches(k)) {
                flat.add(k)
                if (k.isDir) addFiltered(k)
            }
        }
    }

    fun refresh() {
        val r = root ?: return
        index = null
        val open = flat.filter { it.isDir && it.expanded && it.children != null }
        r.children = null
        load(r)
        for (n in open) {
            n.children = null
            load(n)
        }
    }

    private fun queryChildren(parent: FsNode): List<FsNode> {
        val tu = treeUri ?: return emptyList()
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(tu, parent.docId)
        val out = ArrayList<FsNode>()
        cr.query(
            childrenUri,
            arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE
            ),
            null, null, null
        )?.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0)
                val name = c.getString(1)
                val mime = c.getString(2) ?: ""
                if (id != null && name != null) {
                    out.add(FsNode(id, name, mime == DocumentsContract.Document.MIME_TYPE_DIR, parent, parent.depth + 1))
                }
            }
        }
        out.sortWith(compareBy<FsNode>({ !it.isDir }, { it.name.lowercase() }))
        return out
    }

    private fun load(node: FsNode) {
        if (node.loading) return
        node.loading = true
        rebuildFlat()
        io.execute {
            val kids = try {
                queryChildren(node)
            } catch (e: Exception) {
                null
            }
            ui.post {
                node.loading = false
                if (kids == null) {
                    onToast("Could not read folder " + node.name)
                    node.children = emptyList()
                } else {
                    node.children = kids
                }
                rebuildFlat()
            }
        }
    }

    // ------------------------------------------------------------------ interaction

    private fun clicked(n: FsNode) {
        if (n.placeholder != null) return
        selected = n
        if (n.isDir) {
            n.expanded = !n.expanded
            if (n.expanded && n.children == null) load(n)
            rebuildFlat()
        } else {
            adapter.notifyDataSetChanged()
            onOpenFile(docUri(n))
        }
    }

    private fun targetDir(): FsNode? {
        val s = selected ?: root
        return if (s == null) null else if (s.isDir) s else (s.parent ?: root)
    }

    fun newFile() {
        val d = targetDir()
        if (d == null) {
            onToast("Open a folder first")
            return
        }
        create(d, false)
    }

    fun newFolder() {
        val d = targetDir()
        if (d == null) {
            onToast("Open a folder first")
            return
        }
        create(d, true)
    }

    private fun prompt(titleText: String, hint: String, initial: String, ok: (String) -> Unit) {
        val et = EditText(ctx)
        et.hint = hint
        et.setText(initial)
        et.setSingleLine()
        et.inputType = InputType.TYPE_CLASS_TEXT
        et.selectAll()
        val box = FrameLayout(ctx)
        box.setPadding(dp(20), dp(8), dp(20), 0)
        box.addView(et, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        MaterialAlertDialogBuilder(ctx)
            .setTitle(titleText)
            .setView(box)
            .setPositiveButton("OK") { _, _ ->
                val v = et.text.toString().trim()
                if (v.isNotEmpty() && !v.contains('/')) ok(v) else onToast("Enter a plain name (no slashes)")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun create(parent: FsNode, folder: Boolean) {
        val where = if (parent.parent == null) rootName else parent.name
        prompt(
            if (folder) "New folder in $where" else "New file in $where",
            if (folder) "folder name" else "file name, e.g. main.py",
            ""
        ) { name ->
            val pu = docUri(parent)
            io.execute {
                val created = try {
                    DocumentsContract.createDocument(
                        cr, pu,
                        if (folder) DocumentsContract.Document.MIME_TYPE_DIR else "application/octet-stream",
                        name
                    )
                } catch (e: Exception) {
                    null
                }
                ui.post {
                    if (created == null) {
                        onToast("Could not create $name")
                    } else {
                        index = null
                        parent.expanded = true
                        parent.children = null
                        load(parent)
                        if (!folder) {
                            val tu = treeUri
                            if (tu != null) {
                                onOpenFile(DocumentsContract.buildDocumentUriUsingTree(tu, DocumentsContract.getDocumentId(created)))
                            }
                        }
                    }
                }
            }
        }
    }

    private fun rename(n: FsNode) {
        prompt("Rename", "new name", n.name) { name ->
            val old = docUri(n)
            io.execute {
                val res = try {
                    DocumentsContract.renameDocument(cr, old, name)
                } catch (e: Exception) {
                    null
                }
                ui.post {
                    if (res == null) {
                        onToast("Could not rename")
                    } else {
                        index = null
                        val tu = treeUri
                        if (tu != null && !n.isDir) {
                            onRenamed(old, DocumentsContract.buildDocumentUriUsingTree(tu, DocumentsContract.getDocumentId(res)), name)
                        }
                        val p = n.parent
                        if (p != null) {
                            p.children = null
                            load(p)
                        }
                    }
                }
            }
        }
    }

    private fun delete(n: FsNode) {
        MaterialAlertDialogBuilder(ctx)
            .setTitle("Delete " + n.name + "?")
            .setMessage(if (n.isDir) "The folder and everything inside it will be deleted." else "This cannot be undone.")
            .setPositiveButton("Delete") { _, _ ->
                val u = docUri(n)
                io.execute {
                    val ok = try {
                        DocumentsContract.deleteDocument(cr, u)
                    } catch (e: Exception) {
                        false
                    }
                    ui.post {
                        if (!ok) {
                            onToast("Could not delete")
                        } else {
                            index = null
                            if (!n.isDir) onDeleted(u)
                            val p = n.parent
                            if (p != null) {
                                p.children = null
                                load(p)
                            }
                            if (selected === n) selected = p
                        }
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun menu(n: FsNode) {
        selected = n
        adapter.notifyDataSetChanged()
        val isRoot = n.parent == null
        val labels = ArrayList<String>()
        val actions = ArrayList<() -> Unit>()
        if (n.isDir) {
            labels.add("New file here")
            actions.add { create(n, false) }
            labels.add("New folder here")
            actions.add { create(n, true) }
        }
        if (!isRoot) {
            labels.add("Rename")
            actions.add { rename(n) }
            labels.add("Delete")
            actions.add { delete(n) }
        } else {
            labels.add("Close folder")
            actions.add { closeFolder() }
        }
        MaterialAlertDialogBuilder(ctx)
            .setTitle(if (isRoot) rootName else n.name)
            .setItems(labels.toTypedArray()) { _, which -> actions[which]() }
            .show()
    }

    private fun workspaceMenu() {
        val labels = ArrayList<String>()
        val actions = ArrayList<() -> Unit>()
        labels.add("Open folder…")
        actions.add { onPickFolder() }
        if (root != null) {
            labels.add("Go to file…")
            actions.add { quickOpen() }
            labels.add("Close folder")
            actions.add { closeFolder() }
        }
        val current = treeUri?.toString()
        for (r in Recents.folders(prefs)) {
            if (r.uri == current) continue
            labels.add("Recent: " + r.name)
            actions.add { onOpenRecentFolder(r) }
        }
        MaterialAlertDialogBuilder(ctx)
            .setTitle("Workspace")
            .setItems(labels.toTypedArray()) { _, which -> actions[which]() }
            .show()
    }

    // ------------------------------------------------------------------ quick open (go to file)

    private fun relPath(n: FsNode): String {
        val parts = ArrayList<String>()
        var cur: FsNode? = n
        while (cur != null && cur.parent != null) {
            parts.add(0, cur.name)
            cur = cur.parent
        }
        return parts.joinToString("/")
    }

    private fun buildIndex(done: () -> Unit) {
        if (indexing) return
        indexing = true
        val start = root
        io.execute {
            val out = ArrayList<Pair<FsNode, String>>()
            val queue = ArrayDeque<FsNode>()
            if (start != null) queue.add(start)
            var visited = 0
            val skip = setOf(".git", "node_modules", "build", ".gradle", ".idea", "__pycache__", ".venv", ".cxx")
            while (queue.isNotEmpty() && out.size < 6000 && visited < 800) {
                val dir = queue.removeFirst()
                visited++
                val kids = try {
                    queryChildren(dir)
                } catch (e: Exception) {
                    emptyList()
                }
                for (k in kids) {
                    if (k.isDir) {
                        if (k.name !in skip) queue.add(k)
                    } else {
                        out.add(Pair(k, relPath(k)))
                    }
                }
            }
            ui.post {
                index = out
                indexing = false
                done()
            }
        }
    }

    private fun score(q: String, path: String): Int {
        if (q.isEmpty()) return 0
        val p = path.lowercase()
        val name = p.substringAfterLast('/')
        val i = name.indexOf(q)
        if (i >= 0) return i
        val j = p.indexOf(q)
        if (j >= 0) return 50 + j
        var qi = 0
        for (ch in p) if (qi < q.length && ch == q[qi]) qi++
        return if (qi == q.length) 200 + p.length else -1
    }

    fun quickOpen() {
        if (root == null) {
            onToast("Open a folder first")
            return
        }
        val box = LinearLayout(ctx)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(16), dp(8), dp(16), 0)
        val input = EditText(ctx)
        input.hint = "Type a file name"
        input.setSingleLine()
        box.addView(input)
        val status = TextView(ctx)
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        status.setPadding(0, dp(6), 0, dp(4))
        box.addView(status)
        val shown = ArrayList<Pair<FsNode, String>>()
        val labels = ArrayList<String>()
        val listAdapter = ArrayAdapter(ctx, android.R.layout.simple_list_item_1, labels)
        val lv = ListView(ctx)
        lv.adapter = listAdapter
        box.addView(lv, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(320)))
        val dlg = MaterialAlertDialogBuilder(ctx).setTitle("Go to file").setView(box).create()

        fun refreshList() {
            val idx = index
            if (idx == null) {
                status.text = "Indexing the folder…"
                return
            }
            val q = input.text.toString().trim().lowercase()
            val scored = ArrayList<Pair<Int, Pair<FsNode, String>>>()
            for (e in idx) {
                val s = score(q, e.second)
                if (s >= 0) scored.add(Pair(s, e))
            }
            scored.sortBy { it.first }
            shown.clear()
            labels.clear()
            for (e in scored.take(80)) {
                shown.add(e.second)
                val p = e.second.second
                val dir = p.substringBeforeLast('/', "")
                labels.add(e.second.first.name + (if (dir.isEmpty()) "" else "   —   $dir"))
            }
            listAdapter.notifyDataSetChanged()
            status.text = idx.size.toString() + " files" + (if (idx.size >= 6000) " (limit reached)" else "")
        }

        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                refreshList()
            }
        })
        lv.setOnItemClickListener { _, _, pos, _ ->
            if (pos in 0 until shown.size) {
                dlg.dismiss()
                onOpenFile(docUri(shown[pos].first))
            }
        }
        dlg.show()
        dlg.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        input.requestFocus()
        if (index == null) buildIndex { refreshList() }
        refreshList()
    }
}
