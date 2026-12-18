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
 fun stackedHit(first:String,second:String,spatiallyAdjacent:Boolean):Hit?{
  if(!spatiallyAdjacent)return null
  val a=first.lowercase(java.util.Locale.ROOT).replace(nonWord," ").trim()
  val b=second.lowercase(java.util.Locale.ROOT).replace(nonWord," ").trim()
  return when(a to b){
   ("harry" to "doter"),("гарри" to "дотер")->Hit("harrydoter",false)
   ("tasty" to "drop")->Hit("tastydrop",false)
   else -> null
  }
 }
 fun nextCapture(now:Long, busy:Boolean, enabled:Boolean, active:Boolean, legacyMasked:Boolean, due:Long) =
  enabled && active && !busy && !legacyMasked && now>=due
 /** Seconds mode never reads or falls back to the saved percentage. */
 fun seekStep(secondsMode:Boolean,seconds:Int,duration:Int?,percentTenths:Int):Float? =
  if(!secondsMode)percentTenths.coerceIn(10,300)/1000f
  else duration?.takeIf{it>0}?.let{seconds.coerceIn(1,30).toFloat()/it}
 data class PlaybackClock(val current:Int,val duration:Int)
 private val clockPattern=Regex("""(?<![\d:])(\d{1,2}:\d{2}(?::\d{2})?)\s*/\s*(\d{1,2}:\d{2}(?::\d{2})?)(?![\d:])""")
 fun clocks(text:String):List<PlaybackClock> = clockPattern.findAll(text).mapNotNull{ match ->
  fun parse(raw:String):Int?{
   val pieces=raw.split(':').map{it.toIntOrNull() ?: return null}
   if(pieces.drop(1).any{it !in 0..59} || (pieces.size==3 && pieces[0]>23))return null
   return pieces.fold(0){total,n->total*60+n}
  }
  val current=parse(match.groupValues[1]) ?: return@mapNotNull null
  val total=parse(match.groupValues[2]) ?: return@mapNotNull null
  if(total<=0 || current>total)null else PlaybackClock(current,total)
 }.distinct().toList()
 fun trustedDuration(clocks:List<PlaybackClock>,progress:Float,quantum:Float):Int? {
  val clock=clocks.distinct().singleOrNull() ?: return null
  if(!progress.isFinite() || progress !in 0f..1f || !quantum.isFinite() || quantum<0f || clock.duration<=0 ||
   clock.current !in 0..clock.duration)return null
  val tolerance=(1.25f+clock.duration*quantum/2f).coerceAtMost(3f)
  return clock.duration.takeIf{kotlin.math.abs(clock.current - progress*it)<=tolerance}
 }
 fun seekTargetFraction(progress:Float,step:Float,secondsMode:Boolean):Float? {
  if(!progress.isFinite() || progress !in 0f..1f || !step.isFinite() || step<=0f)return null
  val target=progress+step
  if(secondsMode && target>0.98001f)return null
  return target.coerceAtMost(.98f).takeIf{it>progress}
 }
 fun seekEvidence(ids:Set<String>,actions:Map<String,String>,playerShape:Boolean):Set<String> =
  ids.filterTo(mutableSetOf()){actions[it]=="seek" && (it!="playerok" || playerShape)}
 fun confidentPromo(line:String,nearbyPromo:Boolean):Boolean {
  val hit=textHit(line) ?: return false
  if(!hit.strong)return false
  val normalized=line.lowercase(java.util.Locale.ROOT).replace(nonWord," ").trim()
  return normalized in aliases[hit.id].orEmpty() || nearbyPromo || promoCue(normalized)
 }
 fun promoCue(text:String):Boolean {
  val t=text.lowercase(java.util.Locale.ROOT).replace(nonWord," ").trim()
  return listOf(" промокод "," promo code "," юзай код "," используй код "," use code ").any{it in " $t "}
 }
 class SeekOccurrence {
  var accepted=false
   private set
  private var lastAttempt:Long?=null
  private var absentFrom:Long?=null
  private var lastNegative:Long?=null
  fun seen(){absentFrom=null;lastNegative=null}
  fun absent(at:Long,guard:Long){
   val previous=lastNegative
   if(previous==null || at-previous !in 1L..1_350L)absentFrom=at
   val start=absentFrom ?: at
   if(at-start>=guard){accepted=false;lastAttempt=null}
   lastNegative=at
  }
  fun mayTry(at:Long):Boolean=!accepted && (lastAttempt?.let{at-it>=800L} ?: true)
  fun attempted(at:Long){lastAttempt=at}
  fun handled(){accepted=true}
 }
 fun seekGestureAllowed(semanticAccepted:Boolean, sameTrack:Boolean, drift:Float):Boolean =
  !semanticAccepted && sameTrack && drift.isFinite() && kotlin.math.abs(drift)<=0.01f
 data class Box(val left:Int,val top:Int,val right:Int,val bottom:Int) {
  val width get()=right-left
  val height get()=bottom-top
 }
 fun mapBox(box:Box, width:Int,height:Int,dest:Box):Box? {
  if(width<=0 || height<=0 || dest.width<=0 || dest.height<=0 || box.width<=0 || box.height<=0)return null
  val sx=dest.width.toDouble()/width
  val sy=dest.height.toDouble()/height
  if(kotlin.math.abs(sx/sy-1.0)>0.08)return null
  return Box(
   dest.left+kotlin.math.floor(box.left.coerceIn(0,width)*sx).toInt(),
   dest.top+kotlin.math.floor(box.top.coerceIn(0,height)*sy).toInt(),
   dest.left+kotlin.math.ceil(box.right.coerceIn(0,width)*sx).toInt(),
   dest.top+kotlin.math.ceil(box.bottom.coerceIn(0,height)*sy).toInt()
  ).takeIf{it.width>0 && it.height>0}
 }
 /** Bounded local fit; never used to acquire a banner on its own. */
 fun playerRefinements(b:Box):List<Box> {
  fun at(dx:Float,dy:Float,sx:Float,sy:Float):Box {
   val w=(b.width*sx).toInt(); val h=(b.height*sy).toInt()
   val x=(b.left+b.width*(dx-(sx-1f)/2f)).toInt()
   val y=(b.top+b.height*(dy-(sy-1f)/2f)).toInt()
   return Box(x,y,x+w,y+h)
  }
  val out=mutableListOf<Box>()
  for(dx in listOf(-.04f,0f,.04f))for(dy in listOf(-.045f,0f,.045f))
   if(dx!=0f || dy!=0f)out.add(at(dx,dy,1f,1f))
  for(s in listOf(.92f to 1f,1.08f to 1f,1f to .90f,1f to 1.10f,.93f to .91f,1.07f to 1.09f))
   out.add(at(0f,0f,s.first,s.second))
  return out
 }
 fun playerEdgeBand(counts:IntArray,minSum:Int):IntRange? {
  if(counts.size<5)return null
  fun support(at:Int)=counts[at-1]+counts[at]+counts[at+1]
  val mid=counts.size/2
  if(support(mid)<minSum)return null
  var lo=mid;var hi=mid
  while(lo>1 && support(lo-1)>=minSum)lo--
  while(hi<counts.size-2 && support(hi+1)>=minSum)hi++
  return lo..hi
 }
 fun playerMaskBounds(fit:Box,edges:Box?,bounds:Box):Box {
  val w=fit.width
  val h=fit.height
  val px=maxOf(1,w/48); val py=maxOf(1,h/24)
  val basic=Box(fit.left-px,fit.top-py,fit.right+px,fit.bottom+py)
  val usable=edges?.takeIf{it.width>=w*.62f && it.height>=h*.54f &&
   it.width<=w*1.14f && it.height<=h*1.18f &&
   kotlin.math.abs(it.left+it.right-fit.left-fit.right)<=w*.24f &&
   kotlin.math.abs(it.top+it.bottom-fit.top-fit.bottom)<=h*.32f}
  val candidate=if(usable==null)basic else {
   val trimX=(w*.10f).toInt();val extendX=(w*.06f).toInt()
   val trimY=(h*.10f).toInt();val extendY=(h*.06f).toInt()
   val sides=(w*.075f).toInt();val top=(h*.16f).toInt();val bottom=(h*.08f).toInt()
   Box(
    (usable.left-sides).coerceIn(basic.left-extendX,basic.left+trimX),
    (usable.top-top).coerceIn(basic.top-extendY,basic.top+trimY),
    (usable.right+sides).coerceIn(basic.right-trimX,basic.right+extendX),
    (usable.bottom+bottom).coerceIn(basic.bottom-trimY,basic.bottom+extendY)
   )
  }
  return Box(candidate.left.coerceIn(bounds.left,bounds.right),candidate.top.coerceIn(bounds.top,bounds.bottom),
    candidate.right.coerceIn(bounds.left,bounds.right),candidate.bottom.coerceIn(bounds.top,bounds.bottom))
 }
 fun playerGeometryConsistent(a:Box,b:Box):Boolean {
  val w=maxOf(a.width,b.width);val h=maxOf(a.height,b.height)
  if(w<=0 || h<=0 || minOf(a.width,b.width)<=0 || minOf(a.height,b.height)<=0)return false
  return kotlin.math.abs(a.left-b.left)<=w*.10f && kotlin.math.abs(a.right-b.right)<=w*.10f &&
    kotlin.math.abs(a.top-b.top)<=h*.12f && kotlin.math.abs(a.bottom-b.bottom)<=h*.12f
 }
 fun blendPlayerGeometry(a:Box,b:Box)=Box(
  (a.left+b.left)/2,(a.top+b.top)/2,(a.right+b.right+1)/2,(a.bottom+b.bottom+1)/2)
 private fun placeMask(width:Int,height:Int,cx:Int,cy:Int,bounds:Box):Box?{
  if(width<=0 || height<=0 || width>bounds.width || height>bounds.height)return null
  val x=(cx-width/2).coerceIn(bounds.left,bounds.right-width)
  val y=(cy-height/2).coerceIn(bounds.top,bounds.bottom-height)
  return Box(x,y,x+width,y+height)
 }
 fun initialPlayerLock(fit:Box,bounds:Box):Box? {
  if(fit.width<=0 || fit.height<=0 || bounds.width<=0 || bounds.height<=0)return null
  val w=(fit.width+maxOf(2,fit.width/12)).coerceAtMost(bounds.width)
  val h=(fit.height+maxOf(2,fit.height/8)).coerceAtMost(bounds.height)
  return placeMask(w,h,(fit.left+fit.right)/2,(fit.top+fit.bottom)/2,bounds)
 }
 fun translatePlayerLock(original:Box,candidate:Box,bounds:Box):Box?{
  if(candidate.width<=0 || candidate.height<=0)return null
  val cx=(candidate.left+candidate.right)/2
  val cy=(candidate.top+candidate.bottom)/2
  val ox=(original.left+original.right)/2
  val oy=(original.top+original.bottom)/2
  val moveX=kotlin.math.abs(cx-ox)>maxOf(2,original.width/12)
  val moveY=kotlin.math.abs(cy-oy)>maxOf(2,original.height/10)
  if(!moveX && !moveY)return original
  return placeMask(original.width,original.height,if(moveX)cx else ox,if(moveY)cy else oy,bounds)
 }
 fun reusePlayerLock(previous:Box,candidate:Box,bounds:Box,age:Long):Box? {
  if(age !in 0L..12_000L || candidate.width<=0 || candidate.height<=0 ||
   kotlin.math.abs(previous.left+previous.right-candidate.left-candidate.right)>previous.width*.40f ||
   kotlin.math.abs(previous.top+previous.bottom-candidate.top-candidate.bottom)>previous.height*.48f)return null
  return translatePlayerLock(previous,candidate,bounds)
 }
 enum class MaskChange { ADD, KEEP, REPLACE, IGNORE }
 fun maskChange(existing:Boolean, oldVisual:Boolean, newVisual:Boolean, overlapping:Boolean, moved:Boolean):MaskChange =
  when{
   !existing -> MaskChange.ADD
   oldVisual && !newVisual -> if(overlapping) MaskChange.KEEP else MaskChange.IGNORE
   !oldVisual && newVisual -> MaskChange.REPLACE
   overlapping && moved && newVisual -> MaskChange.REPLACE
   overlapping -> MaskChange.KEEP
   else -> MaskChange.IGNORE
  }
 fun playerAcquire(score:Int,previous:Int,threshold:Int,sameGeometry:Boolean):Boolean =
  sameGeometry && minOf(score,previous)>=threshold-5 &&
   (maxOf(score,previous)>=threshold || minOf(score,previous)>=threshold-2)
 fun captureGap(playerVisual:Boolean, recentTransition:Boolean, masked:Boolean):Long =
  if(playerVisual || recentTransition || masked) 400L else 550L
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
 private var pendingPlayerScore=0
 private var pendingPlayerEpoch=-1L
 private var forceDisplayCapture=false
 private val supported=setOf("com.zhiliaoapp.musically","com.ss.android.ugc.trill","com.zhiliaoapp.musically.go","com.ss.android.ugc.aweme")
 private fun diag(key:String,value:String){if(audioPrefs.getString(key,null)!=value)audioPrefs.edit().putString(key,value).apply()}
 private var busy=false
 private var videoEpoch=0L
 private fun logEvent(message:String){
 val old=audioPrefs.getString("event_log","").orEmpty()
 diag("event_log",(java.text.DateFormat.getTimeInstance().format(java.util.Date())+" "+message+"\n"+old).take(3500))
 }
 private val lastNotices=mutableMapOf<String,Long>()
 private val seekOccurrences=mutableMapOf<String,AdAuditPolicy.SeekOccurrence>()
 private var lastOcrAt=-1L
 private var recentOcrSeeks=emptySet<String>()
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
 private data class VisualResult(val box:Rect?,val score:Int,val near:Rect?,val nearScore:Int,
  val maskBox:Rect?=null,val nearMaskBox:Rect?=null)
 private fun Rect.asBox()=AdAuditPolicy.Box(left,top,right,bottom)
 private fun AdAuditPolicy.Box.asRect()=Rect(left,top,right,bottom)
 private fun visualPlayer(bitmap:Bitmap,threshold:Float,previous:Rect?):VisualResult{
  val hsv=FloatArray(3)
  var best=0f
  var found:Rect?=null
  var nearBest=0f
  var near:Rect?=null
  // Sample a 4×4 grid in each cell before HSV classification. This reduces pixel-phase
  // instability on the thin lettering and outlines when TikTok rescales the same asset.
  val sample=4
  val gridW=19*sample
  val gridH=12*sample
  val small=Bitmap.createBitmap(gridW,gridH,Bitmap.Config.ARGB_8888)
  try {
   val canvas=android.graphics.Canvas(small)
   val target=Rect(0,0,gridW,gridH)
   val paint=android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
   val colors=IntArray(gridW*gridH)
   val chars=CharArray(228)
   val scores=mutableMapOf<Rect,Float>()
   fun evaluate(region:Rect):Float {
    if(region.width()<=0 || region.height()<=0 || region.left<0 || region.top<0 ||
      region.right>bitmap.width || region.bottom>bitmap.height)return -1f
    scores[region]?.let{return it}
    canvas.drawBitmap(bitmap,region,target,paint)
    small.getPixels(colors,0,gridW,0,0,gridW,gridH)
    for(i in chars.indices){
     val x=i%19*sample;val y=i/19*sample
     var r=0;var g=0;var b=0
     for(dy in 0 until sample)for(dx in 0 until sample){
      val c=colors[(y+dy)*gridW+x+dx]
      r+=(c ushr 16) and 255;g+=(c ushr 8) and 255;b+=c and 255
     }
     val n=sample*sample
     android.graphics.Color.RGBToHSV((r+n/2)/n,(g+n/2)/n,(b+n/2)/n,hsv)
     val hu=hsv[0]/2;val sat=hsv[1]*255;val v=hsv[2]*255
     chars[i]=when{v>165 && sat<65->'W';sat>85 && hu>=80 && hu<135 && v>85->'B';sat>85 && hu>=135 && hu<175 && v>85->'P';sat>90 && hu>=8 && hu<35 && v>100->'Y';else->'.'}
    }
    var top=0f
    for(ref in playerTemplates){
     if(ref.length!=228)continue
     var count=0;var hits=0
     for(i in chars.indices)if(ref[i]!='.'){count++;if(chars[i]==ref[i])hits++}
     top=maxOf(top,hits.toFloat()/count.coerceAtLeast(1))
    }
    scores[region]=top
    return top
   }
   fun candidate(region:Rect){
    val score=evaluate(region)
    if(score>best){best=score;found=region}
    if(previous!=null && score>nearBest && similar(previous,region)){nearBest=score;near=region}
   }
   fun fitMask(anchor:Rect?,confidence:Float):Rect? {
    if(anchor==null || confidence<threshold-.10f)return null
    var fit:Rect=anchor
    var peak=confidence
    for(option in AdAuditPolicy.playerRefinements(anchor.asBox())){
     val r=option.asRect()
     val score=evaluate(r)
     if(score>peak){fit=r;peak=score}
    }
    if(peak<confidence+.025f)fit=anchor
    // A compact edge scan uses the colored artwork, not the matching crop itself.
    val width=fit.width();val height=fit.height()
    val loc=Rect(maxOf(0,fit.left-(width*.07f).toInt()),maxOf(0,fit.top-(height*.09f).toInt()),
     minOf(bitmap.width,fit.right+(width*.07f).toInt()),minOf(bitmap.height,fit.bottom+(height*.09f).toInt()))
    canvas.drawBitmap(bitmap,loc,target,paint)
    small.getPixels(colors,0,gridW,0,0,gridW,gridH)
    val rows=IntArray(gridH);val columns=IntArray(gridW)
    for(y in 0 until gridH)for(x in 0 until gridW){
     android.graphics.Color.colorToHSV(colors[y*gridW+x],hsv)
     if(hsv[0] in 156f..348f && hsv[1]>=93f/255 && hsv[2]>=68f/255){rows[y]++;columns[x]++}
    }
    val cols=AdAuditPolicy.playerEdgeBand(columns,5);val ys=AdAuditPolicy.playerEdgeBand(rows,7)
    val edges=if(cols!=null && ys!=null)AdAuditPolicy.Box(
     loc.left+cols.first*loc.width()/gridW,
     loc.top+ys.first*loc.height()/gridH,
     loc.left+((cols.last+1)*loc.width()+gridW-1)/gridW,
     loc.top+((ys.last+1)*loc.height()+gridH-1)/gridH
    )else null
    return AdAuditPolicy.playerMaskBounds(fit.asBox(),edges,AdAuditPolicy.Box(0,0,bitmap.width,bitmap.height)).asRect()
   }
   fun at(scale:Float,cx:Float,cy:Float){
    val w=(bitmap.width*380f/576*scale).toInt()
    val h=(bitmap.width*230f/576*scale).toInt()
    val x=(bitmap.width*cx-w/2f).toInt()
    val y=(bitmap.height*cy-h/2f).toInt()
    candidate(Rect(x,y,x+w,y+h))
   }
   previous?.let(::candidate)
   for(scale in visualScales)for(dy in visualOffsets)at(scale,0.5f,225f/1024+dy)
   // Real screen recordings place the artwork higher than the raw clip, and can be narrower.
   if(best<threshold || (previous!=null && nearBest<threshold-0.10f)){
    for(cx in floatArrayOf(0.5f,0.45f,0.55f))
     for(scale in floatArrayOf(0.8f,0.9f,1f,1.1f))
      for(cy in floatArrayOf(0.14f,0.165f,0.19f,0.215f,0.24f,0.265f))at(scale,cx,cy)
   }
   val bestMask=fitMask(found,best)
   val nearMask=if(near==found)bestMask else fitMask(near,nearBest)
   return VisualResult(found,kotlin.math.round(best*100).toInt(),near,kotlin.math.round(nearBest*100).toInt(),bestMask,nearMask)
  } finally {small.recycle()}
 }
 private var mask:android.view.View?=null
 private var maskUntil=0L
 private var maskRect:Rect?=null
 private var maskIsVisual=false
 private var pendingMaskBounds:Rect?=null
 private var pendingMaskAt=0L
 private var pendingMaskFrames=0
 private var latestGeometryStable=false
 private var rememberedMaskSize:Rect?=null
 private var rememberedMaskAt=0L
 private fun clearMask(rememberSize:Boolean=false){
  mask?.let{try{getSystemService(android.view.WindowManager::class.java).removeViewImmediate(it)}catch(_:Exception){}}
  mask=null;maskRect=null;maskUntil=0L;maskIsVisual=false;pendingMaskBounds=null;pendingMaskFrames=0
  if(!rememberSize){rememberedMaskSize=null;rememberedMaskAt=0L}
 }
 private fun showMask(rect:Rect,visual:Boolean):Boolean{
  val old=maskRect
  // Once a banner mask is visible, no caller may resize the installed view.
  if(mask!=null && old!=null && (old.width()!=rect.width() || old.height()!=rect.height()))return false
  val overlap=old?.let{ if(maskIsVisual && !visual) it.contains(rect.centerX(),rect.centerY()) else similar(it,rect) }==true
  val delta=maxOf((6*resources.displayMetrics.density).toInt(),1)
  val moved=old?.let{ maxOf(kotlin.math.abs(it.left-rect.left),kotlin.math.abs(it.top-rect.top),
    kotlin.math.abs(it.right-rect.right),kotlin.math.abs(it.bottom-rect.bottom))>delta }==true
  val hold=if(visual || maskIsVisual) audioPrefs.getInt("mask_seconds",if(Build.VERSION.SDK_INT<34)8 else 3).coerceIn(1,10)*1000L else 1_000L
  val exitDelay=if((visual || maskIsVisual) && Build.VERSION.SDK_INT>=34 && !forceDisplayCapture)
   audioPrefs.getInt("ad_end_tenths",10).coerceIn(3,20)*100L else 0L
  val now=SystemClock.elapsedRealtime()
  val until=now+hold+exitDelay
  val c=AdAuditPolicy.maskChange(mask!=null,maskIsVisual,visual,overlap,moved)
  if(c==AdAuditPolicy.MaskChange.IGNORE)return false
  if(c==AdAuditPolicy.MaskChange.KEEP){
   maskUntil=until
   if(visual && old!=null){rememberedMaskSize=Rect(old);rememberedMaskAt=now}
   return true
  }
  val wm=getSystemService(android.view.WindowManager::class.java)
  val p=android.view.WindowManager.LayoutParams(rect.width(),rect.height(),android.view.WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or android.view.WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,android.graphics.PixelFormat.TRANSLUCENT)
  p.gravity=android.view.Gravity.TOP or android.view.Gravity.LEFT
  if(Build.VERSION.SDK_INT>=30)p.setFitInsetsTypes(0)
  p.x=rect.left;p.y=rect.top
  return try {
   val existing=mask
   if(existing!=null)wm.updateViewLayout(existing,p)
   else{
    val v=android.widget.TextView(this).apply{
     text="TikSkip ♡";textSize=13f;gravity=android.view.Gravity.CENTER
     setTextColor(android.graphics.Color.rgb(255,172,213))
     setBackgroundColor(android.graphics.Color.rgb(25,20,28))
    }
    wm.addView(v,p);mask=v
   }
   maskRect=Rect(rect);maskIsVisual=visual;maskUntil=until
   if(visual){rememberedMaskSize=Rect(rect);rememberedMaskAt=now}
   diag("ocr_seek",if(visual)"Playerok: область баннера" else "Playerok: только надпись")
   true
  }catch(e:Exception){diag("ocr_seek",e.message ?: "Ошибка маски");false}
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
  if(id=="harrydoter" && AdDatabase.action(audioPrefs,id)=="seek"){
   seekOccurrences[id]?.seen()
   val now=SystemClock.elapsedRealtime()
   if(now-lastOcrAt in 0L..1_200L && recentOcrSeeks.any{it!=id})return
   requestSeek(id,stamp)
  }
 }
 private fun guardMs()=audioPrefs.getInt("guard_tenths",audioPrefs.getInt("guard_seconds",8)*10).coerceIn(10,100)*100L
 private fun requestSeek(id:String,audioStamp:Long=0L){
  if(AdDatabase.action(audioPrefs,id)!="seek")return
  val occurrence=seekOccurrences.getOrPut(id){AdAuditPolicy.SeekOccurrence()}
  occurrence.seen()
  val now=SystemClock.elapsedRealtime()
  if(now-lastAdSeen>guardMs())resetSeekGuard()
  lastAdSeen=now
  if(!occurrence.mayTry(now) || blocked || seekInFlight || (lastSeek!=0L && now-lastSeek<2000L))return
  occurrence.attempted(now)
  audioLatencyStart=audioStamp
  try { if(seekForward()){lastSeek=now;occurrence.handled()} } finally {audioLatencyStart=0L}
 }
 private var seekInFlight=false
 private var seekTransaction=0L
 private fun localClockDuration(slider:SeekSlider,rootBounds:Rect):Int?{
  val node=slider.node
  val own=AdAuditPolicy.clocks(node.contentDescription?.toString().orEmpty()+" "+node.text?.toString().orEmpty())
  val quantum=if(slider.rangeType==android.view.accessibility.AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_INT)1f/slider.span else 0f
  val parent=node.parent
  val siblings=mutableListOf<AdAuditPolicy.PlaybackClock>()
  if(parent!=null && parent.childCount in 2..12){
   val pb=Rect().also{parent.getBoundsInScreen(it)}
   // Do not read the entire feed/container as a clock; use the local player control row.
   if(pb.height() in 1..(rootBounds.height()/3) && pb.contains(slider.bounds)){
    for(i in 0 until parent.childCount){
     val item=parent.getChild(i) ?: continue
     if(item==node || !item.isVisibleToUser || item.rangeInfo!=null || item.childCount!=0)continue
     val r=Rect().also{item.getBoundsInScreen(it)}
     if(r.isEmpty || !pb.contains(r))continue
     val maxY=maxOf(slider.bounds.height()*3,rootBounds.height()/18)
     val margin=slider.bounds.width()/5
     if(kotlin.math.abs(r.centerY()-slider.bounds.centerY())>maxY ||
        r.right<slider.bounds.left-margin || r.left>slider.bounds.right+margin)continue
     siblings+=AdAuditPolicy.clocks(item.contentDescription?.toString().orEmpty()+" "+item.text?.toString().orEmpty())
    }
   }
  }
  if(own.isNotEmpty()){
   val duration=AdAuditPolicy.trustedDuration(own,slider.progress,quantum) ?: return null
   return duration.takeIf{siblings.none{clock->clock.duration!=it}}
  }
  return AdAuditPolicy.trustedDuration(siblings,slider.progress,quantum)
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
   val genericProgress=label.contains("progress") || label.contains("прогресс")
   val sliderClass=className=="android.widget.SeekBar"
   val bounds=android.graphics.Rect().also{node.getBoundsInScreen(it)}
   val bottomHalf=bounds.exactCenterY()>=rootBounds.exactCenterY()
   val wide=bounds.height()>0 && bounds.width()>=width*0.35f && bounds.width()>=bounds.height()*3
   val unsafe=label.contains("volume") || label.contains("brightness") || label.contains("громкост") || label.contains("яркост") || label.contains("loading") || label.contains("download") || label.contains("загруз")
   val ownClock=range!=null && AdAuditPolicy.clocks("$description ${node.text?.toString().orEmpty()}").size==1
   if(range!=null && node.isVisibleToUser && node.isEnabled && !unsafe && wide &&
      rootBounds.contains(bounds) && (playerHint || (ownClock && bottomHalf) || ((sliderClass || genericProgress) && bottomHalf)) &&
      range.min.isFinite() && range.max.isFinite() && range.current.isFinite() &&
      (range.max-range.min).isFinite() && range.max>range.min &&
      range.current>=range.min && range.current<=range.max && node.actionList.any{it.id==seekAction}){
    val candidate=SeekSlider(node,bounds,viewId,className,range.min,range.max,range.current,range.type,null)
    val duration=localClockDuration(candidate,rootBounds)
    val score=(if(playerHint)4 else 0)+(if(duration!=null)2 else 0)+(if(sliderClass)1 else 0)
    if(score>bestScore){
     best=candidate.copy(duration=duration)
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
  val selected=findSeekSlider(root)
  if(selected==null){diag("ocr_seek","Ползунок воспроизведения недоступен или неоднозначен");return false}
  fun sameTrack(first:SeekSlider,second:SeekSlider)=second.bounds==first.bounds && second.viewId==first.viewId &&
   second.className==first.className && second.rangeType==first.rangeType &&
   second.min==first.min && second.max==first.max
  val slider=rootInActiveWindow?.takeIf{it.windowId==windowId}?.let(::findSeekSlider)
  if(slider==null || !sameTrack(selected,slider) || !AdAuditPolicy.seekGestureAllowed(false,true,slider.progress-selected.progress)){
   diag("ocr_seek","Ползунок изменился");return false
  }
  val progress=slider.progress
  if((previousProgress>=0f && progress+0.025f<previousProgress) || seekCount>=5){
   blocked=true;diag("ocr_seek","Защита: повтор или лимит перемоток");return false
  }
  val secondsMode=audioPrefs.getBoolean("seek_by_seconds",false)
  val duration=slider.duration
  val seconds=audioPrefs.getInt("seek_seconds",5).coerceIn(1,30)
  val percent=if(secondsMode)0 else audioPrefs.getInt("seek_tenths",audioPrefs.getInt("seek_percent",5)*10)
  val step=AdAuditPolicy.seekStep(secondsMode,seconds,duration,percent)
  if(step==null || (secondsMode && selected.duration!=duration)){
   diag("ocr_seek","Секунды: плеер не подтвердил длительность; пропуск без перемотки");return false
  }
  val expected=AdAuditPolicy.seekTargetFraction(progress,step,secondsMode)
  if(expected==null || !sessionValid(epoch,windowId)){
   diag("ocr_seek","Недостаточно места для выбранного шага");return false
  }
  val value=slider.min+slider.span*expected
  val target=if(slider.rangeType==android.view.accessibility.AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_INT)
   if(secondsMode)kotlin.math.round(value) else maxOf(kotlin.math.floor(value),kotlin.math.floor(slider.current)+1f)
   else value
  val targetFraction=(target-slider.min)/slider.span
  if(target<=slider.current || targetFraction>0.98001f || (!secondsMode && targetFraction>expected+.02001f) ||
     (secondsMode && duration!=null && kotlin.math.abs(targetFraction-expected)*duration>1f)){
   diag("ocr_seek","Шкала плеера слишком грубая для выбранного шага");return false
  }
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
      val same=observed!=null && sameTrack(slider,observed) &&
       (observed.duration==null || observed.duration==duration)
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
   val detail=if(secondsMode)"${seconds} с (длительность ${duration} с)" else "${percent.coerceIn(10,300)/10f}%"
   diag("ocr_seek_mode",detail)
   logEvent("Запрошен шаг: "+detail)
   if(audioStamp>0L)diag("audio_latency",(android.os.SystemClock.elapsedRealtime()-audioStamp).toString()+" мс до принятия команды")
  }
  fun semantic(node:android.view.accessibility.AccessibilityNodeInfo):Boolean{
   val action=android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id
   val ok=try{node.performAction(action,args)}catch(_:RuntimeException){false}
   if(ok){accepted();diag("ocr_seek","Команда принята; проверка позиции");verify()}
   else {seekInFlight=false;diag("ocr_seek","Команда перемотки отклонена")}
   return ok
  }
  // Recover the experimental build’s working gesture path on a freshly verified seek bar.
  // Never send a semantic command after a gesture was accepted, even when unverified.
  val bounds=slider.bounds
  val start=bounds.left+bounds.width()*progress.coerceIn(0.01f,0.98f)
  val end=bounds.left+bounds.width()*targetFraction
  if(!sessionValid(epoch,windowId)){
   seekInFlight=false;return false
  }
  if(end-start<3f)return semantic(slider.node)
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
  if(sessionValid(epoch,windowId))return semantic(slider.node)
  seekInFlight=false;return false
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
  seekOccurrences.clear();lastNotices.clear();recentOcrSeeks=emptySet();lastOcrAt=-1L
  seekInFlight=false;seekTransaction++;lastAudioStamp=Long.MIN_VALUE
  weakId=null;pendingPlayer=null;clearMask();forceDisplayCapture=false
  nextFrameAt=minOf(nextFrameAt,now+400L)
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
 private fun selectDisplayCapture(){
  if(!forceDisplayCapture){
   forceDisplayCapture=true
   pendingPlayer=null
   pendingPlayerScore=0
   pendingMaskBounds=null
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
  val windowCapture=Build.VERSION.SDK_INT>=34 && !forceDisplayCapture
  val region=Rect().also { r ->
   if(windowCapture) {
    val window=root.window
    if(window!=null)window.getBoundsInScreen(r) else root.getBoundsInScreen(r)
   } else {
    @Suppress("DEPRECATION")
    val display=getSystemService(android.view.WindowManager::class.java).defaultDisplay
    val size=android.graphics.Point()
    @Suppress("DEPRECATION")
    display.getRealSize(size)
    r.set(0,0,size.x,size.y)
   }
  }
  val wantsVisual=AdDatabase.action(audioPrefs,"playerok")!="ignore"
  val threshold=audioPrefs.getInt("visual_threshold",68).coerceIn(55,90)/100f
  val refreshMask=mask!=null
  busy=true
  // Bound screenshot cadence and keep one frame in flight.
  nextFrameAt=now+AdAuditPolicy.captureGap(wantsVisual,now-lastTransitionAt<2_000L,refreshMask)
  val previousVisual=if(pendingPlayerEpoch==frameEpoch)pendingPlayer?.let{Rect(it)} else null
  val callback=object:TakeScreenshotCallback{
   override fun onFailure(errorCode:Int){
    busy=false;failures=(failures+1).coerceAtMost(4)
    nextFrameAt=maxOf(nextFrameAt,SystemClock.elapsedRealtime()+400L*failures)
    if(windowCapture && errorCode==ERROR_TAKE_SCREENSHOT_INVALID_WINDOW && mask==null){
     selectDisplayCapture()
    }
    diag("ocr_error","Снимок ("+(if(windowCapture)"окно" else "экран")+"): $errorCode")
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
      var visualDone=false
      var ocrDone=false
      var confirmed=false
      var evidence=VisualResult(null,0,null,0)
      var sampleTiming=false
      var recognized:com.google.mlkit.vision.text.Text?=null
      var error:String?=null
      fun current()=sessionValid(frameEpoch,windowId) && audioPrefs.getBoolean("ocr",false)
      // State below is read/written only by main-handler callbacks.
      fun complete(){
       if(!visualDone || !ocrDone)return
       try {
        if(current()){
         diag("ocr_error",error ?: "Нет")
         recognized?.let{processEvidence(it,bitmap,confirmed,region,windowCapture,frameEpoch,evidence,threshold,now)}
        }
       }finally{bitmap.recycle();busy=false}
      }
      handler.post{
       if(current()){
        sampleTiming=SystemClock.elapsedRealtime()-lastFrameDiagnosticAt>=2_000L
        try {
         recognizer.process(InputImage.fromBitmap(bitmap,0)).addOnCompleteListener(mainExecutor){ task ->
          if(task.isSuccessful)recognized=task.result else error=task.exception?.message ?: "OCR error"
          if(current() && sampleTiming)
           diag("ocr_total_time","${SystemClock.elapsedRealtime()-now} мс: запрос кадра → OCR")
          ocrDone=true;complete()
         }
        } catch(e:Exception){error=e.message ?: "OCR error";ocrDone=true;complete()}
       }else{ocrDone=true;complete()}
      }
      val visual=try {if(wantsVisual)visualPlayer(bitmap,threshold,previousVisual) else VisualResult(null,0,null,0)}
        catch(_:Exception){VisualResult(null,0,null,0)}
      handler.post{
       evidence=visual
       if(current()){
        failures=0
        val t=SystemClock.elapsedRealtime()
        if(t-lastFrameDiagnosticAt>=2000L){
         lastFrameDiagnosticAt=t
         diag("ocr_frame",java.text.DateFormat.getTimeInstance().format(java.util.Date()))
         if(wantsVisual)diag("player_visual","${visual.score}%")
         diag("ocr_frame_time","${t-now} мс: запрос кадра → визуальная проверка")
        }
        val limit=kotlin.math.round(threshold*100).toInt()
        val strongerShift=maskIsVisual && visual.score>=limit && visual.score>=visual.nearScore+4 &&
         pendingPlayer?.let{previous->visual.box?.let{similar(previous,it)}==true}==true
        val nearby=visual.near?.takeIf{!strongerShift && visual.nearScore>=limit-(if(maskIsVisual)10 else 5)}
        val candidate=nearby ?: visual.box?.takeIf{visual.score>=limit-5}
        val strength=if(nearby!=null)visual.nearScore else visual.score
        val maskBox=(if(nearby!=null)visual.nearMaskBox else visual.maskBox) ?: candidate
        val kept=maskIsVisual && (nearby!=null || strongerShift) && maskBox!=null && applyPlayerMask(
         maskBox,bitmap,region,windowCapture,true,holdOnly=strength<limit)
        if(kept && latestGeometryStable && candidate!=null && strength>=limit){
         pendingPlayer=Rect(candidate);pendingPlayerAt=t;pendingPlayerEpoch=frameEpoch;pendingPlayerScore=strength
        }
        confirmed=candidate!=null && (kept || confirmVisual(candidate,strength,limit,frameEpoch,t))
        if(confirmed && !kept && maskBox!=null)applyPlayerMask(maskBox,bitmap,region,windowCapture,true,holdOnly=strength<limit && maskIsVisual)
       }
       visualDone=true;complete()
      }
    }}catch(_:java.util.concurrent.RejectedExecutionException){buffer.close();busy=false}
   }
  }
  try{
   if(windowCapture && Build.VERSION.SDK_INT>=34)takeScreenshotOfWindow(windowId,mainExecutor,callback)
   else takeScreenshot(Display.DEFAULT_DISPLAY,mainExecutor,callback)
  }catch(e:Exception){busy=false;nextFrameAt=maxOf(nextFrameAt,now+900L);diag("ocr_error",e.message ?: "Screenshot error")}
 }
 private fun confirmVisual(rect:Rect,score:Int,threshold:Int,epoch:Long,now:Long):Boolean{
  val related=AdAuditPolicy.matchingFrame(pendingPlayerEpoch,epoch,pendingPlayerAt,now) &&
   pendingPlayer?.let{similar(it,rect)}==true
  val confirmed=AdAuditPolicy.playerAcquire(score,pendingPlayerScore,threshold,related)
  pendingPlayer=rect;pendingPlayerAt=now;pendingPlayerEpoch=epoch;pendingPlayerScore=score
  return confirmed
 }
 private fun applyPlayerMask(box:Rect,bitmap:Bitmap,region:Rect,windowCapture:Boolean,visual:Boolean,holdOnly:Boolean=false):Boolean{
  if(AdDatabase.action(audioPrefs,"playerok")!="mask")return false
  val mapped=AdAuditPolicy.mapBox(AdAuditPolicy.Box(box.left,box.top,box.right,box.bottom),bitmap.width,bitmap.height,
   AdAuditPolicy.Box(region.left,region.top,region.right,region.bottom))
  if(mapped==null){
   diag("player_source","Несовместимые координаты: ${bitmap.width}×${bitmap.height} → ${region.width()}×${region.height()}")
   if(windowCapture && mask==null)selectDisplayCapture()
   return false
  }
  val displayRect=Rect(mapped.left,mapped.top,mapped.right,mapped.bottom)
  if(!visual){
   val old=maskRect ?: return false
   return maskIsVisual && old.contains(displayRect.centerX(),displayRect.centerY()) && showMask(old,true)
  }
  var target=displayRect
  latestGeometryStable=false
  if(visual && maskIsVisual){
   val old=maskRect ?: return false
   if(!similar(old,displayRect))return false
   val proposed=AdAuditPolicy.translatePlayerLock(old.asBox(),displayRect.asBox(),region.asBox())
   if(holdOnly || proposed==null || proposed==old.asBox()){
    pendingMaskBounds=null;pendingMaskFrames=0
    return showMask(old,true)
   }
   val now=SystemClock.elapsedRealtime()
   val last=pendingMaskBounds
   val proposedRect=proposed.asRect()
   val coherent=last!=null && now-pendingMaskAt in 1L..1_350L &&
    AdAuditPolicy.playerGeometryConsistent(last.asBox(),proposed)
   pendingMaskBounds=proposedRect;pendingMaskAt=now
   pendingMaskFrames=if(coherent)pendingMaskFrames+1 else 1
   if(pendingMaskFrames<3)return showMask(old,true)
   // Follow a sustained move, preserving both dimensions through the entire exposure.
   target=proposedRect
   pendingMaskFrames=0;pendingMaskBounds=null
   latestGeometryStable=true
  }else if(visual){
   val measured=displayRect.asBox()
   val limits=region.asBox()
   val remembered=rememberedMaskSize?.let{
    AdAuditPolicy.reusePlayerLock(it.asBox(),measured,limits,SystemClock.elapsedRealtime()-rememberedMaskAt)
   }
   target=(remembered ?: AdAuditPolicy.initialPlayerLock(measured,limits))?.asRect() ?: return false
  }
  if(!showMask(target,visual)){latestGeometryStable=false;return false}
  if(visual || !maskIsVisual)diag("player_source",if(visual)"Область баннера" else "OCR: надпись")
  return true
 }
 private fun processEvidence(result:com.google.mlkit.vision.text.Text,bitmap:Bitmap,
                             visualConfirmed:Boolean,region:Rect,windowCapture:Boolean,epoch:Long,
                             visual:VisualResult,threshold:Float,capturedAt:Long){
  val now=SystemClock.elapsedRealtime()
  fun usable(line:com.google.mlkit.vision.text.Text.Line):Boolean{
   val b=line.boundingBox ?: return false
   return b.top>=bitmap.height*0.12f && b.bottom<=bitmap.height*0.90f
  }
  val hits=result.textBlocks.flatMap { block ->
   val lines=block.lines.filter(::usable)
   val promoLines=lines.filter{AdAuditPolicy.promoCue(it.text)}
   val single=lines.mapNotNull{line->
    val b=line.boundingBox ?: return@mapNotNull null
    val hit=AdAuditPolicy.textHit(line.text) ?: return@mapNotNull null
    if(hit.id=="playerok")return@mapNotNull Pair(hit,b)
    val contextual=promoLines.any{p->p.boundingBox?.let{
     kotlin.math.abs(it.centerY()-b.centerY())<=maxOf(b.height()*3,bitmap.height/22)
    }==true}
    if(hit.strong && !AdAuditPolicy.confidentPromo(line.text,contextual))return@mapNotNull null
    // A standalone exact logo may act; regular lower captions need a nearby promo cue.
    if(!contextual && (b.bottom>bitmap.height*.76f || b.width()<bitmap.width*.09f))return@mapNotNull null
    Pair(hit,b)
   }
   val pairs=lines.zipWithNext().mapNotNull{(above,below)->
    val a=above.boundingBox ?: return@mapNotNull null
    val b=below.boundingBox ?: return@mapNotNull null
    val minHeight=minOf(a.height(),b.height())
    val maxHeight=maxOf(a.height(),b.height())
    val overlap=minOf(a.right,b.right)-maxOf(a.left,b.left)
    val adjacent=minHeight>0 && maxHeight<=minHeight*2.2f &&
     b.top-a.bottom in (-minHeight/3)..(maxHeight*2/3) && overlap>=minOf(a.width(),b.width())*0.45f &&
     (b.bottom<=bitmap.height*.76f || promoLines.any{line->line.boundingBox?.let{
      kotlin.math.abs(it.centerY()-b.centerY())<=maxOf(b.height()*3,bitmap.height/22)
     }==true})
    AdAuditPolicy.stackedHit(above.text,below.text,adjacent)?.let{Pair(it,null)}
   }
   single+pairs
  }.filter{AdDatabase.action(audioPrefs,it.first.id)!="ignore"}
  val exactPlayer=hits.firstOrNull{it.first.strong && it.first.id=="playerok"}
  var playerShape=visualConfirmed
  if(!visualConfirmed)exactPlayer?.second?.let{b->
   val minScore=kotlin.math.round(threshold*100).toInt()-10
   val fromBest=visual.box?.takeIf{visual.score>=minScore && it.contains(b.centerX(),b.centerY())}
   val fromNear=visual.near?.takeIf{visual.nearScore>=minScore && it.contains(b.centerX(),b.centerY())}
   val shape=fromBest ?: fromNear
   if(shape!=null){
    playerShape=true
    pendingPlayer=Rect(shape);pendingPlayerEpoch=epoch;pendingPlayerAt=now
    pendingPlayerScore=if(fromBest!=null)visual.score else visual.nearScore
    val shapeMask=(if(fromBest!=null)visual.maskBox else visual.nearMaskBox) ?: shape
    applyPlayerMask(shapeMask,bitmap,region,windowCapture,true,
     holdOnly=maskIsVisual && pendingPlayerScore<kotlin.math.round(threshold*100).toInt())
   }
   else if(maskIsVisual){
    // Logo-only text may extend an existing full mask but never opens a small overlay.
    applyPlayerMask(b,bitmap,region,windowCapture,false,holdOnly=true)
   }
   Unit
  }
  val playerConfirmed=visualConfirmed || exactPlayer!=null
  val strong=hits.filter{it.first.strong}.map{it.first.id}.toSet()
  val weak=hits.filter{!it.first.strong}.map{it.first.id}.toSet().singleOrNull()
  val weakConfirmed=weak!=null && weakId==weak && AdAuditPolicy.matchingFrame(weakEpoch,epoch,weakAt,now)
  if(weak!=null){weakId=weak;weakEpoch=epoch;weakAt=now}
  val evidence=strong + listOfNotNull(weak.takeIf{weakConfirmed},"playerok".takeIf{playerConfirmed})
  if(now-capturedAt !in 0L..1_500L)return
  val actions=AdDatabase.entries.associate{it.id to AdDatabase.action(audioPrefs,it.id)}
  val rawEvidence=hits.map{it.first.id}.toSet()+listOfNotNull("playerok".takeIf{playerConfirmed})
  for((id,occurrence) in seekOccurrences){
   if(id in rawEvidence || (id=="harrydoter" && now-audioPrefs.getLong("audio_hit_elapsed",-100_000L) in 0L..1_200L))
    occurrence.seen()
   else occurrence.absent(capturedAt,guardMs())
  }
  val seekers=AdAuditPolicy.seekEvidence(evidence,actions,playerShape)
  recentOcrSeeks=seekers;lastOcrAt=now
  seekers.singleOrNull()?.let{requestSeek(it)}
  for(id in evidence){
   val before=lastNotices[id]
   if(before!=null && now-before<15_000L)continue
   lastNotices[id]=now
   diag("ocr_hit",id+" • "+java.text.DateFormat.getTimeInstance().format(java.util.Date()))
   audioPrefs.edit().putInt("detected",audioPrefs.getInt("detected",0)+1).apply()
   if(actions[id]=="notify")notifyIntegration(id)
  }
 }
 private fun notifyIntegration(id:String){
  try {
   val nm=getSystemService(android.app.NotificationManager::class.java)
   if(Build.VERSION.SDK_INT>=26 && (Build.VERSION.SDK_INT<33 || checkSelfPermission("android.permission.POST_NOTIFICATIONS")==android.content.pm.PackageManager.PERMISSION_GRANTED)){
    nm.createNotificationChannel(android.app.NotificationChannel("ocr_hits_quiet","Обнаружение рекламы (без всплытия)",android.app.NotificationManager.IMPORTANCE_LOW))
    nm.notify("integration-"+id,42,android.app.Notification.Builder(this,"ocr_hits_quiet").setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle("TikSkip: интеграция обнаружена").setContentText(id).setAutoCancel(true).build())
    diag("ocr_notice","Отправлено")
   }else diag("ocr_notice","Нет разрешения")
  }catch(e:Exception){diag("ocr_notice",e.message ?: "Ошибка уведомления")}
 }
 private val tick=object:Runnable {
  override fun run(){
   if(stopping)return
   val now=SystemClock.elapsedRealtime()
   val root=rootInActiveWindow
   val enabled=audioPrefs.getBoolean("enabled",false)
   observe(root?.packageName?.toString().orEmpty(),root?.windowId ?: -1,enabled,now)
   val ocr=audioPrefs.getBoolean("ocr",false)
   val masking=active && enabled && ocr && AdDatabase.action(audioPrefs,"playerok")=="mask"
   if(!masking){
    if(mask!=null || rememberedMaskSize!=null)clearMask()
   }else if(mask!=null && now>=maskUntil)clearMask(rememberSize=true)
   diag("ocr_package",sessionPackage)
   diag("ocr_state",if(active && enabled) "TikTok активен" else "Ожидание TikTok")
   if(root!=null && Build.VERSION.SDK_INT>=30 && AdAuditPolicy.nextCapture(now,busy,enabled && ocr,active,(Build.VERSION.SDK_INT<34 || forceDisplayCapture) && mask!=null,nextFrameAt))capture(root,now)
   val delay=if(active && enabled && ocr){
   if(busy)100L else (nextFrameAt-SystemClock.elapsedRealtime()).coerceIn(25L,200L)
  }else 600L
  handler.postDelayed(this,delay)
  }
 }
 override fun onServiceConnected(){
  stopping=false
  if(Build.VERSION.SDK_INT>=34){
   val config=serviceInfo
   config.flags=config.flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
   serviceInfo=config
  }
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
