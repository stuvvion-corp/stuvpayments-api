package org.stuvvion.stuvpayments.points.adapter

import kotlinx.coroutines.runBlocking
import org.springframework.scheduling.annotation.Scheduled
import org.stuvvion.stuvpayments.points.application.PointService

/** Anula cada hora los cobros de QR que nadie pagó. */
class PointScheduler(private val points: PointService) {
    @Scheduled(initialDelayString = "PT5M", fixedDelayString = "PT1H")
    fun run() = runBlocking { points.closeUnpaid() }
}
