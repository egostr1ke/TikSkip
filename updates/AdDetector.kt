package com.tikskip
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.graphics.Rect
import java.util.concurrent.Executors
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

/** Context-free policy shared by the service and host regression tests. */
internal object AdAuditPolicy {
 private val nonWord = Regex("[^\\p{L}\\p{N}]+")
 private val aliases = mapOf(
  "tastydrop" to setOf("tastydrop","tasty drop"),
  "harrydoter" to setOf("harrydoter","harry doter","гарридотер","гарри дотер"),
  "playerok" to setOf("playerok","player ok")
 )
 private val weakHarry = setOf("harryd0ter","harydoter","harrydotcr","harrydotеr")
 private val weakTasty = setOf("tastydr0p")
 data class Hit(val id: String, val strong: Boolean)
 fun textHit(line: String): Hit? {
  val words = line.lowercase(java.util.Locale.ROOT).replace(nonWord," ").trim().split(' ')
  val terms = words.toSet() + words.zipWithNext { a,b -> "$a $b" }
  val hits = aliases.filterValues { a -> a.any { it in terms } }.keys
  if(hits.size > 1) return null
  hits.singleOrNull()?.let { return Hit(it,true) }
  val h=weakHarry.any{it in terms}; val t=weakTasty.any{it in terms}
  return if(h==t) null else Hit(if(h) "harrydoter" else "tastydrop",false)
 }
 fun nextCapture(now:Long, busy:Boolean, enabled:Boolean, active:Boolean, legacyMasked:Boolean, due:Long) =
  enabled && active && !busy && !legacyMasked && now>=due
 fun seekConfirmed(progress:Float, target:Float, actual:Float, duration:Int?, elapsed:Float, quantum:Float):Boolean{
  if(duration==null || duration<=0 || !actual.isFinite() || actual !in 0f..1f || elapsed !in 0f..2f)return false
  val passive=elapsed*4f/duration // conservative assumption; a device can still exceed it
  val tolerance=maxOf(0.005f,quantum)
  return actual>=target-tolerance && actual<=target+passive+tolerance && actual-progress>passive+tolerance
 }
 fun matchingFrame(firstEpoch:Long, secondEpoch:Long, firstAt:Long, secondAt:Long) =
  firstEpoch==secondEpoch && secondAt-firstAt in 1L..1_350L
}

