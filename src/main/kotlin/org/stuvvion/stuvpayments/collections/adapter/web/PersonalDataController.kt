package org.stuvvion.stuvpayments.collections.adapter.web

import kotlinx.coroutines.runBlocking
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import org.stuvvion.stuvpayments.collections.application.ErasureSummary
import org.stuvvion.stuvpayments.collections.application.PersonalDataService
import org.stuvvion.stuvpayments.shared.adapter.owner

/** [identifier]: correo o número de identificación. Va en el cuerpo para que no quede en la bitácora ni en los registros del servidor. */
class ErasureRequest(val identifier: String)

@RestController
@RequestMapping("/api/v1/personal-data")
class PersonalDataController(private val personal: PersonalDataService) {
    @PostMapping("/preview")
    suspend fun preview(auth: Authentication, @RequestBody b: ErasureRequest): ErasureSummary = personal.preview(auth.owner(), b.identifier)

    /** No se puede deshacer. */
    @PostMapping("/erasures")
    suspend fun erase(auth: Authentication, @RequestBody b: ErasureRequest): ErasureSummary = personal.erase(auth.owner(), b.identifier)
}

class PersonalDataScheduler(private val personal: PersonalDataService) {
    @Scheduled(initialDelayString = "PT5M", fixedDelayString = "PT12H")
    fun run() = runBlocking { personal.eraseDue() }
}
