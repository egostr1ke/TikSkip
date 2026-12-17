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
 private fun report(s:String){getSharedPreferences("skip",MODE_PRIVATE).edit().putString("audio_probe",s).apply()}
 override fun onBind(i:Intent?):IBinder?=null
 override fun onStartCommand(i:Intent?,flags:Int,id:Int):Int{
 if(running)return START_NOT_STICKY
 if(Build.VERSION.SDK_INT<29){stopSelf();return START_NOT_STICKY}
 val consent=i?.getParcelableExtra<Intent>("consent")
 if(consent==null){stopSelf();return START_NOT_STICKY}
 try{
 val nm=getSystemService(NotificationManager::class.java)
 nm.createNotificationChannel(NotificationChannel("audio_probe","Аудиораспознавание",NotificationManager.IMPORTANCE_LOW))
 startForeground(81,Notification.Builder(this,"audio_probe").setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle("TikSkip: аудиораспознавание включено").setContentText("Локальное сравнение аудио, без записи файлов").build(),android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
 val p=getSystemService(MediaProjectionManager::class.java).getMediaProjection(Activity.RESULT_OK,consent)
 projection=p
 p.registerCallback(object:MediaProjection.Callback(){override fun onStop(){stopSelf()}},Handler(Looper.getMainLooper()))
 val cfg=AudioPlaybackCaptureConfiguration.Builder(p).addMatchingUsage(AudioAttributes.USAGE_MEDIA).build()
 val fmt=AudioFormat.Builder().setSampleRate(16000).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build()
 val size=AudioRecord.getMinBufferSize(16000,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT)
 val r=AudioRecord.Builder().setAudioFormat(fmt).setBufferSizeInBytes(maxOf(size,32000)).setAudioPlaybackCaptureConfig(cfg).build()
 recorder=r;r.startRecording();running=true
 Thread{
 val matcher=HarryMatcher();var lastNotice=0L;var best=0.0;var current=0.0;val b=ShortArray(1600);var peak=0;var frames=0;var processingMs=0.0;
 while(running){
 val n=r.read(b,0,b.size)
 if(n<=0){report("Ошибка чтения: "+n);break}
 for(j in 0 until n)peak=maxOf(peak,kotlin.math.abs(b[j].toInt()))
 frames++
 if(getSharedPreferences("skip",MODE_PRIVATE).getString("ocr_state","")!="TikTok активен"){matcher.reset();continue}
 if(n==b.size){
 val prefs=getSharedPreferences("skip",MODE_PRIVATE)
 val fast=prefs.getBoolean("audio_fast",false)
 val threshold=if(fast)0.90 else 0.76
 val started=SystemClock.elapsedRealtimeNanos()
 val score=matcher.accept(b,if(fast)5 else 10);processingMs=(SystemClock.elapsedRealtimeNanos()-started)/1000000.0;current=score;best=maxOf(best,score)
 val adId=matcher.bestId
 val adName=AdDatabase.entries.firstOrNull{it.id==adId}?.name ?: adId
 if(score>=threshold && adId=="harrydoter" && AdDatabase.action(prefs,adId)=="seek" && prefs.getBoolean("audio_skip",false) && prefs.getString("ocr_state","")=="TikTok активен"){
 prefs.edit().putString("audio_hit_id",adId).putLong("audio_hit_elapsed",SystemClock.elapsedRealtime()).apply()
 }
 if(score>=threshold && AdDatabase.action(prefs,adId)!="ignore" && (lastNotice==0L || SystemClock.elapsedRealtime()-lastNotice>15000)){
 lastNotice=SystemClock.elapsedRealtime()
 try{
 nm.createNotificationChannel(NotificationChannel("audio_hits","Аудиораспознавание",NotificationManager.IMPORTANCE_HIGH))
 nm.notify(82,Notification.Builder(this,"audio_hits").setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle("TikSkip: возможная реклама "+adName).setContentText("Аудиосовпадение: "+(score*100).toInt()+"%").build())
 }catch(_:Exception){}
 }
 }
 if(frames%10==0)report("Кадров: "+frames+"; пик: "+peak+"; сейчас: "+(current*100).toInt()+"%; максимум: "+(best*100).toInt()+"%")
 }
 if(frames>0)report("Аудиораспознавание остановлено. Кадров: "+frames+"; пик: "+peak+"; совпадение: "+(best*100).toInt()+"%")
 stopSelf()
 }.start()
 }catch(e:Exception){report("Ошибка: "+e.message);stopSelf()}
 return START_NOT_STICKY
 }
 override fun onDestroy(){running=false;getSharedPreferences("skip",MODE_PRIVATE).edit().remove("audio_hit_elapsed").apply();try{recorder?.stop()}catch(_:Exception){};try{recorder?.release()}catch(_:Exception){};projection?.stop();super.onDestroy()}
}

private class HarryMatcher {
 private val refs=listOf(
 "FEACDEHDDCBDBCDCDBAGACDCBADCEBFHAFBCHGDBEDCDCACADFDCDFDCDCDGDCDCDGDCCDCGCDDCCDDG",
 "EDABDCHDDBBDDCDEABAHDCDECADAEHFGBABGAHDCDEDCABDCHDDEGHDCDCCDDGDCCDDCCGCDCDCDCD",
 "ABACDEHGDCBDABDCDBGACADBACDCEBFHAFBAHGDBEDCBCACDDEDCDFDCDCDGDCDCDCDCCDCGCDDCCDCD",
 "ABABDEHDDBBDADDEABABDCBDCADCEHFGBABGBHDCEDBCABDCDBDEGHDCDCCDDGDCCDDCCGCGCDCDCD")
 var bestId="harrydoter"
 private val tasty="DCFCCDABABCHBCCADCFCDEDCAEEAFEEAAEFAACCADFDEAGDCCDCBCACDDEACABCBCB"
 private val history=java.util.ArrayDeque<String>()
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
 val energy=DoubleArray(8)
 for(band in 0..7)for(k in edges[band] until edges[band+1])energy[band]+=re[k]*re[k]+im[k]*im[k]
 return energy
 }
 fun reset(){history.clear()}
 fun accept(b:ShortArray,frames:Int):Double {
 val energy=spectrum(b) ?: run{history.clear();return 0.0}
 val order=(0..7).sortedByDescending{energy[it]}
 history.addLast(""+('A'+order[0])+('A'+order[1]))
 if(history.size>10)history.removeFirst()
 if(history.size<frames)return 0.0
 val h=history.toList().takeLast(frames);var best=0.0
 for(ref in refs+listOf(tasty))for(start in 0..(ref.length/2-frames)){
 var score=0.0
 for(j in 0 until frames){val a=ref[2*(start+j)];val c=ref[2*(start+j)+1];val v=h[j];score+=if(v[0]==a && v[1]==c)1.0 else if(v[0]==a)0.65 else if(v[0]==c && v[1]==a)0.55 else 0.0}
 if(score/frames>best){best=score/frames;bestId=if(ref==tasty)"tastydrop" else "harrydoter"}
 }
 return best
 }
}
