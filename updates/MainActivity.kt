package com.tikskip
import android.app.Activity
import android.os.Bundle
import android.content.Intent
import android.provider.Settings
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.HapticFeedbackConstants
import android.widget.*
import android.animation.ValueAnimator
import android.view.animation.OvershootInterpolator

class MainActivity: Activity() {
 private val prefs by lazy { getSharedPreferences("skip", MODE_PRIVATE) }
 private lateinit var count: TextView
 private lateinit var diagnostics: TextView
 private lateinit var status: TextView
 private lateinit var thumb: View
 private lateinit var track: FrameLayout
 private val pink=Color.rgb(255,172,213)
 private val comfortaa by lazy { try { Typeface.createFromAsset(assets,"Comfortaa.ttf") } catch(e:Exception){ Typeface.create("sans-serif",Typeface.NORMAL) } }
 private val muted=Color.rgb(178,165,184)
 private fun dp(v:Int)=(v*resources.displayMetrics.density).toInt()
 private fun bg(c:Int,r:Int=24)=GradientDrawable().apply { setColor(c); cornerRadius=dp(r).toFloat() }
 private fun label(s:String,size:Float,c:Int=Color.WHITE)=TextView(this).apply { text=s; textSize=size; setTextColor(c); gravity=Gravity.CENTER; typeface=comfortaa }
 private fun column()=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; gravity=Gravity.CENTER_HORIZONTAL }
 private fun add(parent:LinearLayout,v:View,margin:Int=12){ parent.addView(v,LinearLayout.LayoutParams(-1,-2).apply { topMargin=dp(margin) }) }
 private fun card()=column().apply { background=bg(Color.rgb(25,20,28)); setPadding(dp(20),dp(20),dp(20),dp(20)) }
 override fun onCreate(savedInstanceState:Bundle?) {
 super.onCreate(savedInstanceState)
 window.statusBarColor=Color.rgb(8,8,11); window.navigationBarColor=window.statusBarColor
 val scroll=ScrollView(this).apply { setBackgroundColor(Color.rgb(8,8,11)); clipToPadding=false; fitsSystemWindows=true }
 val root=column().apply { setPadding(dp(24),dp(40),dp(24),dp(32)) }; scroll.addView(root)
 add(root,label("TikSkip ♡",36f,pink),0); add(root,label("Меньше рекламы, больше радости ♡",15f,muted),4)
 val stats=card(); add(root,stats,28); add(stats,label("СТАТИСТИКА",12f,muted),0)
 count=label("0",64f,pink); add(stats,count,8); add(stats,label("Пропущено рекламных роликов",16f),0)
 add(stats,label("Больше времени на любимые видео",12f,muted),14); add(stats,label("Выполненные жесты: "+prefs.getInt("seek_gestures",0),13f,pink),8)
 add(stats,label("Перемотки с оценкой позиции: "+prefs.getInt("seek_confirmed",0),13f,muted),4)
 val controls=card(); add(root,controls,16)
 val row=LinearLayout(this).apply { gravity=Gravity.CENTER_VERTICAL }
 val words=column().apply { gravity=Gravity.START }; words.addView(label("Автопропуск",18f)); status=label("",13f,muted); words.addView(status)
 row.addView(words,LinearLayout.LayoutParams(0,-2,1f))
 track=FrameLayout(this); row.addView(track,LinearLayout.LayoutParams(dp(64),dp(36)))
 thumb=View(this).apply { background=bg(Color.WHITE,30); elevation=dp(3).toFloat() }
 track.addView(thumb,FrameLayout.LayoutParams(dp(28),dp(28)).apply { leftMargin=dp(4); topMargin=dp(4) })
 track.contentDescription="Автопропуск"; track.isFocusable=true
 track.setOnClickListener { val next=!prefs.getBoolean("enabled",false); prefs.edit().putBoolean("enabled",next).apply(); track.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); render(true) }
 controls.addView(row); render(false)
 val button=label("Настроить разрешения",16f,Color.rgb(33,19,35)).apply { background=bg(pink,18); setPadding(dp(12),dp(18),dp(12),dp(18)); setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) } }
 add(root,button,24); val ocr=Switch(this).apply { text="Распознавание интеграций"; typeface=comfortaa; thumbTintList=android.content.res.ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked),intArrayOf()),intArrayOf(pink,muted)); trackTintList=android.content.res.ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked),intArrayOf()),intArrayOf(Color.rgb(130,70,105),Color.rgb(65,55,70))); setTextColor(Color.WHITE); isChecked=prefs.getBoolean("ocr",false); setOnCheckedChangeListener { _, checked -> prefs.edit().putBoolean("ocr",checked).apply() } }; add(root,ocr,16); add(root,label("Для интеграций включи «Автопропуск», «Распознавание интеграций» и OCR-службу этой версии в специальных возможностях.",13f,muted),8); add(root,label("Обработка локально • Только явные рекламные метки",13f,muted),16); add(root,label("TikSkip • v0.2.8 Audit 5",12f,muted),24)
 prefs.edit().remove("ocr_text").apply(); val test=label("Проверить уведомление",15f,pink); test.setPadding(0,dp(12),0,dp(12)); test.setOnClickListener{testNotification()}; add(root,test,12); val debug=card(); add(root,debug,16); add(debug,label("Диагностика OCR",18f,pink),0)
 diagnostics=label("",13f,muted); diagnostics.gravity=Gravity.START; add(debug,diagnostics,12)
 val refresh=label("Обновить данные",15f,pink); refresh.setPadding(0,dp(12),0,dp(12)); refresh.setOnClickListener{refreshDiagnostics()}; add(debug,refresh,8)
 val guardLabel=label("Сброс защиты: "+(prefs.getInt("guard_tenths",prefs.getInt("guard_seconds",8)*10)/10f)+" сек.",14f,pink)
 add(root,guardLabel,12)
 val guardSlider=SeekBar(this).apply {
 progressTintList=android.content.res.ColorStateList.valueOf(pink)
 progressBackgroundTintList=android.content.res.ColorStateList.valueOf(Color.rgb(65,45,62))
 thumbTintList=android.content.res.ColorStateList.valueOf(pink)
 splitTrack=false
 max=90; progress=prefs.getInt("guard_tenths",prefs.getInt("guard_seconds",8)*10).coerceIn(10,100)-10
 setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener{
 override fun onProgressChanged(bar:SeekBar?,value:Int,fromUser:Boolean){guardLabel.text="Сброс защиты: "+((value+10)/10f)+" сек.";prefs.edit().putInt("guard_tenths",value+10).apply()}
 override fun onStartTrackingTouch(bar:SeekBar?){}
 override fun onStopTrackingTouch(bar:SeekBar?){}
 })
 };add(root,guardSlider,4)
 add(root,label("Режим перемотки",15f,pink),12)
 val seekModes=RadioGroup(this).apply{orientation=RadioGroup.HORIZONTAL;gravity=Gravity.CENTER}
 val percentMode=RadioButton(this).apply{id=View.generateViewId();text="Проценты";setTextColor(Color.WHITE);buttonTintList=android.content.res.ColorStateList.valueOf(pink)}
 val secondsMode=RadioButton(this).apply{id=View.generateViewId();text="Секунды";setTextColor(Color.WHITE);buttonTintList=android.content.res.ColorStateList.valueOf(pink)}
 seekModes.addView(percentMode);seekModes.addView(secondsMode);add(root,seekModes,4)
 val seekLabel=label("Шаг перемотки: "+(prefs.getInt("seek_tenths",prefs.getInt("seek_percent",5)*10)/10f)+"%",14f,pink)
 add(root,seekLabel,12)
 val seekSlider=SeekBar(this).apply{
 progressTintList=android.content.res.ColorStateList.valueOf(pink)
 progressBackgroundTintList=android.content.res.ColorStateList.valueOf(Color.rgb(65,45,62))
 thumbTintList=android.content.res.ColorStateList.valueOf(pink)
 splitTrack=false
 max=290;progress=prefs.getInt("seek_tenths",prefs.getInt("seek_percent",5)*10).coerceIn(10,300)-10
 setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener{
 override fun onProgressChanged(bar:SeekBar?,value:Int,fromUser:Boolean){seekLabel.text="Шаг перемотки: "+((value+10)/10f)+"%";prefs.edit().putInt("seek_tenths",value+10).apply()}
 override fun onStartTrackingTouch(bar:SeekBar?){}
 override fun onStopTrackingTouch(bar:SeekBar?){}
 })
 };add(root,seekSlider,4)
 val secondsLabel=label("Шаг: "+prefs.getInt("seek_seconds",5)+" с",14f,pink);add(root,secondsLabel,4)
 val secondsSlider=SeekBar(this).apply{max=29;progress=prefs.getInt("seek_seconds",5).coerceIn(1,30)-1;progressTintList=android.content.res.ColorStateList.valueOf(pink);thumbTintList=android.content.res.ColorStateList.valueOf(pink)}
 secondsSlider.setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener{override fun onProgressChanged(bar:SeekBar?,value:Int,fromUser:Boolean){secondsLabel.text="Шаг: "+(value+1)+" с";if(fromUser)prefs.edit().putInt("seek_seconds",value+1).apply()};override fun onStartTrackingTouch(bar:SeekBar?){};override fun onStopTrackingTouch(bar:SeekBar?) {}})
 add(root,secondsSlider,4)
 val fallbackLabel=label("Если плеер не показывает длительность, автоматической перемотки не будет. Режим не переключится на проценты.",12f,muted);add(root,fallbackLabel,4)
 fun renderSeekMode(seconds:Boolean){
 for(v in listOf(seekLabel,seekSlider))v.visibility=if(seconds)View.GONE else View.VISIBLE
 for(v in listOf(secondsLabel,secondsSlider,fallbackLabel))v.visibility=if(seconds)View.VISIBLE else View.GONE
 }
 seekModes.check(if(prefs.getBoolean("seek_by_seconds",false))secondsMode.id else percentMode.id)
 renderSeekMode(prefs.getBoolean("seek_by_seconds",false))
 seekModes.setOnCheckedChangeListener{_,id->val seconds=id==secondsMode.id;prefs.edit().putBoolean("seek_by_seconds",seconds).apply();renderSeekMode(seconds)}
 val journal=label("Журнал событий",15f,pink);add(root,journal,8)
 journal.setOnClickListener{android.app.AlertDialog.Builder(this).setTitle("Журнал TikSkip").setMessage(prefs.getString("event_log","Пока пусто")).setPositiveButton("OK",null).show()}
 val audioSkip=Switch(this).apply{
 text="Звук подтверждает видимую метку";typeface=comfortaa;setTextColor(Color.WHITE)
 thumbTintList=android.content.res.ColorStateList.valueOf(pink)
 isChecked=prefs.getBoolean("audio_skip",false)
 setOnCheckedChangeListener{_,checked->prefs.edit().putBoolean("audio_skip",checked).remove("audio_hit_elapsed").apply()}
 };add(root,audioSkip,12)
 add(root,label("Один звук не запускает перемотку, даже в быстром режиме.",12f,muted),4)
 add(root,label("Режим аудиораспознавания",15f,pink),12)
 val modes=RadioGroup(this).apply { orientation=RadioGroup.VERTICAL }
 val standard=RadioButton(this).apply { id=View.generateViewId();text="Стандартный • окно 1 с + проверка совпадения";typeface=comfortaa;setTextColor(Color.WHITE);buttonTintList=android.content.res.ColorStateList.valueOf(pink) }
 val fast=RadioButton(this).apply { id=View.generateViewId();text="Быстрый • окно 0,5 с + проверка совпадения";typeface=comfortaa;setTextColor(Color.WHITE);buttonTintList=android.content.res.ColorStateList.valueOf(pink) }
 modes.addView(standard);modes.addView(fast)
 modes.check(if(prefs.getBoolean("audio_fast",false))fast.id else standard.id)
 modes.setOnCheckedChangeListener{_,id->prefs.edit().putBoolean("audio_fast",id==fast.id).remove("audio_hit_elapsed").apply()}
 add(root,modes,4)
 val audio=label("Запустить аудиораспознавание",16f,pink)
 add(root,audio,12)
 add(root,label("Работает без таймера до отключения. Android запрашивает разрешение при новой сессии.",12f,muted),4)
 audio.setOnClickListener {
 if(android.os.Build.VERSION.SDK_INT<29) return@setOnClickListener
 if(checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)!=android.content.pm.PackageManager.PERMISSION_GRANTED) requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO),71)
 else startActivityForResult(getSystemService(android.media.projection.MediaProjectionManager::class.java).createScreenCaptureIntent(),72)
 }
 val stopAudio=label("Остановить аудиораспознавание",14f,muted)
 stopAudio.setOnClickListener { stopService(Intent(this,AudioProbe::class.java)) }; add(root,stopAudio,8)
 val mainViews=(0 until root.childCount).map{root.getChildAt(it)}
 val database=column()
 add(database,label("База интеграций",24f,pink),12)
 add(database,label("Выбери действие отдельно для каждой рекламы",13f,muted),8)
 for(entry in AdDatabase.entries){
 val c=card();add(database,c,12)
 add(c,label(entry.name,19f,pink),0)
 add(c,label(entry.methods,13f,muted),4)
 val actions=if(entry.mask) listOf("seek","mask","notify","ignore") else listOf("seek","notify","ignore")
 val names=mapOf("seek" to "Перематывать","mask" to "Маскировать","notify" to "Только уведомление","ignore" to "Игнорировать")
 val group=RadioGroup(this).apply{orientation=RadioGroup.VERTICAL}
 val ids=mutableMapOf<Int,String>()
 for(a in actions){
 val radio=RadioButton(this).apply{id=View.generateViewId();text=names[a];typeface=comfortaa;setTextColor(Color.WHITE);buttonTintList=android.content.res.ColorStateList.valueOf(pink)}
 ids[radio.id]=a;group.addView(radio)
 if(a==AdDatabase.action(prefs,entry.id))group.check(radio.id)
 }
 group.setOnCheckedChangeListener{_,id->ids[id]?.let{prefs.edit().putString("ad_action_"+entry.id,it).remove("audio_hit_elapsed").apply()}}
 add(c,group,8)
 if(entry.id=="playerok"){
 val sensitivity=label("Визуальный порог: "+prefs.getInt("visual_threshold",68)+"%",13f,muted);add(c,sensitivity,8)
 val visualSlider=SeekBar(this).apply{max=35;progress=prefs.getInt("visual_threshold",68).coerceIn(55,90)-55;progressTintList=android.content.res.ColorStateList.valueOf(pink);thumbTintList=android.content.res.ColorStateList.valueOf(pink)}
 visualSlider.setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener{override fun onProgressChanged(bar:SeekBar?,value:Int,fromUser:Boolean){sensitivity.text="Визуальный порог: "+(value+55)+"%";if(fromUser)prefs.edit().putInt("visual_threshold",value+55).apply()};override fun onStartTrackingTouch(bar:SeekBar?){};override fun onStopTrackingTouch(bar:SeekBar?) {}});add(c,visualSlider,4)
 val source=label("Последний источник: "+prefs.getString("player_source","Нет")+" • "+prefs.getString("player_visual","—"),12f,muted);add(c,source,4)
 source.setOnClickListener{source.text="Последний источник: "+prefs.getString("player_source","Нет")+" • "+prefs.getString("player_visual","—")}
 
 val duration=label("Удержание маски: "+prefs.getInt("mask_seconds",if(android.os.Build.VERSION.SDK_INT<34)8 else 3)+" с",13f,muted);add(c,duration,8)
 val slider=SeekBar(this).apply{max=9;progress=prefs.getInt("mask_seconds",if(android.os.Build.VERSION.SDK_INT<34)8 else 3).coerceIn(1,10)-1;progressTintList=android.content.res.ColorStateList.valueOf(pink);thumbTintList=android.content.res.ColorStateList.valueOf(pink)}
 slider.setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener{override fun onProgressChanged(bar:SeekBar?,value:Int,fromUser:Boolean){duration.text="Удержание маски: "+(value+1)+" с";if(fromUser)prefs.edit().putInt("mask_seconds",value+1).apply()};override fun onStartTrackingTouch(bar:SeekBar?){};override fun onStopTrackingTouch(bar:SeekBar?) {}});add(c,slider,4)
 val endLabel=label("Подтверждение окончания: "+prefs.getInt("ad_end_tenths",10)/10f+" с",13f,muted);add(c,endLabel,8)
 val endSlider=SeekBar(this).apply{max=17;progress=prefs.getInt("ad_end_tenths",10).coerceIn(3,20)-3;progressTintList=android.content.res.ColorStateList.valueOf(pink);thumbTintList=android.content.res.ColorStateList.valueOf(pink)}
 endSlider.setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener{override fun onProgressChanged(bar:SeekBar?,value:Int,fromUser:Boolean){endLabel.text="Подтверждение окончания: "+(value+3)/10f+" с";if(fromUser)prefs.edit().putInt("ad_end_tenths",value+3).apply()};override fun onStartTrackingTouch(bar:SeekBar?){};override fun onStopTrackingTouch(bar:SeekBar?) {}});add(c,endSlider,4)
 }
 }
 add(root,database,12);database.visibility=View.GONE
 val changelog=column()
 add(changelog,label("История обновлений",24f,pink),12)
 for((version,notes) in listOf(
 "v0.2.8 EXP" to "Переключатель секунд и процентов; отображается только активный ползунок.",
 "v0.2.7 EXP" to "Раздельные пороги поиска и удержания Playerok, быстрый визуальный запуск маски, настройка чувствительности.",
 "v0.2.6 EXP" to "Пять визуальных шаблонов Playerok из реальной записи. Поиск без надписи. Экспериментальная оценка границ баннера.",
 "v0.2.5 EXP" to "Уменьшена маска Playerok. Удержание между анимациями. Добавлена история обновлений.",
 "v0.2.4 EXP" to "Шаг в секундах с запасным процентным режимом. Журнал событий. Постоянная подпись APK. Тихие OCR-уведомления.",
 "v0.2.3 EXP" to "Повторная проверка Playerok и настройка окончания рекламы.",
 "v0.2.2 EXP" to "Smart Mask и настройка удержания.",
 "v0.2.1 EXP" to "FFT, ускорение OCR и жестов.",
 "v0.2.0 EXP" to "База интеграций и индивидуальные действия."
 )){
 val item=card();add(changelog,item,12);add(item,label(version,18f,pink),0);add(item,label(notes,13f,muted),8)
 }
 add(root,changelog,12);changelog.visibility=View.GONE
 val tabs=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL}
 val home=label("Главная",15f,pink);val ads=label("Интеграции",15f,muted)
 val changes=label("Изменения",13f,muted)
 for(tab in listOf(home,ads,changes)){tab.setPadding(0,dp(16),0,dp(16));tabs.addView(tab,LinearLayout.LayoutParams(0,-2,1f))}
 root.addView(tabs,0)
 fun showPage(page:Int){
 val show=page==1
 mainViews.forEach{it.visibility=if(page==0)View.VISIBLE else View.GONE}
 database.visibility=if(show)View.VISIBLE else View.GONE
 changelog.visibility=if(page==2)View.VISIBLE else View.GONE
 home.setTextColor(if(page==0)pink else muted);ads.setTextColor(if(show)pink else muted);changes.setTextColor(if(page==2)pink else muted)
 scroll.smoothScrollTo(0,0)
 }
 home.setOnClickListener{showPage(0)};ads.setOnClickListener{showPage(1)};changes.setOnClickListener{showPage(2)}
 setContentView(scroll)
 root.alpha=0f; root.translationY=dp(12).toFloat(); root.animate().alpha(1f).translationY(0f).setDuration(450).start()
 }
 override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?){
 super.onActivityResult(requestCode,resultCode,data)
 if(requestCode==72 && resultCode==RESULT_OK && data!=null) startForegroundService(Intent(this,AudioProbe::class.java).putExtra("consent",data))
 }
 private fun render(animated:Boolean){
 val enabled=prefs.getBoolean("enabled",false); status.text=if(enabled) "Включено" else "Выключено"
 val target=if(enabled) dp(28).toFloat() else 0f
 val color=if(enabled) pink else Color.rgb(75,65,82)
 track.background=bg(color,30); track.isSelected=enabled
 if(animated) thumb.animate().translationX(target).setInterpolator(OvershootInterpolator(0.7f)).setDuration(420).start() else thumb.translationX=target
 }
 private fun testNotification(){
 if(android.os.Build.VERSION.SDK_INT>=33 && checkSelfPermission("android.permission.POST_NOTIFICATIONS")!=android.content.pm.PackageManager.PERMISSION_GRANTED){requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"),42);return}
 val nm=getSystemService(android.app.NotificationManager::class.java)
 if(android.os.Build.VERSION.SDK_INT>=26){
 nm.createNotificationChannel(android.app.NotificationChannel("ocr_hits","Обнаружение рекламы",android.app.NotificationManager.IMPORTANCE_HIGH))
 nm.notify(43,android.app.Notification.Builder(this,"ocr_hits").setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle("TikSkip: тест").setContentText("Уведомления работают").setAutoCancel(true).build())
 }
 if(!nm.areNotificationsEnabled()) startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE,packageName))
 }
 private fun refreshDiagnostics(){
  val manager=getSystemService(android.view.accessibility.AccessibilityManager::class.java)
  val enabledServices=manager.getEnabledAccessibilityServiceList(android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
   .mapNotNull{it.resolveInfo?.serviceInfo}.filter{it.packageName==packageName}.map{it.name}.toSet()
  val ocrOn=AdDetector::class.java.name in enabledServices
  val swipeOn=SkipService::class.java.name in enabledServices
  diagnostics.text="OCR-служба этой версии: "+(if(ocrOn)"включена" else "выключена")+
   "\nСлужба свайпа системной рекламы: "+(if(swipeOn)"включена" else "выключена")+
   "\nАвтопропуск: "+(if(prefs.getBoolean("enabled",false))"включён" else "выключен")+
   "\nРаспознавание: "+(if(prefs.getBoolean("ocr",false))"включено" else "выключено")+"\n\n"+listOf("audio_probe" to "Внутренний звук", "audio_decision" to "Звуковое подтверждение", "audio_latency" to "От совпадения до принятия команды", "ocr_state" to "Состояние", "ocr_package" to "Приложение", "ocr_frame" to "Последний кадр", "ocr_frame_time" to "Кадр и визуальная проверка", "ocr_total_time" to "Кадр и OCR", "player_visual" to "Совпадение Playerok", "player_source" to "Область маски", "ocr_error" to "Ошибка", "ocr_hit" to "Последняя рекламная метка", "ocr_seek_mode" to "Последний запрос (режим и шаг)", "ocr_seek" to "Перемотка").joinToString("\n\n"){(key,title)->title+": "+prefs.getString(key,"—")}+"\n\nОбнаружено: "+prefs.getInt("detected",0) }
 override fun onResume(){ super.onResume(); refreshDiagnostics(); count.text=prefs.getInt("count",0).toString(); render(false) }
}
