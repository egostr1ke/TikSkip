package com.tikskip

import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

private val centerHz = intArrayOf(120, 200, 320, 500, 800, 1250, 2000, 3200)

private fun differentialCheck(count: Int) {
    val old = BaselineMatcher()
    val patched = HarryMatcher()
    val random = kotlin.random.Random(6258)
    val symbols = Array(256) {
        val dominant = random.nextInt(8)
        val second = (dominant + 1 + random.nextInt(7)) % 8
        "" + ('A' + dominant) + ('A' + second)
    }
    val pcm = symbols.map(::pairTone)
    // Exercise ring wrap and deliberately exclude the one changed rule (stationary windows).
    val history = java.util.ArrayDeque<String>()
    var compared = 0
    repeat(8) {
        for (i in pcm.indices) {
            history.addLast(symbols[i])
            if (history.size > count) history.removeFirst()
            val oldScore = old.accept(pcm[i], count)
            val patchedScore = patched.accept(pcm[i], count)
            if (history.size == count && history.all { it == history.peekFirst() }) continue
            check(kotlin.math.abs(oldScore - patchedScore) < 1e-10) { "Score mismatch at frame " + compared }
            if (oldScore > 0) check(old.bestId == patched.bestId) { "Winner mismatch at frame " + compared }
            compared++
        }
    }
    check(compared == 2048) { "Expected 2048 nonstationary comparisons, got " + compared }
}

private fun pairTone(pair: String): ShortArray = ShortArray(1600) { i ->
    val angle = 2 * PI * i / 16000
    (12000 * sin(centerHz[pair[0] - 'A'] * angle) +
        5000 * sin(centerHz[pair[1] - 'A'] * angle)).roundToInt().toShort()
}

fun main() {
    val reference = "FEACDEHDDCBDBCDCDBAG".chunked(2)
    for (count in listOf(5, 10)) {
        for (pair in listOf("CD", "DC")) {
            val matcher = HarryMatcher()
            val old = BaselineMatcher()
            val pcm = pairTone(pair)
            var oldScore = 0.0
            repeat(count * 2) {
                oldScore = old.accept(pcm, count)
                check(matcher.accept(pcm, count) == 0.0) { "Accepted stationary $pair" }
            }
            val threshold = if (count == 5) 0.90 else 0.76
            check(oldScore >= threshold && old.bestId == "harrydoter")
        }
        differentialCheck(count)
        val matcher = HarryMatcher()
        for (pair in reference.take(count - 1)) check(matcher.accept(pairTone(pair), count) == 0.0)
        check(matcher.accept(pairTone(reference[count - 1]), count) == 1.0)
        check(matcher.bestId == "harrydoter")
        check(matcher.accept(ShortArray(1600), count) == 0.0)
        for (pair in reference.take(count - 1)) check(matcher.accept(pairTone(pair), count) == 0.0)
        matcher.reset()
        check(matcher.accept(pairTone(reference[count - 1]), count) == 0.0)
    }

    val longer = "FEACDEHDDCBDBCDCDBAGACDCBADCEB".chunked(2)
    for (count in listOf(5, 10)) {
        val matcher=HarryMatcher()
        val alignment=AudioAlignment()
        val hitFrames=longer.mapIndexedNotNull { index,pair ->
            matcher.accept(pairTone(pair),count)
            index.takeIf { alignment.accept(matcher.bestMatch,count) }
        }
        check(hitFrames.first()==count+1) { "Aligned reference failed for window $count: $hitFrames" }
        matcher.reset()
        check(matcher.bestMatch==null)
    }
    val aligned = AudioAlignment()
    fun match(at:Int, id:Int=0, exact:Int=8, distinct:Int=4, score:Double=.86) =
        AudioMatch(id,at,score,exact,distinct)
    check(!aligned.accept(match(1, exact=6),10))
    check(!aligned.accept(match(2, exact=6),10))
    check(!aligned.accept(match(3, exact=6),10))
    check(!aligned.accept(match(0,distinct=2),10))
    check(!aligned.accept(match(1),10))
    check(!aligned.accept(match(1),10)) // high score at same offset is not playback progression
    check(!aligned.accept(match(2,id=1),10))
    check(!aligned.accept(match(3,id=1),10))
    check(aligned.accept(match(4,id=1),10))
    check(!aligned.accept(null,10))
    check(!aligned.accept(match(5,id=1),10))
    check(!aligned.accept(match(8,id=1),10)) // different alignment resets streak
    check(!aligned.accept(match(9,id=1),10))
    check(aligned.accept(match(10,id=1),10))
    aligned.reset()
    check(!aligned.accept(match(11,id=1),10))

    val assembler = AudioFrames()
    val pcm = pairTone("CD")
    pcm.copyInto(assembler.buffer, endIndex = 800)
    check(!assembler.advance(800) && assembler.remaining == 800)
    pcm.copyInto(assembler.buffer, destinationOffset = assembler.used, startIndex = 800)
    check(assembler.advance(800) && pcm.contentEquals(assembler.buffer))
    assembler.reset()
    check(!assembler.advance(37))
    assembler.reset()
    check(assembler.used == 0 && assembler.remaining == 1600)

    val latch = AudioHitLatch()
    check(latch.accept(true))
    repeat(8) { check(!latch.accept(true)) }
    repeat(2) { check(!latch.accept(false)) }
    check(!latch.accept(true))
    repeat(3) { check(!latch.accept(false)) }
    check(latch.accept(true))
    latch.reset()
    check(latch.accept(true))
    println("AudioProbe host checks passed (stationary rejection, reference match, reset, partial PCM, hit latch, aligned evidence, and 4096 differential comparisons).")
}
