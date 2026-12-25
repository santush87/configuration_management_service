package com.martin.aleksandrov.configuration_management_service;

import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

class ArchitectureTest {
    @Test
    void publicContractsAndControllersStayIndependentOfPersistence() {
        var classes = new ClassFileImporter().withImportOption(new ImportOption.DoNotIncludeTests())
                .importPackages(getClass().getPackageName());
        noClasses().that().resideInAnyPackage("..controller..", "..dto..", "..client..")
                .should().dependOnClassesThat().resideInAnyPackage("..repository..", "..model..",
                        "jakarta.persistence..").check(classes);
        noClasses().that().resideInAnyPackage("..client..", "..dto..")
                .should().dependOnClassesThat().resideInAnyPackage("..service..", "..controller..",
                        "org.springframework.data..", "org.springframework.kafka..").check(classes);
        slices().matching(getClass().getPackageName() + ".(*)..").should().beFreeOfCycles().check(classes);
    }
}
