package org.stuvvion.stuvpayments

import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses
import org.springframework.web.bind.annotation.RestController
import kotlin.test.Test

/** Red de seguridad de la arquitectura hexagonal y de la independencia de contextos (cada uno podría pasar a su propio servicio). */
class ArchitectureTest {
    private val base = "org.stuvvion.stuvpayments"
    private val imported = ClassFileImporter().withImportOption(ImportOption.DoNotIncludeTests()).importPackages(base)
    private val contexts = listOf("access", "accounts", "ai", "audit", "availability", "claims", "collections", "disbursements", "invoicing", "ledger", "partners", "points", "receipts", "reminders", "remittance", "settlements", "signatures", "webhooks")

    @Test fun `domain does not depend on adapters, application or Spring`() {
        noClasses().that().resideInAPackage("..domain..").should().dependOnClassesThat()
            .resideInAnyPackage("..adapter..", "..application..", "org.springframework..", "io.r2dbc..").check(imported)
    }

    @Test fun `application does not depend on adapters`() {
        noClasses().that().resideInAPackage("..application..").should().dependOnClassesThat().resideInAnyPackage("..adapter..").check(imported)
    }

    @Test fun `application services do not use Spring web or R2DBC`() {
        noClasses().that().resideInAPackage("..application..").should().dependOnClassesThat()
            .resideInAnyPackage("org.springframework.web..", "org.springframework.r2dbc..", "io.r2dbc..").check(imported)
    }

    @Test fun `contexts talk to each other only through api packages`() {
        for (ctx in contexts) {
            val others = contexts.filter { it != ctx }
            for (o in others) {
                noClasses().that().resideInAPackage("$base.$ctx..").should().dependOnClassesThat()
                    .resideInAnyPackage("$base.$o.domain..", "$base.$o.application..", "$base.$o.adapter..").check(imported)
            }
        }
    }

    @Test fun `controllers live only in adapters`() {
        classes().that().areAnnotatedWith(RestController::class.java)
            .should().resideInAPackage("..adapter..").check(imported)
    }

    @Test fun `no class is named Dto`() {
        noClasses().should().haveSimpleNameEndingWith("Dto").check(imported)
    }
}
