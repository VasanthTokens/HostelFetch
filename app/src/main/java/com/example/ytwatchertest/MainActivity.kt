package com.example.ytwatchertest

import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity() {

    private lateinit var networkText: TextView
    private lateinit var autoSwitch: SwitchCompat
    private lateinit var channelInput: EditText
    private lateinit var addButton: Button
    private lateinit var channelList: LinearLayout
    private lateinit var checkButton: Button
    private lateinit var statusText: TextView
    private lateinit var logText: TextView
    private lateinit var historyText: TextView
    private lateinit var toggleTestButton: Button
    private lateinit var testTools: LinearLayout
    private lateinit var pretendButton: Button
    private lateinit var bgTestButton: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        Notifier.askPermission(this)

        networkText = findViewById(R.id.networkText)
        autoSwitch = findViewById(R.id.autoSwitch)
        channelInput = findViewById(R.id.channelInput)
        addButton = findViewById(R.id.addButton)
        channelList = findViewById(R.id.channelList)
        checkButton = findViewById(R.id.checkButton)
        statusText = findViewById(R.id.statusText)
        logText = findViewById(R.id.logText)
        historyText = findViewById(R.id.historyText)
        toggleTestButton = findViewById(R.id.toggleTestButton)
        testTools = findViewById(R.id.testTools)
        pretendButton = findViewById(R.id.pretendButton)
        bgTestButton = findViewById(R.id.bgTestButton)

        setSwitchQuietly(false)
        setBusy(true)
        log("Starting engine... please wait")

        Thread {
            try {
                Watcher.startEngine(applicationContext)
                val infos = WorkManager.getInstance(applicationContext)
                    .getWorkInfosForUniqueWork("auto-check").get()
                val autoIsOn = infos.any {
                    it.state == WorkInfo.State.ENQUEUED ||
                            it.state == WorkInfo.State.RUNNING ||
                            it.state == WorkInfo.State.BLOCKED
                }
                runOnUiThread {
                    setSwitchQuietly(autoIsOn)
                    setBusy(false)
                    log("Engine ready.")
                }
            } catch (e: Exception) {
                runOnUiThread { log("Engine failed to start:\n${e.message}") }
            }
        }.start()

        addButton.setOnClickListener {
            if (explainIfCannotDownload()) return@setOnClickListener
            val text = channelInput.text.toString()
            runInBackground("Reading channel...", {
                Watcher.addChannel(applicationContext, text)
            }) {
                channelInput.setText("")
                refreshChannelList()
            }
        }

        checkButton.setOnClickListener {
            if (explainIfCannotDownload()) return@setOnClickListener
            runInBackground("Checking for new videos...", {
                Watcher.runCheck(applicationContext, true) { progress ->
                    runOnUiThread { log(progress) }
                }
            }) {
                refreshHistory()
            }
        }

        toggleTestButton.setOnClickListener {
            if (testTools.visibility == View.VISIBLE) {
                testTools.visibility = View.GONE
                toggleTestButton.text = "Show test tools"
            } else {
                testTools.visibility = View.VISIBLE
                toggleTestButton.text = "Hide test tools"
            }
        }

        pretendButton.setOnClickListener {
            if (explainIfCannotDownload()) return@setOnClickListener
            runInBackground("Working...", { Watcher.pretendNewest(applicationContext) })
        }
        bgTestButton.setOnClickListener { runBackgroundTestNow() }
    }

    override fun onResume() {
        super.onResume()
        refreshNetworkText()
        refreshChannelList()
        refreshHistory()
        statusText.text = Watcher.lastRun(applicationContext)
    }

    // ---------- Lists on the screen ----------

    private fun refreshNetworkText() {
        val net = Watcher.networkStatus(applicationContext)
        networkText.text = "Network: " + Watcher.describe(net)
    }

    private fun refreshHistory() {
        historyText.text = Watcher.historyText(applicationContext)
    }

    private fun refreshChannelList() {
        channelList.removeAllViews()
        val channels = Watcher.loadChannels(applicationContext)

        if (channels.isEmpty()) {
            val empty = TextView(this)
            empty.text = "No channels yet. Paste a channel link above."
            channelList.addView(empty)
            return
        }

        for (channel in channels) {
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.CENTER_VERTICAL

            val label = TextView(this)
            label.text = channel.name
            label.layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            )

            val remove = Button(this)
            remove.text = "Remove"
            remove.setOnClickListener { confirmRemove(channel) }

            row.addView(label)
            row.addView(remove)
            channelList.addView(row)
        }
    }

    private fun confirmRemove(channel: Watcher.Channel) {
        AlertDialog.Builder(this)
            .setTitle("Stop watching?")
            .setMessage(channel.name)
            .setPositiveButton("Remove") { _, _ ->
                Thread {
                    Watcher.removeChannel(applicationContext, channel.url)
                    runOnUiThread { refreshChannelList() }
                }.start()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ---------- Network message ----------

    // Returns true (and shows a message) when downloading is NOT possible right now.
    private fun explainIfCannotDownload(): Boolean {
        refreshNetworkText()
        if (Watcher.canDownload(applicationContext)) return false
        val net = Watcher.networkStatus(applicationContext)
        log(
            "Cannot work now.\n\n${Watcher.describe(net)}\n\n" +
                    "Connect to a Wi-Fi modem or a friend's hotspot that has internet, then try again."
        )
        return true
    }

    // ---------- Background (WorkManager) ----------

    // Android starts the job on any internet. Our own code (CheckWorker)
    // then allows only Wi-Fi, so hotspots work but mobile data does not.
    private fun jobRules(): Constraints =
        Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

    private fun setSwitchQuietly(on: Boolean) {
        autoSwitch.setOnCheckedChangeListener(null)
        autoSwitch.isChecked = on
        autoSwitch.setOnCheckedChangeListener { _, checked ->
            if (checked) turnOnAutoCheck() else turnOffAutoCheck()
        }
    }

    private fun turnOnAutoCheck() {
        val request = PeriodicWorkRequestBuilder<CheckWorker>(1, TimeUnit.HOURS)
            .setConstraints(jobRules())
            .build()
        WorkManager.getInstance(applicationContext).enqueueUniquePeriodicWork(
            "auto-check",
            ExistingPeriodicWorkPolicy.UPDATE,
            request
        )
        log(
            "Auto-check is ON.\n\n" +
                    "Android will check about every hour. " +
                    "Videos are downloaded only on Wi-Fi (modem or hotspot). " +
                    "You can close the app."
        )
    }

    private fun turnOffAutoCheck() {
        WorkManager.getInstance(applicationContext).cancelUniqueWork("auto-check")
        log("Auto-check is OFF.")
    }

    private fun runBackgroundTestNow() {
        val request = OneTimeWorkRequestBuilder<CheckWorker>()
            .setConstraints(jobRules())
            .build()
        WorkManager.getInstance(applicationContext).enqueue(request)
        log(
            "Background job queued.\n\n" +
                    "Press Home (do not swipe the app away), wait 3-5 minutes, " +
                    "then open the app and read 'Status'."
        )
    }

    // ---------- Screen helpers ----------

    private fun runInBackground(
        startMessage: String,
        work: () -> String,
        after: () -> Unit = {}
    ) {
        setBusy(true)
        log(startMessage)
        Thread {
            val message = try {
                work()
            } catch (e: Exception) {
                val net = Watcher.networkStatus(applicationContext)
                if (net != Watcher.Net.WIFI_OK) {
                    "No internet.\n\n${Watcher.describe(net)}"
                } else {
                    "FAILED:\n${e.message}"
                }
            }
            runOnUiThread {
                log(message)
                setBusy(false)
                refreshNetworkText()
                after()
            }
        }.start()
    }

    private fun setBusy(busy: Boolean) {
        addButton.isEnabled = !busy
        checkButton.isEnabled = !busy
        pretendButton.isEnabled = !busy
        bgTestButton.isEnabled = !busy
    }

    private fun log(message: String) {
        logText.text = message
    }
}