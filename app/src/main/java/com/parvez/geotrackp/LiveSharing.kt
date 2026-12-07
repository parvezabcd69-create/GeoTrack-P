package com.parvez.geotrackp

import android.Manifest
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.EditText
import android.widget.Toast
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.DatabaseReference
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.database.ServerValue
import com.google.firebase.database.ValueEventListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.Date

internal class LiveSharing(private val activity: MainActivity, private val account: CloudAccount) {
    private val handler = Handler(Looper.getMainLooper())
    private val manager = activity.getSystemService(LocationManager::class.java)
    private val prefs = activity.getSharedPreferences("live_location", Context.MODE_PRIVATE)
    private val sessions = linkedMapOf<String, DatabaseReference>()
    private val watched = linkedMapOf<String, Pair<DatabaseReference, ValueEventListener>>()
    private val points = linkedMapOf<String, String>()
    private val expiries = mutableMapOf<String, Runnable>()
    private val seenSos = mutableMapOf<String, Long>()
    private var pending = false
    private var generation = 0
    private var lastPoint: Location? = null
    private var inside: Boolean? = null
    private var lastSos = 0L
    private var sharingUntil = 0L
    private val stopTimer = Runnable { stop() }
    private val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) = publish(location)
        override fun onProviderEnabled(provider: String) = Unit
        override fun onProviderDisabled(provider: String) = Unit
        @Deprecated("Legacy Android location callback")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
    }
    private val uid get() = account.auth?.currentUser?.uid

    private fun message(text: String) = Toast.makeText(activity, text, Toast.LENGTH_LONG).show()

    private fun database(): DatabaseReference? = runCatching { FirebaseDatabase.getInstance().reference }
        .getOrElse {
            message("Realtime Database URL is missing from Firebase configuration")
            null
        }

    fun menu() {
        val me = uid ?: return account.menu()
        val status = if (sessions.isEmpty()) "Live sharing is off" else
            "Sharing with ${sessions.size} people until ${Date(sharingUntil)}"
        AlertDialog.Builder(activity).setTitle(status)
            .setItems(arrayOf("Copy my sharing ID", "Agree to view someone", "Start sharing or add viewers",
                "View live locations", "Stop sharing", "Revoke viewing consent", "Send SOS",
                "Location history", "Geofence", "Push notifications")) { _, choice ->
                when (choice) {
                    0 -> {
                        activity.getSystemService(ClipboardManager::class.java)
                            .setPrimaryClip(ClipData.newPlainText("GeoTrack-P sharing ID", me))
                        message("Sharing ID copied")
                    }
                    1 -> consent(me, false)
                    2 -> invite(me)
                    3 -> showPoints()
                    4 -> stop()
                    5 -> consent(me, true)
                    6 -> confirmSos()
                    7 -> history(me)
                    8 -> geofence(me)
                    9 -> notifications()
                }
            }.show()
    }

    private fun prompt(title: String, description: String, answer: (String) -> Unit) {
        val input = EditText(activity).apply { hint = "Sharing ID" }
        AlertDialog.Builder(activity).setTitle(title).setMessage(description).setView(input)
            .setNegativeButton("Cancel", null).setPositiveButton("Confirm") { _, _ ->
                answer(input.text.toString().trim())
            }.show()
    }

    private fun validId(value: String) = value != uid && Regex("[A-Za-z0-9_-]{1,128}").matches(value)

    private fun consent(me: String, revoke: Boolean) {
        val title = if (revoke) "Revoke viewing consent" else "Agree to view"
        val description = if (revoke) "Enter the sharer’s ID to withdraw your permission immediately."
            else "Enter the ID shared directly by someone you trust. They must separately choose to share. Your permission lasts 23 hours."
        prompt(title, description) { owner ->
            if (uid != me || !validId(owner)) return@prompt message("Enter another person's sharing ID")
            val root = database() ?: return@prompt
            val permission = root.child("consent").child(me).child(owner)
            if (revoke) {
                forget(owner)
                permission.removeValue().addOnFailureListener(activity) { message("Consent revocation failed. Try again online.") }
            } else {
                permission.setValue(System.currentTimeMillis() + 23 * 60 * 60 * 1000L)
                    .addOnSuccessListener(activity) {
                        if (uid == me) {
                            val accepted = prefs.getStringSet("viewers:$me", emptySet()).orEmpty().toMutableSet()
                            accepted.add(owner)
                            prefs.edit().putStringSet("viewers:$me", accepted).apply()
                            watch(root, me, owner)
                            message("Consent saved. Share your ID with this person.")
                        }
                    }.addOnFailureListener(activity) { message("Consent could not be saved") }
            }
        }
    }

    private fun forget(owner: String) {
        uid?.let { me ->
            val accepted = prefs.getStringSet("viewers:$me", emptySet()).orEmpty().toMutableSet()
            accepted.remove(owner)
            prefs.edit().putStringSet("viewers:$me", accepted).apply()
        }
        watched.remove(owner)?.let { (ref, observer) -> ref.removeEventListener(observer) }
        expiries.remove(owner)?.let(handler::removeCallbacks)
        points.remove(owner)
        seenSos.remove(owner)
    }

    private fun invite(me: String) {
        if (pending) return message("A share is being started")
        if (activity.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED &&
            activity.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            activity.requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), 19)
            return message("Allow location access, then confirm sharing")
        }
        prompt("Share my live location",
            "Enter up to 10 trusted viewers’ IDs separated by commas. Each must have agreed to view. Your location is shared while this screen stays active for up to 14 minutes.") { input ->
            val viewers = input.split(',').map(String::trim).distinct()
            if (uid != me || viewers.size !in 1..10 || viewers.any { !validId(it) } ||
                (sessions.keys + viewers).size > 10) return@prompt message("Enter up to 10 valid viewer IDs")
            val newViewers = viewers.filterNot(sessions::containsKey)
            if (newViewers.isEmpty()) return@prompt message("Already sharing with these viewers")
            val root = database() ?: return@prompt
            val until = if (sessions.isEmpty()) System.currentTimeMillis() + 14 * 60 * 1000L else sharingUntil
            pending = true
            val attempt = generation
            connectViewers(root, me, newViewers.iterator(), until, attempt)
        }
    }

    private fun connectViewers(root: DatabaseReference, me: String, viewers: Iterator<String>, until: Long, attempt: Int) {
        if (generation != attempt || uid != me) return
        if (!viewers.hasNext() || until <= System.currentTimeMillis()) {
            pending = false
            activity.refreshHome()
            return
        }
        val viewer = viewers.next()
        val ref = root.child("shares").child(me).child(viewer)
        val disconnect = ref.onDisconnect()
        disconnect.removeValue().addOnCompleteListener { registration ->
            if (generation != attempt || uid != me) return@addOnCompleteListener
            if (!registration.isSuccessful) {
                message("Could not connect to Firebase")
                connectViewers(root, me, viewers, until, attempt)
                return@addOnCompleteListener
            }
            ref.setValue(mapOf("until" to until)).addOnCompleteListener { result ->
                if (generation != attempt || uid != me) {
                    if (result.isSuccessful) ref.removeValue()
                } else {
                    if (result.isSuccessful) {
                        sessions[viewer] = ref
                        sharingUntil = until
                        if (sessions.size == 1) startLocation(until)
                        activity.refreshHome()
                    } else message("Viewer must agree before you can share")
                    connectViewers(root, me, viewers, until, attempt)
                }
            }
        }
    }

    private fun startLocation(until: Long) {
        handler.removeCallbacks(stopTimer)
        handler.postDelayed(stopTimer, (until - System.currentTimeMillis()).coerceAtLeast(0))
        val providers = manager.getProviders(true).filter { it == LocationManager.GPS_PROVIDER || it == LocationManager.NETWORK_PROVIDER }
        val started = providers.count { provider ->
            runCatching { manager.requestLocationUpdates(provider, 5000L, 5f, listener) }.isSuccess
        }
        if (started == 0) {
            message("Location providers are unavailable")
            stop()
        }
    }

    private fun publish(point: Location) {
        val me = uid ?: return
        val now = System.currentTimeMillis()
        if (sessions.isEmpty() || now >= sharingUntil || now - point.time !in 0..30000) return
        if (lastPoint?.let { point.elapsedRealtimeNanos <= it.elapsedRealtimeNanos } == true) return
        lastPoint = point
        val payload = mapOf("lat" to point.latitude, "lng" to point.longitude, "at" to ServerValue.TIMESTAMP)
        sessions.toMap().forEach { (viewer, ref) ->
            ref.child("point").setValue(payload).addOnFailureListener {
                if (sessions[viewer] == ref) {
                    sessions.remove(viewer)
                    ref.removeValue()
                    if (sessions.isEmpty()) stop() else activity.refreshHome()
                }
            }
        }
        if (prefs.getBoolean("record:$me", false)) {
            val entries = readHistory(me)
            entries.put(JSONObject().put("lat", point.latitude).put("lng", point.longitude).put("at", now))
            while (entries.length() > 100 || (entries.optJSONObject(0)?.optLong("at") ?: now) < now - 86400000L) {
                entries.remove(0)
            }
            prefs.edit().putString("history:$me", entries.toString()).apply()
        }
        prefs.getString("fence:$me", null)?.split(',')?.let { parts ->
            val distance = FloatArray(1)
            Location.distanceBetween(point.latitude, point.longitude, parts[0].toDouble(), parts[1].toDouble(), distance)
            val radius = parts[2].toDouble()
            val accuracy = if (point.hasAccuracy()) point.accuracy else return@let
            val state = when {
                distance[0] + accuracy < radius -> true
                distance[0] - accuracy > radius -> false
                else -> return@let
            }
            if (inside != null && inside != state) message(if (state) "Entered your geofence" else "Left your geofence")
            inside = state
        }
    }

    val isSharing get() = sessions.isNotEmpty()

    fun stop() {
        generation++
        pending = false
        handler.removeCallbacks(stopTimer)
        manager.removeUpdates(listener)
        val refs = sessions.values.toList()
        sessions.clear()
        sharingUntil = 0
        lastPoint = null
        inside = null
        refs.forEach { it.removeValue() }
        if (refs.isNotEmpty()) activity.refreshHome()
    }

    fun clearWatchers(accountChanged: Boolean = false) {
        if (accountChanged) seenSos.clear()
        watched.values.forEach { (ref, observer) -> ref.removeEventListener(observer) }
        watched.clear()
        expiries.values.forEach(handler::removeCallbacks)
        expiries.clear()
        points.clear()
    }

    private fun watch(root: DatabaseReference, me: String, owner: String) {
        if (watched.containsKey(owner)) return
        val ref = root.child("shares").child(owner).child(me)
        val observer = object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                if (uid != me) return
                val now = System.currentTimeMillis()
                val lat = snapshot.child("point/lat").getValue(Double::class.java)
                val lng = snapshot.child("point/lng").getValue(Double::class.java)
                val until = snapshot.child("until").getValue(Long::class.java) ?: 0L
                val at = snapshot.child("point/at").getValue(Long::class.java) ?: 0L
                val sos = snapshot.child("sos").getValue(Long::class.java) ?: 0L
                if (until > now && now - sos in 0L..60000L &&
                    sos > (seenSos[owner] ?: 0L)) {
                    seenSos[owner] = sos
                    AlertDialog.Builder(activity).setTitle("GeoTrack-P SOS")
                        .setMessage("A person you agreed to view sent an SOS. Contact them to check whether they need help.")
                        .setPositiveButton("OK", null).show()
                }
                expiries.remove(owner)?.let(handler::removeCallbacks)
                points.remove(owner)
                if (lat != null && lng != null && now < minOf(until, at + 30000)) {
                    points[owner] = "$lat,$lng"
                    val expiry = Runnable { points.remove(owner) }
                    expiries[owner] = expiry
                    handler.postDelayed(expiry, minOf(until, at + 30000) - now)
                }
            }
            override fun onCancelled(error: DatabaseError) {
                watched.remove(owner)
                expiries.remove(owner)?.let(handler::removeCallbacks)
                points.remove(owner)
            }
        }
        watched[owner] = ref to observer
        ref.addValueEventListener(observer)
    }

    private fun showPoints() {
        val me = uid ?: return
        val accepted = prefs.getStringSet("viewers:$me", emptySet()).orEmpty().sorted()
        if (accepted.isEmpty()) return message("Agree to view a sharer first")
        val root = database() ?: return
        accepted.forEach { watch(root, me, it) }
        AlertDialog.Builder(activity).setTitle("Live locations")
            .setItems(accepted.map { "Sharing ID: $it" }.toTypedArray()) { _, index ->
                points[accepted[index]]?.let(activity::showMap) ?: message("No recent authorized location")
            }.setNegativeButton("Close", null).show()
    }

    private fun confirmSos() {
        if (sessions.isEmpty()) return message("Start sharing with trusted viewers before sending SOS")
        AlertDialog.Builder(activity).setTitle("Send SOS?")
            .setMessage("Send an SOS to your current viewers. Viewers who are online in the app can see it. Background delivery requires the configured push relay and notification permission.")
            .setNegativeButton("Cancel", null).setPositiveButton("Send SOS") { _, _ ->
                val now = System.currentTimeMillis()
                if (now - lastSos < 60000 || now >= sharingUntil) return@setPositiveButton message("SOS is temporarily unavailable")
                lastSos = now
                sessions.values.forEach { ref ->
                    ref.child("sos").setValue(ServerValue.TIMESTAMP)
                        .addOnFailureListener(activity) { message("SOS could not be queued for a viewer") }
                }
                message("Sending SOS requests")
            }.show()
    }

    private fun readHistory(me: String) = JSONArray(prefs.getString("history:$me", "[]") ?: "[]")

    private fun history(me: String) {
        val recording = prefs.getBoolean("record:$me", false)
        val now = System.currentTimeMillis()
        val saved = readHistory(me)
        val recent = (0 until saved.length()).map(saved::getJSONObject)
            .filter { it.getLong("at") >= now - 86400000L }.asReversed()
        if (recent.isEmpty()) prefs.edit().remove("history:$me").apply()
        AlertDialog.Builder(activity).setTitle("Location history · on this device")
            .setItems(recent.map { "${Date(it.getLong("at"))} · ${it.getDouble("lat")}, ${it.getDouble("lng")}" }.toTypedArray()) { _, index ->
                val point = recent[index]
                activity.showMap("${point.getDouble("lat")},${point.getDouble("lng")}")
            }
            .setPositiveButton(if (recording) "Stop recording" else "Record during live sharing") { _, _ ->
                prefs.edit().putBoolean("record:$me", !recording).apply()
            }.setNeutralButton("Clear history") { _, _ -> prefs.edit().remove("history:$me").apply() }
            .setNegativeButton("Close", null).show()
    }

    private fun geofence(me: String) {
        val input = EditText(activity).apply { hint = "Latitude, longitude, radius in metres"; setText(prefs.getString("fence:$me", "")) }
        AlertDialog.Builder(activity).setTitle("My geofence")
            .setMessage("Receive entry and exit messages on this device during live sharing.")
            .setView(input).setNegativeButton("Cancel", null)
            .setNeutralButton("Remove") { _, _ -> inside = null; prefs.edit().remove("fence:$me").apply() }
            .setPositiveButton("Save") { _, _ ->
                val parts = input.text.toString().split(',').map { it.trim().toDoubleOrNull() }
                val lat = parts.getOrNull(0)
                val lng = parts.getOrNull(1)
                val radius = parts.getOrNull(2)
                if (parts.size != 3 || lat == null || lng == null || radius == null ||
                    lat !in -90.0..90.0 || lng !in -180.0..180.0 || radius !in 50.0..10000.0) {
                    message("Enter valid coordinates and a radius of 50 to 10,000 metres")
                } else {
                    inside = null
                    prefs.edit().putString("fence:$me", "$lat,$lng,$radius").apply()
                }
            }.show()
    }

    private fun notifications() {
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            activity.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 20)
        } else {
            val intent = android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, activity.packageName)
            activity.startActivity(intent)
        }
    }
}
