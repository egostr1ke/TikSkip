package com.tikskip
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
fun main(args:Array<String>){
 for(path in args) for(count in listOf(5,10)){
  val raw=File(path).readBytes()
  val wave=ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
  val current=HarryMatcher()
  val gate=AudioAlignment()
  val legacy=AudioHitLatch()
  val candidate=AudioHitLatch()
  var old=0;var new=0;var oldWindows=0;var newWindows=0;var best=0.0
  val pcm=ShortArray(1600)
  while(wave.remaining()>=pcm.size){
   wave.get(pcm)
   val score=current.accept(pcm,count)
   best=maxOf(best,score)
   val oldPositive=current.bestMatch!=null && current.bestId=="harrydoter" && score>=if(count==5).90 else .76
   val newPositive=gate.accept(current.bestMatch,count) && current.bestId=="harrydoter"
   if(oldPositive)oldWindows++
   if(newPositive)newWindows++
   if(legacy.accept(oldPositive))old++
   if(candidate.accept(newPositive))new++
  }
  println("frames=${raw.size/3200}, mode=$count: raw legacy positives=$oldWindows, latched events=$old, aligned positives=$newWindows, latched aligned events=$new, max score=$best")
 }
}
