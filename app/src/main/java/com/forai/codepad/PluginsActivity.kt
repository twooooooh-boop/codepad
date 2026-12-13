package com.forai.codepad

import android.content.ClipData
import android.content.ClipboardManager
import android.net.Uri
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder

class PluginsActivity : AppCompatActivity() {

    private lateinit var mgr: PluginManager
    private lateinit var theme0: EditorTheme
    private lateinit var content: LinearLayout
    private lateinit var cards: Ui.Cards

    private val installLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) readAndConfirm(uri)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        theme0 = Ui.resolveTheme(this)
        Ui.syncNightMode(theme0)
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        mgr = PluginManager(this)
        mgr.seedBuiltins()
        mgr.reload()
        val screen = Ui.screen(this, theme0, "Plugins")
        content = screen.content
        render()
    }

    private fun dp(v: Int): Int = Ui.dp(this, v)

    private fun render() {
        content.removeAllViews()
        cards = Ui.Cards(this, theme0, content)

        cards.header("Add")
        cards.clickRow("Install plugin from file", "A .json plugin manifest") {
            installLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
        }
        cards.clickRow("Copy plugin template", "Starter manifest with a script, command and snippet") {
            val cm = getSystemService(ClipboardManager::class.java)
            cm?.setPrimaryClip(ClipData.newPlainText("CodePad plugin", TEMPLATE))
            toast("Template copied. Paste it into a new file, edit, save as .json, then install.")
        }
        cards.clickRow("Restore bundled plugins", "Re-installs the plugins that ship with CodePad") {
            mgr.seedBuiltins(true)
            mgr.reload()
            render()
        }

        cards.header("Installed (" + mgr.plugins.size + ")")
        if (mgr.plugins.isEmpty()) cards.note("No plugins installed.")
        for (p in mgr.plugins) pluginRow(p)

        if (mgr.errors.isNotEmpty()) {
            cards.header("Problems")
            for (e in mgr.errors) cards.note(e)
        }
        cards.note("Plugin format and scripting API: see docs/PLUGINS.md in the CodePad repo.")
    }

    private fun pluginRow(p: Plugin) {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(dp(16), dp(11), dp(12), dp(11))
        row.foreground = Ui.ripple(this)

        val col = cards.twoLine(p.name + "  v" + p.version, p.publisher + " · " + p.summary())
        row.addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        val sw = SwitchCompat(this)
        sw.isChecked = mgr.isEnabled(p.id)
        Ui.styleSwitch(sw, theme0)
        sw.setOnCheckedChangeListener { _, on -> mgr.setEnabled(p.id, on) }
        row.addView(sw)

        row.setOnClickListener { details(p) }
        cards.add(row)
    }

    private fun describe(p: Plugin): String {
        val sb = StringBuilder()
        if (p.description.isNotEmpty()) sb.append(p.description).append("\n\n")
        sb.append("Id: ").append(p.id).append('\n')
        sb.append("By: ").append(p.publisher).append("\n\n")
        sb.append("Permissions\n")
        if (p.permissions.isEmpty()) sb.append("  none\n")
        for (perm in p.permissions) sb.append("  • ").append(Perm.describe(perm)).append('\n')
        if (p.runners.isNotEmpty()) {
            sb.append("\nRunners\n")
            for (r in p.runners) sb.append("  • ").append(r.title).append(" (").append(r.type).append(")\n")
        }
        if (p.commands.isNotEmpty()) {
            sb.append("\nCommands\n")
            for (c in p.commands) sb.append("  • ").append(c.title).append('\n')
        }
        if (p.snippets.isNotEmpty()) {
            sb.append("\nSnippets: ").append(p.snippets.joinToString(", ") { it.prefix }).append('\n')
        }
        if (p.script.isNotEmpty()) sb.append("\nContains a script (runs in a sandbox with only the permissions above).\n")
        return sb.toString()
    }

    private fun details(p: Plugin) {
        MaterialAlertDialogBuilder(this)
            .setTitle(p.name)
            .setMessage(describe(p))
            .setPositiveButton("Close", null)
            .setNeutralButton("Uninstall") { _, _ ->
                MaterialAlertDialogBuilder(this)
                    .setTitle("Uninstall " + p.name + "?")
                    .setPositiveButton("Uninstall") { _, _ ->
                        mgr.uninstall(p.id)
                        render()
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
            .show()
    }

    private fun readAndConfirm(uri: Uri) {
        val loaded: Pair<String, Plugin> = try {
            val ins = contentResolver.openInputStream(uri) ?: throw java.io.IOException("Cannot read file")
            val text = ins.use { String(it.readBytes(), Charsets.UTF_8) }
            Pair(text, PluginParser.parse(text))
        } catch (e: Exception) {
            toast("Can't install: " + (e.message ?: "invalid plugin"))
            return
        }
        val json = loaded.first
        val plugin = loaded.second
        val existing = mgr.byId(plugin.id)
        val title = if (existing != null) "Update " + plugin.name + "?" else "Install " + plugin.name + "?"
        MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setMessage(describe(plugin) + "\nOnly install plugins you trust.")
            .setPositiveButton(if (existing != null) "Update" else "Install") { _, _ ->
                try {
                    mgr.install(json)
                    toast("Installed " + plugin.name)
                    render()
                } catch (e: Exception) {
                    toast("Install failed: " + (e.message ?: "error"))
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
    }

    companion object {
        private val TEMPLATE = """{
  "id": "my.hello-plugin",
  "name": "Hello Plugin",
  "version": "1.0.0",
  "publisher": "me",
  "description": "Example plugin: one command and one snippet.",
  "engine": 1,
  "permissions": ["editor.read", "editor.write", "ui"],
  "contributes": {
    "commands": [
      { "id": "hello.shout", "title": "Hello: UPPERCASE selection" }
    ],
    "snippets": [
      { "language": "*", "prefix": "todo", "name": "TODO comment", "body": "TODO(${'$'}{1:name}): ${'$'}{2:what}${'$'}0" }
    ]
  },
  "script": "codepad.commands.register('hello.shout', function () { var t = codepad.editor.getSelectedText(); if (!t) { codepad.window.showMessage('Select some text first'); return; } codepad.editor.replaceSelection(t.toUpperCase()); });"
}
"""
    }
}
