package com.tikskip

fun main() {
    val p = AdAuditPolicy
    check(p.textHit("Промокод: Harry Doter") == AdAuditPolicy.Hit("harrydoter", true))
    check(p.textHit("ГАРРИ ДОТЕР!") == AdAuditPolicy.Hit("harrydoter", true))
    check(p.textHit("Tasty-Drop") == AdAuditPolicy.Hit("tastydrop", true))
    check(p.textHit("Playerok: купон") == AdAuditPolicy.Hit("playerok", true))
    check(p.textHit("harryd0ter") == AdAuditPolicy.Hit("harrydoter", false))
    check(p.textHit("tastydr0p") == AdAuditPolicy.Hit("tastydrop", false))
    check(listOf("Harry", "Doter").none { p.textHit(it) != null }) // separate OCR lines
    check(p.textHit("xharrydoterz") == null)
    check(p.textHit("playerokay") == null)
    check(p.textHit("harry 123 doter") == null)
    check(p.textHit("Playerok, Tasty Drop") == null)
    check(!p.nextCapture(399, false, true, true, false, 400))
    check(p.nextCapture(400, false, true, true, false, 400))
    check(!p.nextCapture(400, true, true, true, false, 400))
    check(!p.nextCapture(400, false, false, true, false, 400))
    check(!p.nextCapture(400, false, true, false, false, 400))
    check(!p.nextCapture(400, false, true, true, true, 400))
    check(p.matchingFrame(4,4,0,700))
    check(!p.matchingFrame(4,5,0,700))
    check(!p.matchingFrame(4,4,0,1_351))
    check(!p.matchingFrame(4,4,700,700))
    check(p.seekConfirmed(.20f,.30f,.305f,60,.25f,0f))
    check(!p.seekConfirmed(.20f,.30f,.90f,60,.25f,0f)) // overshoot
    check(!p.seekConfirmed(.20f,.22f,.225f,10,.25f,0f)) // ordinary playback
    check(!p.seekConfirmed(.20f,.30f,.40f,null,.25f,0f))
    check(!p.seekConfirmed(.20f,.30f,.30f,60,3f,0f))
    check(!p.seekConfirmed(.20f,.30f,Float.NaN,60,.25f,0f))
    println("27 policy checks passed")
}
