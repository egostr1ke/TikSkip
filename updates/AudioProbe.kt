package com.tikskip
import android.app.*
import android.content.Intent
import android.media.*
import android.media.projection.*
import android.os.*
class AudioProbe: Service(){
 @Volatile private var running=false
 private var projection:MediaProjection?=null
 private var recorder:AudioRecord?=null
 private val prefs by lazy { getSharedPreferences("skip", MODE_PRIVATE) }
 private val hitLock=Any()
 private fun report(s:String){prefs.edit().putString("audio_probe",s).apply()}
 private fun sessionEpoch():Long?{
 val epoch=prefs.getLong("audio_session_epoch",-1L)
 if(epoch<0L || !prefs.getBoolean("audio_session_active",false) || !prefs.getBoolean("enabled",false))return null
 return epoch.takeIf{prefs.getString("audio_session_package","") in supportedPlaybackPackages && prefs.getLong("audio_session_epoch",-1L)==epoch}
 }
 override fun onBind(i:Intent?):IBinder?=null
 override fun onStartCommand(i:Intent?,flags:Int,id:Int):Int{
 if(running)return START_NOT_STICKY
 if(Build.VERSION.SDK_INT<29){stopSelf();return START_NOT_STICKY}
 val consent=i?.getParcelableExtra<Intent>("consent")
 if(consent==null){stopSelf();return START_NOT_STICKY}
 try{
 val nm=getSystemService(NotificationManager::class.java)
 nm.createNotificationChannel(NotificationChannel("audio_probe","Аудиораспознавание",NotificationManager.IMPORTANCE_LOW))
 nm.createNotificationChannel(NotificationChannel("audio_hits_quiet","Аудиораспознавание (без всплытия)",NotificationManager.IMPORTANCE_LOW))
 startForeground(81,Notification.Builder(this,"audio_probe").setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle("TikSkip: аудиораспознавание включено").setContentText("Локальное сравнение аудио, без записи файлов").build(),android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
 val p=getSystemService(MediaProjectionManager::class.java).getMediaProjection(Activity.RESULT_OK,consent)
 projection=p
 p.registerCallback(object:MediaProjection.Callback(){override fun onStop(){stopSelf()}},Handler(Looper.getMainLooper()))
 val cfg=AudioPlaybackCaptureConfiguration.Builder(p).addMatchingUsage(AudioAttributes.USAGE_MEDIA).build()
 val fmt=AudioFormat.Builder().setSampleRate(16000).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build()
 val size=AudioRecord.getMinBufferSize(16000,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT)
 require(size>0){"Недоступен буфер внутреннего звука: "+size}
 val r=AudioRecord.Builder().setAudioFormat(fmt).setBufferSizeInBytes(maxOf(size,32000)).setAudioPlaybackCaptureConfig(cfg).build()
 recorder=r;r.startRecording();running=true
 Thread({readAudio(r,nm)},"TikSkip-AudioProbe").start()
 }catch(e:Exception){report("Ошибка: "+e.message);stopSelf()}
 return START_NOT_STICKY
 }
 private fun readAudio(r:AudioRecord,nm:NotificationManager){
 val matcher=HarryMatcher()
 val frames=AudioFrames()
 val latch=AudioHitLatch()
 val alignment=AudioAlignment()
 var lastNotice=0L
 var analyzed=0
 var current=0.0
 var best=0.0
 var failure:String?=null
 var session:Long?=null
 var fast=prefs.getBoolean("audio_fast",false)
 val discarded=ShortArray(frames.buffer.size)
 try{
 while(running){
 val before=sessionEpoch()
 val mode=prefs.getBoolean("audio_fast",false)
 if(before!=session || mode!=fast){
 session=before;fast=mode;frames.reset();matcher.reset();latch.reset();alignment.reset();current=0.0
 }
 val n=if(before==null) r.read(discarded,0,discarded.size,AudioRecord.READ_BLOCKING)
 else r.read(frames.buffer,frames.used,frames.remaining,AudioRecord.READ_BLOCKING)
 if(!running)break
 if(n<0){failure=if(n==AudioRecord.ERROR_DEAD_OBJECT) "Запись прервана; запусти аудиораспознавание снова" else "Ошибка чтения: "+n;break}
 if(n==0){Thread.sleep(10);continue}
 if(before==null)continue
 if(sessionEpoch()!=before || prefs.getBoolean("audio_fast",false)!=fast){
 session=null;frames.reset();matcher.reset();latch.reset();alignment.reset();continue
 }
 if(!frames.advance(n))continue
 val count=if(fast)5 else 10
 val score=matcher.accept(frames.buffer,count)
 frames.reset()
 current=score;best=maxOf(best,score);analyzed++
 val adId=matcher.bestId
 val now=SystemClock.elapsedRealtime()
 val stable=alignment.accept(matcher.bestMatch,count)
 val newEvidence=latch.accept(stable)
 if(stable && adId=="harrydoter")synchronized(hitLock){
 // Refresh corroboration while the same waveform stays aligned; no UI command is issued here.
 val last=prefs.getLong("audio_hit_elapsed",-100_000L)
 if(running && sessionEpoch()==before && prefs.getBoolean("audio_fast",false)==fast &&
    AdDatabase.action(prefs,adId)=="seek" && prefs.getBoolean("audio_skip",false) &&
    (newEvidence || now-last>=300L)){
  prefs.edit().putString("audio_hit_id",adId).putLong("audio_hit_epoch",before).putLong("audio_hit_elapsed",now).apply()
 }
 }
 if(newEvidence && running && sessionEpoch()==before && AdDatabase.action(prefs,adId)=="notify" &&
 (lastNotice==0L || now-lastNotice>15000)){
 lastNotice=now
 val adName=AdDatabase.entries.firstOrNull{it.id==adId}?.name ?: adId
 try{
 nm.notify(82,Notification.Builder(this,"audio_hits_quiet").setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle("TikSkip: звук похож на "+adName).setContentText("Аудиосходство: "+(score*100).toInt()+"%").build())
 }catch(_:Exception){}
 }
 if(analyzed%10==0)report("Кадров: "+analyzed+"; сейчас: "+(current*100).toInt()+"%; максимум: "+(best*100).toInt()+"%")
 }
 }catch(e:Exception){if(running)failure="Ошибка: "+e.message}
 finally{
 if(running)report(failure ?: ("Аудиораспознавание остановлено. Кадров: "+analyzed+"; сходство: "+(best*100).toInt()+"%"))
 stopSelf()
 }
 }
 override fun onDestroy(){
 synchronized(hitLock){running=false;prefs.edit().remove("audio_hit_elapsed").remove("audio_hit_epoch").apply()}
 try{recorder?.stop()}catch(_:Exception){}
 try{recorder?.release()}catch(_:Exception){}
 projection?.stop();super.onDestroy()
 }
 private companion object {
 val supportedPlaybackPackages=setOf("com.zhiliaoapp.musically","com.ss.android.ugc.trill","com.zhiliaoapp.musically.go","com.ss.android.ugc.aweme")
 }
}

internal class AudioFrames {
 val buffer=ShortArray(1600)
 var used=0
 private set
 val remaining:Int get()=buffer.size-used
 fun advance(n:Int):Boolean { require(n in 1..remaining);used+=n;return used==buffer.size }
 fun reset(){used=0}
}

internal class AudioHitLatch {
 private var latched=false
 private var misses=0
 fun reset(){latched=false;misses=0}
 fun accept(positive:Boolean):Boolean{
 if(!positive){if(latched && ++misses>=3)reset();return false}
 misses=0
 if(latched)return false
 latched=true
 return true
 }
}

internal data class AudioMatch(val reference:Int,val offset:Int,val score:Double,val exact:Int,val distinctExact:Int)

internal class AudioAlignment {
 private var previous:AudioMatch?=null
 private var chain=0
 fun reset(){previous=null;chain=0}
 fun accept(match:AudioMatch?,frames:Int):Boolean {
  val minExact=when(frames){5->4;10->7;else->Int.MAX_VALUE}
  val threshold=if(frames==5).90 else .76
  if(match==null || !match.score.isFinite() || match.score<threshold || match.exact<minExact ||
     match.distinctExact<3 || match.reference<0 || match.offset<0){
   reset();return false
  }
  val prev=previous
  chain=if(prev!=null && prev.reference==match.reference && match.offset==prev.offset+1)chain+1 else 1
  previous=match
  return chain>=3
 }
}

internal class HarryMatcher {
 private val refs=listOf(
 "FEACDEHDDCBDBCDCDBAGACDCBADCEBFHAFBCHGDBEDCDCACADFDCDFDCDCDGDCDCDGDCCDCGCDDCCDDG",
 "EDABDCHDDBBDDCDEABAHDCDECADAEHFGBABGAHDCDEDCABDCHDDEGHDCDCCDDGDCCDDCCGCDCDCDCD",
 "ABACDEHGDCBDABDCDBGACADBACDCEBFHAFBAHGDBEDCBCACDDEDCDFDCDCDGDCDCDCDCCDCGCDDCCDCD",
 "ABABDEHDDBBDADDEABABDCBDCADCEHFGBABGBHDCEDBCABDCDBDEGHDCDCCDDGDCCDDCCGCGCDCDCD")
 var bestId="harrydoter"
 var bestMatch:AudioMatch?=null
  private set
 private val tasty="DCFCCDABABCHBCCADCFCDEDCAEEAFEEAAEFAACCADFDEAGDCCDCBCACDDEACABCBCB"
 private val history=IntArray(10)
 private var size=0
 private var next=0
 private val energy=DoubleArray(8)
 private val encoded=(refs+listOf(tasty)).map{ref->IntArray(ref.length/2){(ref[2*it]-'A')*8+(ref[2*it+1]-'A')}}
 private val edges=intArrayOf(8,16,25,40,63,100,160,250,400)
 private val window=DoubleArray(1600){0.5-0.5*kotlin.math.cos(2*Math.PI*it/1599)}
 private val fftSize=4096
 private val re=DoubleArray(fftSize)
 private val im=DoubleArray(fftSize)
 private val kr=DoubleArray(fftSize)
 private val ki=DoubleArray(fftSize)
 private val cos=DoubleArray(1600){kotlin.math.cos(Math.PI*it*it/1600)}
 private val sin=DoubleArray(1600){kotlin.math.sin(Math.PI*it*it/1600)}
 init {
 for(i in 0 until 1600){kr[i]=cos[i];ki[i]=sin[i];if(i>0){kr[fftSize-i]=cos[i];ki[fftSize-i]=sin[i]}}
 fft(kr,ki,false)
 }
 private fun fft(r:DoubleArray,m:DoubleArray,inverse:Boolean){
 var j=0
 for(i in 1 until fftSize){
 var bit=fftSize shr 1
 while((j and bit)!=0){j=j xor bit;bit=bit shr 1}
 j=j xor bit
 if(i<j){val a=r[i];r[i]=r[j];r[j]=a;val b=m[i];m[i]=m[j];m[j]=b}
 }
 var len=2
 while(len<=fftSize){
 val angle=(if(inverse)2.0 else -2.0)*Math.PI/len
 val wr=kotlin.math.cos(angle);val wi=kotlin.math.sin(angle)
 for(base in 0 until fftSize step len){
 var u=1.0;var v=0.0
 for(k in 0 until len/2){
 val a=base+k;val b=a+len/2
 val x=r[b]*u-m[b]*v;val y=r[b]*v+m[b]*u
 r[b]=r[a]-x;m[b]=m[a]-y;r[a]+=x;m[a]+=y
 val next=u*wr-v*wi;v=u*wi+v*wr;u=next
 }
 }
 len*=2
 }
 if(inverse)for(i in r.indices){r[i]/=fftSize.toDouble();m[i]/=fftSize.toDouble()}
 }
 private fun spectrum(b:ShortArray):DoubleArray?{
 re.fill(0.0);im.fill(0.0)
 var power=0.0
 for(i in 0 until 1600){val x=b[i]*window[i];power+=x*x;re[i]=x*cos[i];im[i]=-x*sin[i]}
 if(power<1000000)return null
 fft(re,im,false)
 for(i in re.indices){val x=re[i]*kr[i]-im[i]*ki[i];im[i]=re[i]*ki[i]+im[i]*kr[i];re[i]=x}
 fft(re,im,true)
 energy.fill(0.0)
 for(band in 0..7)for(k in edges[band] until edges[band+1])energy[band]+=re[k]*re[k]+im[k]*im[k]
 return energy
 }
 fun reset(){size=0;next=0;bestMatch=null}
 fun accept(b:ShortArray,frames:Int):Double {
 require(frames in 1..history.size)
 val previousMatch=bestMatch
 bestMatch=null
 val energy=spectrum(b) ?: run{reset();return 0.0}
 var first=0
 var second=-1
 for(band in 1..7){
 if(energy[band]>energy[first]){second=first;first=band}
 else if(second<0 || energy[band]>energy[second])second=band
 }
 history[next]=first*8+second
 next=(next+1)%history.size
 if(size<history.size)size++
 if(size<frames)return 0.0
 val head=(next+history.size-frames)%history.size
 if((1 until frames).all{history[(head+it)%history.size]==history[head]})return 0.0
 var best=0.0
 var refIndex=-1
 var offset=-1
 var exactBest=0
 var distinctBest=0
 for((id,ref) in encoded.withIndex())for(start in 0..(ref.size-frames)){
 var score=0.0
 var exact=0
 var exactPairs=0L
 for(j in 0 until frames){
 val pair=ref[start+j];val observed=history[(head+j)%history.size]
 if(observed==pair){exact++;exactPairs=exactPairs or (1L shl observed)}
 score+=if(observed==pair)1.0 else if(observed/8==pair/8)0.65 else if(observed/8==pair%8 && observed%8==pair/8)0.55 else 0.0
 }
 val average=score/frames
 // Preserve the public winner across brands; within the same brand prefer a tied advancing match.
 val tiedContinuation=average==best && best>0 && previousMatch?.reference==id &&
  start==previousMatch.offset+1 && (refIndex==encoded.lastIndex)==(id==encoded.lastIndex)
 if(average>best || tiedContinuation){
  best=average;refIndex=id;offset=start;exactBest=exact;distinctBest=java.lang.Long.bitCount(exactPairs)
  bestId=if(id==encoded.lastIndex)"tastydrop" else "harrydoter"
 }
 }
 if(refIndex>=0)bestMatch=AudioMatch(refIndex,offset,best,exactBest,distinctBest)
 return best
 }
}
