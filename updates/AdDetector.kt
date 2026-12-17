package com.tikskip
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.widget.Toast
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions

class AdDetector : AccessibilityService() {
 private val handler=Handler(Looper.getMainLooper())
 private val recognizer=TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
 private var active=false
 private fun diag(key:String,value:String){getSharedPreferences("skip",MODE_PRIVATE).edit().putString(key,value).apply()}
 private var busy=false
 private var lastHit=0L
 private val tick=object:Runnable {
 override fun run(){
 diag("ocr_state",if(active) "TikTok активен" else "Ожидание TikTok")
 if(active && !busy && Build.VERSION.SDK_INT>=30 && getSharedPreferences("skip",MODE_PRIVATE).getBoolean("ocr",false)){
 busy=true
 takeScreenshot(Display.DEFAULT_DISPLAY,mainExecutor,object:TakeScreenshotCallback{
 override fun onFailure(errorCode:Int){diag("ocr_error","Screenshot error: "+errorCode);busy=false}
 override fun onSuccess(result:ScreenshotResult){
 diag("ocr_frame",java.text.DateFormat.getTimeInstance().format(java.util.Date()))
 val buffer=result.hardwareBuffer
 val bitmap=try { Bitmap.wrapHardwareBuffer(buffer,result.colorSpace)?.copy(Bitmap.Config.ARGB_8888,false) } finally { buffer.close() }
 if(bitmap==null){busy=false;return}
 val enhanced=Bitmap.createBitmap(bitmap.width,bitmap.height,Bitmap.Config.ARGB_8888)
 val paint=android.graphics.Paint().apply { colorFilter=android.graphics.ColorMatrixColorFilter(floatArrayOf(1.4f,0f,0f,0f,-40f,0f,1.4f,0f,0f,-40f,0f,0f,1.4f,0f,-40f,0f,0f,0f,1f,0f)) }
 android.graphics.Canvas(enhanced).drawBitmap(bitmap,0f,0f,paint)
 val scaled=Bitmap.createScaledBitmap(enhanced,enhanced.width*2,enhanced.height*2,true)
 enhanced.recycle()
 recognizer.process(InputImage.fromBitmap(scaled,0)).addOnSuccessListener { result ->
 diag("ocr_error","Нет"); val p0=getSharedPreferences("skip",MODE_PRIVATE); p0.edit().putInt("ocr_frames",p0.getInt("ocr_frames",0)+1).apply()
 val t=result.text.lowercase().replace(Regex("[^a-zа-яё0-9]"),"")
 val normalized=t.map{ when(it){ 'а'->'a'; 'е'->'e'; 'о'->'o'; 'с'->'c'; 'р'->'p'; 'х'->'x'; 'к'->'k'; else->it } }.joinToString("")
 val hit=listOf("ggsel","harrydoter","harrydotеr","harryd0ter","skinhouse","dotagod","промокод","promocode").firstOrNull{t.contains(it)||normalized.contains(it)}
 if(active && hit!=null && System.currentTimeMillis()-lastHit>15000){
 lastHit=System.currentTimeMillis()
 diag("ocr_hit",hit+" • "+java.text.DateFormat.getTimeInstance().format(java.util.Date()))
 val p=getSharedPreferences("skip",MODE_PRIVATE)
 p.edit().putInt("detected",p.getInt("detected",0)+1).apply()
 Toast.makeText(this@AdDetector,"TikSkip: "+hit,Toast.LENGTH_SHORT).show()
 val nm=getSystemService(android.app.NotificationManager::class.java)
 if(Build.VERSION.SDK_INT>=26){
 nm.createNotificationChannel(android.app.NotificationChannel("ocr_hits","Обнаружение рекламы",android.app.NotificationManager.IMPORTANCE_HIGH))
 val n=android.app.Notification.Builder(this@AdDetector,"ocr_hits").setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle("TikSkip: реклама обнаружена").setContentText(hit).setAutoCancel(true).build()
 if(Build.VERSION.SDK_INT<33 || checkSelfPermission("android.permission.POST_NOTIFICATIONS")==android.content.pm.PackageManager.PERMISSION_GRANTED) nm.notify(42,n)
 }
 }
 }.addOnFailureListener{diag("ocr_error",it.message ?: "OCR error")}.addOnCompleteListener{scaled.recycle();bitmap.recycle();busy=false}
 }
 })
 }
 handler.postDelayed(this,750)
 }
 }
 override fun onServiceConnected(){diag("ocr_state","Служба подключена");handler.post(tick)}
 override fun onAccessibilityEvent(event:AccessibilityEvent?){
 if(event?.eventType==AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED){
 val pkg=event.packageName?.toString().orEmpty()
 diag("ocr_package",pkg)
 active=pkg in listOf("com.zhiliaoapp.musically","com.ss.android.ugc.trill","com.zhiliaoapp.musically.go","com.ss.android.ugc.aweme")
 }
 }
 override fun onInterrupt(){active=false;diag("ocr_state","Служба остановлена")}
 override fun onDestroy(){handler.removeCallbacks(tick);recognizer.close();super.onDestroy()}
}