class AdDetector : AccessibilityService() {
 private val handler=Handler(Looper.getMainLooper())
 private val recognizer=TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
 private val frameWorker = Executors.newSingleThreadExecutor()
 private var active=false
 private var sessionWindow=-1
 private var sessionPackage=""
 private var sessionEnabled=false
 private var stopping=false
 private var nextFrameAt=0L
 private var lastFrameDiagnosticAt=0L
 private var lastTransitionAt=-10_000L
 private var failures=0
 private var weakId:String?=null
 private var weakAt=0L
 private var weakEpoch=-1L
 private var pendingPlayer:Rect?=null
 private var pendingPlayerAt=0L
 private var pendingPlayerEpoch=-1L
 private var legacyMaskShownEpoch=-1L
 private val supported=setOf("com.zhiliaoapp.musically","com.ss.android.ugc.trill","com.zhiliaoapp.musically.go","com.ss.android.ugc.aweme")
 private fun diag(key:String,value:String){if(audioPrefs.getString(key,null)!=value)audioPrefs.edit().putString(key,value).apply()}
 private var busy=false
 private var videoEpoch=0L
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
 private val visualScales=floatArrayOf(0.9f,1f,1.1f)
 private val visualOffsets=floatArrayOf(-0.06f,-0.03f,0f,0.03f,0.06f)
 private fun visualPlayer(bitmap:Bitmap, threshold:Float):Pair<Rect?,Int>{
 val hsv=FloatArray(3)
 var best=0f
 var found:Rect?=null
 val small=Bitmap.createBitmap(19,12,Bitmap.Config.ARGB_8888)
 try {
 val canvas=android.graphics.Canvas(small)
 val target=Rect(0,0,19,12)
 val paint=android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
 val colors=IntArray(228)
 val chars=CharArray(228)
 for(scale in visualScales)for(dy in visualOffsets){
 val w=(bitmap.width*380f/576*scale).toInt()
 val h=(bitmap.width*230f/576*scale).toInt()
 val x=(bitmap.width-w)/2
 val y=(bitmap.height*(225f/1024+dy)-h/2).toInt()
 if(w<=0 || h<=0 || x<0 || y<0 || x+w>bitmap.width || y+h>bitmap.height)continue
 val region=Rect(x,y,x+w,y+h)
 canvas.drawBitmap(bitmap,region,target,paint)
 small.getPixels(colors,0,19,0,0,19,12)
 for(i in chars.indices){
 android.graphics.Color.colorToHSV(colors[i],hsv)
 val hu=hsv[0]/2;val sat=hsv[1]*255;val v=hsv[2]*255
 chars[i]=when{v>165 && sat<65->'W';sat>85 && hu>=80 && hu<135 && v>85->'B';sat>85 && hu>=135 && hu<175 && v>85->'P';sat>90 && hu>=8 && hu<35 && v>100->'Y';else->'.'}
 }
 for(ref in playerTemplates){
 if(ref.length!=228)continue
 var count=0;var hits=0
 for(i in chars.indices)if(ref[i]!='.'){count++;if(chars[i]==ref[i])hits++}
 val score=hits.toFloat()/count.coerceAtLeast(1)
 if(score>best){best=score;found=region}
 }
 }
 return Pair(found.takeIf{best>=threshold},(best*100).toInt())
 } finally {small.recycle()}
 }
 private var mask:android.view.View?=null
 private var maskUntil=0L
 private var maskRect:android.graphics.Rect?=null
 private fun clearMask(){
 mask?.let{try{getSystemService(android.view.WindowManager::class.java).removeViewImmediate(it)}catch(_:Exception){}}
 mask=null;maskRect=null;maskUntil=0L
 }
 private fun showMask(rect:android.graphics.Rect){
 if(Build.VERSION.SDK_INT<34 && legacyMaskShownEpoch==videoEpoch)return
 val until=SystemClock.elapsedRealtime()+audioPrefs.getInt("mask_seconds",3).coerceIn(1,10)*1000L
 if(mask!=null){
  // Keep the installed view and position stable; extend only with fresh evidence.
  if(maskRect?.let{similar(it,rect)}==true)maskUntil=until
  return
 }
 val wm=getSystemService(android.view.WindowManager::class.java)
 val v=android.widget.TextView(this).apply{
 text="tikskip ♡\nРеклама скрыта";textSize=13f;gravity=android.view.Gravity.CENTER
 setTextColor(android.graphics.Color.rgb(255,172,213))
 background=android.graphics.drawable.GradientDrawable().apply{setColor(android.graphics.Color.rgb(25,20,28));cornerRadius=8*resources.displayMetrics.density}
 }
 val p=android.view.WindowManager.LayoutParams(rect.width(),rect.height(),android.view.WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or android.view.WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,android.graphics.PixelFormat.TRANSLUCENT)
 p.gravity=android.view.Gravity.TOP or android.view.Gravity.LEFT
 p.x=rect.left;p.y=rect.top
 try{wm.addView(v,p);mask=v;maskRect=Rect(rect);maskUntil=until
  if(Build.VERSION.SDK_INT<34)legacyMaskShownEpoch=videoEpoch
  diag("ocr_seek","Playerok: маска")
 }catch(e:Exception){diag("ocr_seek",e.message ?: "Ошибка маски")}
 }
 private var audioLatencyStart=0L
 private var lastAudioStamp=Long.MIN_VALUE
 private val audioPrefs by lazy { getSharedPreferences("skip",MODE_PRIVATE) }
 private val audioListener=android.content.SharedPreferences.OnSharedPreferenceChangeListener { _,key ->
 when(key){
  "audio_hit_elapsed" -> handler.post { handleAudioHit() }
  "enabled", "ocr" -> {
   // SharedPreferences listener runs on main in this process.
   sessionEnabled=audioPrefs.getBoolean("enabled",false)
   resetSession(SystemClock.elapsedRealtime())
   handler.removeCallbacks(tick);if(!stopping)handler.post(tick)
  }
  "ad_action_playerok" -> { if(AdDatabase.action(audioPrefs,"playerok")!="mask")clearMask() }
 }
 }
 private fun handleAudioHit(){
  val stamp=audioPrefs.getLong("audio_hit_elapsed",-100000L)
  val age=SystemClock.elapsedRealtime()-stamp
  if(stamp==lastAudioStamp || age !in 0L..1200L || audioPrefs.getLong("audio_hit_epoch",-1L)!=videoEpoch ||
     !audioPrefs.getBoolean("audio_skip",false) || !sessionValid(videoEpoch,sessionWindow))return
  lastAudioStamp=stamp
  val id=audioPrefs.getString("audio_hit_id","").orEmpty()
  if(id=="harrydoter" && AdDatabase.action(audioPrefs,id)=="seek") requestSeek(stamp)
 }
 private fun requestSeek(audioStamp:Long=0L){
  val now=SystemClock.elapsedRealtime()
  if(now-lastAdSeen>audioPrefs.getInt("guard_tenths",audioPrefs.getInt("guard_seconds",8)*10).coerceIn(10,100)*100L) resetSeekGuard()
  lastAdSeen=now
  if(blocked || seekInFlight || (lastSeek!=0L && now-lastSeek<2000L))return
  audioLatencyStart=audioStamp
  try { if(seekForward())lastSeek=now } finally {audioLatencyStart=0L}
 }
 private var seekInFlight=false
 private var seekTransaction=0L
 private val seekClockPattern=Regex("""(?<![\d:])(\d{1,2}:\d{2}(?::\d{2})?)\s*/\s*(\d{1,2}:\d{2}(?::\d{2})?)(?![\d:])""")
 private fun seekDuration(text:String):Int? {
  val match=seekClockPattern.find(text) ?: return null
  fun parse(raw:String):Int? {
   val parts=raw.split(':').map{it.toIntOrNull() ?: return null}
   if(parts.drop(1).any{it !in 0..59} || (parts.size==3 && parts[0]>23))return null
   return parts.fold(0){total,n->total*60+n}
  }
  val current=parse(match.groupValues[1]) ?: return null
  val total=parse(match.groupValues[2]) ?: return null
  return total.takeIf{it>0 && current<=it}
 }
 private data class SeekSlider(
  val node:android.view.accessibility.AccessibilityNodeInfo,
  val bounds:android.graphics.Rect, val viewId:String?,val className:String,
  val min:Float,val max:Float,val current:Float,val rangeType:Int,val duration:Int?
 ){
  val span get()=max-min
  val progress get()=(current-min)/span
 }
 private fun findSeekSlider(root:android.view.accessibility.AccessibilityNodeInfo):SeekSlider? {
  val seekAction=android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id
  val nodes=java.util.ArrayDeque<android.view.accessibility.AccessibilityNodeInfo>()
  nodes.add(root)
  val rootBounds=android.graphics.Rect().also{root.getBoundsInScreen(it)}
  val width=rootBounds.width().coerceAtLeast(1)
  var visited=0
  var best:SeekSlider?=null
  var bestScore=-1
  var ambiguous=false
  while(nodes.isNotEmpty()){
   if(++visited>200)return null
   val node=nodes.removeFirst()
   val range=node.rangeInfo
   val description=node.contentDescription?.toString().orEmpty()
   val viewId=node.viewIdResourceName
   val className=node.className?.toString().orEmpty()
   val label="$description ${viewId.orEmpty()}".lowercase(java.util.Locale.ROOT)
   val playerHint=label.contains("playback") || label.contains("seek") || label.contains("воспроизвед")
   val sliderClass=className=="android.widget.SeekBar"
   val bounds=android.graphics.Rect().also{node.getBoundsInScreen(it)}
   val bottomHalf=bounds.exactCenterY()>=rootBounds.exactCenterY()
   val wide=bounds.height()>0 && bounds.width()>=width*0.35f && bounds.width()>=bounds.height()*3
   val unsafe=label.contains("volume") || label.contains("brightness") || label.contains("громкост") || label.contains("яркост")
   val duration=if(range!=null)seekDuration("$description ${node.text?.toString().orEmpty()}")else null
   if(range!=null && node.isVisibleToUser && node.isEnabled && !unsafe && wide &&
      rootBounds.contains(bounds) && (playerHint || duration!=null || (sliderClass && bottomHalf)) &&
      range.min.isFinite() && range.max.isFinite() && range.current.isFinite() &&
      (range.max-range.min).isFinite() && range.max>range.min &&
      range.current>=range.min && range.current<=range.max && node.actionList.any{it.id==seekAction}){
    val score=(if(playerHint)4 else 0)+(if(duration!=null)2 else 0)+(if(sliderClass)1 else 0)
    if(score>bestScore){
     best=SeekSlider(node,bounds,viewId,className,range.min,range.max,range.current,range.type,duration)
     bestScore=score;ambiguous=false
    }else if(score==bestScore){ambiguous=true}
   }
   for(i in 0 until node.childCount){
    if(nodes.size>=200)return null
    node.getChild(i)?.let{nodes.add(it)}
   }
  }
  return if(ambiguous)null else best
 }
 private fun seekForward():Boolean{
  if(seekInFlight || blocked)return false
  val root=rootInActiveWindow ?: return false
  val epoch=videoEpoch
  val windowId=root.windowId
  if(root.packageName?.toString() !in supported || !sessionValid(epoch,windowId))return false
  val slider=findSeekSlider(root)
  if(slider==null){diag("ocr_seek","Ползунок воспроизведения недоступен или неоднозначен");return false}
  val progress=slider.progress
  if((previousProgress>=0f && progress+0.025f<previousProgress) || seekCount>=5){
   blocked=true;diag("ocr_seek","Защита: повтор или лимит перемоток");return false
  }
  val secondsMode=audioPrefs.getBoolean("seek_by_seconds",false)
  val duration=slider.duration
  if(secondsMode && duration==null){
   diag("ocr_seek","Перемотка в секундах пропущена: неизвестна длительность");return false
  }
  val percent=audioPrefs.getInt("seek_tenths",audioPrefs.getInt("seek_percent",5)*10).coerceIn(10,300)/1000f
  val step=if(secondsMode && duration!=null)audioPrefs.getInt("seek_seconds",5).coerceIn(1,30).toFloat()/duration else percent
  val expected=(progress+step).coerceAtMost(0.98f)
  if(expected<=progress || !sessionValid(epoch,windowId)){
   diag("ocr_seek","Недостаточно места для безопасной перемотки");return false
  }
  val target=(slider.min+slider.span*expected).let{
   if(slider.rangeType==android.view.accessibility.AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_INT)kotlin.math.floor(it)else it
  }
  if(target<=slider.current)return false
  val targetFraction=(target-slider.min)/slider.span
  val args=android.os.Bundle().apply{putFloat(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE,target)}
  val audioStamp=audioLatencyStart
  val requestedAt=android.os.SystemClock.elapsedRealtime()
  val transaction=++seekTransaction
  seekInFlight=true
  fun owns()=seekInFlight && transaction==seekTransaction
  fun verify(){
   handler.postDelayed({
    if(owns()){
     seekInFlight=false
     if(sessionValid(epoch,windowId)){
      val observed=rootInActiveWindow?.takeIf{it.windowId==windowId}?.let(::findSeekSlider)
      val same=observed!=null && observed.bounds==slider.bounds && observed.viewId==slider.viewId &&
       observed.className==slider.className && observed.min==slider.min && observed.max==slider.max &&
       observed.rangeType==slider.rangeType && observed.duration==duration
      val elapsed=(android.os.SystemClock.elapsedRealtime()-requestedAt).coerceAtLeast(0L)/1000f
      // An unknown duration cannot separate playback from an actual discontinuity.
      val quantum=if(slider.rangeType==android.view.accessibility.AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_INT)1f/slider.span else 0f
      val actual=if(same)observed!!.progress else -1f
      val confirmed=AdAuditPolicy.seekConfirmed(progress,targetFraction,actual,duration,elapsed,quantum)
      if(confirmed)audioPrefs.edit().putInt("seek_confirmed",audioPrefs.getInt("seek_confirmed",0)+1).apply()
      val message=if(confirmed)"Позиция достигнута (оценка)" else "Перемотка не подтверждена"
      diag("ocr_seek",message);logEvent(message)
     }
    }
   },250)
  }
  fun accepted(){
   seekCount++;previousProgress=progress
   if(audioStamp>0L)diag("audio_latency",(android.os.SystemClock.elapsedRealtime()-audioStamp).toString()+" мс до принятия команды")
  }
  val action=android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id
  val semantic=try{slider.node.performAction(action,args)}catch(_:RuntimeException){
   seekInFlight=false;diag("ocr_seek","Ответ на команду перемотки недоступен");return false
  }
  if(semantic){
   accepted();diag("ocr_seek","Команда принята; проверка позиции");verify();return true
  }
  // An accepted but unverified semantic command never produces a second gesture.
  val fallback=rootInActiveWindow?.takeIf{it.windowId==windowId}?.let(::findSeekSlider)
  if(fallback==null || fallback.bounds!=slider.bounds || fallback.viewId!=slider.viewId ||
     fallback.className!=slider.className || fallback.rangeType!=slider.rangeType ||
     fallback.min!=slider.min || fallback.max!=slider.max || fallback.duration!=slider.duration ||
     kotlin.math.abs(fallback.progress-progress)>0.01f ||
     slider.duration==null){
   seekInFlight=false;diag("ocr_seek","Ползунок изменился или недостаточно данных для жеста");return false
  }
  val bounds=slider.bounds
  val start=bounds.left+bounds.width()*progress.coerceIn(0.01f,0.98f)
  val end=bounds.left+bounds.width()*targetFraction
  if(end-start<3f || !sessionValid(epoch,windowId)){
   seekInFlight=false;diag("ocr_seek","Безопасный жест недоступен");return false
  }
  val path=android.graphics.Path().apply{moveTo(start,bounds.exactCenterY());lineTo(end,bounds.exactCenterY())}
  val gesture=android.accessibilityservice.GestureDescription.Builder()
   .addStroke(android.accessibilityservice.GestureDescription.StrokeDescription(path,0,150)).build()
  val ok=try{dispatchGesture(gesture,object:GestureResultCallback(){
   override fun onCompleted(g:android.accessibilityservice.GestureDescription?){
    if(!owns())return
    if(!sessionValid(epoch,windowId)){seekInFlight=false;return}
    audioPrefs.edit().putInt("seek_gestures",audioPrefs.getInt("seek_gestures",0)+1).apply()
    diag("ocr_seek","Жест выполнен; проверка позиции");verify()
   }
   override fun onCancelled(g:android.accessibilityservice.GestureDescription?){
    if(!owns())return
    seekInFlight=false
    if(sessionValid(epoch,windowId))diag("ocr_seek","Жест отменён")
   }
  },null)}catch(_:RuntimeException){false}
  if(ok){
   accepted()
   handler.postDelayed({
    if(owns()){
     seekInFlight=false
     if(sessionValid(epoch,windowId))diag("ocr_seek","Ответ на жест не получен")
    }
   },1500)
   return true
  }
  seekInFlight=false;diag("ocr_seek","Жест отклонён");return false
 }
 private fun similar(a:Rect,b:Rect):Boolean{
  val intersection=Rect(a)
  if(!intersection.intersect(b))return false
  val i=intersection.width().toDouble()*intersection.height()
  return i/(a.width().toDouble()*a.height()+b.width().toDouble()*b.height()-i)>=0.55
 }
 private fun resetSession(now:Long){
  videoEpoch++
  resetSeekGuard();lastAdSeen=0L;lastSeek=0L
  seekInFlight=false;seekTransaction++;lastAudioStamp=Long.MIN_VALUE
  weakId=null;pendingPlayer=null;clearMask()
  lastTransitionAt=now
  audioPrefs.edit().putLong("audio_session_epoch",videoEpoch)
   .putBoolean("audio_session_active",active && sessionEnabled && !stopping)
   .putString("audio_session_package",sessionPackage)
   .remove("audio_hit_elapsed").apply()
 }
 private fun observe(pkg:String,window:Int,enabled:Boolean,now:Long){
  val inApp=pkg in supported && window>=0
  if(active!=inApp || sessionWindow!=window || sessionPackage!=pkg || sessionEnabled!=enabled){
   active=inApp;sessionWindow=window;sessionPackage=pkg;sessionEnabled=enabled
   resetSession(now)
  }
 }
 private fun sessionValid(epoch:Long,windowId:Int):Boolean{
  if(stopping || !active || videoEpoch!=epoch || sessionWindow!=windowId ||
     !audioPrefs.getBoolean("enabled",false))return false
  val root=rootInActiveWindow ?: return false
  return root.windowId==windowId && root.packageName?.toString()==sessionPackage
 }
 private fun capture(root:android.view.accessibility.AccessibilityNodeInfo,now:Long){
  val frameEpoch=videoEpoch
  val windowId=root.windowId
  val windowCapture=Build.VERSION.SDK_INT>=34
  val region=Rect().also { r ->
   if(windowCapture) {
    val window=root.window
    if(window!=null)window.getBoundsInScreen(r) else root.getBoundsInScreen(r)
   }
  }
  val wantsVisual=AdDatabase.action(audioPrefs,"playerok")!="ignore"
  val threshold=audioPrefs.getInt("visual_threshold",68).coerceIn(55,90)/100f
  val refreshMask=mask!=null
  busy=true
  // 400 ms in a burst, slower steady-state polling; try again no sooner than the platform floor.
  nextFrameAt=now+if(now-lastTransitionAt<2_000L || refreshMask)400L else 700L
  val callback=object:TakeScreenshotCallback{
   override fun onFailure(errorCode:Int){
    busy=false;failures=(failures+1).coerceAtMost(4)
    nextFrameAt=maxOf(nextFrameAt,SystemClock.elapsedRealtime()+400L*failures)
    diag("ocr_error","Screenshot error: $errorCode")
   }
   override fun onSuccess(result:ScreenshotResult){
    val buffer=result.hardwareBuffer
    if(!sessionValid(frameEpoch,windowId) || !audioPrefs.getBoolean("ocr",false)){
     buffer.close();busy=false;return
    }
    try{frameWorker.execute{
      val wrapped=try {Bitmap.wrapHardwareBuffer(buffer,result.colorSpace)} catch(_:Exception){null} finally {buffer.close()}
      val bitmap=try {wrapped?.copy(Bitmap.Config.ARGB_8888,false)} catch(_:Exception){null} finally {wrapped?.recycle()}
      if(bitmap==null){handler.post{busy=false};return@execute}
      val visual=try {if(wantsVisual)visualPlayer(bitmap,threshold) else Pair(null,0)}
        catch(_:Exception){Pair(null,0)}
      handler.post{
       if(!sessionValid(frameEpoch,windowId) || !audioPrefs.getBoolean("ocr",false)){
        bitmap.recycle();busy=false;return@post
       }
       failures=0
       val t=SystemClock.elapsedRealtime()
       if(t-lastFrameDiagnosticAt>=2000L){
        lastFrameDiagnosticAt=t
        diag("ocr_frame",java.text.DateFormat.getTimeInstance().format(java.util.Date()))
        if(wantsVisual)diag("player_visual","${visual.second}%")
       }
       val visualRect=visual.first
       val visualConfirmed=visualRect!=null && confirmVisual(visualRect,frameEpoch,t)
       if(visualConfirmed && visualRect!=null)applyPlayerMask(visualRect,bitmap,region,windowCapture,"Визуальный детектор")
       try {
        recognizer.process(InputImage.fromBitmap(bitmap,0)).addOnSuccessListener { result ->
         if(sessionValid(frameEpoch,windowId) && audioPrefs.getBoolean("ocr",false)){
          diag("ocr_error","Нет")
          processEvidence(result,bitmap,visualConfirmed,region,windowCapture,frameEpoch)
         }
        }.addOnFailureListener{ if(!stopping)diag("ocr_error",it.message ?: "OCR error") }
         .addOnCompleteListener{bitmap.recycle();busy=false}
       } catch(e:Exception){bitmap.recycle();busy=false;diag("ocr_error",e.message ?: "OCR error")}
      }
    }}catch(_:java.util.concurrent.RejectedExecutionException){buffer.close();busy=false}
   }
  }
  try{
   if(windowCapture && Build.VERSION.SDK_INT>=34)takeScreenshotOfWindow(windowId,mainExecutor,callback)
   else takeScreenshot(Display.DEFAULT_DISPLAY,mainExecutor,callback)
  }catch(e:Exception){busy=false;nextFrameAt=maxOf(nextFrameAt,now+900L);diag("ocr_error",e.message ?: "Screenshot error")}
 }
 private fun confirmVisual(rect:Rect,epoch:Long,now:Long):Boolean{
  val confirmed=AdAuditPolicy.matchingFrame(pendingPlayerEpoch,epoch,pendingPlayerAt,now) &&
   pendingPlayer?.let{similar(it,rect)}==true
  pendingPlayer=rect;pendingPlayerAt=now;pendingPlayerEpoch=epoch
  return confirmed
 }
 private fun applyPlayerMask(box:Rect,bitmap:Bitmap,region:Rect,windowCapture:Boolean,source:String){
  if(AdDatabase.action(audioPrefs,"playerok")!="mask")return
  // If reported window and screenshot dimensions differ, do not draw in guessed coordinates.
  if(windowCapture && (region.width()!=bitmap.width || region.height()!=bitmap.height))return
  val displayRect=Rect(box)
  if(windowCapture)displayRect.offset(region.left,region.top)
  if(displayRect.width()>0 && displayRect.height()>0){showMask(displayRect);diag("player_source",source)}
 }
 private fun processEvidence(result:com.google.mlkit.vision.text.Text,bitmap:Bitmap,
                             visualConfirmed:Boolean,region:Rect,windowCapture:Boolean,epoch:Long){
  val now=SystemClock.elapsedRealtime()
  val lines=result.textBlocks.flatMap{it.lines}.filter{
   val b=it.boundingBox
   b!=null && b.top>=bitmap.height*0.16f && b.bottom<=bitmap.height*0.90f
  }
  val hits=lines.mapNotNull{line->AdAuditPolicy.textHit(line.text)?.let{Pair(it,line.boundingBox)}}
   .filter{AdDatabase.action(audioPrefs,it.first.id)!="ignore"}
  val exactPlayer=hits.firstOrNull{it.first.strong && it.first.id=="playerok"}
  if(!visualConfirmed)exactPlayer?.second?.let{b->
   val px=maxOf((12*resources.displayMetrics.density).toInt(),b.width()/3)
   val py=maxOf((12*resources.displayMetrics.density).toInt(),b.height()/2)
   val box=Rect((b.left-px).coerceAtLeast(0),(b.top-py).coerceAtLeast(0),(b.right+px).coerceAtMost(bitmap.width),(b.bottom+py).coerceAtMost(bitmap.height))
   applyPlayerMask(box,bitmap,region,windowCapture,"OCR")
  }
  val playerConfirmed=visualConfirmed || exactPlayer!=null
  val strong=hits.filter{it.first.strong}.map{it.first.id}.toSet()
  val weak=hits.filter{!it.first.strong}.map{it.first.id}.toSet().singleOrNull()
  val weakConfirmed=weak!=null && weakId==weak && AdAuditPolicy.matchingFrame(weakEpoch,epoch,weakAt,now)
  if(weak!=null){weakId=weak;weakEpoch=epoch;weakAt=now}
  val evidence=strong + listOfNotNull(weak.takeIf{weakConfirmed},"playerok".takeIf{playerConfirmed})
  val seekHit=evidence.singleOrNull()
  if(seekHit!=null && AdDatabase.action(audioPrefs,seekHit)=="seek")requestSeek()
  val notifyHit=evidence.singleOrNull()
  if(notifyHit!=null && (lastHit==0L || now-lastHit>15_000L)){
   lastHit=now
   diag("ocr_hit",notifyHit+" • "+java.text.DateFormat.getTimeInstance().format(java.util.Date()))
   audioPrefs.edit().putInt("detected",audioPrefs.getInt("detected",0)+1).apply()
   try {
    val nm=getSystemService(android.app.NotificationManager::class.java)
    if(Build.VERSION.SDK_INT>=26 && (Build.VERSION.SDK_INT<33 || checkSelfPermission("android.permission.POST_NOTIFICATIONS")==android.content.pm.PackageManager.PERMISSION_GRANTED)){
     nm.createNotificationChannel(android.app.NotificationChannel("ocr_hits_quiet","Обнаружение рекламы (без всплытия)",android.app.NotificationManager.IMPORTANCE_LOW))
     nm.notify(42,android.app.Notification.Builder(this,"ocr_hits_quiet").setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle("TikSkip: реклама обнаружена").setContentText(notifyHit).setAutoCancel(true).build())
     diag("ocr_notice","Отправлено")
    }else diag("ocr_notice","Нет разрешения")
   }catch(e:Exception){diag("ocr_notice",e.message ?: "Ошибка уведомления")}
  }
 }
 private val tick=object:Runnable {
  override fun run(){
   if(stopping)return
   val now=SystemClock.elapsedRealtime()
   val root=rootInActiveWindow
   val enabled=audioPrefs.getBoolean("enabled",false)
   observe(root?.packageName?.toString().orEmpty(),root?.windowId ?: -1,enabled,now)
   val ocr=audioPrefs.getBoolean("ocr",false)
   if(mask!=null && (now>=maskUntil || !active || !enabled || !ocr || AdDatabase.action(audioPrefs,"playerok")!="mask"))clearMask()
   diag("ocr_package",sessionPackage)
   diag("ocr_state",if(active && enabled) "TikTok активен" else "Ожидание TikTok")
   if(root!=null && Build.VERSION.SDK_INT>=30 && AdAuditPolicy.nextCapture(now,busy,enabled && ocr,active,Build.VERSION.SDK_INT<34 && mask!=null,nextFrameAt))capture(root,now)
   handler.postDelayed(this,if(active && enabled) 200 else 600)
  }
 }
 override fun onServiceConnected(){
  stopping=false
  videoEpoch=audioPrefs.getLong("audio_session_epoch",0L)
  resetSession(SystemClock.elapsedRealtime())
  audioPrefs.registerOnSharedPreferenceChangeListener(audioListener)
  diag("ocr_state","Служба подключена")
  handler.removeCallbacks(tick)
  handler.post(tick)
 }
 override fun onAccessibilityEvent(event:AccessibilityEvent?){
  event ?: return
  val now=SystemClock.elapsedRealtime()
  val pkg=event.packageName?.toString().orEmpty()
  if(event.eventType==AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED){
   if(pkg in supported)diag("ocr_last_tiktok",pkg)
   val root=rootInActiveWindow
   // Some overlay events are delivered as window-state changes; use the actual active root.
   observe(root?.packageName?.toString().orEmpty(),root?.windowId ?: -1,audioPrefs.getBoolean("enabled",false),now)
   handler.removeCallbacks(tick);handler.post(tick)
  }
  if(Build.VERSION.SDK_INT>=28 && event.eventType==AccessibilityEvent.TYPE_VIEW_SCROLLED && active && pkg==sessionPackage &&
     event.windowId==sessionWindow && kotlin.math.abs(event.scrollDeltaY.toLong())>resources.displayMetrics.heightPixels/2){
   resetSession(now)
   logEvent("Вероятная смена ролика")
  }
 }
 override fun onConfigurationChanged(newConfig:android.content.res.Configuration){
  super.onConfigurationChanged(newConfig)
  resetSession(SystemClock.elapsedRealtime())
 }
 override fun onInterrupt(){active=false;sessionWindow=-1;resetSession(SystemClock.elapsedRealtime());diag("ocr_state","Служба остановлена")}
 override fun onDestroy(){
  stopping=true;active=false;sessionWindow=-1;resetSession(SystemClock.elapsedRealtime())
  audioPrefs.unregisterOnSharedPreferenceChangeListener(audioListener)
  handler.removeCallbacks(tick);frameWorker.shutdown();recognizer.close();super.onDestroy()
 }
}
