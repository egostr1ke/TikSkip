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

internal object AdDatabase {
 data class Entry(val id:String,val name:String,val methods:String,val defaultAction:String,val mask:Boolean=false)
 val entries=listOf(Entry("tastydrop","Tasty Drop","OCR + звук (тест)","notify"),Entry("harrydoter","Harry Doter","OCR + звук","seek"),Entry("playerok","Playerok","OCR + визуальный тест","mask",true))
 fun action(p:android.content.SharedPreferences,id:String):String {
 val e=entries.firstOrNull{it.id==id} ?: return "notify"
 val a=p.getString("ad_action_"+id,e.defaultAction) ?: e.defaultAction
 return if(a in listOf("seek","notify","ignore") || (a=="mask" && e.mask))a else e.defaultAction
 }
}
class AdDetector : AccessibilityService() {
 private val handler=Handler(Looper.getMainLooper())
 private val recognizer=TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
 private var active=false
 private val supported=setOf("com.zhiliaoapp.musically","com.ss.android.ugc.trill","com.zhiliaoapp.musically.go","com.ss.android.ugc.aweme")
 private fun diag(key:String,value:String){getSharedPreferences("skip",MODE_PRIVATE).edit().putString(key,value).apply()}
 private var busy=false
 private var videoEpoch=0L
 private var lastDuration=0
 private fun durationSeconds(text:String):Int{
 val m=Regex("""(\d{1,2}:\d{2}(?::\d{2})?)\s*/\s*(\d{1,2}:\d{2}(?::\d{2})?)""").find(text) ?: return 0
 val parts=m.groupValues[2].split(":").mapNotNull{it.toIntOrNull()}
 return if(parts.size in 2..3 && parts.drop(1).all{it<60})parts.fold(0){a,b->a*60+b} else 0
 }
 private fun logEvent(message:String){
 val old=audioPrefs.getString("event_log","").orEmpty()
 diag("event_log",(java.text.DateFormat.getTimeInstance().format(java.util.Date())+" "+message+"\n"+old).take(3500))
 }
 private var lastHit=0L
 private var lastSeek=0L
 private var seekCount=0
 private var previousProgress=-1f
 private var blocked=false
 private var lastAdSeen=0L
 private fun resetSeekGuard(){seekCount=0;previousProgress=-1f;blocked=false}

