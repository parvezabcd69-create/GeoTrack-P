package com.parvez.geotrackp
import app.export.ApkExport
import android.app.*
import android.os.Bundle
import android.content.*
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.location.LocationManager
import android.net.Uri
import android.widget.*
import android.view.Gravity
import android.Manifest

class MainActivity : Activity() {
 private val account by lazy { CloudAccount(this) }
 private val live by lazy { LiveSharing(this, account) }
 private var photoAccount: String? = null
 private var photoName = ""
 internal fun refreshHome() { if (::root.isInitialized && !isFinishing && !isDestroyed) home() }
 internal fun accountChanged() { live.stop(); live.clearWatchers(accountChanged = true) }
 internal fun stopCloudSharing() = live.stop()
 internal fun showMap(coordinates: String) = openMap(coordinates)
 override fun onStop() { live.stop(); live.clearWatchers(); super.onStop() }
 override fun onDestroy() { account.close(); super.onDestroy() }
 private val prefs by lazy { getSharedPreferences("settings",0) }
 private var bn=false; private var dark=false; private var color=0xffb91236.toInt()
 private lateinit var root: LinearLayout
 private fun tr(en:String,b:String)=if(bn)b else en
 override fun onCreate(savedInstanceState:Bundle?){super.onCreate(savedInstanceState); bn=prefs.getBoolean("bn",false); dark=prefs.getBoolean("dark",false); color=prefs.getInt("color",color); home(); account.start(); if(intent.action==Intent.ACTION_SEND) importLocation(intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()) }
 private fun dp(n:Int)=(n*resources.displayMetrics.density).toInt()
 private fun label(s:String,size:Float=16f)=TextView(this).apply{text=s;textSize=size;setTextColor(if(dark) Color.WHITE else Color.BLACK);gravity=Gravity.CENTER;setPadding(dp(8),dp(8),dp(8),dp(8))}
 private fun button(s:String, action:()->Unit)=Button(this).apply{text=s;isAllCaps=false;setTextColor(Color.WHITE);background=GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,intArrayOf(color,0xff480d24.toInt())).apply{cornerRadius=dp(16).toFloat()};elevation=dp(5).toFloat();setOnClickListener{action()};layoutParams=LinearLayout.LayoutParams(-1,dp(54)).apply{setMargins(dp(5),dp(5),dp(5),dp(5))}}
 private fun home(){val scroll=ScrollView(this);root=LinearLayout(this).apply{orientation=1;setPadding(dp(12),dp(32),dp(12),dp(24));setBackgroundColor(if(dark)0xff101827.toInt() else 0xfffaf4f6.toInt())};scroll.addView(root);setContentView(scroll)
 val header=LinearLayout(this).apply{gravity=Gravity.CENTER_VERTICAL};val photo=ImageView(this).apply{setImageResource(android.R.drawable.ic_menu_myplaces);if(account.auth?.currentUser != null) account.profilePhoto?.let(::setImageBitmap) else prefs.getString("photo",null)?.let{runCatching{setImageURI(Uri.parse(it))}};setOnClickListener{profile()}};header.addView(photo,LinearLayout.LayoutParams(dp(48),dp(48)));header.addView(label(if(account.auth?.currentUser != null) account.profileName?.ifBlank { tr("User","ব্যবহারকারী") } ?: tr("User","ব্যবহারকারী") else prefs.getString("name",tr("User","ব্যবহারকারী")).orEmpty()),LinearLayout.LayoutParams(0,-2,1f));header.addView(Button(this).apply{text="বাংলা / EN";setOnClickListener{bn=!bn;prefs.edit().putBoolean("bn",bn).apply();home()}});header.addView(Button(this).apply{text="☰";setOnClickListener{menu()}});root.addView(header)
 root.addView(ImageView(this).apply{setImageResource(R.drawable.logo);scaleType=ImageView.ScaleType.FIT_CENTER},LinearLayout.LayoutParams(-1,dp(220)));root.addView(label("GeoTrack-P",28f));root.addView(button(tr("My location","আমার অবস্থান")){locate(false)});root.addView(button(tr("Share my location","নিজের লোকেশন শেয়ার")){locate(true)});root.addView(button(tr("Import location","লোকেশন আমদানি")){importLocation("")});root.addView(button(tr("Saved location","সংরক্ষিত লোকেশন")){val s=prefs.getString("saved","").orEmpty();if(s.isBlank())toast(tr("No saved location","লোকেশন নেই")) else openMap(s)});root.addView(button(tr("Settings","সেটিংস")){settings()});root.addView(button(tr("Live sharing","লাইভ লোকেশন")){live.menu()}); if(live.isSharing) root.addView(button(tr("Stop live sharing","লাইভ লোকেশন বন্ধ করুন")){live.stop()}); root.addView(label(if(live.isSharing) tr("Live location sharing is on","লাইভ লোকেশন শেয়ার হচ্ছে") else tr("Live location sharing is off","লাইভ লোকেশন শেয়ার বন্ধ"),12f)) }
 private fun menu(){val items=arrayOf(tr("Edit profile","প্রোফাইল সম্পাদনা"),tr("Settings","সেটিংস"),tr("Color theme","কালার পরিবর্তন"),"About",tr("Firebase account","ফায়ারবেস অ্যাকাউন্ট"),tr("Save & share APK","APK সেভ ও শেয়ার"));AlertDialog.Builder(this).setItems(items){_,i->when(i){0->profile();1->settings();2->colors();3->about();4->account.menu();5->ApkExport.show(this,!bn)}}.show()}
 private fun profile() {
  val user = account.auth?.currentUser
  val name = EditText(this).apply {
   filters = arrayOf(android.text.InputFilter.LengthFilter(80))
   setText(if (user == null) prefs.getString("name", "") else account.profileName.orEmpty())
  }
  fun saveName() {
   if (user == null) prefs.edit().putString("name", name.text.toString()).apply()
   else if (account.auth?.currentUser?.uid == user.uid) account.saveProfile(name.text.toString())
  }
  AlertDialog.Builder(this).setTitle(tr("Profile","প্রোফাইল")).setView(name)
   .setPositiveButton(tr("Save","সংরক্ষণ")) { _, _ -> saveName(); home() }
   .setNeutralButton(tr("Photo","ছবি")) { _, _ ->
    saveName()
    photoAccount = user?.uid
    photoName = name.text.toString()
    startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
     type = "image/*"
     addCategory(Intent.CATEGORY_OPENABLE)
     addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
    }, 7)
   }.show()
 }
 override fun onActivityResult(request: Int, result: Int, data: Intent?) {
  super.onActivityResult(request, result, data)
  if (request != 7 || result != RESULT_OK) return
  val uri = data?.data ?: return
  val user = account.auth?.currentUser
  if (photoAccount != user?.uid) return
  if (user != null) account.saveProfile(photoName, uri)
  else {
   runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
   prefs.edit().putString("photo", uri.toString()).apply()
   home()
  }
 }
 private fun settings(){AlertDialog.Builder(this).setItems(arrayOf(tr("Color theme","কালার পরিবর্তন"),tr("Toggle dark mode","ডার্ক মোড"),tr("Language","ভাষা"),tr("Clear saved location","লোকেশন মুছুন"))){_,i->when(i){0->colors();1->{dark=!dark;prefs.edit().putBoolean("dark",dark).apply();home()};2->{bn=!bn;prefs.edit().putBoolean("bn",bn).apply();home()};3->{prefs.edit().remove("saved").apply();toast("Cleared")}}}.show()}
 private fun colors(){val cs=intArrayOf(0xffb91236.toInt(),0xff1746a2.toInt(),0xff087c53.toInt(),0xff6336a5.toInt(),0xffb58c38.toInt());AlertDialog.Builder(this).setItems(arrayOf("Ruby Red","Royal Blue","Emerald Green","Purple","Gold")){_,i->color=cs[i];prefs.edit().putInt("color",color).apply();home()}.show()}
 private fun about(){AlertDialog.Builder(this).setTitle("GeoTrack-P").setMessage("SHAH ENAYET PARVEZ\n01711338575\nApp Version: "+packageManager.getPackageInfo(packageName,0).versionName).setPositiveButton("OK",null).show()}
 private fun toast(s:String)=Toast.makeText(this,s,Toast.LENGTH_LONG).show()
 private fun locate(share:Boolean){if(checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)!=PackageManager.PERMISSION_GRANTED&&checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)!=PackageManager.PERMISSION_GRANTED){requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION,Manifest.permission.ACCESS_COARSE_LOCATION),9);toast(tr("Allow location, then tap again","অনুমতি দিয়ে আবার চাপুন"));return};val lm=getSystemService(LOCATION_SERVICE) as LocationManager;val l=lm.getProviders(true).mapNotNull{runCatching{lm.getLastKnownLocation(it)}.getOrNull()}.maxByOrNull{it.time};if(l==null){toast(tr("No cached location available","সংরক্ষিত অবস্থান পাওয়া যায়নি"));return};val s="${l.latitude},${l.longitude}";AlertDialog.Builder(this).setTitle(tr("Last known location","সর্বশেষ অবস্থান")).setMessage("$s\nAccuracy: ${l.accuracy} m\n${java.util.Date(l.time)}").setPositiveButton(if(share)tr("Share","শেয়ার") else tr("Open map","ম্যাপ খুলুন")){_,_->if(share)startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply{type="text/plain";putExtra(Intent.EXTRA_TEXT,"https://maps.google.com/?q=$s")},"Share")) else openMap(s)}.setNegativeButton("Cancel",null).show()}
 private fun importLocation(initial:String){val e=EditText(this).apply{setText(initial);hint="Latitude, Longitude / Google Maps link"};AlertDialog.Builder(this).setTitle(tr("Import static location","স্থির লোকেশন আমদানি")).setView(e).setPositiveButton(tr("Save","সংরক্ষণ")){_,_->val m=Regex("(-?\\d+(?:\\.\\d+)?)\\s*,\\s*(-?\\d+(?:\\.\\d+)?)").find(e.text.toString());val a=m?.groupValues?.get(1)?.toDoubleOrNull();val b=m?.groupValues?.get(2)?.toDoubleOrNull();if(a!=null&&b!=null&&a in -90.0..90.0&&b in -180.0..180.0){val s="$a,$b";prefs.edit().putString("saved",s).apply();openMap(s)}else toast(tr("Coordinates required; short links unsupported","স্থানাঙ্ক প্রয়োজন; শর্ট লিংক সমর্থিত নয়"))}.setNegativeButton("Cancel",null).show()}
 private fun openMap(s:String){runCatching{startActivity(Intent(Intent.ACTION_VIEW,Uri.parse("https://maps.google.com/?q=$s")))}.onFailure{toast("No map app available")}}
}
