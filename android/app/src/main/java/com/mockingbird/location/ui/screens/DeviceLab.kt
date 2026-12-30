package com.mockingbird.location.ui.screens

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.ContactsContract
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.mockingbird.location.MainActivity
import com.mockingbird.location.R
import com.mockingbird.location.ui.components.LocationIndicator
import kotlin.random.Random

private const val TEST_CHANNEL = "sample_notifications"
private const val SAMPLE_ID = 6721

internal data class TestContact(val name: String, val phone: String, val email: String) {
    fun text() = "$name\n$phone\n$email"

    fun insertIntent() = Intent(ContactsContract.Intents.Insert.ACTION).apply {
        type = ContactsContract.RawContacts.CONTENT_TYPE
        putExtra(ContactsContract.Intents.Insert.NAME, name)
        putExtra(ContactsContract.Intents.Insert.PHONE, phone)
        putExtra(ContactsContract.Intents.Insert.EMAIL, email)
    }

    companion object {
        fun sample(id: Int): TestContact {
            val n = Math.floorMod(id, 100)
            val first = listOf("Riley", "Charlie", "Blair", "Sam", "Alex", "Casey", "Taylor", "Jules", "Drew", "Kai")[n % 10]
            val last = listOf("Lake", "Meadow", "Pine", "River", "Maple", "Aspen", "Reed", "Grove", "Hills", "Brooks")[n / 10]
            return TestContact("$first $last", "+1 202 555 01${n.toString().padStart(2, '0')}",
                "${first.lowercase()}.${last.lowercase()}@example.com")
        }
    }
}

private fun postTest(context: Context, title: String, message: String): Boolean {
    if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context,
            Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return false
    val manager = context.getSystemService(NotificationManager::class.java)
    if (!manager.areNotificationsEnabled()) return false
    manager.createNotificationChannel(NotificationChannel(TEST_CHANNEL, "Device tests",
        NotificationManager.IMPORTANCE_DEFAULT).apply { setSound(null, null) })
    if (manager.getNotificationChannel(TEST_CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE) return false
    val open = PendingIntent.getActivity(context, SAMPLE_ID,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    val notification = NotificationCompat.Builder(context, TEST_CHANNEL)
        .setSmallIcon(R.drawable.ic_launcher_monochrome)
        .setContentTitle("Test · $title")
        .setContentText(message)
        .setStyle(NotificationCompat.BigTextStyle().bigText(message))
        .setContentIntent(open)
        .setLocalOnly(true)
        .setSilent(true)
        .setAutoCancel(true)
        .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        .build()
    return try {
        manager.notify(SAMPLE_ID, notification)
        true
    } catch (_: SecurityException) { false }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DeviceLab(onBack: () -> Unit) {
    val context = LocalContext.current
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var title by rememberSaveable { mutableStateOf("Pickup ready") }
    var body by rememberSaveable { mutableStateOf("Your test order is ready at the front desk.") }
    var notice by rememberSaveable { mutableStateOf("") }
    var permission by remember { mutableStateOf(false) }
    var index by rememberSaveable { mutableIntStateOf(Random.nextInt(100)) }
    val contact = remember(index) { TestContact.sample(index) }
    Scaffold(topBar = {
        TopAppBar(title = { Text("Device tests") }, actions = { LocationIndicator() }, navigationIcon = {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
        })
    }) { padding ->
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = androidx.compose.ui.Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 580.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                ChoiceBar(listOf("Notification", "Contact"), tab) {
                    tab = it
                    notice = ""
                    permission = false
                }
                if (tab == 0) {
                    Text("Test the notification shade", style = MaterialTheme.typography.titleLarge)
                    Text("Post a silent notification from Mockingbird on this device. Posting again updates the same test.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedTextField(title, { title = it.take(64) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                        label = { Text("Title") })
                    OutlinedTextField(body, { body = it.take(320) }, minLines = 2, maxLines = 6,
                        modifier = Modifier.fillMaxWidth(), label = { Text("Message") })
                    Button(enabled = title.isNotBlank() && body.isNotBlank(), modifier = Modifier.fillMaxWidth(), onClick = {
                        permission = !postTest(context, title.trim(), body.trim())
                        notice = if (permission) "Allow notifications for Mockingbird and Device tests."
                            else "Posted. Pull down the notification shade to inspect it."
                    }) { Text("Post test notification") }
                    if (permission) OutlinedButton(onClick = {
                        try {
                            context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
                        } catch (_: ActivityNotFoundException) { notice = "Open Notifications in Android settings." }
                    }) { Text("Notification settings") }
                    else OutlinedButton(onClick = {
                        context.getSystemService(NotificationManager::class.java).cancel(SAMPLE_ID)
                        notice = "Test notification cleared."
                    }, modifier = Modifier.fillMaxWidth()) { Text("Clear test notification") }
                } else {
                    Text("Fictional contact", style = MaterialTheme.typography.titleLarge)
                    Text("Use sample details to test forms and contact layouts. Review the entry in Contacts before saving.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(contact.name, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary)
                            Text(contact.phone)
                            Text(contact.email)
                        }
                    }
                    Button(modifier = Modifier.fillMaxWidth(), onClick = {
                        try {
                            context.startActivity(contact.insertIntent())
                        } catch (_: ActivityNotFoundException) { notice = "No contacts editor found. Use Copy details." }
                        catch (_: SecurityException) { notice = "Contacts access is restricted. Use Copy details." }
                    }) { Text("Review in Contacts") }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(modifier = Modifier.weight(1f), onClick = {
                            index = (index + Random.nextInt(1, 100)) % 100
                            notice = ""
                        }) { Text("New sample") }
                        OutlinedButton(modifier = Modifier.weight(1f), onClick = {
                            context.getSystemService(ClipboardManager::class.java)
                                .setPrimaryClip(ClipData.newPlainText("Sample contact", contact.text()))
                            notice = "Copied sample details."
                        }) { Text("Copy details") }
                    }
                }
                if (notice.isNotBlank()) Text(notice, color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }
        }
    }
}