 private val playerTemplates=listOf(".................................B......BBW......B..BB.....BW..B...BBB........BB.WWWWWW.WW........B...WWBBB...B......BPPPPBB...BBB........PWWP...BBBB........PYYPP..BBP........P.WWP...BB.........P.BB..............................",
".................................W.........BB.......W.P......BBB...PP.WWPP.....PBBBWWWW.PPP......BBBBBB.W....PP......BB.BBBW...BBB.....BB..BB...Y.BBB.....BWWBB.Y.YYYWBB......BBBB.Y..YYWW........B.................................",
"..................................................B.............B..PP.WW........WW.BBPPP.P...........WWWWWWWWWW.......BBBB.B...W..........BBBB..BBBB.........BBBP...............BBW.................................................",
"..........................................BWB.....Y.........BWWBB..P.YYP.......BBBB..PP..YP.......BBB.BBPP.Y.PP..............Y...P.......WW.WWW....PP.....WWWW.WW.WW.PW......W.W.B..W.W.........WWBBBBBW.W..........................",
"...........................W...BB...........BBW...BB........BW...WW..WB.......BWWWWWWW..PP........B.W..WW.PPP..........WW.WW.PPPP......WWW....WWWPP.......WW.BBB...WPW........WW.BB..WWW............................................")
 private fun visualPlayer(bitmap:Bitmap):android.graphics.Rect?{
 val hsv=FloatArray(3)
 var best=0f
 var found:android.graphics.Rect?=null
 for(scale in listOf(0.9f,1f,1.1f))for(dy in listOf(-0.06f,-0.03f,0f,0.03f,0.06f)){
 val w=(bitmap.width*380f/576*scale).toInt()
 val h=(bitmap.width*230f/576*scale).toInt()
 val x=(bitmap.width-w)/2
 val y=(bitmap.height*(225f/1024+dy)-h/2).toInt()
 if(x<0 || y<0 || x+w>bitmap.width || y+h>bitmap.height)continue
 val crop=Bitmap.createBitmap(bitmap,x,y,w,h)
 val small=Bitmap.createScaledBitmap(crop,19,12,true)
 val chars=CharArray(228)
 for(i in chars.indices){
 android.graphics.Color.colorToHSV(small.getPixel(i%19,i/19),hsv)
 val hu=hsv[0]/2;val sat=hsv[1]*255;val v=hsv[2]*255
 chars[i]=when{v>165 && sat<65->'W';sat>85 && hu>=80 && hu<135 && v>85->'B';sat>85 && hu>=135 && hu<175 && v>85->'P';sat>90 && hu>=8 && hu<35 && v>100->'Y';else->'.'}
 }
 if(small!==crop)small.recycle()
 if(crop!==bitmap)crop.recycle()
 for(ref in playerTemplates){
 if(ref.length!=228)continue
 var count=0;var hits=0
 for(i in chars.indices)if(ref[i]!='.'){count++;if(chars[i]==ref[i])hits++}
 val score=hits.toFloat()/count.coerceAtLeast(1)
 if(score>best){best=score;found=android.graphics.Rect(x,y,x+w,y+h)}
 }
 }
 diag("player_visual",(best*100).toInt().toString()+"%")
 val threshold=audioPrefs.getInt("visual_threshold",68).coerceIn(55,90)/100f
 return if(best>=threshold-(if(playerRect!=null)0.10f else 0f))found else null
 }
 private var mask:android.view.View?=null
 private var maskUntil=0L
 private var maskRect:android.graphics.Rect?=null
 private var playerLastSeen=0L
 private var maskCheckAt=0L
 private var playerRect:android.graphics.Rect?=null
 private fun clearMask(){
 mask?.let{try{getSystemService(android.view.WindowManager::class.java).removeViewImmediate(it)}catch(_:Exception){}}
 mask=null;maskRect=null
 }
 private fun showMask(rect:android.graphics.Rect){
 if(mask!=null)return
 val wm=getSystemService(android.view.WindowManager::class.java)
 val v=android.widget.TextView(this).apply{
 text="tikskip ♡\nРеклама скрыта";textSize=13f;gravity=android.view.Gravity.CENTER
 setTextColor(android.graphics.Color.rgb(255,172,213))
 background=android.graphics.drawable.GradientDrawable().apply{setColor(android.graphics.Color.rgb(25,20,28));cornerRadius=8*resources.displayMetrics.density}
 }
 val p=android.view.WindowManager.LayoutParams(rect.width(),rect.height(),android.view.WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or android.view.WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,android.graphics.PixelFormat.TRANSLUCENT)
 p.gravity=android.view.Gravity.TOP or android.view.Gravity.LEFT
 p.x=rect.left;p.y=rect.top
 try{wm.addView(v,p);mask=v;maskRect=android.graphics.Rect(rect);maskCheckAt=android.os.SystemClock.uptimeMillis()+audioPrefs.getInt("mask_seconds",3).coerceIn(1,10)*1000L;maskUntil=android.os.SystemClock.uptimeMillis()+audioPrefs.getInt("mask_seconds",3).coerceIn(1,10)*1000L;diag("ocr_seek","Playerok: тест маски")}catch(e:Exception){diag("ocr_seek",e.message ?: "Ошибка маски")}
 }
 private var audioLatencyStart=0L
 private val audioPrefs by lazy { getSharedPreferences("skip",MODE_PRIVATE) }
 private val audioListener=android.content.SharedPreferences.OnSharedPreferenceChangeListener { _,key ->
 if(key=="audio_hit_elapsed") handler.post { handleAudioHit() }
 }
 private fun handleAudioHit(){
 val stamp=audioPrefs.getLong("audio_hit_elapsed",-100000L)
 val age=android.os.SystemClock.elapsedRealtime()-stamp
 if(age !in 0L..1200L || !audioPrefs.getBoolean("audio_skip",false) || !audioPrefs.getBoolean("enabled",false) || rootInActiveWindow?.packageName?.toString() !in supported)return
 val now=android.os.SystemClock.uptimeMillis()
 if(now-lastAdSeen>audioPrefs.getInt("guard_tenths",audioPrefs.getInt("guard_seconds",8)*10).coerceIn(10,100)*100L) resetSeekGuard()
 lastAdSeen=now
 if(AdDatabase.action(audioPrefs,audioPrefs.getString("audio_hit_id","harrydoter") ?: "harrydoter")!="seek" || blocked || System.currentTimeMillis()-lastSeek<=2000)return
 lastSeek=System.currentTimeMillis()
 audioLatencyStart=stamp
 seekForward()
 audioLatencyStart=0L
 }
 private fun seekForward(){
 val root=rootInActiveWindow ?: return
 if(root.packageName?.toString() !in supported) return
 val queue=java.util.ArrayDeque<android.view.accessibility.AccessibilityNodeInfo>()
 queue.add(root)
 while(queue.isNotEmpty()){
 val node=queue.removeFirst()
 val range=node.rangeInfo
 val desc=(node.contentDescription?.toString().orEmpty()+" "+node.viewIdResourceName.orEmpty()).lowercase()
 if(range!=null && node.actionList.any{it.id==android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id} && (desc.contains("seek")||desc.contains("progress")||desc.contains("playback")||desc.contains("воспроизвед")||node.className?.toString()=="android.widget.SeekBar")){
 val span=range.max-range.min
 if(span<=0f || range.current>=range.max) continue
 val progress=(range.current-range.min)/span
 if(blocked)return
 if((previousProgress>=0f && progress+0.025f<previousProgress) || seekCount>=5){
 blocked=true;diag("ocr_seek","Защита: повтор или лимит перемоток");return
 }
 previousProgress=progress
 val fallback=audioPrefs.getInt("seek_tenths",audioPrefs.getInt("seek_percent",5)*10).coerceIn(10,300)/1000f
 val duration=durationSeconds(node.contentDescription?.toString().orEmpty()+" "+node.text?.toString().orEmpty()).takeIf{it>0} ?: lastDuration
 val secondsMode=audioPrefs.getBoolean("seek_by_seconds",false)
 val fraction=if(secondsMode && duration>0)audioPrefs.getInt("seek_seconds",5).coerceIn(1,30).toFloat()/duration else fallback
 val target=(range.current+span*fraction).coerceAtMost(range.max)
 logEvent(if(secondsMode && duration>0)"Шаг по времени; длительность $duration с" else if(secondsMode)"Длительность неизвестна; запасной шаг %" else "Шаг %")
 val epoch=videoEpoch
 val expected=(target-range.min)/span
 val args=android.os.Bundle().apply{putFloat(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE,target)}
 val bounds=android.graphics.Rect()
 node.getBoundsInScreen(bounds)
 if(bounds.width()<resources.displayMetrics.widthPixels*0.35f || bounds.width()<bounds.height()*3 || !node.isVisibleToUser){diag("ocr_seek","Не удалось безопасно определить полосу");return}
 val start=bounds.left+bounds.width()*((range.current-range.min)/span).coerceIn(0.01f,0.98f)
 val end=bounds.left+bounds.width()*((target-range.min)/span).coerceIn(0.01f,0.98f)
 if(end-start<3f){diag("ocr_seek","Конец полосы");return}
 val path=android.graphics.Path().apply{moveTo(start,bounds.exactCenterY());lineTo(end,bounds.exactCenterY())}
 val gesture=android.accessibilityservice.GestureDescription.Builder().addStroke(android.accessibilityservice.GestureDescription.StrokeDescription(path,0,150)).build()
 val audioStamp=audioLatencyStart
 val ok=dispatchGesture(gesture,object:GestureResultCallback(){
 override fun onCompleted(g:android.accessibilityservice.GestureDescription?){if(audioStamp>0L)diag("audio_latency",(android.os.SystemClock.elapsedRealtime()-audioStamp).toString()+" мс до завершения жеста");val p=getSharedPreferences("skip",MODE_PRIVATE); p.edit().putInt("seek_gestures",p.getInt("seek_gestures",0)+1).apply(); diag("ocr_seek","Жест выполнен; проверка позиции");handler.postDelayed({if(epoch==videoEpoch){val updated=if(node.refresh())node.rangeInfo else null;val actual=updated?.let{if(it.max>it.min)(it.current-it.min)/(it.max-it.min) else -1f} ?: -1f;val confirmed=actual>=expected-0.02f && actual>progress+0.01f;val msg=if(confirmed)"Позиция достигнута (оценка)" else "Перемотка не подтверждена";diag("ocr_seek",msg);logEvent(msg)}},250)}
 override fun onCancelled(g:android.accessibilityservice.GestureDescription?){diag("ocr_seek","Жест отменён")}
 },null)
 if(ok) seekCount++
 if(!ok) diag("ocr_seek","Жест отклонён")
 return
 }
 for(i in 0 until node.childCount) node.getChild(i)?.let{queue.add(it)}
 }
 diag("ocr_seek","Ползунок воспроизведения недоступен")
 }
 private val tick=object:Runnable {
 override fun run(){
 val foreground=rootInActiveWindow?.packageName?.toString()
 if(active && foreground !in supported){videoEpoch++;lastDuration=0;resetSeekGuard()}
 active=foreground in supported
 if(!active || android.os.SystemClock.uptimeMillis()>=maskUntil || !getSharedPreferences("skip",MODE_PRIVATE).getBoolean("enabled",false) || AdDatabase.action(audioPrefs,"playerok")!="mask") clearMask()
 if(!active || !audioPrefs.getBoolean("enabled",false) || AdDatabase.action(audioPrefs,"playerok")!="mask"){playerLastSeen=0L;playerRect=null}
 if(mask!=null && android.os.SystemClock.uptimeMillis()>=maskCheckAt) clearMask()
 if(foreground!=null) diag("ocr_package",foreground)
 diag("ocr_state",if(active) "TikTok активен" else "Ожидание TikTok")
 if(active && mask==null && !busy && Build.VERSION.SDK_INT>=30 && getSharedPreferences("skip",MODE_PRIVATE).getBoolean("ocr",false)){
 busy=true
 val frameEpoch=videoEpoch
 takeScreenshot(Display.DEFAULT_DISPLAY,mainExecutor,object:TakeScreenshotCallback{
 override fun onFailure(errorCode:Int){diag("ocr_error","Screenshot error: "+errorCode);busy=false}
 override fun onSuccess(result:ScreenshotResult){
 diag("ocr_frame",java.text.DateFormat.getTimeInstance().format(java.util.Date()))
 val buffer=result.hardwareBuffer
 val bitmap=try { Bitmap.wrapHardwareBuffer(buffer,result.colorSpace)?.copy(Bitmap.Config.ARGB_8888,false) } finally { buffer.close() }
 if(bitmap==null){busy=false;return}
 val visual=visualPlayer(bitmap)
 if(visual!=null && frameEpoch==videoEpoch && rootInActiveWindow?.packageName?.toString() in supported && audioPrefs.getBoolean("enabled",false) && AdDatabase.action(audioPrefs,"playerok")=="mask"){
 playerLastSeen=android.os.SystemClock.uptimeMillis();playerRect=visual;showMask(visual);diag("player_source","Визуальный детектор")
 }
 recognizer.process(InputImage.fromBitmap(bitmap,0)).addOnSuccessListener { result ->
 diag("ocr_error","Нет")
 val epochAtFrame=frameEpoch
 if(epochAtFrame!=videoEpoch)return@addOnSuccessListener
 val detectedDuration=durationSeconds(result.text)
 if(detectedDuration>0)lastDuration=detectedDuration
 val t=result.text.lowercase().replace(Regex("[^a-zа-яё0-9]"),"")
 val normalized=t.map{ when(it){ 'а'->'a'; 'е'->'e'; 'о'->'o'; 'с'->'c'; 'р'->'p'; 'х'->'x'; 'к'->'k'; else->it } }.joinToString("")
 val player=result.textBlocks.flatMap{it.lines}.firstOrNull{line->val b=line.boundingBox; b!=null && b.top>=bitmap.height*0.16f && b.bottom<=bitmap.height*0.90f && line.text.lowercase().replace(Regex("[^a-z]"),"").contains("playerok")}
 val playerNow=android.os.SystemClock.uptimeMillis()
 if(player!=null || visual!=null){playerLastSeen=playerNow;diag("player_source",if(visual!=null)"Визуальный детектор" else "OCR")}
 if(visual!=null && AdDatabase.action(audioPrefs,"playerok")=="mask" && audioPrefs.getBoolean("enabled",false) && rootInActiveWindow?.packageName?.toString() in supported){playerRect=visual;showMask(visual)}
 if(player!=null && visual==null && AdDatabase.action(audioPrefs,"playerok")=="mask" && rootInActiveWindow?.packageName?.toString() in supported && getSharedPreferences("skip",MODE_PRIVATE).getBoolean("enabled",false)){
 player.boundingBox?.let{b->
 val padX=maxOf((12*resources.displayMetrics.density).toInt(),b.width()/3)
 val padY=maxOf((12*resources.displayMetrics.density).toInt(),b.height()/2)
 val rect=android.graphics.Rect((b.left-padX).coerceAtLeast(0),(b.top-padY).coerceAtLeast(0),(b.right+padX).coerceAtMost(bitmap.width),(b.bottom+padY).coerceAtMost(bitmap.height))
 if(rect.width()>0 && rect.height()>0){playerRect=rect;showMask(rect)}
 }
 }
 if(player==null && visual==null && playerRect!=null && AdDatabase.action(audioPrefs,"playerok")=="mask" && audioPrefs.getBoolean("enabled",false) && rootInActiveWindow?.packageName?.toString() in supported){
 if(playerNow-playerLastSeen<=audioPrefs.getInt("mask_seconds",3).coerceIn(1,10)*1000L+audioPrefs.getInt("ad_end_tenths",10).coerceIn(3,20)*100L+1000L){playerRect?.let{showMask(it)}}else{playerRect=null;clearMask();diag("ocr_seek","Playerok: реклама закончилась")}
 }
 val harryVariant=listOf("harrydoter","harryd0ter","harydoter","harrydotcr","harrydotеr","гарридотер").any{t.contains(it)||normalized.contains(it)}
 val codeContext=(t.contains("юзайкод")||t.contains("юзaйкод")) && (normalized.contains("harry")||normalized.contains("doter"))
 val prefs=getSharedPreferences("skip",MODE_PRIVATE)
 val audioAge=android.os.SystemClock.elapsedRealtime()-prefs.getLong("audio_hit_elapsed",-100000L)
 val audioHit=prefs.getBoolean("audio_skip",false) && audioAge in 0L..1200L
 val hit=if(t.contains("tastydrop")||normalized.contains("tastydrop")||t.contains("tastydr0p")) "tastydrop" else if(harryVariant||codeContext) "harrydoter" else if(player!=null || visual!=null) "playerok" else null
 val action=hit?.let{AdDatabase.action(prefs,it)} ?: "ignore"
 val now=android.os.SystemClock.uptimeMillis()
 if(hit!=null && action=="seek"){
 if(now-lastAdSeen>getSharedPreferences("skip",MODE_PRIVATE).let{it.getInt("guard_tenths",it.getInt("guard_seconds",8)*10).coerceIn(10,100)*100L}) resetSeekGuard()
 lastAdSeen=now
 }
 if(!blocked && rootInActiveWindow?.packageName?.toString() in supported && hit!=null && action=="seek" && getSharedPreferences("skip",MODE_PRIVATE).getBoolean("enabled",false) && System.currentTimeMillis()-lastSeek>2000){
 lastSeek=System.currentTimeMillis()
 seekForward()
 }
 if(rootInActiveWindow?.packageName?.toString() in supported && hit!=null && action!="ignore" && System.currentTimeMillis()-lastHit>15000){
 lastHit=System.currentTimeMillis()
 diag("ocr_hit",hit+" • "+java.text.DateFormat.getTimeInstance().format(java.util.Date()))
 val p=getSharedPreferences("skip",MODE_PRIVATE)
 p.edit().putInt("detected",p.getInt("detected",0)+1).apply()
 try {
 val nm=getSystemService(android.app.NotificationManager::class.java)
 if(Build.VERSION.SDK_INT>=26 && (Build.VERSION.SDK_INT<33 || checkSelfPermission("android.permission.POST_NOTIFICATIONS")==android.content.pm.PackageManager.PERMISSION_GRANTED)){
 nm.createNotificationChannel(android.app.NotificationChannel("ocr_hits_quiet","Обнаружение рекламы (без всплытия)",android.app.NotificationManager.IMPORTANCE_LOW))
 nm.notify(42,android.app.Notification.Builder(this@AdDetector,"ocr_hits_quiet").setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle("TikSkip: реклама обнаружена").setContentText(hit).setAutoCancel(true).build())
 diag("ocr_notice","Отправлено")
 } else diag("ocr_notice","Нет разрешения")
 } catch(e:Exception){diag("ocr_notice",e.message ?: "Ошибка уведомления")}
 }
 }.addOnFailureListener{diag("ocr_error",it.message ?: "OCR error")}.addOnCompleteListener{bitmap.recycle();busy=false}
 }
 })
 }
 handler.postDelayed(this,200)
 }
 }
 override fun onServiceConnected(){audioPrefs.registerOnSharedPreferenceChangeListener(audioListener);diag("ocr_state","Служба подключена");handler.post(tick)}
 override fun onAccessibilityEvent(event:AccessibilityEvent?){
 if(event?.eventType==AccessibilityEvent.TYPE_VIEW_SCROLLED && event.packageName?.toString() in supported && kotlin.math.abs(event.scrollDeltaY)>resources.displayMetrics.heightPixels/2){
 videoEpoch++;lastDuration=0;resetSeekGuard();lastAdSeen=0L;playerRect=null;playerLastSeen=0L;clearMask();audioPrefs.edit().remove("audio_hit_elapsed").apply();logEvent("Вероятная смена ролика")
 }
 if(event?.eventType==AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED){
 val pkg=event.packageName?.toString().orEmpty()
 if(pkg in supported) diag("ocr_last_tiktok",pkg)
 diag("ocr_package",pkg)
 active=pkg in listOf("com.zhiliaoapp.musically","com.ss.android.ugc.trill","com.zhiliaoapp.musically.go","com.ss.android.ugc.aweme")
 }
 }
 override fun onInterrupt(){clearMask();active=false;diag("ocr_state","Служба остановлена")}
 override fun onDestroy(){audioPrefs.unregisterOnSharedPreferenceChangeListener(audioListener);clearMask();handler.removeCallbacks(tick);recognizer.close();super.onDestroy()}
}
