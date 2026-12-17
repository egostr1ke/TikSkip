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
 val matcher=HarryMatcher();var lastNotice=0L;var best=0.0;var current=0.0;val b=ShortArray(1600);var peak=0;var frames=0;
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
 val score=matcher.accept(b,if(fast)5 else 10);current=score;best=maxOf(best,score)
 val adId=matcher.bestId
 val adName=AdDatabase.entries.firstOrNull{it.id==adId}?.name ?: adId
 if(score>=threshold && AdDatabase.action(prefs,adId)=="seek" && prefs.getBoolean("audio_skip",false) && prefs.getString("ocr_state","")=="TikTok активен"){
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
 private val coeff=DoubleArray(400){2*kotlin.math.cos(2*Math.PI*it/1600)}
 fun reset(){history.clear()}
 fun accept(b:ShortArray,frames:Int):Double {
 val x=DoubleArray(1600){b[it]*window[it]}
 if(x.sumOf{it*it}<1000000){history.clear();return 0.0}
 val energy=DoubleArray(8)
 for(k in 8 until 400){
 var a=0.0;var c=0.0
 for(v in x){val z=v+coeff[k]*a-c;c=a;a=z}
 val band=(0..7).first{ k<edges[it+1] }
 energy[band]+=a*a+c*c-coeff[k]*a*c
 }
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
