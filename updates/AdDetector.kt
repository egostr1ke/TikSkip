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
 private var busy=false
 private var lastHit=0L
 private val tick=object:Runnable {
 override fun run(){
 if(active && !busy && Build.VERSION.SDK_INT>=30 && getSharedPreferences("skip",MODE_PRIVATE).getBoolean("ocr",false)){
 busy=true
 takeScreenshot(Display.DEFAULT_DISPLAY,mainExecutor,object:TakeScreenshotCallback{
 override fun onFailure(errorCode:Int){busy=false}
 override fun onSuccess(result:ScreenshotResult){
 val buffer=result.hardwareBuffer
 val bitmap=try { Bitmap.wrapHardwareBuffer(buffer,result.colorSpace)?.copy(Bitmap.Config.ARGB_8888,false) } finally { buffer.close() }
 if(bitmap==null){busy=false;return}
 recognizer.process(InputImage.fromBitmap(bitmap,0)).addOnSuccessListener { result ->
 val t=result.text.lowercase().replace(Regex("[^a-zа-яё0-9]"),"")
 val hit=listOf("ggsel","harrydoter","skinhouse","dotagod","промокод","promocode").firstOrNull{t.contains(it)}
 if(active && hit!=null && System.currentTimeMillis()-lastHit>15000){
 lastHit=System.currentTimeMillis()
 val p=getSharedPreferences("skip",MODE_PRIVATE)
 p.edit().putInt("detected",p.getInt("detected",0)+1).apply()
 Toast.makeText(this@AdDetector,"TikSkip: "+hit,Toast.LENGTH_SHORT).show()
 }
 }.addOnCompleteListener{bitmap.recycle();busy=false}
 }
 })
 }
 handler.postDelayed(this,2000)
 }
 }
 override fun onServiceConnected(){handler.post(tick)}
 override fun onAccessibilityEvent(event:AccessibilityEvent?){
 if(event?.eventType==AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED){
 active=event.packageName?.toString() in listOf("com.zhiliaoapp.musically","com.ss.android.ugc.trill")
 }
 }
 override fun onInterrupt(){active=false}
 override fun onDestroy(){handler.removeCallbacks(tick);recognizer.close();super.onDestroy()}
}
