package com.parvez.geotrackp

import android.app.AlertDialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.credentials.CredentialManager
import androidx.credentials.GetCredentialRequest
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.auth.PhoneAuthCredential
import com.google.firebase.auth.PhoneAuthOptions
import com.google.firebase.auth.PhoneAuthProvider
import com.google.firebase.firestore.Blob
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.messaging.FirebaseMessaging
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers

internal class CloudAccount(private val activity: MainActivity) {
    private val scope = MainScope()
    val auth = if (FirebaseApp.getApps(activity).isEmpty()) null else FirebaseAuth.getInstance()
    var profileName: String? = null
        private set
    var profilePhoto: Bitmap? = null
        private set
    private var loadedUid: String? = null
    private var signingOut = false
    private val watcher = FirebaseAuth.AuthStateListener { state ->
        val user = state.currentUser
        if (loadedUid != user?.uid) {
            loadedUid = user?.uid
            profileName = null
            profilePhoto = null
            activity.accountChanged()
        }
        if (user != null) {
            loadProfile(user)
            FirebaseMessaging.getInstance().token.addOnSuccessListener(activity) { token ->
                if (!signingOut && auth?.currentUser?.uid == user.uid) registerToken(activity, user, token)
            }
        }
    }

    fun start() { auth?.addAuthStateListener(watcher) }

    fun close() {
        auth?.removeAuthStateListener(watcher)
        scope.cancel()
    }

    private fun message(text: String) = Toast.makeText(activity, text, Toast.LENGTH_LONG).show()

    fun menu() {
        val firebase = auth ?: return message("Firebase configuration is missing in this build")
        val user = firebase.currentUser
        if (user != null) {
            AlertDialog.Builder(activity).setTitle("Firebase account")
                .setMessage(user.email ?: user.phoneNumber ?: "Signed in")
                .setPositiveButton("Done", null)
                .setNegativeButton("Sign out") { _, _ ->
                    if (!signingOut) {
                        signingOut = true
                        activity.stopCloudSharing()
                        tokenDocument(activity, user).delete().addOnCompleteListener(activity) {
                            firebase.signOut()
                            signingOut = false
                        }
                    }
                }.show()
            return
        }
        AlertDialog.Builder(activity).setTitle("Firebase account")
            .setItems(arrayOf("Email sign-in", "Create email account", "Reset password", "Google Sign-In", "Phone OTP")) { _, choice ->
                when (choice) {
                    0, 1, 2 -> email(firebase, choice)
                    3 -> google(firebase)
                    4 -> phone(firebase)
                }
            }.show()
    }

    private fun email(firebase: FirebaseAuth, action: Int) {
        val fields = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val email = EditText(activity).apply { hint = "Email"; inputType = 33 }
        val password = EditText(activity).apply { hint = "Password"; inputType = 129 }
        fields.addView(email)
        if (action != 2) fields.addView(password)
        AlertDialog.Builder(activity).setTitle(arrayOf("Email sign-in", "Create email account", "Reset password")[action])
            .setView(fields).setNegativeButton("Cancel", null).setPositiveButton("Continue") { _, _ ->
                val address = email.text.toString().trim()
                val secret = password.text.toString()
                if (address.isBlank() || (action != 2 && secret.isEmpty())) {
                    message("Enter the required fields")
                    return@setPositiveButton
                }
                when (action) {
                    0 -> firebase.signInWithEmailAndPassword(address, secret)
                        .addOnFailureListener(activity) { message("Email sign-in failed") }
                    1 -> firebase.createUserWithEmailAndPassword(address, secret)
                        .addOnFailureListener(activity) { message("Account creation failed") }
                    2 -> firebase.sendPasswordResetEmail(address).addOnCompleteListener(activity) {
                        message("If this account exists, check your email for a reset link")
                    }
                }
            }.show()
    }

    private fun google(firebase: FirebaseAuth) {
        val id = activity.resources.getIdentifier("default_web_client_id", "string", activity.packageName)
        if (id == 0) return message("Google Sign-In needs an OAuth web client ID")
        scope.launch {
            try {
                val request = GetCredentialRequest.Builder()
                    .addCredentialOption(GetSignInWithGoogleOption.Builder(activity.getString(id)).build())
                    .build()
                val result = CredentialManager.create(activity).getCredential(activity, request)
                val token = GoogleIdTokenCredential.createFrom(result.credential.data).idToken
                firebase.signInWithCredential(GoogleAuthProvider.getCredential(token, null))
                    .addOnFailureListener(activity) { message("Google Sign-In failed") }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                message("Google Sign-In could not be completed")
            }
        }
    }

