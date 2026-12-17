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
 nm.createNotificationChannel(NotificationChannel("audio_probe","Тест звука",NotificationManager.IMPORTANCE_LOW))
 startForeground(81,Notification.Builder(this,"audio_probe").setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle("TikSkip: тест внутреннего звука").setContentText("Только измерение уровня, без записи файлов").build(),android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
 val p=getSystemService(MediaProjectionManager::class.java).getMediaProjection(Activity.RESULT_OK,consent)
 projection=p
 p.registerCallback(object:MediaProjection.Callback(){override fun onStop(){stopSelf()}},Handler(Looper.getMainLooper()))
 val cfg=AudioPlaybackCaptureConfiguration.Builder(p).addMatchingUsage(AudioAttributes.USAGE_MEDIA).build()
 val fmt=AudioFormat.Builder().setSampleRate(16000).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build()
 val size=AudioRecord.getMinBufferSize(16000,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT)
 val r=AudioRecord.Builder().setAudioFormat(fmt).setBufferSizeInBytes(maxOf(size,32000)).setAudioPlaybackCaptureConfig(cfg).build()
 recorder=r;r.startRecording();running=true
 Thread{
 val b=ShortArray(1600);var peak=0;var frames=0;val end=SystemClock.elapsedRealtime()+30000
 while(running && SystemClock.elapsedRealtime()<end){
 val n=r.read(b,0,b.size)
 if(n<=0){report("Ошибка чтения: "+n);break}
 for(j in 0 until n)peak=maxOf(peak,kotlin.math.abs(b[j].toInt()))
 frames++
 if(frames%10==0)report("Кадров: "+frames+"; пик: "+peak)
 }
 if(frames>0)report("Тест завершён. Кадров: "+frames+"; пик: "+peak)
 stopSelf()
 }.start()
 }catch(e:Exception){report("Ошибка: "+e.message);stopSelf()}
 return START_NOT_STICKY
 }
 override fun onDestroy(){running=false;try{recorder?.stop()}catch(_:Exception){};try{recorder?.release()}catch(_:Exception){};projection?.stop();super.onDestroy()}
}