    private fun phone(firebase: FirebaseAuth) {
        val phone = EditText(activity).apply { hint = "+880…"; inputType = 3 }
        AlertDialog.Builder(activity).setTitle("Phone verification")
            .setMessage("Firebase sends a verification SMS. Google receives and stores your phone number for abuse prevention. Carrier rates may apply.")
            .setView(phone).setNegativeButton("Cancel", null).setPositiveButton("Send code") { _, _ ->
                val number = phone.text.toString().trim()
                if (!Regex("^\\+[1-9][0-9]{7,14}$").matches(number)) {
                    message("Enter an international phone number")
                    return@setPositiveButton
                }
                PhoneAuthProvider.verifyPhoneNumber(PhoneAuthOptions.newBuilder(firebase)
                    .setActivity(activity).setPhoneNumber(number).setTimeout(60L, TimeUnit.SECONDS)
                    .setCallbacks(object : PhoneAuthProvider.OnVerificationStateChangedCallbacks() {
                        override fun onVerificationCompleted(credential: PhoneAuthCredential) {
                            signInPhone(firebase, credential)
                        }
                        override fun onVerificationFailed(error: com.google.firebase.FirebaseException) {
                            message("Phone verification failed")
                        }
                        override fun onCodeSent(id: String, token: PhoneAuthProvider.ForceResendingToken) {
                            val code = EditText(activity).apply { hint = "6-digit code"; inputType = 2 }
                            val dialog = AlertDialog.Builder(activity).setTitle("Enter SMS code").setView(code)
                                .setNegativeButton("Cancel", null).setPositiveButton("Verify", null).create()
                            dialog.setOnShowListener {
                                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                                    val value = code.text.toString()
                                    if (!Regex("[0-9]{6}").matches(value)) code.error = "Enter six digits"
                                    else firebase.signInWithCredential(PhoneAuthProvider.getCredential(id, value))
                                        .addOnSuccessListener(activity) { dialog.dismiss() }
                                        .addOnFailureListener(activity) { code.error = "Invalid or expired code" }
                                }
                            }
                            dialog.show()
                        }
                    }).build())
            }.show()
    }

    private fun signInPhone(firebase: FirebaseAuth, credential: PhoneAuthCredential) {
        firebase.signInWithCredential(credential).addOnFailureListener(activity) { message("Phone sign-in failed") }
    }

    private fun profile(user: FirebaseUser) = FirebaseFirestore.getInstance().collection("profiles").document(user.uid)

    private fun loadProfile(user: FirebaseUser) {
        profile(user).get().addOnSuccessListener(activity) { doc ->
            if (auth?.currentUser?.uid != user.uid) return@addOnSuccessListener
            profileName = doc.getString("name") ?: user.displayName.orEmpty()
            profilePhoto = doc.getBlob("photo")?.toBytes()?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
            activity.refreshHome()
        }
    }

    fun saveProfile(name: String, photo: Uri? = null) {
        val user = auth?.currentUser ?: return
        scope.launch {
            val data = mutableMapOf<String, Any>("name" to name.take(80), "updatedAt" to FieldValue.serverTimestamp())
            if (photo != null) {
                val bytes = withContext(Dispatchers.IO) { runCatching { thumbnail(photo) }.getOrNull() }
                    ?: return@launch message("Could not create a profile thumbnail")
                data["photo"] = Blob.fromBytes(bytes)
            }
            if (auth?.currentUser?.uid != user.uid) return@launch
            profile(user).set(data, com.google.firebase.firestore.SetOptions.merge())
                .addOnSuccessListener(activity) { loadProfile(user) }
                .addOnFailureListener(activity) { message("Cloud profile could not be saved") }
        }
    }

    private fun thumbnail(uri: Uri): ByteArray {
        val resolver = activity.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri).use { BitmapFactory.decodeStream(it, null, bounds) }
        require(bounds.outWidth > 0 && bounds.outHeight > 0)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 256) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        val bitmap = requireNotNull(resolver.openInputStream(uri).use { BitmapFactory.decodeStream(it, null, options) })
        return ByteArrayOutputStream().use {
            bitmap.compress(Bitmap.CompressFormat.JPEG, 75, it)
            it.toByteArray().also { bytes -> require(bytes.size <= 65536) }
        }
    }

    companion object {
        private fun tokenDocument(context: Context, user: FirebaseUser): com.google.firebase.firestore.DocumentReference {
            val device = context.getSharedPreferences("push_device", Context.MODE_PRIVATE)
            val id = device.getString("id", null) ?: synchronized(CloudAccount::class.java) {
                device.getString("id", null) ?: UUID.randomUUID().toString().also {
                    device.edit().putString("id", it).apply()
                }
            }
            return FirebaseFirestore.getInstance().collection("devices").document(user.uid)
                .collection("tokens").document(id)
        }

        fun registerToken(context: Context, user: FirebaseUser, token: String) {
            tokenDocument(context, user).set(mapOf("token" to token, "updatedAt" to FieldValue.serverTimestamp()))
        }
    }
}
